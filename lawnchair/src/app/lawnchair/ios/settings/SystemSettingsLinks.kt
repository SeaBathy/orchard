package app.lawnchair.ios.settings

import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import com.android.launcher3.R
import com.android.launcher3.notification.NotificationListener
import com.android.launcher3.util.Executors
import kotlin.math.roundToInt

/**
 * The system settings screens the Orchard Settings hub links to. Android's own Settings app
 * does the actual work, so everything the hub shows really works; the hub only deep-links.
 *
 * Each link has a list of candidate intents (see [candidates]) tried in order. Only candidates
 * that resolve to an activity the launcher may start are kept; a link with none left is hidden.
 */
enum class SystemLink {
    AIRPLANE_MODE,
    WIFI,
    BLUETOOTH,
    MOBILE_DATA,
    HOTSPOT,
    NOTIFICATIONS,
    SOUNDS,
    FOCUS,
    SCREEN_TIME,
    DEVICE_INFO,
    DISPLAY,
    ACCESSIBILITY,
    WALLPAPER,
    BATTERY,
    PRIVACY,
    ACCOUNTS,
    GOOGLE,
    APPS,
    SOFTWARE_UPDATE,
    STORAGE,
    DATE_TIME,
    KEYBOARD,
    LANGUAGE,
    DEFAULT_APPS,
    DEVELOPER_OPTIONS,
    WRITE_SETTINGS_ACCESS,
    DND_ACCESS,
    NOTIFICATION_LISTENER_ACCESS,
    HOME_APP,
    ALL_SETTINGS,

    // Used by Orchard's own Settings pages (app.lawnchair.ui.preferences.destinations).
    /** The Internet bottom sheet (Wi-Fi, mobile data; turns Airplane Mode off). */
    INTERNET_PANEL,
    /** The full Wi-Fi screen (the hub's Wi-Fi row uses the panel). */
    WIFI_SETTINGS,
    DARK_THEME,
    TEXT_READING,
    NIGHT_LIGHT,
    BATTERY_SAVER,
    BATTERY_USAGE,
    USAGE_ACCESS,
    BLUETOOTH_PAIRING,
    /** Digital Wellbeing only (app limits, bedtime); hidden when it isn't installed. */
    WELLBEING,
    /** Orchard's own App Info (permissions denied for good are turned on there). */
    APP_DETAILS,
}

private const val WELLBEING_PACKAGE = "com.google.android.apps.wellbeing"
private const val SAMSUNG_WELLBEING_PACKAGE = "com.samsung.android.forest"
private const val GMS_PACKAGE = "com.google.android.gms"

private const val ACTION_DATA_USAGE_SETTINGS = "android.settings.DATA_USAGE_SETTINGS"
private const val ACTION_NOTIFICATION_SETTINGS = "android.settings.NOTIFICATION_SETTINGS"
private const val ACTION_ALL_APPS_NOTIFICATION_SETTINGS = "android.settings.ALL_APPS_NOTIFICATION_SETTINGS"
private const val ACTION_ZEN_MODE_SETTINGS = "android.settings.ZEN_MODE_SETTINGS"
private const val ACTION_TETHER_SETTINGS = "android.settings.TETHER_SETTINGS"
private const val ACTION_SYSTEM_UPDATE_SETTINGS = "android.settings.SYSTEM_UPDATE_SETTINGS"
private const val ACTION_DARK_THEME_SETTINGS = "android.settings.DARK_THEME_SETTINGS"
private const val ACTION_TEXT_READING_SETTINGS = "android.settings.TEXT_READING_SETTINGS"
private const val ACTION_BLUETOOTH_PAIRING_SETTINGS = "android.settings.BLUETOOTH_PAIRING_SETTINGS"

