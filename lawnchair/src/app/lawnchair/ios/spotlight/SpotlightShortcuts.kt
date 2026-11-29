package app.lawnchair.ios.spotlight

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A conversation or shortcut an app publishes to the home app ("Sam" in a messaging app, "New Tab"). */
internal class SpotlightShortcut(
    val key: String,
    val title: String,
    val appName: String,
    /** A person or group chat (the app marked it as a conversation), listed before plain shortcuts. */
    val conversation: Boolean,
    val info: ShortcutInfo,
)

/**
 * Spotlight's search over the shortcuts apps publish through Android's [LauncherApps]: the recent
 * conversations of messaging apps and the actions apps offer on a long press of their icon.
 *
 * Android only hands these to the default home app, and only what each app chose to publish:
 * Orchard cannot read an app's contacts or messages. Apps that publish nothing simply have no
 * results here.
 */
internal object SpotlightShortcuts {

    private const val TAG = "SpotlightShortcuts"
    private const val CONVERSATION_CATEGORY = "android.shortcut.conversation"
    private const val MAX_PER_APP = 40
    private const val ICON_SIZE_PX = 144

    private val icons = LruCache<String, ImageBitmap>(48)

    /** Every published shortcut of every app, read once when Spotlight opens. Empty when not the home app. */
    suspend fun load(context: Context, appNames: Map<String, String>): List<SpotlightShortcut> = withContext(Dispatchers.IO) {
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return@withContext emptyList()
        val allowed = runCatching { launcherApps.hasShortcutHostPermission() }.getOrDefault(false)
        if (!allowed) return@withContext emptyList()
        var flags = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
            LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
            LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) flags = flags or LauncherApps.ShortcutQuery.FLAG_MATCH_CACHED
        val users: List<UserHandle> = runCatching { launcherApps.profiles }.getOrNull().orEmpty().ifEmpty { listOf(Process.myUserHandle()) }
        val result = ArrayList<SpotlightShortcut>()
        for (user in users) {
            val found = runCatching {
                launcherApps.getShortcuts(LauncherApps.ShortcutQuery().setQueryFlags(flags), user)
            }.onFailure { Log.w(TAG, "Could not read the published shortcuts", it) }.getOrNull().orEmpty()
            found.groupBy { it.`package` }.forEach { (packageName, shortcuts) ->
                val appName = appNames[packageName].orEmpty()
                shortcuts.asSequence()
                    .filter { it.isEnabled }
                    .take(MAX_PER_APP)
                    .forEach { info ->
                        val title = (info.longLabel ?: info.shortLabel)?.toString()?.trim().orEmpty()
                        if (title.isNotEmpty()) {
                            result += SpotlightShortcut(
                                key = "$packageName/${info.id}#${user.hashCode()}",
                                title = title,
                                appName = appName,
                                conversation = info.categories?.contains(CONVERSATION_CATEGORY) == true ||
                                    !info.persons.isNullOrEmpty(),
                                info = info,
                            )
                        }
                    }
            }
        }
        result
    }

    /**
     * The shortcuts whose name matches [query] (every typed word starts a word of the name),
     * conversations first, then shorter names first.
     */
    fun search(all: List<SpotlightShortcut>, query: String, limit: Int): List<SpotlightShortcut> {
        val tokens = words(query)
        if (tokens.isEmpty() || query.trim().length < 2 || all.isEmpty()) return emptyList()
        return all.asSequence()
            .filter { shortcut ->
                val titleWords = words(shortcut.title)
                tokens.all { token -> titleWords.any { it.startsWith(token) } }
            }
            .sortedWith(compareBy<SpotlightShortcut> { !it.conversation }.thenBy { it.title.length })
            .distinctBy { it.title.lowercase(Locale.getDefault()) + "|" + it.info.`package` }
            .take(limit)
            .toList()
    }

    private fun words(text: String): List<String> =
        text.lowercase(Locale.getDefault()).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    fun cachedIcon(key: String): ImageBitmap? = icons.get(key)

    /** The shortcut's own picture (a person's photo for a conversation); off the main thread. */
    fun loadIcon(context: Context, shortcut: SpotlightShortcut): ImageBitmap? {
        icons.get(shortcut.key)?.let { return it }
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return null
        val drawable = runCatching {
            launcherApps.getShortcutBadgedIconDrawable(shortcut.info, context.resources.displayMetrics.densityDpi)
        }.getOrNull() ?: return null
        val bitmap = runCatching { drawable.toBitmap(ICON_SIZE_PX, ICON_SIZE_PX).asImageBitmap() }.getOrNull() ?: return null
        icons.put(shortcut.key, bitmap)
        return bitmap
    }

    /** Opens the conversation or runs the shortcut. Returns false if Android refused. */
    fun open(context: Context, shortcut: SpotlightShortcut): Boolean {
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return false
        return runCatching {
            launcherApps.startShortcut(shortcut.info, null, null)
            true
        }.onFailure { Log.w(TAG, "Could not open a shortcut", it) }.getOrDefault(false)
    }
}
