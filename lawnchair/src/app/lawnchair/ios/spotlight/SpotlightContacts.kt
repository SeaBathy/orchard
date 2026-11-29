package app.lawnchair.ios.spotlight

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A contact found by Spotlight. [rank] is how well it matched (lower is better, see [SpotlightContacts]). */
internal class SpotlightContact(
    val id: Long,
    val lookupKey: String?,
    val name: String,
    /** The number for the call / message buttons (the primary one, else a mobile one); null if none. */
    val phone: String?,
    val photoUri: String?,
    val starred: Boolean,
    val rank: Float,
) {
    /** For ACTION_VIEW: the lookup URI (stable across contact syncs), else the plain contact URI. */
    val viewUri: Uri
        get() = lookupKey?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { Contacts.getLookupUri(id, it) }.getOrNull() }
            ?: ContentUris.withAppendedId(Contacts.CONTENT_URI, id)

    fun withRank(newRank: Float) = SpotlightContact(id, lookupKey, name, phone, photoUri, starred, newRank)
}

/**
 * Spotlight's contacts search, straight from ContactsContract (only with READ_CONTACTS granted;
 * Spotlight asks for it once, with an "Allow Contacts in Search" row that can be dismissed for
 * good, see [isPromptDismissed]).
 *
 * Names go through Contacts.CONTENT_FILTER_URI (the provider's indexed word-prefix match, which
 * also knows nicknames and accents); digit queries ("555 12") match the digits anywhere in a
 * saved phone number.
 * Candidates are then ranked here: whole name, whole word ("john" for "John Smith"), name
 * prefix, word prefixes, phone digits; favorites first among equals. Queries are cancelled
 * (CancellationSignal) when the coroutine is, so stale queries stop while the user types.
 */
internal object SpotlightContacts {

    private const val TAG = "SpotlightContacts"

    // Match ranks, comparable with the Top Hit app's AppMatcher priority (EXACT_MATCH 0,
    // DIRECT_PREFIX 1, INITIALS 2, ...): a contact beats an app with a weaker match.
    const val RANK_EXACT = 0f
    const val RANK_WORD = 0.5f
    const val RANK_PREFIX = 1.5f
    const val RANK_WORD_PREFIX = 3.5f
    const val RANK_PHONE = 4.5f
    const val RANK_OTHER = 5.5f

    private const val PREFS_NAME = "ios_spotlight"
    private const val KEY_PROMPT_DISMISSED = "contacts_prompt_dismissed"

    /** Rows read from the provider before ranking. */
    private const val CANDIDATES = 40
    private const val MIN_PHONE_DIGITS = 3

    private val WHITESPACE = Regex("\\s+")
    private val MARKS = Regex("\\p{Mn}+")
    private val PHONE_QUERY = Regex("^[+]?[0-9 ()./-]+$")

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /**
     * True when contacts are allowed but Android hands Orchard an empty address book. That is
     * either a phone with no contacts, or a system that keeps contacts from apps until the user
     * picks which ones they may see (GrapheneOS "Contact Scopes"). Off the main thread.
     */
    fun addressBookLooksEmpty(context: Context): Boolean {
        if (!hasPermission(context)) return false
        return runCatching {
            val uri = ContactsContract.Contacts.CONTENT_URI.buildUpon()
                .appendQueryParameter(ContactsContract.LIMIT_PARAM_KEY, "1")
                .build()
            context.contentResolver.query(uri, arrayOf(ContactsContract.Contacts._ID), null, null, null)
                ?.use { it.count == 0 } ?: false
        }.getOrDefault(false)
    }

    /** Whether the user said "Not Now" (or denied the prompt); reads SharedPreferences, so off the main thread. */
    fun isPromptDismissed(context: Context): Boolean =
        runCatching { prefs(context).getBoolean(KEY_PROMPT_DISMISSED, false) }.getOrDefault(false)

