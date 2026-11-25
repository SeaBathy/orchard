package app.lawnchair.ios.motion

import androidx.annotation.MainThread
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation

/**
 * Springs a progress value (usually 0 = closed .. 1 = open) with an [IosSpring], starting from
 * the gesture's velocity: the settle half of "follow the finger, then let go".
 *
 * Physics based (androidx.dynamicanimation), so a fling's velocity carries straight into the
 * motion and an interrupted animation can be picked up by the finger at any time ([cancel]).
 * Independent of Compose's frame clock. Main thread only.
 *
 * @param clamp keep reported values within [min]..[max] (the spring itself may overshoot; the
 *     value then rests at the bound while the spring comes back, which reads as a soft stop).
 */
class IosProgressSpring @JvmOverloads constructor(
    private val min: Float = 0f,
    private val max: Float = 1f,
    private val clamp: Boolean = true,
    private val onUpdate: (Float) -> Unit,
) {

    private val holder = FloatValueHolder()
    private var animation: SpringAnimation? = null

    /** A spring is running. */
    val isRunning: Boolean get() = animation != null

    /**
     * Springs from [from] to [to] with [spring], starting at [velocity] (progress per second,
     * see [IosMotion.progressVelocity]). [onEnd] runs once it gets there (not when cancelled or
     * replaced by another [animate]).
     */
    @MainThread
    @JvmOverloads
    fun animate(from: Float, to: Float, velocity: Float, spring: IosSpring, onEnd: (() -> Unit)? = null) {
        cancel()
        holder.value = from * SCALE
        val anim = SpringAnimation(holder)
        anim.setSpring(spring.force(to * SCALE))
        anim.setStartVelocity(velocity * SCALE)
        anim.setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
        anim.addUpdateListener { _, value, _ -> report(value / SCALE) }
        anim.addEndListener { ended, canceled, _, _ ->
            if (canceled || animation !== ended) return@addEndListener
            animation = null
            report(to)
            onEnd?.invoke()
        }
        animation = anim
        anim.start()
    }

    /** Stops a running spring where it is; its end action doesn't run. */
    @MainThread
    fun cancel() {
        val running = animation ?: return
        animation = null
        running.cancel()
    }

    private fun report(value: Float) {
        onUpdate(if (clamp) value.coerceIn(min, max) else value)
    }

    private companion object {
        /** Spring values are progress × this, so the minimum visible change is 0.001 progress. */
        const val SCALE = 1000f
    }
}
