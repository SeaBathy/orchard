package app.lawnchair.ios.widgets

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.LruCache
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.RemoveCircle
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.lifecycle.lifecycleScope
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.isIosDark
import app.lawnchair.ui.theme.LawnchairTheme
import com.android.launcher3.R
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * People picker of the Favorites widgets ([IosContactsWidgetProvider]): an Orchard card over the
 * dimmed home screen.
 *
 * Without contacts access it first explains, in plain words, why the widget needs it ("Show Your
 * Favorite People") and asks for READ_CONTACTS only when the user taps Continue (this is the only
 * place the permission is requested). Once allowed, it lists the people on the widget (up to 4,
 * or 8 on the medium widget; the favorites of the Contacts app until someone is chosen), then the
 * favorites and everyone with a phone number, with a search field. Tapping a person adds or
 * removes them; Done saves the choice and refreshes the widgets.
 *
 * It's the widgets' configure activity (optional, so hosts add the widget without it) and is also
 * opened by tapping a widget that has no one to show. Done / Not Now return RESULT_OK; Cancel and
 * Back return RESULT_CANCELED.
 */
class IosContactsConfigActivity : ComponentActivity() {

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var capacity = IosContactsWidgetProvider.SMALL_CAPACITY
    private val store by lazy { IosContactsStore(this) }

    private val access = mutableStateOf(ContactsAccess.NEEDED)

    /** Everyone that can be picked; null while loading. */
    private val contacts = mutableStateOf<List<IosContact>?>(null)

    /** The people on the widget, in order. */
    private val selection = mutableStateListOf<IosContact>()

    /** Whether the user changed the selection (else a favorites-following widget stays so). */
    private var changed = false
    private var loading = false
    private var restoredSelection: ArrayList<String>? = null
    private var permissionRequestedAt = 0L

    /** Small contact photos of the list rows. */
    private val thumbnails = LruCache<Long, ImageBitmap>(THUMBNAIL_CACHE_SIZE)

