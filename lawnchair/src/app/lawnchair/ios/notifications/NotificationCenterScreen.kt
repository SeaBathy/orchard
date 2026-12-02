package app.lawnchair.ios.notifications

import android.content.Context
import android.os.UserHandle
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.Indication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import app.lawnchair.ios.bottomEdgeCloseDrag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lawnchair.ios.IosHaptics
import app.lawnchair.ios.LocalPanelInsets
import app.lawnchair.ios.settings.IosHighlightIndication
import app.lawnchair.ui.theme.InterFontFamily
import com.android.launcher3.R
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The reference Notification Center over a dimmed, heavily blurred home screen: white clock and headers,
// frosted cards in the light or dark material depending on the system theme.
private const val DIM_ALPHA = 0.18f

/** Collapsed card body lines (the reference design shows up to four). */
private const val BODY_LINES = 4
private const val EXPANDED_BODY_LINES = 24

/** A card swiped past this fraction of its width is cleared on release (if it can be cleared). */
private const val FULL_SWIPE_FRACTION = 0.6f
private const val SWIPE_FLING_DP = 700f

/** The armed "Clear" pill turns back into "×" after this long. */
private const val CLEAR_ARM_MS = 3500L

private val CardRadius = 22.dp
private val CardShape = RoundedCornerShape(CardRadius)
private val CardMargin = 10.dp
private val CardGap = 8.dp
private val IconSize = 34.dp
private val ButtonGap = 8.dp
private val SwipeButtonWidth = 78.dp
private val SliverStep = 8.dp
private val SliverInset = 12.dp
private val MaxContentWidth = 520.dp

private val Accent = Color(0xFF0A84FF)
private val PillColor = Color.White.copy(alpha = 0.22f)
private val HeaderText = Color.White
private val EmptyText = Color.White.copy(alpha = 0.6f)

/** Card material and text colors. */
private class NcColors(
    val card: Color,
    val sliver1: Color,
    val sliver2: Color,
    val title: Color,
    val body: Color,
    val secondary: Color,
    val separator: Color,
    val pressed: Color,
)

private val LightColors = NcColors(
    card = Color(0xFFF5F5F5).copy(alpha = 0.72f),
    sliver1 = Color(0xFFF5F5F5).copy(alpha = 0.5f),
    sliver2 = Color(0xFFF5F5F5).copy(alpha = 0.32f),
    title = Color.Black,
    body = Color.Black.copy(alpha = 0.88f),
    // reference secondaryLabel (light).
    secondary = Color(0x993C3C43),
    separator = Color(0x403C3C43),
    pressed = Color.Black.copy(alpha = 0.08f),
)

private val DarkColors = NcColors(
    card = Color(0xFF2A2A2C).copy(alpha = 0.7f),
    sliver1 = Color(0xFF2A2A2C).copy(alpha = 0.48f),
    sliver2 = Color(0xFF2A2A2C).copy(alpha = 0.3f),
    title = Color.White,
    body = Color.White.copy(alpha = 0.9f),
    // reference secondaryLabel (dark).
    secondary = Color(0x99EBEBF5),
    separator = Color(0x40EBEBF5),
    pressed = Color.White.copy(alpha = 0.1f),
)

private val LocalNcColors = staticCompositionLocalOf { DarkColors }

/** The big lock screen time: thin and large, like the reference design. */
private val ClockStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Light,
    fontSize = 86.sp,
    lineHeight = 94.sp,
    letterSpacing = (-1.5).sp,
    color = Color.White,
    textAlign = TextAlign.Center,
)
private val DateStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 20.sp,
    lineHeight = 24.sp,
    color = Color.White.copy(alpha = 0.92f),
    textAlign = TextAlign.Center,
)
private val SectionStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 20.sp,
    lineHeight = 25.sp,
    letterSpacing = (-0.3).sp,
    color = HeaderText,
)
private val PillTextStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 13.sp,
    lineHeight = 16.sp,
    color = Color.White,
)
private val TitleStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 15.sp,
    lineHeight = 20.sp,
    letterSpacing = (-0.2).sp,
)
private val BodyStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontSize = 15.sp,
    lineHeight = 20.sp,
    letterSpacing = (-0.2).sp,
)
private val TimeStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontSize = 13.sp,
    lineHeight = 18.sp,
)
private val ButtonTextStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontWeight = FontWeight.Medium,
    fontSize = 15.sp,
    lineHeight = 20.sp,
    textAlign = TextAlign.Center,
)
private val MenuTextStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontSize = 16.sp,
    lineHeight = 21.sp,
    letterSpacing = (-0.2).sp,
)
private val EmptyStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontSize = 15.sp,
    lineHeight = 20.sp,
    color = EmptyText,
    textAlign = TextAlign.Center,
)

