package app.lawnchair.ui.preferences.destinations

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.DateUtils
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.lawnchair.ios.settings.DeviceIdentity
import app.lawnchair.ios.settings.IosAppInfo
import app.lawnchair.ios.settings.IosAppLabelIcon
import app.lawnchair.ios.settings.IosAppValueRow
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosInfoRow
import app.lawnchair.ios.settings.IosStorageBar
import app.lawnchair.ios.settings.IosStorageSegment
import app.lawnchair.ios.settings.IosStorageStats
import app.lawnchair.ios.settings.IosStorageSummary
import app.lawnchair.ios.settings.IosSwitchRow
import app.lawnchair.ios.settings.IosSystemSettings
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.IosUsageAccess
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.formatIosBytes
import app.lawnchair.ios.settings.iosToast
import app.lawnchair.ios.settings.iosValueColor
import app.lawnchair.ios.settings.openSystemLink
import app.lawnchair.ios.settings.rememberLiveSystemState
import app.lawnchair.ios.settings.rememberSystemLinks
import app.lawnchair.ios.settings.systemSettingsUri
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import com.android.launcher3.BuildConfig
import com.android.launcher3.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------------------------------------
// General > About
// ---------------------------------------------------------------------------------------------

/**
 * General > About, in Orchard: name, Android version, model, security update, build, apps,
 * capacity and available space, Orchard's version. IMEI, serial and legal info stay in Android's
 * About phone screen (a row opens it).
 */
@Composable
fun DeviceAboutPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val links = rememberSystemLinks()
    var storage by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var appCount by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        storage = withContext(Dispatchers.IO) { IosStorageStats.totalAndFree(context) }
        appCount = withContext(Dispatchers.IO) { countApps(context) }
    }
    val openDeviceInfo: () -> Unit = { openSystemLink(context, SystemLink.DEVICE_INFO) }
    val deviceInfo = openDeviceInfo.takeIf { links.isAvailable(SystemLink.DEVICE_INFO) }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_about),
        modifier = modifier,
    ) {
        PreferenceGroup {
            IosInfoRow(
                title = stringResource(id = R.string.ios_set_about_name),
                value = remember { DeviceIdentity.name(context) },
                onClick = deviceInfo,
            )
        }
        PreferenceGroup {
            IosInfoRow(title = stringResource(id = R.string.ios_set_about_android_version), value = Build.VERSION.RELEASE)
            IosInfoRow(title = stringResource(id = R.string.ios_set_about_model_name), value = remember { modelName() })
            IosInfoRow(title = stringResource(id = R.string.ios_set_about_model_number), value = Build.DEVICE)
            securityPatch()?.let {
                IosInfoRow(title = stringResource(id = R.string.ios_set_about_security_update), value = it)
            }
            IosInfoRow(title = stringResource(id = R.string.ios_set_about_build), value = Build.DISPLAY)
        }
        PreferenceGroup {
            IosInfoRow(
                title = stringResource(id = R.string.ios_set_about_apps),
                value = appCount?.toString() ?: "…",
            )
            IosInfoRow(
                title = stringResource(id = R.string.ios_set_about_capacity),
                value = storage?.let { formatIosBytes(context, it.first) } ?: "…",
            )
            IosInfoRow(
                title = stringResource(id = R.string.ios_set_about_available),
                value = storage?.let { formatIosBytes(context, it.second) } ?: "…",
            )
        }
        PreferenceGroup {
            IosInfoRow(title = stringResource(id = R.string.ios_set_about_orchard_version), value = BuildConfig.VERSION_NAME)
        }
        if (deviceInfo != null) {
            PreferenceGroup(
                description = stringResource(id = R.string.ios_set_about_more_footer),
            ) {
                IosHubRow(title = stringResource(id = R.string.ios_set_about_more), onClick = deviceInfo)
            }
        }
    }
}

