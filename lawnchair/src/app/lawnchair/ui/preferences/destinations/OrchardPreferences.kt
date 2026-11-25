package app.lawnchair.ui.preferences.destinations

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lawnchair.LawnchairApp
import app.lawnchair.backup.ui.restoreBackupOpener
import app.lawnchair.backup.ui.restoreNovaBackupOpener
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosOwnAppIcon
import app.lawnchair.ios.settings.IosSettingsDefaults
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.IosVectorTile
import app.lawnchair.ios.settings.iosCardColor
import app.lawnchair.ios.tips.IosGestureTips
import app.lawnchair.preferences.observeAsState
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.LocalNavController
import app.lawnchair.ui.preferences.components.controls.PreferenceCategory
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.preferences.navigation.About
import app.lawnchair.ui.preferences.navigation.CreateBackup
import app.lawnchair.ui.preferences.navigation.DebugMenu
import app.lawnchair.ui.preferences.navigation.ExperimentalFeatures
import app.lawnchair.ui.preferences.navigation.HomeScreenAndAppLibrary
import app.lawnchair.ui.preferences.navigation.Quickstep
import app.lawnchair.util.isDefaultLauncher
import app.lawnchair.util.restartLauncher
import com.android.launcher3.BuildConfig
import com.android.launcher3.R

/**
 * "Orchard" in the Settings hub (like an app's own page at the bottom of Orchard Settings): the
 * launcher's about/version card, the advanced launcher screens that don't fit elsewhere
 * (recents, experimental features, debug menu), backup/restore and app actions.
 */
