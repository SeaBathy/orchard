package app.lawnchair.ios.today

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.MessageQueue
import android.os.Process
import android.os.UserHandle
import android.util.Log
import android.util.SizeF
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.lifecycle.lifecycleScope
import app.lawnchair.LawnchairLauncher
import app.lawnchair.gestures.handlers.OpenAppSearchGestureHandler
import app.lawnchair.ios.HomeBlur
import app.lawnchair.ios.motion.IosMotion
import app.lawnchair.ios.motion.IosProgressSpring
import app.lawnchair.ios.widgets.IosBatteryWidgetProvider
import app.lawnchair.ios.widgets.IosCalendarWidgetProvider
import app.lawnchair.ios.widgets.IosDigitalClockWidgetProvider
import app.lawnchair.ios.widgets.IosSmartStackMediumWidgetProvider
import app.lawnchair.ios.widgets.IosWeatherMediumWidgetProvider
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.launcher3.util.SimpleBroadcastReceiver
import com.android.launcher3.util.SystemUiController
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlay
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlayCallbacks
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * The Today View: an in-process "-1 screen" ([LauncherOverlay]) shown by swiping right on the
 * first home page.
 *
 * The workspace reports the overscroll past its first page ([onScrollChange], the fraction of its
 * width the finger travelled), so [TodayPanelView] follows the finger 1:1; on release it settles
 * open or closed. The progress goes back to the workspace ([LauncherOverlayCallbacks]), which
 * tracks whether the overlay is shown (Home / Back close it through [hide] and the floating view).
 * While it is visible the home screen views are blurred and the status bar glyphs are white.
 *
 * Widgets live in their own [TodayWidgetHost]; the list (app widget ids and order) is persisted by
 * [TodayWidgetStore]. Binding uses bindAppWidgetIdIfAllowed and, when the system wants the user's
 * consent, the standard ACTION_APPWIDGET_BIND dialog; the outcome is read back when the launcher
 * resumes (the launcher's own onActivityResult ignores request codes it didn't start). The result
 * of a widget's configuration activity is forwarded by the launcher ([onActivityResult]).
 *
 * The panel's cells (widget views, RemoteViews inflation) are built ahead of time while the main
 * thread is idle ([schedulePrebuild]), not on the first frame of the swipe that opens the panel.
 */
internal class TodayViewController(private val launcher: LawnchairLauncher) : LauncherOverlay {

    private val density = launcher.resources.displayMetrics.density
    private val isRtl = Utilities.isRtl(launcher.resources)
    private val appWidgetManager = AppWidgetManager.getInstance(launcher)
    private val store = TodayWidgetStore(launcher)

    private var entryList: MutableList<TodayEntry>? = null
    private val entries: MutableList<TodayEntry>
        get() = entryList ?: loadEntries().also { entryList = it }

    private var host: TodayWidgetHost? = null
    private var listening = false
    private var started = false
    private val hostViews = SparseArray<TodayWidgetHostView>()

    private var callbacks: LauncherOverlayCallbacks? = null
    private var active = false
    private var destroyed = false

    private var panelView: TodayPanelView? = null
    private var attached = false

    /** The cells need rebuilding before the panel is shown again (widget apps may have changed). */
    private var cellsDirty = true

    /** A pre-build is pending: [addPrebuildIdleHandler] posted, or [prebuildIdleHandler] added. */
    private var prebuildScheduled = false
    private val addPrebuildIdleHandler = Runnable {
        if (prebuildScheduled && !destroyed) Looper.getMainLooper().queue.addIdleHandler(prebuildIdleHandler)
    }
    private val prebuildIdleHandler = MessageQueue.IdleHandler {
        prebuildScheduled = false
        if (isAnimating()) {
            // Idle between two frames of a transition: try again once it's over.
            schedulePrebuild()
        } else {
            prebuildPanel()
        }
        false
    }

    /**
     * Package installs, updates and removals: widget providers may have changed. Those aren't
     * reported to the widget host ([TodayWidgetHost.onProvidersChanged]) while it isn't listening
     * (launcher stopped), so the cells are rebuilt after these instead of on every return home.
     */
    private val packageReceiver = SimpleBroadcastReceiver { onPackagesChanged() }
    private var packageReceiverRegistered = false

