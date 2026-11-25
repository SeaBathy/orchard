package app.lawnchair.ui.preferences.destinations

import android.Manifest
import android.app.WallpaperManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.WorkerThread
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lawnchair.ios.IosWallpaper
import app.lawnchair.ios.settings.IosActionRow
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosPhoneFrame
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.findIosActivity
import app.lawnchair.ios.settings.iosHeaderColor
import app.lawnchair.ios.settings.iosToast
import app.lawnchair.ios.settings.openSystemLink
import app.lawnchair.ios.settings.rememberSystemLinks
import app.lawnchair.ios.wallpaper.OrchardPalette
import app.lawnchair.ios.wallpaper.OrchardWallpaperRenderer
import app.lawnchair.ios.wallpaper.OrchardWallpapers
import app.lawnchair.ios.wallpaper.WallpaperMaterial
import com.android.launcher3.R
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Wallpaper, in Orchard: a Lock Screen / Home Screen preview, "Choose a Photo…" through Android's
 * photo picker (no storage permission) set on the Lock Screen, Home Screen or both with
 * WallpaperManager (SET_WALLPAPER, a normal permission), and Orchard's dynamic wallpaper
 * palettes. Other wallpaper apps stay one row away.
 */
@Composable
fun WallpaperPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val links = rememberSystemLinks()
    val scope = rememberCoroutineScope()
    var palette by remember { mutableStateOf(OrchardWallpapers.palette(context)) }
    var liveActive by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf<WallpaperLook?>(null) }
    var reload by remember { mutableStateOf(0) }
    LifecycleResumeEffect(Unit) {
        reload++
        onPauseOrDispose { }
    }
    LaunchedEffect(reload, palette) {
        liveActive = OrchardWallpapers.isLiveWallpaperActive(context)
        current = withContext(Dispatchers.Default) { currentLook(context, palette, liveActive) }
    }

    var pickedUri by rememberSaveable { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf<ImageBitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(pickedUri) {
        picked = pickedUri?.let { uri -> withContext(Dispatchers.IO) { decodePreview(context, Uri.parse(uri), PREVIEW_MAX_PX) } }
        if (pickedUri != null && picked == null) {
            iosToast(context, R.string.ios_set_wallpaper_cant_open)
            pickedUri = null
        }
    }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) pickedUri = uri.toString()
    }
    val apply: (Int) -> Unit = { which ->
        val uri = pickedUri?.let(Uri::parse)
        if (uri != null && !busy) {
            busy = true
            scope.launch {
                val ok = withContext(Dispatchers.IO) { setPhotoWallpaper(context, uri, which) }
                busy = false
                if (ok) {
                    runCatching { WallpaperMaterial.refresh() }
                    iosToast(context, R.string.ios_set_wallpaper_done)
                    pickedUri = null
                    reload++
                } else {
                    iosToast(context, R.string.ios_wallpaper_set_failed)
                }
            }
        }
    }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_wallpaper),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        PreferenceGroup(
            description = stringResource(
                id = if (pickedUri != null) R.string.ios_set_wallpaper_set_footer else R.string.ios_set_wallpaper_photo_footer,
            ),
        ) {
            WallpaperPreviewPair(look = picked?.let { WallpaperLook.Image(it) } ?: current)
            if (pickedUri != null) {
                IosActionRow(
                    text = stringResource(id = R.string.ios_set_wallpaper_set_lock),
                    enabled = !busy && picked != null,
                    onClick = { apply(WallpaperManager.FLAG_LOCK) },
                )
                IosActionRow(
                    text = stringResource(id = R.string.ios_set_wallpaper_set_home),
                    enabled = !busy && picked != null,
                    onClick = { apply(WallpaperManager.FLAG_SYSTEM) },
                )
                IosActionRow(
                    text = stringResource(id = R.string.ios_set_wallpaper_set_both),
                    enabled = !busy && picked != null,
                    onClick = { apply(WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK) },
                )
                IosActionRow(
                    text = stringResource(id = R.string.ios_set_wallpaper_cancel),
                    enabled = !busy,
                    destructive = true,
                    onClick = { pickedUri = null },
                )
            } else {
                IosActionRow(
                    text = stringResource(id = R.string.ios_set_wallpaper_choose_photo),
                    onClick = {
                        val launched = runCatching {
                            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }.isSuccess
                        if (!launched) iosToast(context, R.string.ios_hub_not_available)
                    },
                )
            }
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_set_wallpaper_dynamic),
            description = stringResource(
                id = if (liveActive) R.string.ios_set_wallpaper_dynamic_footer_on else R.string.ios_set_wallpaper_dynamic_footer,
            ),
        ) {
            PaletteRow(
                selected = palette.takeIf { liveActive || current is WallpaperLook.Palette },
                onSelect = { option ->
                    OrchardWallpapers.setPalette(context, option)
                    palette = option
                },
            )
            if (!liveActive) {
                IosActionRow(
                    text = stringResource(id = R.string.ios_hub_wallpaper_use_dynamic),
                    onClick = {
                        val activity = context.findIosActivity()
                        val started = activity != null && OrchardWallpapers.launchLivePicker(activity)
                        if (!started) {
                            scope.launch {
                                val ok = withContext(Dispatchers.Default) { setStaticPalette(context, palette) }
                                if (ok) {
                                    runCatching { WallpaperMaterial.refresh() }
                                    reload++
                                } else {
                                    iosToast(context, R.string.ios_wallpaper_set_failed)
                                }
                            }
                        }
                    },
                )
            }
        }

        if (links.isAvailable(SystemLink.WALLPAPER)) {
            PreferenceGroup(
                description = stringResource(id = R.string.ios_set_wallpaper_other_footer),
            ) {
                IosHubRow(
                    title = stringResource(id = R.string.ios_set_wallpaper_other),
                    onClick = { openSystemLink(context, SystemLink.WALLPAPER) },
                )
            }
        }
    }
}

