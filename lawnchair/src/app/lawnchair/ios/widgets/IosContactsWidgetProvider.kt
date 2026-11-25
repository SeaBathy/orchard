package app.lawnchair.ios.widgets

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Contacts
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.WorkerThread
import androidx.core.content.edit
import androidx.core.content.res.ResourcesCompat
import com.android.launcher3.R
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONException

/**
 * Orchard small "Favorites" widget (2x2): four people as big round photos (or reference monograms on
 * the grey gradient) with their first names. [IosContactsMediumWidgetProvider] is the medium
 * (4x2) variant with up to eight people (four larger ones when four or fewer are chosen); both
 * share everything below. Made for people who mostly call a handful of relatives: large text,
 * one tap per person.
 *
 * People: each widget shows the people chosen for it in [IosContactsConfigActivity] (the widget's
 * optional configure activity, stored in [IosContactsStore]), or the favorites (starred contacts)
 * of the Contacts app until someone is chosen. READ_CONTACTS is only requested from that screen,
 * with an explanation; without it the widget shows "Tap to choose people", which opens it.
 *
 * Tapping a person opens [IosContactsActionActivity], an Orchard sheet with Call (dialer,
 * ACTION_DIAL: no CALL_PHONE), Message and Video Call (when an app such as WhatsApp or Meet
 * offers one for that person). Tapping between people opens the Contacts app.
 *
 * Refresh: contact changes are observed (debounced) while Favorites widgets exist and contacts
 * access is granted; the 3 hour update (updatePeriodMillis) and locale changes also re-render,
 * which re-arms the observer after a process restart.
 */
