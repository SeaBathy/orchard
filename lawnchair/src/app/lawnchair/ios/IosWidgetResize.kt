package app.lawnchair.ios

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.appwidget.AppWidgetProviderInfo
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.MotionEvent
import android.view.View
import androidx.annotation.StringRes
import app.lawnchair.ios.motion.IosMotion
import com.android.launcher3.CellLayout
import com.android.launcher3.IosCellLayoutBridge
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.ShortcutAndWidgetContainer
import com.android.launcher3.Utilities
import com.android.launcher3.Workspace
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.android.launcher3.widget.PendingAppWidgetHostView
import com.android.launcher3.widget.util.WidgetSizes
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/** The reference widget sizes: small (2x2), medium (4x2) and large (4x4). */
enum class IosWidgetSize(val spanX: Int, val spanY: Int, @StringRes val labelRes: Int) {
    SMALL(2, 2, R.string.ios_widget_size_small),
    MEDIUM(4, 2, R.string.ios_widget_size_medium),
    LARGE(4, 4, R.string.ios_widget_size_large),
}

/**
 * The reference design / 18 widget resizing on the home screen:
 *  - in edit mode a resizable widget shows a curved handle on its bottom (trailing) corner
 *    ([IosWidgetResizeHandles]); dragging it snaps the widget between the reference sizes it supports;
 *  - the widget's long-press menu has the row of size buttons (Small / Medium / Large,
 *    [IosItemContextMenu]).
 *
 * Only the reference sizes within the provider's own range are offered ([supportedSizes]: resize mode,
 * min / max spans, the page's grid). The widget keeps its leading top corner when it fits; with the
 * no-gap layout ([IosPageCompactor]) it moves to the nearest spot where it covers no other widget
 * and the page's icons then flow around it in reading order, like the reference design; otherwise Launcher3's
 * reorder algorithm pushes items out of the way, as AppWidgetResizeFrame does
 * ([IosCellLayoutBridge]). Either way the new size and every move are saved to the database, and
 * the widget settles with a spring.
 */
object IosWidgetResize {

    private const val TAG = "IosWidgetResize"

    private const val MIN_SPRING_SCALE = 0.86f
    private const val MAX_SPRING_SCALE = 1.12f

    private var handles: WeakReference<IosWidgetResizeHandles>? = null

    /** The home screen page [view] is on, or null (dock, folder, not attached...). */
    internal fun cellLayoutOf(view: View): CellLayout? {
        val layout = (view.parent as? ShortcutAndWidgetContainer)?.parent as? CellLayout ?: return null
        return layout.takeIf { it.parent is Workspace<*> }
    }

    /** The reference sizes [view] can take (its current size included when it's one of them). */
    @JvmStatic
    fun supportedSizes(view: LauncherAppWidgetHostView): List<IosWidgetSize> {
        if (view is PendingAppWidgetHostView) return emptyList()
        val item = view.tag as? LauncherAppWidgetInfo ?: return emptyList()
        if (item.container != Favorites.CONTAINER_DESKTOP) return emptyList()
        val info = runCatching { view.appWidgetInfo as? LauncherAppWidgetProviderInfo }.getOrNull()
            ?: return emptyList()
        val layout = cellLayoutOf(view) ?: return emptyList()
        val horizontal = info.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL != 0
        val vertical = info.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL != 0
        return IosWidgetSize.values().filter { size ->
            size.spanX <= layout.countX && size.spanY <= layout.countY &&
                (size.spanX == item.spanX || (horizontal && size.spanX in info.minSpanX..info.maxSpanX)) &&
                (size.spanY == item.spanY || (vertical && size.spanY in info.minSpanY..info.maxSpanY))
        }
    }

    /** The reference size [view] has now, if it has one. */
    @JvmStatic
    fun currentSize(view: View): IosWidgetSize? {
        val item = view.tag as? LauncherAppWidgetInfo ?: return null
        return IosWidgetSize.values().firstOrNull { it.spanX == item.spanX && it.spanY == item.spanY }
    }

    /**
     * Resizes [view] in place to [size]. Returns false (nothing changed) when the page has no room
     * for it or the widget can't take that size.
     */
    @JvmStatic
    fun resize(launcher: Launcher, view: LauncherAppWidgetHostView, size: IosWidgetSize): Boolean {
        return try {
            resizeInternal(launcher, view, size)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resize the widget", e)
            false
        }
    }

