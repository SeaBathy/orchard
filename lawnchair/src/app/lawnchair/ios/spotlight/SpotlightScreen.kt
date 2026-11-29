package app.lawnchair.ios.spotlight

import android.graphics.Rect
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lawnchair.ios.settings.IosHighlightIndication
import app.lawnchair.ios.settings.IosIconTile
import app.lawnchair.ios.settings.IosOwnAppIcon
import app.lawnchair.ui.preferences.destinations.HubEntry
import app.lawnchair.ui.preferences.destinations.HubIcon
import app.lawnchair.ui.theme.InterFontFamily
import com.android.launcher3.R
import com.android.launcher3.model.data.AppInfo
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Spotlight over a dimmed, blurred home screen: white text, light frosted cards.
private const val DIM_ALPHA = 0.4f
private const val PRESSED_ALPHA = 0.5f
private const val GRID_COLUMNS = 4

/** Web suggestions are fetched once typing pauses for this long. */
private const val WEB_SUGGESTION_DEBOUNCE_MS = 250L

/** Contacts are queried once typing pauses for this long (the previous rows stay meanwhile). */
private const val CONTACTS_DEBOUNCE_MS = 120L

private val FieldColor = Color.White.copy(alpha = 0.2f)
private val CardColor = Color.White.copy(alpha = 0.16f)
private val HighlightColor = Color.White.copy(alpha = 0.14f)
private val SeparatorColor = Color.White.copy(alpha = 0.14f)
private val SecondaryText = Color.White.copy(alpha = 0.62f)
private val HeaderText = Color.White.copy(alpha = 0.72f)
private val PlaceholderText = Color.White.copy(alpha = 0.6f)
private val Accent = Color(0xFF0A84FF)
private val AvatarGradient = listOf(Color(0xFFA5ABB8), Color(0xFF858994))
private val ActionButtonColor = Color.White.copy(alpha = 0.2f)
private val ActionButtonPressedColor = Color.White.copy(alpha = 0.34f)
private val CalculatorColor = Color(0xFFFF9500)
private val ConversionColor = Color(0xFF30B0C7)

private val CardMargin = 16.dp
private val CardShape = RoundedCornerShape(14.dp)
private val FieldHeight = 40.dp
private val FieldShape = RoundedCornerShape(12.dp)
private val ContentSlide = 48.dp
private val SuggestionIconSize = 60.dp
private val GridIconSize = 56.dp
private val TopHitIconSize = 56.dp
private val TopHitTileSize = 44.dp
private val TileSize = 29.dp
private val AvatarSize = 36.dp
private val RowLeadingGap = 12.dp
private val RowHorizontalPadding = 14.dp

/** Round call / message buttons: drawn this big, inside a larger touch target. */
private val ActionButtonSize = 36.dp
private val ActionTouchSize = 44.dp

private val FieldTextStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontSize = 17.sp,
    lineHeight = 22.sp,
    letterSpacing = (-0.2).sp,
    color = Color.White,
)
private val CancelTextStyle = FieldTextStyle.copy(fontWeight = FontWeight.Medium)
private val HeaderTextStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontSize = 13.sp,
    lineHeight = 16.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = 0.6.sp,
    color = HeaderText,
)
private val HeaderActionTextStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontSize = 15.sp,
    lineHeight = 16.sp,
    color = Accent,
)
private val TitleTextStyle = FieldTextStyle
private val TopHitTitleTextStyle = FieldTextStyle.copy(fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
private val SubtitleTextStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontSize = 14.sp,
    lineHeight = 18.sp,
    color = SecondaryText,
)
private val AnswerExpressionTextStyle = SubtitleTextStyle.copy(fontSize = 15.sp, lineHeight = 20.sp)
private val AnswerTextStyle = FieldTextStyle.copy(
    fontSize = 30.sp,
    lineHeight = 36.sp,
    fontWeight = FontWeight.Medium,
    letterSpacing = (-0.5).sp,
)
private val IconLabelTextStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontSize = 12.sp,
    lineHeight = 15.sp,
    color = Color.White,
    textAlign = TextAlign.Center,
)
private val AvatarTextStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontSize = 15.sp,
    fontWeight = FontWeight.SemiBold,
    color = Color.White,
)

private val RowHighlight = IosHighlightIndication(HighlightColor)

/** Where an icon is drawn (in the overlay's coordinates), for the app launch animation. */
private class IconBounds {
    var rect: Rect? = null

    fun update(coordinates: LayoutCoordinates) {
        val b = coordinates.boundsInRoot()
        rect = Rect(b.left.roundToInt(), b.top.roundToInt(), b.right.roundToInt(), b.bottom.roundToInt())
    }
}

/** The "Allow Contacts in Search" row's two answers. */
private class ContactsPrompt(val allow: () -> Unit, val dismiss: () -> Unit)

/**
 * [SpotlightActions] that first remember the typed query as a recent search (see
 * [SpotlightRecentSearches]) whenever a result is opened for it.
 */
