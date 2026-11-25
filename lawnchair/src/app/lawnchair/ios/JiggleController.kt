package app.lawnchair.ios

import android.animation.TimeAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.AnimationUtils
import app.lawnchair.ios.motion.IosMotion
import com.android.launcher3.BubbleTextView
import com.android.launcher3.CellLayout
import com.android.launcher3.DropTarget
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.Reorderable
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.dragndrop.DragOptions
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.util.MultiTranslateDelegate
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Orchard "jiggle" while the home screen is being edited: icons and folders
 * wobble while an item is dragged (spring loaded) or in edit mode.
 *
 * Like the reference design, each icon rocks with a sine-eased rotation (about ±1.5–2°, a cycle every ~250–300ms)
 * and bobs up and down by ~0.5dp on a different, slower cycle, each with its own random phase, so
 * neighbors never move in sync. A single [TimeAnimator] drives every icon; the vertical bob goes
 * through the icon's [MultiTranslateDelegate] so it never fights reorder/drop animations.
 */
class JiggleController(private val launcher: Launcher) :
    StateManager.StateListener<LauncherState>,
    DragController.DragListener {

    private val density = launcher.resources.displayMetrics.density

    /** Per icon parameters, picked at random when the icon starts jiggling. */
    private inner class Jiggle(val view: View, val startTime: Long) {
        val angle = MIN_ANGLE + Random.nextFloat() * (MAX_ANGLE - MIN_ANGLE)
        val rotationPeriod = MIN_ROTATION_PERIOD + Random.nextFloat() * (MAX_ROTATION_PERIOD - MIN_ROTATION_PERIOD)
        val rotationPhase = Random.nextFloat() * TWO_PI
        val bob = BOB_DP * density
        val bobPeriod = MIN_BOB_PERIOD + Random.nextFloat() * (MAX_BOB_PERIOD - MIN_BOB_PERIOD)
        val bobPhase = Random.nextFloat() * TWO_PI

        private val bobProperty =
            (view as? Reorderable)?.translateDelegate?.getTranslationY(MultiTranslateDelegate.INDEX_JIGGLE_ANIM)

        fun update(now: Long) {
            val t = (now - startTime).toFloat()
            // Ease in, so icons don't snap to an angle when the jiggle starts.
            val envelope = min(1f, t / RAMP_IN_MS)
            view.rotation = envelope * angle * sin(TWO_PI * t / rotationPeriod + rotationPhase)
            bobProperty?.value = envelope * bob * sin(TWO_PI * t / bobPeriod + bobPhase)
        }

        fun reset() {
            view.rotation = 0f
            bobProperty?.value = 0f
        }
    }

    private val jiggles = mutableMapOf<View, Jiggle>()

    /** The values of [jiggles], walked by index every frame (no iterator allocation per frame). */
    private val jiggleList = ArrayList<Jiggle>()
    private var animator: TimeAnimator? = null

    private fun removeJiggle(view: View): Jiggle? = jiggles.remove(view)?.also { jiggleList.remove(it) }

    // Like androidx doOnDetach, but removable in stop() so listeners don't pile up on views
    // that stay attached across edit sessions: an icon removed while editing (or re-parented
    // by a drop, which onDragEnd re-jiggles) must not keep being animated.
    private val detachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {}

        override fun onViewDetachedFromWindow(v: View) {
            v.removeOnAttachStateChangeListener(this)
            removeJiggle(v)?.reset()
            if (jiggles.isEmpty()) stopAnimator()
        }
    }

    init {
        launcher.dragController.addDragListener(this)
        controllers[launcher] = this
    }

    override fun onDragStart(dragObject: DropTarget.DragObject?, options: DragOptions?) {}

    // Icons can be added or removed by a drop (e.g. dragged out of a folder): re-scan.
    override fun onDragEnd() {
        if (!isEditState(launcher.stateManager.state)) return
        jiggles.keys.filter { !it.isAttachedToWindow }.forEach { view ->
            view.removeOnAttachStateChangeListener(detachListener)
            removeJiggle(view)?.reset()
        }
        start()
    }

    override fun onStateTransitionStart(toState: LauncherState) {
        if (!isEditState(toState)) stop()
    }

    override fun onStateTransitionComplete(finalState: LauncherState) {
        if (isEditState(finalState)) start() else stop()
    }

    private fun isEditState(state: LauncherState) =
        state == LauncherState.SPRING_LOADED || state == LauncherState.EDIT_MODE

    private fun start() {
        // Respect "Remove animations": no endless motion.
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val workspace = launcher.workspace ?: return
        for (i in 0 until workspace.pageCount) {
            (workspace.getPageAt(i) as? CellLayout)?.let(::jiggleChildren)
        }
        launcher.hotseat?.let(::jiggleChildren)
        if (jiggles.isNotEmpty() && animator == null) {
            animator = TimeAnimator().apply {
                setTimeListener { _, _, _ -> updateAll() }
                start()
            }
        }
    }

    private fun jiggleChildren(cellLayout: CellLayout) {
        val container = cellLayout.shortcutsAndWidgets
        val now = currentTime()
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if ((child is BubbleTextView || child is FolderIcon) && child !in jiggles) {
                child.removeOnAttachStateChangeListener(detachListener)
                child.addOnAttachStateChangeListener(detachListener)
                // Staggered start, like the reference design: icons don't all begin on the same frame.
                val jiggle = Jiggle(child, now + Random.nextLong(MAX_START_DELAY_MS))
                jiggles[child] = jiggle
                jiggleList.add(jiggle)
            }
        }
    }

    private fun updateAll() {
        val now = currentTime()
        for (i in jiggleList.indices) {
            val jiggle = jiggleList[i]
            if (now >= jiggle.startTime) jiggle.update(now)
        }
    }

    private fun currentTime() = AnimationUtils.currentAnimationTimeMillis()

    private fun stopAnimator() {
        animator?.cancel()
        animator = null
    }

    fun stop() {
        stopAnimator()
        jiggles.forEach { (view, jiggle) ->
            view.removeOnAttachStateChangeListener(detachListener)
            jiggle.reset()
        }
        jiggles.clear()
        jiggleList.clear()
    }

    private companion object {
        const val TWO_PI = 6.2831855f

        // The numbers are in IosMotion (Orchard's single motion table).
        // Rotation: about ±2°, one full rock every 250–290ms (~7 swings a second).
        const val MIN_ANGLE = IosMotion.JIGGLE_MIN_ANGLE_DEG
        const val MAX_ANGLE = IosMotion.JIGGLE_MAX_ANGLE_DEG
        const val MIN_ROTATION_PERIOD = IosMotion.JIGGLE_MIN_PERIOD_MS
        const val MAX_ROTATION_PERIOD = IosMotion.JIGGLE_MAX_PERIOD_MS

        // Vertical bob: ~0.5dp on a slower, unrelated cycle.
        const val BOB_DP = IosMotion.JIGGLE_BOB_DP
        const val MIN_BOB_PERIOD = IosMotion.JIGGLE_MIN_BOB_PERIOD_MS
        const val MAX_BOB_PERIOD = IosMotion.JIGGLE_MAX_BOB_PERIOD_MS

        const val RAMP_IN_MS = IosMotion.JIGGLE_RAMP_IN_MS
        const val MAX_START_DELAY_MS = IosMotion.JIGGLE_MAX_START_DELAY_MS
    }
}

private val controllers = java.util.WeakHashMap<Launcher, JiggleController>()

/**
 * Jiggles the icons that came onto the home screen without a drag (a page shown again or moved by
 * "Edit Pages", a rebind while editing); see [EditModeController.onWorkspaceRebound].
 */
internal fun rescanJiggle(launcher: Launcher) {
    controllers[launcher]?.onDragEnd()
}
