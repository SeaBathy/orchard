package app.lawnchair.ios.glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SweepGradient
import android.os.Build
import androidx.annotation.ColorInt
import app.lawnchair.ios.wallpaper.WallpaperMaterialPainter
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Draws Liquid Glass into a [Canvas], in layers (back to front):
 *  1. [drawBackdrop]: the lightly blurred wallpaper sample behind the surface, bent at the rim on
 *     Android 13+ ([GlassLens]); only for surfaces that know what is behind them.
 *  2. [drawTint]: a light, backdrop adaptive tint ([GlassStyle.tint]).
 *  3. [drawHighlights]: a faint dark edge (over light backdrops only), a soft inner glow and the
 *     bright ~1dp specular rim, strongest at the top-left and bottom-right and fading along the
 *     sides. The light direction can be rotated a few degrees ([GlassTilt]).
 *
 * The rim is a stroke with a [SweepGradient] in a space normalised to the surface's aspect ratio,
 * so the bright spots always sit on the corners' diagonals, on a 4:1 dock as on a round badge.
 *
 * Holds paints, a shader and scratch objects: create one per surface (or share one per thread
 * for surfaces drawn one after the other), never per frame. Drawing allocates nothing on the
 * Java heap. Main thread only.
 */
class GlassRenderer(context: Context) {

    private val density = context.resources.displayMetrics.density

    /** How the surface is tinted and lit. */
    var style: GlassStyle = GlassStyle.REGULAR

