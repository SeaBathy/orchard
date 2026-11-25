package app.lawnchair.ios.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.text.format.Formatter
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.util.addIf
import app.lawnchair.ui.util.addIfNotNull
import com.android.launcher3.R

/*
 * Building blocks of Orchard's Orchard Settings pages (Display & Brightness, Sounds & Haptics,
 * Focus, Bluetooth, Wi-Fi, Battery, Screen Time, General, Wallpaper). They use the same tokens as
 * the rest of the hub (IosSettingsTheme) so every page looks like the reference Settings.
 */

/** The activity behind a Compose context (PreferenceActivity), if any. */
tailrec fun Context.findIosActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findIosActivity()
    else -> null
}

fun iosToast(context: Context, @StringRes text: Int) {
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

/** Opens one of the system screens of [SystemLink] (tried in order; a toast if none works). */
fun openSystemLink(context: Context, link: SystemLink): Boolean = SystemLinks.cachedOrResolve(context).launch(context, link)

/** "2h 15m", "45m", "0m" like the reference Screen Time. */
fun formatIosDuration(context: Context, millis: Long): String {
    val minutes = (millis / 60_000L).toInt()
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours > 0 && rest > 0 -> context.getString(R.string.ios_set_duration_hm, hours, rest)
        hours > 0 -> context.getString(R.string.ios_set_duration_h, hours)
        else -> context.getString(R.string.ios_set_duration_m, rest)
    }
}

fun formatIosBytes(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes.coerceAtLeast(0L))

/**
 * The one card a page shows when Android needs the user to allow something first (Modify system
 * settings, Do Not Disturb access, usage access, nearby devices): an icon, a short explanation and
 * a blue button, instead of every row jumping to a system screen.
 */
@Composable
fun IosAccessCard(
    title: String,
    message: String,
    action: String,
    icon: ImageVector,
    iconColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.padding(top = 20.dp)) {
        Surface(
            modifier = Modifier.padding(horizontal = IosSettingsDefaults.CardHorizontalMargin),
            shape = IosSettingsDefaults.CardShape,
            color = iosCardColor(),
        ) {
            Column {
                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
                ) {
                    IosVectorTile(image = icon, color = iconColor, size = 36.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = IosTextStyles.Body.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = message,
                            style = IosTextStyles.Subtitle.copy(fontSize = 15.sp, lineHeight = 20.sp),
                            color = iosHeaderColor(),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .padding(start = 16.dp)
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(iosSeparatorColor()),
                )
                Text(
                    text = action,
                    style = IosTextStyles.Body,
                    color = iosAccentColor(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClick = onClick)
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                )
            }
        }
    }
}

/** A grey glyph at either end of a slider (small / big sun, speaker...). */
@Composable
fun IosSliderGlyph(
    image: ImageVector,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    Icon(
        imageVector = image,
        contentDescription = null,
        tint = iosValueColor(),
        modifier = modifier.size(size),
    )
}

/** A reference slider row: optional glyphs at both ends, thin blue track, white round thumb. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IosSliderRow(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
    steps: Int = 0,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    contentDescription: String? = null,
    start: (@Composable () -> Unit)? = null,
    end: (@Composable () -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = IosSettingsDefaults.RowMinHeight)
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .addIf(!enabled) { alpha(0.5f) },
    ) {
        if (start != null) {
            start()
            Spacer(modifier = Modifier.width(10.dp))
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            enabled = enabled,
            steps = steps,
            valueRange = valueRange,
            onValueChangeFinished = onValueChangeFinished,
            thumb = { IosSliderThumb(enabled = enabled) },
            track = { sliderState ->
                val range = sliderState.valueRange
                val span = range.endInclusive - range.start
                val fraction = if (span > 0f) (sliderState.value - range.start) / span else 0f
                IosSliderTrack(fraction = fraction, enabled = enabled)
            },
            modifier = Modifier
                .weight(1f)
                .height(40.dp)
                .addIfNotNull(contentDescription) { semantics { this.contentDescription = it } },
        )
        if (end != null) {
            Spacer(modifier = Modifier.width(10.dp))
            end()
        }
    }
}

/** A row with a switch; the whole row toggles. Optional leading icon tile and grey subtitle. */
@Composable
fun IosSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
) {
    PreferenceTemplate(
        modifier = modifier.toggleable(
            value = checked,
            interactionSource = null,
            indication = null,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        title = { Text(text = title) },
        description = { subtitle?.let { Text(text = it) } },
        startWidget = icon,
        endWidget = { IosSwitch(checked = checked, onCheckedChange = null, enabled = enabled) },
        enabled = enabled,
        verticalPadding = if (icon != null) 7.5.dp else 7.dp,
    )
}

/** A choice in a list: a blue check mark on the trailing side when [checked]. */
@Composable
fun IosCheckRow(
    title: String,
    checked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    PreferenceTemplate(
        modifier = modifier
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { selected = checked },
        title = { Text(text = title) },
        description = { subtitle?.let { Text(text = it) } },
        endWidget = {
            if (checked) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = iosAccentColor(),
                    modifier = Modifier.size(22.dp),
                )
            } else {
                Spacer(modifier = Modifier.size(22.dp))
            }
        },
        enabled = enabled,
    )
}

