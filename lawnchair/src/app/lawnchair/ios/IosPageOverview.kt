package app.lawnchair.ios

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Build
import android.util.Log
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import app.lawnchair.ios.motion.IosMotion
import com.android.app.animation.Interpolators
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.CellLayout
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.views.BaseDragLayer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The reference page overview of edit mode ("Edit Pages"), opened by tapping the page dots capsule
 * (IosSearchPillIndicator): every home screen page as a scaled-down thumbnail in a grid over the
 * blurred, dimmed home screen, each with a check circle below it.
 *  - Unchecking a page hides it (its items stay; swiping skips it), checking shows it again; at
 *    least one page stays visible, and the first page can't be hidden while it carries the pinned
 *    search bar.
 *  - Touch and hold a thumbnail, then drag it, to reorder the pages.
 *  - An empty page has a "-" badge that deletes it.
 *  - "Done" (top right), Back or a tap on the background apply the changes ([IosHomePages]) and
 *    close the overview; edit mode goes on.
 *
 * Thumbnails draw the pages' own views (hidden pages are kept out of the workspace for that).
 */
@SuppressLint("ViewConstructor")
class IosPageOverview private constructor(private val launcher: Launcher) : AbstractFloatingView(launcher, null) {

    private class Page(val screenId: Int, val layout: CellLayout, var hidden: Boolean, val pinned: Boolean) {
        val empty: Boolean get() = layout.shortcutsAndWidgets.childCount == 0
    }

    private val density = resources.displayMetrics.density
    private val pages = ArrayList<Page>()
    private val deleted = ArrayList<Page>()
    private val originalHidden = HashSet<Int>()
    private var applied = false

    private val header = FrameLayout(launcher)
    private val doneButton = TextView(launcher)
    private val recycler = RecyclerView(launcher)
    private val adapter = PageAdapter()
    private var thumbWidth = 0
    private var thumbHeight = 0

    private val blurTargets: List<View> = HomeBlur.homeScreenViews(launcher)
    private val blurRadius = BLUR_RADIUS_DP * density
    private var progress = 0f
    private var animator: ValueAnimator? = null

    init {
        orientation = VERTICAL
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setBackgroundColor(Color.BLACK)
        background.alpha = 0
    }

    override fun isOfType(type: Int): Boolean = type and TYPE_DRAG_DROP_POPUP != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean = false

    private fun dp(value: Float): Int = (value * density).roundToInt()

    // region Pages

    /** Visible pages from the workspace and hidden ones from [IosHomePages], in screen order. */
    private fun loadPages(): Boolean {
        val workspace = launcher.workspace ?: return false
        val visible = workspace.screenOrder.toArray().filter { it >= 0 }
        val hidden = IosHomePages.hiddenPages(launcher)
        val reference = visible.firstNotNullOfOrNull { workspace.getScreenWithId(it) }?.takeIf { it.width > 0 }
            ?: return false
        val all = (visible + hidden.keys).distinct().sorted()
        for (id in all) {
            val layout = hidden[id] ?: workspace.getScreenWithId(id) ?: continue
            if (layout.parent == null) ensureLaidOut(layout, reference.width, reference.height)
            pages += Page(id, layout, hidden = id in hidden, pinned = IosHomePages.isPinned(launcher, id))
        }
        originalHidden += hidden.keys
        return pages.isNotEmpty()
    }

    /** A page taken out of the workspace before it was ever laid out gets the size of the others. */
    private fun ensureLaidOut(layout: CellLayout, width: Int, height: Int) {
        if (layout.width == width && layout.height == height && !layout.isLayoutRequested) return
        try {
            layout.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
            layout.layout(0, 0, width, height)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't lay out a hidden page", e)
        }
    }

    private fun toggle(position: Int) {
        val page = pages.getOrNull(position) ?: return
        if (page.pinned || page.empty) return
        if (!page.hidden && pages.count { !it.hidden } <= 1) {
            Toast.makeText(launcher, R.string.ios_pages_last_visible, Toast.LENGTH_SHORT).show()
            return
        }
        page.hidden = !page.hidden
        IosHaptics.tick(this)
        adapter.notifyItemChanged(position)
    }

