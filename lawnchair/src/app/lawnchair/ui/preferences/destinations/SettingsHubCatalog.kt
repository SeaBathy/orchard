package app.lawnchair.ui.preferences.destinations

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.AirplanemodeActive
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BackHand
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SettingsSuggest
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.ToggleOn
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.SystemLinks
import app.lawnchair.ui.preferences.navigation.About
import app.lawnchair.ui.preferences.navigation.AppDrawer
import app.lawnchair.ui.preferences.navigation.AppDrawerHiddenApps
import app.lawnchair.ui.preferences.navigation.BatterySettings
import app.lawnchair.ui.preferences.navigation.BluetoothSettings
import app.lawnchair.ui.preferences.navigation.ControlCenterSettings
import app.lawnchair.ui.preferences.navigation.CreateBackup
import app.lawnchair.ui.preferences.navigation.DebugMenu
import app.lawnchair.ui.preferences.navigation.DisplaySettings
import app.lawnchair.ui.preferences.navigation.Dock
import app.lawnchair.ui.preferences.navigation.ExperimentalFeatures
import app.lawnchair.ui.preferences.navigation.FocusSettings
import app.lawnchair.ui.preferences.navigation.Folders
import app.lawnchair.ui.preferences.navigation.General
import app.lawnchair.ui.preferences.navigation.GeneralAbout
import app.lawnchair.ui.preferences.navigation.GeneralDateTime
import app.lawnchair.ui.preferences.navigation.GeneralIconPack
import app.lawnchair.ui.preferences.navigation.GeneralIconShape
import app.lawnchair.ui.preferences.navigation.GeneralStorage
import app.lawnchair.ui.preferences.navigation.Gestures
import app.lawnchair.ui.preferences.navigation.HomeScreen
import app.lawnchair.ui.preferences.navigation.HomeScreenAndAppLibrary
import app.lawnchair.ui.preferences.navigation.HomeScreenGrid
import app.lawnchair.ui.preferences.navigation.LockScreenSettings
import app.lawnchair.ui.preferences.navigation.OrchardSettings
import app.lawnchair.ui.preferences.navigation.PreferenceRoute
import app.lawnchair.ui.preferences.navigation.Quickstep
import app.lawnchair.ui.preferences.navigation.ScreenTimeSettings
import app.lawnchair.ui.preferences.navigation.Search as SearchScreen
import app.lawnchair.ui.preferences.navigation.Smartspace
import app.lawnchair.ui.preferences.navigation.SoundsSettings
import app.lawnchair.ui.preferences.navigation.SystemGeneral
import app.lawnchair.ui.preferences.navigation.WallpaperSettings
import app.lawnchair.ui.preferences.navigation.WifiSettings
import com.android.launcher3.R

/*
 * The rows of the Orchard Settings hub (PreferencesDashboard) and its search index.
 * Wi-Fi, Bluetooth, Sounds & Haptics, Focus, Screen Time, Display & Brightness, Wallpaper,
 * Battery and General > About / Storage / Date & Time open Orchard's own Orchard pages, which
 * only hand over to Android for what apps aren't allowed to change. The other system rows
 * deep-link into Android's Settings app; launcher rows open the launcher's own preference screens.
 */

@Immutable
internal sealed interface HubIcon {
    data class Vector(val image: ImageVector) : HubIcon

    data class Resource(@DrawableRes val id: Int) : HubIcon

    /** The launcher's own app icon (the "Orchard" row). */
    data object OwnApp : HubIcon
}

@Immutable
internal sealed interface HubTarget {
    /** A screen of Android's Settings app (or another system app). */
    data class System(val link: SystemLink) : HubTarget

    /** One of the launcher's preference screens. */
    data class Screen(val route: PreferenceRoute) : HubTarget

    /**
     * Airplane Mode: the row shows the state with a switch. One tap where Orchard can press
     * Android's switch (SystemLinks.launchAirplaneMode), otherwise Android's panel / setting opens.
     */
    data object Airplane : HubTarget

    /** Mobile Data: a switch row like [Airplane] (SystemLinks.launchMobileData). */
    data object MobileData : HubTarget
}

