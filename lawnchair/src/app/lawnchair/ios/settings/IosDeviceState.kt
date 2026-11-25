package app.lawnchair.ios.settings

import android.app.NotificationManager
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.database.ContentObserver
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.net.Inet4Address
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * What Orchard's own Settings pages read and change. What a normal (non-system) app may do on
 * Android 13-17, which these pages are designed around:
 *
 * - Settings.System "public" settings (Settings.System.PUBLIC_SETTINGS) are writable once the user
 *   allows "Modify system settings" (WRITE_SETTINGS, Settings.System.canWrite): screen brightness
 *   and its mode, screen timeout, font scale, ringtones (RingtoneManager.setActualDefaultRingtoneUri),
 *   haptic feedback, touch sounds, dial pad tones, vibrate when ringing, 12/24-hour time. Anything
 *   else in Settings.System / Secure / Global throws for apps targeting API 23+.
 * - AudioManager: stream volumes and ringer mode normal <-> vibrate need nothing; silent (and any
 *   change that toggles Do Not Disturb) needs notification policy access.
 * - NotificationManager.setInterruptionFilter needs notification policy access. From Android 15 an
 *   app targeting 35 only switches its own "implicit" mode, so Do Not Disturb turned on by the
 *   user or a schedule can't be turned off by an app.
 * - Bluetooth: since Android 13 (API 33) apps can't switch Bluetooth (BluetoothAdapter.enable /
 *   disable return false); BluetoothAdapter.ACTION_REQUEST_ENABLE shows a small system dialog.
 *   Bonded devices and their names need the BLUETOOTH_CONNECT runtime permission (API 31+).
 * - Wi-Fi: since Android 10 apps can't switch Wi-Fi or join networks; Settings.Panel.ACTION_WIFI
 *   shows a bottom sheet. The connected network's name needs precise location (never asked).
 * - Dark theme, Bold Text, display size, airplane mode, mobile data, Battery Saver and the time
 *   zone are system-only: those rows show the state and open the matching system screen.
 * - UsageStatsManager / StorageStatsManager details need usage access (PACKAGE_USAGE_STATS app op);
 *   total and free storage don't.
 * - BatteryManager and the sticky ACTION_BATTERY_CHANGED broadcast are free to read.
 * - WallpaperManager.setStream needs SET_WALLPAPER (a normal permission).
 */

private const val TAG = "IosDeviceState"

/** Settings.System values Orchard may change once "Modify system settings" is allowed. */
object IosSystemSettings {

    fun canWrite(context: Context): Boolean = runCatching { Settings.System.canWrite(context) }.getOrDefault(false)

    fun getInt(context: Context, name: String, default: Int): Int =
        runCatching { Settings.System.getInt(context.contentResolver, name, default) }.getOrDefault(default)

    fun getFloat(context: Context, name: String, default: Float): Float =
        runCatching { Settings.System.getFloat(context.contentResolver, name, default) }.getOrDefault(default)

    fun getString(context: Context, name: String): String? =
        runCatching { Settings.System.getString(context.contentResolver, name) }.getOrNull()

    /** False when not allowed (no grant, or not a public setting on this Android version). */
    fun putInt(context: Context, name: String, value: Int): Boolean {
        if (!canWrite(context)) return false
        return runCatching { Settings.System.putInt(context.contentResolver, name, value) }
            .onFailure { Log.w(TAG, "Can't write $name", it) }
            .getOrDefault(false)
    }

    fun putFloat(context: Context, name: String, value: Float): Boolean {
        if (!canWrite(context)) return false
        return runCatching { Settings.System.putFloat(context.contentResolver, name, value) }
            .onFailure { Log.w(TAG, "Can't write $name", it) }
            .getOrDefault(false)
    }

    fun putString(context: Context, name: String, value: String?): Boolean {
        if (!canWrite(context)) return false
        return runCatching { Settings.System.putString(context.contentResolver, name, value) }
            .onFailure { Log.w(TAG, "Can't write $name", it) }
            .getOrDefault(false)
    }
}

/**
 * Screen brightness. Stored 0..255; mapped through the same gamma curve as Control Center's
 * slider (app.lawnchair.ios.ControlCenterActions) so both sliders agree and feel even.
 */
