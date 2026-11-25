package app.lawnchair.ios.tips

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import app.lawnchair.ios.IosHaptics
import app.lawnchair.ios.glass.GlassDrawable
import app.lawnchair.ios.glass.GlassStyle
import app.lawnchair.ios.glass.IosGlass
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.views.BaseDragLayer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The gesture tips ([IosGestureTips]) on the home screen: a frosted (or Liquid Glass) card at the
 * bottom with the tip, "Skip" and "Next" / "Done", and an animated finger drawn where the swipe
 * starts, moving the way it goes.
 *
 * This is a plain child of the drag layer, not a floating view: the launcher's touch controllers
 * (which stand back while a floating view is open) keep working, so every gesture can be tried
 * right away. Only the card takes touches; the rest of this full-screen view lets them through.
 *
 * It polls the launcher a few times per second: it fades out while something else is on screen
 * (Control Center, Spotlight, the App Library, a drag, a dialog...), and once the current tip's
 * gesture has been done ([GestureTip.isPerformed]) it moves on to the next card when the home
 * screen is back.
 */
@SuppressLint("ViewConstructor")
internal class GestureTipsView(
    val launcher: Launcher,
    private val steps: List<GestureTip>,
    startIndex: Int,
    private val listener: Listener,
) : FrameLayout(launcher) {

    interface Listener {
        fun onStepChanged(index: Int)
        fun onFinished()
    }

    private val density = resources.displayMetrics.density
    private val dark = IosGlass.isDark(launcher)
    private val rtl = Utilities.isRtl(resources)

    private val primaryText = if (dark) Color.WHITE else Color.BLACK
    private val secondaryText = if (dark) 0x99EBEBF5.toInt() else 0x993C3C43.toInt()
    private val accent = if (dark) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()

    private var index = startIndex.coerceIn(0, steps.lastIndex)
    private var performed = false
    private var finished = false
    private var shownOnHome = true
    private var windowVisible = true

    private val card = LinearLayout(launcher)
    private val content = LinearLayout(launcher)
    private val counter = TextView(launcher)
    private val title = TextView(launcher)
    private val body = TextView(launcher)
    private val skipButton = TextView(launcher)
    private val nextButton = TextView(launcher)

    // The animated finger: from hintStart to hintEnd, once per cycle.
    private val hintStart = PointF()
    private val hintEnd = PointF()
    private var hintValid = false
    private var hintPhase = STATIC_PHASE
    private var hintAnimator: ValueAnimator? = null
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(TRAIL_WIDTH_DP)
        color = Color.WHITE
    }
    private val fingerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        setShadowLayer(dp(8f), 0f, dp(1f), SHADOW_COLOR)
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = RING_COLOR
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || finished) return
            update()
            postDelayed(this, POLL_MS)
        }
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
        // Only the card is read out; this full-screen view is just a canvas for the finger.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        buildCard()
        addView(
            card,
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL),
        )
        bind()
    }

    /** Adds this view on top of the home screen, with the card sliding in. */
    fun attach() {
        val dragLayer = launcher.dragLayer ?: return
        val lp = BaseDragLayer.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            .apply { ignoreInsets = true }
        dragLayer.addView(this, lp)
        card.alpha = 0f
        card.translationY = dp(ENTER_OFFSET_DP)
        card.animate().alpha(1f).translationY(0f).setDuration(ENTER_MS)
            .setInterpolator(DecelerateInterpolator(2f)).start()
        announceTip()
    }

    // region Card

    private fun buildCard() {
        val radius = dp(CARD_RADIUS_DP)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dpi(20f), dpi(18f), dpi(20f), dpi(12f))
        card.background = cardBackground(radius)
        card.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
                outline.alpha = CARD_SHADOW_ALPHA
            }
        }
        card.clipToOutline = true
        card.elevation = dp(CARD_ELEVATION_DP)
        // Swallows touches on the card so they don't reach the home screen below.
        card.isClickable = true
        card.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO

        content.orientation = LinearLayout.VERTICAL
        val header = LinearLayout(launcher).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bulb = ImageView(launcher).apply {
            setImageResource(R.drawable.ios_tips_glyph_bulb)
            background = GradientDrawable().apply {
                cornerRadius = dp(7f)
                setColor(BULB_TILE_COLOR)
            }
            val pad = dpi(5f)
            setPadding(pad, pad, pad, pad)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        header.addView(bulb, LinearLayout.LayoutParams(dpi(30f), dpi(30f)))
        counter.apply {
            setTextColor(secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = font(R.font.inter_regular, Typeface.DEFAULT)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(
            counter,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dpi(10f) },
        )
        content.addView(header)

        title.apply {
            setTextColor(primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            typeface = font(R.font.inter_semi_bold, Typeface.create("sans-serif-medium", Typeface.NORMAL))
        }
        content.addView(
            title,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dpi(12f) },
        )
        body.apply {
            setTextColor(primaryText)
            alpha = 0.88f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = font(R.font.inter_regular, Typeface.DEFAULT)
            setLineSpacing(dp(3f), 1f)
        }
        content.addView(
            body,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dpi(6f) },
        )
        card.addView(content)

        val buttons = LinearLayout(launcher).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        skipButton.apply {
            setText(R.string.ios_tips_skip)
            setTextColor(secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = font(R.font.inter_regular, Typeface.DEFAULT)
            gravity = Gravity.CENTER
            minHeight = dpi(48f)
            setPadding(dpi(12f), 0, dpi(12f), 0)
            background = RippleDrawable(ColorStateList.valueOf(RIPPLE_COLOR), null, roundedMask(dp(12f)))
            setOnClickListener {
                IosHaptics.tick(it)
                finish()
            }
        }
        buttons.addView(
            skipButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                // Lines the label up with the text above.
                .apply { marginStart = -dpi(12f) },
        )
        buttons.addView(View(launcher), LinearLayout.LayoutParams(0, 1, 1f))
        nextButton.apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = font(R.font.inter_semi_bold, Typeface.create("sans-serif-medium", Typeface.NORMAL))
            gravity = Gravity.CENTER
            minWidth = dpi(104f)
            setPadding(dpi(24f), 0, dpi(24f), 0)
            val capsule = GradientDrawable().apply {
                cornerRadius = dp(24f)
                setColor(accent)
            }
            background = RippleDrawable(ColorStateList.valueOf(NEXT_RIPPLE_COLOR), capsule, null)
            setOnClickListener {
                IosHaptics.tick(it)
                next()
            }
        }
        buttons.addView(
            nextButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dpi(48f)),
        )
        card.addView(
            buttons,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dpi(14f) },
        )
    }

    /** Liquid Glass (made a lot more opaque, for legibility over any wallpaper) or frosted. */
    private fun cardBackground(radius: Float): Drawable =
        if (IosGlass.isEnabled(launcher)) {
            GlassDrawable(launcher, radius, GlassStyle.MENU, card).apply { tintBoost = GLASS_TINT_BOOST }
        } else {
            GradientDrawable().apply {
                cornerRadius = radius
                setColor(if (dark) FROSTED_DARK else FROSTED_LIGHT)
            }
        }

    private fun roundedMask(radius: Float) = GradientDrawable().apply {
        cornerRadius = radius
        setColor(Color.WHITE)
    }

    private fun font(res: Int, fallback: Typeface): Typeface =
        runCatching { ResourcesCompat.getFont(launcher, res) }.getOrNull() ?: fallback

    /** Shows the current card's texts and restarts the finger. */
    private fun bind() {
        val tip = steps[index]
        counter.text = resources.getString(R.string.ios_tips_counter, index + 1, steps.size)
        title.setText(tip.titleRes)
        body.setText(tip.textRes)
        nextButton.setText(if (index >= steps.lastIndex) R.string.ios_tips_done else R.string.ios_tips_next)
        performed = false
        updateHint()
        hintAnimator?.let { if (it.isStarted) it.currentPlayTime = 0L }
        invalidate()
    }

    private fun announceTip() {
        announceForAccessibility("${counter.text}. ${title.text}. ${body.text}")
    }

    private fun next() {
        if (finished) return
        if (index >= steps.lastIndex) {
            finish()
        } else {
            goTo(index + 1)
        }
    }

    private fun goTo(newIndex: Int) {
        index = newIndex.coerceIn(0, steps.lastIndex)
        listener.onStepChanged(index)
        content.animate().cancel()
        content.animate().alpha(0f).setDuration(CROSSFADE_OUT_MS).withEndAction {
            bind()
            announceTip()
            content.animate().alpha(1f).setDuration(CROSSFADE_IN_MS).start()
        }.start()
    }

    /** Done or skipped: the card slides away and this view goes. */
    private fun finish() {
        if (finished) return
        finished = true
        removeCallbacks(poll)
        hintAnimator?.cancel()
        hintAnimator = null
        listener.onFinished()
        animate().cancel()
        card.animate().translationY(dp(ENTER_OFFSET_DP)).setDuration(EXIT_MS).start()
        animate().alpha(0f).setDuration(EXIT_MS).withEndAction {
            (parent as? ViewGroup)?.removeView(this)
        }.start()
    }

    // endregion

    // region Watching the launcher

    private fun update() {
        val top = AbstractFloatingView.getTopOpenView(launcher)
        if (!performed && steps[index].isPerformed(launcher, top)) performed = true
        val idle = top == null &&
            launcher.isInState(LauncherState.NORMAL) &&
            !launcher.dragController.isDragging &&
            !launcher.isWorkspaceLoading &&
            launcher.hasWindowFocus()
        if (idle && performed) {
            // Back on the home screen after doing it: next card (or done after the last one).
            performed = false
            IosHaptics.tick(this)
            if (index >= steps.lastIndex) {
                finish()
                return
            }
            goTo(index + 1)
        }
        setShownOnHome(idle)
    }

    private fun setShownOnHome(show: Boolean) {
        if (show == shownOnHome) return
        shownOnHome = show
        animate().cancel()
        if (show) {
            visibility = VISIBLE
            animate().alpha(1f).setDuration(FADE_IN_MS).start()
            updateHintAnimation()
        } else {
            animate().alpha(0f).setDuration(FADE_OUT_MS).withEndAction {
                if (!shownOnHome && !finished) visibility = INVISIBLE
            }.start()
            updateHintAnimation()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(poll)
        postDelayed(poll, POLL_MS)
        updateHintAnimation()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(poll)
        hintAnimator?.cancel()
        hintAnimator = null
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        // Nothing to animate or watch while the launcher isn't on screen.
        windowVisible = visibility == VISIBLE
        removeCallbacks(poll)
        if (windowVisible && isAttachedToWindow && !finished) postDelayed(poll, POLL_MS)
        updateHintAnimation()
    }

    // endregion

    // region Layout and the finger

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val insets = launcher.dragLayer?.insets ?: Rect()
        val margin = dpi(CARD_MARGIN_DP)
        (card.layoutParams as LayoutParams).apply {
            this.width = min(width - insets.left - insets.right - 2 * margin, dpi(CARD_MAX_WIDTH_DP)).coerceAtLeast(0)
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            // FrameLayout shifts a centered child by (left - right) margin: center between the insets.
            val shift = (insets.left - insets.right) / 2
            leftMargin = max(0, shift)
            rightMargin = max(0, -shift)
            // Above the Dock, so its apps stay visible and tappable while a tip shows.
            val height = MeasureSpec.getSize(heightMeasureSpec)
            val dockTop = launcher.hotseat?.takeIf { it.isLaidOut && it.height > 0 && it.parent === parent }?.top
            bottomMargin = if (dockTop != null && height > dockTop) {
                max(insets.bottom + margin, height - dockTop + margin)
            } else {
                insets.bottom + margin
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateHint()
    }

    /** Where the finger starts and ends for the current card, in this view's coordinates. */
    private fun updateHint() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) {
            hintValid = false
            return
        }
        val insets = launcher.dragLayer?.insets ?: Rect()
        // Just below the status bar, inside the top band (HomeGestureZones: status bar + 24dp):
        // a swipe that starts ON the hidden status bar may be taken by Android itself.
        val topStart = insets.top + dp(10f)
        when (steps[index]) {
            // Top-right third / the rest of the top: the same zones as the launcher's swipe handling.
            GestureTip.CONTROL_CENTER -> setHint(w * 0.84f, topStart, w * 0.84f, topStart + dp(110f))
            GestureTip.NOTIFICATIONS -> setHint(w * 0.3f, topStart, w * 0.3f, topStart + dp(110f))
            // Below the top band, where a swipe down opens search.
            GestureTip.SEARCH -> {
                val y = max(h * 0.34f, topStart + dp(40f))
                setHint(w / 2f, y, w / 2f, y + dp(130f))
            }
            GestureTip.TODAY -> {
                val y = h * 0.42f
                val travel = min(dp(170f), w * 0.5f)
                if (rtl) setHint(w * 0.86f, y, w * 0.86f - travel, y) else setHint(w * 0.14f, y, w * 0.14f + travel, y)
            }
            GestureTip.APP_LIBRARY -> {
                val cardTop = if (card.height > 0) card.top.toFloat() else h * 0.7f
                val y = max(cardTop - dp(36f), h * 0.45f)
                setHint(w / 2f, y, w / 2f, y - min(dp(150f), y - insets.top - dp(40f)).coerceAtLeast(dp(60f)))
            }
        }
        hintValid = true
    }

    private fun setHint(startX: Float, startY: Float, endX: Float, endY: Float) {
        hintStart.set(startX, startY)
        hintEnd.set(endX, endY)
    }

    private fun updateHintAnimation() {
        val run = isAttachedToWindow && windowVisible && shownOnHome && !finished &&
            ValueAnimator.areAnimatorsEnabled()
        if (!run) {
            hintAnimator?.cancel()
            hintAnimator = null
            // A still picture of the gesture when animations are off.
            hintPhase = STATIC_PHASE
            invalidate()
            return
        }
        if (hintAnimator != null) return
        hintAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = HINT_CYCLE_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                hintPhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!hintValid || finished) return
        val t = hintPhase
        // Touch down (finger appears, pressing in), slide along the swipe, lift off, pause.
        val appear = (t / APPEAR_END).coerceIn(0f, 1f)
        val move = smoothstep(((t - APPEAR_END) / (MOVE_END - APPEAR_END)).coerceIn(0f, 1f))
        val alpha = when {
            t < APPEAR_END -> appear
            t < MOVE_END -> 1f
            t < FADE_END -> 1f - (t - MOVE_END) / (FADE_END - MOVE_END)
            else -> 0f
        }
        if (alpha <= 0f) return
        val x = hintStart.x + (hintEnd.x - hintStart.x) * move
        val y = hintStart.y + (hintEnd.y - hintStart.y) * move
        if (move > 0f) {
            trailPaint.alpha = (alpha * TRAIL_ALPHA).roundToInt()
            canvas.drawLine(hintStart.x, hintStart.y, x, y, trailPaint)
        }
        val radius = dp(FINGER_RADIUS_DP) * (1f + 0.25f * (1f - appear))
        fingerPaint.alpha = (alpha * FINGER_ALPHA).roundToInt()
        canvas.drawCircle(x, y, radius, fingerPaint)
        ringPaint.alpha = (alpha * Color.alpha(RING_COLOR)).roundToInt()
        canvas.drawCircle(x, y, radius, ringPaint)
    }

    private fun smoothstep(v: Float): Float = v * v * (3f - 2f * v)

    // endregion

    private fun dp(value: Float): Float = value * density

    private fun dpi(value: Float): Int = (value * density).roundToInt()

    companion object {
        private const val POLL_MS = 250L
        private const val ENTER_MS = 360L
        private const val EXIT_MS = 220L
        private const val FADE_IN_MS = 220L
        private const val FADE_OUT_MS = 120L
        private const val CROSSFADE_OUT_MS = 120L
        private const val CROSSFADE_IN_MS = 200L
        private const val ENTER_OFFSET_DP = 48f

        private const val CARD_RADIUS_DP = 24f
        private const val CARD_MARGIN_DP = 12f
        private const val CARD_MAX_WIDTH_DP = 440f
        private const val CARD_ELEVATION_DP = 14f
        private const val CARD_SHADOW_ALPHA = 0.3f
        private const val GLASS_TINT_BOOST = 0.75f
        private const val FROSTED_LIGHT = 0xF7F9F9F9.toInt()
        private const val FROSTED_DARK = 0xF52C2C2E.toInt()
        private const val BULB_TILE_COLOR = 0xFFFFCC00.toInt()
        private const val RIPPLE_COLOR = 0x1F808080
        private const val NEXT_RIPPLE_COLOR = 0x33FFFFFF

        private const val HINT_CYCLE_MS = 1_700L
        private const val APPEAR_END = 0.14f
        private const val MOVE_END = 0.72f
        private const val FADE_END = 0.9f

        /** The still picture (animations off): the finger halfway, with its trail. */
        private const val STATIC_PHASE = 0.43f
        private const val FINGER_RADIUS_DP = 21f
        private const val FINGER_ALPHA = 240
        private const val TRAIL_WIDTH_DP = 10f
        private const val TRAIL_ALPHA = 120
        private const val SHADOW_COLOR = 0x59000000
        private const val RING_COLOR = 0x33000000
    }
}
