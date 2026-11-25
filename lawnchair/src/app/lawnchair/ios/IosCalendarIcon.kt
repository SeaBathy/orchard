package app.lawnchair.ios

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.TextPaint
import app.lawnchair.icons.CustomAdaptiveIconDrawable
import com.android.launcher3.R
import java.text.SimpleDateFormat
import java.util.Calendar

/**
 * The theme's calendar icon: today's weekday in red above a large, light day of the month, on
 * white (or on the dark icon background for the dark artwork, like the reference dark icons; the
 * Tinted / Clear appearances are baked from that one, see [IosIconTheme.renderIcon]).
 *
 * The icon cache keeps it fresh: the day is part of the package's icon state
 * ([IosIconTheme.getPackageState]), the appearance part of the global one, and
 * LawnchairIconProvider reloads the calendar app's icon when the date changes.
 */
internal object IosCalendarIcon {

    /** @param night the dark artwork (dark background, white day). */
    fun create(context: Context, night: Boolean): CustomAdaptiveIconDrawable {
        val res = context.resources
        val now = Calendar.getInstance()
        val locale = res.configuration.locales[0]
        val weekday = SimpleDateFormat("EEE", locale).format(now.time)
            .replace(".", "")
            .uppercase(locale)
        val day = String.format(locale, "%d", now.get(Calendar.DAY_OF_MONTH))
        val background = runCatching {
            res.getDrawable(if (night) R.drawable.ios_icon_bgd_dark else R.drawable.ios_icon_bg_white, null)
        }.getOrNull() ?: ColorDrawable(if (night) DARK_BACKGROUND else Color.WHITE)
        return CustomAdaptiveIconDrawable(
            background,
            CalendarFaceDrawable(
                weekday,
                day,
                weekdayColor = if (night) WEEKDAY_COLOR_DARK else WEEKDAY_COLOR,
                dayColor = if (night) DAY_COLOR_DARK else DAY_COLOR,
            ),
        )
    }

    private val WEEKDAY_COLOR = Color.rgb(0xFF, 0x3B, 0x30)
    private val WEEKDAY_COLOR_DARK = Color.rgb(0xFF, 0x45, 0x3A)
    private val DAY_COLOR = Color.rgb(0x1C, 0x1C, 0x1E)
    private val DAY_COLOR_DARK = Color.WHITE
    private val DARK_BACKGROUND = Color.rgb(0x1C, 0x1C, 0x1E)
}

/** Foreground layer: text laid out in adaptive icon units (108 x 108 layer, visible 18..90). */
private class CalendarFaceDrawable(
    private val weekday: String,
    private val day: String,
    private val weekdayColor: Int,
    private val dayColor: Int,
) : Drawable() {

    private val weekdayPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = weekdayColor
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.06f
    }
    private val dayPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = dayColor
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        letterSpacing = -0.03f
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val unit = b.width() / 108f
        val cx = b.exactCenterX()

        weekdayPaint.textSize = 9.6f * unit
        fitWidth(weekdayPaint, weekday, 48f * unit)
        canvas.drawText(weekday, cx, b.top + 35.6f * unit, weekdayPaint)

        dayPaint.textSize = 44f * unit
        fitWidth(dayPaint, day, 60f * unit)
        canvas.drawText(day, cx, b.top + 77.4f * unit, dayPaint)
    }

    private fun fitWidth(paint: Paint, text: String, maxWidth: Float) {
        val width = paint.measureText(text)
        if (width > maxWidth) paint.textSize *= maxWidth / width
    }

    override fun setAlpha(alpha: Int) {
        weekdayPaint.alpha = alpha
        dayPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        weekdayPaint.colorFilter = colorFilter
        dayPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getConstantState(): ConstantState = State(weekday, day, weekdayColor, dayColor)

    private class State(
        private val weekday: String,
        private val day: String,
        private val weekdayColor: Int,
        private val dayColor: Int,
    ) : ConstantState() {
        override fun newDrawable(): Drawable = CalendarFaceDrawable(weekday, day, weekdayColor, dayColor)
        override fun getChangingConfigurations(): Int = 0
    }
}
