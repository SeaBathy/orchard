package app.lawnchair.ui.preferences.destinations

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lawnchair.ios.lockscreen.LockCover
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosVectorTile
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.iosAccentColor
import app.lawnchair.ios.settings.rememberControlCenterAccess
import app.lawnchair.ios.settings.rememberSystemLinks
import app.lawnchair.ios.system.OrchardGestureSetup
import app.lawnchair.ios.system.OrchardSystem
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import com.android.launcher3.R

/**
 * "Lock Screen" in the Settings hub: the opt-in Orchard lock screen (app.lawnchair.ios.lockscreen)
 * and the Accessibility access it needs. The access is only requested after an in-app
 * explanation ([LockScreenAccessDialog]); Orchard never turns it on by itself.
 */
@Composable
fun LockScreenPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val prefs = preferenceManager()
    val enabledAdapter = prefs.iosLockScreen.getAdapter()
    val enabled = enabledAdapter.state.value
    val links = rememberSystemLinks()
    val access = rememberControlCenterAccess()
    var accessibilityOn by remember { mutableStateOf(OrchardSystem.isServiceEnabled(context)) }
    LifecycleResumeEffect(Unit) {
        accessibilityOn = OrchardSystem.isServiceEnabled(context)
        onPauseOrDispose { }
    }
    var explain by rememberSaveable { mutableStateOf(false) }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_lock_settings_title),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        PreferenceGroup(
            description = stringResource(id = R.string.ios_lock_settings_footer),
        ) {
            SwitchPreference(
                checked = enabled,
                onCheckedChange = { on ->
                    enabledAdapter.onChange(on)
                    if (on && !accessibilityOn) explain = true
                },
                label = stringResource(id = R.string.ios_lock_settings_switch),
            )
        }

        PreferenceCategoryGroup(
            heading = stringResource(id = R.string.ios_lock_settings_access_header),
            description = stringResource(id = R.string.ios_lock_settings_access_footer),
        ) {
            IosHubRow(
                title = stringResource(id = R.string.ios_lock_settings_accessibility),
                onClick = {
                    if (accessibilityOn) {
                        OrchardSystem.openAccessibilitySettings(context)
                    } else {
                        explain = true
                    }
                },
                icon = { IosVectorTile(image = Icons.Rounded.AccessibilityNew, color = IosColors.Blue) },
                value = stringResource(id = if (accessibilityOn) R.string.ios_hub_allowed else R.string.ios_hub_not_allowed),
            )
            val openNotificationAccess: () -> Unit = { links.launch(context, SystemLink.NOTIFICATION_LISTENER_ACCESS) }
            IosHubRow(
                title = stringResource(id = R.string.ios_lock_settings_notification_access),
                onClick = openNotificationAccess.takeIf { links.isAvailable(SystemLink.NOTIFICATION_LISTENER_ACCESS) },
                icon = { IosVectorTile(image = Icons.Rounded.Notifications, color = IosColors.Red) },
                value = stringResource(id = if (access.notificationAccess) R.string.ios_hub_allowed else R.string.ios_hub_not_allowed),
            )
        }

        if (!accessibilityOn) {
            // Android 13+ blocks Accessibility for apps installed from a file until "Allow
            // restricted settings" is chosen in App Info (what can be detected: OrchardGestureSetup).
            val restricted = remember { OrchardGestureSetup.mayNeedRestrictedSettings(context) }
            PreferenceGroup(
                description = if (restricted) stringResource(id = R.string.ios_lock_settings_restricted_footer) else null,
            ) {
                LockScreenActionRow(
                    text = stringResource(id = R.string.ios_lock_settings_turn_on),
                    onClick = { explain = true },
                )
                if (restricted) {
                    LockScreenActionRow(
                        text = stringResource(id = R.string.ios_lock_settings_app_info),
                        onClick = { openAppInfo(context) },
                    )
                }
            }
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_lock_settings_options_header),
        ) {
            SwitchPreference(
                adapter = prefs.iosLockScreenNotifications.getAdapter(),
                label = stringResource(id = R.string.ios_lock_settings_notifications),
                description = stringResource(id = R.string.ios_lock_settings_notifications_desc),
                enabled = enabled,
            )
            SwitchPreference(
                adapter = prefs.iosLockScreenQuickActions.getAdapter(),
                label = stringResource(id = R.string.ios_lock_settings_quick_actions),
                description = stringResource(id = R.string.ios_lock_settings_quick_actions_desc),
                enabled = enabled,
            )
            SwitchPreference(
                adapter = prefs.iosLockScreenSwipeCamera.getAdapter(),
                label = stringResource(id = R.string.ios_lock_settings_swipe_camera),
                description = stringResource(id = R.string.ios_lock_settings_swipe_camera_desc),
                enabled = enabled,
            )
        }

        PreferenceGroup(
            description = stringResource(id = R.string.ios_lock_settings_preview_footer),
        ) {
            LockScreenActionRow(
                text = stringResource(id = R.string.ios_lock_settings_preview),
                onClick = { LockCover.launch(context, preview = true) },
            )
        }
    }

    if (explain) {
        LockScreenAccessDialog(
            onContinue = {
                explain = false
                OrchardSystem.openAccessibilitySettings(context)
            },
            onDismiss = { explain = false },
        )
    }
}

/** A row that is a blue text button, like the reference Settings actions. */
@Composable
private fun LockScreenActionRow(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PreferenceTemplate(
        modifier = modifier.clickable(onClick = onClick),
        title = { Text(text = text, color = iosAccentColor()) },
    )
}

/** The explanation shown before Android's Accessibility settings, every time. */
@Composable
private fun LockScreenAccessDialog(
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text(text = stringResource(id = R.string.ios_lock_access_dialog_title)) },
        text = { Text(text = stringResource(id = R.string.ios_lock_access_dialog_text)) },
        confirmButton = {
            TextButton(onClick = onContinue) {
                Text(text = stringResource(id = R.string.ios_lock_access_dialog_continue))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(id = R.string.ios_lock_access_dialog_not_now))
            }
        },
    )
}
