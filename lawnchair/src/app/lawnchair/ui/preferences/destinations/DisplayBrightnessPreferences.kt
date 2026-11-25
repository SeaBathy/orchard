package app.lawnchair.ui.preferences.destinations

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lawnchair.ios.settings.IosAccessCard
import app.lawnchair.ios.settings.IosBrightness
import app.lawnchair.ios.settings.IosCheckRow
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.IosDisplayState
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosPhoneFrame
import app.lawnchair.ios.settings.IosSliderGlyph
import app.lawnchair.ios.settings.IosSliderRow
import app.lawnchair.ios.settings.IosSwitchRow
import app.lawnchair.ios.settings.IosSystemSettings
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.iosAccentColor
import app.lawnchair.ios.settings.iosChevronColor
import app.lawnchair.ios.settings.iosToast
import app.lawnchair.ios.settings.iosValueColor
import app.lawnchair.ios.settings.openSystemLink
import app.lawnchair.ios.settings.rememberDisplayState
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.NavigationActionPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.navigation.DisplayAutoLock
import app.lawnchair.ui.preferences.navigation.DisplayTextSize
import com.android.launcher3.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Display & Brightness, like the reference design: brightness slider and Auto-Brightness, Auto-Lock and Text Size
 * are changed right here (public system settings, once "Modify system settings" is allowed:
 * one card asks for it). Light / Dark, Night Shift, Bold Text and Display Zoom show their state
 * and open Android's screen, since apps can't change them.
 */
@Composable
fun DisplayBrightnessPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state = rememberDisplayState()

    // The slider follows the finger while dragging; the system value takes over otherwise.
    var dragging by remember { mutableStateOf(false) }
    var brightness by remember { mutableFloatStateOf(state.brightness) }
    LaunchedEffect(state.brightness, dragging) {
        if (!dragging) brightness = state.brightness
    }
    val on = stringResource(id = R.string.ios_hub_value_on)
    val off = stringResource(id = R.string.ios_hub_value_off)

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_display),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        if (!state.canWrite) {
            WriteSettingsCard(message = stringResource(id = R.string.ios_set_write_card_display))
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_set_appearance),
            description = stringResource(id = R.string.ios_set_appearance_footer),
        ) {
            AppearancePicker(
                dark = state.darkNow,
                onPick = { wantDark ->
                    if (wantDark != state.darkNow || state.automaticAppearance) {
                        openSystemLink(context, SystemLink.DARK_THEME)
                    }
                },
            )
            IosHubRow(
                title = stringResource(id = R.string.ios_set_appearance_automatic),
                value = if (state.automaticAppearance) on else off,
                onClick = { openSystemLink(context, SystemLink.DARK_THEME) },
            )
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_set_brightness),
            description = stringResource(id = R.string.ios_set_brightness_footer),
        ) {
            IosSliderRow(
                value = brightness,
                onValueChange = { value ->
                    dragging = true
                    brightness = value
                    // Android ignores the level while adaptive brightness is on.
                    if (state.autoBrightness) IosBrightness.setAuto(context, false)
                    IosBrightness.setSliderValue(context, value)
                },
                onValueChangeFinished = { dragging = false },
                enabled = state.canWrite,
                contentDescription = stringResource(id = R.string.ios_set_brightness),
                start = { IosSliderGlyph(image = Icons.Rounded.LightMode, size = 16.dp) },
                end = { IosSliderGlyph(image = Icons.Rounded.LightMode, size = 26.dp) },
            )
            IosSwitchRow(
                title = stringResource(id = R.string.ios_set_auto_brightness),
                checked = state.autoBrightness,
                onCheckedChange = { IosBrightness.setAuto(context, it) },
                enabled = state.canWrite,
            )
            IosHubRow(
                title = stringResource(id = R.string.ios_set_night_shift),
                value = state.nightLight?.let { if (it) on else off },
                onClick = { openSystemLink(context, SystemLink.NIGHT_LIGHT) },
            )
        }

        PreferenceGroup {
            NavigationActionPreference(
                label = stringResource(id = R.string.ios_set_auto_lock),
                destination = DisplayAutoLock,
                subtitle = autoLockLabel(context, state.screenOffTimeoutMs),
            )
        }

        PreferenceGroup {
            NavigationActionPreference(
                label = stringResource(id = R.string.ios_set_text_size),
                destination = DisplayTextSize,
                subtitle = fontScaleLabel(context, state.fontScale),
            )
            IosHubRow(
                title = stringResource(id = R.string.ios_set_bold_text),
                value = state.boldText?.let { if (it) on else off },
                onClick = { openSystemLink(context, SystemLink.TEXT_READING) },
            )
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_set_display_heading),
            description = stringResource(id = R.string.ios_set_display_zoom_footer),
        ) {
            IosHubRow(
                title = stringResource(id = R.string.ios_set_display_zoom),
                onClick = { openSystemLink(context, SystemLink.TEXT_READING) },
            )
        }
    }
}

