package app.lawnchair.ios.today

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import app.lawnchair.ios.IosHaptics
import app.lawnchair.ios.IosSmartStackEditor
import app.lawnchair.ios.wallpaper.WallpaperMaterial
import app.lawnchair.ios.wallpaper.WallpaperMaterialPainter
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Insettable
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.views.BaseDragLayer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The Today View panel: the date and time, a "Search" field, the widgets
 * ([TodayWidgetGrid]) and an "Edit" pill, sliding in from the left over the blurred, dimmed
 * home screen.
 *
 * Driven by [TodayViewController]: while the user swipes on the first home page the workspace
 * owns the gesture and the controller only moves the panel ([setProgress]); once open, the
 * panel takes all touches (it is the top floating view, so the launcher's touch controllers
 * stay away) and a horizontal swipe towards the home screen drags it closed.
 */
@SuppressLint("ViewConstructor")
internal class TodayPanelView(
    private val launcher: Launcher,
    private val controller: TodayViewController,
) : AbstractFloatingView(launcher, null), Insettable {

    private val density = resources.displayMetrics.density

    /** +1 when the panel comes in from the left, -1 from the right (RTL). */
    private val direction = if (Utilities.isRtl(resources)) -1f else 1f
    private val touchSlop = ViewConfiguration.get(launcher).scaledTouchSlop
    private val insets = Rect()

    private val root = FrameLayout(launcher)
    private val backdrop = TodayBackdropView(launcher)
    private val content = FrameLayout(launcher)
    private val scroll = ScrollView(launcher)
    private val column = LinearLayout(launcher)
    private val grid = TodayWidgetGrid(launcher)
    private val editPill: TextView
    private val addPill: TextView
    private val menuLayer = FrameLayout(launcher)
    private val pickerLayer = FrameLayout(launcher)

    /** Open or opening: touches are handled. A closing panel lets them through to the home screen. */
    var acceptsTouches = false

    var isEditing = false
        private set

    private var progress = 0f

    private var menu: View? = null
    private var menuCell: TodayCell? = null
    private var picker: TodayWidgetPicker? = null
    private var pickerScrim: View? = null

    // Swipe towards the home screen to close.
    private var downX = 0f
    private var downY = 0f
    private var dragStartX = 0f
    private var closeDragging = false
    private var velocityTracker: VelocityTracker? = null

    init {
        layoutParams = BaseDragLayer.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { ignoreInsets = true }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            accessibilityPaneTitle = launcher.getString(R.string.ios_today_title)
        }
        addView(root, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(backdrop, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        scroll.isVerticalScrollBarEnabled = false
        scroll.clipToPadding = false
        scroll.isFillViewport = true
        content.addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        column.orientation = LinearLayout.VERTICAL
        column.clipChildren = false
        column.clipToPadding = false
        // Tapping empty space ends edit mode, like the reference design.
        column.isSoundEffectsEnabled = false
        column.setOnClickListener { if (isEditing) setEditing(false) }
        scroll.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        addHeader()
        addSearchField()
        column.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val pillRow = LinearLayout(launcher).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        addPill = pill(R.string.ios_today_add_widget) { showPicker() }
        addPill.visibility = GONE
        editPill = pill(R.string.ios_today_edit) { setEditing(!isEditing) }
        pillRow.addView(addPill, LinearLayout.LayoutParams(WRAP_CONTENT, dp(PILL_HEIGHT_DP)).apply { marginEnd = dp(12f) })
        pillRow.addView(editPill, LinearLayout.LayoutParams(WRAP_CONTENT, dp(PILL_HEIGHT_DP)))
        column.addView(
            pillRow,
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(26f)
            },
        )

        menuLayer.visibility = GONE
        pickerLayer.visibility = GONE
        root.addView(menuLayer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(pickerLayer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    // region Content

    private fun addHeader() {
        val semiBold = TodayStyle.semiBold(launcher)
        // "Sunday, November 22" in the user's locale.
        val datePattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEMMMMd")
        column.addView(
            TextClock(launcher).apply {
                format12Hour = datePattern
                format24Hour = datePattern
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = semiBold
                gravity = Gravity.CENTER_HORIZONTAL
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setShadowLayer(3f * density, 0f, 1f * density, TodayStyle.TEXT_SHADOW)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) },
        )
        if (SHOW_TIME) {
            column.addView(
                TextClock(launcher).apply {
                    format12Hour = "h:mm"
                    format24Hour = "H:mm"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 68f)
                    typeface = semiBold
                    includeFontPadding = false
                    letterSpacing = -0.02f
                    gravity = Gravity.CENTER_HORIZONTAL
                    maxLines = 1
                    setShadowLayer(4f * density, 0f, 1f * density, TodayStyle.TEXT_SHADOW)
                },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(2f) },
            )
        }
    }

    private fun addSearchField() {
        val label = launcher.getString(R.string.ios_today_search)
        val field = LinearLayout(launcher).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(10f), 0, dp(12f), 0)
            background = TodayStyle.ripple(
                TodayStyle.fieldBackground(launcher, dp(SEARCH_HEIGHT_DP / 3.5f).toFloat()),
                TodayStyle.RIPPLE_LIGHT,
            )
            contentDescription = label
            setOnClickListener { controller.openSearch() }
        }
        field.addView(
            ImageView(launcher).apply {
                setImageResource(R.drawable.ios_today_ic_search)
                imageTintList = ColorStateList.valueOf(TodayStyle.SECONDARY_TEXT)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(20f), dp(20f)),
        )
        field.addView(
            TextView(launcher).apply {
                text = label
                setTextColor(TodayStyle.SECONDARY_TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = TodayStyle.regular(launcher)
                maxLines = 1
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6f) },
        )
        column.addView(
            field,
            LinearLayout.LayoutParams(MATCH_PARENT, dp(SEARCH_HEIGHT_DP)).apply {
                topMargin = dp(18f)
                bottomMargin = dp(22f)
            },
        )
    }

    /** A translucent reference pill with a white label ("Edit", "Done", "Add Widget"). */
    private fun pill(textRes: Int, onClick: () -> Unit): TextView = TextView(launcher).apply {
        setText(textRes)
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = TodayStyle.semiBold(launcher)
        gravity = Gravity.CENTER
        includeFontPadding = false
        minWidth = dp(76f)
        setPadding(dp(18f), 0, dp(18f), 0)
        background = TodayStyle.ripple(
            TodayStyle.fieldBackground(launcher, dp(PILL_HEIGHT_DP / 2f).toFloat()),
            TodayStyle.RIPPLE_LIGHT,
        )
        setOnClickListener { onClick() }
    }

    /** Recreates the widget cells from the controller's list. */
    fun rebuild() {
        dismissMenu()
        grid.removeAllViews()
        for (cell in controller.buildCells(this)) {
            grid.addView(cell)
            cell.setEditing(isEditing, animate = false)
        }
    }

    fun setEditing(editing: Boolean, haptic: Boolean = true) {
        if (isEditing == editing) return
        isEditing = editing
        grid.editing = editing
        grid.onReorder = controller::reorder
        editPill.setText(if (editing) R.string.ios_today_done else R.string.ios_today_edit)
        addPill.visibility = if (editing) VISIBLE else GONE
        for (i in 0 until grid.childCount) {
            (grid.getChildAt(i) as? TodayCell)?.setEditing(editing, animate = true)
        }
        if (haptic) IosHaptics.tick(this)
    }

    // endregion

    // region Progress and state

    /** 0 = off screen (home screen visible), 1 = fully open. */
    fun setProgress(value: Float) {
        progress = value
        val width = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        content.translationX = -(1f - value) * width * direction
        backdrop.progress = value
    }

    fun setOpenState(open: Boolean) {
        mIsOpen = open
    }

    fun onClosed() {
        dismissMenu()
        dismissPicker(animate = false)
        setEditing(false, haptic = false)
        closeDragging = false
        recycleVelocityTracker()
        scroll.scrollTo(0, 0)
    }

    fun onDeviceProfileChanged() {
        dismissMenu()
        requestLayout()
    }

    override fun setInsets(insets: Rect) {
        this.insets.set(insets)
        picker?.setBottomInset(insets.bottom)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        applyColumnPadding(MeasureSpec.getSize(widthMeasureSpec))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // The slide distance is the width.
        setProgress(progress)
    }

    /** Centers a phone-sized column between the system bars and the screen edges. */
    private fun applyColumnPadding(width: Int) {
        val available = width - insets.left - insets.right
        val columnWidth = TodayGeometry.contentWidth(density, available)
        val side = max(0, (available - columnWidth) / 2)
        column.setPadding(
            insets.left + side,
            insets.top + dp(8f),
            insets.right + side,
            insets.bottom + dp(28f),
        )
    }

    // endregion

    // region Long-press menu

    /** The reference context menu of a widget: "Edit Widgets" and "Remove Widget". */
    fun showWidgetMenu(cell: TodayCell) {
        if (!acceptsTouches || cell.parent !== grid) return
        dismissMenu()
        menuLayer.visibility = VISIBLE
        menuLayer.addView(
            View(launcher).apply {
                setBackgroundColor(MENU_SCRIM)
                setOnClickListener { dismissMenu() }
            },
            FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT),
        )

        val card = LinearLayout(launcher).apply {
            orientation = LinearLayout.VERTICAL
            background = TodayStyle.menuBackground(launcher, dp(13f).toFloat())
            clipToOutline = true
            elevation = dp(10f).toFloat()
        }
        // A Smart Stack: "Edit Stack" first, like the reference design.
        val stackHost = (cell.content as? TodayWidgetHostView)?.takeIf { it.isSmartStack }
        if (stackHost != null) {
            val appWidgetId = stackHost.appWidgetId
            card.addView(
                menuRow(R.string.ios_menu_edit_stack, R.drawable.ic_ios_menu_edit_stack, Color.WHITE) {
                    dismissMenu()
                    IosSmartStackEditor.show(launcher, appWidgetId)
                },
                LinearLayout.LayoutParams(MATCH_PARENT, dp(MENU_ROW_HEIGHT_DP)),
            )
            card.addView(
                View(launcher).apply { setBackgroundColor(TodayStyle.MENU_SEPARATOR) },
                LinearLayout.LayoutParams(MATCH_PARENT, max(1, (0.5f * density).roundToInt())),
            )
        }
        card.addView(
            menuRow(R.string.ios_today_edit_widgets, R.drawable.ic_ios_menu_edit_home, Color.WHITE) {
                dismissMenu()
                setEditing(true)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(MENU_ROW_HEIGHT_DP)),
        )
        card.addView(
            View(launcher).apply { setBackgroundColor(TodayStyle.MENU_SEPARATOR) },
            LinearLayout.LayoutParams(MATCH_PARENT, max(1, (0.5f * density).roundToInt())),
        )
        card.addView(
            menuRow(R.string.ios_today_remove_widget, R.drawable.ic_ios_menu_remove, TodayStyle.DESTRUCTIVE) {
                dismissMenu()
                controller.remove(cell.entry)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(MENU_ROW_HEIGHT_DP)),
        )

        // Below the widget if it fits, above otherwise, aligned with its leading edge.
        val menuWidth = dp(MENU_WIDTH_DP)
        card.measure(
            MeasureSpec.makeMeasureSpec(menuWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val menuHeight = card.measuredHeight
        val cellPos = IntArray(2).also { cell.getLocationInWindow(it) }
        val layerPos = IntArray(2).also { menuLayer.getLocationInWindow(it) }
        val cellLeft = cellPos[0] - layerPos[0]
        val cellTop = cellPos[1] - layerPos[1]
        val margin = dp(10f)
        val layerWidth = menuLayer.width.takeIf { it > 0 } ?: width
        val layerHeight = menuLayer.height.takeIf { it > 0 } ?: height
        val minTop = insets.top + margin
        val maxTop = max(minTop, layerHeight - insets.bottom - menuHeight - margin)
        var top = cellTop + cell.height + margin
        if (top > maxTop) top = cellTop - menuHeight - margin
        top = top.coerceIn(minTop, maxTop)
        val preferredLeft = if (direction > 0) cellLeft else cellLeft + cell.width - menuWidth
        val left = preferredLeft.coerceIn(margin, max(margin, layerWidth - menuWidth - margin))
        menuLayer.addView(
            card,
            FrameLayout.LayoutParams(menuWidth, WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                leftMargin = left
                topMargin = top
            },
        )

        card.pivotX = if (direction > 0) 0f else menuWidth.toFloat()
        card.pivotY = if (top >= cellTop) 0f else menuHeight.toFloat()
        card.alpha = 0f
        card.scaleX = 0.85f
        card.scaleY = 0.85f
        card.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(MENU_ANIM_MS)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .start()
        // The widget lifts a little, like the reference design.
        cell.animate().scaleX(1.03f).scaleY(1.03f).setDuration(MENU_ANIM_MS).start()
        menu = card
        menuCell = cell
    }

    private fun menuRow(textRes: Int, iconRes: Int, color: Int, onClick: () -> Unit): View {
        val row = LinearLayout(launcher).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(16f), 0, dp(16f), 0)
            background = TodayStyle.boundedRipple(TodayStyle.RIPPLE_LIGHT)
            setOnClickListener { onClick() }
        }
        row.addView(
            TextView(launcher).apply {
                setText(textRes)
                setTextColor(color)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = TodayStyle.regular(launcher)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        row.addView(
            ImageView(launcher).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(color)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(22f), dp(22f)),
        )
        return row
    }

    fun dismissMenu() {
        if (menu == null) return
        menu = null
        menuCell?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(MENU_ANIM_MS)?.start()
        menuCell = null
        menuLayer.removeAllViews()
        menuLayer.visibility = GONE
    }

    // endregion

    // region Widget gallery

    private fun showPicker() {
        if (picker != null || !acceptsTouches) return
        dismissMenu()
        pickerLayer.visibility = VISIBLE
        val scrim = View(launcher).apply {
            setBackgroundColor(PICKER_SCRIM)
            alpha = 0f
            setOnClickListener { dismissPicker() }
        }
        pickerLayer.addView(scrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val sheet = TodayWidgetPicker(
            launcher,
            onPick = { info ->
                dismissPicker()
                controller.addWidget(info)
            },
            onDismiss = { dismissPicker() },
        )
        sheet.setBottomInset(insets.bottom)
        val panelHeight = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val sheetHeight = max(dp(200f), panelHeight - insets.top - dp(PICKER_TOP_GAP_DP))
        pickerLayer.addView(sheet, FrameLayout.LayoutParams(MATCH_PARENT, sheetHeight, Gravity.BOTTOM))
        picker = sheet
        pickerScrim = scrim

        sheet.translationY = sheetHeight.toFloat()
        sheet.animate().translationY(0f)
            .setDuration(PICKER_OPEN_MS)
            .setInterpolator(SHEET_INTERPOLATOR)
            .start()
        scrim.animate().alpha(1f).setDuration(PICKER_OPEN_MS).start()
        controller.loadPickerItems { items -> if (picker === sheet) sheet.setItems(items) }
    }

    fun dismissPicker(animate: Boolean = true) {
        val sheet = picker ?: return
        val scrim = pickerScrim
        picker = null
        pickerScrim = null
        val remove = Runnable {
            pickerLayer.removeView(sheet)
            scrim?.let { pickerLayer.removeView(it) }
            if (picker == null) pickerLayer.visibility = GONE
        }
        if (animate && sheet.height > 0 && isAttachedToWindow) {
            sheet.animate().translationY(sheet.height.toFloat())
                .setDuration(PICKER_CLOSE_MS)
                .setInterpolator(SHEET_INTERPOLATOR)
                .withEndAction(remove)
                .start()
            scrim?.animate()?.alpha(0f)?.setDuration(PICKER_CLOSE_MS)?.start()
        } else {
            sheet.animate().cancel()
            remove.run()
        }
    }

    // endregion

    // region Touch

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!acceptsTouches) return false
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (menu != null || picker != null) return false
        return trackCloseSwipe(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!closeDragging) {
            // Nothing below took the touch: watch for the close swipe here too, and swallow the
            // touch either way so it never reaches the home screen.
            if (menu == null && picker == null) trackCloseSwipe(ev)
            return true
        }
        velocityTracker?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val width = width.takeIf { it > 0 } ?: return true
                controller.onPanelDrag((ev.x - dragStartX) * direction / width)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                var velocity = 0f
                if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    velocityTracker?.let {
                        it.computeCurrentVelocity(1000)
                        velocity = it.xVelocity * direction
                    }
                }
                closeDragging = false
                recycleVelocityTracker()
                controller.onPanelDragEnd(velocity)
            }
        }
        return true
    }

    /**
     * Watches for a horizontal swipe towards the home screen and returns true once it starts
     * (from then on [onTouchEvent] drags the panel).
     */
    private fun trackCloseSwipe(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                closeDragging = false
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                if (!closeDragging) {
                    val dx = (ev.x - downX) * direction
                    val dy = ev.y - downY
                    if (dx < -touchSlop && abs(dx) > abs(dy) * HORIZONTAL_SLOPE) {
                        closeDragging = true
                        dragStartX = ev.x
                        parent?.requestDisallowInterceptTouchEvent(true)
                        controller.onPanelDragStart()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (!closeDragging) recycleVelocityTracker()
        }
        return closeDragging
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onControllerInterceptTouchEvent(ev: MotionEvent?): Boolean = false

    // endregion

    // region AbstractFloatingView

    override fun handleClose(animate: Boolean) {
        controller.hide(animate)
    }

    override fun onBackInvoked() {
        when {
            menu != null -> dismissMenu()
            picker != null -> dismissPicker()
            isEditing -> setEditing(false)
            else -> close(true)
        }
    }

    override fun isOfType(type: Int): Boolean = type and TYPE_COMPOSE_VIEW != 0

    // endregion

    private fun dp(value: Float): Int = (value * density).roundToInt()

    private companion object {
        /** The big time under the date, like the Orchard Lock Screen. */
        const val SHOW_TIME = true

        const val SEARCH_HEIGHT_DP = 38f
        const val PILL_HEIGHT_DP = 34f
        const val MENU_WIDTH_DP = 250f
        const val MENU_ROW_HEIGHT_DP = 44f
        const val MENU_ANIM_MS = 180L
        const val MENU_SCRIM = 0x26000000
        const val PICKER_SCRIM = 0x66000000
        const val PICKER_TOP_GAP_DP = 24f
        const val PICKER_OPEN_MS = 320L
        const val PICKER_CLOSE_MS = 240L

        /** How much more horizontal than vertical a swipe must be to close the panel. */
        const val HORIZONTAL_SLOPE = 1.2f

        val SHEET_INTERPOLATOR = PathInterpolator(0.2f, 0.9f, 0.3f, 1f)
    }
}

/**
 * Behind the panel content: the blurred wallpaper ([WallpaperMaterial], when the wallpaper is
 * one of Orchard's own) fading in, then a ~25% dim. The home screen views underneath are blurred
 * by [TodayViewController] (RenderEffect, Android 12+).
 */
private class TodayBackdropView(context: Context) : View(context), WallpaperMaterial.Listener {

    private val painter = WallpaperMaterialPainter(this)
    private val rect = RectF()
    private val dimPaint = Paint().apply { color = Color.BLACK }

    var progress = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        WallpaperMaterial.addListener(context, this)
    }

    override fun onDetachedFromWindow() {
        WallpaperMaterial.removeListener(this)
        super.onDetachedFromWindow()
    }

    override fun onWallpaperMaterialChanged() {
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val p = progress
        if (p <= 0f) return
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        painter.drawMaterial(canvas, rect, 0f, p)
        dimPaint.alpha = (DIM * p * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawRect(rect, dimPaint)
    }

    private companion object {
        const val DIM = 0.25f
    }
}
