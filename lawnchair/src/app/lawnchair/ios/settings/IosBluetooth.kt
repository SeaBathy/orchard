package app.lawnchair.ios.settings

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.lang.reflect.Method
import java.util.Locale

enum class IosBtKind { HEADPHONES, SPEAKER, CAR, WATCH, PHONE, COMPUTER, KEYBOARD, MOUSE, HEALTH, OTHER }

data class IosBtDevice(
    val address: String,
    val name: String,
    val kind: IosBtKind,
    val connected: Boolean,
)

data class IosBluetoothState(
    val supported: Boolean,
    val enabled: Boolean,
    /** Turning on or off right now. */
    val transitioning: Boolean,
    /** BLUETOOTH_CONNECT (Android 12+): needed for the device list and names. */
    val permission: Boolean,
    val devices: List<IosBtDevice>,
    val adapterName: String?,
)

/**
 * Bluetooth for Orchard's Settings page. Android 12 and lower let apps switch Bluetooth directly;
 * from Android 13 an app can only ask with a small system dialog
 * (BluetoothAdapter.ACTION_REQUEST_ENABLE, and the Settings app's REQUEST_DISABLE twin).
 * Connecting, disconnecting, pairing and forgetting devices are system-only.
 */
object IosBluetooth {
    private const val TAG = "IosBluetooth"

    /** Handled by the Settings app's Bluetooth permission dialog; not in the public SDK. */
    const val ACTION_REQUEST_DISABLE = "android.bluetooth.adapter.action.REQUEST_DISABLE"

    private const val PROFILE_HEADSET = 1
    private const val PROFILE_A2DP = 2
    private const val PROFILE_HID_HOST = 4
    private const val PROFILE_GATT = 7
    private const val PROFILE_HEARING_AID = 21
    private const val PROFILE_LE_AUDIO = 22
    internal val PROFILES = intArrayOf(PROFILE_A2DP, PROFILE_HEADSET, PROFILE_HEARING_AID, PROFILE_LE_AUDIO, PROFILE_HID_HOST)

    val connectPermission: String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_CONNECT else null

    fun isSupported(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH) && adapter(context) != null

    fun adapter(context: Context): BluetoothAdapter? =
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()

    fun hasConnectPermission(context: Context): Boolean {
        val permission = connectPermission ?: return true
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    /** Android 12 and lower: BluetoothAdapter.enable() / disable() still work for apps. */
    val canToggleDirectly: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun setEnabledDirectly(context: Context, on: Boolean): Boolean {
        if (!canToggleDirectly || !hasConnectPermission(context)) return false
        val adapter = adapter(context) ?: return false
        return runCatching { if (on) adapter.enable() else adapter.disable() }
            .onFailure { Log.w(TAG, "Can't switch Bluetooth", it) }
            .getOrDefault(false)
    }

    fun isEnabled(context: Context): Boolean = runCatching { adapter(context)?.isEnabled == true }.getOrDefault(false)

    private val isConnectedMethod: Method? by lazy {
        runCatching { BluetoothDevice::class.java.getMethod("isConnected") }.getOrNull()
    }

    /** Hidden BluetoothDevice.isConnected(), where Android still allows it; null otherwise. */
    internal fun isConnectedHidden(device: BluetoothDevice): Boolean? =
        runCatching { isConnectedMethod?.invoke(device) as? Boolean }.getOrNull()

    fun kindOf(device: BluetoothDevice): IosBtKind {
        @SuppressLint("MissingPermission")
        val cls: BluetoothClass = runCatching { device.bluetoothClass }.getOrNull() ?: return IosBtKind.OTHER
        return when (cls.majorDeviceClass) {
            BluetoothClass.Device.Major.AUDIO_VIDEO -> when (cls.deviceClass) {
                BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO -> IosBtKind.CAR
                BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
                BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
                BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO,
                -> IosBtKind.SPEAKER
                else -> IosBtKind.HEADPHONES
            }
            BluetoothClass.Device.Major.WEARABLE -> IosBtKind.WATCH
            BluetoothClass.Device.Major.PHONE -> IosBtKind.PHONE
            BluetoothClass.Device.Major.COMPUTER -> IosBtKind.COMPUTER
            BluetoothClass.Device.Major.PERIPHERAL -> when (cls.deviceClass and 0xC0) {
                0x40, 0xC0 -> IosBtKind.KEYBOARD
                0x80 -> IosBtKind.MOUSE
                else -> IosBtKind.OTHER
            }
            BluetoothClass.Device.Major.HEALTH -> IosBtKind.HEALTH
            else -> IosBtKind.OTHER
        }
    }

    @SuppressLint("MissingPermission")
    internal fun displayName(device: BluetoothDevice): String {
        val alias = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { device.alias }.getOrNull() else null
        return alias?.takeIf { it.isNotBlank() }
            ?: runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: device.address
    }

    internal fun gattConnected(context: Context): Set<String> = runCatching {
        @SuppressLint("MissingPermission")
        val devices = context.getSystemService(BluetoothManager::class.java)?.getConnectedDevices(PROFILE_GATT)
        devices.orEmpty().map { it.address }.toSet()
    }.getOrDefault(emptySet())
}

/**
 * Bluetooth state for the Settings page, live while the page is shown: on/off, and (with
 * BLUETOOTH_CONNECT) the paired devices with Connected / Not Connected, from the audio, hearing aid,
 * LE audio and input profiles plus connection broadcasts.
 */
@Composable
fun rememberBluetoothState(): IosBluetoothState {
    val context = LocalContext.current
    var state by remember { mutableStateOf(BluetoothTracker.readBasic(context)) }
    LifecycleResumeEffect(Unit) {
        val tracker = BluetoothTracker(context.applicationContext) { state = it }
        tracker.start()
        onPauseOrDispose { tracker.stop() }
    }
    return state
}

private class BluetoothTracker(
    private val context: Context,
    private val onChange: (IosBluetoothState) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val proxies = HashMap<Int, BluetoothProfile>()
    private var proxiesRequested = false
    private val aclConnected = HashSet<String>()
    private val aclDisconnected = HashSet<String>()
    private var registered = false
    private val refreshRunnable = Runnable { refresh() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            intent ?: return
            val device = runCatching {
                IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            }.getOrNull()
            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> device?.address?.let {
                    aclConnected += it
                    aclDisconnected -= it
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> device?.address?.let {
                    aclConnected -= it
                    aclDisconnected += it
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val newState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (newState == BluetoothAdapter.STATE_OFF) {
                        closeProxies()
                        aclConnected.clear()
                        aclDisconnected.clear()
                    }
                }
            }
            scheduleRefresh()
            // Profiles report their final state a moment after the broadcast.
            handler.postDelayed(refreshRunnable, 800L)
        }
    }

