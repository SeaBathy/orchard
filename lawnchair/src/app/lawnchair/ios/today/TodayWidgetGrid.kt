package app.lawnchair.ios.today

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.lawnchair.ios.glass.GlassRenderer
import app.lawnchair.ios.glass.GlassStyle
import app.lawnchair.ios.glass.IosGlass
import app.lawnchair.ios.IosHaptics
import android.widget.ScrollView
import kotlin.math.abs
import com.android.launcher3.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Lays the Today View cells ([TodayCell]) out in order, like the reference design: small widgets two per row,
 * medium, large and banner ones on a row of their own, as wide as the column.
 */
internal class TodayWidgetGrid(context: Context) : ViewGroup(context) {

    private val density = resources.displayMetrics.density
    private val frames = ArrayList<Rect>()

    init {
        // The edit mode "-" badges stick out of the cells' top-left corners.
        clipChildren = false
        clipToPadding = false
    }

    // region Rearranging in edit mode (the reference design: hold a jiggling widget a moment, then drag it)

    /** Edit mode: widgets can be dragged to a new place. */
    var editing = false
        set(value) {
            field = value
            if (!value) endDrag(commit = true)
        }

    /** The cells were dragged into a new order (the entries, first to last). */
    var onReorder: ((List<TodayEntry>) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var pressed: TodayCell? = null
    private var dragging: TodayCell? = null
    private var moved = false
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private val lift = Runnable {
        val cell = pressed ?: return@Runnable
        dragging = cell
        parent?.requestDisallowInterceptTouchEvent(true)
        cell.animate().cancel()
        cell.animate().scaleX(LIFT_SCALE).scaleY(LIFT_SCALE).setDuration(120L).start()
        cell.translationZ = 12f * density
        IosHaptics.tick(this)
    }
    private val edgeScroll = object : Runnable {
        override fun run() {
            val cell = dragging ?: return
            val scroll = scrollParent() ?: return
            val location = IntArray(2)
            scroll.getLocationOnScreen(location)
            val gridLocation = IntArray(2)
            getLocationOnScreen(gridLocation)
            val fingerY = gridLocation[1] + lastY - location[1]
            val zone = EDGE_ZONE_DP * density
            val step = (EDGE_STEP_DP * density).toInt()
            val by = when {
                fingerY < zone -> -step
                fingerY > scroll.height - zone -> step
                else -> 0
            }
            if (by != 0) {
                val before = scroll.scrollY
                scroll.scrollBy(0, by)
                val scrolled = scroll.scrollY - before
                if (scrolled != 0) {
                    // The grid moved under the finger: keep the widget with the finger.
                    cell.translationY += scrolled
                    lastY += scrolled
                    settleOrder(cell)
                }
            }
            postOnAnimation(this)
        }
    }

    private fun scrollParent(): ScrollView? {
        var p = parent
        while (p != null) {
            if (p is ScrollView) return p
            p = p.parent
        }
        return null
    }

    private fun cellAt(x: Float, y: Float): TodayCell? {
        for (i in childCount - 1 downTo 0) {
            val child = getChildAt(i) as? TodayCell ?: continue
            if (x >= child.left && x < child.right && y >= child.top && y < child.bottom) return child
        }
        return null
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!editing) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> beginPress(ev)
            MotionEvent.ACTION_MOVE -> {
                if (dragging != null) return true
                // Moved before the widget lifted: this is a scroll or a swipe, not a drag.
                if (abs(ev.x - downX) > touchSlop || abs(ev.y - downY) > touchSlop) cancelPress()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelPress()
                if (dragging != null) endDrag(commit = true)
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!editing) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                beginPress(ev)
                return pressed != null
            }
            MotionEvent.ACTION_MOVE -> {
                val cell = dragging
                if (cell == null) {
                    if (abs(ev.x - downX) > touchSlop || abs(ev.y - downY) > touchSlop) cancelPress()
                    return true
                }
                moved = true
                cell.translationX += ev.x - lastX
                cell.translationY += ev.y - lastY
                lastX = ev.x
                lastY = ev.y
                settleOrder(cell)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasDragging = dragging != null
                val tapped = pressed != null && !wasDragging
                cancelPress()
                endDrag(commit = true)
                // A plain tap on a jiggling widget counts as a tap on the background ("Done").
                if (tapped && ev.actionMasked == MotionEvent.ACTION_UP) (parent as? View)?.performClick()
            }
        }
        return true
    }

    private fun beginPress(ev: MotionEvent) {
        cancelPress()
        endDrag(commit = true)
        downX = ev.x
        downY = ev.y
        lastX = ev.x
        lastY = ev.y
        moved = false
        pressed = cellAt(ev.x, ev.y)
        if (pressed != null && childCount > 1) postDelayed(lift, LIFT_DELAY_MS)
    }

    private fun cancelPress() {
        removeCallbacks(lift)
        if (dragging == null) pressed = null
    }

    /** Moves [cell] to the slot its centre is over, the other widgets sliding out of the way. */
    private fun settleOrder(cell: TodayCell) {
        removeCallbacks(edgeScroll)
        postOnAnimation(edgeScroll)
        val from = indexOfChild(cell)
        if (from < 0) return
        val cx = cell.left + cell.width / 2f + cell.translationX
        val cy = cell.top + cell.height / 2f + cell.translationY
        var to = -1
        for (i in 0 until childCount) {
            val other = getChildAt(i)
            if (other === cell) continue
            if (cx >= other.left && cx < other.right && cy >= other.top && cy < other.bottom) {
                to = i
                break
            }
        }
        if (to < 0 || to == from) return

        val before = HashMap<View, IntArray>()
        for (i in 0 until childCount) getChildAt(i).let { before[it] = intArrayOf(it.left, it.top) }
        // Same cell, new place in the order; then lay everything out again right away so no
        // frame shows the old places.
        detachViewFromParent(cell)
        attachViewToParent(cell, to, cell.layoutParams)
        computeFrames(max(0, width - paddingLeft - paddingRight))
        for (i in 0 until childCount) {
            val frame = frames[i]
            val child = getChildAt(i)
            child.measure(
                MeasureSpec.makeMeasureSpec(frame.width(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(frame.height(), MeasureSpec.EXACTLY),
            )
            child.layout(paddingLeft + frame.left, paddingTop + frame.top, paddingLeft + frame.right, paddingTop + frame.bottom)
        }
        requestLayout()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val old = before[child] ?: continue
            val dx = (old[0] - child.left).toFloat()
            val dy = (old[1] - child.top).toFloat()
            if (child === cell) {
                // Stays under the finger.
                child.translationX += dx
                child.translationY += dy
            } else if (dx != 0f || dy != 0f) {
                child.animate().cancel()
                child.translationX += dx
                child.translationY += dy
                child.animate().translationX(0f).translationY(0f).setDuration(SLIDE_MS).start()
            }
        }
        IosHaptics.tick(this)
    }

    private fun endDrag(commit: Boolean) {
        removeCallbacks(lift)
        removeCallbacks(edgeScroll)
        val cell = dragging
        dragging = null
        pressed = null
        if (cell == null) return
        parent?.requestDisallowInterceptTouchEvent(false)
        cell.animate().cancel()
        cell.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(SLIDE_MS)
            .withEndAction { cell.translationZ = 0f }
            .start()
        if (commit && moved) {
            val order = (0 until childCount).mapNotNull { (getChildAt(it) as? TodayCell)?.entry }
            onReorder?.invoke(order)
        }
        moved = false
    }

    // endregion

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val contentHeight = computeFrames(max(0, width - paddingLeft - paddingRight))
        for (i in 0 until childCount) {
            val frame = frames[i]
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(frame.width(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(frame.height(), MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(width, contentHeight + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val frame = frames.getOrNull(i) ?: continue
            getChildAt(i).layout(
                paddingLeft + frame.left,
                paddingTop + frame.top,
                paddingLeft + frame.right,
                paddingTop + frame.bottom,
            )
        }
    }

    /** Fills [frames] for a column [width] pixels wide and returns its height. */
    private fun computeFrames(width: Int): Int {
        frames.clear()
        val gap = TodayGeometry.gap(density)
        val small = max(0, (width - gap) / 2)
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var y = 0
        var halfRowOpen = false
        for (i in 0 until childCount) {
            val size = (getChildAt(i) as? TodayCell)?.size ?: TodaySize.SMALL
            if (size == TodaySize.SMALL) {
                val first = !halfRowOpen
                val left = if (first != rtl) 0 else width - small
                frames += Rect(left, y, left + small, y + small)
                if (first) {
                    halfRowOpen = true
                } else {
                    halfRowOpen = false
                    y += small + gap
                }
            } else {
                if (halfRowOpen) {
                    y += small + gap
                    halfRowOpen = false
                }
                val height = TodayGeometry.wideHeight(size, small, gap)
                frames += Rect(0, y, width, y + height)
                y += height + gap
            }
        }
        if (halfRowOpen) y += small + gap
        return max(0, y - gap)
    }

    private companion object {
        const val LIFT_DELAY_MS = 160L
        const val LIFT_SCALE = 1.05f
        const val SLIDE_MS = 180L
        const val EDGE_ZONE_DP = 96f
        const val EDGE_STEP_DP = 7f
    }
}

/**
 * One widget slot: the widget (or a placeholder card) plus, in edit mode, the reference "-" badge on
 * its top-left corner and a gentle jiggle.
 */
@SuppressLint("ViewConstructor")
internal class TodayCell(
    context: Context,
    val entry: TodayEntry,
    val size: TodaySize,
    val content: View,
    onRemove: () -> Unit,
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val badge = TodayRemoveBadge(context)
    private var jiggle: ValueAnimator? = null
    private var editing = false

    init {
        clipChildren = false
        clipToPadding = false
        (content.parent as? ViewGroup)?.removeView(content)
        // Widget views are reused across rebuilds: start interactive, like this cell.
        (content as? TodayWidgetHostView)?.touchesDisabled = false
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val badgeSize = (BADGE_SIZE_DP * density).roundToInt()
        val offset = -(BADGE_OFFSET_DP * density).roundToInt()
        addView(
            badge,
            LayoutParams(badgeSize, badgeSize, Gravity.TOP or Gravity.START).apply {
                marginStart = offset
                topMargin = offset
            },
        )
        badge.visibility = GONE
        badge.contentDescription = context.getString(R.string.ios_today_remove_widget)
        badge.setOnClickListener { onRemove() }
    }

    fun setEditing(editing: Boolean, animate: Boolean) {
        if (this.editing == editing) return
        this.editing = editing
        (content as? TodayWidgetHostView)?.touchesDisabled = editing
        badge.animate().cancel()
        if (editing) {
            badge.visibility = VISIBLE
            if (animate) {
                badge.scaleX = 0f
                badge.scaleY = 0f
                badge.animate().scaleX(1f).scaleY(1f).setDuration(BADGE_ANIM_MS).start()
            } else {
                badge.scaleX = 1f
                badge.scaleY = 1f
            }
            if (isAttachedToWindow) startJiggle()
        } else {
            badge.visibility = GONE
            stopJiggle()
        }
    }

    private fun startJiggle() {
        stopJiggle()
        // Wide widgets rotate less, so their corners move about as much as a small one's.
        val degrees = if (size == TodaySize.SMALL) JIGGLE_DEGREES else JIGGLE_DEGREES / 2f
        jiggle = ValueAnimator.ofFloat(-1f, 1f).apply {
            duration = JIGGLE_HALF_PERIOD_MS
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { this@TodayCell.rotation = (it.animatedValue as Float) * degrees }
            start()
            // Out of phase with the other widgets, like the reference design.
            currentPlayTime = Random.nextLong(JIGGLE_HALF_PERIOD_MS)
        }
    }

    private fun stopJiggle() {
        jiggle?.cancel()
        jiggle = null
        rotation = 0f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (editing && jiggle == null) startJiggle()
    }

    override fun onDetachedFromWindow() {
        stopJiggle()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val BADGE_SIZE_DP = 26f
        const val BADGE_OFFSET_DP = 7f
        const val BADGE_ANIM_MS = 200L
        const val JIGGLE_DEGREES = 1.2f
        const val JIGGLE_HALF_PERIOD_MS = 130L
    }
}

/** The reference edit mode "-" badge: a light gray, slightly frosted circle with a black minus. */
internal class TodayRemoveBadge(context: Context) : View(context) {

    private val density = resources.displayMetrics.density

    /** Liquid Glass rim (same light gray badge, clearer); null with the reference look. */
    private val glass: GlassRenderer? =
        if (IosGlass.isEnabled(context)) GlassRenderer(context).apply { style = GlassStyle.REGULAR } else null
    private val glassRect = RectF()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = FILL_COLOR
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // The hardware renderer only supports shadows on shapes from P onwards.
            setShadowLayer(1.5f * density, 0f, 0.5f * density, SHADOW_COLOR)
        }
    }

    private val minusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.BLACK
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.2f * density
    }

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy) - 1.5f * density
        if (radius <= 0f) return
        if (glass != null) fillPaint.color = GLASS_FILL_COLOR
        canvas.drawCircle(cx, cy, radius, fillPaint)
        if (glass != null) {
            glassRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
            glass.drawHighlights(canvas, glassRect, radius, 1f, 0f, GLASS_EDGE_ALPHA)
        }
        val half = radius * 0.45f
        canvas.drawLine(cx - half, cy, cx + half, cy, minusPaint)
    }

    private companion object {
        val FILL_COLOR = 0xF2E5E5EA.toInt()
        val GLASS_FILL_COLOR = 0xB8E8E8ED.toInt()
        const val GLASS_EDGE_ALPHA = 0.08f
        const val SHADOW_COLOR = 0x40000000
    }
}

