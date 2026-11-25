package app.lawnchair.ios

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.lifecycleScope
import app.lawnchair.LawnchairLauncher
import app.lawnchair.gestures.handlers.OpenAppSearchGestureHandler
import app.lawnchair.ios.glass.GlassRenderer
import app.lawnchair.ios.glass.GlassStyle
import app.lawnchair.ios.glass.GlassTilt
import app.lawnchair.ios.glass.IosGlass
import app.lawnchair.ios.spotlight.SpotlightView
import app.lawnchair.ios.wallpaper.WallpaperMaterial
import app.lawnchair.ios.wallpaper.WallpaperMaterialPainter
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.Workspace
import com.android.launcher3.config.FeatureFlags
import com.android.launcher3.pageindicators.PageIndicatorDots
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.util.Themes
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * reference style home screen "Search" pill.
 *
 * Replaces the workspace page indicator (see `res/layout/launcher.xml`). While the home screen is
 * at rest it draws a translucent capsule with a magnifier glyph and the word "Search"; tapping it
 * opens Spotlight ([SpotlightView]), like the swipe-down "open app search" gesture. While the
 * user is swiping between pages it cross-fades to the regular page dots drawn by
 * [PageIndicatorDots], and fades back to the pill once scrolling has settled.
 *
 * In edit mode (and spring-loaded drag state) the pill is replaced by the page dots on a capsule,
 * like the reference design' jiggle mode; with a single page nothing is shown.
 *
 * With one of Orchard's own wallpapers the capsule is the real reference material (the blurred,
 * saturated wallpaper behind it, see [WallpaperMaterial]); otherwise a translucent chip.
 *
 * With Liquid Glass on ([IosGlass]) it is a clear glass capsule instead: the lightly blurred
 * wallpaper bent at the rim (Android 13+), a tint and a label colour that follow the brightness
 * behind it (dark label over light wallpapers), and the specular rim, which follows device tilt.
 *
 * With the reference home layout ([com.android.launcher3.DeviceProfile.iosHomeLayout]) the pill is
 * ~76 x 29.5 pt (83 x 32 dp on a 427 dp wide screen) and sits exactly 18.4 pt (20 dp) above the
 * dock: the view positions itself in [setLayoutParams], whatever the workspace asks for.
 *
 * It still is a [PageIndicatorDots], so everything in Launcher3 that talks to the workspace page
 * indicator keeps working; visibility / alpha in the app drawer and overview is driven by the
 * regular workspace state transitions, like for the dots.
 */
class IosSearchPillIndicator @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : PageIndicatorDots(context, attrs, defStyleAttr) {

    private val launcher: Launcher? = runCatching { Launcher.getLauncher(context) }.getOrNull()
    private val workspace: Workspace<*>? get() = launcher?.workspace

