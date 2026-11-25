package app.lawnchair.ios

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.lawnchair.ios.motion.IosMotion
import app.lawnchair.ios.widgets.IosSmartStackEditing
import app.lawnchair.ios.widgets.SmartStackTile
import com.android.app.animation.Interpolators
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.views.BaseDragLayer
import java.util.Calendar
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The reference design "Edit Stack" sheet of a Smart Stack (opened from the stack's long-press menu on the home
 * screen or in the Today View): the stack's widgets in a grouped list, each with a red minus to
 * take it out of the stack and a grip to drag it to another place; the widgets the stack doesn't
 * hold below, with a green plus; and the "Smart Rotate" switch. Every change is saved and shown by
 * the stack right away ([IosSmartStackEditing]); "Done", Back or a tap outside close the sheet.
 */
@SuppressLint("ViewConstructor")
class IosSmartStackEditor private constructor(
    private val launcher: Launcher,
    private val appWidgetId: Int,
) : AbstractFloatingView(launcher, null) {

    private val density = resources.displayMetrics.density
    private val palette = SheetPalette.of(launcher)
    private val stack = IosSmartStackEditing(launcher, appWidgetId)

    private val card = LinearLayout(launcher)
    private val moreGroup = LinearLayout(launcher)
    private val moreHeader = sectionHeader(R.string.ios_smart_stack_more_widgets)
    private val recycler = RecyclerView(launcher)
    private val adapter = PagesAdapter()
    private lateinit var touchHelper: ItemTouchHelper
    private var openCloseAnimator: Animator? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(Color.BLACK)
        background.alpha = 0
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        buildCard()
    }

    override fun isOfType(type: Int): Boolean = type and TYPE_DRAG_DROP_POPUP != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !launcher.dragLayer.isEventOverView(card, ev)) {
            // A tap outside the sheet closes it, like "Done".
            close(true)
            return true
        }
        return false
    }

    // region UI

    private fun dp(value: Float): Int = (value * density).roundToInt()

    private fun buildCard() {
        val radius = dp(CARD_RADIUS_DP).toFloat()
        card.orientation = VERTICAL
        card.background = GradientDrawable().apply {
            cornerRadius = radius
            setColor(palette.sheet)
        }
        card.outlineProvider = roundedOutline(radius)
        card.clipToOutline = true
        card.elevation = dp(16f).toFloat()
        card.setPadding(dp(16f), dp(8f), dp(16f), dp(16f))
        card.isClickable = true // touches on the sheet never reach the home screen

        // Header: title, "Done" on the trailing side.
        val header = FrameLayout(launcher)
        header.addView(
            TextView(launcher).apply {
                setText(R.string.ios_smart_stack_edit_title)
                setTextColor(palette.label)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = semiBold(launcher)
                gravity = Gravity.CENTER
            },
            FrameLayout.LayoutParams(MATCH_PARENT, dp(48f)),
        )
        header.addView(
            TextView(launcher).apply {
                setText(R.string.ios_smart_stack_done)
                setTextColor(palette.tint)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = semiBold(launcher)
                gravity = Gravity.CENTER
                setPadding(dp(8f), 0, dp(4f), 0)
                isClickable = true
                isFocusable = true
                background = highlight(palette, 0f)
                setOnClickListener {
                    IosHaptics.confirm(it)
                    close(true)
                }
            },
            FrameLayout.LayoutParams(WRAP_CONTENT, dp(48f), Gravity.END or Gravity.CENTER_VERTICAL),
        )
        card.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // The stack's widgets (drag to reorder).
        card.addView(sectionHeader(R.string.ios_smart_stack_in_stack))
        recycler.layoutManager = LinearLayoutManager(launcher)
        recycler.adapter = adapter
        recycler.overScrollMode = OVER_SCROLL_NEVER
        recycler.isNestedScrollingEnabled = false
        recycler.background = groupBackground()
        recycler.outlineProvider = roundedOutline(dp(GROUP_RADIUS_DP).toFloat())
        recycler.clipToOutline = true
        recycler.addItemDecoration(SeparatorDecoration())
        touchHelper = ItemTouchHelper(DragCallback())
        touchHelper.attachToRecyclerView(recycler)
        card.addView(recycler, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Widgets the stack doesn't hold.
        card.addView(moreHeader)
        moreGroup.orientation = VERTICAL
        moreGroup.background = groupBackground()
        moreGroup.outlineProvider = roundedOutline(dp(GROUP_RADIUS_DP).toFloat())
        moreGroup.clipToOutline = true
        card.addView(moreGroup, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Smart Rotate.
        val rotateGroup = LinearLayout(launcher).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = groupBackground()
            outlineProvider = roundedOutline(dp(GROUP_RADIUS_DP).toFloat())
            clipToOutline = true
            setPaddingRelative(dp(16f), 0, dp(12f), 0)
        }
        val toggle = IosToggleView(launcher, palette).apply {
            checked = stack.smartRotate
            contentDescription = launcher.getString(R.string.ios_smart_stack_smart_rotate)
            onChange = { stack.setSmartRotate(it) }
        }
        rotateGroup.addView(
            TextView(launcher).apply {
                setText(R.string.ios_smart_stack_smart_rotate)
                setTextColor(palette.label)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = regular(launcher)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        rotateGroup.addView(toggle, LinearLayout.LayoutParams(dp(51f), dp(31f)))
        rotateGroup.setOnClickListener { toggle.performClick() }
        card.addView(
            rotateGroup,
            LinearLayout.LayoutParams(MATCH_PARENT, dp(ROW_HEIGHT_DP)).apply { topMargin = dp(24f) },
        )
        card.addView(
            TextView(launcher).apply {
                setText(R.string.ios_smart_stack_smart_rotate_footer)
                setTextColor(palette.secondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = regular(launcher)
                setPaddingRelative(dp(16f), dp(6f), dp(16f), 0)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
        )

        refreshMoreGroup()
    }

    private fun sectionHeader(textRes: Int): TextView = TextView(launcher).apply {
        text = launcher.getString(textRes).uppercase()
        setTextColor(palette.secondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = regular(launcher)
        setPaddingRelative(dp(16f), dp(14f), dp(16f), dp(6f))
    }

    private fun groupBackground(): Drawable = GradientDrawable().apply {
        cornerRadius = dp(GROUP_RADIUS_DP).toFloat()
        setColor(palette.row)
    }

    /** The widgets the stack doesn't hold, each with a green "+". */
    private fun refreshMoreGroup() {
        moreGroup.removeAllViews()
        val missing = stack.missingPages()
        moreHeader.visibility = if (missing.isEmpty()) GONE else VISIBLE
        moreGroup.visibility = if (missing.isEmpty()) GONE else VISIBLE
        missing.forEachIndexed { index, page ->
            if (index > 0) {
                moreGroup.addView(
                    View(launcher).apply { setBackgroundColor(palette.separator) },
                    LinearLayout.LayoutParams(MATCH_PARENT, hairline()).apply { marginStart = dp(SEPARATOR_INSET_DP) },
                )
            }
            val row = PageRow(launcher, palette, page.label, page.tile, removable = false, draggable = false)
            row.badge.contentDescription = launcher.getString(R.string.ios_smart_stack_add, page.label)
            val add = View.OnClickListener {
                IosHaptics.tick(it)
                stack.add(page.index)
                adapter.notifyItemInserted(stack.pages.size - 1)
                // The first widget's "-" works again once there are two.
                if (stack.pages.size == 2) adapter.notifyItemChanged(0)
                refreshMoreGroup()
            }
            row.badge.setOnClickListener(add)
            row.setOnClickListener(add)
            moreGroup.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, dp(ROW_HEIGHT_DP)))
        }
    }

    private fun hairline(): Int = max(1, (0.5f * density).roundToInt())

    private inner class PagesAdapter : RecyclerView.Adapter<PageHolder>() {
        override fun getItemCount(): Int = stack.pages.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val row = PageRow(launcher, palette, "", null, removable = true, draggable = true)
            row.layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, dp(ROW_HEIGHT_DP))
            return PageHolder(row)
        }

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            val page = stack.pages[position]
            holder.row.bind(page.label, page.tile)
            holder.row.badge.contentDescription = launcher.getString(R.string.ios_smart_stack_remove, page.label)
            holder.row.grip?.contentDescription = launcher.getString(R.string.ios_smart_stack_reorder, page.label)
            // The last widget can't leave the stack.
            holder.row.badge.alpha = if (stack.pages.size > 1) 1f else 0.3f
            holder.row.badge.setOnClickListener {
                val index = holder.bindingAdapterPosition
                if (index == RecyclerView.NO_POSITION || stack.pages.size <= 1) return@setOnClickListener
                IosHaptics.tick(it)
                stack.remove(index)
                notifyItemRemoved(index)
                if (stack.pages.size == 1) notifyItemChanged(0)
                refreshMoreGroup()
            }
            holder.row.grip?.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(holder)
                false
            }
        }
    }

    private class PageHolder(val row: PageRow) : RecyclerView.ViewHolder(row)

    private inner class DragCallback : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
            stack.move(from, to)
            adapter.notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                IosHaptics.press(viewHolder.itemView)
                viewHolder.itemView.animate().scaleX(1.03f).scaleY(1.03f).setDuration(150L).start()
                viewHolder.itemView.translationZ = dp(6f).toFloat()
            }
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(150L).start()
            viewHolder.itemView.translationZ = 0f
            stack.commitOrder()
        }
    }

    /** Hairlines between the stack's rows, after the leading badge and tile. */
    private inner class SeparatorDecoration : RecyclerView.ItemDecoration() {
        private val paint = Paint().apply { color = palette.separator }

        override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
            val rtl = parent.layoutDirection == LAYOUT_DIRECTION_RTL
            val inset = dp(SEPARATOR_INSET_DP)
            val left = if (rtl) 0 else inset
            val right = if (rtl) parent.width - inset else parent.width
            for (i in 0 until parent.childCount - 1) {
                val child = parent.getChildAt(i)
                if (child.translationZ > 0f) continue
                val y = child.bottom + child.translationY
                c.drawRect(left.toFloat(), y - hairline(), right.toFloat(), y, paint)
            }
        }
    }

    // endregion

    // region Open / close

    private fun show(): Boolean {
        val dragLayer = launcher.dragLayer ?: return false
        if (dragLayer.width <= 0) return false
        val insets = dragLayer.insets
        setPadding(insets.left, insets.top, insets.right, insets.bottom)
        val width = min(dp(MAX_WIDTH_DP), dragLayer.width - insets.left - insets.right - dp(32f))
        // Scrolls when it doesn't fit (landscape); the list's drag keeps the scroll view still.
        val scroll = ScrollView(launcher).apply {
            overScrollMode = OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, dp(16f), 0, dp(16f))
        }
        scroll.addView(card, FrameLayout.LayoutParams(width, WRAP_CONTENT))
        addView(scroll, LinearLayout.LayoutParams(width, WRAP_CONTENT))
        dragLayer.addView(
            this,
            BaseDragLayer.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { ignoreInsets = true },
        )
        mIsOpen = true
        IosHaptics.tick(this)
        animateOpen()
        return true
    }

    private fun animateOpen() {
        card.alpha = 0f
        card.scaleX = OPEN_SCALE
        card.scaleY = OPEN_SCALE
        val spring = IosMotion.SNAPPY
        val anim = AnimatorSet()
        anim.play(ObjectAnimator.ofFloat(card, ALPHA, 1f).setDuration(OPEN_FADE_MS))
        anim.play(ObjectAnimator.ofFloat(card, SCALE_X, 1f).setDuration(spring.settleMs).apply { interpolator = spring.interpolator() })
        anim.play(ObjectAnimator.ofFloat(card, SCALE_Y, 1f).setDuration(spring.settleMs).apply { interpolator = spring.interpolator() })
        anim.play(scrimAnimator(SCRIM_ALPHA, OPEN_FADE_MS * 2))
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (openCloseAnimator === animation) openCloseAnimator = null
            }
        })
        openCloseAnimator = anim
        anim.start()
    }

    private fun scrimAnimator(to: Float, duration: Long): Animator =
        ValueAnimator.ofFloat(background.alpha / 255f, to).apply {
            this.duration = duration
            addUpdateListener { background.alpha = ((it.animatedValue as Float) * 255).roundToInt() }
        }

    override fun handleClose(animate: Boolean) {
        if (!mIsOpen) return
        mIsOpen = false
        stack.commitOrder()
        openCloseAnimator?.cancel()
        if (!animate) {
            (parent as? ViewGroup)?.removeView(this)
            return
        }
        val anim = AnimatorSet()
        anim.play(ObjectAnimator.ofFloat(card, ALPHA, 0f))
        anim.play(ObjectAnimator.ofFloat(card, SCALE_X, OPEN_SCALE))
        anim.play(ObjectAnimator.ofFloat(card, SCALE_Y, OPEN_SCALE))
        anim.play(scrimAnimator(0f, CLOSE_MS))
        anim.duration = CLOSE_MS
        anim.interpolator = Interpolators.ACCELERATE_DECELERATE
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                (parent as? ViewGroup)?.removeView(this@IosSmartStackEditor)
            }
        })
        openCloseAnimator = anim
        anim.start()
    }

    // endregion

    companion object {
        private const val CARD_RADIUS_DP = 26f
        private const val GROUP_RADIUS_DP = 12f
        private const val ROW_HEIGHT_DP = 52f
        private const val SEPARATOR_INSET_DP = 98f
        private const val MAX_WIDTH_DP = 380f
        private const val OPEN_SCALE = 0.92f
        private const val OPEN_FADE_MS = 120L
        private const val CLOSE_MS = 180L
        private const val SCRIM_ALPHA = 0.35f

        /** Opens the "Edit Stack" sheet of the Smart Stack [appWidgetId]. */
        @JvmStatic
        fun show(launcher: Launcher, appWidgetId: Int): Boolean {
            if (appWidgetId <= 0 || launcher.isDestroyed) return false
            if (AbstractFloatingView.getOpenView<AbstractFloatingView>(launcher, AbstractFloatingView.TYPE_DRAG_DROP_POPUP)
                    is IosSmartStackEditor
            ) {
                return false
            }
            return IosSmartStackEditor(launcher, appWidgetId).show()
        }

        internal fun roundedOutline(radius: Float) = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }

        internal fun regular(context: Context): Typeface =
            runCatching { ResourcesCompat.getFont(context, R.font.inter_regular) }.getOrNull() ?: Typeface.DEFAULT

        internal fun semiBold(context: Context): Typeface =
            runCatching { ResourcesCompat.getFont(context, R.font.inter_semi_bold) }.getOrNull()
                ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)

        internal fun highlight(palette: SheetPalette, radius: Float): Drawable = StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_pressed),
                GradientDrawable().apply {
                    cornerRadius = radius
                    setColor(palette.highlight)
                },
            )
            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
            setExitFadeDuration(150)
        }
    }
}

