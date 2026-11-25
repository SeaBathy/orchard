package app.lawnchair.ios.statusbar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.text.format.DateFormat
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * The values shown by the Orchard status bar: time, cellular signal, Wi-Fi and battery. Nothing
 * here needs a runtime (dangerous) permission. Listeners and receivers are only registered
 * between [start] and [stop], i.e. while the status bar is on screen.
 *
 * All callbacks arrive on the main thread; [onChanged] is called whenever a value changes.
 */
internal class IosStatusBarSignals(context: Context, private val onChanged: () -> Unit) {

    private val context: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    var timeText: String = ""
        private set

    /** 0..100 */
    var batteryLevel = 100
        private set

    /** Connected to power (charging or full), like the reference bolt. */
    var batteryCharging = false
        private set
    var powerSaveMode = false
        private set

    var airplaneMode = false
        private set

    /** Whether there's a SIM to show signal bars for. */
    var cellularVisible = false
        private set

    /** 0..4 filled bars. */
    var cellularLevel = 0
        private set

    /**
     * The mobile network's name (shown on the lock screen like the reference design), empty without a SIM, in
     * airplane mode or when unknown. Needs no permission.
     */
    var carrierName = ""
        private set

    var wifiConnected = false
        private set

    /** 1..3 filled Wi-Fi segments. */
    var wifiLevel = WIFI_LEVELS
        private set

    private var listening = false
    private val wifiNetworks = LinkedHashMap<Network, NetworkCapabilities?>()

