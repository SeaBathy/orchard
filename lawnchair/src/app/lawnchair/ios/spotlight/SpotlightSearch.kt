package app.lawnchair.ios.spotlight

import android.content.Context
import android.content.pm.LauncherApps
import androidx.annotation.MainThread
import app.lawnchair.LawnchairApp
import app.lawnchair.ios.settings.DeviceIdentity
import app.lawnchair.ios.settings.SystemLinks
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.search.algorithms.engine.SearchResult
import app.lawnchair.search.algorithms.engine.provider.apps.AppMatcher
import app.lawnchair.search.algorithms.engine.provider.apps.MatchResult
import app.lawnchair.search.algorithms.engine.provider.apps.MatchType
import app.lawnchair.search.algorithms.engine.provider.web.CustomWebSearchProvider
import app.lawnchair.search.algorithms.engine.provider.web.GoogleWebSearchProvider
import app.lawnchair.search.algorithms.engine.provider.web.WebSearchProvider
import app.lawnchair.search.algorithms.engine.provider.web.WebSuggestionProvider
import app.lawnchair.search.algorithms.filterHiddenApps
import app.lawnchair.ui.preferences.destinations.HubConditions
import app.lawnchair.ui.preferences.destinations.HubEntry
import app.lawnchair.ui.preferences.destinations.filterHubEntries
import app.lawnchair.ui.preferences.destinations.hubSearchOnlyEntries
import app.lawnchair.ui.preferences.destinations.hubSections
import com.android.launcher3.BuildConfig
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings
import com.android.launcher3.appprediction.PredictionRowView
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfoWithIcon
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.search.StringMatcherUtility
import com.android.launcher3.util.ComponentKey
import com.patrykmichalik.opto.core.firstBlocking
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** A row of the Orchard Settings hub that matched the query, with its resolved texts. */
internal class SpotlightSetting(
    val entry: HubEntry,
    val title: String,
    val parent: String?,
    val links: SystemLinks?,
)

/**
 * The big "Top Hit" row: a calculation / conversion when the query is one, else the best app,
 * a contact that matches better than any app (see [SpotlightSearch.withContacts]), or a setting
 * when no app matches.
 */
internal sealed interface SpotlightTopHit {
    data class App(val app: AppInfo) : SpotlightTopHit
    class Setting(val setting: SpotlightSetting) : SpotlightTopHit
    class Contact(val contact: SpotlightContact) : SpotlightTopHit
    class Answer(val answer: SpotlightAnswer) : SpotlightTopHit
}

internal data class SpotlightResults(
    val query: String = "",
    val topHit: SpotlightTopHit? = null,
    /**
     * How strong [topHit] is, lower is stronger: the app's AppMatcher priority, [SETTING_TOP_HIT_RANK]
     * for a setting, the contact's rank, [ANSWER_TOP_HIT_RANK] for an answer, MAX_VALUE for none.
     */
    val topHitRank: Float = Float.MAX_VALUE,
    val apps: List<AppInfo> = emptyList(),
    val settings: List<SpotlightSetting> = emptyList(),
    val contacts: List<SpotlightContact> = emptyList(),
    /** Conversations and shortcuts published by apps (see [SpotlightShortcuts]). */
    val shortcuts: List<SpotlightShortcut> = emptyList(),
    /** Apps offered as "Search in <app>" for this query (see [SpotlightInAppSearch]). */
    val searchIn: List<SpotlightSearchableApp> = emptyList(),
    val webSuggestions: List<String> = emptyList(),
) {
    /** Every contact shown (the Top Hit one included), to carry over while the next query runs. */
    val allContacts: List<SpotlightContact>
        get() = listOfNotNull((topHit as? SpotlightTopHit.Contact)?.contact) + contacts

    companion object {
        const val SETTING_TOP_HIT_RANK = 3f
        const val ANSWER_TOP_HIT_RANK = -1f
    }
}

/** Everything that is read once (off the main thread) when Spotlight opens. */
internal data class SpotlightConfig(
    val hiddenApps: Set<String>,
    val hiddenAppsInSearch: String,
    val fuzzySearch: Boolean,
    val settings: List<SpotlightSetting>,
    val webProvider: WebSearchProvider,
    val webProviderName: String,
    /**
     * The apps' own labels (LauncherActivityInfo.label), for apps whose title is an Orchard
     * name (e.g. Gmail shown as "Mail") or a custom label; filled in by [SpotlightSearch.loadOriginalLabels].
     */
    val originalLabels: Map<ComponentKey, String> = emptyMap(),
    /** READ_CONTACTS is granted: the Contacts section searches. */
    val contactsGranted: Boolean = false,
    /** The user turned down the "Allow Contacts in Search" row; it never comes back. */
    val contactsPromptDismissed: Boolean = false,
) {
    fun webSearchUrl(query: String): String = runCatching { webProvider.getSearchUrl(query) }
        .getOrElse { GoogleWebSearchProvider.getSearchUrl(query) }
}

