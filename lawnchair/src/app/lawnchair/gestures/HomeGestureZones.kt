package app.lawnchair.gestures

import android.annotation.SuppressLint
import android.graphics.Rect
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import app.lawnchair.ios.notifications.NotificationCenterView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.Utilities
import com.android.launcher3.util.DisplayController
import com.android.launcher3.util.NavigationMode
import kotlin.math.max
import kotlin.math.min

/**
 * Where a swipe on the Home Screen starts decides what it does, as in the reference design:
 *
 * ```
 *  ┌──────────────────────────┬────────────┐  ─┐
 *  │  Notification Center     │  Control   │   │ top band: status bar + 24dp
 *  │  (everything left of     │  Center    │   │ (only swipes DOWN)
 *  │   the right third)       │ right 1/3  │   │
 *  ├──────────────────────────┴────────────┤  ─┘
 *  │                                       │
 *  │   swipe down anywhere (also on        │
 *  │   widgets) ............ Spotlight     │
 *  │   swipe up ............. App Library  │
 *  │                                       │
 *  │ ─ ─ ─ dock icons' centre line ─ ─ ─ ─ │  ← below (gesture navigation): no App
 *  │   dock (lower half)                   │     Library, a home gesture started high
 *  ├───────────────────────────────────────┤  ← system gesture inset + 24dp
 *  │   system home / app switcher gesture  │     never ours
 *  └───────────────────────────────────────┘
 * ```
 *
 * Without Orchard's accessibility service (app.lawnchair.ios.system.OrchardTopEdgePanels), a
 * swipe that starts ON the hidden status bar may be taken by Android itself (it reveals its bar or
 * pulls its shade): VerticalSwipeTouchController notices that (ACTION_CANCEL right after a DOWN in
 * the status bar) and reacts, see there. Coordinates are drag layer (= window = screen) px.
 */
object HomeGestureZones {

    /** The band below the status bar that still counts as "the top edge". */
    private const val TOP_BAND_EXTRA_DP = 64f

    /** Control Center owns this share of the top band, from the right edge (the reference design: the right "ear"). */
    const val CONTROL_CENTER_FRACTION = 1f / 3f

    /** Kept free above the system's own bottom gesture area, for home gestures that start a bit high. */
    private const val BOTTOM_MARGIN_DP = 24f

    /** The status bar height (also while the system bar is hidden), in px. */
    @JvmStatic
    fun statusBarHeight(launcher: Launcher): Int {
        val top = launcher.deviceProfile.insets.top
        if (top > 0) return top
        return systemDimen(launcher, "status_bar_height")
    }

    /** Height of the top band where a swipe down opens Notification Center / Control Center. */
    @JvmStatic
    fun topBandHeight(launcher: Launcher): Float =
        statusBarHeight(launcher) + TOP_BAND_EXTRA_DP * launcher.resources.displayMetrics.density

    @JvmStatic
    fun isInTopBand(launcher: Launcher, y: Float): Boolean = y < topBandHeight(launcher)

    /** On the status bar itself, where Android may take the swipe before we see it. */
    @JvmStatic
    fun isOnStatusBar(launcher: Launcher, y: Float): Boolean = y < statusBarHeight(launcher)

    /** The right third of the top band (absolute: the top-right corner also in RTL, like the edge strips). */
    @JvmStatic
    fun isInControlCenterCorner(launcher: Launcher, x: Float): Boolean {
        val width = launcher.dragLayer?.width?.takeIf { it > 0 } ?: launcher.deviceProfile.widthPx
        return x >= width * (1f - CONTROL_CENTER_FRACTION)
    }

