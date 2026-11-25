package app.lawnchair.ios.wallpaper

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws [WallpaperMaterial] for a view: the part of the blurred wallpaper that is behind a rect
 * of [host], as a rounded rect, plus a tint on top of it.
 *
 * The view's position on screen is taken from its layout (translations of running animations
 * are ignored), so a view that is animated around carries its material along until it is drawn
 * again at rest.
 */
class WallpaperMaterialPainter(private val host: View) {

    private val materialPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val overlayPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaderMatrix = Matrix()
    private var shader: BitmapShader? = null
    private var shaderBitmap: Bitmap? = null
    private val position = IntArray(2)
    private val rootPosition = IntArray(2)
    private val mapping = FloatArray(4)
    private val displaySize = Point()
    private var displayKey = Long.MIN_VALUE

    /** Whether the wallpaper is ours and its material is ready. */
    val isAvailable: Boolean get() = WallpaperMaterial.snapshot != null

    /**
     * Use the Liquid Glass sample ([WallpaperMaterial.Snapshot.glassBitmap]: lightly blurred,
     * barely saturated) instead of the reference frosted one, when it was rendered.
     */
    var glassSample = false

    /**
     * Draws the material behind [rect] (in [host] coordinates) with [alpha] (0..1). Returns false,
     * without drawing, if there is no material: the caller draws its fallback then.
     */
    fun drawMaterial(canvas: Canvas, rect: RectF, radius: Float, alpha: Float): Boolean {
        if (prepare() == null) return false
        val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
        if (a > 0) {
            materialPaint.alpha = a
            canvas.drawRoundRect(rect, radius, radius, materialPaint)
        }
        return true
    }

    /** Draws a [color] tint over [rect], its alpha multiplied by [alpha] (0..1). */
    fun drawOverlay(canvas: Canvas, rect: RectF, radius: Float, @ColorInt color: Int, alpha: Float) {
        val a = (Color.alpha(color) * alpha.coerceIn(0f, 1f)).roundToInt()
        if (a <= 0) return
        overlayPaint.color = color
        overlayPaint.alpha = a
        canvas.drawRoundRect(rect, radius, radius, overlayPaint)
    }

    /**
     * The material bitmap for [host] and the mapping from [host] pixels to bitmap pixels, for
     * custom shaders (Liquid Glass lensing): `bx = out[0] * x + out[1]`, `by = out[2] * y + out[3]`.
     * Null without material.
     */
    fun sampleMapping(out: FloatArray): Bitmap? {
        val snapshot = prepare() ?: return null
        val sx = mapping[0]
        val sy = mapping[2]
        out[0] = sx
        out[1] = mapping[1] + sx * position[0]
        out[2] = sy
        out[3] = mapping[3] + sy * position[1]
        return sampleBitmap(snapshot)
    }

