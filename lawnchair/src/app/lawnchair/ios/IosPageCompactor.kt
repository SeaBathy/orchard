package app.lawnchair.ios

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.CellLayout
import com.android.launcher3.DropTarget
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.LauncherState
import com.android.launcher3.Reorderable
import com.android.launcher3.Workspace
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.dragndrop.DragOptions
import com.android.launcher3.model.data.ItemInfo
import com.patrykmichalik.opto.core.firstBlocking
import java.lang.ref.WeakReference

/**
 * Orchard "no gaps" home screen pages.
 *
 * On reference the icons of a home screen page always flow in reading order from the top-left
 * corner: removing an icon (or dragging it away) makes the following icons slide back, and
 * an icon dropped past the last icon lands right after it. Launcher3 instead leaves holes.
 *
 * - Pages that may have gained a hole are marked dirty: [onWorkspaceChildRemoved] is called by
 *   [CellLayout] whenever a child view is removed from a workspace page (drop-target remove,
 *   edit-mode "Remove from Home Screen", uninstall, drag to another page / the dock / a folder,
 *   folder replaced by its last item, ...), and [onItemDropped] marks the page an item was
 *   dropped on (a Launcher3 reorder can push icons further down).
 * - Once the drag (and its drop animation) has fully ended, the dirty pages are compacted: the
 *   1x1 items (apps, shortcuts, folders, app pairs) are sorted by (cellY, cellX) and moved into
 *   consecutive free cells in row-major order. Widgets and other multi-cell views stay where
 *   they are and are flowed around. The hotseat and untouched pages are never modified.
 * - [snapDropTarget] redirects a drop on an empty cell after the last icon of a page to the
 *   first free cell after that icon.
 *
 * Moves are persisted through [com.android.launcher3.model.ModelWriter.moveItemInDatabase]
 * (which also defers them while a "Remove" can still be undone, so an undo restores the old
 * layout consistently), the views' [CellLayoutLayoutParams] are updated and animated with
 * [CellLayout.animateChildToPosition], and the page's [com.android.launcher3.util.GridOccupancy]
 * is rebuilt from its children.
 *
 * Everything is skipped when [PreferenceManager.iosNoGapLayout] is off.
 */