private const val PREVIEW_MAX_PX = 900

/** What the preview shows: a picture, Orchard's palette, or (unreadable wallpaper) its colors. */
private sealed interface WallpaperLook {
    class Image(val bitmap: ImageBitmap) : WallpaperLook
    class Palette(val bitmap: ImageBitmap) : WallpaperLook
    class Colors(val colors: List<Color>) : WallpaperLook
}

@WorkerThread
private fun currentLook(context: Context, palette: OrchardPalette, liveActive: Boolean): WallpaperLook? {
    val manager = runCatching { WallpaperManager.getInstance(context) }.getOrNull() ?: return null
    val source = runCatching { OrchardWallpapers.currentSource(context) }.getOrDefault(OrchardWallpapers.Source.NONE)
    if (liveActive || source != OrchardWallpapers.Source.NONE) {
        val dark = OrchardWallpapers.isSystemDark(context)
        return renderPalette(palette, dark, 270, 585)?.let { WallpaperLook.Palette(it) }
    }
    // Reading the picture itself needs all-files access on Android 13+ (or storage on older).
    if (manager.wallpaperInfo == null && canReadWallpaper(context)) {
        @Suppress("MissingPermission")
        val drawable = runCatching { manager.drawable }.getOrNull()
        val bitmap = (drawable as? BitmapDrawable)?.bitmap
        if (bitmap != null) return WallpaperLook.Image(scaleDown(bitmap, PREVIEW_MAX_PX).asImageBitmap())
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        val colors = runCatching { manager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM) }.getOrNull()
        if (colors != null) {
            val list = listOfNotNull(colors.primaryColor, colors.secondaryColor, colors.tertiaryColor)
                .map { Color(it.toArgb()) }
            if (list.isNotEmpty()) return WallpaperLook.Colors(if (list.size == 1) list + list else list)
        }
    }
    return null
}

private fun canReadWallpaper(context: Context): Boolean = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager() -> true
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ->
        context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    else -> false
}

private fun renderPalette(palette: OrchardPalette, dark: Boolean, width: Int, height: Int): ImageBitmap? = runCatching {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    OrchardWallpaperRenderer().draw(Canvas(bitmap), width, height, palette.scene(dark))
    bitmap.asImageBitmap()
}.getOrNull()

private fun scaleDown(bitmap: Bitmap, maxPx: Int): Bitmap {
    val longest = max(bitmap.width, bitmap.height)
    if (longest <= maxPx) return bitmap
    val scale = maxPx.toFloat() / longest
    return Bitmap.createScaledBitmap(
        bitmap,
        (bitmap.width * scale).toInt().coerceAtLeast(1),
        (bitmap.height * scale).toInt().coerceAtLeast(1),
        true,
    )
}

@WorkerThread
private fun decodePreview(context: Context, uri: Uri, maxPx: Int): ImageBitmap? = runCatching {
    val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val longest = max(info.size.width, info.size.height)
            if (longest > maxPx) {
                val scale = maxPx.toFloat() / longest
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }
    bitmap?.asImageBitmap()
}.getOrNull()

