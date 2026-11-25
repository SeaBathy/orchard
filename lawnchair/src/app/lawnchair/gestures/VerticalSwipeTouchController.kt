package app.lawnchair.gestures

import android.accessibilityservice.AccessibilityService
import android.graphics.PointF
import android.os.Build
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.lifecycle.lifecycleScope
import app.lawnchair.LawnchairLauncher
import app.lawnchair.gestures.config.GestureHandlerConfig
import app.lawnchair.gestures.handlers.OpenNotificationsHandler
import app.lawnchair.ios.ControlCenterView
import app.lawnchair.ios.PanelDrag
import app.lawnchair.ios.notifications.NotificationCenterView
import app.lawnchair.ios.spotlight.SpotlightView
import app.lawnchair.ios.system.OrchardGestureSetup
import app.lawnchair.ios.system.OrchardSystem
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.LauncherState
import com.android.launcher3.Utilities
import com.android.launcher3.touch.BothAxesSwipeDetector
import com.android.launcher3.util.TouchController
import kotlin.math.abs
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Vertical swipes on the Home Screen, Orchard (zone map: [HomeGestureZones]):
 *
 * - **Top band** (status bar + 24dp), swipe down: the right third opens Control Center, the rest
 *   the Orchard Notification Center, both following the finger 1:1. Without notification access the
 *   Notification Center still opens, with its "Allow Notification Access" card. Android's own shade
 *   only comes down here when the user turned "Use Orchard Notification Center" off.
 * - **Anywhere below** (also on widgets and the dock), swipe down: the swipe-down action,
 *   Spotlight by default (1:1). Never Android's shade while the Orchard Notification Center is on
 *   (StatusBarTouchController stands back then, see HomeGestureZones.iosPanelsOwnSwipeDown).
 * - **Swipe up**: the App Library is PortraitStatesTouchController's (it skips the system's bottom
 *   gesture area and the lower half of the dock, HomeGestureZones.blocksAllAppsSwipe); this only
 *   takes swipes up for a custom swipe-up action, with the same exclusions.
 * - Nothing starts in the system's bottom gesture area: home / the app switcher stay the system's.
 *
 * **Axis lock:** a gesture is only taken once it is clearly vertical (past the touch slop and
 * steeper than [VERTICAL_RATIO]); once it moved sideways first it belongs to the page scroll for
 * good, and once a vertical panel started the pages never move (the drag layer intercepts).
 *
 * **Android taking a swipe from the very top:** with its status bar hidden, Android may take a
 * swipe that starts ON the status bar away from us (ACTION_CANCEL right after the DOWN): to reveal
 * its bar transiently, or (recent versions) to pull its shade. The DOWN tells the side, so after a
 * moment ([TAKEOVER_CHECK_MS]): still focused (only the bar was revealed) → the bar is put away
 * (IosStatusBarController.hideRevealedSystemBar) and our panel for that side opens; the shade came
 * down (the launcher lost the window focus) → with Orchard's accessibility service the shade is
 * put away and our panel opens, without it nothing opens under the shade and a one-time tip
 * suggests Swipe Gestures ([OrchardGestureSetup.onTopSwipeTakenBySystem]). With the service on,
 * Orchard's own strips above the status bar get those swipes first anyway.
 */
