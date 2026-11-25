package app.lawnchair.ios.wallpaper

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Draws an [OrchardScene], shared by the live wallpaper ([OrchardWallpaperService]), the static
 * fallback wallpaper ([app.lawnchair.ios.IosWallpaper]) and the blurred dock / Search pill
 * material ([WallpaperMaterial]), so all of them show exactly the same picture.
 *
 * The scene is resolution independent: positions are fractions of the screen width / height and
 * radii fractions of the screen's long side, so it can be rendered small and scaled up.
 *
 * Not thread safe (it caches shaders and a paint): use one instance per thread.
 */
class OrchardWallpaperRenderer {

    // No anti-aliasing needed: the blobs are fully transparent at their edge. Dithering keeps the
    // long, gentle gradients free of banding.
    private val paint = Paint(Paint.DITHER_FLAG)

    private var preparedFor: OrchardScene? = null
    private var baseShader: Shader? = null
    private var shadeShader: Shader? = null
    private var blobShaders: Array<Shader> = emptyArray()

    /**
     * Draws [scene] into (0, 0, [width], [height]) of [canvas].
     *
     * The canvas covers the scene horizontally from [sceneLeft] to [sceneRight], in fractions of
     * the screen width (0..1 is the screen; callers add overscan for the parallax), and vertically
     * the whole screen height.
     *
     * @param timeSec scene clock driving the slow drift of the blobs.
     * @param displacement 0 = blobs at rest; up to 1 = the spread out, dimmed start of the "wake"
     *     animation.
     */
    fun draw(
        canvas: Canvas,
        width: Int,
        height: Int,
        scene: OrchardScene,
        sceneLeft: Float = 0f,
        sceneRight: Float = 1f,
        timeSec: Float = 0f,
        displacement: Float = 0f,
    ) {
        prepare(scene)
        val w = width.toFloat()
        val h = height.toFloat()
        // Screen size in canvas pixels, and the canvas x of the screen's left edge.
        val screenW = w / (sceneRight - sceneLeft)
        val screenH = h
        val originX = -sceneLeft * screenW

        // Base gradient, defined on the unit square (corner to corner of the screen).
        canvas.save()
        canvas.translate(originX, 0f)
        canvas.scale(screenW, screenH)
        paint.shader = baseShader
        canvas.drawRect(sceneLeft - EDGE, -EDGE, sceneRight + EDGE, 1f + EDGE, paint)
        canvas.restore()

        // Blobs: unit radial gradients, positioned and scaled with the canvas matrix.
        val unit = max(screenW, screenH)
        val d = displacement.coerceIn(0f, 1f)
        val t = timeSec.toDouble()
        scene.blobs.forEachIndexed { i, blob ->
            val m = MOTIONS[i % MOTIONS.size]
            var x = blob.x + m.ampX * wave(t, m.periodX, m.phase)
            var y = blob.y + m.ampY * wave(t, m.periodY, m.phase * 1.37f)
            var r = blob.radius * (1f + m.breathe * wave(t, m.periodX * 1.31f, m.phase * 0.7f))
            if (d > 0f) {
                x += (x - 0.5f) * WAKE_SPREAD * d + m.wakeX * d
                y += (y - 0.5f) * WAKE_SPREAD * d + m.wakeY * d
                r *= 1f + WAKE_GROW * d
            }
            val radiusPx = r * unit
            canvas.save()
            canvas.translate(originX + x * screenW, y * screenH)
            canvas.scale(radiusPx, radiusPx)
            paint.shader = blobShaders[i]
            canvas.drawCircle(0f, 0f, 1f, paint)
            canvas.restore()
        }

        // Readability shading at the top and bottom.
        canvas.save()
        canvas.translate(originX, 0f)
        canvas.scale(screenW, screenH)
        paint.shader = shadeShader
        canvas.drawRect(sceneLeft - EDGE, -EDGE, sceneRight + EDGE, 1f + EDGE, paint)
        canvas.restore()
        paint.shader = null

        // The wake animation starts slightly dimmed.
        if (d > 0f) {
            paint.color = ((WAKE_DIM * d * 255f).roundToInt().coerceIn(0, 255)) shl 24
            canvas.drawRect(0f, 0f, w, h, paint)
        }
    }

