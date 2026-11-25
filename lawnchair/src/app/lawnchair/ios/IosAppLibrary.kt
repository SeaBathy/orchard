package app.lawnchair.ios

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.UserHandle
import android.transition.ChangeBounds
import android.transition.TransitionManager
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import app.lawnchair.ios.glass.GlassDrawable
import app.lawnchair.ios.glass.GlassStyle
import app.lawnchair.ios.glass.IosGlass
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.BubbleTextView
import com.android.launcher3.DeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.allapps.BaseAllAppsAdapter
import com.android.launcher3.appprediction.PredictionRowView
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.launcher3.util.Themes
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Orchard "App Library": the app drawer shown on a dimmed, blurred home screen, with a rounded
 * "App Library" search field and the apps grouped into category tiles.
 *
 * Everything here is switched by [PreferenceManager.iosAppLibrary]; when it is off the stock
 * Lawnchair drawer (A-Z list) is used.
 *
 * - Tiles: [app.lawnchair.allapps.LawnchairAlphabeticalAppsList] builds [AppLibraryTile]s
 *   ("Suggestions", "Recently Added", then one per category) and emits one
 *   [AppLibraryTileRowItem] per row of two tiles (rendered by [AppLibraryTileRowView]). Tapping
 *   the small-icon cluster of a tile expands that category in place: an [AppLibrarySectionItem]
 *   with a back arrow followed by the regular 4 column labeled icon grid. Search results are not
 *   affected.
 * - Categories and install times come from [LauncherApps], resolved off the main thread and
 *   cached per package until the package changes ([metaOf]).
 * - Backdrop: the all apps scrim uses [BACKDROP_COLOR] with the drawer opacity pref as alpha,
 *   the home screen stays visible behind it (see AllAppsState) and is blurred with a
 *   [RenderEffect] driven by [onAllAppsProgress]. On devices with cross-window blur the
 *   DepthController additionally blurs the wallpaper.
 */
object IosAppLibrary {

    /** Number of icon columns of an expanded category. */
    const val NUM_COLUMNS = 4

    /** Base color of the dimmed backdrop; its alpha comes from the drawer opacity pref. */
    const val BACKDROP_COLOR = Color.BLACK

    /** Placeholder / secondary text color on the dark backdrop. */
    @JvmField
    val PLACEHOLDER_COLOR = Color.argb(160, 235, 235, 245)

    /** Translucent "frosted" fill of the tiles and of the search field. */
    @JvmField
    val TILE_FILL = Color.argb(51, 255, 255, 255)
    private val SEARCH_FIELD_FILL = Color.argb(56, 255, 255, 255)
    internal val LABEL_SHADOW_COLOR = Color.argb(64, 0, 0, 0)

    // Layout, in dp, measured on a 427dp wide screen (1 reference pt ~ 1.086dp). Horizontal metrics
    // scale with the screen width, see [layoutScale].
    internal const val DESIGN_WIDTH_DP = 428f // 30 + 172 + 24 + 172 + 30
    internal const val SIDE_MARGIN_DP = 30f
    internal const val COLUMN_GAP_DP = 24f
    internal const val TILE_DP = 172f
    internal const val ROW_PITCH_DP = 213f
    internal const val TILE_RADIUS_DP = 22f
    internal const val TILE_ICON_DP = 64f // must match ios_app_library_tile_icon.xml
    internal const val TILE_ICON_GAP_DP = 16f
    internal const val MINI_ICON_DP = 26f
    internal const val MINI_ICON_GAP_DP = 6.5f
    internal const val LABEL_TOP_GAP_DP = 7f
    internal const val LABEL_TEXT_SP = 12.5f
    private const val SEARCH_FIELD_TOP_DP = 82f
    private const val SEARCH_FIELD_MIN_GAP_BELOW_STATUS_BAR_DP = 16f
    private const val SEARCH_FIELD_HEIGHT_DP = 50f
    private const val SEARCH_FIELD_CORNER_RADIUS_DP = 13f
    private const val SEARCH_FIELD_INNER_START_DP = 12f
    private const val GLASS_SEARCH_FIELD_INNER_START_DP = 18f