class VerticalSwipeTouchController(
    private val launcher: LawnchairLauncher,
    private val gestureController: GestureController,
) : TouchController,
    BothAxesSwipeDetector.Listener {

    private enum class Zone {
        /** Not ours. */
        NONE,

        /** Top band, right third. */
        CONTROL_CENTER,

        /** Top band, the rest, with the Orchard Notification Center on. */
        NOTIFICATION_CENTRE,

        /** Top band, the rest, with the Orchard Notification Center off: Android's shade. */
        ANDROID_SHADE,

        /** Everywhere else on the Home Screen. */
        HOME,
    }

    private enum class Axis { UNDECIDED, VERTICAL, HORIZONTAL }

    private val prefs = PreferenceManager2.getInstance(launcher)
    private val detector = BothAxesSwipeDetector(launcher, this)
    private val density = launcher.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(launcher).scaledTouchSlop

    /** Actions that don't follow the finger run after this much of a drag, or on a fling. */
    private val triggerDistance = TRIGGER_DISTANCE_DP * density
    private val flingVelocity = FLING_VELOCITY_DP_PER_MS * density

    private var overrideSwipeUp = false
    private var swipeDownConfig: GestureHandlerConfig = GestureHandlerConfig.OpenAppSearch

    // The current gesture.
    private var zone = Zone.NONE
    private var axis = Axis.UNDECIDED
    private var allowUp = false
    private var allowDown = false
    private var noIntercept = false
    private var downX = 0f
    private var downY = 0f

    /** The DOWN was on the hidden system status bar, where Android may take the swipe. */
    private var downOnStatusBar = false

    // The gesture was cancelled (ACTION_CANCEL), e.g. taken over by the system: BaseSwipeDetector
    // still reports it as a drag end, with the last velocity.
    private var cancelled = false

    /** ...and it was Android taking a swipe from the very top ([isSystemTakeover]). */
    private var systemTookTopSwipe = false
    private var takeoverStarted = false

    private var triggered = false
    private var dragDirectionChecked = false

    /** Spotlight, dragged in 1:1 by a swipe down on the Home Screen. */
    private var spotlightDrag: SpotlightView? = null

    /** Control Center or Notification Center, pulled down 1:1. */
    private var panelDrag: PanelDrag? = null

    init {
        launcher.lifecycleScope.launch {
            prefs.swipeUpGestureHandler.get()
                .onEach { overrideSwipeUp = it != prefs.swipeUpGestureHandler.defaultValue }
                .launchIn(this)
            prefs.swipeDownGestureHandler.get()
                .onEach { swipeDownConfig = it }
                .launchIn(this)
        }
    }

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            onDown(ev)
            if (noIntercept) return false
        }
        if (noIntercept) {
            return false
        }
        if (!detector.isDraggingOrSettling) {
            // A long-press popup or icon drag started during this gesture: let it have the touch.
            if (AbstractFloatingView.getTopOpenView(launcher) != null || launcher.dragController.isDragging) {
                noIntercept = true
                return false
            }
            // Not clearly vertical yet (or it turned out to be a page swipe): don't start anything.
            if (ev.actionMasked == MotionEvent.ACTION_MOVE && !lockAxis(ev)) {
                return false
            }
        }
        onControllerTouchEvent(ev)
        return detector.isDraggingOrSettling
    }

    private fun onDown(ev: MotionEvent) {
        cancelled = false
        systemTookTopSwipe = false
        takeoverStarted = false
        axis = Axis.UNDECIDED
        downX = ev.x
        downY = ev.y
        zone = if (canInterceptTouch(ev)) zoneFor(ev.x, ev.y) else Zone.NONE
        downOnStatusBar = zone != Zone.NONE && zone != Zone.HOME &&
            launcher.iosStatusBar.hidesSystemStatusBar &&
            HomeGestureZones.isOnStatusBar(launcher, ev.y)
        allowDown = when (zone) {
            Zone.NONE -> false
            Zone.HOME -> claimsHomeSwipeDown()
            else -> true
        }
        allowUp = zone == Zone.HOME && overrideSwipeUp
        var directions = 0
        if (allowDown) directions = directions or BothAxesSwipeDetector.DIRECTION_DOWN
        if (allowUp) directions = directions or BothAxesSwipeDetector.DIRECTION_UP
        noIntercept = directions == 0
        if (!noIntercept) detector.setDetectableScrollConditions(directions, false)
    }

    /**
     * True once the gesture is clearly vertical; false while undecided. A gesture that moved
     * sideways first is a page swipe: it stays one (noIntercept) even if it turns down later.
     */
    private fun lockAxis(ev: MotionEvent): Boolean {
        if (axis == Axis.VERTICAL) return true
        if (axis == Axis.HORIZONTAL) return false
        val dx = abs(ev.x - downX)
        val dy = abs(ev.y - downY)
        if (dx > touchSlop && dx >= dy) {
            axis = Axis.HORIZONTAL
            noIntercept = true
            return false
        }
        if (dy > touchSlop && dy > dx * VERTICAL_RATIO) {
            axis = Axis.VERTICAL
            return true
        }
        return false
    }

    override fun onControllerTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> cancelled = false
            // Before the detector reports the drag end (onDragEnd).
            MotionEvent.ACTION_CANCEL -> {
                cancelled = true
                systemTookTopSwipe = isSystemTakeover(ev)
                app.lawnchair.ios.system.OrchardEdgeLog.add("launcher: CANCEL y=${ev.y.toInt()} downOnBar=$downOnStatusBar takeover=$systemTookTopSwipe zone=$zone")
            }
            // A stalled frame (e.g. Spotlight's very first composition right after install) can
            // swallow the moves in between: bring the 1:1 panels to where the finger was lifted
            // before the release decides whether they open.
            MotionEvent.ACTION_UP -> {
                val dy = ev.y - downY
                spotlightDrag?.trackDrag(dy)
                panelDrag?.trackDrag(dy)
            }
        }
        val handled = detector.onTouchEvent(ev)
        // Taken before our drag even started (no onDragEnd): still react.
        if (ev.actionMasked == MotionEvent.ACTION_CANCEL && systemTookTopSwipe && !takeoverStarted) {
            startTakeover(null)
        }
        return handled
    }

    private fun canInterceptTouch(ev: MotionEvent): Boolean {
        if ((ev.edgeFlags and Utilities.EDGE_NAV_BAR) != 0) return false
        if (AbstractFloatingView.getTopOpenView(launcher) != null || !launcher.isInState(LauncherState.NORMAL)) {
            return false
        }
        // Home / the app switcher: always the system's.
        return !HomeGestureZones.isInBottomSystemGestureArea(launcher, ev.y)
    }

    private fun zoneFor(x: Float, y: Float): Zone = when {
        !HomeGestureZones.isInTopBand(launcher, y) -> Zone.HOME
        HomeGestureZones.isInControlCenterCorner(launcher, x) -> Zone.CONTROL_CENTER
        NotificationCenterView.isEnabled(launcher) -> Zone.NOTIFICATION_CENTRE
        // Orchard Notification Center off: Android's shade. With the system bar hidden we pull it;
        // otherwise (system bar shown, or the launcher connected to SystemUI as the recents
        // provider) StatusBarTouchController hands the touch to the shade, which follows the finger.
        launcher.iosStatusBar.handlesNotificationSwipe -> Zone.ANDROID_SHADE
        else -> Zone.NONE
    }

    /**
     * A swipe down below the top band is ours unless it is meant to pull Android's shade ("Open
     * notifications" as the swipe-down action with the Orchard Notification Center off: then
     * StatusBarTouchController lets the shade follow the finger).
     */
    private fun claimsHomeSwipeDown(): Boolean =
        swipeDownConfig != GestureHandlerConfig.OpenNotifications || NotificationCenterView.isEnabled(launcher)

    override fun onDragStart(start: Boolean) {
        triggered = false
        spotlightDrag = null
        panelDrag = null
        dragDirectionChecked = false
    }

    override fun onDrag(displacement: PointF, motionEvent: MotionEvent): Boolean {
        spotlightDrag?.let {
            it.trackDrag(displacement.y)
            return true
        }
        panelDrag?.let {
            it.trackDrag(displacement.y)
            return true
        }
        if (triggered) return true
        if (!dragDirectionChecked && displacement.y != 0f) {
            dragDirectionChecked = true
            if (displacement.y > 0 && allowDown && beginFollowingDrag()) {
                triggered = true
                spotlightDrag?.trackDrag(displacement.y)
                panelDrag?.trackDrag(displacement.y)
                return true
            }
        }
        // Actions that don't follow the finger: after a short, deliberate drag (or a fling, see
        // onDragEnd), never on a few px of jitter.
        if (abs(displacement.y) >= triggerDistance) trigger(up = displacement.y < 0)
        return true
    }

    /** Starts the panel that follows the finger for this zone; false if there is none / it can't open. */
    private fun beginFollowingDrag(): Boolean {
        if (zone == Zone.CONTROL_CENTER) {
            panelDrag = ControlCenterView.beginDrag(launcher)
        } else if (zone == Zone.NOTIFICATION_CENTRE) {
            panelDrag = NotificationCenterView.beginDrag(launcher, downY)
        } else if (zone == Zone.HOME) {
            if (swipeDownConfig == GestureHandlerConfig.OpenAppSearch) {
                spotlightDrag = SpotlightView.beginDrag(launcher)
            } else if (swipeDownConfig == GestureHandlerConfig.OpenNotifications && NotificationCenterView.isEnabled(launcher)) {
                panelDrag = NotificationCenterView.beginDrag(launcher, 0f)
            }
        }
        return spotlightDrag != null || panelDrag != null
    }

    /** Runs the zone's action once (a fling, or a drag past [triggerDistance]). */
    private fun trigger(up: Boolean) {
        if (triggered) return
        if (up) {
            if (!allowUp) return
            triggered = true
            gestureController.onSwipeUp()
            return
        }
        if (!allowDown) return
        triggered = true
        when (zone) {
            Zone.CONTROL_CENTER -> ControlCenterView.show(launcher)
            Zone.NOTIFICATION_CENTRE -> NotificationCenterView.show(launcher)
            Zone.ANDROID_SHADE -> openSystemShade()
            Zone.HOME -> gestureController.onSwipeDown()
            Zone.NONE -> Unit
        }
    }

    private fun openSystemShade() {
        launcher.lifecycleScope.launch { OpenNotificationsHandler.expandSystemShade(launcher) }
    }

    override fun onDragEnd(velocity: PointF) {
        val drag = panelDrag
        panelDrag = null
        val spotlight = spotlightDrag
        spotlightDrag = null
        if (drag != null) {
            when {
                cancelled && systemTookTopSwipe -> startTakeover(drag)
                // A cancelled gesture never leaves the panel open; a release settles it by velocity / distance.
                cancelled -> drag.cancelDrag()
                else -> {
                    drag.endDrag(velocity.y)
                    // Started on the hidden status bar: Android may have revealed its bar over the
                    // panel meanwhile (without taking the touch). Put it away.
                    if (downOnStatusBar) launcher.iosStatusBar.hideRevealedSystemBar()
                }
            }
        }
        if (spotlight != null) {
            if (cancelled) {
                // Not a release: never open Spotlight (and the keyboard) for a cancelled gesture.
                spotlight.close(true)
            } else {
                // Settles Spotlight open (keyboard up) or closed, by fling velocity or distance.
                spotlight.endDrag(velocity.y)
            }
        }
        // A quick flick shorter than the trigger distance.
        if (!triggered && !cancelled && abs(velocity.y) >= flingVelocity) trigger(up = velocity.y < 0)
        detector.finishedScrolling()
    }

    // ---------------------------------------------------------------------------------------------
    // Android taking a swipe from the very top
    // ---------------------------------------------------------------------------------------------

    /** The CANCEL [ev] is Android taking a downward swipe that started on its hidden status bar. */
    private fun isSystemTakeover(ev: MotionEvent): Boolean =
        downOnStatusBar &&
            axis != Axis.HORIZONTAL &&
            !takeoverStarted &&
            ev.y >= downY - touchSlop &&
            launcher.isInState(LauncherState.NORMAL)

    /**
     * Android took the swipe ([drag]: our panel, if it had started following the finger). Decides
     * after a moment, once it is clear whether Android pulled its shade (the launcher loses the
     * window focus) or only revealed its status bar.
     */
    private fun startTakeover(drag: PanelDrag?) {
        takeoverStarted = true
        val takenZone = zone
        val dragLayer = launcher.dragLayer ?: return
        var checks = 0
        val check = object : Runnable {
            override fun run() {
                if (launcher.isDestroyed) return
                val shadeOpened = !launcher.hasWindowFocus()
                if (!shadeOpened && ++checks < TAKEOVER_CHECKS) {
                    dragLayer.postDelayed(this, TAKEOVER_CHECK_MS)
                    return
                }
                resolveTakeover(takenZone, drag, shadeOpened)
            }
        }
        dragLayer.postDelayed(check, TAKEOVER_CHECK_MS)
    }

    private fun resolveTakeover(takenZone: Zone, drag: PanelDrag?, shadeOpened: Boolean) {
        app.lawnchair.ios.system.OrchardEdgeLog.add("launcher: takeover zone=$takenZone shadeDown=$shadeOpened service=${OrchardSystem.isServiceRunning}")
        if (takenZone == Zone.ANDROID_SHADE) {
            // The user wants Android's shade here: if Android only revealed its bar, pull it.
            if (!shadeOpened) {
                launcher.iosStatusBar.hideRevealedSystemBar()
                openSystemShade()
            }
            return
        }
        val canDismissShade = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && OrchardSystem.isServiceRunning
        when {
            !shadeOpened -> {
                // Only Android's status bar came: put it away, open what the swipe was for.
                launcher.iosStatusBar.hideRevealedSystemBar()
                openTakenPanel(takenZone, drag)
            }

            canDismissShade -> {
                // The launcher's window is under Android's shade: the panel opens in the panel
                // window above it, which also hides the shade while it is put away.
                val panel = when (takenZone) {
                    Zone.CONTROL_CENTER -> app.lawnchair.ios.EdgePanel.CONTROL_CENTER
                    Zone.NOTIFICATION_CENTRE -> app.lawnchair.ios.EdgePanel.NOTIFICATION_CENTER
                    else -> null
                }
                if (panel != null && app.lawnchair.ios.system.OrchardTopEdgePanels.openOverShade(panel)) {
                    drag?.cancelDrag()
                } else {
                    OrchardSystem.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                    openTakenPanel(takenZone, drag)
                }
            }

            else -> {
                // Android's shade is down and can't be put away: no second panel under it.
                drag?.cancelDrag()
                OrchardGestureSetup.onTopSwipeTakenBySystem(launcher)
            }
        }
    }

    private fun openTakenPanel(takenZone: Zone, drag: PanelDrag?) {
        if (drag != null) {
            // Fast enough to open all the way, like a fling.
            drag.endDrag(TAKEOVER_VELOCITY)
            return
        }
        if (!launcher.hasBeenResumed() || !launcher.isInState(LauncherState.NORMAL)) return
        if (AbstractFloatingView.getTopOpenView(launcher) != null) return
        when (takenZone) {
            Zone.CONTROL_CENTER -> ControlCenterView.show(launcher)
            Zone.NOTIFICATION_CENTRE -> NotificationCenterView.show(launcher)
            else -> Unit
        }
    }

    companion object {
        /** A gesture counts as vertical once it is this many times steeper than it is wide (~40°). */
        private const val VERTICAL_RATIO = 1.2f

        /** Drag distance for actions that don't follow the finger. */
        private const val TRIGGER_DISTANCE_DP = 56f

        /** Release velocity for those actions (= the panels' 500 dp/s fling). */
        private const val FLING_VELOCITY_DP_PER_MS = 0.5f

        /** px/ms handed to a panel Android took the swipe from: opens it all the way. */
        private const val TAKEOVER_VELOCITY = 6f

        /** Android's shade takes the window focus within this (checked every [TAKEOVER_CHECK_MS]). */
        private const val TAKEOVER_CHECK_MS = 35L
        private const val TAKEOVER_CHECKS = 17
    }
}
