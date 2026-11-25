package app.lawnchair.ios

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.RectF
import android.os.Build
import app.lawnchair.ios.glass.GlassRenderer
import app.lawnchair.ios.glass.GlassStyle
import app.lawnchair.ios.glass.IosGlass
import com.android.launcher3.BubbleTextView
import com.android.launcher3.Utilities
import com.android.launcher3.graphics.IconShape
import kotlin.math.max
import kotlin.math.min

/**
 * The round "-" delete badge shown on an app icon while the home screen is in edit mode,
 * drawn like the reference design: a 22dp translucent, frosted light-gray circle (#E5E5EA at ~80%) with a black
 * minus, centered just inside the top-left corner of the icon (+3dp, +1dp from the corner of the
 * visible shape).
 *
 * There is no real backdrop blur in an overlay drawable, so the "frosted glass" is suggested:
 * a slightly lighter top than bottom, a thin bright rim and a soft shadow, over a translucent
 * fill that lets the icon below show through a little.
 *
 * With Liquid Glass on ([IosGlass]) the circle is clearer glass with the specular rim and inner
 * glow of the other glass surfaces.
 *
 * It is added to the icon view's [android.view.ViewOverlay], so it is drawn as part of the
 * icon view itself and rotates together with the jiggle animation. It ignores its own bounds
 * and positions itself from [BubbleTextView.getIconBounds] on every draw, so it follows
 * layout changes.
 */
class EditModeBadgeDrawable(private val host: BubbleTextView) : Drawable() {

    private val density = host.resources.displayMetrics.density
    private val radius = BADGE_SIZE_DP / 2f * density
    private val iconBounds = Rect()
    private var baseAlpha = 255