    private fun delete(position: Int) {
        val page = pages.getOrNull(position) ?: return
        if (!page.empty || page.pinned) return
        if (pages.count { !it.hidden && it !== page } < 1) return
        pages.removeAt(position)
        deleted += page
        IosHaptics.tick(this)
        adapter.notifyItemRemoved(position)
    }

    /** Applies hiding, deleting and the new order (once). */
    private fun applyChanges() {
        if (applied) return
        applied = true
        try {
            deleted.forEach { IosHomePages.deleteEmptyPage(launcher, it.screenId) }
            val order = pages.map { it.screenId }
            val hidden = pages.filter { it.hidden }.map { it.screenId }.toSet()
            if (order != order.sorted()) {
                IosHomePages.reorder(launcher, order, hidden)
            } else {
                for (page in pages) {
                    val wasHidden = page.screenId in originalHidden
                    if (page.hidden && !wasHidden) {
                        IosHomePages.hide(launcher, page.screenId)
                    } else if (!page.hidden && wasHidden) {
                        IosHomePages.show(launcher, page.screenId)
                    }
                }
                IosHomePages.setHiddenScreenIds(launcher, hidden)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to apply the page changes", e)
        }
        // Pages that came back (or moved) get their "-" badges, handles and jiggle.
        EditModeController.onWorkspaceRebound(launcher)
    }

    // endregion

    // region UI

    private fun build(dragLayer: BaseDragLayer<*>) {
        val insets = dragLayer.insets
        setPadding(insets.left, 0, insets.right, 0)

        // Header: "Done" on the trailing side, below the status bar.
        header.setPadding(0, insets.top, 0, 0)
        doneButton.apply {
            setText(R.string.ios_pages_done)
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, DONE_TEXT_SP)
            typeface = IosSmartStackEditor.semiBold(launcher)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = RippleDrawable(
                ColorStateList.valueOf(0x1F000000),
                GradientDrawable().apply {
                    cornerRadius = dp(DONE_HEIGHT_DP / 2f).toFloat()
                    setColor(DONE_BACKGROUND)
                },
                null,
            )
            isClickable = true
            isFocusable = true
            setOnClickListener {
                IosHaptics.confirm(it)
                close(true)
            }
        }
        header.addView(
            doneButton,
            FrameLayout.LayoutParams(dp(DONE_WIDTH_DP), dp(DONE_HEIGHT_DP), Gravity.END or Gravity.CENTER_VERTICAL)
                .apply { marginEnd = dp(DONE_SIDE_MARGIN_DP) },
        )
        // A tap on the background closes the overview, like the reference design.
        header.setOnClickListener { close(true) }
        addView(header, LinearLayout.LayoutParams(MATCH_PARENT, insets.top + dp(HEADER_HEIGHT_DP)))

        // The grid of pages.
        val width = dragLayer.width - insets.left - insets.right
        val sidePadding = dp(GRID_SIDE_PADDING_DP)
        // Few pages share the width (as the grid below does): two pages are shown large, like
        // The reference design, instead of at the size they would have in a row of three.
        val column = (width - 2 * sidePadding) / pages.size.coerceIn(1, COLUMNS)
        val reference = pages.first().layout
        val aspect = reference.height.toFloat() / max(1, reference.width)
        thumbWidth = minOf(column - 2 * dp(THUMB_H_MARGIN_DP), (width * MAX_THUMB_WIDTH_FRACTION).roundToInt())
        thumbHeight = (thumbWidth * aspect).roundToInt()
        // Three rows fit on the screen when they can (else the grid scrolls).
        val rowsHeight = dragLayer.height - insets.top - insets.bottom - dp(HEADER_HEIGHT_DP + 24f)
        val perRow = thumbHeight + dp(ITEM_EXTRA_HEIGHT_DP)
        if (perRow * MIN_VISIBLE_ROWS > rowsHeight && rowsHeight > 0) {
            val scale = rowsHeight / (perRow * MIN_VISIBLE_ROWS).toFloat()
            thumbWidth = (thumbWidth * scale).roundToInt()
            thumbHeight = (thumbHeight * scale).roundToInt()
        }
        // Like the reference design, a few pages sit in the middle of the screen instead of the top-left corner:
        // fewer pages than columns share the width, and a grid shorter than the screen is centred.
        recycler.layoutManager = GridLayoutManager(launcher, pages.size.coerceIn(1, COLUMNS))
        recycler.adapter = adapter
        recycler.clipToPadding = false
        recycler.overScrollMode = OVER_SCROLL_NEVER
        val rows = (pages.size + COLUMNS - 1) / COLUMNS
        val gridHeight = rows * (thumbHeight + dp(ITEM_EXTRA_HEIGHT_DP))
        // Centred on the whole screen, so the header above the grid counts against the top gap.
        val centredTop = (dragLayer.height - gridHeight) / 2 - insets.top - dp(HEADER_HEIGHT_DP)
        recycler.setPadding(sidePadding, max(dp(8f), centredTop), sidePadding, insets.bottom + dp(24f))
        ItemTouchHelper(ReorderCallback()).attachToRecyclerView(recycler)
        val tapDetector = GestureDetector(launcher, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (recycler.findChildViewUnder(e.x, e.y) == null) close(true)
                return false
            }
        })
        recycler.setOnTouchListener { _, event ->
            tapDetector.onTouchEvent(event)
            false
        }
        addView(recycler, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    private inner class PageHolder(
        val root: LinearLayout,
        val thumb: PageThumbnailView,
        val check: CheckCircleView,
        val delete: View,
    ) : RecyclerView.ViewHolder(root)

    private inner class PageAdapter : RecyclerView.Adapter<PageHolder>() {
        override fun getItemCount(): Int = pages.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val root = LinearLayout(launcher).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                clipChildren = false
                clipToPadding = false
                setPadding(0, dp(10f), 0, dp(10f))
            }
            val frame = FrameLayout(launcher).apply {
                clipChildren = false
                clipToPadding = false
            }
            val thumb = PageThumbnailView(launcher)
            frame.addView(thumb, FrameLayout.LayoutParams(thumbWidth, thumbHeight))
            val delete = View(launcher).apply {
                background = MinusBadgeDrawable()
                contentDescription = launcher.getString(R.string.ios_pages_delete)
                isClickable = true
                isFocusable = true
            }
            frame.addView(
                delete,
                FrameLayout.LayoutParams(dp(BADGE_DP), dp(BADGE_DP), Gravity.START or Gravity.TOP).apply {
                    leftMargin = -dp(BADGE_DP / 3f)
                    topMargin = -dp(BADGE_DP / 3f)
                },
            )
            root.addView(frame, LinearLayout.LayoutParams(thumbWidth, thumbHeight))
            val check = CheckCircleView(launcher)
            root.addView(
                check,
                LinearLayout.LayoutParams(dp(CHECK_TOUCH_DP), dp(CHECK_TOUCH_DP)).apply { topMargin = dp(4f) },
            )
            root.layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            return PageHolder(root, thumb, check, delete)
        }

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            val page = pages[position]
            val number = position + 1
            holder.thumb.page = page.layout
            holder.thumb.alpha = if (page.hidden) HIDDEN_ALPHA else 1f
            holder.thumb.contentDescription = launcher.getString(
                if (page.hidden) R.string.ios_pages_page_hidden else R.string.ios_pages_page,
                number,
            )
            holder.thumb.invalidate()
            holder.check.checked = !page.hidden
            holder.check.visibility = if (page.empty) INVISIBLE else VISIBLE
            holder.check.alpha = if (page.pinned) PINNED_CHECK_ALPHA else 1f
            holder.check.contentDescription = launcher.getString(
                if (page.hidden) R.string.ios_pages_show else R.string.ios_pages_hide,
            )
            holder.check.setOnClickListener { toggle(holder.bindingAdapterPosition) }
            holder.delete.visibility = if (page.empty && !page.pinned) VISIBLE else GONE
            holder.delete.setOnClickListener { delete(holder.bindingAdapterPosition) }
        }
    }

    private inner class ReorderCallback : ItemTouchHelper.Callback() {
        override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
            val page = pages.getOrNull(viewHolder.bindingAdapterPosition) ?: return 0
            if (page.pinned) return 0
            val drag = ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
            return makeMovementFlags(drag, 0)
        }

        override fun canDropOver(
            recyclerView: RecyclerView,
            current: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean = pages.getOrNull(target.bindingAdapterPosition)?.pinned == false

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from !in pages.indices || to !in pages.indices || pages[to].pinned) return false
            pages.add(to, pages.removeAt(from))
            adapter.notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        override fun isLongPressDragEnabled(): Boolean = true

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                IosHaptics.press(viewHolder.itemView)
                viewHolder.itemView.animate().scaleX(LIFT_SCALE).scaleY(LIFT_SCALE).setDuration(LIFT_MS).start()
            }
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(LIFT_MS).start()
            // Page numbers follow the new order.
            recyclerView.post { adapter.notifyItemRangeChanged(0, pages.size) }
        }
    }

    // endregion

    // region Open / close

    private fun show(): Boolean {
        val dragLayer = launcher.dragLayer ?: return false
        if (dragLayer.width <= 0 || dragLayer.height <= 0) return false
        if (!loadPages()) return false
        build(dragLayer)
        dragLayer.addView(this, BaseDragLayer.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { ignoreInsets = true })
        mIsOpen = true
        EditModeController.setOverlayShowing(launcher, true)
        IosHaptics.tick(this)
        recycler.alpha = 0f
        recycler.scaleX = OPEN_SCALE
        recycler.scaleY = OPEN_SCALE
        doneButton.alpha = 0f
        animateProgress(1f, IosMotion.PANEL_OPEN.settleMs, null)
        return true
    }

    private fun animateProgress(target: Float, duration: Long, onEnd: (() -> Unit)?) {
        animator?.cancel()
        val opening = target > progress
        val spring = if (opening) IosMotion.PANEL_OPEN else IosMotion.PANEL_CLOSE
        animator = ValueAnimator.ofFloat(progress, target).apply {
            this.duration = duration
            interpolator = if (opening) spring.interpolator(duration) else Interpolators.ACCELERATE_DECELERATE
            addUpdateListener { setProgress(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) animator = null
                    if (!cancelled) onEnd?.invoke()
                }
            })
            start()
        }
    }

    private fun setProgress(value: Float) {
        progress = value
        val clamped = value.coerceIn(0f, 1f)
        background.alpha = (clamped * SCRIM_ALPHA * 255).roundToInt()
        recycler.alpha = clamped
        doneButton.alpha = clamped
        val scale = OPEN_SCALE + (1f - OPEN_SCALE) * value
        recycler.scaleX = scale
        recycler.scaleY = scale
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) HomeBlur.set(this, blurRadius * clamped, blurTargets)
    }

    override fun handleClose(animate: Boolean) {
        if (!mIsOpen) return
        mIsOpen = false
        applyChanges()
        EditModeController.setOverlayShowing(launcher, false)
        if (!animate || !isAttachedToWindow) {
            animator?.cancel()
            finishClose()
            return
        }
        animateProgress(0f, CLOSE_MS) { finishClose() }
    }

    private fun finishClose() {
        HomeBlur.clear(this)
        (parent as? ViewGroup)?.removeView(this)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // Never leave the blur behind.
        HomeBlur.clear(this)
    }

    // endregion

    companion object {
        private const val TAG = "IosPageOverview"

        private const val COLUMNS = 3

        /** A page thumbnail is never wider than this share of the screen. */
        private const val MAX_THUMB_WIDTH_FRACTION = 0.36f
        private const val MIN_VISIBLE_ROWS = 3
        private const val GRID_SIDE_PADDING_DP = 20f
        private const val THUMB_H_MARGIN_DP = 10f
        private const val ITEM_EXTRA_HEIGHT_DP = 20f + 4f + 36f
        private const val CHECK_TOUCH_DP = 36f
        private const val BADGE_DP = 24f
        private const val HEADER_HEIGHT_DP = 56f
        private const val DONE_WIDTH_DP = 72f
        private const val DONE_HEIGHT_DP = 30f
        private const val DONE_SIDE_MARGIN_DP = 24f
        private const val DONE_TEXT_SP = 15f
        private const val DONE_BACKGROUND = 0xE6FFFFFF.toInt()
        private const val HIDDEN_ALPHA = 0.45f
        private const val PINNED_CHECK_ALPHA = 0.5f
        private const val SCRIM_ALPHA = 0.3f
        private const val BLUR_RADIUS_DP = 24f
        private const val OPEN_SCALE = 0.9f
        private const val CLOSE_MS = 220L
        private const val LIFT_SCALE = 1.06f
        private const val LIFT_MS = 150L

        /** Whether the overview can open: edit mode, no drag, nothing else open. */
        @JvmStatic
        fun canShow(launcher: Launcher): Boolean =
            launcher.isInState(LauncherState.EDIT_MODE) &&
                IosHomePages.isSupported(launcher) &&
                !launcher.dragController.isDragging &&
                !launcher.isWorkspaceLoading &&
                launcher.workspace?.isSwitchingState != true &&
                AbstractFloatingView.getTopOpenView(launcher) == null

        /** Opens the page overview (from the page dots in edit mode). */
        @JvmStatic
        fun show(launcher: Launcher): Boolean {
            if (!canShow(launcher)) return false
            return try {
                IosPageOverview(launcher).show()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to show the page overview", e)
                false
            }
        }

        /** Closes the overview (applying its changes) when edit mode ends. */
        @JvmStatic
        fun dismiss(launcher: Launcher) {
            val open = AbstractFloatingView.getOpenView<AbstractFloatingView>(
                launcher,
                AbstractFloatingView.TYPE_DRAG_DROP_POPUP,
            )
            if (open is IosPageOverview) open.close(false)
        }
    }
}

