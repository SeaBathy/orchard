package app.lawnchair.ios

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.CellLayout
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.LauncherState
import com.android.launcher3.WorkspaceLayoutManager
import com.android.launcher3.config.FeatureFlags
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.statemanager.StateManager
import java.util.TreeMap
import java.util.WeakHashMap

/**
 * The reference design "Edit Pages" model: hidden and reordered home screen pages (the page overview is
 * [IosPageOverview]).
 *
 * Hidden pages keep their items (and database rows) but are skipped when swiping: once the
 * workspace is bound ([onBindingFinished], from ModelCallbacks.finishBindingItems) their pages are
 * taken out of it (Workspace.iosDetachScreen), keeping the views for the overview's thumbnails;
 * showing a page puts it back (Workspace.iosReattachScreen). The hidden screen ids are a pref list.
 * New items never go to a hidden page (WorkspaceItemSpaceFinder), and the home screen is reloaded
 * once editing ends after a page came back, so views it missed while hidden are refreshed.
 *
 * Reordering rewrites the screen ids: the pages keep the set of ids they had, given out again in
 * the new order (screens are ordered by id), and every item of a page that changes id is moved in
 * the database ([com.android.launcher3.model.ModelWriter.moveItemInDatabase], which also updates
 * the model). It all happens live, without a reload.
 *
 * Not on two-panel (foldable) home screens, where pages come in pairs by screen id.
 */
object IosHomePages {

    private const val TAG = "IosHomePages"
    private const val PREFS_NAME = "ios_home_pages"
    private const val KEY_HIDDEN = "hidden_screens"

    /** Each launcher's hidden pages, out of its workspace, by screen id. */
    private val detached = WeakHashMap<Launcher, TreeMap<Int, CellLayout>>()
    private val reloadPending = WeakHashMap<Launcher, Boolean>()

    private fun layouts(launcher: Launcher): TreeMap<Int, CellLayout> =
        detached.getOrPut(launcher) { TreeMap() }

    // region Preferences

