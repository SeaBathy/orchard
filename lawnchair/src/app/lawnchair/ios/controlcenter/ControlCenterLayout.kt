package app.lawnchair.ios.controlcenter

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.lawnchair.ios.IosHaptics

private const val COLUMNS = 4

/** The built-in modules of Control Center. [key] is stored in the layout pref: never rename one. */
enum class CcModule(
    val key: String,
    val label: String,
    val w: Int,
    val h: Int,
    val resizable: Boolean = false,
    val wideByDefault: Boolean = false,
) {
    CONNECTIVITY("connectivity", "Connectivity", 2, 2),
    MEDIA("media", "Now Playing", 2, 2),
    ROTATION("rotation", "Orientation Lock", 1, 1, resizable = true),
    MIRRORING("mirroring", "Screen Mirroring", 1, 1, resizable = true),
    BRIGHTNESS("brightness", "Brightness", 1, 2),
    VOLUME("volume", "Volume", 1, 2),
    FOCUS("focus", "Focus", 1, 1, resizable = true, wideByDefault = true),
}

/**
 * One thing in Control Center's grid: a built-in [module] or one of the user's round [control]s.
 * Round things can be [wide]: two cells, with their name next to the icon (the reference resizing).
 */
data class CcItem(val module: CcModule? = null, val control: CcControl? = null, val wide: Boolean = false) {
    val resizable: Boolean get() = module?.resizable ?: true
    val w: Int get() = if (resizable) (if (wide) 2 else 1) else module?.w ?: 1
    val h: Int get() = module?.h ?: 1
    val id: String get() = module?.let { "m." + it.key } ?: control?.key.orEmpty()
    private val token: String get() = if (resizable) id + (if (wide) ":2" else ":1") else id

    /** Where the items go: first free place, row by row, on the four-column grid. */
    class Packed(val cols: IntArray, val rows: IntArray, val rowCount: Int)

    companion object {
        /**
         * The saved [layout] (order and sizes), brought up to date: the round controls are
         * [controls] in that order (Settings > Control Center decides which, and their order),
         * and modules a newer version added go at the end of the modules.
         */
        fun parse(layout: String, controls: List<CcControl>): List<CcItem> {
            val saved = ArrayList<CcItem>()
            // Modules the user removed ("-m.key"): they stay away until added back.
            val removed = HashSet<CcModule>()
            for (raw in layout.split(',')) {
                val parts = raw.trim().split(':')
                val name = parts[0]
                if (name.isEmpty()) continue
                if (name.startsWith("-m.")) {
                    CcModule.entries.firstOrNull { it.key == name.substring(3) }?.let { removed += it }
                    continue
                }
                val size = parts.getOrNull(1)
                if (name.startsWith("m.")) {
                    val module = CcModule.entries.firstOrNull { it.key == name.substring(2) } ?: continue
                    if (saved.any { it.module == module }) continue
                    saved += CcItem(module = module, wide = if (size == null) module.wideByDefault else size == "2")
                } else {
                    val control = CcControl.entries.firstOrNull { it.key == name } ?: continue
                    if (saved.any { it.control == control }) continue
                    saved += CcItem(control = control, wide = size == "2")
                }
            }
            val wide = saved.filter { it.control != null && it.wide }.mapNotNull { it.control }.toSet()
            val queue = ArrayDeque(controls)
            val result = ArrayList<CcItem>()
            for (item in saved) {
                if (item.module != null) {
                    result += item
                } else if (item.control in controls) {
                    // This slot goes to the next control in the Settings order.
                    val next = queue.removeFirstOrNull() ?: continue
                    result += CcItem(control = next, wide = next in wide)
                }
            }
            val missing = CcModule.entries.filter { m -> m !in removed && result.none { it.module == m } }
            if (missing.isNotEmpty()) {
                val at = result.indexOfLast { it.module != null } + 1
                result.addAll(at, missing.map { CcItem(module = it, wide = it.wideByDefault) })
            }
            while (queue.isNotEmpty()) queue.removeFirst().let { result += CcItem(control = it, wide = it in wide) }
            return result
        }

        fun serialize(items: List<CcItem>): String {
            val gone = CcModule.entries.filter { m -> items.none { it.module == m } }.map { "-m." + it.key }
            return (items.map { it.token } + gone).joinToString(",")
        }

        fun pack(items: List<CcItem>): Packed {
            val cols = IntArray(items.size)
            val rows = IntArray(items.size)
            val used = ArrayList<BooleanArray>()
            fun free(col: Int, row: Int, w: Int, h: Int): Boolean {
                for (r in row until row + h) {
                    val line = used.getOrNull(r) ?: continue
                    for (c in col until col + w) if (line[c]) return false
                }
                return true
            }
            var rowCount = 0
            items.forEachIndexed { index, item ->
                val w = item.w.coerceIn(1, COLUMNS)
                var row = 0
                var placed = false
                while (!placed) {
                    for (col in 0..COLUMNS - w) {
                        if (free(col, row, w, item.h)) {
                            while (used.size < row + item.h) used += BooleanArray(COLUMNS)
                            for (r in row until row + item.h) for (c in col until col + w) used[r][c] = true
                            cols[index] = col
                            rows[index] = row
                            rowCount = maxOf(rowCount, row + item.h)
                            placed = true
                            break
                        }
                    }
                    if (!placed) row++
                }
            }
            return Packed(cols, rows, rowCount)
        }
    }
}