/** UI-only state: which stacks are expanded, which card shows its buttons, menu or actions. */
@Stable
private class NcUi(
    val store: NotificationCenterStore,
    val actions: NotificationCenterActions,
) {
    var expandedStacks by mutableStateOf(emptySet<String>())

    /** The card (swipe key) whose Options / Clear buttons are showing. */
    var revealedKey by mutableStateOf<String?>(null)

    /** The card (swipe key) whose Options menu is showing. */
    var optionsKey by mutableStateOf<String?>(null)

    /** The expanded notification (showing its full text and actions). */
    var longPressedKey by mutableStateOf<String?>(null)

    /** Whether the list is at its top, where a pull down on a card expands it instead of scrolling. */
    var atTop: () -> Boolean = { true }

    fun reset() {
        revealedKey = null
        optionsKey = null
        longPressedKey = null
    }

    /** Puts away the buttons and menu of the card [swipeKey], if they are showing. */
    fun putAway(swipeKey: String) {
        if (revealedKey == swipeKey) revealedKey = null
        if (optionsKey == swipeKey) optionsKey = null
    }
}

/**
 * The Notification Center's content. [progress] (0..1) drives the sheet sliding down with the
 * finger; the store provides the notifications (live) and the access state.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NotificationCenterScreen(
    store: NotificationCenterStore,
    progress: () -> Float,
    actions: NotificationCenterActions,
) {
    val colors = if (isSystemInDarkTheme()) DarkColors else LightColors
    val ui = remember(store, actions) { NcUi(store, actions) }
    val state = store.state
    val now by rememberNow()
    val listState = rememberLazyListState()
    ui.atTop = { !listState.canScrollBackward }
    val scrollConnection = remember(actions) { CloseScrollConnection(actions) }
    // An overlay window over other apps gets no system bar insets: LocalPanelInsets has them.
    val panelInsets = LocalPanelInsets.current
    val statusTop = maxOf(WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding(), panelInsets.top)
    val bottomInset = maxOf(
        WindowInsets.ime.union(WindowInsets.navigationBars).asPaddingValues().calculateBottomPadding(),
        panelInsets.bottom,
    )

    // Scrolling puts a card's Options / Clear buttons away, like the reference design.
    LaunchedEffect(listState, ui) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (scrolling) {
                ui.revealedKey = null
                ui.optionsKey = null
            }
        }
    }

    CompositionLocalProvider(LocalNcColors provides colors) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // The sheet comes down from the top: its bottom edge follows the finger. It is only
                // DRAWN translated (a graphicsLayer translation would also move the list's pointer
                // coordinates, and dragging the panel up 1:1 would then feed back into the drag).
                // Only the opening swipe (handled by the touch controller) and the settle run while
                // it is off its resting place, so hit testing doesn't need to follow.
                .drawWithContent {
                    val sheetTop = -(1f - progress().coerceIn(0f, 1f)) * size.height
                    translate(top = sheetTop) {
                        drawRect(Color.Black, alpha = DIM_ALPHA)
                        this@drawWithContent.drawContent()
                    }
                }
                // The content in its own layer, so moving the sheet only redraws that layer.
                .graphicsLayer {}
                // Taps on empty space put away buttons, menus and expanded cards (and never fall
                // through to the home screen).
                .pointerInput(ui) { detectTapGestures { ui.reset() } }
                // The reference design: a swipe up from the bottom of the screen puts the panel away, also over a
                // long list (which otherwise scrolls first).
                .bottomEdgeCloseDrag(
                    zone = 120.dp,
                    onDragBy = { actions.dragBy(it) },
                    onDragEnd = { actions.dragEnd(it) },
                ),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .nestedScroll(scrollConnection),
                contentPadding = PaddingValues(bottom = bottomInset + 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item(key = "clock", contentType = "clock") { ClockHeader(now = now, statusTop = statusTop) }
                when (state.access) {
                    NcAccess.MISSING -> item(key = "access", contentType = "permission") {
                        val appName = stringResource(R.string.derived_app_name)
                        // After a "Not Now" the card comes back with a small way out to Android's
                        // own notifications instead (the panel never falls back by itself).
                        val declined = state.accessDeclined
                        PermissionCard(
                            title = stringResource(R.string.ios_nc_access_title),
                            text = stringResource(R.string.ios_nc_access_text, appName),
                            primary = stringResource(R.string.ios_nc_access_allow),
                            secondary = stringResource(
                                if (declined) R.string.ios_nc_use_android else R.string.ios_nc_access_not_now,
                            ),
                            onPrimary = actions::openAccessSettings,
                            onSecondary = if (declined) actions::useAndroidNotifications else actions::dismissAccessCard,
                            secondarySmall = declined,
                            modifier = Modifier.animateItem(),
                        )
                    }

                    NcAccess.DOTS_OFF -> item(key = "dots", contentType = "permission") {
                        val appName = stringResource(R.string.derived_app_name)
                        PermissionCard(
                            title = stringResource(R.string.ios_nc_dots_title),
                            text = stringResource(R.string.ios_nc_dots_text, appName),
                            primary = stringResource(R.string.ios_nc_access_allow),
                            secondary = null,
                            onPrimary = actions::openDotsSettings,
                            onSecondary = {},
                            modifier = Modifier.animateItem(),
                        )
                    }

                    NcAccess.GRANTED -> notificationItems(state, ui, now)
                }
            }
        }
    }
}

private fun LazyListScope.notificationItems(state: NcState, ui: NcUi, now: Long) {
    if (!state.loaded) return
    if (state.stacks.isEmpty()) {
        item(key = "empty", contentType = "empty") { EmptyState(Modifier.fillParentMaxHeight(0.4f).animateItem()) }
        return
    }
    item(key = "header", contentType = "header") {
        SectionHeader(
            onClear = {
                ui.actions.clear(state.stacks.flatMap { it.clearableKeys })
                ui.expandedStacks = emptySet()
                ui.reset()
            },
            modifier = Modifier.animateItem(),
        )
    }
    state.stacks.forEach { stack ->
        if (stack.items.size > 1 && stack.id in ui.expandedStacks) {
            item(key = "stack-header:${stack.id}", contentType = "stack-header") {
                StackHeader(stack = stack, ui = ui, modifier = Modifier.animateItem())
            }
            items(stack.items, key = { "n:${it.key}" }, contentType = { "card" }) { item ->
                CardItem(stack = stack, item = item, stacked = false, ui = ui, now = now, modifier = Modifier.animateItem())
            }
        } else {
            item(key = "stack:${stack.id}", contentType = "card") {
                CardItem(stack = stack, item = stack.top, stacked = true, ui = ui, now = now, modifier = Modifier.animateItem())
            }
        }
    }
}

/** Keeps the column phone-sized on tablets and in landscape. */
private fun Modifier.contentWidth(): Modifier = widthIn(max = MaxContentWidth).fillMaxWidth()

