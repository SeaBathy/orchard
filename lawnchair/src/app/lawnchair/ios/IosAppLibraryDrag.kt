package app.lawnchair.ios

import android.annotation.SuppressLint
import android.graphics.Rect
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import com.android.launcher3.DragSource
import com.android.launcher3.DropTarget
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings
import com.android.launcher3.LauncherState
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.dragndrop.DragOptions
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.views.BaseDragLayer

/**
 * Reorganising the App Library by dragging (Orchard's own: the reference design only lets you drag an app
 * out to the Home Screen).
 *
 * Touch and hold an app in the App Library and start to move it: the Library stays open and its
 * icons jiggle. Dropping the app on another group moves it there for good (see
 * [IosAppLibrary.setCategoryOverride]); holding it at the left or right edge of the screen for a
 * moment goes on to the Home Screen, where it is placed like before. Letting go anywhere else
 * puts it back.
 *
 * The drag itself is the launcher's own (DragController): this is only an extra drop target that
 * covers the screen while the Library has the drag, plus the decision not to leave for the Home
 * Screen when the drag starts (see Workspace#onDragStart).
 */
object IosAppLibraryDrag {

    /** How long the icon has to rest at a side edge before the Home Screen takes over. */
    private const val EDGE_HOLD_MS = 420L
    private const val EDGE_DP = 30f
    private const val SCROLL_ZONE_FRACTION = 0.13f
    private const val SCROLL_STEP_DP = 9f

    /** True while a drag is being handled inside the App Library. */
    @JvmStatic
    var active = false
        private set

    private var dragged: ItemInfo? = null
    private var target: LibraryDropView? = null

    /** Whether [info] is the app being dragged right now (its own icon is hidden meanwhile). */
    @JvmStatic
    fun isDragged(info: ItemInfo?): Boolean {
        val current = dragged ?: return false
        if (!active || info == null) return false
        return info.targetComponent == current.targetComponent && info.user == current.user
    }

    /**
     * Called when a drag starts (Workspace#onDragStart).
     *
     * @return true if the App Library keeps the drag, so the launcher must not go to the Home
     * Screen now.
     */
    @JvmStatic
    fun onDragStart(launcher: Launcher, dragObject: DropTarget.DragObject): Boolean {
        if (active) return true
        val appsView = launcher.appsView ?: return false
        val source: DragSource? = dragObject.dragSource
        if (source !== appsView) return false
        if (!IosAppLibrary.isEnabled(launcher)) return false
        if (!launcher.isInState(LauncherState.ALL_APPS)) return false
        if (appsView.isSearching) return false
        val info = dragObject.dragInfo ?: return false
        if (info.itemType != LauncherSettings.Favorites.ITEM_TYPE_APPLICATION) return false
        if (info.targetComponent == null) return false
        val list = appsView.activeRecyclerView ?: return false
        if (list.apps !is AppLibraryHost) return false

        active = true
        dragged = info
        val view = LibraryDropView(launcher, list)
        target = view
        launcher.dragLayer.addView(
            view,
            BaseDragLayer.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        val controller = launcher.dragController
        controller.addDropTarget(view)
        controller.addDragListener(object : DragController.DragListener {
            override fun onDragStart(dragObject: DropTarget.DragObject, options: DragOptions) = Unit

            override fun onDragEnd() {
                controller.removeDragListener(this)
                finish(launcher)
            }
        })
        // The whole Library, every group shown (also the ones with no apps yet), jiggling.
        val host = list.apps as AppLibraryHost
        // Showing the empty groups rebuilds the list, which used to leave it scrolled a little
        // (the "App Library" title pushed off the top): it goes back to where it was.
        val wasAtTop = !list.canScrollVertically(-1)
        val collapsed = host.collapseExpandedCategory()
        if (!collapsed) host.onAppLibraryDataChanged()
        if (collapsed || wasAtTop) {
            list.scrollToTop()
            list.post { if (active) list.scrollToTop() }
        }
        syncJiggle(list)
        // The "Cancel / Remove" bar belongs to dragging on the Home Screen: not shown here.
        launcher.dragLayer.post { if (active) launcher.dropTargetBar?.animateToVisibility(false) }
        return true
    }

    /** The drag is over, or the Home Screen has taken it. */
    private fun finish(launcher: Launcher) {
        val view = target
        target = null
        val wasActive = active
        active = false
        dragged = null
        if (view != null) {
            view.release()
            launcher.dragController.removeDropTarget(view)
            (view.parent as? ViewGroup)?.removeView(view)
            syncJiggle(view.list)
            if (wasActive) (view.list.apps as? AppLibraryHost)?.onAppLibraryDataChanged()
        }
    }

    /** Starts or stops the jiggle of every tile on screen, to match [active]. */
    private fun syncJiggle(list: RecyclerView) {
        for (i in 0 until list.childCount) {
            (list.getChildAt(i) as? AppLibraryTileRowView)?.syncDragState()
        }
    }

    /** The full-screen drop target that exists while the Library has the drag. */
    @SuppressLint("ViewConstructor")
    private class LibraryDropView(
        private val launcher: Launcher,
        val list: com.android.launcher3.allapps.AllAppsRecyclerView,
    ) : FrameLayout(launcher), DropTarget {

        private var enabled = true
        private var hovered: AppLibraryTileView? = null
        private var lastX = -1
        private var lastY = -1
        private val tileRect = Rect()
        private val edge = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, EDGE_DP, resources.displayMetrics)
        private val scrollStep =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, SCROLL_STEP_DP, resources.displayMetrics).toInt()