private class RecordingActions(
    private val base: SpotlightActions,
    private val record: () -> Unit,
) : SpotlightActions by base {
    override fun launchApp(app: AppInfo, iconBounds: Rect?) {
        record()
        base.launchApp(app, iconBounds)
    }

    override fun openSetting(setting: SpotlightSetting) {
        record()
        base.openSetting(setting)
    }

    override fun openShortcut(shortcut: SpotlightShortcut) {
        record()
        base.openShortcut(shortcut)
    }

    override fun searchInApp(target: SpotlightSearchableApp, query: String) {
        record()
        base.searchInApp(target, query)
    }

    override fun openContact(contact: SpotlightContact) {
        record()
        base.openContact(contact)
    }

    override fun callContact(contact: SpotlightContact) {
        record()
        base.callContact(contact)
    }

    override fun messageContact(contact: SpotlightContact) {
        record()
        base.messageContact(contact)
    }

    override fun copyAnswer(answer: SpotlightAnswer) {
        record()
        base.copyAnswer(answer)
    }

    override fun searchWeb(text: String, url: String?) {
        record()
        base.searchWeb(text, url)
    }
}

/**
 * Spotlight's content: the search field near the top, then "Suggestions" and "Recent Searches"
 * while the query is empty, or the live results while typing (Top Hit, Contacts, Applications,
 * Settings, Search Web). [progress] (0..1, may overshoot a little) drives the dim and the content
 * sliding in; [focusToken] changes when the field should take focus and bring the keyboard up.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpotlightScreen(
    search: SpotlightSearch,
    progress: () -> Float,
    focusToken: Int,
    actions: SpotlightActions,
    /**
     * Changes whenever Spotlight is put away or brought back: the composed screen is kept between
     * openings (building it costs several long frames right as the finger starts pulling), so it
     * starts each one clean: empty field, list at the top, fresh suggestions and recents.
     */
    session: Int = 0,
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    // A TextFieldValue (not a String) so that picking a recent search puts the cursor at its end.
    var field by remember { mutableStateOf(TextFieldValue("")) }
    val query = field.text
    var config by remember { mutableStateOf<SpotlightConfig?>(null) }
    var apps by remember { mutableStateOf<List<AppInfo>>(emptyList()) }
    var suggestions by remember { mutableStateOf<List<AppInfo>>(emptyList()) }
    var recents by remember { mutableStateOf<List<String>>(emptyList()) }
    // What apps publish to the home app (conversations, shortcuts), read once per opening.
    var shortcutIndex by remember { mutableStateOf<List<SpotlightShortcut>>(emptyList()) }
    // Contacts are allowed but Android shows Orchard none: say so instead of showing nothing.
    var contactsEmpty by remember { mutableStateOf(false) }
    LaunchedEffect(session, config?.contactsGranted) {
        contactsEmpty = config?.contactsGranted == true &&
            withContext(Dispatchers.IO) { SpotlightContacts.addressBookLooksEmpty(context) }
    }
    // Apps that take a search from outside ("Search in YouTube"), read once per opening.
    var searchableApps by remember { mutableStateOf<List<SpotlightSearchableApp>>(emptyList()) }
    val topHitBounds = remember { IconBounds() }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    LaunchedEffect(session) {
        if (session != 0) {
            field = TextFieldValue("")
            runCatching { listState.scrollToItem(0) }
        }
    }

    LaunchedEffect(session) {
        val snapshot = search.appsSnapshot()
        apps = snapshot
        val loaded = search.loadConfig()
        config = loaded
        suggestions = search.suggestions(snapshot, loaded)
        // Original labels take a moment (one PackageManager label per app); results refresh
        // when they arrive so "gmail" also finds "Mail". Keeps changes made meanwhile (contacts
        // allowed or dismissed).
        val labels = search.loadOriginalLabels(snapshot)
        if (labels.isNotEmpty()) config = (config ?: loaded).copy(originalLabels = labels)
    }

    LaunchedEffect(session) {
        recents = SpotlightRecentSearches.load(context)
    }

    LaunchedEffect(session, apps) {
        if (apps.isEmpty()) return@LaunchedEffect
        val names = HashMap<String, String>()
        apps.forEach { app -> app.targetPackage?.let { names.getOrPut(it) { app.title?.toString().orEmpty() } } }
        val prefs = app.lawnchair.preferences.PreferenceManager.getInstance(context)
        shortcutIndex = if (prefs.iosSearchAppShortcuts.get()) SpotlightShortcuts.load(context, names) else emptyList()
        searchableApps = if (prefs.iosSearchInApps.get()) SpotlightInAppSearch.load(context, apps) else emptyList()
    }

    LaunchedEffect(focusToken) {
        if (focusToken == 0) return@LaunchedEffect
        runCatching { focusRequester.requestFocus() }
        keyboard?.show()
    }

    val trimmed = query.trim()
    val results by produceState(SpotlightResults(), trimmed, config, apps, shortcutIndex, searchableApps) {
        val cfg = config
        val appList = apps
        if (cfg == null || trimmed.isEmpty()) {
            value = SpotlightResults(query = trimmed)
            return@produceState
        }
        val base = withContext(Dispatchers.Default) { search.search(appList, trimmed, cfg) }
        val searchContacts = cfg.contactsGranted &&
            base.topHit !is SpotlightTopHit.Answer &&
            SpotlightContacts.isSearchable(trimmed)
        // Keep what still fits the longer query until the fresh contacts / suggestions arrive.
        var contacts = if (searchContacts) SpotlightContacts.rerank(value.allContacts, trimmed) else emptyList()
        var webSuggestions = value.webSuggestions.filter { it.startsWith(trimmed, ignoreCase = true) }
        val shortcuts = if (base.topHit is SpotlightTopHit.Answer) {
            emptyList()
        } else {
            withContext(Dispatchers.Default) {
                SpotlightShortcuts.search(shortcutIndex, trimmed, SpotlightSearch.MAX_SHORTCUTS)
            }
        }
        // "Search in <app>": apps the query names come first, then the launcher's order.
        val searchIn = if (base.topHit is SpotlightTopHit.Answer || trimmed.length < 2) {
            emptyList()
        } else {
            val named = (listOfNotNull((base.topHit as? SpotlightTopHit.App)?.app) + base.apps)
                .mapNotNullTo(HashSet()) { it.targetPackage }
            SpotlightInAppSearch.pick(searchableApps, named, SpotlightSearch.MAX_SEARCH_IN)
        }
        val publish = {
            value = search.withContacts(base, contacts)
                .copy(shortcuts = shortcuts, searchIn = searchIn, webSuggestions = webSuggestions)
        }
        publish()
        // Restarted (and so cancelled, provider query included) on every keystroke.
        coroutineScope {
            if (searchContacts) {
                launch {
                    delay(CONTACTS_DEBOUNCE_MS)
                    val found = search.contacts(trimmed)
                    ensureActive()
                    contacts = found
                    publish()
                }
            }
            launch {
                delay(WEB_SUGGESTION_DEBOUNCE_MS)
                search.webSuggestions(trimmed).collect {
                    webSuggestions = it
                    publish()
                }
            }
        }
    }

    // Opening a result for a typed query makes it a recent search.
    val latestQuery by rememberUpdatedState(trimmed)
    val resultActions: SpotlightActions = remember(actions, context) {
        RecordingActions(actions) {
            val q = latestQuery
            if (q.isNotEmpty()) {
                SpotlightRecentSearches.record(context, q)
                recents = SpotlightRecentSearches.withQuery(recents, q)
            }
        }
    }

    val currentConfig = config
    val contactsPrompt = if (
        currentConfig != null &&
        !currentConfig.contactsGranted &&
        !currentConfig.contactsPromptDismissed &&
        results.topHit !is SpotlightTopHit.Answer &&
        trimmed.any { it.isLetter() }
    ) {
        ContactsPrompt(
            allow = {
                actions.requestContactsPermission { granted ->
                    val latest = config ?: return@requestContactsPermission
                    if (granted) {
                        config = latest.copy(contactsGranted = true)
                    } else {
                        // "Don't allow" in the system prompt: don't ask again.
                        SpotlightContacts.dismissPrompt(context)
                        config = latest.copy(contactsPromptDismissed = true)
                    }
                }
            },
            dismiss = {
                SpotlightContacts.dismissPrompt(context)
                config = config?.copy(contactsPromptDismissed = true)
            },
        )
    } else {
        null
    }

    val currentQuery by rememberUpdatedState(query)
    val scrollConnection = remember(actions, keyboard) {
        SpotlightScrollConnection(actions) { keyboard?.hide() }
    }
    val slidePx = with(LocalDensity.current) { ContentSlide.toPx() }
    // The space kept free for the status bar is read while Spotlight is closed and then held:
    // some devices report a slightly different status bar inset the moment the keyboard appears,
    // and following it would make the list hop a few pixels right after sliding in.
    val liveStatusTop = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()
    var statusTop by remember { mutableStateOf(liveStatusTop) }
    val currentStatusTop by rememberUpdatedState(liveStatusTop)
    LaunchedEffect(liveStatusTop) {
        if (progress() <= 0.02f || statusTop.value <= 0f) statusTop = liveStatusTop
    }
    val realBottomInset = WindowInsets.ime.union(WindowInsets.navigationBars).asPaddingValues().calculateBottomPadding()

    // The search field sits on top of the keyboard. The keyboard only arrives a moment after
    // Spotlight opens, so the field waits where the keyboard put it last time instead of starting
    // at the bottom of the screen and jumping up. That place is only held when the keyboard's
    // height is known; on the very first opening the field rides up with the keyboard.
    val imeNow = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    val keyboardUp = imeNow > 80.dp
    var reserveKeyboard by remember { mutableStateOf(SpotlightKeyboardHeight.load(context) > 0f) }
    var sawKeyboard by remember { mutableStateOf(false) }
    // Counts openings and closings, so delayed work can tell that it belongs to an earlier one.
    val openings = remember { intArrayOf(0) }
    LaunchedEffect(Unit) {
        // Reset when Spotlight closes (not when it opens), so the field is already in place in
        // the first frame of the next opening.
        androidx.compose.runtime.snapshotFlow { progress() > 0.02f }.collect {
            openings[0]++
            statusTop = currentStatusTop
            reserveKeyboard = SpotlightKeyboardHeight.load(context) > 0f
            sawKeyboard = false
        }
    }
    LaunchedEffect(keyboardUp) {
        if (keyboardUp) {
            sawKeyboard = true
        } else if (sawKeyboard) {
            // The keyboard was put away while Spotlight stays open (scrolling the results). Wait
            // a moment first: some keyboards report no height for a few frames while they
            // rearrange themselves.
            val opening = openings[0]
            kotlinx.coroutines.delay(700)
            if (opening == openings[0] && progress() > 0.02f) reserveKeyboard = false
        }
    }
    LaunchedEffect(focusToken) {
        // The keyboard was asked for and never came (a hardware keyboard): stop holding its place.
        if (focusToken != 0) {
            val opening = openings[0]
            kotlinx.coroutines.delay(3000)
            if (!sawKeyboard && opening == openings[0] && progress() > 0.02f) reserveKeyboard = false
        }
    }
    LaunchedEffect(imeNow) {
        if (keyboardUp) {
            // Remembered once it has stopped moving.
            kotlinx.coroutines.delay(400)
            SpotlightKeyboardHeight.save(context, imeNow.value)
        }
    }
    val heldKeyboard = SpotlightKeyboardHeight.load(context).dp
    val restInset = if (reserveKeyboard) heldKeyboard else realBottomInset
    // The field never jumps while it is visible: its resting place is taken at once only while
    // Spotlight is closed, and any later change glides.
    val insetAnim = remember { androidx.compose.animation.core.Animatable(restInset.value) }
    LaunchedEffect(restInset) {
        if (progress() <= 0.02f) {
            insetAnim.snapTo(restInset.value)
        } else {
            insetAnim.animateTo(
                restInset.value,
                androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            )
        }
    }
    // A keyboard taller than the held place pushes the field up with it, frame by frame.
    val bottomInset = maxOf(insetAnim.value.dp, realBottomInset)

    // New results start from the top. (The list otherwise keeps the row it was showing in place
    // while sections arrive above it, and the best results end up off screen.) Not while the
    // user is scrolling.
    LaunchedEffect(
        results.query,
        results.topHit != null,
        results.apps.size,
        results.settings.size,
        results.contacts.size,
        results.shortcuts.size,
        results.searchIn.size,
    ) {
        if (!listState.isScrollInProgress) runCatching { listState.scrollToItem(0) }
    }

    // The keyboard's search key opens the top hit (copies a calculation), or searches the web
    // when there is none.
    val submit: () -> Unit = submit@{
        if (trimmed.isEmpty()) return@submit
        val current = results
        when (val hit = if (current.query == trimmed) current.topHit else null) {
            is SpotlightTopHit.App -> resultActions.launchApp(hit.app, topHitBounds.rect)
            is SpotlightTopHit.Setting -> resultActions.openSetting(hit.setting)
            is SpotlightTopHit.Contact -> resultActions.openContact(hit.contact)
            is SpotlightTopHit.Answer -> resultActions.copyAnswer(hit.answer)
            null -> resultActions.searchWeb(trimmed, config?.webSearchUrl(trimmed))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind { drawRect(Color.Black, alpha = DIM_ALPHA * progress().coerceIn(0f, 1f)) }
            .pointerInput(Unit) {
                // Empty space: with nothing typed it closes Spotlight (like the reference design), otherwise it
                // only puts the keyboard away.
                detectTapGestures {
                    if (currentQuery.isEmpty()) actions.requestClose() else keyboard?.hide()
                }
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .graphicsLayer {
                    val p = progress()
                    alpha = p.coerceIn(0f, 1f)
                    translationY = -(1f - p) * slidePx
                }
                .nestedScroll(scrollConnection),
        ) {
            Spacer(Modifier.height(statusTop + 8.dp))
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp),
            ) {
                if (trimmed.isEmpty()) {
                    suggestionsSection(suggestions, actions)
                    recentSearchesSection(
                        recents = recents,
                        onSelect = { text -> field = TextFieldValue(text, TextRange(text.length)) },
                        onClear = {
                            recents = emptyList()
                            SpotlightRecentSearches.clear(context)
                        },
                    )
                } else {
                    resultsSections(
                        results,
                        trimmed,
                        config,
                        contactsPrompt,
                        topHitBounds,
                        resultActions,
                        if (contactsEmpty) {
                            {
                                runCatching {
                                    context.startActivity(
                                        android.content.Intent(
                                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            android.net.Uri.fromParts("package", context.packageName, null),
                                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                                Unit
                            }
                        } else {
                            null
                        },
                    )
                }
            }
            // The reference design: the field is at the bottom, riding on top of the keyboard.
            // The sheet slides down with the finger as it opens. The field does not: it cancels
            // that slide exactly and stays where it will end up, only fading in. (Moving with the
            // sheet read as a bounce against the rising keyboard; "rising into place" travelled a
            // fifth of the screen on a real pull.)
            Box(
                Modifier
                    .graphicsLayer {
                        translationY = (1f - progress()) * slidePx
                    },
            ) {
                SpotlightSearchBar(
                    value = field,
                    onValueChange = { field = it },
                    focusRequester = focusRequester,
                    onSubmit = submit,
                    actions = actions,
                )
            }
            Spacer(Modifier.height(bottomInset + 6.dp))
        }
    }
}

private fun String?.orEmptyString(): String = this ?: ""

// -------------------------------------------------------------------------------------------------
// Search field
// -------------------------------------------------------------------------------------------------

@Composable
private fun SpotlightSearchBar(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    focusRequester: FocusRequester,
    onSubmit: () -> Unit,
    actions: SpotlightActions,
) {
    // Dragging the field area up closes Spotlight, like dragging the results.
    val dragState = rememberDraggableState { delta -> actions.dragBy(delta) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .draggable(
                state = dragState,
                orientation = Orientation.Vertical,
                onDragStopped = { velocity -> actions.dragEnd(velocity) },
            )
            .padding(start = CardMargin, end = CardMargin - 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(FieldHeight)
                .clip(FieldShape)
                .background(FieldColor)
                .padding(start = 10.dp, end = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = PlaceholderText,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.text.isEmpty()) {
                    Text(
                        text = stringResource(R.string.ios_spotlight_search_hint),
                        style = FieldTextStyle.copy(color = PlaceholderText),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = FieldTextStyle,
                    cursorBrush = SolidColor(Accent),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Search,
                    ),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }
            if (value.text.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.Cancel,
                    contentDescription = stringResource(R.string.ios_spotlight_clear),
                    tint = PlaceholderText,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable(interactionSource = null, indication = null, role = Role.Button) {
                            onValueChange(TextFieldValue(""))
                        }
                        .padding(8.dp),
                )
            }
        }
        Text(
            text = stringResource(R.string.ios_spotlight_cancel),
            style = CancelTextStyle,
            maxLines = 1,
            modifier = Modifier
                .clickable(
                    interactionSource = null,
                    indication = null,
                    role = Role.Button,
                    onClick = actions::requestClose,
                )
                .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        )
    }
}

