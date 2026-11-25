package app.lawnchair.ios

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import app.lawnchair.font.FontManager
import com.android.launcher3.BubbleTextView
import com.android.launcher3.DeviceProfile
import com.android.launcher3.R
import com.android.launcher3.allapps.ActivityAllAppsContainerView
import com.android.launcher3.model.data.AppInfo
import java.util.function.Consumer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

private fun View.px(dp: Float) = IosAppLibrary.dp(context, dp)

private fun View.findParentRecyclerView(): RecyclerView? {
    var current = parent
    while (current != null) {
        if (current is RecyclerView) return current
        current = current.parent
    }
    return null
}

/**
 * Bold white title of an expanded category, with a back arrow that returns to the tiles. The
 * text is lined up with the icons of the first column.
 */
@SuppressLint("ViewConstructor")
class AppLibrarySectionHeaderView(
    context: Context,
    private val deviceProfile: DeviceProfile,
) : AppCompatTextView(context) {

    private var onBack: (() -> Unit)? = null
    private val backArrow: Drawable? =
        ContextCompat.getDrawable(context, R.drawable.ic_back)?.mutate()?.apply {
            setTint(Color.WHITE)
            val size = IosAppLibrary.dp(context, 22f)
            setBounds(0, 0, size, size)
        }

    init {
        layoutParams = RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        val vertical = IosAppLibrary.dp(context, 12f)
        setPadding(0, vertical, 0, vertical)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        compoundDrawablePadding = IosAppLibrary.dp(context, 8f)
        val density = resources.displayMetrics.density
        setShadowLayer(2f * density, 0f, 0.5f * density, IosAppLibrary.LABEL_SHADOW_COLOR)
        ViewCompat.setAccessibilityHeading(this, true)
        setOnClickListener {
            val back = onBack ?: return@setOnClickListener
            val list = findParentRecyclerView()
            back()
            list?.scrollToPosition(0)
        }
        isClickable = false
    }

    fun bind(item: AppLibrarySectionItem?) {
        text = item?.title ?: ""
        onBack = item?.onBack
        val hasBack = onBack != null
        setCompoundDrawablesRelative(if (hasBack) backArrow else null, null, null, null)
        isClickable = hasBack
        isFocusable = hasBack
        contentDescription = if (hasBack) {
            context.getString(R.string.ios_app_library_back, item?.title ?: "")
        } else {
            null
        }
    }

    override fun onDraw(canvas: Canvas) {
        // Line the title up with the icons of the first column (icons are centered in cells).
        // Translating instead of padding avoids relayouts once the width is known.
        val columns = max(1, deviceProfile.numShownAllAppsColumns)
        val inset = max(0, (width / columns - deviceProfile.allAppsIconSizePx) / 2).toFloat()
        val saveCount = canvas.save()
        canvas.translate(if (layoutDirection == View.LAYOUT_DIRECTION_RTL) -inset else inset, 0f)
        super.onDraw(canvas)
        canvas.restoreToCount(saveCount)
    }
}

/**
 * Empty first item of the App Library list: its height puts the first tile at its reference position
 * below the search field, whatever the paddings of the list are.
 */
@SuppressLint("ViewConstructor")
class AppLibrarySpacerView(
    context: Context,
    private val deviceProfile: DeviceProfile,
) : View(context),
    ViewTreeObserver.OnGlobalLayoutListener {

    init {
        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), desiredHeight())
    }

    private fun desiredHeight(): Int {
        val list = parent as? ViewGroup ?: return 0
        val listTop = topOnScreen(list) ?: return 0
        val firstTileTop = IosAppLibrary.firstTileTop(context, deviceProfile.insets.top)
        return max(0, firstTileTop - listTop - list.paddingTop)
    }

    /** Layout position (ignoring transition translations) of [view] from the top of the screen. */
    private fun topOnScreen(view: View): Int? {
        var top = 0
        var current: View = view
        while (current !is ActivityAllAppsContainerView<*>) {
            top += current.top
            val parent = current.parent as? View ?: return null
            top -= parent.scrollY
            current = parent
        }
        // The all apps container fills the drag layer, which starts at the top of the screen.
        return top + current.top
    }

    override fun onGlobalLayout() {
        // The list can be laid out before the views it depends on: re-check after each pass.
        if (isAttachedToWindow && abs(desiredHeight() - measuredHeight) > 1) requestLayout()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalLayoutListener(this)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalLayoutListener(this)
        super.onDetachedFromWindow()
    }
}

