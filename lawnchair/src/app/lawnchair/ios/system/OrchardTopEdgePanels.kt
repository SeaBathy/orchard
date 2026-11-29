package app.lawnchair.ios.system

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import app.lawnchair.LawnchairLauncher
import app.lawnchair.gestures.HomeGestureZones
import app.lawnchair.ios.EdgePanel
import app.lawnchair.ios.PanelDrag
import app.lawnchair.ios.notifications.NotificationCenterView
import app.lawnchair.preferences.PreferenceChangeListener
import app.lawnchair.preferences.PreferenceManager
import kotlin.math.abs

/**
 * "Swipe from Top Edge Everywhere" ([PreferenceManager.iosEdgeSwipeEverywhere]): with Orchard's
 * accessibility service on, thin strips along the top edge of the screen ([OrchardEdgeGestures])
 * open the reference panels from the very top, on the home screen and in apps, split like the reference design: the right
 * third Control Center, everything left of it Notification Center (no gap: Android's shade never
 * comes down from the top edge while the Orchard Notification Center is on). With "Use the reference Notification
 * Center" off there is no Notification Center strip: the left two thirds are Android's shade's.
 * The home screen's own zones match (app.lawnchair.gestures.HomeGestureZones).
 *
 * Why strips: the launcher hides Android's status bar with transient-by-swipe behaviour, so a swipe
 * that starts inside the status bar never reaches it (the system takes it to reveal the bar); and
 * in other apps the same swipe opens Android's shade. Accessibility overlays sit above the status
 * bar, so the strips get those touches first.
 *
 * **Swipe-only isn't possible across windows.** Android sends a whole gesture to the window that
 * got its ACTION_DOWN: a window can't hand a touch stream over to the windows below once it has
 * looked at it, FLAG_NOT_TOUCH_MODAL only concerns touches outside the window, the touchable
 * region decides where a DOWN lands (not whether it is a tap or a swipe), and replaying a tap would
 * need dispatchGesture (canPerformGestures, deliberately off). So the strips are kept thin, status
 * bar height + 4dp: taps inside them are swallowed, which in practice only touches what apps put
 * in the status bar area (nothing, outside immersive / full-screen apps; edge-to-edge app bars
 * start below the status bar). A strip only acts once a touch is clearly a downward swipe
 * (past the touch slop, within 45° of vertical); anything else is ignored.
 *
 * **Routing:** if the launcher is the resumed activity, the swipe drives its own in-drag-layer
 * panel 1:1 ([LawnchairLauncher.beginEdgePanelDrag], like the home screen's own swipe); otherwise
 * (another app in front, or the launcher can't show the panel now, e.g. App Library open) the same
 * panel opens in an overlay window ([OverlayPanelHost]).
 *
 * **Privacy:** no strips while the keyguard is locked (they come back on USER_PRESENT, or at
 * screen-on when it isn't locked), and a swipe that somehow arrives while locked opens nothing.
 * Orchard's lock screen cover suspends all edge zones anyway. Main thread only.
 */
internal object OrchardTopEdgePanels {

    /** Strip thickness on top of the status bar height. */
    private const val EXTRA_THICKNESS_DP = 4f
    private const val MIN_THICKNESS_DP = 20f
    private const val MAX_THICKNESS_DP = 56f

    /** Control Center's share of the top edge, from the right (the rest is Notification Center's). */
    private const val CONTROL_CENTER_FRACTION = HomeGestureZones.CONTROL_CENTER_FRACTION

    /** A swipe counts as downward while dy > |dx| × this (45°). */
    private const val DIRECTION_RATIO = 1f

    /** px/ms: a release fast enough to open a panel all the way (see TopEdgeSwipe's CANCEL). */
    private const val TAKEOVER_VELOCITY = 6f

    /** A touch on a strip that ends this soon without moving is a tap for the status bar under it. */
    private const val TAP_MAX_MS = 450L

    /**
     * When Android's shade took a swipe over: collapse it now and again while it settles. Dense
     * at first: while the finger is still down the shade follows it and ignores the request, so
     * the first one after the finger lifts is the one that counts.
     */
    private val SHADE_DISMISS_DELAYS_MS = longArrayOf(
        0L, 100L, 200L, 320L, 450L, 600L, 800L, 1000L, 1250L, 1500L, 1800L, 2200L, 2700L, 3300L, 4200L, 5200L,
    )

