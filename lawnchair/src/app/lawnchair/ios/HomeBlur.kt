package app.lawnchair.ios

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import com.android.launcher3.Launcher
import java.lang.ref.WeakReference

/**
 * The blur ([RenderEffect], Android 12+) that Orchard surfaces put on the home screen behind
 * them: the Today View, Spotlight, Control Center, folders, the context menu (and the App Library).
 *
 * They all blur the same views (workspace, dock, page indicator / search pill...) and can overlap:
 * one fades out while another one fades in (e.g. the Today View closing through closeAllOpenViews
 * while the App Library opens). Setting the effects directly, the last one to write wins, and the
 * one fading out wipes the blur of the one coming in when it reaches 0.
 *
 * Here each surface is an owner with its own radius and target views. A view shows the blur of
 * the most recent owner (the one that started blurring last) among those blurring it. An owner's
 * updates only touch the views it is shown on; when it clears its blur, those views fall back to
 * the blur of the previous owner still blurring them, or to none.
 *
 * Owners and views are weakly referenced: an owner that goes away without clearing its blur is
 * dropped (and its views refreshed) on the next call.
 */
object HomeBlur {

    private class Entry(owner: Any) {
        val owner = WeakReference(owner)
        var radius = 0f
        var targets: List<WeakReference<View>> = emptyList()

        fun blurs(view: View): Boolean = targets.any { it.get() === view }

        fun views(): List<View> = targets.mapNotNull { it.get() }

        fun updateTargets(views: List<View>) {
            val same = views.size == targets.size && views.indices.all { targets[it].get() === views[it] }
            if (!same) targets = views.map { WeakReference(it) }
        }
    }

    /** Owners currently blurring (radius >= 1), in the order they started: the last one wins. */
    private val entries = ArrayList<Entry>()

    private var cachedRadius = 0f
    private var cachedEffect: Any? = null

    /** The workspace, the dock and the page indicator (or search pill) of [launcher]. */
    @JvmStatic
    fun homeScreenViews(launcher: Launcher): List<View> {
        if (groupLauncher?.get() !== launcher) groupLauncher = WeakReference(launcher)
        val workspace = launcher.workspace ?: return emptyList()
        return listOfNotNull<View>(workspace, launcher.hotseat, workspace.pageIndicator as? View)
    }

    /**
     * Blurs [targets] by [radius] (px) on behalf of [owner]; a radius below 1 clears the owner's
     * blur ([clear]). Call it again with the same owner to update the radius (or the targets).
     */
    @JvmStatic
    @MainThread
    fun set(owner: Any, radius: Float, targets: List<View>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        pruneDeadOwners()
        val existing = entries.firstOrNull { it.owner.get() === owner }
        if (radius < 1f && existing == null) return

        // Every view whose blur may change: the owner's views before and after.
        val views = LinkedHashSet<View>()
        existing?.let { views += it.views() }
        if (radius >= 1f) views += targets
        val shownBefore = views.map { topFor(it) }

        val current: Entry? = if (radius < 1f) {
            existing?.let { entries.remove(it) }
            null
        } else {
            (existing ?: Entry(owner).also { entries += it }).also {
                it.radius = radius
                it.updateTargets(targets)
            }
        }

        views.forEachIndexed { index, view ->
            val shown = topFor(view)
            // Untouched where another owner's blur is shown, before and after.
            if ((current != null && shown === current) || shown !== shownBefore[index]) {
                applyBlur(view, shown?.radius ?: 0f)
            }
        }
        syncHomeGroup()
    }

    /** The launcher whose home screen views the owners blur (for [syncHomeGroup]). */
    private var groupLauncher: WeakReference<Launcher>? = null

    /** Views currently blurred through the drag layer's group blur, not by their own effect. */
    private var grouped: List<View> = emptyList()

    /**
     * When the workspace, the dock and the search pill all show the same blur (the usual case:
     * a panel over the home screen), they are blurred together as one picture by the drag layer
     * (DragLayer.setHomeBlurGroup) instead of one by one: no hard edges where one view's blur
     * ends, and one blur pass instead of three.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun syncHomeGroup() {
        val launcher = groupLauncher?.get() ?: return
        val dragLayer = launcher.dragLayer ?: return
        val home = homeScreenViews(launcher)
        val radii = home.map { topFor(it)?.radius ?: 0f }
        val together = home.size >= 2 && radii.all { it >= 1f && it == radii[0] }
        if (together && dragLayer.setHomeBlurGroup(radii[0], *home.toTypedArray())) {
            // The group draws the blur: no effect of their own on top of it.
            home.forEach { it.setRenderEffect(null) }
            grouped = home
        } else {
            val was = grouped
            grouped = emptyList()
            dragLayer.setHomeBlurGroup(0f)
            // Back to one effect per view, where one is still shown.
            was.forEach { view -> view.setRenderEffect((topFor(view)?.radius ?: 0f).let { if (it < 1f) null else effectFor(it) }) }
        }
    }

    /** Clears [owner]'s blur: its views show the previous owner's blur again, or none. */
    @JvmStatic
    @MainThread
    fun clear(owner: Any) {
        set(owner, 0f, emptyList())
    }

    /** The owner whose blur [view] shows: the most recent one blurring it. */
    private fun topFor(view: View): Entry? = entries.lastOrNull { it.blurs(view) }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun pruneDeadOwners() {
        if (entries.none { it.owner.get() == null }) return
        val orphaned = ArrayList<View>()
        entries.removeAll { entry ->
            (entry.owner.get() == null).also { dead -> if (dead) orphaned += entry.views() }
        }
        orphaned.forEach { applyBlur(it, topFor(it)?.radius ?: 0f) }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun applyBlur(view: View, radius: Float) {
        // Grouped views are blurred by the drag layer ([syncHomeGroup] settles what follows).
        if (grouped.any { it === view } && radius >= 1f) return
        view.setRenderEffect(if (radius < 1f) null else effectFor(radius))
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun effectFor(radius: Float): RenderEffect {
        val cached = cachedEffect as? RenderEffect
        if (cached != null && cachedRadius == radius) return cached
        return RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP).also {
            cachedRadius = radius
            cachedEffect = it
        }
    }
}