    private fun prepare(scene: OrchardScene) {
        if (preparedFor === scene) return
        baseShader = if (scene.baseFromTopRight) {
            LinearGradient(1f, 0f, 0f, 1f, scene.base, scene.baseStops, Shader.TileMode.CLAMP)
        } else {
            LinearGradient(0f, 0f, 1f, 1f, scene.base, scene.baseStops, Shader.TileMode.CLAMP)
        }
        shadeShader = LinearGradient(
            0f,
            0f,
            0f,
            1f,
            intArrayOf(scene.top, scene.top and 0x00FFFFFF, scene.bottom and 0x00FFFFFF, scene.bottom),
            floatArrayOf(0f, 0.3f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
        blobShaders = Array(scene.blobs.size) { i ->
            RadialGradient(0f, 0f, 1f, falloff(scene.blobs[i].color), FALLOFF_STOPS, Shader.TileMode.CLAMP)
        }
        preparedFor = scene
    }

    /** Per blob slot: a slow Lissajous drift (periods 30-60 s) and where it starts when waking. */
    private class Motion(
        val ampX: Float,
        val ampY: Float,
        val periodX: Float,
        val periodY: Float,
        val phase: Float,
        val breathe: Float,
        val wakeX: Float,
        val wakeY: Float,
    )

    companion object {
        /**
         * Horizontal overscan on each side of the screen, in fractions of the screen width: the
         * live wallpaper pans across it with the home screen pages (parallax).
         */
        const val PARALLAX_OVERSCAN = 0.035f

        /**
         * Horizontal shift of the visible window for a wallpaper x offset (0..1, as set by the
         * launcher), in fractions of the screen width: -[PARALLAX_OVERSCAN]..+[PARALLAX_OVERSCAN].
         */
        @JvmStatic
        fun parallaxShift(xOffset: Float): Float =
            (xOffset.coerceIn(0f, 1f) - 0.5f) * 2f * PARALLAX_OVERSCAN

        private const val EDGE = 0.01f
        private const val WAKE_SPREAD = 0.35f
        private const val WAKE_GROW = 0.25f
        private const val WAKE_DIM = 0.32f

        private val MOTIONS = arrayOf(
            Motion(0.060f, 0.040f, 41f, 53f, 0.0f, 0.05f, 0.05f, -0.06f),
            Motion(0.070f, 0.035f, 47f, 37f, 1.7f, 0.04f, -0.07f, 0.02f),
            Motion(0.050f, 0.045f, 59f, 43f, 3.1f, 0.06f, 0.04f, 0.07f),
            Motion(0.065f, 0.040f, 35f, 49f, 4.4f, 0.05f, -0.05f, 0.06f),
            Motion(0.080f, 0.050f, 53f, 31f, 2.3f, 0.08f, 0.02f, -0.04f),
            Motion(0.055f, 0.045f, 45f, 57f, 5.2f, 0.05f, 0.03f, 0.03f),
        )

        private val FALLOFF_STOPS = FloatArray(8) { it / 7f }

        private fun wave(t: Double, period: Float, phase: Float): Float =
            sin(2.0 * PI * t / period + phase).toFloat()

        /**
         * [color] fading out along a smooth (1 - t²)² curve, without a visible edge, like a heavy
         * blur. The colour itself is kept to the end so the fade doesn't turn grey.
         */
        private fun falloff(color: Int): IntArray {
            val alpha = (color ushr 24) and 0xFF
            return IntArray(FALLOFF_STOPS.size) { i ->
                val t = FALLOFF_STOPS[i]
                val k = (1 - t * t) * (1 - t * t)
                (color and 0x00FFFFFF) or ((alpha * k).roundToInt() shl 24)
            }
        }
    }
}