/**
 * Dragging the results up past their end closes Spotlight (following the finger, settling on
 * release); any scroll of the results puts the keyboard away, like the reference design.
 */
private class SpotlightScrollConnection(
    private val actions: SpotlightActions,
    private val hideKeyboard: () -> Unit,
) : NestedScrollConnection {

    private var closing = false
    private var keyboardHidden = false

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (!keyboardHidden && available.y != 0f) {
            keyboardHidden = true
            hideKeyboard()
        }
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
        keyboardHidden = false
        if (!closing) return Velocity.Zero
        closing = false
        actions.dragEnd(available.y)
        return available
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        keyboardHidden = false
        return Velocity.Zero
    }
}

// -------------------------------------------------------------------------------------------------
// Sections
// -------------------------------------------------------------------------------------------------

private fun LazyListScope.suggestionsSection(apps: List<AppInfo>, actions: SpotlightActions) {
    if (apps.isEmpty()) return
    item(key = "suggestions_header") { SectionHeader(stringResource(R.string.ios_spotlight_section_suggestions)) }
    item(key = "suggestions") {
        SpotlightCard {
            AppGrid(apps = apps, iconSize = SuggestionIconSize, actions = actions)
        }
    }
}

/** The last searches (newest first): tap one to run it again; "Clear" forgets them. */
private fun LazyListScope.recentSearchesSection(
    recents: List<String>,
    onSelect: (String) -> Unit,
    onClear: () -> Unit,
) {
    if (recents.isEmpty()) return
    item(key = "recents_header") {
        SectionHeader(
            text = stringResource(R.string.ios_spotlight_section_recent_searches),
            action = stringResource(R.string.ios_spotlight_recent_clear),
            onAction = onClear,
        )
    }
    item(key = "recents") {
        SpotlightCard {
            recents.take(SpotlightRecentSearches.MAX_ENTRIES).forEachIndexed { index, text ->
                if (index > 0) RowSeparator()
                ResultRow(onClick = { onSelect(text) }) {
                    Box(modifier = Modifier.size(TileSize), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = SecondaryText,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(RowLeadingGap))
                    RowTexts(title = text, subtitle = null)
                }
            }
        }
    }
}