private fun modelName(): String {
    val manufacturer = Build.MANUFACTURER.orEmpty().replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
    val model = Build.MODEL.orEmpty()
    return if (manufacturer.isEmpty() || model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model"
}

private fun securityPatch(): String? {
    val patch = Build.VERSION.SECURITY_PATCH?.takeIf { it.isNotBlank() } ?: return null
    return runCatching {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(patch) ?: return@runCatching patch
        java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG, Locale.getDefault()).format(date)
    }.getOrDefault(patch)
}

private fun countApps(context: Context): Int = runCatching {
    context.getSystemService(LauncherApps::class.java)
        ?.getActivityList(null, Process.myUserHandle())
        ?.map { it.componentName.packageName }
        ?.distinct()
        ?.size
}.getOrNull() ?: 0

// ---------------------------------------------------------------------------------------------
// General > Storage
// ---------------------------------------------------------------------------------------------

/**
 * General > Storage, in Orchard: a used / free bar; with usage access also Apps, Photos & Videos,
 * Audio and System & Other, and the biggest apps. "Free Up Space" opens Android's storage screen.
 */
@Composable
fun DeviceStoragePreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val granted = rememberLiveSystemState(read = IosUsageAccess::isGranted)
    var summary by remember { mutableStateOf<IosStorageSummary?>(null) }
    var calculating by remember { mutableStateOf(true) }
    var apps by remember { mutableStateOf<Map<String, IosAppLabelIcon>>(emptyMap()) }
    LaunchedEffect(granted) {
        calculating = true
        if (summary == null) summary = withContext(Dispatchers.IO) { IosStorageStats.read(context, detailed = false) }
        if (granted) {
            val full = withContext(Dispatchers.IO) { IosStorageStats.read(context, detailed = true) }
            summary = full
            apps = runCatching { IosAppInfo.load(context, full.topApps.map { it.first }) }.getOrDefault(emptyMap())
        }
        calculating = false
    }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_storage),
        modifier = modifier,
    ) {
        PreferenceGroup(
            description = stringResource(id = R.string.ios_set_storage_footer),
        ) {
            StorageHeader(summary = summary, context = context)
        }

        if (!granted) {
            UsageAccessCard(message = stringResource(id = R.string.ios_set_usage_card_storage))
        } else {
            val current = summary
            PreferenceCategoryGroup(
                heading = stringResource(id = R.string.ios_set_storage_apps),
            ) {
                when {
                    current == null || (calculating && !current.detailed) ->
                        IosHubRow(title = stringResource(id = R.string.ios_set_storage_calculating), onClick = null)
                    current.topApps.isEmpty() ->
                        IosHubRow(title = stringResource(id = R.string.ios_set_usage_none), onClick = null)
                    else -> current.topApps.forEach { (pkg, bytes) ->
                        val app = apps[pkg]
                        IosAppValueRow(
                            label = app?.label ?: pkg,
                            icon = app?.icon,
                            value = formatIosBytes(context, bytes),
                        )
                    }
                }
            }
        }

        PreferenceGroup {
            IosHubRow(
                title = stringResource(id = R.string.ios_set_storage_free_up),
                onClick = { openSystemLink(context, SystemLink.STORAGE) },
            )
        }
    }
}