/** "Allow Orchard to Change Settings" (WRITE_SETTINGS), shared by the pages that need it. */
@Composable
internal fun WriteSettingsCard(message: String) {
    val context = LocalContext.current
    IosAccessCard(
        title = stringResource(id = R.string.ios_set_write_card_title),
        message = message,
        action = stringResource(id = R.string.ios_set_write_card_action),
        icon = Icons.Rounded.Settings,
        iconColor = IosColors.Gray,
        onClick = { openSystemLink(context, SystemLink.WRITE_SETTINGS_ACCESS) },
    )
}

/** Appearance: two phone thumbnails, Light and Dark, with a round check under the current one. */
@Composable
private fun AppearancePicker(
    dark: Boolean,
    onPick: (Boolean) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.SpaceEvenly,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
    ) {
        AppearanceOption(
            label = stringResource(id = R.string.ios_set_appearance_light),
            dark = false,
            selected = !dark,
            onClick = { onPick(false) },
        )
        AppearanceOption(
            label = stringResource(id = R.string.ios_set_appearance_dark),
            dark = true,
            selected = dark,
            onClick = { onPick(true) },
        )
    }
}

@Composable
private fun AppearanceOption(
    label: String,
    dark: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(interactionSource = null, indication = null, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) { this.selected = selected },
    ) {
        IosPhoneFrame(modifier = Modifier.width(76.dp)) {
            MiniHomeScreen(dark = dark)
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = label,
            style = IosTextStyles.Body.copy(fontSize = 15.sp, lineHeight = 20.sp),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))
        IosRadioMark(selected = selected)
    }
}

/** A tiny home screen: wallpaper gradient, a grid of icons and the dock. */
@Composable
private fun MiniHomeScreen(dark: Boolean) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        drawRect(
            Brush.verticalGradient(
                if (dark) {
                    listOf(Color(0xFF1B2440), Color(0xFF0B0F1C))
                } else {
                    listOf(Color(0xFFBFD3FF), Color(0xFFF4E6FF))
                },
            ),
        )
        val iconColor = if (dark) Color.White.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.9f)
        val columns = 4
        val icon = size.width * 0.15f
        val gap = (size.width - columns * icon) / (columns + 1)
        for (row in 0 until 4) {
            for (column in 0 until columns) {
                drawRoundRect(
                    color = iconColor,
                    topLeft = Offset(gap + column * (icon + gap), size.height * 0.12f + row * (icon + gap * 1.5f)),
                    size = Size(icon, icon),
                    cornerRadius = CornerRadius(icon * 0.26f),
                )
            }
        }
        drawRoundRect(
            color = if (dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.6f),
            topLeft = Offset(size.width * 0.06f, size.height * 0.85f),
            size = Size(size.width * 0.88f, size.height * 0.1f),
            cornerRadius = CornerRadius(size.width * 0.08f),
        )
    }
}

