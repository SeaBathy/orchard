package app.lawnchair.ios

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import androidx.core.graphics.ColorUtils
import com.android.launcher3.R
import com.android.launcher3.icons.BaseIconFactory
import com.android.launcher3.icons.BitmapInfo
import com.android.launcher3.icons.FastBitmapDrawable
import com.android.launcher3.icons.ShadowGenerator
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * The theme's clock icon: an analog face (white on black, or dark for the dark artwork; the layers
 * of ios_icon_clock, see drawable-night) whose hands show the current time, with an orange second
 * hand like the reference clock. With the Tinted / Clear icon appearances ([IosIconAppearance]) the face
 * and the static hands are baked from the dark artwork and the live hands use the tint colour /
 * white.
 *
 * Launcher3's ClockDrawableWrapper flattens the face with the system icon mask, which does not
 * match Orchard's icon shape, so this draws its own: the face is flattened with the launcher's
 * icon mask ([IosLayeredIconDrawable], which also keeps the Clear glass translucent) and the hands
 * are painted on top every second while the icon is drawn. The persisted (static) bitmap shows
 * 10:10 (ios_icon_fg_clock / ios_icon_fgd_clock).
 */
internal object IosClockIcon {

    /** A hand: length from the centre, tail behind the centre and stroke width. */
    class Hand(val length: Float, val tail: Float, val width: Float)

    // Hand geometry in adaptive icon units (108 x 108 layer, centre 54/54), as in ios_icon_fg_clock.xml.
    val HOUR = Hand(length = 16.2f, tail = 2.16f, width = 3.6f)
    val MINUTE = Hand(length = 25.2f, tail = 2.16f, width = 2.6f)
    val SECOND = Hand(length = 27.4f, tail = 6.1f, width = 1.0f)
    const val CENTER_RADIUS = 2.45f
    const val SECOND_CENTER_RADIUS = 1.65f
    const val PIN_RADIUS = 0.65f
    const val SHADOW_OFFSET = 0.5f

    /** Size of the visible part of an adaptive icon layer, in the same units. */
    const val VISIBLE_SIZE = 72f

    /** Hand colours; the dark artwork (drawable-night) has a dark face with light hands. */
    class Colors(val hand: Int, val accent: Int, val pin: Int, val shadow: Int)

    private val LIGHT = Colors(
        hand = Color.rgb(0x1C, 0x1C, 0x1E),
        accent = Color.rgb(0xFF, 0x95, 0x00),
        pin = Color.WHITE,
        shadow = Color.argb(0x2E, 0, 0, 0),
    )
    private val DARK = Colors(
        hand = Color.rgb(0xF2, 0xF2, 0xF7),
        accent = Color.rgb(0xFF, 0x9F, 0x0A),
        pin = Color.rgb(0x1C, 0x1C, 0x1E),
        shadow = Color.argb(0x2E, 0, 0, 0),
    )

    /**
     * @param res resources with the night mode of the artwork to use (see
     *     [IosIconAppearance.resources]): the adaptive icon resolves to its light or dark
     *     (drawable-night) layers.
     * @param look the icon appearance: Tinted / Clear bake the face and the static hands from the
     *     dark artwork and paint the live hands in the tint colour / white.
     */
    fun create(context: Context, res: Resources, iconDpi: Int, live: Boolean, look: IosIconAppearance.Look): Drawable {
        val night = look.usesDarkArtwork
        val icon = res.getDrawableForDensity(R.drawable.ios_icon_clock, iconDpi, null) as? AdaptiveIconDrawable
        var background: Drawable = icon?.background ?: requireNotNull(
            res.getDrawableForDensity(if (night) R.drawable.ios_icon_bgd_clock else R.drawable.ios_icon_bg_clock, iconDpi, null),
        )
        var foreground: Drawable = icon?.foreground ?: requireNotNull(
            res.getDrawableForDensity(if (night) R.drawable.ios_icon_fgd_clock else R.drawable.ios_icon_fg_clock, iconDpi, null),
        )
        var colors = if (night) DARK else LIGHT
        if (look.needsGlyph) {
            background = IosIconBaker.bakedLayer(
                context,
                IconLayers(background, null, null, GlyphSource.ORCHARD),
                look,
                glyphOnly = false,
            )
            foreground = IosIconBaker.bakedLayer(
                context,
                IconLayers(null, foreground, null, GlyphSource.ORCHARD),
                look,
                glyphOnly = true,
            )
            colors = colorsFor(look)
        }
        val translucent = look.style == IosIconAppearance.Style.CLEAR
        return if (live) {
            LiveClockDrawable(background, foreground, colors, translucent)
        } else {
            IosLayeredIconDrawable(background, foreground, translucent)
        }
    }

    /** Hand colours for the Tinted (tint colour) and Clear (white) appearances. */
    private fun colorsFor(look: IosIconAppearance.Look): Colors = if (look.style == IosIconAppearance.Style.TINTED) {
        Colors(
            hand = look.tintColor,
            accent = ColorUtils.blendARGB(look.tintColor, Color.WHITE, 0.3f),
            pin = look.tileBottomColor,
            shadow = Color.argb(0x2E, 0, 0, 0),
        )
    } else {
        Colors(
            hand = Color.argb(0xF5, 0xFF, 0xFF, 0xFF),
            accent = Color.WHITE,
            pin = if (look.darkGlass) Color.rgb(0x3A, 0x3A, 0x3C) else Color.rgb(0x8E, 0x8E, 0x93),
            shadow = Color.argb(0x26, 0, 0, 0),
        )
    }
}