object IosBrightness {
    fun sliderValue(context: Context): Float {
        val raw = IosSystemSettings.getInt(context, Settings.System.SCREEN_BRIGHTNESS, 128)
        return (raw / 255f).coerceIn(0f, 1f).pow(1 / 2.2f)
    }

    fun isAuto(context: Context): Boolean = IosSystemSettings.getInt(
        context,
        Settings.System.SCREEN_BRIGHTNESS_MODE,
        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
    ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC

    fun setSliderValue(context: Context, value: Float): Boolean {
        val raw = (value.coerceIn(0f, 1f).pow(2.2f) * 255).roundToInt().coerceIn(1, 255)
        // Slider drags report many values per step: skip writes that change nothing.
        if (IosSystemSettings.getInt(context, Settings.System.SCREEN_BRIGHTNESS, -1) == raw) return true
        return IosSystemSettings.putInt(context, Settings.System.SCREEN_BRIGHTNESS, raw)
    }

    fun setAuto(context: Context, auto: Boolean): Boolean = IosSystemSettings.putInt(
        context,
        Settings.System.SCREEN_BRIGHTNESS_MODE,
        if (auto) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
    )
}

/** Display & Brightness. */
data class IosDisplayState(
    val canWrite: Boolean,
    val brightness: Float,
    val autoBrightness: Boolean,
    val screenOffTimeoutMs: Int,
    val fontScale: Float,
    /** UiModeManager.MODE_NIGHT_*; AUTO and CUSTOM (scheduled) both show as "Automatic". */
    val nightMode: Int,
    val darkNow: Boolean,
    /** Null when Android doesn't say (before 12). */
    val boldText: Boolean?,
    /** Null when Android doesn't let apps read it. */
    val nightLight: Boolean?,
) {
    val automaticAppearance: Boolean
        get() = nightMode == UiModeManager.MODE_NIGHT_AUTO || nightMode == MODE_NIGHT_CUSTOM

    companion object {
        private const val MODE_NIGHT_CUSTOM = 3
        private const val SECURE_NIGHT_DISPLAY_ACTIVATED = "night_display_activated"

        /** Never: the largest value PowerManager accepts (it caps at the device admin limit). */
        const val TIMEOUT_NEVER = Int.MAX_VALUE

        fun read(context: Context): IosDisplayState {
            val resolver = context.contentResolver
            val mode = runCatching { context.getSystemService(UiModeManager::class.java)?.nightMode }.getOrNull()
                ?: UiModeManager.MODE_NIGHT_NO
            return IosDisplayState(
                canWrite = IosSystemSettings.canWrite(context),
                brightness = IosBrightness.sliderValue(context),
                autoBrightness = IosBrightness.isAuto(context),
                screenOffTimeoutMs = IosSystemSettings.getInt(context, Settings.System.SCREEN_OFF_TIMEOUT, 30_000),
                fontScale = IosSystemSettings.getFloat(context, Settings.System.FONT_SCALE, 1f),
                nightMode = mode,
                darkNow = isSystemDark(context),
                boldText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { Settings.Secure.getInt(resolver, Settings.Secure.FONT_WEIGHT_ADJUSTMENT, 0) > 0 }
                        .getOrNull()
                } else {
                    null
                },
                nightLight = runCatching { Settings.Secure.getInt(resolver, SECURE_NIGHT_DISPLAY_ACTIVATED) == 1 }
                    .getOrNull(),
            )
        }

        fun isSystemDark(context: Context): Boolean {
            val mask = Configuration.UI_MODE_NIGHT_MASK
            return when (Resources.getSystem().configuration.uiMode and mask) {
                Configuration.UI_MODE_NIGHT_YES -> true
                Configuration.UI_MODE_NIGHT_NO -> false
                else -> (context.resources.configuration.uiMode and mask) == Configuration.UI_MODE_NIGHT_YES
            }
        }

        /**
         * Text sizes offered (Settings.System.FONT_SCALE, a public setting). Android 14 added
         * non-linear scaling up to 200%.
         */
        val fontScales: List<Float>
            get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)
            } else {
                listOf(0.85f, 1f, 1.15f, 1.3f)
            }
    }
}