/** Which live state (if any) a row shows as its grey trailing value. */
internal enum class HubValue { AIRPLANE_MODE, MOBILE_DATA, WIFI, BLUETOOTH, FOCUS, BATTERY }

@Immutable
internal data class HubEntry(
    val key: String,
    @StringRes val title: Int,
    val icon: HubIcon,
    val color: Color,
    val target: HubTarget,
    /** Extra (English) search terms. */
    val keywords: String = "",
    /** Where the row lives, shown under search results (null = on the hub itself). */
    @StringRes val parent: Int? = null,
    val value: HubValue? = null,
)

private fun hubVector(image: ImageVector) = HubIcon.Vector(image)
private fun hubResource(@DrawableRes id: Int) = HubIcon.Resource(id)
private fun hubSystem(link: SystemLink) = HubTarget.System(link)
private fun hubScreen(route: PreferenceRoute) = HubTarget.Screen(route)

/** Device facts that decide which rows the hub shows. */
internal data class HubConditions(
    val hasTelephony: Boolean,
    val hasBluetooth: Boolean,
    val deckLayout: Boolean,
    val recentsAvailable: Boolean,
    val debugMenuEnabled: Boolean,
    val developerOptionsEnabled: Boolean,
)

private fun HubEntry.availableIn(links: SystemLinks): HubEntry? = when (val t = target) {
    is HubTarget.System -> takeIf { links.isAvailable(t.link) }
    is HubTarget.Screen -> this
    HubTarget.Airplane -> takeIf {
        links.isAvailable(SystemLink.AIRPLANE_MODE) || links.isAvailable(SystemLink.INTERNET_PANEL)
    }
    HubTarget.MobileData -> takeIf { links.isAvailable(SystemLink.MOBILE_DATA) }
}

