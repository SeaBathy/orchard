package app.lawnchair.ios.motion

import android.animation.TimeInterpolator
import android.view.animation.Interpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * The interpolator of a paged view's [android.widget.OverScroller] (which takes one interpolator
 * for its lifetime), switchable per scroll: the view's usual [fallback] curve, or — for page
 * snaps — a critically damped [IosSpring] that starts at the finger's release velocity, like
 * UIScrollView paging on the reference design. Main thread only (configure right before startScroll).
 *
 * For a critically damped spring travelling a distance d with start velocity v0 (towards the
 * target), the progress is `p(t) = 1 - (1 + (ω - u) t) e^(-ω t)` with ω = 2π / response and
 * u = v0 / d. u is kept within 0..ω, so the page never moves backwards first nor passes the
 * target (it never overscrolls an edge).
 */
class IosScrollInterpolator(private val fallback: TimeInterpolator) : Interpolator {

    private var springActive = false
    private var omega = 0.0
    private var u = 0.0
    private var durationSec = 0.0
    private var norm = 1.0

    /** The next scroll uses the [fallback] curve. */
    fun useFallback() {
        springActive = false
    }

    /**
     * The next scroll of [distancePx] (signed scroll delta) is a spring starting at
     * [velocityPxPerSec] (signed, in scroll coordinates: positive = scroll value increasing).
     * Returns the duration (ms) to pass to startScroll: until less than half a pixel is left.
     */
    fun useSpring(distancePx: Int, velocityPxPerSec: Float, spring: IosSpring): Int {
        val distance = abs(distancePx).toDouble()
        if (distance < 1.0) {
            springActive = false
            return 0
        }
        val w = 2.0 * PI / spring.response
        val towardsTarget = if (distancePx > 0) velocityPxPerSec.toDouble() else -velocityPxPerSec.toDouble()
        omega = w
        u = (towardsTarget / distance).coerceIn(0.0, w)
        val epsilon = HALF_PIXEL / distance
        var t = 0.0
        while (t < MAX_DURATION_SEC && remaining(t) > epsilon) t += STEP_SEC
        durationSec = t.coerceAtLeast(STEP_SEC)
        norm = (1.0 - remaining(durationSec)).coerceAtLeast(1e-3)
        springActive = true
        return (durationSec * 1000.0).roundToInt()
    }

    private fun remaining(t: Double): Double = (1.0 + (omega - u) * t) * exp(-omega * t)

    override fun getInterpolation(input: Float): Float {
        if (!springActive) return fallback.getInterpolation(input)
        if (input <= 0f) return 0f
        if (input >= 1f) return 1f
        val t = input * durationSec
        return ((1.0 - remaining(t)) / norm).toFloat()
    }

    private companion object {
        const val HALF_PIXEL = 0.5
        const val STEP_SEC = 0.004
        const val MAX_DURATION_SEC = 0.7
    }
}