class IosPageCompactor private constructor(private val launcher: Launcher) :
    DragController.DragListener {

    private val handler = Handler(Looper.getMainLooper())
    private val dirtyPages = LinkedHashSet<CellLayout>()
    private var dragging = false
    private var currentDrag: DropTarget.DragObject? = null
    private var dragSourcePage: CellLayout? = null
    private var flushScheduled = false
    private var retries = 0
    private val flushRunnable = Runnable {
        flushScheduled = false
        flush()
    }

    init {
        launcher.dragController.addDragListener(this)
    }

    override fun onDragStart(dragObject: DropTarget.DragObject?, options: DragOptions?) {
        dragging = true
        cancelFlush()
        currentDrag = dragObject
        // Remember the home screen page the drag started on: a dragged widget is moved into
        // the DragView without CellLayout.removeView, so the removal hook can't see it leave.
        dragSourcePage = null
        val workspace = launcher.workspace ?: return
        if (dragObject != null && dragObject.dragSource === workspace) {
            val cellInfo = workspace.dragInfo
            if (cellInfo != null && cellInfo.container == Favorites.CONTAINER_DESKTOP) {
                dragSourcePage = workspace.getScreenWithId(cellInfo.screenId)
            }
        }
    }

    override fun onDragEnd() {
        dragging = false
        val sourcePage = dragSourcePage
        val drag = currentDrag
        dragSourcePage = null
        currentDrag = null
        if (sourcePage != null && drag != null && !drag.cancelled && isFeatureEnabled(launcher)) {
            dirtyPages += sourcePage
        }
        // Called once the drop (and its animation) is complete; let the drop target and the
        // drag source finish their own bookkeeping first.
        scheduleFlush(0)
    }

    private fun markDirty(layout: CellLayout) {
        if (!isFeatureEnabled(launcher)) return
        dirtyPages += layout
        retries = 0
        if (!dragging) scheduleFlush(0)
    }

    private fun scheduleFlush(delayMs: Long) {
        if (dirtyPages.isEmpty()) return
        if (flushScheduled) handler.removeCallbacks(flushRunnable)
        flushScheduled = true
        handler.postDelayed(flushRunnable, delayMs)
    }

    private fun cancelFlush() {
        if (flushScheduled) {
            handler.removeCallbacks(flushRunnable)
            flushScheduled = false
        }
    }

    private fun flush() {
        if (dirtyPages.isEmpty()) return
        if (launcher.isDestroyed || !isFeatureEnabled(launcher)) {
            dirtyPages.clear()
            return
        }
        // Never while an item is being dragged (its original cell is reserved/unoccupied
        // then): onDragEnd() schedules another flush.
        if (dragging || launcher.dragController.isDragging) return
        // Not while a removal can still be undone: moving the remaining items now would leave
        // the DB inconsistent if Undo reloads it (overlapping cells -> an icon gets deleted).
        // Doesn't use up the retry budget; the snackbar timeout can be long.
        if (AbstractFloatingView.getOpenView<AbstractFloatingView>(launcher, AbstractFloatingView.TYPE_SNACKBAR) != null) {
            scheduleFlush(RETRY_DELAY_MS)
            return
        }
        val workspace: Workspace<*> = launcher.workspace ?: return
        val busy = launcher.isWorkspaceLoading ||
            (launcher.isInState(LauncherState.SPRING_LOADED) && workspace.dragInfo != null)
        if (busy) {
            if (++retries <= MAX_RETRIES) {
                scheduleFlush(RETRY_DELAY_MS)
            } else {
                dirtyPages.clear()
            }
            return
        }
        retries = 0
        val pages = dirtyPages.toList()
        dirtyPages.clear()
        for (page in pages) {
            // Pages removed in the meantime (e.g. stripped because they became empty) or
            // replaced by a rebind are skipped.
            if (page.parent !== workspace) continue
            try {
                compact(workspace, page)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to compact home screen page", e)
            }
        }
    }

    private fun compact(workspace: Workspace<*>, layout: CellLayout) {
        val screenId = workspace.getCellLayoutId(layout)
        // Negative ids are the transient "extra empty" pages shown while dragging.
        if (screenId < 0) return
        // With Lawnchair's widget overlap, icons may sit on top of widgets on purpose.
        if (allowsWidgetOverlap(layout)) return

        val moves = planCompaction(layout) ?: return
        if (moves.isNotEmpty()) {
            val animate = launcher.isStarted
            val writer = launcher.modelWriter
            for (move in moves) {
                val view = move.view
                val lp = view.layoutParams as CellLayoutLayoutParams
                // Keep the temp coordinates in sync: they are used for layout when a
                // previous external drop left useTmpCoords set.
                lp.tmpCellX = move.toX
                lp.tmpCellY = move.toY
                // Sets lp.cellX/Y permanently and slides the view there.
                val animated = animate && view is Reorderable &&
                    layout.animateChildToPosition(
                        view, move.toX, move.toY, SLIDE_DURATION_MS, 0,
                        /* permanent = */ true, /* adjustOccupied = */ false,
                    )
                if (!animated) {
                    lp.cellX = move.toX
                    lp.cellY = move.toY
                    lp.isLockedToGrid = true
                    view.requestLayout()
                }
                writer.moveItemInDatabase(
                    move.info, Favorites.CONTAINER_DESKTOP, screenId, move.toX, move.toY,
                )
            }
            layout.shortcutsAndWidgets.requestLayout()
        }
        // Not dragging, so the occupancy must be exactly the union of the children's cells.
        rebuildOccupancy(layout)
    }

    /**
     * Returns the moves that put the page's 1x1 items in consecutive cells in reading order,
     * flowing around widgets; or null if the page looks inconsistent and should be left alone.
     */
    private fun planCompaction(layout: CellLayout): List<CompactorMove>? {
        val countX = layout.countX
        val countY = layout.countY
        val grid = CompactorPageGrid.of(layout, exclude = null)
        val icons = grid.icons.sortedWith(compareBy<CompactorIcon>({ it.y }, { it.x }))

        val moves = ArrayList<CompactorMove>()
        var index = 0
        for (icon in icons) {
            while (index < countX * countY && grid.obstacles[index % countX][index / countX]) {
                index++
            }
            if (index >= countX * countY) return null // more icons than free cells
            val toX = index % countX
            val toY = index / countX
            if (toX != icon.x || toY != icon.y) {
                moves += CompactorMove(icon.view, icon.info, toX, toY)
            }
            index++
        }
        return moves
    }

    private fun rebuildOccupancy(layout: CellLayout) {
        layout.occupied.clear()
        val container = layout.shortcutsAndWidgets
        for (i in 0 until container.childCount) {
            layout.markCellsAsOccupiedForView(container.getChildAt(i))
        }
    }

    companion object {
        private var current: WeakReference<IosPageCompactor>? = null

        /** Starts tracking drags for [launcher]; call once from the launcher's onCreate. */
        @JvmStatic
        fun install(launcher: Launcher): IosPageCompactor {
            current?.get()?.let { if (it.launcher === launcher) return it }
            return IosPageCompactor(launcher).also { current = WeakReference(it) }
        }

        /** Called by [CellLayout] after a child view was removed from a workspace page. */
        @JvmStatic
        fun onWorkspaceChildRemoved(layout: CellLayout) {
            forPage(layout)?.markDirty(layout)
        }

        /** Called by the workspace after an icon was dropped on [layout]. */
        @JvmStatic
        fun onItemDropped(layout: CellLayout?) {
            if (layout == null) return
            forPage(layout)?.markDirty(layout)
        }

        /** Whether icons of [layout] (a home screen page) flow in reading order around widgets. */
        @JvmStatic
        fun isNoGapLayout(layout: CellLayout): Boolean =
            layout.parent is Workspace<*> && isFeatureEnabled(layout) && !allowsWidgetOverlap(layout)

        /**
         * Where [widget] (on [layout]) can take [spanX] x [spanY] cells with the page's icons
         * flowed around it: the free spot nearest to ([cellX], [cellY]) that covers no other widget
         * and leaves enough cells for every icon. Null if there's none.
         */
        @JvmStatic
        fun findWidgetPlace(layout: CellLayout, widget: View, cellX: Int, cellY: Int, spanX: Int, spanY: Int): IntArray? {
            val countX = layout.countX
            val countY = layout.countY
            if (spanX > countX || spanY > countY) return null
            val grid = CompactorPageGrid.of(layout, exclude = widget)
            var free = 0
            for (x in 0 until countX) {
                for (y in 0 until countY) if (!grid.obstacles[x][y]) free++
            }
            // The widget's cells come out of the free ones; the icons need the rest.
            if (grid.icons.size > free - spanX * spanY) return null
            val candidates = ArrayList<IntArray>()
            for (y in 0..countY - spanY) {
                for (x in 0..countX - spanX) candidates += intArrayOf(x, y)
            }
            candidates.sortBy { kotlin.math.abs(it[0] - cellX) + 2 * kotlin.math.abs(it[1] - cellY) }
            return candidates.firstOrNull { (x, y) ->
                (x until x + spanX).none { cx -> (y until y + spanY).any { cy -> grid.obstacles[cx][cy] } }
            }
        }

        /**
         * Compacts [layout] right away (e.g. after a widget was resized in place, so the icons flow
         * around its new size), and rebuilds its occupancy from its children in any case.
         */
        @JvmStatic
        fun compactNow(layout: CellLayout) {
            val workspace = layout.parent as? Workspace<*> ?: return
            val compactor = forPage(layout)
            try {
                if (compactor != null && isFeatureEnabled(layout) && !compactor.dragging) {
                    compactor.compact(workspace, layout)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to compact home screen page", e)
            }
            compactor?.rebuildOccupancy(layout) ?: run {
                layout.occupied.clear()
                val container = layout.shortcutsAndWidgets
                for (i in 0 until container.childCount) layout.markCellsAsOccupiedForView(container.getChildAt(i))
            }
        }

        /**
         * reference drop behavior: if [targetCell] is an empty cell of a home screen page that lies
         * after the page's last icon, rewrites it to the first free cell after that icon.
         *
         * @param dragView the dragged view if it still sits on [layout] (ignored as an icon)
         * @return the center of the new target cell in [layout] coordinates (to be passed to
         *   CellLayout.performReorder instead of the drag position), or null to keep the drop
         *   where it is.
         */
        @JvmStatic
        fun snapDropTarget(
            layout: CellLayout?,
            dragView: View?,
            info: ItemInfo?,
            targetCell: IntArray?,
        ): IntArray? {
            if (layout == null || info == null || targetCell == null || targetCell.size < 2) {
                return null
            }
            if (layout.parent !is Workspace<*>) return null // never the hotseat
            if (info.spanX != 1 || info.spanY != 1 || !isFlowingItemType(info.itemType)) {
                return null
            }
            val countX = layout.countX
            val countY = layout.countY
            val x = targetCell[0]
            val y = targetCell[1]
            if (x !in 0 until countX || y !in 0 until countY) return null
            // The layout's occupancy (the dragged item's own cell is already released while
            // it is being dragged) must agree with the views for a cell to be used.
            val layoutOccupancy = layout.occupied
            if (!layoutOccupancy.isRegionVacant(x, y, 1, 1)) return null
            if (!isFeatureEnabled(layout) || allowsWidgetOverlap(layout)) return null
            return try {
                val grid = CompactorPageGrid.of(layout, exclude = dragView)
                val targetIndex = y * countX + x
                if (targetIndex <= grid.lastIconIndex) return null
                val occupied = Array(countX) { cx ->
                    BooleanArray(countY) { cy -> grid.obstacles[cx][cy] }
                }
                grid.icons.forEach { occupied[it.x][it.y] = true }
                if (occupied[x][y]) return null

                for (index in grid.lastIconIndex + 1 until countX * countY) {
                    val cx = index % countX
                    val cy = index / countX
                    if (occupied[cx][cy]) continue
                    if (!layoutOccupancy.isRegionVacant(cx, cy, 1, 1)) continue
                    if (index == targetIndex) return null
                    targetCell[0] = cx
                    targetCell[1] = cy
                    val point = IntArray(2)
                    layout.regionToCenterPoint(cx, cy, 1, 1, point)
                    return point
                }
                null
            } catch (e: Exception) {
                Log.e(TAG, "Failed to compute drop cell", e)
                null
            }
        }

        private fun forPage(layout: CellLayout): IosPageCompactor? {
            val workspace = layout.parent as? Workspace<*> ?: return null
            current?.get()?.let { if (it.launcher.workspace === workspace) return it }
            // Not installed for this activity yet: create it lazily.
            val launcher = runCatching { Launcher.getLauncher(layout.context) }.getOrNull()
                ?: return null
            if (launcher.workspace !== workspace) return null
            return install(launcher)
        }
    }
}

private const val TAG = "IosPageCompactor"
private const val SLIDE_DURATION_MS = 250
private const val RETRY_DELAY_MS = 250L
private const val MAX_RETRIES = 40

private class CompactorMove(val view: View, val info: ItemInfo, val toX: Int, val toY: Int)

private class CompactorIcon(val view: View, val info: ItemInfo, val x: Int, val y: Int)

/**
 * Snapshot of a page: the 1x1 items that flow in reading order, the cells covered by
 * everything else (widgets, QSB, ...) and the reading-order index of the last icon.
 */
private class CompactorPageGrid(
    val icons: List<CompactorIcon>,
    val obstacles: Array<BooleanArray>,
    val lastIconIndex: Int,
) {
    companion object {
        fun of(layout: CellLayout, exclude: View?): CompactorPageGrid {
            val countX = layout.countX
            val countY = layout.countY
            val obstacles = Array(countX) { BooleanArray(countY) }
            val icons = ArrayList<CompactorIcon>()
            var lastIconIndex = -1
            val container = layout.shortcutsAndWidgets
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (child === exclude) continue
                val lp = child.layoutParams as? CellLayoutLayoutParams ?: continue
                val info = child.tag as? ItemInfo
                val x = lp.cellX
                val y = lp.cellY
                if (info != null && isFlowingItem(info) && lp.canReorder &&
                    lp.cellHSpan == 1 && lp.cellVSpan == 1 &&
                    x in 0 until countX && y in 0 until countY
                ) {
                    icons += CompactorIcon(child, info, x, y)
                    lastIconIndex = maxOf(lastIconIndex, y * countX + x)
                } else {
                    val spanX = if (lp.cellHSpan < 0) countX else lp.cellHSpan
                    val spanY = if (lp.cellVSpan < 0) countY else lp.cellVSpan
                    for (cx in maxOf(0, x) until minOf(countX, x + spanX)) {
                        for (cy in maxOf(0, y) until minOf(countY, y + spanY)) {
                            obstacles[cx][cy] = true
                        }
                    }
                }
            }
            return CompactorPageGrid(icons, obstacles, lastIconIndex)
        }
    }
}

private fun isFeatureEnabled(view: View): Boolean = isFeatureEnabled(view.context)

private fun isFeatureEnabled(context: Context): Boolean =
    runCatching { PreferenceManager.getInstance(context).iosNoGapLayout.get() }
        .getOrDefault(true)

private fun allowsWidgetOverlap(layout: CellLayout): Boolean =
    runCatching { layout.pref.allowWidgetOverlap.firstBlocking() }.getOrDefault(false)

private fun isFlowingItem(info: ItemInfo): Boolean =
    info.container == Favorites.CONTAINER_DESKTOP && isFlowingItemType(info.itemType)

@Suppress("DEPRECATION") // legacy ITEM_TYPE_SHORTCUT items can still be on old setups
private fun isFlowingItemType(itemType: Int): Boolean = when (itemType) {
    Favorites.ITEM_TYPE_APPLICATION,
    Favorites.ITEM_TYPE_SHORTCUT,
    Favorites.ITEM_TYPE_DEEP_SHORTCUT,
    Favorites.ITEM_TYPE_FOLDER,
    Favorites.ITEM_TYPE_APP_PAIR,
    -> true
    else -> false
}