    /** Liquid Glass highlights; null with the reference look. */
    private val glass: GlassRenderer? =
        if (IosGlass.isEnabled(host.context)) GlassRenderer(host.context).apply { style = GlassStyle.REGULAR } else null
    private val glassRect = RectF()

    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // The hardware renderer only supports shadows on shapes from P onwards.
            setShadowLayer(1.5f * density, 0f, 0.5f * density, SHADOW_COLOR)
        }
    }

    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = max(1f, 0.5f * density)
        color = RIM_COLOR
    }

    private val minusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.BLACK
        strokeCap = Paint.Cap.ROUND
    }

    // Vertical "frost" gradient, rebuilt only when the badge moves or changes size.
    private var gradientTop = Float.NaN
    private var gradientRadius = Float.NaN
    private var gradientAlpha = -1

    /** Pop-in progress: 0 = hidden, 1 = fully shown (may overshoot slightly). */
    var progress = 1f
        set(value) {
            field = value
            host.invalidate()
        }

    override fun draw(canvas: Canvas) {
        // The drag preview of an icon is rendered into a software Picture
        // (see DragPreviewProvider); keep the badge out of it so the lifted icon
        // shows without it, as in the reference design. On-screen rendering is always hardware.
        if (!canvas.isHardwareAccelerated || progress <= 0f) return
        if (host.width == 0 || host.height == 0) return

        host.getIconBounds(iconBounds)
        if (iconBounds.isEmpty) return
        // Anchor to the visible icon shape rather than the full bitmap square.
        Utilities.scaleRectAboutCenter(
            iconBounds,
            IconShape.INSTANCE.get(host.context).normalizationScale,
        )

        // Icon views are clipped to their bounds by their container, so if there isn't
        // enough room above/left of the icon, nudge the badge inward to keep it whole
        // (and inside the view's tap area).
        val edge = radius + density
        val cx = max(iconBounds.left + OFFSET_X_DP * density, edge)
        val cy = max(iconBounds.top + OFFSET_Y_DP * density, edge)

        val scale = min(1f, progress)
        val r = radius * progress
        val alpha = (baseAlpha * scale).toInt().coerceIn(0, 255)
        updateFrost(cy - r, r, alpha)
        rimPaint.alpha = (Color.alpha(RIM_COLOR) * alpha) / 255
        minusPaint.alpha = alpha
        minusPaint.strokeWidth = MINUS_STROKE_DP * density * scale
        // With round caps the stroke adds half its width at each end.
        val half = (MINUS_WIDTH_DP - MINUS_STROKE_DP) / 2f * density * progress

        // Content is drawn translated by -scroll (TextView may scroll); undo it.
        val save = canvas.save()
        canvas.translate(host.scrollX.toFloat(), host.scrollY.toFloat())
        canvas.drawCircle(cx, cy, r, circlePaint)
        if (glass != null) {
            glassRect.set(cx - r, cy - r, cx + r, cy + r)
            glass.drawHighlights(canvas, glassRect, r, alpha / 255f, 0f, GLASS_EDGE_ALPHA)
        } else {
            canvas.drawCircle(cx, cy, r - rimPaint.strokeWidth / 2f, rimPaint)
        }
        canvas.drawLine(cx - half, cy, cx + half, cy, minusPaint)
        canvas.restoreToCount(save)
    }

    /** Translucent light-gray fill, a touch lighter at the top, faded with [alpha]. */
    private fun updateFrost(top: Float, r: Float, alpha: Int) {
        if (top == gradientTop && r == gradientRadius && alpha == gradientAlpha) return
        gradientTop = top
        gradientRadius = r
        gradientAlpha = alpha
        circlePaint.shader = LinearGradient(
            0f,
            top,
            0f,
            top + 2 * max(r, 1f),
            fade(if (glass != null) GLASS_FILL_TOP_COLOR else FILL_TOP_COLOR, alpha),
            fade(if (glass != null) GLASS_FILL_BOTTOM_COLOR else FILL_BOTTOM_COLOR, alpha),
            Shader.TileMode.CLAMP,
        )
        // The shadow layer follows the paint alpha, which stays opaque with a shader.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            circlePaint.setShadowLayer(1.5f * density, 0f, 0.5f * density, fade(SHADOW_COLOR, alpha))
        }
    }

    private fun fade(color: Int, alpha: Int): Int =
        Color.argb((Color.alpha(color) * alpha) / 255, Color.red(color), Color.green(color), Color.blue(color))

    override fun setAlpha(alpha: Int) {
        baseAlpha = alpha
        host.invalidate()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        circlePaint.colorFilter = colorFilter
        rimPaint.colorFilter = colorFilter
        minusPaint.colorFilter = colorFilter
        host.invalidate()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private const val BADGE_SIZE_DP = 22f
        private const val MINUS_WIDTH_DP = 9f
        private const val MINUS_STROKE_DP = 1.8f

        /** Badge center relative to the top-left corner of the visible icon shape. */
        private const val OFFSET_X_DP = 3f
        private const val OFFSET_Y_DP = 1f

        // The reference design uses the same light frosted circle in light and dark mode: #E5E5EA at ~80%,
        // here a little lighter at the top (#EEEEF2) than at the bottom (#DCDCE2).
        private val FILL_TOP_COLOR = Color.argb(0xD1, 0xEE, 0xEE, 0xF2)
        private val FILL_BOTTOM_COLOR = Color.argb(0xC7, 0xDC, 0xDC, 0xE2)
        private val RIM_COLOR = Color.argb(0x73, 0xFF, 0xFF, 0xFF)

        // Liquid Glass: the same light gray, clearer (~62%); the rim does the rest.
        private val GLASS_FILL_TOP_COLOR = Color.argb(0xA6, 0xF2, 0xF2, 0xF6)
        private val GLASS_FILL_BOTTOM_COLOR = Color.argb(0x99, 0xDE, 0xDE, 0xE4)
        private const val GLASS_EDGE_ALPHA = 0.08f
        private val SHADOW_COLOR = Color.argb(0x33, 0, 0, 0)
    }
}
