package app.lawnchair.ios.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.lawnchair.ui.util.addIf

// The reference UISwitch is 51x31pt with a 27pt thumb; at 1pt ≈ 1.086dp that is 55x34dp with a 30dp thumb.
private val TrackWidth = 55.dp
private val TrackHeight = 34.dp
private val TrackPadding = 2.dp
private val ThumbSize = TrackHeight - TrackPadding * 2
private val ThumbTravel = TrackWidth - TrackPadding * 2 - ThumbSize

/**
 * An Orchard switch: 55x34dp pill track (green when on), 30dp white thumb with a shadow that
 * slides with a spring animation.
 *
 * @param onCheckedChange when null the switch is purely visual (the parent row handles toggling).
 */
@Composable
fun IosSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
) {
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) ThumbTravel else 0.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
        label = "iosSwitchThumb",
    )
    val trackColor by animateColorAsState(
        targetValue = if (checked) IosColors.Green else iosSwitchOffTrackColor(),
        animationSpec = tween(durationMillis = 200),
        label = "iosSwitchTrack",
    )

    Box(
        modifier = modifier
            .addIf(onCheckedChange != null) {
                toggleable(
                    value = checked,
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = { onCheckedChange?.invoke(it) },
                )
            }
            .addIf(!enabled) { alpha(0.5f) }
            .size(width = TrackWidth, height = TrackHeight)
            .background(color = trackColor, shape = CircleShape)
            .padding(TrackPadding),
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(ThumbSize)
                .shadow(elevation = 2.dp, shape = CircleShape)
                .background(color = Color.White, shape = CircleShape),
        )
    }
}