    /** Liquid Glass: the App Library backdrop is the dimmed, blurred home screen. */
    private const val GLASS_BACKDROP_LUMA = 0.2f
    private const val SEARCH_GLYPH_DP = 18f
    private const val SEARCH_GLYPH_GAP_DP = 6f
    private const val SEARCH_TEXT_SIZE_SP = 17f
    private const val FIRST_TILE_BELOW_FIELD_DP = 36f // 168 - (82 + 50)

    private const val BLUR_RADIUS_DP = 30f
    private const val SUGGESTIONS_COUNT = 4
    private const val RECENTLY_ADDED_COUNT = 8
    private const val MAX_CACHED_PACKAGES = 4096
    private const val REBUILD_DELAY_MS = 150L

    const val TILE_KEY_SUGGESTIONS = "suggestions"
    const val TILE_KEY_RECENTLY_ADDED = "recently_added"

    private var lastBlurRadius = 0
    private var blurTarget: WeakReference<Launcher>? = null

    @JvmStatic
    fun isEnabled(context: Context): Boolean =
        PreferenceManager.getInstance(context).iosAppLibrary.get()

    // ---------------------------------------------------------------------------------------
    // Backdrop
    // ---------------------------------------------------------------------------------------

    /**
     * Whether the home screen stays visible (and gets blurred) behind the App Library instead of
     * fading out. Needs [RenderEffect] (Android 12+); tablets keep the stock bottom sheet.
     */
    @JvmStatic
    fun keepsHomeScreenVisible(launcher: Launcher): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !launcher.deviceProfile.isTablet &&
            isEnabled(launcher)