/**
 * Spotlight's search backend. Reuses Lawnchair's search pieces instead of new matching code:
 * - apps: [AppMatcher] (the ranked matcher of Lawnchair's local search; fuzzy matches only when
 *   the "fuzzy search" preference is on) with [StringMatcherUtility] as a fallback, filtered by
 *   the hidden apps preferences like the App Library search ([filterHiddenApps]);
 * - settings: the Orchard Settings hub catalog ([hubSections] / [filterHubEntries]);
 * - contacts: [SpotlightContacts] (ContactsContract, only with READ_CONTACTS; Spotlight's
 *   "Allow Contacts in Search" row asks for it once);
 * - calculations and unit conversions: [SpotlightCalculator] / [SpotlightConversions], shown
 *   as the Top Hit;
 * - web: the web search provider preference ([WebSearchProvider]) and [WebSuggestionProvider].
 */
internal class SpotlightSearch(private val launcher: Launcher) {

    private val context: Context get() = launcher

    /** Reads preferences and the Settings hub rows; call off the main thread. */
    suspend fun loadConfig(): SpotlightConfig = withContext(Dispatchers.IO) {
        val prefs = PreferenceManager.getInstance(context)
        val prefs2 = PreferenceManager2.getInstance(context)
        val webProvider = runCatching { prefs2.webSuggestionProvider.firstBlocking().configure(context) }
            .getOrDefault(GoogleWebSearchProvider)
        val webProviderName = runCatching {
            if (webProvider is CustomWebSearchProvider) {
                webProvider.getDisplayName().ifBlank { context.getString(webProvider.label) }
            } else {
                context.getString(webProvider.label)
            }
        }.getOrDefault("")
        SpotlightConfig(
            hiddenApps = runCatching { prefs2.hiddenApps.firstBlocking() }.getOrDefault(emptySet()),
            hiddenAppsInSearch = runCatching { prefs2.hiddenAppsInSearch.firstBlocking() }.getOrDefault(""),
            fuzzySearch = runCatching { prefs2.enableFuzzySearch.firstBlocking() }.getOrDefault(false),
            settings = runCatching { loadSettings(prefs, prefs2) }.getOrDefault(emptyList()),
            webProvider = webProvider,
            webProviderName = webProviderName,
            contactsGranted = runCatching { SpotlightContacts.hasPermission(context) }.getOrDefault(false),
            contactsPromptDismissed = SpotlightContacts.isPromptDismissed(context),
        )
    }

    private fun loadSettings(prefs: PreferenceManager, prefs2: PreferenceManager2): List<SpotlightSetting> {
        val links = SystemLinks.cachedOrResolve(context)
        val conditions = HubConditions(
            hasTelephony = DeviceIdentity.hasTelephony(context),
            hasBluetooth = DeviceIdentity.hasBluetooth(context),
            deckLayout = prefs2.deckLayout.firstBlocking(),
            recentsAvailable = LawnchairApp.isRecentsEnabled || BuildConfig.DEBUG,
            debugMenuEnabled = prefs.enableDebugMenu.get(),
            developerOptionsEnabled = DeviceIdentity.isDeveloperOptionsEnabled(context),
        )
        return (hubSections(links, conditions).flatten() + hubSearchOnlyEntries(links, conditions))
            .distinctBy { it.key }
            .map { entry ->
                SpotlightSetting(
                    entry = entry,
                    title = context.getString(entry.title),
                    parent = entry.parent?.let { context.getString(it) },
                    links = links,
                )
            }
    }