    private val density = resources.displayMetrics.density
    private val label: String = resources.getString(R.string.label_search)
    private val darkWallpaperText =
        runCatching { Themes.getAttrBoolean(launcher ?: context, R.attr.isWorkspaceDarkText) }
            .getOrDefault(false) || IosWallpaperTone.isLight(context)

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        // White text always; on light wallpapers (dark workspace text) a white chip would make the
        // label unreadable, so use a dimmed chip there instead (the reference design's material darkens as well).
        color = if (darkWallpaperText) PILL_BG_ON_LIGHT_WALLPAPER else PILL_BG_ON_DARK_WALLPAPER
    }
    private val pillBgBaseAlpha = pillBgPaint.alpha

    /**
     * With Orchard's own wallpaper, the pill (and the edit mode dots capsule) shows the real
     * blurred wallpaper material instead of the flat translucent chip.
     */
    private val material = WallpaperMaterialPainter(this)
    private val materialListener = WallpaperMaterial.Listener { invalidate() }

    /** Liquid Glass capsule renderer; null with the reference material. */
    private val glass: GlassRenderer? =
        if (IosGlass.isEnabled(context)) GlassRenderer(context).apply { style = GlassStyle.REGULAR } else null

    /** Brightness of a non-Orchard wallpaper (glass tint / label colour without a sample). */
    private val glassFallbackLuma = if (glass != null) IosGlass.wallpaperLuma(context) else Float.NaN

    /** Label / glyph colour picked by the last glass background drawn. */
    private var glassContentColor = Color.WHITE
    private val tiltListener = GlassTilt.Listener { invalidate() }
    private var tiltRegistered = false

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        typeface = semiboldTypeface()
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    // ---- pill metrics (see refreshMetrics) ----
    private var textWidth = 0f
    private var textMetrics = textPaint.fontMetrics
    private var glyphSize = dp(GLYPH_SIZE_DP)
    private var glyphGap = dp(GLYPH_GAP_DP)
    private var pillMinWidth = 0f
    private var pillHeight = dp(PILL_HEIGHT_DP)
    private var pillGapAboveDock = dp(PILL_GAP_ABOVE_DOCK_DP)
    private val pillRect = RectF()
    private val touchRect = RectF()

    // ---- page dots (same geometry as PageIndicatorDots draws them) ----
    private val dotRadius = (
        if (FeatureFlags.showDotPagination(context)) {
            resources.getDimension(R.dimen.page_indicator_dot_size_v2)
        } else {
            resources.getDimension(R.dimen.page_indicator_dot_size)
        }
        ) / 2f
    private val dotGap = (if (FeatureFlags.showDotPagination(context)) 4 else 3) * dotRadius
    private val dotsCapsuleRect = RectF()
    private val singleDotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    // ---- mode (pill <-> dots) ----
    private var pageCount = 0
    private var pageScrollActive = false
    private var inEditState = false
    private var lastScrollActivityTime = 0L

    /** 0 = pill fully shown, 1 = dots fully shown. */
    private var dotsProgress = 0f
    private var targetDotsProgress = 0f
    private var modeAnimator: ValueAnimator? = null

    /** 0 = normal home screen, 1 = edit mode (no pill; dots on a capsule). */
    private var editProgress = 0f
    private var targetEditProgress = 0f
    private var editAnimator: ValueAnimator? = null

    // ---- touch ----
    private var touchState = TOUCH_NONE
    private var tapOnDots = false
    private var downX = 0f
    private var downY = 0f
    private var pillPressed = false

    private val settleCheck = object : Runnable {
        override fun run() {
            if (!pageScrollActive) return
            val idle = SystemClock.uptimeMillis() - lastScrollActivityTime
            val ws = workspace
            // Keep the dots while the workspace is still moving or the finger is still down.
            // The idle guard makes sure we never get stuck on the dots if the transition flag
            // is never cleared for some reason.
            val stillMoving = ws != null && ws.isPageInTransition &&
                (ws.isHandlingTouch || idle < MAX_TRANSITION_WAIT_MS)
            when {
                stillMoving -> postDelayed(this, SETTLE_POLL_MS)
                idle < SETTLE_DELAY_MS -> postDelayed(this, SETTLE_DELAY_MS - idle)
                else -> {
                    pageScrollActive = false
                    updateMode(animate = true)
                }
            }
        }
    }

    private val stateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionStart(toState: LauncherState) {
            setInEditState(isEditState(toState))
        }

        override fun onStateTransitionComplete(finalState: LauncherState) {
            setInEditState(isEditState(finalState))
        }
    }

    init {
        material.glassSample = glass != null
        // Same colour Launcher picks for the dots when dot pagination is enabled; set it here too
        // so the dots look right when that preference is off.
        setPaintColor(if (darkWallpaperText) Color.BLACK else Color.WHITE)
        contentDescription = label
        isClickable = true
        refreshMetrics()
    }

    // ---------------------------------------------------------------------------------------------
    // PageIndicator
    // ---------------------------------------------------------------------------------------------

    override fun setScroll(currentScroll: Int, totalScroll: Int) {
        super.setScroll(currentScroll, totalScroll)
        // Workspace calls this from onScrollChanged; only a real page transition (finger swipe,
        // fling or snap) should turn the pill into dots, not layout / binding scroll updates.
        if (workspace?.isPageInTransition == true) {
            onPageScrollActivity()
        }
    }

    override fun setMarkersCount(numMarkers: Int) {
        super.setMarkersCount(numMarkers)
        pageCount = numMarkers
        updateMode(animate = isAttachedToWindow)
    }

    override fun setShouldAutoHide(shouldAutoHide: Boolean) {
        // Visibility of the dots is driven by the pill cross-fade; the dot auto-hide would fade
        // them out while scrolling has not settled yet and leave nothing on screen.
        super.setShouldAutoHide(false)
    }

    private fun onPageScrollActivity() {
        lastScrollActivityTime = SystemClock.uptimeMillis()
        removeCallbacks(settleCheck)
        if (!pageScrollActive) {
            pageScrollActive = true
            updateMode(animate = true)
        }
        postDelayed(settleCheck, SETTLE_POLL_MS)
    }

    private fun setInEditState(editState: Boolean) {
        if (inEditState == editState) return
        inEditState = editState
        // In edit mode a tap on the dots opens the page overview ("Edit Pages").
        contentDescription = if (editState) resources.getString(R.string.ios_pages_edit) else label
        updateMode(animate = true)
        updateEditMode(animate = true)
    }

    /** Some page is hidden ("Edit Pages"): the overview stays reachable from a single page too. */
    private fun hasHiddenPages(): Boolean = launcher?.let { IosHomePages.hasHiddenPages(it) } == true

    /** Edit mode shows the dots capsule with several pages, or one page and hidden ones. */
    private fun showsEditDots(): Boolean = pageCount > 1 || hasHiddenPages()

    private fun updateMode(animate: Boolean) {
        val target = if ((pageCount > 1 && pageScrollActive) || (inEditState && showsEditDots())) 1f else 0f
        if (target == targetDotsProgress && (modeAnimator != null || dotsProgress == target)) return
        targetDotsProgress = target
        if (target > 0f) cancelPillTouch()

        modeAnimator?.cancel()
        modeAnimator = null
        if (!animate || !isAttachedToWindow) {
            dotsProgress = target
            invalidate()
            return
        }
        modeAnimator = ValueAnimator.ofFloat(dotsProgress, target).apply {
            duration = if (target > dotsProgress) TO_DOTS_DURATION_MS else TO_PILL_DURATION_MS
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                dotsProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (modeAnimator === animation) modeAnimator = null
                }
            })
            start()
        }
    }

    /** Fades the pill out (and the dots capsule in) for edit mode, and back. */
    private fun updateEditMode(animate: Boolean) {
        val target = if (inEditState) 1f else 0f
        if (target == targetEditProgress && (editAnimator != null || editProgress == target)) return
        targetEditProgress = target
        if (target > 0f) cancelPillTouch()

        editAnimator?.cancel()
        editAnimator = null
        if (!animate || !isAttachedToWindow) {
            editProgress = target
            invalidate()
            return
        }
        editAnimator = ValueAnimator.ofFloat(editProgress, target).apply {
            duration = if (target > editProgress) TO_DOTS_DURATION_MS else TO_PILL_DURATION_MS
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                editProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (editAnimator === animation) editAnimator = null
                }
            })
            start()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------------------------

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        WallpaperMaterial.addListener(context, materialListener)
        launcher?.stateManager?.let { stateManager ->
            stateManager.addStateListener(stateListener)
            inEditState = isEditState(stateManager.state)
        }
        updateMode(animate = false)
        updateEditMode(animate = false)
    }

    /** Live glass tilt only while shown (also false when the launcher window is hidden). */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        setTiltListening(isVisible && isAttachedToWindow)
    }

    private fun setTiltListening(listen: Boolean) {
        val wanted = listen && glass != null && launcher != null
        if (wanted == tiltRegistered) return
        tiltRegistered = wanted
        if (wanted) GlassTilt.addListener(context, tiltListener) else GlassTilt.removeListener(tiltListener)
    }

    override fun onDetachedFromWindow() {
        setTiltListening(false)
        WallpaperMaterial.removeListener(materialListener)
        launcher?.stateManager?.removeStateListener(stateListener)
        removeCallbacks(settleCheck)
        pageScrollActive = false
        cancelPillTouch()
        modeAnimator?.cancel()
        modeAnimator = null
        dotsProgress = targetDotsProgress
        editAnimator?.cancel()
        editAnimator = null
        editProgress = targetEditProgress
        super.onDetachedFromWindow()
    }

    // ---------------------------------------------------------------------------------------------
    // Layout
    // ---------------------------------------------------------------------------------------------

    /**
     * Workspace places the page indicator right above the hotseat (see
     * `Workspace.setPageIndicatorInset`). With the reference layout, make the view exactly tall enough
     * for the pill plus its touch slop and put the pill [pillGapAboveDock] above the dock top,
     * which is the top of the hotseat view.
     */
    override fun setLayoutParams(params: ViewGroup.LayoutParams?) {
        if (params is FrameLayout.LayoutParams) {
            positionAboveDock(params)
        }
        super.setLayoutParams(params)
    }

    private fun positionAboveDock(lp: FrameLayout.LayoutParams) {
        val grid = launcher?.deviceProfile ?: return
        if (grid.iosHomeLayout == null || grid.isVerticalBarLayout) return
        refreshMetrics()
        val viewHeight = ceil(pillHeight + 2 * dp(TOUCH_EXTRA_DP)).toInt()
        val pillCenterFromBottom = grid.hotseatBarSizePx + pillGapAboveDock + pillHeight / 2f
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT
        lp.height = viewHeight
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.leftMargin = 0
        lp.rightMargin = 0
        lp.bottomMargin = (pillCenterFromBottom - viewHeight / 2f).roundToInt()
    }

    /** Pill / text / glyph sizes, from the reference layout when available. */
    private fun refreshMetrics() {
        val ios = launcher?.deviceProfile?.iosHomeLayout
        textPaint.textSize = ios?.pillTextSizePx
            ?: TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SIZE_SP, resources.displayMetrics)
        glyphSize = ios?.pillGlyphSizePx ?: dp(GLYPH_SIZE_DP)
        glyphPaint.strokeWidth = glyphSize * (GLYPH_STROKE_DP / GLYPH_SIZE_DP)
        glyphGap = glyphSize * (GLYPH_GAP_DP / GLYPH_SIZE_DP)
        textWidth = textPaint.measureText(label)
        textMetrics = textPaint.fontMetrics
        val minHeight = (textMetrics.descent - textMetrics.ascent) + dp(8f)
        pillHeight = max(ios?.pillHeightPx?.toFloat() ?: dp(PILL_HEIGHT_DP), minHeight)
        pillMinWidth = ios?.pillWidthPx?.toFloat() ?: 0f
        pillGapAboveDock = ios?.pillGapAboveDockPx?.toFloat() ?: dp(PILL_GAP_ABOVE_DOCK_DP)
    }

    // ---------------------------------------------------------------------------------------------
    // Measure / draw
    // ---------------------------------------------------------------------------------------------

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Only relevant if someone gives us a wrap_content size; launcher.xml uses fixed sizes.
        var measuredW = measuredWidth
        var measuredH = measuredHeight
        if (View.MeasureSpec.getMode(widthMeasureSpec) != View.MeasureSpec.EXACTLY) {
            measuredW = View.resolveSize(max(measuredW, ceil(pillWidth()).toInt()), widthMeasureSpec)
        }
        if (View.MeasureSpec.getMode(heightMeasureSpec) != View.MeasureSpec.EXACTLY) {
            measuredH = View.resolveSize(max(measuredH, ceil(pillHeight).toInt()), heightMeasureSpec)
        }
        setMeasuredDimension(measuredW, measuredH)
    }

    /**
     * The pill can be a bit taller than the page indicator band and draws past our bounds (the
     * DragLayer does not clip its children). Without this, a view alpha < 1 (state transitions)
     * would render through a bounds-sized offscreen layer and clip the pill.
     */
    override fun hasOverlappingRendering(): Boolean = false

    override fun onDraw(canvas: Canvas) {
        val dots = dotsProgress
        val edit = editProgress
        if (dots > 0f && (pageCount > 1 || (edit > 0f && showsEditDots()))) {
            // reference edit mode shows the page dots on the pill material.
            if (edit > 0f) drawDotsCapsule(canvas, dots * edit)
            if (pageCount <= 1) {
                // One page left visible (the others hidden): PageIndicatorDots draws nothing.
                singleDotPaint.color = if (darkWallpaperText) Color.BLACK else Color.WHITE
                singleDotPaint.alpha = (dots * 255).roundToInt().coerceIn(0, 255)
                canvas.drawCircle(width / 2f, height / 2f, dotRadius, singleDotPaint)
            } else if (dots >= 1f) {
                super.onDraw(canvas)
            } else {
                val save = canvas.saveLayerAlpha(
                    0f,
                    0f,
                    width.toFloat(),
                    height.toFloat(),
                    (dots * 255).roundToInt(),
                )
                super.onDraw(canvas)
                canvas.restoreToCount(save)
            }
        }
        // No search pill in edit mode, only the dots (nothing at all with a single page).
        val pill = (1f - dots) * (1f - edit)
        if (pill > 0f) {
            drawPill(canvas, pill)
        }
    }

    private fun drawDotsCapsule(canvas: Canvas, fraction: Float) {
        val dotsWidth = (pageCount - 1) * dotGap + 2 * dotRadius
        val w = dotsWidth + 2 * max(dp(DOTS_CAPSULE_H_PADDING_DP), pillHeight / 2f - dotRadius)
        val h = pillHeight
        val cx = width / 2f
        val cy = height / 2f
        dotsCapsuleRect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        // The dots are black on light wallpapers (see init): lighten the material for them.
        drawPillBackground(
            canvas,
            dotsCapsuleRect,
            h / 2f,
            fraction,
            pressed = false,
            whiteContent = !darkWallpaperText,
        )
    }

    /**
     * The capsule behind the pill / dots: the blurred wallpaper material, tinted so the content
     * stays readable, or the flat translucent chip when the wallpaper isn't ours.
     * [whiteContent]: the content colour if fixed (page dots); null = white, or picked from the
     * backdrop with Liquid Glass (the label).
     */
    private fun drawPillBackground(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        fraction: Float,
        pressed: Boolean,
        whiteContent: Boolean? = null,
    ) {
        if (glass != null) {
            drawGlassBackground(glass, canvas, rect, radius, fraction, pressed, whiteContent)
            return
        }
        if (material.drawMaterial(canvas, rect, radius, fraction)) {
            val tint = if (whiteContent != false) {
                WallpaperMaterialPainter.textTint(material.sampleLuma(rect))
            } else {
                MATERIAL_DARK_CONTENT_TINT
            }
            material.drawOverlay(canvas, rect, radius, tint, fraction)
            if (pressed) material.drawOverlay(canvas, rect, radius, MATERIAL_PRESSED_TINT, fraction)
        } else {
            pillBgPaint.alpha = (pillBgBaseAlpha * fraction * (if (pressed) PRESSED_ALPHA else 1f)).roundToInt()
            canvas.drawRoundRect(rect, radius, radius, pillBgPaint)
        }
    }

    /**
     * Liquid Glass capsule: wallpaper sample (bent at the rim), a tint that keeps the content
     * readable, then the rim. Picks [glassContentColor] (dark over light backdrops) unless
     * [whiteContentOverride] fixes it (the page dots' colour is fixed).
     */
    private fun drawGlassBackground(
        renderer: GlassRenderer,
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        fraction: Float,
        pressed: Boolean,
        whiteContentOverride: Boolean?,
    ) {
        renderer.dark = IosGlass.isDark(context)
        val sampled = renderer.drawBackdrop(canvas, rect, radius, fraction, material)
        val luma = if (sampled) material.sampleLuma(rect).takeIf { it >= 0f } ?: glassFallbackLuma else glassFallbackLuma
        val darkContent = whiteContentOverride?.not() ?: IosGlass.prefersDarkContent(luma)
        glassContentColor = if (darkContent) IosGlass.LABEL_ON_LIGHT else IosGlass.LABEL_ON_DARK
        var tint = when {
            darkContent -> GLASS_TINT_DARK_CONTENT
            // White content over a mid / bright backdrop: darken a little for contrast.
            luma > GLASS_WHITE_CONTENT_DARKEN_FROM ->
                scaleAlpha(WallpaperMaterialPainter.textTint(luma), GLASS_TEXT_TINT_SCALE)
            else -> renderer.style.tint(renderer.dark, luma)
        }
        if (!sampled) tint = scaleAlpha(tint, GlassRenderer.NO_BACKDROP_TINT_SCALE)
        renderer.drawTint(canvas, rect, radius, tint, fraction)
        // Pressed glass lights up a little instead of dimming.
        if (pressed) renderer.drawTint(canvas, rect, radius, GLASS_PRESSED_TINT, fraction)
        renderer.drawHighlights(
            canvas,
            rect,
            radius,
            fraction,
            if (tiltRegistered) GlassTilt.offsetDegrees else 0f,
            GlassRenderer.edgeAlphaFor(luma),
        )
    }

    private fun scaleAlpha(color: Int, factor: Float): Int =
        (color and 0x00FFFFFF) or ((Color.alpha(color) * factor).roundToInt().coerceIn(0, 255) shl 24)

    private fun drawPill(canvas: Canvas, fraction: Float) {
        computePillRect(pillRect)
        val alphaFactor = fraction * (if (pillPressed) PRESSED_ALPHA else 1f)
        val scale = PILL_MIN_SCALE + (1f - PILL_MIN_SCALE) * fraction

        val save = canvas.save()
        canvas.scale(scale, scale, pillRect.centerX(), pillRect.centerY())

        val radius = pillRect.height() / 2f
        drawPillBackground(canvas, pillRect, radius, fraction, pillPressed)

        var contentAlpha = (255 * alphaFactor).roundToInt()
        if (glass != null) {
            // Glass: no dimming when pressed (the glass lights up), colour from the backdrop.
            textPaint.color = glassContentColor
            glyphPaint.color = glassContentColor
            contentAlpha = (Color.alpha(glassContentColor) * fraction).roundToInt()
        }
        textPaint.alpha = contentAlpha
        glyphPaint.alpha = contentAlpha

        // Glyph + label are centered as a group.
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val contentWidth = glyphSize + glyphGap + textWidth
        val contentLeft = pillRect.centerX() - contentWidth / 2f
        val glyphLeft = if (rtl) contentLeft + contentWidth - glyphSize else contentLeft
        val textLeft = if (rtl) contentLeft else contentLeft + glyphSize + glyphGap
        drawMagnifier(canvas, glyphLeft, pillRect.centerY() - glyphSize / 2f)

        val baseline = pillRect.centerY() - (textMetrics.ascent + textMetrics.descent) / 2f
        canvas.drawText(label, textLeft, baseline, textPaint)

        canvas.restoreToCount(save)
    }

    /** SF Symbols style "magnifyingglass" inside a [glyphSize] square at ([left], [top]). */
    private fun drawMagnifier(canvas: Canvas, left: Float, top: Float) {
        val size = glyphSize
        val stroke = glyphPaint.strokeWidth
        val ringRadius = size * 0.36f
        val cx = left + stroke / 2f + ringRadius
        val cy = top + stroke / 2f + ringRadius
        canvas.drawCircle(cx, cy, ringRadius, glyphPaint)
        val diagonal = ringRadius * 0.7071f
        canvas.drawLine(
            cx + diagonal,
            cy + diagonal,
            left + size - stroke / 2f,
            top + size - stroke / 2f,
            glyphPaint,
        )
    }

    /** reference width (76.4 pt), or wider when the (localized / font scaled) label needs it. */
    private fun pillWidth() =
        max(pillMinWidth, glyphSize + glyphGap + textWidth + 2 * dp(MIN_H_PADDING_DP))

    private fun computePillRect(out: RectF) {
        val w = pillWidth()
        val cx = (paddingLeft + width - paddingRight) / 2f
        val cy = (paddingTop + height - paddingBottom) / 2f
        out.set(cx - w / 2f, cy - pillHeight / 2f, cx + w / 2f, cy + pillHeight / 2f)
    }

    // ---------------------------------------------------------------------------------------------
    // Touch
    // ---------------------------------------------------------------------------------------------

    /**
     * Only touches that start on the pill are consumed. Every event is also fed to the
     * workspace's paging logic (like [com.android.launcher3.Hotseat] does), so a horizontal swipe
     * that starts on the pill still scrolls the home screen; DragLayer touch controllers (swipe
     * up for the app drawer, swipe down for search, ...) can still intercept as usual.
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchState = TOUCH_NONE
                tapOnDots = false
                if (canTapDots()) {
                    // Edit mode: the dots capsule opens the page overview ("Edit Pages").
                    touchRect.set(dotsCapsuleRect)
                    touchRect.inset(-dp(TOUCH_EXTRA_DP), -dp(TOUCH_EXTRA_DP))
                    if (!touchRect.contains(event.x, event.y)) return false
                    tapOnDots = true
                } else {
                    if (!canTapPill()) return false
                    computePillRect(touchRect)
                    touchRect.inset(-dp(TOUCH_EXTRA_DP), -dp(TOUCH_EXTRA_DP))
                    if (!touchRect.contains(event.x, event.y)) return false
                }

                downX = event.x
                downY = event.y
                if (forwardToWorkspace(event, intercept = true)) {
                    touchState = TOUCH_FORWARDING
                } else {
                    touchState = TOUCH_TAP
                    if (!tapOnDots) setPillPressed(true)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> when (touchState) {
                TOUCH_FORWARDING -> forwardToWorkspace(event, intercept = false)
                TOUCH_TAP, TOUCH_TAP_CANCELLED -> {
                    if (forwardToWorkspace(event, intercept = true)) {
                        // The workspace started paging: hand the rest of the gesture to it.
                        touchState = TOUCH_FORWARDING
                        setPillPressed(false)
                    } else if (touchState == TOUCH_TAP &&
                        hypot(event.x - downX, event.y - downY) > touchSlop
                    ) {
                        touchState = TOUCH_TAP_CANCELLED
                        setPillPressed(false)
                    }
                }
            }

            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> when (touchState) {
                TOUCH_FORWARDING -> forwardToWorkspace(event, intercept = false)
                TOUCH_TAP, TOUCH_TAP_CANCELLED -> {
                    touchState = TOUCH_TAP_CANCELLED
                    setPillPressed(false)
                    if (forwardToWorkspace(event, intercept = true)) touchState = TOUCH_FORWARDING
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val isTap = touchState == TOUCH_TAP && event.actionMasked == MotionEvent.ACTION_UP
                when (touchState) {
                    TOUCH_FORWARDING -> forwardToWorkspace(event, intercept = false)
                    TOUCH_TAP, TOUCH_TAP_CANCELLED -> forwardToWorkspace(event, intercept = true)
                }
                if (touchState != TOUCH_NONE) {
                    // The workspace never got this stream through dispatchTouchEvent, so clear
                    // the disallow-intercept flag its paging logic may have set.
                    workspace?.requestDisallowInterceptTouchEvent(false)
                }
                touchState = TOUCH_NONE
                setPillPressed(false)
                if (isTap && (if (tapOnDots) canTapDots() else canTapPill())) {
                    performClick()
                }
            }
        }
        return touchState != TOUCH_NONE
    }

    override fun performClick(): Boolean {
        super.performClick()
        val l = launcher
        if (l != null && canTapDots()) {
            IosHaptics.tick(this)
            IosPageOverview.show(l)
        } else {
            openSearch()
        }
        return true
    }

    /** Edit mode, with the dots capsule shown: a tap opens the page overview. */
    private fun canTapDots(): Boolean {
        val l = launcher ?: return false
        return isAttachedToWindow && isShown && alpha > 0.5f &&
            l.stateManager.state == LauncherState.EDIT_MODE &&
            targetEditProgress == 1f && editProgress > 0.5f &&
            targetDotsProgress == 1f && dotsProgress > 0.5f &&
            showsEditDots() && !dotsCapsuleRect.isEmpty &&
            IosPageOverview.canShow(l)
    }

    /**
     * Opens Spotlight over the home screen (search field focused, keyboard up), like the reference design' Search
     * pill; falls back to the "open app search" gesture action (the App Library search).
     */
    private fun openSearch() {
        val lawnchairLauncher = launcher as? LawnchairLauncher ?: return
        if (lawnchairLauncher.stateManager.state != LauncherState.NORMAL) return
        if (SpotlightView.show(lawnchairLauncher)) return
        lawnchairLauncher.lifecycleScope.launch {
            OpenAppSearchGestureHandler(lawnchairLauncher).onTrigger(lawnchairLauncher)
        }
    }

    private fun canTapPill(): Boolean {
        val l = launcher ?: return false
        return isAttachedToWindow && isShown && alpha > 0.5f &&
            targetDotsProgress == 0f && dotsProgress < 0.5f &&
            targetEditProgress == 0f && editProgress < 0.5f &&
            l.stateManager.state == LauncherState.NORMAL &&
            AbstractFloatingView.getTopOpenView(l) == null
    }

    /**
     * Sends [event] (translated to workspace coordinates) to the workspace's
     * onInterceptTouchEvent / onTouchEvent. Returns the workspace's result.
     */
    private fun forwardToWorkspace(event: MotionEvent, intercept: Boolean): Boolean {
        val ws = workspace ?: return false
        val forwarded = MotionEvent.obtain(event)
        forwarded.offsetLocation(
            left + translationX - ws.left - ws.translationX,
            top + translationY - ws.top - ws.translationY,
        )
        return try {
            if (intercept) ws.onInterceptTouchEvent(forwarded) else ws.onTouchEvent(forwarded)
        } finally {
            forwarded.recycle()
        }
    }

    private fun cancelPillTouch() {
        if (touchState == TOUCH_TAP) touchState = TOUCH_TAP_CANCELLED
        setPillPressed(false)
    }

    private fun setPillPressed(pressed: Boolean) {
        if (pillPressed == pressed) return
        pillPressed = pressed
        invalidate()
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    private fun dp(value: Float) = value * density

    private fun isEditState(state: LauncherState?) =
        state == LauncherState.SPRING_LOADED || state == LauncherState.EDIT_MODE

    /** Inter SemiBold (600), the fork's UI font; falls back to the system sans-serif 600. */
    private fun semiboldTypeface(): Typeface {
        runCatching { ResourcesCompat.getFont(context, R.font.inter_semi_bold) }
            .getOrNull()
            ?.let { return it }
        val base = Typeface.create("sans-serif", Typeface.NORMAL)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(base, 600, false)
        } else {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    }

    companion object {
        // Fallbacks when the reference home layout is not active (e.g. landscape).
        private const val PILL_HEIGHT_DP = 32f
        private const val PILL_GAP_ABOVE_DOCK_DP = 20f
        private const val GLYPH_SIZE_DP = 12f
        private const val TEXT_SIZE_SP = 13f

        // Proportions relative to the glyph size.
        private const val GLYPH_STROKE_DP = 1.7f
        private const val GLYPH_GAP_DP = 5f

        /** Minimum space between the pill edge and its content. */
        private const val MIN_H_PADDING_DP = 10f
        private const val DOTS_CAPSULE_H_PADDING_DP = 10f
        private const val TOUCH_EXTRA_DP = 8f

        /** ~23% white. */
        private const val PILL_BG_ON_DARK_WALLPAPER = 0x3BFFFFFF

        /** ~20% black, used when the wallpaper asks for dark workspace text. */
        private const val PILL_BG_ON_LIGHT_WALLPAPER = 0x33000000

        private const val PRESSED_ALPHA = 0.55f

        /** Pressed state on the material: a little darker instead of more transparent. */
        private const val MATERIAL_PRESSED_TINT = 0x29000000

        /** Material tint behind black content (page dots on light wallpapers). */
        private const val MATERIAL_DARK_CONTENT_TINT = 0x40FFFFFF

        /** Liquid Glass: tint behind dark content, pressed highlight, white content contrast. */
        private const val GLASS_TINT_DARK_CONTENT = 0x4DFFFFFF
        private const val GLASS_PRESSED_TINT = 0x2EFFFFFF
        private const val GLASS_WHITE_CONTENT_DARKEN_FROM = 0.42f
        private const val GLASS_TEXT_TINT_SCALE = 0.75f
        private const val PILL_MIN_SCALE = 0.9f

        private const val TO_DOTS_DURATION_MS = 150L
        private const val TO_PILL_DURATION_MS = 300L
        private const val SETTLE_POLL_MS = 100L
        private const val SETTLE_DELAY_MS = 650L
        private const val MAX_TRANSITION_WAIT_MS = 1500L

        private const val TOUCH_NONE = 0
        private const val TOUCH_TAP = 1
        private const val TOUCH_TAP_CANCELLED = 2
        private const val TOUCH_FORWARDING = 3
    }
}
