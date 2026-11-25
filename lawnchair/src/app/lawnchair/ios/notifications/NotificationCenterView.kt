package app.lawnchair.ios.notifications

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import app.lawnchair.LawnchairLauncher
import app.lawnchair.gestures.handlers.OpenNotificationsHandler
import app.lawnchair.ios.HomeBlur
import app.lawnchair.ios.PanelDrag
import app.lawnchair.ios.motion.traceSection
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.util.ProvideLifecycleState
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.uioverrides.QuickstepLauncher
import com.android.launcher3.util.SystemUiController
import com.android.launcher3.views.BaseDragLayer
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Orchard Notification Center over the home screen: [NotificationCenterPanel] hosted in the
 * launcher's drag layer.
 *
 * Pulled down by a swipe from the top-left of the home screen (or from the top-left edge of the
 * screen with "Swipe from Top Edge Everywhere", app.lawnchair.ios.system.OrchardTopEdgePanels): the
 * sheet follows the finger 1:1 ([beginDrag] / [trackDrag] / [endDrag], driven by
 * app.lawnchair.gestures.VerticalSwipeTouchController or the edge strip) and settles open or closed
 * by distance / velocity. Over the heavily blurred, dimmed home screen it shows the lock-screen style
 * date and time, then the notifications as frosted cards stacked per app (see
 * [NotificationCenterScreen]). Swiping up (once the list can't scroll further), Back or Home closes
 * it; opening a notification closes it once the app is in front.
 *
 * Off with [PreferenceManager.iosNotificationCenter] (the top-left swipe then pulls the Android
 * shade, as before).
 */
@SuppressLint("ViewConstructor")
class NotificationCenterView private constructor(private val launcher: Launcher) :
    AbstractFloatingView(launcher, null),
    PanelDrag {

    private val density = resources.displayMetrics.density
    private val maxBlurRadius = BLUR_RADIUS_DP * density

    /** The App Library's wallpaper depth (zoom + blur on devices with cross-window blur). */
    private val wallpaperDepth = runCatching { LauncherState.ALL_APPS.getDepth<Launcher>(launcher) }
        .getOrDefault(0f)
        .coerceIn(0f, 1f)

    /** A notification was opened; the panel goes away once the launcher is hidden or comes back. */
    private var launchPending = false
    private var lastBlurRadius = -1
    private var lastDepth = -1f

    private val host = object : NotificationCenterPanel.Host {
        override val anchorView: View get() = launcher.dragLayer
        override val panelHeight: Float
            get() = (this@NotificationCenterView.height.takeIf { it > 0 } ?: launcher.dragLayer.height).coerceAtLeast(1).toFloat()

        // Like Control Center: only animate while the launcher is visible.
        override val canAnimate: Boolean get() = isAttachedToWindow && launcher.isStarted
        override fun applyBackdrop(progress: Float) = this@NotificationCenterView.applyBackdrop(progress.coerceIn(0f, 1f))
        override fun requestClose(animate: Boolean) = close(animate)
        override fun onPanelClosed() = removeSelf()

        // The panel stays while the app opens over the home screen (lifecycleObserver closes it).
        override fun beforeLaunch() = Unit

        override fun onLaunching() {
            launchPending = true
            removeCallbacks(launchTimeout)
            postDelayed(launchTimeout, LAUNCH_TIMEOUT_MS)
        }

        override fun onLaunchFailed() {
            launchPending = false
            removeCallbacks(launchTimeout)
        }

        override fun openShade() {
            val lawnchair = launcher as? LawnchairLauncher ?: return
            lawnchair.lifecycleScope.launch { OpenNotificationsHandler(lawnchair).onTrigger(lawnchair) }
        }

        override val supportsInlineReply: Boolean get() = true
    }

    private val panel = NotificationCenterPanel(launcher, host) { launcher }

    private val stateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionStart(toState: LauncherState) {
            if (toState != LauncherState.NORMAL) close(false)
        }
    }

    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        // Leaving the home screen (a notification opened an app, screen off): like the reference design, the panel
        // is gone when the user comes back. ON_RESUME after a launch: back from a translucent
        // activity opened from a notification.
        val closeNow = event == Lifecycle.Event.ON_STOP ||
            (event == Lifecycle.Event.ON_RESUME && launchPending)
        if (closeNow) close(false)
    }

    /** Closes the panel if opening a notification didn't take the user anywhere. */
    private val launchTimeout = Runnable {
        if (launchPending && mIsOpen && launcher.hasBeenResumed()) close(true)
    }

    init {
        layoutParams = BaseDragLayer.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { ignoreInsets = true }
        val composeView = ComposeView(launcher)
        composeView.setContent {
            ProvideLifecycleState { panel.Content() }
        }
        addView(composeView, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    // ---------------------------------------------------------------------------------------------
    // Opening / closing
    // ---------------------------------------------------------------------------------------------

    private fun attach() {
        mIsOpen = true
        launcher.dragLayer.addView(this)
        launcher.systemUiController.updateUiState(
            SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET,
            SystemUiController.FLAG_DARK_STATUS or SystemUiController.FLAG_DARK_NAV,
        )
    }

    /**
     * Follows a swipe down on the home screen started by [beginDrag]: [displacement] is how far
     * the finger has moved down, in px. The sheet's bottom edge moves with the finger.
     */
    override fun trackDrag(displacement: Float) {
        if (mIsOpen) panel.trackDrag(displacement)
    }

    /**
     * The swipe that [beginDrag] started ended with [velocity] (px/ms, positive = down): opens
     * fully or closes, depending on the fling or how far it got.
     */
    override fun endDrag(velocity: Float) {
        if (mIsOpen) panel.endDrag(velocity)
    }

    override fun cancelDrag() = close(true)

    override fun handleClose(animate: Boolean) {
        if (!mIsOpen) return
        mIsOpen = false
        launchPending = false
        removeCallbacks(launchTimeout)
        panel.performClose(animate)
    }

    override fun onBackInvoked() = panel.onBackPressed()

    private fun removeSelf() {
        mIsOpen = false
        panel.cancelAnimation()
        applyBackdrop(0f)
        if (parent == null) return
        launcher.systemUiController.updateUiState(SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET, 0)
        launcher.dragLayer.removeView(this)
    }

    /**
     * Blurs the home screen icons (and, with cross-window blur, the wallpaper) by [fraction].
     * Through [HomeBlur], so that the panel closing doesn't wipe a blur another surface started
     * meanwhile.
     */
    private fun applyBackdrop(fraction: Float) {
        val sheetBottom = (fraction * (launcher.dragLayer?.height ?: 0)).roundToInt()
        if (sheetBottom == lastSheetBottom) return
        lastSheetBottom = sheetBottom
        for (view in HomeBlur.homeScreenViews(launcher)) {
            if (sheetBottom <= 0) {
                view.clipBounds = null
            } else {
                // Only what is below the sheet's lower edge is drawn (view coordinates).
                val top = (sheetBottom - view.top).coerceIn(0, view.height)
                clipRect.set(0, top, view.width, view.height)
                view.clipBounds = clipRect
            }
        }
    }

    private var lastSheetBottom = 0
    private val clipRect = android.graphics.Rect()

    // ---------------------------------------------------------------------------------------------
    // AbstractFloatingView / View
    // ---------------------------------------------------------------------------------------------

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        launcher.stateManager.addStateListener(stateListener)
        launcher.lifecycle.addObserver(lifecycleObserver)
        panel.onAttached()
    }

    // Also runs if the launcher is recreated while the panel is open.
    override fun onDetachedFromWindow() {
        launcher.stateManager.removeStateListener(stateListener)
        launcher.lifecycle.removeObserver(lifecycleObserver)
        removeCallbacks(launchTimeout)
        panel.onDetached()
        applyBackdrop(0f)
        super.onDetachedFromWindow()
    }

    override fun isOfType(type: Int) = type and TYPE_COMPOSE_VIEW != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent?) = false

    companion object {
        private const val BLUR_RADIUS_DP = 40f
        private const val LAUNCH_TIMEOUT_MS = 1500L

        /** The "Use Orchard Notification Center" setting. */
        @JvmStatic
        fun isEnabled(context: Context): Boolean = PreferenceManager.getInstance(context).iosNotificationCenter.get()

        /**
         * Whether a swipe down from the top edge (of the home screen, or of the screen) pulls this
         * panel down instead of the Android shade: whenever the setting is on. Without notification
         * access (also after "Not Now") the panel shows its access card; Android's shade only
         * comes when the user turned the setting off.
         */
        @JvmStatic
        fun handlesSwipe(context: Context): Boolean = isEnabled(context)

        /**
         * Adds the panel fully closed for a swipe down that started at [startY] on the home screen;
         * drive it with [trackDrag] and finish with [endDrag]. Returns null if it can't open now.
         */
        @JvmStatic
        fun beginDrag(launcher: Launcher, startY: Float): NotificationCenterView? {
            if (!launcher.isInState(LauncherState.NORMAL)) return null
            // Only OPEN views block the drag (the Today View keeps its panel attached while closed).
            if (getOpenView<AbstractFloatingView>(launcher, TYPE_ALL) != null) return null
            // A panel still animating closed is replaced by the new drag.
            (getAnyView<AbstractFloatingView>(launcher, TYPE_COMPOSE_VIEW) as? NotificationCenterView)?.removeSelf()
            return traceSection(TRACE_CREATE) { NotificationCenterView(launcher).also { it.attach() } }.also {
                it.panel.beginDrag(startY)
            }
        }

        /** Creation + first composition, in systrace / Perfetto (see IosOverlayPrewarm). */
        private const val TRACE_CREATE = "Orchard.notificationcenter.create"

        /** Opens the panel with a spring (no drag). Returns false when not on the home screen. */
        @JvmStatic
        fun show(launcher: Launcher): Boolean {
            if (!launcher.isInState(LauncherState.NORMAL)) return false
            val existing = getAnyView<AbstractFloatingView>(launcher, TYPE_COMPOSE_VIEW)
            if (existing is NotificationCenterView) {
                if (existing.isOpen) return true
                existing.removeSelf()
            }
            closeAllOpenViews(launcher, false)
            val view = traceSection(TRACE_CREATE) { NotificationCenterView(launcher).also { it.attach() } }
            view.panel.show()
            return true
        }
    }
}
