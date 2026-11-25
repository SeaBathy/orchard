package app.lawnchair.ios.widgets

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.WorkerThread
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
 * The sheet opened by tapping a person on the Favorites widget ([IosContactsWidgetProvider]): an
 * Orchard action sheet over the dimmed home screen with the person's photo and name, then
 * Call, Message, Video Call (one row per app that offers it for this person, e.g. WhatsApp or
 * Google Meet) and Open Contact, and a separate Cancel button. Rows are large for older users.
 *
 * Call opens the dialer with the number filled in (ACTION_DIAL, so no CALL_PHONE and no call is
 * ever placed without the user pressing the green button); Message opens the SMS app. The number
 * used is the contact's default one, else a mobile number, else the first one.
 *
 * The person comes as the intent's data (a contacts lookup URI). Not exported: only the widget's
 * PendingIntents start it.
 */
class IosContactsActionActivity : ComponentActivity() {

    private val sheet = mutableStateOf<ContactSheet?>(null)
    private val missing = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lookupUri = intent?.data
        if (lookupUri == null) {
            finish()
            return
        }
        if (!IosContactsWidgetProvider.hasContactsPermission(this)) {
            // Access was revoked since the widget was drawn: refresh it (it then offers the picker).
            IosContactsWidgetProvider.requestUpdate(this)
            finish()
            return
        }

        enableEdgeToEdge()
        setContent {
            LawnchairTheme {
                ContactSheetScreen(
                    sheet = sheet.value,
                    missing = missing.value,
                    onAction = ::perform,
                    onDismiss = ::finish,
                )
            }
        }
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { load(lookupUri) }
            if (loaded == null) {
                missing.value = true
                // The person is gone: let the widget drop them.
                IosContactsWidgetProvider.requestUpdate(this@IosContactsActionActivity)
            } else {
                sheet.value = loaded
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // A sheet: leaving it (Home, Recents, an action's app opening) dismisses it.
        if (!isChangingConfigurations) finish()
    }

