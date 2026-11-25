package app.lawnchair.ios

import android.content.Context
import android.os.SystemClock
import com.android.launcher3.util.RubberBandEdgeEffect

/**
 * The trailing edge of the home screen pages: on the reference design, swiping left past the last page goes
 * on to the App Library. Here the last page still rubber-bands with the finger
 * ([RubberBandEdgeEffect]); letting go after pulling it far enough, or after a quick flick, runs
 * [open] (the workspace opens the App Library).
 */
class AppLibraryEdgeEffect(
    private val context: Context,
    invalidateOnAnimation: Runnable,
    private val open: Runnable,
) : RubberBandEdgeEffect(context, invalidateOnAnimation) {

    private var pullStartedAt = 0L

    override fun onPullDistance(deltaDistance: Float, displacement: Float): Float {
        if (distance <= 0f) pullStartedAt = SystemClock.uptimeMillis()
        return super.onPullDistance(deltaDistance, displacement)
    }

    override fun onRelease() {
        // Read before the spring takes the pull back.
        val pulled = distance
        val elapsed = SystemClock.uptimeMillis() - pullStartedAt
        super.onRelease()
        val farEnough = pulled >= PULL_FRACTION
        val flicked = pulled >= FLICK_FRACTION && elapsed <= FLICK_MS
        if (!(farEnough || flicked)) return
        val enabled = runCatching {
            app.lawnchair.preferences.PreferenceManager.getInstance(context).iosAppLibrarySwipe.get()
        }.getOrDefault(true)
        if (enabled) open.run()
    }

    private companion object {
        /** Finger travel past the last page, as a share of the page width, that opens the App Library. */
        const val PULL_FRACTION = 0.24f

        /** ...or this much within [FLICK_MS]: a quick flick. */
        const val FLICK_FRACTION = 0.10f
        const val FLICK_MS = 250L
    }
}