    /** Average brightness (luma, 0..1) of the material behind [rect], or -1 without material. */
    fun sampleLuma(rect: RectF): Float {
        val snapshot = prepare() ?: return -1f
        val bitmap = sampleBitmap(snapshot)
        var sum = 0f
        var count = 0
        for (i in 0 until LUMA_SAMPLES_X) {
            for (j in 0 until LUMA_SAMPLES_Y) {
                val x = rect.left + rect.width() * (i + 0.5f) / LUMA_SAMPLES_X + position[0]
                val y = rect.top + rect.height() * (j + 0.5f) / LUMA_SAMPLES_Y + position[1]
                val bx = (mapping[0] * x + mapping[1]).toInt().coerceIn(0, bitmap.width - 1)
                val by = (mapping[2] * y + mapping[3]).toInt().coerceIn(0, bitmap.height - 1)
                val c = bitmap.getPixel(bx, by)
                sum += (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
                count++
            }
        }
        return if (count > 0) sum / count else -1f
    }

    /** Points the bitmap shader at the part of the material behind [host]. */
    private fun prepare(): WallpaperMaterial.Snapshot? {
        val snapshot = WallpaperMaterial.snapshot ?: return null
        updateDisplaySize()
        if (displaySize.x <= 0 || displaySize.y <= 0) return null
        WallpaperMaterial.onDisplaySize(displaySize.x, displaySize.y)
        restPositionOnScreen(host, position)
        snapshot.computeMapping(displaySize.x, displaySize.y, WallpaperMaterial.liveXOffset, mapping)
        val sx = mapping[0]
        val sy = mapping[2]
        if (sx <= 0f || sy <= 0f) return null

        val bitmap = sampleBitmap(snapshot)
        var bitmapShader = shader
        if (bitmapShader == null || shaderBitmap !== bitmap) {
            bitmapShader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shader = bitmapShader
            shaderBitmap = bitmap
            materialPaint.shader = bitmapShader
        }
        // bitmap = s * (view + position) + t  =>  view = bitmap / s - t / s - position
        shaderMatrix.setScale(1f / sx, 1f / sy)
        shaderMatrix.postTranslate(-mapping[1] / sx - position[0], -mapping[3] / sy - position[1])
        bitmapShader.setLocalMatrix(shaderMatrix)
        return snapshot
    }

    private fun sampleBitmap(snapshot: WallpaperMaterial.Snapshot): Bitmap =
        if (glassSample) snapshot.glassBitmap ?: snapshot.bitmap else snapshot.bitmap

    private fun updateDisplaySize() {
        val config = host.resources.configuration
        val key = (config.orientation.toLong() shl 48) xor
            (config.screenWidthDp.toLong() shl 32) xor
            (config.screenHeightDp.toLong() shl 16) xor
            config.densityDpi.toLong()
        if (key == displayKey && displaySize.x > 0) return
        displayKey = key
        readDisplaySize(displaySize)
    }

    /** The whole display in its current rotation: the live wallpaper surface has that size. */
    private fun readDisplaySize(out: Point) {
        out.set(0, 0)
        runCatching {
            val windowManager = host.context.getSystemService(WindowManager::class.java) ?: return@runCatching
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = windowManager.maximumWindowMetrics.bounds
                out.set(bounds.width(), bounds.height())
            } else {
                readRealSizeLegacy(windowManager, out)
            }
        }
        if (out.x <= 0 || out.y <= 0) {
            val metrics = host.resources.displayMetrics
            out.set(metrics.widthPixels, metrics.heightPixels)
        }
    }

    @Suppress("DEPRECATION")
    private fun readRealSizeLegacy(windowManager: WindowManager, out: Point) {
        (host.display ?: windowManager.defaultDisplay).getRealSize(out)
    }

    /** Position of [view]'s top-left corner on screen, from the layout only (no transforms). */
    private fun restPositionOnScreen(view: View, out: IntArray) {
        var x = 0
        var y = 0
        var v = view
        while (true) {
            val parent = v.parent as? View ?: break
            x += v.left - parent.scrollX
            y += v.top - parent.scrollY
            v = parent
        }
        // v is the root view now: add the window's position on screen.
        v.getLocationOnScreen(rootPosition)
        out[0] = x + rootPosition[0] - v.left
        out[1] = y + rootPosition[1] - v.top
    }

