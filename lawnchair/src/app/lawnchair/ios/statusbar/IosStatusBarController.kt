package app.lawnchair.ios.statusbar

import android.annotation.SuppressLint
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.lawnchair.LawnchairLauncher
import app.lawnchair.ios.ControlCenterView
import app.lawnchair.ios.spotlight.SpotlightView
import app.lawnchair.ios.notifications.NotificationCenterView
import app.lawnchair.ios.IosAppLibrary
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.Utilities
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.uioverrides.states.OverviewState
import com.android.launcher3.views.BaseDragLayer
import com.android.quickstep.SystemUiProxy

/**
 * Orchard status bar on the home screen.
 *
 * While the launcher is the resumed foreground activity and on the home screen (NORMAL,
 * EDIT_MODE, SPRING_LOADED, and the App Library / folders / Control Center on top of it), the
 * system status bar is hidden (swipe-to-reveal transiently) and [IosStatusBarView] is drawn
 * at the top of the drag layer instead. In edit mode that view is hidden too and the "+" /
 * "Done" pills move into the status bar row ([editModeRow]). In Overview, or as soon as the
 * launcher is paused (an app or a dialog activity in front), the system bar is shown again.
 *
 * Off with [PreferenceManager.iosStatusBar], or when the launcher's own "show status bar"
 * preference is off (the system bar then stays hidden by the launcher, as before, and no bar
 * is drawn).
 *
 * The workspace layout doesn't move when the system bar hides: the launcher root view lays out
 * with SYSTEM_UI_FLAG_LAYOUT_STABLE (and, on Android 13+, LawnchairWindowManagerProxy uses the
 * insets ignoring visibility), so DeviceProfile insets keep the status bar height; this view
 * uses that same stable inset for its height.
 */