/** One audio stream's volume. */
data class IosVolume(val stream: Int, val level: Int, val min: Int, val max: Int) {
    val fraction: Float
        get() = if (max > min) ((level - min).toFloat() / (max - min)).coerceIn(0f, 1f) else 0f

    fun levelFor(fraction: Float): Int = (min + fraction.coerceIn(0f, 1f) * (max - min)).roundToInt().coerceIn(min, max)
}

/** Sounds & Haptics. */
data class IosSoundState(
    val ring: IosVolume?,
    val media: IosVolume?,
    val alarm: IosVolume?,
    val ringerMode: Int,
    val vibrateWhenRinging: Boolean,
    val hapticFeedback: Boolean,
    val touchSounds: Boolean,
    val dialPadTones: Boolean,
    val canWrite: Boolean,
    val dndAccess: Boolean,
    val volumeFixed: Boolean,
) {
    val silent: Boolean get() = ringerMode != AudioManager.RINGER_MODE_NORMAL

    companion object {
        fun read(context: Context): IosSoundState {
            val audio = context.getSystemService(AudioManager::class.java)
            fun volume(stream: Int, minimum: Int = 0): IosVolume? = runCatching {
                val manager = audio ?: return@runCatching null
                val max = manager.getStreamMaxVolume(stream)
                val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) manager.getStreamMinVolume(stream) else 0
                IosVolume(stream, manager.getStreamVolume(stream), maxOf(min, minimum).coerceAtMost(max), max)
            }.getOrNull()
            return IosSoundState(
                // The ring slider never goes to 0: that would switch to vibrate (Silent Mode has its switch).
                ring = volume(AudioManager.STREAM_RING, minimum = 1),
                media = volume(AudioManager.STREAM_MUSIC),
                alarm = volume(AudioManager.STREAM_ALARM),
                ringerMode = runCatching { audio?.ringerMode }.getOrNull() ?: AudioManager.RINGER_MODE_NORMAL,
                vibrateWhenRinging = IosSystemSettings.getInt(context, Settings.System.VIBRATE_WHEN_RINGING, 0) != 0,
                hapticFeedback = IosSystemSettings.getInt(context, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0,
                touchSounds = IosSystemSettings.getInt(context, Settings.System.SOUND_EFFECTS_ENABLED, 1) != 0,
                dialPadTones = IosSystemSettings.getInt(context, Settings.System.DTMF_TONE_WHEN_DIALING, 1) != 0,
                canWrite = IosSystemSettings.canWrite(context),
                dndAccess = IosFocus.hasAccess(context),
                volumeFixed = runCatching { audio?.isVolumeFixed == true }.getOrDefault(false),
            )
        }

        /** Sets a stream's volume; false if Android refused (e.g. it would change Do Not Disturb). */
        fun setVolume(context: Context, stream: Int, level: Int): Boolean = runCatching {
            context.getSystemService(AudioManager::class.java)?.setStreamVolume(stream, level, 0)
            true
        }.onFailure { Log.w(TAG, "Can't set volume of stream $stream", it) }.getOrDefault(false)

        /**
         * The reference Silent Mode: ringer vibrate (or fully silent when [haptics] is off and Do Not Disturb
         * access is granted) or back to normal. Returns false if Android refused.
         */
        fun setSilent(context: Context, silent: Boolean, haptics: Boolean): Boolean {
            val audio = context.getSystemService(AudioManager::class.java) ?: return false
            val target = when {
                !silent -> AudioManager.RINGER_MODE_NORMAL
                !haptics && IosFocus.hasAccess(context) -> AudioManager.RINGER_MODE_SILENT
                else -> AudioManager.RINGER_MODE_VIBRATE
            }
            return runCatching {
                audio.ringerMode = target
                true
            }.onFailure { Log.w(TAG, "Can't set the ringer mode", it) }.getOrDefault(false)
        }
    }
}

