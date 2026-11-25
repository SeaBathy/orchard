package app.lawnchair.ui.preferences.destinations

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lawnchair.ios.settings.IosAccessCard
import app.lawnchair.ios.settings.IosAppInfo
import app.lawnchair.ios.settings.IosAppLabelIcon
import app.lawnchair.ios.settings.IosAppValueRow
import app.lawnchair.ios.settings.IosBarChart
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosSegmentedControl
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.IosUsageAccess
import app.lawnchair.ios.settings.IosUsageStats
import app.lawnchair.ios.settings.IosUsageSummary
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.formatIosDuration
import app.lawnchair.ios.settings.iosHeaderColor
import app.lawnchair.ios.settings.openSystemLink
import app.lawnchair.ios.settings.rememberLiveSystemState
import app.lawnchair.ios.settings.rememberSystemLinks
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import com.android.launcher3.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Screen Time, like the reference design: today's total or the daily average, a bar chart (hours of today or the
 * last 7 days) and the most used apps, from Android's usage statistics. Needs usage access,
 * asked once with a card. App limits and downtime stay in Digital Wellbeing.
 */
@Composable
fun ScreenTimePreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val links = rememberSystemLinks()
    val granted = rememberLiveSystemState(read = IosUsageAccess::isGranted)
    // reference order: Week | Day.
    var weekMode by rememberSaveable { mutableStateOf(true) }
    val week = rememberUsage(granted, maxApps = 12) { IosUsageStats.lastSevenDays() }
    val today = rememberUsage(granted, maxApps = 12) { IosUsageStats.hoursOfToday() }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_screen_time),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        if (!granted) {
            UsageAccessCard(message = stringResource(id = R.string.ios_set_usage_card_screen_time))
        } else {
            IosSegmentedControl(
                options = listOf(
                    stringResource(id = R.string.ios_set_screen_time_week),
                    stringResource(id = R.string.ios_set_screen_time_day),
                ),
                selectedIndex = if (weekMode) 0 else 1,
                onSelect = { weekMode = it == 0 },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
            )
            val usage = if (weekMode) week else today
            PreferenceGroup(
                heading = stringResource(id = R.string.ios_set_screen_time_heading),
                description = stringResource(id = R.string.ios_set_screen_time_footer),
            ) {
                ScreenTimeChart(usage = usage?.summary, weekMode = weekMode, context = context)
            }
            UsageAppList(
                usage = usage,
                heading = stringResource(id = R.string.ios_set_screen_time_most_used),
            )
        }
        if (links.isAvailable(SystemLink.WELLBEING)) {
            PreferenceGroup(
                heading = stringResource(id = R.string.ios_set_screen_time_limits),
                description = stringResource(id = R.string.ios_set_screen_time_limits_footer),
            ) {
                IosHubRow(
                    title = stringResource(id = R.string.ios_set_screen_time_wellbeing),
                    onClick = { openSystemLink(context, SystemLink.WELLBEING) },
                )
            }
        }
    }
}

@Composable
private fun ScreenTimeChart(
    usage: IosUsageSummary?,
    weekMode: Boolean,
    context: Context,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        if (usage == null) {
            Text(
                text = stringResource(id = R.string.ios_set_loading),
                style = IosTextStyles.Body,
                color = iosHeaderColor(),
            )
        } else {
            ScreenTimeChartContent(usage = usage, weekMode = weekMode, context = context)
        }
    }
}