    private fun resizeInternal(launcher: Launcher, view: LauncherAppWidgetHostView, size: IosWidgetSize): Boolean {
        val item = view.tag as? LauncherAppWidgetInfo ?: return false
        val layout = cellLayoutOf(view) ?: return false
        val workspace = layout.parent as? Workspace<*> ?: return false
        val lp = view.layoutParams as? CellLayoutLayoutParams ?: return false
        if (lp.cellHSpan == size.spanX && lp.cellVSpan == size.spanY) return true
        if (size !in supportedSizes(view)) return false
        if (launcher.isWorkspaceLoading || launcher.dragController.isDragging) return false
        val screenId = workspace.getCellLayoutId(layout)
        if (screenId < 0) return false

        // Grows from its leading top corner, kept inside the page.
        val cellX = lp.cellX.coerceIn(0, layout.countX - size.spanX)
        val cellY = lp.cellY.coerceIn(0, layout.countY - size.spanY)
        val oldWidth = view.width
        val oldHeight = view.height
        val resized = if (IosPageCompactor.isNoGapLayout(layout)) {
            val place = IosPageCompactor.findWidgetPlace(layout, view, cellX, cellY, size.spanX, size.spanY)
                ?: return false
            lp.cellX = place[0]
            lp.cellY = place[1]
            lp.tmpCellX = place[0]
            lp.tmpCellY = place[1]
            lp.cellHSpan = size.spanX
            lp.cellVSpan = size.spanY
            launcher.modelWriter.modifyItemInDatabase(
                item, Favorites.CONTAINER_DESKTOP, screenId, place[0], place[1], size.spanX, size.spanY,
            )
            view.requestLayout()
            // The icons flow around the widget's new cells (and leave them).
            IosPageCompactor.compactNow(layout)
            true
        } else {
            IosCellLayoutBridge.resizeWidget(layout, view, cellX, cellY, size.spanX, size.spanY)
        }
        if (!resized) return false
        WidgetSizes.updateWidgetSizeRanges(view, launcher, size.spanX, size.spanY)
        springIntoSize(view, oldWidth, oldHeight)
        return true
    }

    /**
     * Once laid out at its new size, the widget starts from (about) the scale of its old size and
     * springs to its own, with a little bounce. Uses the reorder bounce scale, which the cell layout
     * keeps through its layout passes (unlike the view's scale).
     */
    private fun springIntoSize(view: LauncherAppWidgetHostView, oldWidth: Int, oldHeight: Int) {
        if (oldWidth <= 0 || oldHeight <= 0) return
        view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
            ) {
                v.removeOnLayoutChangeListener(this)
                val width = right - left
                val height = bottom - top
                if (width <= 0 || height <= 0) return
                val from = sqrt((oldWidth.toFloat() * oldHeight) / (width.toFloat() * height))
                    .coerceIn(MIN_SPRING_SCALE, MAX_SPRING_SCALE)
                view.setReorderBounceScale(from)
                IosMotion.BOUNCY.animator(0f, 1f).apply {
                    addUpdateListener { view.setReorderBounceScale(from + (1f - from) * (it.animatedValue as Float)) }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            view.setReorderBounceScale(1f)
                        }
                    })
                    start()
                }
            }
        })
    }

    // region Edit mode handles (touches come from LauncherAppWidgetHostView)

    internal fun setActiveHandles(active: IosWidgetResizeHandles?) {
        handles = active?.let { WeakReference(it) }
    }

    /** LauncherAppWidgetHostView: whether the resize handle takes this touch. */
    @JvmStatic
    fun onInterceptTouchEvent(view: LauncherAppWidgetHostView, ev: MotionEvent): Boolean =
        handles?.get()?.onInterceptTouchEvent(view, ev) == true

    /** LauncherAppWidgetHostView: a touch of the resize handle. */
    @JvmStatic
    fun onTouchEvent(view: LauncherAppWidgetHostView, ev: MotionEvent): Boolean =
        handles?.get()?.onTouchEvent(view, ev) == true

    // endregion
}

/**
 * Edit mode's resize handles (owned by [EditModeController]): a curved white handle on the bottom
 * trailing corner of each widget of the home screen that can take another reference size. Dragging it
 * snaps the widget to the size nearest to the finger ([IosWidgetResize.resize]), with a tick on
 * each new size; the handle follows the finger a little and springs back when released.
 */
internal class IosWidgetResizeHandles(private val launcher: Launcher) {

    private val density = launcher.resources.displayMetrics.density
    private val handles = HashMap<LauncherAppWidgetHostView, Handle>()