/** Colours of the reference grouped sheets (light / dark). */
internal class SheetPalette(
    val sheet: Int,
    val row: Int,
    val label: Int,
    val secondary: Int,
    val tertiary: Int,
    val separator: Int,
    val highlight: Int,
    val tint: Int,
    val red: Int,
    val green: Int,
    val toggleOff: Int,
) {
    companion object {
        private val LIGHT = SheetPalette(
            sheet = 0xFFF2F2F7.toInt(),
            row = 0xFFFFFFFF.toInt(),
            label = 0xFF000000.toInt(),
            secondary = 0x993C3C43.toInt(),
            tertiary = 0x4D3C3C43,
            separator = 0xFFC6C6C8.toInt(),
            highlight = 0x1F000000,
            tint = 0xFF007AFF.toInt(),
            red = 0xFFFF3B30.toInt(),
            green = 0xFF34C759.toInt(),
            toggleOff = 0xFFE9E9EA.toInt(),
        )
        private val DARK = SheetPalette(
            sheet = 0xFF1C1C1E.toInt(),
            row = 0xFF2C2C2E.toInt(),
            label = 0xFFFFFFFF.toInt(),
            secondary = 0x99EBEBF5.toInt(),
            tertiary = 0x4DEBEBF5,
            separator = 0xFF38383A.toInt(),
            highlight = 0x24FFFFFF,
            tint = 0xFF0A84FF.toInt(),
            red = 0xFFFF453A.toInt(),
            green = 0xFF30D158.toInt(),
            toggleOff = 0xFF39393D.toInt(),
        )

        fun of(context: Context): SheetPalette {
            val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            return if (night) DARK else LIGHT
        }
    }
}