private class LiveClockDrawable(
    background: Drawable,
    foreground: Drawable,
    private val colors: IosClockIcon.Colors,
    private val translucent: Boolean,
) : IosLayeredIconDrawable(background, foreground, translucent),
    BitmapInfo.Extender {

    override fun getExtendedInfo(
        bitmap: Bitmap,
        color: Int,
        iconFactory: BaseIconFactory,
        normalizationScale: Float,
    ): BitmapInfo {
        val faceLayer = background.constantState?.newDrawable()?.mutate() ?: background
        val face = iconFactory.createScaledBitmap(
            IosLayeredIconDrawable(faceLayer, null, translucent),
            BaseIconFactory.MODE_HARDWARE_WITH_SHADOW,
        )
        val boundsOffset = max(ShadowGenerator.BLUR_FACTOR, (1 - normalizationScale) / 2)
        return LiveClockBitmapInfo(bitmap, color, boundsOffset, face, colors)
    }

    override fun drawForPersistence(canvas: Canvas) {
        draw(canvas)
    }

    override fun getThemedDrawable(context: Context): Drawable = this
}

private class LiveClockBitmapInfo(
    icon: Bitmap,
    color: Int,
    private val boundsOffset: Float,
    private val face: Bitmap,
    private val colors: IosClockIcon.Colors,
) : BitmapInfo(icon, color) {

    override fun newIcon(context: Context, creationFlags: Int): FastBitmapDrawable {
        val drawable = LiveClockIconDrawable(icon, color, boundsOffset, face, colors)
        applyFlags(context, drawable, creationFlags)
        return drawable
    }

    // The face bitmap and the time are runtime state: never write this to the icon database.
    override fun canPersist(): Boolean = false

    override fun clone(): BitmapInfo = copyInternalsTo(LiveClockBitmapInfo(icon, color, boundsOffset, face, colors))
}

private class LiveClockIconDrawable(
    bitmap: Bitmap,
    iconColor: Int,
    private val boundsOffset: Float,
    private val face: Bitmap,
    colors: IosClockIcon.Colors,
) : FastBitmapDrawable(bitmap, iconColor),
    Runnable {

    private val time: Calendar = Calendar.getInstance()
    private val handPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colors.hand
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colors.shadow
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val secondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colors.accent
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.hand }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.accent }
    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.pin }
    private val paints = listOf(handPaint, shadowPaint, secondPaint, dotPaint, accentPaint, pinPaint)
    private val baseAlphas = paints.map { it.alpha }

    override fun drawInternal(canvas: Canvas, bounds: Rect) {
        canvas.drawBitmap(face, null, bounds, mPaint)

        time.timeInMillis = System.currentTimeMillis()
        val hour = time.get(Calendar.HOUR)
        val minute = time.get(Calendar.MINUTE)
        val second = time.get(Calendar.SECOND)
        val unit = bounds.width() * (1 - 2 * boundsOffset) / IosClockIcon.VISIBLE_SIZE
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val hourDegrees = hour * 30f + minute * 0.5f
        val minuteDegrees = minute * 6f + second * 0.1f

        // Soft shadow under the hour and minute hands, as in the static artwork.
        val shadowY = cy + IosClockIcon.SHADOW_OFFSET * unit
        drawHand(canvas, shadowPaint, cx, shadowY, hourDegrees, IosClockIcon.HOUR, unit)
        drawHand(canvas, shadowPaint, cx, shadowY, minuteDegrees, IosClockIcon.MINUTE, unit)

        drawHand(canvas, handPaint, cx, cy, hourDegrees, IosClockIcon.HOUR, unit)
        drawHand(canvas, handPaint, cx, cy, minuteDegrees, IosClockIcon.MINUTE, unit)
        canvas.drawCircle(cx, cy, IosClockIcon.CENTER_RADIUS * unit, dotPaint)

        drawHand(canvas, secondPaint, cx, cy, second * 6f, IosClockIcon.SECOND, unit)
        canvas.drawCircle(cx, cy, IosClockIcon.SECOND_CENTER_RADIUS * unit, accentPaint)
        canvas.drawCircle(cx, cy, IosClockIcon.PIN_RADIUS * unit, pinPaint)

        reschedule()
    }

    private fun drawHand(
        canvas: Canvas,
        paint: Paint,
        cx: Float,
        cy: Float,
        degrees: Float,
        hand: IosClockIcon.Hand,
        unit: Float,
    ) {
        paint.strokeWidth = hand.width * unit
        val save = canvas.save()
        canvas.rotate(degrees, cx, cy)
        canvas.drawLine(cx, cy + hand.tail * unit, cx, cy - hand.length * unit, paint)
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) {
        super.setAlpha(alpha)
        paints.forEachIndexed { i, paint -> paint.alpha = baseAlphas[i] * alpha / 255 }
    }

    override fun updateFilter() {
        super.updateFilter()
        val filter = mPaint.colorFilter
        paints.forEach { it.colorFilter = filter }
    }

    override fun run() {
        invalidateSelf()
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val result = super.setVisible(visible, restart)
        if (visible) reschedule() else unscheduleSelf(this)
        return result
    }

    /**
     * Redraws on the next second boundary. The chain stops by itself when the icon is not drawn
     * (the next tick is only scheduled from [drawInternal]).
     */
    private fun reschedule() {
        if (!isVisible) return
        unscheduleSelf(this)
        val delay = TICK_MS - System.currentTimeMillis() % TICK_MS
        scheduleSelf(this, SystemClock.uptimeMillis() + delay)
    }

    companion object {
        private val TICK_MS = TimeUnit.SECONDS.toMillis(1)
    }
}