@Composable
private fun rememberHighlight(): Indication {
    val color = LocalNcColors.current.pressed
    return remember(color) { IosHighlightIndication(color) }
}

// -------------------------------------------------------------------------------------------------
// Clock and headers
// -------------------------------------------------------------------------------------------------

/** The current time, updated on every minute while the panel is open. */
@Composable
private fun rememberNow(): State<Long> = produceState(System.currentTimeMillis()) {
    while (true) {
        value = System.currentTimeMillis()
        delay(60_000L - value % 60_000L + 20L)
    }
}

@Composable
private fun ClockHeader(now: Long, statusTop: Dp) {
    val context = LocalContext.current
    val locale = Locale.getDefault()
    val is24Hour = DateFormat.is24HourFormat(context)
    val timeFormat = remember(is24Hour, locale) { SimpleDateFormat(if (is24Hour) "HH:mm" else "h:mm", locale) }
    val dateFormat = remember(locale) {
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale)
    }
    val date = Date(now)
    Column(
        modifier = Modifier
            .contentWidth()
            .padding(top = statusTop + 30.dp, bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = dateFormat.format(date), style = DateStyle, maxLines = 1)
        Text(text = timeFormat.format(date), style = ClockStyle, maxLines = 1)
    }
}

@Composable
private fun SectionHeader(onClear: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .contentWidth()
            .padding(start = CardMargin + 8.dp, end = CardMargin + 2.dp, top = 2.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.ios_nc_title),
            style = SectionStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        ClearButton(onClear = onClear)
    }
}

/** An expanded stack: the app's name, "Show less" and "×" above its notifications. */
@Composable
private fun StackHeader(stack: NcStack, ui: NcUi, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .contentWidth()
            .padding(start = CardMargin + 8.dp, end = CardMargin + 2.dp, top = 6.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stack.appName,
            style = SectionStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Pill(text = stringResource(R.string.ios_nc_show_less)) {
            ui.expandedStacks = ui.expandedStacks - stack.id
            ui.reset()
        }
        if (stack.clearableKeys.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            ClearButton(
                onClear = {
                    ui.actions.clear(stack.clearableKeys)
                    ui.expandedStacks = ui.expandedStacks - stack.id
                    ui.reset()
                },
            )
        }
    }
}