/** The groups (cards) of the hub, top to bottom. Rows whose system screen is missing are left out. */
internal fun hubSections(links: SystemLinks, conditions: HubConditions): List<List<HubEntry>> = listOf(
    listOfNotNull(
        HubEntry(
            key = "airplane",
            title = R.string.ios_hub_airplane_mode,
            icon = hubVector(Icons.Rounded.AirplanemodeActive),
            color = IosColors.Orange,
            target = HubTarget.Airplane,
            keywords = "flight offline radio",
            value = HubValue.AIRPLANE_MODE,
        ),
        HubEntry(
            key = "wifi",
            title = R.string.ios_hub_wifi,
            icon = hubVector(Icons.Rounded.Wifi),
            color = IosColors.Blue,
            target = hubScreen(WifiSettings),
            keywords = "wlan wireless network internet",
            value = HubValue.WIFI,
        ),
        HubEntry(
            key = "bluetooth",
            title = R.string.ios_hub_bluetooth,
            icon = hubVector(Icons.Rounded.Bluetooth),
            color = IosColors.Blue,
            target = hubScreen(BluetoothSettings),
            keywords = "devices pair headphones",
            value = HubValue.BLUETOOTH,
        ).takeIf { conditions.hasBluetooth },
        HubEntry(
            key = "mobile_data",
            title = R.string.ios_hub_mobile_data,
            icon = hubVector(Icons.Rounded.CellTower),
            color = IosColors.Green,
            target = HubTarget.MobileData,
            keywords = "cellular sim network roaming data usage",
            value = HubValue.MOBILE_DATA,
        ).takeIf { conditions.hasTelephony },
        HubEntry(
            key = "hotspot",
            title = R.string.ios_hub_hotspot,
            icon = hubVector(Icons.Rounded.Link),
            color = IosColors.Green,
            target = hubSystem(SystemLink.HOTSPOT),
            keywords = "tethering share internet",
        ).takeIf { conditions.hasTelephony },
    ),
    listOfNotNull(
        HubEntry(
            key = "notifications",
            title = R.string.ios_hub_notifications,
            icon = hubVector(Icons.Rounded.Notifications),
            color = IosColors.Red,
            target = hubSystem(SystemLink.NOTIFICATIONS),
            keywords = "alerts badges lock screen",
        ),
        HubEntry(
            key = "sounds",
            title = R.string.ios_hub_sounds,
            icon = hubVector(Icons.AutoMirrored.Rounded.VolumeUp),
            color = IosColors.Pink,
            target = hubScreen(SoundsSettings),
            keywords = "volume ringtone vibration haptics audio silent mode text tone alarm",
        ),
        HubEntry(
            key = "focus",
            title = R.string.ios_hub_focus,
            icon = hubVector(Icons.Rounded.DarkMode),
            color = IosColors.Indigo,
            target = hubScreen(FocusSettings),
            keywords = "do not disturb dnd modes zen",
            value = HubValue.FOCUS,
        ),
        HubEntry(
            key = "screen_time",
            title = R.string.ios_hub_screen_time,
            icon = hubVector(Icons.Rounded.HourglassBottom),
            color = IosColors.Purple,
            target = hubScreen(ScreenTimeSettings),
            keywords = "digital wellbeing usage parental controls most used apps",
        ),
    ),
    listOfNotNull(
        HubEntry(
            key = "general",
            title = R.string.ios_hub_general,
            icon = hubVector(Icons.Rounded.Settings),
            color = IosColors.Gray,
            target = hubScreen(SystemGeneral),
            keywords = "system about",
        ),
        HubEntry(
            key = "accessibility",
            title = R.string.ios_hub_accessibility,
            icon = hubVector(Icons.Rounded.AccessibilityNew),
            color = IosColors.Blue,
            target = hubSystem(SystemLink.ACCESSIBILITY),
            keywords = "talkback vision hearing magnification",
        ),
        HubEntry(
            key = "control_center",
            title = R.string.ios_hub_control_center,
            icon = hubVector(Icons.Rounded.ToggleOn),
            color = IosColors.Gray,
            target = hubScreen(ControlCenterSettings),
            keywords = "quick settings toggles",
        ),
        HubEntry(
            key = "display",
            title = R.string.ios_hub_display,
            icon = hubVector(Icons.Rounded.LightMode),
            color = IosColors.Blue,
            target = hubScreen(DisplaySettings),
            keywords = "screen dark mode font size night light brightness auto-lock timeout text size bold",
        ),
        HubEntry(
            key = "home_screen",
            title = R.string.ios_hub_home_screen_app_library,
            icon = hubVector(Icons.Rounded.GridView),
            color = IosColors.Indigo,
            target = hubScreen(HomeScreenAndAppLibrary),
            keywords = "launcher dock folders icons app drawer layout",
        ),
        HubEntry(
            key = "search",
            title = R.string.ios_hub_search,
            icon = hubVector(Icons.Rounded.Search),
            color = IosColors.Gray,
            target = hubScreen(SearchScreen()),
            keywords = "spotlight search bar provider",
        ),
        HubEntry(
            key = "wallpaper",
            title = R.string.ios_hub_wallpaper,
            icon = hubVector(Icons.Rounded.Wallpaper),
            color = IosColors.Cyan,
            target = hubScreen(WallpaperSettings),
            keywords = "background lock screen style photo dynamic",
        ),
    ),
    listOfNotNull(
        // Where the reference design has "Face ID & Passcode": Orchard's optional Orchard lock screen.
        HubEntry(
            key = "lock_screen",
            title = R.string.ios_lock_settings_title,
            icon = hubVector(Icons.Rounded.Lock),
            color = IosColors.Green,
            target = hubScreen(LockScreenSettings),
            keywords = "lockscreen keyguard clock flashlight torch camera notifications accessibility",
        ),
        HubEntry(
            key = "battery",
            title = R.string.ios_hub_battery,
            icon = hubVector(Icons.Rounded.BatteryFull),
            color = IosColors.Green,
            target = hubScreen(BatterySettings),
            keywords = "power saver usage charging low power mode percentage health",
            value = HubValue.BATTERY,
        ),
        HubEntry(
            key = "privacy",
            title = R.string.ios_hub_privacy,
            icon = hubVector(Icons.Rounded.BackHand),
            color = IosColors.Blue,
            target = hubSystem(SystemLink.PRIVACY),
            keywords = "security permissions location lock screen password",
        ),
    ),
    listOfNotNull(
        HubEntry(
            key = "accounts",
            title = R.string.ios_hub_passwords_accounts,
            icon = hubVector(Icons.Rounded.Key),
            color = IosColors.Gray,
            target = hubSystem(SystemLink.ACCOUNTS),
            keywords = "passwords passkeys autofill sync accounts",
        ),
        HubEntry(
            key = "google",
            title = R.string.ios_hub_google,
            icon = hubVector(Icons.Rounded.AccountCircle),
            color = IosColors.Blue,
            target = hubSystem(SystemLink.GOOGLE),
            keywords = "account services backup",
        ),
        HubEntry(
            key = "apps",
            title = R.string.ios_hub_apps,
            icon = hubVector(Icons.Rounded.Apps),
            color = IosColors.Indigo,
            target = hubSystem(SystemLink.APPS),
            keywords = "applications permissions storage uninstall",
        ),
    ),
    listOfNotNull(
        HubEntry(
            key = "orchard",
            title = R.string.derived_app_name,
            icon = HubIcon.OwnApp,
            color = IosColors.Gray,
            target = hubScreen(OrchardSettings),
            keywords = "launcher about version backup recents experimental",
        ),
        HubEntry(
            key = "all_settings",
            title = R.string.ios_hub_all_android_settings,
            icon = hubVector(Icons.Rounded.SettingsSuggest),
            color = IosColors.Gray,
            target = hubSystem(SystemLink.ALL_SETTINGS),
            keywords = "android system settings app",
        ),
    ),
).map { section -> section.mapNotNull { it.availableIn(links) } }
    .filter { it.isNotEmpty() }