    private val requestPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            onAccessGranted()
        } else {
            // A denial that comes back instantly means no prompt was shown ("Don't ask again").
            val deniedWithoutPrompt = permissionRequestedAt != 0L &&
                SystemClock.elapsedRealtime() - permissionRequestedAt < AUTO_DENIAL_THRESHOLD_MS &&
                !shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)
            access.value = if (deniedWithoutPrompt) ContactsAccess.BLOCKED else ContactsAccess.DENIED
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // Until Done / Not Now, leaving cancels (a host that requires the configuration then
        // removes the widget again).
        setResult(RESULT_CANCELED, resultData())
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        capacity = IosContactsWidgetProvider.capacityOf(this, appWidgetId)
        if (savedInstanceState != null) {
            restoredSelection = savedInstanceState.getStringArrayList(STATE_SELECTION)
            changed = savedInstanceState.getBoolean(STATE_CHANGED)
        }
        if (IosContactsWidgetProvider.hasContactsPermission(this)) {
            access.value = ContactsAccess.GRANTED
            load()
        }

        enableEdgeToEdge()
        setContent {
            LawnchairTheme {
                ContactsConfigScreen(
                    access = access.value,
                    capacity = capacity,
                    contacts = contacts.value,
                    selection = selection,
                    thumbnail = ::thumbnail,
                    onContinue = ::requestAccess,
                    onOpenSettings = ::openAppSettings,
                    onNotNow = ::notNow,
                    onAdd = ::add,
                    onRemove = ::remove,
                    onDone = ::done,
                    onCancel = ::finish,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Back from the app's settings page with access turned on.
        if (access.value != ContactsAccess.GRANTED && IosContactsWidgetProvider.hasContactsPermission(this)) {
            onAccessGranted()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val chosen = if (contacts.value != null) {
            ArrayList(selection.map { it.lookupUri.toString() })
        } else {
            restoredSelection
        }
        chosen?.let { outState.putStringArrayList(STATE_SELECTION, it) }
        outState.putBoolean(STATE_CHANGED, changed)
    }

    private fun requestAccess() {
        permissionRequestedAt = SystemClock.elapsedRealtime()
        requestPermission.launch(Manifest.permission.READ_CONTACTS)
    }

    private fun onAccessGranted() {
        access.value = ContactsAccess.GRANTED
        // The widgets can show the favorites right away, even if the user cancels here.
        IosContactsWidgetProvider.requestUpdate(this)
        load()
    }

    private fun load() {
        if (loading) return
        loading = true
        val restored = restoredSelection
        lifecycleScope.launch {
            val context = this@IosContactsConfigActivity
            val (everyone, chosen) = withContext(Dispatchers.IO) {
                val everyone = IosContactsData.all(context)
                val chosenUris = restored ?: store.people(appWidgetId)
                val chosen = chosenUris?.mapNotNull { IosContactsData.resolve(context, Uri.parse(it)) }
                    ?: IosContactsData.favorites(context, capacity)
                everyone to chosen
            }
            selection.clear()
            selection.addAll(chosen.distinctBy { it.id }.take(capacity))
            contacts.value = everyone
        }
    }

    private fun add(contact: IosContact) {
        if (selection.any { it.id == contact.id }) return
        if (selection.size >= capacity) {
            Toast.makeText(this, getString(R.string.ios_widget_contacts_config_limit, capacity), Toast.LENGTH_LONG).show()
            return
        }
        selection.add(contact)
        changed = true
    }

    private fun remove(contact: IosContact) {
        if (selection.removeAll { it.id == contact.id }) changed = true
    }

    private fun done() {
        if (isFinishing) return
        if (access.value == ContactsAccess.GRANTED && contacts.value != null && changed) {
            store.savePeople(appWidgetId, selection.map { it.lookupUri.toString() })
        }
        IosContactsWidgetProvider.requestUpdate(this)
        setResult(RESULT_OK, resultData())
        finish()
    }

    /** Keeps the widget (it then shows "Tap to choose people") without asking for access. */
    private fun notNow() {
        setResult(RESULT_OK, resultData())
        finish()
    }

    private fun openAppSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: ActivityNotFoundException) {
            // No settings app to send the user to; the message stays.
        }
    }

    /** Loads (off the main thread) and caches a contact's small photo; null if it has none. */
    private suspend fun thumbnail(contact: IosContact): ImageBitmap? {
        if (!contact.hasPhoto) return null
        thumbnails.get(contact.id)?.let { return it }
        val sizePx = (THUMBNAIL_SIZE_DP * resources.displayMetrics.density).toInt().coerceAtLeast(48)
        val bitmap = withContext(Dispatchers.IO) {
            IosContactsData.photo(this@IosContactsConfigActivity, contact.id, sizePx, highRes = false)?.let { source ->
                IosContactsData.circleCrop(source, sizePx).also { if (it !== source) source.recycle() }.asImageBitmap()
            }
        } ?: return null
        thumbnails.put(contact.id, bitmap)
        return bitmap
    }

    private fun resultData() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)

    internal enum class ContactsAccess { NEEDED, DENIED, BLOCKED, GRANTED }

    private companion object {
        const val STATE_SELECTION = "selection"
        const val STATE_CHANGED = "changed"
        const val AUTO_DENIAL_THRESHOLD_MS = 400L
        const val THUMBNAIL_SIZE_DP = 44f
        const val THUMBNAIL_CACHE_SIZE = 120
    }
}