/**
 * A widget that still needs the system's permission to be bound: its faded preview, its name
 * and an "Add" button that starts the normal bind flow.
 */
@SuppressLint("ViewConstructor")
internal class TodayPlaceholderCard(
    context: Context,
    info: AppWidgetProviderInfo?,
    label: CharSequence,
    onAdd: () -> Unit,
) : FrameLayout(context) {

    init {
        val density = resources.displayMetrics.density
        fun dp(value: Float) = (value * density).roundToInt()

        background = TodayStyle.cardBackground(context, TodayStyle.CARD_RADIUS_DP * density)
        clipToOutline = true

        val densityDpi = resources.displayMetrics.densityDpi
        val preview = info?.let {
            runCatching { it.loadPreviewImage(context, densityDpi) ?: it.loadIcon(context, densityDpi) }.getOrNull()
        }
        if (preview != null) {
            addView(
                ImageView(context).apply {
                    setImageDrawable(preview)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    alpha = PREVIEW_ALPHA
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
            )
        }

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
        }
        column.addView(
            TextView(context).apply {
                text = label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = TodayStyle.semiBold(context)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setShadowLayer(3f * density, 0f, 1f * density, TodayStyle.TEXT_SHADOW)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        column.addView(
            TextView(context).apply {
                setText(R.string.ios_today_add)
                setTextColor(Color.BLACK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = TodayStyle.semiBold(context)
                gravity = Gravity.CENTER
                includeFontPadding = false
                setPadding(dp(20f), 0, dp(20f), 0)
                background = TodayStyle.ripple(TodayStyle.roundRect(Color.WHITE, dp(15f).toFloat()), TodayStyle.RIPPLE_DARK)
                setOnClickListener { onAdd() }
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30f)).apply { topMargin = dp(10f) },
        )
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        contentDescription = context.getString(R.string.ios_today_add_widget_description, label)
        setOnClickListener { onAdd() }
    }

    private companion object {
        const val PREVIEW_ALPHA = 0.35f
    }
}

/** A card with a short message, for a widget whose app is gone or unavailable. */
@SuppressLint("ViewConstructor")
internal class TodayStatusCard(context: Context, message: CharSequence) : FrameLayout(context) {

    init {
        val density = resources.displayMetrics.density
        background = TodayStyle.cardBackground(context, TodayStyle.CARD_RADIUS_DP * density)
        clipToOutline = true
        val padding = (12 * density).roundToInt()
        addView(
            TextView(context).apply {
                text = message
                setTextColor(TodayStyle.SECONDARY_TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = TodayStyle.regular(context)
                gravity = Gravity.CENTER
                setPadding(padding, padding, padding, padding)
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
    }
}
