package app.lawnchair.ios.statusbar

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.DisplayCutout
import android.view.View
import com.android.launcher3.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Geometry of the Orchard status bar row: its height and the two "ears" left and right of
 * the camera cutout. Like on a notched phone, the time is centered in the left ear and the
 * indicators in the right one; the edit mode "+" / "Done" pills use the same ears.
 *
 * Without a top cutout (or with a small hole punch) a virtual Dynamic Island is assumed in the
 * middle, so the layout stays symmetrical. A corner cutout only shortens the ear it sits in.
 */
class IosStatusBarLayout(
    val width: Int,
    val height: Int,
    val leftStart: Int,
    val leftEnd: Int,
    val rightStart: Int,
    val rightEnd: Int,
) {
    val leftCenter: Float get() = (leftStart + leftEnd) / 2f
    val rightCenter: Float get() = (rightStart + rightEnd) / 2f

    /** Top of an item of [itemHeight] centered vertically in the row, never above the screen. */
    fun centeredTop(itemHeight: Int): Int = max(0, (height - itemHeight) / 2)

    companion object {
        // Never let the virtual island take more than this part of a (narrow) screen.
        private const val MAX_ISLAND_FRACTION = 0.34f

        fun compute(
            context: Context,
            width: Int,
            height: Int,
            insets: Rect,
            cutout: DisplayCutout?,
        ): IosStatusBarLayout {
            val res = context.resources
            val edge = res.getDimensionPixelSize(R.dimen.ios_status_bar_edge_padding)
            val gap = res.getDimensionPixelSize(R.dimen.ios_status_bar_cutout_gap)
            val islandHalf = min(
                res.getDimensionPixelSize(R.dimen.ios_status_bar_virtual_island_width) / 2,
                (width * MAX_ISLAND_FRACTION / 2).roundToInt(),
            )
            val mid = width / 2
            var leftStart = insets.left + edge
            var leftEnd = mid - islandHalf
            var rightStart = mid + islandHalf
            var rightEnd = width - insets.right - edge

            for (rect in topCutouts(cutout, height)) {
                val central = rect.left < mid + islandHalf && rect.right > mid - islandHalf
                when {
                    central -> {
                        leftEnd = min(leftEnd, rect.left - gap)
                        rightStart = max(rightStart, rect.right + gap)
                    }
                    rect.centerX() < mid -> leftStart = max(leftStart, rect.right + gap)
                    else -> rightEnd = min(rightEnd, rect.left - gap)
                }
            }
            if (leftEnd < leftStart) leftEnd = leftStart
            if (rightStart > rightEnd) rightStart = rightEnd
            return IosStatusBarLayout(width, height, leftStart, leftEnd, rightStart, rightEnd)
        }

        /** Layout for a row of [width] x [height] at the top of [view]'s window. */
        fun forView(view: View, width: Int, height: Int, insets: Rect): IosStatusBarLayout {
            val cutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                view.rootWindowInsets?.displayCutout
            } else {
                null
            }
            return compute(view.context, width, height, insets, cutout)
        }

        /** Cutout rects (in window coordinates) that reach into the status bar row. */
        private fun topCutouts(cutout: DisplayCutout?, barHeight: Int): List<Rect> {
            if (cutout == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return emptyList()
            return cutout.boundingRects.filter { !it.isEmpty && it.top < barHeight && it.bottom > 0 }
        }
    }
}
