package app.lawnchair.ios.spotlight

import android.content.Context
import android.content.SharedPreferences
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The last searches made in Spotlight, shown as "Recent Searches" while the field is empty.
 * A query counts once a result is opened for it or the keyboard's search key is pressed.
 *
 * Stored only on the device, in Spotlight's private SharedPreferences file (one query per
 * line, newest first). Reads happen off the main thread ([load]); writes go to
 * [UI_HELPER_EXECUTOR] (serial, so they keep their order).
 */
internal object SpotlightRecentSearches {

    const val MAX_ENTRIES = 5

    private const val PREFS_NAME = "ios_spotlight"
    private const val KEY_RECENTS = "recent_searches"
    private const val MAX_QUERY_LENGTH = 100
    private val WHITESPACE = Regex("\\s+")

    /** In-memory copy once read; guarded by this object. */
    private var cache: List<String>? = null

    /** The recent searches, newest first. */
    suspend fun load(context: Context): List<String> = withContext(Dispatchers.IO) {
        ensureLoaded(context.applicationContext)
    }

    /** [current] with [query] moved to the front (what [record] will store). */
    fun withQuery(current: List<String>, query: String): List<String> {
        val q = sanitize(query) ?: return current
        return (listOf(q) + current.filterNot { it.equals(q, ignoreCase = true) }).take(MAX_ENTRIES)
    }

    /** Remembers [query] as the most recent search, in the background. */
    fun record(context: Context, query: String) {
        val q = sanitize(query) ?: return
        val appContext = context.applicationContext
        UI_HELPER_EXECUTOR.execute {
            runCatching {
                val updated = synchronized(this) {
                    withQuery(cache ?: read(appContext), q).also { cache = it }
                }
                write(appContext, updated)
            }
        }
    }

    /** Forgets all recent searches, in the background. */
    fun clear(context: Context) {
        val appContext = context.applicationContext
        // On the executor too, so it lands after any record() still queued.
        UI_HELPER_EXECUTOR.execute {
            synchronized(this) { cache = emptyList() }
            runCatching { write(appContext, emptyList()) }
        }
    }

    private fun ensureLoaded(context: Context): List<String> {
        synchronized(this) { cache?.let { return it } }
        val stored = read(context)
        return synchronized(this) { cache ?: stored.also { cache = it } }
    }

    private fun sanitize(query: String): String? = query
        .replace(WHITESPACE, " ")
        .trim()
        .take(MAX_QUERY_LENGTH)
        .trim()
        .takeIf { it.isNotEmpty() }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun read(context: Context): List<String> =
        runCatching { prefs(context).getString(KEY_RECENTS, null) }.getOrNull()
            .orEmpty()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(MAX_ENTRIES)
            .toList()

    /**
     * On [UI_HELPER_EXECUTOR]. commit() writes on this thread, whereas apply() would make the
     * launcher's onStop (right after a result is opened) wait for it.
     */
    private fun write(context: Context, entries: List<String>): Boolean =
        prefs(context).edit().putString(KEY_RECENTS, entries.joinToString("\n")).commit()
}