/** Sets the picked photo; the system crops it to the screen. Blocking. */
@WorkerThread
private fun setPhotoWallpaper(context: Context, uri: Uri, which: Int): Boolean = runCatching {
    val manager = WallpaperManager.getInstance(context)
    val id = context.contentResolver.openInputStream(uri)?.use { stream ->
        manager.setStream(stream, null, true, which)
    } ?: 0
    id != 0
}.getOrDefault(false)

/** No live wallpaper support: the palette's resting frame as a picture, Home and Lock Screen. */
@WorkerThread
private fun setStaticPalette(context: Context, palette: OrchardPalette): Boolean = runCatching {
    val metrics = context.resources.displayMetrics
    val width = minOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1)
    val height = maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1)
    val dark = OrchardWallpapers.isSystemDark(context)
    val bitmap = IosWallpaper.render(width, height, dark, palette)
    try {
        val manager = WallpaperManager.getInstance(context)
        val id = manager.setBitmap(bitmap, null, true, WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)
        if (id > 0) {
            val stored = runCatching { manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM) }.getOrDefault(id).takeIf { it > 0 } ?: id
            OrchardWallpapers.recordStaticWallpaper(context, stored, palette, dark, bitmap.width, bitmap.height)
        }
        id > 0
    } finally {
        bitmap.recycle()
    }
}.getOrDefault(false)

/** Lock Screen and Home Screen side by side, like the reference design's wallpaper pair. */
@Composable
private fun WallpaperPreviewPair(look: WallpaperLook?) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 18.dp),
    ) {
        PreviewPhone(look = look, label = stringResource(id = R.string.ios_set_wallpaper_lock), lockScreen = true)
        PreviewPhone(look = look, label = stringResource(id = R.string.ios_set_wallpaper_home), lockScreen = false)
    }
}

@Composable
private fun PreviewPhone(
    look: WallpaperLook?,
    label: String,
    lockScreen: Boolean,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IosPhoneFrame(modifier = Modifier.width(118.dp)) {
            when (look) {
                is WallpaperLook.Image -> Image(
                    bitmap = look.bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                is WallpaperLook.Palette -> Image(
                    bitmap = look.bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                is WallpaperLook.Colors -> Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.verticalGradient(look.colors)),
                )
                null -> Unit
            }
            if (lockScreen) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 22.dp),
                ) {
                    Text(
                        text = "9:41",
                        style = IosTextStyles.LargeTitle.copy(fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                MiniIconGrid()
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = label,
            style = IosTextStyles.Footnote,
            color = iosHeaderColor(),
        )
    }
}

@Composable
private fun MiniIconGrid() {
    Column(
        verticalArrangement = Arrangement.spacedBy(9.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 11.dp, end = 11.dp, top = 26.dp),
    ) {
        repeat(4) {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                repeat(4) {
                    Box(
                        modifier = Modifier
                            .width(18.dp)
                            .height(18.dp)
                            .background(Color.White.copy(alpha = 0.55f), androidx.compose.foundation.shape.RoundedCornerShape(5.dp)),
                    )
                }
            }
        }
    }
}

/** Orchard's palettes as small phone thumbnails; the chosen one has a blue outline. */
@Composable
private fun PaletteRow(
    selected: OrchardPalette?,
    onSelect: (OrchardPalette) -> Unit,
) {
    val dark = OrchardWallpapers.isSystemDark(LocalContext.current)
    var thumbnails by remember { mutableStateOf<Map<OrchardPalette, ImageBitmap>>(emptyMap()) }
    LaunchedEffect(dark) {
        thumbnails = withContext(Dispatchers.Default) {
            OrchardPalette.entries.mapNotNull { p -> renderPalette(p, dark, 120, 260)?.let { p to it } }.toMap()
        }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        OrchardPalette.entries.forEach { option ->
            val isSelected = option == selected
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .clickable(interactionSource = null, indication = null, role = Role.RadioButton) { onSelect(option) }
                    .semantics(mergeDescendants = true) { this.selected = isSelected },
            ) {
                IosPhoneFrame(modifier = Modifier.width(62.dp), selected = isSelected) {
                    thumbnails[option]?.let {
                        Image(
                            bitmap = it,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(id = option.labelRes),
                    style = IosTextStyles.Footnote.copy(fontSize = 12.sp, lineHeight = 15.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(76.dp),
                )
            }
        }
    }
}