/** A page of the overview: the page's views drawn scaled into a rounded card. */
private class PageThumbnailView(context: Context) : View(context) {

    var page: CellLayout? = null

    private val density = resources.displayMetrics.density
    private val rect = RectF()
    private val clip = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x24FFFFFF }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = max(1f, density)
        color = 0x40FFFFFF
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = CORNER_DP * density
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, radius, radius, fill)
        val layout = page
        if (layout != null && layout.width > 0 && layout.height > 0) {
            val save = canvas.save()
            clip.rewind()
            clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
            canvas.clipPath(clip)
            val scale = min(w / layout.width, h / layout.height)
            canvas.translate((w - layout.width * scale) / 2f, (h - layout.height * scale) / 2f)
            canvas.scale(scale, scale)
            try {
                layout.draw(canvas)
            } catch (e: RuntimeException) {
                Log.w("IosPageOverview", "Couldn't draw a page", e)
            }
            canvas.restoreToCount(save)
        }
        rect.inset(border.strokeWidth / 2f, border.strokeWidth / 2f)
        canvas.drawRoundRect(rect, radius, radius, border)
    }

    private companion object {
        const val CORNER_DP = 16f
    }
}

/** The check circle under a page: blue with a white tick when shown, an empty ring when hidden. */
private class CheckCircleView(context: Context) : View(context) {

