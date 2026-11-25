package app.lawnchair.ios.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import kotlin.math.max
import kotlin.math.min

/**
 * The lensing part of Liquid Glass (Android 13+): an AGSL [RuntimeShader] that samples what is
 * behind a rounded rect and bends it near the rim, like the edge of a water droplet: close to the
 * edge, content is pulled in from further inside (the circular profile of a convex lens), and the
 * bent band is lifted a little toward white (the glass thickness catching light).
 *
 * Two ways to use it:
 *  - [draw]: as a paint shader over a bitmap that is already a picture of the backdrop (the
 *    dock / Search pill draw the blurred wallpaper sample of [app.lawnchair.ios.wallpaper.
 *    WallpaperMaterial] this way). No offscreen layer, a single draw call.
 *  - [createEffect]: a [RenderEffect] for a view whose own content is the backdrop (for example
 *    an overlay that renders a copy of what is behind it): the lens chained after a light blur.
 *
 * The shader source is compiled once per use (one shared [RuntimeShader] for [draw], another one
 * for [createEffect]); every call only updates uniforms. Main thread only.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal object GlassLens {

    private const val TAG = "GlassLens"

    /** Name of the child shader: the backdrop picture (paint use) or the view content (effect). */
    private const val BACKDROP = "backdrop"

    // Coordinates are local pixels. `mapping` maps them into the backdrop child:
    // child = coord * mapping.xy + mapping.zw (identity for a RenderEffect).
    private const val SKSL = """
        uniform shader backdrop;
        uniform float4 bounds;
        uniform float cornerRadius;
        uniform float4 mapping;
        uniform float lensWidth;
        uniform float lensDepth;
        uniform float edgeLight;
        uniform float opacity;

        half4 main(float2 coord) {
            float2 halfSize = (bounds.zw - bounds.xy) * 0.5;
            float2 center = bounds.xy + halfSize;
            float r = min(cornerRadius, min(halfSize.x, halfSize.y));
            float2 p = coord - center;
            float2 q = abs(p) - (halfSize - float2(r, r));
            // Signed distance to the rounded rect: < 0 inside, 0 on the rim.
            float d = length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - r;
            // Outward normal at the closest point of the rim.
            float2 n;
            if (q.x > 0.0 && q.y > 0.0) {
                n = normalize(q);
            } else if (q.x > q.y) {
                n = float2(1.0, 0.0);
            } else {
                n = float2(0.0, 1.0);
            }
            n = n * float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
            // 0 deeper than lensWidth inside, 1 on the rim; circular (droplet) profile.
            float t = clamp(1.0 + d / lensWidth, 0.0, 1.0);
            float bend = 1.0 - sqrt(max(1.0 - t * t, 0.0));
            float2 pos = coord - n * (lensDepth * bend);
            half4 c = backdrop.eval(pos * mapping.xy + mapping.zw);
            float3 rgb = float3(c.rgb);
            float a = float(c.a);
            rgb = rgb + (float3(a, a, a) - rgb) * (edgeLight * bend);
            return half4(half3(rgb), c.a) * half(opacity);
        }
    """

    private var paintShader: RuntimeShader? = null
    private var effectShader: RuntimeShader? = null
    private var broken = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var bitmapShader: BitmapShader? = null
    private var shaderBitmap: Bitmap? = null

    /** False once the shader failed to compile or draw: callers fall back to the plain sample. */
    val isAvailable: Boolean get() = !broken

    /**
     * Draws [bitmap] (a picture of the backdrop) into [rect] as a rounded rect of [radius], bent
     * at the rim.
     *
     * @param mapping local pixels to bitmap pixels: `bx = m[0] * x + m[1]`, `by = m[2] * y + m[3]`.
     * @param lensWidth width (px) of the bending band along the edge; keep it <= [radius].
     * @param lensDepth how far (px) content is pulled in at the very rim.
     * @param edgeLight 0..1, lift of the bent band toward white.
     * @return false (nothing drawn) if the shader is not available.
     */
    @MainThread
    fun draw(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        bitmap: Bitmap,
        mapping: FloatArray,
        alpha: Float,
        lensWidth: Float,
        lensDepth: Float,
        edgeLight: Float,
    ): Boolean {
        if (broken || bitmap.isRecycled) return false
        // Software canvases can't run RuntimeShaders (e.g. RippleDrawable renders its content
        // into a bitmap to build its mask): plain sample for this draw only, the lens stays on.
        if (!canvas.isHardwareAccelerated) return false
        val shader = paintShader ?: compile()?.also { paintShader = it } ?: return false
        return try {
            var child = bitmapShader
            if (child == null || shaderBitmap !== bitmap) {
                child = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
                }
                bitmapShader = child
                shaderBitmap = bitmap
            }
            shader.setInputShader(BACKDROP, child)
            setUniforms(shader, rect, radius, lensWidth, lensDepth, edgeLight, alpha)
            shader.setFloatUniform("mapping", mapping[0], mapping[2], mapping[1], mapping[3])
            paint.shader = shader
            canvas.drawRoundRect(rect, radius, radius, paint)
            true
        } catch (e: RuntimeException) {
            fail(e)
            false
        }
    }

    /**
     * A [RenderEffect] bending a view's own content at the rim of the rounded rect [left],
     * [top], [right], [bottom] (view pixels), after blurring it by [blurRadius] px (0 = no blur).
     * Allocates a new effect: cache it and only rebuild it when the geometry changes.
     */
    @MainThread
    fun createEffect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        lensWidth: Float,
        lensDepth: Float,
        edgeLight: Float,
        blurRadius: Float,
    ): RenderEffect? {
        if (broken) return null
        val shader = effectShader ?: compile()?.also { effectShader = it } ?: return null
        return try {
            val rect = RectF(left, top, right, bottom)
            setUniforms(shader, rect, radius, lensWidth, lensDepth, edgeLight, 1f)
            shader.setFloatUniform("mapping", 1f, 1f, 0f, 0f)
            val lens = RenderEffect.createRuntimeShaderEffect(shader, BACKDROP)
            if (blurRadius >= 1f) {
                // Chain: the inner effect (blur) runs first, then the lens.
                RenderEffect.createChainEffect(
                    lens,
                    RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP),
                )
            } else {
                lens
            }
        } catch (e: RuntimeException) {
            fail(e)
            null
        }
    }

    private fun setUniforms(
        shader: RuntimeShader,
        rect: RectF,
        radius: Float,
        lensWidth: Float,
        lensDepth: Float,
        edgeLight: Float,
        alpha: Float,
    ) {
        val maxRadius = min(rect.width(), rect.height()) / 2f
        shader.setFloatUniform("bounds", rect.left, rect.top, rect.right, rect.bottom)
        shader.setFloatUniform("cornerRadius", radius.coerceIn(0f, maxRadius))
        shader.setFloatUniform("lensWidth", max(lensWidth, 1f))
        shader.setFloatUniform("lensDepth", lensDepth)
        shader.setFloatUniform("edgeLight", edgeLight.coerceIn(0f, 1f))
        shader.setFloatUniform("opacity", alpha.coerceIn(0f, 1f))
    }

    private fun compile(): RuntimeShader? = try {
        RuntimeShader(SKSL)
    } catch (e: RuntimeException) {
        fail(e)
        null
    }

    private fun fail(e: Throwable) {
        if (!broken) Log.w(TAG, "Liquid Glass lens unavailable, using the plain material", e)
        broken = true
        paintShader = null
        effectShader = null
        paint.shader = null
    }
}