    /**
     * Called for every frame of the home <-> all apps transition.
     *
     * @param openProgress 0 when all apps is closed, 1 when it is fully open.
     */
    @JvmStatic
    fun onAllAppsProgress(launcher: Launcher, openProgress: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (blurTarget?.get() !== launcher) {
            // New launcher instance (e.g. after a recreate): its views carry no effect yet.
            blurTarget = WeakReference(launcher)
            lastBlurRadius = 0
        }
        val progress = if (keepsHomeScreenVisible(launcher)) openProgress.coerceIn(0f, 1f) else 0f
        val radius = (Utilities.dpToPx(BLUR_RADIUS_DP) * progress).roundToInt()
        // Only clear an effect we applied, so other blurs (folders, control center) survive
        // the many no-op progress updates while all apps is closed.
        if (radius == lastBlurRadius) return
        lastBlurRadius = radius
        val effect = if (radius < 1) {
            null
        } else {
            RenderEffect.createBlurEffect(radius.toFloat(), radius.toFloat(), Shader.TileMode.CLAMP)
        }
        applyHomeScreenEffect(launcher, effect)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun applyHomeScreenEffect(launcher: Launcher, effect: RenderEffect?) {
        val workspace = launcher.workspace ?: return
        listOf<View?>(workspace, launcher.hotseat, workspace.pageIndicator as? View)
            .forEach { it?.setRenderEffect(effect) }
    }

    // ---------------------------------------------------------------------------------------
    // App metadata (category, install time): resolved off the main thread
    // ---------------------------------------------------------------------------------------

    private class AppMeta(val category: AppLibraryCategory, val firstInstallTime: Long)

    /** Cached for packages that can't be resolved too, until the package changes. */
    private val NEGATIVE_META = AppMeta(AppLibraryCategory.UTILITIES, 0L)

    /** Metadata per "package#user". */
    private val metaCache = ConcurrentHashMap<String, AppMeta>()

    /** Packages waiting to be resolved on [UI_HELPER_EXECUTOR], per "package#user". */
    private val pendingPackages = ConcurrentHashMap<String, Pair<String, UserHandle>>()
    private val resolveScheduled = AtomicBoolean(false)
    private val packageCallbackRegistered = AtomicBoolean(false)

    /** Lists showing the App Library; main thread only. */
    private val hosts: MutableSet<AppLibraryHost> =
        Collections.newSetFromMap(WeakHashMap<AppLibraryHost, Boolean>())

    private val rebuildHosts = Runnable {
        hosts.toList().forEach { it.onAppLibraryDataChanged() }
    }

    /** Registers a list to be rebuilt when categories, install times or suggestions change. */
    @JvmStatic
    @MainThread
    fun addHost(host: AppLibraryHost) {
        hosts.add(host)
    }

    private fun packageKey(packageName: String, user: UserHandle) = "$packageName#${user.hashCode()}"

    /**
     * Cached metadata of [app], or null on a cache miss. A miss never blocks: the package is
     * queued for [resolvePendingPackages] and the hosts are rebuilt once it is resolved.
     */
    private fun metaOf(context: Context, app: AppInfo): AppMeta? {
        val packageName = app.targetPackage ?: return NEGATIVE_META
        val user = app.user ?: return NEGATIVE_META
        val key = packageKey(packageName, user)
        metaCache[key]?.let { return it }
        if (pendingPackages.putIfAbsent(key, packageName to user) == null) {
            scheduleResolve(context.applicationContext)
        }
        return null
    }

    private fun scheduleResolve(appContext: Context) {
        registerPackageCallback(appContext)
        if (resolveScheduled.compareAndSet(false, true)) {
            UI_HELPER_EXECUTOR.execute { resolvePendingPackages(appContext) }
        }
    }

    @WorkerThread
    private fun resolvePendingPackages(appContext: Context) {
        val launcherApps = appContext.getSystemService(LauncherApps::class.java)
        var resolvedAny = false
        while (true) {
            val batch = pendingPackages.entries.toList()
            if (batch.isEmpty()) break
            if (metaCache.size + batch.size > MAX_CACHED_PACKAGES) metaCache.clear()
            for ((key, value) in batch) {
                metaCache[key] = resolveMeta(launcherApps, value.first, value.second)
                pendingPackages.remove(key)
                resolvedAny = true
            }
        }
        resolveScheduled.set(false)
        // Packages queued between the last batch and clearing the flag.
        if (pendingPackages.isNotEmpty()) scheduleResolve(appContext)
        if (resolvedAny) postRebuild()
    }

    @WorkerThread
    private fun resolveMeta(launcherApps: LauncherApps?, packageName: String, user: UserHandle): AppMeta {
        return try {
            val info = launcherApps?.getActivityList(packageName, user)?.firstOrNull()
                ?: return NEGATIVE_META
            AppMeta(
                AppLibraryCategory.fromApplicationInfo(info.applicationInfo),
                info.firstInstallTime,
            )
        } catch (_: Exception) {
            NEGATIVE_META
        }
    }

    /** Debounced rebuild of all hosts on the main thread. */
    private fun postRebuild() {
        val handler = MAIN_EXECUTOR.handler
        handler.removeCallbacks(rebuildHosts)
        handler.postDelayed(rebuildHosts, REBUILD_DELAY_MS)
    }

    /** Drops cached metadata of changed packages; they are resolved again on the next rebuild. */
    private fun registerPackageCallback(appContext: Context) {
        if (!packageCallbackRegistered.compareAndSet(false, true)) return
        val callback = object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String?, user: UserHandle?) =
                invalidate(packageName, user)

            override fun onPackageAdded(packageName: String?, user: UserHandle?) =
                invalidate(packageName, user)

            override fun onPackageChanged(packageName: String?, user: UserHandle?) =
                invalidate(packageName, user)

            override fun onPackagesAvailable(
                packageNames: Array<out String>?,
                user: UserHandle?,
                replacing: Boolean,
            ) {
                packageNames?.forEach { invalidate(it, user) }
            }

            override fun onPackagesUnavailable(
                packageNames: Array<out String>?,
                user: UserHandle?,
                replacing: Boolean,
            ) {
                packageNames?.forEach { invalidate(it, user) }
            }
        }
        try {
            appContext.getSystemService(LauncherApps::class.java)
                ?.registerCallback(callback, MAIN_EXECUTOR.handler)
        } catch (_: Exception) {
            packageCallbackRegistered.set(false)
        }
    }

    private fun invalidate(packageName: String?, user: UserHandle?) {
        if (packageName == null || user == null) return
        if (metaCache.remove(packageKey(packageName, user)) != null) postRebuild()
    }

    /** The App Library category of [app]; "Utilities" until its category is resolved. */
    @JvmStatic
    fun categoryOf(context: Context, app: AppInfo): AppLibraryCategory =
        overrideOf(context, app) ?: metaOf(context, app)?.category ?: AppLibraryCategory.UTILITIES

    // ---------------------------------------------------------------------------------------
    // Groups chosen by the user (dragging an app onto another group, see IosAppLibraryDrag)
    // ---------------------------------------------------------------------------------------

    private const val OVERRIDES_FILE = "orchard_app_library_groups"
    private var overrides: HashMap<String, AppLibraryCategory>? = null

    private fun overrideKey(info: ItemInfo): String? {
        val component = info.targetComponent ?: return null
        val user = info.user ?: return null
        return component.flattenToShortString() + "#" + user.hashCode()
    }

    @MainThread
    private fun loadOverrides(context: Context): HashMap<String, AppLibraryCategory> {
        overrides?.let { return it }
        val map = HashMap<String, AppLibraryCategory>()
        runCatching {
            context.applicationContext.getSharedPreferences(OVERRIDES_FILE, Context.MODE_PRIVATE).all.forEach { (key, value) ->
                val category = (value as? String)?.let { name -> AppLibraryCategory.entries.firstOrNull { it.name == name } }
                if (category != null) map[key] = category
            }
        }
        overrides = map
        return map
    }

    private fun overrideOf(context: Context, app: ItemInfo): AppLibraryCategory? {
        val map = overrides ?: loadOverrides(context)
        if (map.isEmpty()) return null
        return map[overrideKey(app) ?: return null]
    }

    /** Puts [app] into [category] for good (until it is moved again) and redraws the Library. */
    @JvmStatic
    @MainThread
    fun setCategoryOverride(context: Context, app: ItemInfo, category: AppLibraryCategory) {
        val key = overrideKey(app) ?: return
        val map = loadOverrides(context)
        if (map[key] == category) return
        map[key] = category
        runCatching {
            context.applicationContext.getSharedPreferences(OVERRIDES_FILE, Context.MODE_PRIVATE)
                .edit().putString(key, category.name).apply()
        }
        val handler = MAIN_EXECUTOR.handler
        handler.removeCallbacks(rebuildHosts)
        handler.post(rebuildHosts)
    }

    // ---------------------------------------------------------------------------------------
    // Tiles
    // ---------------------------------------------------------------------------------------

    /** All apps predictions used by the "Suggestions" tile; main thread. */
    private var predictedItems: List<ItemInfo> = emptyList()

    /**
     * Picks up the latest all apps predictions (bound to the drawer's prediction row by
     * QuickstepLauncher, even when that row is hidden) and rebuilds the tiles if they changed.
     * Called when all apps opens. Without an app prediction service there are none, and the
     * "Suggestions" tile is skipped.
     */
    @JvmStatic
    @MainThread
    fun refreshSuggestions(launcher: Launcher) {
        if (!isEnabled(launcher)) return
        val items: List<ItemInfo> = try {
            launcher.appsView?.floatingHeaderView
                ?.findFixedRowByType(PredictionRowView::class.java)
                ?.predictedApps
        } catch (_: Exception) {
            null
        } ?: return
        val unchanged = items.size == predictedItems.size && items.indices.all { i ->
            items[i].targetComponent == predictedItems[i].targetComponent &&
                items[i].user == predictedItems[i].user
        }
        if (unchanged) return
        predictedItems = items.toList()
        val handler = MAIN_EXECUTOR.handler
        handler.removeCallbacks(rebuildHosts)
        handler.post(rebuildHosts)
    }

    /**
     * Groups [apps] (already sorted by label) into App Library categories: largest category
     * first, "Utilities" always last. Apps keep their relative order inside a category.
     */
    @JvmStatic
    fun groupByCategory(
        context: Context,
        apps: List<AppInfo>,
    ): List<Pair<AppLibraryCategory, List<AppInfo>>> {
        val groups = LinkedHashMap<AppLibraryCategory, MutableList<AppInfo>>()
        for (app in apps) {
            groups.getOrPut(categoryOf(context, app)) { ArrayList() }.add(app)
        }
        return groups.entries
            .sortedWith(
                compareBy<Map.Entry<AppLibraryCategory, MutableList<AppInfo>>> {
                    it.key == AppLibraryCategory.UTILITIES
                }
                    .thenByDescending { it.value.size }
                    .thenBy { it.key.ordinal },
            )
            .map { it.key to it.value.toList() }
    }

    /** Predicted apps that are part of [apps] (so the work tab only suggests work apps). */
    @JvmStatic
    fun suggestedApps(apps: List<AppInfo>): List<AppInfo> {
        if (predictedItems.isEmpty()) return emptyList()
        val byKey = HashMap<ComponentKey, AppInfo>()
        for (app in apps) {
            val component = app.componentName ?: continue
            val user = app.user ?: continue
            byKey[ComponentKey(component, user)] = app
        }
        return predictedItems.asSequence()
            .mapNotNull { item ->
                val component = item.targetComponent ?: return@mapNotNull null
                val user = item.user ?: return@mapNotNull null
                byKey[ComponentKey(component, user)]
            }
            .distinct()
            .take(SUGGESTIONS_COUNT)
            .toList()
    }

    /** The most recently installed of [apps] (empty until install times are resolved). */
    @JvmStatic
    fun recentlyAddedApps(context: Context, apps: List<AppInfo>): List<AppInfo> =
        apps.mapNotNull { app ->
            val installTime = metaOf(context, app)?.firstInstallTime ?: 0L
            if (installTime > 0L) app to installTime else null
        }
            // Stable sort: ties keep the label order.
            .sortedByDescending { it.second }
            .take(RECENTLY_ADDED_COUNT)
            .map { it.first }

    /**
     * Closes the expanded category of the visible list, if any. Used for the back gesture.
     *
     * @return true if a category was collapsed.
     */
    @JvmStatic
    fun collapseExpandedCategory(launcher: Launcher): Boolean {
        val appsView = launcher.appsView ?: return false
        if (appsView.isSearching) return false
        val recyclerView = appsView.activeRecyclerView ?: return false
        val host = recyclerView.apps as? AppLibraryHost ?: return false
        if (!host.collapseExpandedCategory()) return false
        recyclerView.scrollToTop()
        return true
    }

    // ---------------------------------------------------------------------------------------
    // Geometry
    // ---------------------------------------------------------------------------------------

    /** Ratio between [width] (px) and the 427dp wide design. */
    internal fun layoutScale(context: Context, width: Int): Float {
        val designWidth = DESIGN_WIDTH_DP * context.resources.displayMetrics.density
        val scale = if (width > 0) width / designWidth else 1f
        return if (kotlin.math.abs(scale - 1f) < 0.01f) 1f else scale
    }

    /** Top of the search field, in px from the top of the screen. */
    @JvmStatic
    fun searchFieldTop(context: Context, insetTop: Int): Int = max(
        dp(context, SEARCH_FIELD_TOP_DP),
        insetTop + dp(context, SEARCH_FIELD_MIN_GAP_BELOW_STATUS_BAR_DP),
    )

    @JvmStatic
    fun searchFieldHeight(context: Context): Int = dp(context, SEARCH_FIELD_HEIGHT_DP)

    /** Margin between the screen edges and the search field / tiles, for a [screenWidth] px. */
    @JvmStatic
    fun sideMargin(context: Context, screenWidth: Int): Int =
        (SIDE_MARGIN_DP * context.resources.displayMetrics.density * layoutScale(context, screenWidth))
            .roundToInt()

    /** Top of the first tile, in px from the top of the screen. */
    internal fun firstTileTop(context: Context, insetTop: Int): Int =
        searchFieldTop(context, insetTop) + searchFieldHeight(context) +
            dp(context, FIRST_TILE_BELOW_FIELD_DP)

    // ---------------------------------------------------------------------------------------
    // Adapter views (BaseAllAppsAdapter.VIEW_TYPE_APP_LIBRARY_*)
    // ---------------------------------------------------------------------------------------

    @JvmStatic
    fun createSectionHeaderView(parent: ViewGroup, deviceProfile: DeviceProfile): View =
        AppLibrarySectionHeaderView(parent.context, deviceProfile)

    @JvmStatic
    fun bindSectionHeaderView(view: View, item: BaseAllAppsAdapter.AdapterItem?) {
        (view as? AppLibrarySectionHeaderView)?.bind(item as? AppLibrarySectionItem)
    }

    @JvmStatic
    fun createTileRowView(
        parent: ViewGroup,
        iconClickListener: View.OnClickListener?,
        iconLongClickListener: View.OnLongClickListener?,
    ): View = AppLibraryTileRowView(parent.context, iconClickListener, iconLongClickListener).also {
        it.matchParentPadding(parent)
    }

    @JvmStatic
    fun bindTileRowView(view: View, item: BaseAllAppsAdapter.AdapterItem?) {
        val row = view as? AppLibraryTileRowView ?: return
        row.bind(item as? AppLibraryTileRowItem)
    }

    @JvmStatic
    fun createSpacerView(parent: ViewGroup, deviceProfile: DeviceProfile): View =
        AppLibrarySpacerView(parent.context, deviceProfile)

    // ---------------------------------------------------------------------------------------
    // Icons and search field
    // ---------------------------------------------------------------------------------------

    /**
     * White labels with a soft shadow for drawer icons, readable on the dark backdrop.
     *
     * @return true if the label was styled (App Library enabled and a drawer icon).
     */
    @JvmStatic
    fun styleDrawerIconLabel(textView: TextView): Boolean {
        val display = (textView as? BubbleTextView)?.iconDisplay ?: return false
        if (display != BubbleTextView.DISPLAY_ALL_APPS &&
            display != BubbleTextView.DISPLAY_PREDICTION_ROW
        ) {
            return false
        }
        if (!isEnabled(textView.context)) return false
        applyWhiteLabel(textView)
        return true
    }

    /**
     * App icons in search results: white on the backdrop, but the theme color on the (opaque)
     * card that highlights the quick launch result.
     */
    @JvmStatic
    fun styleSearchResultIconLabel(icon: BubbleTextView, onCard: Boolean) {
        if (icon.iconDisplay != BubbleTextView.DISPLAY_ALL_APPS || !isEnabled(icon.context)) return
        if (onCard) {
            icon.setTextColor(Themes.getAttrColor(icon.context, android.R.attr.textColorSecondary))
            icon.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        } else {
            applyWhiteLabel(icon)
        }
    }

    internal fun applyWhiteLabel(textView: TextView) {
        val density = textView.resources.displayMetrics.density
        textView.setTextColor(Color.WHITE)
        textView.setShadowLayer(2f * density, 0f, 0.5f * density, LABEL_SHADOW_COLOR)
    }

    /**
     * Translucent rounded fill of the search field; with Liquid Glass ([IosGlass]) a glass
     * capsule with the specular rim, over the dimmed backdrop.
     */
    @JvmStatic
    fun createSearchFieldBackground(context: Context): Drawable {
        if (IosGlass.isEnabled(context)) {
            return GlassDrawable(context, IosGlass.CAPSULE, GlassStyle.PANEL).apply {
                darkOverride = false
                backdropLuma = GLASS_BACKDROP_LUMA
            }
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, SEARCH_FIELD_CORNER_RADIUS_DP).toFloat()
            setColor(SEARCH_FIELD_FILL)
        }
    }

    /**
     * Glass of the category tiles: clear glass with the rim over the dimmed backdrop, rounder
     * (concentric with the icons inside). Null with Liquid Glass off (flat [TILE_FILL]).
     */
    internal fun createTileGlass(context: Context): GlassDrawable? {
        if (!IosGlass.isEnabled(context)) return null
        val radius = context.resources.getDimension(R.dimen.ios_glass_app_library_tile_corner_radius)
        return GlassDrawable(context, radius, GlassStyle.PANEL).apply {
            darkOverride = false
            backdropLuma = GLASS_BACKDROP_LUMA
        }
    }

    /** Gap between the field's leading edge and the magnifier: more room in the glass capsule. */
    private fun searchFieldInnerStart(context: Context): Int =
        dp(context, if (IosGlass.isEnabled(context)) GLASS_SEARCH_FIELD_INNER_START_DP else SEARCH_FIELD_INNER_START_DP)

    @JvmStatic
    fun searchHint(context: Context): String = context.getString(R.string.ios_app_library_search_hint)

    /**
     * Restyles the views of `search_container_all_apps.xml`: a 50dp tall rounded field whose
     * magnifier + "App Library" placeholder are centered until it is focused or has text (see
     * [setSearchFieldCentered]).
     */
    @JvmStatic
    fun styleSearchBar(
        wrapper: View,
        input: TextView,
        hint: TextView,
        searchIcon: ImageView,
        actionButton: ImageView,
    ) {
        val context = wrapper.context
        val fieldHeight = searchFieldHeight(context)

        wrapper.layoutParams = wrapper.layoutParams.apply { height = fieldHeight }

        // The magnifier is drawn by the input itself so that it stays next to the placeholder.
        searchIcon.visibility = View.GONE
        val glyphSize = dp(context, SEARCH_GLYPH_DP)
        val glyph = context.getDrawable(R.drawable.ic_allapps_search)?.mutate()?.apply {
            setTintList(null)
            colorFilter = android.graphics.PorterDuffColorFilter(PLACEHOLDER_COLOR, PorterDuff.Mode.SRC_IN)
            setBounds(0, 0, glyphSize, glyphSize)
        }
        input.setCompoundDrawablesRelative(glyph, null, null, null)
        input.compoundDrawablePadding = dp(context, SEARCH_GLYPH_GAP_DP)
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, SEARCH_TEXT_SIZE_SP)
        input.setTextColor(Color.WHITE)
        input.setHintTextColor(PLACEHOLDER_COLOR)
        input.hint = searchHint(context)
        input.gravity = Gravity.START or Gravity.CENTER_VERTICAL

        // Autocomplete hint overlay: lines up with the input text when the field is left-aligned.
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, SEARCH_TEXT_SIZE_SP)
        hint.setTextColor(PLACEHOLDER_COLOR)
        (hint.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            lp.marginStart = searchFieldInnerStart(context)
            lp.marginEnd = fieldHeight
            hint.layoutParams = lp
        }
        hint.setPaddingRelative(glyphSize + input.compoundDrawablePadding, 0, 0, 0)

        // Trailing buttons (clear, and mic / lens when enabled), centered on the field.
        actionButton.layoutParams = actionButton.layoutParams.apply { width = fieldHeight }
        (actionButton.parent as? ViewGroup)?.let { row ->
            row.layoutParams = row.layoutParams.apply { height = fieldHeight }
            for (i in 0 until row.childCount) {
                val child = row.getChildAt(i)
                child.layoutParams = child.layoutParams.apply { height = fieldHeight }
            }
        }
        actionButton.setColorFilter(PLACEHOLDER_COLOR, PorterDuff.Mode.SRC_IN)

        setSearchFieldCentered(input, centered = true, animate = false)
    }

    /**
     * Centers the magnifier + placeholder in the field (idle), or aligns them to the start
     * (focused or typing), like the reference design.
     */
    @JvmStatic
    fun setSearchFieldCentered(input: TextView, centered: Boolean, animate: Boolean) {
        val lp = input.layoutParams as? FrameLayout.LayoutParams ?: return
        val context = input.context
        val width = if (centered) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
        val gravity = if (centered) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
        val marginStart = if (centered) 0 else searchFieldInnerStart(context)
        val marginEnd = if (centered) 0 else searchFieldHeight(context)
        if (lp.width == width && lp.gravity == gravity &&
            lp.marginStart == marginStart && lp.marginEnd == marginEnd
        ) {
            return
        }
        val parent = input.parent as? ViewGroup
        if (animate && parent != null && parent.isLaidOut) {
            TransitionManager.beginDelayedTransition(parent, ChangeBounds().setDuration(200))
        }
        lp.width = width
        lp.gravity = gravity
        lp.marginStart = marginStart
        lp.marginEnd = marginEnd
        input.layoutParams = lp
    }

    /** Hides the stock search button: the magnifier is part of the input (see [styleSearchBar]). */
    @JvmStatic
    fun styleSearchIcon(searchIcon: ImageView) {
        searchIcon.visibility = View.GONE
    }

    internal fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density).roundToInt()
}