    /** The widget whose configuration activity was started ([REQUEST_CONFIGURE_WIDGET]), if any. */
    private var configuringId = AppWidgetManager.INVALID_APPWIDGET_ID

    /** 0 = closed, 1 = open. */
    private var progress = 0f
    private var workspaceDragging = false
    private var panelDragging = false
    private var dragBase = 0f
    private var flingVelocity = 0f
    private var animator: ValueAnimator? = null

    /** Settles open / closed after a release (or [open]), carrying the release velocity. */
    private val settleSpring = IosProgressSpring(onUpdate = ::setProgress)

    private val blurTargets = ArrayList<View>()
    private var blurRadius = 0
    private var darkSystemBars = false

    private var pendingBind: PendingBind? = null

    private class PendingBind(
        val appWidgetId: Int,
        val provider: ComponentName,
        val index: Int,
        val replacing: Boolean,
    )

    // region Activation

    /**
     * Whether the Today View is the launcher's overlay. While it is, the drag layer no longer
     * slides away with the overlay progress (that's the Google feed's transition): the panel
     * comes in over the home screen instead.
     */
    fun setActive(active: Boolean) {
        if (this.active == active) return
        val workspace = launcher.workspace ?: return
        val dragLayer = launcher.dragLayer ?: return
        this.active = active
        if (active) {
            dragLayer.onOverlayScrollChanged(0f)
            workspace.removeOverlayCallback(dragLayer)
            if (launcher.isStarted) schedulePrebuild()
        } else {
            hide(animate = false)
            callbacks = null
            workspace.addOverlayCallback(dragLayer)
        }
    }

    // endregion

    // region LauncherOverlay (driven by the workspace while swiping on its first page)

    override fun setOverlayCallbacks(callbacks: LauncherOverlayCallbacks?) {
        this.callbacks = callbacks
    }

    override fun onScrollInteractionBegin() {
        if (!active || destroyed || !launcher.isInState(LauncherState.NORMAL)) return
        cancelAnimation()
        val panel = ensurePanel() ?: return
        panel.setOpenState(true)
        panel.acceptsTouches = false
        workspaceDragging = true
        panelDragging = false
        dragBase = progress
        flingVelocity = 0f
    }

    override fun onScrollChange(progress: Float, rtl: Boolean) {
        if (!workspaceDragging) return
        setProgress((dragBase + progress).coerceIn(0f, 1f))
    }

    override fun onFlingVelocity(velocity: Float) {
        // Positive towards opening.
        if (workspaceDragging) flingVelocity = if (isRtl) -velocity else velocity
    }

    override fun onScrollInteractionEnd() {
        if (!workspaceDragging) return
        workspaceDragging = false
        val threshold = FLING_VELOCITY_DP * density
        val open = when {
            flingVelocity > threshold -> true
            flingVelocity < -threshold -> false
            else -> progress > OPEN_THRESHOLD
        }
        settle(if (open) 1f else 0f, flingVelocity)
    }

    // endregion

    // region Swipe to close (driven by the open panel)

    fun onPanelDragStart() {
        cancelAnimation()
        panelDragging = true
        dragBase = progress
    }

    /** [delta]: how far the finger moved since [onPanelDragStart], as a fraction of the width (negative towards closing). */
    fun onPanelDrag(delta: Float) {
        if (panelDragging) setProgress((dragBase + delta).coerceIn(0f, 1f))
    }

    /** [velocity] in px/s, positive towards opening. */
    fun onPanelDragEnd(velocity: Float) {
        if (!panelDragging) return
        panelDragging = false
        val threshold = FLING_VELOCITY_DP * density
        val open = when {
            velocity < -threshold -> false
            velocity > threshold -> true
            else -> progress > STAY_OPEN_THRESHOLD
        }
        settle(if (open) 1f else 0f, velocity)
    }

    // endregion

    // region Open / close

    fun open() {
        if (!active || destroyed || !launcher.isInState(LauncherState.NORMAL)) return
        if (ensurePanel() == null) return
        settle(1f, 0f)
    }

