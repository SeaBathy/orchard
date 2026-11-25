package app.lawnchair.ios

import android.view.View
import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lawnchair.ios.motion.IosProgressSpring
import app.lawnchair.ios.motion.IosSpring

/** The pull-down panels a swipe from the top edge opens. */
enum class EdgePanel {
    /** Top-left: [app.lawnchair.ios.notifications.NotificationCenterView]. */
    NOTIFICATION_CENTER,

    /** Top-right: [ControlCenterView]. */
    CONTROL_CENTER,
}

/**
 * A pull-down panel following a swipe that started outside of it: on the home screen
 * (app.lawnchair.gestures.VerticalSwipeTouchController) or on one of Orchard's top-edge strips
 * (app.lawnchair.ios.system.OrchardTopEdgePanels). Main thread only.
 */
interface PanelDrag {
    /** The finger is now [displacement] px below where the swipe started: the panel follows 1:1. */
    fun trackDrag(displacement: Float)

    /** Released with [velocity] px/ms (positive = down): settles open or closed by fling / distance. */
    fun endDrag(velocity: Float)

    /** The gesture was cancelled (not a release): the panel goes away. */
    fun cancelDrag()
}

/**
 * Where a [PullDownPanel] is shown: the launcher's drag layer (ControlCenterView,
 * NotificationCenterView) or Orchard's overlay window over other apps
 * (app.lawnchair.ios.system.OverlayPanelHost).
 */
internal interface PanelHost {
    /** A view attached to the panel's window, for haptics and the keyboard; null while detached. */
    val anchorView: View?

    /** Height of the area the panel covers, in px. */
    val panelHeight: Float

    /** Whether the panel can animate now (it is on screen and frames are drawn). */
    val canAnimate: Boolean

    /** Blur / dim what is behind the panel by [progress] (0 = closed, 1 = open). */
    fun applyBackdrop(progress: Float)

    /**
     * The panel asks to close (tap outside, swipe up, Back, something launched): close it the
     * host's way, which ends in [PullDownPanel.performClose].
     */
    fun requestClose(animate: Boolean)

    /** The panel is fully closed: take it off the screen. */
    fun onPanelClosed()
}

/**
 * Control Center or Notification Center, independent of where it is shown ([PanelHost]): its
 * state, its open / close animation and its Compose content. Main thread only.
 */
internal interface PullDownPanel : PanelDrag {
    val isOpen: Boolean

    /** Becomes open at progress 0 for a swipe that started at [startY] (screen px); then [trackDrag]. */
    fun beginDrag(startY: Float)

    /** Opens with a spring, no finger involved. */
    fun show()

    /** Animates (or not) to closed, then calls [PanelHost.onPanelClosed]. */
    fun performClose(animate: Boolean)

    /** Stops a running open / close animation (when the host takes the panel away by itself). */
    fun cancelAnimation()

    /** Back: collapse an expanded part first, else close. */
    fun onBackPressed()

    /** The panel's window / view was attached: start live data. */
    fun onAttached()

    /** ...and detached: stop it. */
    fun onDetached()

    @Composable
    fun Content()
}

/**
 * Open / close progress (0..1) of a pull-down panel, set 1:1 by a finger ([snapTo]) and settled
 * by a spring ([settle]). Observable from Compose (read it in draw / layer blocks so moving the
 * panel only redraws) and independent of Compose's frame clock, so a host can drive it before the
 * first frame. [onChange] gets every new value (for the backdrop blur).
 */
internal class PanelProgress(private val onChange: (Float) -> Unit) {

    private val state = mutableFloatStateOf(0f)
    private val spring = IosProgressSpring(onUpdate = ::set)

    val value: Float get() = state.floatValue

    /** A [settle] is running. */
    val isSettling: Boolean get() = spring.isRunning

    @MainThread
    fun snapTo(value: Float) {
        cancel()
        set(value)
    }

    /**
     * Springs to [target] (0 or 1) with [spec] (IosMotion.PANEL_OPEN / PANEL_CLOSE), starting
     * with [velocity] (progress per second, the release velocity: carried into the motion);
     * [onEnd] runs once it gets there (not when cancelled or replaced).
     */
    @MainThread
    fun settle(target: Float, velocity: Float, spec: IosSpring, onEnd: (() -> Unit)? = null) {
        spring.animate(value, target, velocity, spec, onEnd)
    }

    @MainThread
    fun cancel() = spring.cancel()

    private fun set(value: Float) {
        state.floatValue = value
        onChange(value)
    }
}

/**
 * System bar sizes for a panel whose window doesn't get them as insets: an accessibility overlay
 * sits above the status and navigation bars, and windows only get insets of what is above them.
 * The panels use the larger of these and their window insets.
 */
@Immutable
internal data class PanelInsets(val top: Dp = 0.dp, val bottom: Dp = 0.dp)

internal val LocalPanelInsets = staticCompositionLocalOf { PanelInsets() }

/**
 * The reference design: an open Control Center / Notification Center goes away with a swipe up from the bottom of
 * the screen, whatever is under the finger there. A touch that starts in the bottom [zone] and
 * moves up past the touch slop is taken (before the content sees it: taps and sideways swipes
 * still reach it) and reported 1:1 with [onDragBy] (px, negative = up), then [onDragEnd] with
 * the release velocity (px/s, negative = up; 0 for a cancelled gesture).
 */
internal fun Modifier.bottomEdgeCloseDrag(
    zone: Dp,
    onDragBy: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
): Modifier = pointerInput(zone) {
    val zonePx = zone.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.position.y < size.height - zonePx) return@awaitEachGesture
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var dragging = false
        var finished = false
        var totalX = 0f
        var totalY = 0f
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    if (dragging) {
                        finished = true
                        onDragEnd(tracker.calculateVelocity().y)
                        change.consume()
                    }
                    break
                }
                tracker.addPosition(change.uptimeMillis, change.position)
                val delta = change.positionChange()
                if (dragging) {
                    onDragBy(delta.y)
                    change.consume()
                } else {
                    totalX += delta.x
                    totalY += delta.y
                    val slop = viewConfiguration.touchSlop
                    if (totalY < -slop && -totalY > kotlin.math.abs(totalX)) {
                        dragging = true
                        onDragBy(totalY)
                        change.consume()
                    } else if (totalY > slop || kotlin.math.abs(totalX) > slop) {
                        // Downwards or sideways: the content's.
                        break
                    }
                }
            }
        } finally {
            // Cancelled mid-drag: settle by where the panel is.
            if (dragging && !finished) onDragEnd(0f)
        }
    }
}