/** Set around a round button that is two cells wide: it draws as a capsule with its name. */
internal class CcWideTile(val width: Dp, val label: String, val scale: Float)

internal val LocalCcWideTile = compositionLocalOf<CcWideTile?> { null }

/**
 * Control Center's grid, editable in place like the reference design: while [editing] everything jiggles and can
 * be dragged to another place (the rest flows around it); round controls have a "-" badge, and the
 * things that come in two sizes have a grip on their bottom-right corner that switches size.
 *
 * [item] draws one item at the given width and height; while editing, touches go to the editing
 * layer on top of it, so nothing fires by accident.
 */
@Composable
internal fun CcLayoutGrid(
    items: List<CcItem>,
    editing: Boolean,
    cell: Dp,
    gap: Dp,
    onChange: (List<CcItem>) -> Unit,
    item: @Composable (CcItem, Dp, Dp) -> Unit,
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val slotPx = with(density) { (cell + gap).toPx() }
    val gapPx = with(density) { gap.toPx() }

    // The order on screen: follows [items], except while a drag is rearranging it.
    var order by remember { mutableStateOf(items) }
    var dragged by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(items) { if (dragged == null) order = items }
    val currentOnChange by rememberUpdatedState(onChange)

    val wobble = rememberInfiniteTransition(label = "cc jiggle")
    val angle by wobble.animateFloat(
        initialValue = -1.6f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(tween(135), RepeatMode.Reverse),
        label = "cc jiggle angle",
    )

    Layout(
        content = {
            order.forEachIndexed { index, entry ->
                key(entry.id) {
                    val isDragged = dragged == entry.id
                    val width = cell * entry.w + gap * (entry.w - 1)
                    val height = cell * entry.h + gap * (entry.h - 1)
                    Box(
                        Modifier
                            .zIndex(if (isDragged) 1f else 0f)
                            .graphicsLayer {
                                if (isDragged) {
                                    translationX = dragOffset.x
                                    translationY = dragOffset.y
                                    scaleX = 1.06f
                                    scaleY = 1.06f
                                } else if (editing) {
                                    // Neighbours rock in opposite directions; big modules rock less.
                                    val amount = if (entry.w * entry.h > 1) angle * 0.4f else angle
                                    rotationZ = if (index % 2 == 0) amount else -amount
                                }
                            },
                    ) {
                        item(entry, width, height)
                        if (editing) {
                            // The editing layer: drags move the item, taps do nothing.
                            Box(
                                Modifier
                                    .matchParentSize()
                                    .pointerInput(entry.id) { detectTapGestures { } }
                                    .pointerInput(entry.id, slotPx) {
                                        detectDragGestures(
                                            onDragStart = {
                                                dragged = entry.id
                                                dragOffset = Offset.Zero
                                                IosHaptics.press(view)
                                            },
                                            onDragEnd = {
                                                dragged = null
                                                dragOffset = Offset.Zero
                                                currentOnChange(order)
                                            },
                                            onDragCancel = {
                                                dragged = null
                                                dragOffset = Offset.Zero
                                                currentOnChange(order)
                                            },
                                            onDrag = { change, amount ->
                                                change.consume()
                                                var offset = dragOffset + amount
                                                val now = order
                                                val from = now.indexOfFirst { it.id == entry.id }
                                                if (from >= 0) {
                                                    val packed = CcItem.pack(now)
                                                    val mine = now[from]
                                                    val half = Offset(
                                                        (mine.w * slotPx - gapPx) / 2f,
                                                        (mine.h * slotPx - gapPx) / 2f,
                                                    )
                                                    val home = Offset(packed.cols[from] * slotPx, packed.rows[from] * slotPx)
                                                    val centre = home + offset + half
                                                    var to = -1
                                                    for (i in now.indices) {
                                                        if (i == from) continue
                                                        val left = packed.cols[i] * slotPx
                                                        val top = packed.rows[i] * slotPx
                                                        if (centre.x >= left && centre.x < left + now[i].w * slotPx &&
                                                            centre.y >= top && centre.y < top + now[i].h * slotPx
                                                        ) {
                                                            to = i
                                                            break
                                                        }
                                                    }
                                                    if (to >= 0) {
                                                        val moved = now.toMutableList().apply { add(to, removeAt(from)) }
                                                        val repacked = CcItem.pack(moved)
                                                        val newHome = Offset(repacked.cols[to] * slotPx, repacked.rows[to] * slotPx)
                                                        // Only when it brings the item closer to the finger
                                                        // (otherwise two unequal items would swap back and forth).
                                                        if ((newHome + half - centre).getDistance() < (home + half - centre).getDistance()) {
                                                            order = moved
                                                            offset -= newHome - home
                                                            IosHaptics.tick(view)
                                                        }
                                                    }
                                                }
                                                dragOffset = offset
                                            },
                                        )
                                    },
                            )
                            if (!isDragged) {
                                RemoveBadge(Modifier.align(Alignment.TopStart).offset((-5).dp, (-5).dp)) {
                                    currentOnChange(order.filter { it.id != entry.id })
                                }
                                if (entry.resizable) {
                                    ResizeGrip(Modifier.align(Alignment.BottomEnd).offset(6.dp, 6.dp)) {
                                        IosHaptics.tick(view)
                                        currentOnChange(order.map { if (it.id == entry.id) it.copy(wide = !it.wide) else it })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { measurables, _ ->
        val cellPx = cell.roundToPx()
        val stepPx = cellPx + gap.roundToPx()
        val shown = order.take(measurables.size)
        val packed = CcItem.pack(shown)
        val placeables = measurables.mapIndexed { index, measurable ->
            val entry = shown.getOrNull(index)
            val w = (entry?.w ?: 1) * stepPx - (stepPx - cellPx)
            val h = (entry?.h ?: 1) * stepPx - (stepPx - cellPx)
            measurable.measure(Constraints.fixed(w, h))
        }
        val width = cellPx * COLUMNS + (stepPx - cellPx) * (COLUMNS - 1)
        val height = if (packed.rowCount == 0) 0 else packed.rowCount * stepPx - (stepPx - cellPx)
        layout(width, height) {
            placeables.forEachIndexed { index, placeable ->
                if (index < shown.size) placeable.place(packed.cols[index] * stepPx, packed.rows[index] * stepPx)
            }
        }
    }
}

/** The grey "-" circle on a control's corner while editing. */
@Composable
private fun RemoveBadge(modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(Color(0xFFE5E5EA))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .width(12.dp)
                .height(2.5.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.Black),
        )
    }
}

/** The curved grip on the bottom-right corner while editing (the reference design): tap to change size. */
@Composable
private fun ResizeGrip(modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .size(34.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = 4.5.dp.toPx()
            val d = size.minDimension - stroke - 8.dp.toPx()
            drawArc(
                color = Color.White,
                startAngle = 8f,
                sweepAngle = 74f,
                useCenter = false,
                topLeft = Offset(4.dp.toPx() + stroke / 2 - d * 0.18f, 4.dp.toPx() + stroke / 2 - d * 0.18f),
                size = Size(d, d),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}