/** reference system colours of a grouped sheet (light / dark). */
private class IosContactsConfigColors(dark: Boolean) {
    val scrim = Color.Black.copy(alpha = 0.4f)
    val sheet = if (dark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
    val row = if (dark) Color(0xFF2C2C2E) else Color(0xFFFFFFFF)
    val label = if (dark) Color(0xFFFFFFFF) else Color(0xFF000000)
    val secondary = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val separator = if (dark) Color(0xFF38383A) else Color(0xFFC6C6C8)
    val fill = if (dark) Color(0x3D767680) else Color(0x1F767680)
    val accent = if (dark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val destructive = if (dark) Color(0xFFFF453A) else Color(0xFFFF3B30)
    val disabled = if (dark) Color(0x4DEBEBF5) else Color(0x4D3C3C43)
    val monogramTop = Color(0xFFA5ABB8)
    val monogramBottom = Color(0xFF828691)
}

/** Body text a little larger than the reference design's 17pt: the widget is meant for older users. */
private val RowText = IosTextStyles.Body.copy(fontSize = 18.sp, lineHeight = 24.sp)

@Composable
private fun ContactsConfigScreen(
    access: IosContactsConfigActivity.ContactsAccess,
    capacity: Int,
    contacts: List<IosContact>?,
    selection: List<IosContact>,
    thumbnail: suspend (IosContact) -> ImageBitmap?,
    onContinue: () -> Unit,
    onOpenSettings: () -> Unit,
    onNotNow: () -> Unit,
    onAdd: (IosContact) -> Unit,
    onRemove: (IosContact) -> Unit,
    onDone: () -> Unit,
    onCancel: () -> Unit,
) {
    val dark = isIosDark
    val colors = remember(dark) { IosContactsConfigColors(dark) }
    val granted = access == IosContactsConfigActivity.ContactsAccess.GRANTED

    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(durationMillis = 220)) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = appear.value }
            .background(colors.scrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onCancel,
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(16.dp),
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    val scale = 0.94f + 0.06f * appear.value
                    scaleX = scale
                    scaleY = scale
                }
                .clip(RoundedCornerShape(22.dp))
                .background(colors.sheet)
                // Taps on the card must not reach the scrim behind it (which cancels).
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            ConfigSheetHeader(colors = colors, doneEnabled = granted && contacts != null, onCancel = onCancel, onDone = onDone)
            if (granted) {
                PeopleList(
                    colors = colors,
                    capacity = capacity,
                    contacts = contacts,
                    selection = selection,
                    thumbnail = thumbnail,
                    onAdd = onAdd,
                    onRemove = onRemove,
                    modifier = Modifier.weight(1f, fill = false),
                )
            } else {
                AccessExplanation(
                    colors = colors,
                    access = access,
                    onContinue = onContinue,
                    onOpenSettings = onOpenSettings,
                    onNotNow = onNotNow,
                )
            }
        }
    }
}