class IosStatusBarController(private val launcher: LawnchairLauncher) :
    StateManager.StateListener<LauncherState>,
    DefaultLifecycleObserver {

    private val prefs = PreferenceManager.getInstance(launcher)
    private val insetsController by lazy {
        WindowInsetsControllerCompat(launcher.window, launcher.window.decorView)
    }

    private val signals = IosStatusBarSignals(launcher) { view?.invalidate() }
    internal val tone = IosStatusBarTone(launcher) {
        val dp = launcher.deviceProfile
        intArrayOf(dp.insets.top.takeIf { it > 0 } ?: systemStatusBarHeight(), dp.widthPx, dp.heightPx)
    }

    private var view: IosStatusBarView? = null
    private var attached = false
    private var iosPrefEnabled = prefs.iosStatusBar.get()
    private var launcherStatusBarEnabled = true

    // Paused = another activity is in front (an app, a dialog activity) or the screen is off.
    // Starts out true so the system bar is hidden before the first frame: no flicker at start.
    private var foreground = true
    private var started = false

    private var systemBarHidden = false
    private var savedBehavior: Int? = null
    private var savedCutoutMode: Int? = null

    /** Our bar is on (the system bar is hidden on the home screen while the launcher is in front). */
    val isActive: Boolean get() = attached && iosPrefEnabled && launcherStatusBarEnabled

    /** The system status bar is currently hidden by us. */
    val hidesSystemStatusBar: Boolean get() = systemBarHidden

    /**
     * Whether a downward swipe from the top-left of the home screen should open the notification
     * shade directly. With the system bar hidden, the platform's own pull-down first needs a
     * swipe to reveal it. When the launcher is connected to SystemUI (it's the recents provider
     * on Android 11+), StatusBarTouchController already forwards the touch to the shade, which
     * then follows the finger, so it's left to that.
     */
    val handlesNotificationSwipe: Boolean
        get() = systemBarHidden &&
            (!Utilities.ATLEAST_R || !SystemUiProxy.INSTANCE.get(launcher).isActive)

    /**
     * Called from onCreate, after the launcher views exist. [showStatusBar] is the launcher's own
     * "show status bar" preference.
     */
    fun attach(showStatusBar: Boolean) {
        if (attached) return
        attached = true
        launcherStatusBarEnabled = showStatusBar
        launcher.stateManager.addStateListener(this)
        launcher.lifecycle.addObserver(this)
        prefs.iosStatusBar.subscribeChanges(launcher) { setIosPrefEnabled(prefs.iosStatusBar.get()) }
        prefs.iosStatusBarBatteryPercent.subscribeChanges(launcher) { view?.invalidate() }
        tone.start()
        update(animate = false, force = true)
    }

    /** The launcher's own "show status bar" preference changed. */
    fun setLauncherStatusBarEnabled(enabled: Boolean) {
        if (enabled == launcherStatusBarEnabled) return
        val wasActive = isActive
        launcherStatusBarEnabled = enabled
        onActiveChanged(wasActive)
    }

    private fun setIosPrefEnabled(enabled: Boolean) {
        if (enabled == iosPrefEnabled) return
        val wasActive = isActive
        iosPrefEnabled = enabled
        onActiveChanged(wasActive)
    }

    private fun onActiveChanged(wasActive: Boolean) {
        if (wasActive && !isActive) deactivate() else update(animate = true, force = true)
    }

    private fun deactivate() {
        signals.stop()
        view?.let { (it.parent as? ViewGroup)?.removeView(it) }
        view = null
        if (systemBarHidden) {
            systemBarHidden = false
            // With the launcher's own preference off, the launcher keeps the bar hidden itself.
            if (launcherStatusBarEnabled) insetsController.show(WindowInsetsCompat.Type.statusBars())
        }
        restoreWindowState()
    }

    // region State and lifecycle

    override fun onStateTransitionStart(toState: LauncherState) {
        update(animate = true)
    }

    override fun onStateTransitionComplete(finalState: LauncherState) {
        update(animate = true)
    }

    override fun onStart(owner: LifecycleOwner) {
        started = true
        update(animate = false)
    }

    override fun onResume(owner: LifecycleOwner) {
        foreground = true
        // Re-assert: the bar may have been shown while we were away.
        update(animate = true, force = true)
    }

    override fun onPause(owner: LifecycleOwner) {
        foreground = false
        update(animate = true)
    }

    override fun onStop(owner: LifecycleOwner) {
        started = false
        update(animate = false)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        signals.stop()
        tone.destroy()
        launcher.stateManager.removeStateListener(this)
        owner.lifecycle.removeObserver(this)
    }

    /** Recomputes system bar visibility, our bar's visibility and listeners. */
    private fun update(animate: Boolean, force: Boolean = false) {
        if (!isActive) return
        val state = launcher.stateManager.state
        val homeScreen = state !is OverviewState && !launcher.deviceProfile.isMultiWindowMode
        val hideSystemBar = foreground && homeScreen
        setSystemBarHidden(hideSystemBar, force)

        val showOurs = hideSystemBar && state != LauncherState.EDIT_MODE
        val bar = view ?: if (showOurs) createView() else null
        bar?.setShown(showOurs, animate && launcher.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        if (showOurs && started) signals.start() else signals.stop()
    }

    private fun setSystemBarHidden(hidden: Boolean, force: Boolean) {
        if (hidden == systemBarHidden && !force) return
        systemBarHidden = hidden
        if (hidden) {
            applyWindowState()
            insetsController.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            insetsController.show(WindowInsetsCompat.Type.statusBars())
        }
    }

    /**
     * A swipe from the very top just made Android reveal its status bar transiently over the
     * home screen (VerticalSwipeTouchController notices: Android took that touch away, ACTION_CANCEL,
     * and the launcher kept the window focus, so it wasn't the shade). Puts the bar away right
     * away instead of after Android's few-second timeout.
     *
     * Detection can't come from the insets: on Android 11+ transient bars are hidden from the
     * app's WindowInsets (and get no WindowInsetsAnimation); the app keeps a "fake" control of the
     * bar. Requesting the bar visible from that fake control aborts the transient state, so a
     * show() immediately followed by hide() makes the system hide it at once.
     */
    fun hideRevealedSystemBar() {
        if (!isActive || !systemBarHidden || !foreground) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insetsController.show(WindowInsetsCompat.Type.statusBars())
        }
        insetsController.hide(WindowInsetsCompat.Type.statusBars())
    }

    private var revealWatcherSet = false

    /**
     * Android 12+: when a swipe from the very top brings Android's status bar back over the home
     * screen, hide it again straight away (our own status bar is the one that belongs there).
     */
    private fun watchForRevealedBar() {
        if (revealWatcherSet || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        revealWatcherSet = true
        val decor = launcher.window.decorView
        decor.viewTreeObserver.addOnPreDrawListener {
            if (isActive && systemBarHidden && foreground) {
                val shown = decor.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.statusBars()) == true
                if (shown && !rehidePosted) {
                    rehidePosted = true
                    decor.post {
                        rehidePosted = false
                        if (isActive && systemBarHidden && foreground) {
                            insetsController.hide(WindowInsetsCompat.Type.statusBars())
                        }
                    }
                }
            }
            true
        }
    }

    private var rehidePosted = false

    /** Swipe from the top edge reveals the system bar; the cutout stays usable. */
    private fun applyWindowState() {
        if (savedBehavior == null) {
            savedBehavior = insetsController.systemBarsBehavior
            insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        // Android 9 has no theme attribute for it (values-v29+): without it, hiding the status
        // bar would push the whole window below the cutout.
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P && savedCutoutMode == null) {
            val attrs = launcher.window.attributes
            savedCutoutMode = attrs.layoutInDisplayCutoutMode
            if (attrs.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES) {
                attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                launcher.window.attributes = attrs
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreWindowState() {
        savedBehavior?.let { behavior ->
            savedBehavior = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Not back to the default behaviour: with it Android takes swipes from the top
                // edge for its own shade (LawnchairLauncher.keepTopSwipesFromAndroid).
                insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                // The compat controller maps the behavior to legacy immersive flags; just clear ours.
                val decor = launcher.window.decorView
                decor.systemUiVisibility = decor.systemUiVisibility and View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY.inv()
            }
        }
        savedCutoutMode?.let { mode ->
            savedCutoutMode = null
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P) {
                val attrs = launcher.window.attributes
                attrs.layoutInDisplayCutoutMode = mode
                launcher.window.attributes = attrs
            }
        }
    }

    // endregion

    // region View

    private fun createView(): IosStatusBarView {
        val bar = IosStatusBarView(
            launcher,
            signals,
            darkGlyphs = ::useDarkGlyphs,
            showBatteryPercent = { prefs.iosStatusBarBatteryPercent.get() },
        )
        // Height follows the stable status bar inset (IosStatusBarView.setInsets).
        val lp = BaseDragLayer.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, launcher.deviceProfile.insets.top).apply {
            gravity = Gravity.TOP
            ignoreInsets = true
        }
        launcher.dragLayer.addView(bar, lp)
        view = bar
        return bar
    }

    /**
     * Black glyphs on a light wallpaper (see [IosStatusBarTone]), white over the dark App
     * Library, folder and Control Center backdrops. Everything else follows the status bar
     * appearance the launcher computes anyway (wallpaper, "dark status bar" preference, widget
     * sheets, ...), i.e. what the system bar would show.
     */
    @Suppress("DEPRECATION")
    private fun useDarkGlyphs(): Boolean {
        // (The stock drawer, with the App Library off, sets the status bar appearance itself.)
        if (launcher.stateManager.state == LauncherState.ALL_APPS && IosAppLibrary.isEnabled(launcher)) return false
        if (AbstractFloatingView.getOpenView<AbstractFloatingView>(launcher, AbstractFloatingView.TYPE_FOLDER) != null) {
            return false
        }
        if (AbstractFloatingView.getOpenView<AbstractFloatingView>(launcher, AbstractFloatingView.TYPE_COMPOSE_VIEW).let { it is ControlCenterView || it is SpotlightView || it is NotificationCenterView }) {
            return false
        }
        return launcher.window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR != 0
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun systemStatusBarHeight(): Int {
        val res = launcher.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else 0
    }

    // endregion

    companion object {

        /** The controller of [launcher], if it's the Lawnchair launcher. */
        @JvmStatic
        fun from(launcher: Launcher?): IosStatusBarController? = (launcher as? LawnchairLauncher)?.iosStatusBar

        /**
         * Layout of the status bar row for the edit mode pills, or null when the system status
         * bar isn't replaced (the pills then stay below it).
         */
        @JvmStatic
        fun editModeRow(launcher: Launcher): IosStatusBarLayout? {
            val controller = from(launcher) ?: return null
            if (!controller.isActive) return null
            val dragLayer = launcher.dragLayer ?: return null
            val insets = dragLayer.insets
            if (insets.top <= 0) return null
            val width = dragLayer.width.takeIf { it > 0 } ?: launcher.deviceProfile.widthPx
            return IosStatusBarLayout.forView(dragLayer, width, insets.top, insets)
        }
    }
}
