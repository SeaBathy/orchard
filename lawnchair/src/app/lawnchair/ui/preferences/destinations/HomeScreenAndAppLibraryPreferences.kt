package app.lawnchair.ui.preferences.destinations

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.lawnchair.ios.wallpaper.OrchardPalette
import app.lawnchair.ios.wallpaper.OrchardWallpapers
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.IosIconCustomizePreferences
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.LocalNavController
import app.lawnchair.ui.preferences.components.controls.PreferenceCategory
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.navigation.AppDrawer
import app.lawnchair.ui.preferences.navigation.Dock
import app.lawnchair.ui.preferences.navigation.Folders
import app.lawnchair.ui.preferences.navigation.General
import app.lawnchair.ui.preferences.navigation.Gestures
import app.lawnchair.ui.preferences.navigation.HomeScreen
import app.lawnchair.ui.preferences.navigation.Search
import app.lawnchair.ui.preferences.navigation.Smartspace
import com.android.launcher3.R

/**
 * "Home Screen & App Library" in the Settings hub: groups the launcher's own home screen, app
 * drawer, dock, folders, appearance, At a Glance, gestures and search bar settings.
 */
@Composable
fun HomeScreenAndAppLibraryPreferences(
    modifier: Modifier = Modifier,
) {
    val navController = LocalNavController.current
    val deckLayout = preferenceManager2().deckLayout.getAdapter().state.value

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_home_screen_app_library),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        // The reference design: "Newly Downloaded Apps" (Add to Home Screen / App Library Only).
        PreferenceGroup(
            heading = stringResource(id = R.string.ios_hub_new_apps_heading),
            description = stringResource(id = R.string.ios_hub_new_apps_footer),
        ) {
            SwitchPreference(
                adapter = preferenceManager().addIconToHome.getAdapter(),
                label = stringResource(id = R.string.ios_hub_new_apps_add),
            )
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_hub_app_library_heading),
            description = stringResource(id = R.string.ios_hub_app_library_swipe_footer),
        ) {
            SwitchPreference(
                adapter = preferenceManager().iosAppLibrarySwipe.getAdapter(),
                label = stringResource(id = R.string.ios_hub_app_library_swipe),
            )
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_hub_search_heading),
            description = stringResource(id = R.string.ios_hub_search_footer),
        ) {
            SwitchPreference(
                adapter = preferenceManager().iosSearchAppShortcuts.getAdapter(),
                label = stringResource(id = R.string.ios_hub_search_app_shortcuts),
            )
            SwitchPreference(
                adapter = preferenceManager().iosSearchInApps.getAdapter(),
                label = stringResource(id = R.string.ios_hub_search_in_apps),
            )
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_hub_widgets_heading),
            description = stringResource(id = R.string.ios_hub_widget_remove_badge_footer),
        ) {
            SwitchPreference(
                adapter = preferenceManager().iosWidgetRemoveBadge.getAdapter(),
                label = stringResource(id = R.string.ios_hub_widget_remove_badge),
            )
        }

        if (app.lawnchair.ios.IosAppLock.isSupported()) {
            PreferenceGroup(
                heading = stringResource(id = R.string.ios_app_lock_heading),
                description = stringResource(id = R.string.ios_app_lock_footer),
            ) {
                val lockedApps = app.lawnchair.preferences2.preferenceManager2().lockedApps.getAdapter().state.value
                app.lawnchair.ui.preferences.components.NavigationActionPreference(
                    label = stringResource(id = R.string.ios_app_lock_title),
                    subtitle = androidx.compose.ui.platform.LocalContext.current.resources
                        .getQuantityString(R.plurals.apps_count, lockedApps.size, lockedApps.size),
                    destination = app.lawnchair.ui.preferences.navigation.LockedApps,
                )
                SwitchPreference(
                    adapter = preferenceManager().iosAppLockHideNotifications.getAdapter(),
                    label = stringResource(id = R.string.ios_app_lock_hide_notifications),
                )
                app.lawnchair.ui.preferences.components.NavigationActionPreference(
                    label = stringResource(id = R.string.ios_app_lock_advanced),
                    destination = app.lawnchair.ui.preferences.navigation.LockedAppsAdvanced,
                )
            }
        }

        VerificationCodePreferences()

        // The reference design "Customize": Small | Large icons, Light / Dark / Automatic / Tinted / Clear.
        IosIconCustomizePreferences()

        val prefs = preferenceManager()
        PreferenceGroup(
            description = stringResource(id = R.string.ios_nc_pref_description),
        ) {
            SwitchPreference(
                adapter = prefs.iosNotificationCenter.getAdapter(),
                label = stringResource(id = R.string.ios_nc_pref_label),
            )
        }

        PreferenceGroup(
            description = stringResource(id = R.string.ios_hub_today_view_footer),
        ) {
            SwitchPreference(
                adapter = prefs.iosTodayView.getAdapter(),
                label = stringResource(id = R.string.ios_hub_today_view),
            )
        }

        // The Liquid Glass materials (app.lawnchair.ios.glass); off = the reference frosted look.
        PreferenceGroup(
            description = stringResource(id = R.string.ios_glass_description),
        ) {
            SwitchPreference(
                adapter = prefs.iosLiquidGlass.getAdapter(),
                label = stringResource(id = R.string.ios_glass_label),
            )
        }

        val context = LocalContext.current
        var palette by remember { mutableStateOf(OrchardWallpapers.palette(context)) }
        PreferenceGroup(
            heading = stringResource(id = R.string.ios_hub_wallpaper_heading),
            description = stringResource(id = R.string.ios_hub_wallpaper_footer),
        ) {
            OrchardPalette.entries.forEach { option ->
                ClickablePreference(
                    label = stringResource(id = option.labelRes),
                    subtitle = if (option == palette) stringResource(id = R.string.ios_hub_wallpaper_selected) else null,
                    onClick = {
                        OrchardWallpapers.setPalette(context, option)
                        palette = option
                    },
                )
            }
            ClickablePreference(
                label = stringResource(id = R.string.ios_hub_wallpaper_use_dynamic),
                onClick = {
                    (context as? Activity)?.let { OrchardWallpapers.launchLivePicker(it) }
                },
            )
        }

        // More options for the Home Screen, App Library, Dock and Folders (the launcher's own pages).
        if (true) {
            PreferenceGroup(
                heading = stringResource(id = R.string.ios_hub_status_bar_heading),
                description = stringResource(id = R.string.ios_status_bar_description),
            ) {
                SwitchPreference(
                    adapter = prefs.iosStatusBar.getAdapter(),
                    label = stringResource(id = R.string.ios_status_bar_label),
                )
                SwitchPreference(
                    adapter = prefs.iosStatusBarBatteryPercent.getAdapter(),
                    label = stringResource(id = R.string.ios_status_bar_battery_percent_label),
                )
            }

            PreferenceCategoryGroup {
                PreferenceCategory(
                    label = stringResource(id = R.string.home_screen_label),
                    iconResource = R.drawable.ic_home_screen,
                    iconColor = IosColors.Blue,
                    onNavigate = { navController.navigate(HomeScreen) },
                )
                if (!deckLayout) {
                    PreferenceCategory(
                        label = stringResource(id = R.string.app_drawer_label),
                        iconResource = R.drawable.ic_app_drawer,
                        iconColor = IosColors.Purple,
                        onNavigate = { navController.navigate(AppDrawer) },
                    )
                }
                PreferenceCategory(
                    label = stringResource(id = R.string.dock_label),
                    iconResource = R.drawable.ic_dock,
                    iconColor = IosColors.Indigo,
                    onNavigate = { navController.navigate(Dock) },
                )
                PreferenceCategory(
                    label = stringResource(id = R.string.folders_label),
                    iconResource = R.drawable.ic_folder,
                    iconColor = IosColors.Cyan,
                    onNavigate = { navController.navigate(Folders) },
                )
            }

            PreferenceCategoryGroup {
                PreferenceCategory(
                    label = stringResource(id = R.string.ios_hub_launcher_appearance),
                    iconResource = R.drawable.ic_general,
                    iconColor = IosColors.Gray,
                    onNavigate = { navController.navigate(General) },
                )
                PreferenceCategory(
                    label = stringResource(id = R.string.gestures_label),
                    iconResource = R.drawable.ic_gestures,
                    iconColor = IosColors.Green,
                    onNavigate = { navController.navigate(Gestures) },
                )
                PreferenceCategory(
                    label = stringResource(id = R.string.search_bar_label),
                    iconResource = R.drawable.ic_search,
                    iconColor = IosColors.Gray,
                    onNavigate = { navController.navigate(Search()) },
                )
            }
        }
    }
}
