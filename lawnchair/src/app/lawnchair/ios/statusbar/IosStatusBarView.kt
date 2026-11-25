package app.lawnchair.ios.statusbar

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.android.launcher3.Insettable
import com.android.launcher3.InsettableFrameLayout
import com.android.launcher3.R
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The Orchard status bar drawn at the top of the drag layer: the time centered in the left
 * ear, and cellular bars, Wi-Fi and an outlined battery centered in the right ear (see
 * [IosStatusBarLayout]). It is as tall as the (stable) status bar inset and never takes touches.
 *
 * Glyphs are white or black ([darkGlyphs], re-evaluated before every frame while shown) and
 * cross-fade with the system status bar while that one animates in or out (Android 11+).
 *
 * With [leftLabel] (Orchard's lock screen) the left ear shows that text, e.g. the carrier name,
 * instead of the time, like the Orchard lock screen.
 */
@SuppressLint("ViewConstructor")
internal class IosStatusBarView(
    context: Context,
    private val signals: IosStatusBarSignals,
    /** Whether the glyphs should currently be black. */
    private val darkGlyphs: () -> Boolean,
    /** Whether to show the battery percentage inside the battery. */
    private val showBatteryPercent: () -> Boolean,
    /** Text for the left ear instead of the time (empty = nothing there); null = the time. */
    private val leftLabel: (() -> String)? = null,
) : View(context),
    Insettable,
    ViewTreeObserver.OnPreDrawListener {

    private val density = resources.displayMetrics.density
    private val insets = Rect()
    private var barLayout: IosStatusBarLayout? = null

    private val glyphSpacing = resources.getDimension(R.dimen.ios_status_bar_glyph_spacing)
    private val chargingColor = ContextCompat.getColor(context, R.color.ios_status_bar_battery_charging)
    private val lowColor = ContextCompat.getColor(context, R.color.ios_status_bar_battery_low)
    private val saverColor = ContextCompat.getColor(context, R.color.ios_status_bar_battery_saver)

    private val timePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = font(R.font.inter_semi_bold, "sans-serif-medium")
        textSize = resources.getDimension(R.dimen.ios_status_bar_time_text_size)
        fontFeatureSettings = "tnum"
        letterSpacing = -0.015f
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = font(R.font.inter_medium, "sans-serif-medium")
        textSize = resources.getDimension(R.dimen.ios_status_bar_time_text_size)
    }
    private val percentPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = font(R.font.inter_bold, "sans-serif-medium")
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
        // Cuts the digits out of the fill and draws them where the battery is empty.
        xfermode = PorterDuffXfermode(PorterDuff.Mode.XOR)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val wifiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val rect = RectF()
    private val path = Path()
    private val textBounds = Rect()
    private var wifiCornerUnit = 0f

    // region Color and visibility

    private var glyphColor = Color.WHITE
    private var targetDark = false
    private var colorAnimator: ValueAnimator? = null

    private var shownFraction = 0f
    private var shownTarget = false
    private var shownAnimator: ValueAnimator? = null

    /** How much the system status bar currently covers this one (0..1) while it animates. */
    private var systemBarCover = 0f
    private var hasDrawn = false

    // Android 11+ only (null before).
    private var crossFade: SystemBarCrossFade? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
        // Above the drag layer content (folders, App Library, Control Center and their scrims),
        // but below popups (2dp+), the context menu (10dp) and dragged icons (30dp).
        translationZ = density
        outlineProvider = null
        alpha = 0f
        visibility = INVISIBLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setWindowInsetsAnimationCallback(SystemBarCrossFade().also { crossFade = it })
        }
    }

    /** Fades the bar in or out; without [animate] it jumps to the end state. */
    fun setShown(shown: Boolean, animate: Boolean) {
        val target = if (shown) 1f else 0f
        if (shown == shownTarget) {
            // Already there or on the way; only a jump needs handling.
            if (!animate && shownFraction != target) {
                shownAnimator?.cancel()
                shownAnimator = null
                applyShownFraction(target)
            }
            return
        }
        shownTarget = shown
        shownAnimator?.cancel()
        shownAnimator = null
        if (shown) updateTint(animate = false)
        if (!animate || !isAttachedToWindow) {
            applyShownFraction(target)
            return
        }
        shownAnimator = ValueAnimator.ofFloat(shownFraction, target).apply {
            duration = if (shown) FADE_IN_MS else FADE_OUT_MS
            addUpdateListener { applyShownFraction(it.animatedValue as Float) }
            start()
        }
    }

    private fun applyShownFraction(fraction: Float) {
        shownFraction = fraction
        updateAlpha()
    }

    private fun updateAlpha() {
        val value = shownFraction * (1f - systemBarCover)
        alpha = value
        visibility = if (value > 0f) VISIBLE else INVISIBLE
    }

    /** Re-evaluates white vs black glyphs, animating the change unless [animate] is false. */
    fun updateTint(animate: Boolean = true) {
        val dark = darkGlyphs()
        val target = colorFor(dark)
        if (dark == targetDark) {
            // Already there or on the way; only a jump needs handling.
            if (!animate && glyphColor != target) {
                colorAnimator?.cancel()
                colorAnimator = null
                glyphColor = target
                invalidate()
            }
            return
        }
        targetDark = dark
        colorAnimator?.cancel()
        colorAnimator = null
        if (!animate || visibility != VISIBLE || alpha == 0f) {
            glyphColor = target
            invalidate()
            return
        }
        colorAnimator = ValueAnimator.ofArgb(glyphColor, target).apply {
            duration = TINT_MS
            addUpdateListener {
                glyphColor = it.animatedValue as Int
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (colorAnimator === animation) colorAnimator = null
                }
            })
            start()
        }
    }

    private fun colorFor(dark: Boolean) = if (dark) Color.BLACK else Color.WHITE

    override fun onPreDraw(): Boolean {
        // The first frame takes the right color directly (no fade from the default white).
        if (shownTarget) updateTint(animate = hasDrawn)
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        shownAnimator?.cancel()
        colorAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    /**
     * Android 11+: hidden wherever the system status bar is visible in this window (e.g. right
     * after returning from an app, until the launcher gets control of the bar and hides it),
     * and cross-faded with it while it slides in or out, so the two never show at once.
     * (Transient bars revealed by a swipe from the top edge aren't reported to the app.)
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun syncSystemBarCover(insets: WindowInsets?) {
        if (crossFade?.isAnimating == true || insets == null) return
        systemBarCover = if (insets.isVisible(WindowInsets.Type.statusBars())) 1f else 0f
        updateAlpha()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private inner class SystemBarCrossFade :
        WindowInsetsAnimation.Callback(WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE) {

        private var running: WindowInsetsAnimation? = null
        private var fullHeight = 0

        val isAnimating: Boolean get() = running != null

        // Before the end state is applied (onApplyWindowInsets), so that doesn't snap the cover.
        override fun onPrepare(animation: WindowInsetsAnimation) {
            if (animation.typeMask and WindowInsets.Type.statusBars() != 0) running = animation
        }

        override fun onStart(
            animation: WindowInsetsAnimation,
            bounds: WindowInsetsAnimation.Bounds,
        ): WindowInsetsAnimation.Bounds {
            if (animation === running) fullHeight = bounds.upperBound.top
            return bounds
        }

        override fun onProgress(
            insets: WindowInsets,
            runningAnimations: MutableList<WindowInsetsAnimation>,
        ): WindowInsets {
            val animation = running ?: return insets
            if (animation !in runningAnimations) return insets
            val height = max(fullHeight, insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top)
            if (height > 0) {
                systemBarCover = (insets.getInsets(WindowInsets.Type.statusBars()).top / height.toFloat())
                    .coerceIn(0f, 1f)
                updateAlpha()
            }
            return insets
        }

        override fun onEnd(animation: WindowInsetsAnimation) {
            if (animation === running) {
                running = null
                syncSystemBarCover(rootWindowInsets)
            }
        }
    }

    // endregion

    // region Layout

    override fun setInsets(insets: Rect) {
        this.insets.set(insets)
        // Exactly as tall as the stable status bar inset; the drag layer applies the params.
        (layoutParams as? InsettableFrameLayout.LayoutParams)?.let { lp ->
            if (lp.height != insets.top) lp.height = insets.top
        }
        barLayout = null
        requestLayout()
        invalidate()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        // A rotation can move the cutout.
        barLayout = null
        invalidate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) syncSystemBarCover(insets)
        return super.onApplyWindowInsets(insets)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        barLayout = null
    }

    private fun resolveLayout(): IosStatusBarLayout? {
        if (width <= 0 || height <= 0) return null
        return barLayout ?: IosStatusBarLayout.forView(this, width, height, insets).also { barLayout = it }
    }

    // endregion

    // region Drawing

    override fun onDraw(canvas: Canvas) {
        hasDrawn = true
        val bar = resolveLayout() ?: return
        // Glyphs are designed at 1dp per unit for a bar of 24dp or more; shrink for shorter bars.
        val u = density * min(1f, height / (MIN_FULL_SIZE_BAR_DP * density))
        val cy = height / 2f
        drawTime(canvas, bar, cy)
        drawIndicators(canvas, bar, cy, u)
    }

    private fun drawTime(canvas: Canvas, bar: IosStatusBarLayout, cy: Float) {
        val label = leftLabel
        if (label != null) {
            drawLabel(canvas, bar, cy, label())
            return
        }
        val text = signals.timeText
        if (text.isEmpty()) return
        timePaint.color = glyphColor
        val textWidth = timePaint.measureText(text)
        timePaint.getTextBounds(DIGITS, 0, DIGITS.length, textBounds)
        val baseline = cy - textBounds.exactCenterY()
        val maxX = max(bar.leftStart.toFloat(), bar.leftEnd - textWidth)
        val x = (bar.leftCenter - textWidth / 2f).coerceIn(bar.leftStart.toFloat(), maxX)
        canvas.drawText(text, x, baseline, timePaint)
    }

    /** [text] centered in the left ear like the time, shortened with "…" to fit the ear. */
    private fun drawLabel(canvas: Canvas, bar: IosStatusBarLayout, cy: Float, text: String) {
        if (text.isEmpty()) return
        val room = (bar.leftEnd - bar.leftStart).toFloat()
        if (room <= 0f) return
        labelPaint.color = glyphColor
        val shown = TextUtils.ellipsize(text, labelPaint, room, TextUtils.TruncateAt.END).toString()
        if (shown.isEmpty()) return
        val textWidth = labelPaint.measureText(shown)
        labelPaint.getTextBounds(DIGITS, 0, DIGITS.length, textBounds)
        val baseline = cy - textBounds.exactCenterY()
        val maxX = max(bar.leftStart.toFloat(), bar.leftEnd - textWidth)
        val x = (bar.leftCenter - textWidth / 2f).coerceIn(bar.leftStart.toFloat(), maxX)
        canvas.drawText(shown, x, baseline, labelPaint)
    }

    private fun drawIndicators(canvas: Canvas, bar: IosStatusBarLayout, cy: Float, u: Float) {
        val showAirplane = signals.airplaneMode
        val showCellular = !showAirplane && signals.cellularVisible
        val showWifi = signals.wifiConnected
        var total = BATTERY_WIDTH * u
        if (showAirplane) total += AIRPLANE_WIDTH * u + glyphSpacing
        if (showCellular) total += CELL_WIDTH * u + glyphSpacing
        if (showWifi) total += WIFI_WIDTH * u + glyphSpacing

        val maxX = max(bar.rightStart.toFloat(), bar.rightEnd - total)
        var x = (bar.rightCenter - total / 2f).coerceIn(bar.rightStart.toFloat(), maxX)
        if (showAirplane) {
            drawAirplane(canvas, x, cy, u)
            x += AIRPLANE_WIDTH * u + glyphSpacing
        }
        if (showCellular) {
            drawCellular(canvas, x, cy, u, signals.cellularLevel)
            x += CELL_WIDTH * u + glyphSpacing
        }
        if (showWifi) {
            drawWifi(canvas, x, cy, u, signals.wifiLevel)
            x += WIFI_WIDTH * u + glyphSpacing
        }
        drawBattery(canvas, x, cy, u)
    }

    private fun dim(color: Int) = ColorUtils.setAlphaComponent(color, (Color.alpha(color) * DIM_ALPHA).toInt())

    /** Four rounded bars of increasing height, bottom-aligned; unfilled bars are dimmed. */
    private fun drawCellular(canvas: Canvas, left: Float, cy: Float, u: Float, level: Int) {
        val bottom = cy + CELL_HEIGHTS.last() * u / 2f
        val barWidth = CELL_BAR_WIDTH * u
        val radius = CELL_BAR_RADIUS * u
        for (i in CELL_HEIGHTS.indices) {
            fillPaint.color = if (i < level) glyphColor else dim(glyphColor)
            val l = left + i * (barWidth + CELL_BAR_GAP * u)
            rect.set(l, bottom - CELL_HEIGHTS[i] * u, l + barWidth, bottom)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
        }
    }

    /**
     * The reference Wi-Fi fan: an inner wedge and two bands around the same apex (bottom center), all
     * with softly rounded corners. Filled segments from the inside out; the rest is dimmed.
     */
    private fun drawWifi(canvas: Canvas, left: Float, cy: Float, u: Float, level: Int) {
        if (wifiCornerUnit != u) {
            wifiPaint.pathEffect = CornerPathEffect(WIFI_CORNER * u)
            wifiCornerUnit = u
        }
        val apexX = left + WIFI_WIDTH * u / 2f
        val apexY = cy + WIFI_RADIUS * u / 2f
        val band = WIFI_BAND * u
        val gap = WIFI_GAP * u
        val outer = WIFI_RADIUS * u
        // Inner wedge (level 1), middle band (level 2), outer band (level 3).
        val radii = arrayOf(
            0f to outer - 2 * band - 2 * gap,
            outer - 2 * band - gap to outer - band - gap,
            outer - band to outer,
        )
        for ((index, r) in radii.withIndex()) {
            wifiPaint.color = if (index < level) glyphColor else dim(glyphColor)
            sectorPath(apexX, apexY, r.first, r.second)
            canvas.drawPath(path, wifiPaint)
        }
    }

    private fun sectorPath(cx: Float, cy: Float, inner: Float, outer: Float) {
        val start = 270f - WIFI_HALF_ANGLE
        val sweep = 2 * WIFI_HALF_ANGLE
        path.reset()
        rect.set(cx - outer, cy - outer, cx + outer, cy + outer)
        if (inner <= 0f) {
            path.moveTo(cx, cy)
            path.arcTo(rect, start, sweep)
        } else {
            path.arcTo(rect, start, sweep, true)
            val endRad = Math.toRadians((start + sweep).toDouble())
            path.lineTo(cx + inner * cos(endRad).toFloat(), cy + inner * sin(endRad).toFloat())
            rect.set(cx - inner, cy - inner, cx + inner, cy + inner)
            path.arcTo(rect, start + sweep, -sweep)
        }
        path.close()
    }

    /**
     * reference battery: a translucent rounded outline with a nub, filled from the left with the
     * level. Green with a bolt while connected to power, yellow in battery saver, red at 20%
     * or less; optionally the percentage cut out of the fill.
     */
    private fun drawBattery(canvas: Canvas, left: Float, cy: Float, u: Float) {
        val level = signals.batteryLevel
        val charging = signals.batteryCharging
        val bodyWidth = BATTERY_BODY_WIDTH * u
        val bodyHeight = BATTERY_BODY_HEIGHT * u
        val top = cy - bodyHeight / 2f
        val stroke = BATTERY_STROKE * u

        val save = canvas.saveLayer(left - 2 * u, top - 2 * u, left + BATTERY_WIDTH * u + 2 * u, top + bodyHeight + 2 * u, null)

        // Outline and nub, translucent like the reference design.
        outlinePaint.strokeWidth = stroke
        outlinePaint.color = ColorUtils.setAlphaComponent(glyphColor, (Color.alpha(glyphColor) * OUTLINE_ALPHA).toInt())
        rect.set(left + stroke / 2f, top + stroke / 2f, left + bodyWidth - stroke / 2f, top + bodyHeight - stroke / 2f)
        val outerRadius = BATTERY_RADIUS * u
        canvas.drawRoundRect(rect, outerRadius - stroke / 2f, outerRadius - stroke / 2f, outlinePaint)
        fillPaint.color = outlinePaint.color
        val nubLeft = left + bodyWidth + BATTERY_NUB_GAP * u
        val nubHeight = BATTERY_NUB_HEIGHT * u
        rect.set(nubLeft - BATTERY_NUB_WIDTH * u, cy - nubHeight / 2f, nubLeft + BATTERY_NUB_WIDTH * u, cy + nubHeight / 2f)
        canvas.save()
        canvas.clipRect(nubLeft, rect.top, rect.right, rect.bottom)
        canvas.drawRoundRect(rect, BATTERY_NUB_WIDTH * u, BATTERY_NUB_WIDTH * u, fillPaint)
        canvas.restore()

        // Level fill.
        val inset = BATTERY_FILL_INSET * u
        val fillMaxWidth = bodyWidth - 2 * inset
        val fillWidth = if (level <= 0) 0f else max(BATTERY_MIN_FILL * u, fillMaxWidth * level / 100f)
        fillPaint.color = when {
            signals.powerSaveMode -> saverColor
            charging -> chargingColor
            level <= LOW_BATTERY_LEVEL -> lowColor
            else -> glyphColor
        }
        if (fillWidth > 0f) {
            rect.set(left + inset, top + inset, left + inset + fillWidth, top + bodyHeight - inset)
            val fillRadius = BATTERY_FILL_RADIUS * u
            canvas.drawRoundRect(rect, fillRadius, fillRadius, fillPaint)
        }

        val centerX = left + bodyWidth / 2f
        if (showBatteryPercent()) {
            percentPaint.color = glyphColor
            percentPaint.textSize = BATTERY_PERCENT_TEXT * u
            val text = level.toString()
            percentPaint.getTextBounds(DIGITS, 0, DIGITS.length, textBounds)
            canvas.drawText(text, centerX, cy - textBounds.exactCenterY(), percentPaint)
        } else if (charging) {
            boltPath(centerX, cy, u)
            // Knock a thin gap out of the fill around the bolt, then draw the bolt.
            clearPaint.strokeWidth = BOLT_KNOCKOUT * u
            canvas.drawPath(path, clearPaint)
            fillPaint.color = glyphColor
            canvas.drawPath(path, fillPaint)
        }
        canvas.restoreToCount(save)
    }

    private fun boltPath(cx: Float, cy: Float, u: Float) {
        path.reset()
        for (i in BOLT_POINTS.indices step 2) {
            val x = cx + BOLT_POINTS[i] * u
            val y = cy + BOLT_POINTS[i + 1] * u
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    /** Airplane pointing right, shown instead of the signal bars in airplane mode. */
    private fun drawAirplane(canvas: Canvas, left: Float, cy: Float, u: Float) {
        val cx = left + AIRPLANE_WIDTH * u / 2f
        path.reset()
        rect.set(cx - 5.6f * u, cy - 0.9f * u, cx + 6.0f * u, cy + 0.9f * u)
        path.addRoundRect(rect, 0.9f * u, 0.9f * u, Path.Direction.CW)
        for (sign in floatArrayOf(-1f, 1f)) {
            addPolygon(cx, cy, u, sign, AIRPLANE_WING)
            addPolygon(cx, cy, u, sign, AIRPLANE_TAIL)
        }
        fillPaint.color = glyphColor
        canvas.drawPath(path, fillPaint)
    }

    /**
     * Adds a polygon (mirrored vertically when [ySign] is negative), always wound clockwise
     * like the fuselage: with the default non-zero fill rule, an overlap of opposite windings
     * would leave a hole.
     */
    private fun addPolygon(cx: Float, cy: Float, u: Float, ySign: Float, points: FloatArray) {
        val count = points.size / 2
        var area = 0f
        for (i in 0 until count) {
            val j = (i + 1) % count
            area += points[2 * i] * ySign * points[2 * j + 1] - points[2 * j] * ySign * points[2 * i + 1]
        }
        // Positive area = clockwise on screen (y down).
        val reversed = area < 0f
        for (k in 0 until count) {
            val i = if (reversed) count - 1 - k else k
            val x = cx + points[2 * i] * u
            val y = cy + ySign * points[2 * i + 1] * u
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    private fun font(id: Int, fallback: String): Typeface =
        runCatching { ResourcesCompat.getFont(context, id) }.getOrNull()
            ?: Typeface.create(fallback, Typeface.NORMAL)

    // endregion

    companion object {
        private const val FADE_IN_MS = 220L
        private const val FADE_OUT_MS = 150L
        private const val TINT_MS = 250L

        private const val DIGITS = "0123456789"
        private const val MIN_FULL_SIZE_BAR_DP = 24f
        private const val DIM_ALPHA = 0.3f

        // All glyph sizes below are in units of ~1dp (see onDraw).

        // Cellular: 4 bars, 3 wide with 1.6 gaps, like the reference design' 17 x 11pt glyph.
        private val CELL_HEIGHTS = floatArrayOf(4.2f, 6.5f, 8.8f, 11.2f)
        private const val CELL_BAR_WIDTH = 3f
        private const val CELL_BAR_GAP = 1.6f
        private const val CELL_BAR_RADIUS = 1.1f
        private const val CELL_WIDTH = 4 * CELL_BAR_WIDTH + 3 * CELL_BAR_GAP

        // Wi-Fi: 86 degree fan of radius 11 (about 15 x 11).
        private const val WIFI_RADIUS = 11f
        private const val WIFI_HALF_ANGLE = 43f
        private const val WIFI_BAND = 2.25f
        private const val WIFI_GAP = 1.35f
        private const val WIFI_CORNER = 0.9f
        private val WIFI_WIDTH = 2 * WIFI_RADIUS * sin(Math.toRadians(WIFI_HALF_ANGLE.toDouble())).toFloat()

        // Battery: 24.5 x 11.5 body, 1.4 x 4 nub.
        private const val BATTERY_BODY_WIDTH = 24.5f
        private const val BATTERY_BODY_HEIGHT = 11.5f
        private const val BATTERY_RADIUS = 3.6f
        private const val BATTERY_STROKE = 1f
        private const val BATTERY_NUB_GAP = 1f
        private const val BATTERY_NUB_WIDTH = 1.4f
        private const val BATTERY_NUB_HEIGHT = 4f
        private const val BATTERY_FILL_INSET = 2f
        private const val BATTERY_FILL_RADIUS = 1.8f
        private const val BATTERY_MIN_FILL = 1.5f
        private const val BATTERY_PERCENT_TEXT = 9f
        private const val BATTERY_WIDTH = BATTERY_BODY_WIDTH + BATTERY_NUB_GAP + BATTERY_NUB_WIDTH
        private const val OUTLINE_ALPHA = 0.4f
        private const val LOW_BATTERY_LEVEL = 20
        private const val BOLT_KNOCKOUT = 1.8f

        // Lightning bolt, 4.8 x 7.4, centered (its knockout stays inside the outline).
        private val BOLT_POINTS = floatArrayOf(
            0.9f, -3.7f,
            -2.4f, 0.55f,
            -0.2f, 0.55f,
            -0.9f, 3.7f,
            2.4f, -0.55f,
            0.2f, -0.55f,
        )

        // Airplane, about 11.6 x 11.2: a fuselage plus wings and tail (top halves; mirrored).
        private const val AIRPLANE_WIDTH = 12f
        private val AIRPLANE_WING = floatArrayOf(1.6f, -0.6f, -1.4f, -5.6f, -2.9f, -5.6f, -1.2f, -0.6f)
        private val AIRPLANE_TAIL = floatArrayOf(-3.9f, -0.6f, -4.9f, -2.8f, -5.9f, -2.8f, -5.4f, -0.6f)
    }
}