    /** The reference design: every widget has a "-" on its top-left corner while the Home Screen jiggles. */
    private val removeBadges = HashMap<LauncherAppWidgetHostView, RemoveBadge>()
    private var removePressed: LauncherAppWidgetHostView? = null
    private var session: Session? = null
    private var active = false

    private class Session(
        val view: LauncherAppWidgetHostView,
        val handle: Handle,
        val downX: Float,
        val downY: Float,
        val startSpanX: Int,
        val startSpanY: Int,
        val cellWidth: Float,
        val cellHeight: Float,
        val sizes: List<IosWidgetSize>,
        var current: IosWidgetSize?,
        var refused: IosWidgetSize? = null,
    )

    /** Shows the handles (edit mode started) and takes the widgets' handle touches. */
    fun attach() {
        active = true
        IosWidgetResize.setActiveHandles(this)
        refresh()
    }

    /** Removes every handle (edit mode ended). */
    fun detach() {
        active = false
        session = null
        IosWidgetResize.setActiveHandles(null)
        clear()
    }

    /** Hides the handles, e.g. while an item is dragged. */
    fun clear() {
        handles.values.forEach { it.remove() }
        handles.clear()
        removeBadges.values.forEach { it.remove() }
        removeBadges.clear()
        removePressed = null
    }

    /** Adds handles to the widgets that can be resized, drops those of widgets that went away. */
    fun refresh() {
        if (!active) return
        val current = HashSet<LauncherAppWidgetHostView>()
        val all = HashSet<LauncherAppWidgetHostView>()
        launcher.workspace?.let { workspace ->
            for (i in 0 until workspace.pageCount) {
                val container = (workspace.getPageAt(i) as? CellLayout)?.shortcutsAndWidgets ?: continue
                for (c in 0 until container.childCount) {
                    val child = container.getChildAt(c) as? LauncherAppWidgetHostView ?: continue
                    if (child.tag is LauncherAppWidgetInfo) all += child
                    if (IosWidgetResize.supportedSizes(child).size > 1) current += child
                }
            }
        }
        removeBadges.keys.filter { it !in all }.forEach { view -> removeBadges.remove(view)?.remove() }
        if (!app.lawnchair.preferences.PreferenceManager.getInstance(launcher).iosWidgetRemoveBadge.get()) {
            // Turned off in Settings: widgets are removed from their touch-and-hold menu only.
            removeBadges.values.forEach { it.remove() }
            removeBadges.clear()
        } else {
            all.filter { it !in removeBadges }.forEach { view -> removeBadges[view] = RemoveBadge(view).also { it.add() } }
        }
        handles.keys.filter { it !in current }.forEach { view -> handles.remove(view)?.remove() }
        current.filter { it !in handles }.forEach { view -> handles[view] = Handle(view).also { it.add() } }
    }