private fun LazyListScope.resultsSections(
    results: SpotlightResults,
    query: String,
    config: SpotlightConfig?,
    contactsPrompt: ContactsPrompt?,
    topHitBounds: IconBounds,
    actions: SpotlightActions,
    /** Not null when contacts are allowed but none are visible: opens Orchard's App info. */
    onNoContacts: (() -> Unit)? = null,
) {
    results.topHit?.let { hit ->
        item(key = "top_hit_header") { SectionHeader(stringResource(R.string.ios_spotlight_section_top_hit)) }
        item(key = "top_hit") {
            SpotlightCard { TopHitRow(hit, topHitBounds, actions) }
        }
    }
    if (contactsPrompt != null) {
        item(key = "contacts_header") { SectionHeader(stringResource(R.string.ios_spotlight_section_contacts)) }
        item(key = "contacts_prompt") {
            SpotlightCard { ContactsPromptRow(contactsPrompt) }
        }
    } else if (onNoContacts != null) {
        item(key = "contacts_header") { SectionHeader(stringResource(R.string.ios_spotlight_section_contacts)) }
        item(key = "contacts_none") {
            SpotlightCard {
                ResultRow(onClick = onNoContacts, verticalPadding = 6.dp) {
                    Box(
                        modifier = Modifier
                            .size(AvatarSize)
                            .clip(CircleShape)
                            .background(Brush.verticalGradient(AvatarGradient)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(Modifier.width(RowLeadingGap))
                    RowTexts(
                        title = stringResource(R.string.ios_spotlight_contacts_none),
                        subtitle = stringResource(R.string.ios_spotlight_contacts_none_summary),
                    )
                }
            }
        }
    } else if (results.contacts.isNotEmpty()) {
        item(key = "contacts_header") { SectionHeader(stringResource(R.string.ios_spotlight_section_contacts)) }
        item(key = "contacts") {
            SpotlightCard {
                results.contacts.forEachIndexed { index, contact ->
                    key(contact.id) {
                        if (index > 0) RowSeparator(start = RowHorizontalPadding + AvatarSize + RowLeadingGap)
                        ContactRow(contact = contact, actions = actions, isTopHit = false)
                    }
                }
            }
        }
    }
    if (results.shortcuts.isNotEmpty()) {
        item(key = "shortcuts_header") { SectionHeader(stringResource(R.string.ios_spotlight_section_in_apps)) }
        item(key = "shortcuts") {
            SpotlightCard {
                results.shortcuts.forEachIndexed { index, shortcut ->
                    key(shortcut.key) {
                        if (index > 0) RowSeparator(start = RowHorizontalPadding + AvatarSize + RowLeadingGap)
                        ResultRow(onClick = { actions.openShortcut(shortcut) }) {
                            ShortcutIcon(shortcut = shortcut, size = AvatarSize)
                            Spacer(Modifier.width(RowLeadingGap))
                            RowTexts(title = shortcut.title, subtitle = shortcut.appName)
                        }
                    }
                }
            }
        }
    }
    if (results.apps.isNotEmpty()) {
        item(key = "apps_header") { SectionHeader(stringResource(R.string.ios_spotlight_section_applications)) }
        item(key = "apps") {
            SpotlightCard { AppGrid(apps = results.apps, iconSize = GridIconSize, actions = actions) }
        }
    }
    if (results.settings.isNotEmpty()) {
        item(key = "settings_header") { SectionHeader(stringResource(R.string.ios_spotlight_section_settings)) }
        item(key = "settings") {
            SpotlightCard {
                results.settings.forEachIndexed { index, setting ->
                    if (index > 0) RowSeparator()
                    ResultRow(onClick = { actions.openSetting(setting) }) {
                        SettingIcon(setting.entry, TileSize)
                        Spacer(Modifier.width(RowLeadingGap))
                        RowTexts(title = setting.title, subtitle = setting.parent)
                    }
                }
            }
        }
    }
    if (results.searchIn.isNotEmpty()) {
        item(key = "search_in_header") { SectionHeader(stringResource(R.string.ios_spotlight_section_search_in_apps)) }
        item(key = "search_in") {
            SpotlightCard {
                results.searchIn.forEachIndexed { index, target ->
                    key(target.target.flattenToShortString()) {
                        if (index > 0) RowSeparator()
                        ResultRow(onClick = { actions.searchInApp(target, query) }) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = PlaceholderText,
                                modifier = Modifier.size(TileSize),
                            )
                            Spacer(Modifier.width(RowLeadingGap))
                            RowTexts(
                                title = stringResource(R.string.ios_spotlight_search_in_app, target.title),
                                subtitle = query,
                            )
                        }
                    }
                }
            }
        }
    }
    item(key = "web_header") { SectionHeader(stringResource(R.string.ios_spotlight_section_search_web)) }
    item(key = "web") {
        SpotlightCard {
            val providerName = config?.webProviderName.orEmptyString()
            WebRow(
                text = query,
                subtitle = providerName.takeIf { it.isNotBlank() }
                    ?.let { stringResource(R.string.ios_spotlight_search_web_with, it) },
                onClick = { actions.searchWeb(query, config?.webSearchUrl(query)) },
            )
            results.webSuggestions.forEach { suggestion ->
                RowSeparator()
                WebRow(
                    text = suggestion,
                    subtitle = null,
                    onClick = { actions.searchWeb(suggestion, config?.webSearchUrl(suggestion)) },
                )
            }
        }
    }
}

