package app.lawnchair.ios.controlcenter

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AirplanemodeActive
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.lawnchair.ios.ControlCenterActions
import app.lawnchair.ios.ControlCenterState
import com.android.launcher3.R

/** The modules that expand when touched and held. */
internal enum class CcExpansion { CONNECTIVITY, BRIGHTNESS, FLASHLIGHT }

/** A rectangle in the Control Center layout (the space the module grid is laid out in). */
internal data class CcRect(val x: Dp, val y: Dp, val width: Dp, val height: Dp)

private fun lerp(start: Float, stop: Float, fraction: Float) = start + (stop - start) * fraction

/**
 * Places the content (at its own measured size) where [position] says, and morphs it out of
 * [source], the module it expands from: at progress 0 the anchor covers [source] exactly, at 1 the
 * content sits at its final place at full size. The anchor is the whole content, or an [anchor]
 * sized box at its top center (e.g. the big slider of the expanded brightness module). Driven by
 * a spring, the scale overshoots a little like the reference design; the alpha follows the progress.
 *
 * Must be the first modifier of a child filling the layout (it reports the full layout size).
 */
internal fun Modifier.ccExpandFrom(
    source: CcRect,
    anchor: DpSize?,
    progress: () -> Float,
    position: Density.(width: Int, height: Int, containerWidth: Int, containerHeight: Int) -> IntOffset,
): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    val containerWidth = constraints.maxWidth
    val containerHeight = constraints.maxHeight
    val pos = position(this, placeable.width, placeable.height, containerWidth, containerHeight)
    val width = placeable.width.toFloat().coerceAtLeast(1f)
    val height = placeable.height.toFloat().coerceAtLeast(1f)
    val anchorWidth = anchor?.width?.toPx()?.coerceAtLeast(1f) ?: width
    val anchorHeight = anchor?.height?.toPx()?.coerceAtLeast(1f) ?: height
    val anchorCenterX = width / 2f
    val anchorCenterY = if (anchor == null) height / 2f else anchorHeight / 2f
    val startScaleX = source.width.toPx() / anchorWidth
    val startScaleY = source.height.toPx() / anchorHeight
    val startDx = (source.x + source.width / 2).toPx() - (pos.x + anchorCenterX)
    val startDy = (source.y + source.height / 2).toPx() - (pos.y + anchorCenterY)
    val origin = TransformOrigin(anchorCenterX / width, anchorCenterY / height)
    layout(containerWidth, containerHeight) {
        placeable.placeWithLayer(pos.x, pos.y) {
            val p = progress()
            scaleX = lerp(startScaleX, 1f, p)
            scaleY = lerp(startScaleY, 1f, p)
            translationX = lerp(startDx, 0f, p)
            translationY = lerp(startDy, 0f, p)
            transformOrigin = origin
            alpha = p.coerceIn(0f, 1f)
        }
    }
}

/**
 * The connectivity module, touched and held: a bigger card with Airplane Mode, Mobile Data, Wi-Fi,
 * Bluetooth, Personal Hotspot and VPN, each with its name and state underneath (the reference design shows AirDrop
 * where Android has no equivalent; VPN appears there in reference too when one is set up).
 * It grows out of the module, keeping its top edge where it fits.
 */
@Composable
internal fun ExpandedConnectivityCard(
    source: CcRect,
    left: Dp,
    preferredTop: Dp,
    minTop: Dp,
    width: Dp,
    scale: Float,
    state: ControlCenterState,
    actions: ControlCenterActions,
    launch: (() -> Unit) -> Unit,
    progress: () -> Float,
) {
    val on = stringResource(R.string.ios_cc_state_on)
    val off = stringResource(R.string.ios_cc_state_off)
    val connected = stringResource(R.string.ios_cc_state_connected)
    val notConnected = stringResource(R.string.ios_cc_state_not_connected)
    val inset = 22.dp * scale
    val circle = 60.dp * scale
    val column = (width - inset * 2) / 2

    Column(
        modifier = Modifier
            .ccExpandFrom(source, anchor = null, progress = progress) { _, height, _, containerHeight ->
                val maxTop = containerHeight - height - 16.dp.roundToPx()
                IntOffset(
                    left.roundToPx(),
                    preferredTop.roundToPx().coerceAtMost(maxTop).coerceAtLeast(minTop.roundToPx()),
                )
            }
            .width(width)
            .ccTile(RoundedCornerShape(CcModuleCorner * scale * 1.25f)) {}
            .padding(horizontal = inset, vertical = inset * 1.1f),
        verticalArrangement = Arrangement.spacedBy(20.dp * scale),
    ) {
        Row {
            CcCaption(stringResource(R.string.ios_cc_airplane_mode), if (state.airplane) on else off, scale, column) {
                CcToggleCircle(circle, Icons.Rounded.AirplanemodeActive, state.airplane, CcOrange) { launch(actions::openAirplane) }
            }
            CcCaption(
                stringResource(R.string.ios_cc_mobile_data),
                if (state.cellular && !state.airplane) on else off,
                scale,
                column,
            ) {
                CcToggleCircle(circle, Icons.Rounded.CellTower, state.cellular, CcGreen) { launch(actions::openCellular) }
            }
        }
        Row {
            val wifiStatus = when {
                !state.wifi -> off
                state.wifiName != null -> state.wifiName
                state.wifiConnected -> connected
                else -> notConnected
            }
            CcCaption(stringResource(R.string.ios_cc_wifi), wifiStatus, scale, column) {
                CcToggleCircle(circle, Icons.Rounded.Wifi, state.wifi, CcBlue) { launch(actions::openWifi) }
            }
            val bluetoothStatus = when {
                !state.bluetooth -> off
                else -> state.bluetoothDevice ?: on
            }
            CcCaption(stringResource(R.string.ios_cc_bluetooth), bluetoothStatus, scale, column) {
                CcToggleCircle(circle, Icons.Rounded.Bluetooth, state.bluetooth, CcBlue) { launch(actions::openBluetooth) }
            }
        }
        Row {
            CcCaption(stringResource(R.string.ios_cc_control_hotspot), if (state.hotspot) on else off, scale, column) {
                CcToggleCircle(circle, CcGlyphs.Hotspot, state.hotspot, CcGreen) { launch(actions::openHotspot) }
            }
            CcCaption(stringResource(R.string.ios_cc_vpn), if (state.vpn) connected else notConnected, scale, column) {
                CcToggleCircle(circle, CcGlyphs.Vpn, state.vpn, CcBlue) { launch(actions::openVpn) }
            }
        }
    }
}