    /** Closes the panel (Home, Back, swipe, state changes); [endAction] runs once it's gone. */
    fun hide(animate: Boolean, durationMs: Long = -1L, endAction: (() -> Unit)? = null) {
        workspaceDragging = false
        panelDragging = false
        if (!attached) {
            endAction?.invoke()
            return
        }
        if (animate && launcher.isStarted && progress > 0f) {
            settle(0f, 0f, durationMs, endAction)
        } else {
            detachPanel()
            endAction?.invoke()
        }
    }

    private fun settle(target: Float, velocity: Float, durationMs: Long = -1L, endAction: (() -> Unit)? = null) {
        cancelAnimation()
        val opening = target >= 1f
        panelView?.let {
            it.setOpenState(opening)
            it.acceptsTouches = opening
        }
        val from = progress
        if (abs(target - from) < 0.001f) {
            setProgress(target)
            onSettled(target)
            endAction?.invoke()
            return
        }
        if (durationMs < 0L) {
            // The reference design: the same springs as the other panels (IosMotion.PANEL_OPEN / PANEL_CLOSE),
            // starting at the release velocity (px/s, positive towards opening).
            val width = (panelView?.width?.takeIf { it > 0 } ?: launcher.resources.displayMetrics.widthPixels)
            settleSpring.animate(
                from = from,
                to = target,
                velocity = IosMotion.progressVelocity(velocity, width.toFloat()),
                spring = IosMotion.panel(opening),
            ) {
                onSettled(target)
                endAction?.invoke()
            }
            return
        }
        // A fixed duration (getting out of the way of something else): the close spring's curve.
        val anim = ValueAnimator.ofFloat(from, target)
        anim.duration = durationMs
        anim.interpolator = IosMotion.panel(opening).interpolator(durationMs, clampOvershoot = true)
        anim.addUpdateListener { setProgress(it.animatedValue as Float) }
        anim.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (animator === animation) animator = null
                if (!cancelled) {
                    onSettled(target)
                    endAction?.invoke()
                }
            }
        })
        animator = anim
        anim.start()
    }

    private fun cancelAnimation() {
        settleSpring.cancel()
        val anim = animator ?: return
        animator = null
        anim.cancel()
    }

    private fun onSettled(target: Float) {
        if (target <= 0f) detachPanel()
    }

    private fun setProgress(value: Float) {
        progress = value
        if (attached) panelView?.setProgress(value)
        callbacks?.onOverlayScrollChanged(value)
        applyHomeBlur(value)
        setDarkSystemBars(value > 0.5f)
    }

    private fun ensurePanel(): TodayPanelView? {
        if (destroyed) return null
        val dragLayer = launcher.dragLayer ?: return null
        var panel = panelView
        if (panel == null) {
            panel = TodayPanelView(launcher, this)
            panelView = panel
        }
        if (!attached) {
            (panel.parent as? ViewGroup)?.removeView(panel)
            ensureHost()
            if (cellsDirty) rebuildPanel()
            panel.setProgress(progress)
            dragLayer.addView(panel)
            attached = true
        }
        return panel
    }

    private fun detachPanel() {
        cancelAnimation()
        setProgress(0f)
        val panel = panelView
        if (panel != null && attached) {
            attached = false
            panel.acceptsTouches = false
            panel.setOpenState(false)
            panel.onClosed()
            (panel.parent as? ViewGroup)?.removeView(panel)
            // E.g. a widget app was updated while the panel was open.
            if (cellsDirty && launcher.isStarted) schedulePrebuild()
        }
    }

    // endregion

    // region Home screen backdrop and system bars

    private fun applyHomeBlur(value: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val radius = (BLUR_RADIUS_DP * density * value).roundToInt()
        if (radius == blurRadius) return
        blurRadius = radius
        applyBlurEffect(radius)
    }

    /**
     * Blurs everything in the drag layer below the panel (workspace, dock, page indicator / search
     * pill, ...), like ControlCenterView and the App Library do, but not floating views or views
     * raised above the drag layer content (the Orchard status bar, translationZ > 0). Through
     * [HomeBlur], so that a blur another surface starts meanwhile (e.g. Spotlight or a folder
     * opening while the panel closes) isn't wiped when this one ends.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun applyBlurEffect(radius: Int) {
        if (radius < 1) {
            HomeBlur.clear(this)
            blurTargets.clear()
            return
        }
        if (blurTargets.isEmpty()) {
            val dragLayer = launcher.dragLayer ?: return
            for (i in 0 until dragLayer.childCount) {
                val child = dragLayer.getChildAt(i)
                if (child === panelView || child is AbstractFloatingView) continue
                if (child.visibility != View.VISIBLE || child.alpha <= 0f || child.z > 0f) continue
                blurTargets += child
            }
        }
        HomeBlur.set(this, radius.toFloat(), blurTargets)
    }

    /** White status bar glyphs (our Orchard status bar follows the window's light/dark flags). */
    private fun setDarkSystemBars(dark: Boolean) {
        if (dark == darkSystemBars) return
        darkSystemBars = dark
        launcher.systemUiController.updateUiState(
            SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET,
            if (dark) SystemUiController.FLAG_DARK_STATUS or SystemUiController.FLAG_DARK_NAV else 0,
        )
    }

    // endregion

    // region Lifecycle

    fun onStart() {
        started = true
        if (host != null) startListening()
        // Provider changes aren't reported while the host isn't listening: packageReceiver marks
        // the cells dirty when packages changed meanwhile. A panel left open is refreshed now;
        // a closed one is rebuilt while idle (onResume).
        if (attached && cellsDirty) rebuildPanel()
    }

    fun onStop() {
        started = false
        stopListening()
    }

    fun onResume() {
        completePendingBind()
        schedulePrebuild()
    }

    fun onDeviceProfileChanged() {
        panelView?.onDeviceProfileChanged()
    }

    fun destroy() {
        if (destroyed) return
        hide(animate = false)
        destroyed = true
        if (prebuildScheduled) {
            prebuildScheduled = false
            MAIN_EXECUTOR.handler.removeCallbacks(addPrebuildIdleHandler)
            Looper.getMainLooper().queue.removeIdleHandler(prebuildIdleHandler)
        }
        if (packageReceiverRegistered) {
            packageReceiverRegistered = false
            packageReceiver.unregisterReceiverSafely(launcher)
        }
        stopListening()
        hostViews.clear()
        panelView = null
        host = null
    }

    private fun ensureHost(): TodayWidgetHost {
        host?.let { return it }
        val newHost = TodayWidgetHost(launcher) { onProvidersChanged() }
        host = newHost
        if (started) startListening()
        if (!packageReceiverRegistered && !destroyed) {
            packageReceiverRegistered = true
            packageReceiver.registerPkgActions(
                launcher,
                null,
                Intent.ACTION_PACKAGE_ADDED,
                Intent.ACTION_PACKAGE_REMOVED,
                Intent.ACTION_PACKAGE_CHANGED,
            )
        }
        return newHost
    }

    private fun onProvidersChanged() {
        if (attached) rebuildPanel() else cellsDirty = true
    }

    private fun onPackagesChanged() {
        if (destroyed) return
        // While started, the widget host reports provider changes itself (onProvidersChanged).
        if (attached && started) return
        cellsDirty = true
        if (launcher.isStarted) schedulePrebuild()
    }

    /**
     * Builds the panel's cells the next time the main thread is idle, if they need it, so that the
     * swipe that opens the panel ([onScrollInteractionBegin] -> [ensurePanel]) doesn't create the
     * widget views (binder calls, RemoteViews inflation) on its first frame. Waits a little first
     * (and for state / page transitions to end), so it doesn't fall between two frames of the
     * return-home animation.
     */
    private fun schedulePrebuild() {
        if (prebuildScheduled || destroyed || !active || attached || !cellsDirty) return
        prebuildScheduled = true
        MAIN_EXECUTOR.handler.postDelayed(addPrebuildIdleHandler, PREBUILD_DELAY_MS)
    }

    private fun isAnimating(): Boolean =
        launcher.stateManager.isInTransition || launcher.workspace?.isPageInTransition == true

    private fun prebuildPanel() {
        if (destroyed || !active || attached || !cellsDirty || !launcher.isStarted) return
        if (launcher.dragLayer == null) return
        if (panelView == null) panelView = TodayPanelView(launcher, this)
        ensureHost()
        rebuildPanel()
    }

    private fun rebuildPanel() {
        val panel = panelView ?: return
        cellsDirty = false
        panel.rebuild()
    }

    private fun startListening() {
        val widgetHost = host ?: return
        if (listening) return
        listening = true
        runCatching { widgetHost.startListening() }.onFailure { Log.w(TAG, "startListening failed", it) }
    }

    private fun stopListening() {
        val widgetHost = host ?: return
        if (!listening) return
        listening = false
        runCatching { widgetHost.stopListening() }.onFailure { Log.w(TAG, "stopListening failed", it) }
    }

    // endregion

    // region Widget list

    private fun loadEntries(): MutableList<TodayEntry> {
        val widgetHost = ensureHost()
        val list = store.load()
        var changed = false
        if (!store.isInitialized) {
            addDefaultWidgets(widgetHost, list)
            changed = true
        }
        val hostIds = runCatching { widgetHost.appWidgetIds.toHashSet() }.getOrNull()
        if (hostIds != null) {
            // Forget widgets the system dropped (e.g. after a restore without widget ids).
            if (list.removeAll { it is TodayEntry.Widget && it.appWidgetId !in hostIds }) changed = true
            // Free ids that were allocated but never saved (e.g. the launcher died meanwhile).
            val known = HashSet<Int>()
            list.forEach { if (it is TodayEntry.Widget) known += it.appWidgetId }
            pendingBind?.let { known += it.appWidgetId }
            hostIds.filter { it !in known }.forEach { id -> runCatching { widgetHost.deleteAppWidgetId(id) } }
        }
        if (changed) store.save(list)
        return list
    }

    /**
     * First open: a Smart Stack, Weather, Batteries and Calendar side by side, then Clock
     * (Digital). Widgets the launcher
     * may not bind without asking become placeholders with an "Add" button.
     */
    private fun addDefaultWidgets(widgetHost: TodayWidgetHost, list: MutableList<TodayEntry>) {
        val installed = providersFor(Process.myUserHandle())
        for (cls in DEFAULT_WIDGETS) {
            val component = ComponentName(launcher, cls)
            val info = installed.firstOrNull { it.provider == component } ?: continue
            val id = bindSilently(widgetHost, info)
            list += if (id != null) TodayEntry.Widget(id) else TodayEntry.Placeholder(component)
        }
    }

    /** Builds the cells for [TodayPanelView.rebuild]. */
    fun buildCells(panel: TodayPanelView): List<TodayCell> {
        val installed by lazy { providersFor(Process.myUserHandle()) }
        return entries.map { entry ->
            when (entry) {
                is TodayEntry.Widget -> widgetCell(panel, entry)
                is TodayEntry.Placeholder ->
                    placeholderCell(panel, entry, installed.firstOrNull { it.provider == entry.provider })
            }
        }
    }

    private fun widgetCell(panel: TodayPanelView, entry: TodayEntry.Widget): TodayCell {
        val info = runCatching { appWidgetManager.getAppWidgetInfo(entry.appWidgetId) }.getOrNull()
        val view = info?.let { hostViewFor(entry.appWidgetId, it) }
        if (info == null || view == null) {
            // The widget's app is gone or unavailable: keep the slot so it can be removed.
            val card = TodayStatusCard(launcher, launcher.getString(R.string.ios_today_widget_unavailable))
            val cell = TodayCell(launcher, entry, TodaySize.SMALL, card) { remove(entry) }
            card.setOnLongClickListener {
                panel.showWidgetMenu(cell)
                true
            }
            return cell
        }
        val cell = TodayCell(launcher, entry, todaySizeOf(launcher, info), view) { remove(entry) }
        view.onLongPress = { panel.showWidgetMenu(cell) }
        return cell
    }

    private fun placeholderCell(
        panel: TodayPanelView,
        entry: TodayEntry.Placeholder,
        info: AppWidgetProviderInfo?,
    ): TodayCell {
        val label: CharSequence = info?.let { runCatching { it.loadLabel(launcher.packageManager) }.getOrNull() }
            ?: entry.provider.className.substringAfterLast('.')
        val card = TodayPlaceholderCard(launcher, info, label) { bindPlaceholder(entry) }
        val size = info?.let { todaySizeOf(launcher, it) } ?: TodaySize.SMALL
        val cell = TodayCell(launcher, entry, size, card) { remove(entry) }
        card.setOnLongClickListener {
            panel.showWidgetMenu(cell)
            true
        }
        return cell
    }

    private fun hostViewFor(appWidgetId: Int, info: AppWidgetProviderInfo): TodayWidgetHostView? {
        hostViews.get(appWidgetId)?.let { cached ->
            (cached.parent as? ViewGroup)?.removeView(cached)
            return cached
        }
        val view = runCatching { ensureHost().createView(launcher, appWidgetId, info) }
            .onFailure { Log.w(TAG, "Couldn't create widget $appWidgetId", it) }
            .getOrNull() as? TodayWidgetHostView ?: return null
        view.setPadding(0, 0, 0, 0)
        view.outlineProvider = TodayStyle.roundedOutline(TodayStyle.CARD_RADIUS_DP * density)
        view.clipToOutline = true
        // Liquid Glass: a glass platter behind the widget and the specular rim over it.
        TodayStyle.widgetBackground(launcher, TodayStyle.CARD_RADIUS_DP * density)?.let { view.background = it }
        TodayStyle.widgetRim(launcher, TodayStyle.CARD_RADIUS_DP * density)?.let { view.foreground = it }
        view.addOnLayoutChangeListener { v, left, top, right, bottom, _, _, _, _ ->
            onWidgetLaidOut(v as TodayWidgetHostView, right - left, bottom - top)
        }
        hostViews.put(appWidgetId, view)
        return view
    }

    /** Tells the widget its size in the Today View, so it can pick a matching layout. */
    private fun onWidgetLaidOut(view: TodayWidgetHostView, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (view.reportedWidth == width && view.reportedHeight == height) return
        view.reportedWidth = width
        view.reportedHeight = height
        // Not from within the layout pass.
        view.post {
            val widthDp = width / density
            val heightDp = height / density
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    view.updateAppWidgetSize(Bundle(), listOf(SizeF(widthDp, heightDp)))
                } else {
                    @Suppress("DEPRECATION")
                    view.updateAppWidgetSize(
                        null,
                        widthDp.toInt(),
                        heightDp.toInt(),
                        widthDp.toInt(),
                        heightDp.toInt(),
                    )
                }
            }.onFailure { Log.w(TAG, "Couldn't update widget size", it) }
        }
    }

    /** The widgets were dragged into a new order in edit mode; the cells are already in place. */
    fun reorder(order: List<TodayEntry>) {
        val list = entries
        if (order.size != list.size || !order.all { o -> list.any { it === o } }) return
        list.clear()
        list.addAll(order)
        store.save(list)
    }

    fun remove(entry: TodayEntry) {
        val list = entries
        val index = list.indexOfFirst { it === entry }
        if (index < 0) return
        list.removeAt(index)
        if (entry is TodayEntry.Widget) {
            hostViews.get(entry.appWidgetId)?.let { (it.parent as? ViewGroup)?.removeView(it) }
            hostViews.remove(entry.appWidgetId)
            runCatching { host?.deleteAppWidgetId(entry.appWidgetId) }
                .onFailure { Log.w(TAG, "Couldn't delete widget ${entry.appWidgetId}", it) }
        }
        store.save(list)
        rebuildPanel()
    }

    // endregion

    // region Adding widgets

    /** Adds a widget picked in the gallery at the end of the list. */
    fun addWidget(info: AppWidgetProviderInfo) {
        bind(info, entries.size, replacing = false)
    }

    private fun bindPlaceholder(entry: TodayEntry.Placeholder) {
        val index = entries.indexOfFirst { it === entry }
        if (index < 0) return
        val info = providersFor(Process.myUserHandle()).firstOrNull { it.provider == entry.provider }
        if (info == null) {
            toast(R.string.ios_today_add_failed)
            return
        }
        bind(info, index, replacing = true)
    }

    private fun bind(info: AppWidgetProviderInfo, index: Int, replacing: Boolean) {
        if (pendingBind != null || destroyed) return
        val widgetHost = ensureHost()
        val appWidgetId = runCatching { widgetHost.allocateAppWidgetId() }.getOrNull()
        if (appWidgetId == null) {
            toast(R.string.ios_today_add_failed)
            return
        }
        val options = sizeOptions(info)
        val bound = runCatching {
            appWidgetManager.bindAppWidgetIdIfAllowed(appWidgetId, info.profile, info.provider, options)
        }.getOrDefault(false)
        if (bound) {
            onWidgetBound(appWidgetId, info, index, replacing)
            return
        }
        // The system asks the user ("Allow ... to create widgets and access their data?"). The
        // answer is read back in onResume: the widget is bound or not.
        pendingBind = PendingBind(appWidgetId, info.provider, index, replacing)
        val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, options)
        try {
            launcher.startActivityForResult(intent, REQUEST_BIND_WIDGET)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't ask to bind ${info.provider}", e)
            pendingBind = null
            runCatching { widgetHost.deleteAppWidgetId(appWidgetId) }
            toast(R.string.ios_today_add_failed)
        }
    }

    private fun completePendingBind() {
        val pending = pendingBind ?: return
        pendingBind = null
        val info = runCatching { appWidgetManager.getAppWidgetInfo(pending.appWidgetId) }.getOrNull()
        if (info != null && info.provider == pending.provider) {
            onWidgetBound(pending.appWidgetId, info, pending.index, pending.replacing)
            // With "Always allow", the other placeholders can be bound right away.
            if (bindPlaceholdersSilently()) rebuildPanel()
        } else {
            runCatching { host?.deleteAppWidgetId(pending.appWidgetId) }
        }
    }

    private fun onWidgetBound(appWidgetId: Int, info: AppWidgetProviderInfo, index: Int, replacing: Boolean) {
        val list = entries
        val entry = TodayEntry.Widget(appWidgetId)
        if (replacing && index in list.indices && list[index] is TodayEntry.Placeholder) {
            list[index] = entry
        } else {
            list.add(index.coerceIn(0, list.size), entry)
        }
        store.save(list)
        rebuildPanel()
        if (needsConfiguration(info)) startConfiguration(appWidgetId)
    }

    /** Binds the placeholders the launcher may now bind without asking; true if any was. */
    private fun bindPlaceholdersSilently(): Boolean {
        val list = entries
        if (list.none { it is TodayEntry.Placeholder }) return false
        val widgetHost = ensureHost()
        val installed = providersFor(Process.myUserHandle())
        var changed = false
        for (i in list.indices) {
            val entry = list[i] as? TodayEntry.Placeholder ?: continue
            val info = installed.firstOrNull { it.provider == entry.provider } ?: continue
            if (needsConfiguration(info)) continue
            val id = bindSilently(widgetHost, info) ?: break
            list[i] = TodayEntry.Widget(id)
            changed = true
        }
        if (changed) store.save(list)
        return changed
    }

    /** Binds [info] to a new id if the launcher may without asking; returns the id or null. */
    private fun bindSilently(widgetHost: TodayWidgetHost, info: AppWidgetProviderInfo): Int? {
        val id = runCatching { widgetHost.allocateAppWidgetId() }.getOrNull() ?: return null
        val bound = runCatching {
            appWidgetManager.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, sizeOptions(info))
        }.getOrDefault(false)
        if (bound) return id
        runCatching { widgetHost.deleteAppWidgetId(id) }
        return null
    }

    private fun needsConfiguration(info: AppWidgetProviderInfo): Boolean {
        if (info.configure == null) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val optional = AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL or
                AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE
            if (info.widgetFeatures and optional == optional) return false
        }
        return true
    }

    private fun startConfiguration(appWidgetId: Int) {
        val widgetHost = host ?: return
        configuringId = appWidgetId
        try {
            widgetHost.startAppWidgetConfigureActivityForResult(launcher, appWidgetId, 0, REQUEST_CONFIGURE_WIDGET, null)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't configure widget $appWidgetId", e)
            configuringId = AppWidgetManager.INVALID_APPWIDGET_ID
        }
    }

    /**
     * The launcher's onActivityResult, forwarded (Launcher.handleActivityResult drops results of
     * requests it didn't start itself). Returns true if it is the result of a widget configuration
     * started here: a widget whose configuration was cancelled is removed again (and its app
     * widget id deleted), like the launcher does for home screen widgets.
     *
     * QuickstepLauncher.handlePendingActivityRequest also reports RESULT_CANCELED, without data,
     * when the launcher resumes while the request is still pending (it then tears the
     * configuration's proxy task down), and that can even come before the real result. Real
     * results come through ProxyActivityStarter's pending result and always carry an Intent, so a
     * cancellation without data isn't trusted: the widget is kept (the user can still remove it
     * from the panel) and a real result arriving later is still applied.
     */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_CONFIGURE_WIDGET) return false
        val appWidgetId = configuringId.takeIf { it != AppWidgetManager.INVALID_APPWIDGET_ID }
            ?: data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (resultCode == Activity.RESULT_OK) {
            configuringId = AppWidgetManager.INVALID_APPWIDGET_ID
            return true
        }
        if (data == null) {
            Log.i(TAG, "Unconfirmed cancellation of the configuration of widget $appWidgetId, keeping it")
            return true
        }
        configuringId = AppWidgetManager.INVALID_APPWIDGET_ID
        if (destroyed || appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return true
        val entry = entries.firstOrNull { it is TodayEntry.Widget && it.appWidgetId == appWidgetId }
        // remove() also deletes the app widget id.
        if (entry != null) remove(entry)
        return true
    }

    /** Size options for binding, from the Today View geometry of the current screen. */
    private fun sizeOptions(info: AppWidgetProviderInfo): Bundle {
        val columnWidth = TodayGeometry.contentWidth(density, launcher.deviceProfile.widthPx)
        val small = TodayGeometry.smallSize(density, columnWidth)
        val size = todaySizeOf(launcher, info)
        val width = if (size == TodaySize.SMALL) small else columnWidth
        val height = TodayGeometry.wideHeight(size, small, TodayGeometry.gap(density))
        val widthDp = (width / density).roundToInt()
        val heightDp = (height / density).roundToInt()
        return Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, widthDp)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, heightDp)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, widthDp)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, heightDp)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                putParcelableArrayList(
                    AppWidgetManager.OPTION_APPWIDGET_SIZES,
                    arrayListOf(SizeF(widthDp.toFloat(), heightDp.toFloat())),
                )
            }
        }
    }

    /** The gallery's list, loaded off the main thread. */
    fun loadPickerItems(callback: (List<TodayWidgetPicker.Item>) -> Unit) {
        UI_HELPER_EXECUTOR.execute {
            val items = runCatching { TodayWidgetPicker.loadItems(launcher, appWidgetManager) }
                .onFailure { Log.w(TAG, "Couldn't list widgets", it) }
                .getOrDefault(emptyList())
            MAIN_EXECUTOR.execute { if (!destroyed) callback(items) }
        }
    }

    private fun providersFor(user: UserHandle): List<AppWidgetProviderInfo> =
        runCatching { appWidgetManager.getInstalledProvidersForProfile(user) }.getOrNull().orEmpty()

    // endregion

    // region Search

    /**
     * The "Search" field: once the panel is out of the way, the "open app search" action, i.e.
     * Spotlight on the home screen (app.lawnchair.ios.spotlight), else the App Library search.
     */
    fun openSearch() {
        hide(animate = true, durationMs = SEARCH_CLOSE_MS) {
            if (destroyed) return@hide
            launcher.lifecycleScope.launch { OpenAppSearchGestureHandler(launcher).onTrigger(launcher) }
        }
    }

    // endregion

    private fun toast(resId: Int) {
        Toast.makeText(launcher, resId, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val TAG = "TodayView"

        /** A released swipe opens the panel past this progress (or with a fling towards it). */
        const val OPEN_THRESHOLD = 0.35f

        /** Dragging the open panel back closes it below this progress (or with a fling). */
        const val STAY_OPEN_THRESHOLD = 0.7f
        const val FLING_VELOCITY_DP = 450f
        const val BLUR_RADIUS_DP = 22f
        const val SEARCH_CLOSE_MS = 180L

        /** Delay before the panel's cells are pre-built (then on the next idle main thread). */
        const val PREBUILD_DELAY_MS = 400L

        /** Ignored by Launcher.onActivityResult (no pending request of its own). */
        const val REQUEST_BIND_WIDGET = 0x7D0A
        const val REQUEST_CONFIGURE_WIDGET = 0x7D0B

        val DEFAULT_WIDGETS = listOf(
            // Like the reference design, the Today View starts with a (medium) Smart Stack.
            IosSmartStackMediumWidgetProvider::class.java,
            IosWeatherMediumWidgetProvider::class.java,
            IosBatteryWidgetProvider::class.java,
            IosCalendarWidgetProvider::class.java,
            IosDigitalClockWidgetProvider::class.java,
        )
    }
}