/** "Cancel", the title and "Done", like the top of a reference sheet. */
@Composable
private fun ConfigSheetHeader(colors: IosContactsConfigColors, doneEnabled: Boolean, onCancel: () -> Unit, onDone: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 8.dp),
    ) {
        SheetHeaderButton(
            text = stringResource(R.string.ios_widget_contacts_config_cancel),
            color = colors.accent,
            fontWeight = FontWeight.Normal,
            enabled = true,
            onClick = onCancel,
            modifier = Modifier.align(Alignment.CenterStart),
        )
        Text(
            text = stringResource(R.string.ios_widget_contacts_config_title),
            style = IosTextStyles.NavTitle.copy(fontSize = 18.sp),
            color = colors.label,
            maxLines = 1,
            modifier = Modifier.align(Alignment.Center),
        )
        SheetHeaderButton(
            text = stringResource(R.string.ios_widget_contacts_config_done),
            color = if (doneEnabled) colors.accent else colors.disabled,
            fontWeight = FontWeight.SemiBold,
            enabled = doneEnabled,
            onClick = onDone,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun SheetHeaderButton(
    text: String,
    color: Color,
    fontWeight: FontWeight,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Text(
        text = text,
        style = RowText.copy(fontWeight = fontWeight),
        color = color,
        maxLines = 1,
        modifier = modifier
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .alpha(if (pressed) 0.35f else 1f)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    )
}

/** Why contacts access is needed, with Continue (asks), or Open Settings once it's blocked. */
@Composable
private fun AccessExplanation(
    colors: IosContactsConfigColors,
    access: IosContactsConfigActivity.ContactsAccess,
    onContinue: () -> Unit,
    onOpenSettings: () -> Unit,
    onNotNow: () -> Unit,
) {
    val blocked = access == IosContactsConfigActivity.ContactsAccess.BLOCKED
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 20.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(Brush.verticalGradient(listOf(colors.monogramTop, colors.monogramBottom))),
        ) {
            Icon(
                imageVector = Icons.Rounded.Group,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(48.dp),
            )
        }
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = stringResource(R.string.ios_widget_contacts_config_access_title),
            style = IosTextStyles.LargeTitle.copy(fontSize = 26.sp, lineHeight = 32.sp),
            color = colors.label,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.ios_widget_contacts_config_access_body),
            style = RowText,
            color = colors.secondary,
            textAlign = TextAlign.Center,
        )
        val problem = when (access) {
            IosContactsConfigActivity.ContactsAccess.DENIED -> R.string.ios_widget_contacts_config_access_denied
            IosContactsConfigActivity.ContactsAccess.BLOCKED -> R.string.ios_widget_contacts_config_access_blocked
            else -> null
        }
        if (problem != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(problem),
                style = IosTextStyles.Body.copy(fontSize = 16.sp),
                color = colors.destructive,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(modifier = Modifier.height(24.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.accent)
                .clickable(role = Role.Button, onClick = if (blocked) onOpenSettings else onContinue)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = stringResource(
                    if (blocked) R.string.ios_widget_contacts_config_open_settings else R.string.ios_widget_contacts_config_continue,
                ),
                style = RowText.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.ios_widget_contacts_config_not_now),
            style = RowText,
            color = colors.accent,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onNotNow)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun PeopleList(
    colors: IosContactsConfigColors,
    capacity: Int,
    contacts: List<IosContact>?,
    selection: List<IosContact>,
    thumbnail: suspend (IosContact) -> ImageBitmap?,
    onAdd: (IosContact) -> Unit,
    onRemove: (IosContact) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val selectedIds = selection.mapTo(HashSet()) { it.id }
    val search = query.trim()
    val available = contacts.orEmpty().filter { it.id !in selectedIds }
    val favorites = if (search.isEmpty()) available.filter { it.starred } else emptyList()
    val others = if (search.isEmpty()) {
        available
    } else {
        available.filter { it.displayName.contains(search, ignoreCase = true) }
    }

    LazyColumn(modifier = modifier.fillMaxWidth()) {
        item {
            SectionTitle(stringResource(R.string.ios_widget_contacts_config_selected_header, selection.size, capacity), colors)
        }
        if (selection.isEmpty()) {
            item { SectionFootnote(stringResource(R.string.ios_widget_contacts_config_selected_empty), colors) }
        } else {
            groupRows("selected", selection) { contact, first, last ->
                PersonRow(contact, colors, first, last, thumbnail, selected = true, onClick = { onRemove(contact) })
            }
        }
        item {
            Spacer(modifier = Modifier.height(18.dp))
            PeopleSearchField(query = query, onQueryChange = { query = it }, colors = colors)
        }
        when {
            contacts == null -> item { SectionFootnote(stringResource(R.string.ios_widget_contacts_config_loading), colors) }
            contacts.isEmpty() -> item { SectionFootnote(stringResource(R.string.ios_widget_contacts_config_no_contacts), colors) }
            others.isEmpty() && search.isNotEmpty() -> item {
                SectionFootnote(stringResource(R.string.ios_widget_contacts_config_no_results), colors)
            }
        }
        if (favorites.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.ios_widget_contacts_config_favorites_header), colors) }
            groupRows("favorites", favorites) { contact, first, last ->
                PersonRow(contact, colors, first, last, thumbnail, selected = false, onClick = { onAdd(contact) })
            }
        }
        if (others.isNotEmpty()) {
            if (search.isEmpty()) {
                item { SectionTitle(stringResource(R.string.ios_widget_contacts_config_all_header), colors) }
            } else {
                item { Spacer(modifier = Modifier.height(12.dp)) }
            }
            groupRows("all", others) { contact, first, last ->
                PersonRow(contact, colors, first, last, thumbnail, selected = false, onClick = { onAdd(contact) })
            }
        }
        item { Spacer(modifier = Modifier.height(24.dp)) }
    }
}

