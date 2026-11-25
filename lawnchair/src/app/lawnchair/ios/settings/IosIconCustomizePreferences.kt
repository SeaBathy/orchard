package app.lawnchair.ios.settings

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lawnchair.ios.IosIconAppearance
import app.lawnchair.ios.IosIconAppearance.Mode
import app.lawnchair.ios.IosIconAppearance.Style
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import com.android.launcher3.R
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import kotlin.math.roundToInt

/**
 * The reference design / the reference design "Customize" sheet for the home screen icons, as a settings group:
 * Small | Large, the appearance (Light, Dark, Automatic, Tinted, Clear) with live previews of
 * Orchard's Messages icon, and the tint (hue + brightness) while Tinted is selected.
 *
 * Every change is applied right away: the icon provider rebuilds the icon cache for the
 * appearance ([IosIconAppearance]) and the grid is rebuilt for Large icons; the launcher is not
 * restarted.
 */
@Composable
fun IosIconCustomizePreferences(modifier: Modifier = Modifier) {
    val prefs = preferenceManager()
    val largeAdapter = prefs.iosLargeIcons.getAdapter()
    val appearanceAdapter = prefs.iosIconAppearance.getAdapter()
    val hueAdapter = prefs.iosIconTintHue.getAdapter()
    val brightnessAdapter = prefs.iosIconTintBrightness.getAdapter()
    val mode = Mode.fromKey(appearanceAdapter.state.value)

    // The sliders update the previews live; the value is stored (and the icons rebuilt) when the
    // finger lifts.
    val storedHue = hueAdapter.state.value
    val storedBrightness = brightnessAdapter.state.value
    var hue by remember(storedHue) { mutableFloatStateOf(storedHue) }
    var brightness by remember(storedBrightness) { mutableFloatStateOf(storedBrightness) }

    PreferenceGroup(
        modifier = modifier,
        heading = stringResource(id = R.string.ios_icon_customize_heading),
        description = stringResource(id = R.string.ios_icon_customize_description),
    ) {
        IconSizeSegments(
            large = largeAdapter.state.value,
            onChange = { largeAdapter.onChange(it) },
        )
        AppearancePicker(
            selected = mode,
            hue = hue,
            brightness = brightness,
            onSelect = { appearanceAdapter.onChange(it.key) },
        )
        ExpandAndShrink(visible = mode == Mode.TINTED) {
            Column {
                TintSlider(
                    label = stringResource(id = R.string.ios_icon_tint_hue),
                    valueText = "${hue.roundToInt()}°",
                    value = (hue / 360f).coerceIn(0f, 1f),
                    brush = Brush.horizontalGradient(
                        HUE_STOPS.map { Color(IosIconAppearance.tintColor(it, brightness)) },
                    ),
                    onValueChange = { hue = it * 360f },
                    onValueChangeFinished = { hueAdapter.onChange(hue) },
                )
                TintSlider(
                    label = stringResource(id = R.string.ios_icon_tint_brightness),
                    valueText = "${(brightness * 100f).roundToInt()}%",
                    value = brightness.coerceIn(0f, 1f),
                    brush = Brush.horizontalGradient(
                        listOf(
                            Color(IosIconAppearance.tintColor(hue, 0f)),
                            Color(IosIconAppearance.tintColor(hue, 1f)),
                        ),
                    ),
                    onValueChange = { brightness = it },
                    onValueChangeFinished = { brightnessAdapter.onChange(brightness) },
                )
            }
        }
    }
}

/** reference segmented control: Small | Large. */
@Composable
private fun IconSizeSegments(large: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(iosFillColor())
            .padding(2.dp),
    ) {
        Segment(
            label = stringResource(id = R.string.ios_icon_size_small),
            selected = !large,
            onClick = { onChange(false) },
        )
        Segment(
            label = stringResource(id = R.string.ios_icon_size_large),
            selected = large,
            onClick = { onChange(true) },
        )
    }
}