/** Battery, from the sticky ACTION_BATTERY_CHANGED broadcast and BatteryManager. */
data class IosBatteryState(
    val level: Int,
    val status: Int,
    val plugged: Int,
    val health: Int,
    val temperatureTenthsC: Int,
    val voltageMv: Int,
    val technology: String?,
    /** Android 14+, -1 when unknown. */
    val cycleCount: Int,
    /** Milliseconds until full, -1 when unknown or not charging. */
    val chargeTimeRemainingMs: Long,
    val powerSave: Boolean,
) {
    val charging: Boolean get() = status == BatteryManager.BATTERY_STATUS_CHARGING
    val full: Boolean get() = status == BatteryManager.BATTERY_STATUS_FULL || (plugged != 0 && level >= 100)

    companion object {
        fun read(context: Context): IosBatteryState {
            val sticky = runCatching {
                context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            }.getOrNull()
            val manager = context.getSystemService(BatteryManager::class.java)
            val levelRaw = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.takeIf { it > 0 } ?: 100
            val level = if (levelRaw >= 0) {
                (levelRaw * 100f / scale).roundToInt()
            } else {
                runCatching { manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrNull() ?: 0
            }
            val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
                ?: BatteryManager.BATTERY_STATUS_UNKNOWN
            val chargeTime = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                status == BatteryManager.BATTERY_STATUS_CHARGING
            ) {
                runCatching { manager?.computeChargeTimeRemaining() }.getOrNull() ?: -1L
            } else {
                -1L
            }
            return IosBatteryState(
                level = level.coerceIn(0, 100),
                status = status,
                plugged = sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0,
                health = sticky?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
                    ?: BatteryManager.BATTERY_HEALTH_UNKNOWN,
                temperatureTenthsC = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE,
                voltageMv = sticky?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1,
                technology = sticky?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY)?.takeIf { it.isNotBlank() },
                cycleCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    sticky?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1) ?: -1
                } else {
                    -1
                },
                chargeTimeRemainingMs = chargeTime,
                powerSave = runCatching { context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true }
                    .getOrDefault(false),
            )
        }
    }
}

/** Wi-Fi as far as Android shows it without location access. */
data class IosWifiState(
    val supported: Boolean,
    val enabled: Boolean,
    val connected: Boolean,
    /** Only known when Android reveals it (precise location, which Orchard never asks for). */
    val name: String?,
    /** 0..4, -1 when not connected. */
    val signalLevel: Int,
    val frequencyMhz: Int,
    val linkSpeedMbps: Int,
    val ipAddress: String?,
    val router: String?,
    val dns: List<String>,
) {
    companion object {
        private const val UNKNOWN_SSID = "<unknown ssid>"

        @Suppress("DEPRECATION")
        fun read(context: Context): IosWifiState {
            val pm = context.packageManager
            if (!pm.hasSystemFeature(PackageManager.FEATURE_WIFI)) {
                return IosWifiState(false, false, false, null, -1, 0, 0, null, null, emptyList())
            }
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val enabled = runCatching {
                wifi?.wifiState == WifiManager.WIFI_STATE_ENABLED || wifi?.wifiState == WifiManager.WIFI_STATE_ENABLING
            }.getOrDefault(false)
            val network = runCatching {
                cm?.allNetworks?.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
            }.getOrNull()
            val connected = enabled && network != null
            val info = if (connected) runCatching { wifi?.connectionInfo }.getOrNull() else null
            val rssi = info?.rssi ?: Int.MIN_VALUE
            val level = when {
                !connected || rssi == Int.MIN_VALUE -> -1
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> runCatching {
                    val max = wifi!!.maxSignalLevel.coerceAtLeast(1)
                    (wifi.calculateSignalLevel(rssi) * 4f / max).roundToInt()
                }.getOrDefault(-1)
                else -> WifiManager.calculateSignalLevel(rssi, 5)
            }
            val link = if (connected) runCatching { cm?.getLinkProperties(network) }.getOrNull() else null
            return IosWifiState(
                supported = true,
                enabled = enabled,
                connected = connected,
                name = info?.ssid?.removeSurrounding("\"")?.takeIf { it.isNotBlank() && it != UNKNOWN_SSID && it != "0x" },
                signalLevel = level.coerceIn(-1, 4),
                frequencyMhz = info?.frequency ?: 0,
                linkSpeedMbps = info?.linkSpeed ?: 0,
                ipAddress = link?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress
                    ?: link?.linkAddresses?.firstOrNull()?.address?.hostAddress,
                router = link?.routes?.firstOrNull { it.isDefaultRoute && it.gateway != null }?.gateway?.hostAddress,
                dns = link?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty(),
            )
        }

        val actions = listOf(
            WifiManager.WIFI_STATE_CHANGED_ACTION,
            WifiManager.NETWORK_STATE_CHANGED_ACTION,
            WifiManager.RSSI_CHANGED_ACTION,
            @Suppress("DEPRECATION") ConnectivityManager.CONNECTIVITY_ACTION,
        )
    }
}

