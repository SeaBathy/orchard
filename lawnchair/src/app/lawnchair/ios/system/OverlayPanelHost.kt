package app.lawnchair.ios.system

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.lawnchair.LawnchairLauncher
import app.lawnchair.ios.ControlCenterPanel
import app.lawnchair.ios.EdgePanel
import app.lawnchair.ios.LocalPanelInsets
import app.lawnchair.ios.PanelDrag
import app.lawnchair.ios.PanelInsets
import app.lawnchair.ios.PullDownPanel
import app.lawnchair.ios.notifications.NotificationCenterPanel
import app.lawnchair.util.ProvideLifecycleState
import kotlin.math.roundToInt

/**
 * Control Center or Notification Center over other apps: the same Compose panel the launcher shows
 * in its drag layer ([ControlCenterPanel] / [NotificationCenterPanel]), hosted in a full-screen
 * TYPE_ACCESSIBILITY_OVERLAY window of [OrchardAccessibilityService] (no SYSTEM_ALERT_WINDOW).
 *
 * - **Opening** follows the finger 1:1: [beginDrag] adds the window with the panel at progress 0 and
 *   returns a [PanelDrag] that the top-edge strip ([OrchardTopEdgePanels]) drives. The strip keeps
 *   the touch stream until the finger lifts (Android never moves a gesture to a window added
 *   mid-gesture); later touches go to this window, which is on top.
 * - **Backdrop:** the window blurs everything behind it (cross-window blur, Android 12+:
 *   FLAG_BLUR_BEHIND + blurBehindRadius following the progress) on top of the panels' own dim; a
 *   plain darker dim instead below Android 12, in Battery Saver or where the device has blur off.
 * - **Closing:** the panels' own swipe up / tap outside (Control Center); Back (KEYCODE_BACK, or an
 *   OnBackInvokedCallback where the app opted in); ACTION_CLOSE_SYSTEM_DIALOGS (Home, Recents, the
 *   assistant...); screen off and the launcher coming to the front ([closeAll] from
 *   [OrchardTopEdgePanels] / LawnchairLauncher.onResume); and anything that opens a screen closes
 *   the panel first ([NotificationCenterPanel.Host.beforeLaunch],
 *   app.lawnchair.ios.ControlCenterActions.beforeOpen). The service subscribes to no accessibility
 *   events, so it can't see the foreground app change by itself.
 * - **Keyboard:** the IME's window is below accessibility overlays, so the panel can't take text:
 *   Notification Center's reply actions open the notification instead.
 * - The window has its own LifecycleOwner / SavedStateRegistryOwner / ViewModelStoreOwner (RESUMED
 *   while shown, DESTROYED when removed), which Compose needs outside an activity.
 *
 * One panel at a time; main thread only.
 */
