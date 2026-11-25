package app.lawnchair.icons

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.Intent.ACTION_DATE_CHANGED
import android.content.Intent.ACTION_PACKAGE_ADDED
import android.content.Intent.ACTION_PACKAGE_CHANGED
import android.content.Intent.ACTION_PACKAGE_REMOVED
import android.content.Intent.ACTION_SCREEN_ON
import android.content.Intent.ACTION_TIMEZONE_CHANGED
import android.content.Intent.ACTION_TIME_CHANGED
import android.content.Intent.ACTION_TIME_TICK
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.LauncherActivityInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import android.util.ArrayMap
import android.util.Log
import androidx.core.content.getSystemService
import app.lawnchair.data.iconoverride.IconOverrideRepository
import app.lawnchair.ios.IosIconAppearance
import app.lawnchair.ios.IosIconTheme
import app.lawnchair.preferences.PrefEntry
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.util.Constants.LAWNICONS_PACKAGE_NAME
import app.lawnchair.util.MultiSafeCloseable
import app.lawnchair.util.getPackageVersionCode
import app.lawnchair.util.isPackageInstalled
import com.android.launcher3.BuildConfig
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.icons.IconProvider
import com.android.launcher3.icons.ThemedIconDrawable
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.SafeCloseable
import java.util.function.Supplier
import org.xmlpull.v1.XmlPullParser

