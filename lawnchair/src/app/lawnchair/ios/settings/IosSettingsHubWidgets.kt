package app.lawnchair.ios.settings

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.util.addIfNotNull
import com.android.launcher3.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A row of the Orchard Settings hub: optional leading [icon] (usually an [IosIconTile]), the
 * title, an optional grey [subtitle], an optional grey trailing [value] and a chevron.
 *
 * When [isSelected] (two-pane layout) the row is highlighted in blue like the iPad sidebar.
 * A row without [onClick] is informational (not clickable, no chevron). [endWidget] (e.g. a
 * switch showing a state) goes before the chevron.
 */
@Composable
fun IosHubRow(
    title: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
    value: String? = null,
    subtitle: String? = null,
    isSelected: Boolean = false,
    showChevron: Boolean = onClick != null,
    endWidget: (@Composable () -> Unit)? = null,
) {
    PreferenceTemplate(
        modifier = modifier
            .background(if (isSelected) iosAccentColor() else Color.Transparent)
            .addIfNotNull(onClick) { clickable(onClick = it) },
        verticalPadding = if (icon != null) 7.5.dp else IosSettingsDefaults.RowVerticalPadding,
        title = {
            Text(
                text = title,
                color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        description = {
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = if (isSelected) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        startWidget = icon,
        value = if (isSelected) null else value,
        endWidget = endWidget,
        showChevron = showChevron && !isSelected,
    )
}

/** A Material glyph in white on the reference design-colored rounded square. */
@Composable
fun IosVectorTile(
    image: ImageVector,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = IosSettingsDefaults.IconTileSize,
) {
    IosIconTile(
        painter = rememberVectorPainter(image),
        color = color,
        modifier = modifier,
        size = size,
    )
}

/**
 * The header card at the top of the hub, like the Apple Account card in Orchard Settings: a grey
 * avatar, the device name and a "Phone, Android 15" style subtitle.
 */
@Composable
fun IosDeviceHeaderCard(
    name: String,
    subtitle: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.padding(horizontal = IosSettingsDefaults.CardHorizontalMargin),
        shape = IosSettingsDefaults.CardShape,
        color = iosCardColor(),
    ) {
        PreferenceTemplate(
            modifier = Modifier.addIfNotNull(onClick) { clickable(onClick = it) },
            verticalPadding = 10.dp,
            title = {
                Text(
                    text = name,
                    style = IosTextStyles.Body.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            description = {
                Text(
                    text = subtitle,
                    style = IosTextStyles.Footnote,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            startWidget = { IosAvatar(size = 58.dp) },
            showChevron = onClick != null,
        )
    }
}

/** The reference design's default account picture: a white silhouette on a grey gradient circle. */
@Composable
fun IosAvatar(
    modifier: Modifier = Modifier,
    size: Dp = 58.dp,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(Color(0xFFA9AEB8), Color(0xFF858B96)))),
    ) {
        Icon(
            imageVector = Icons.Rounded.Person,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(size * 0.72f),
        )
    }
}

/**
 * The launcher's own app icon (Orchard) as a reference rounded square. The icon is read at runtime
 * so it always matches the installed launcher icon; adaptive icons are drawn full-bleed.
 */
@Composable
fun IosOwnAppIcon(
    modifier: Modifier = Modifier,
    size: Dp = IosSettingsDefaults.IconTileSize,
) {
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(1)
    val bitmap = remember(sizePx) {
        runCatching {
            renderIconFullBleed(context.packageManager.getApplicationIcon(context.applicationInfo), sizePx)
                .asImageBitmap()
        }.getOrNull()
    }
    val cornerRadius = size * (IosSettingsDefaults.IconTileCornerRadius / IosSettingsDefaults.IconTileSize)
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(iosFillColor()),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = Modifier.size(size),
            )
        }
    }
}

private fun renderIconFullBleed(drawable: Drawable, size: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    if (drawable is AdaptiveIconDrawable) {
        // Adaptive icon layers are 108dp of which the middle 72dp is the visible icon, so draw
        // them 1.5x larger, centered, to fill the square edge to edge.
        val inset = size / 4
        listOfNotNull(drawable.background, drawable.foreground).forEach { layer ->
            layer.setBounds(-inset, -inset, size + inset, size + inset)
            layer.draw(canvas)
        }
    } else {
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
    }
    return bitmap
}

/**
 * Orchard search field shown under the large title: a rounded grey field with a magnifier,
 * a clear button while there is text and a blue "Cancel" button while it's in use.
 */
