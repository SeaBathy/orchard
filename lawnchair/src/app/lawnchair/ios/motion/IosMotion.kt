package app.lawnchair.ios.motion

import android.animation.ValueAnimator
import android.os.Trace
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.dynamicanimation.animation.SpringForce
import app.lawnchair.ios.IosSpringInterpolator
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * One reference spring, given the way SwiftUI / UIKit do it (WWDC23 "Animate with springs"):
 * [response] is the period of the undamped spring in seconds (SwiftUI's `duration` / `response`),
 * [dampingRatio] is 1 for no overshoot (SwiftUI's `1 - bounce`, `dampingFraction`).
 *
 * The same spring for every animation system in Orchard:
 *  - androidx.dynamicanimation ([force]: stiffness = (2π / response)², mass 1),
 *  - ValueAnimator / AnimatorSet ([animator], [interpolator], [settleMs]),
 *  - Compose ([spec]: `spring(dampingRatio, stiffness)`, same mass-1 model).
 */
class IosSpring(
    /** Seconds; the period of the undamped spring. */
    @JvmField val response: Float,
    /** 1 = critically damped (no overshoot); below 1 bounces. */
    @JvmField val dampingRatio: Float,
) {

    /** Stiffness for a unit mass, as androidx SpringForce and Compose spring() take it. */
    @JvmField
    val stiffness: Float = ((2.0 * PI / response) * (2.0 * PI / response)).toFloat()

    /**
     * Duration (ms) for a time-based animator following this spring ([interpolator]): until the
     * spring's envelope is within [SETTLE_EPSILON] of the target. The curve is normalized to
     * land exactly on the target at that time.
     */
    @JvmField
    val settleMs: Long = computeSettleMs(response, dampingRatio)

    // Stateless, so shared by every animator of this spring.
    private val settleInterpolator = IosSpringInterpolator(response, dampingRatio, settleMs, false)
    private val clampedSettleInterpolator = IosSpringInterpolator(response, dampingRatio, settleMs, true)

    /** Interpolator for an animator of [settleMs]; overshoots above 1 when [dampingRatio] < 1. */
    fun interpolator(): IosSpringInterpolator = settleInterpolator

    /** Same, never above 1 (colors, alphas, clips: anything that must not overshoot). */
    fun clampedInterpolator(): IosSpringInterpolator = clampedSettleInterpolator

    /** Interpolator for an animator of [durationMs] (e.g. a duration the caller can't change). */
    fun interpolator(durationMs: Long, clampOvershoot: Boolean = false): IosSpringInterpolator =
        IosSpringInterpolator(response, dampingRatio, durationMs, clampOvershoot)

    /** A ValueAnimator over [values] lasting [settleMs] with this spring's curve. */
    fun animator(vararg values: Float): ValueAnimator = ValueAnimator.ofFloat(*values).also {
        it.duration = settleMs
        it.interpolator = settleInterpolator
    }

    /** androidx.dynamicanimation force towards [finalPosition]. */
    fun force(finalPosition: Float): SpringForce =
        SpringForce(finalPosition).setStiffness(stiffness).setDampingRatio(dampingRatio)

    /** The Compose equivalent: `spring(dampingRatio, stiffness)`. */
    fun <T> spec(visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = dampingRatio, stiffness = stiffness, visibilityThreshold = visibilityThreshold)

    override fun toString(): String = "IosSpring(response=${response}s, damping=$dampingRatio, stiffness=$stiffness)"

    private companion object {
        /** A time-based spring is done once its envelope is within 0.5% of the target. */
        const val SETTLE_EPSILON = 0.005
        const val MAX_SETTLE_SEC = 1.5

        fun computeSettleMs(response: Float, dampingRatio: Float): Long {
            val omega = 2.0 * PI / response
            val zeta = dampingRatio.toDouble().coerceIn(0.05, 1.0)
            var t = 0.0
            while (t < MAX_SETTLE_SEC) {
                val envelope = if (zeta >= 0.999) {
                    (1.0 + omega * t) * exp(-omega * t)
                } else {
                    exp(-zeta * omega * t) / sqrt(1.0 - zeta * zeta)
                }
                if (envelope <= SETTLE_EPSILON) break
                t += 0.002
            }
            return (t * 1000.0).roundToLong().coerceAtLeast(1L)
        }
    }
}

/**
 * Orchard's motion numbers, in one place: every spring and timing that makes the launcher move
 * like the reference design / 18 / 26. Use these instead of local constants so all surfaces feel the same.
 *
 * Sources: WWDC23 "Animate with springs" (SwiftUI `.smooth` = duration 0.5 / bounce 0,
 * `.snappy` = 0.5 / 0.15, `.bouncy` = 0.5 / 0.3; the classic `.spring()` = response 0.55 /
 * damping 0.825; `.interactiveSpring()` = 0.15 / 0.86), WWDC18 "Designing Fluid Interfaces"
 * (critically damped by default, bounce only with momentum, carry the gesture's velocity into
 * the animation, dismiss a bit faster than present) and frame-by-frame measurements of the reference design
 * (app open ≈ 0.45–0.5 s, folder ≈ 0.4 s, page snap ≈ 0.35 s, jiggle ≈ ±2° several swings a
 * second).
 *
 * | spring        | response | damping | stiffness | settle | used by                                 |
 * |---------------|----------|---------|-----------|--------|-----------------------------------------|
 * | SMOOTH        | 0.50 s   | 1.00    | 158       | 592 ms | generic, SwiftUI .smooth                |
 * | SNAPPY        | 0.35 s   | 0.85    | 322       | 390 ms | small UI, SwiftUI .snappy               |
 * | BOUNCY        | 0.50 s   | 0.70    | 158       | 642 ms | SwiftUI .bouncy                         |
 * | INTERACTIVE   | 0.15 s   | 0.86    | 1755      | 166 ms | finger-follow smoothing                 |
 * | APP_OPEN      | 0.45 s   | 0.85    | 195       | 502 ms*| app window from the icon (recents path) |
 * | HOME_ZOOM     | 0.40 s   | 1.00    | 247       | 474 ms | home zoom on app launch / return home   |
 * | PAGE_SNAP     | 0.32 s   | 1.00    | 386       | dist.**| home / folder page snap                 |
 * | PANEL_OPEN    | 0.38 s   | 0.86    | 273       | 420 ms | Spotlight, CC, NC, Today, App Library   |
 * | PANEL_CLOSE   | 0.30 s   | 1.00    | 439       | 356 ms | ...their close (faster, no bounce)      |
 * | FOLDER_OPEN   | 0.36 s   | 0.84    | 305       | 404 ms | folder zooms out of its icon, CC module |
 * | FOLDER_CLOSE  | 0.30 s   | 1.00    | 439       | 356 ms | folder back into its icon               |
 *
 * "settle" is [IosSpring.settleMs] (envelope within 0.5%); 95% of the motion is done after
 * roughly 0.75 × response for the critically damped ones. Overshoot: 0.5–0.8% for the 0.84–0.86
 * springs (only visible with a fling's velocity carried in), none at 1.0.
 * (*) the recents-path launch keeps QuickstepTransitionManager's 500 ms window animation.
 * (**) page snaps run until less than half a pixel is left (IosScrollInterpolator), ~300–450 ms.
 */
object IosMotion {

    // ---------------------------------------------------------------------------------------------
    // Raw numbers (const, so Java and other consts can use them)
    // ---------------------------------------------------------------------------------------------

    /** App launch window spring (Quickstep remote animation, when Orchard is the recents provider). */
    const val APP_OPEN_RESPONSE = 0.45f
    const val APP_OPEN_DAMPING = 0.85f

    /** How much the home screen zooms in (towards the user) behind an opening app. */
    const val HOME_ZOOM_SCALE = 1.06f

    /** Home screen opacity at full zoom: returning home it fades in from here while settling. */
    const val HOME_ZOOM_ALPHA = 0.6f

    /**
     * A page swipe flings to the next page above this finger speed (dp/s). reference pages turn on a
     * light flick; Launcher3 needs 500 dp/s.
     */
    const val PAGE_FLING_THRESHOLD_DP = 300f

    /**
     * The pull-down / slide-in panels open or close on a fling faster than this (dp/s),
     * whatever the distance travelled.
     */
    const val PANEL_FLING_VELOCITY_DP = 500f

    /**
     * Icon press feedback (FastBitmapDrawable, iconloaderlib: it can't depend on this module, so
     * the values are mirrored there): darken by 35% black instantly, fade back in 150 ms.
     */
    const val ICON_PRESS_DARKEN = 0.35f
    const val ICON_PRESS_RELEASE_MS = 150L

    /**
     * Edit mode jiggle (JiggleController): each icon rocks ±[JIGGLE_MIN_ANGLE_DEG]..
     * [JIGGLE_MAX_ANGLE_DEG] degrees, one full rock every [JIGGLE_MIN_PERIOD_MS]..
     * [JIGGLE_MAX_PERIOD_MS] (≈ 3.5–4 Hz, i.e. ~7 swings a second), with a random phase per icon,
     * plus a 0.5 dp bob on a slower, unrelated cycle.
     */
    const val JIGGLE_MIN_ANGLE_DEG = 1.7f
    const val JIGGLE_MAX_ANGLE_DEG = 2.1f
    const val JIGGLE_MIN_PERIOD_MS = 250f
    const val JIGGLE_MAX_PERIOD_MS = 290f
    const val JIGGLE_BOB_DP = 0.5f
    const val JIGGLE_MIN_BOB_PERIOD_MS = 340f
    const val JIGGLE_MAX_BOB_PERIOD_MS = 420f
    const val JIGGLE_RAMP_IN_MS = 120f
    const val JIGGLE_MAX_START_DELAY_MS = 100L

    // ---------------------------------------------------------------------------------------------
    // Springs
    // ---------------------------------------------------------------------------------------------

    /** SwiftUI `.smooth`: no bounce, 0.5 s. */
    @JvmField val SMOOTH = IosSpring(0.50f, 1.00f)

    /** SwiftUI `.snappy`: quick with a touch of bounce. */
    @JvmField val SNAPPY = IosSpring(0.35f, 0.85f)

    /** SwiftUI `.bouncy`. */
    @JvmField val BOUNCY = IosSpring(0.50f, 0.70f)

    /** SwiftUI `.interactiveSpring()`: smooths a value that follows the finger. */
    @JvmField val INTERACTIVE = IosSpring(0.15f, 0.86f)

    /** The app window growing out of its icon (Quickstep remote animation). */
    @JvmField val APP_OPEN = IosSpring(APP_OPEN_RESPONSE, APP_OPEN_DAMPING)

    /**
     * The home screen zoom: in (to [HOME_ZOOM_SCALE]) behind an opening app, and back out from
     * there when the user returns home. Critically damped, like the reference design.
     */
    @JvmField val HOME_ZOOM = IosSpring(0.40f, 1.00f)

    /** Home screen / folder pages snapping into place after a swipe (critically damped). */
    @JvmField val PAGE_SNAP = IosSpring(0.32f, 1.00f)

    /**
     * Spotlight, Control Center, Notification Center, the Today View and the App Library
     * settling open; the release velocity is carried in, so a hard fling overshoots a hair.
     */
    @JvmField val PANEL_OPEN = IosSpring(0.38f, 1.00f)

    /** ...and closing: a bit faster than opening and never bouncing (reference dismissals). */
    @JvmField val PANEL_CLOSE = IosSpring(0.30f, 1.00f)

    /** A folder zooming out of its icon (also Control Center modules expanding). */
    @JvmField val FOLDER_OPEN = IosSpring(0.36f, 0.84f)

    /** ...and back into it. */
    @JvmField val FOLDER_CLOSE = IosSpring(0.30f, 1.00f)

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    /** The open or close spring of a panel. */
    @JvmStatic
    fun panel(opening: Boolean): IosSpring = if (opening) PANEL_OPEN else PANEL_CLOSE

    /** The open or close spring of a folder. */
    @JvmStatic
    fun folder(opening: Boolean): IosSpring = if (opening) FOLDER_OPEN else FOLDER_CLOSE

    /**
     * A finger velocity (px/s) as progress per second for a gesture that covers [distancePx]
     * from progress 0 to 1: what a progress spring's start velocity takes.
     */
    @JvmStatic
    fun progressVelocity(pxPerSecond: Float, distancePx: Float): Float =
        if (distancePx <= 0f) 0f else pxPerSecond / distancePx
}

/**
 * Runs [block] inside a systrace / Perfetto section named [section] (e.g. an overlay's creation
 * and first composition, to compare first and later openings).
 */
internal inline fun <T> traceSection(section: String, block: () -> T): T {
    Trace.beginSection(section)
    try {
        return block()
    } finally {
        Trace.endSection()
    }
}