/**
 * A row of the editor: a red "-" / green "+" badge, the widget's tile and name, and (for the
 * stack's own widgets) a grip to drag it.
 */
@SuppressLint("ViewConstructor")
private class PageRow(
    context: Context,
    private val palette: SheetPalette,
    label: String,
    tile: SmartStackTile?,
    removable: Boolean,
    draggable: Boolean,
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    val badge = View(context)
    private val tileView = TileView(context)
    private val labelView = TextView(context)
    val grip: View? = if (draggable) View(context) else null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(14f), 0, dp(8f), 0)
        background = IosSmartStackEditor.highlight(palette, 0f)

        badge.background = CircleGlyphDrawable(if (removable) palette.red else palette.green, plus = !removable)
        badge.isClickable = true
        badge.isFocusable = true
        addView(badge, LayoutParams(dp(22f), dp(22f)).apply { marginEnd = dp(14f) })
        addView(tileView, LayoutParams(dp(32f), dp(32f)).apply { marginEnd = dp(14f) })
        labelView.setTextColor(palette.label)
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        labelView.typeface = IosSmartStackEditor.regular(context)
        labelView.maxLines = 1
        addView(labelView, LayoutParams(0, WRAP_CONTENT, 1f))
        grip?.let {
            it.background = GripDrawable(palette.tertiary)
            addView(it, LayoutParams(dp(44f), dp(44f)))
        }
        bind(label, tile)
    }

    fun bind(label: String, tile: SmartStackTile?) {
        labelView.text = label
        tileView.tile = tile
        tileView.invalidate()
    }

    private fun dp(value: Float): Int = (value * density).roundToInt()
}