open class IosContactsWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            Intent.ACTION_LOCALE_CHANGED,
            ACTION_REFRESH,
            -> IosWidgetUtils.runAsync(this, context) { updateAll(it) }

            else -> super.onReceive(context, intent)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        IosContactsStore(context).delete(appWidgetIds)
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        IosContactsStore(context).move(oldWidgetIds, newWidgetIds)
    }

    override fun onDisabled(context: Context) {
        // The last widget of this size is gone: the update stops observing contacts unless
        // widgets of the other size remain.
        IosWidgetUtils.runAsync(this, context) { updateAll(it) }
    }

    companion object {
        private const val TAG = "IosContactsWidget"

        private const val ACTION_REFRESH = "app.lawnchair.ios.widgets.action.REFRESH_CONTACTS"

        private const val REQUEST_CONFIGURE = 0x105CC0A1
        private const val REQUEST_OPEN_CONTACTS_APP = 0x105CC0A2

        internal const val SMALL_CAPACITY = 4
        internal const val MEDIUM_CAPACITY = 8

        /** People per row of the medium widget. */
        private const val MEDIUM_ROW_SIZE = 4

        /** First names: large on purpose (the widget is meant for older users). */
        private const val NAME_SP_SMALL = 15f
        private const val NAME_SP_MEDIUM_ONE_ROW = 17f
        private const val NAME_SP_MEDIUM_TWO_ROWS = 14f

        private const val URI_SCHEME = "orchard-contacts"
        private const val URI_AUTHORITY = "widget"

        private val SLOT_IDS = intArrayOf(
            R.id.ios_widget_contacts_slot_0,
            R.id.ios_widget_contacts_slot_1,
            R.id.ios_widget_contacts_slot_2,
            R.id.ios_widget_contacts_slot_3,
            R.id.ios_widget_contacts_slot_4,
            R.id.ios_widget_contacts_slot_5,
            R.id.ios_widget_contacts_slot_6,
            R.id.ios_widget_contacts_slot_7,
        )
        private val PHOTO_IDS = intArrayOf(
            R.id.ios_widget_contacts_photo_0,
            R.id.ios_widget_contacts_photo_1,
            R.id.ios_widget_contacts_photo_2,
            R.id.ios_widget_contacts_photo_3,
            R.id.ios_widget_contacts_photo_4,
            R.id.ios_widget_contacts_photo_5,
            R.id.ios_widget_contacts_photo_6,
            R.id.ios_widget_contacts_photo_7,
        )
        private val NAME_IDS = intArrayOf(
            R.id.ios_widget_contacts_name_0,
            R.id.ios_widget_contacts_name_1,
            R.id.ios_widget_contacts_name_2,
            R.id.ios_widget_contacts_name_3,
            R.id.ios_widget_contacts_name_4,
            R.id.ios_widget_contacts_name_5,
            R.id.ios_widget_contacts_name_6,
            R.id.ios_widget_contacts_name_7,
        )

        /** Re-renders all Favorites widgets (e.g. after access was granted or people were chosen). */
        fun requestUpdate(context: Context) {
            context.sendBroadcast(
                Intent(context, IosContactsWidgetProvider::class.java).setAction(ACTION_REFRESH),
            )
        }

        internal fun hasContactsPermission(context: Context) =
            context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

        /** How many people the widget shows: 8 for the medium widget, 4 for the small one. */
        internal fun capacityOf(context: Context, appWidgetId: Int): Int {
            val provider = try {
                AppWidgetManager.getInstance(context).getAppWidgetInfo(appWidgetId)?.provider
            } catch (e: RuntimeException) {
                null
            }
            return if (provider?.className == IosContactsMediumWidgetProvider::class.java.name) {
                MEDIUM_CAPACITY
            } else {
                SMALL_CAPACITY
            }
        }

        /** Opens the people picker of a widget (its tap action while it has no one to show). */
        internal fun configurePendingIntent(context: Context, appWidgetId: Int): PendingIntent = PendingIntent.getActivity(
            context,
            REQUEST_CONFIGURE,
            Intent(context, IosContactsConfigActivity::class.java)
                // One PendingIntent per widget: extras alone don't make intents distinct.
                .setData(Uri.Builder().scheme(URI_SCHEME).authority(URI_AUTHORITY).appendPath(appWidgetId.toString()).build())
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        @WorkerThread
        private fun updateAll(context: Context) {
            val smallIds = IosWidgetUtils.appWidgetIds(context, IosContactsWidgetProvider::class.java)
            val mediumIds = IosWidgetUtils.appWidgetIds(context, IosContactsMediumWidgetProvider::class.java)
            if (smallIds.isEmpty() && mediumIds.isEmpty()) {
                IosContactsObserver.stop(context)
                return
            }
            val hasPermission = hasContactsPermission(context)
            if (hasPermission) IosContactsObserver.start(context) else IosContactsObserver.stop(context)

            val store = IosContactsStore(context)
            val avatarPx = IosContactsData.avatarSizePx(context)
            // Shared by all widgets of this pass: each contact is read and drawn once.
            val resolved = HashMap<String, IosContact?>()
            val avatars = HashMap<Long, Bitmap>()
            val favorites by lazy { IosContactsData.favorites(context, MEDIUM_CAPACITY) }
            val manager = AppWidgetManager.getInstance(context)
            for ((ids, medium) in listOf(smallIds to false, mediumIds to true)) {
                val capacity = if (medium) MEDIUM_CAPACITY else SMALL_CAPACITY
                for (id in ids) {
                    val people = if (hasPermission) {
                        val chosen = store.people(id)
                        val list = chosen?.mapNotNull { uri ->
                            if (!resolved.containsKey(uri)) resolved[uri] = IosContactsData.resolve(context, Uri.parse(uri))
                            resolved[uri]
                        } ?: favorites
                        list.distinctBy { it.id }.take(capacity)
                    } else {
                        null
                    }
                    val views = buildViews(context, id, medium, people) { contact ->
                        avatars.getOrPut(contact.id) { IosContactsData.avatar(context, contact, avatarPx) }
                    }
                    try {
                        manager.updateAppWidget(id, views)
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Couldn't update Favorites widget $id", e)
                    }
                }
            }
        }

        /** [people] is null without contacts access. */
        private fun buildViews(
            context: Context,
            appWidgetId: Int,
            medium: Boolean,
            people: List<IosContact>?,
            avatar: (IosContact) -> Bitmap,
        ): RemoteViews {
            val views = RemoteViews(
                context.packageName,
                if (medium) R.layout.ios_widget_contacts_medium else R.layout.ios_widget_contacts,
            )

            // Always set every state explicitly: hosts re-apply updates onto the existing views.
            if (people.isNullOrEmpty()) {
                val message = context.getString(
                    if (people == null) R.string.ios_widget_contacts_grant_access else R.string.ios_widget_contacts_no_people,
                )
                views.setViewVisibility(R.id.ios_widget_contacts_grid, View.GONE)
                views.setViewVisibility(R.id.ios_widget_contacts_message_box, View.VISIBLE)
                views.setTextViewText(R.id.ios_widget_contacts_message, message)
                views.setContentDescription(android.R.id.background, message)
                views.setOnClickPendingIntent(android.R.id.background, configurePendingIntent(context, appWidgetId))
                return views
            }

            views.setViewVisibility(R.id.ios_widget_contacts_message_box, View.GONE)
            views.setViewVisibility(R.id.ios_widget_contacts_grid, View.VISIBLE)
            views.setContentDescription(android.R.id.background, context.getString(R.string.ios_widget_contacts_label))
            views.setOnClickPendingIntent(
                android.R.id.background,
                contactsAppPendingIntent(context) ?: configurePendingIntent(context, appWidgetId),
            )
            val capacity = if (medium) MEDIUM_CAPACITY else SMALL_CAPACITY
            val nameSize = when {
                !medium -> NAME_SP_SMALL
                people.size <= MEDIUM_ROW_SIZE -> NAME_SP_MEDIUM_ONE_ROW
                else -> NAME_SP_MEDIUM_TWO_ROWS
            }
            if (medium) {
                // Four or fewer: a single row of larger people.
                views.setViewVisibility(
                    R.id.ios_widget_contacts_row_1,
                    if (people.size > MEDIUM_ROW_SIZE) View.VISIBLE else View.GONE,
                )
            }
            for (slot in 0 until capacity) {
                val contact = people.getOrNull(slot)
                if (contact == null) {
                    views.setViewVisibility(SLOT_IDS[slot], View.INVISIBLE)
                    continue
                }
                views.setViewVisibility(SLOT_IDS[slot], View.VISIBLE)
                views.setImageViewBitmap(PHOTO_IDS[slot], avatar(contact))
                views.setTextViewText(NAME_IDS[slot], contact.firstName)
                views.setTextViewTextSize(NAME_IDS[slot], TypedValue.COMPLEX_UNIT_SP, nameSize)
                views.setContentDescription(
                    SLOT_IDS[slot],
                    context.getString(R.string.ios_widget_contacts_person_action, contact.displayName),
                )
                views.setOnClickPendingIntent(SLOT_IDS[slot], IosContactsActionActivity.pendingIntent(context, contact.lookupUri))
            }
            return views
        }

        private fun contactsAppPendingIntent(context: Context): PendingIntent? = IosWidgetUtils.activityPendingIntent(
            context,
            REQUEST_OPEN_CONTACTS_APP,
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CONTACTS),
            Intent(Intent.ACTION_VIEW, Contacts.CONTENT_URI),
        )
    }
}

