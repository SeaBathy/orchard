package app.lawnchair.ios

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.android.launcher3.R
import com.android.launcher3.model.WidgetItem
import com.android.launcher3.util.PackageUserKey
import com.android.launcher3.widget.WidgetCell
import kotlin.math.max
import kotlin.math.min

/**
 * The page of one app in the Orchard widget gallery, pushed over the list of apps inside the
 * widget sheet: a back chevron and the app name on top, a carousel of the app's widgets (one per
 * page, with page dots), the selected widget's name and description, and the blue
 * "+ Add Widget" capsule.
 *
 * The previews are regular [WidgetCell]s, so long pressing one still drags it to the home
 * screen ([cellLongClickListener]); adding is delegated to [callbacks].
 */
class IosWidgetGalleryAppPage @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    interface Callbacks {
        /** "Add Widget" was tapped for [item]; [cell] is its preview when it's laid out. */
        fun onAddWidget(cell: WidgetCell?, item: WidgetItem)

        /** The back chevron was tapped. */
        fun onBack()
    }

    var callbacks: Callbacks? = null

    /** Long press on a preview: starts dragging the widget to the home screen. */
    var cellLongClickListener: OnLongClickListener? = null

    private val titleView = TextView(context)
    private val backButton = ImageView(context)
    private val pager = RecyclerView(context)
    private val layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
    private val snapHelper = PagerSnapHelper()
    private val dots = PageDots(context)
    private val nameView = TextView(context)
    private val descriptionView = TextView(context)
    private val addButton = LinearLayout(context)
    private val addLabel = TextView(context)
    private val adapter = PageAdapter()

    private var widgets: List<WidgetItem> = emptyList()
    private var showing = false

    /** The app shown, while showing. */
    var packageUserKey: PackageUserKey? = null
        private set

    /** Index of the widget currently in the carousel. */
    var selectedIndex: Int = 0
        private set

    /** Whether the page is shown (or being shown). */
    val isShowing: Boolean get() = showing

    init {
        orientation = VERTICAL
        setBackgroundColor(IosWidgetGallery.sheetColor(context))
        // Swallow touches so they don't reach the list below.
        isClickable = true
        // Drawn (and touched) above the list, its sticky header and fast scroller, without a
        // shadow.
        elevation = dp(4f).toFloat()
        outlineProvider = null
        visibility = GONE

        // Top bar: back chevron + app name.
        val bar = FrameLayout(context)
        backButton.setImageResource(R.drawable.ios_widget_gallery_back)
        backButton.imageTintList = ColorStateList.valueOf(IosWidgetGallery.secondaryLabelColor(context))
        backButton.scaleType = ImageView.ScaleType.CENTER
        backButton.background = IosWidgetGallery.circleButtonBackground(context)
        backButton.contentDescription = context.getString(R.string.ios_widget_gallery_back)
        backButton.setOnClickListener { callbacks?.onBack() }
        bar.addView(
            backButton,
            FrameLayout.LayoutParams(dp(32f), dp(32f), Gravity.START or Gravity.CENTER_VERTICAL)
                .apply { marginStart = dp(16f) },
        )
        titleView.apply {
            setTextColor(IosWidgetGallery.labelColor(context))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = IosWidgetGallery.semiBold(context)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        bar.addView(
            titleView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ).apply {
                marginStart = dp(60f)
                marginEnd = dp(60f)
            },
        )
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, dp(52f)))

        // Carousel.
        pager.layoutManager = layoutManager
        pager.setHasFixedSize(true)
        pager.itemAnimator = null
        pager.isHorizontalScrollBarEnabled = false
        snapHelper.attachToRecyclerView(pager)
        pager.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                updateSelectionFromScroll()
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) updateSelectionFromScroll()
            }
        })
        addView(pager, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        dots.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(dots, LayoutParams(LayoutParams.MATCH_PARENT, dp(26f)))

        nameView.apply {
            setTextColor(IosWidgetGallery.labelColor(context))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = IosWidgetGallery.bold(context)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(dp(32f), 0, dp(32f), 0)
        }
        addView(nameView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        descriptionView.apply {
            setTextColor(IosWidgetGallery.secondaryLabelColor(context))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = IosWidgetGallery.regular(context)
            gravity = Gravity.CENTER_HORIZONTAL
            // Two lines reserved so the carousel doesn't jump between pages.
            minLines = 2
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(32f), 0, dp(32f), 0)
        }
        addView(
            descriptionView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) },
        )

        // "+ Add Widget" capsule.
        addButton.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            background = IosWidgetGallery.addButtonBackground(context)
            isClickable = true
            isFocusable = true
            setOnClickListener { onAddClicked() }
        }
        val plus = ImageView(context).apply {
            setImageResource(R.drawable.ios_widget_gallery_plus)
            imageTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            isDuplicateParentStateEnabled = true
        }
        addButton.addView(plus, LayoutParams(dp(14f), dp(14f)))
        addLabel.apply {
            setText(R.string.ios_widget_gallery_add_widget)
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = IosWidgetGallery.semiBold(context)
            maxLines = 1
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            isDuplicateParentStateEnabled = true
        }
        addButton.addView(
            addLabel,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(7f) },
        )
        addView(
            addButton,
            LayoutParams(dp(300f), resources.getDimensionPixelSize(R.dimen.ios_widget_gallery_add_button_height))
                .apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(20f)
                },
        )
        setBottomInset(0)
    }

    /** Keeps the add button above the navigation bar. */
    fun setBottomInset(bottom: Int) {
        setPadding(0, 0, 0, max(0, bottom) + dp(20f))
    }

    /**
     * Shows [items] of the app [key] (titled [title]), starting at [index]; slides in from the
     * end edge when [animate].
     */
    fun show(title: CharSequence?, key: PackageUserKey, items: List<WidgetItem>, index: Int, animate: Boolean) {
        animate().cancel()
        widgets = ArrayList(items)
        packageUserKey = key
        titleView.text = title
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            accessibilityPaneTitle = title
        }
        selectedIndex = index.coerceIn(0, max(0, widgets.size - 1))
        if (pager.adapter == null) {
            pager.adapter = adapter
        } else {
            adapter.notifyDataSetChanged()
        }
        layoutManager.scrollToPositionWithOffset(selectedIndex, 0)
        dots.count = widgets.size
        dots.selected = selectedIndex
        dots.visibility = if (widgets.size > 1) VISIBLE else INVISIBLE
        addButton.isEnabled = widgets.isNotEmpty()
        updateLabels()

        showing = true
        visibility = VISIBLE
        if (animate && pageWidth() > 0) {
            translationX = offscreenTranslation()
            animate().translationX(0f)
                .setDuration(SHOW_DURATION_MS)
                .setInterpolator(DecelerateInterpolator(2.2f))
                .start()
        } else {
            translationX = 0f
        }
    }

    /** Hides the page (slides out to the end edge when [animate]) and releases the previews. */
    fun hide(animate: Boolean) {
        if (!showing && visibility != VISIBLE) return
        showing = false
        animate().cancel()
        if (animate && width > 0 && visibility == VISIBLE) {
            animate().translationX(offscreenTranslation())
                .setDuration(HIDE_DURATION_MS)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .withEndAction { finishHide() }
                .start()
        } else {
            finishHide()
        }
    }

    private fun finishHide() {
        if (showing) return
        visibility = GONE
        translationX = 0f
        widgets = emptyList()
        packageUserKey = null
        // Recycles the pages right away (clearing the cells cancels preview loads and drops the
        // preview host views).
        pager.adapter = null
    }

    /** Re-lays the previews out for a new grid (rotation, display size change). */
    fun onDeviceProfileChanged() {
        if (!showing) return
        post {
            if (!showing) return@post
            adapter.notifyDataSetChanged()
            layoutManager.scrollToPositionWithOffset(selectedIndex, 0)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw != 0 && (w != oldw || h != oldh)) {
            // Pages are as wide as the carousel: keep the selected one in place.
            onDeviceProfileChanged()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Wide capsule, but phone sized in landscape / on large screens.
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val buttonLp = addButton.layoutParams
        buttonLp.width = max(dp(160f), min(width - 2 * dp(32f), dp(360f)))
        // Short sheets (landscape phones): leave the room to the carousel.
        val compact = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            MeasureSpec.getSize(heightMeasureSpec) < dp(COMPACT_HEIGHT_DP)
        val minLines = if (compact) 0 else 2
        val maxLines = if (compact) 2 else 3
        if (descriptionView.minLines != minLines) descriptionView.minLines = minLines
        if (descriptionView.maxLines != maxLines) descriptionView.maxLines = maxLines
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Own width, or the sheet's before the first layout (the page starts out GONE). */
    private fun pageWidth(): Int = if (width > 0) width else (parent as? View)?.width ?: 0

    private fun offscreenTranslation(): Float =
        (if (layoutDirection == LAYOUT_DIRECTION_RTL) -pageWidth() else pageWidth()).toFloat()

    private fun updateSelectionFromScroll() {
        if (widgets.isEmpty()) return
        val snap = snapHelper.findSnapView(layoutManager) ?: return
        val position = layoutManager.getPosition(snap)
        if (position == RecyclerView.NO_POSITION || position !in widgets.indices) return
        if (position != selectedIndex) {
            selectedIndex = position
            dots.selected = position
            updateLabels()
        }
    }

    private fun updateLabels() {
        val item = widgets.getOrNull(selectedIndex)
        nameView.text = item?.label
        descriptionView.text = item?.let { IosWidgetGallery.describe(context, it) }
        addButton.contentDescription = item?.let {
            context.getString(R.string.ios_widget_gallery_add_widget_description, it.label)
        }
        pager.contentDescription = if (widgets.size > 1) {
            context.getString(R.string.ios_widget_gallery_page_position, selectedIndex + 1, widgets.size)
        } else {
            null
        }
    }

    private fun onAddClicked() {
        val item = widgets.getOrNull(selectedIndex) ?: return
        val holder = pager.findViewHolderForAdapterPosition(selectedIndex) as? PageHolder
        val cell = holder?.takeIf { it.bound === item }?.cell
        // Ignore double taps while the sheet closes; re-enabled if it doesn't.
        addButton.isEnabled = false
        postDelayed({ if (showing) addButton.isEnabled = widgets.isNotEmpty() }, REENABLE_DELAY_MS)
        callbacks?.onAddWidget(cell, item)
    }

    private fun dp(value: Float): Int = IosWidgetGallery.dp(context, value)

    private inner class PageAdapter : RecyclerView.Adapter<PageHolder>() {

        override fun getItemCount(): Int = widgets.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val frame = PageFrame(parent.context)
            frame.layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.MATCH_PARENT,
            )
            val cell = LayoutInflater.from(parent.context)
                .inflate(R.layout.ios_widget_gallery_cell, frame, false) as WidgetCell
            frame.addView(
                cell,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER,
                ),
            )
            frame.cell = cell
            return PageHolder(frame, cell)
        }

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            widgets.getOrNull(position)?.let { holder.bind(it) }
        }

        override fun onViewRecycled(holder: PageHolder) {
            holder.unbind()
        }

        override fun onFailedToRecycleView(holder: PageHolder): Boolean {
            // Animating previews may refuse recycling; they're cleared in unbind anyway.
            holder.unbind()
            return true
        }
    }

    private inner class PageHolder(frame: PageFrame, val cell: WidgetCell) : RecyclerView.ViewHolder(frame) {
        var bound: WidgetItem? = null
            private set

        fun bind(item: WidgetItem) {
            if (bound != null) cell.clear()
            bound = item
            cell.applyFromCellItem(item)
            cell.setLabelsHidden(true)
            cell.setOnLongClickListener(cellLongClickListener)
        }

        fun unbind() {
            if (bound != null) {
                cell.clear()
                bound = null
            }
        }
    }

    /** A carousel page: centers its preview, sized to fit the page (at most at home screen size). */
    private inner class PageFrame(context: Context) : FrameLayout(context) {
        var cell: WidgetCell? = null

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val height = MeasureSpec.getSize(heightMeasureSpec)
            // The cell adds 16dp of vertical margins around its preview.
            cell?.setPreviewBox(
                max(1, width - 2 * dp(28f)),
                max(1, height - dp(32f)),
                /* fillBox= */ false,
            )
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /** reference page control: one dot per widget, the selected one darker. */
    private class PageDots(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val activeColor = IosWidgetGallery.labelColor(context)
        private val inactiveColor = IosWidgetGallery.tertiaryLabelColor(context)
        private val dotSize = IosWidgetGallery.dp(context, 7f).toFloat()
        private val dotStep = IosWidgetGallery.dp(context, 16f).toFloat()

        var count = 0
            set(value) {
                field = value
                invalidate()
            }

        var selected = 0
            set(value) {
                field = value
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (count <= 1) return
            val available = (width - paddingLeft - paddingRight).toFloat()
            val step = min(dotStep, available / count)
            val radius = min(dotSize, step * 0.7f) / 2f
            val start = paddingLeft + (available - step * (count - 1)) / 2f
            val cy = height / 2f
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            for (i in 0 until count) {
                val slot = if (rtl) count - 1 - i else i
                paint.color = if (i == selected) activeColor else inactiveColor
                canvas.drawCircle(start + slot * step, cy, radius, paint)
            }
        }
    }

    private companion object {
        const val SHOW_DURATION_MS = 380L
        const val HIDE_DURATION_MS = 280L
        const val REENABLE_DELAY_MS = 800L
        const val COMPACT_HEIGHT_DP = 480f
    }
}