    private fun perform(action: SheetAction) {
        try {
            startActivity(Intent(action.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.ios_widget_contacts_action_unavailable, Toast.LENGTH_SHORT).show()
        } catch (e: SecurityException) {
            Toast.makeText(this, R.string.ios_widget_contacts_action_unavailable, Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    @WorkerThread
    private fun load(lookupUri: Uri): ContactSheet? {
        val contact = IosContactsData.resolve(this, lookupUri) ?: return null
        val photoPx = (PHOTO_SIZE_DP * resources.displayMetrics.density).toInt().coerceIn(96, 300)
        val source = if (contact.hasPhoto) IosContactsData.photo(this, contact.id, photoPx, highRes = true) else null
        val photo = if (source != null) {
            IosContactsData.circleCrop(source, photoPx).also { if (it !== source) source.recycle() }
        } else {
            IosContactsData.monogram(this, contact.displayName, photoPx)
        }

        val phone = defaultPhone(contact.id)
        val actions = ArrayList<SheetAction>()
        if (phone != null) {
            actions += SheetAction(
                ActionKind.CALL,
                getString(R.string.ios_widget_contacts_action_call),
                Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone.number, null)),
            )
            actions += SheetAction(
                ActionKind.MESSAGE,
                getString(R.string.ios_widget_contacts_action_message),
                Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", phone.number, null)),
            )
        }
        actions += videoActions(contact.id, phone?.number)
        actions += SheetAction(
            ActionKind.OPEN,
            getString(R.string.ios_widget_contacts_action_open),
            Intent(Intent.ACTION_VIEW, contact.lookupUri),
        )
        return ContactSheet(
            name = contact.displayName,
            photo = photo.asImageBitmap(),
            phoneLine = phone?.let { listOfNotNull(it.label, it.number).joinToString("  ") },
            actions = actions.filter { resolves(it.intent) },
        )
    }

    private class PhoneNumber(val number: String, val label: String?)

    /** The default number, else a mobile one, else the first one. */
    private fun defaultPhone(contactId: Long): PhoneNumber? {
        try {
            contentResolver.query(
                Phone.CONTENT_URI,
                arrayOf(Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.IS_SUPER_PRIMARY, Phone.IS_PRIMARY),
                "${Phone.CONTACT_ID} = ?",
                arrayOf(contactId.toString()),
                null,
            )?.use { cursor ->
                var best: PhoneNumber? = null
                var bestScore = -1
                while (cursor.moveToNext()) {
                    val number = cursor.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                    val type = cursor.getInt(1)
                    val score = when {
                        cursor.getInt(3) != 0 -> 3
                        cursor.getInt(4) != 0 -> 2
                        type == Phone.TYPE_MOBILE -> 1
                        else -> 0
                    }
                    if (score > bestScore) {
                        bestScore = score
                        val label = Phone.getTypeLabel(resources, type, cursor.getString(2))?.toString()
                        best = PhoneNumber(number, label?.lowercase(Locale.getDefault()))
                    }
                }
                return best
            }
        } catch (e: RuntimeException) {
            // Access revoked or provider error: no number.
        }
        return null
    }

    /**
     * Video calls offered for this person: apps like WhatsApp, Telegram, Signal or Google Meet add
     * data rows with their own MIME type to the contact (the Contacts app shows them as "Video
     * call"); viewing such a row starts the call in that app. Falls back to Meet's call intent.
     */
    private fun videoActions(contactId: Long, number: String?): List<SheetAction> {
        val result = ArrayList<SheetAction>()
        val packages = HashSet<String>()
        try {
            contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data._ID, ContactsContract.Data.MIMETYPE),
                "${ContactsContract.Data.CONTACT_ID} = ?",
                arrayOf(contactId.toString()),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext() && result.size < MAX_VIDEO_ACTIONS) {
                    val mimeType = cursor.getString(1) ?: continue
                    if (!isVideoCallMimeType(mimeType)) continue
                    val intent = Intent(Intent.ACTION_VIEW)
                        .setDataAndType(ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, cursor.getLong(0)), mimeType)
                    val packageName = packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName ?: continue
                    if (!packages.add(packageName)) continue
                    result += SheetAction(ActionKind.VIDEO, videoLabel(packageName), intent)
                }
            }
        } catch (e: RuntimeException) {
            // Access revoked or provider error: no video call rows.
        }
        if (number != null && result.size < MAX_VIDEO_ACTIONS && MEET_PACKAGE !in packages) {
            val meet = Intent(MEET_ACTION_CALL, Uri.fromParts("tel", number, null)).setPackage(MEET_PACKAGE)
            if (resolves(meet)) result += SheetAction(ActionKind.VIDEO, videoLabel(MEET_PACKAGE), meet)
        }
        return result
    }

    private fun videoLabel(packageName: String): String {
        val appName = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
        return if (appName.isNullOrBlank()) {
            getString(R.string.ios_widget_contacts_action_video)
        } else {
            getString(R.string.ios_widget_contacts_action_video_app, appName)
        }
    }

    private fun resolves(intent: Intent): Boolean = try {
        packageManager.resolveActivity(intent, 0) != null
    } catch (e: RuntimeException) {
        false
    }

    internal enum class ActionKind { CALL, MESSAGE, VIDEO, OPEN }

    internal class SheetAction(val kind: ActionKind, val label: String, val intent: Intent)

    internal class ContactSheet(
        val name: String,
        val photo: ImageBitmap,
        /** e.g. "mobile  +1 555 0100", null without a phone number. */
        val phoneLine: String?,
        val actions: List<SheetAction>,
    )

    companion object {
        private const val REQUEST_CODE = 0x105CC0A0
        private const val PHOTO_SIZE_DP = 84f
        private const val MAX_VIDEO_ACTIONS = 2

        private const val MEET_PACKAGE = "com.google.android.apps.tachyon"
        private const val MEET_ACTION_CALL = "com.google.android.apps.tachyon.action.CALL"
        private const val MEET_MIME_TYPE = "vnd.android.cursor.item/com.google.android.apps.tachyon.phone"

        private fun isVideoCallMimeType(mimeType: String): Boolean {
            val lower = mimeType.lowercase(Locale.ROOT)
            return "video" in lower || lower == MEET_MIME_TYPE
        }

        /** Opens the sheet for a person (the contacts lookup URI makes one PendingIntent per person). */
        internal fun pendingIntent(context: Context, lookupUri: Uri): PendingIntent = PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            Intent(context, IosContactsActionActivity::class.java)
                .setData(lookupUri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/** reference action sheet colours (light / dark). */
private class IosContactsSheetColors(dark: Boolean) {
    val scrim = Color.Black.copy(alpha = 0.4f)
    val group = if (dark) Color(0xFF2C2C2E) else Color(0xFFFFFFFF)
    val label = if (dark) Color(0xFFFFFFFF) else Color(0xFF000000)
    val secondary = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val separator = if (dark) Color(0xFF38383A) else Color(0xFFC6C6C8)
    val accent = if (dark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val call = if (dark) Color(0xFF30D158) else Color(0xFF34C759)
}

@Composable
private fun ContactSheetScreen(
    sheet: IosContactsActionActivity.ContactSheet?,
    missing: Boolean,
    onAction: (IosContactsActionActivity.SheetAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = IosContactsSheetColors(isIosDark)
    val appear = remember { Animatable(0f) }
    val visible = sheet != null || missing
    LaunchedEffect(visible) {
        if (visible) appear.animateTo(1f, tween(durationMillis = 260))
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = appear.value }
            .background(colors.scrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        if (!visible) return@Box
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .graphicsLayer { translationY = (1f - appear.value) * size.height }
                // Taps on the sheet must not reach the scrim behind it (which dismisses).
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.group),
            ) {
                if (sheet == null) {
                    Text(
                        text = stringResource(R.string.ios_widget_contacts_action_not_found),
                        style = IosTextStyles.Body.copy(fontSize = 19.sp, lineHeight = 25.sp),
                        color = colors.secondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 28.dp),
                    )
                } else {
                    SheetHeader(sheet, colors)
                    for (action in sheet.actions) {
                        SheetSeparator(colors)
                        SheetActionRow(action, colors) { onAction(action) }
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.group)
                    .clickable(role = Role.Button, onClick = onDismiss),
            ) {
                Text(
                    text = stringResource(R.string.ios_widget_contacts_action_cancel),
                    style = IosTextStyles.Body.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
                    color = colors.accent,
                )
            }
        }
    }
}

@Composable
private fun SheetHeader(sheet: IosContactsActionActivity.ContactSheet, colors: IosContactsSheetColors) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 18.dp),
    ) {
        Image(
            bitmap = sheet.photo,
            contentDescription = null,
            modifier = Modifier.size(84.dp),
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = sheet.name,
            style = IosTextStyles.Body.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
            color = colors.label,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = sheet.phoneLine ?: stringResource(R.string.ios_widget_contacts_action_no_number),
            style = IosTextStyles.Body.copy(fontSize = 17.sp),
            color = colors.secondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SheetActionRow(action: IosContactsActionActivity.SheetAction, colors: IosContactsSheetColors, onClick: () -> Unit) {
    val icon: ImageVector = when (action.kind) {
        IosContactsActionActivity.ActionKind.CALL -> Icons.Rounded.Call
        IosContactsActionActivity.ActionKind.MESSAGE -> Icons.Rounded.Sms
        IosContactsActionActivity.ActionKind.VIDEO -> Icons.Rounded.Videocam
        IosContactsActionActivity.ActionKind.OPEN -> Icons.Rounded.Person
    }
    val tint = if (action.kind == IosContactsActionActivity.ActionKind.CALL) colors.call else colors.accent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = action.label,
            style = IosTextStyles.Body.copy(fontSize = 20.sp, lineHeight = 26.sp),
            color = colors.accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SheetSeparator(colors: IosContactsSheetColors) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(colors.separator),
    )
}