@Composable
fun OrchardPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val enableDebug by preferenceManager().enableDebugMenu.observeAsState()
    val openRestoreBackup = restoreBackupOpener()
    val openRestoreNovaBackup = restoreNovaBackupOpener()

    PreferenceLayout(
        label = stringResource(id = R.string.derived_app_name),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        OrchardHeaderCard(onClick = { navController.navigate(About) })

        PreferenceCategoryGroup {
            IosHubRow(
                title = stringResource(id = R.string.ios_hub_home_screen_app_library),
                onClick = { navController.navigate(HomeScreenAndAppLibrary) },
                icon = { IosVectorTile(image = Icons.Rounded.Home, color = IosColors.Indigo) },
            )
            // The checklist of what Android has to allow (Home app, Swipe Gestures, notifications).
            IosHubRow(
                title = stringResource(id = R.string.ios_setup_settings_row),
                subtitle = stringResource(id = R.string.ios_setup_settings_row_subtitle),
                onClick = { context.startActivity(app.lawnchair.ios.setup.OrchardSetup.intent(context)) },
                icon = { IosVectorTile(image = Icons.Rounded.Home, color = IosColors.Green) },
            )
            // What happened to the last swipes from the top edge, for a phone that still shows Android's panel.
            IosHubRow(
                title = stringResource(id = R.string.ios_edge_report_title),
                subtitle = stringResource(id = R.string.ios_edge_report_subtitle),
                onClick = {
                    val crash = app.lawnchair.ios.system.OrchardCrashLog.last(context)
                    val report = (if (crash != null) "LAST CRASH\n$crash\n" else "No crash recorded.\n\n") +
                        app.lawnchair.ios.system.OrchardEdgeLog.report()
                    android.app.AlertDialog.Builder(context)
                        .setTitle(R.string.ios_edge_report_title)
                        .setMessage(report)
                        .setPositiveButton(android.R.string.ok, null)
                        .setNeutralButton(R.string.ios_edge_report_copy) { _, _ ->
                            runCatching {
                                context.getSystemService(android.content.ClipboardManager::class.java)
                                    ?.setPrimaryClip(android.content.ClipData.newPlainText("Orchard Report", report))
                                android.widget.Toast.makeText(context, R.string.ios_edge_report_copied, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                        .show()
                },
                icon = { IosVectorTile(image = Icons.Rounded.Lightbulb, color = IosColors.Gray) },
                showChevron = false,
            )
            // Plays the first-run gesture tips again on the home screen.
            IosHubRow(
                title = stringResource(id = R.string.ios_tips_settings_title),
                subtitle = stringResource(id = R.string.ios_tips_settings_subtitle),
                onClick = { IosGestureTips.replay(context) },
                icon = { IosVectorTile(image = Icons.Rounded.Lightbulb, color = IosColors.Yellow) },
                showChevron = false,
            )
            if (LawnchairApp.isRecentsEnabled || BuildConfig.DEBUG) {
                PreferenceCategory(
                    label = stringResource(id = R.string.quickstep_label),
                    iconResource = R.drawable.ic_quickstep,
                    iconColor = IosColors.Red,
                    onNavigate = { navController.navigate(Quickstep) },
                )
            }
            IosHubRow(
                title = stringResource(id = R.string.experimental_features_label),
                onClick = { navController.navigate(ExperimentalFeatures) },
                icon = { IosVectorTile(image = Icons.Rounded.Science, color = IosColors.Purple) },
            )
            if (enableDebug) {
                IosHubRow(
                    title = stringResource(id = R.string.ios_hub_debug_menu),
                    onClick = { navController.navigate(DebugMenu) },
                    icon = { IosVectorTile(image = Icons.Rounded.Build, color = IosColors.Gray) },
                )
            }
        }

        PreferenceCategoryGroup(
            heading = stringResource(id = R.string.ios_hub_orchard_backup),
        ) {
            IosHubRow(
                title = stringResource(id = R.string.create_backup),
                onClick = { navController.navigate(CreateBackup) },
                icon = { IosVectorTile(image = Icons.Rounded.Backup, color = IosColors.Blue) },
            )
            IosHubRow(
                title = stringResource(id = R.string.restore_backup),
                onClick = openRestoreBackup,
                icon = { IosVectorTile(image = Icons.Rounded.SettingsBackupRestore, color = IosColors.Green) },
            )
            IosHubRow(
                title = stringResource(id = R.string.restore_nova_backup),
                onClick = openRestoreNovaBackup,
                icon = { IosVectorTile(image = Icons.Rounded.SettingsBackupRestore, color = IosColors.Orange) },
            )
        }

        PreferenceCategoryGroup {
            IosHubRow(
                title = stringResource(id = R.string.app_info_drop_target_label),
                onClick = { openAppInfo(context) },
                icon = { IosVectorTile(image = Icons.Rounded.Info, color = IosColors.Gray) },
            )
            if (!context.isDefaultLauncher()) {
                IosHubRow(
                    title = stringResource(id = R.string.ios_hub_set_default_home),
                    onClick = { openHomeAppSettings(context) },
                    icon = { IosVectorTile(image = Icons.Rounded.Home, color = IosColors.Blue) },
                )
            } else {
                // The one way out of Orchard: Android's "Home app" setting.
                IosHubRow(
                    title = stringResource(id = R.string.ios_hub_switch_back_home),
                    subtitle = stringResource(id = R.string.ios_hub_switch_back_home_subtitle),
                    onClick = { openHomeAppSettings(context) },
                    icon = { IosVectorTile(image = Icons.Rounded.Home, color = IosColors.Gray) },
                )
            }
            IosHubRow(
                title = stringResource(id = R.string.debug_restart_launcher),
                onClick = { restartLauncher(context) },
                icon = { IosVectorTile(image = Icons.Rounded.Refresh, color = IosColors.Red) },
            )
        }
    }
}

/**
 * The launcher's app icon, name and version, like an app's header in Orchard Settings. Opens About.
 */
@Composable
private fun OrchardHeaderCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.padding(horizontal = IosSettingsDefaults.CardHorizontalMargin),
        shape = IosSettingsDefaults.CardShape,
        color = iosCardColor(),
    ) {
        PreferenceTemplate(
            modifier = Modifier.clickable(onClick = onClick),
            verticalPadding = 10.dp,
            title = {
                Text(
                    text = stringResource(id = R.string.derived_app_name),
                    style = IosTextStyles.Body.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            description = {
                Text(
                    text = stringResource(id = R.string.ios_settings_header_summary, BuildConfig.MAJOR_VERSION.toString()),
                    style = IosTextStyles.Footnote,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            startWidget = { IosOwnAppIcon(size = 58.dp) },
            showChevron = true,
        )
    }
}
