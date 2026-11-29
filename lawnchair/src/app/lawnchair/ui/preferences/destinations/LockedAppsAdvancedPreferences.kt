package app.lawnchair.ui.preferences.destinations

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lawnchair.ios.AppLockActivity
import app.lawnchair.ios.IosAppLock
import app.lawnchair.ios.IosAppLockPins
import app.lawnchair.ios.system.OrchardSystem
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import com.android.launcher3.R

/**
 * "PIN and Protection" under Locked Apps: the Orchard PIN, a different PIN for single apps, and
 * the two settings that use the accessibility service ([app.lawnchair.ios.IosAppLockGuard]).
 * Opening the page asks for the PIN / the phone's lock first ([AppLockGate]).
 */
@Composable
fun LockedAppsAdvancedPreferences(
    modifier: Modifier = Modifier,
) {
    val title = stringResource(id = R.string.ios_app_lock_advanced)
    AppLockGate(title = title, modifier = modifier) {
        LockedAppsAdvancedPage(title, modifier)
    }
}

@Composable
private fun LockedAppsAdvancedPage(title: String, modifier: Modifier) {
    val context = LocalContext.current
    val prefs = preferenceManager()
    // Bumped whenever a PIN was set or removed, so the rows read the new state.
    var version by remember { mutableIntStateOf(0) }
    var accessibilityOn by remember { mutableStateOf(OrchardSystem.isServiceEnabled(context)) }
    LifecycleResumeEffect(Unit) {
        accessibilityOn = OrchardSystem.isServiceEnabled(context)
        version++
        onPauseOrDispose { }
    }
    val locked = remember(version) {
        val packages = IosAppLock.lockedPackages(context)
        IosAppLockPins.prune(context, packages)
        val pm = context.packageManager
        packages
            .map { pkg ->
                pkg to runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
            }
            .sortedBy { it.second.lowercase() }
    }
    val hasMain = remember(version) { IosAppLockPins.hasMainPin(context) }
    val deviceLock = remember(version) { IosAppLock.deviceLockAvailable(context) }
    val pinTitle = stringResource(id = R.string.ios_app_lock_pin_heading)
    var ownPinMenu by remember { mutableStateOf<Pair<String, String>?>(null) }

    PreferenceLayout(
        label = title,
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        PreferenceGroup(
            heading = pinTitle,
            description = stringResource(id = R.string.ios_app_lock_pin_footer),
        ) {
            ClickablePreference(
                label = stringResource(id = if (hasMain) R.string.ios_app_lock_pin_change else R.string.ios_app_lock_pin_set),
            ) {
                AppLockActivity.choose(context, null, pinTitle) { version++ }
            }
            if (hasMain) {
                ClickablePreference(label = stringResource(id = R.string.ios_app_lock_pin_remove)) {
                    IosAppLockPins.clear(context, null)
                    version++
                }
            }
        }

        if (locked.isNotEmpty()) {
            PreferenceGroup(heading = stringResource(id = R.string.ios_app_lock_per_app_heading)) {
                locked.forEach { (pkg, label) ->
                    val own = remember(version, pkg) { IosAppLockPins.hasOwnPin(context, pkg) }
                    ClickablePreference(
                        label = label,
                        subtitle = stringResource(
                            id = when {
                                own -> R.string.ios_app_lock_per_app_own
                                hasMain -> R.string.ios_app_lock_per_app_main
                                else -> R.string.ios_app_lock_per_app_device
                            },
                        ),
                    ) {
                        if (own) {
                            ownPinMenu = pkg to label
                        } else {
                            AppLockActivity.choose(context, pkg, label) { version++ }
                        }
                    }
                }
            }
        }

        val canProtect = accessibilityOn && (hasMain || deviceLock)
        PreferenceGroup(
            heading = stringResource(id = R.string.ios_app_lock_protect_heading),
            description = stringResource(
                id = if (accessibilityOn) R.string.ios_app_lock_protect_footer else R.string.ios_app_lock_protect_footer_off,
            ),
        ) {
            SwitchPreference(
                adapter = prefs.iosAppLockEverywhere.getAdapter(),
                label = stringResource(id = R.string.ios_app_lock_everywhere),
                description = stringResource(id = R.string.ios_app_lock_everywhere_desc),
                enabled = accessibilityOn,
            )
            SwitchPreference(
                adapter = prefs.iosAppLockProtect.getAdapter(),
                label = stringResource(id = R.string.ios_app_lock_protect),
                description = stringResource(id = R.string.ios_app_lock_protect_desc),
                enabled = canProtect,
            )
        }
    }

    ownPinMenu?.let { (pkg, label) ->
        AlertDialog(
            onDismissRequest = { ownPinMenu = null },
            title = { Text(text = label) },
            confirmButton = {
                TextButton(
                    onClick = {
                        ownPinMenu = null
                        AppLockActivity.choose(context, pkg, label) { version++ }
                    },
                ) { Text(text = stringResource(id = R.string.ios_app_lock_pin_change)) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        ownPinMenu = null
                        IosAppLockPins.clear(context, pkg)
                        version++
                    },
                ) { Text(text = stringResource(id = R.string.ios_app_lock_pin_remove)) }
            },
        )
    }
}