    /** Never shows the "Allow Contacts in Search" row again. Writes in the background. */
    fun dismissPrompt(context: Context) {
        val appContext = context.applicationContext
        UI_HELPER_EXECUTOR.execute {
            // commit() on this background thread: apply() would make the launcher's onStop wait.
            runCatching { prefs(appContext).edit().putBoolean(KEY_PROMPT_DISMISSED, true).commit() }
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Whether [query] can find contacts: a name (has a letter) or at least three phone digits. */
    fun isSearchable(query: String): Boolean {
        val q = query.trim()
        return q.any { it.isLetter() } || isPhoneQuery(q)
    }

    private fun isPhoneQuery(q: String): Boolean =
        PHONE_QUERY.matches(q) && q.count { it.isDigit() } >= MIN_PHONE_DIGITS

    /** Up to [limit] contacts for [query], best first. Empty without the permission. */
    suspend fun search(context: Context, query: String, limit: Int): List<SpotlightContact> {
        val q = query.trim()
        if (q.isEmpty() || limit <= 0) return emptyList()
        val byName = q.any { it.isLetter() }
        if (!byName && !isPhoneQuery(q)) return emptyList()
        return try {
            cancellableQuery { signal ->
                // Here (on the IO dispatcher): checking a permission is a binder call.
                if (!hasPermission(context)) return@cancellableQuery emptyList<SpotlightContact>()
                val resolver = context.contentResolver
                val rows = if (byName) queryNames(resolver, q, signal) else queryPhones(resolver, q, signal)
                val ranked = rows
                    .map { row -> row to (rank(row.name, row.phone, q) ?: RANK_OTHER) }
                    .sortedWith(
                        compareBy<Pair<Row, Float>>(
                            { it.second },
                            { !it.first.starred },
                            { it.first.name.lowercase(Locale.getDefault()) },
                        ),
                    )
                    .take(limit)
                val numbers = if (byName) {
                    queryNumbers(resolver, ranked.filter { it.first.hasPhone }.map { it.first.id }, signal)
                } else {
                    emptyMap()
                }
                ranked.map { (row, rank) ->
                    SpotlightContact(
                        id = row.id,
                        lookupKey = row.lookupKey,
                        name = row.name,
                        phone = row.phone ?: numbers[row.id],
                        photoUri = row.photoUri,
                        starred = row.starred,
                        rank = rank,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OperationCanceledException) {
            emptyList()
        } catch (e: Exception) {
            // SecurityException if the permission was revoked meanwhile, provider errors, ...
            Log.w(TAG, "Contacts query failed", e)
            emptyList()
        }
    }

    /**
     * [contacts] found for an earlier query, re-ranked for [query] (dropping those that no longer
     * match), so rows stay put while the fresh query runs.
     */
    fun rerank(contacts: List<SpotlightContact>, query: String): List<SpotlightContact> =
        contacts.mapNotNull { contact -> rank(contact.name, contact.phone, query)?.let { contact.withRank(it) } }
            .sortedWith(compareBy<SpotlightContact>({ it.rank }, { !it.starred }))

    /** How well [name] / [phone] match [query] (see the RANK_ constants), or null for no match. */
    fun rank(name: String, phone: String?, query: String): Float? {
        val q = normalize(query)
        if (q.isEmpty()) return null
        val n = normalize(name)
        if (n == q) return RANK_EXACT
        val words = n.split(WHITESPACE).filter { it.isNotEmpty() }
        val qTokens = q.split(WHITESPACE).filter { it.isNotEmpty() }
        if (qTokens.size == 1 && words.any { it == q }) return RANK_WORD
        if (n.startsWith(q)) return RANK_PREFIX
        if (qTokens.isNotEmpty() && qTokens.all { token -> words.any { it.startsWith(token) } }) return RANK_WORD_PREFIX
        val qDigits = query.filter { it.isDigit() }
        if (qDigits.length >= MIN_PHONE_DIGITS && phone != null && phone.filter { it.isDigit() }.contains(qDigits)) {
            return RANK_PHONE
        }
        return null
    }

    /** Lowercase without accents ("José" → "jose"), single spaces. */
    private fun normalize(text: String): String {
        val lower = text.trim().lowercase(Locale.getDefault())
        val stripped = runCatching { MARKS.replace(Normalizer.normalize(lower, Normalizer.Form.NFD), "") }.getOrDefault(lower)
        return stripped.replace(WHITESPACE, " ")
    }

    // ---------------------------------------------------------------------------------------------
    // Provider queries
    // ---------------------------------------------------------------------------------------------

    private class Row(
        val id: Long,
        val lookupKey: String?,
        val name: String,
        val phone: String?,
        val photoUri: String?,
        val starred: Boolean,
        val hasPhone: Boolean,
    )

    private fun filterUri(base: Uri, query: String): Uri = Uri.withAppendedPath(base, Uri.encode(query))
        .buildUpon()
        .appendQueryParameter(ContactsContract.LIMIT_PARAM_KEY, CANDIDATES.toString())
        .build()

    private fun queryNames(resolver: ContentResolver, query: String, signal: CancellationSignal): List<Row> {
        val projection = arrayOf(
            Contacts._ID,
            Contacts.LOOKUP_KEY,
            Contacts.DISPLAY_NAME_PRIMARY,
            Contacts.PHOTO_THUMBNAIL_URI,
            Contacts.STARRED,
            Contacts.HAS_PHONE_NUMBER,
        )
        val rows = LinkedHashMap<Long, Row>()
        resolver.query(
            filterUri(Contacts.CONTENT_FILTER_URI, query),
            projection,
            null,
            null,
            "${Contacts.STARRED} DESC, ${Contacts.SORT_KEY_PRIMARY}",
            signal,
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(Contacts._ID)
            val lookupIndex = cursor.getColumnIndexOrThrow(Contacts.LOOKUP_KEY)
            val nameIndex = cursor.getColumnIndexOrThrow(Contacts.DISPLAY_NAME_PRIMARY)
            val photoIndex = cursor.getColumnIndexOrThrow(Contacts.PHOTO_THUMBNAIL_URI)
            val starredIndex = cursor.getColumnIndexOrThrow(Contacts.STARRED)
            val hasPhoneIndex = cursor.getColumnIndexOrThrow(Contacts.HAS_PHONE_NUMBER)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                val name = cursor.getString(nameIndex)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                if (rows.containsKey(id)) continue
                rows[id] = Row(
                    id = id,
                    lookupKey = cursor.getString(lookupIndex),
                    name = name,
                    phone = null,
                    photoUri = cursor.getString(photoIndex),
                    starred = cursor.getInt(starredIndex) != 0,
                    hasPhone = cursor.getInt(hasPhoneIndex) != 0,
                )
            }
        }
        return rows.values.toList()
    }

    private fun queryPhones(resolver: ContentResolver, query: String, signal: CancellationSignal): List<Row> {
        val projection = arrayOf(
            Phone.CONTACT_ID,
            Phone.LOOKUP_KEY,
            Phone.DISPLAY_NAME_PRIMARY,
            Phone.PHOTO_THUMBNAIL_URI,
            Phone.STARRED,
            Phone.NUMBER,
        )
        val qDigits = query.filter { it.isDigit() }
        val rows = LinkedHashMap<Long, Row>()
        // Digits anywhere in the number: the E.164 form ("+15551234567") or the number as saved
        // (Phone.CONTENT_FILTER_URI would only match the start of the number).
        val uri = Phone.CONTENT_URI.buildUpon()
            .appendQueryParameter(ContactsContract.LIMIT_PARAM_KEY, CANDIDATES.toString())
            .build()
        val selection = "(${Phone.NORMALIZED_NUMBER} LIKE ? OR ${Phone.NUMBER} LIKE ?)"
        val pattern = "%$qDigits%"
        resolver.query(uri, projection, selection, arrayOf(pattern, pattern), null, signal)?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(Phone.CONTACT_ID)
            val lookupIndex = cursor.getColumnIndexOrThrow(Phone.LOOKUP_KEY)
            val nameIndex = cursor.getColumnIndexOrThrow(Phone.DISPLAY_NAME_PRIMARY)
            val photoIndex = cursor.getColumnIndexOrThrow(Phone.PHOTO_THUMBNAIL_URI)
            val starredIndex = cursor.getColumnIndexOrThrow(Phone.STARRED)
            val numberIndex = cursor.getColumnIndexOrThrow(Phone.NUMBER)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                val number = cursor.getString(numberIndex)?.trim()?.takeIf { it.isNotEmpty() }
                val previous = rows[id]
                // A contact with several numbers: keep the one that contains the typed digits.
                if (previous != null && (number == null || previous.phone?.filter { it.isDigit() }?.contains(qDigits) == true)) continue
                val name = cursor.getString(nameIndex)?.trim()?.takeIf { it.isNotEmpty() } ?: number ?: continue
                rows[id] = Row(
                    id = id,
                    lookupKey = cursor.getString(lookupIndex),
                    name = name,
                    phone = number,
                    photoUri = cursor.getString(photoIndex),
                    starred = cursor.getInt(starredIndex) != 0,
                    hasPhone = number != null,
                )
            }
        }
        return rows.values.toList()
    }

    /** The best number of each contact in [ids]: super primary, then primary, then mobile, then any. */
    private fun queryNumbers(resolver: ContentResolver, ids: List<Long>, signal: CancellationSignal): Map<Long, String> {
        if (ids.isEmpty()) return emptyMap()
        val projection = arrayOf(Phone.CONTACT_ID, Phone.NUMBER, Phone.IS_SUPER_PRIMARY, Phone.IS_PRIMARY, Phone.TYPE)
        // ids are longs read from the provider, so the IN list is safe to inline.
        val selection = "${Phone.CONTACT_ID} IN (${ids.joinToString(",")})"
        val best = HashMap<Long, Pair<Int, String>>()
        resolver.query(Phone.CONTENT_URI, projection, selection, null, null, signal)?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(Phone.CONTACT_ID)
            val numberIndex = cursor.getColumnIndexOrThrow(Phone.NUMBER)
            val superPrimaryIndex = cursor.getColumnIndexOrThrow(Phone.IS_SUPER_PRIMARY)
            val primaryIndex = cursor.getColumnIndexOrThrow(Phone.IS_PRIMARY)
            val typeIndex = cursor.getColumnIndexOrThrow(Phone.TYPE)
            while (cursor.moveToNext()) {
                val number = cursor.getString(numberIndex)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val id = cursor.getLong(idIndex)
                val score = (if (cursor.getInt(superPrimaryIndex) != 0) 4 else 0) +
                    (if (cursor.getInt(primaryIndex) != 0) 2 else 0) +
                    (if (cursor.getInt(typeIndex) == Phone.TYPE_MOBILE) 1 else 0)
                val current = best[id]
                if (current == null || score > current.first) best[id] = score to number
            }
        }
        return best.mapValues { it.value.second }
    }

    /**
     * Runs [block] on the IO dispatcher with a CancellationSignal that is cancelled when the
     * calling coroutine is, so a query that is no longer needed stops in the provider.
     */
    private suspend fun <T> cancellableQuery(block: (CancellationSignal) -> T): T = coroutineScope {
        val signal = CancellationSignal()
        val finished = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) signal.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) { block(signal) }
        } finally {
            finished.set(true)
            watcher.cancel()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Photos
    // ---------------------------------------------------------------------------------------------

    /** Decoded thumbnails, so avatars don't flicker while the results refresh as the user types. */
    private val photoCache = LruCache<String, ImageBitmap>(24)

    fun cachedPhoto(uri: String): ImageBitmap? = photoCache.get(uri)

    /** Decodes the contact thumbnail at [uri]; call off the main thread. */
    fun loadPhoto(context: Context, uri: String): ImageBitmap? {
        photoCache.get(uri)?.let { return it }
        val bitmap = runCatching {
            context.contentResolver.openInputStream(Uri.parse(uri))?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull() ?: return null
        return bitmap.asImageBitmap().also { photoCache.put(uri, it) }
    }
}