/** The rows of the "General" sub-screen, grouped (system screens, no icons on that screen). */
internal fun systemGeneralSections(links: SystemLinks, developerOptionsEnabled: Boolean): List<List<HubEntry>> = listOf(
    listOf(
        HubEntry(
            key = "about",
            title = R.string.ios_hub_about,
            icon = hubVector(Icons.Rounded.Info),
            color = IosColors.Gray,
            target = hubScreen(GeneralAbout),
            keywords = "phone model build number version imei capacity name",
            parent = R.string.ios_hub_general,
        ),
        HubEntry(
            key = "software_update",
            title = R.string.ios_hub_software_update,
            icon = hubVector(Icons.Rounded.SystemUpdate),
            color = IosColors.Gray,
            target = hubSystem(SystemLink.SOFTWARE_UPDATE),
            keywords = "system update ota security patch",
            parent = R.string.ios_hub_general,
        ),
    ),
    listOf(
        HubEntry(
            key = "storage",
            title = R.string.ios_hub_storage,
            icon = hubVector(Icons.Rounded.Storage),
            color = IosColors.Gray,
            target = hubScreen(GeneralStorage),
            keywords = "space disk files free up",
            parent = R.string.ios_hub_general,
        ),
    ),
    listOf(
        HubEntry(
            key = "date_time",
            title = R.string.ios_hub_date_time,
            icon = hubVector(Icons.Rounded.Schedule),
            color = IosColors.Gray,
            target = hubScreen(GeneralDateTime),
            keywords = "clock time zone 24-hour",
            parent = R.string.ios_hub_general,
        ),
        HubEntry(
            key = "keyboard",
            title = R.string.ios_hub_keyboard,
            icon = hubVector(Icons.Rounded.Keyboard),
            color = IosColors.Gray,
            target = hubSystem(SystemLink.KEYBOARD),
            keywords = "input method gboard typing",
            parent = R.string.ios_hub_general,
        ),
        HubEntry(
            key = "language",
            title = R.string.ios_hub_language_region,
            icon = hubVector(Icons.Rounded.Language),
            color = IosColors.Gray,
            target = hubSystem(SystemLink.LANGUAGE),
            keywords = "locale region translate",
            parent = R.string.ios_hub_general,
        ),
    ),
    listOfNotNull(
        HubEntry(
            key = "default_apps",
            title = R.string.ios_hub_default_apps,
            icon = hubVector(Icons.Rounded.TouchApp),
            color = IosColors.Gray,
            target = hubSystem(SystemLink.DEFAULT_APPS),
            keywords = "browser home app phone sms",
            parent = R.string.ios_hub_general,
        ),
        HubEntry(
            key = "developer",
            title = R.string.ios_hub_developer_options,
            icon = hubVector(Icons.Rounded.DeveloperMode),
            color = IosColors.Gray,
            target = hubSystem(SystemLink.DEVELOPER_OPTIONS),
            keywords = "usb debugging adb animations",
            parent = R.string.ios_hub_general,
        ).takeIf { developerOptionsEnabled },
    ),
).map { section -> section.mapNotNull { it.availableIn(links) } }
    .filter { it.isNotEmpty() }