/** The reference design "×" that turns into "Clear" on the first tap; the second tap clears. */
@Composable
private fun ClearButton(onClear: () -> Unit) {
    var armed by remember { mutableStateOf(false) }
    val view = LocalView.current
    LaunchedEffect(armed) {
        if (armed) {
            delay(CLEAR_ARM_MS)
            armed = false
        }
    }
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(PillColor)
            .clickable(interactionSource = null, indication = null, role = Role.Button) {
                if (armed) {
                    armed = false
                    IosHaptics.tick(view)
                    onClear()
                } else {
                    armed = true
                }
            }
            .animateContentSize()
            .then(if (armed) Modifier.height(28.dp).padding(horizontal = 12.dp) else Modifier.size(28.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (armed) {
            Text(text = stringResource(R.string.ios_nc_clear), style = PillTextStyle, maxLines = 1)
        } else {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.ios_nc_clear_all),
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun Pill(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(28.dp)
            .clip(CircleShape)
            .background(PillColor)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = PillTextStyle, maxLines = 1)
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.contentWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = stringResource(R.string.ios_nc_no_older), style = EmptyStyle)
    }
}

// -------------------------------------------------------------------------------------------------
// Cards
// -------------------------------------------------------------------------------------------------

/**
 * One list entry: a single notification, or a collapsed app stack ([stacked]: [item] is the
 * newest, with up to two slivers behind it). Swipe left for Options / Clear, tap to open (or to
 * expand a stack). Pulling the card down, tapping its arrow or a long press expands it: a stack
 * opens into its notifications, a single notification shows its full text and actions.
 */
@Composable
private fun CardItem(
    stack: NcStack,
    item: NcNotification,
    stacked: Boolean,
    ui: NcUi,
    now: Long,
    modifier: Modifier = Modifier,
) {
    val swipeKey = if (stacked) "s:${stack.id}" else "n:${item.key}"
    val more = if (stacked) stack.items.size - 1 else 0
    val slivers = more.coerceIn(0, 2)
    val clearKeys = when {
        stacked -> stack.clearableKeys
        item.clearable -> listOf(item.key)
        else -> emptyList()
    }
    val optionKeys = if (stacked) stack.keys else listOf(item.key)
    val expanded = ui.longPressedKey == item.key
    // There is more to see than the collapsed card shows: more notifications behind it, more
    // messages, actions, or simply text that did not fit.
    var cutOff by remember(item.key) { mutableStateOf(false) }
    val expandable = more > 0 || cutOff || item.expandedBody != item.body || item.actions.isNotEmpty()
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val expand = {
        ui.revealedKey = null
        ui.optionsKey = null
        if (more > 0) {
            ui.expandedStacks = ui.expandedStacks + stack.id
            ui.longPressedKey = null
        } else {
            ui.longPressedKey = item.key
        }
    }
    val currentExpand by androidx.compose.runtime.rememberUpdatedState(expand)
    val canPull by androidx.compose.runtime.rememberUpdatedState(expandable && !expanded)

    Column(
        modifier = modifier
            .contentWidth()
            .padding(horizontal = CardMargin)
            .padding(bottom = CardGap)
            // Android's "pull a notification down to open it up". Only at the top of the list,
            // where a downward pull has nothing to scroll.
            .pointerInput(swipeKey) {
                val threshold = 28.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var dx = 0f
                    var dy = 0f
                    var done = false
                    while (!done) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        dx += change.position.x - change.previousPosition.x
                        dy += change.position.y - change.previousPosition.y
                        if (kotlin.math.abs(dx) > threshold || dy < -threshold) break
                        if (dy > threshold && canPull && ui.atTop()) {
                            change.consume()
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                            currentExpand()
                            done = true
                        }
                    }
                }
            },
    ) {
        SwipeToReveal(
            swipeKey = swipeKey,
            resetKey = clearKeys,
            ui = ui,
            clearable = clearKeys.isNotEmpty(),
            buttonsBottomInset = SliverStep * slivers,
            onClear = { ui.actions.clear(clearKeys) },
            onOptions = { ui.optionsKey = if (ui.optionsKey == swipeKey) null else swipeKey },
        ) {
            StackedCard(slivers = slivers) {
                NotificationCard(
                    item = item,
                    store = ui.store,
                    more = more,
                    expanded = expanded,
                    now = now,
                    onToggle = if (!expandable) {
                        null
                    } else {
                        { if (expanded) ui.longPressedKey = null else expand() }
                    },
                    onCutOff = { cutOff = it },
                    onCopy = { ui.actions.copyCode(it) },
                    onClick = {
                        when {
                            ui.revealedKey == swipeKey -> {
                                ui.revealedKey = null
                                ui.optionsKey = null
                            }

                            // Another card is expanded: the first tap only collapses it.
                            ui.longPressedKey != null && !expanded -> {
                                ui.longPressedKey = null
                            }

                            more > 0 && !expanded -> {
                                ui.expandedStacks = ui.expandedStacks + stack.id
                                ui.reset()
                            }

                            else -> ui.actions.open(item)
                        }
                    },
                    onLongClick = {
                        ui.revealedKey = null
                        ui.optionsKey = null
                        ui.longPressedKey = if (expanded) null else item.key
                    },
                )
            }
        }
        AnimatedVisibility(visible = ui.optionsKey == swipeKey) {
            OptionsMenu(item = item, keys = optionKeys, ui = ui)
        }
        AnimatedVisibility(visible = expanded && item.actions.isNotEmpty()) {
            ActionsMenu(item = item, ui = ui)
        }
    }
}