/**
 * Rows of one rounded group (rounded top on the first row, bottom on the last). [section] keeps
 * the item keys unique, as a favorite is listed both under Favorites and All Contacts.
 */
private fun LazyListScope.groupRows(
    section: String,
    people: List<IosContact>,
    row: @Composable (contact: IosContact, first: Boolean, last: Boolean) -> Unit,
) {
    itemsIndexed(people, key = { _, contact -> "$section-${contact.id}" }) { index, contact ->
        row(contact, index == 0, index == people.lastIndex)
    }
}

@Composable
private fun SectionTitle(text: String, colors: IosContactsConfigColors) {
    Text(
        text = text.uppercase(Locale.getDefault()),
        style = IosTextStyles.Footnote.copy(fontSize = 14.sp),
        color = colors.secondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 18.dp, bottom = 7.dp),
    )
}

@Composable
private fun SectionFootnote(text: String, colors: IosContactsConfigColors) {
    Text(
        text = text,
        style = IosTextStyles.Footnote.copy(fontSize = 15.sp, lineHeight = 20.sp),
        color = colors.secondary,
        modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 7.dp),
    )
}

@Composable
private fun PersonRow(
    contact: IosContact,
    colors: IosContactsConfigColors,
    first: Boolean,
    last: Boolean,
    thumbnail: suspend (IosContact) -> ImageBitmap?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val top = if (first) 12.dp else 0.dp
    val bottom = if (last) 12.dp else 0.dp
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
            .background(colors.row),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 62.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            PersonAvatar(contact, colors, thumbnail)
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = contact.displayName,
                style = RowText,
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.RemoveCircle,
                    contentDescription = stringResource(R.string.ios_widget_contacts_config_remove, contact.displayName),
                    tint = colors.destructive,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        if (!last) RowSeparator(colors, inset = 74.dp)
    }
}

@Composable
private fun PersonAvatar(contact: IosContact, colors: IosContactsConfigColors, thumbnail: suspend (IosContact) -> ImageBitmap?) {
    var photo by remember(contact.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(contact.id) { photo = thumbnail(contact) }
    val loaded = photo
    if (loaded != null) {
        Image(bitmap = loaded, contentDescription = null, modifier = Modifier.size(44.dp))
        return
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(colors.monogramTop, colors.monogramBottom))),
    ) {
        val initials = remember(contact.displayName) { IosContactsData.initials(contact.displayName) }
        if (initials.isNotEmpty()) {
            Text(
                text = initials,
                style = IosTextStyles.Body.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1,
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Group,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun RowSeparator(colors: IosContactsConfigColors, inset: Dp) {
    Box(
        modifier = Modifier
            .padding(start = inset)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(colors.separator),
    )
}

/** Orchard search field: grey rounded box, magnifier, clear button while there's text. */
@Composable
private fun PeopleSearchField(query: String, onQueryChange: (String) -> Unit, colors: IosContactsConfigColors) {
    val keyboardController = LocalSoftwareKeyboardController.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.fill)
            .padding(start = 10.dp, end = 4.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = colors.secondary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.ios_widget_contacts_config_search_hint),
                    style = RowText,
                    color = colors.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = RowText.copy(color = colors.label),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Cancel,
                contentDescription = stringResource(R.string.ios_widget_contacts_config_search_clear),
                tint = colors.secondary,
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .clickable { onQueryChange("") }
                    .padding(7.dp),
            )
        }
    }
}