    /** Android's own status bar, revealed over the home screen by a swipe from the top: put away. */
    private val BAR_HIDE_DELAYS_MS = longArrayOf(40L, 200L, 450L, 800L, 1300L, 2000L)

    private fun hideRevealedBarSoon() {
        for (delay in BAR_HIDE_DELAYS_MS) {
            handler.postDelayed({
                val launcher = LawnchairLauncher.instance ?: return@postDelayed
                if (launcher.hasBeenResumed() && !launcher.isDestroyed) {
                    runCatching { launcher.iosStatusBar.hideRevealedSystemBar() }
                }
            }, delay)
        }
    }

    private fun isInteractive(): Boolean =
        service?.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false

    private fun dismissShadeSoon(force: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        for (delay in SHADE_DISMISS_DELAYS_MS) {
            handler.postDelayed({
                if (force || OverlayPanelHost.isShowing) {
                    // The shade going away says "close system dialogs": not meant for the panel.
                    if (OverlayPanelHost.isShowing) OverlayPanelHost.keepOverShade()
                    OrchardSystem.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                }
            }, delay)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var service: OrchardAccessibilityService? = null
    private var prefs: PreferenceManager? = null
    private val prefListener = PreferenceChangeListener { update() }

    private val registrations = ArrayList<OrchardEdgeGestures.Registration>()
    private var registeredZones: List<EdgeZone> = emptyList()
    private var receiver: BroadcastReceiver? = null

    /** The keyguard is (or, while the screen is off, may be) up: no strips. */
    private var keyguardLocked = false

    /** A geometry change waits for the overlay panel to close (re-adding strips would stack them on top of it). */
    private var relayoutPending = false

    @MainThread
    fun attach(service: OrchardAccessibilityService) {
        this.service?.let { detach(it) }
        this.service = service
        val prefs = PreferenceManager.getInstance(service)
        this.prefs = prefs
        prefs.iosEdgeSwipeEverywhere.addListener(prefListener)
        prefs.iosNotificationCenter.addListener(prefListener)
        keyguardLocked = isKeyguardLocked(service)
        update()
    }

    @MainThread
    fun detach(service: OrchardAccessibilityService) {
        if (this.service !== service) return
        prefs?.iosEdgeSwipeEverywhere?.removeListener(prefListener)
        prefs?.iosNotificationCenter?.removeListener(prefListener)
        prefs = null
        unregisterZones()
        unregisterReceiver(service)
        OverlayPanelHost.closeAll(animate = false)
        this.service = null
    }

    /** Rotation, display size...: the strips' thickness and the cutout gap may change. */
    @MainThread
    fun onConfigurationChanged() {
        update()
    }

    /** The launcher came to the front: no overlay panel stays over it. */
    @MainThread
    fun onLauncherResumed() {
        OverlayPanelHost.closeAll(animate = false)
    }

    @MainThread
    internal fun onOverlayClosed() {
        if (relayoutPending) {
            relayoutPending = false
            update()
        }
    }

    private fun update() {
        val service = service ?: return
        val enabled = prefs?.iosEdgeSwipeEverywhere?.get() == true
        if (enabled && receiver == null) {
            // The keyguard state isn't followed while the feature is off: catch up.
            keyguardLocked = isKeyguardLocked(service)
            registerReceiver(service)
        } else if (!enabled) {
            unregisterReceiver(service)
        }
        if (!enabled) {
            unregisterZones()
            return
        }
        // Locked: Control Center only, as on the Orchard lock screen. Notifications there are
        // the lock screen's own business (Android's, or Orchard's lock screen with its privacy
        // rules): Notification Center, which lists everything, never opens over a locked phone.
        val zones = zonesFor(service).let { all ->
            if (keyguardLocked) all.filter { it.second == EdgePanel.CONTROL_CENTER } else all
        }
        if (zones.map { it.first } == registeredZones) return
        if (registeredZones.isNotEmpty() && OverlayPanelHost.isShowing) {
            relayoutPending = true
            return
        }
        unregisterZones()
        val config = ViewConfiguration.get(service)
        zones.forEach { (zone, panel) ->
            val listener = TopEdgeSwipe(panel, config.scaledTouchSlop, config.scaledMaximumFlingVelocity)
            registrations += OrchardEdgeGestures.register(zone, listener)
        }
        registeredZones = zones.map { it.first }
        OrchardEdgeLog.zonesSummary = "strips: " + zones.size + " (" + zones.joinToString { it.second.name } + "), locked=" + keyguardLocked
    }

    /**
     * The launcher found Android's shade down over the home screen after a swipe from the top:
     * opens [panel] in the panel window (above the shade), hides the shade behind it and puts the
     * shade away. False without the accessibility service.
     */
    @MainThread
    fun openOverShade(panel: EdgePanel): Boolean {
        val owner = service ?: return false
        if (!OverlayPanelHost.isOpen) {
            val drag = OverlayPanelHost.beginDrag(owner, panel, 0f) ?: return false
            OverlayPanelHost.keepOverShade()
            OverlayPanelHost.coverShade()
            drag.endDrag(TAKEOVER_VELOCITY)
        } else {
            OverlayPanelHost.keepOverShade()
            OverlayPanelHost.coverShade()
        }
        dismissShadeSoon()
        OrchardEdgeLog.add("launcher: shade was down, opened " + panel.name + " above it")
        return true
    }

    private fun unregisterZones() {
        registrations.forEach { it.close() }
        registrations.clear()
        registeredZones = emptyList()
    }

    // ---------------------------------------------------------------------------------------------
    // Geometry
    // ---------------------------------------------------------------------------------------------

    private fun zonesFor(service: Context): List<Pair<EdgeZone, EdgePanel>> {
        val density = service.resources.displayMetrics.density
        val wm = service.getSystemService(WindowManager::class.java)
        val thickness = (statusBarHeight(service, wm) / density + EXTRA_THICKNESS_DP)
            .coerceIn(MIN_THICKNESS_DP, MAX_THICKNESS_DP)

        // The reference design: the right third (the right "ear" next to the notch) is Control Center, everything
        // left of it Notification Center, across a centered camera cutout too.
        val split = 1f - CONTROL_CENTER_FRACTION
        val zones = ArrayList<Pair<EdgeZone, EdgePanel>>(2)
        // Without the Orchard Notification Center the left two thirds are Android's shade's.
        if (NotificationCenterView.isEnabled(service)) {
            zones += EdgeZone(EdgeZone.Edge.TOP, 0f, split, thickness) to EdgePanel.NOTIFICATION_CENTER
        }
        zones += EdgeZone(EdgeZone.Edge.TOP, split, 1f, thickness) to EdgePanel.CONTROL_CENTER
        return zones
    }

    /** The status bar height for the current rotation (also while it is hidden), in px. */
    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun statusBarHeight(context: Context, wm: WindowManager?): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val top = runCatching {
                wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
            }.getOrDefault(0)
            if (top > 0) return top
        }
        val res = context.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) runCatching { res.getDimensionPixelSize(id) }.getOrDefault(0) else 0
    }

    // ---------------------------------------------------------------------------------------------
    // Keyguard
    // ---------------------------------------------------------------------------------------------

    private fun isKeyguardLocked(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun registerReceiver(service: OrchardAccessibilityService) {
        if (receiver != null) return
        val newReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        // Nothing is touched while the screen is off, and the keyguard may lock.
                        OverlayPanelHost.closeAll(animate = false)
                        keyguardLocked = true
                    }
                    Intent.ACTION_SCREEN_ON -> keyguardLocked = isKeyguardLocked(context)
                    Intent.ACTION_USER_PRESENT -> keyguardLocked = false
                }
                update()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // Protected system broadcasts; exported because USER_PRESENT comes from SystemUI's uid.
        runCatching {
            ContextCompat.registerReceiver(service, newReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            receiver = newReceiver
        }
    }

    private fun unregisterReceiver(service: OrchardAccessibilityService) {
        val current = receiver ?: return
        receiver = null
        runCatching { service.unregisterReceiver(current) }
    }

    // ---------------------------------------------------------------------------------------------
    // Opening
    // ---------------------------------------------------------------------------------------------

    /** Starts [panel] for a swipe from the top edge that started at [startY] (screen px). */
    private fun beginPanelDrag(panel: EdgePanel, startY: Float): PanelDrag? {
        val service = service ?: return null
        if (OverlayPanelHost.isOpen) return null
        if (isKeyguardLocked(service)) {
            if (!keyguardLocked) {
                keyguardLocked = true
                handler.post { update() }
            }
            // Only Control Center, in its own window above the lock screen.
            if (panel != EdgePanel.CONTROL_CENTER) return null
            return OverlayPanelHost.beginDrag(service, panel, startY)
        }
        if (panel == EdgePanel.NOTIFICATION_CENTER && !NotificationCenterView.isEnabled(service)) {
            // Turned off since the strips were laid out (they follow the setting): Android's shade.
            OrchardSystem.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            handler.post { update() }
            return null
        }
        // Without notification access the Notification Center still opens, with its "Allow
        // Notification Access" card (never Android's shade instead).
        val launcher = LawnchairLauncher.instance
        // A panel is already down (or coming down): like the reference design, another swipe from the top does
        // nothing. Without this a second swipe opened a second panel on top of the first.
        if (launcher != null && !launcher.isDestroyed && launcher.hasBeenResumed() && launcher.isEdgePanelOpen()) {
            return null
        }
        // hasWindowFocus: with Android's shade pulled down over the launcher (still resumed) the
        // panel would open hidden under it; the overlay window sits above the shade instead.
        if (launcher != null && launcher.hasBeenResumed() && !launcher.isDestroyed && launcher.hasWindowFocus()) {
            OverlayPanelHost.closeAll(animate = false)
            launcher.beginEdgePanelDrag(panel, startY)?.let { return it }
        }
        return OverlayPanelHost.beginDrag(service, panel, startY)
    }

    /**
     * One strip's gesture: waits until the touch is clearly a downward swipe, then opens the panel
     * and drives it with the finger until it lifts.
     */
    private class TopEdgeSwipe(
        private val panel: EdgePanel,
        private val touchSlop: Int,
        /** px/s */
        private val maxFlingVelocity: Int,
    ) : EdgeGestureListener {

        private enum class State { IDLE, DECIDING, DRAGGING, IGNORED }

        private var state = State.IDLE
        private var downX = 0f
        private var downY = 0f
        private var drag: PanelDrag? = null
        /** [drag] is shown in an overlay window over another app (not in the launcher). */
        private var overlayDrag = false
        private var velocityTracker: VelocityTracker? = null
        private var downTime = 0L

        override fun onEdgeTouch(zone: EdgeZone, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    reset()
                    downX = event.rawX
                    downY = event.rawY
                    velocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
                    state = State.DECIDING
                    downTime = event.eventTime
                    OrchardEdgeLog.add("strip " + panel.name + ": down y=" + downY.toInt())
                }

                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    when (state) {
                        State.DECIDING -> decide(dx, dy)
                        State.DRAGGING -> drag?.trackDrag(dy)
                        else -> Unit
                    }
                }

                MotionEvent.ACTION_UP -> {
                    // A very quick flick can end before any of its movement was delivered: the
                    // finger is lifted well below where it went down and this is the first we
                    // hear of it. It is still a swipe (Android's own top-edge watcher treats it
                    // as one and brings its shade down), not a tap.
                    val flicked = state == State.DECIDING
                    if (flicked) decide(event.rawX - downX, event.rawY - downY)
                    val current = drag
                    if (flicked && state == State.DRAGGING && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isInteractive()) {
                        if (overlayDrag) {
                            OverlayPanelHost.keepOverShade()
                            OverlayPanelHost.coverShade()
                        }
                        dismissShadeSoon(force = !overlayDrag)
                    }
                    OrchardEdgeLog.add("strip " + panel.name + ": up while " + state.name + (if (flicked) " (quick flick)" else ""))
                    if (state == State.DECIDING && event.eventTime - downTime < TAP_MAX_MS) {
                        // Not a swipe: a tap on whatever Android shows there (a phone call...).
                        OrchardEdgeGestures.passTapThrough(event.rawX, event.rawY)
                        OrchardEdgeLog.add("strip " + panel.name + ": tap passed on to Android")
                    }
                    if (state == State.DRAGGING && current != null) {
                        val tracker = velocityTracker
                        tracker?.addMovement(event)
                        // px/ms, like Launcher3's swipe detectors.
                        tracker?.computeCurrentVelocity(1, maxFlingVelocity / 1000f)
                        // A stalled frame can swallow moves: bring the panel to where the finger lifted first.
                        current.trackDrag(event.rawY - downY)
                        current.endDrag(tracker?.yVelocity ?: 0f)
                        // On the home screen Android may have slid its own status bar in meanwhile.
                        if (!overlayDrag) hideRevealedBarSoon()
                    }
                    reset()
                }

                MotionEvent.ACTION_CANCEL -> {
                    var current = drag
                    OrchardEdgeLog.add("strip " + panel.name + ": CANCEL (Android took it) while " + state.name + " dy=" + (event.rawY - downY).toInt())
                    if (state == State.DECIDING &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        isInteractive() &&
                        event.rawY >= downY - touchSlop
                    ) {
                        // Android took the swipe before it had moved far enough to be clearly
                        // ours (it then opened its own panel, and only a second swipe got
                        // Orchard's): it still was a swipe from the top edge, so open ours.
                        current = beginPanelDrag(panel, downY)
                        if (current != null) {
                            drag = current
                            overlayDrag = OverlayPanelHost.isShowing
                            state = State.DRAGGING
                        }
                    }
                    if (state == State.DRAGGING && current != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isInteractive()) {
                            // Recent Android versions watch the top edge themselves and take a swipe
                            // that starts on the status bar away from us (we get CANCEL while the
                            // shade follows the finger). Open the panel all the way and put the
                            // shade away (over another app the panel window is above the shade; in
                            // the launcher it is uncovered once the shade is gone).
                            if (!overlayDrag) {
                                // On the home screen the panel is inside the launcher's window,
                                // which is under Android's shade: the shade showed over it until
                                // it had been put away (seen on a phone as both panels flashing).
                                // Move to the panel window, which sits above the shade.
                                val owner = service
                                val moved = if (owner != null) OverlayPanelHost.beginDrag(owner, panel, downY) else null
                                if (moved != null) {
                                    current.cancelDrag()
                                    current = moved
                                    drag = moved
                                    overlayDrag = true
                                }
                            }
                            if (overlayDrag) {
                                OverlayPanelHost.keepOverShade()
                                // Until Android's panel is gone it must not show through ours.
                                OverlayPanelHost.coverShade()
                            }
                            current.endDrag(TAKEOVER_VELOCITY)
                            dismissShadeSoon(force = !overlayDrag)
                            if (!overlayDrag) hideRevealedBarSoon()
                        } else {
                            current.cancelDrag()
                        }
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        isInteractive() &&
                        event.rawY >= downY - touchSlop
                    ) {
                        // A swipe we had no use for (a panel is already down) that Android took:
                        // its shade must not come down over, or under, the open panel.
                        val launcher = LawnchairLauncher.instance
                        if (OverlayPanelHost.isShowing) {
                            OverlayPanelHost.keepOverShade()
                            OverlayPanelHost.coverShade()
                            dismissShadeSoon()
                        } else if (launcher != null && !launcher.isDestroyed && launcher.hasBeenResumed() && launcher.isEdgePanelOpen()) {
                            dismissShadeSoon(force = true)
                        }
                    }
                    reset()
                }
            }
            // Keep the whole gesture (the window got it anyway; taps simply do nothing).
            return true
        }

        private fun decide(dx: Float, dy: Float) {
            when {
                dy > touchSlop && dy > abs(dx) * DIRECTION_RATIO -> {
                    val started = beginPanelDrag(panel, downY)
                    if (started == null) {
                        state = State.IGNORED
                        OrchardEdgeLog.add("strip " + panel.name + ": swipe ignored (a panel is already open)")
                    } else {
                        drag = started
                        overlayDrag = OverlayPanelHost.isShowing
                        state = State.DRAGGING
                        started.trackDrag(dy)
                        OrchardEdgeLog.add("strip " + panel.name + ": opened, " + (if (overlayDrag) "panel window" else "in launcher"))
                    }
                }
                // Sideways or upwards: not ours.
                abs(dx) > touchSlop || dy < -touchSlop -> state = State.IGNORED
            }
        }

        private fun reset() {
            state = State.IDLE
            drag = null
            velocityTracker?.recycle()
            velocityTracker = null
        }
    }
}
