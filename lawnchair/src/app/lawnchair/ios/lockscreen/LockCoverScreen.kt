package app.lawnchair.ios.lockscreen

import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.android.launcher3.R
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.math.min
import kotlinx.coroutines.launch

private val InterFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semi_bold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

private val CardShape = RoundedCornerShape(22.dp)
private val TextShadow = Shadow(color = Color.Black.copy(alpha = 0.22f), offset = Offset(0f, 1f), blurRadius = 8f)

/** A swipe up past this share of the screen height (or a fling) unlocks. */
private const val UNLOCK_DISTANCE_FRACTION = 0.18f
private const val UNLOCK_VELOCITY_DP = 900f

/** A swipe left past this share of the screen width opens the camera. */
private const val CAMERA_SWIPE_FRACTION = 0.33f

/** More app groups than this collapse into one "N Notifications" stack, like the reference design. */
private const val STACK_ALL_THRESHOLD = 3

/**
 * The reference design-style lock screen: a small padlock, the date, a huge bold time, notifications at
 * the bottom (frosted cards grouped per app, newest first), Now Playing, flashlight and camera
 * buttons and the home indicator. Swiping up anywhere outside the notification list moves the
 * content up with the finger and, past a threshold, asks Android to unlock.
 *
 * The wallpaper (also a live one) is the window's own background (windowShowWallpaper).
 * Android's status bar is hidden; LockCoverActivity draws an Orchard status row in its place, so
 * the content still starts below the (stable) status bar height.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LockCoverScreen(
    state: LockCoverState,
    actions: LockCoverActions,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val currentActions by rememberUpdatedState(actions)
    val offset = remember { Animatable(0f) }
    // Sideways travel of a swipe left (towards the camera).
    val side = remember { Animatable(0f) }
    var widthPx by remember { mutableFloatStateOf(1f) }
    var heightPx by remember { mutableFloatStateOf(1f) }
    val velocityTracker = remember { VelocityTracker() }

    // Back down when an unlock is abandoned (bouncer cancelled), snapped back after sleep.
    LaunchedEffect(state.resetGeneration) {
        offset.snapTo(0f)
        side.snapTo(0f)
    }
    LaunchedEffect(state.unlocking) {
        if (!state.unlocking) {
            offset.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow))
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged {
                heightPx = it.height.toFloat().coerceAtLeast(1f)
                widthPx = it.width.toFloat().coerceAtLeast(1f)
            }
            // Swipe left for the camera: the screen follows the finger and, past a third of the
            // way, the camera opens (in its lock screen mode while the phone is locked).
            .pointerInput(state.swipeCamera) {
                if (!state.swipeCamera) return@pointerInput
                detectHorizontalDragGestures(
                    onDragEnd = {
                        val far = side.value < -widthPx * CAMERA_SWIPE_FRACTION
                        scope.launch { side.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium)) }
                        if (far && !state.unlocking) currentActions.onOpenCamera()
                    },
                    onDragCancel = { scope.launch { side.animateTo(0f, spring()) } },
                    onHorizontalDrag = { change, dragAmount ->
                        if (!state.unlocking) {
                            change.consume()
                            val target = (side.value + dragAmount).coerceIn(-widthPx, 0f)
                            scope.launch { side.snapTo(target) }
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { currentActions.onShowHint(LockHint.SWIPE_UP) })
            }
            .pointerInput(Unit) {
                val unlockVelocity = UNLOCK_VELOCITY_DP.dp.toPx()
                detectVerticalDragGestures(
                    onDragStart = { velocityTracker.resetTracking() },
                    onDragEnd = {
                        val velocity = velocityTracker.calculateVelocity().y
                        val farEnough = offset.value < -heightPx * UNLOCK_DISTANCE_FRACTION
                        val flung = velocity < -unlockVelocity && offset.value < 0f
                        if (!state.unlocking && (farEnough || flung)) {
                            scope.launch { offset.animateTo(-heightPx * 0.55f, tween(durationMillis = 220)) }
                            currentActions.onUnlockRequest()
                        } else if (!state.unlocking) {
                            scope.launch { offset.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium)) }
                        }
                    },
                    onDragCancel = {
                        if (!state.unlocking) scope.launch { offset.animateTo(0f, spring()) }
                    },
                    onVerticalDrag = { change, dragAmount ->
                        if (!state.unlocking) {
                            change.consume()
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            val target = (offset.value + dragAmount).coerceIn(-heightPx, 0f)
                            scope.launch { offset.snapTo(target) }
                        }
                    },
                )
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = offset.value
                    translationX = side.value
                    alpha = (1f - (-offset.value / (heightPx * 0.4f)).coerceIn(0f, 1f)) *
                        (1f - (-side.value / (widthPx * 0.6f)).coerceIn(0f, 1f))
                }
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.20f),
                        0.32f to Color.Transparent,
                        0.62f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.30f),
                    ),
                )
                .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.statusBarsIgnoringVisibility)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(6.dp))
            LockGlyph(open = !state.locked)
            Spacer(modifier = Modifier.height(6.dp))
            DateLine(now = state.now)
            TimeLine(now = state.now)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                if (state.showNotifications) {
                    NotificationArea(
                        groups = state.groups,
                        now = state.now,
                        resetGeneration = state.resetGeneration,
                        onOpen = { currentActions.onOpenNotification(it) },
                    )
                }
            }
            state.media?.let { media ->
                MediaCard(
                    media = media,
                    actions = actions,
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
                )
            }
            BottomRow(
                state = state,
                actions = actions,
                modifier = Modifier.padding(start = 40.dp, end = 40.dp, top = 14.dp),
            )
            HomeIndicator(onUnlock = { currentActions.onUnlockRequest() })
        }
    }
}

@Composable
private fun LockGlyph(open: Boolean, modifier: Modifier = Modifier) {
    val progress by animateFloatAsState(
        targetValue = if (open) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessLow),
        label = "padlock",
    )
    val description = stringResource(id = if (open) R.string.ios_lock_unlocked else R.string.ios_lock_locked)
    Canvas(
        modifier = modifier
            .size(width = 17.dp, height = 23.dp)
            .semantics { contentDescription = description },
    ) {
        val w = size.width
        val h = size.height
        val bodyHeight = h * 0.5f
        val bodyTop = h - bodyHeight
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(0f, bodyTop),
            size = Size(w, bodyHeight),
            cornerRadius = CornerRadius(w * 0.2f),
        )
        // Shackle: lifts and frees its left leg when unlocked (the right leg stays in the body).
        val stroke = w * 0.17f
        val left = w * 0.2f + stroke / 2f
        val right = w * 0.8f - stroke / 2f
        val radius = (right - left) / 2f
        val lift = h * 0.1f * progress
        val arcCenterY = bodyTop - h * 0.18f - lift
        val leftBottom = bodyTop + stroke - (stroke + h * 0.12f) * progress
        val path = Path().apply {
            moveTo(left, leftBottom)
            lineTo(left, arcCenterY)
            arcTo(
                rect = Rect(left, arcCenterY - radius, right, arcCenterY + radius),
                startAngleDegrees = 180f,
                sweepAngleDegrees = 180f,
                forceMoveTo = false,
            )
            lineTo(right, bodyTop + stroke)
        }
        drawPath(path, color = Color.White, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun DateLine(now: Long, modifier: Modifier = Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    val pattern = remember(locale) { DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM") }
    val text = remember(pattern, now / DateUtils.MINUTE_IN_MILLIS) { SimpleDateFormat(pattern, locale).format(Date(now)) }
    Text(
        text = text,
        modifier = modifier.padding(horizontal = 24.dp),
        style = TextStyle(
            fontFamily = InterFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            color = Color.White.copy(alpha = 0.92f),
            shadow = TextShadow,
            textAlign = TextAlign.Center,
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun TimeLine(now: Long, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val locale = configuration.locales[0]
    // The reference design: no AM/PM, no leading zero in 12-hour time.
    val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm"
    val text = remember(now / DateUtils.MINUTE_IN_MILLIS, locale, pattern) {
        SimpleDateFormat(pattern, locale).format(Date(now))
    }
    // Sized in dp, not sp: like the reference design, the clock doesn't follow the font size, so large text
    // settings never push it off screen.
    val clockDp = min(96f, configuration.screenWidthDp * 0.3f)
    val fontSize = with(LocalDensity.current) { clockDp.dp.toSp() }
    Text(
        text = text,
        modifier = modifier,
        style = TextStyle(
            fontFamily = InterFamily,
            fontWeight = FontWeight.Bold,
            fontSize = fontSize,
            lineHeight = fontSize * 1.08f,
            letterSpacing = (-0.03).em,
            color = Color.White,
            shadow = TextShadow,
            textAlign = TextAlign.Center,
        ),
        maxLines = 1,
    )
}

@Immutable
private data class LockCardColors(val background: Color, val primary: Color, val secondary: Color)

@Composable
private fun lockCardColors(): LockCardColors = if (isSystemInDarkTheme()) {
    LockCardColors(
        background = Color(0xFF1C1C1E).copy(alpha = 0.72f),
        primary = Color.White,
        secondary = Color.White.copy(alpha = 0.6f),
    )
} else {
    LockCardColors(
        background = Color(0xFFF2F2F7).copy(alpha = 0.80f),
        primary = Color.Black,
        secondary = Color(0xFF3C3C43).copy(alpha = 0.72f),
    )
}

@Composable
private fun NotificationArea(
    groups: List<LockNotificationGroup>,
    now: Long,
    resetGeneration: Int,
    onOpen: (LockNotification) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (groups.isEmpty()) return
    var expandedAll by remember(resetGeneration) { mutableStateOf(false) }
    var expandedGroups by remember(resetGeneration) { mutableStateOf(emptySet<String>()) }
    val total = groups.sumOf { it.items.size }

    if (!expandedAll && groups.size > STACK_ALL_THRESHOLD) {
        // Many apps: one stack of everything, "N Notifications" under it. Tap to expand.
        Column(
            modifier = modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StackedCard(
                group = groups.first(),
                now = now,
                layers = 2,
                moreCount = 0,
                onClick = { expandedAll = true },
            )
            Text(
                text = quantityString(R.plurals.ios_lock_notification_count, total),
                modifier = Modifier
                    .padding(top = 6.dp)
                    .clip(CircleShape)
                    .clickable { expandedAll = true }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                style = TextStyle(
                    fontFamily = InterFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = Color.White,
                    shadow = TextShadow,
                ),
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
    ) {
        if (expandedAll) {
            item(key = "show_less_all") {
                ShowLessPill(onClick = { expandedAll = false; expandedGroups = emptySet() })
            }
        }
        items(groups, key = { it.id }) { group ->
            val expanded = group.items.size == 1 || group.id in expandedGroups
            if (expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (group.items.size > 1) {
                        ShowLessPill(onClick = { expandedGroups = expandedGroups - group.id })
                    }
                    group.items.forEach { item ->
                        NotificationCard(
                            item = item,
                            icon = group.icon,
                            now = now,
                            moreCount = 0,
                            onClick = { onOpen(item) },
                        )
                    }
                }
            } else {
                StackedCard(
                    group = group,
                    now = now,
                    layers = min(group.items.size - 1, 2),
                    moreCount = group.items.size - 1,
                    onClick = { expandedGroups = expandedGroups + group.id },
                )
            }
        }
    }
}

@Composable
private fun ShowLessPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = lockCardColors()
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Text(
            text = stringResource(id = R.string.ios_lock_show_less),
            modifier = Modifier
                .clip(CircleShape)
                .background(colors.background)
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            style = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = colors.primary),
        )
    }
}

/** The newest card of a group with [layers] plates peeking out underneath, like a reference stack. */
@Composable
private fun StackedCard(
    group: LockNotificationGroup,
    now: Long,
    layers: Int,
    moreCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = lockCardColors()
    Box(modifier = modifier.padding(bottom = (7 * layers).dp)) {
        if (layers >= 2) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .padding(horizontal = 22.dp)
                    .offset(y = 14.dp)
                    .clip(CardShape)
                    .background(colors.background.copy(alpha = colors.background.alpha * 0.55f)),
            )
        }
        if (layers >= 1) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .padding(horizontal = 11.dp)
                    .offset(y = 7.dp)
                    .clip(CardShape)
                    .background(colors.background.copy(alpha = colors.background.alpha * 0.8f)),
            )
        }
        NotificationCard(
            item = group.newest,
            icon = group.icon,
            now = now,
            moreCount = moreCount,
            onClick = onClick,
        )
    }
}