/** Do Not Disturb as Focus. */
data class IosFocusState(
    val access: Boolean,
    val on: Boolean,
    /** When Orchard turns it off again, 0 = until turned off. */
    val endsAt: Long,
) {
    companion object {
        fun read(context: Context): IosFocusState {
            val on = IosFocus.isOn(context)
            return IosFocusState(
                access = IosFocus.hasAccess(context),
                on = on,
                endsAt = if (on) IosFocus.scheduledEnd(context) else 0L,
            )
        }

        val actions = listOf(
            NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED,
            NotificationManager.ACTION_NOTIFICATION_POLICY_ACCESS_GRANTED_CHANGED,
        )
    }
}

/** Settings.System as a whole: observing it catches brightness, timeout, font scale, volumes. */
val systemSettingsUri: Uri get() = Settings.System.CONTENT_URI

/**
 * A value read from the system, re-read whenever the screen resumes, whenever one of [uris]
 * (observed with descendants) changes and whenever one of the broadcast [actions] arrives, until
 * the screen pauses.
 */
@Composable
fun <T> rememberLiveSystemState(
    uris: List<Uri> = emptyList(),
    actions: List<String> = emptyList(),
    read: (Context) -> T,
): T {
    val context = LocalContext.current
    val currentRead by rememberUpdatedState(read)
    var value by remember { mutableStateOf(read(context)) }
    LifecycleResumeEffect(Unit) {
        value = currentRead(context)
        val handler = Handler(Looper.getMainLooper())
        val refresh = Runnable { value = currentRead(context) }
        val resolver = context.contentResolver
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                handler.removeCallbacks(refresh)
                handler.post(refresh)
            }
        }
        uris.forEach { uri -> runCatching { resolver.registerContentObserver(uri, true, observer) } }
        val receiver = if (actions.isEmpty()) {
            null
        } else {
            object : BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: Intent?) {
                    handler.removeCallbacks(refresh)
                    handler.post(refresh)
                }
            }
        }
        if (receiver != null) {
            val filter = IntentFilter().apply { actions.forEach { addAction(it) } }
            runCatching { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
        }
        onPauseOrDispose {
            handler.removeCallbacks(refresh)
            runCatching { resolver.unregisterContentObserver(observer) }
            if (receiver != null) runCatching { context.unregisterReceiver(receiver) }
        }
    }
    return value
}

@Composable
fun rememberDisplayState(): IosDisplayState = rememberLiveSystemState(
    uris = listOf(systemSettingsUri),
    actions = listOf(Intent.ACTION_CONFIGURATION_CHANGED),
    read = { IosDisplayState.read(it) },
)

@Composable
fun rememberSoundState(): IosSoundState = rememberLiveSystemState(
    uris = listOf(systemSettingsUri),
    actions = listOf(
        AudioManager.RINGER_MODE_CHANGED_ACTION,
        ACTION_VOLUME_CHANGED,
        NotificationManager.ACTION_NOTIFICATION_POLICY_ACCESS_GRANTED_CHANGED,
    ),
    read = { IosSoundState.read(it) },
)

@Composable
fun rememberBatteryState(): IosBatteryState = rememberLiveSystemState(
    actions = listOf(Intent.ACTION_BATTERY_CHANGED, PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
    read = { IosBatteryState.read(it) },
)

@Composable
fun rememberWifiState(): IosWifiState = rememberLiveSystemState(
    uris = listOf(Settings.Global.getUriFor(SETTING_WIFI_ON)),
    actions = IosWifiState.actions,
    read = { IosWifiState.read(it) },
)

@Composable
fun rememberFocusState(): IosFocusState = rememberLiveSystemState(
    actions = IosFocusState.actions,
    read = { IosFocusState.read(it) },
)

/** Sent by AudioService whenever a stream volume changes (not in the public SDK). */
private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
private const val SETTING_WIFI_ON = "wifi_on"