/** Orchard medium Favorites widget (4x2): [IosContactsWidgetProvider] with up to eight people. */
class IosContactsMediumWidgetProvider : IosContactsWidgetProvider()

/** A contact as shown by the Favorites widget and its screens. */
internal data class IosContact(
    val id: Long,
    val lookupKey: String,
    val displayName: String,
    val firstName: String,
    val starred: Boolean,
    val hasPhoto: Boolean,
) {
    /** Stable reference to the contact (survives contact merges and id changes). */
    val lookupUri: Uri get() = Contacts.getLookupUri(id, lookupKey)
}

/** Contacts provider queries and avatar drawing shared by the Favorites widget and its screens. */
internal object IosContactsData {

    private const val TAG = "IosContactsData"

    /** Nominal on-screen photo size the avatars are drawn for (the medium widget's single row). */
    private const val AVATAR_SIZE_DP = 80f
    private const val MIN_AVATAR_PX = 96
    private const val MAX_AVATAR_PX = 200

    private val PROJECTION = arrayOf(
        Contacts._ID,
        Contacts.LOOKUP_KEY,
        Contacts.DISPLAY_NAME_PRIMARY,
        Contacts.STARRED,
        Contacts.NAME_RAW_CONTACT_ID,
        Contacts.PHOTO_ID,
    )
    private const val COLUMN_ID = 0
    private const val COLUMN_LOOKUP_KEY = 1
    private const val COLUMN_NAME = 2
    private const val COLUMN_STARRED = 3
    private const val COLUMN_NAME_RAW_CONTACT = 4
    private const val COLUMN_PHOTO_ID = 5