    var checked = true
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tick = Path()

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = checked
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = CIRCLE_DP * density / 2f
        if (checked) {
            paint.style = Paint.Style.FILL
            paint.color = TINT
            canvas.drawCircle(cx, cy, r, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = r * 0.18f
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = Color.WHITE
            tick.rewind()
            tick.moveTo(cx - r * 0.42f, cy + r * 0.02f)
            tick.lineTo(cx - r * 0.1f, cy + r * 0.34f)
            tick.lineTo(cx + r * 0.45f, cy - r * 0.3f)
            canvas.drawPath(tick, paint)
        } else {
            paint.style = Paint.Style.FILL
            paint.color = 0x33FFFFFF
            canvas.drawCircle(cx, cy, r, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f * density
            paint.color = Color.WHITE
            canvas.drawCircle(cx, cy, r - paint.strokeWidth / 2f, paint)
        }
    }

    private companion object {
        const val CIRCLE_DP = 24f
        const val TINT = 0xFF0A84FF.toInt()
    }
}

/** The "-" badge of an empty page: a grey disc with a dark bar. */
private class MinusBadgeDrawable : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val r = min(b.width(), b.height()) / 2f
        paint.color = 0xF2D1D1D6.toInt()
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = 0xFF3A3A3C.toInt()
        val half = r * 0.48f
        val t = r * 0.18f
        canvas.drawRoundRect(cx - half, cy - t / 2f, cx + half, cy + t / 2f, t / 2f, t / 2f, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