    fun onInterceptTouchEvent(view: LauncherAppWidgetHostView, ev: MotionEvent): Boolean {
        if (ev.actionMasked != MotionEvent.ACTION_DOWN) return session?.view === view || removePressed === view
        session = null
        removePressed = null
        if (active && launcher.isInState(LauncherState.EDIT_MODE) && !launcher.dragController.isDragging &&
            removeBadges[view]?.hitTest(ev.x, ev.y) == true
        ) {
            removePressed = view
            view.parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        val handle = handles[view] ?: return false
        if (!active || !launcher.isInState(LauncherState.EDIT_MODE) || launcher.dragController.isDragging) return false
        if (!handle.hitTest(ev.x, ev.y)) return false
        val layout = IosWidgetResize.cellLayoutOf(view) ?: return false
        val item = view.tag as? LauncherAppWidgetInfo ?: return false
        val sizes = IosWidgetResize.supportedSizes(view)
        if (sizes.size < 2) return false
        val profile = launcher.deviceProfile
        session = Session(
            view = view,
            handle = handle,
            downX = ev.rawX,
            downY = ev.rawY,
            startSpanX = item.spanX,
            startSpanY = item.spanY,
            cellWidth = (layout.cellWidth + profile.cellLayoutBorderSpacePx.x).toFloat().coerceAtLeast(1f),
            cellHeight = (layout.cellHeight + profile.cellLayoutBorderSpacePx.y).toFloat().coerceAtLeast(1f),
            sizes = sizes,
            current = IosWidgetResize.currentSize(view),
        )
        view.parent?.requestDisallowInterceptTouchEvent(true)
        handle.setPressed(true)
        IosHaptics.tick(view)
        return true
    }

    fun onTouchEvent(view: LauncherAppWidgetHostView, ev: MotionEvent): Boolean {
        if (removePressed === view) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_UP -> {
                    removePressed = null
                    val info = view.tag as? LauncherAppWidgetInfo
                    if (info != null && removeBadges[view]?.hitTest(ev.x, ev.y) == true) {
                        IosHaptics.tick(view)
                        RemoveAppDialog.showRemoveWidget(launcher, view, info)
                    }
                }
                MotionEvent.ACTION_CANCEL -> removePressed = null
            }
            return true
        }
        val s = session ?: return false
        if (s.view !== view) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> onMove(s, ev)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                session = null
                s.handle.setPressed(false)
                s.handle.springBack()
                refresh()
            }
        }
        return true
    }

    private fun onMove(s: Session, ev: MotionEvent) {
        val rtl = Utilities.isRtl(launcher.resources)
        val dx = (ev.rawX - s.downX) * (if (rtl) -1f else 1f)
        val dy = ev.rawY - s.downY
        // The size the finger points at, in cells.
        val spanX = s.startSpanX + dx / s.cellWidth
        val spanY = s.startSpanY + dy / s.cellHeight
        fun distance(size: IosWidgetSize) = hypot(size.spanX - spanX, size.spanY - spanY)
        val best = s.sizes.minByOrNull { distance(it) }
        val current = s.current
        if (best != null && best != current &&
            (current == null || distance(current) - distance(best) > SNAP_HYSTERESIS_CELLS)
        ) {
            if (IosWidgetResize.resize(launcher, s.view, best)) {
                s.current = best
                s.refused = null
                IosHaptics.tick(s.view)
            } else if (s.refused != best) {
                // No room on this page: a firmer bump, once.
                s.refused = best
                IosHaptics.press(s.view)
            }
        }
        // The handle stretches towards the finger beyond the size the widget took.
        val appliedX = ((s.current?.spanX ?: s.startSpanX) - s.startSpanX) * s.cellWidth
        val appliedY = ((s.current?.spanY ?: s.startSpanY) - s.startSpanY) * s.cellHeight
        s.handle.setStretch(rubber(dx - appliedX) * (if (rtl) -1f else 1f), rubber(dy - appliedY))
    }

    private fun rubber(value: Float): Float {
        val max = MAX_STRETCH_DP * density
        return sign(value) * min(abs(value) * STRETCH_FACTOR, max)
    }

    /** The light grey "-" circle on a widget's top-left corner (same look as the apps' badges). */
    private inner class RemoveBadge(private val view: LauncherAppWidgetHostView) : Drawable() {
        private val radius = 11f * density
        private val inset = 2f * density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE5E5EA.toInt() }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
            color = 0x26000000
        }
        private val minus = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 2.4f * density
            color = 0xFF000000.toInt()
        }

        private val cx get() = inset + radius
        private val cy get() = inset + radius

        fun add() {
            setBounds(0, 0, view.width, view.height)
            view.overlay.add(this)
            view.invalidate()
        }

        fun remove() {
            view.overlay.remove(this)
            view.invalidate()
        }

        /** Generous: the whole corner, a finger wide. */
        fun hitTest(x: Float, y: Float): Boolean = x <= cx + radius * 2.2f && y <= cy + radius * 2.2f

        override fun draw(canvas: Canvas) {
            canvas.drawCircle(cx, cy, radius, fill)
            canvas.drawCircle(cx, cy, radius, ring)
            canvas.drawLine(cx - radius * 0.45f, cy, cx + radius * 0.45f, cy, minus)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /** The handle, drawn in the widget's overlay along its card's rounded corner. */
    private inner class Handle(private val view: LauncherAppWidgetHostView) : Drawable() {
        private val stroke = HANDLE_STROKE_DP * density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = stroke
            color = 0xFFFFFFFF.toInt()
        }
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = stroke + SHADOW_EXTRA_DP * density
            color = 0x40000000
        }
        private val card = RectF()
        private val arc = RectF()
        private var stretchX = 0f
        private var stretchY = 0f
        private var pressed = false
        private var progress = 0f
        private var animator: ValueAnimator? = null
        private val layoutListener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            setBounds(0, 0, v.width, v.height)
            invalidateSelf()
        }

        fun add() {
            setBounds(0, 0, view.width, view.height)
            view.overlay.add(this)
            view.addOnLayoutChangeListener(layoutListener)
            animateProgress(1f)
        }

        fun remove() {
            animator?.cancel()
            view.removeOnLayoutChangeListener(layoutListener)
            view.overlay.remove(this)
            view.invalidate()
        }

        fun setPressed(value: Boolean) {
            pressed = value
            invalidateSelf()
        }

        fun setStretch(x: Float, y: Float) {
            stretchX = x
            stretchY = y
            invalidateSelf()
        }

        fun springBack() {
            val fromX = stretchX
            val fromY = stretchY
            if (fromX == 0f && fromY == 0f) return
            IosMotion.SNAPPY.animator(1f, 0f).apply {
                addUpdateListener {
                    val f = it.animatedValue as Float
                    setStretch(fromX * f, fromY * f)
                }
                start()
            }
        }

        private fun animateProgress(target: Float) {
            animator?.cancel()
            animator = ValueAnimator.ofFloat(progress, target).apply {
                duration = APPEAR_MS
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidateSelf()
                }
                start()
            }
        }

        override fun invalidateSelf() {
            super.invalidateSelf()
            view.invalidate()
        }

        private fun rtl() = view.layoutDirection == View.LAYOUT_DIRECTION_RTL

        /** The arc's circle: the card's bottom trailing corner. */
        private fun updateArc(): Boolean {
            if (!cardBounds(view, card)) return false
            val radius = cornerRadius()
            val cx = if (rtl()) card.left + radius else card.right - radius
            val cy = card.bottom - radius
            arc.set(cx - radius, cy - radius, cx + radius, cy + radius)
            arc.offset(stretchX, stretchY)
            return true
        }

        private fun cornerRadius(): Float {
            val found = view.findViewById<View>(android.R.id.background) != null
            val radius = if (found) {
                view.resources.getDimension(R.dimen.ios_widget_corner_radius)
            } else {
                view.enforcedCornerRadius.takeIf { it > 0f } ?: (DEFAULT_RADIUS_DP * density)
            }
            return min(radius, min(card.width(), card.height()) / 2f).coerceAtLeast(stroke)
        }

        fun hitTest(x: Float, y: Float): Boolean {
            if (!updateArc()) return false
            // The middle of the arc: the corner at 45°.
            val angle = Math.toRadians(if (rtl()) 135.0 else 45.0)
            val r = arc.width() / 2f
            val mx = arc.centerX() + (r * cos(angle)).toFloat()
            val my = arc.centerY() + (r * sin(angle)).toFloat()
            return hypot(x - mx, y - my) <= HIT_RADIUS_DP * density
        }

        override fun draw(canvas: Canvas) {
            if (progress <= 0f || !updateArc()) return
            val start = if (rtl()) 90f + ARC_INSET_DEG else ARC_INSET_DEG
            val sweep = 90f - 2 * ARC_INSET_DEG
            val alpha = (progress * 255).toInt().coerceIn(0, 255)
            shadowPaint.alpha = (alpha * 0x40) / 255
            paint.alpha = if (pressed) (alpha * 0.75f).toInt() else alpha
            canvas.drawArc(arc, start, sweep, false, shadowPaint)
            canvas.drawArc(arc, start, sweep, false, paint)
        }

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /** The widget's card (@android:id/background) in [view]'s coordinates, else its padded bounds. */
    private fun cardBounds(view: View, out: RectF): Boolean {
        if (view.width <= 0 || view.height <= 0) return false
        val card = view.findViewById<View>(android.R.id.background)
        if (card != null && card !== view && card.width > 0 && card.height > 0) {
            var x = 0f
            var y = 0f
            var v: View = card
            while (v !== view) {
                x += v.left
                y += v.top
                v = v.parent as? View ?: break
            }
            if (v === view) {
                out.set(x, y, x + card.width, y + card.height)
                return true
            }
        }
        out.set(
            view.paddingLeft.toFloat(),
            view.paddingTop.toFloat(),
            (view.width - view.paddingRight).toFloat(),
            (view.height - view.paddingBottom).toFloat(),
        )
        return !out.isEmpty
    }

    private companion object {
        const val SNAP_HYSTERESIS_CELLS = 0.35f
        const val STRETCH_FACTOR = 0.3f
        const val MAX_STRETCH_DP = 18f
        const val HANDLE_STROKE_DP = 5f
        const val SHADOW_EXTRA_DP = 2f
        const val HIT_RADIUS_DP = 30f
        const val DEFAULT_RADIUS_DP = 16f
        const val ARC_INSET_DEG = 14f
        const val APPEAR_MS = 200L
    }
}