    /** The screen ids of the hidden pages. Any thread. */
    @JvmStatic
    fun hiddenScreenIds(context: Context): IntArray =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HIDDEN, null)
            ?.split(',')
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?.distinct()
            ?.toIntArray()
            ?: IntArray(0)

    fun setHiddenScreenIds(context: Context, ids: Collection<Int>) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            if (ids.isEmpty()) remove(KEY_HIDDEN) else putString(KEY_HIDDEN, ids.sorted().joinToString(","))
        }
    }

    // endregion

    /** Whether pages can be edited on [launcher]'s home screen (not with two panels). */
    @JvmStatic
    fun isSupported(launcher: Launcher): Boolean = !launcher.deviceProfile.isTwoPanels

    /** Whether some page of [launcher] is hidden right now. */
    @JvmStatic
    fun hasHiddenPages(launcher: Launcher): Boolean = detached[launcher]?.isNotEmpty() == true

    /** The hidden pages of [launcher] (out of the workspace), by screen id. */
    fun hiddenPages(launcher: Launcher): Map<Int, CellLayout> = TreeMap(layouts(launcher))

    /** The first page carries the pinned search bar / smartspace: it can't move or be hidden. */
    fun isPinned(launcher: Launcher, screenId: Int): Boolean =
        screenId == WorkspaceLayoutManager.FIRST_SCREEN_ID && FeatureFlags.topQsbOnFirstScreenEnabled(launcher)

    /** ModelCallbacks.finishBindingItems: every page is bound, take the hidden ones out. */
    @JvmStatic
    fun onBindingFinished(launcher: Launcher) {
        val map = layouts(launcher)
        // The previous binding's pages are gone.
        map.clear()
        try {
            if (isSupported(launcher)) detachHiddenPages(launcher, map)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to hide pages", e)
        }
        EditModeController.onWorkspaceRebound(launcher)
    }

    private fun detachHiddenPages(launcher: Launcher, map: TreeMap<Int, CellLayout>) {
        val hidden = hiddenScreenIds(launcher).toHashSet()
        if (hidden.isEmpty()) return
        val workspace = launcher.workspace ?: return
        val order = workspace.screenOrder.toArray().filter { it >= 0 }
        val toHide = order.filter { id ->
            id in hidden && !isPinned(launcher, id) &&
                (workspace.getScreenWithId(id)?.shortcutsAndWidgets?.childCount ?: 0) > 0
        }
        if (toHide.size >= order.size) {
            // Never every page: show them all again.
            setHiddenScreenIds(launcher, emptyList())
            return
        }
        for (id in toHide) {
            workspace.iosDetachScreen(id)?.let { map[id] = it }
        }
        // Pages that no longer exist (emptied) are forgotten.
        if (map.keys != hidden) setHiddenScreenIds(launcher, map.keys)
    }

    /** Hides the page [screenId] now. */
    fun hide(launcher: Launcher, screenId: Int): Boolean {
        val workspace = launcher.workspace ?: return false
        val layout = workspace.iosDetachScreen(screenId) ?: return false
        layouts(launcher)[screenId] = layout
        return true
    }

    /**
     * Shows the hidden page [screenId] again. Its views missed the model's updates while hidden
     * (an app uninstalled meanwhile...), so the home screen is reloaded once editing ends.
     */
    fun show(launcher: Launcher, screenId: Int): Boolean {
        val layout = layouts(launcher).remove(screenId) ?: return false
        val workspace = launcher.workspace ?: return false
        workspace.iosReattachScreen(screenId, layout)
        reloadAfterEditing(launcher)
        return true
    }

    /** Removes the empty page [screenId] (empty pages have nothing in the database). */
    fun deleteEmptyPage(launcher: Launcher, screenId: Int) {
        layouts(launcher).remove(screenId)?.let { return }
        val workspace = launcher.workspace ?: return
        val layout = workspace.getScreenWithId(screenId) ?: return
        if (layout.shortcutsAndWidgets.childCount > 0) return
        workspace.iosDetachScreen(screenId)
    }

    /**
     * Puts the pages in [order] (screen ids, visible and hidden), hiding [hidden] (in the old ids).
     * The pages get the same ids back, sorted, in the new order; the items of every page whose id
     * changes are moved in the database.
     */
    fun reorder(launcher: Launcher, order: List<Int>, hidden: Set<Int>) {
        val workspace = launcher.workspace ?: return
        val sorted = order.sorted()
        val remap = HashMap<Int, Int>()
        order.forEachIndexed { index, id -> remap[id] = sorted[index] }
        val newHidden = hidden.map { remap[it] ?: it }.toSet()
        val changed = order.filter { remap[it] != it }
        if (changed.isEmpty()) {
            setHiddenScreenIds(launcher, newHidden)
            return
        }
        // Moves must not wait for a pending "Undo" (which would reload the old layout).
        launcher.modelWriter.commitDelete()
        AbstractFloatingView.getOpenView<AbstractFloatingView>(launcher, AbstractFloatingView.TYPE_SNACKBAR)
            ?.close(false)

        val map = layouts(launcher)
        val pages = LinkedHashMap<Int, CellLayout>()
        for (id in changed) {
            val layout = map.remove(id) ?: workspace.iosDetachScreen(id) ?: continue
            pages[id] = layout
        }
        val writer = launcher.modelWriter
        for ((oldId, layout) in pages) {
            val newId = remap[oldId] ?: continue
            val container = layout.shortcutsAndWidgets
            for (i in 0 until container.childCount) {
                val info = container.getChildAt(i).tag as? ItemInfo ?: continue
                if (info.id == ItemInfo.NO_ID || info.container != Favorites.CONTAINER_DESKTOP) continue
                writer.moveItemInDatabase(info, Favorites.CONTAINER_DESKTOP, newId, info.cellX, info.cellY)
            }
        }
        for ((oldId, layout) in pages) {
            val newId = remap[oldId] ?: oldId
            if (newId in newHidden) {
                map[newId] = layout
            } else {
                workspace.iosReattachScreen(newId, layout)
            }
        }
        // Pages that only changed visibility, under ids that didn't change.
        for (id in order) {
            if (remap[id] != id) continue
            if (id in newHidden && !map.containsKey(id)) {
                hide(launcher, id)
            } else if (id !in newHidden && map.containsKey(id)) {
                show(launcher, id)
            }
        }
        setHiddenScreenIds(launcher, newHidden)
    }

    /** Reloads the home screen once the launcher leaves edit mode (see [show]). */
    private fun reloadAfterEditing(launcher: Launcher) {
        if (reloadPending[launcher] == true) return
        reloadPending[launcher] = true
        launcher.stateManager.addStateListener(object : StateManager.StateListener<LauncherState> {
            override fun onStateTransitionComplete(finalState: LauncherState) {
                if (finalState == LauncherState.EDIT_MODE || finalState == LauncherState.SPRING_LOADED) return
                val listener = this
                launcher.workspace?.post {
                    launcher.stateManager.removeStateListener(listener)
                    reloadPending.remove(launcher)
                    if (!launcher.isDestroyed) launcher.model.forceReload()
                }
            }
        })
    }
}
