package app.lawnchair.allapps

import android.content.Context
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.lawnchair.data.folder.model.FolderOrderUtils
import app.lawnchair.data.folder.model.FolderViewModel
import app.lawnchair.ios.AppLibraryHost
import app.lawnchair.ios.AppLibrarySectionItem
import app.lawnchair.ios.AppLibrarySpacerItem
import app.lawnchair.ios.AppLibraryTile
import app.lawnchair.ios.AppLibraryTileRowItem
import app.lawnchair.ios.IosAppLibrary
import app.lawnchair.launcher
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.util.categorizeAppsWithSystemAndGoogle
import com.android.launcher3.InvariantDeviceProfile.OnIDPChangeListener
import com.android.launcher3.R
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.allapps.AlphabeticalAppsList
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem
import com.android.launcher3.allapps.PrivateProfileManager
import com.android.launcher3.allapps.WorkProfileManager
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.views.ActivityContext
import com.patrykmichalik.opto.core.onEach
import java.util.function.Predicate

@Suppress("SYNTHETIC_PROPERTY_WITHOUT_JAVA_ORIGIN")
class LawnchairAlphabeticalAppsList<T>(
    private val context: T,
    private val appsStore: AllAppsStore<T>,
    workProfileManager: WorkProfileManager?,
    privateProfileManager: PrivateProfileManager?,
) : AlphabeticalAppsList<T>(context, appsStore, workProfileManager, privateProfileManager),
    OnIDPChangeListener,
    AppLibraryHost
    where T : Context, T : ActivityContext {

    private var hiddenApps: Set<String> = setOf()

    /** Key of the App Library tile whose apps are shown in full, null for the tiles. */
    private var expandedTileKey: String? = null
    private val prefs2 = PreferenceManager2.getInstance(context)
    private val prefs = PreferenceManager.getInstance(context)

    private val viewModel: FolderViewModel by (context as ComponentActivity).viewModels()
    private var folderList = mutableListOf<FolderInfo>()
    private val filteredList = mutableListOf<AppInfo>()

    private val folderOrder = FolderOrderUtils.stringToIntList(prefs.drawerListOrder.get())

    init {
        context.launcher.deviceProfile.inv.addOnChangeListener(this)
        try {
            prefs2.hiddenApps.onEach(launchIn = context.launcher.lifecycleScope) {
                hiddenApps = it
                onAppsUpdated()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to initialize hidden apps", t)
        }
        observeFolders()
        IosAppLibrary.addHost(this)
    }

    private fun observeFolders() {
        viewModel.foldersLiveData.observe(context as LifecycleOwner) { folders ->
            folderList = folders
                .sortedBy { folderOrder.indexOf(it.id) }
                .toMutableList()
            updateAdapterItems()
        }
    }

    override fun updateItemFilter(itemFilter: Predicate<ItemInfo>?) {
        mItemFilter = Predicate { info ->
            require(info is AppInfo) { "`info` must be an instance of `AppInfo`." }
            val componentKey = info.toComponentKey().toString()
            (itemFilter?.test(info) != false) && !hiddenApps.contains(componentKey)
        }
        onAppsUpdated()
    }

    override fun addAppsWithSections(appList: List<AppInfo?>?, startPosition: Int): Int {
        if (appList.isNullOrEmpty()) return startPosition

        // App Library: category tiles instead of the A-Z list (personal and work tabs).
        // Private space keeps its own decorated A-Z sections.
        if (prefs.iosAppLibrary.get()) {
            val validApps = appList.filterNotNull()
            val isPrivateSpace = privateProfileManager != null && isWorkOrPrivateSpace(validApps)
            if (!isPrivateSpace) return addAppLibraryItems(validApps, startPosition)
        }

        val drawerListDefault = prefs.drawerList.get()
        filteredList.clear()
        var position = startPosition

        // Show app drawer folders only on main profile, to prevent state complexity
        if (isWorkOrPrivateSpace(appList)) return super.addAppsWithSections(appList, position)

        if (!drawerListDefault) {
            val validApps = appList.mapNotNull { it }
            val finalCategorizedApps = categorizeAppsWithSystemAndGoogle(validApps, context)

            finalCategorizedApps.forEach { (category, apps) ->
                if (apps.size == 1) {
                    mAdapterItems.add(AdapterItem.asApp(apps.first()))
                } else {
                    val folderInfo = FolderInfo().apply {
                        title = category
                        apps.forEach { add(it) }
                    }
                    mAdapterItems.add(AdapterItem.asFolder(folderInfo))
                }
                position++
            }
        } else {
            folderList.forEach { folder ->
                if (folder.getContents().size > 1) {
                    val folderInfo = FolderInfo()
                    folderInfo.title = folder.title
                    mAdapterItems.add(AdapterItem.asFolder(folderInfo))
                    folder.getContents().forEach { app ->
                        (appsStore.getApp(app.componentKey) as? AppInfo)?.let {
                            folderInfo.add(it)
                            if (prefs.folderApps.get()) filteredList.add(it)
                        }
                    }
                }
                position++
            }
            val remainingApps = appList.filterNot { app -> filteredList.contains(app) && prefs.folderApps.get() }
            position = super.addAppsWithSections(remainingApps, position)
        }

        return position
    }

    /**
     * App Library items: a spacer, then either rows of two tiles ("Suggestions",
     * "Recently Added", then the categories), or the expanded tile: a title with a back arrow
     * followed by its apps as regular labeled icons (4 columns).
     */
    private fun addAppLibraryItems(apps: List<AppInfo>, startPosition: Int): Int {
        var position = startPosition
        val tiles = buildAppLibraryTiles(apps)
        mAdapterItems.add(AppLibrarySpacerItem())
        position++

        val expanded = expandedTileKey?.let { key -> tiles.firstOrNull { it.key == key } }
        if (expanded == null) {
            // The expanded category may have disappeared (e.g. its last app was uninstalled).
            expandedTileKey = null
            tiles.chunked(2).forEach { row ->
                mAdapterItems.add(AppLibraryTileRowItem(row))
                position++
            }
        } else {
            mAdapterItems.add(AppLibrarySectionItem(expanded.title) { collapseExpandedCategory() })
            position++
            expanded.apps.forEach { app ->
                mAdapterItems.add(AdapterItem.asApp(app))
                position++
            }
        }
        return position
    }

    private fun buildAppLibraryTiles(apps: List<AppInfo>): List<AppLibraryTile> {
        val tiles = ArrayList<AppLibraryTile>()
        fun addTile(key: String, title: String, tileApps: List<AppInfo>) {
            if (tileApps.isNotEmpty()) {
                tiles.add(AppLibraryTile(key, title, tileApps) { expandTile(key) })
            }
        }
        addTile(
            IosAppLibrary.TILE_KEY_SUGGESTIONS,
            context.getString(R.string.ios_app_library_suggestions),
            IosAppLibrary.suggestedApps(apps),
        )
        addTile(
            IosAppLibrary.TILE_KEY_RECENTLY_ADDED,
            context.getString(R.string.ios_app_library_recently_added),
            IosAppLibrary.recentlyAddedApps(context, apps),
        )
        val shown = HashSet<String>()
        IosAppLibrary.groupByCategory(context, apps).forEach { (category, categoryApps) ->
            addTile(category.name, context.getString(category.titleRes), categoryApps)
            shown.add(category.name)
        }
        // While an app is being dragged around the Library, the groups with nothing in them yet
        // are shown too, so it can be dropped into any of them.
        if (app.lawnchair.ios.IosAppLibraryDrag.active) {
            app.lawnchair.ios.AppLibraryCategory.entries.forEach { category ->
                if (shown.add(category.name)) {
                    tiles.add(AppLibraryTile(category.name, context.getString(category.titleRes), emptyList()) {})
                }
            }
        }
        return tiles
    }

    private fun expandTile(key: String) {
        if (expandedTileKey == key) return
        expandedTileKey = key
        updateAdapterItems()
    }

    override fun collapseExpandedCategory(): Boolean {
        if (expandedTileKey == null) return false
        expandedTileKey = null
        updateAdapterItems()
        return true
    }

    override fun onAppLibraryDataChanged() {
        if (prefs.iosAppLibrary.get()) onAppsUpdated()
    }

    override fun onIdpChanged(modelPropertiesChanged: Boolean) {
        onAppsUpdated()
    }
}