/** Implemented by the all apps lists that show the App Library. */
interface AppLibraryHost {
    /** Categories, install times or suggestions changed: rebuild the adapter items. */
    fun onAppLibraryDataChanged()

    /** @return true if an expanded category was open and got closed. */
    fun collapseExpandedCategory(): Boolean
}

/** App Library categories, in their default (tie-break) order. */
enum class AppLibraryCategory(@StringRes val titleRes: Int) {
    SOCIAL(R.string.ios_app_library_category_social),
    ENTERTAINMENT(R.string.ios_app_library_category_entertainment),
    CREATIVITY(R.string.ios_app_library_category_creativity),
    PRODUCTIVITY(R.string.ios_app_library_category_productivity),
    INFORMATION_READING(R.string.ios_app_library_category_information_reading),
    TRAVEL(R.string.ios_app_library_category_travel),
    GAMES(R.string.ios_app_library_category_games),
    UTILITIES(R.string.ios_app_library_category_utilities),
    ;

    companion object {
        @Suppress("DEPRECATION")
        fun fromApplicationInfo(info: ApplicationInfo): AppLibraryCategory {
            if ((info.flags and ApplicationInfo.FLAG_IS_GAME) != 0) return GAMES
            return when (info.category) {
                ApplicationInfo.CATEGORY_SOCIAL -> SOCIAL
                ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO -> ENTERTAINMENT
                ApplicationInfo.CATEGORY_IMAGE -> CREATIVITY
                ApplicationInfo.CATEGORY_PRODUCTIVITY -> PRODUCTIVITY
                ApplicationInfo.CATEGORY_NEWS -> INFORMATION_READING
                ApplicationInfo.CATEGORY_MAPS -> TRAVEL
                ApplicationInfo.CATEGORY_GAME -> GAMES
                // CATEGORY_ACCESSIBILITY, CATEGORY_UNDEFINED and anything newer.
                else -> UTILITIES
            }
        }
    }
}