@Composable
private fun RowScope.Segment(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(7.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .weight(1f)
            .height(30.dp)
            .then(if (selected) Modifier.shadow(elevation = 2.dp, shape = shape) else Modifier)
            .clip(shape)
            .background(if (selected) iosSegmentSelectedColor() else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick),
    ) {
        Text(
            text = label,
            style = IosTextStyles.Segment,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

/** The appearance choices, each with a preview tile over a wallpaper-like swatch. */
@Composable
private fun AppearancePicker(
    selected: Mode,
    hue: Float,
    brightness: Float,
    onSelect: (Mode) -> Unit,
) {
    val night = isSystemInDarkTheme()
    Row(
        horizontalArrangement = Arrangement.SpaceEvenly,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        Mode.entries.forEach { mode ->
            AppearanceOption(
                label = stringResource(id = labelFor(mode)),
                selected = mode == selected,
                onClick = { onSelect(mode) },
            ) {
                AppearancePreview(mode = mode, hue = hue, brightness = brightness, night = night)
            }
        }
    }
}

private fun labelFor(mode: Mode): Int = when (mode) {
    Mode.LIGHT -> R.string.ios_icon_appearance_light
    Mode.DARK -> R.string.ios_icon_appearance_dark
    Mode.AUTOMATIC -> R.string.ios_icon_appearance_automatic
    Mode.TINTED -> R.string.ios_icon_appearance_tinted
    Mode.CLEAR -> R.string.ios_icon_appearance_clear
}

@Composable
private fun RowScope.AppearanceOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    preview: @Composable () -> Unit,
) {
    val accent = iosAccentColor()
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(12.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(58.dp)
                .border(
                    width = 2.dp,
                    color = if (selected) accent else Color.Transparent,
                    shape = RoundedCornerShape(17.dp),
                )
                .padding(4.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(PREVIEW_WALLPAPER),
        ) {
            preview()
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            style = IosTextStyles.Footnote.copy(fontSize = 12.sp, lineHeight = 16.sp),
            color = if (selected) accent else iosLabelColor(),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Orchard's Messages icon in [mode]; Automatic shows the light and the dark icon split diagonally. */
@Composable
private fun AppearancePreview(mode: Mode, hue: Float, brightness: Float, night: Boolean) {
    val context = LocalContext.current
    val iconModifier = Modifier.size(38.dp)
    if (mode == Mode.AUTOMATIC) {
        val light = remember { IosIconAppearance.previewIcon(context, Style.LIGHT, hue, brightness, night) }
        val dark = remember { IosIconAppearance.previewIcon(context, Style.DARK, hue, brightness, night) }
        Box(modifier = iconModifier) {
            PreviewImage(drawable = light, modifier = Modifier.fillMaxSize())
            PreviewImage(
                drawable = dark,
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        val path = Path().apply {
                            moveTo(size.width, 0f)
                            lineTo(size.width, size.height)
                            lineTo(0f, size.height)
                            close()
                        }
                        clipPath(path) { this@drawWithContent.drawContent() }
                    },
            )
        }
        return
    }
    val style = when (mode) {
        Mode.LIGHT -> Style.LIGHT
        Mode.DARK -> Style.DARK
        Mode.TINTED -> Style.TINTED
        else -> Style.CLEAR
    }
    // Only the Tinted preview depends on the tint.
    val tintKey = if (style == Style.TINTED) "${hue.roundToInt()}-${(brightness * 100f).roundToInt()}" else ""
    val drawable = remember(style, tintKey, night) {
        IosIconAppearance.previewIcon(context, style, hue, brightness, night)
    }
    PreviewImage(drawable = drawable, modifier = iconModifier)
}

@Composable
private fun PreviewImage(drawable: Drawable?, modifier: Modifier) {
    if (drawable == null) {
        Box(modifier = modifier)
        return
    }
    Image(
        painter = rememberDrawablePainter(drawable = drawable),
        contentDescription = null,
        modifier = modifier,
    )
}

/** A label, the value and a slider whose track shows [brush] (the hue range, or dim to vivid). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TintSlider(
    label: String,
    valueText: String,
    value: Float,
    brush: Brush,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 10.dp, bottom = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = IosTextStyles.Body,
                color = iosLabelColor(),
                modifier = Modifier.weight(1f),
            )
            Text(text = valueText, style = IosTextStyles.Body, color = iosValueColor())
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = 0f..1f,
            thumb = { IosSliderThumb() },
            track = { GradientTrack(brush = brush) },
            modifier = Modifier.height(36.dp),
        )
    }
}

@Composable
private fun GradientTrack(brush: Brush) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp),
    ) {
        drawRoundRect(brush = brush, cornerRadius = CornerRadius(size.height / 2f))
    }
}

private val HUE_STOPS = listOf(0f, 60f, 120f, 180f, 240f, 300f, 360f)

/** Stand-in for the wallpaper behind the icon previews (the Clear glass needs something behind). */
private val PREVIEW_WALLPAPER = Brush.linearGradient(
    listOf(Color(0xFF3B6FD8), Color(0xFF8F5BD6), Color(0xFFE9897A)),
)