/**
 * Rows that only show up in search results: the launcher's own screens (which live inside the
 * "Home Screen & App Library" and "Orchard" sub-screens) and the "General" sub-screen's rows.
 */
internal fun hubSearchOnlyEntries(links: SystemLinks, conditions: HubConditions): List<HubEntry> = buildList {
    val homeScreenParent = R.string.ios_hub_home_screen_app_library
    add(
        HubEntry(
            key = "launcher_home_screen",
            title = R.string.home_screen_label,
            icon = hubResource(R.drawable.ic_home_screen),
            color = IosColors.Blue,
            target = hubScreen(HomeScreen),
            keywords = "launcher wallpaper scrolling status bar lock layout",
            parent = homeScreenParent,
        ),
    )
    add(
        HubEntry(
            key = "launcher_home_screen_grid",
            title = R.string.home_screen_grid,
            icon = hubResource(R.drawable.ic_home_screen),
            color = IosColors.Blue,
            target = hubScreen(HomeScreenGrid),
            keywords = "columns rows layout",
            parent = R.string.home_screen_label,
        ),
    )
    if (!conditions.deckLayout) {
        add(
            HubEntry(
                key = "launcher_app_drawer",
                title = R.string.app_drawer_label,
                icon = hubResource(R.drawable.ic_app_drawer),
                color = IosColors.Purple,
                target = hubScreen(AppDrawer),
                keywords = "app library all apps drawer",
                parent = homeScreenParent,
            ),
        )
        add(
            HubEntry(
                key = "launcher_hidden_apps",
                title = R.string.hidden_apps_label,
                icon = hubResource(R.drawable.ic_app_drawer),
                color = IosColors.Purple,
                target = hubScreen(AppDrawerHiddenApps),
                keywords = "hide apps",
                parent = R.string.app_drawer_label,
            ),
        )
        add(
            HubEntry(
                key = "launcher_locked_apps",
                title = R.string.ios_app_lock_title,
                icon = hubResource(R.drawable.ic_app_drawer),
                color = IosColors.Purple,
                target = hubScreen(app.lawnchair.ui.preferences.navigation.LockedApps),
                keywords = "lock apps fingerprint face private password",
                parent = R.string.ios_hub_home_screen_app_library,
            ),
        )
    }
    add(
        HubEntry(
            key = "launcher_dock",
            title = R.string.dock_label,
            icon = hubResource(R.drawable.ic_dock),
            color = IosColors.Indigo,
            target = hubScreen(Dock),
            keywords = "hotseat bottom",
            parent = homeScreenParent,
        ),
    )
    add(
        HubEntry(
            key = "launcher_folders",
            title = R.string.folders_label,
            icon = hubResource(R.drawable.ic_folder),
            color = IosColors.Cyan,
            target = hubScreen(Folders),
            keywords = "folder",
            parent = homeScreenParent,
        ),
    )
    add(
        HubEntry(
            key = "launcher_appearance",
            title = R.string.ios_hub_launcher_appearance,
            icon = hubResource(R.drawable.ic_general),
            color = IosColors.Gray,
            target = hubScreen(General),
            keywords = "icons theme colors accent font notification dots rotation",
            parent = homeScreenParent,
        ),
    )
    add(
        HubEntry(
            key = "launcher_icon_style",
            title = R.string.icon_style_label,
            icon = hubResource(R.drawable.ic_general),
            color = IosColors.Gray,
            target = hubScreen(GeneralIconPack),
            keywords = "icon pack themed",
            parent = R.string.ios_hub_launcher_appearance,
        ),
    )
    add(
        HubEntry(
            key = "launcher_icon_shape",
            title = R.string.icon_shape_label,
            icon = hubResource(R.drawable.ic_general),
            color = IosColors.Gray,
            target = hubScreen(GeneralIconShape),
            keywords = "squircle rounded",
            parent = R.string.ios_hub_launcher_appearance,
        ),
    )
    add(
        HubEntry(
            key = "launcher_smartspace",
            title = R.string.smartspace_widget,
            icon = hubResource(R.drawable.ic_smartspace),
            color = IosColors.Orange,
            target = hubScreen(Smartspace),
            keywords = "smartspace at a glance widget weather",
            parent = homeScreenParent,
        ),
    )
    add(
        HubEntry(
            key = "launcher_gestures",
            title = R.string.gestures_label,
            icon = hubResource(R.drawable.ic_gestures),
            color = IosColors.Green,
            target = hubScreen(Gestures),
            keywords = "swipe double tap gesture",
            parent = homeScreenParent,
        ),
    )
    add(
        HubEntry(
            key = "launcher_search_bar",
            title = R.string.search_bar_label,
            icon = hubResource(R.drawable.ic_search),
            color = IosColors.Gray,
            target = hubScreen(SearchScreen()),
            keywords = "search provider",
            parent = homeScreenParent,
        ),
    )
    val orchardParent = R.string.derived_app_name
    add(
        HubEntry(
            key = "launcher_about",
            title = R.string.about_label,
            icon = HubIcon.OwnApp,
            color = IosColors.Gray,
            target = hubScreen(About),
            keywords = "version acknowledgements licenses",
            parent = orchardParent,
        ),
    )
    if (conditions.recentsAvailable) {
        add(
            HubEntry(
                key = "launcher_recents",
                title = R.string.quickstep_label,
                icon = hubResource(R.drawable.ic_quickstep),
                color = IosColors.Red,
                target = hubScreen(Quickstep),
                keywords = "recents overview multitasking app switcher",
                parent = orchardParent,
            ),
        )
    }
    add(
        HubEntry(
            key = "launcher_experimental",
            title = R.string.experimental_features_label,
            icon = hubVector(Icons.Rounded.Science),
            color = IosColors.Purple,
            target = hubScreen(ExperimentalFeatures),
            keywords = "experimental labs",
            parent = orchardParent,
        ),
    )
    if (conditions.debugMenuEnabled) {
        add(
            HubEntry(
                key = "launcher_debug",
                title = R.string.ios_hub_debug_menu,
                icon = hubVector(Icons.Rounded.Build),
                color = IosColors.Gray,
                target = hubScreen(DebugMenu),
                keywords = "debug flags",
                parent = orchardParent,
            ),
        )
    }
    add(
        HubEntry(
            key = "launcher_backup",
            title = R.string.create_backup,
            icon = hubVector(Icons.Rounded.Backup),
            color = IosColors.Blue,
            target = hubScreen(CreateBackup),
            keywords = "backup restore export",
            parent = orchardParent,
        ),
    )
    addAll(systemGeneralSections(links, conditions.developerOptionsEnabled).flatten())
}

/**
 * Simple in-memory filter: every word of [query] has to appear in the row's title, its parent's
 * title or its keywords. Rows whose title starts with the query come first.
 */
internal fun filterHubEntries(
    query: String,
    entries: List<HubEntry>,
    titleOf: (HubEntry) -> String,
    parentOf: (HubEntry) -> String?,
): List<HubEntry> {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    val matches = entries
        .distinctBy { it.key }
        .filter { entry ->
            val haystack = buildString {
                append(titleOf(entry).lowercase())
                append(' ')
                append(parentOf(entry)?.lowercase().orEmpty())
                append(' ')
                append(entry.keywords.lowercase())
            }
            words.all { haystack.contains(it) }
        }
    val first = words.first()
    return matches.sortedBy { entry ->
        val title = titleOf(entry).lowercase()
        when {
            title.startsWith(first) -> 0
            title.contains(first) -> 1
            else -> 2
        }
    }
}