/**
 * One App Library tile: a titled group of apps.
 *
 * @param key stable identity ("suggestions", "recently_added" or a category name)
 * @param onExpand opens the full app list of this tile (tapping its small-icon cluster)
 */
class AppLibraryTile(
    val key: String,
    val title: String,
    val apps: List<AppInfo>,
    val onExpand: () -> Unit,
) {
    fun isContentSame(other: AppLibraryTile): Boolean =
        key == other.key && title == other.title && apps.size == other.apps.size &&
            apps.indices.all { apps[it] === other.apps[it] }
}

/** Adapter item of a row of (up to) two tiles; spans the whole row. */
class AppLibraryTileRowItem(val tiles: List<AppLibraryTile>) :
    BaseAllAppsAdapter.AdapterItem(BaseAllAppsAdapter.VIEW_TYPE_APP_LIBRARY_TILE_ROW) {

    override fun isSameAs(other: BaseAllAppsAdapter.AdapterItem): Boolean =
        other is AppLibraryTileRowItem && other.tiles.map { it.key } == tiles.map { it.key }

    override fun isContentSame(other: BaseAllAppsAdapter.AdapterItem): Boolean =
        other is AppLibraryTileRowItem && other.tiles.size == tiles.size &&
            tiles.indices.all { tiles[it].isContentSame(other.tiles[it]) }
}

/** Empty space at the top of the list that puts the first tile below the search field. */
class AppLibrarySpacerItem :
    BaseAllAppsAdapter.AdapterItem(BaseAllAppsAdapter.VIEW_TYPE_APP_LIBRARY_SPACER) {

    override fun isSameAs(other: BaseAllAppsAdapter.AdapterItem): Boolean =
        other is AppLibrarySpacerItem

    override fun isContentSame(other: BaseAllAppsAdapter.AdapterItem): Boolean =
        other is AppLibrarySpacerItem
}

/**
 * Title of an expanded category; spans the whole row.
 *
 * @param onBack closes the expanded category (back arrow), null for a plain title
 */
class AppLibrarySectionItem(val title: String, val onBack: (() -> Unit)? = null) :
    BaseAllAppsAdapter.AdapterItem(BaseAllAppsAdapter.VIEW_TYPE_APP_LIBRARY_HEADER) {

    override fun isSameAs(other: BaseAllAppsAdapter.AdapterItem): Boolean =
        other is AppLibrarySectionItem && other.title == title

    override fun isContentSame(other: BaseAllAppsAdapter.AdapterItem): Boolean =
        other is AppLibrarySectionItem && other.title == title &&
            (other.onBack == null) == (onBack == null)
}
