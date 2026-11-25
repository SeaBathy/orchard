package app.lawnchair.ui.preferences.destinations

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.lawnchair.ios.settings.IosActionRow
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosInfoRow
import app.lawnchair.ios.settings.IosSwitchRow
import app.lawnchair.ios.settings.IosWifiGlyph
import app.lawnchair.ios.settings.IosWifiState
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.iosAccentColor
import app.lawnchair.ios.settings.openSystemLink
import app.lawnchair.ios.settings.rememberWifiState
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import com.android.launcher3.R

/**
 * Wi-Fi, like the reference design: on / off and the connected network with its signal and details. Since
 * Android 10 apps can't switch Wi-Fi or join networks, so the switch and "Choose a Network…" open
 * Android's Wi-Fi panel (a bottom sheet over this page); a footer says so once. The network name
 * needs precise location, which Orchard never asks for, so it shows as "Connected".
 */
@Composable
fun WifiPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state = rememberWifiState()
    val openPanel: () -> Unit = { openSystemLink(context, SystemLink.WIFI) }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_wifi),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        if (!state.supported) {
            PreferenceGroup {
                IosHubRow(title = stringResource(id = R.string.ios_set_wifi_unsupported), onClick = null)
            }
        } else {
            WifiContent(state = state, onOpenPanel = openPanel, context = context)
        }
    }
}

@Composable
private fun WifiContent(
    state: IosWifiState,
    onOpenPanel: () -> Unit,
    context: Context,
) {
    PreferenceGroup(
        description = stringResource(id = R.string.ios_set_wifi_footer),
    ) {
        IosSwitchRow(
            title = stringResource(id = R.string.ios_hub_wifi),
            checked = state.enabled,
            onCheckedChange = { on -> if (!setWifiDirectly(context, on)) onOpenPanel() },
        )
        if (state.connected) {
            PreferenceTemplate(
                modifier = Modifier.clickable(onClick = onOpenPanel),
                title = { Text(text = state.name ?: stringResource(id = R.string.ios_set_wifi_connected_network)) },
                description = { Text(text = signalLabel(context, state.signalLevel)) },
                startWidget = {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = iosAccentColor(),
                        modifier = Modifier.size(20.dp),
                    )
                },
                endWidget = {
                    IosWifiGlyph(level = state.signalLevel)
                    Spacer(modifier = Modifier.width(4.dp))
                },
                showChevron = true,
            )
        } else if (state.enabled) {
            IosHubRow(
                title = stringResource(id = R.string.ios_set_wifi_not_connected),
                onClick = onOpenPanel,
            )
        }
    }

    if (state.connected) {
        PreferenceGroup(
            heading = stringResource(id = R.string.ios_set_wifi_details),
        ) {
            IosInfoRow(title = stringResource(id = R.string.ios_set_wifi_signal), value = signalLabel(context, state.signalLevel))
            bandLabel(context, state.frequencyMhz)?.let {
                IosInfoRow(title = stringResource(id = R.string.ios_set_wifi_band), value = it)
            }
            if (state.linkSpeedMbps > 0) {
                IosInfoRow(
                    title = stringResource(id = R.string.ios_set_wifi_speed),
                    value = stringResource(id = R.string.ios_set_wifi_mbps, state.linkSpeedMbps),
                )
            }
            state.ipAddress?.let { IosInfoRow(title = stringResource(id = R.string.ios_set_wifi_ip), value = it) }
            state.router?.let { IosInfoRow(title = stringResource(id = R.string.ios_set_wifi_router), value = it) }
            if (state.dns.isNotEmpty()) {
                IosInfoRow(title = stringResource(id = R.string.ios_set_wifi_dns), value = state.dns.take(2).joinToString("\n"))
            }
        }
    }

    if (state.enabled) {
        PreferenceGroup(
            heading = stringResource(
                id = if (state.connected) R.string.ios_set_wifi_other_networks else R.string.ios_set_wifi_networks,
            ),
        ) {
            IosActionRow(
                text = stringResource(id = R.string.ios_set_wifi_choose),
                onClick = onOpenPanel,
            )
        }
    }

    PreferenceGroup {
        IosHubRow(
            title = stringResource(id = R.string.ios_set_wifi_more),
            onClick = { openSystemLink(context, SystemLink.WIFI_SETTINGS) },
        )
    }
}

/** Android 9 and lower still let apps switch Wi-Fi (CHANGE_WIFI_STATE); later versions don't. */
private fun setWifiDirectly(context: Context, on: Boolean): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return false
    return runCatching {
        @Suppress("DEPRECATION")
        context.applicationContext.getSystemService(WifiManager::class.java)?.setWifiEnabled(on) == true
    }.getOrDefault(false)
}

private fun signalLabel(context: Context, level: Int): String = context.getString(
    when {
        level >= 4 -> R.string.ios_set_wifi_signal_excellent
        level == 3 -> R.string.ios_set_wifi_signal_good
        level == 2 -> R.string.ios_set_wifi_signal_fair
        else -> R.string.ios_set_wifi_signal_weak
    },
)

private fun bandLabel(context: Context, frequencyMhz: Int): String? = when (frequencyMhz) {
    in 2400..2500 -> context.getString(R.string.ios_set_wifi_band_24)
    in 4900..5900 -> context.getString(R.string.ios_set_wifi_band_5)
    in 5925..7125 -> context.getString(R.string.ios_set_wifi_band_6)
    else -> null
}