@Composable
private fun ScreenTimeChartContent(
    usage: IosUsageSummary,
    weekMode: Boolean,
    context: Context,
) {
    run {
        val daysWithUse = usage.buckets.count { it > 0L }.coerceAtLeast(1)
        val average = if (weekMode) usage.total / daysWithUse else null
        Text(
            text = stringResource(id = if (weekMode) R.string.ios_set_screen_time_daily_average else R.string.ios_set_screen_time_today),
            style = IosTextStyles.Footnote,
            color = iosHeaderColor(),
        )
        Text(
            text = formatIosDuration(context, average ?: usage.total),
            style = IosTextStyles.LargeTitle.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (weekMode) {
            Text(
                text = stringResource(id = R.string.ios_set_screen_time_today_value, formatIosDuration(context, usage.buckets.last())),
                style = IosTextStyles.Footnote,
                color = iosHeaderColor(),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        val labels = remember(usage, weekMode) { chartLabels(context, usage, weekMode) }
        val highlight = if (weekMode) usage.buckets.lastIndex else Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        IosBarChart(
            values = usage.buckets.toList(),
            labels = labels,
            highlightIndex = highlight,
            average = average,
            gridLabel = { formatIosDuration(context, it) },
        )
    }
}

private fun chartLabels(context: Context, usage: IosUsageSummary, weekMode: Boolean): List<String> {
    val locale = Locale.getDefault()
    return if (weekMode) {
        val format = SimpleDateFormat("EEEEE", locale)
        usage.bucketStarts.map { format.format(Date(it)) }
    } else {
        val pattern = DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "H" else "ha")
        val format = SimpleDateFormat(pattern, locale)
        usage.bucketStarts.mapIndexed { hour, start -> if (hour % 6 == 0) format.format(Date(start)) else "" }
    }
}

/** A usage summary with the labels and icons of its top apps. */
internal class UsageRows(val summary: IosUsageSummary, val apps: Map<String, IosAppLabelIcon>)

/**
 * Usage for the period starting at [buckets]().first(), recomputed whenever the page resumes.
 * Null while loading or without usage access.
 */
@Composable
internal fun rememberUsage(
    granted: Boolean,
    maxApps: Int,
    buckets: () -> LongArray,
): UsageRows? {
    val context = LocalContext.current
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose { }
    }
    var rows by remember { mutableStateOf<UsageRows?>(null) }
    LaunchedEffect(granted, resumes) {
        if (!granted) {
            rows = null
            return@LaunchedEffect
        }
        val summary = withContext(Dispatchers.Default) {
            runCatching { IosUsageStats.compute(context, buckets()) }.getOrNull()
        } ?: return@LaunchedEffect
        val apps = runCatching { IosAppInfo.load(context, summary.apps.take(maxApps).map { it.first }) }
            .getOrDefault(emptyMap())
        rows = UsageRows(summary, apps)
    }
    return rows
}

/** The most used apps with icons, time and a bar relative to the top app. */
@Composable
internal fun UsageAppList(
    usage: UsageRows?,
    heading: String,
    description: String? = null,
    maxApps: Int = 12,
) {
    val context = LocalContext.current
    PreferenceCategoryGroup(heading = heading, description = description) {
        when {
            usage == null -> IosHubRow(title = stringResource(id = R.string.ios_set_loading), onClick = null)
            usage.summary.apps.isEmpty() -> IosHubRow(title = stringResource(id = R.string.ios_set_usage_none), onClick = null)
            else -> {
                val top = usage.summary.apps.take(maxApps)
                val max = top.first().second.coerceAtLeast(1L)
                top.forEach { (pkg, millis) ->
                    val app = usage.apps[pkg]
                    IosAppValueRow(
                        label = app?.label ?: pkg,
                        icon = app?.icon,
                        value = formatIosDuration(context, millis),
                        fraction = millis.toFloat() / max,
                    )
                }
            }
        }
    }
}

/** "Allow Usage Access" card (Screen Time, Battery, Storage). */
@Composable
internal fun UsageAccessCard(message: String) {
    val context = LocalContext.current
    IosAccessCard(
        title = stringResource(id = R.string.ios_set_usage_card_title),
        message = message,
        action = stringResource(id = R.string.ios_set_write_card_action),
        icon = Icons.Rounded.HourglassBottom,
        iconColor = IosColors.Purple,
        onClick = { openSystemLink(context, SystemLink.USAGE_ACCESS) },
        modifier = Modifier.padding(bottom = 0.dp),
    )
}