    /**
     * The own labels of [apps] (titles may be Orchard names or custom labels), so typing
     * "gmail" still finds "Mail". Reads LauncherApps off the main thread; cached for the process
     * while the app set and locale stay the same.
     */
    suspend fun loadOriginalLabels(apps: List<AppInfo>): Map<ComponentKey, String> = withContext(Dispatchers.IO) {
        val keys = apps.mapTo(HashSet()) { it.toComponentKey() }
        val locale = Locale.getDefault()
        labelCache?.let { cached ->
            if (cached.locale == locale && cached.keys == keys) return@withContext cached.labels
        }
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return@withContext emptyMap()
        val labels = HashMap<ComponentKey, String>()
        apps.mapNotNull { it.user }.distinct().forEach { user ->
            val activities = runCatching { launcherApps.getActivityList(null, user) }.getOrNull().orEmpty()
            activities.forEach { info ->
                val key = ComponentKey(info.componentName, info.user)
                if (key in keys) {
                    runCatching { info.label?.toString() }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?.let { labels[key] = it }
                }
            }
        }
        labelCache = LabelCache(locale, keys, labels)
        labels
    }

    /** The launcher's current app list (the App Library's store). */
    @MainThread
    fun appsSnapshot(): List<AppInfo> = runCatching { launcher.appsView?.appsStore?.apps?.toList() }
        .getOrNull()
        .orEmpty()

    /**
     * Four apps for the "Suggestions" row: the most frequently / recently launched apps
     * ([SpotlightLaunchHistory]), then the launcher's app predictions (when an app prediction
     * service is available), then the dock, then the first apps alphabetically.
     */
    @MainThread
    fun suggestions(apps: List<AppInfo>, config: SpotlightConfig, count: Int = SUGGESTION_COUNT): List<AppInfo> {
        val byKey = LinkedHashMap<ComponentKey, AppInfo>()
        apps.forEach { app ->
            if (isLaunchable(app) && app.toComponentKey().toString() !in config.hiddenApps) {
                byKey.putIfAbsent(app.toComponentKey(), app)
            }
        }
        if (byKey.isEmpty()) return emptyList()
        val picked = LinkedHashSet<AppInfo>()
        val add: (ComponentKey) -> Unit = { key ->
            if (picked.size < count) byKey[key]?.let { picked.add(it) }
        }
        SpotlightLaunchHistory.ranked(context).forEach(add)
        predictedKeys().forEach(add)
        dockKeys().forEach(add)
        byKey.values.forEach { if (picked.size < count) picked.add(it) }
        return picked.toList()
    }

    /**
     * Live results for [query]: top hit (a calculation / unit conversion first), apps and
     * settings. Contacts ([contacts], merged with [withContacts]) and web suggestions come
     * separately. Runs off the main thread.
     */
    fun search(apps: List<AppInfo>, query: String, config: SpotlightConfig): SpotlightResults {
        val answer = runCatching { SpotlightCalculator.answer(query) ?: SpotlightConversions.answer(query) }.getOrNull()
        val rankedApps = searchApps(apps, query, config, MAX_APPS + 1)
        val matchedApps = rankedApps.map { it.app }
        val matchedSettings = searchSettings(query, config).take(MAX_SETTINGS + 1)
        if (answer != null) {
            // The answer is the Top Hit; apps and settings keep all their rows below it.
            return SpotlightResults(
                query = query,
                topHit = SpotlightTopHit.Answer(answer),
                topHitRank = SpotlightResults.ANSWER_TOP_HIT_RANK,
                apps = matchedApps.take(MAX_APPS),
                settings = matchedSettings.take(MAX_SETTINGS),
            )
        }
        val firstWord = query.trim().lowercase(Locale.getDefault()).substringBefore(' ')
        val topHit: SpotlightTopHit? = matchedApps.firstOrNull()?.let { SpotlightTopHit.App(it) }
            ?: matchedSettings.firstOrNull()
                ?.takeIf { it.title.lowercase(Locale.getDefault()).startsWith(firstWord) }
                ?.let { SpotlightTopHit.Setting(it) }
        val topApp = (topHit as? SpotlightTopHit.App)?.app
        val topSetting = (topHit as? SpotlightTopHit.Setting)?.setting
        val topHitRank = when (topHit) {
            is SpotlightTopHit.App -> rankedApps.first().match.type.priority.toFloat()
            is SpotlightTopHit.Setting -> SpotlightResults.SETTING_TOP_HIT_RANK
            else -> Float.MAX_VALUE
        }
        return SpotlightResults(
            query = query,
            topHit = topHit,
            topHitRank = topHitRank,
            apps = matchedApps.filter { it !== topApp }.take(MAX_APPS),
            settings = matchedSettings.filter { it !== topSetting }.take(MAX_SETTINGS),
        )
    }