/**
 * A row of (up to) two App Library tiles. The row spans the full width of the list (its side
 * paddings are cancelled with negative margins) and lays the tiles out with the reference screen
 * margins; on screens that are not 427dp wide the tiles are scaled as a whole.
 */
@SuppressLint("ViewConstructor")
class AppLibraryTileRowView(
    context: Context,
    iconClickListener: OnClickListener?,
    iconLongClickListener: OnLongClickListener?,
) : ViewGroup(context) {

    private val tiles = List(2) { AppLibraryTileView(context, iconClickListener, iconLongClickListener) }
    private var scale = 1f

    /** The two tiles of this row (the second one is invisible in a last, odd row). */
    val tileViews: List<AppLibraryTileView> get() = tiles

    /** Jiggle, and the dragged app's own icon hidden, while an app is dragged in the Library. */
    fun syncDragState() {
        tiles.forEach { it.syncDragState() }
    }

    init {
        layoutParams = RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        tiles.forEach { addView(it) }
    }

    /** Cancels the side paddings of [list] so that the row spans the whole list width. */
    fun matchParentPadding(list: View) {
        val lp = layoutParams as? MarginLayoutParams ?: return
        if (lp.leftMargin == -list.paddingLeft && lp.rightMargin == -list.paddingRight) return
        lp.leftMargin = -list.paddingLeft
        lp.rightMargin = -list.paddingRight
        layoutParams = lp
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // The list paddings can change after this view was created (insets).
        (parent as? View)?.let(::matchParentPadding)
        syncDragState()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        tiles.forEach { it.stopJiggle() }
    }

    fun bind(item: AppLibraryTileRowItem?) {
        tiles.forEachIndexed { index, tile ->
            val data = item?.tiles?.getOrNull(index)
            tile.visibility = if (data == null) INVISIBLE else VISIBLE
            tile.bind(data)
        }
        syncDragState()
    }

    /** The app icons of this row, for live notification dot and download progress updates. */
    fun forEachIcon(action: Consumer<BubbleTextView>) {
        tiles.forEach { it.forEachIcon(action) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        scale = IosAppLibrary.layoutScale(context, width)
        val tileWidth = px(IosAppLibrary.TILE_DP)
        val tileHeight = px(IosAppLibrary.ROW_PITCH_DP)
        tiles.forEach { it.measure(exactly(tileWidth), exactly(tileHeight)) }
        setMeasuredDimension(width, (tileHeight * scale).roundToInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val density = resources.displayMetrics.density
        val visualTileWidth = (IosAppLibrary.TILE_DP * density * scale).roundToInt()
        tiles.forEachIndexed { index, tile ->
            val designLeft = IosAppLibrary.SIDE_MARGIN_DP +
                index * (IosAppLibrary.TILE_DP + IosAppLibrary.COLUMN_GAP_DP)
            var left = (designLeft * density * scale).roundToInt()
            if (rtl) left = width - left - visualTileWidth
            tile.layout(left, 0, left + tile.measuredWidth, tile.measuredHeight)
            tile.pivotX = 0f
            tile.pivotY = 0f
            tile.scaleX = scale
            tile.scaleY = scale
        }
    }
}

/**
 * A square frosted tile with up to four large, label-less app icons (regular all apps icons:
 * tap to launch, long press for the popup and drag) and the category name below it. With more
 * than four apps, the fourth slot shows a cluster of small icons that expands the category.
 */
@SuppressLint("ViewConstructor")
class AppLibraryTileView(
    context: Context,
    iconClickListener: OnClickListener?,
    iconLongClickListener: OnLongClickListener?,
) : ViewGroup(context) {

    private val tileBackground: Drawable = IosAppLibrary.createTileGlass(context) ?: GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = IosAppLibrary.dp(context, IosAppLibrary.TILE_RADIUS_DP).toFloat()
        setColor(IosAppLibrary.TILE_FILL)
    }

    private val icons: List<BubbleTextView> = List(4) {
        val icon = LayoutInflater.from(context)
            .inflate(R.layout.ios_app_library_tile_icon, this, false) as BubbleTextView
        icon.apply {
            hideLabel()
            setPadding(0, 0, 0, 0)
            setLongPressTimeoutFactor(1f)
            setOnClickListener(iconClickListener)
            setOnLongClickListener(iconLongClickListener)
            visibility = GONE
        }
    }

    private val cluster = AppLibraryClusterView(context)

    private val label = AppCompatTextView(context).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, IosAppLibrary.LABEL_TEXT_SP)
        gravity = Gravity.CENTER_HORIZONTAL
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        val density = resources.displayMetrics.density
        setShadowLayer(2f * density, 0f, 0.5f * density, IosAppLibrary.LABEL_SHADOW_COLOR)
        FontManager.INSTANCE.get(context).setCustomFont(this, R.id.font_base_icon)
    }

    private var tile: AppLibraryTile? = null

    // ---- Dragging an app around the Library (IosAppLibraryDrag) ----

    private var dropHighlighted = false
    private var jiggle: android.animation.ValueAnimator? = null
    private val highlightPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, 255, 255, 255)
    }
    private val highlightStroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 255, 255)
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
    }

    /** The category this tile stands for, or null for "Suggestions" and "Recently Added". */
    fun category(): AppLibraryCategory? {
        val key = tile?.key ?: return null
        return AppLibraryCategory.entries.firstOrNull { it.name == key }
    }

    /** The frosted square of this tile, in window coordinates. */
    fun squareInWindow(out: android.graphics.Rect) {
        val location = IntArray(2)
        getLocationInWindow(location)
        val size = (px(IosAppLibrary.TILE_DP) * scaleX).roundToInt()
        out.set(location[0], location[1], location[0] + size, location[1] + size)
    }

    /** Lit up while a dragged app hovers over this tile ("let go to move it here"). */
    fun setDropHighlighted(highlighted: Boolean) {
        if (dropHighlighted == highlighted) return
        dropHighlighted = highlighted
        invalidate()
    }

    fun syncDragState() {
        val dragging = IosAppLibraryDrag.active
        if (!dragging) {
            setDropHighlighted(false)
            stopJiggle()
        } else if (jiggle == null && isAttachedToWindow) {
            startJiggle()
        }
        icons.forEach { icon ->
            val info = icon.tag as? com.android.launcher3.model.data.ItemInfo
            if (info != null) {
                icon.alpha = if (dragging && IosAppLibraryDrag.isDragged(info)) 0f else 1f
            }
        }
    }

    private fun startJiggle() {
        // The "jiggle": each icon rocks a degree and a half either way, out of step.
        val animator = android.animation.ValueAnimator.ofFloat(0f, (2 * Math.PI).toFloat())
        animator.duration = 260
        animator.repeatCount = android.animation.ValueAnimator.INFINITE
        animator.interpolator = android.view.animation.LinearInterpolator()
        animator.addUpdateListener {
            val phase = it.animatedValue as Float
            icons.forEachIndexed { index, icon ->
                if (icon.visibility == VISIBLE) {
                    icon.rotation = 1.6f * kotlin.math.sin(phase + index * 1.7f)
                }
            }
            cluster.rotation = 1.6f * kotlin.math.sin(phase + 5.1f)
        }
        animator.start()
        jiggle = animator
    }

    fun stopJiggle() {
        jiggle?.cancel()
        jiggle = null
        icons.forEach { it.rotation = 0f }
        cluster.rotation = 0f
    }

    init {
        setWillNotDraw(false)
        icons.forEach { addView(it) }
        addView(cluster)
        addView(label)
        cluster.visibility = GONE
        cluster.setOnClickListener {
            val data = tile ?: return@setOnClickListener
            val list = findParentRecyclerView()
            data.onExpand()
            list?.scrollToPosition(0)
        }
    }

    private fun BubbleTextView.hideLabel() {
        // Text size 0 is how Lawnchair hides drawer labels; it also keeps the icon at the top.
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 0f)
        compoundDrawablePadding = 0
    }

    fun bind(data: AppLibraryTile?) {
        tile = data
        label.text = data?.title ?: ""
        val apps = data?.apps ?: emptyList()
        val useCluster = apps.size > 4
        icons.forEachIndexed { index, icon ->
            val app = if (index == 3 && useCluster) null else apps.getOrNull(index)
            if (app == null) {
                icon.visibility = GONE
                icon.tag = null
            } else {
                icon.visibility = VISIBLE
                icon.reset()
                icon.applyFromApplicationInfo(app)
                icon.hideLabel()
            }
        }
        cluster.visibility = if (useCluster) VISIBLE else GONE
        cluster.bind(if (useCluster) apps.subList(3, min(apps.size, 7)) else emptyList())
        cluster.contentDescription = data?.let {
            context.getString(R.string.ios_app_library_show_all, it.title)
        }
    }

    fun forEachIcon(action: Consumer<BubbleTextView>) {
        icons.forEach { if (it.visibility == VISIBLE && it.tag != null) action.accept(it) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val tileSize = px(IosAppLibrary.TILE_DP)
        val iconSpec = exactly(px(IosAppLibrary.TILE_ICON_DP))
        icons.forEach { it.measure(iconSpec, iconSpec) }
        cluster.measure(iconSpec, iconSpec)
        label.measure(exactly(tileSize), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(
            resolveSize(tileSize, widthMeasureSpec),
            resolveSize(px(IosAppLibrary.ROW_PITCH_DP), heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val tileSize = px(IosAppLibrary.TILE_DP)
        val iconSize = px(IosAppLibrary.TILE_ICON_DP)
        val gap = px(IosAppLibrary.TILE_ICON_GAP_DP)
        val start = (tileSize - 2 * iconSize - gap) / 2
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        for (slot in 0 until 4) {
            var x = start + (slot % 2) * (iconSize + gap)
            if (rtl) x = tileSize - x - iconSize
            val y = start + (slot / 2) * (iconSize + gap)
            icons[slot].layout(x, y, x + iconSize, y + iconSize)
            if (slot == 3) cluster.layout(x, y, x + iconSize, y + iconSize)
        }
        val labelTop = tileSize + px(IosAppLibrary.LABEL_TOP_GAP_DP)
        label.layout(0, labelTop, tileSize, labelTop + label.measuredHeight)
    }

    override fun onDraw(canvas: Canvas) {
        val tileSize = px(IosAppLibrary.TILE_DP)
        tileBackground.setBounds(0, 0, tileSize, tileSize)
        tileBackground.draw(canvas)
        if (dropHighlighted) {
            val radius = px(IosAppLibrary.TILE_RADIUS_DP).toFloat()
            val inset = highlightStroke.strokeWidth / 2f
            canvas.drawRoundRect(0f, 0f, tileSize.toFloat(), tileSize.toFloat(), radius, radius, highlightPaint)
            canvas.drawRoundRect(inset, inset, tileSize - inset, tileSize - inset, radius, radius, highlightStroke)
        }
    }
}

/** 2x2 cluster of small icons in the fourth slot of a tile; tapping it expands the category. */
private class AppLibraryClusterView(context: Context) : ViewGroup(context) {

    private val icons = List(4) {
        ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    init {
        icons.forEach { addView(it) }
        isClickable = true
        isFocusable = true
    }

    fun bind(apps: List<AppInfo>) {
        icons.forEachIndexed { index, view ->
            val app = apps.getOrNull(index)
            view.setImageDrawable(app?.newIcon(context))
            view.visibility = if (app == null) INVISIBLE else VISIBLE
        }
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        // Orchard-style press feedback.
        val target = if (pressed) 0.9f else 1f
        animate().scaleX(target).scaleY(target).setDuration(100).start()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val miniSpec = exactly(px(IosAppLibrary.MINI_ICON_DP))
        icons.forEach { it.measure(miniSpec, miniSpec) }
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            MeasureSpec.getSize(heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val mini = px(IosAppLibrary.MINI_ICON_DP)
        val gap = px(IosAppLibrary.MINI_ICON_GAP_DP)
        val startX = (width - 2 * mini - gap) / 2
        val startY = (height - 2 * mini - gap) / 2
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        icons.forEachIndexed { index, view ->
            var x = startX + (index % 2) * (mini + gap)
            if (rtl) x = width - x - mini
            val y = startY + (index / 2) * (mini + gap)
            view.layout(x, y, x + mini, y + mini)
        }
    }
}