/** A section title in capitals; with [action], a blue text button at its end (e.g. "Clear"). */
@Composable
private fun SectionHeader(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
    if (action == null || onAction == null) {
        Text(
            text = text.uppercase(Locale.getDefault()),
            style = HeaderTextStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = CardMargin + 4.dp, end = CardMargin, top = 18.dp, bottom = 7.dp),
        )
        return
    }
    // Same spacing as the plain header: the action's touch padding takes 6 dp of the margins.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = CardMargin + 4.dp, end = CardMargin - 2.dp, top = 12.dp, bottom = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text.uppercase(Locale.getDefault()),
            style = HeaderTextStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = action,
            style = HeaderActionTextStyle,
            maxLines = 1,
            modifier = Modifier
                .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onAction)
                .padding(6.dp),
        )
    }
}

@Composable
private fun SpotlightCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .padding(horizontal = CardMargin)
            .fillMaxWidth()
            .clip(CardShape)
            .background(CardColor),
        content = content,
    )
}

@Composable
private fun RowSeparator(start: Dp = RowHorizontalPadding + TileSize + RowLeadingGap) {
    Box(
        modifier = Modifier
            .padding(start = start)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(SeparatorColor),
    )
}

/** The picture an app gave its conversation or shortcut, loaded off the main thread. */
@Composable
private fun ShortcutIcon(shortcut: SpotlightShortcut, size: Dp) {
    val context = LocalContext.current
    val icon by produceState(SpotlightShortcuts.cachedIcon(shortcut.key), shortcut.key) {
        if (value == null) value = withContext(Dispatchers.IO) { SpotlightShortcuts.loadIcon(context, shortcut) }
    }
    val bitmap = icon
    if (bitmap != null) {
        Image(bitmap = bitmap, contentDescription = null, modifier = Modifier.size(size))
    } else {
        Box(Modifier.size(size).clip(CircleShape).background(Color.White.copy(alpha = 0.18f)))
    }
}

