package app.lawnchair.ios.widgets

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.RemoteViews
import app.lawnchair.ios.IosWallpaperTone
import app.lawnchair.ios.motion.IosMotion
import app.lawnchair.ios.motion.IosProgressSpring
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.ORDERED_BG_EXECUTOR
import com.android.launcher3.util.SimpleBroadcastReceiver
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A Smart Stack ([IosSmartStack]) drawn by the launcher, inside the stack's widget host view on the
 * home screen (LauncherAppWidgetHostView) or in the Today View (TodayWidgetHostView), which then
 * ignore the RemoteViews the provider sends.
 *
 * Each page is the RemoteViews of an Orchard widget, built in the background and applied here
 * (re-applied in place on updates, so clocks keep ticking). A vertical swipe moves the pages with
 * the finger inside the widget's rounded card; on release they settle on a page with the page snap
 * spring ([IosMotion.PAGE_SNAP]), carrying the fling's velocity. The stack wraps around, like the reference design.
 * The page dots show at the trailing edge while it moves.
 *
 * Smart Rotate turns the stack to the widget of the hour when the home screen comes back into view
 * and every 15 minutes, unless the user swiped it recently.
 *
 * Pages are rebuilt when the configuration or the weather data changes ([IosSmartStack.Listener]),
 * on battery, time, date and locale changes, and every 15 minutes (calendar events, forecasts).
 */