@Composable
fun IosSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = stringResource(id = R.string.ios_hub_search_hint),
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    val cancelInteractionSource = remember { MutableInteractionSource() }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = IosSettingsDefaults.CardHorizontalMargin, vertical = 6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .height(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iosFillColor())
                .padding(start = 8.dp, end = 4.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = iosValueColor(),
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.weight(1f),
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = IosTextStyles.Body,
                        color = iosValueColor(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = IosTextStyles.Body.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(iosAccentColor()),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            if (query.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.Cancel,
                    contentDescription = stringResource(id = R.string.ios_hub_search_clear),
                    tint = iosValueColor(),
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable { onQueryChange("") }
                        .padding(6.dp),
                )
            }
        }
        AnimatedVisibility(visible = focused || query.isNotEmpty()) {
            Text(
                text = stringResource(id = R.string.ios_hub_search_cancel),
                style = IosTextStyles.Body,
                color = iosAccentColor(),
                maxLines = 1,
                modifier = Modifier
                    .clickable(
                        interactionSource = cancelInteractionSource,
                        indication = null,
                        role = Role.Button,
                    ) {
                        onQueryChange("")
                        focusManager.clearFocus()
                        keyboardController?.hide()
                    }
                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
            )
        }
    }
}

/** The "No Results for …" message shown when a search matches nothing. */
@Composable
fun IosNoSearchResults(
    query: String,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 32.dp, end = 32.dp, top = 72.dp),
    ) {
        Text(
            text = stringResource(id = R.string.ios_hub_search_no_results, query.trim()),
            style = IosTextStyles.Body.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(id = R.string.ios_hub_search_no_results_hint),
            style = IosTextStyles.Subtitle,
            color = iosValueColor(),
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * The resolved system settings links. Resolved synchronously the first time (then cached for the
 * process) and re-checked in the background whenever the screen resumes, so rows appear or
 * disappear when e.g. Digital Wellbeing is installed or removed.
 */
@Composable
fun rememberSystemLinks(): SystemLinks {
    val context = LocalContext.current
    var links by remember { mutableStateOf(SystemLinks.cachedOrResolve(context)) }
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(Unit) {
        val job = if (SystemClock.elapsedRealtime() - links.resolvedAt > RESOLVE_STALE_MS) {
            scope.launch {
                val fresh = withContext(Dispatchers.Default) { SystemLinks.resolve(context) }
                if (fresh.signature != links.signature) links = fresh
            }
        } else {
            null
        }
        onPauseOrDispose { job?.cancel() }
    }
    return links
}

private const val RESOLVE_STALE_MS = 2_000L

/**
 * Airplane Mode / Wi-Fi / Bluetooth / Focus / battery states, refreshed when the screen resumes
 * and kept live while it's shown (e.g. when toggled from Quick Settings, which doesn't pause the
 * activity).
 */
@Composable
fun rememberHubStatus(): HubStatus {
    val context = LocalContext.current
    var status by remember { mutableStateOf(HubStatus.read(context)) }
    LifecycleResumeEffect(Unit) {
        status = HubStatus.read(context)
        val handler = Handler(Looper.getMainLooper())
        val refresh = Runnable { status = HubStatus.read(context) }
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                refresh.run()
                // Radios report their final state a moment after the setting flips.
                handler.removeCallbacks(refresh)
                handler.postDelayed(refresh, 1_000L)
            }
        }
        val resolver = context.contentResolver
        HubStatus.observedUris.forEach { uri ->
            runCatching { resolver.registerContentObserver(uri, false, observer) }
        }
        // Battery level, Do Not Disturb and the Wi-Fi connection change without a setting.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                handler.removeCallbacks(refresh)
                handler.post(refresh)
            }
        }
        val filter = IntentFilter().apply { HubStatus.observedActions.forEach { addAction(it) } }
        val registered = runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        onPauseOrDispose {
            handler.removeCallbacks(refresh)
            runCatching { resolver.unregisterContentObserver(observer) }
            if (registered) runCatching { context.unregisterReceiver(receiver) }
        }
    }
    return status
}

/** Control Center permissions, refreshed whenever the screen resumes. */
@Composable
fun rememberControlCenterAccess(): ControlCenterAccess {
    val context = LocalContext.current
    var access by remember { mutableStateOf(ControlCenterAccess.read(context)) }
    LifecycleResumeEffect(Unit) {
        access = ControlCenterAccess.read(context)
        onPauseOrDispose { }
    }
    return access
}

/** Whether Developer Options are turned on, refreshed whenever the screen resumes. */
@Composable
fun rememberDeveloperOptionsEnabled(): Boolean {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(DeviceIdentity.isDeveloperOptionsEnabled(context)) }
    LifecycleResumeEffect(Unit) {
        enabled = DeviceIdentity.isDeveloperOptionsEnabled(context)
        onPauseOrDispose { }
    }
    return enabled
}

/** "Phone, Android 15" / "Tablet, Android 15". */
fun deviceSubtitle(context: Context): String = context.getString(
    if (DeviceIdentity.isTablet(context)) R.string.ios_hub_device_tablet else R.string.ios_hub_device_phone,
    android.os.Build.VERSION.RELEASE,
)