    /**
     * [base] (from [search]) with [contacts] (best first): the best contact becomes the Top Hit
     * when it matches better than the app / setting there (e.g. "mom", or "john" for John Smith
     * over the app "Johnson Bank"); an app or setting it replaces goes back to its section.
     * Never replaces a calculation / conversion. Cheap; runs on the main thread.
     */
    fun withContacts(base: SpotlightResults, contacts: List<SpotlightContact>): SpotlightResults {
        val best = contacts.firstOrNull() ?: return base.copy(contacts = emptyList())
        val promote = base.topHit !is SpotlightTopHit.Answer &&
            base.query.length >= MIN_CONTACT_TOP_HIT_QUERY &&
            best.rank <= SpotlightContacts.RANK_PREFIX &&
            best.rank < base.topHitRank
        if (!promote) return base.copy(contacts = contacts.take(MAX_CONTACTS))
        val promoted = base.copy(
            topHit = SpotlightTopHit.Contact(best),
            topHitRank = best.rank,
            contacts = contacts.drop(1).take(MAX_CONTACTS),
        )
        return when (val previous = base.topHit) {
            is SpotlightTopHit.App -> promoted.copy(apps = (listOf(previous.app) + base.apps).take(MAX_APPS))
            is SpotlightTopHit.Setting -> promoted.copy(settings = (listOf(previous.setting) + base.settings).take(MAX_SETTINGS))
            else -> promoted
        }
    }

    private fun searchApps(apps: List<AppInfo>, query: String, config: SpotlightConfig, limit: Int): List<RankedApp> {
        val q = query.trim().lowercase(Locale.getDefault())
        if (q.isEmpty()) return emptyList()
        val matcher = StringMatcherUtility.StringMatcher.getInstance()
        val qTokens = q.split(WHITESPACE).filter { it.isNotEmpty() }
        return apps.asSequence()
            .filter(::isLaunchable)
            .filterHiddenApps(q, config.hiddenApps, config.hiddenAppsInSearch)
            .mapNotNull { app ->
                val title = app.title?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                // The displayed title first; then the app's own label (titles can be Orchard
                // names like "Mail" for Gmail, or custom labels); then its package name.
                var best = matchLabel(title, q, config, matcher)
                val original = config.originalLabels[app.toComponentKey()]
                if (original != null && !original.equals(title, ignoreCase = true)) {
                    val originalMatch = matchLabel(original, q, config, matcher)
                    if (originalMatch != null) {
                        val weighted = MatchResult(originalMatch.score * ORIGINAL_LABEL_WEIGHT, originalMatch.type)
                        val current = best
                        if (current == null || isBetter(weighted, current)) best = weighted
                    }
                }
                if (best == null) best = matchPackage(app.componentName?.packageName, qTokens)
                best?.let { RankedApp(app, title, it) }
            }
            .sortedWith(
                compareBy<RankedApp>(
                    { it.match.type.priority },
                    { -it.match.score },
                    { it.title.lowercase(Locale.getDefault()) },
                ),
            )
            .distinctBy { it.app.toComponentKey() }
            .take(limit)
            .toList()
    }

    /** [AppMatcher] on one label; fuzzy matches only with the fuzzy search preference on. */
    private fun matchLabel(
        label: String,
        q: String,
        config: SpotlightConfig,
        matcher: StringMatcherUtility.StringMatcher,
    ): MatchResult? {
        val match = AppMatcher.match(label, q)
        return when (match.type) {
            MatchType.NO_MATCH -> null
            MatchType.FUZZY -> match.takeIf { config.fuzzySearch }
            else -> match
        } ?: if (StringMatcherUtility.matches(q, label, matcher)) {
            // Word-start matches the plain matcher knows about (e.g. CJK, camel case).
            MatchResult(0.7f, MatchType.SUBSTRING)
        } else {
            null
        }
    }

    /**
     * Every query word is the start of a distinctive part of the package name ("spotify" for
     * com.spotify.music). Generic parts (com, android, google, ...) are ignored so short queries
     * don't match every app of a vendor; ranked below label matches.
     */
    private fun matchPackage(packageName: String?, qTokens: List<String>): MatchResult? {
        if (packageName.isNullOrEmpty() || qTokens.isEmpty() || qTokens.sumOf { it.length } < MIN_PACKAGE_QUERY) return null
        val parts = packageName.lowercase(Locale.ROOT)
            .split('.', '_')
            .filter { it.isNotEmpty() && it !in GENERIC_PACKAGE_PARTS }
        if (parts.isEmpty()) return null
        val matches = qTokens.all { token -> parts.any { it.startsWith(token) } }
        return if (matches) MatchResult(PACKAGE_MATCH_SCORE, MatchType.ALL_TOKENS_PRESENT) else null
    }

