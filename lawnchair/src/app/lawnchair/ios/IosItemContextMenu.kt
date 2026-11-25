package app.lawnchair.ios

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import app.lawnchair.ios.widgets.IosSmartStackView
import com.android.app.animation.Interpolators
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.DropTarget
import com.android.launcher3.ExtendedEditText
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.dragndrop.DragOptions
import com.android.launcher3.dragndrop.DragView
import com.android.launcher3.dragndrop.DraggableView
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.views.BaseDragLayer
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.android.launcher3.widget.PendingAppWidgetHostView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The reference context menu of widgets and folders on the home screen and in the dock, opened by a
 * long press (see [showFor], called from ItemLongClickListener), like the app icon menu
 * ([IosContextMenu]) whose card, rows and motion it shares:
 *  - widgets: the reference design's row of size buttons (Small / Medium / Large, when the widget can take
 *    another size: [IosWidgetResize], resizing in place when the page has room), "Edit Stack" for
 *    a Smart Stack ([IosSmartStackEditor]), "Edit Widget" (only if the widget can be
 *    reconfigured), "Edit Home Screen", then "Remove Widget" in red
 *    ([RemoveAppDialog.showRemoveWidget]);
 *  - folders: "Rename" (opens the folder with its name being edited), "Edit Home Screen", then
 *    "Remove Folder" in red ([RemoveAppDialog.showRemoveFolder]).
 * With Lawnchair's "Lock home screen" only "Edit Widget" / "Edit Stack" are left (no menu for
 * folders, no size buttons).
 *
 * The home screen behind is dimmed and blurred and a copy of the item stays sharp above it
 * ([IosItemMenuBackdrop]). The drag hand-off is the same as for app icons: the menu is the drag's
 * pre-drag condition, so moving the finger after the long press closes it and drags the item,
 * while lifting the finger without moving leaves it open.
 */