/** A row that is a blue (or red) text button, like "Choose a New Wallpaper" in the reference design. */
@Composable
fun IosActionRow(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    PreferenceTemplate(
        modifier = modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        title = { Text(text = text, color = if (destructive) IosColors.Red else iosAccentColor()) },
        enabled = enabled,
    )
}

/**
 * A title with a grey value that can be long (model, build number...). With [onClick] it gets a
 * chevron and opens something.
 */
@Composable
fun IosInfoRow(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = IosSettingsDefaults.RowMinHeight)
            .addIfNotNull(onClick) { clickable(onClick = it) }
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 11.dp),
    ) {
        Text(
            text = title,
            style = IosTextStyles.Body,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(end = 16.dp),
        )
        Text(
            text = value,
            style = IosTextStyles.Body,
            color = iosValueColor(),
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onClick != null) {
            Spacer(modifier = Modifier.width(10.dp))
            IosChevron()
        }
    }
}

/** reference segmented control ("Week | Day"). */
@Composable
fun IosSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedShape = RoundedCornerShape(7.dp)
    val selectedColor = iosSegmentSelectedColor()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(iosFillColor())
            .padding(2.dp),
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .addIf(selected) {
                        shadow(elevation = 1.dp, shape = selectedShape)
                            .background(selectedColor, selectedShape)
                    }
                    .clip(selectedShape)
                    .selectable(
                        selected = selected,
                        interactionSource = null,
                        indication = null,
                        role = Role.Tab,
                        onClick = { onSelect(index) },
                    ),
            ) {
                Text(
                    text = label,
                    style = IosTextStyles.Segment,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Screen Time's bar chart: one bar per day (or hour), the [highlightIndex] bar in full blue, a
 * dashed green average line and grey grid labels on the right.
 */
@Composable
fun IosBarChart(
    values: List<Long>,
    labels: List<String>,
    highlightIndex: Int,
    average: Long?,
    gridLabel: (Long) -> String,
    modifier: Modifier = Modifier,
) {
    val accent = iosAccentColor()
    val dim = accent.copy(alpha = 0.45f)
    val grid = iosSeparatorColor()
    val averageColor = IosColors.Green
    val hour = 60 * 60 * 1000L
    val peak = maxOf(values.maxOrNull() ?: 0L, average ?: 0L)
    // Round the scale up to whole hours (or 15 minutes below an hour), like the reference design.
    val step = if (peak > hour) hour else 15 * 60 * 1000L
    val max = (((peak + step - 1) / step).coerceAtLeast(1L)) * step
    val labelStyle = IosTextStyles.Footnote.copy(fontSize = 11.sp, lineHeight = 13.sp)
    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp),
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(end = 40.dp, top = 6.dp),
            ) {
                val line = 1.dp.toPx()
                val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                for (i in 0..2) {
                    val y = size.height * i / 2f
                    drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = line, pathEffect = if (i == 2) null else dash)
                }
                if (values.isNotEmpty()) {
                    val slot = size.width / values.size
                    val barWidth = minOf(slot * 0.6f, 22.dp.toPx())
                    val radius = CornerRadius(minOf(3.dp.toPx(), barWidth / 2f))
                    values.forEachIndexed { index, value ->
                        val h = size.height * (value.toFloat() / max).coerceIn(0f, 1f)
                        if (h > 0f) {
                            drawRoundRect(
                                color = if (index == highlightIndex) accent else dim,
                                topLeft = Offset(index * slot + (slot - barWidth) / 2f, size.height - h),
                                size = Size(barWidth, h),
                                cornerRadius = radius,
                            )
                        }
                    }
                }
                if (average != null && average > 0L) {
                    val y = size.height * (1f - (average.toFloat() / max).coerceIn(0f, 1f))
                    drawLine(
                        color = averageColor,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1.5.dp.toPx(),
                        pathEffect = dash,
                    )
                }
            }
            Text(
                text = gridLabel(max),
                style = labelStyle,
                color = iosValueColor(),
                modifier = Modifier.align(Alignment.TopEnd),
            )
            Text(
                text = gridLabel(max / 2),
                style = labelStyle,
                color = iosValueColor(),
                modifier = Modifier.align(Alignment.CenterEnd),
            )
            Text(
                text = "0",
                style = labelStyle,
                color = iosValueColor(),
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 40.dp, top = 4.dp),
        ) {
            labels.forEach { label ->
                Text(
                    text = label,
                    style = labelStyle,
                    color = iosValueColor(),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Visible,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** An app's launcher icon, or a grey placeholder while it loads. */
@Composable
fun IosAppIcon(
    icon: ImageBitmap?,
    modifier: Modifier = Modifier,
    size: Dp = IosSettingsDefaults.IconTileSize,
) {
    if (icon != null) {
        Image(bitmap = icon, contentDescription = null, modifier = modifier.size(size))
    } else {
        Box(
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(size * 0.225f))
                .background(iosFillColor()),
        )
    }
}

/** An app with its icon, a grey value and an optional thin usage bar ([fraction] of the top app). */
@Composable
fun IosAppValueRow(
    label: String,
    icon: ImageBitmap?,
    value: String,
    modifier: Modifier = Modifier,
    fraction: Float? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .addIfNotNull(onClick) { clickable(onClick = it) }
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        IosAppIcon(icon = icon)
        Spacer(modifier = Modifier.width(IosSettingsDefaults.LeadingGap))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = IosTextStyles.Body,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = value,
                    style = IosTextStyles.Subtitle.copy(fontSize = 15.sp, lineHeight = 20.sp),
                    color = iosValueColor(),
                    maxLines = 1,
                )
            }
            if (fraction != null) {
                Spacer(modifier = Modifier.height(5.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceIn(0.02f, 1f))
                        .height(5.dp)
                        .clip(CircleShape)
                        .background(iosAccentColor()),
                )
            }
        }
    }
}