/**
 * The brightness slider, touched and held: a big slider in the middle of the screen with Dark
 * Mode, Night Light and Text Size under it (the reference design: Dark Mode, Night Shift, True Tone). The slider
 * grows out of the small one; no platter, like the reference design.
 */
@Composable
internal fun ExpandedBrightness(
    source: CcRect,
    minTop: Dp,
    width: Dp,
    scale: Float,
    state: ControlCenterState,
    actions: ControlCenterActions,
    launch: (() -> Unit) -> Unit,
    onBrightnessStart: () -> Boolean,
    onBrightnessChange: (Float) -> Unit,
    progress: () -> Float,
) {
    val on = stringResource(R.string.ios_cc_state_on)
    val off = stringResource(R.string.ios_cc_state_off)
    val sliderWidth = 112.dp * scale
    val sliderHeight = 300.dp * scale
    val circle = 62.dp * scale
    val captionWidth = 96.dp * scale

    Column(
        modifier = Modifier
            .ccExpandFrom(source, anchor = DpSize(sliderWidth, sliderHeight), progress = progress) { w, h, cw, ch ->
                IntOffset((cw - w) / 2, ((ch - h) / 2).coerceAtLeast(minTop.roundToPx()))
            }
            .width(width),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CcVerticalSlider(
            width = sliderWidth,
            height = sliderHeight,
            scale = scale,
            value = state.brightness,
            icon = Icons.Rounded.LightMode,
            onStart = onBrightnessStart,
            onChange = onBrightnessChange,
            corner = 40.dp * scale,
            iconSize = 32.dp * scale,
            iconInset = 30.dp * scale,
        )
        Spacer(Modifier.height(30.dp * scale))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp * scale), verticalAlignment = Alignment.Top) {
            CcCaption(stringResource(R.string.ios_cc_control_dark_mode), if (state.darkMode) on else off, scale, captionWidth) {
                CcCircleButton(circle, CcGlyphs.DarkMode, state.darkMode) { launch(actions::openDarkModeSettings) }
            }
            CcCaption(stringResource(R.string.ios_cc_night_light), if (state.nightLight) on else off, scale, captionWidth) {
                CcCircleButton(circle, CcGlyphs.NightLight, state.nightLight, onTint = CcOrange) { launch(actions::openNightLight) }
            }
            CcCaption(stringResource(R.string.ios_cc_control_text_size), null, scale, captionWidth) {
                CcCircleButton(circle, CcGlyphs.TextSize, false) { launch(actions::openTextSize) }
            }
        }
    }
}

/** The reference design: touch and hold the flashlight for a tall slider that sets how bright it is. */
@Composable
internal fun ExpandedFlashlight(
    source: CcRect,
    minTop: Dp,
    width: Dp,
    scale: Float,
    value: Float,
    onChange: (Float) -> Unit,
    progress: () -> Float,
) {
    val sliderWidth = 112.dp * scale
    val sliderHeight = 300.dp * scale
    Column(
        modifier = Modifier
            .ccExpandFrom(source, anchor = DpSize(sliderWidth, sliderHeight), progress = progress) { w, h, cw, ch ->
                IntOffset((cw - w) / 2, ((ch - h) / 2).coerceAtLeast(minTop.roundToPx()))
            }
            .width(width),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CcVerticalSlider(
            width = sliderWidth,
            height = sliderHeight,
            scale = scale,
            value = value,
            icon = androidx.compose.material.icons.Icons.Rounded.FlashlightOn,
            onStart = { true },
            onChange = onChange,
            corner = 40.dp * scale,
            iconSize = 32.dp * scale,
            iconInset = 30.dp * scale,
        )
    }
}