    companion object {
        private const val LUMA_SAMPLES_X = 5
        private const val LUMA_SAMPLES_Y = 3

        /** The reference design "regular" material tint: ~20% white in Light Mode ... */
        const val DOCK_TINT_LIGHT = 0x33FFFFFF

        /**
         * ... and dark grey (#1C1C1E, 35%) in Dark Mode: darkens mid tones about like 25% black,
         * but lifts near-black backdrops slightly instead of punching a hole into them.
         */
        const val DOCK_TINT_DARK = 0x591C1C1E

        /**
         * Tint for a material with white text on it (the Search pill), from the [luma] of the
         * material behind it: lightens dark backdrops a little like the reference design, darkens bright ones
         * enough for the white label to stay readable.
         */
        @JvmStatic
        @ColorInt
        fun textTint(luma: Float): Int {
            if (luma < 0f) return 0x2EFFFFFF
            // Signed amount: > 0 white, < 0 black.
            val amount = when {
                luma <= 0.35f -> 0.18f
                luma < 0.5f -> 0.18f + (luma - 0.35f) / 0.15f * (-0.10f - 0.18f)
                else -> -(1f - 0.45f / luma).coerceIn(0.10f, 0.40f)
            }
            val alpha = (abs(amount) * 255f).roundToInt().coerceIn(0, 255)
            return if (amount >= 0f) (alpha shl 24) or 0xFFFFFF else alpha shl 24
        }
    }
}

/**
 * The dock background: [WallpaperMaterial] (blurred, saturated wallpaper + reference material tint)
 * when the wallpaper is Orchard's own, otherwise a flat translucent rounded rect in
 * [fallbackColor] (the previous look).
 *
 * The dock opacity preference is applied as an adjustment: at its default the material is drawn
 * as is, lower values fade the whole material out (0 = invisible, like the fallback), higher
 * values strengthen the tint up to a solid colour at 100.
 *
 * @param tintColor tint on top of the material; null for the reference default (white in Light Mode,
 *     black in Dark Mode).
 */
class WallpaperMaterialDrawable(
    private val host: View,
    private val cornerRadius: Float,
    @ColorInt private val fallbackColor: Int,
    @ColorInt private val tintColor: Int?,
    opacityPercent: Int,
    defaultOpacityPercent: Int,
) : Drawable() {

    private val painter = WallpaperMaterialPainter(host)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fallbackColor }
    private val rect = RectF()
    private val materialAlpha: Float
    private val extraTint: Float
    private var drawableAlpha = 255

    init {
        val defaultPercent = defaultOpacityPercent.coerceIn(1, 99)
        val percent = opacityPercent.coerceIn(0, 100)
        materialAlpha = (percent / defaultPercent.toFloat()).coerceIn(0f, 1f)
        extraTint = if (percent > defaultPercent) (percent - defaultPercent) / (100f - defaultPercent) else 0f
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        rect.set(bounds)
        val radius = min(cornerRadius, min(rect.width(), rect.height()) / 2f)
        val alpha = drawableAlpha / 255f
        if (painter.drawMaterial(canvas, rect, radius, materialAlpha * alpha)) {
            val tint = tintColor?.let { ColorUtils.setAlphaComponent(it, CUSTOM_TINT_ALPHA) }
                ?: if (OrchardWallpapers.isSystemDark(host.context)) {
                    WallpaperMaterialPainter.DOCK_TINT_DARK
                } else {
                    WallpaperMaterialPainter.DOCK_TINT_LIGHT
                }
            val base = Color.alpha(tint) / 255f
            val strength = base + (1f - base) * extraTint
            painter.drawOverlay(
                canvas,
                rect,
                radius,
                ColorUtils.setAlphaComponent(tint, (strength * 255f).roundToInt().coerceIn(0, 255)),
                materialAlpha * alpha,
            )
        } else {
            fallbackPaint.alpha = (Color.alpha(fallbackColor) * alpha).roundToInt()
            canvas.drawRoundRect(rect, radius, radius, fallbackPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        if (drawableAlpha == alpha) return
        drawableAlpha = alpha
        invalidateSelf()
    }

    override fun getAlpha(): Int = drawableAlpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fallbackPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getOutline(outline: Outline) {
        val radius = min(cornerRadius, min(bounds.width(), bounds.height()) / 2f)
        outline.setRoundRect(bounds, radius)
        outline.alpha = 0f
    }

    private companion object {
        /** Custom dock colour as the material tint, at the default opacity. */
        const val CUSTOM_TINT_ALPHA = 0x4D
    }
}