class LawnchairIconProvider @JvmOverloads constructor(
    private val context: Context,
    supportsIconTheme: Boolean = false,
) : IconProvider(context, supportsIconTheme) {

    private val prefs = PreferenceManager.getInstance(context)
    private val iconPackPref = prefs.iconPackPackage
    private val themedIconPackPref = prefs.themedIconPackPackage

    private val iconPackProvider = IconPackProvider.INSTANCE.get(context)
    private val overrideRepo = IconOverrideRepository.INSTANCE.get(context)

    // Orchard's built-in Orchard icons, used when neither a custom icon nor the icon pack applies.
    private val iosIconTheme = IosIconTheme.INSTANCE.get(context)

    // The reference icon appearance (Light / Dark / Automatic / Tinted / Clear), applied to every icon.
    private val iconAppearance = IosIconAppearance.INSTANCE.get(context)

    private val iconPack
        get() = iconPackProvider.getIconPack(iconPackPref.get())?.apply { loadBlocking() }
    private val themedIconPack
        get() = iconPackProvider.getIconPack(themedIconPackPref.get())?.apply { loadBlocking() }

    private var isOlderLawniconsInstalled = context.packageManager.getPackageVersionCode(LAWNICONS_PACKAGE_NAME) in 1..3

    private var iconPackVersion = 0L

    private var themeMapName: String = ""
    private var _themeMap: Map<ComponentName, ThemedIconDrawable.ThemeData>? = null

    val themeMap: Map<ComponentName, ThemedIconDrawable.ThemeData>
        get() {
            if (!context.isThemedIconsEnabled()) {
                _themeMap = DISABLED_MAP
            }
            if (_themeMap == null) {
                _themeMap = createThemedIconMap()
            }
            if (isOlderLawniconsInstalled) {
                themeMapName = themedIconPackPref.get()
                _themeMap = createThemedIconMap()
            }
            if (themedIconPack != null && themeMapName != themedIconPack!!.packPackageName) {
                themeMapName = themedIconPack!!.packPackageName
                _themeMap = createThemedIconMap()
            }
            return _themeMap!!
        }
    private val supportsIconTheme get() = themeMap != DISABLED_MAP

    init {
        setIconThemeSupported(supportsIconTheme)
    }

    override fun setIconThemeSupported(isSupported: Boolean) {
        _themeMap = if (isSupported && isOlderLawniconsInstalled) null else DISABLED_MAP
    }

    private fun resolveIconEntry(componentName: ComponentName, user: UserHandle): IconEntry? {
        val componentKey = ComponentKey(componentName, user)
        // first look for user-overridden icon
        val overrideItem = overrideRepo.overridesMap[componentKey]
        if (overrideItem != null) {
            return overrideItem.toIconEntry()
        }

        val iconPack = this.iconPack ?: return null
        // then look for dynamic calendar
        val calendarEntry = iconPack.getCalendar(componentName)
        if (calendarEntry != null) {
            return calendarEntry
        }
        // finally, look for normal icon
        return iconPack.getIcon(componentName)
    }

    /**
     * The generic Orchard name (e.g. "Mail") of [componentName] while it is shown with Orchard's
     * built-in Orchard icon, or null to keep the app's own name. Mirrors [getIconWithOverrides]:
     * a custom icon or an icon pack entry wins over the built-in icon, and then the app keeps its
     * own name too.
     */
    fun getIosThemeLabel(componentName: ComponentName, user: UserHandle): String? {
        val label = iosIconTheme.getLabel(componentName) ?: return null
        return if (resolveIconEntry(componentName, user) == null) label else null
    }

    override fun getIconWithOverrides(
        packageName: String,
        component: String,
        user: UserHandle,
        iconDpi: Int,
        fallback: Supplier<Drawable>,
    ): Drawable {
        val componentName = ComponentName(packageName, component)
        val iconEntry = resolveIconEntry(componentName, user)
        val look = iconAppearance.current()
        if (iconEntry == null) {
            // no custom icon and nothing in the icon pack: use the built-in theme if it covers the app
            // (it renders the icon appearance from its own artwork)
            iosIconTheme.getIcon(componentName, user, iconDpi, look)?.let { return it }
        }
        val (icon, fromIconPack) = loadIcon(packageName, component, componentName, iconEntry, user, iconDpi, fallback)
        if (!look.transformsIcons) return icon
        // Dark / Tinted / Clear: baked into the cached bitmap when the icon cache draws it.
        val monochrome = if (!fromIconPack && look.needsGlyph) monochromeLayer(icon, componentName) else null
        return iconAppearance.apply(icon, look, fromIconPack, monochrome)
    }

    /**
     * The app's monochrome icon layer (Android 13 themed icons), used as the glyph of the Tinted
     * and Clear appearances: from the adaptive icon on Android 13+, else read from its XML.
     */
    private fun monochromeLayer(icon: Drawable, componentName: ComponentName): Drawable? = try {
        if (Utilities.ATLEAST_T) {
            (icon as? AdaptiveIconDrawable)?.monochrome
        } else {
            ThemedIconCompat.getThemedIcon(context, componentName)
        }
    } catch (e: Exception) {
        null
    }

    /**
     * Loads the icon of [componentName]: the custom icon / icon pack entry ([iconEntry]) if it can
     * be loaded, else the app's own icon. The second value tells whether it came from a pack.
     */
    private fun loadIcon(
        packageName: String,
        component: String,
        componentName: ComponentName,
        iconEntry: IconEntry?,
        user: UserHandle,
        iconDpi: Int,
        fallback: Supplier<Drawable>,
    ): Pair<Drawable, Boolean> {
        var resolvedEntry = iconEntry
        var iconType = ICON_TYPE_DEFAULT
        var themeData: ThemedIconDrawable.ThemeData? = null
        if (iconEntry != null) {
            val clock = iconPackProvider.getClockMetadata(iconEntry)
            when {
                iconEntry.type == IconType.Calendar -> {
                    resolvedEntry = iconEntry.resolveDynamicCalendar(getDay())
                    themeData = getThemeData(mCalendar.packageName, "")
                    iconType = ICON_TYPE_CALENDAR
                }

                !supportsIconTheme -> {
                    // theming is disabled, don't populate theme data
                }

                clock != null -> {
                    // the icon supports dynamic clock, use dynamic themed clock
                    themeData = getThemeData(mClock.packageName, "")
                    iconType = ICON_TYPE_CLOCK
                }

                packageName == mClock.packageName -> {
                    // is clock app but icon might not be adaptive, fallback to static themed clock
                    themeData = ThemedIconDrawable.ThemeData(context.resources, BuildConfig.APPLICATION_ID, R.drawable.themed_icon_static_clock)
                }

                packageName == mCalendar.packageName -> {
                    // calendar app, apply the dynamic calendar icon
                    themeData = getThemeData(mCalendar.packageName, "")
                    iconType = ICON_TYPE_CALENDAR
                }

                else -> {
                    // regular icon
                    themeData = getThemeData(componentName)
                }
            }
        }
        val icon = resolvedEntry?.let { iconPackProvider.getDrawable(it, iconDpi, user) }
        val td = themeData
        if (icon != null) return (if (td != null) td.wrapDrawable(icon, iconType) else icon) to true

        // use default icon from system
        var defaultIcon =
            super.getIconWithOverrides(packageName, component, user, iconDpi, fallback)

        if ((context.shouldTintIconPackBackgrounds() && defaultIcon is AdaptiveIconDrawable)) {
            if (Utilities.ATLEAST_T && defaultIcon.monochrome != null) {
                defaultIcon = defaultIcon.monochrome
                return if (td != null) {
                    td.wrapDrawable(defaultIcon, iconType) to false
                } else {
                    val themedColors = ThemedIconDrawable.getThemedColors(context)
                    if (context.shouldTransparentBGIcons()) {
                        return defaultIcon.apply { setTint(themedColors[1]) } to false
                    }
                    CustomAdaptiveIconDrawable(
                        ColorDrawable(themedColors[0]),
                        defaultIcon.apply { setTint(themedColors[1]) },
                    ) to false
                }
            } else {
                val iconCompat = ThemedIconCompat.getThemedIcon(context, componentName) ?: return defaultIcon to false

                return if (td != null) {
                    td.wrapDrawable(iconCompat, iconType) to false
                } else {
                    val themedColors = ThemedIconDrawable.getThemedColors(context)
                    if (context.shouldTransparentBGIcons()) {
                        return iconCompat.apply { setTint(themedColors[1]) } to false
                    }
                    CustomAdaptiveIconDrawable(
                        ColorDrawable(themedColors[0]),
                        iconCompat.apply { setTint(themedColors[1]) },
                    ) to false
                }
            }
        }
        return defaultIcon to false
    }

    override fun isThemeEnabled(): Boolean {
        return _themeMap != DISABLED_MAP
    }

    override fun getThemeData(componentName: ComponentName): ThemedIconDrawable.ThemeData? {
        val td = getDynamicIconsFromMap(context, themeMap, componentName)
        if (td != null) {
            return td
        }
        return themeMap[componentName] ?: themeMap[ComponentName(componentName.packageName, "")]
    }

    override fun getIcon(info: ActivityInfo?): Drawable {
        return CustomAdaptiveIconDrawable.wrapNonNull(super.getIcon(info))
    }

    override fun getIcon(info: ActivityInfo?, iconDpi: Int): Drawable {
        return CustomAdaptiveIconDrawable.wrapNonNull(super.getIcon(info, iconDpi))
    }

    override fun getIcon(info: LauncherActivityInfo?, iconDpi: Int): Drawable {
        return CustomAdaptiveIconDrawable.wrapNonNull(super.getIcon(info, iconDpi))
    }

    override fun getSystemStateForPackage(systemState: String, packageName: String): String {
        return super.getSystemStateForPackage(systemState, packageName) + ",$isThemeEnabled" +
            iosIconTheme.getPackageState(packageName)
    }

    override fun getSystemIconState(): String {
        return super.getSystemIconState() + ",pack:${iconPackPref.get()}/${themedIconPackPref.get()},ver:$iconPackVersion" +
            ",${iosIconTheme.systemState},${iconAppearance.systemState}"
    }

    override fun registerIconChangeListener(
        callback: IconChangeListener,
        handler: Handler,
    ): SafeCloseable {
        return MultiSafeCloseable().apply {
            add(super.registerIconChangeListener(callback, handler))
            add(IconPackChangeReceiver(context, handler, callback))
            add(LawniconsChangeReceiver(context, handler, callback))
            add(IosIconThemeChangeReceiver(context, handler, callback))
        }
    }

    /**
     * Keeps the built-in Orchard icon theme ([IosIconTheme]) and the icon appearance
     * ([IosIconAppearance]) up to date:
     * - toggling the theme, changing the appearance / tint, or the system dark mode while the
     *   appearance is Automatic (or Clear) changes the global icon state, which clears and reloads
     *   the icon cache (debounced, so a burst of changes reloads once);
     * - package changes (and screen on, to catch a new default app) re-resolve the role mapping
     *   and reload the icons of the packages whose themed icon changed;
     * - date changes reload the calendar icon.
     */
    private inner class IosIconThemeChangeReceiver(
        private val context: Context,
        private val handler: Handler,
        private val callback: IconChangeListener,
    ) : BroadcastReceiver(),
        SafeCloseable {

        private var iconState = systemIconState

        private val refreshMapping = Runnable {
            val changed = iosIconTheme.refresh()
            if (changed.isNotEmpty() && iosIconTheme.isEnabled) {
                notifyPackages(changed)
            }
        }

        private val checkIconState = Runnable {
            val newState = systemIconState
            if (iconState != newState) {
                iconState = newState
                callback.onSystemIconStateChanged(newState)
            }
        }

        private val subscriptions = listOf<PrefEntry<*>>(
            prefs.iosIconTheme,
            prefs.iosIconAppearance,
            prefs.iosIconTintHue,
            prefs.iosIconTintBrightness,
        ).map { pref -> pref.subscribeChanges { scheduleIconStateCheck() } }

        // The system dark mode (Automatic / Clear appearances) arrives as a configuration change.
        private val configCallbacks = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                scheduleIconStateCheck()
            }

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {}
        }

        init {
            context.registerComponentCallbacks(configCallbacks)

            val packageFilter = IntentFilter(ACTION_PACKAGE_ADDED)
            packageFilter.addAction(ACTION_PACKAGE_CHANGED)
            packageFilter.addAction(ACTION_PACKAGE_REMOVED)
            packageFilter.addDataScheme("package")
            context.registerReceiver(this, packageFilter, null, handler)

            val systemFilter = IntentFilter(ACTION_DATE_CHANGED)
            systemFilter.addAction(ACTION_TIME_CHANGED)
            systemFilter.addAction(ACTION_TIMEZONE_CHANGED)
            systemFilter.addAction(ACTION_SCREEN_ON)
            context.registerReceiver(this, systemFilter, null, handler)
        }

        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_DATE_CHANGED, ACTION_TIME_CHANGED, ACTION_TIMEZONE_CHANGED ->
                    notifyPackages(iosIconTheme.calendarPackages())

                // Only to catch default-app changes (e.g. a new default browser), which have no
                // broadcast; re-resolving every role is dozens of binder calls, so at most hourly.
                ACTION_SCREEN_ON -> {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastScreenOnRefresh >= IOS_SCREEN_ON_MIN_INTERVAL) {
                        lastScreenOnRefresh = now
                        scheduleRefresh(IOS_SCREEN_ON_REFRESH_DELAY)
                    }
                }

                else -> scheduleRefresh(IOS_PACKAGE_REFRESH_DELAY)
            }
        }

        private var lastScreenOnRefresh = SystemClock.elapsedRealtime()

        private fun scheduleRefresh(delay: Long) {
            handler.removeCallbacks(refreshMapping)
            handler.postDelayed(refreshMapping, delay)
        }

        private fun scheduleIconStateCheck() {
            handler.removeCallbacks(checkIconState)
            handler.postDelayed(checkIconState, ICON_STATE_CHECK_DELAY)
        }

        private fun notifyPackages(packages: Collection<String>) {
            if (packages.isEmpty()) return
            val users = context.getSystemService<UserManager>()?.userProfiles ?: listOf(Process.myUserHandle())
            users.forEach { user ->
                packages.forEach { packageName -> callback.onAppIconChanged(packageName, user) }
            }
        }

        override fun close() {
            handler.removeCallbacks(refreshMapping)
            handler.removeCallbacks(checkIconState)
            subscriptions.forEach { it.close() }
            context.unregisterComponentCallbacks(configCallbacks)
            context.unregisterReceiver(this)
        }
    }

    private inner class IconPackChangeReceiver(
        private val context: Context,
        private val handler: Handler,
        private val callback: IconChangeListener,
    ) : SafeCloseable {

        private var calendarAndClockChangeReceiver: CalendarAndClockChangeReceiver? = null
            set(value) {
                field?.close()
                field = value
            }
        private var iconState = systemIconState
        private val iconPackPref = PreferenceManager.getInstance(context).iconPackPackage
        private val themedIconPackPref = PreferenceManager.getInstance(context).themedIconPackPackage

        private val subscription = iconPackPref.subscribeChanges {
            val newState = systemIconState
            if (iconState != newState) {
                iconState = newState
                callback.onSystemIconStateChanged(iconState)
                recreateCalendarAndClockChangeReceiver()
            }
        }
        private val themedIconSubscription = themedIconPackPref.subscribeChanges {
            val newState = systemIconState
            if (iconState != newState) {
                iconState = newState
                callback.onSystemIconStateChanged(iconState)
                recreateCalendarAndClockChangeReceiver()
            }
        }

        init {
            recreateCalendarAndClockChangeReceiver()
        }

        private fun recreateCalendarAndClockChangeReceiver() {
            val iconPack = IconPackProvider.INSTANCE.get(context).getIconPack(iconPackPref.get())
            calendarAndClockChangeReceiver = if (iconPack != null) {
                CalendarAndClockChangeReceiver(context, handler, iconPack, callback)
            } else {
                null
            }
        }

        override fun close() {
            calendarAndClockChangeReceiver = null
            subscription.close()
            themedIconSubscription.close()
        }
    }

    private class CalendarAndClockChangeReceiver(
        private val context: Context,
        handler: Handler,
        private val iconPack: IconPack,
        private val callback: IconChangeListener,
    ) : BroadcastReceiver(),
        SafeCloseable {

        init {
            val filter = IntentFilter(ACTION_TIMEZONE_CHANGED)
            filter.addAction(ACTION_TIME_TICK)
            filter.addAction(ACTION_TIME_CHANGED)
            filter.addAction(ACTION_DATE_CHANGED)
            context.registerReceiver(this, filter, null, handler)
        }

        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_TIMEZONE_CHANGED, ACTION_TIME_CHANGED, ACTION_TIME_TICK -> {
                    context.getSystemService<UserManager>()?.userProfiles?.forEach { user ->
                        iconPack.getClocks().forEach { componentName ->
                            callback.onAppIconChanged(
                                componentName.packageName,
                                user,
                            )
                        }
                    }
                }

                ACTION_DATE_CHANGED -> {
                    context.getSystemService<UserManager>()?.userProfiles?.forEach { user ->
                        iconPack.getCalendars().forEach { componentName ->
                            callback.onAppIconChanged(componentName.packageName, user)
                        }
                    }
                }
            }
        }

        override fun close() {
            context.unregisterReceiver(this)
        }
    }

    private inner class LawniconsChangeReceiver(
        private val context: Context,
        handler: Handler,
        private val callback: IconChangeListener,
    ) : BroadcastReceiver(),
        SafeCloseable {

        init {
            val filter = IntentFilter(ACTION_PACKAGE_ADDED)
            filter.addAction(ACTION_PACKAGE_CHANGED)
            filter.addAction(ACTION_PACKAGE_REMOVED)
            filter.addDataScheme("package")
            filter.addDataSchemeSpecificPart(themeMapName, 0)
            context.registerReceiver(this, filter, null, handler)
        }

        override fun onReceive(context: Context, intent: Intent) {
            if (isThemeEnabled) {
                setIconThemeSupported(true)
            }
            callback.onSystemIconStateChanged(systemIconState)
        }

        override fun close() {
            context.unregisterReceiver(this)
        }
    }

    private fun createThemedIconMap(): MutableMap<ComponentName, ThemedIconDrawable.ThemeData> {
        val map = ArrayMap<ComponentName, ThemedIconDrawable.ThemeData>()

        fun updateMapFromResources(resources: Resources, packageName: String) {
            try {
                @SuppressLint("DiscouragedApi")
                val xmlId = resources.getIdentifier(THEMED_ICON_MAP_FILE, "xml", packageName)
                if (xmlId != 0) {
                    val parser = resources.getXml(xmlId)
                    val depth = parser.depth
                    var type: Int
                    while (
                        (parser.next().also { type = it } != XmlPullParser.END_TAG || parser.depth > depth) &&
                        type != XmlPullParser.END_DOCUMENT
                    ) {
                        if (type != XmlPullParser.START_TAG) continue
                        if (TAG_ICON == parser.name) {
                            val pkg = parser.getAttributeValue(null, ATTR_PACKAGE)
                            val cmp = parser.getAttributeValue(null, ATTR_COMPONENT).orEmpty()
                            val iconId = parser.getAttributeResourceValue(null, ATTR_DRAWABLE, 0)
                            if (iconId != 0 && pkg.isNotEmpty()) {
                                map[ComponentName(pkg, cmp)] = ThemedIconDrawable.ThemeData(resources, packageName, iconId)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Unable to parse icon map.", e)
            }
        }
        updateMapFromResources(
            resources = context.resources,
            packageName = context.packageName,
        )
        if (context.packageManager.isPackageInstalled(packageName = themeMapName)) {
            iconPackVersion = context.packageManager.getPackageVersionCode(themeMapName)
            updateMapFromResources(
                resources = context.packageManager.getResourcesForApplication(themeMapName),
                packageName = themeMapName,
            )
            if (isOlderLawniconsInstalled) {
                updateMapWithDynamicIcons(context, map)
            }
        }

        return map
    }

    companion object {
        const val TAG = "LawnchairIconProvider"

        // Debounce for re-resolving the reference icon theme's role mapping (package updates come in bursts).
        private const val IOS_PACKAGE_REFRESH_DELAY = 500L
        private const val IOS_SCREEN_ON_REFRESH_DELAY = 1500L
        private const val IOS_SCREEN_ON_MIN_INTERVAL = 60 * 60 * 1000L

        // Debounce for icon appearance changes (e.g. a tint slider, then the appearance).
        private const val ICON_STATE_CHECK_DELAY = 300L

        val DISABLED_MAP = emptyMap<ComponentName, ThemedIconDrawable.ThemeData>()
    }
}
