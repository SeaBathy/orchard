package app.lawnchair.ios

import android.content.Context
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.android.launcher3.R
import com.android.launcher3.model.WidgetItem
import com.android.launcher3.widget.WidgetCell
import kotlin.math.max
import kotlin.math.min

/**
 * The featured section at the top of the Orchard widget gallery: big widget previews, two per
 * row, with their names below in small grey text. Lives in the picker's scrolling header
 * (StickyHeaderLayout), so it scrolls away with the list of apps.
 *
 * The section never grows taller than [maxContentHeight]: previews shrink to fit, and rows that
 * would get too small are dropped.
 */
class IosWidgetGalleryFeaturedView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {

    /** Tap on a featured widget (the view is the [WidgetCell]). */
    var cellClickListener: OnClickListener? = null
        set(value) {
            field = value
            cells.forEach { it.setOnClickListener(value) }
        }

    /** Long press on a featured widget: starts dragging it to the home screen. */
    var cellLongClickListener: OnLongClickListener? = null
        set(value) {
            field = value
            cells.forEach { it.setOnLongClickListener(value) }
        }

    /** Upper bound of this view's height, padding included. 0 hides the section. */
    var maxContentHeight: Int = Int.MAX_VALUE
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    private val items = ArrayList<WidgetItem>()
    private val cells = ArrayList<WidgetCell>()
    private val columnGap = IosWidgetGallery.dp(context, 16f)
    private val rowGap = IosWidgetGallery.dp(context, 16f)
    private val minBox = IosWidgetGallery.dp(context, 84f)

    private var columnWidth = 0
    private var visibleRows = 0

    /** Number of widgets shown. */
    val itemCount: Int get() = items.size

    /**
     * Shows [newItems]. Returns false (and keeps the current previews) when they're the same
     * widgets as now, unless [force] (e.g. after a device profile change, as the preview sizes
     * depend on the grid).
     */
    fun setItems(newItems: List<WidgetItem>, force: Boolean): Boolean {
        if (!force && newItems == items) return false
        cells.forEach { it.clear() }
        removeAllViews()
        cells.clear()
        items.clear()
        items.addAll(newItems)

        val inflater = LayoutInflater.from(context)
        for (item in newItems) {
            val cell = inflater.inflate(R.layout.ios_widget_gallery_cell, this, false) as WidgetCell
            cell.applyFromCellItem(item)
            cell.showDimensions(false)
            cell.showDescription(false)
            cell.findViewById<TextView>(R.id.widget_name)?.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(IosWidgetGallery.secondaryLabelColor(context))
                ellipsize = TextUtils.TruncateAt.END
            }
            cell.setOnClickListener(cellClickListener)
            cell.setOnLongClickListener(cellLongClickListener)
            addView(cell)
            cells += cell
        }
        requestLayout()
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val contentWidth = width - paddingLeft - paddingRight
        var maxHeight = maxContentHeight
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            maxHeight = min(maxHeight, MeasureSpec.getSize(heightMeasureSpec))
        }
        val available = maxHeight - paddingTop - paddingBottom
        val rows = (cells.size + 1) / 2
        if (rows == 0 || contentWidth <= 0 || available < minBox) {
            visibleRows = 0
            setMeasuredDimension(width, 0)
            return
        }
        columnWidth = (contentWidth - columnGap) / 2

        // First pass: square preview boxes as wide as a column.
        var box = columnWidth
        measureCells(rows, box)
        var labels = rowLabelHeights(rows, box)

        var shown = rows
        if (totalHeight(shown, box, labels) > available) {
            // Shrink the previews to fit, dropping rows that would get too small.
            while (shown > 0) {
                val fitting = (available - labels.take(shown).sum() - rowGap * (shown - 1)) / shown
                if (fitting >= minBox) {
                    box = min(box, fitting)
                    break
                }
                shown--
            }
            if (shown == 0) {
                visibleRows = 0
                setMeasuredDimension(width, 0)
                return
            }
            measureCells(shown, box)
            labels = rowLabelHeights(shown, box)
        }
        visibleRows = shown
        setMeasuredDimension(width, paddingTop + paddingBottom + totalHeight(shown, box, labels))
    }

    private fun measureCells(rows: Int, box: Int) {
        val widthSpec = MeasureSpec.makeMeasureSpec(columnWidth, MeasureSpec.EXACTLY)
        val heightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until min(cells.size, rows * 2)) {
            val cell = cells[i]
            cell.setPreviewBox(columnWidth, box)
            cell.measure(widthSpec, heightSpec)
        }
    }

    /** Height of each row beyond the preview box (margins and the name). */
    private fun rowLabelHeights(rows: Int, box: Int): List<Int> = (0 until rows).map { row ->
        val left = cells.getOrNull(row * 2)?.measuredHeight ?: 0
        val right = cells.getOrNull(row * 2 + 1)?.measuredHeight ?: 0
        max(0, max(left, right) - box)
    }

    private fun totalHeight(rows: Int, box: Int, labels: List<Int>): Int =
        (0 until rows).sumOf { box + labels[it] } + rowGap * max(0, rows - 1)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var top = paddingTop
        for (row in 0 until (cells.size + 1) / 2) {
            val left = cells.getOrNull(row * 2)
            val right = cells.getOrNull(row * 2 + 1)
            if (row >= visibleRows) {
                // Rows that don't fit aren't shown (an empty frame isn't drawn nor touchable).
                left?.layout(0, 0, 0, 0)
                right?.layout(0, 0, 0, 0)
                continue
            }
            var rowHeight = 0
            for ((column, cell) in listOf(left, right).withIndex()) {
                if (cell == null) continue
                val visualColumn = if (rtl) 1 - column else column
                val x = paddingLeft + visualColumn * (columnWidth + columnGap) +
                    (columnWidth - cell.measuredWidth) / 2
                cell.layout(x, top, x + cell.measuredWidth, top + cell.measuredHeight)
                rowHeight = max(rowHeight, cell.measuredHeight)
            }
            top += rowHeight + rowGap
        }
    }

    override fun shouldDelayChildPressedState(): Boolean = false
}
