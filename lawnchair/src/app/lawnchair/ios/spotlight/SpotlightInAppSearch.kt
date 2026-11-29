package app.lawnchair.ios.spotlight

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import com.android.launcher3.model.data.AppInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An installed app that accepts a search from outside ("Search in YouTube"). */
internal class SpotlightSearchableApp(
    val app: AppInfo,
    val title: String,
    /** The activity that takes Android's standard search request. */
    val target: ComponentName,
)

/**
 * "Search in <app>" rows: hands the typed text to an app's own search.
 *
 * Uses Android's standard search request (Intent.ACTION_SEARCH with the text as
 * SearchManager.QUERY), which apps opt into by declaring it. Orchard never sees the results: the
 * app opens and searches by itself. Only apps the user has on the phone and that declare this are
 * offered.
 */
internal object SpotlightInAppSearch {

    private const val TAG = "SpotlightInAppSearch"

    /** The launcher's apps that declare a search entry point, in the order of [apps]. */
    suspend fun load(context: Context, apps: List<AppInfo>): List<SpotlightSearchableApp> = withContext(Dispatchers.IO) {
        val byPackage = LinkedHashMap<String, AppInfo>()
        apps.forEach { app -> app.targetPackage?.let { byPackage.putIfAbsent(it, app) } }
        if (byPackage.isEmpty()) return@withContext emptyList()
        val handlers = runCatching {
            context.packageManager.queryIntentActivities(Intent(Intent.ACTION_SEARCH), PackageManager.MATCH_DEFAULT_ONLY)
        }.onFailure { Log.w(TAG, "Could not list searchable apps", it) }.getOrNull().orEmpty()
        val targets = HashMap<String, ComponentName>()
        for (handler in handlers) {
            val info = handler.activityInfo ?: continue
            if (!info.exported || !info.enabled) continue
            if (info.packageName == context.packageName) continue
            targets.putIfAbsent(info.packageName, ComponentName(info.packageName, info.name))
        }
        byPackage.mapNotNull { (packageName, app) ->
            val target = targets[packageName] ?: return@mapNotNull null
            val title = app.title?.toString()?.trim().orEmpty()
            if (title.isEmpty()) null else SpotlightSearchableApp(app, title, target)
        }
    }

    /**
     * Which apps to offer for a query: the ones named first (so "you" offers YouTube), then the
     * rest in the launcher's order, at most [limit].
     */
    fun pick(all: List<SpotlightSearchableApp>, preferred: Set<String>, limit: Int): List<SpotlightSearchableApp> {
        if (all.isEmpty() || limit <= 0) return emptyList()
        val first = all.filter { it.app.targetPackage in preferred }
        return (first + all.filter { it.app.targetPackage !in preferred }).take(limit)
    }

    fun intent(target: SpotlightSearchableApp, query: String): Intent =
        Intent(Intent.ACTION_SEARCH)
            .setComponent(target.target)
            .putExtra(SearchManager.QUERY, query)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