    private val telephony: TelephonyManager? by lazy {
        if (this.context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) {
            this.context.getSystemService(TelephonyManager::class.java)
        } else {
            null
        }
    }
    private val connectivity: ConnectivityManager? by lazy {
        this.context.getSystemService(ConnectivityManager::class.java)
    }
    private val wifiManager: WifiManager? by lazy {
        this.context.getSystemService(WifiManager::class.java)
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> readBattery(intent)
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> readPowerSave()
                Intent.ACTION_AIRPLANE_MODE_CHANGED -> readCellular()
                else -> updateTime() // TIME_TICK, TIME_CHANGED (also sent for the 12/24h switch), TIMEZONE_CHANGED
            }
            onChanged()
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (!wifiNetworks.containsKey(network)) wifiNetworks[network] = null
            onWifiChanged()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            wifiNetworks[network] = capabilities
            onWifiChanged()
        }

        override fun onLost(network: Network) {
            wifiNetworks.remove(network)
            onWifiChanged()
        }
    }
    private var networkCallbackRegistered = false

    private var telephonyCallback: Any? = null

    fun start() {
        if (listening) return
        listening = true
        updateTime()
        readPowerSave()
        readCellular()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
        }
        // ACTION_BATTERY_CHANGED is sticky: the current battery state comes back right away.
        val sticky = runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.getOrNull()
        if (sticky != null && sticky.action == Intent.ACTION_BATTERY_CHANGED) {
            readBattery(sticky)
        } else {
            readBatteryFallback()
        }
        startCellular()
        startWifi()
        onChanged()
    }

    fun stop() {
        if (!listening) return
        listening = false
        runCatching { context.unregisterReceiver(receiver) }
        stopCellular()
        stopWifi()
    }

    // region Time

    private fun updateTime() {
        timeText = runCatching {
            SimpleDateFormat(timePattern(), Locale.getDefault()).format(Date())
        }.getOrDefault(timeText)
    }

    /** Like the reference design: hours and minutes only, never AM/PM, following the 12/24-hour setting. */
    private fun timePattern(): String {
        val locale = Locale.getDefault()
        return if (DateFormat.is24HourFormat(context)) {
            DateFormat.getBestDateTimePattern(locale, "Hm")
        } else {
            stripDayPeriod(DateFormat.getBestDateTimePattern(locale, "hm"))
        }
    }

    private fun stripDayPeriod(pattern: String): String {
        val out = StringBuilder(pattern.length)
        var quoted = false
        for (c in pattern) {
            if (c == '\'') quoted = !quoted
            if (!quoted && (c == 'a' || c == 'b' || c == 'B')) continue
            out.append(c)
        }
        return out.toString().trim { it.isWhitespace() || it == ' ' || it == ' ' }
            .ifEmpty { "h:mm" }
    }

    // endregion

    // region Battery

    private fun readBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level >= 0 && scale > 0) {
            batteryLevel = (level * 100f / scale).roundToInt().coerceIn(0, 100)
        }
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        batteryCharging = plugged || status == BatteryManager.BATTERY_STATUS_CHARGING
    }

    private fun readBatteryFallback() {
        val manager = context.getSystemService(BatteryManager::class.java) ?: return
        val capacity = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (capacity in 0..100) batteryLevel = capacity
        batteryCharging = manager.isCharging
    }

    private fun readPowerSave() {
        powerSaveMode = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    }

    // endregion

    // region Cellular

    private fun readCellular() {
        airplaneMode = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        }.getOrDefault(false)
        val tm = telephony
        cellularVisible = tm != null && runCatching {
            tm.simState == TelephonyManager.SIM_STATE_READY
        }.getOrDefault(false)
        if (cellularVisible && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // No permission needed; may be stale or null until the listener reports.
            runCatching { tm?.signalStrength?.level }.getOrNull()?.let { cellularLevel = it.coerceIn(0, 4) }
        }
        carrierName = if (cellularVisible && !airplaneMode && tm != null) {
            runCatching {
                tm.networkOperatorName?.trim().orEmpty().ifEmpty { tm.simOperatorName?.trim().orEmpty() }
            }.getOrDefault("")
        } else {
            ""
        }
    }

    private fun onSignalStrength(signalStrength: SignalStrength?) {
        if (signalStrength == null) return
        // The SIM may have become ready since start().
        readCellular()
        cellularLevel = signalStrength.level.coerceIn(0, 4)
        onChanged()
    }

    @Suppress("DEPRECATION")
    private fun startCellular() {
        val tm = telephony ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val callback = SignalCallback()
                tm.registerTelephonyCallback(context.mainExecutor, callback)
                telephonyCallback = callback
            } else {
                val listener = createPhoneStateListener()
                tm.listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
                telephonyCallback = listener
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun stopCellular() {
        val tm = telephony ?: return
        val callback = telephonyCallback ?: return
        telephonyCallback = null
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && callback is TelephonyCallback) {
                tm.unregisterTelephonyCallback(callback)
            } else if (callback is PhoneStateListener) {
                tm.listen(callback, PhoneStateListener.LISTEN_NONE)
            }
        }
    }

    // Created on the main thread, so its callbacks arrive there.
    @Suppress("DEPRECATION")
    private fun createPhoneStateListener() = object : PhoneStateListener() {
        @Deprecated("Deprecated in Java")
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
            onSignalStrength(signalStrength)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private inner class SignalCallback :
        TelephonyCallback(),
        TelephonyCallback.SignalStrengthsListener {
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
            onSignalStrength(signalStrength)
        }
    }

    // endregion

    // region Wi-Fi

    private fun startWifi() {
        val cm = connectivity ?: return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        networkCallbackRegistered = runCatching {
            cm.registerNetworkCallback(request, networkCallback, mainHandler)
        }.isSuccess
    }

    private fun stopWifi() {
        if (networkCallbackRegistered) {
            runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
        }
        wifiNetworks.clear()
    }

    private fun onWifiChanged() {
        if (!listening) return
        wifiConnected = wifiNetworks.isNotEmpty()
        if (wifiConnected) wifiLevel = computeWifiLevel(wifiNetworks.values.firstOrNull { it != null })
        onChanged()
    }

    @Suppress("DEPRECATION")
    private fun computeWifiLevel(capabilities: NetworkCapabilities?): Int {
        var rssi = Int.MIN_VALUE
        if (capabilities != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            rssi = capabilities.signalStrength
        }
        if (rssi == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED || rssi == Int.MIN_VALUE) {
            // The RSSI isn't location-protected (unlike the SSID); ACCESS_WIFI_STATE is enough.
            rssi = runCatching { wifiManager?.connectionInfo?.rssi }.getOrNull() ?: Int.MIN_VALUE
        }
        // Unknown (or the "no RSSI" marker): show full bars while connected.
        if (rssi == Int.MIN_VALUE || rssi <= INVALID_RSSI) return WIFI_LEVELS
        val manager = wifiManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && manager != null) {
            val max = manager.maxSignalLevel
            if (max <= 0) {
                WIFI_LEVELS
            } else {
                ceil(manager.calculateSignalLevel(rssi) * WIFI_LEVELS / max.toFloat()).toInt()
                    .coerceIn(1, WIFI_LEVELS)
            }
        } else {
            WifiManager.calculateSignalLevel(rssi, WIFI_LEVELS + 1).coerceIn(1, WIFI_LEVELS)
        }
    }

    // endregion

    companion object {
        const val WIFI_LEVELS = 3

        // WifiInfo.INVALID_RSSI
        private const val INVALID_RSSI = -127
    }
}