/** A full-width tappable row with the reference grey press highlight. */
@Composable
private fun ResultRow(
    onClick: () -> Unit,
    verticalPadding: Dp = 10.dp,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(interactionSource = null, indication = RowHighlight, role = Role.Button, onClick = onClick)
            .padding(horizontal = RowHorizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun RowScope.RowTexts(
    title: String,
    subtitle: String?,
    titleStyle: TextStyle = TitleTextStyle,
) {
    Column(modifier = Modifier.weight(1f)) {
        Text(text = title, style = titleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrBlank()) {
            Text(text = subtitle, style = SubtitleTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// -------------------------------------------------------------------------------------------------
// Rows and cells
// -------------------------------------------------------------------------------------------------

@Composable
private fun TopHitRow(hit: SpotlightTopHit, bounds: IconBounds, actions: SpotlightActions) {
    when (hit) {
        is SpotlightTopHit.App -> ResultRow(
            onClick = { actions.launchApp(hit.app, bounds.rect) },
            verticalPadding = 12.dp,
        ) {
            AppIconImage(
                app = hit.app,
                size = TopHitIconSize,
                modifier = Modifier.onGloballyPositioned(bounds::update),
            )
            Spacer(Modifier.width(14.dp))
            RowTexts(
                title = hit.app.title?.toString().orEmptyString(),
                subtitle = null,
                titleStyle = TopHitTitleTextStyle,
            )
        }

        is SpotlightTopHit.Setting -> ResultRow(
            onClick = { actions.openSetting(hit.setting) },
            verticalPadding = 12.dp,
        ) {
            Box(modifier = Modifier.size(TopHitIconSize), contentAlignment = Alignment.Center) {
                SettingIcon(hit.setting.entry, TopHitTileSize)
            }
            Spacer(Modifier.width(14.dp))
            RowTexts(
                title = hit.setting.title,
                subtitle = hit.setting.parent ?: stringResource(R.string.ios_spotlight_section_settings),
                titleStyle = TopHitTitleTextStyle,
            )
        }

        is SpotlightTopHit.Contact -> ContactRow(contact = hit.contact, actions = actions, isTopHit = true)

        is SpotlightTopHit.Answer -> AnswerRow(answer = hit.answer, onClick = { actions.copyAnswer(hit.answer) })
    }
}

/** A calculation or conversion: the question in gray, "= answer" big; tapping copies the answer. */
@Composable
private fun AnswerRow(answer: SpotlightAnswer, onClick: () -> Unit) {
    val isCalculation = answer.kind == SpotlightAnswer.Kind.CALCULATION
    ResultRow(onClick = onClick, verticalPadding = 12.dp) {
        Box(modifier = Modifier.size(TopHitIconSize), contentAlignment = Alignment.Center) {
            IosIconTile(
                painter = rememberVectorPainter(if (isCalculation) Icons.Rounded.Calculate else Icons.Rounded.Straighten),
                color = if (isCalculation) CalculatorColor else ConversionColor,
                size = TopHitTileSize,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = answer.expression,
                style = AnswerExpressionTextStyle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.ios_spotlight_answer_result, answer.result),
                style = AnswerTextStyle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = Icons.Rounded.ContentCopy,
            contentDescription = stringResource(R.string.ios_spotlight_copy),
            tint = SecondaryText,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * A contact: avatar, name (and number), round message / call buttons when it has a number.
 * Tapping the row opens the contact. As the Top Hit it is bigger, like the other top hits.
 */
@Composable
private fun ContactRow(contact: SpotlightContact, actions: SpotlightActions, isTopHit: Boolean) {
    val phone = contact.phone?.takeIf { it.isNotBlank() }
    ResultRow(
        onClick = { actions.openContact(contact) },
        verticalPadding = when {
            isTopHit -> 12.dp
            // The buttons' touch targets are taller than the avatar.
            phone != null -> 6.dp
            else -> 10.dp
        },
    ) {
        ContactAvatar(contact, if (isTopHit) TopHitIconSize else AvatarSize)
        Spacer(Modifier.width(if (isTopHit) 14.dp else RowLeadingGap))
        RowTexts(
            title = contact.name,
            subtitle = if (isTopHit) phone ?: stringResource(R.string.ios_spotlight_kind_contact) else phone,
            titleStyle = if (isTopHit) TopHitTitleTextStyle else TitleTextStyle,
        )
        if (phone != null) {
            Spacer(Modifier.width(4.dp))
            ContactActionButton(
                icon = Icons.Rounded.ChatBubble,
                label = stringResource(R.string.ios_spotlight_contact_message),
                onClick = { actions.messageContact(contact) },
            )
            ContactActionButton(
                icon = Icons.Rounded.Phone,
                label = stringResource(R.string.ios_spotlight_contact_call),
                onClick = { actions.callContact(contact) },
            )
        }
    }
}

/** A round translucent button with a white glyph, inside a larger touch target. */
@Composable
private fun ContactActionButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .size(ActionTouchSize)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(ActionButtonSize)
                .clip(CircleShape)
                .background(if (pressed) ActionButtonPressedColor else ActionButtonColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Shown once while contacts can't be searched: tap to allow, × to never see it again. */
@Composable
private fun ContactsPromptRow(prompt: ContactsPrompt) {
    ResultRow(onClick = prompt.allow, verticalPadding = 6.dp) {
        Box(
            modifier = Modifier
                .size(AvatarSize)
                .clip(CircleShape)
                .background(Brush.verticalGradient(AvatarGradient)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.width(RowLeadingGap))
        RowTexts(
            title = stringResource(R.string.ios_spotlight_contacts_allow),
            subtitle = stringResource(R.string.ios_spotlight_contacts_allow_summary),
            titleStyle = TitleTextStyle.copy(color = Accent),
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.ios_spotlight_contacts_not_now),
            tint = SecondaryText,
            modifier = Modifier
                .size(ActionTouchSize)
                .clip(CircleShape)
                .clickable(interactionSource = null, indication = RowHighlight, role = Role.Button, onClick = prompt.dismiss)
                .padding(12.dp),
        )
    }
}

/** Up to two rows of four labeled app icons. */
@Composable
private fun AppGrid(apps: List<AppInfo>, iconSize: Dp, actions: SpotlightActions) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 8.dp),
    ) {
        apps.chunked(GRID_COLUMNS).forEach { row ->
            Row(modifier = Modifier.fillMaxWidth()) {
                row.forEach { app ->
                    AppIconCell(
                        app = app,
                        iconSize = iconSize,
                        onClick = { bounds -> actions.launchApp(app, bounds) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(GRID_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun AppIconCell(
    app: AppInfo,
    iconSize: Dp,
    onClick: (Rect?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bounds = remember { IconBounds() }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Column(
        modifier = modifier
            .clickable(interactionSource = interactionSource, indication = null, role = Role.Button) {
                onClick(bounds.rect)
            }
            .graphicsLayer { alpha = if (pressed) PRESSED_ALPHA else 1f }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AppIconImage(
            app = app,
            size = iconSize,
            modifier = Modifier.onGloballyPositioned(bounds::update),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = app.title?.toString().orEmptyString(),
            style = IconLabelTextStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
        )
    }
}

/** The app's launcher icon, exactly as the home screen draws it (icon theme, badges). */
@Composable
private fun AppIconImage(app: AppInfo, size: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val drawable = remember(app) { runCatching { app.newIcon(context) }.getOrNull() }
    Image(
        painter = rememberDrawablePainter(drawable),
        contentDescription = null,
        modifier = modifier.size(size),
    )
}

@Composable
private fun SettingIcon(entry: HubEntry, size: Dp) {
    when (val icon = entry.icon) {
        is HubIcon.Vector -> IosIconTile(painter = rememberVectorPainter(icon.image), color = entry.color, size = size)
        is HubIcon.Resource -> IosIconTile(painter = painterResource(id = icon.id), color = entry.color, size = size)
        HubIcon.OwnApp -> IosOwnAppIcon(size = size)
    }
}

/** The contact's photo, or its initials on a gray gradient (like the reference design). */
@Composable
private fun ContactAvatar(contact: SpotlightContact, size: Dp) {
    val context = LocalContext.current
    val photoUri = contact.photoUri?.takeIf { it.isNotBlank() }
    val photo by produceState(photoUri?.let { SpotlightContacts.cachedPhoto(it) }, photoUri) {
        // Also resets the photo when this row shows another contact.
        value = photoUri?.let { SpotlightContacts.cachedPhoto(it) }
        if (photoUri == null || value != null) return@produceState
        value = withContext(Dispatchers.IO) { SpotlightContacts.loadPhoto(context, photoUri) }
    }
    val initialsSize = with(LocalDensity.current) { (size * 0.4f).toSp() }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(Brush.verticalGradient(AvatarGradient)),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap: ImageBitmap? = photo
        val letters = initials(contact.name)
        when {
            bitmap != null -> Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )

            letters.isNotEmpty() -> Text(
                text = letters,
                style = AvatarTextStyle.copy(fontSize = initialsSize),
                maxLines = 1,
            )

            else -> Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(size * 0.6f),
            )
        }
    }
}

/** "John Appleseed" → "JA"; words that don't start with a letter are skipped. */
private fun initials(name: String): String = name.trim()
    .split(Regex("\\s+"))
    .mapNotNull { word -> word.firstOrNull()?.takeIf { it.isLetter() } }
    .take(2)
    .joinToString("") { it.uppercaseChar().toString() }

@Composable
private fun WebRow(text: String, subtitle: String?, onClick: () -> Unit) {
    ResultRow(onClick = onClick) {
        Box(
            modifier = Modifier
                .size(TileSize)
                .clip(RoundedCornerShape(7.dp))
                .background(Accent),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(RowLeadingGap))
        RowTexts(title = text, subtitle = subtitle)
        Icon(
            imageVector = Icons.Rounded.NorthEast,
            contentDescription = null,
            tint = SecondaryText,
            modifier = Modifier.size(16.dp),
        )
    }
}

/** How tall the keyboard was the last time Spotlight had it up, in dp (0 = not known yet). */
private object SpotlightKeyboardHeight {
    private const val FILE = "orchard_spotlight_keyboard"
    private const val KEY = "height_dp"
    private var cached = -1f

    fun load(context: android.content.Context): Float {
        if (cached < 0f) {
            cached = runCatching {
                context.getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE).getFloat(KEY, 0f)
            }.getOrDefault(0f)
        }
        return cached
    }

    fun save(context: android.content.Context, heightDp: Float) {
        if (kotlin.math.abs(heightDp - cached) < 1f) return
        cached = heightDp
        runCatching {
            context.getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE).edit().putFloat(KEY, heightDp).apply()
        }
    }
}