/** Candidate intents for this link, best first. */
private fun SystemLink.candidates(context: Context, settingsPackage: String?): List<Intent> = when (this) {
    SystemLink.AIRPLANE_MODE -> listOf(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS))

    SystemLink.WIFI -> buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(Intent(Settings.Panel.ACTION_WIFI))
        add(Intent(Settings.ACTION_WIFI_SETTINGS))
    }

    SystemLink.BLUETOOTH -> listOf(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))

    // Apps can't switch mobile data: the Internet panel (a bottom sheet with the switch) first.
    SystemLink.MOBILE_DATA -> buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
        add(Intent(ACTION_DATA_USAGE_SETTINGS))
        add(Intent(Settings.ACTION_DATA_ROAMING_SETTINGS))
    }

    SystemLink.HOTSPOT -> buildList {
        if (settingsPackage != null) {
            add(Intent().setClassName(settingsPackage, "com.android.settings.TetherSettings"))
            add(Intent().setClassName(settingsPackage, "com.android.settings.Settings\$TetherSettingsActivity"))
        }
        add(Intent(ACTION_TETHER_SETTINGS))
        add(Intent(Settings.ACTION_WIRELESS_SETTINGS))
    }

    SystemLink.NOTIFICATIONS -> listOf(
        Intent(ACTION_NOTIFICATION_SETTINGS),
        Intent(ACTION_ALL_APPS_NOTIFICATION_SETTINGS),
        settingsHome(settingsPackage),
    )

    SystemLink.SOUNDS -> listOf(Intent(Settings.ACTION_SOUND_SETTINGS))

    SystemLink.FOCUS -> listOf(
        Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS),
        Intent(ACTION_ZEN_MODE_SETTINGS),
    )

    SystemLink.SCREEN_TIME -> buildList {
        val pm = context.packageManager
        pm.getLaunchIntentForPackage(WELLBEING_PACKAGE)?.let { add(it) }
        add(Intent().setClassName(WELLBEING_PACKAGE, "$WELLBEING_PACKAGE.settings.TopLevelSettingsActivity"))
        pm.getLaunchIntentForPackage(SAMSUNG_WELLBEING_PACKAGE)?.let { add(it) }
        add(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
    }

    SystemLink.DEVICE_INFO -> listOf(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))

    SystemLink.DISPLAY -> listOf(Intent(Settings.ACTION_DISPLAY_SETTINGS))

    SystemLink.ACCESSIBILITY -> listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    SystemLink.WALLPAPER -> {
        val pick = Intent(Intent.ACTION_SET_WALLPAPER)
        val handlers = runCatching {
            context.packageManager.queryIntentActivities(pick, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrDefault(emptyList())
        when {
            handlers.isEmpty() -> emptyList()
            // A single wallpaper app: open it directly instead of a one-item chooser.
            handlers.size == 1 -> listOf(pick)
            else -> listOf(Intent.createChooser(pick, context.getString(R.string.ios_hub_wallpaper_chooser)), pick)
        }
    }

    SystemLink.BATTERY -> listOf(
        Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
        Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS),
    )

    SystemLink.PRIVACY -> listOf(
        Intent(Settings.ACTION_PRIVACY_SETTINGS),
        Intent(Settings.ACTION_SECURITY_SETTINGS),
    )

    SystemLink.ACCOUNTS -> listOf(Intent(Settings.ACTION_SYNC_SETTINGS))

    SystemLink.GOOGLE -> listOf(
        Intent().setClassName(GMS_PACKAGE, "$GMS_PACKAGE.app.settings.GoogleSettingsLink"),
        Intent().setClassName(GMS_PACKAGE, "$GMS_PACKAGE.app.settings.GoogleSettingsIALink"),
    )

    SystemLink.APPS -> listOf(
        Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
        Intent(Settings.ACTION_APPLICATION_SETTINGS),
    )

    SystemLink.SOFTWARE_UPDATE -> listOf(Intent(ACTION_SYSTEM_UPDATE_SETTINGS))

    SystemLink.STORAGE -> listOf(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))

    SystemLink.DATE_TIME -> listOf(Intent(Settings.ACTION_DATE_SETTINGS))

    SystemLink.KEYBOARD -> listOf(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))

    SystemLink.LANGUAGE -> listOf(Intent(Settings.ACTION_LOCALE_SETTINGS))

    SystemLink.DEFAULT_APPS -> listOf(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))

    SystemLink.DEVELOPER_OPTIONS -> listOf(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))

    SystemLink.WRITE_SETTINGS_ACCESS -> listOf(
        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")),
        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS),
    )

    SystemLink.DND_ACCESS -> listOf(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))

    SystemLink.NOTIFICATION_LISTENER_ACCESS -> buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            add(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(context, NotificationListener::class.java).flattenToString(),
                ),
            )
        }
        add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    SystemLink.HOME_APP -> listOf(Intent(Settings.ACTION_HOME_SETTINGS))

    SystemLink.ALL_SETTINGS -> buildList {
        // Explicitly targets the real Settings app. The hub itself never goes through the
        // launcher's icon-click redirect, so this can't loop back to the hub.
        add(settingsHome(settingsPackage))
        settingsPackage?.let { context.packageManager.getLaunchIntentForPackage(it) }?.let { add(it) }
    }

    SystemLink.INTERNET_PANEL -> buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
        add(Intent(Settings.ACTION_WIRELESS_SETTINGS))
    }

    SystemLink.WIFI_SETTINGS -> listOf(Intent(Settings.ACTION_WIFI_SETTINGS))

    SystemLink.DARK_THEME -> listOf(Intent(ACTION_DARK_THEME_SETTINGS), Intent(Settings.ACTION_DISPLAY_SETTINGS))

    // "Display size and text" (Android 13+): text size, Bold Text, display size.
    SystemLink.TEXT_READING -> listOf(Intent(ACTION_TEXT_READING_SETTINGS), Intent(Settings.ACTION_DISPLAY_SETTINGS))

    SystemLink.NIGHT_LIGHT -> listOf(Intent(Settings.ACTION_NIGHT_DISPLAY_SETTINGS), Intent(Settings.ACTION_DISPLAY_SETTINGS))

    SystemLink.BATTERY_SAVER -> listOf(
        Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS),
        Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
    )

    SystemLink.BATTERY_USAGE -> listOf(Intent(Intent.ACTION_POWER_USAGE_SUMMARY))

    SystemLink.USAGE_ACCESS -> listOf(
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${context.packageName}")),
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
    )

    SystemLink.BLUETOOTH_PAIRING -> listOf(
        Intent(ACTION_BLUETOOTH_PAIRING_SETTINGS),
        Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
    )

    SystemLink.WELLBEING -> buildList {
        val pm = context.packageManager
        pm.getLaunchIntentForPackage(WELLBEING_PACKAGE)?.let { add(it) }
        add(Intent().setClassName(WELLBEING_PACKAGE, "$WELLBEING_PACKAGE.settings.TopLevelSettingsActivity"))
        pm.getLaunchIntentForPackage(SAMSUNG_WELLBEING_PACKAGE)?.let { add(it) }
    }

    SystemLink.APP_DETAILS -> listOf(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
    )
}