    private val WHITESPACE = Regex("\\s+")

    private class Row(
        val id: Long,
        val lookupKey: String,
        val name: String,
        val starred: Boolean,
        val nameRawContactId: Long,
        val hasPhoto: Boolean,
    )

    fun avatarSizePx(context: Context): Int =
        (AVATAR_SIZE_DP * context.resources.displayMetrics.density).roundToInt().coerceIn(MIN_AVATAR_PX, MAX_AVATAR_PX)

    /** The favorites (starred contacts) in the Contacts app's order, at most [limit]. */
    @WorkerThread
    fun favorites(context: Context, limit: Int): List<IosContact> =
        query(context, Contacts.CONTENT_URI, "${Contacts.STARRED} = 1", limit, withFirstNames = true)

    /** Everyone who can be called or is a favorite, for the people picker (no first names). */
    @WorkerThread
    fun all(context: Context): List<IosContact> = query(
        context,
        Contacts.CONTENT_URI,
        "${Contacts.HAS_PHONE_NUMBER} = 1 OR ${Contacts.STARRED} = 1",
        Int.MAX_VALUE,
        withFirstNames = false,
    )

    /** The contact behind a lookup URI saved earlier, or null if it no longer exists. */
    @WorkerThread
    fun resolve(context: Context, lookupUri: Uri): IosContact? =
        query(context, lookupUri, null, 1, withFirstNames = true).firstOrNull()

