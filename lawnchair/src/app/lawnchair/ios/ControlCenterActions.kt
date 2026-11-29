package app.lawnchair.ios

import android.app.NotificationManager
import android.app.UiModeManager
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.TelephonyManager
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Toast
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.R
import com.android.launcher3.notification.NotificationListener
import kotlin.math.pow
import kotlin.math.roundToInt

/** Snapshot of everything the Control Center shows. */
data class ControlCenterState(
    val airplane: Boolean = false,
    val cellular: Boolean = false,
    val wifi: Boolean = false,
    val bluetooth: Boolean = false,
    val rotationLocked: Boolean = false,
    val focus: Boolean = false,
    val flashlight: Boolean = false,
    val brightness: Float = 0.5f,
    val volume: Float = 0.5f,
    val media: MediaInfo? = null,
    val mediaAccess: Boolean = false,
    /** System dark theme. Apps can't switch it, Control Center opens its setting. */
    val darkMode: Boolean = false,
    /** Battery Saver, shown as the reference Low Power Mode. */
    val lowPower: Boolean = false,
    /** Ringer on vibrate or silent: the reference Silent Mode. */
    val silent: Boolean = false,
    /** Wi-Fi hotspot (Personal Hotspot), from the system's sticky broadcast when available. */
    val hotspot: Boolean = false,
    val vpn: Boolean = false,
    val nightLight: Boolean = false,
    /** The active network is Wi-Fi. */
    val wifiConnected: Boolean = false,
    /** The Wi-Fi network name, only known when Android reveals it (it needs location access). */
    val wifiName: String? = null,
    /** Name of a connected Bluetooth audio device, from the audio outputs (no permission needed). */
    val bluetoothDevice: String? = null,
    /** Location Services (the phone's main location switch). */
    val location: Boolean = false,
    /** Orchard is recording the screen. */
    val screenRecording: Boolean = false,
)

data class MediaInfo(val title: String, val artist: String, val playing: Boolean)

/**
 * Reads and changes system state for the Control Center. Android only lets a normal
 * app change some of these directly (flashlight, volume, ringer mode, and with a one-time grant
 * brightness, rotation lock and Do Not Disturb); Wi-Fi, Bluetooth, mobile data, airplane mode,
 * hotspot, dark theme and Battery Saver open the matching system screen instead.
 */
class ControlCenterActions(private val context: Context) {

