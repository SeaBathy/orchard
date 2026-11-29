package app.lawnchair.ui.preferences.destinations

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Process
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.TipsAndUpdates
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import app.lawnchair.LawnchairApp
import app.lawnchair.LawnchairLauncher
import app.lawnchair.ios.settings.DeviceIdentity
import app.lawnchair.ios.settings.HubStatus
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.IosDeviceHeaderCard
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosIconTile
import app.lawnchair.ios.settings.IosNoSearchResults
import app.lawnchair.ios.settings.IosOwnAppIcon
import app.lawnchair.ios.settings.IosSearchField
import app.lawnchair.ios.settings.IosSettingsDefaults
import app.lawnchair.ios.settings.IosSwitch
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.SystemLinks
import app.lawnchair.ios.settings.deviceSubtitle
import app.lawnchair.ios.settings.rememberDeveloperOptionsEnabled
import app.lawnchair.ios.settings.rememberHubStatus
import app.lawnchair.ios.settings.rememberSystemLinks
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.observeAsState
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.ui.preferences.LocalNavController
import app.lawnchair.ui.preferences.components.AnnouncementPreference
import app.lawnchair.ui.preferences.components.controls.WarningPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.preferences.data.liveinfo.SyncLiveInformation
import app.lawnchair.ui.preferences.navigation.PreferenceRootRoute
import app.lawnchair.ui.theme.preferenceGroupColor
import app.lawnchair.util.isDefaultLauncher
import com.android.launcher3.BuildConfig
import com.android.launcher3.R

/**
 * The Orchard Settings hub: the start screen of PreferenceActivity, also opened by the home
 * screen's Settings and Orchard icons (see IosSettingsRedirect).
 *
 * Like the reference Settings it has a large "Settings" title, a search field, a device header card and
 * grouped rows with colored icon tiles. Wi-Fi, Bluetooth, Sounds, Focus, Screen Time, Display,
 * Wallpaper, Battery and General open Orchard's own Orchard pages (see SettingsHubCatalog), with
 * live states on the right (Wi-Fi, Bluetooth, Focus, battery %, an Airplane Mode switch). Other
 * system rows deep-link into Android's Settings app (rows whose screen doesn't exist on the device
 * are hidden); launcher rows open the launcher's own preference screens, grouped under "Home
 * Screen & App Library" and "Orchard". "All Android Settings" at the bottom opens the real
 * Settings app.
 *
 * On large screens this is the left pane of the two-pane layout, with [currentRoute] highlighted.
 */
