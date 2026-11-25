package app.lawnchair.ios.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * An Orchard disclosure chevron ("›"), drawn as a stroked path so it stays crisp at any size.
 *
 * @param pointsBack when true, draws the back chevron ("‹") used by navigation bars.
 */
@Composable
fun IosChevron(
    modifier: Modifier = Modifier,
    color: Color = iosChevronColor(),
    pointsBack: Boolean = false,
    strokeWidth: Dp = 2.dp,
) {
    // Default size 8x14dp; a size set by the caller takes precedence.
    Canvas(modifier = modifier.size(width = 8.dp, height = 14.dp)) {
        val stroke = strokeWidth.toPx()
        val inset = stroke / 2f
        val left = inset
        val right = size.width - inset
        val top = inset
        val bottom = size.height - inset
        val midY = size.height / 2f
        val pointLeft = pointsBack xor (layoutDirection == LayoutDirection.Rtl)
        val path = Path().apply {
            if (pointLeft) {
                moveTo(right, top)
                lineTo(left, midY)
                lineTo(right, bottom)
            } else {
                moveTo(left, top)
                lineTo(right, midY)
                lineTo(left, bottom)
            }
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * A white glyph on a colored rounded square, like the icons in Orchard Settings.
 */
@Composable
fun IosIconTile(
    painter: Painter,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = IosSettingsDefaults.IconTileSize,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(IosSettingsDefaults.IconTileCornerRadius * (size / IosSettingsDefaults.IconTileSize)))
            .background(color),
    ) {
        Icon(
            painter = painter,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(size * 0.66f),
        )
    }
}

/**
 * reference navigation bar back button: a blue chevron optionally followed by a label.
 */
@Composable
fun IosBackButton(
    label: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = label,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val color = iosAccentColor()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxHeight()
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
            .alpha(if (pressed) 0.35f else 1f)
            .padding(start = 8.dp, end = 8.dp),
    ) {
        IosChevron(
            modifier = Modifier.size(width = 12.dp, height = 21.dp),
            color = color,
            pointsBack = true,
            strokeWidth = 2.6.dp,
        )
        if (label != null) {
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = IosTextStyles.Body,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * White round slider thumb with a soft shadow.
 */
@Composable
fun IosSliderThumb(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .size(28.dp)
            .shadow(elevation = 3.dp, shape = CircleShape)
            .background(if (enabled) Color.White else Color(0xFFF2F2F2), CircleShape),
    )
}

/**
 * Thin rounded slider track; the filled part (from the start to [fraction]) uses reference blue.
 */
@Composable
fun IosSliderTrack(
    fraction: Float,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val activeColor = iosAccentColor().let { if (enabled) it else it.copy(alpha = 0.4f) }
    val inactiveColor = iosSliderTrackColor()
    val clamped = fraction.coerceIn(0f, 1f)
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp),
    ) {
        val radius = CornerRadius(size.height / 2f)
        drawRoundRect(color = inactiveColor, cornerRadius = radius)
        val activeWidth = size.width * clamped
        if (activeWidth > 0f) {
            val left = if (layoutDirection == LayoutDirection.Rtl) size.width - activeWidth else 0f
            drawRoundRect(
                color = activeColor,
                topLeft = Offset(left, 0f),
                size = Size(activeWidth, size.height),
                cornerRadius = radius,
            )
        }
    }
}

/**
 * Orchard press feedback: a flat grey highlight drawn behind the pressed row's content that
 * fades out on release (instead of a Material ripple).
 */
class IosHighlightIndication(private val color: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = IosHighlightNode(interactionSource, color)

    override fun equals(other: Any?): Boolean = other is IosHighlightIndication && other.color == color

    override fun hashCode(): Int = color.hashCode()
}

private class IosHighlightNode(
    private val interactionSource: InteractionSource,
    private val color: Color,
) : Modifier.Node(),
    DrawModifierNode {

    private val alpha = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            var pressCount = 0
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        pressCount++
                        launch {
                            alpha.snapTo(1f)
                            invalidateDraw()
                        }
                    }

                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        pressCount = (pressCount - 1).coerceAtLeast(0)
                        if (pressCount == 0) {
                            launch {
                                alpha.animateTo(0f, tween(durationMillis = 350)) { invalidateDraw() }
                                invalidateDraw()
                            }
                        }
                    }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val currentAlpha = alpha.value
        if (currentAlpha > 0f) {
            drawRect(color = color, alpha = currentAlpha)
        }
        drawContent()
    }
}