@SuppressLint("ViewConstructor")
class IosSmartStackView internal constructor(
    context: Context,
    val appWidgetId: Int,
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val maxFlingVelocity = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    private val flingThreshold = IosMotion.PAGE_FLING_THRESHOLD_DP * density

    private var pages: List<SmartStackPage> = emptyList()
    private var smartRotate = true
    private val pageViews = HashMap<SmartStackPage, View>()
    private val pageLayouts = HashMap<SmartStackPage, Int>()
    private var builtWide: Boolean? = null
    private var loadGeneration = 0
    private var loadedOnce = false
    private var lastLoadTime = 0L
    private var lastBattery: IosBatteryWidgetProvider.BatteryState? = null

    /** Continuous page index; may leave 0 until size while moving (the stack wraps around). */
    private var position = 0f
    private val spring = IosProgressSpring(clamp = false) { setPosition(it) }

    // Touch
    private var tracking = false
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var dragStartPosition = 0f
    private var velocityTracker: VelocityTracker? = null
    private var lastUserScroll = 0L

    // Card clip and page dots
    private val cardRect = RectF()
    private var hasCard = false
    private val clipPath = Path()
    private val cornerRadius = resources.getDimension(R.dimen.ios_widget_corner_radius)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var darkDots = false
    private var dotsAlpha = 0f
    private var dotsAnimator: ValueAnimator? = null
    private val hideDots = Runnable { animateDots(false) }

    private val receiver = SimpleBroadcastReceiver { onBroadcast(it) }
    private var receiverRegistered = false
    private val listener = IosSmartStack.Listener { id ->
        if (id == IosSmartStack.ALL_STACKS || id == appWidgetId) reload(null)
    }
    private val periodicRefresh = object : Runnable {
        override fun run() {
            reload(setOf(SmartStackPage.CALENDAR, SmartStackPage.WEATHER))
            maybeSmartRotate(animate = true)
            postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    init {
        setWillNotDraw(false)
        isFocusable = false
    }

    // region Lifecycle

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        darkDots = IosWallpaperTone.isLight(context)
        IosSmartStack.addListener(listener)
        if (!receiverRegistered) {
            receiverRegistered = true
            receiver.register(
                context.applicationContext,
                Intent.ACTION_BATTERY_CHANGED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_DATE_CHANGED,
                Intent.ACTION_LOCALE_CHANGED,
            )
        }
        removeCallbacks(periodicRefresh)
        postDelayed(periodicRefresh, REFRESH_INTERVAL_MS)
        reload(null)
    }

    override fun onDetachedFromWindow() {
        IosSmartStack.removeListener(listener)
        if (receiverRegistered) {
            receiverRegistered = false
            receiver.unregisterReceiverSafely(context.applicationContext)
        }
        removeCallbacks(periodicRefresh)
        removeCallbacks(hideDots)
        endTouch()
        if (spring.isRunning) {
            spring.cancel()
            onSettled()
        }
        dotsAnimator?.cancel()
        dotsAlpha = 0f
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE || !isAttachedToWindow) return
        // Back on the home screen: fresh data and the widget of the hour, like the reference design.
        if (SystemClock.uptimeMillis() - lastLoadTime > STALE_AFTER_MS) {
            reload(setOf(SmartStackPage.CALENDAR, SmartStackPage.WEATHER, SmartStackPage.BATTERY))
        }
        postDelayed({ maybeSmartRotate(animate = true) }, ROTATE_ON_RETURN_DELAY_MS)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        // Resized between small and medium proportions (or the first layout): other layouts.
        if (builtWide != IosSmartStack.isWide(w, h)) post { reload(null) }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        applyPositions()
    }

    private fun onBroadcast(intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BATTERY_CHANGED -> {
                if (SmartStackPage.BATTERY !in pages) return
                // Fires for voltage / temperature too: only when something visible changed.
                val state = IosBatteryWidgetProvider.BatteryState.fromIntent(intent) ?: return
                if (state == lastBattery) return
                lastBattery = state
                reload(setOf(SmartStackPage.BATTERY))
            }
            else -> reload(null)
        }
    }

    // endregion

    // region Pages

    /** Rebuilds [only] those pages (all of them, and the page list, when null). */
    private fun reload(only: Set<SmartStackPage>?) {
        if (!isAttachedToWindow) return
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return // onSizeChanged reloads once there is a size
        val wide = IosSmartStack.isWide(w, h)
        val full = only == null || builtWide != wide
        val generation = if (full) ++loadGeneration else loadGeneration
        val appContext = context.applicationContext
        ORDERED_BG_EXECUTOR.execute {
            val config = IosSmartStack.config(appContext, appWidgetId)
            val wanted = if (full) config.pages else config.pages.filter { it in only!! }
            val built = wanted.mapNotNull { page ->
                try {
                    page to IosSmartStack.buildPage(appContext, appWidgetId, page, wide)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Couldn't build the ${page.key} page", e)
                    null
                }
            }
            MAIN_EXECUTOR.execute {
                if (isAttachedToWindow && generation == loadGeneration) applyPages(config, wide, built, full)
            }
        }
    }

    private fun applyPages(
        config: SmartStackConfig,
        wide: Boolean,
        built: List<Pair<SmartStackPage, RemoteViews>>,
        full: Boolean,
    ) {
        if (!full && wide != builtWide) return
        lastLoadTime = SystemClock.uptimeMillis()
        val previous = currentPage()
        if (full) {
            // Pages that left the stack go; all of them when the size class changed.
            val keep: Set<SmartStackPage> = if (builtWide == wide) config.pages.toSet() else emptySet()
            pageViews.keys.filter { it !in keep }.forEach(::removePage)
            builtWide = wide
            smartRotate = config.smartRotate
        }
        for ((page, views) in built) applyPage(page, views)
        pages = (if (full) config.pages else pages).filter { pageViews.containsKey(it) }
        if (full) {
            val target = if (!loadedOnce) {
                IosSmartStack.initialPage(config)
            } else {
                previous?.takeIf { it in pages } ?: config.current
            }
            loadedOnce = true
            if (!dragging) {
                spring.cancel()
                position = max(0, target?.let { pages.indexOf(it) } ?: 0).toFloat()
            }
        }
        applyPositions()
        updateDescription()
    }

    private fun applyPage(page: SmartStackPage, views: RemoteViews) {
        val existing = pageViews[page]
        if (existing != null && pageLayouts[page] == views.layoutId) {
            try {
                views.reapply(context, existing)
                return
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't update the ${page.key} page, rebuilding it", e)
            }
        }
        val view = try {
            views.apply(context, this)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't show the ${page.key} page", e)
            return
        }
        existing?.let { removeView(it) }
        addView(view, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        pageViews[page] = view
        pageLayouts[page] = views.layoutId
    }

    private fun removePage(page: SmartStackPage) {
        pageViews.remove(page)?.let { removeView(it) }
        pageLayouts.remove(page)
    }

    private fun currentIndex(): Int {
        val n = pages.size
        if (n == 0) return -1
        return ((position.roundToInt() % n) + n) % n
    }

    private fun currentPage(): SmartStackPage? = pages.getOrNull(currentIndex())

    private fun setPosition(value: Float) {
        position = value
        applyPositions()
    }

    /** Places the pages around [position]: each slides by the card's height, wrapping around. */
    private fun applyPositions() {
        updateCardRect()
        val n = pages.size
        val distance = pageDistance()
        pages.forEachIndexed { index, page ->
            val view = pageViews[page] ?: return@forEachIndexed
            val delta = if (n <= 1) index - position else wrap(index - position, n)
            val visible = abs(delta) < 0.999f
            view.visibility = if (visible) VISIBLE else INVISIBLE
            view.translationY = if (visible) delta * distance else 0f
        }
        // Views of pages being rebuilt (not in the list yet) stay out of sight.
        pageViews.forEach { (page, view) -> if (page !in pages) view.visibility = INVISIBLE }
        invalidate()
    }

    private fun wrap(delta: Float, n: Int): Float {
        var d = delta % n
        if (d < 0f) d += n
        if (d > n / 2f) d -= n
        return d
    }

    private fun pageDistance(): Float =
        (if (hasCard) cardRect.height() else height.toFloat()).coerceAtLeast(1f)

    /** The widget card (@android:id/background) of the pages, in this view's coordinates. */
    private fun updateCardRect() {
        val page = currentPage()?.let { pageViews[it] } ?: pageViews.values.firstOrNull()
        hasCard = page != null && cardBounds(page, cardRect)
    }

    private fun cardBounds(page: View, out: RectF): Boolean {
        val card = page.findViewById<View>(android.R.id.background) ?: return false
        if (card.width <= 0 || card.height <= 0) return false
        var x = 0f
        var y = 0f
        var view: View = card
        while (view !== page) {
            x += view.left
            y += view.top
            view = view.parent as? View ?: return false
        }
        // Layout position only: the page's own translation is the swipe.
        x += page.left
        y += page.top
        out.set(x, y, x + card.width, y + card.height)
        return true
    }

    // endregion

    // region Drawing

    override fun dispatchDraw(canvas: Canvas) {
        if (hasCard && pages.size > 1) {
            // The pages slide inside the card, like the reference design.
            val save = canvas.save()
            clipPath.rewind()
            clipPath.addRoundRect(cardRect, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.clipPath(clipPath)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(save)
        } else {
            super.dispatchDraw(canvas)
        }
        drawDots(canvas)
    }

    private fun drawDots(canvas: Canvas) {
        val n = pages.size
        if (n < 2 || dotsAlpha <= 0f || !hasCard) return
        val radius = IosSmartStack.DOT_RADIUS_DP * density
        val spacing = IosSmartStack.DOT_SPACING_DP * density
        val margin = DOT_MARGIN_DP * density
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        // Next to the card if there's room in the widget's cells, else inside its edge.
        val outside = if (rtl) cardRect.left - margin - radius else cardRect.right + margin + radius
        val fitsOutside = if (rtl) outside - radius >= 0f else outside + radius <= width
        val x = when {
            fitsOutside -> outside
            rtl -> cardRect.left + margin + radius
            else -> cardRect.right - margin - radius
        }
        val color = when {
            !fitsOutside -> context.getColor(R.color.ios_widget_secondary_label) or 0xFF000000.toInt()
            darkDots -> Color.BLACK
            else -> Color.WHITE
        }
        val top = cardRect.centerY() - (n - 1) * spacing / 2f
        // The current dot follows the swipe: the two nearest pages share the highlight.
        val base = floor(position)
        val fraction = position - base
        val lower = ((base.toInt() % n) + n) % n
        val upper = (lower + 1) % n
        for (i in 0 until n) {
            val highlight = when (i) {
                lower -> 1f - fraction
                upper -> fraction
                else -> 0f
            }.let { if (lower == upper) 1f else it }
            val alpha = IosSmartStack.INACTIVE_DOT_ALPHA + (1f - IosSmartStack.INACTIVE_DOT_ALPHA) * highlight
            dotPaint.color = color
            dotPaint.alpha = (255 * alpha * dotsAlpha).roundToInt().coerceIn(0, 255)
            canvas.drawCircle(x, top + i * spacing, radius, dotPaint)
        }
    }

    private fun showDots() {
        removeCallbacks(hideDots)
        animateDots(true)
    }

    private fun scheduleHideDots() {
        removeCallbacks(hideDots)
        postDelayed(hideDots, DOTS_VISIBLE_MS)
    }

    private fun animateDots(show: Boolean) {
        val target = if (show) 1f else 0f
        if (dotsAlpha == target && dotsAnimator == null) return
        dotsAnimator?.cancel()
        dotsAnimator = ValueAnimator.ofFloat(dotsAlpha, target).apply {
            duration = if (show) DOTS_FADE_IN_MS else DOTS_FADE_OUT_MS
            addUpdateListener {
                dotsAlpha = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (dotsAnimator === animation) dotsAnimator = null
                }
            })
            start()
        }
    }

    // endregion

    // region Touch

    private fun canSwipe(): Boolean {
        if (pages.size < 2 || !isAttachedToWindow) return false
        val launcher = runCatching { Launcher.getLauncher(context) }.getOrNull() ?: return true
        // Not while the home screen is being edited (or an item dragged), like the reference design.
        return launcher.isInState(LauncherState.NORMAL) && !launcher.dragController.isDragging
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                beginTracking(ev)
                if (tracking && spring.isRunning) {
                    // Catch the moving stack under the finger.
                    spring.cancel()
                    startDrag()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                if (tracking && !dragging) checkStartDrag(ev)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (!dragging) endTouch()
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!dragging) {
            // A touch no page content took (outside the card): a swipe still turns the stack.
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    beginTracking(ev)
                    return tracking
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(ev)
                    if (tracking) checkStartDrag(ev)
                    if (!dragging) return tracking
                }
                else -> {
                    endTouch()
                    return false
                }
            }
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                // Finger up: the next page comes up from below.
                setPosition(position - (ev.y - lastY) / pageDistance())
                lastY = ev.y
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(ev)
                val velocity = velocityTracker?.let {
                    it.computeCurrentVelocity(1000, maxFlingVelocity)
                    it.yVelocity
                } ?: 0f
                settleAfterDrag(velocity)
                endTouch()
            }
            MotionEvent.ACTION_CANCEL -> {
                settleAfterDrag(0f)
                endTouch()
            }
        }
        return true
    }

    private fun beginTracking(ev: MotionEvent) {
        downX = ev.x
        downY = ev.y
        lastY = ev.y
        dragging = false
        tracking = canSwipe()
        velocityTracker?.recycle()
        velocityTracker = if (tracking) VelocityTracker.obtain().also { it.addMovement(ev) } else null
    }

    private fun checkStartDrag(ev: MotionEvent) {
        val dx = ev.x - downX
        val dy = ev.y - downY
        // Below the launcher's touch slop, so the stack wins over the home screen gestures.
        if (abs(dy) > touchSlop * DRAG_SLOP_FRACTION && abs(dy) > abs(dx) * DRAG_DIRECTION_RATIO) {
            lastY = ev.y
            startDrag()
        } else if (abs(dx) > touchSlop) {
            // A horizontal swipe belongs to the home screen pages.
            tracking = false
        }
    }

    private fun startDrag() {
        dragging = true
        dragStartPosition = position
        parent?.requestDisallowInterceptTouchEvent(true)
        // No widget drag (long press) once the stack moves.
        (parent as? View)?.cancelLongPress()
        showDots()
    }

    private fun endTouch() {
        tracking = false
        dragging = false
        velocityTracker?.recycle()
        velocityTracker = null
    }

    /** [velocity]: of the finger, px/s (negative = up, towards the next page). */
    private fun settleAfterDrag(velocity: Float) {
        if (pages.size < 2) return
        val start = dragStartPosition.roundToInt().toFloat()
        var target = position.roundToInt().toFloat()
        if (abs(velocity) > flingThreshold) {
            target = if (velocity < 0f) floor(position) + 1f else ceil(position) - 1f
        }
        target = target.coerceIn(start - 1f, start + 1f)
        lastUserScroll = SystemClock.uptimeMillis()
        animateTo(target, -velocity / pageDistance())
    }

    private fun animateTo(target: Float, velocity: Float) {
        showDots()
        spring.animate(position, target, velocity, IosMotion.PAGE_SNAP) { onSettled() }
    }

    private fun onSettled() {
        val n = pages.size
        if (n > 0) position = currentIndex().toFloat()
        applyPositions()
        currentPage()?.let { IosSmartStack.setCurrent(context, appWidgetId, it) }
        updateDescription()
        scheduleHideDots()
    }

    // endregion

    // region Smart Rotate

    private fun maybeSmartRotate(animate: Boolean) {
        if (!smartRotate || pages.size < 2 || dragging || tracking || spring.isRunning) return
        if (lastUserScroll != 0L && SystemClock.uptimeMillis() - lastUserScroll < USER_SCROLL_HOLD_MS) return
        val target = IosSmartStack.preferredPage(pages, IosSmartStack.currentHour()) ?: return
        val targetIndex = pages.indexOf(target)
        val current = currentIndex()
        if (targetIndex < 0 || targetIndex == current) return
        if (animate && isShown) {
            // The short way around.
            val n = pages.size
            var delta = targetIndex - current
            if (delta > n / 2) delta -= n else if (delta < -n / 2) delta += n
            position = current.toFloat()
            animateTo((current + delta).toFloat(), 0f)
        } else {
            position = targetIndex.toFloat()
            applyPositions()
            IosSmartStack.setCurrent(context, appWidgetId, target)
            updateDescription()
        }
    }

    // endregion

    // region Accessibility

    private fun updateDescription() {
        val page = currentPage() ?: return
        contentDescription = context.getString(
            R.string.ios_smart_stack_description,
            context.getString(page.labelRes),
            currentIndex() + 1,
            pages.size,
        )
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (pages.size > 1) {
            info.isScrollable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (pages.size > 1 && !spring.isRunning) {
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
                    lastUserScroll = SystemClock.uptimeMillis()
                    animateTo(currentIndex() + 1f, 0f)
                    return true
                }
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                    lastUserScroll = SystemClock.uptimeMillis()
                    animateTo(currentIndex() - 1f, 0f)
                    return true
                }
            }
        }
        return super.performAccessibilityAction(action, arguments)
    }

    // endregion

    companion object {
        private const val TAG = "IosSmartStackView"

        private const val REFRESH_INTERVAL_MS = 15 * 60 * 1000L
        private const val STALE_AFTER_MS = 10 * 60 * 1000L
        private const val ROTATE_ON_RETURN_DELAY_MS = 350L

        /** Smart Rotate leaves the stack alone this long after the user swiped it. */
        private const val USER_SCROLL_HOLD_MS = 30 * 60 * 1000L

        private const val DRAG_SLOP_FRACTION = 0.5f
        private const val DRAG_DIRECTION_RATIO = 1.2f

        private const val DOT_MARGIN_DP = 5f
        private const val DOTS_VISIBLE_MS = 1200L
        private const val DOTS_FADE_IN_MS = 120L
        private const val DOTS_FADE_OUT_MS = 300L

        /** Whether [info] is one of the Smart Stack widgets. */
        @JvmStatic
        fun isSmartStack(context: Context, info: AppWidgetProviderInfo?): Boolean =
            info != null && IosSmartStack.isSmartStackProvider(context, info.provider)

        /**
         * Puts a stack view into [host] (a widget host view, replacing its RemoteViews content)
         * when it shows the Smart Stack [appWidgetId], or takes it out otherwise. Returns the view
         * to keep (the host then ignores the RemoteViews it gets), or null.
         */
        @JvmStatic
        fun attach(
            host: ViewGroup,
            existing: IosSmartStackView?,
            appWidgetId: Int,
            info: AppWidgetProviderInfo?,
        ): IosSmartStackView? {
            if (appWidgetId <= 0 || !isSmartStack(host.context, info)) {
                existing?.let { host.removeView(it) }
                return null
            }
            if (existing != null && existing.appWidgetId == appWidgetId && existing.parent === host) return existing
            host.removeAllViews()
            return IosSmartStackView(host.context, appWidgetId).also {
                host.addView(it, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
    }
}
