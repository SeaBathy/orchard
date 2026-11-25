package app.lawnchair.ios.spotlight

import android.content.Context
import android.content.SharedPreferences
import com.android.launcher3.LauncherSettings
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import kotlin.math.ln
import kotlin.math.pow

/**
 * A small local record of app launches, used for the "Suggestions" row of [SpotlightView]
 * (the stand-in for the reference design's Siri Suggestions).
 *
 * Launches are recorded from Spotlight itself and from the launcher's item click path
 * (com.android.launcher3.touch.ItemClickHandler), so apps opened from the home screen, the dock,
 * folders and the App Library count too. Each app keeps a launch count and the time of its last
 * launch; [ranked] orders them by "frecency" (frequent and recent first).
 *
 * Stored in a private SharedPreferences file as one line per app:
 * `count|lastLaunchMillis|componentKey`. The file is read in the background when the launcher
 * starts ([warmUp]) and launches are recorded in the background ([record] is called from the app
 * launch click path), so the main thread never waits for the SharedPreferences to load or write.
 * [ranked] reads the in-memory copy.
 */
object SpotlightLaunchHistory {

    private const val PREFS_NAME = "ios_spotlight"
    private const val KEY_HISTORY = "launch_history"
    private const val MAX_ENTRIES = 40

    /** A launch counts half as much after this many hours. */
    private const val HALF_LIFE_HOURS = 48.0

    private data class Entry(val key: String, val count: Int, val lastLaunch: Long)

    private var cache: LinkedHashMap<String, Entry>? = null

    /** Loads the history in the background, ahead of the first [record] / [ranked]. */
    @JvmStatic
    fun warmUp(context: Context) {
        val appContext = context.applicationContext
        UI_HELPER_EXECUTOR.execute { runCatching { loadInBackground(appContext) } }
    }

    /**
     * Records a launch of [item] if it is an app icon (deep shortcuts, widgets and folders are
     * ignored). Called by ItemClickHandler right before the activity is started.
     */
    @JvmStatic
    fun record(context: Context, item: ItemInfo?) {
        if (item == null || item.itemType != LauncherSettings.Favorites.ITEM_TYPE_APPLICATION) return
        val component = item.targetComponent ?: return
        val user = item.user ?: return
        runCatching { record(context, ComponentKey(component, user)) }
    }

    /** Records a launch of the app identified by [key], in the background (doesn't block). */
    fun record(context: Context, key: ComponentKey) {
        val appContext = context.applicationContext
        val id = key.toString()
        val now = System.currentTimeMillis()
        UI_HELPER_EXECUTOR.execute { runCatching { recordInBackground(appContext, id, now) } }
    }

    /** On [UI_HELPER_EXECUTOR] (serial, so the writes keep their order). */
    private fun recordInBackground(context: Context, id: String, now: Long) {
        loadInBackground(context)
        val raw = synchronized(this) {
            val entries = load(context)
            val previous = entries.remove(id)
            entries[id] = Entry(
                key = id,
                count = ((previous?.count ?: 0) + 1).coerceAtMost(Int.MAX_VALUE / 2),
                lastLaunch = now,
            )
            // Drop the weakest entries once the list is full.
            if (entries.size > MAX_ENTRIES) {
                entries.values
                    .sortedBy { score(it, now) }
                    .take(entries.size - MAX_ENTRIES)
                    .forEach { entries.remove(it.key) }
            }
            serialize(entries)
        }
        // Outside the lock, so ranked() never waits for the disk. commit() writes on this thread,
        // whereas apply() would make the launcher's onStop (right after the launch) wait for it.
        runCatching { prefs(context).edit().putString(KEY_HISTORY, raw).commit() }
    }

    /** Reads the file (outside the lock) if the history isn't in memory yet. */
    private fun loadInBackground(context: Context) {
        if (synchronized(this) { cache != null }) return
        val parsed = parse(readRaw(context))
        synchronized(this) { if (cache == null) cache = parsed }
    }

    /** Recorded apps, best first. */
    @Synchronized
    fun ranked(context: Context): List<ComponentKey> {
        val now = System.currentTimeMillis()
        return load(context).values
            .sortedByDescending { score(it, now) }
            .mapNotNull { ComponentKey.fromString(it.key) }
    }

    private fun score(entry: Entry, now: Long): Double {
        val ageHours = ((now - entry.lastLaunch).coerceAtLeast(0L)) / 3_600_000.0
        val decay = 0.5.pow(ageHours / HALF_LIFE_HOURS)
        return (1.0 + ln(entry.count.toDouble().coerceAtLeast(1.0))) * decay
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Under the lock. Reads the file only if [warmUp] didn't run yet. */
    private fun load(context: Context): LinkedHashMap<String, Entry> {
        cache?.let { return it }
        return parse(readRaw(context)).also { cache = it }
    }

    private fun readRaw(context: Context): String =
        runCatching { prefs(context).getString(KEY_HISTORY, null) }.getOrNull().orEmpty()

    private fun parse(raw: String): LinkedHashMap<String, Entry> {
        val map = LinkedHashMap<String, Entry>()
        raw.lineSequence().forEach { line ->
            val parts = line.split('|', limit = 3)
            if (parts.size != 3) return@forEach
            val count = parts[0].toIntOrNull() ?: return@forEach
            val last = parts[1].toLongOrNull() ?: return@forEach
            val key = parts[2]
            if (key.isNotEmpty() && count > 0) map[key] = Entry(key, count, last)
        }
        return map
    }

    private fun serialize(entries: Map<String, Entry>): String =
        entries.values.joinToString(separator = "\n") { "${it.count}|${it.lastLaunch}|${it.key}" }
}
