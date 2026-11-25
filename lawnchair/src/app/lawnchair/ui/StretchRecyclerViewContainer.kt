package app.lawnchair.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import android.widget.EdgeEffect
import androidx.recyclerview.widget.RecyclerView
import com.android.launcher3.Utilities
import com.android.launcher3.allapps.ActivityAllAppsContainerView
import com.android.launcher3.util.RubberBandEdgeEffect
import com.android.launcher3.workprofile.PersonalWorkPagedView

open class StretchRecyclerViewContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : StretchRelativeLayout(context, attrs, defStyleAttr) {

    private val childEffect = StretchEdgeEffect(context, { invalidate() }, { postInvalidateOnAnimation() })

    // Android 12+: Orchard rubber band instead of the platform stretch. The lists (the
    // RecyclerViews and the work profile pager) are moved past the edge here, while drawing them,
    // so the header and everything else stay in place.
    private val rubberBandTop = RubberBandEdgeEffect(context) { postInvalidateOnAnimation() }
    private val rubberBandBottom = RubberBandEdgeEffect(context) { postInvalidateOnAnimation() }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child !is RecyclerView && child !is PersonalWorkPagedView) {
            return super.drawChild(canvas, child, drawingTime)
        }
        if (Utilities.ATLEAST_S) {
            val shift = rubberBandShift()
            if (shift == 0f) return super.drawChild(canvas, child, drawingTime)
            val save = canvas.save()
            canvas.translate(0f, shift)
            val result = super.drawChild(canvas, child, drawingTime)
            canvas.restoreToCount(save)
            return result
        }

        return if (!childEffect.isFinished) {
            val save = canvas.save()
            clipChild(canvas, child)
            childEffect.setSize(width, height)
            childEffect.applyStretch(canvas, StretchEdgeEffect.POSITION_BOTTOM)
            val result = super.drawChild(canvas, child, drawingTime)
            canvas.restoreToCount(save)
            result
        } else {
            super.drawChild(canvas, child, drawingTime)
        }
    }

    /** Current rubber band offset of the lists (positive: pulled down past the top). */
    private fun rubberBandShift(): Float {
        var shift = 0f
        if (!rubberBandTop.isFinished) shift += rubberBandTop.getOffset(height)
        if (!rubberBandBottom.isFinished) shift -= rubberBandBottom.getOffset(height)
        return shift
    }

    override fun createEdgeEffectFactory(): RecyclerView.EdgeEffectFactory {
        if (Utilities.ATLEAST_S) {
            return object : RecyclerView.EdgeEffectFactory() {
                override fun createEdgeEffect(view: RecyclerView, direction: Int): EdgeEffect {
                    return when (direction) {
                        DIRECTION_TOP -> rubberBandTop
                        DIRECTION_BOTTOM -> rubberBandBottom
                        else -> super.createEdgeEffect(view, direction)
                    }
                }
            }
        }
        return object : RecyclerView.EdgeEffectFactory() {
            override fun createEdgeEffect(view: RecyclerView, direction: Int): EdgeEffect {
                return when (direction) {
                    DIRECTION_TOP -> edgeEffectTop
                    DIRECTION_BOTTOM -> childEffect
                    else -> super.createEdgeEffect(view, direction)
                }
            }
        }
    }

    // The drawer's own overshoot (pulled up past fully open, or opened with a fling) moves the
    // lists the same way on Android 12+, instead of stretching the whole container.
    override fun absorbSwipeUpVelocity(velocity: Int) {
        if (Utilities.ATLEAST_S) {
            rubberBandBottom.onAbsorb(velocity)
            invalidate()
        } else {
            super.absorbSwipeUpVelocity(velocity)
        }
    }

    override fun absorbPullDeltaDistance(deltaDistance: Float, displacement: Float) {
        if (Utilities.ATLEAST_S) {
            // ActivityAllAppsContainerView#onPull passes the drawer's whole overshoot so far
            // (scaled by PULL_MULTIPLIER), not a delta: rubber band that overshoot.
            val pull = deltaDistance / ActivityAllAppsContainerView.PULL_MULTIPLIER
            rubberBandBottom.onPullDistance(pull - rubberBandBottom.distance, displacement)
            invalidate()
        } else {
            super.absorbPullDeltaDistance(deltaDistance, displacement)
        }
    }

    override fun onRelease() {
        if (Utilities.ATLEAST_S) {
            rubberBandBottom.onRelease()
            invalidate()
        } else {
            super.onRelease()
        }
    }

    open fun clipChild(canvas: Canvas, child: View) {
        canvas.clipRect(child.left, child.top, child.right, child.bottom)
    }
}