/** reference selection circle: grey ring, or blue disc with a white check. */
@Composable
internal fun IosRadioMark(selected: Boolean) {
    val accent = iosAccentColor()
    val ring = iosChevronColor()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .then(
                if (selected) {
                    Modifier.background(accent)
                } else {
                    Modifier.border(1.5.dp, ring, CircleShape)
                },
            ),
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Auto-Lock
// ---------------------------------------------------------------------------------------------

private val AutoLockOptions = listOf(30_000, 60_000, 120_000, 180_000, 240_000, 300_000, 600_000, IosDisplayState.TIMEOUT_NEVER)

/** Anything over a day counts as Never. */
private const val NEVER_THRESHOLD = 24 * 60 * 60 * 1000

fun autoLockLabel(context: Context, millis: Int): String = when {
    millis >= NEVER_THRESHOLD -> context.getString(R.string.ios_set_autolock_never)
    millis < 60_000 -> context.getString(R.string.ios_set_autolock_seconds, (millis / 1000).coerceAtLeast(1))
    millis == 60_000 -> context.getString(R.string.ios_set_autolock_minute)
    millis % 60_000 == 0 -> context.getString(R.string.ios_set_autolock_minutes, millis / 60_000)
    else -> context.getString(R.string.ios_set_autolock_seconds, millis / 1000)
}

/** Settings > Display & Brightness > Auto-Lock: Settings.System.SCREEN_OFF_TIMEOUT. */
@Composable
fun AutoLockPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state = rememberDisplayState()
    val current = state.screenOffTimeoutMs
    val currentIsNever = current >= NEVER_THRESHOLD
    val custom = !currentIsNever && current !in AutoLockOptions

    PreferenceLayout(
        label = stringResource(id = R.string.ios_set_auto_lock),
        modifier = modifier,
    ) {
        if (!state.canWrite) {
            WriteSettingsCard(message = stringResource(id = R.string.ios_set_write_card_display))
        }
        PreferenceGroup(
            description = stringResource(id = R.string.ios_set_autolock_footer),
        ) {
            if (custom) {
                IosCheckRow(title = autoLockLabel(context, current), checked = true, onClick = {}, enabled = state.canWrite)
            }
            AutoLockOptions.forEach { option ->
                val isNever = option == IosDisplayState.TIMEOUT_NEVER
                IosCheckRow(
                    title = autoLockLabel(context, option),
                    checked = if (isNever) currentIsNever else current == option,
                    enabled = state.canWrite,
                    onClick = {
                        if (!IosSystemSettings.putInt(context, Settings.System.SCREEN_OFF_TIMEOUT, option)) {
                            iosToast(context, R.string.ios_set_toast_not_allowed)
                        }
                    },
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Text Size
// ---------------------------------------------------------------------------------------------

fun fontScaleLabel(context: Context, scale: Float): String =
    if (abs(scale - 1f) < 0.01f) {
        context.getString(R.string.ios_set_value_default)
    } else {
        context.getString(R.string.ios_set_percent, (scale * 100).roundToInt())
    }

private fun nearestIndex(scales: List<Float>, scale: Float): Int =
    scales.indices.minByOrNull { abs(scales[it] - scale) } ?: 1

/**
 * Settings > Display & Brightness > Text Size: Settings.System.FONT_SCALE (a public setting),
 * applied when the slider is released (Android then redraws every app, this one included).
 */
@Composable
fun TextSizePreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state = rememberDisplayState()
    val scales = remember { IosDisplayState.fontScales }
    var index by remember(state.fontScale) { mutableIntStateOf(nearestIndex(scales, state.fontScale)) }
    val density = LocalDensity.current
    val target = scales[index.coerceIn(scales.indices)]
    // Preview at the chosen size regardless of the current one: dp converted to sp.
    val previewSize = with(density) { (17f * target).dp.toSp() }
    val previewLineHeight = with(density) { (22f * target).dp.toSp() }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_set_text_size),
        modifier = modifier,
    ) {
        if (!state.canWrite) {
            WriteSettingsCard(message = stringResource(id = R.string.ios_set_write_card_display))
        }
        // Preview, size label and slider read as one cell, like the reference design: no separators between them.
        PreferenceGroup(
            description = stringResource(id = R.string.ios_set_text_size_footer),
            showDividers = false,
        ) {
            Text(
                text = stringResource(id = R.string.ios_set_text_size_preview),
                style = IosTextStyles.Body.copy(fontSize = previewSize, lineHeight = previewLineHeight),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 20.dp),
            )
            Text(
                text = fontScaleLabel(context, target),
                style = IosTextStyles.Footnote,
                color = iosValueColor(),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            IosSliderRow(
                value = index.toFloat(),
                onValueChange = { index = it.roundToInt().coerceIn(scales.indices) },
                onValueChangeFinished = {
                    val scale = scales[index.coerceIn(scales.indices)]
                    if (abs(scale - state.fontScale) > 0.001f &&
                        !IosSystemSettings.putFloat(context, Settings.System.FONT_SCALE, scale)
                    ) {
                        // Not writable on this device after all: Android's text size screen.
                        iosToast(context, R.string.ios_set_toast_not_allowed)
                        openSystemLink(context, SystemLink.TEXT_READING)
                    }
                },
                enabled = state.canWrite,
                steps = (scales.size - 2).coerceAtLeast(0),
                valueRange = 0f..(scales.size - 1).toFloat(),
                contentDescription = stringResource(id = R.string.ios_set_text_size),
                start = { Text(text = "A", style = IosTextStyles.Body.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.onSurface) },
                end = {
                    Text(
                        text = "A",
                        style = IosTextStyles.Body.copy(fontSize = 22.sp, fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                },
            )
        }
        PreferenceGroup(
            description = stringResource(id = R.string.ios_set_display_zoom_footer),
        ) {
            IosHubRow(
                title = stringResource(id = R.string.ios_set_bold_text),
                value = state.boldText?.let {
                    stringResource(id = if (it) R.string.ios_hub_value_on else R.string.ios_hub_value_off)
                },
                onClick = { openSystemLink(context, SystemLink.TEXT_READING) },
            )
            IosHubRow(
                title = stringResource(id = R.string.ios_set_display_size_text),
                onClick = { openSystemLink(context, SystemLink.TEXT_READING) },
            )
        }
    }
}