    private fun query(context: Context, uri: Uri, selection: String?, limit: Int, withFirstNames: Boolean): List<IosContact> {
        val rows = ArrayList<Row>()
        try {
            context.contentResolver.query(uri, PROJECTION, selection, null, "${Contacts.SORT_KEY_PRIMARY} ASC")?.use { cursor ->
                while (rows.size < limit && cursor.moveToNext()) {
                    val lookupKey = cursor.getString(COLUMN_LOOKUP_KEY) ?: continue
                    rows += Row(
                        id = cursor.getLong(COLUMN_ID),
                        lookupKey = lookupKey,
                        name = cursor.getString(COLUMN_NAME)?.trim().orEmpty(),
                        starred = cursor.getInt(COLUMN_STARRED) != 0,
                        nameRawContactId = if (cursor.isNull(COLUMN_NAME_RAW_CONTACT)) 0L else cursor.getLong(COLUMN_NAME_RAW_CONTACT),
                        hasPhoto = !cursor.isNull(COLUMN_PHOTO_ID) && cursor.getLong(COLUMN_PHOTO_ID) > 0,
                    )
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Contacts access revoked", e)
        } catch (e: IllegalArgumentException) {
            // Malformed lookup URI saved earlier.
            Log.w(TAG, "Unable to query $uri", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to query contacts", e)
        }
        val givenNames = if (withFirstNames) givenNames(context, rows.mapNotNull { it.nameRawContactId.takeIf { id -> id > 0 } }) else emptyMap()
        return rows.map { row ->
            IosContact(
                id = row.id,
                lookupKey = row.lookupKey,
                displayName = row.name,
                firstName = firstName(givenNames[row.nameRawContactId], row.name),
                starred = row.starred,
                hasPhoto = row.hasPhoto,
            )
        }
    }

    /** Given names of the raw contacts that provide the contacts' names. */
    private fun givenNames(context: Context, rawContactIds: List<Long>): Map<Long, String> {
        if (rawContactIds.isEmpty()) return emptyMap()
        val result = HashMap<Long, String>()
        try {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.RAW_CONTACT_ID, StructuredName.GIVEN_NAME),
                "${ContactsContract.Data.MIMETYPE} = ? AND " +
                    "${ContactsContract.Data.RAW_CONTACT_ID} IN (${rawContactIds.joinToString(",")})",
                arrayOf(StructuredName.CONTENT_ITEM_TYPE),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val given = cursor.getString(1)?.trim()
                    if (!given.isNullOrEmpty()) result.putIfAbsent(cursor.getLong(0), given)
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to query first names", e)
        }
        return result
    }

    /** The given name, else the first word of the display name (whole if it's a number or email). */
    fun firstName(givenName: String?, displayName: String): String {
        if (!givenName.isNullOrBlank()) return givenName
        if (displayName.isEmpty() || displayName.none { it.isLetter() } || '@' in displayName) return displayName
        // Skip leading words without letters ("❤️ Mom" -> "Mom").
        return displayName.split(WHITESPACE).firstOrNull { word -> word.any { it.isLetter() } } ?: displayName
    }

    /** "AB" for "Anna Brown", "A" for "Anna", "" when the name doesn't start with letters. */
    fun initials(displayName: String): String {
        val words = displayName.trim().split(WHITESPACE).filter {
            it.isNotEmpty() && Character.isLetter(it.codePointAt(0))
        }
        if (words.isEmpty() || '@' in displayName) return ""
        fun firstLetter(word: String) = String(Character.toChars(word.codePointAt(0)))
        val letters = if (words.size > 1) firstLetter(words.first()) + firstLetter(words.last()) else firstLetter(words.first())
        return letters.uppercase(Locale.getDefault())
    }

    /** The contact's photo, decoded to at least [minPx] on its short side where possible. */
    @WorkerThread
    fun photo(context: Context, contactId: Long, minPx: Int, highRes: Boolean): Bitmap? {
        val resolver = context.contentResolver
        val uri = ContentUris.withAppendedId(Contacts.CONTENT_URI, contactId)
        fun open(): InputStream? = Contacts.openContactPhotoInputStream(resolver, uri, highRes)
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val boundsStream = open() ?: return null
            boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= minPx) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val stream = open() ?: return null
            stream.use { BitmapFactory.decodeStream(it, null, options) }
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to read the photo of contact $contactId", e)
            null
        }
    }

    /** A round [sizePx] bitmap: the contact's photo, else a reference monogram. */
    @WorkerThread
    fun avatar(context: Context, contact: IosContact, sizePx: Int): Bitmap {
        val photo = if (contact.hasPhoto) photo(context, contact.id, sizePx, highRes = true) else null
        if (photo != null) {
            return circleCrop(photo, sizePx).also { if (it !== photo) photo.recycle() }
        }
        return monogram(context, contact.displayName, sizePx)
    }

