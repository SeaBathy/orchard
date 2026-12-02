/*
 * Copyright 2022, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair.preferences

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.lawnchair.LawnchairLauncher
import app.lawnchair.font.FontCache
import app.lawnchair.ios.controlcenter.CcControl
import app.lawnchair.util.isGestureNavContractCompatible
import app.lawnchair.util.isOnePlusStock
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.InvariantDeviceProfile.INDEX_DEFAULT
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.model.DeviceGridState
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.MainThreadInitializedObject
import com.android.launcher3.util.SafeCloseable

class PreferenceManager private constructor(private val context: Context) :
    BasePreferenceManager(context),
    SafeCloseable {
    private val idp get() = InvariantDeviceProfile.INSTANCE.get(context)
    private val reloadIcons = { idp.onPreferencesChanged(context) }
    private val reloadGrid: () -> Unit = { idp.onPreferencesChanged(context) }

    private val recreate = {
        LawnchairLauncher.instance?.recreateIfNotScheduled()
        Unit
    }

    val iconPackPackage = StringPref("pref_iconPackPackage", "", reloadIcons)
    val themedIconPackPackage = StringPref("pref_themedIconPackPackage", "", recreate)
    val allowRotation = BoolPref("pref_allowRotation", false)
    val wrapAdaptiveIcons = BoolPref("prefs_wrapAdaptive", true, recreate)
    val transparentIconBackground = BoolPref("prefs_transparentIconBackground", false, recreate)
    // reference icons have no drop shadow (off by default). The shadow is baked into the cached icons
    // and is part of the icon state (IconProvider.getSystemIconState): rebuild the icon cache and
    // store the new state, so it isn't rebuilt a second time on the next start.
    private val reloadIconShadow: () -> Unit = {
        LauncherAppState.getInstanceNoCreate()?.let { app ->
            LauncherPrefs.get(context).put(LauncherPrefs.ICON_STATE, app.iconProvider.systemIconState)
            app.reloadIcons()
        }
        recreate()
    }
    val shadowBGIcons = BoolPref("pref_shadowBGIcons", false, reloadIconShadow)
    val addIconToHome = BoolPref("pref_add_icon_to_home", true)
    val iosSetupDone = BoolPref("pref_ios_setup_done", false)

    // Set once the one-time "Use Orchard wallpaper?" offer has been shown (IosWallpaper).
    val iosWallpaperOffered = BoolPref("pref_ios_wallpaper_offered", false)

    // Set once the first-run gesture tips have been shown (app.lawnchair.ios.tips.IosGestureTips).
    // Settings → Orchard → "Show Gesture Tips" clears it to play them again.
    val iosGestureTipsShown = BoolPref("pref_ios_gesture_tips_shown", false)

    // Orchard "no gaps" home screen pages: icons always flow in reading order (IosPageCompactor).
    val iosNoGapLayout = BoolPref("pref_ios_no_gap_layout", true)

    // Orchard status bar drawn on the home screen in place of the system one
    // (app.lawnchair.ios.statusbar). Off brings the system status bar back. Applied live.
    // Off by default: inside apps the status bar is always Android's own, so an Orchard
    // bar on the Home Screen only makes the clock and the icons jump every time an app is
    // opened or closed (and Android slides its own bar in over it on a swipe from the top).
    val iosStatusBar = BoolPref("pref_ios_status_bar", false)

    // Battery percentage inside the battery of the Orchard status bar. Applied live.
    val iosStatusBarBatteryPercent = BoolPref("pref_ios_status_bar_battery_percent", false)

    // Orchard Notification Center: a swipe down from the top left of the home screen pulls down
    // app.lawnchair.ios.notifications.NotificationCenterView. Off pulls the Android shade instead.
    val iosNotificationCenter = BoolPref("pref_ios_notification_center", true)

    // Today View: swiping right on the first home page shows a page of widgets
    // (app.lawnchair.ios.today). The Google feed wins while "enable feed" is on. Applied live.
    val iosTodayView = BoolPref("pref_ios_today_view", true)

    // Swiping left past the last home screen page opens the App Library (the reference design). Off for people who
    // keep opening it by accident; it then opens with a swipe up only.
    val iosAppLibrarySwipe = BoolPref("pref_ios_app_library_swipe", true)

    // Today View widgets in display order, comma separated: "w:<appWidgetId>" for a bound widget,
    // "p:<flattened provider>" for a placeholder that still needs the bind permission.
    val iosTodayWidgets = StringPref("pref_ios_today_widgets", "")

    // Set once the Today View got its default widgets, so a list the user emptied stays empty.
    val iosTodayWidgetsInitialized = BoolPref("pref_ios_today_widgets_initialized", false)

    // Built-in Orchard icons for common apps (app.lawnchair.ios.IosIconTheme). The icon provider
    // listens to this pref and reloads the icon cache when it changes.
    val iosIconTheme = BoolPref("pref_ios_icon_theme", true)

    // The reference design "Customize" home screen icons (app.lawnchair.ios.IosIconAppearance): appearance
    // (light / dark / auto / tinted / clear) and the Tinted hue (degrees) and brightness (0..1).
    // The icon provider listens to these and rebuilds the icon cache, without a restart.
    val iosIconAppearance = StringPref("pref_ios_icon_appearance", "auto")
    val iosIconTintHue = FloatPref("pref_ios_icon_tint_hue", 35f)
    val iosIconTintBrightness = FloatPref("pref_ios_icon_tint_brightness", 0.8f)

    // The reference design "Large" icons: ~15% bigger home screen and dock icons without labels, same grid
    // (DeviceProfileOverrides.IosHomeLayout). Rebuilds the grid / device profile.
    val iosLargeIcons = BoolPref("pref_ios_large_icons", false, reloadGrid)

    // Opt-in Orchard lock screen shown on top of Android's own lock screen
    // (app.lawnchair.ios.lockscreen). Needs OrchardAccessibilityService; read at each screen-off.
    val iosLockScreen = BoolPref("pref_ios_lock_screen", false)

    // Notifications on the Orchard lock screen. Read when it shows.
    val iosLockScreenNotifications = BoolPref("pref_ios_lock_screen_notifications", true)

    // Flashlight and camera buttons on the Orchard lock screen. Read when it shows.
    val iosLockScreenQuickActions = BoolPref("pref_ios_lock_screen_quick_actions", true)

    // Swiping left on the Orchard lock screen opens the camera. Read when it shows.
    val iosLockScreenSwipeCamera = BoolPref("pref_ios_lock_screen_swipe_camera", true)

    // Search: the "In Apps" section (conversations and shortcuts apps publish to the home app)
    // and the "Search in <app>" rows. Read when Search opens.
    val iosSearchAppShortcuts = BoolPref("pref_ios_search_app_shortcuts", true)
    val iosSearchInApps = BoolPref("pref_ios_search_in_apps", true)

    // The "-" badge on Home Screen widgets while editing. Read when edit mode starts.
    val iosWidgetRemoveBadge = BoolPref("pref_ios_widget_remove_badge", true)

    // "Swipe from Top Edge Everywhere": thin strips at the top-left / top-right screen edge open
    // Notification Center / Control Center on the home screen and in apps
    // (app.lawnchair.ios.system.OrchardTopEdgePanels). Only does anything while
    // OrchardAccessibilityService is on, so it is effectively on once that is. Applied live.
    val iosEdgeSwipeEverywhere = BoolPref("pref_ios_edge_swipe_everywhere", true)

    // The reference design "Liquid Glass" materials (app.lawnchair.ios.glass.IosGlass): clear glass with a
    // specular rim on the dock, Search pill, folders, menus, alerts, App Library and Today View.
    // Off brings back the reference frosted look. The launcher is recreated to apply it.
    val iosLiquidGlass = BoolPref("pref_ios_liquid_glass", true, recreate)

    // Control Center: the optional round controls under the sliders, in display order, as comma
    // separated app.lawnchair.ios.controlcenter.CcControl keys. Read each time it opens.
    val iosControlCenterControls = StringPref("pref_ios_cc_controls", CcControl.DEFAULT_PREF)

    // Control Center as rearranged in place: every module and control in order, with sizes
    // (app.lawnchair.ios.controlcenter.CcItem). Empty = the standard arrangement.
    val iosControlCenterLayout = StringPref("pref_ios_cc_layout", "")

    // The reference design "Haptics in Silent Mode": Control Center's Silent Mode sets the ringer to vibrate when on,
    // to silent (needs Do Not Disturb access) when off.
    // Control Center: Orchard presses Android's own Wi-Fi / Bluetooth / Mobile Data switch for the
    // user (app.lawnchair.ios.system.OrchardToggles). Off by default: it depends on how each
    // phone's Android lays those screens out. Off = Android's own small sheet opens instead.
    val iosOneTapSwitches = BoolPref("pref_ios_one_tap_switches", true)

    val iosControlCenterSilentHaptics = BoolPref("pref_ios_cc_silent_haptics", true)

    // Touch and hold the volume slider in Control Center for Android's sound output sheet.
    val iosControlCenterVolumeHoldOutput = BoolPref("pref_ios_cc_volume_hold_output", true)

    // Locked Apps: their notifications show "Notification" instead of their text in Orchard's
    // Notification Center and lock screen (app.lawnchair.ios.IosAppLock).
    val iosAppLockHideNotifications = BoolPref("pref_ios_app_lock_hide_notifications", true)

    // Verification codes (app.lawnchair.ios.notifications.CodeCopier): a "Copy" banner when a code
    // arrives, and a Copy button on Notification Center cards.
    val iosCodeBanner = BoolPref("pref_ios_code_banner", true)
    val iosCodeCopyButton = BoolPref("pref_ios_code_copy_button", true)

    // Locked Apps, both off by default and both need Orchard's accessibility service:
    // ask also when a locked app is opened from outside Orchard, and put Android's Settings and
    // the uninstall dialog behind the same lock (app.lawnchair.ios.IosAppLockGuard).
    val iosAppLockEverywhere = BoolPref("pref_ios_app_lock_everywhere", false)
    val iosAppLockProtect = BoolPref("pref_ios_app_lock_protect", false)

    val hotseatColumns = IntPref("pref_hotseatColumns", 4, reloadGrid)
    val workspaceColumns = IntPref("pref_workspaceColumns", 4)
    val workspaceRows = IntPref("pref_workspaceRows", 6)
    val workspaceIncreaseMaxGridSize = BoolPref("pref_workspace_increase_max_grid_size", false)
    val folderRows = IdpIntPref("pref_folderRows", { numFolderRows[INDEX_DEFAULT] }, reloadGrid)

    // App Library: a translucent, dimmed drawer over the blurred home screen.
    val drawerOpacity = FloatPref("pref_drawerOpacity", 0.45F, recreate)
    val coloredBackgroundLightness = FloatPref("pref_coloredBackgroundLightness", 0.9F, recreate)
    val feedProvider = StringPref("pref_feedProvider", "")
    val ignoreFeedWhitelist = BoolPref("pref_ignoreFeedWhitelist", false)
    val launcherTheme = StringPref("pref_launcherTheme", "system")
    val overrideWindowCornerRadius = BoolPref("pref_overrideWindowCornerRadius", false, recreate)
    val windowCornerRadius = IntPref("pref_windowCornerRadius", 80, recreate)
    val autoLaunchRoot = BoolPref("pref_autoLaunchRoot", false)
    val wallpaperScrolling = BoolPref("pref_wallpaperScrolling", true)
    val infiniteScrolling = BoolPref("pref_infiniteScrolling", false)
    val enableDebugMenu = BoolPref("pref_enableDebugMenu", false)
    val customAppName = object : MutableMapPref<ComponentKey, String>("pref_appNameMap", reloadGrid) {
        override fun flattenKey(key: ComponentKey) = key.toString()
        override fun unflattenKey(key: String) = ComponentKey.fromString(key)!!
        override fun flattenValue(value: String) = value
        override fun unflattenValue(value: String) = value
    }

    val recentActionOrder = StringPref("pref_recentActionOrder", "0,1,2,3,4", recreate)

    // Inter (bundled, OFL) is the closest open font to the reference design's SF Pro.
    private val fontCache = FontCache.INSTANCE.get(context)
    val fontWorkspace = FontPref("pref_workspaceFont", fontCache.uiText, recreate)
    val fontHeading = FontPref("pref_fontHeading", fontCache.uiRegular, recreate)
    val fontHeadingMedium = FontPref("pref_fontHeadingMedium", fontCache.uiMedium, recreate)
    val fontBody = FontPref("pref_fontBody", fontCache.uiText, recreate)
    val fontBodyMedium = FontPref("pref_fontBodyMedium", fontCache.uiTextMedium, recreate)

    // TODO REMOVE
    val deviceSearch = BoolPref("device_search", false, recreate)
    val searchResultShortcuts = BoolPref("pref_searchResultShortcuts", false)
    val searchResultPeople = BoolPref("pref_searchResultPeople", false, recreate)
    val searchResultPixelTips = BoolPref("pref_searchResultPixelTips", false)
    val searchResultSettings = BoolPref("pref_searchResultSettings", false)
    val searchResultCalculator = BoolPref("pref_searchResultCalculator", false)

    val searchResultApps = BoolPref("pref_searchResultApps", true, recreate)
    val searchResultFilesToggle = BoolPref("pref_searchResultFiles", false, recreate)
    val searchResultAllFiles = BoolPref("pref_searchResultAllFiles", false, recreate)
    val searchResultAudio = BoolPref("pref_searchResultAudio", false, recreate)
    val searchResultVisualMedia = BoolPref("pref_searchResultVisualMedia", false, recreate)
    // "Web suggestions": sends what is typed in search to the web search provider while typing.
    // Orchard: off by default (opt-in in Search settings), so search stays on the device.
    val searchResultStartPageSuggestion = BoolPref("pref_searchResultStartPageSuggestion", false, recreate)
    val searchResultSettingsEntry = BoolPref("pref_searchResultSettingsEntry", false, recreate)
    val searchResulRecentSuggestion = BoolPref("pref_searchResultRecentSuggestion", false, recreate)

    val allAppBulkIconLoading = BoolPref("pref_allapps_bulk_icon_loading", false, recreate)

    val themedIcons = BoolPref("themed_icons", false, recreate)
    val drawerThemedIcons = BoolPref("drawer_themed_icons", false, recreate)
    val tintIconPackBackgrounds = BoolPref("tint_icon_pack_backgrounds", false, recreate)

    val hotseatQsbCornerRadius = FloatPref("pref_hotseatQsbCornerRadius", 1F, recreate)
    val hotseatQsbAlpha = IntPref("pref_searchHotseatTranparency", 100, recreate)
    val hotseatQsbStrokeWidth = FloatPref("pref_searchStrokeWidth", 0F, recreate)
    val hotseatBG = BoolPref("pref_hotseatBG", true, recreate)

    // Dock background insets. The dock rect itself is computed in dp from the device profile
    // (see Hotseat.setUpBackground); these only nudge its edges by (value - default) px at 3x
    // density, so the defaults must stay as they are.
    val hotseatBGHorizontalInsetLeft = IntPref("pref_hotseatBGHRinsetLeft", 35, recreate)
    val hotseatBGVerticalInsetTop = IntPref("pref_hotseatBGVRinsetTop", 45, recreate)
    val hotseatBGHorizontalInsetRight = IntPref("pref_hotseatBGHRinsetRight", 35, recreate)
    val hotseatBGVerticalInsetBottom = IntPref("pref_hotseatBGVRinsetBottom", 195, recreate)

    // reference dock material: ~22% white.
    val hotseatBGAlpha = IntPref("pref_hotseatBGTransparency", 22, recreate)

    val enableWallpaperBlur = BoolPref("pref_enableWallpaperBlur", false, recreate)
    val wallpaperBlur = IntPref("pref_wallpaperBlur", 25, recreate)
    val wallpaperBlurFactorThreshold = FloatPref("pref_wallpaperBlurFactor", 3.0F, recreate)

    val drawerListOrder = StringPref("pref_drawerListOrder", "", reloadGrid)
    val drawerList = BoolPref("pref_drawerList", true, recreate)
    val folderApps = BoolPref("pref_hideFolderApps", true, reloadGrid)

    // The reference design "App Library" app drawer: apps grouped into categories, 4 columns, blurred backdrop.
    // Off falls back to the regular A-Z list (see app.lawnchair.ios.IosAppLibrary).
    val iosAppLibrary = BoolPref("pref_ios_app_library", true) {
        reloadGrid()
        recreate()
    }

    val recentsActionScreenshot = BoolPref("pref_recentsActionScreenshot", !isOnePlusStock)
    val recentsActionShare = BoolPref("pref_recentsActionShare", isOnePlusStock)
    val recentsActionLens = BoolPref("pref_recentsActionLens", true)
    val recentsActionClearAll = BoolPref("pref_clearAllAsAction", false)
    val recentsActionLocked = BoolPref("pref_lockedAsAction", false)
    val recentsTranslucentBackground = BoolPref("pref_recentsTranslucentBackground", false, recreate)
    val recentsTranslucentBackgroundAlpha = FloatPref("pref_recentTranslucentBackgroundAlpha", .8f, recreate)

    val enableGnc = BoolPref("pref_enableGnc", isGestureNavContractCompatible, recreate)

    override fun close() {
        TODO("Not yet implemented")
    }

    init {
        sp.registerOnSharedPreferenceChangeListener(this)
        migratePrefs(CURRENT_VERSION) { oldVersion ->
            if (oldVersion < 2) {
                val gridState = DeviceGridState(context).toProtoMessage()
                if (gridState.hotseatCount != -1) {
                    val colsAndRows = gridState.gridSize.split(",")
                    workspaceColumns.set(colsAndRows[0].toInt())
                    workspaceRows.set(colsAndRows[1].toInt())
                    hotseatColumns.set(gridState.hotseatCount)
                }
            }
        }
    }

    companion object {
        private const val CURRENT_VERSION = 2

        @JvmField
        val INSTANCE = MainThreadInitializedObject(::PreferenceManager)

        @JvmStatic
        fun getInstance(context: Context) = INSTANCE.get(context)!!
    }
}

@Composable
fun preferenceManager() = PreferenceManager.getInstance(LocalContext.current)