private fun settingsHome(settingsPackage: String?) = Intent(Settings.ACTION_SETTINGS).apply {
    if (settingsPackage != null) setPackage(settingsPackage)
}

/**
 * The resolved [SystemLink]s: for each link, the intents that can actually be started on this
 * device, best first. Obtain one with [resolve] (does PackageManager queries, ~a few ms) or the
 * cached [cachedOrResolve].
 */
class SystemLinks private constructor(
    private val intents: Map<SystemLink, List<Intent>>,
    val settingsPackage: String?,
) {
    val resolvedAt: Long = SystemClock.elapsedRealtime()

    /** Changes whenever the set of usable intents changes. */
    val signature: String = intents.entries.joinToString(separator = "|") { (link, list) ->
        link.name + ":" + list.joinToString(separator = ",") { it.toUri(0) }
    }

    fun isAvailable(link: SystemLink): Boolean = !intents[link].isNullOrEmpty()

    /**
     * Starts the best candidate for [link], falling back to the next ones if a start fails.
     * Shows a toast and returns false if none could be started.
     */
    fun launch(context: Context, link: SystemLink): Boolean {
        for (intent in intents[link].orEmpty()) {
            try {
                context.startActivity(Intent(intent))
                return true
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "No activity for $intent", e)
            } catch (e: SecurityException) {
                Log.w(TAG, "Not allowed to start $intent", e)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not start $intent", e)
            }
        }
        Toast.makeText(context, R.string.ios_hub_not_available, Toast.LENGTH_SHORT).show()
        return false
    }

    /**
     * With "Press Android's Switches for Me" and Orchard's accessibility service on, Orchard
     * presses Android's own switch behind a short curtain (app.lawnchair.ios.system.OrchardToggles):
     * one tap. False when that is off or can't start; the caller then opens Android's screen.
     */
    private fun pressSwitch(context: Context, kind: app.lawnchair.ios.system.OrchardToggles.Kind, turnOn: Boolean): Boolean {
        val wanted = runCatching {
            app.lawnchair.preferences.PreferenceManager.getInstance(context).iosOneTapSwitches.get()
        }.getOrDefault(false)
        return wanted && app.lawnchair.ios.system.OrchardToggles.toggle(kind, turnOn) { }
    }

    /** Mobile Data: one tap where Orchard can press Android's switch, otherwise Android's sheet. */
    fun launchMobileData(context: Context): Boolean {
        val on = HubStatus.mobileDataOn(context)
        if (on != null && pressSwitch(context, app.lawnchair.ios.system.OrchardToggles.Kind.MOBILE_DATA, !on)) return true
        return launch(context, SystemLink.MOBILE_DATA)
    }

    /**
     * Airplane Mode: one tap where Orchard can press Android's switch. Otherwise Android 10 and
     * 11's Internet panel switches it both ways, Android 12+'s can only turn it off, and to turn
     * it on Android's airplane setting opens.
     */
    fun launchAirplaneMode(context: Context): Boolean {
        val on = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        }.getOrDefault(false)
        if (pressSwitch(context, app.lawnchair.ios.system.OrchardToggles.Kind.AIRPLANE, !on)) return true
        val panelSwitchesIt = on ||
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q || Build.VERSION.SDK_INT == Build.VERSION_CODES.R
        val link = when {
            panelSwitchesIt && isAvailable(SystemLink.INTERNET_PANEL) -> SystemLink.INTERNET_PANEL
            isAvailable(SystemLink.AIRPLANE_MODE) -> SystemLink.AIRPLANE_MODE
            else -> SystemLink.INTERNET_PANEL
        }
        return launch(context, link)
    }

    companion object {
        private const val TAG = "SystemLinks"

        @Volatile
        private var cached: SystemLinks? = null

        fun cachedOrResolve(context: Context): SystemLinks = cached ?: resolve(context)

        /** Resolves the links in the background (if not cached yet) so the hub opens instantly. */
        fun prewarm(context: Context) {
            if (cached != null) return
            val appContext = context.applicationContext
            Executors.THREAD_POOL_EXECUTOR.execute { runCatching { resolve(appContext) } }
        }

        fun resolve(context: Context): SystemLinks {
            val settingsPackage = SystemSettingsPackage.get(context)
            val map = SystemLink.entries.associateWith { link ->
                runCatching { link.candidates(context, settingsPackage) }
                    .getOrDefault(emptyList())
                    .mapNotNull { resolveCandidate(context, it, settingsPackage) }
            }
            return SystemLinks(map, settingsPackage).also { cached = it }
        }

        /**
         * Returns a launchable copy of [candidate] if it resolves to an exported activity whose
         * permission (if any) the launcher holds, null otherwise.
         */
        private fun resolveCandidate(context: Context, candidate: Intent, settingsPackage: String?): Intent? {
            val info = runCatching {
                context.packageManager.resolveActivity(candidate, PackageManager.MATCH_DEFAULT_ONLY)
            }.getOrNull() ?: return null
            val activity = info.activityInfo ?: return null
            if (!activity.exported && activity.packageName != context.packageName) return null
            val permission = activity.permission
            if (permission != null && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                return null
            }
            val launch = Intent(candidate).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (settingsPackage != null && activity.packageName == settingsPackage) {
                // Open Settings screens fresh, so Back always returns to the hub instead of to a
                // page that was left open in the Settings app earlier.
                launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            return launch
        }
    }
}