internal class OverlayPanelHost private constructor(
    private val service: OrchardAccessibilityService,
    val kind: EdgePanel,
) : LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner {

    // The accessibility service's WindowManager carries the token that allows
    // TYPE_ACCESSIBILITY_OVERLAY windows.
    private val windowManager: WindowManager? = service.getSystemService(WindowManager::class.java)
    private val power: PowerManager? = service.getSystemService(PowerManager::class.java)

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val modelStore = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = modelStore

    private val density = service.resources.displayMetrics.density

    /** Cross-window blur behind the window; false = a plain, darker dim. Decided per opening. */
    private val blurBehind = canBlurBehind()
    private val maxBlurRadius = (BLUR_RADIUS_DP * density).roundToInt()
    private var appliedBlurRadius = 0

    /** The panel's progress, for the plain dim. */
    private val backdrop = mutableFloatStateOf(0f)

    /**
     * 0..1: an almost opaque backdrop while Android's own shade is known to be open underneath
     * (it took the swipe too and is being sent away): two panels on top of each other, even
     * for a second, look broken.
     */
    private val shadeCover = mutableFloatStateOf(0f)
    private var coverAnimator: android.animation.ValueAnimator? = null
    private val uncover = Runnable {
        coverAnimator?.cancel()
        coverAnimator = android.animation.ValueAnimator.ofFloat(shadeCover.floatValue, 0f).apply {
            duration = COVER_FADE_MS
            addUpdateListener { shadeCover.floatValue = it.animatedValue as Float }
            start()
        }
    }

    private fun coverShadeNow() {
        coverAnimator?.cancel()
        coverAnimator = null
        shadeCover.floatValue = 1f
        root.removeCallbacks(uncover)
        root.postDelayed(uncover, COVER_HOLD_MS)
    }

    private val root = RootView(service)
    private val params = layoutParams()
    private var added = false
    private var removed = false
    private var closeReceiver: BroadcastReceiver? = null

    /** An OnBackInvokedCallback (API 33+), typed loosely so older devices never see the class. */
    private var backCallback: Any? = null

    private val panelHost = object : NotificationCenterPanel.Host {
        override val anchorView: View? get() = root.takeIf { added && !removed }
        override val panelHeight: Float get() = root.height.takeIf { it > 0 }?.toFloat() ?: screenHeight()
        override val canAnimate: Boolean get() = added && !removed && power?.isInteractive != false
        override fun applyBackdrop(progress: Float) = this@OverlayPanelHost.applyBackdrop(progress)
        override fun requestClose(animate: Boolean) = close(animate)
        override fun onPanelClosed() = remove()

        // Over another app nothing can tell when the launched screen is up: close right away.
        override fun beforeLaunch() = close(animate = true)
        override fun onLaunching() = Unit
        override fun onLaunchFailed() = Unit

        override fun openShade() {
            OrchardSystem.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
        }

        override val supportsInlineReply: Boolean get() = false
    }

    private val panel: PullDownPanel = when (kind) {
        EdgePanel.CONTROL_CENTER -> ControlCenterPanel(service, panelHost)
        EdgePanel.NOTIFICATION_CENTER -> NotificationCenterPanel(service, panelHost) { LawnchairLauncher.instance }
    }

    init {
        // Before the lifecycle leaves INITIALIZED, as SavedStateRegistryController requires.
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        root.setViewTreeLifecycleOwner(this)
        root.setViewTreeSavedStateRegistryOwner(this)
        root.setViewTreeViewModelStoreOwner(this)
        val insets = systemBarInsets()
        val composeView = ComposeView(service)
        composeView.setContent {
            CompositionLocalProvider(LocalPanelInsets provides insets) {
                ProvideLifecycleState {
                    Box(Modifier.fillMaxSize()) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .drawBehind {
                                    val cover = shadeCover.floatValue
                                    if (cover > 0f) drawRect(Color.Black, alpha = COVER_ALPHA * cover)
                                },
                        )
                        if (!blurBehind) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .drawBehind { drawRect(Color.Black, alpha = PLAIN_DIM * backdrop.floatValue) },
                            )
                        }
                        panel.Content()
                    }
                }
            }
        }
        root.addView(composeView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    // ---------------------------------------------------------------------------------------------
    // Window
    // ---------------------------------------------------------------------------------------------

    private fun addWindow(): Boolean {
        val wm = windowManager ?: return false
        try {
            wm.addView(root, params)
        } catch (e: RuntimeException) {
            // BadTokenException (service just turned off), InvalidDisplayException...
            Log.w(TAG, "Could not add the panel window", e)
            return false
        }
        added = true
        // While this window has the focus, Android leaves swipes from the top edge alone
        // (see LawnchairLauncher.keepTopSwipesFromAndroid).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                root.windowInsetsController?.systemBarsBehavior =
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        panel.onAttached()
        registerCloseReceiver()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerBackCallback()
        return true
    }

    /** Closes the panel (animated while it is on screen), then removes the window. */
    @MainThread
    fun close(animate: Boolean) {
        if (removed) return
        if (panel.isOpen) {
            panel.performClose(animate && panelHost.canAnimate)
        } else if (!animate) {
            // Already animating away, but it has to go now (screen off, service off...).
            remove()
        }
    }

    private fun remove() {
        if (removed) return
        removed = true
        if (current === this) current = null
        root.removeCallbacks(uncover)
        coverAnimator?.cancel()
        panel.cancelAnimation()
        unregisterBackCallback()
        unregisterCloseReceiver()
        if (added) panel.onDetached()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        if (added) {
            runCatching { windowManager?.removeViewImmediate(root) }
                .onFailure { Log.w(TAG, "Could not remove the panel window", it) }
        }
        added = false
        modelStore.clear()
        OrchardTopEdgePanels.onOverlayClosed()
    }

    @SuppressLint("RtlHardcoded")
    private fun layoutParams(): WindowManager.LayoutParams {
        val lp = WindowManager.LayoutParams(
            MATCH_PARENT,
            MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Focusable (no FLAG_NOT_FOCUSABLE): it gets Back. Over the status and navigation bars.
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        )
        lp.gravity = Gravity.TOP or Gravity.LEFT
        lp.title = "OrchardPanel"
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lp.fitInsetsTypes = 0
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (blurBehind && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            lp.blurBehindRadius = 0
        }
        return lp
    }

    // ---------------------------------------------------------------------------------------------
    // Backdrop
    // ---------------------------------------------------------------------------------------------

    private fun canBlurBehind(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        if (power?.isPowerSaveMode == true) return false
        return runCatching { windowManager?.isCrossWindowBlurEnabled == true }.getOrDefault(false)
    }

    private fun applyBackdrop(progress: Float) {
        backdrop.floatValue = progress
        if (!blurBehind || !added || removed || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val target = (maxBlurRadius * progress.coerceIn(0f, 1f)).roundToInt()
        // In steps of a few px: every change is a window relayout.
        val radius = if (target < BLUR_STEP_PX) 0 else target - target % BLUR_STEP_PX
        if (radius == appliedBlurRadius) return
        appliedBlurRadius = radius
        params.blurBehindRadius = radius
        runCatching { windowManager?.updateViewLayout(root, params) }
    }

    // ---------------------------------------------------------------------------------------------
    // Closing triggers
    // ---------------------------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun registerCloseReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // Android's own shade opening under a panel that took over from it (keepOverShade).
                if (android.os.SystemClock.uptimeMillis() < ignoreCloseUntil) return
                // Home, Recents, the assistant, the power menu...: like the shade, the panel goes.
                close(animate = true)
            }
        }
        runCatching {
            // Sent by the system (apps can't since Android 12).
            ContextCompat.registerReceiver(
                service,
                receiver,
                IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS),
                ContextCompat.RECEIVER_EXPORTED,
            )
            closeReceiver = receiver
        }.onFailure { Log.w(TAG, "Could not listen for system dialogs closing", it) }
    }

    private fun unregisterCloseReceiver() {
        val receiver = closeReceiver ?: return
        closeReceiver = null
        runCatching { service.unregisterReceiver(receiver) }
    }

    /**
     * Back as a callback where the app opted in to predictive back (then no KEYCODE_BACK comes);
     * otherwise Android ignores it and [RootView.dispatchKeyEvent] gets the key.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun registerBackCallback() {
        val dispatcher = root.findOnBackInvokedDispatcher() ?: return
        val callback = OnBackInvokedCallback { panel.onBackPressed() }
        runCatching { dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback) }
            .onSuccess { backCallback = callback }
    }

    private fun unregisterBackCallback() {
        val callback = backCallback ?: return
        backCallback = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && callback is OnBackInvokedCallback) {
            runCatching { root.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(callback) }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Geometry
    // ---------------------------------------------------------------------------------------------

    private fun screenHeight(): Float {
        val wm = windowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            return wm.maximumWindowMetrics.bounds.height().toFloat()
        }
        return service.resources.displayMetrics.heightPixels.toFloat()
    }

    /**
     * Status / navigation bar sizes: windows only get insets of what is above them, and this one is
     * above both bars. The maximum window metrics report them regardless; the system dimens are the
     * fallback.
     */
    private fun systemBarInsets(): PanelInsets {
        var top = 0
        var bottom = 0
        val wm = windowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            runCatching {
                val insets = wm.maximumWindowMetrics.windowInsets
                top = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
                bottom = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
            }
        }
        if (top <= 0) top = systemDimen("status_bar_height")
        if (bottom <= 0) bottom = systemDimen("navigation_bar_height")
        return PanelInsets(top = (top / density).dp, bottom = (bottom / density).dp)
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun systemDimen(name: String): Int {
        val res = service.resources
        val id = res.getIdentifier(name, "dimen", "android")
        return if (id > 0) runCatching { res.getDimensionPixelSize(id) }.getOrDefault(0) else 0
    }

    /** The window's root: takes Back for the panel (collapse an expanded module, else close). */
    @SuppressLint("ViewConstructor")
    private inner class RootView(context: Context) : FrameLayout(context) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) panel.onBackPressed()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    companion object {
        private const val TAG = "OrchardOverlayPanel"

        /** Window blur behind a fully open panel. */
        private const val BLUR_RADIUS_DP = 30f
        private const val BLUR_STEP_PX = 4

        /** Extra dim (on top of the panels' own) where there is no blur. */
        private const val PLAIN_DIM = 0.62f

        private var current: OverlayPanelHost? = null

        /** Until this uptime, ACTION_CLOSE_SYSTEM_DIALOGS doesn't close the panel. */
        @Volatile
        private var ignoreCloseUntil = 0L

        /**
         * Android's own status bar gesture took a swipe over (its shade opens under the panel):
         * for a moment, the shade's "close system dialogs" broadcast must not close the panel.
         */
        fun keepOverShade() {
            ignoreCloseUntil = android.os.SystemClock.uptimeMillis() + KEEP_OVER_SHADE_MS
        }

        private const val KEEP_OVER_SHADE_MS = 2000L

        /** See [shadeCover]: how opaque, for how long, and how quickly it clears. */
        private const val COVER_ALPHA = 0.96f
        private const val COVER_HOLD_MS = 1700L
        private const val COVER_FADE_MS = 350L

        /** Android's shade is open under the panel that is showing: hide it until it is gone. */
        fun coverShade() {
            current?.coverShadeNow()
        }

        /** A panel window is on screen (also while it animates away). */
        val isShowing: Boolean get() = current != null

        /** A panel window is up and open (not on its way out). */
        val isOpen: Boolean get() = current?.panel?.isOpen == true

        /**
         * Adds [kind]'s panel window, closed, for a swipe that started at [startY] (screen px), and
         * returns what drives it 1:1 ([PanelDrag.trackDrag] / [PanelDrag.endDrag]). Null when the
         * window can't be added.
         */
        @MainThread
        fun beginDrag(service: OrchardAccessibilityService, kind: EdgePanel, startY: Float): PanelDrag? {
            // One panel at a time: one still on screen (or animating away) goes right away.
            current?.close(animate = false)
            val host = OverlayPanelHost(service, kind)
            if (!host.addWindow()) {
                host.remove()
                return null
            }
            current = host
            host.panel.beginDrag(startY)
            return host.panel
        }

        /** Closes the panel window if one is up (screen off, Home, the launcher in front...). */
        @MainThread
        fun closeAll(animate: Boolean) {
            current?.close(animate)
        }
    }
}