    private val audio = context.getSystemService(AudioManager::class.java)
    private val camera = context.getSystemService(CameraManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val listener = ComponentName(context, NotificationListener::class.java)

    /**
     * Runs right before any screen is opened, also the permission screens some toggles open by
     * themselves: Control Center closes first, so nothing opens hidden behind its overlay window.
     */
    var beforeOpen: (() -> Unit)? = null

    @Volatile
    var torchOn = false
        private set
    private val torchCameraId: String? = runCatching {
        camera?.cameraIdList?.firstOrNull {
            camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    }.getOrNull()
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCameraId) torchOn = enabled
        }
    }

    fun register() {
        runCatching { camera?.registerTorchCallback(torchCallback, null) }
    }

    fun unregister() {
        runCatching { camera?.unregisterTorchCallback(torchCallback) }
    }

    fun read(): ControlCenterState {
        val resolver = context.contentResolver
        val mediaController = activeMediaController()
        val activeNetwork = activeNetworkCapabilities()
        val wifi = runCatching {
            context.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled == true
        }.getOrDefault(false)
        val bluetooth = runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        }.getOrDefault(false)
        val wifiConnected = activeNetwork?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        return ControlCenterState(
            airplane = Settings.Global.getInt(resolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1,
            cellular = runCatching {
                context.getSystemService(TelephonyManager::class.java)?.isDataEnabled == true
            }.getOrDefault(activeNetwork?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true),
            wifi = pendingSwitch(app.lawnchair.ios.system.OrchardSwitchesHelper.What.WIFI) ?: wifi,
            bluetooth = pendingSwitch(app.lawnchair.ios.system.OrchardSwitchesHelper.What.BLUETOOTH) ?: bluetooth,
            rotationLocked = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 1) == 0,
            focus = notifications?.currentInterruptionFilter.let {
                it != null && it != NotificationManager.INTERRUPTION_FILTER_ALL &&
                    it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            },
            flashlight = torchOn,
            brightness = readBrightness(),
            volume = audio?.let {
                it.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
                    it.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            } ?: 0f,
            media = mediaController?.let { controller ->
                val metadata = controller.metadata
                MediaInfo(
                    title = metadata?.description?.title?.toString().orEmpty(),
                    artist = metadata?.description?.subtitle?.toString().orEmpty(),
                    playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING,
                )
            },
            mediaAccess = hasNotificationAccess(),
            darkMode = readDarkMode(),
            lowPower = runCatching {
                context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
            }.getOrDefault(false),
            silent = runCatching { audio?.ringerMode != AudioManager.RINGER_MODE_NORMAL }.getOrDefault(false),
            hotspot = readHotspot(),
            vpn = activeNetwork?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true,
            nightLight = runCatching {
                Settings.Secure.getInt(resolver, SECURE_NIGHT_DISPLAY_ACTIVATED, 0) == 1
            }.getOrDefault(false),
            wifiConnected = wifiConnected,
            wifiName = if (wifiConnected) wifiName() else null,
            bluetoothDevice = if (bluetooth) bluetoothAudioDevice() else null,
            location = runCatching {
                android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
                    context.getSystemService(android.location.LocationManager::class.java)?.isLocationEnabled == true
            }.getOrDefault(false),
            screenRecording = app.lawnchair.ios.controlcenter.OrchardScreenRecorder.isRecording,
        )
    }

    private fun activeNetworkCapabilities(): NetworkCapabilities? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm?.getNetworkCapabilities(cm.activeNetwork)
    }.getOrNull()

    // Brightness is stored 0..255; map it through a curve so the slider feels even.
    private fun readBrightness(): Float {
        val raw = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        return (raw / 255f).coerceIn(0f, 1f).pow(1 / 2.2f)
    }

    /** The system-wide dark theme (the launcher's own configuration may follow its theme setting). */
    private fun readDarkMode(): Boolean {
        val mode = runCatching { context.getSystemService(UiModeManager::class.java)?.nightMode }.getOrNull()
        return when (mode) {
            UiModeManager.MODE_NIGHT_YES -> true
            UiModeManager.MODE_NIGHT_NO -> false
            // Automatic / scheduled: the current global configuration says whether it's on now.
            else -> (Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
    }

    /**
     * Hotspot state from the sticky WIFI_AP_STATE_CHANGED broadcast (no receiver is registered:
     * a null receiver just returns the last sticky intent). False where it isn't sticky.
     */
    private fun readHotspot(): Boolean = runCatching {
        val sticky = context.applicationContext.registerReceiver(null, IntentFilter(ACTION_WIFI_AP_STATE_CHANGED))
        val state = sticky?.getIntExtra(EXTRA_WIFI_AP_STATE, WIFI_AP_STATE_DISABLED) ?: WIFI_AP_STATE_DISABLED
        state == WIFI_AP_STATE_ENABLED || state == WIFI_AP_STATE_ENABLING
    }.getOrDefault(false)

    /** The SSID, which Android redacts ("<unknown ssid>") without location access: null then. */
    @Suppress("DEPRECATION")
    private fun wifiName(): String? = runCatching {
        context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid
    }.getOrNull()
        ?.removeSurrounding("\"")
        ?.takeIf { it.isNotBlank() && it != UNKNOWN_SSID && it != "0x" }

    private fun bluetoothAudioDevice(): String? = runCatching {
        audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.firstOrNull { it.type in BLUETOOTH_OUTPUTS }
            ?.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun canWriteSettings() = Settings.System.canWrite(context)

    /** Asks for the "modify system settings" grant; returns true if already granted. */
    private fun ensureWriteSettings(): Boolean {
        if (canWriteSettings()) return true
        toast("Allow \"Modify system settings\" so Control Center can change this")
        open(
            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")),
        )
        return false
    }

    fun setBrightness(value: Float): Boolean {
        if (!canWriteSettings()) return false
        val resolver = context.contentResolver
        val raw = (value.coerceIn(0f, 1f).pow(2.2f) * 255).roundToInt().coerceIn(1, 255)
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, raw)
        return true
    }

    /** Called when a brightness drag starts; manual mode is needed for the level to stick. */
    fun beginBrightnessChange(): Boolean {
        if (!ensureWriteSettings()) return false
        Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
        )
        return true
    }

    fun requestBrightnessAccess() {
        ensureWriteSettings()
    }

    fun setVolume(value: Float) {
        val audio = audio ?: return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        runCatching {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (value.coerceIn(0f, 1f) * max).roundToInt(), 0)
        }.onFailure { Log.w(TAG, "Could not set volume", it) }
    }

    fun toggleRotationLock() {
        if (!ensureWriteSettings()) return
        val resolver = context.contentResolver
        val auto = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 1)
        Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, if (auto == 1) 0 else 1)
    }

    fun toggleFocus() {
        val nm = notifications ?: return
        if (!nm.isNotificationPolicyAccessGranted) {
            toast("Allow Do Not Disturb access so Control Center can turn on Focus")
            open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            return
        }
        val on = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        // Through IosFocus, so a timed Focus set in Settings ("For 1 Hour"...) is forgotten here
        // instead of later switching off a Focus the user turned on again.
        val result = if (on) {
            app.lawnchair.ios.settings.IosFocus.turnOff(context)
        } else {
            app.lawnchair.ios.settings.IosFocus.turnOn(context, app.lawnchair.ios.settings.IosFocus.Duration.UNTIL_OFF)
        }
        // On newer Android, Do Not Disturb turned on elsewhere (e.g. a schedule or Quick Settings)
        // can't be switched off by an app; send the user to the system screen instead.
        if (on && result == app.lawnchair.ios.settings.IosFocus.Result.STILL_ON) {
            open(Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS))
        }
    }

    /** How many brightness steps the flashlight has (Android 13+ on phones that support it); 1 = on/off only. */
    val torchMaxLevel: Int = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU && torchCameraId != null) {
            camera?.getCameraCharacteristics(torchCameraId)
                ?.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
        } else {
            1
        }
    }.getOrDefault(1)

    /** The last brightness set, 0..1 (1 = full). */
    var torchLevel = 1f
        private set

    /** Flashlight brightness, 0 = off .. 1 = full, in the steps the phone has. */
    fun setTorchLevel(fraction: Float) {
        val id = torchCameraId ?: return
        val level = Math.round(fraction.coerceIn(0f, 1f) * torchMaxLevel)
        runCatching {
            if (level <= 0) {
                camera?.setTorchMode(id, false)
                torchOn = false
            } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU && torchMaxLevel > 1) {
                camera?.turnOnTorchWithStrengthLevel(id, level)
                torchOn = true
                torchLevel = level.toFloat() / torchMaxLevel
            } else {
                camera?.setTorchMode(id, true)
                torchOn = true
            }
        }
    }

    fun toggleFlashlight() {
        val id = torchCameraId ?: return toast("This device has no flashlight")
        runCatching { camera?.setTorchMode(id, !torchOn) }
            .onSuccess { torchOn = !torchOn }
            .onFailure { toast("Flashlight is in use by another app") }
    }

    /**
     * The reference Silent Mode: ringer normal <-> vibrate, which any app may switch. With "Haptics in Silent
     * Mode" off and Do Not Disturb access granted, the ringer goes fully silent instead (Android
     * ties that to Do Not Disturb, hence the access). Leaving full silence without access isn't
     * allowed either: the access screen opens then.
     */
    fun toggleSilentMode() {
        val audio = audio ?: return
        val silentNow = audio.ringerMode != AudioManager.RINGER_MODE_NORMAL
        val haptics = runCatching {
            PreferenceManager.getInstance(context).iosControlCenterSilentHaptics.get()
        }.getOrDefault(true)
        val dndAccess = notifications?.isNotificationPolicyAccessGranted == true
        val target = when {
            silentNow -> AudioManager.RINGER_MODE_NORMAL
            !haptics && dndAccess -> AudioManager.RINGER_MODE_SILENT
            else -> AudioManager.RINGER_MODE_VIBRATE
        }
        runCatching { audio.ringerMode = target }
            .onFailure {
                Log.w(TAG, "Could not set the ringer mode", it)
                toast(context.getString(R.string.ios_cc_toast_silent_access))
                open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            }
    }

    /**
     * Wi-Fi, Mobile Data, Bluetooth, Airplane Mode with one tap: Orchard presses Android's own
     * switch (app.lawnchair.ios.system.OrchardToggles). False when that isn't possible (Swipe
     * Gestures off): the caller opens Android's screen instead. [after] runs when it is done.
     */
    fun toggleSystem(kind: app.lawnchair.ios.system.OrchardToggles.Kind, turnOn: Boolean, after: () -> Unit): Boolean {
        // Wi-Fi and Bluetooth: the "Orchard Switches" companion app switches them for real,
        // instantly, when it is installed. If Android refuses (Wi-Fi in Airplane Mode), its own
        // sheet opens instead.
        val what = when (kind) {
            app.lawnchair.ios.system.OrchardToggles.Kind.WIFI -> app.lawnchair.ios.system.OrchardSwitchesHelper.What.WIFI
            app.lawnchair.ios.system.OrchardToggles.Kind.BLUETOOTH -> app.lawnchair.ios.system.OrchardSwitchesHelper.What.BLUETOOTH
            else -> null
        }
        if (what != null) {
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            val sent = app.lawnchair.ios.system.OrchardSwitchesHelper.set(context, what, turnOn) { ok ->
                if (ok) {
                    main.postDelayed(after, 700L)
                    // By now the radio reports for itself.
                    main.postDelayed({
                        pending.remove(what)
                        after()
                    }, PENDING_SWITCH_MS)
                } else {
                    // Android said no (Wi-Fi in Airplane Mode...): back to the truth, and its own sheet.
                    pending.remove(what)
                    after()
                    if (what == app.lawnchair.ios.system.OrchardSwitchesHelper.What.WIFI) openWifi() else openBluetooth()
                }
            }
            if (sent) {
                // Like the reference design, the button changes the moment it is tapped; the radio follows.
                pending[what] = turnOn to android.os.SystemClock.uptimeMillis() + PENDING_SWITCH_MS
                after()
                return true
            }
        }
        return toggleByPressing(kind, turnOn, after)
    }

    /** What the user just switched, shown until the radio has caught up ([PENDING_SWITCH_MS]). */
    private val pending = HashMap<app.lawnchair.ios.system.OrchardSwitchesHelper.What, Pair<Boolean, Long>>()

    private fun pendingSwitch(what: app.lawnchair.ios.system.OrchardSwitchesHelper.What): Boolean? {
        val entry = pending[what] ?: return null
        if (android.os.SystemClock.uptimeMillis() > entry.second) {
            pending.remove(what)
            return null
        }
        return entry.first
    }

    private fun toggleByPressing(kind: app.lawnchair.ios.system.OrchardToggles.Kind, turnOn: Boolean, after: () -> Unit): Boolean =
        runCatching {
            app.lawnchair.preferences.PreferenceManager.getInstance(context).iosOneTapSwitches.get()
        }.getOrDefault(false) && app.lawnchair.ios.system.OrchardToggles.toggle(kind, turnOn) {
            after()
            // The radio takes a moment to report its new state.
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(after, 900L)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(after, 2500L)
        }

    fun openWifi() = open(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        },
    )

    fun openCellular() = open(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        } else {
            Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
        },
    )

    /**
     * Android's own "turn Bluetooth on / off?" question (one tap on Allow). Its Bluetooth settings
     * page has no switch any more on recent versions, so that page is only the fallback.
     */
    fun openBluetooth(): Boolean {
        beforeOpen?.invoke()
        val on = runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        }.getOrDefault(false)
        val asked = runCatching {
            context.startActivity(app.lawnchair.ios.system.BluetoothToggleActivity.intent(context, !on))
        }.isSuccess
        return asked || open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }
    fun openAirplane() = open(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS))
    fun openScreenMirroring() = open(Intent(Settings.ACTION_CAST_SETTINGS))
    fun openTimer() = open(Intent(AlarmClock.ACTION_SHOW_TIMERS))
    fun openCamera() = open(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
    fun openCalculator() = open(
        Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR),
    )

    fun openAlarms() = open(Intent(AlarmClock.ACTION_SHOW_ALARMS))

    /** AOSP-based clocks (incl. Google Clock) show their stopwatch for this; else the timers. */
    fun openStopwatch() = openFirst(
        Intent(ACTION_SHOW_STOPWATCH),
        Intent(AlarmClock.ACTION_SHOW_TIMERS),
    )

    /** Apps can't switch the dark theme: open its setting (or Display). */
    fun openDarkModeSettings() = openFirst(
        Intent(ACTION_DARK_THEME_SETTINGS),
        Intent(Settings.ACTION_DISPLAY_SETTINGS),
    )

    /**
     * Android's sound output sheet (speaker, Bluetooth headphones, cast devices). Android 14 and
     * newer have a call for it; older versions get the settings panel, then Bluetooth settings.
     */
    fun openSoundOutput(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            beforeOpen?.invoke()
            val shown = runCatching {
                android.media.MediaRouter2.getInstance(context).showSystemOutputSwitcher()
            }.getOrDefault(false)
            if (shown) return true
        }
        return openFirst(
            Intent("com.android.settings.panel.action.MEDIA_OUTPUT")
                .putExtra("com.android.settings.panel.extra.PACKAGE_NAME", context.packageName),
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
            Intent(Settings.ACTION_SOUND_SETTINGS),
        )
    }

    /** Android's Users page: tap a user or profile there to switch to it. */
    fun openUsers() = openFirst(
        Intent("android.settings.USER_SETTINGS"),
        Intent(Settings.ACTION_SETTINGS),
    )

    fun openLocation() = open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))

    fun openNfc() = openFirst(
        Intent(Settings.ACTION_NFC_SETTINGS),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
    )

    /** The phone's sound recorder, if it has one that answers the standard request. */
    fun openVoiceMemos() = openFirst(Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION))

    /** Google Wallet when installed, else the contactless payments setting. */
    fun openWallet(): Boolean {
        val wallet = runCatching {
            context.packageManager.getLaunchIntentForPackage("com.google.android.apps.walletnfcrel")
        }.getOrNull()
        return openFirst(*listOfNotNull(wallet, Intent(Settings.ACTION_NFC_PAYMENT_SETTINGS), Intent(Settings.ACTION_NFC_SETTINGS)).toTypedArray())
    }

    fun openDataSaver() = openFirst(
        Intent("android.settings.DATA_SAVER_SETTINGS"),
        Intent(Settings.ACTION_DATA_USAGE_SETTINGS),
    )

    fun startScreenRecording() = app.lawnchair.ios.controlcenter.OrchardScreenRecorder.toggle(context.applicationContext)

    fun stopScreenRecording() = app.lawnchair.ios.controlcenter.OrchardScreenRecorder.stop(context.applicationContext)

    fun openNightLight() = openFirst(
        Intent(Settings.ACTION_NIGHT_DISPLAY_SETTINGS),
        Intent(Settings.ACTION_DISPLAY_SETTINGS),
    )

    /** "Display size and text" on Android 13+, else Display. */
    fun openTextSize() = openFirst(
        Intent(ACTION_TEXT_READING_SETTINGS),
        Intent(Settings.ACTION_DISPLAY_SETTINGS),
    )

    /** Battery Saver can't be switched by apps: open its setting. */
    fun openLowPowerSettings() = openFirst(
        Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS),
        Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
    )

    fun openHotspot() = openFirst(
        Intent().setClassName(SETTINGS_PACKAGE, "com.android.settings.TetherSettings"),
        Intent().setClassName(SETTINGS_PACKAGE, "com.android.settings.Settings\$TetherSettingsActivity"),
        Intent(ACTION_TETHER_SETTINGS),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
    )

    fun openVpn() = open(Intent(Settings.ACTION_VPN_SETTINGS))

    /**
     * Code Scanner: the system QR scanner where there is one (Google Play services' scanner, the
     * one behind the Quick Settings tile on Pixels), else Google Lens, else the camera (most
     * cameras scan QR codes).
     */
    fun openCodeScanner(): Boolean {
        val pm = context.packageManager
        return openFirst(
            *listOfNotNull(
                Intent().setClassName(GMS_PACKAGE, GMS_CODE_SCANNER),
                Intent(Intent.ACTION_VIEW, Uri.parse("googleapp://lens")).setPackage(GOOGLE_APP_PACKAGE),
                runCatching { pm.getLaunchIntentForPackage(LENS_PACKAGE) }.getOrNull(),
                Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            ).toTypedArray(),
        )
    }

    /**
     * Quick Note: a new note in the notes app (Android 14+ "create note" action, filled by the
     * notes role holder), else the notes app the reference icon theme shows as Notes, else Keep.
     */
    fun openQuickNote(): Boolean {
        val pm = context.packageManager
        val notesApp = runCatching {
            IosIconTheme.INSTANCE.get(context).componentFor(IosIconTheme.Icon.NOTES)
        }.getOrNull()
        val candidates = ArrayList<Intent>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val note = Intent(Intent.ACTION_CREATE_NOTE)
            val handlers = runCatching {
                pm.queryIntentActivities(note, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo }
            }.getOrDefault(emptyList())
            // The default handler, unless that's the chooser; else the Notes app's, else the only one.
            val default = runCatching { pm.resolveActivity(note, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo }
                .getOrNull()
                ?.takeIf { info -> handlers.any { it.packageName == info.packageName && it.name == info.name } }
            val pick = default
                ?: handlers.firstOrNull { it.packageName == notesApp?.packageName }
                ?: handlers.singleOrNull()
            if (pick != null) candidates += Intent(note).setClassName(pick.packageName, pick.name)
        }
        if (notesApp != null) {
            candidates += Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(notesApp)
        }
        runCatching { pm.getLaunchIntentForPackage(KEEP_PACKAGE) }.getOrNull()?.let { candidates += it }
        return openFirst(*candidates.toTypedArray())
    }

    fun openNotificationAccess() {
        toast("Allow notification access to show what's playing")
        open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    private fun hasNotificationAccess(): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        return enabled?.contains(listener.flattenToString()) == true ||
            enabled?.contains(listener.flattenToShortString()) == true
    }

    private fun activeMediaController(): MediaController? {
        if (!hasNotificationAccess()) return null
        return runCatching {
            context.getSystemService(MediaSessionManager::class.java)
                ?.getActiveSessions(listener)
                ?.firstOrNull { it.metadata != null }
        }.getOrNull()
    }

    fun mediaPlayPause() {
        val controller = activeMediaController() ?: return
        if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) {
            controller.transportControls.pause()
        } else {
            controller.transportControls.play()
        }
    }

    fun mediaNext() = activeMediaController()?.transportControls?.skipToNext()
    fun mediaPrevious() = activeMediaController()?.transportControls?.skipToPrevious()

    fun open(intent: Intent): Boolean {
        beforeOpen?.invoke()
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }
            .onFailure {
                Log.w(TAG, "No activity for $intent", it)
                toast(context.getString(R.string.ios_cc_toast_unavailable))
            }
            .isSuccess
    }

    /**
     * Starts the first of [intents] that works (missing or non-exported activities throw and are
     * skipped), best first; a toast if none does.
     */
    private fun openFirst(vararg intents: Intent): Boolean {
        beforeOpen?.invoke()
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val started = runCatching { context.startActivity(intent) }
                .onFailure { Log.d(TAG, "Can't open $intent: $it") }
                .isSuccess
            if (started) return true
        }
        toast(context.getString(R.string.ios_cc_toast_unavailable))
        return false
    }

    private fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "ControlCenter"

        /** How long a just-tapped Wi-Fi / Bluetooth button shows its new state before the radio is asked again. */
        private const val PENDING_SWITCH_MS = 2500L

        private const val SETTINGS_PACKAGE = "com.android.settings"
        private const val GMS_PACKAGE = "com.google.android.gms"
        private const val GMS_CODE_SCANNER = "com.google.android.gms.mlkit.barcode.ui.PlatformBarcodeScanningActivityProxy"
        private const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
        private const val LENS_PACKAGE = "com.google.ar.lens"
        private const val KEEP_PACKAGE = "com.google.android.keep"

        // Not in the public SDK (or only as hidden constants), spelled out.
        private const val ACTION_DARK_THEME_SETTINGS = "android.settings.DARK_THEME_SETTINGS"
        private const val ACTION_TEXT_READING_SETTINGS = "android.settings.TEXT_READING_SETTINGS"
        private const val ACTION_TETHER_SETTINGS = "android.settings.TETHER_SETTINGS"
        private const val ACTION_SHOW_STOPWATCH = "com.android.deskclock.action.SHOW_STOPWATCH"
        private const val SECURE_NIGHT_DISPLAY_ACTIVATED = "night_display_activated"
        private const val ACTION_WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
        private const val EXTRA_WIFI_AP_STATE = "wifi_state"
        private const val WIFI_AP_STATE_DISABLED = 11
        private const val WIFI_AP_STATE_ENABLING = 12
        private const val WIFI_AP_STATE_ENABLED = 13
        private const val UNKNOWN_SSID = "<unknown ssid>"

        private val BLUETOOTH_OUTPUTS = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            23, // TYPE_HEARING_AID (API 28)
            26, // TYPE_BLE_HEADSET (API 31)
            27, // TYPE_BLE_SPEAKER (API 31)
        )
    }
}

/**
 * Orchard-style haptics for Control Center and edit mode. Goes through
 * [View.performHapticFeedback], so it needs no VIBRATE permission and follows the
 * system "Touch feedback" setting. The view must be attached to a window; its own
 * haptic flag is ignored, since Launcher3 turns it off on workspace icons.
 */
internal object IosHaptics {

    /** A light tick: Control Center opening and taps, sliders hitting an end, alerts. */
    fun tick(view: View?): Boolean = perform(view, HapticFeedbackConstants.CONTEXT_CLICK)

    /** A slightly firmer click for confirming an action, like tapping "Done". */
    fun confirm(view: View?): Boolean = perform(
        view,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        },
    )

    /** The firmer bump of touch and hold, e.g. a Control Center module expanding. */
    fun press(view: View?): Boolean = perform(view, HapticFeedbackConstants.LONG_PRESS)

    private fun perform(view: View?, feedback: Int): Boolean = runCatching {
        view?.performHapticFeedback(feedback, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING) == true
    }.getOrDefault(false)
}