/** A widget's small rounded tile: a coloured square with its glyph (the date for Calendar). */
private class TileView(context: Context) : View(context) {
    var tile: SmartStackTile? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var glyph: Drawable? = null
    private var glyphRes = 0

    override fun onDraw(canvas: Canvas) {
        val tile = tile ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        paint.style = Paint.Style.FILL
        paint.color = tile.background
        canvas.drawRoundRect(rect, w * 0.22f, w * 0.22f, paint)
        when {
            tile.calendarDay -> {
                paint.color = 0xFFFF3B30.toInt()
                paint.textAlign = Paint.Align.CENTER
                paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                paint.textSize = h * 0.55f
                val day = Calendar.getInstance().get(Calendar.DAY_OF_MONTH).toString()
                val metrics = paint.fontMetrics
                canvas.drawText(day, w / 2f, h / 2f - (metrics.ascent + metrics.descent) / 2f, paint)
            }
            tile.clockFace -> {
                val cx = w / 2f
                val cy = h / 2f
                val r = w * 0.36f
                paint.color = Color.WHITE
                canvas.drawCircle(cx, cy, r, paint)
                paint.color = Color.BLACK
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeWidth = w * 0.06f
                canvas.drawLine(cx, cy, cx, cy - r * 0.62f, paint)
                canvas.drawLine(cx, cy, cx + r * 0.45f, cy + r * 0.2f, paint)
                paint.style = Paint.Style.FILL
            }
            else -> {
                if (glyphRes != tile.glyphRes) {
                    glyphRes = tile.glyphRes
                    glyph = ContextCompat.getDrawable(context, tile.glyphRes)?.mutate()
                }
                val d = glyph ?: return
                tile.glyphTint?.let { d.setTintList(ColorStateList.valueOf(it)) }
                val inset = (w * 0.18f).roundToInt()
                d.setBounds(inset, inset, width - inset, height - inset)
                d.draw(canvas)
            }
        }
    }
}

