package app.lawnchair.ios

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.util.Log
import app.lawnchair.LawnchairLauncher
import app.lawnchair.ios.IosIconTheme.Icon
import app.lawnchair.ios.system.OrchardGestureSetup
import app.lawnchair.ios.tips.IosGestureTips
import app.lawnchair.ios.widgets.IosCalendarWidgetProvider
import app.lawnchair.ios.widgets.IosClockWidgetProvider
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.WorkspaceLayoutManager
import com.android.launcher3.model.AllAppsList
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.model.ModelTaskController
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.provider.LauncherDbUtils
import com.android.launcher3.util.ContentWriter
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.GridOccupancy
import com.android.launcher3.widget.LauncherWidgetHolder
import com.android.launcher3.widget.WidgetManagerHelper
import com.android.launcher3.widget.util.WidgetSizes
import com.patrykmichalik.opto.core.firstBlocking
import java.lang.ref.WeakReference
import java.text.Collator
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * On the very first launch, lays the home screen out in the classic order:
 *
 * - Dock: Phone, Messages, the browser and Music (Contacts / Camera stand in for a missing role).
 * - Page 1: the small Calendar and Clock widgets side by side, then the system apps in reference order
 *   (Photos, Camera, Mail, Notes, Reminders, ...), only those that are installed.
 * - Page 2 (and more pages if needed): every other app A-Z, without the system stubs reference users
 *   never see (SIM Toolkit, Personal Safety, carrier setup, ...) and without the extra launcher
 *   entries of an app. Those stay in the App Library (the app drawer): nothing is hidden.
 *
 * Apps are matched by the role they fill, through the icon theme's role mapping
 * ([IosIconTheme.componentFor]): "Phone" is the default dialer, "Messages" the default SMS app...
 *
 * The widgets are only added if the launcher may bind them without asking
 * ([AppWidgetManager.bindAppWidgetIdIfAllowed] succeeds: BIND_APPWIDGET granted, e.g. as a
 * privileged system app, or "always allow" given before). No consent dialog is ever shown on
 * first run: without the permission the Calendar and Clock apps take those cells instead.
 *
 * Everything is written with explicit positions (screen / cell) from one model task, then the
 * model is reloaded so the new pages are bound. Pages are gapless in reading order, as
 * [IosPageCompactor] keeps them. Only a home screen just created from the default layout (see
 * [ModelDbController.consumeDefaultFavoritesLoaded]) is replaced; a restored backup, or one with
 * folders, widgets, shortcuts or apps being installed, is left alone. Newly installed apps keep
 * landing on the home screen through the regular "add new apps to home screen" setting.
 *
 * Once that is done, the matching Orchard wallpaper is offered once ([IosWallpaper]), then
 * "Swipe Gestures" (Control Center / Notification Center from the very top edge, through Orchard's
 * accessibility service, [OrchardGestureSetup]; skippable, also offered once to existing users who
 * don't have it on), then a few gesture tips are shown once ([IosGestureTips]).
 */
object IosFirstRunSetup {

    private const val TAG = "IosFirstRunSetup"

    /** Leaves time for the reloaded home screen pages to bind before the wallpaper offer. */
    private const val FIRST_RUN_OFFER_DELAY_MS = 2_500L

    private const val MODEL_LOAD_TIMEOUT_MS = 30_000L
    private const val MODEL_LOAD_POLL_MS = 250L
    private const val MODEL_TASK_TIMEOUT_MS = 30_000L
    private const val MAX_ATTEMPTS = 3

    private const val WIDGET_SPAN = 2

    /** The dock, left to right. */
    // Classic order: Phone, browser, Messages, Music.
    private val DOCK = listOf(Icon.PHONE, Icon.BROWSER, Icon.MESSAGES, Icon.MUSIC)

    /** Stand-ins, in order, for dock roles no installed app fills. */
    private val DOCK_FALLBACKS = listOf(Icon.CONTACTS, Icon.CAMERA)

    /**
     * Page 1 after the widgets, in reference order. Calendar and Clock are skipped when their widget is
     * on the page (they then go to page 2 with the other apps); apps that don't fit go there too.
     */
    private val FIRST_PAGE = listOf(
        Icon.CALENDAR,
        Icon.PHOTOS,
        Icon.CAMERA,
        Icon.MAIL,
        Icon.NOTES,
        Icon.REMINDERS,
        Icon.CLOCK,
        Icon.MAPS,
        Icon.WEATHER,
        Icon.SETTINGS,
        Icon.FILES,
        Icon.CALCULATOR,
        Icon.CONTACTS,
        Icon.STORE,
        Icon.WALLET,
        Icon.HEALTH,
        Icon.PODCASTS,
        Icon.RECORDER,
    )

    /**
     * System stubs that never get a home screen spot (they stay in the App Library): SIM Toolkit,
     * Personal Safety, emergency info / alerts, Android System Intelligence, setup and diagnostic
     * tools...
     */
    private val HIDDEN_PACKAGES = setOf(
        "com.android.stk",
        "com.android.stk2",
        "com.google.android.apps.safetyhub",
        "com.android.emergency",
        "com.google.android.as",
        "com.google.android.as.oss",
        "com.google.android.gms",
        "com.android.cellbroadcastreceiver",
        "com.google.android.cellbroadcastreceiver",
        "com.google.android.apps.wellbeing",
        "com.android.traceur",
        "com.google.android.feedback",
        "com.google.android.setupwizard",
        "com.android.provision",
        "com.google.android.apps.restore",
        "com.android.simappdialog",
        "com.android.dynsystem",
        "com.google.android.apps.diagnosticstool",
    )

    /** Carrier setup / services apps. */
    private val HIDDEN_PACKAGE_PREFIXES = listOf(
        "com.android.carrier",
        "com.google.android.carrier",
        "com.google.android.apps.carrier",
    )

    /** Not tied to an activity: a recreate during the first seconds must not cancel the setup. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * Whether the first-run layout is still being written (this process). The gesture tips
     * ([IosGestureTips]) wait for it, and for the wallpaper offer that follows.
     */
    @Volatile
    var isLayingOut = false
        private set

    fun runIfNeeded(launcher: LawnchairLauncher) {
        val prefs = PreferenceManager.getInstance(launcher)
        // Shown once the layout is done and the wallpaper offer answered (they wait for both),
        // then Swipe Gestures, then the tips (which wait for all of that).
        // The checklist of everything Android has to be asked for (Home app, Swipe Gestures,
        // notifications): once, before any of the alerts below.
        app.lawnchair.ios.setup.OrchardSetup.attach(launcher)
        // First of all: become the Home app, so going Home never leaves Orchard.
        app.lawnchair.ios.system.OrchardDefaultHome.attach(launcher)
        OrchardGestureSetup.attach(launcher)
        IosGestureTips.start(launcher)
        if (prefs.iosSetupDone.get()) {
            // Normally offered right after the setup below; this covers an offer that
            // couldn't be shown before the launcher went away. No-op once it was shown.
            IosWallpaper.offerIfNeeded(launcher)
            return
        }
        // Mark done up front so a crash here can never cause a setup loop.
        prefs.iosSetupDone.set(true)
        prefs.addIconToHome.set(true)

        val app = LauncherAppState.getInstance(launcher)
        val theme = IosIconTheme.INSTANCE.get(launcher)
        val launcherRef = WeakReference(launcher)
        isLayingOut = true
        scope.launch {
            try {
                setUpHomeScreen(app, theme)
            } finally {
                isLayingOut = false
            }
            // The activity may have been recreated meanwhile; if none is around, the offer is
            // made on the next start (see above).
            val current = LawnchairLauncher.instance ?: launcherRef.get()
            if (current != null && !current.isDestroyed) {
                IosWallpaper.offerIfNeeded(current, FIRST_RUN_OFFER_DELAY_MS)
            }
        }
    }

    private suspend fun setUpHomeScreen(app: LauncherAppState, theme: IosIconTheme) {
        val model = app.model
        // Shared by all attempts, so that the layout is written at most once even if an attempt
        // that looked dropped only ran late.
        val claimed = AtomicBoolean(false)
        repeat(MAX_ATTEMPTS) { attempt ->
            val loaded = withTimeoutOrNull(MODEL_LOAD_TIMEOUT_MS) {
                while (!model.isModelLoaded) delay(MODEL_LOAD_POLL_MS)
                true
            } ?: false
            if (!loaded) {
                Log.w(TAG, "The home screen never finished loading, skipping the first-run layout")
                return
            }
            // Model update tasks are dropped while the model is (re)loading: retried below.
            model.enqueueModelUpdateTask { controller, dataModel, apps ->
                if (!claimed.compareAndSet(false, true)) return@enqueueModelUpdateTask
                try {
                    if (layOutHomeScreen(controller, dataModel, apps, theme)) {
                        // Reload from the database so that the new pages are bound.
                        MAIN_EXECUTOR.execute { model.forceReload() }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Home screen setup failed", e)
                }
            }
            // Model tasks run in order: once this has run, the task above ran or was dropped.
            val probe = CompletableDeferred<Unit>()
            MODEL_EXECUTOR.execute { probe.complete(Unit) }
            withTimeoutOrNull(MODEL_TASK_TIMEOUT_MS) { probe.await() }
            if (claimed.get()) return
            Log.w(TAG, "Home screen setup was not run (attempt ${attempt + 1}/$MAX_ATTEMPTS)")
        }
    }

    /**
     * Writes the dock and the home screen pages. Runs on the model thread, with the model loaded.
     * Returns true if anything was written (the model must then be reloaded).
     */
    private fun layOutHomeScreen(
        controller: ModelTaskController,
        dataModel: BgDataModel,
        apps: AllAppsList,
        theme: IosIconTheme,
    ): Boolean {
        val context = controller.app.context
        val idp = controller.app.invariantDeviceProfile
        val columns = idp.numColumns
        val rows = idp.numRows
        val user = Process.myUserHandle()

        // Only a home screen the launcher just filled with its default layout (new database, in
        // this process) is replaced. A restored backup (LawnchairBackup / system restore) or a
        // home screen from an earlier install never is, even if pref_ios_setup_done came back
        // false with it.
        if (!ModelDbController.consumeDefaultFavoritesLoaded()) {
            Log.i(TAG, "The home screen was not just created from the default layout, keeping it")
            return false
        }

        val existing: List<ItemInfo> = synchronized(dataModel) { dataModel.itemsIdMap.toList() }
        val desktopItems = existing.filter { it.container == Favorites.CONTAINER_DESKTOP }
        val hotseatItems = existing.filter { it.container == Favorites.CONTAINER_HOTSEAT }
        // Folders, widgets or shortcuts (on the pages or in the dock) mean an arranged (e.g.
        // restored) home screen: keep it. So do apps being installed or restored (promise icons),
        // which would otherwise be lost. Lone app icons (e.g. added by app installs meanwhile)
        // are re-placed with the others.
        if ((desktopItems + hotseatItems).any {
                it.itemType != Favorites.ITEM_TYPE_APPLICATION ||
                    (it as? WorkspaceItemInfo)?.hasPromiseIconUi() == true
            }
        ) {
            Log.i(TAG, "The home screen already has content, keeping it")
            return false
        }
        if (columns <= 0 || rows <= 0) return false

        // The App Library's apps of the main profile (the reference design has no work profile on the home screen).
        val candidates = apps.data.filter { it.componentName != null && it.user == user }
        val byComponent = candidates.associateBy { it.componentName }
        val placed = HashSet<ComponentName>()
        val placedPackages = HashSet<String>()

        fun resolve(icon: Icon): AppInfo? {
            val component = try {
                theme.componentFor(icon)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to resolve the ${icon.key} app", e)
                null
            }
            if (component == null) return null
            val app = byComponent[component]
                ?: candidates.firstOrNull { it.componentName?.packageName == component.packageName }
                ?: return null
            return app.takeUnless { it.componentName in placed }
        }

        fun markPlaced(app: AppInfo) {
            val component = app.componentName ?: return
            placed += component
            placedPackages += component.packageName
        }

        // Dock.
        val dock = ArrayList<AppInfo>()
        val dockSize = minOf(DOCK.size, idp.numDatabaseHotseatIcons)
        val fallbacks = ArrayDeque(DOCK_FALLBACKS)
        for (icon in DOCK) {
            if (dock.size >= dockSize) break
            var app = resolve(icon)
            while (app == null && fallbacks.isNotEmpty()) app = resolve(fallbacks.removeFirst())
            if (app != null) {
                dock += app
                markPlaced(app)
            }
        }
        if (dock.isEmpty()) {
            // Keep the default dock then, and don't repeat its apps on the pages.
            hotseatItems.forEach { item ->
                item.targetComponent?.let {
                    placed += it
                    placedPackages += it.packageName
                }
            }
        }

        // Page 1: widgets, then the system apps in reference order.
        val firstPage = PageLayout(columns, rows)
        // Lawnchair's smartspace (off by default) takes the first row of the first page, see
        // LoaderCursor.checkItemPlacement.
        if (PreferenceManager2.getInstance(context).enableSmartspace.firstBlocking()) {
            firstPage.reserveRow(0)
        }
        val widgetRoles = HashSet<Icon>()
        if (columns >= 2 * WIDGET_SPAN && rows >= 2 * WIDGET_SPAN) {
            val holder = LauncherWidgetHolder.newInstance(context)
            try {
                val widgets = listOf(
                    ComponentName(context, IosCalendarWidgetProvider::class.java) to Icon.CALENDAR,
                    ComponentName(context, IosClockWidgetProvider::class.java) to Icon.CLOCK,
                )
                for ((provider, role) in widgets) {
                    // Binding is allowed for all widgets or none: stop at the first refusal.
                    if (!addWidget(context, holder, provider, firstPage)) break
                    widgetRoles += role
                }
            } finally {
                holder.destroy()
            }
        }
        val pages = try {
            for (icon in FIRST_PAGE) {
                if (icon in widgetRoles) continue
                val app = resolve(icon) ?: continue
                // Full: the remaining system apps go to page 2 with the other apps.
                if (!firstPage.addApp(app)) break
                markPlaced(app)
            }

            // Page 2 and further: everything else, A-Z, one entry per app.
            val pm = context.packageManager
            val collator = Collator.getInstance()
            val byTitle = compareBy<AppInfo, String>(collator) { it.title?.toString().orEmpty() }
            val remaining = candidates
                .filter { app ->
                    val component = app.componentName
                    component != null && component !in placed && component.packageName !in placedPackages
                }
                .filterNot { isHiddenFromHomeScreen(it.componentName!!.packageName) }
                .groupBy { it.componentName!!.packageName }
                .map { (pkg, entries) -> mainEntry(pm, pkg, entries.sortedWith(byTitle)) }
                .sortedWith(byTitle)

            val result = arrayListOf(firstPage)
            var page = if (firstPage.isEmpty) firstPage else PageLayout(columns, rows).also { result += it }
            for (app in remaining) {
                if (!page.addApp(app)) {
                    page = PageLayout(columns, rows).also { result += it }
                    page.addApp(app)
                }
            }
            result.filterNot { it.isEmpty }
        } catch (e: Exception) {
            releaseWidgets(context, firstPage)
            throw e
        }

        // Write everything with explicit positions, in one transaction. The in-memory model is
        // rebuilt from the database by the reload that follows (see setUpHomeScreen).
        val db = controller.app.model.modelDbController
        try {
            writeLayout(context, db, desktopItems, hotseatItems, dock, pages)
        } catch (e: Exception) {
            // Rolled back: nothing was written.
            releaseWidgets(context, firstPage)
            throw e
        }
        Log.i(
            TAG,
            "First-run layout: dock=${dock.size}, widgets=${firstPage.widgets.size}, " +
                "page 1 apps=${firstPage.apps.size}, pages=${pages.size}",
        )
        return desktopItems.isNotEmpty() || dock.isNotEmpty() || pages.isNotEmpty()
    }

    /**
     * Replaces the home screen's lone app icons ([desktopItems]) and, if there is a new [dock], the
     * dock, by the new layout. All or nothing (one transaction).
     */
    private fun writeLayout(
        context: Context,
        db: ModelDbController,
        desktopItems: List<ItemInfo>,
        hotseatItems: List<ItemInfo>,
        dock: List<AppInfo>,
        pages: List<PageLayout>,
    ) {
        db.newTransaction().use { transaction ->
            val replaced = desktopItems + (if (dock.isNotEmpty()) hotseatItems else emptyList())
            replaced.forEach { db.delete(Favorites.TABLE_NAME, LauncherDbUtils.itemIdMatch(it.id), null) }

            fun insert(item: ItemInfo, container: Int, screenId: Int, x: Int, y: Int) {
                item.container = container
                item.screenId = screenId
                item.cellX = x
                item.cellY = y
                item.id = db.generateNewItemId()
                val writer = ContentWriter(context)
                item.onAddToDatabase(writer)
                writer.put(Favorites._ID, item.id)
                db.insert(Favorites.TABLE_NAME, writer.getValues(context))
            }

            // Dock items: the screen id is the position in the dock.
            dock.forEachIndexed { rank, app ->
                insert(app.makeWorkspaceItem(context), Favorites.CONTAINER_HOTSEAT, rank, rank, 0)
            }
            pages.forEachIndexed { index, layout ->
                val screenId = WorkspaceLayoutManager.FIRST_SCREEN_ID + index
                layout.widgets.forEach { (item, x, y) ->
                    insert(item, Favorites.CONTAINER_DESKTOP, screenId, x, y)
                }
                layout.apps.forEach { (app, x, y) ->
                    insert(app.makeWorkspaceItem(context), Favorites.CONTAINER_DESKTOP, screenId, x, y)
                }
            }
            transaction.commit()
        }
    }

    /** Frees the widget ids bound for [page] when its layout could not be written. */
    private fun releaseWidgets(context: Context, page: PageLayout) {
        if (page.widgets.isEmpty()) return
        runCatching {
            val holder = LauncherWidgetHolder.newInstance(context)
            page.widgets.forEach { (item, _, _) -> holder.deleteAppWidgetId(item.appWidgetId) }
            holder.destroy()
        }
    }

    /**
     * Binds a [WIDGET_SPAN]-square instance of [provider] in the first free area of [page], if the
     * launcher may bind it without asking the user. Returns false (with [page] unchanged) if not.
     */
    private fun addWidget(
        context: Context,
        holder: LauncherWidgetHolder,
        provider: ComponentName,
        page: PageLayout,
    ): Boolean {
        val cell = IntArray(2)
        if (!page.occupancy.findVacantCell(cell, WIDGET_SPAN, WIDGET_SPAN)) return false
        val helper = WidgetManagerHelper(context)
        val providerInfo = helper.findProvider(provider, Process.myUserHandle()) ?: return false
        val widgetId = holder.allocateAppWidgetId()
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return false
        val bound = try {
            val options = WidgetSizes.getWidgetSizeOptions(context, providerInfo.provider, WIDGET_SPAN, WIDGET_SPAN)
            helper.bindAppWidgetIdIfAllowed(widgetId, providerInfo, options)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to bind $provider", e)
            false
        }
        if (!bound) {
            // Would need the user's consent (bind permission dialog): not on first run.
            Log.i(TAG, "Not allowed to bind widgets silently, using app icons instead")
            runCatching { holder.deleteAppWidgetId(widgetId) }
            return false
        }
        val item = LauncherAppWidgetInfo(widgetId, providerInfo.provider).apply {
            spanX = WIDGET_SPAN
            spanY = WIDGET_SPAN
            minSpanX = providerInfo.minSpanX.coerceIn(1, WIDGET_SPAN)
            minSpanY = providerInfo.minSpanY.coerceIn(1, WIDGET_SPAN)
        }
        page.addWidget(item, cell[0], cell[1])
        return true
    }

    /** The entry kept for an app with several launcher entries: its main one, else the first A-Z. */
    private fun mainEntry(pm: PackageManager, pkg: String, entries: List<AppInfo>): AppInfo {
        if (entries.size == 1) return entries[0]
        val main = try {
            pm.getLaunchIntentForPackage(pkg)?.component
        } catch (e: Exception) {
            null
        }
        return entries.firstOrNull { it.componentName == main } ?: entries[0]
    }

    private fun isHiddenFromHomeScreen(pkg: String): Boolean =
        pkg in HIDDEN_PACKAGES ||
            pkg.endsWith(".stk") ||
            HIDDEN_PACKAGE_PREFIXES.any { pkg.startsWith(it) }

    private data class Placement<T>(val item: T, val x: Int, val y: Int)

    /** One home screen page being laid out. */
    private class PageLayout(private val columns: Int, private val rows: Int) {
        val occupancy = GridOccupancy(columns, rows)
        val apps = ArrayList<Placement<AppInfo>>()
        val widgets = ArrayList<Placement<LauncherAppWidgetInfo>>()

        val isEmpty: Boolean
            get() = apps.isEmpty() && widgets.isEmpty()

        fun reserveRow(row: Int) {
            if (row in 0 until rows) occupancy.markCells(0, row, columns, 1, true)
        }

        fun addWidget(item: LauncherAppWidgetInfo, x: Int, y: Int) {
            occupancy.markCells(x, y, item.spanX, item.spanY, true)
            widgets += Placement(item, x, y)
        }

        /**
         * Puts [app] in the first free cell in reading order, flowing around widgets like
         * [IosPageCompactor]. Returns false if the page is full.
         */
        fun addApp(app: AppInfo): Boolean {
            for (index in 0 until columns * rows) {
                val x = index % columns
                val y = index / columns
                if (!occupancy.cells[x][y]) {
                    occupancy.cells[x][y] = true
                    apps += Placement(app, x, y)
                    return true
                }
            }
            return false
        }
    }
}