    private fun isBetter(a: MatchResult, b: MatchResult): Boolean =
        a.type.priority < b.type.priority || (a.type.priority == b.type.priority && a.score > b.score)

    private class RankedApp(val app: AppInfo, val title: String, val match: MatchResult)

    private class LabelCache(val locale: Locale, val keys: Set<ComponentKey>, val labels: Map<ComponentKey, String>)

    private fun searchSettings(query: String, config: SpotlightConfig): List<SpotlightSetting> {
        if (config.settings.isEmpty()) return emptyList()
        val byKey = config.settings.associateBy { it.entry.key }
        return filterHubEntries(
            query = query,
            entries = config.settings.map { it.entry },
            titleOf = { byKey[it.key]?.title.orEmpty() },
            parentOf = { byKey[it.key]?.parent },
        ).mapNotNull { byKey[it.key] }
    }

    /**
     * Matching contacts, best first (one more than the section shows, in case the best becomes
     * the Top Hit). Empty without READ_CONTACTS. Queries on the IO dispatcher and stops the
     * provider query when the calling coroutine is cancelled.
     */
    suspend fun contacts(query: String): List<SpotlightContact> =
        SpotlightContacts.search(context, query, MAX_CONTACTS + 1)

    /** Search suggestions of the web search provider (if enabled in the search preferences). */
    fun webSuggestions(query: String): Flow<List<String>> =
        flow { emitAll(WebSuggestionProvider.search(context, query)) }
            .map { results ->
                results.filterIsInstance<SearchResult.WebSuggestion>()
                    .map { it.suggestion }
                    .filter { !it.equals(query.trim(), ignoreCase = true) }
                    .distinct()
                    .take(MAX_WEB_SUGGESTIONS)
            }
            .catch { emit(emptyList()) }
            .flowOn(Dispatchers.IO)

    /** Leaves out apps of a paused work profile or a locked private space. */
    private fun isLaunchable(app: AppInfo): Boolean {
        if (app.intent == null) return false
        val unavailable = ItemInfoWithIcon.FLAG_DISABLED_QUIET_USER or ItemInfoWithIcon.FLAG_DISABLED_LOCKED_USER
        return (app.runtimeStatusFlags and unavailable) == 0
    }

    /** All apps predictions (bound to the drawer's prediction row, even when it is hidden). */
    private fun predictedKeys(): List<ComponentKey> = runCatching {
        launcher.appsView?.floatingHeaderView
            ?.findFixedRowByType(PredictionRowView::class.java)
            ?.predictedApps
            .orEmpty()
            .mapNotNull { item -> item.targetComponent?.let { ComponentKey(it, item.user) } }
    }.getOrDefault(emptyList())

    /** The dock's app icons, left to right. */
    private fun dockKeys(): List<ComponentKey> = runCatching {
        val container = launcher.hotseat?.shortcutsAndWidgets
        if (container == null) {
            emptyList()
        } else {
            (0 until container.childCount)
                .mapNotNull { container.getChildAt(it).tag as? WorkspaceItemInfo }
                .filter { it.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPLICATION }
                .sortedWith(compareBy({ it.cellY }, { it.cellX }))
                .mapNotNull { info -> info.targetComponent?.let { ComponentKey(it, info.user) } }
        }
    }.getOrDefault(emptyList())

    companion object {
        const val SUGGESTION_COUNT = 4
        const val MAX_APPS = 8
        const val MAX_SETTINGS = 4
        const val MAX_CONTACTS = 4
        const val MAX_SHORTCUTS = 5
        const val MAX_SEARCH_IN = 4
        const val MAX_WEB_SUGGESTIONS = 3

        /** A contact can be the Top Hit from this many typed characters on. */
        private const val MIN_CONTACT_TOP_HIT_QUERY = 2

        /** A match on the app's own label ranks just below the same kind of match on its title. */
        private const val ORIGINAL_LABEL_WEIGHT = 0.98f
        private const val PACKAGE_MATCH_SCORE = 0.5f
        private const val MIN_PACKAGE_QUERY = 3
        private val WHITESPACE = Regex("\\s+")
        private val GENERIC_PACKAGE_PARTS = setOf(
            "com", "org", "net", "io", "de", "co", "app", "apps", "android", "google", "gms",
            "samsung", "sec", "miui", "xiaomi", "huawei", "oneplus", "oplus", "coloros", "nothing",
            "launcher", "lawnchair", "mobile", "client", "release", "prod",
        )

        @Volatile
        private var labelCache: LabelCache? = null
    }
}