        private val goHome = Runnable { handOffToHome() }
        private val autoScroll = object : Runnable {
            override fun run() {
                if (!enabled || lastY < 0) return
                val zone = (screenHeight() * SCROLL_ZONE_FRACTION).toInt()
                val dy = when {
                    lastY < topInset() + zone -> -scrollStep
                    lastY > screenHeight() - zone -> scrollStep
                    else -> 0
                }
                if (dy != 0 && list.canScrollVertically(dy)) {
                    list.scrollBy(0, dy)
                    updateHover(lastX, lastY)
                    postOnAnimation(this)
                } else {
                    scrolling = false
                }
            }
        }
        private var scrolling = false
        private var edgePending = false

        init {
            // Never in the way of touches: the drag controller reads them from the drag layer.
            isClickable = false
            isFocusable = false
        }

        private fun topInset(): Int = launcher.deviceProfile.insets.top

        // The drag layer's size: this view itself has none yet when the first event arrives.
        private fun screenWidth(): Int = launcher.dragLayer.width

        private fun screenHeight(): Int = launcher.dragLayer.height

        fun release() {
            enabled = false
            removeCallbacks(goHome)
            removeCallbacks(autoScroll)
            setHovered(null)
        }

        private fun handOffToHome() {
            if (!enabled) return
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            // From here on it is the launcher's ordinary "drag to the Home Screen".
            release()
            visibility = GONE
            IosAppLibraryDrag.finish(launcher)
            launcher.dropTargetBar?.animateToVisibility(true)
            launcher.stateManager.goToState(LauncherState.SPRING_LOADED)
        }

        private fun setHovered(tile: AppLibraryTileView?) {
            if (hovered === tile) return
            hovered?.setDropHighlighted(false)
            hovered = tile
            tile?.setDropHighlighted(true)
            if (tile != null) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }

        /** The group under the finger, if an app can be moved into it. */
        private fun updateHover(x: Int, y: Int) {
            var found: AppLibraryTileView? = null
            val listLocation = IntArray(2)
            val myLocation = IntArray(2)
            getLocationInWindow(myLocation)
            val windowX = x + myLocation[0]
            val windowY = y + myLocation[1]
            list.getLocationInWindow(listLocation)
            if (windowY >= listLocation[1] && windowY <= listLocation[1] + list.height) {
                outer@ for (i in 0 until list.childCount) {
                    val row = list.getChildAt(i) as? AppLibraryTileRowView ?: continue
                    for (tile in row.tileViews) {
                        if (tile.visibility != VISIBLE || tile.category() == null) continue
                        tile.squareInWindow(tileRect)
                        if (tileRect.contains(windowX, windowY)) {
                            found = tile
                            break@outer
                        }
                    }
                }
            }
            setHovered(found)
        }

        // ---- DropTarget ----

        override fun isDropEnabled(): Boolean = enabled && IosAppLibraryDrag.active

        override fun onDragEnter(dragObject: DropTarget.DragObject) = Unit

        override fun onDragOver(dragObject: DropTarget.DragObject) {
            if (!enabled) return
            lastX = dragObject.x
            lastY = dragObject.y
            val atEdge = lastX < edge || lastX > screenWidth() - edge
            if (atEdge) {
                setHovered(null)
                if (!edgePending) {
                    edgePending = true
                    postDelayed(goHome, EDGE_HOLD_MS)
                }
                return
            }
            edgePending = false
            removeCallbacks(goHome)
            updateHover(lastX, lastY)
            val zone = (screenHeight() * SCROLL_ZONE_FRACTION).toInt()
            val inScrollZone = lastY < topInset() + zone || lastY > screenHeight() - zone
            if (inScrollZone && !scrolling) {
                scrolling = true
                postOnAnimation(autoScroll)
            }
        }

        override fun onDragExit(dragObject: DropTarget.DragObject) {
            edgePending = false
            removeCallbacks(goHome)
            setHovered(null)
        }

        override fun acceptDrop(dragObject: DropTarget.DragObject): Boolean = true

        override fun onDrop(dragObject: DropTarget.DragObject, options: DragOptions) {
            // The drag controller says "exit" just before "drop", which clears the highlight:
            // look again at where the finger was.
            if (lastX >= 0) updateHover(lastX, lastY)
            val tile = hovered
            val category = tile?.category()
            val info = dragObject.dragInfo
            // The picture of the icon goes away at once; the groups are drawn again with the app
            // in its new place (or back where it was).
            dragObject.deferDragViewCleanupPostAnimation = false
            if (category != null && info != null) {
                IosAppLibrary.setCategoryOverride(context, info, category)
                performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            }
            setHovered(null)
        }

        override fun prepareAccessibilityDrop() = Unit

        override fun getHitRectRelativeToDragLayer(outRect: Rect) {
            outRect.set(0, 0, launcher.dragLayer.width, launcher.dragLayer.height)
        }
    }
}