@Composable
fun PreferencesDashboard(
    currentRoute: PreferenceRootRoute,
    onNavigate: (PreferenceRootRoute) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    SyncLiveInformation()
    val navController = LocalNavController.current
    val links = rememberSystemLinks()
    val status = rememberHubStatus()
    val developerOptionsEnabled = rememberDeveloperOptionsEnabled()
    val deckLayout = preferenceManager2().deckLayout.getAdapter().state.value
    val debugMenuEnabled by preferenceManager().enableDebugMenu.observeAsState()

    val conditions = HubConditions(
        hasTelephony = remember { DeviceIdentity.hasTelephony(context) },
        hasBluetooth = remember { DeviceIdentity.hasBluetooth(context) },
        deckLayout = deckLayout,
        recentsAvailable = LawnchairApp.isRecentsEnabled || BuildConfig.DEBUG,
        debugMenuEnabled = debugMenuEnabled,
        developerOptionsEnabled = developerOptionsEnabled,
    )
    val sections = remember(links, conditions) { hubSections(links, conditions) }

    var query by rememberSaveable { mutableStateOf("") }
    val searching = query.isNotBlank()
    BackHandler(enabled = query.isNotEmpty()) { query = "" }

    val openEntry: (HubEntry) -> Unit = { entry ->
        when (val target = entry.target) {
            is HubTarget.System -> links.launch(context, target.link)
            is HubTarget.Screen -> {
                val route = target.route
                if (route is PreferenceRootRoute) onNavigate(route) else navController.navigate(route)
            }
            HubTarget.Airplane -> links.launchAirplaneMode(context)
            HubTarget.MobileData -> links.launchMobileData(context)
        }
    }

    PreferenceLayout(
        label = stringResource(id = R.string.settings),
        modifier = modifier,
        verticalArrangement = Arrangement.Top,
        backArrowVisible = false,
        largeTitle = true,
    ) {
        IosSearchField(
            query = query,
            onQueryChange = { query = it },
        )

        if (searching) {
            HubSearchResults(
                query = query,
                entries = remember(sections, links, conditions) {
                    sections.flatten() + hubSearchOnlyEntries(links, conditions)
                },
                status = status,
                onOpen = openEntry,
            )
        } else {
            AnnouncementPreference()

            if (!context.isDefaultLauncher()) {
                Spacer(modifier = Modifier.height(12.dp))
                PreferencesSetDefaultLauncherWarning()
            }

            Spacer(modifier = Modifier.height(12.dp))
            val deviceName = remember { DeviceIdentity.name(context) }
            val deviceSummary = remember { deviceSubtitle(context) }
            val openDeviceInfo: () -> Unit = { links.launch(context, SystemLink.DEVICE_INFO) }
            IosDeviceHeaderCard(
                name = deviceName,
                subtitle = deviceSummary,
                onClick = openDeviceInfo.takeIf { links.isAvailable(SystemLink.DEVICE_INFO) },
            )

            sections.forEach { section ->
                PreferenceCategoryGroup {
                    section.forEach { entry ->
                        HubEntryRow(
                            entry = entry,
                            value = hubValue(entry, status),
                            status = status,
                            isSelected = entry.isSelected(currentRoute),
                            onClick = { openEntry(entry) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HubSearchResults(
    query: String,
    entries: List<HubEntry>,
    status: HubStatus,
    onOpen: (HubEntry) -> Unit,
) {
    // Titles are resolved here (not inside the filter) so the filter stays a plain function.
    val titles = entries.associate { it.key to stringResource(id = it.title) }
    val parents = entries.associate { entry -> entry.key to entry.parent?.let { stringResource(id = it) } }
    val results = filterHubEntries(
        query = query,
        entries = entries,
        titleOf = { titles[it.key].orEmpty() },
        parentOf = { parents[it.key] },
    )
    if (results.isEmpty()) {
        IosNoSearchResults(query = query)
    } else {
        PreferenceCategoryGroup {
            results.forEach { entry ->
                HubEntryRow(
                    entry = entry,
                    value = hubValue(entry, status),
                    status = status,
                    subtitle = parents[entry.key],
                    onClick = { onOpen(entry) },
                )
            }
        }
    }
}

@Composable
private fun HubEntryRow(
    entry: HubEntry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    value: String? = null,
    status: HubStatus? = null,
    subtitle: String? = null,
    isSelected: Boolean = false,
) {
    // Airplane Mode shows its state as a reference switch; tapping the row (or the switch) opens the
    // system panel / setting that can change it.
    val switchState: Boolean? = when (entry.value) {
        HubValue.AIRPLANE_MODE -> status?.airplaneMode
        HubValue.MOBILE_DATA -> status?.mobileData
        else -> null
    }
    val airplane = switchState != null
    val airplaneSwitch: @Composable () -> Unit = {
        IosSwitch(checked = switchState == true, onCheckedChange = null)
    }
    IosHubRow(
        title = stringResource(id = entry.title),
        onClick = onClick,
        modifier = modifier,
        icon = { HubEntryIcon(entry) },
        value = value,
        subtitle = subtitle,
        isSelected = isSelected,
        showChevron = !airplane,
        endWidget = airplaneSwitch.takeIf { airplane && !isSelected },
    )
}

@Composable
private fun HubEntryIcon(entry: HubEntry) {
    when (val icon = entry.icon) {
        is HubIcon.Vector -> IosIconTile(painter = rememberVectorPainter(icon.image), color = entry.color)
        is HubIcon.Resource -> IosIconTile(painter = painterResource(id = icon.id), color = entry.color)
        HubIcon.OwnApp -> IosOwnAppIcon(size = IosSettingsDefaults.IconTileSize)
    }
}

@Composable
private fun hubValue(entry: HubEntry, status: HubStatus): String? = when (entry.value) {
    // Shown as a switch instead.
    HubValue.AIRPLANE_MODE -> null
    HubValue.MOBILE_DATA -> null
    HubValue.WIFI -> status.wifi?.let { on ->
        when {
            !on -> stringResource(id = R.string.ios_hub_value_off)
            status.wifiConnected -> status.wifiName ?: stringResource(id = R.string.ios_set_wifi_connected)
            else -> stringResource(id = R.string.ios_set_wifi_not_connected)
        }
    }
    HubValue.BLUETOOTH -> status.bluetooth?.let { on ->
        stringResource(id = if (on) R.string.ios_hub_value_on else R.string.ios_hub_value_off)
    }
    HubValue.FOCUS -> stringResource(id = if (status.focus) R.string.ios_hub_value_on else R.string.ios_hub_value_off)
    HubValue.BATTERY -> status.batteryLevel?.let { stringResource(id = R.string.ios_set_percent, it) }
    null -> null
}

private fun HubEntry.isSelected(currentRoute: PreferenceRootRoute): Boolean {
    val route = (target as? HubTarget.Screen)?.route ?: return false
    return route::class == currentRoute::class
}

@Composable
fun PreferenceCategoryGroup(
    modifier: Modifier = Modifier,
    heading: String? = null,
    description: String? = null,
    content: @Composable () -> Unit,
) {
    // Separators start after the icon tiles, like in Orchard Settings.
    PreferenceGroup(
        modifier = modifier,
        heading = heading,
        description = description,
        dividerStartIndent = IosSettingsDefaults.IconTileDividerIndent,
        content = content,
    )
}

@Composable
fun PreferencesDebugWarning(
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.padding(horizontal = 16.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        WarningPreference(
            // Don't move to strings.xml, no need to translate this warning
            text = "You are using a development build, which may contain bugs and broken features. Use at your own risk!",
        )
    }
}

@Composable
fun PreferencesSetDefaultLauncherWarning(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Surface(
        modifier = modifier.padding(horizontal = IosSettingsDefaults.CardHorizontalMargin),
        shape = IosSettingsDefaults.CardShape,
        color = preferenceGroupColor(),
    ) {
        PreferenceTemplate(
            modifier = Modifier.clickable {
                openHomeAppSettings(context)
                (context as? Activity)?.finish()
            },
            title = {
                Text(
                    text = stringResource(id = R.string.set_default_launcher_tip),
                    style = IosTextStyles.Body.copy(fontSize = 15.sp, lineHeight = 20.sp),
                )
            },
            startWidget = {
                IosIconTile(
                    painter = rememberVectorPainter(Icons.Rounded.TipsAndUpdates),
                    color = IosColors.Orange,
                )
            },
            showChevron = true,
        )
    }
}

/** Opens the system "Default home app" screen. */
fun openHomeAppSettings(context: Context) {
    val links = SystemLinks.cachedOrResolve(context)
    if (links.isAvailable(SystemLink.HOME_APP)) {
        links.launch(context, SystemLink.HOME_APP)
    } else {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

fun openAppInfo(context: Context) {
    val launcherApps = context.getSystemService<LauncherApps>()
    val componentName = ComponentName(context, LawnchairLauncher::class.java)
    launcherApps?.startAppDetailsActivity(componentName, Process.myUserHandle(), null, null)
}