@Composable
private fun StorageHeader(
    summary: IosStorageSummary?,
    context: Context,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(
                    id = if (DeviceIdentity.isTablet(context)) R.string.ios_set_storage_tablet else R.string.ios_set_storage_phone,
                ),
                style = IosTextStyles.Body.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = summary?.let {
                    stringResource(id = R.string.ios_set_storage_used_of, formatIosBytes(context, it.used), formatIosBytes(context, it.total))
                } ?: "…",
                style = IosTextStyles.Subtitle.copy(fontWeight = FontWeight.Normal),
                color = iosValueColor(),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        if (summary != null) {
            val segments = if (summary.detailed) {
                listOf(
                    IosStorageSegment(stringResource(id = R.string.ios_set_storage_cat_apps), summary.apps, IosColors.Red),
                    IosStorageSegment(stringResource(id = R.string.ios_set_storage_cat_photos), summary.photosVideos, IosColors.Orange),
                    IosStorageSegment(stringResource(id = R.string.ios_set_storage_cat_audio), summary.audio, IosColors.Pink),
                    IosStorageSegment(stringResource(id = R.string.ios_set_storage_cat_system), summary.systemOther, IosColors.Gray),
                )
            } else {
                listOf(IosStorageSegment(stringResource(id = R.string.ios_set_storage_cat_used), summary.used, IosColors.Blue))
            }
            IosStorageBar(segments = segments, total = summary.total)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// General > Date & Time
// ---------------------------------------------------------------------------------------------

/**
 * General > Date & Time, in Orchard: 24-Hour Time is a public system setting Orchard changes
 * (once "Modify system settings" is allowed). Setting the date, time and time zone is
 * system-only, so those rows show the current values and open Android's screen.
 */
@Composable
fun DateTimePreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val timeActions = listOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)
    val canWrite = rememberLiveSystemState(uris = listOf(systemSettingsUri), read = IosSystemSettings::canWrite)
    val use24 = rememberLiveSystemState(uris = listOf(systemSettingsUri), actions = timeActions) {
        DateFormat.is24HourFormat(it)
    }
    val auto = rememberLiveSystemState(uris = listOf(Settings.Global.getUriFor(Settings.Global.AUTO_TIME))) {
        runCatching { Settings.Global.getInt(it.contentResolver, Settings.Global.AUTO_TIME, 1) == 1 }.getOrDefault(true)
    }
    val zone = rememberLiveSystemState(actions = timeActions) { TimeZone.getDefault() }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(1_000L - System.currentTimeMillis() % 1_000L)
            now = System.currentTimeMillis()
        }
    }
    val openDateSettings: () -> Unit = { openSystemLink(context, SystemLink.DATE_TIME) }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_date_time),
        modifier = modifier,
    ) {
        if (!canWrite) {
            WriteSettingsCard(message = stringResource(id = R.string.ios_set_write_card_time))
        }
        PreferenceGroup {
            IosSwitchRow(
                title = stringResource(id = R.string.ios_set_24_hour),
                checked = use24,
                enabled = canWrite,
                onCheckedChange = { on ->
                    if (!IosSystemSettings.putString(context, Settings.System.TIME_12_24, if (on) "24" else "12")) {
                        iosToast(context, R.string.ios_set_toast_not_allowed)
                    }
                },
            )
        }
        PreferenceGroup(
            description = stringResource(id = R.string.ios_set_date_footer),
        ) {
            IosHubRow(
                title = stringResource(id = R.string.ios_set_date_auto),
                value = stringResource(id = if (auto) R.string.ios_hub_value_on else R.string.ios_hub_value_off),
                onClick = openDateSettings,
            )
            IosInfoRow(
                title = stringResource(id = R.string.ios_set_date_time_zone),
                value = zoneLabel(zone),
                onClick = openDateSettings,
            )
            IosInfoRow(
                title = stringResource(id = R.string.ios_hub_date_time),
                value = DateUtils.formatDateTime(
                    context,
                    now,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR or
                        DateUtils.FORMAT_ABBREV_MONTH,
                ),
                onClick = openDateSettings,
            )
        }
    }
}

/** "Berlin" from Europe/Berlin, like the reference design shows the city; the zone's name otherwise. */
private fun zoneLabel(zone: TimeZone): String {
    val city = zone.id.substringAfterLast('/', "").replace('_', ' ')
    return city.takeIf { it.isNotBlank() && zone.id.contains('/') && !zone.id.startsWith("Etc/") }
        ?: zone.getDisplayName(zone.inDaylightTime(Date()), TimeZone.LONG, Locale.getDefault())
}