    /**
     * The system's bottom gesture area (gesture navigation: the home / app switcher swipe; three
     * buttons: the navigation bar), in px from the bottom of the window.
     */
    @JvmStatic
    fun bottomSystemGestureInset(launcher: Launcher): Int {
        val fallback = launcher.deviceProfile.insets.bottom
        val insets = launcher.dragLayer?.rootWindowInsets ?: return fallback
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> max(
                fallback,
                max(
                    insets.getInsets(WindowInsets.Type.systemGestures()).bottom,
                    max(
                        insets.getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom,
                        insets.getInsets(WindowInsets.Type.navigationBars()).bottom,
                    ),
                ),
            )

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> max(fallback, legacyGestureInsetBottom(insets))

            else -> fallback
        }
    }

    /** Android 10: the gesture insets before WindowInsets.Type existed. */
    @Suppress("DEPRECATION")
    private fun legacyGestureInsetBottom(insets: WindowInsets): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            max(insets.systemGestureInsets.bottom, insets.mandatorySystemGestureInsets.bottom)
        } else {
            0
        }

    /**
     * Whether [y] is in (or just above) the system's bottom gesture area: such swipes are left to
     * the system (home, app switcher), never ours.
     */
    @JvmStatic
    fun isInBottomSystemGestureArea(launcher: Launcher, y: Float): Boolean {
        val height = launcher.dragLayer?.height?.takeIf { it > 0 } ?: return false
        val margin = BOTTOM_MARGIN_DP * launcher.resources.displayMetrics.density
        return y >= height - bottomSystemGestureInset(launcher) - margin
    }

    /**
     * The lower half of the dock (below its icons' centre line), with gesture navigation: a swipe
     * up from there is far more likely a home gesture that started a little high than a request
     * for the App Library. (With buttons there is no home swipe to confuse it with.)
     */
    @JvmStatic
    fun isOnLowerDock(launcher: Launcher, y: Float): Boolean {
        if (DisplayController.getNavigationMode(launcher) != NavigationMode.NO_BUTTON) return false
        val hotseat: View = launcher.hotseat ?: return false
        if (!launcher.isInState(LauncherState.NORMAL)) return false
        val dragLayer = launcher.dragLayer ?: return false
        if (hotseat.visibility != View.VISIBLE || !hotseat.isLaidOut || hotseat.height <= 0) return false
        val rect = Rect()
        dragLayer.getDescendantRectRelativeToSelf(hotseat, rect)
        if (rect.isEmpty) return false
        val contentTop = rect.top + hotseat.paddingTop
        val contentBottom = max(contentTop, rect.bottom - hotseat.paddingBottom)
        val iconsCenter = (contentTop + contentBottom) / 2f
        return y >= min(iconsCenter, rect.bottom.toFloat())
    }

    /**
     * Whether a swipe up starting with [ev] must NOT open the App Library from the Home Screen:
     * it starts in / just above the system's bottom gesture area, or on the lower half of the dock.
     * Touches the launcher's own recents handling marks as coming from the navigation bar
     * (Utilities.EDGE_NAV_BAR, only while Lawnchair is the recents provider) are not affected.
     */
    @JvmStatic
    fun blocksAllAppsSwipe(launcher: Launcher, ev: MotionEvent): Boolean {
        if ((ev.edgeFlags and Utilities.EDGE_NAV_BAR) != 0) return false
        if (!launcher.isInState(LauncherState.NORMAL)) return false
        return isInBottomSystemGestureArea(launcher, ev.y) || isOnLowerDock(launcher, ev.y)
    }

    /**
     * With the Orchard Notification Center on, every swipe down on the Home Screen is Orchard's
     * (VerticalSwipeTouchController): the launcher's StatusBarTouchController, which hands such
     * swipes to Android's shade, stands back. Off, it works as before.
     */
    @JvmStatic
    fun iosPanelsOwnSwipeDown(launcher: Launcher): Boolean = NotificationCenterView.isEnabled(launcher)

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun systemDimen(launcher: Launcher, name: String): Int {
        val res = launcher.resources
        val id = res.getIdentifier(name, "dimen", "android")
        return if (id > 0) runCatching { res.getDimensionPixelSize(id) }.getOrDefault(0) else 0
    }
}