class IosStorageSegment(val label: String, val bytes: Long, val color: Color)

/** The reference Storage's bar: one colored part per category over a grey track, plus a legend. */
@Composable
fun IosStorageBar(
    segments: List<IosStorageSegment>,
    total: Long,
    modifier: Modifier = Modifier,
) {
    val track = iosSliderTrackColor()
    val gap = iosCardColor()
    Column(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .clip(RoundedCornerShape(6.dp)),
        ) {
            drawRect(track)
            if (total > 0L) {
                var x = 0f
                segments.forEach { segment ->
                    val w = size.width * (segment.bytes.toFloat() / total).coerceIn(0f, 1f)
                    if (w > 0f) {
                        drawRect(segment.color, topLeft = Offset(x, 0f), size = Size(w, size.height))
                        x += w
                        drawLine(gap, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        segments.chunked(2).forEach { pair ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(vertical = 2.dp),
            ) {
                pair.forEach { segment ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(segment.color),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = segment.label,
                            style = IosTextStyles.Footnote,
                            color = iosHeaderColor(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

/** The reference Wi-Fi glyph: a dot and three arcs, the ones above [level] (0..4) dimmed. */
@Composable
fun IosWifiGlyph(
    level: Int,
    modifier: Modifier = Modifier,
    color: Color = iosLabelColor(),
) {
    val dim = color.copy(alpha = 0.22f)
    Canvas(modifier = modifier.size(width = 20.dp, height = 15.dp)) {
        val cx = size.width / 2f
        val stroke = size.height * 0.17f
        val bottom = size.height - stroke * 0.2f
        drawCircle(
            color = if (level >= 1) color else dim,
            radius = stroke * 0.95f,
            center = Offset(cx, bottom - stroke * 0.95f),
        )
        listOf(0.42f, 0.70f, 0.98f).forEachIndexed { index, f ->
            val r = size.height * f - stroke / 2f
            drawArc(
                color = if (level >= index + 2) color else dim,
                startAngle = 225f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(cx - r, bottom - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}

/** reference battery glyph: outline, fill to [level] (green charging, yellow Low Power, red at 20%). */
@Composable
fun IosBatteryGlyph(
    level: Int,
    charging: Boolean,
    lowPower: Boolean,
    modifier: Modifier = Modifier,
) {
    val outline = iosValueColor()
    val fill = when {
        lowPower -> IosColors.Yellow
        charging -> IosColors.Green
        level <= 20 -> IosColors.Red
        else -> iosLabelColor()
    }
    Canvas(modifier = modifier.size(width = 58.dp, height = 28.dp)) {
        val stroke = 2.dp.toPx()
        val nubWidth = size.width * 0.07f
        val bodyWidth = size.width - nubWidth - 1.5.dp.toPx()
        drawRoundRect(
            color = outline,
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = Size(bodyWidth - stroke, size.height - stroke),
            cornerRadius = CornerRadius(size.height * 0.28f),
            style = Stroke(width = stroke),
        )
        val inset = stroke * 2f
        val innerWidth = (bodyWidth - inset * 2f) * (level.coerceIn(0, 100) / 100f)
        if (innerWidth > 0f) {
            drawRoundRect(
                color = fill,
                topLeft = Offset(inset, inset),
                size = Size(innerWidth, size.height - inset * 2f),
                cornerRadius = CornerRadius(size.height * 0.16f),
            )
        }
        drawRoundRect(
            color = outline,
            topLeft = Offset(bodyWidth + 1.5.dp.toPx() - nubWidth * 0.2f, size.height * 0.33f),
            size = Size(nubWidth, size.height * 0.34f),
            cornerRadius = CornerRadius(nubWidth / 2f),
        )
    }
}

/** A small phone-shaped frame (wallpaper previews). */
@Composable
fun IosPhoneFrame(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .aspectRatio(9f / 19.5f)
            .clip(shape)
            .background(iosFillColor())
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) iosAccentColor() else iosSeparatorColor(),
                shape = shape,
            ),
        content = content,
    )
}