    /** Dark appearance: dimmer rim, dark tints. */
    var dark: Boolean = false

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimShader = SweepGradient(0f, 0f, RIM_COLORS, RIM_POSITIONS)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        shader = rimShader
    }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.BLACK
    }
    private val rimMatrix = Matrix()
    private val pathMatrix = Matrix()
    private val scaledPath = Path()
    private val strokeRect = RectF()
    private val mapping = FloatArray(4)

    // ---------------------------------------------------------------------------------------------
    // Layers
    // ---------------------------------------------------------------------------------------------

    /**
     * Draws the wallpaper sample of [painter] behind [rect] (in the painter's host coordinates),
     * bent at the rim on Android 13+ when the [style] refracts. Use a painter with
     * [WallpaperMaterialPainter.glassSample] set for the light glass blur.
     *
     * @return false, without drawing, when there is no sample (not one of Orchard's wallpapers):
     *     the caller should then make the tint a bit stronger ([NO_BACKDROP_TINT_SCALE]).
     */
    fun drawBackdrop(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        alpha: Float,
        painter: WallpaperMaterialPainter,
    ): Boolean {
        if (!painter.isAvailable) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && style.refractionDp > 0f &&
            GlassLens.isAvailable
        ) {
            val bitmap = painter.sampleMapping(mapping) ?: return false
            val r = clampRadius(rect, radius)
            val lensWidth = min(style.lensWidthDp * density, min(r, min(rect.width(), rect.height()) / 2f) * 0.95f)
            if (lensWidth >= 1f &&
                GlassLens.draw(
                    canvas,
                    rect,
                    r,
                    bitmap,
                    mapping,
                    alpha,
                    lensWidth,
                    style.refractionDp * density,
                    EDGE_LIGHT,
                )
            ) {
                return true
            }
        }
        return painter.drawMaterial(canvas, rect, radius, alpha)
    }

    /** Fills the rounded rect with [tint], its alpha multiplied by [alpha] (0..1). */
    fun drawTint(canvas: Canvas, rect: RectF, radius: Float, @ColorInt tint: Int, alpha: Float) {
        val a = (Color.alpha(tint) * alpha.coerceIn(0f, 1f)).roundToInt()
        if (a <= 0) return
        fillPaint.color = tint
        fillPaint.alpha = a
        val r = clampRadius(rect, radius)
        canvas.drawRoundRect(rect, r, r, fillPaint)
    }

    /** Fills [path] with [tint], its alpha multiplied by [alpha] (0..1). */
    fun drawTint(canvas: Canvas, path: Path, @ColorInt tint: Int, alpha: Float) {
        val a = (Color.alpha(tint) * alpha.coerceIn(0f, 1f)).roundToInt()
        if (a <= 0) return
        fillPaint.color = tint
        fillPaint.alpha = a
        canvas.drawPath(path, fillPaint)
    }

    /**
     * The signature highlights of a rounded rect: edge definition, inner glow and specular rim.
     *
     * @param alpha overall opacity (0..1), e.g. the view's fade.
     * @param tiltDegrees rotation of the light direction ([GlassTilt.offsetDegrees], or 0).
     * @param edgeAlpha alpha of the faint dark edge ([edgeAlphaFor]); 0 for none.
     */
    fun drawHighlights(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        alpha: Float,
        tiltDegrees: Float,
        edgeAlpha: Float = 0f,
    ) {
        val minSide = min(rect.width(), rect.height())
        if (minSide <= 1f || alpha <= 0f) return
        val r = clampRadius(rect, radius)
        updateRimMatrix(rect, tiltDegrees)
        val rimScale = if (dark) DARK_RIM_SCALE else 1f
        val small = minSide < SMALL_SURFACE_DP * density

        if (edgeAlpha > 0f) {
            edgePaint.alpha = (edgeAlpha * alpha * 255f).roundToInt().coerceIn(0, 255)
            strokeInset(canvas, rect, r, max(1f, EDGE_WIDTH_DP * density), edgePaint)
        }
        // Inner glow: two soft bands of the same light, widest first.
        val glow = style.glow * rimScale * alpha
        if (glow > 0f) {
            rimPaint.alpha = (glow * GLOW_OUTER * 255f).roundToInt().coerceIn(0, 255)
            strokeInset(canvas, rect, r, min(GLOW_OUTER_DP * density, minSide * 0.16f), rimPaint)
            rimPaint.alpha = (glow * GLOW_INNER * 255f).roundToInt().coerceIn(0, 255)
            strokeInset(canvas, rect, r, min(GLOW_INNER_DP * density, minSide * 0.08f), rimPaint)
        }
        rimPaint.alpha = (style.rim * rimScale * alpha * 255f).roundToInt().coerceIn(0, 255)
        val rimWidth = max(1f, (if (small) SMALL_RIM_WIDTH_DP else RIM_WIDTH_DP) * density)
        strokeInset(canvas, rect, r, rimWidth, rimPaint)
    }

    /**
     * Same highlights along an arbitrary closed [path] (icon shapes, the folder reveal), whose
     * bounds are [bounds]. The inner bands are drawn on copies of the path scaled about its
     * center, a close approximation of insetting for convex, symmetric shapes.
     */
    fun drawHighlights(
        canvas: Canvas,
        path: Path,
        bounds: RectF,
        alpha: Float,
        tiltDegrees: Float,
        edgeAlpha: Float = 0f,
    ) {
        val minSide = min(bounds.width(), bounds.height())
        if (minSide <= 1f || alpha <= 0f) return
        updateRimMatrix(bounds, tiltDegrees)
        val rimScale = if (dark) DARK_RIM_SCALE else 1f
        val small = minSide < SMALL_SURFACE_DP * density

        if (edgeAlpha > 0f) {
            edgePaint.alpha = (edgeAlpha * alpha * 255f).roundToInt().coerceIn(0, 255)
            strokeScaled(canvas, path, bounds, max(1f, EDGE_WIDTH_DP * density), edgePaint)
        }
        val glow = style.glow * rimScale * alpha
        if (glow > 0f) {
            rimPaint.alpha = (glow * GLOW_OUTER * 255f).roundToInt().coerceIn(0, 255)
            strokeScaled(canvas, path, bounds, min(GLOW_OUTER_DP * density, minSide * 0.16f), rimPaint)
            rimPaint.alpha = (glow * GLOW_INNER * 255f).roundToInt().coerceIn(0, 255)
            strokeScaled(canvas, path, bounds, min(GLOW_INNER_DP * density, minSide * 0.08f), rimPaint)
        }
        rimPaint.alpha = (style.rim * rimScale * alpha * 255f).roundToInt().coerceIn(0, 255)
        val rimWidth = max(1f, (if (small) SMALL_RIM_WIDTH_DP else RIM_WIDTH_DP) * density)
        strokeScaled(canvas, path, bounds, rimWidth, rimPaint)
    }

    /** Colour filter for the tint layer (Drawable.setColorFilter). */
    fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    /** Stroke of [width] whose outer edge is the rounded rect's edge. */
    private fun strokeInset(canvas: Canvas, rect: RectF, radius: Float, width: Float, paint: Paint) {
        if (width <= 0f) return
        val half = width / 2f
        strokeRect.set(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half)
        if (strokeRect.width() <= 0f || strokeRect.height() <= 0f) return
        val r = max(0f, radius - half)
        paint.strokeWidth = width
        canvas.drawRoundRect(strokeRect, r, r, paint)
    }

    /** Stroke of [width] along [path] scaled so the stroke's outer edge follows the path. */
    private fun strokeScaled(canvas: Canvas, path: Path, bounds: RectF, width: Float, paint: Paint) {
        val w = bounds.width()
        val h = bounds.height()
        if (width <= 0f || w <= width || h <= width) return
        pathMatrix.setScale((w - width) / w, (h - width) / h, bounds.centerX(), bounds.centerY())
        path.transform(pathMatrix, scaledPath)
        paint.strokeWidth = width
        canvas.drawPath(scaledPath, paint)
    }

    /** Light from the top-left corner's diagonal, rotated by [tiltDegrees], in [rect]'s space. */
    private fun updateRimMatrix(rect: RectF, tiltDegrees: Float) {
        rimMatrix.setRotate(tiltDegrees)
        rimMatrix.postScale(max(rect.width() / 2f, 1f), max(rect.height() / 2f, 1f))
        rimMatrix.postTranslate(rect.centerX(), rect.centerY())
        rimShader.setLocalMatrix(rimMatrix)
    }

    private fun clampRadius(rect: RectF, radius: Float): Float =
        radius.coerceIn(0f, min(rect.width(), rect.height()) / 2f)

    companion object {
        /** Tint alpha multiplier for sampling surfaces when no wallpaper sample is available. */
        const val NO_BACKDROP_TINT_SCALE = 1.35f

        /** Lift of the bent band toward white. */
        private const val EDGE_LIGHT = 0.12f

        private const val RIM_WIDTH_DP = 1f
        private const val SMALL_RIM_WIDTH_DP = 0.8f
        private const val SMALL_SURFACE_DP = 30f
        private const val EDGE_WIDTH_DP = 0.6f
        private const val GLOW_OUTER_DP = 7f
        private const val GLOW_INNER_DP = 3f
        private const val GLOW_OUTER = 0.32f
        private const val GLOW_INNER = 0.55f
        private const val DARK_RIM_SCALE = 0.78f

        // Rim light profile around the surface, in degrees (0 = right, clockwise as y points
        // down): a peak toward the top-left (225), a weaker one toward the bottom-right (45),
        // a faint base all around.
        private const val LIGHT_ANGLE = 225.0
        private const val PROFILE_BASE = 0.14
        private const val PROFILE_SECONDARY = 0.6
        private const val PROFILE_SHARPNESS = 4.0
        private const val PROFILE_STEP_DEG = 10

        private val RIM_POSITIONS: FloatArray
        private val RIM_COLORS: IntArray

        init {
            val steps = 360 / PROFILE_STEP_DEG
            RIM_POSITIONS = FloatArray(steps + 1) { it / steps.toFloat() }
            RIM_COLORS = IntArray(steps + 1) { i ->
                val angle = Math.toRadians(i * PROFILE_STEP_DEG - LIGHT_ANGLE)
                val c = cos(angle)
                val a = PROFILE_BASE +
                    (1.0 - PROFILE_BASE) * max(c, 0.0).pow(PROFILE_SHARPNESS) +
                    PROFILE_SECONDARY * max(-c, 0.0).pow(PROFILE_SHARPNESS)
                Color.argb((a.coerceIn(0.0, 1.0) * 255.0).roundToInt(), 255, 255, 255)
            }
        }

        /**
         * Alpha of the faint dark edge for a backdrop of [luma]: only over light backdrops,
         * where the white rim alone would not separate the glass from what's behind.
         */
        @JvmStatic
        fun edgeAlphaFor(luma: Float): Float =
            if (luma.isNaN()) 0f else MAX_EDGE_ALPHA * GlassStyle.smoothstep(0.55f, 0.9f, luma)

        private const val MAX_EDGE_ALPHA = 0.1f
    }
}
