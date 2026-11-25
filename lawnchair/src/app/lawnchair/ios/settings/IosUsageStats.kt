package app.lawnchair.ios.settings

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Process
import android.util.LruCache
import androidx.annotation.WorkerThread
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.lawnchair.util.App
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import java.util.Calendar
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/** Usage access (the PACKAGE_USAGE_STATS app op the user allows in Android's settings). */
object IosUsageAccess {
    fun isGranted(context: Context): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }
        }.getOrDefault(AppOpsManager.MODE_ERRORED)
        return if (mode == AppOpsManager.MODE_DEFAULT) {
            context.checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }
}

/** Screen time in one period: per app, and split into buckets (days of the week or hours of a day). */
class IosUsageSummary(
    /** Package name to milliseconds on screen, most used first. */
    val apps: List<Pair<String, Long>>,
    val total: Long,
    val bucketStarts: LongArray,
    val buckets: LongArray,
)

/**
 * Screen-on time per app, computed from UsageStatsManager events (an app counts from the moment
 * one of its activities is shown until it's hidden or the screen turns off). Like the reference Screen
 * Time, the Home Screen (launchers, including Orchard) isn't counted, and only apps with an icon
 * are listed.
 */
object IosUsageStats {
    private const val EVENT_RESUMED = 1
    private const val EVENT_PAUSED = 2
    private const val EVENT_SCREEN_NON_INTERACTIVE = 16
    private const val EVENT_KEYGUARD_SHOWN = 17
    private const val EVENT_DEVICE_SHUTDOWN = 26

    fun startOfToday(): Calendar = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    /** Midnights of the last 7 days, oldest first (the last one is today). */
    fun lastSevenDays(): LongArray {
        val today = startOfToday()
        return LongArray(7) { index ->
            (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, index - 6) }.timeInMillis
        }
    }

    /** The 24 hours of today. */
    fun hoursOfToday(): LongArray {
        val today = startOfToday()
        return LongArray(24) { index ->
            (today.clone() as Calendar).apply { add(Calendar.HOUR_OF_DAY, index) }.timeInMillis
        }
    }

    /** Usage from [bucketStarts].first() until now. Needs usage access; empty without it. */
    @WorkerThread
    fun compute(context: Context, bucketStarts: LongArray): IosUsageSummary {
        val start = bucketStarts.first()
        val end = System.currentTimeMillis()
        val totals = HashMap<String, Long>()
        val buckets = LongArray(bucketStarts.size)
        val manager = context.getSystemService(UsageStatsManager::class.java)
        val events = runCatching { manager?.queryEvents(start, end) }.getOrNull()
            ?: return IosUsageSummary(emptyList(), 0L, bucketStarts, buckets)
        val counted = countedPackages(context)

        fun add(pkg: String, from: Long, to: Long) {
            val s = from.coerceAtLeast(start)
            val e = to.coerceAtMost(end)
            if (e <= s || pkg !in counted) return
            totals[pkg] = (totals[pkg] ?: 0L) + (e - s)
            for (i in bucketStarts.indices) {
                val bucketStart = bucketStarts[i]
                val bucketEnd = if (i + 1 < bucketStarts.size) bucketStarts[i + 1] else Long.MAX_VALUE
                val overlap = minOf(e, bucketEnd) - maxOf(s, bucketStart)
                if (overlap > 0) buckets[i] += overlap
            }
        }

        val event = UsageEvents.Event()
        var current: String? = null
        var currentStart = 0L
        var sawActivity = false
        while (events.hasNextEvent()) {
            if (!events.getNextEvent(event)) break
            val time = event.timeStamp
            when (event.eventType) {
                EVENT_RESUMED -> {
                    current?.let { add(it, currentStart, time) }
                    current = event.packageName
                    currentStart = time
                    sawActivity = true
                }
                EVENT_PAUSED -> {
                    val pkg = event.packageName
                    if (current == pkg) {
                        add(pkg, currentStart, time)
                        current = null
                    } else if (!sawActivity && current == null) {
                        // Already on screen when the period started.
                        add(pkg, start, time)
                    }
                    sawActivity = true
                }
                EVENT_SCREEN_NON_INTERACTIVE, EVENT_KEYGUARD_SHOWN, EVENT_DEVICE_SHUTDOWN -> {
                    current?.let { add(it, currentStart, time) }
                    current = null
                }
            }
        }
        current?.let { add(it, currentStart, end) }

        val apps = totals.entries
            .filter { it.value >= 1_000L }
            .sortedByDescending { it.value }
            .map { it.key to it.value }
        return IosUsageSummary(apps, apps.sumOf { it.second }, bucketStarts, buckets)
    }

    /** Apps with an icon, minus home apps (Orchard included). */
    private fun countedPackages(context: Context): Set<String> {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val withIcon = runCatching {
            launcherApps?.getActivityList(null, Process.myUserHandle())?.map { it.componentName.packageName }
        }.getOrNull().orEmpty().toHashSet()
        val home = runCatching {
            context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY,
            ).map { it.activityInfo.packageName }
        }.getOrNull().orEmpty()
        return withIcon - home.toSet() - context.packageName
    }
}

/** An app as shown in the usage and storage lists: its label and the launcher's (Orchard) icon. */
class IosAppLabelIcon(val packageName: String, val label: String, val icon: ImageBitmap?)

object IosAppInfo {
    private val cache = LruCache<String, IosAppLabelIcon>(160)

    /** Loads labels and icons through the launcher's icon cache (on the launcher's model thread). */
    suspend fun load(context: Context, packages: List<String>): Map<String, IosAppLabelIcon> =
        withContext(MODEL_EXECUTOR.asCoroutineDispatcher()) {
            val app = context.applicationContext
            packages.associateWith { loadBlocking(app, it) }
        }

    @WorkerThread
    private fun loadBlocking(context: Context, packageName: String): IosAppLabelIcon {
        cache.get(packageName)?.let { return it }
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val activity = runCatching {
            launcherApps?.getActivityList(packageName, Process.myUserHandle())?.firstOrNull()
        }.getOrNull()
        val entry = if (activity != null) {
            val app = runCatching { App(context, activity) }.getOrNull()
            val icon: Bitmap? = app?.icon
            IosAppLabelIcon(packageName, app?.label ?: activity.label.toString(), icon?.asImageBitmap())
        } else {
            val pm = context.packageManager
            val label = runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
            }.getOrDefault(packageName)
            IosAppLabelIcon(packageName, label, null)
        }
        cache.put(packageName, entry)
        return entry
    }
}
