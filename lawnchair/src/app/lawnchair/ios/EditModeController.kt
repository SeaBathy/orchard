package app.lawnchair.ios

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import app.lawnchair.ios.glass.GlassDrawable
import app.lawnchair.ios.glass.GlassStyle
import app.lawnchair.ios.glass.IosGlass
import app.lawnchair.ios.statusbar.IosStatusBarController
import com.android.launcher3.BubbleTextView
import com.android.launcher3.CellLayout
import com.android.launcher3.DropTarget
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.dragndrop.DragOptions
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.views.BaseDragLayer
import com.android.launcher3.views.OptionsPopupView
import java.lang.ref.WeakReference
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Orchard edit mode controls, active only while the launcher is in [LauncherState.EDIT_MODE]
 * (the pages stay full size, see EditModeState):
 *  - a "-" badge on every app icon of the home screen and dock ([EditModeBadgeDrawable]);
 *  - a "+" pill at the top-left that opens the widget picker, and a "Done" pill at the
 *    top-right that returns to [LauncherState.NORMAL] (Liquid Glass capsules showing the
 *    wallpaper behind them when [IosGlass] is on);
 *  - flipping pages when an icon is held near the left/right screen edge while dragging
 *    (pages are no longer shrunk, so the side pages aren't there to hover over);
 *  - the reference resize handles on the widgets that can take another size ([IosWidgetResizeHandles]);
 *  - closing the page overview ([IosPageOverview], opened from the page dots) when it ends.
 *
 * Taps on icons are routed to [RemoveAppDialog] from ItemClickHandler.
 * Everything is torn down as soon as a transition to any other state starts, so it
 * disappears whichever way edit mode is left (Done, back, home, ...).
 */
class EditModeController(private val launcher: Launcher) :
    StateManager.StateListener<LauncherState>,
    DragController.DragListener {

    private val density = launcher.resources.displayMetrics.density
    private val badges = mutableMapOf<BubbleTextView, EditModeBadgeDrawable>()
    private val badgeAnimators = mutableListOf<Animator>()
    private var controls: List<TextView>? = null
    private var active = false

    /** The reference resize handles on the widgets' corners ([IosWidgetResize]). */
    private val resizeHandles = IosWidgetResizeHandles(launcher)

    // Edge page flipping while dragging.
    private var draggedView: View? = null
    private var edgeDirection = 0
    private var edgeSince = 0L
    private val edgeFlipCheck = object : Runnable {
        override fun run() {
            if (checkEdgeFlip()) launcher.dragLayer.postDelayed(this, EDGE_POLL_MS)
        }
    }

    init {
        launcher.dragController.addDragListener(this)
        current = WeakReference(this)
    }

    override fun onStateTransitionStart(toState: LauncherState) {
        if (toState != LauncherState.EDIT_MODE) exitEditMode()
    }

    override fun onStateTransitionComplete(finalState: LauncherState) {
        if (finalState == LauncherState.EDIT_MODE) enterEditMode() else exitEditMode()
    }

    override fun onDragStart(dragObject: DropTarget.DragObject?, options: DragOptions?) {
        if (!active) return
        // Keep the corners clear while dragging, like the reference design.
        setControlsVisible(false)
        resizeHandles.clear()
        if (options?.isAccessibleDrag == true || options?.isKeyboardDrag == true) return
        startEdgeFlip(dragObject?.dragView)
    }

    override fun onDragEnd() {
        stopEdgeFlip()
        if (!active) return
        // A drop can add icon views (an app dragged out of a folder) or remove some (a new
        // folder was created), so resync once the drop has been applied.
        launcher.dragLayer.post {
            if (active && launcher.isInState(LauncherState.EDIT_MODE)) {
                refreshBadges(animate = true)
                resizeHandles.refresh()
                setControlsVisible(true)
            }
        }
    }

    private fun enterEditMode() {
        val wasActive = active
        active = true
        refreshBadges(animate = true)
        resizeHandles.attach()
        if (launcher.dragController.isDragging) resizeHandles.clear()
        setControlsVisible(!launcher.dragController.isDragging)
        // A light tick as the badges pop in, like the reference design.
        if (!wasActive) IosHaptics.tick(launcher.dragLayer)
    }

    private fun exitEditMode() {
        RemoveAppDialog.dismissCurrent()
        IosPageOverview.dismiss(launcher)
        stopEdgeFlip()
        resizeHandles.detach()
        val anyControlVisible = controls?.any { it.visibility == View.VISIBLE } == true
        if (!active && badges.isEmpty() && !anyControlVisible) return
        active = false
        ArrayList(badgeAnimators).forEach { it.cancel() }
        badgeAnimators.clear()
        badges.forEach { (view, badge) -> detachBadge(view, badge) }
        badges.clear()
        setControlsVisible(false)
    }

    /**
     * The home screen was rebound while editing (e.g. pages reordered or shown again, an app
     * installed): badges and handles for the new views.
     */
    private fun onWorkspaceRebound() {
        if (!active || !launcher.isInState(LauncherState.EDIT_MODE)) return
        launcher.dragLayer.post {
            if (!active || !launcher.isInState(LauncherState.EDIT_MODE)) return@post
            refreshBadges(animate = false)
            resizeHandles.refresh()
            rescanJiggle(launcher)
        }
    }

    // region Badges

    private fun refreshBadges(animate: Boolean) {
        val current = LinkedHashSet<BubbleTextView>()
        launcher.workspace?.let { workspace ->
            for (i in 0 until workspace.pageCount) {
                (workspace.getPageAt(i) as? CellLayout)?.let { collectIcons(it, current) }
            }
        }
        launcher.hotseat?.let { collectIcons(it, current) }

        // Drop badges of views that are no longer on the home screen.
        val stale = badges.keys.filter { it !in current }
        stale.forEach { view -> badges.remove(view)?.let { detachBadge(view, it) } }

        val added = current.filter { it !in badges }.map { view ->
            EditModeBadgeDrawable(view).also { badge ->
                badges[view] = badge
                attachBadge(view, badge)
            }
        }
        if (animate && added.isNotEmpty()) popIn(added)
    }

    private fun collectIcons(cellLayout: CellLayout, out: MutableSet<BubbleTextView>) {
        val container = cellLayout.shortcutsAndWidgets ?: return
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child is BubbleTextView && RemoveAppDialog.isEditableItem(child.tag)) {
                out += child
            }
        }
    }

    private fun attachBadge(view: BubbleTextView, badge: EditModeBadgeDrawable) {
        badge.setBounds(0, 0, view.width, view.height)
        view.overlay.add(badge)
        view.invalidate()
    }

    private fun detachBadge(view: BubbleTextView, badge: EditModeBadgeDrawable) {
        view.overlay.remove(badge)
        view.invalidate()
    }

    private fun popIn(newBadges: List<EditModeBadgeDrawable>) {
        newBadges.forEach { it.progress = 0f }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = OvershootInterpolator(2f)
            addUpdateListener { anim ->
                val progress = anim.animatedValue as Float
                newBadges.forEach { it.progress = progress }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    badgeAnimators.remove(animation)
                    newBadges.forEach { it.progress = 1f }
                }
            })
            badgeAnimators += this
            start()
        }
    }

    // endregion

    // region Edge page flipping

    private fun startEdgeFlip(dragView: View?) {
        stopEdgeFlip()
        draggedView = dragView ?: return
        launcher.dragLayer.postDelayed(edgeFlipCheck, EDGE_POLL_MS)
    }

    private fun stopEdgeFlip() {
        launcher.dragLayer?.removeCallbacks(edgeFlipCheck)
        draggedView = null
        edgeDirection = 0
    }

    /**
     * Flips to the neighbour page while the dragged icon is held near a side edge of the
     * screen (outside the dock). Returns whether to keep polling.
     */
    private fun checkEdgeFlip(): Boolean {
        val dragView = draggedView ?: return false
        if (!active || !launcher.dragController.isDragging || !dragView.isAttachedToWindow) {
            stopEdgeFlip()
            return false
        }
        val dragLayer = launcher.dragLayer
        val centerX = dragView.left + dragView.translationX + dragView.width / 2f
        val centerY = dragView.top + dragView.translationY + dragView.height / 2f
        val zone = EDGE_ZONE_DP * density
        val overDock = launcher.hotseat?.let { dock ->
            centerX >= dock.left + dock.translationX && centerX <= dock.right + dock.translationX &&
                centerY >= dock.top + dock.translationY && centerY <= dock.bottom + dock.translationY
        } == true
        val direction = when {
            overDock -> 0
            centerX < zone -> -1
            centerX > dragLayer.width - zone -> 1
            else -> 0
        }

        val now = SystemClock.uptimeMillis()
        if (direction != edgeDirection) {
            edgeDirection = direction
            edgeSince = now
            return true
        }
        if (direction == 0 || now - edgeSince < EDGE_HOVER_MS) return true

        val workspace = launcher.workspace ?: return true
        if (workspace.isPageInTransition) return true
        val pageStep = if (Utilities.isRtl(launcher.resources)) -direction else direction
        val target = workspace.nextPage + pageStep * workspace.panelCount
        if (target in 0 until workspace.pageCount) {
            // Workspace forces a touch move when the snap ends, so the drop target follows.
            workspace.snapToPage(target)
        }
        // Keep flipping, one page per hover period, while the icon stays at the edge.
        edgeSince = now
        return true
    }

    // endregion

    // region "+" / "Done" buttons

    private fun setControlsVisible(visible: Boolean) {
        val buttons = controls ?: if (visible) createControls() else return
        if (visible) {
            positionControls(buttons)
            updateGlassContent(buttons)
        }
        buttons.forEach { button ->
            button.animate().cancel()
            if (visible) {
                if (button.visibility != View.VISIBLE) {
                    button.alpha = 0f
                    button.visibility = View.VISIBLE
                }
                button.animate().alpha(1f).setDuration(200L).start()
            } else if (button.visibility == View.VISIBLE) {
                button.animate().alpha(0f).setDuration(150L)
                    .withEndAction { button.visibility = View.GONE }
                    .start()
            }
        }
    }

    private fun createControls(): List<TextView> {
        val add = createPill("+", PLUS_TEXT_SIZE_SP, Gravity.START, "Add widget") { view ->
            IosHaptics.tick(view)
            OptionsPopupView.openWidgets(launcher)
        }
        val done = createPill("Done", LABEL_TEXT_SIZE_SP, Gravity.END, "Done") { view ->
            if (launcher.isInState(LauncherState.EDIT_MODE)) {
                IosHaptics.confirm(view)
                launcher.stateManager.goToState(LauncherState.NORMAL)
            }
        }
        return listOf(add, done).also { buttons ->
            controls = buttons
            // Follow rotations (the status bar row and its cutout ears move with them).
            launcher.dragLayer.addOnLayoutChangeListener { v, l, t, r, b, oldL, oldT, oldR, oldB ->
                if (r - l != oldR - oldL || b - t != oldB - oldT) v.post { positionControls(buttons) }
            }
        }
    }

    /**
     * Like the reference design: when the Orchard status bar replaces the system one (which is then hidden in edit
     * mode too), the pills sit in the status bar row, vertically centered and centered in the
     * ears left and right of the camera cutout, well clear of the first row's "-" badges.
     * Otherwise they stay just below the system status bar (and clear of side cutouts).
     * Positions are absolute (insets ignored by the drag layer) since they depend on the mode.
     */
    private fun positionControls(buttons: List<TextView>) {
        val dragLayer = launcher.dragLayer ?: return
        val row = IosStatusBarController.editModeRow(launcher)
        val insets = dragLayer.insets
        val isRtl = Utilities.isRtl(launcher.resources)
        val res = launcher.resources
        val width = px(PILL_WIDTH_DP)
        buttons.forEachIndexed { index, button ->
            val atStart = index == 0
            val lp = button.layoutParams as? BaseDragLayer.LayoutParams ?: return@forEachIndexed
            lp.width = width
            if (row != null) {
                // Shrinks to fit a short status bar.
                val height = (row.height - 2 * res.getDimensionPixelSize(R.dimen.ios_status_bar_pill_vertical_margin))
                    .coerceIn(res.getDimensionPixelSize(R.dimen.ios_status_bar_pill_min_height), px(PILL_HEIGHT_DP))
                val center = if (atStart != isRtl) row.leftCenter else row.rightCenter
                lp.gravity = Gravity.TOP or Gravity.LEFT
                lp.height = height
                lp.topMargin = row.centeredTop(height)
                lp.leftMargin = (center - width / 2f).roundToInt().coerceIn(0, max(0, row.width - width))
                lp.rightMargin = 0
            } else {
                lp.gravity = Gravity.TOP or (if (atStart) Gravity.START else Gravity.END)
                lp.height = px(PILL_HEIGHT_DP)
                lp.topMargin = insets.top + px(PILL_TOP_MARGIN_DP)
                lp.leftMargin = insets.left + px(PILL_SIDE_MARGIN_DP)
                lp.rightMargin = insets.right + px(PILL_SIDE_MARGIN_DP)
            }
            button.layoutParams = lp
        }
    }

    private fun px(dp: Float) = (dp * density).roundToInt()

    /**
     * Liquid Glass buttons: a dark label on light glass over light wallpapers, a white label on
     * darker glass otherwise (the reference glass controls adapt to what is behind them).
     */
    private fun updateGlassContent(buttons: List<TextView>) {
        buttons.forEach { button ->
            val glass = (button.background as? RippleDrawable)?.findDrawableByLayerId(GLASS_LAYER_ID) as? GlassDrawable
                ?: return@forEach
            val darkContent = IosGlass.prefersDarkContent(glass.currentBackdropLuma())
            glass.darkOverride = !darkContent
            button.setTextColor(if (darkContent) IosGlass.LABEL_ON_LIGHT else IosGlass.LABEL_ON_DARK)
            (button.background as RippleDrawable).setColor(
                ColorStateList.valueOf(if (darkContent) PILL_RIPPLE else GLASS_RIPPLE_ON_DARK),
            )
        }
    }

    private fun createPill(
        label: String,
        textSizeSp: Float,
        horizontalGravity: Int,
        description: String,
        onClick: (View) -> Unit,
    ): TextView {
        fun dp(value: Float) = (value * density).roundToInt()

        val pill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(PILL_HEIGHT_DP / 2f).toFloat()
            setColor(PILL_COLOR)
        }
        val button = TextView(launcher).apply {
            text = label
            contentDescription = description
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            typeface = semiBoldTypeface()
            includeFontPadding = false
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            background = if (IosGlass.isEnabled(launcher)) {
                // Glass capsule over the wallpaper behind the button (sampled from this view).
                val glass = GlassDrawable(launcher, IosGlass.CAPSULE, GlassStyle.REGULAR, this)
                RippleDrawable(ColorStateList.valueOf(PILL_RIPPLE), glass, null).apply {
                    setId(0, GLASS_LAYER_ID)
                }
            } else {
                RippleDrawable(ColorStateList.valueOf(PILL_RIPPLE), pill, null)
            }
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            setOnClickListener { onClick(it) }
        }
        // Positioned by positionControls (absolute, so the drag layer must not add its insets).
        val lp = BaseDragLayer.LayoutParams(dp(PILL_WIDTH_DP), dp(PILL_HEIGHT_DP)).apply {
            gravity = Gravity.TOP or horizontalGravity
            ignoreInsets = true
        }
        launcher.dragLayer.addView(button, lp)
        return button
    }

    private fun semiBoldTypeface(): Typeface =
        runCatching { ResourcesCompat.getFont(launcher, R.font.inter_semi_bold) }.getOrNull()
            ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)

    // endregion

    companion object {
        private const val PILL_WIDTH_DP = 72f
        private const val PILL_HEIGHT_DP = 30f
        private const val PILL_SIDE_MARGIN_DP = 40f
        private const val PILL_TOP_MARGIN_DP = 6f
        private const val LABEL_TEXT_SIZE_SP = 15f
        private const val PLUS_TEXT_SIZE_SP = 20f

        // Light frosted pill: white at ~70%, with a dark ripple.
        private val PILL_COLOR = Color.argb(0xB3, 0xFF, 0xFF, 0xFF)
        private val PILL_RIPPLE = Color.argb(0x1F, 0, 0, 0)
        private val GLASS_RIPPLE_ON_DARK = Color.argb(0x33, 0xFF, 0xFF, 0xFF)
        private const val GLASS_LAYER_ID = 0x6c67 // any id unique within the ripple's layers

        private const val EDGE_ZONE_DP = 32f
        private const val EDGE_HOVER_MS = 550L
        private const val EDGE_POLL_MS = 50L

        private var current: WeakReference<EditModeController>? = null

        /** The workspace of [launcher] was (re)bound, see [IosHomePages.onBindingFinished]. */
        @JvmStatic
        fun onWorkspaceRebound(launcher: Launcher) {
            current?.get()?.takeIf { it.launcher === launcher }?.onWorkspaceRebound()
        }

        /**
         * A full-screen overlay of edit mode ([IosPageOverview]) opened or closed: the "+" / "Done"
         * pills make way for it (and its own "Done"), and come back after.
         */
        @JvmStatic
        fun setOverlayShowing(launcher: Launcher, showing: Boolean) {
            val controller = current?.get()?.takeIf { it.launcher === launcher } ?: return
            if (!controller.active) return
            controller.setControlsVisible(!showing && !launcher.dragController.isDragging)
        }

        /**
         * The reference design has no Remove/Uninstall drop targets: in edit mode an app icon of the home
         * screen or dock is removed with its "-" badge, so DropTargetBar / ButtonDropTarget
         * stay hidden and inactive while one is dragged (the bar would also cover the top
         * row of the full-size pages). Widgets, folders and apps dragged out of a folder
         * have no badge and keep the drop targets.
         */
        @JvmStatic
        fun hidesDropTargets(context: Any?, info: ItemInfo?): Boolean =
            context is Launcher &&
                context.isInState(LauncherState.EDIT_MODE) &&
                RemoveAppDialog.isEditableItem(info)
    }
}
