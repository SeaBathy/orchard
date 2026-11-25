package app.lawnchair.ios

import android.view.animation.Interpolator
import app.lawnchair.ios.motion.IosMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * An interpolator following a damped spring, specified the way the reference design (SwiftUI/UIKit) does: a
 * [response] (the period of the undamped spring, in seconds) and a [dampingRatio] (1 = no
 * overshoot). [durationMs] is the duration of the animation it is used with, which should be
 * long enough for the spring to settle (roughly 1.1–1.5 × [response]); the curve is normalized
 * to end exactly at 1.
 *
 * With [clampOvershoot], values above 1 are clamped (for properties that must not overshoot,
 * e.g. a window crop or corner radius).
 */
class IosSpringInterpolator @JvmOverloads constructor(
    response: Float,
    dampingRatio: Float,
    private val durationMs: Long,
    private val clampOvershoot: Boolean = false,
) : Interpolator {

    private val omega = 2.0 * PI / response
    private val zeta = dampingRatio.toDouble().coerceIn(0.05, 1.0)
    private val dampedOmega = omega * sqrt(1.0 - zeta * zeta)
    private val end = raw(1f)

    override fun getInterpolation(input: Float): Float {
        if (input <= 0f) return 0f
        if (input >= 1f) return 1f
        val value = (raw(input) / end).toFloat()
        return if (clampOvershoot) value.coerceIn(0f, 1f) else value
    }

    private fun raw(input: Float): Double {
        val t = input * durationMs / 1000.0
        val decay = exp(-zeta * omega * t)
        return if (zeta >= 1.0 || dampedOmega <= 0.0) {
            1.0 - decay * (1.0 + omega * t)
        } else {
            1.0 - decay * (cos(dampedOmega * t) + zeta * omega / dampedOmega * sin(dampedOmega * t))
        }
    }

    companion object {
        // The numbers live in app.lawnchair.ios.motion.IosMotion (one table for all of Orchard's
        // motion); these stay for the Java callers (QuickstepTransitionManager).

        /** The app launch spring: ~0.45s response, ~0.85 damping. */
        const val APP_LAUNCH_RESPONSE = IosMotion.APP_OPEN_RESPONSE
        const val APP_LAUNCH_DAMPING_RATIO = IosMotion.APP_OPEN_DAMPING

        /** How much the home screen zooms in (towards the user) behind an opening app. */
        const val APP_LAUNCH_HOME_ZOOM = IosMotion.HOME_ZOOM_SCALE
    }
}