/** The editor's round badges: a white bar ("-") or cross ("+") on a red / green circle. */
private class CircleGlyphDrawable(private val color: Int, private val plus: Boolean) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val r = min(b.width(), b.height()) / 2f
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = Color.WHITE
        val half = r * 0.5f
        val thickness = r * 0.2f
        canvas.drawRoundRect(cx - half, cy - thickness / 2f, cx + half, cy + thickness / 2f, thickness / 2f, thickness / 2f, paint)
        if (plus) {
            canvas.drawRoundRect(cx - thickness / 2f, cy - half, cx + thickness / 2f, cy + half, thickness / 2f, thickness / 2f, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

/** Three short lines: the reorder grip of a row. */
private class GripDrawable(private val color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width() * 0.4f
        val gap = b.height() * 0.13f
        val thickness = max(2f, b.height() * 0.045f)
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        paint.color = color
        for (i in -1..1) {
            val y = cy + i * gap
            canvas.drawRoundRect(cx - w / 2f, y - thickness / 2f, cx + w / 2f, y + thickness / 2f, thickness / 2f, thickness / 2f, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

/** A reference switch: a green (on) / grey (off) capsule with a white knob that slides. */
@SuppressLint("ViewConstructor")
internal class IosToggleView(context: Context, private val palette: SheetPalette) : View(context) {

    var checked = false
        set(value) {
            if (field == value) return
            field = value
            animateTo(if (value) 1f else 0f)
        }

    var onChange: ((Boolean) -> Unit)? = null

    private var progress = 0f
    private var animator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener {
            checked = !checked
            IosHaptics.tick(this)
            onChange?.invoke(checked)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator?.cancel()
        progress = if (checked) 1f else 0f
    }

    private fun animateTo(target: Float) {
        animator?.cancel()
        if (!isAttachedToWindow) {
            progress = target
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = IosMotion.SNAPPY.settleMs
            interpolator = IosMotion.SNAPPY.clampedInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED)
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.Switch::class.java.name
        info.isCheckable = true
        info.isChecked = checked
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        paint.color = blend(palette.toggleOff, palette.green, progress)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        val inset = h * 0.065f
        val knob = h / 2f - inset
        val cx = inset + knob + (w - 2 * (inset + knob)) * progress
        paint.color = 0x33000000
        canvas.drawCircle(cx, h / 2f + inset * 0.4f, knob, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(cx, h / 2f, knob, paint)
    }

    private fun blend(from: Int, to: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        fun channel(shift: Int) = (((from shr shift) and 0xFF) + ((((to shr shift) and 0xFF) - ((from shr shift) and 0xFF)) * f)).roundToInt()
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