/** Finds the system Settings app (normally com.android.settings). */
object SystemSettingsPackage {
    private const val DEFAULT_SETTINGS_PACKAGE = "com.android.settings"
    private const val ANDROID_PACKAGE = "android"

    @Volatile
    private var cached: String? = null

    fun get(context: Context): String? {
        cached?.let { return it }
        val pm = context.packageManager
        val ownPackage = context.packageName
        val settingsIntent = Intent(Settings.ACTION_SETTINGS)
        fun String?.usable() = this != null && this != ANDROID_PACKAGE && this != ownPackage
        val resolved = runCatching {
            pm.resolveActivity(settingsIntent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.getOrNull()
        val pkg = resolved.takeIf { it.usable() }
            ?: runCatching {
                // Several apps claim ACTION_SETTINGS (resolveActivity returned the chooser):
                // prefer the system one.
                pm.queryIntentActivities(settingsIntent, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY)
                    .map { it.activityInfo.packageName }
                    .firstOrNull { it.usable() }
            }.getOrNull()
            ?: DEFAULT_SETTINGS_PACKAGE.takeIf { isInstalled(pm, it) }
        if (pkg != null) cached = pkg
        return pkg
    }

    /**
     * Whether [component] is the system Settings app's main launcher activity (what its home
     * screen / App Library icon starts).
     */
    fun isMainLauncherActivity(context: Context, component: ComponentName): Boolean {
        val pm = context.packageManager
        val launcherQuery = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(component.packageName)
        val launcherActivities = runCatching { pm.queryIntentActivities(launcherQuery, 0) }
            .getOrDefault(emptyList())
        val match = launcherActivities.firstOrNull {
            it.activityInfo.name == component.className || it.activityInfo.targetActivity == component.className
        } ?: return false
        if (launcherActivities.size == 1) return true
        // Several launcher entries (some OEMs): only redirect the main one, i.e. what the
        // Settings action or the package's launch intent opens.
        val mainActivity = runCatching { pm.getLaunchIntentForPackage(component.packageName)?.component?.className }
            .getOrNull()
        val settingsActivity = runCatching {
            pm.resolveActivity(settingsHome(component.packageName), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        }.getOrNull()
        val mainNames = setOfNotNull(mainActivity, settingsActivity?.name, settingsActivity?.targetActivity)
        val matchTarget: String? = match.activityInfo.targetActivity
        return component.className in mainNames ||
            match.activityInfo.name in mainNames ||
            (matchTarget != null && matchTarget in mainNames)
    }

    private fun isInstalled(pm: PackageManager, packageName: String): Boolean = try {
        pm.getPackageInfo(packageName, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }
}

/** Live states shown on the hub's rows. Null means "unknown / no such radio". */
data class HubStatus(
    val airplaneMode: Boolean = false,
    val wifi: Boolean? = null,
    val bluetooth: Boolean? = null,
    /** Wi-Fi is connected to a network. */
    val wifiConnected: Boolean = false,
    /** The Wi-Fi network's name, only when Android reveals it (needs precise location: never asked). */
    val wifiName: String? = null,
    /** Do Not Disturb is on. */
    val focus: Boolean = false,
    /** Battery level in percent, null if unknown. */
    val batteryLevel: Int? = null,
    /** Mobile data is switched on; null without a SIM radio or when Android won't say. */
    val mobileData: Boolean? = null,
) {
    companion object {
        private const val WIFI_ON = "wifi_on"
        private const val MOBILE_DATA = "mobile_data"

        fun mobileDataOn(context: Context): Boolean? {
            if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return null
            return runCatching {
                context.getSystemService(android.telephony.TelephonyManager::class.java)?.isDataEnabled
            }.getOrNull()
        }
        private const val UNKNOWN_SSID = "<unknown ssid>"

        /** Settings.Global entries whose changes should refresh the status. */
        val observedUris: List<Uri>
            get() = listOf(Settings.Global.AIRPLANE_MODE_ON, WIFI_ON, Settings.Global.BLUETOOTH_ON, MOBILE_DATA)
                .map { Settings.Global.getUriFor(it) }

        /** Broadcasts that should refresh the status (battery, Do Not Disturb, connectivity). */
        @Suppress("DEPRECATION")
        val observedActions: List<String>
            get() = listOf(
                Intent.ACTION_BATTERY_CHANGED,
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED,
                ConnectivityManager.CONNECTIVITY_ACTION,
                WifiManager.NETWORK_STATE_CHANGED_ACTION,
                Intent.ACTION_AIRPLANE_MODE_CHANGED,
            )

        @Suppress("DEPRECATION")
        fun read(context: Context): HubStatus {
            val resolver = context.contentResolver
            val pm = context.packageManager
            val airplane = runCatching {
                Settings.Global.getInt(resolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            }.getOrDefault(false)
            val wifiManager = runCatching { context.applicationContext.getSystemService(WifiManager::class.java) }.getOrNull()
            val wifi = if (!pm.hasSystemFeature(PackageManager.FEATURE_WIFI)) {
                null
            } else {
                runCatching {
                    wifiManager?.let {
                        it.wifiState == WifiManager.WIFI_STATE_ENABLED || it.wifiState == WifiManager.WIFI_STATE_ENABLING
                    }
                }.getOrNull()
            }
            val wifiConnected = wifi == true && runCatching {
                val cm = context.getSystemService(ConnectivityManager::class.java)
                cm?.allNetworks?.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
            }.getOrNull() == true
            val wifiName = if (wifiConnected) {
                runCatching { wifiManager?.connectionInfo?.ssid }.getOrNull()
                    ?.removeSurrounding("\"")
                    ?.takeIf { it.isNotBlank() && it != UNKNOWN_SSID && it != "0x" }
            } else {
                null
            }
            val bluetooth = if (!pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)) {
                null
            } else {
                runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled }.getOrNull()
                    ?: runCatching { Settings.Global.getInt(resolver, Settings.Global.BLUETOOTH_ON, 0) != 0 }.getOrNull()
            }
            val focus = runCatching {
                val filter = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
                filter != null && filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                    filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            }.getOrDefault(false)
            val battery = runCatching {
                val sticky = context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.takeIf { it > 0 } ?: 100
                if (level >= 0) (level * 100f / scale).roundToInt().coerceIn(0, 100) else null
            }.getOrNull()
            return HubStatus(
                airplaneMode = airplane,
                wifi = wifi,
                bluetooth = bluetooth,
                wifiConnected = wifiConnected,
                wifiName = wifiName,
                focus = focus,
                batteryLevel = battery,
                mobileData = mobileDataOn(context),
            )
        }
    }
}

/** What the user has allowed Control Center to do (see ControlCenterActions). */
data class ControlCenterAccess(
    val modifySystemSettings: Boolean = false,
    val doNotDisturb: Boolean = false,
    val notificationAccess: Boolean = false,
) {
    companion object {
        fun read(context: Context) = ControlCenterAccess(
            modifySystemSettings = runCatching { Settings.System.canWrite(context) }.getOrDefault(false),
            doNotDisturb = runCatching {
                context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
            }.getOrDefault(false),
            notificationAccess = runCatching {
                NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            }.getOrDefault(false),
        )
    }
}

/** The device as shown in the hub's header card. */
object DeviceIdentity {
    fun name(context: Context): String = runCatching {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: Build.MODEL

    fun isTablet(context: Context): Boolean = context.resources.configuration.smallestScreenWidthDp >= 600

    fun hasTelephony(context: Context): Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

    fun hasBluetooth(context: Context): Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)

    fun isDeveloperOptionsEnabled(context: Context): Boolean = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
    }.getOrDefault(false)
}