    private val listener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            handler.post {
                if (registered) {
                    proxies[profile] = proxy
                    scheduleRefresh()
                } else {
                    runCatching { BluetoothTracker.adapterOf(context)?.closeProfileProxy(profile, proxy) }
                }
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            handler.post {
                proxies.remove(profile)
                scheduleRefresh()
            }
        }
    }

    fun start() {
        registered = true
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_LOCAL_NAME_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(ACTION_ALIAS_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        }
        // Exported: these broadcasts come from the Bluetooth process (another uid), which a
        // not-exported receiver would never get. They are all protected broadcasts, so other apps
        // can't fake them.
        runCatching { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED) }
        refresh()
    }

    fun stop() {
        registered = false
        // Only the refresh: a late profile proxy's close runnable must still run.
        handler.removeCallbacks(refreshRunnable)
        runCatching { context.unregisterReceiver(receiver) }
        closeProxies()
    }

    private fun scheduleRefresh() {
        handler.removeCallbacks(refreshRunnable)
        handler.post(refreshRunnable)
    }

    private fun openProxies() {
        if (proxiesRequested) return
        val adapter = adapterOf(context) ?: return
        proxiesRequested = true
        IosBluetooth.PROFILES.forEach { profile ->
            runCatching { adapter.getProfileProxy(context, listener, profile) }
        }
    }

    private fun closeProxies() {
        val adapter = adapterOf(context)
        proxies.forEach { (profile, proxy) -> runCatching { adapter?.closeProfileProxy(profile, proxy) } }
        proxies.clear()
        proxiesRequested = false
    }

    private fun refresh() {
        if (!registered) return
        val basic = readBasic(context)
        if (basic.permission && basic.enabled) openProxies()
        onChange(if (basic.permission && basic.enabled) withDevices(basic) else basic)
    }

    @SuppressLint("MissingPermission")
    private fun withDevices(basic: IosBluetoothState): IosBluetoothState {
        val adapter = adapterOf(context) ?: return basic
        val bonded = runCatching { adapter.bondedDevices?.toList() }.getOrNull().orEmpty()
        val fromProfiles = HashSet<String>()
        proxies.values.forEach { proxy ->
            runCatching { proxy.connectedDevices.forEach { fromProfiles += it.address } }
        }
        val others = HashSet<String>().apply {
            addAll(IosBluetooth.gattConnected(context))
            addAll(aclConnected)
        }
        val devices = bonded.map { device ->
            val address = device.address
            val connected = address in fromProfiles ||
                (address !in aclDisconnected && (address in others || IosBluetooth.isConnectedHidden(device) == true))
            IosBtDevice(
                address = address,
                name = IosBluetooth.displayName(device),
                kind = IosBluetooth.kindOf(device),
                connected = connected,
            )
        }.sortedWith(compareBy<IosBtDevice> { !it.connected }.thenBy { it.name.lowercase(Locale.getDefault()) })
        return basic.copy(
            devices = devices,
            adapterName = runCatching { adapter.name }.getOrNull()?.takeIf { it.isNotBlank() },
        )
    }

    companion object {
        /** BluetoothDevice.ACTION_ALIAS_CHANGED (API 31), spelled out for older SDK levels. */
        private const val ACTION_ALIAS_CHANGED = "android.bluetooth.device.action.ALIAS_CHANGED"

        fun adapterOf(context: Context): BluetoothAdapter? = IosBluetooth.adapter(context)

        fun readBasic(context: Context): IosBluetoothState {
            val adapter = adapterOf(context)
            val supported = adapter != null && context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
            val adapterState = runCatching { adapter?.state }.getOrNull() ?: BluetoothAdapter.STATE_OFF
            return IosBluetoothState(
                supported = supported,
                enabled = adapterState == BluetoothAdapter.STATE_ON || adapterState == BluetoothAdapter.STATE_TURNING_ON,
                transitioning = adapterState == BluetoothAdapter.STATE_TURNING_ON ||
                    adapterState == BluetoothAdapter.STATE_TURNING_OFF,
                permission = IosBluetooth.hasConnectPermission(context),
                devices = emptyList(),
                adapterName = null,
            )
        }
    }
}
