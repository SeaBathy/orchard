package app.lawnchair.ui.preferences.destinations

import android.content.Context
import android.os.BatteryManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lawnchair.ios.settings.IosBatteryGlyph
import app.lawnchair.ios.settings.IosBatteryState
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosInfoRow
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.IosUsageAccess
import app.lawnchair.ios.settings.IosUsageStats
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.formatIosDuration
import app.lawnchair.ios.settings.iosHeaderColor
import app.lawnchair.ios.settings.openSystemLink
import app.lawnchair.ios.settings.rememberBatteryState
import app.lawnchair.ios.settings.rememberLiveSystemState
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import com.android.launcher3.R
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Battery, like the reference design: the level and charging state, Battery Percentage (Orchard's status bar),
 * Low Power Mode (Android's Battery Saver: shown here, switched in Android's settings since apps
 * can't), battery health from the system's battery broadcast, and today's most used apps by
 * screen time (usage access, one card). Android doesn't give other apps per-app battery use, so
 * a row links to its own battery usage screen.
 */
@Composable
fun BatteryPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state = rememberBatteryState()
    val prefs = preferenceManager()
    val usageAccess = rememberLiveSystemState(read = IosUsageAccess::isGranted)
    val today = rememberUsage(usageAccess, maxApps = 10) { longArrayOf(IosUsageStats.startOfToday().timeInMillis) }
    val on = stringResource(id = R.string.ios_hub_value_on)
    val off = stringResource(id = R.string.ios_hub_value_off)

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_battery),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        PreferenceGroup {
            BatteryHeader(state = state, context = context)
        }

        PreferenceGroup(
            description = stringResource(id = R.string.ios_set_battery_percentage_footer),
        ) {
            if (prefs.iosStatusBar.get()) {
                // Orchard draws the Home Screen's bar itself: its own switch.
                SwitchPreference(
                    adapter = prefs.iosStatusBarBatteryPercent.getAdapter(),
                    label = stringResource(id = R.string.ios_set_battery_percentage),
                )
            } else {
                // The bar is Android's everywhere: so is the percentage.
                IosHubRow(
                    title = stringResource(id = R.string.ios_set_battery_percentage),
                    onClick = {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(android.content.Intent.ACTION_POWER_USAGE_SUMMARY)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                )
            }
        }

        PreferenceGroup(
            description = stringResource(id = R.string.ios_set_low_power_footer),
        ) {
            IosHubRow(
                title = stringResource(id = R.string.ios_set_low_power),
                value = if (state.powerSave) on else off,
                onClick = { openSystemLink(context, SystemLink.BATTERY_SAVER) },
            )
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_set_battery_health),
        ) {
            IosInfoRow(title = stringResource(id = R.string.ios_set_battery_condition), value = healthLabel(context, state.health))
            temperatureLabel(context, state.temperatureTenthsC)?.let {
                IosInfoRow(title = stringResource(id = R.string.ios_set_battery_temperature), value = it)
            }
            if (state.cycleCount >= 0) {
                IosInfoRow(title = stringResource(id = R.string.ios_set_battery_cycles), value = state.cycleCount.toString())
            }
            if (state.voltageMv > 0) {
                IosInfoRow(
                    title = stringResource(id = R.string.ios_set_battery_voltage),
                    value = String.format(Locale.getDefault(), "%.2f V", state.voltageMv / 1000f),
                )
            }
            state.technology?.let {
                IosInfoRow(title = stringResource(id = R.string.ios_set_battery_technology), value = it)
            }
            powerSourceLabel(context, state.plugged)?.let {
                IosInfoRow(title = stringResource(id = R.string.ios_set_battery_source), value = it)
            }
        }

        if (!usageAccess) {
            UsageAccessCard(message = stringResource(id = R.string.ios_set_usage_card_battery))
        } else {
            UsageAppList(
                usage = today,
                heading = stringResource(id = R.string.ios_set_battery_usage_heading),
                description = stringResource(id = R.string.ios_set_battery_usage_footer),
                maxApps = 10,
            )
        }

        PreferenceGroup {
            IosHubRow(
                title = stringResource(id = R.string.ios_set_battery_usage_android),
                onClick = { openSystemLink(context, SystemLink.BATTERY_USAGE) },
            )
        }
    }
}

@Composable
private fun BatteryHeader(
    state: IosBatteryState,
    context: Context,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp, horizontal = 16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(id = R.string.ios_set_percent, state.level),
                style = IosTextStyles.LargeTitle.copy(fontSize = 44.sp, lineHeight = 50.sp, fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.width(14.dp))
            IosBatteryGlyph(level = state.level, charging = state.charging || state.full, lowPower = state.powerSave)
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = chargeStatus(context, state),
            style = IosTextStyles.Subtitle.copy(fontSize = 15.sp, lineHeight = 20.sp),
            color = iosHeaderColor(),
        )
    }
}

private fun chargeStatus(context: Context, state: IosBatteryState): String = when {
    state.full -> context.getString(R.string.ios_set_battery_full)
    state.charging && state.chargeTimeRemainingMs > 0L -> context.getString(
        R.string.ios_set_battery_charging_time,
        formatIosDuration(context, state.chargeTimeRemainingMs),
    )
    state.charging -> context.getString(R.string.ios_set_battery_charging)
    state.plugged != 0 -> context.getString(R.string.ios_set_battery_not_charging)
    else -> context.getString(R.string.ios_set_battery_on_battery)
}

private fun healthLabel(context: Context, health: Int): String = context.getString(
    when (health) {
        BatteryManager.BATTERY_HEALTH_GOOD -> R.string.ios_set_battery_health_good
        BatteryManager.BATTERY_HEALTH_OVERHEAT -> R.string.ios_set_battery_health_hot
        BatteryManager.BATTERY_HEALTH_COLD -> R.string.ios_set_battery_health_cold
        BatteryManager.BATTERY_HEALTH_DEAD,
        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE,
        BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE,
        -> R.string.ios_set_battery_health_service
        else -> R.string.ios_set_battery_health_unknown
    },
)

/** °F where people use it, °C elsewhere. */
private fun temperatureLabel(context: Context, tenthsC: Int): String? {
    if (tenthsC == Int.MIN_VALUE || tenthsC <= -500) return null
    val celsius = tenthsC / 10f
    val fahrenheit = Locale.getDefault().country in setOf("US", "LR", "MM", "BS", "BZ", "KY", "PW")
    return if (fahrenheit) {
        context.getString(R.string.ios_set_temperature_f, (celsius * 9f / 5f + 32f).roundToInt())
    } else {
        context.getString(R.string.ios_set_temperature_c, String.format(Locale.getDefault(), "%.1f", celsius))
    }
}

private fun powerSourceLabel(context: Context, plugged: Int): String? = when (plugged) {
    BatteryManager.BATTERY_PLUGGED_AC -> context.getString(R.string.ios_set_battery_source_ac)
    BatteryManager.BATTERY_PLUGGED_USB -> context.getString(R.string.ios_set_battery_source_usb)
    BatteryManager.BATTERY_PLUGGED_WIRELESS -> context.getString(R.string.ios_set_battery_source_wireless)
    0 -> null
    else -> context.getString(R.string.ios_set_battery_source_other)
}