@Composable
private fun NotificationCard(
    item: LockNotification,
    icon: ImageBitmap?,
    now: Long,
    moreCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = lockCardColors()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(colors.background)
            .clickable(onClickLabel = stringResource(id = R.string.ios_lock_open_notification), onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        AppIcon(icon = icon, modifier = Modifier.size(38.dp))
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.title,
                    modifier = Modifier.weight(1f),
                    style = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = colors.primary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = relativeTime(item.postTime, now),
                    style = TextStyle(fontFamily = InterFamily, fontSize = 13.sp, color = colors.secondary),
                    maxLines = 1,
                )
            }
            if (item.text.isNotEmpty()) {
                Text(
                    text = item.text,
                    style = TextStyle(fontFamily = InterFamily, fontSize = 15.sp, color = colors.primary),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (moreCount > 0) {
                Text(
                    text = quantityString(R.plurals.ios_lock_notification_more, moreCount),
                    modifier = Modifier.padding(top = 2.dp),
                    style = TextStyle(fontFamily = InterFamily, fontSize = 13.sp, color = colors.secondary),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun AppIcon(icon: ImageBitmap?, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(percent = 23)
    if (icon != null) {
        Image(bitmap = icon, contentDescription = null, modifier = modifier.clip(shape), contentScale = ContentScale.Crop)
    } else {
        Box(modifier = modifier.clip(shape).background(Color.Gray.copy(alpha = 0.5f)))
    }
}

@Composable
private fun MediaCard(media: LockMedia, actions: LockCoverActions, modifier: Modifier = Modifier) {
    val colors = lockCardColors()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(colors.background)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val artShape = RoundedCornerShape(8.dp)
            if (media.art != null) {
                Image(
                    bitmap = media.art,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp).clip(artShape),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(
                    modifier = Modifier.size(48.dp).clip(artShape).background(colors.secondary.copy(alpha = 0.25f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(imageVector = Icons.Rounded.MusicNote, contentDescription = null, tint = colors.primary)
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = media.title,
                    style = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = colors.primary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (media.artist.isNotEmpty()) {
                    Text(
                        text = media.artist,
                        style = TextStyle(fontFamily = InterFamily, fontSize = 15.sp, color = colors.secondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MediaButton(Icons.Rounded.SkipPrevious, stringResource(id = R.string.ios_lock_media_previous), colors.primary, actions::onMediaPrevious)
            MediaButton(
                image = if (media.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                description = stringResource(id = if (media.playing) R.string.ios_lock_media_pause else R.string.ios_lock_media_play),
                tint = colors.primary,
                onClick = actions::onMediaPlayPause,
                iconSize = 38,
            )
            MediaButton(Icons.Rounded.SkipNext, stringResource(id = R.string.ios_lock_media_next), colors.primary, actions::onMediaNext)
        }
    }
}

@Composable
private fun MediaButton(
    image: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Int = 30,
) {
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = description; role = Role.Button },
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = image, contentDescription = null, tint = tint, modifier = Modifier.size(iconSize.dp))
    }
}

@Composable
private fun BottomRow(state: LockCoverState, actions: LockCoverActions, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().height(50.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val showButtons = state.showQuickActions
        if (showButtons && state.torchAvailable) {
            RoundLockButton(
                image = Icons.Rounded.FlashlightOn,
                description = stringResource(id = R.string.ios_lock_flashlight),
                active = state.torchOn,
                onActivate = actions::onToggleFlashlight,
                onTap = { actions.onShowHint(LockHint.FLASHLIGHT) },
            )
        } else {
            Spacer(modifier = Modifier.size(50.dp))
        }
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
            HintText(hint = state.hint)
        }
        if (showButtons) {
            RoundLockButton(
                image = Icons.Rounded.PhotoCamera,
                description = stringResource(id = R.string.ios_lock_camera),
                active = false,
                onActivate = actions::onOpenCamera,
                onTap = { actions.onShowHint(LockHint.CAMERA) },
            )
        } else {
            Spacer(modifier = Modifier.size(50.dp))
        }
    }
}

@Composable
private fun HintText(hint: LockHint?, modifier: Modifier = Modifier) {
    // Keep the last text while it fades out (a plain cache, not state).
    val last = remember { arrayOf(LockHint.SWIPE_UP) }
    if (hint != null) last[0] = hint
    val shown = hint ?: last[0]
    AnimatedVisibility(visible = hint != null, modifier = modifier, enter = fadeIn(), exit = fadeOut()) {
        Text(
            text = stringResource(
                id = when (shown) {
                    LockHint.SWIPE_UP -> R.string.ios_lock_swipe_hint
                    LockHint.FLASHLIGHT -> R.string.ios_lock_flashlight_hint
                    LockHint.CAMERA -> R.string.ios_lock_camera_hint
                },
            ),
            modifier = Modifier.padding(horizontal = 8.dp),
            style = TextStyle(
                fontFamily = InterFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                color = Color.White.copy(alpha = 0.9f),
                shadow = TextShadow,
                textAlign = TextAlign.Center,
            ),
            maxLines = 2,
        )
    }
}

/**
 * reference flashlight / camera button: touch and hold (with a haptic) to activate, it swells while
 * pressed. A plain tap only shows a hint. TalkBack's double tap activates directly.
 */
@Composable
private fun RoundLockButton(
    image: ImageVector,
    description: String,
    active: Boolean,
    onActivate: () -> Unit,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val currentOnActivate by rememberUpdatedState(onActivate)
    val currentOnTap by rememberUpdatedState(onTap)
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) 1.2f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "lockButtonScale",
    )
    Box(
        modifier = modifier
            .size(50.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(if (active) Color.White else Color.Black.copy(alpha = 0.32f))
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick {
                    currentOnActivate()
                    true
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = { currentOnTap() },
                    onLongPress = {
                        view.performHapticFeedback(
                            HapticFeedbackConstants.LONG_PRESS,
                            HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING,
                        )
                        currentOnActivate()
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = image,
            contentDescription = null,
            tint = if (active) Color.Black else Color.White,
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * The home indicator bar. Swiping up is the way to unlock; for TalkBack and Switch Access it is
 * also an "Unlock" button (a plain tap does nothing, as in the reference design).
 */
@Composable
private fun HomeIndicator(onUnlock: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(id = R.string.ios_lock_unlock)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(30.dp)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick {
                    onUnlock()
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = 134.dp, height = 5.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

@Composable
private fun relativeTime(time: Long, now: Long): String {
    val minutes = ((now - time) / DateUtils.MINUTE_IN_MILLIS).coerceAtLeast(0L)
    return when {
        minutes < 1 -> stringResource(id = R.string.ios_lock_time_now)
        minutes < 60 -> stringResource(id = R.string.ios_lock_time_minutes, minutes.toInt())
        minutes < 24 * 60 -> stringResource(id = R.string.ios_lock_time_hours, (minutes / 60).toInt())
        else -> DateUtils.formatDateTime(
            LocalContext.current,
            time,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR,
        )
    }
}

@Composable
private fun quantityString(id: Int, count: Int): String {
    val resources = LocalContext.current.resources
    // Keyed on the configuration so a locale change re-reads it.
    val configuration = LocalConfiguration.current
    return remember(configuration, id, count) { resources.getQuantityString(id, count, count) }
}