@SuppressLint("ViewConstructor")
class IosItemContextMenu private constructor(
    private val launcher: Launcher,
    private val item: View,
) : AbstractFloatingView(launcher, null), DragController.DragListener {

    private class Action(
        val iconRes: Int,
        val labelRes: Int,
        val destructive: Boolean,
        val perform: () -> Unit,
    )

    private val backdrop = IosItemMenuBackdrop(launcher, item)
    private val startDragThreshold = resources.getDimensionPixelSize(R.dimen.deep_shortcuts_start_drag_threshold)
    private var openCloseAnimator: Animator? = null
    private var dragListenerAdded = false

    // Where the item lives, for putting a widget back after a pre-drag (see restoreItem).
    private val itemParent: ViewGroup? = item.parent as? ViewGroup
    private val itemIndex: Int = itemParent?.indexOfChild(item) ?: -1
    private val itemLayoutParams: ViewGroup.LayoutParams? = item.layoutParams
    private var preDragView: DragView<*>? = null

    /**
     * Ties the menu to the drag started by the long press. A widget's drag view takes the widget
     * view itself out of the home screen (DragView's content view); Launcher3 only puts it back
     * on a drop, so a pre-drag that ends without a drag puts it back here ([restoreItem]).
     */
    private val preDragCondition = object : DragOptions.PreDragCondition {
        override fun shouldStartDrag(distanceDragged: Double): Boolean = distanceDragged > startDragThreshold

        override fun onPreDragStart(dragObject: DropTarget.DragObject) {
            preDragView = dragObject.dragView
            // While the finger is down, the drag view is the lifted item.
            backdrop.setLifted(false)
        }

        override fun onPreDragEnd(dragObject: DropTarget.DragObject, dragStarted: Boolean) {
            if (dragStarted) {
                // The item is being dragged: the menu goes, as in the reference design.
                preDragView = null
                backdrop.setLifted(false)
                close(true)
            } else {
                // Finger lifted without moving: the menu stays, the item lifted above the blur.
                restoreItem()
                if (isOpen) backdrop.setLifted(true)
            }
        }
    }

    override fun isOfType(type: Int): Boolean = type and TYPE_OPTIONS_POPUP != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !launcher.dragLayer.isEventOverView(this, ev)) {
            // A tap outside only closes the menu, as in the reference design.
            close(true)
            return true
        }
        return false
    }

    override fun onDragStart(dragObject: DropTarget.DragObject?, options: DragOptions?) {
        close(true)
    }

    override fun onDragEnd() {}

    /** Builds the rows, places the card next to the item and animates it in. */
    private fun show(actions: List<Action>, sizes: List<IosWidgetSize> = emptyList()): Boolean {
        val dragLayer = launcher.dragLayer ?: return false
        if (dragLayer.width <= 0 || dragLayer.height <= 0) return false
        IosContextMenu.styleMenu(this)
        if (sizes.size > 1 && item is LauncherAppWidgetHostView) addSizeRow(item, sizes)
        var actionGroup: ViewGroup? = null
        var destructiveGroup: ViewGroup? = null
        for (action in actions) {
            val group = if (action.destructive) {
                destructiveGroup ?: IosContextMenu.addGroup(this).also { destructiveGroup = it }
            } else {
                actionGroup ?: IosContextMenu.addGroup(this).also { actionGroup = it }
            }
            val row = IosContextMenu.addRow(group, true /* systemAction */, action.destructive)
            row.iconView.setBackgroundResource(action.iconRes)
            row.bubbleText.setText(action.labelRes)
            row.contentDescription = row.bubbleText.text
            row.setOnClickListener {
                if (!isOpen) return@setOnClickListener
                close(true)
                try {
                    action.perform()
                } catch (e: Exception) {
                    Log.e(TAG, "Menu action failed", e)
                }
            }
        }

        val res = resources
        val insets = dragLayer.insets
        val margin = res.getDimensionPixelSize(R.dimen.ios_context_menu_screen_margin)
        val gap = res.getDimensionPixelSize(R.dimen.ios_context_menu_icon_gap)
        val width = min(
            res.getDimensionPixelSize(R.dimen.ios_context_menu_width),
            dragLayer.width - insets.left - insets.right - 2 * margin,
        )
        if (width <= 0) return false
        measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val height = measuredHeight

        // Below the item, or above it if there is more room there; aligned with the item's left
        // edge in the left half of the screen, with its right edge otherwise.
        val anchor = anchorBounds(dragLayer)
        val top = insets.top + margin
        val bottom = dragLayer.height - insets.bottom - margin
        val spaceBelow = bottom - (anchor.bottom + gap)
        val spaceAbove = (anchor.top - gap) - top
        val above = height > spaceBelow && spaceAbove > spaceBelow
        val y = (if (above) anchor.top - gap - height else anchor.bottom + gap)
            .coerceIn(top, max(top, bottom - height))
        val leftAligned = anchor.centerX() <= dragLayer.width / 2
        val minX = insets.left + margin
        val x = (if (leftAligned) anchor.left else anchor.right - width)
            .coerceIn(minX, max(minX, dragLayer.width - insets.right - margin - width))
        if (above) {
            // Like the reference design, the first rows stay next to the item.
            IosContextMenu.reverseRows(this)
        }

        val lp = BaseDragLayer.LayoutParams(width, height).apply {
            customPosition = true
            this.x = x
            this.y = y
            ignoreInsets = true
        }
        dragLayer.addView(this, lp)
        pivotX = (anchor.centerX() - x).coerceIn(0, width).toFloat()
        pivotY = if (above) height.toFloat() else 0f

        mIsOpen = true
        if (!backdrop.attach(this)) backdrop.detach()
        // Without a drag (locked home screen, accessibility) the copy is the lifted item right
        // away; otherwise onPreDragStart hands that role to the drag view in the same frame.
        backdrop.setLifted(true)
        launcher.dragController.addDragListener(this)
        dragListenerAdded = true
        IosContextMenu.performRevealHaptic(item)
        animateOpen()
        return true
    }

    /**
     * The reference design's widget size buttons: Small / Medium / Large glyphs side by side, the current size
     * filled. A tap closes the menu and resizes the widget in place ([IosWidgetResize]), or says
     * there is no room on the page.
     */
    private fun addSizeRow(widget: LauncherAppWidgetHostView, sizes: List<IosWidgetSize>) {
        val group = IosContextMenu.addGroup(this)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val color = if (night) Color.WHITE else Color.BLACK
        val current = IosWidgetResize.currentSize(widget)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val height = resources.getDimensionPixelSize(R.dimen.ios_context_menu_row_height)
        for (size in IosWidgetSize.values()) {
            val supported = size in sizes
            val button = ImageView(context).apply {
                setImageDrawable(IosWidgetSizeGlyph(size, color, selected = size == current))
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = context.getString(size.labelRes)
                isEnabled = supported
                alpha = if (supported) 1f else DISABLED_SIZE_ALPHA
                isSelected = size == current
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(if (night) 0x24FFFFFF else 0x1F000000))
                    addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
                    setExitFadeDuration(150)
                }
                setOnClickListener {
                    if (!isOpen) return@setOnClickListener
                    close(true)
                    if (size == current) return@setOnClickListener
                    // Once the widget is back in its cell (the menu's pre-drag gave it back).
                    launcher.dragLayer.post {
                        if (IosWidgetResize.resize(launcher, widget, size)) {
                            IosHaptics.tick(widget)
                        } else {
                            Toast.makeText(launcher, R.string.ios_widget_resize_no_space, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            row.addView(button, LinearLayout.LayoutParams(0, height, 1f))
        }
        group.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** The item's visible bounds in the drag layer: a folder's icon, a widget's content. */
    private fun anchorBounds(dragLayer: BaseDragLayer<*>): Rect {
        val bounds = Rect()
        val scale = dragLayer.getDescendantRectRelativeToSelf(item, bounds)
        val visual = Rect()
        (item as? DraggableView)?.getWorkspaceVisualDragBounds(visual)
        if (visual.isEmpty) return bounds
        return Rect(
            bounds.left + (visual.left * scale).roundToInt(),
            bounds.top + (visual.top * scale).roundToInt(),
            bounds.left + (visual.right * scale).roundToInt(),
            bounds.top + (visual.bottom * scale).roundToInt(),
        )
    }

    private fun animateOpen() {
        alpha = 0f
        scaleX = MIN_SCALE
        scaleY = MIN_SCALE
        val anim = AnimatorSet()
        anim.play(ObjectAnimator.ofFloat(this, ALPHA, 1f).setDuration(OPEN_FADE_MS))
        // Springs out of the item (stiffness ~600, damping ~0.78), see IosContextMenu.
        anim.play(IosContextMenu.createMenuOpenScaleAnimator(this))
        anim.play(backdrop.createAnimator(true, BACKDROP_OPEN_MS))
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (openCloseAnimator === animation) openCloseAnimator = null
            }
        })
        openCloseAnimator = anim
        anim.start()
    }

    override fun handleClose(animate: Boolean) {
        if (!mIsOpen) return
        mIsOpen = false
        removeDragListener()
        openCloseAnimator?.cancel()
        openCloseAnimator = null
        if (!animate) {
            closeComplete()
            return
        }
        val anim = AnimatorSet()
        anim.play(ObjectAnimator.ofFloat(this, ALPHA, 0f).setDuration(CLOSE_MS))
        anim.play(ObjectAnimator.ofFloat(this, SCALE_X, MIN_SCALE).setDuration(CLOSE_MS))
        anim.play(ObjectAnimator.ofFloat(this, SCALE_Y, MIN_SCALE).setDuration(CLOSE_MS))
        anim.play(backdrop.createAnimator(false, BACKDROP_CLOSE_MS))
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (openCloseAnimator === animation) openCloseAnimator = null
                closeComplete()
            }
        })
        openCloseAnimator = anim
        anim.start()
    }

    private fun closeComplete() {
        backdrop.detach()
        (parent as? ViewGroup)?.removeView(this)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // Never leave the dim, the blur or a hidden item behind, whichever way the menu went.
        removeDragListener()
        backdrop.detach()
    }

    private fun removeDragListener() {
        if (dragListenerAdded) {
            dragListenerAdded = false
            launcher.dragController.removeDragListener(this)
        }
    }

    /**
     * After a pre-drag that didn't turn into a drag: puts a widget view back where it was if the
     * drag view took it (see [preDragCondition]), and shows the item again (the drag hid it).
     */
    private fun restoreItem() {
        val dragView = preDragView
        preDragView = null
        val parent = itemParent
        if (parent != null && item.parent !== parent) {
            if (dragView != null && item.parent === dragView) {
                // Lets the (already removed) drag view forget its content, so nothing re-adds it
                // a second time later.
                try {
                    dragView.detachContentView(/* reattachToPreviousParent= */ false)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to detach the widget from its drag view", e)
                }
            }
            try {
                (item.parent as? ViewGroup)?.removeView(item)
                itemLayoutParams?.let { item.layoutParams = it }
                if (item.parent == null) {
                    parent.addView(item, itemIndex.coerceIn(0, parent.childCount))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to put the widget back", e)
            }
        }
        item.visibility = VISIBLE
    }

    companion object {
        private const val TAG = "IosItemContextMenu"

        private const val MIN_SCALE = 0.4f
        private const val OPEN_FADE_MS = 100L
        private const val CLOSE_MS = 180L
        private const val BACKDROP_OPEN_MS = 220L
        private const val BACKDROP_CLOSE_MS = 200L

        /** A size the widget can't take, in the size row. */
        private const val DISABLED_SIZE_ALPHA = 0.3f

        /** Lets the folder open before its name field takes the focus (and the keyboard). */
        private const val RENAME_FOCUS_DELAY_MS = 350L

        /** Whether a widget or folder menu is showing on [launcher]. */
        @JvmStatic
        fun isOpen(launcher: Launcher): Boolean =
            AbstractFloatingView.getOpenView<AbstractFloatingView>(launcher, AbstractFloatingView.TYPE_OPTIONS_POPUP) is
                IosItemContextMenu

        /**
         * Shows the menu for a long-pressed widget or folder [view] on the home screen or in the
         * dock, and returns the pre-drag condition to start its drag with (DragOptions), or null
         * if there is no menu for it (the drag then starts right away, as before).
         */
        @JvmStatic
        fun showFor(launcher: Launcher, view: View): DragOptions.PreDragCondition? {
            return try {
                if (!canShow(launcher)) return null
                val info = view.tag as? ItemInfo ?: return null
                if (info.container != LauncherSettings.Favorites.CONTAINER_DESKTOP &&
                    info.container != LauncherSettings.Favorites.CONTAINER_HOTSEAT
                ) {
                    return null
                }
                val actions = when {
                    view is FolderIcon && info is FolderInfo -> folderActions(launcher, view, info)
                    view is LauncherAppWidgetHostView && info is LauncherAppWidgetInfo ->
                        widgetActions(launcher, view, info)
                    else -> return null
                }
                // The reference design: the widget's sizes above its actions (not with a locked home screen).
                val sizes: List<IosWidgetSize> = if (
                    view is LauncherAppWidgetHostView && !IosContextMenu.isHomeScreenLocked(launcher)
                ) {
                    IosWidgetResize.supportedSizes(view)
                } else {
                    emptyList()
                }
                if (actions.isEmpty() && sizes.size < 2) return null
                val menu = IosItemContextMenu(launcher, view)
                if (menu.show(actions, sizes)) {
                    menu.preDragCondition
                } else {
                    menu.closeComplete()
                    null
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to show the menu", e)
                null
            }
        }

        private fun canShow(launcher: Launcher): Boolean =
            IosContextMenu.isEnabled(launcher) &&
                IosContextMenu.canShowFor(launcher) &&
                launcher.isInState(LauncherState.NORMAL) &&
                launcher.workspace?.isSwitchingState != true &&
                !launcher.dragController.isDragging &&
                AbstractFloatingView.getTopOpenView(launcher) == null

        private fun widgetActions(
            launcher: Launcher,
            view: LauncherAppWidgetHostView,
            info: LauncherAppWidgetInfo,
        ): List<Action> = buildList {
            val provider = runCatching { view.appWidgetInfo as? LauncherAppWidgetProviderInfo }.getOrNull()
            if (view !is PendingAppWidgetHostView && IosSmartStackView.isSmartStack(launcher, provider) &&
                info.appWidgetId > AppWidgetManager.INVALID_APPWIDGET_ID
            ) {
                add(
                    Action(R.drawable.ic_ios_menu_edit_stack, R.string.ios_menu_edit_stack, false) {
                        IosSmartStackEditor.show(launcher, info.appWidgetId)
                    },
                )
            }
            if (view !is PendingAppWidgetHostView && provider != null && provider.isReconfigurable &&
                info.appWidgetId > AppWidgetManager.INVALID_APPWIDGET_ID
            ) {
                add(
                    Action(R.drawable.ic_ios_menu_info, R.string.ios_menu_edit_widget, false) {
                        launcher.dropTargetHandler.reconfigureWidget(info.appWidgetId, info)
                    },
                )
            }
            if (!IosContextMenu.isHomeScreenLocked(launcher)) add(editHomeScreen(launcher))
            if (RemoveAppDialog.canRemoveFromHome(launcher, info)) {
                add(
                    Action(R.drawable.ic_ios_menu_remove, R.string.ios_menu_remove_widget, true) {
                        RemoveAppDialog.showRemoveWidget(launcher, view, info)
                    },
                )
            }
        }

        private fun folderActions(launcher: Launcher, icon: FolderIcon, info: FolderInfo): List<Action> = buildList {
            if (IosContextMenu.isHomeScreenLocked(launcher)) return@buildList
            add(Action(R.drawable.ios_menu_glyph_rename, R.string.ios_menu_rename, false) { renameFolder(icon) })
            add(editHomeScreen(launcher))
            if (RemoveAppDialog.canRemoveFromHome(launcher, info)) {
                add(
                    Action(R.drawable.ic_ios_menu_remove, R.string.ios_menu_remove_folder, true) {
                        RemoveAppDialog.showRemoveFolder(launcher, icon)
                    },
                )
            }
        }

        /** "Edit Home Screen": closes the menu and starts jiggle mode. */
        private fun editHomeScreen(launcher: Launcher) =
            Action(R.drawable.ic_ios_menu_edit_home, R.string.ios_menu_edit_home_screen, false) {
                AbstractFloatingView.closeAllOpenViews(launcher)
                if (!launcher.isInState(LauncherState.EDIT_MODE)) {
                    launcher.stateManager.goToState(LauncherState.EDIT_MODE)
                }
            }

        /** "Rename": opens the folder with its name selected for editing, keyboard up, like the reference design. */
        private fun renameFolder(icon: FolderIcon) {
            val folder = icon.folder ?: return
            if (!icon.isAttachedToWindow || folder.isDestroyed) return
            if (!folder.isOpen) folder.animateOpen()
            folder.postDelayed({
                if (!folder.isOpen || folder.isDestroyed) return@postDelayed
                val name = folder.findViewById<View>(R.id.folder_name) as? ExtendedEditText
                    ?: return@postDelayed
                // Focusing the field starts the folder's own name editing (Folder.onFocusChange).
                if (name.showKeyboard()) name.selectAll()
            }, RENAME_FOCUS_DELAY_MS)
        }
    }
}

/**
 * What sits behind an open [IosItemContextMenu]: a black scrim dimming everything below the menu,
 * on Android 12+ a blur of the home screen ([HomeBlur]), and a copy of the item drawn sharp above
 * the scrim ([IosItemMenuCopyView]), with the real item hidden while the copy shows.
 */
internal class IosItemMenuBackdrop(private val launcher: Launcher, private val item: View) {

    private val scrim = View(launcher).apply {
        setBackgroundColor(Color.BLACK)
        alpha = 0f
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val copy = IosItemMenuCopyView(launcher, item)
    private val blurTargets: List<View> =
        if (launcher.isInState(LauncherState.NORMAL)) HomeBlur.homeScreenViews(launcher) else emptyList()
    private val blurRadiusPx = BLUR_RADIUS_DP * launcher.resources.displayMetrics.density

    private var progress = 0f
    private var attached = false
    private var itemHidden = false
    private var savedItemAlpha = 1f

    /** Adds the scrim and the copy right below [menu], which must be in the drag layer. */
    fun attach(menu: View): Boolean {
        val dragLayer = launcher.dragLayer ?: return false
        if (menu.parent !== dragLayer) return false
        val index = dragLayer.indexOfChild(menu)
        val scrimParams = BaseDragLayer.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { ignoreInsets = true }
        dragLayer.addView(scrim, index, scrimParams)
        val bounds = Rect()
        val scale = dragLayer.getDescendantRectRelativeToSelf(item, bounds)
        if (!bounds.isEmpty) {
            copy.configure(scale)
            val copyParams = BaseDragLayer.LayoutParams(bounds.width(), bounds.height()).apply {
                customPosition = true
                x = bounds.left
                y = bounds.top
                ignoreInsets = true
            }
            dragLayer.addView(copy, index + 1, copyParams)
        }
        attached = true
        return true
    }

    /** Shows the sharp copy above the scrim (hiding the real item), or gives the item back. */
    fun setLifted(lifted: Boolean) {
        val show = lifted && attached && copy.parent != null
        copy.visibility = if (show) View.VISIBLE else View.INVISIBLE
        if (show && !itemHidden) {
            // The copy draws the item itself (View.draw), which its own alpha doesn't affect.
            savedItemAlpha = item.alpha
            item.alpha = 0f
            itemHidden = true
            copy.invalidate()
        } else if (!show && itemHidden) {
            item.alpha = savedItemAlpha
            itemHidden = false
        }
    }

    /** Animates the dim and blur in or out from their current state. */
    fun createAnimator(show: Boolean, duration: Long): Animator =
        ValueAnimator.ofFloat(progress, if (show) 1f else 0f).apply {
            this.duration = duration
            interpolator = if (show) Interpolators.DECELERATE else Interpolators.ACCELERATE_DECELERATE
            // Ignored once detached, so a late frame can't bring the blur back.
            addUpdateListener { if (attached) setProgress(it.animatedValue as Float) }
        }

    /** Removes everything and gives the item back. Safe to call repeatedly. */
    fun detach() {
        if (attached) setProgress(0f)
        attached = false
        setLifted(false)
        (scrim.parent as? ViewGroup)?.removeView(scrim)
        (copy.parent as? ViewGroup)?.removeView(copy)
        HomeBlur.clear(this)
    }

    private fun setProgress(value: Float) {
        progress = value
        scrim.alpha = value * SCRIM_ALPHA
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurTargets.isNotEmpty()) {
            HomeBlur.set(this, blurRadiusPx * value, blurTargets)
        }
    }

    companion object {
        private const val SCRIM_ALPHA = 0.3f
        private const val BLUR_RADIUS_DP = 20f
    }
}

/**
 * Draws [source] (a widget or folder icon) scaled to its own bounds, through [View.draw], so it
 * shows even while the real view is hidden (alpha 0) under the blurred home screen. Rounded widget
 * corners (the host view's outline clip) are applied to the copy too.
 */
@SuppressLint("ViewConstructor")
internal class IosItemMenuCopyView(context: Context, private val source: View) : View(context) {

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = INVISIBLE
    }

    fun configure(scale: Float) {
        // The source's outline is in its own coordinates: only usable at (about) the same size.
        if (source.clipToOutline && abs(scale - 1f) < 0.01f) {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    source.outlineProvider?.getOutline(source, outline)
                }
            }
            clipToOutline = true
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (source.width <= 0 || source.height <= 0) return
        val save = canvas.save()
        try {
            canvas.scale(width.toFloat() / source.width, height.toFloat() / source.height)
            source.draw(canvas)
        } catch (e: Exception) {
            Log.w("IosItemContextMenu", "Failed to draw the lifted item", e)
        } finally {
            canvas.restoreToCount(save)
        }
    }
}

/**
 * A widget size glyph of the menu's size row (like the reference design's): a rounded rectangle with the size's
 * proportions (small square, wide medium, large square), filled for the widget's current size.
 */
internal class IosWidgetSizeGlyph(
    private val size: IosWidgetSize,
    private val color: Int,
    private val selected: Boolean,
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun getIntrinsicWidth(): Int = GLYPH_BOX_PX

    override fun getIntrinsicHeight(): Int = GLYPH_BOX_PX

    override fun draw(canvas: Canvas) {
        val b = bounds
        val unit = minOf(b.width(), b.height()) / 4.6f
        val w = size.spanX / 2 * unit * 1.9f
        val h = size.spanY / 2 * unit * 1.9f
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        val stroke = unit * 0.32f
        val radius = unit * 0.55f
        paint.color = color
        if (selected) {
            paint.style = Paint.Style.FILL
        } else {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke
            rect.inset(stroke / 2f, stroke / 2f)
        }
        canvas.drawRoundRect(rect, radius, radius, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        /** 24dp at xxhdpi-ish densities; the image view centers it. */
        val GLYPH_BOX_PX = (24 * android.content.res.Resources.getSystem().displayMetrics.density).toInt()
    }
}
