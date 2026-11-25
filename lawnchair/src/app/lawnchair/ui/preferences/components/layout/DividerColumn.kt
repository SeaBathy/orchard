package app.lawnchair.ui.preferences.components.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.lawnchair.ui.theme.dividerColor
import kotlin.math.roundToInt

/**
 * Lays out its children vertically, drawing Orchard hairline separators between them.
 *
 * Separators start at `16dp + [startIndent]` (the row's leading padding, plus e.g. an icon tile)
 * and run to the trailing edge (minus [endIndent]). Children that currently have zero height
 * (e.g. collapsed [ExpandAndShrink] rows) don't get separators, so there is never a doubled line
 * or a separator after the last visible row.
 *
 * @param thickness separator thickness; [Dp.Hairline] means exactly one physical pixel.
 */
@Composable
fun DividerColumn(
    modifier: Modifier = Modifier,
    color: Color = dividerColor(),
    thickness: Dp = Dp.Hairline,
    startIndent: Dp = 0.dp,
    endIndent: Dp = 0.dp,
    dividersToSkip: Int = 0,
    content: @Composable () -> Unit,
) {
    val state = remember { DividersState() }
    val density = LocalDensity.current
    val thicknessPx = with(density) { if (thickness == Dp.Hairline) 1f else thickness.toPx().coerceAtLeast(1f) }
    val startIndentPx = with(density) { (startIndent + 16.dp).toPx() }
    val endIndentPx = with(density) { endIndent.toPx() }
    Layout(
        modifier = modifier
            .drawDividers(state, color, thicknessPx, startIndentPx, endIndentPx),
        content = content,
    ) { measurables, constraints ->
        // Don't constrain child views further, measure them with given constraints
        // List of measured children
        val placeables = measurables.map { measurable ->
            // Measure each children
            measurable.measure(constraints)
        }

        val dividerHeight = thicknessPx.roundToInt()
        val visibleCount = placeables.count { it.height > 0 }
        val dividerCount = (visibleCount - 1 - dividersToSkip).coerceAtLeast(0)
        val width = constraints.maxWidth
        val height = placeables.sumOf { it.height } + dividerHeight * dividerCount

        layout(width, height) {
            val dividerPositions = mutableListOf<Int>()
            // Track the y co-ord we have placed children up to
            var yPosition = 0
            var visibleIndex = 0

            // Place children in the parent layout
            placeables.forEach { placeable ->
                if (placeable.height > 0) {
                    if (visibleIndex > dividersToSkip) {
                        dividerPositions.add(yPosition)
                        yPosition += dividerHeight
                    }
                    visibleIndex++
                }

                // Position item on the screen
                placeable.placeRelative(x = 0, y = yPosition)

                // Record the y co-ord placed up to
                yPosition += placeable.height
            }

            state.dividerPositions = dividerPositions
        }
    }
}

private fun Modifier.drawDividers(
    state: DividersState,
    color: Color,
    thickness: Float,
    startIndentPx: Float,
    endIndentPx: Float,
): Modifier {
    return drawBehind {
        val isRtl = layoutDirection == LayoutDirection.Rtl
        val left = if (isRtl) endIndentPx else startIndentPx
        val right = size.width - if (isRtl) startIndentPx else endIndentPx
        if (right <= left) return@drawBehind
        state.dividerPositions.forEach { yPos ->
            drawRect(
                color = color,
                topLeft = Offset(left, yPos.toFloat()),
                size = Size(right - left, thickness),
            )
        }
    }
}

private class DividersState {
    var dividerPositions by mutableStateOf(emptyList<Int>())
}
