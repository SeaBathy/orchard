package app.lawnchair.ios.controlcenter

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lawnchair.ios.IosHaptics
import app.lawnchair.ui.theme.InterFontFamily

// Control Center materials and colors (reference dark appearance, over the dimmed, blurred home screen).
internal val CcTileColor = Color.White.copy(alpha = 0.16f)
internal val CcTileOffIcon = Color.White.copy(alpha = 0.22f)
internal val CcSecondaryText = Color.White.copy(alpha = 0.6f)
internal val CcOrange = Color(0xFFFF9500)
internal val CcGreen = Color(0xFF34C759)
internal val CcBlue = Color(0xFF0A84FF)
internal val CcPurple = Color(0xFF5E5CE6)
internal val CcRed = Color(0xFFFF3B30)
internal val CcYellow = Color(0xFFFFCC00)

/** Corner radius of the 2x2 modules and of the sliders, before scaling. */
internal val CcModuleCorner = 40.dp

/** Swallows taps so they don't fall through to the close-on-tap background. */
internal fun Modifier.ccTile(shape: Shape, color: Color = CcTileColor, onClick: () -> Unit) =
    clip(shape)
        .background(color)
        .clickable(interactionSource = null, indication = null, onClick = onClick)

/** Wraps a tap handler so it gives a light haptic tick first, like the reference Control Center. */
@Composable
internal fun ccTick(onClick: () -> Unit): () -> Unit {
    val view = LocalView.current
    return {
        IosHaptics.tick(view)
        onClick()
    }
}

/**
 * Touch and hold, like the reference Control Center modules: calls [onLongPress] once the finger has stayed
 * down (within the touch slop) for the long-press timeout, then swallows the rest of the gesture
 * so the toggle or slider under the finger doesn't also react. Watches the initial pass, i.e.
 * before the children, so it also fires over a toggle. [onLongPress] is captured once.
 */
internal fun Modifier.ccLongPress(onLongPress: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            var done = false
            while (!done) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id }
                done = change == null || !change.pressed || change.isConsumed ||
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop
            }
            true
        }
        if (ended == null) {
            onLongPress()
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
                if (event.changes.none { it.pressed }) break
            }
        }
    }
}

/** A 1x1 control: a circle that turns white when on, with the glyph in [onTint]. */
@Composable
internal fun CcCircleButton(
    size: Dp,
    icon: ImageVector,
    on: Boolean,
    onTint: Color = Color.Black,
    onClick: () -> Unit,
) {
    val wide = LocalCcWideTile.current
    if (wide != null) {
        // Two cells wide: a capsule with the icon in a circle and the control's name, like Focus.
        val circle = size * 0.6f
        androidx.compose.foundation.layout.Row(
            modifier = Modifier
                .width(wide.width)
                .height(size)
                .ccTile(CircleShape, if (on) Color.White else CcTileColor, ccTick(onClick))
                .padding(start = (size - circle) / 2, end = 12.dp * wide.scale),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(circle).clip(CircleShape).background(if (on) onTint else CcTileOffIcon),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(circle * 0.56f))
            }
            Spacer(Modifier.width(9.dp * wide.scale))
            Text(
                text = wide.label,
                color = if (on) Color.Black else Color.White,
                fontFamily = InterFontFamily,
                fontSize = androidx.compose.ui.unit.TextUnit(14f * wide.scale, androidx.compose.ui.unit.TextUnitType.Sp),
                lineHeight = androidx.compose.ui.unit.TextUnit(16f * wide.scale, androidx.compose.ui.unit.TextUnitType.Sp),
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        return
    }
    Box(
        modifier = Modifier.size(size).ccTile(CircleShape, if (on) Color.White else CcTileColor, ccTick(onClick)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = if (on) onTint else Color.White, modifier = Modifier.size(size * 0.37f))
    }
}

/** A connectivity toggle: a circle filled with [onColor] when on. */
@Composable
internal fun CcToggleCircle(size: Dp, icon: ImageVector, on: Boolean, onColor: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(size).ccTile(CircleShape, if (on) onColor else CcTileOffIcon, ccTick(onClick)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.46f))
    }
}

/**
 * A control with its two-line caption underneath, as in the expanded reference modules: the name in
 * semibold white, the state (if any) in secondary white.
 */
@Composable
internal fun CcCaption(
    title: String,
    status: String?,
    scale: Float,
    width: Dp,
    control: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.width(width),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        control()
        Spacer(Modifier.height(8.dp * scale))
        Text(
            text = title,
            color = Color.White,
            fontFamily = InterFontFamily,
            fontSize = (13f * scale).sp,
            lineHeight = (16f * scale).sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (status != null) {
            Text(
                text = status,
                color = CcSecondaryText,
                fontFamily = InterFontFamily,
                fontSize = (12f * scale).sp,
                lineHeight = (15f * scale).sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * A reference slider module: fills from the bottom in white, with its glyph near the bottom edge
 * (grey once the fill covers it). [onStart] runs when a drag starts and may refuse it.
 */
@Composable
internal fun CcVerticalSlider(
    width: Dp,
    height: Dp,
    scale: Float,
    value: Float,
    icon: ImageVector,
    onStart: () -> Boolean,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    // The reference design: the sliders are full capsules.
    corner: Dp = width / 2,
    iconSize: Dp = 24.dp * scale,
    iconInset: Dp = 20.dp * scale,
) {
    var dragValue by remember { mutableFloatStateOf(value) }
    var dragging by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(true) }
    // pointerInput(Unit) never restarts, so read the latest values through these.
    val currentValue by rememberUpdatedState(value)
    val currentOnStart by rememberUpdatedState(onStart)
    val currentOnChange by rememberUpdatedState(onChange)
    val view = LocalView.current
    val shown = if (dragging) dragValue else value
    Box(
        modifier = modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(corner))
            .background(CcTileColor)
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = {
                        allowed = currentOnStart()
                        dragging = allowed
                        dragValue = currentValue
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                    onVerticalDrag = { change, amount ->
                        change.consume()
                        if (allowed) {
                            val previous = dragValue
                            dragValue = (dragValue - amount / size.height).coerceIn(0f, 1f)
                            // Tick once as the slider reaches 0% or 100%, not while it is held there.
                            if (dragValue != previous && (dragValue == 0f || dragValue == 1f)) {
                                IosHaptics.tick(view)
                            }
                            currentOnChange(dragValue)
                        }
                    },
                )
            }
            .pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(shown.coerceIn(0f, 1f))
                .background(Color.White),
        )
        Icon(
            icon,
            contentDescription = null,
            tint = if (shown > 0.12f) Color(0xFF8E8E93) else Color.White,
            modifier = Modifier
                .padding(bottom = iconInset)
                .size(iconSize),
        )
    }
}