@Composable
private fun NotificationCard(
    item: NcNotification,
    store: NotificationCenterStore,
    more: Int,
    expanded: Boolean,
    now: Long,
    onToggle: (() -> Unit)?,
    onCutOff: (Boolean) -> Unit,
    onCopy: (String) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = LocalNcColors.current
    val context = LocalContext.current
    val title = item.title.ifEmpty { item.appName }
    val body = if (expanded) item.expandedBody else item.body
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(colors.card)
            .combinedClickable(
                interactionSource = null,
                indication = rememberHighlight(),
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .animateContentSize()
            .padding(start = 14.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(stackId = item.stackId, packageName = item.packageName, user = item.user, store = store)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            if (expanded && item.title.isNotEmpty()) {
                Text(
                    text = item.appName,
                    style = TimeStyle.copy(color = colors.secondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row {
                Text(
                    text = title,
                    style = TitleStyle.copy(color = colors.title),
                    maxLines = if (expanded) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .alignByBaseline(),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = relativeTime(context, item.time, now),
                    style = TimeStyle.copy(color = colors.secondary),
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline(),
                )
                if (onToggle != null) ExpandArrow(expanded = expanded, color = colors.secondary, onClick = onToggle)
            }
            if (body.isNotEmpty() && body != title) {
                Text(
                    text = body,
                    style = BodyStyle.copy(color = colors.body),
                    maxLines = if (expanded) EXPANDED_BODY_LINES else BODY_LINES,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (!expanded) onCutOff(it.hasVisualOverflow) },
                )
            }
            item.code?.let { code ->
                // One tap copies the code, without opening the message.
                Text(
                    text = stringResource(R.string.ios_code_copy_button, code),
                    style = TitleStyle.copy(color = colors.title),
                    maxLines = 1,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.secondary.copy(alpha = 0.2f))
                        .clickable(role = Role.Button) { onCopy(code) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            if (more > 0 && !expanded) {
                Text(
                    text = context.resources.getQuantityString(R.plurals.ios_nc_more_notifications, more, more),
                    style = TimeStyle.copy(color = colors.secondary),
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** The small arrow on a card that has more to show: tap to open it up, tap again to close it. */
@Composable
private fun ExpandArrow(expanded: Boolean, color: Color, onClick: () -> Unit) {
    val turn by androidx.compose.animation.core.animateFloatAsState(if (expanded) 180f else 0f, label = "expand arrow")
    val description = stringResource(if (expanded) R.string.ios_nc_show_less else R.string.ios_nc_show_more)
    Box(
        modifier = Modifier
            .padding(start = 6.dp)
            .size(22.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = description, onClick = onClick)
            .graphicsLayer { rotationZ = turn }
            .drawBehind {
                val stroke = 1.8.dp.toPx()
                val half = size.width * 0.22f
                val cx = size.width / 2f
                val cy = size.height / 2f
                val cap = androidx.compose.ui.graphics.StrokeCap.Round
                drawLine(color, androidx.compose.ui.geometry.Offset(cx - half, cy - half / 2f), androidx.compose.ui.geometry.Offset(cx, cy + half / 2f), stroke, cap)
                drawLine(color, androidx.compose.ui.geometry.Offset(cx + half, cy - half / 2f), androidx.compose.ui.geometry.Offset(cx, cy + half / 2f), stroke, cap)
            },
    )
}

/** The app's icon (the launcher's own when possible), loaded off the main thread otherwise. */
@Composable
private fun AppIcon(stackId: String, packageName: String, user: UserHandle, store: NotificationCenterStore) {
    LaunchedEffect(stackId) { store.requestIcon(stackId, packageName, user) }
    val drawable = store.icon(stackId)
    if (drawable != null) {
        Image(
            painter = rememberDrawablePainter(drawable),
            contentDescription = null,
            modifier = Modifier.size(IconSize),
        )
    } else {
        Box(
            modifier = Modifier
                .size(IconSize)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Gray.copy(alpha = 0.3f)),
        )
    }
}

/**
 * The newest card of a stack with up to two narrower slivers peeking out below it. The slivers
 * are only drawn where the (translucent) card above doesn't cover them.
 */
@Composable
private fun StackedCard(slivers: Int, content: @Composable () -> Unit) {
    val colors = LocalNcColors.current
    Box(
        modifier = Modifier
            .drawWithCache {
                val step = SliverStep.toPx()
                val inset = SliverInset.toPx()
                val radius = CornerRadius(CardRadius.toPx())
                val cardBottom = size.height - step * slivers
                val card = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, cardBottom, radius)) }
                val first = Path().apply {
                    addRoundRect(RoundRect(inset, step, size.width - inset, cardBottom + step, radius))
                }
                val second = Path().apply {
                    addRoundRect(RoundRect(inset * 2, step * 2, size.width - inset * 2, cardBottom + step * 2, radius))
                }
                onDrawBehind {
                    if (slivers > 0) {
                        clipPath(card, ClipOp.Difference) {
                            if (slivers > 1) {
                                clipPath(first, ClipOp.Difference) { drawPath(second, colors.sliver2) }
                            }
                            drawPath(first, colors.sliver1)
                        }
                    }
                }
            }
            .padding(bottom = SliverStep * slivers),
    ) {
        content()
    }
}

// -------------------------------------------------------------------------------------------------
// Swipe to reveal Options / Clear
// -------------------------------------------------------------------------------------------------

private val SwipeSpring = spring<Float>(dampingRatio = 0.9f, stiffness = 520f)

private class SwipeState(private val scope: CoroutineScope) {
    var offset by mutableFloatStateOf(0f)
        private set
    var clearing by mutableStateOf(false)
    private var job: Job? = null

    fun dragBy(delta: Float, min: Float) {
        job?.cancel()
        offset = (offset + delta).coerceIn(min, 0f)
    }

    fun animateTo(target: Float, velocity: Float = 0f, spec: AnimationSpec<Float> = SwipeSpring, onEnd: (() -> Unit)? = null) {
        job?.cancel()
        job = scope.launch {
            animate(offset, target, velocity, spec) { value, _ -> offset = value }
            onEnd?.invoke()
        }
    }
}

@Composable
private fun SwipeToReveal(
    swipeKey: String,
    resetKey: Any,
    ui: NcUi,
    clearable: Boolean,
    buttonsBottomInset: Dp,
    onClear: () -> Unit,
    onOptions: () -> Unit,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    // A fresh state when what the card would clear changes, e.g. a stack whose clearable
    // notifications were cleared but that still holds others: it shows again, not swiped away.
    val swipe = remember(resetKey) { SwipeState(scope) }
    var widthPx by remember { mutableIntStateOf(0) }
    var pastClear by remember { mutableStateOf(false) }
    val gapPx = with(density) { ButtonGap.toPx() }
    val buttonPx = with(density) { SwipeButtonWidth.toPx() }
    val flingPx = with(density) { SWIPE_FLING_DP.dp.toPx() }
    val revealPx = (if (clearable) 2 else 1) * (buttonPx + gapPx)
    val clearPx = widthPx * FULL_SWIPE_FRACTION
    val currentOnClear by rememberUpdatedState(onClear)

    fun clearNow(velocity: Float) {
        if (swipe.clearing) return
        swipe.clearing = true
        ui.putAway(swipeKey)
        swipe.animateTo(-(widthPx + gapPx), velocity, tween(180)) { currentOnClear() }
    }

    // Another card was swiped (or the buttons were put away): slide back.
    val revealed = ui.revealedKey == swipeKey
    LaunchedEffect(revealed) {
        if (!revealed && !swipe.clearing && swipe.offset != 0f) swipe.animateTo(0f)
    }

    val dragState = rememberDraggableState { delta ->
        if (swipe.clearing) return@rememberDraggableState
        val min = if (clearable) -widthPx.toFloat() else -(revealPx + gapPx * 3)
        swipe.dragBy(delta, min)
        if (clearable) {
            val past = swipe.offset < -clearPx
            if (past != pastClear) {
                pastClear = past
                IosHaptics.tick(view)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { widthPx = it.width }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                enabled = !swipe.clearing,
                onDragStarted = {
                    ui.revealedKey = swipeKey
                    if (ui.optionsKey != swipeKey) ui.optionsKey = null
                    ui.longPressedKey = null
                },
                onDragStopped = { velocity ->
                    val offset = swipe.offset
                    pastClear = false
                    when {
                        clearable && (offset < -clearPx || (velocity < -flingPx * 2.5f && offset < -revealPx * 0.9f)) ->
                            clearNow(velocity)

                        velocity < -flingPx || (velocity <= flingPx && offset < -revealPx / 2f) ->
                            swipe.animateTo(-revealPx, velocity)

                        else -> {
                            swipe.animateTo(0f, velocity)
                            ui.putAway(swipeKey)
                        }
                    }
                },
            ),
    ) {
        val shown = -swipe.offset
        if (shown > 0.5f && !swipe.clearing) {
            SwipeButtons(
                shownPx = shown,
                clearable = clearable,
                gapPx = gapPx,
                buttonPx = buttonPx,
                onOptions = onOptions,
                onClear = { clearNow(0f) },
                modifier = Modifier
                    .matchParentSize()
                    .padding(bottom = buttonsBottomInset),
            )
        }
        Box(modifier = Modifier.offset { IntOffset(swipe.offset.roundToInt(), 0) }) {
            content()
        }
    }
}

/** "Options" and "Clear", growing in from the right as the card slides left; Clear stretches past them. */
@Composable
private fun SwipeButtons(
    shownPx: Float,
    clearable: Boolean,
    gapPx: Float,
    buttonPx: Float,
    onOptions: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val available = (shownPx - gapPx).coerceAtLeast(0f)
    val full = if (clearable) buttonPx * 2 + gapPx else buttonPx
    val scale = (available / full).coerceIn(0f, 1f)
    val optionsPx = if (clearable) buttonPx * scale else available
    val innerGapPx = gapPx * scale
    val clearPx = if (clearable) (available - optionsPx - innerGapPx).coerceAtLeast(0f) else 0f
    Row(
        modifier = modifier.graphicsLayer { alpha = scale },
        horizontalArrangement = Arrangement.End,
    ) {
        SwipeButton(text = stringResource(R.string.ios_nc_options), width = with(density) { optionsPx.toDp() }, onClick = onOptions)
        if (clearable) {
            Spacer(Modifier.width(with(density) { innerGapPx.toDp() }))
            SwipeButton(text = stringResource(R.string.ios_nc_clear), width = with(density) { clearPx.toDp() }, onClick = onClear)
        }
    }
}

@Composable
private fun SwipeButton(text: String, width: Dp, onClick: () -> Unit) {
    val colors = LocalNcColors.current
    Box(
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .clip(CardShape)
            .background(colors.card)
            .clickable(interactionSource = null, indication = rememberHighlight(), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = ButtonTextStyle.copy(color = colors.title),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

// -------------------------------------------------------------------------------------------------
// Menus
// -------------------------------------------------------------------------------------------------

/** The swiped card's "Options": snooze, or the app's notification settings. */
@Composable
private fun OptionsMenu(item: NcNotification, keys: List<String>, ui: NcUi) {
    MenuCard {
        MenuRow(text = stringResource(R.string.ios_nc_snooze_hour)) {
            ui.actions.snooze(keys)
            ui.reset()
        }
        MenuSeparator()
        MenuRow(text = stringResource(R.string.ios_nc_view_settings)) {
            ui.reset()
            ui.actions.openSettings(item)
        }
    }
}

/**
 * A long-pressed notification's actions; a reply action opens an inline reply field (or, where the
 * keyboard can't show over the panel, the notification itself).
 */
@Composable
private fun ActionsMenu(item: NcNotification, ui: NcUi) {
    var replyAction by remember(item.key) { mutableStateOf<NcAction?>(null) }
    Column {
        MenuCard {
            item.actions.forEachIndexed { index, action ->
                if (index > 0) MenuSeparator()
                MenuRow(text = action.title) {
                    if (action.isReply && ui.actions.supportsInlineReply) {
                        replyAction = action
                    } else if (action.isReply) {
                        ui.longPressedKey = null
                        ui.actions.open(item)
                    } else {
                        ui.actions.runAction(item, action, null)
                        ui.longPressedKey = null
                    }
                }
            }
        }
        replyAction?.let { action ->
            ReplyField(
                hint = action.replyInput?.label?.toString()?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.ios_nc_reply_hint),
                onSend = { text ->
                    ui.actions.runAction(item, action, text)
                    replyAction = null
                    ui.longPressedKey = null
                },
            )
        }
    }
}

@Composable
private fun MenuCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalNcColors.current
    Column(
        modifier = Modifier
            .padding(top = CardGap)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.card),
        content = content,
    )
}

@Composable
private fun MenuRow(text: String, onClick: () -> Unit) {
    val colors = LocalNcColors.current
    Text(
        text = text,
        style = MenuTextStyle.copy(color = colors.title),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(interactionSource = null, indication = rememberHighlight(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
    )
}

@Composable
private fun MenuSeparator() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(LocalNcColors.current.separator),
    )
}

/** Inline reply (RemoteInput) under a long-pressed notification. */
@Composable
private fun ReplyField(hint: String, onSend: (String) -> Unit) {
    val colors = LocalNcColors.current
    var text by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
        keyboard?.show()
    }
    val send = {
        val trimmed = text.trim()
        if (trimmed.isNotEmpty()) {
            keyboard?.hide()
            onSend(trimmed)
            text = ""
        }
    }
    Row(
        modifier = Modifier
            .padding(top = CardGap)
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(colors.card)
            .padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 11.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (text.isEmpty()) {
                Text(text = hint, style = BodyStyle.copy(color = colors.secondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                textStyle = BodyStyle.copy(color = colors.title),
                cursorBrush = SolidColor(Accent),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Send,
                ),
                keyboardActions = KeyboardActions(onSend = { send() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )
        }
        Spacer(Modifier.width(8.dp))
        val enabled = text.isNotBlank()
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(if (enabled) Accent else colors.secondary.copy(alpha = 0.3f))
                .clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.Button) { send() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.ArrowUpward,
                contentDescription = stringResource(R.string.ios_nc_send),
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// -------------------------------------------------------------------------------------------------
// Access card
// -------------------------------------------------------------------------------------------------

@Composable
private fun PermissionCard(
    title: String,
    text: String,
    primary: String,
    secondary: String?,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
    modifier: Modifier = Modifier,
    /** The secondary action as a small, quiet link rather than a button. */
    secondarySmall: Boolean = false,
) {
    val colors = LocalNcColors.current
    Column(
        modifier = modifier
            .contentWidth()
            .padding(horizontal = CardMargin)
            .clip(CardShape)
            .background(colors.card)
            // Swallow taps so they don't count as taps on empty space.
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(start = 18.dp, end = 18.dp, top = 20.dp, bottom = if (secondary != null) 8.dp else 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFFFF3B30)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Notifications,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(32.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = title,
            style = TitleStyle.copy(fontSize = 17.sp, lineHeight = 22.sp, color = colors.title, textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = text,
            style = BodyStyle.copy(color = colors.body, textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(18.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Accent)
                .clickable(interactionSource = null, indication = rememberHighlight(), role = Role.Button, onClick = onPrimary),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = primary,
                style = ButtonTextStyle.copy(color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
                maxLines = 1,
            )
        }
        if (secondary != null) {
            Text(
                text = secondary,
                style = if (secondarySmall) {
                    ButtonTextStyle.copy(color = colors.body, fontSize = 13.sp)
                } else {
                    ButtonTextStyle.copy(color = Accent)
                },
                maxLines = 1,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onSecondary)
                    .padding(vertical = 12.dp),
            )
        }
    }
}

// -------------------------------------------------------------------------------------------------
// Closing by dragging up
// -------------------------------------------------------------------------------------------------

/**
 * Dragging the list up past its end (or anywhere, when it doesn't scroll) moves the panel up with
 * the finger and closes it on release, like swiping Notification Center away on the reference design.
 */
private class CloseScrollConnection(private val actions: NotificationCenterActions) : NestedScrollConnection {

    private var closing = false

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        // Dragging back down while closing reopens first, before the list scrolls.
        if (closing && available.y > 0f) return Offset(0f, actions.dragBy(available.y))
        return Offset.Zero
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y >= 0f) return Offset.Zero
        closing = true
        actions.dragBy(available.y)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (!closing) return Velocity.Zero
        closing = false
        actions.dragEnd(available.y)
        return available
    }
}

// -------------------------------------------------------------------------------------------------
// Time
// -------------------------------------------------------------------------------------------------

private const val MINUTE_MS = 60_000L
private const val DAY_MS = 24 * 60 * MINUTE_MS

/** reference relative time: "now", "5m ago", "2h ago", "Yesterday", the weekday, then the date. */
private fun relativeTime(context: Context, time: Long, now: Long): String {
    val res = context.resources
    val diff = (now - time).coerceAtLeast(0L)
    val minutes = diff / MINUTE_MS
    return when {
        minutes < 1 -> res.getString(R.string.ios_nc_time_now)
        minutes < 60 -> res.getString(R.string.ios_nc_time_minutes, minutes.toInt())
        diff < DAY_MS -> res.getString(R.string.ios_nc_time_hours, (minutes / 60).toInt())
        isYesterday(time, now) -> res.getString(R.string.ios_nc_time_yesterday)
        diff < 7 * DAY_MS -> SimpleDateFormat("EEEE", Locale.getDefault()).format(Date(time))
        else -> DateFormat.getDateFormat(context).format(Date(time))
    }
}

private fun isYesterday(time: Long, now: Long): Boolean {
    val yesterday = Calendar.getInstance().apply {
        timeInMillis = now
        add(Calendar.DAY_OF_YEAR, -1)
    }
    val then = Calendar.getInstance().apply { timeInMillis = time }
    return yesterday.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
        yesterday.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
}