    /** [source] centre-cropped into a circle of [size] px. */
    fun circleCrop(source: Bitmap, size: Int): Bitmap {
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val scale = size.toFloat() / min(source.width, source.height).coerceAtLeast(1)
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate((size - source.width * scale) / 2f, (size - source.height * scale) / 2f)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(matrix) }
        }
        Canvas(output).drawCircle(size / 2f, size / 2f, size / 2f, paint)
        return output
    }

    /** reference monogram: initials on the grey gradient; the person silhouette without letters. */
    fun monogram(context: Context, displayName: String, size: Int): Bitmap {
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val initials = initials(displayName)
        if (initials.isEmpty()) {
            context.getDrawable(R.drawable.ios_widget_contacts_avatar_placeholder)?.let {
                it.setBounds(0, 0, size, size)
                it.draw(canvas)
            }
            return output
        }
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // reference contact monogram gradient.
            shader = LinearGradient(
                0f,
                0f,
                0f,
                size.toFloat(),
                context.getColor(R.color.ios_widget_contacts_avatar_top),
                context.getColor(R.color.ios_widget_contacts_avatar_bottom),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, background)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = monogramTypeface(context)
            textSize = size * if (initials.codePointCount(0, initials.length) > 1) 0.38f else 0.44f
        }
        val baseline = size / 2f - (text.descent() + text.ascent()) / 2f
        canvas.drawText(initials, size / 2f, baseline, text)
        return output
    }

    private fun monogramTypeface(context: Context): Typeface =
        runCatching { ResourcesCompat.getFont(context, R.font.inter_semi_bold) }.getOrNull()
            ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

/**
 * The people chosen for each Favorites widget (lookup URIs, in order), in a private
 * SharedPreferences file. A widget without an entry shows the favorites of the Contacts app.
 */
internal class IosContactsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** The chosen people, or null when none were chosen (the widget shows the favorites). */
    fun people(appWidgetId: Int): List<String>? {
        val json = prefs.getString(key(appWidgetId), null) ?: return null
        return try {
            val array = JSONArray(json)
            List(array.length()) { array.getString(it) }
        } catch (e: JSONException) {
            null
        }
    }

    /** Saves the chosen people; an empty list goes back to showing the favorites. */
    fun savePeople(appWidgetId: Int, lookupUris: List<String>) {
        prefs.edit {
            if (lookupUris.isEmpty()) {
                remove(key(appWidgetId))
            } else {
                putString(key(appWidgetId), JSONArray(lookupUris).toString())
            }
        }
    }

    fun delete(appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        prefs.edit { appWidgetIds.forEach { remove(key(it)) } }
    }

    /** Widgets restored from a backup get new ids. */
    fun move(oldIds: IntArray, newIds: IntArray) {
        val moved = oldIds.indices.filter { it < newIds.size }.mapNotNull { i ->
            prefs.getString(key(oldIds[i]), null)?.let { newIds[i] to it }
        }
        if (moved.isEmpty()) return
        prefs.edit {
            oldIds.forEach { remove(key(it)) }
            moved.forEach { (id, json) -> putString(key(id), json) }
        }
    }

    private companion object {
        const val PREFS_NAME = "ios_widget_contacts"

        fun key(appWidgetId: Int) = "widget_$appWidgetId"
    }
}

/**
 * Re-renders the Favorites widgets (debounced) when contacts change: registered on the
 * application context only while such widgets exist and contacts access is granted.
 */
private object IosContactsObserver {

    private const val DEBOUNCE_MS = 2_000L

    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var appContext: Context? = null
    private var registered = false

    private val refresh = Runnable { appContext?.let { IosContactsWidgetProvider.requestUpdate(it) } }

    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            handler.removeCallbacks(refresh)
            handler.postDelayed(refresh, DEBOUNCE_MS)
        }
    }

    @Synchronized
    fun start(context: Context) {
        if (registered) return
        val app = context.applicationContext
        try {
            app.contentResolver.registerContentObserver(Contacts.CONTENT_URI, true, observer)
            appContext = app
            registered = true
        } catch (e: SecurityException) {
            Log.w("IosContactsWidget", "Unable to observe contacts", e)
        }
    }

    @Synchronized
    fun stop(context: Context) {
        if (!registered) return
        registered = false
        handler.removeCallbacks(refresh)
        try {
            context.applicationContext.contentResolver.unregisterContentObserver(observer)
        } catch (e: RuntimeException) {
            // Already unregistered.
        }
    }
}
