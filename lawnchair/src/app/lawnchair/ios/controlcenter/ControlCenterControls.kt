package app.lawnchair.ios.controlcenter

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.AirplanemodeActive
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Brightness4
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.android.launcher3.R

/**
 * The optional round (1x1) controls of Control Center, shown in rows of four under the sliders in
 * the order the user picked in Settings > Control Center (pref
 * [app.lawnchair.preferences.PreferenceManager.iosControlCenterControls]). Rotation Lock and Screen
 * Mirroring are fixed next to Focus and are not part of this list.
 *
 * [key] is what's stored in the pref: never rename one.
 */
enum class CcControl(
    val key: String,
    @StringRes val labelRes: Int,
    /** Background of the icon tile in the settings list. */
    val tileColor: Color,
    /**
     * Works through Orchard's accessibility service (app.lawnchair.ios.system.OrchardSystem global
     * actions, Android 9+): only offered and shown while that service is on, see [isAvailable].
     */
    val needsAccessibility: Boolean = false,
) {
    FLASHLIGHT("flashlight", R.string.ios_cc_control_flashlight, Color(0xFF007AFF)),
    TIMER("timer", R.string.ios_cc_control_timer, Color(0xFFFF9500)),
    CALCULATOR("calculator", R.string.ios_cc_control_calculator, Color(0xFFFF9500)),
    CAMERA("camera", R.string.ios_cc_control_camera, Color(0xFF8E8E93)),
    DARK_MODE("dark_mode", R.string.ios_cc_control_dark_mode, Color(0xFF48484A)),
    LOW_POWER("low_power", R.string.ios_cc_control_low_power, Color(0xFFFFB800)),
    SILENT("silent", R.string.ios_cc_control_silent, Color(0xFFFF3B30)),
    CODE_SCANNER("qr_code", R.string.ios_cc_control_code_scanner, Color(0xFF8E8E93)),
    ALARM("alarm", R.string.ios_cc_control_alarm, Color(0xFFFF9500)),
    STOPWATCH("stopwatch", R.string.ios_cc_control_stopwatch, Color(0xFFFF9500)),
    HOTSPOT("hotspot", R.string.ios_cc_control_hotspot, Color(0xFF34C759)),
    TEXT_SIZE("text_size", R.string.ios_cc_control_text_size, Color(0xFF007AFF)),
    QUICK_NOTE("quick_note", R.string.ios_cc_control_quick_note, Color(0xFFFFCC00)),

    /** Closes Control Center, then asks SystemUI for a screenshot (GLOBAL_ACTION_TAKE_SCREENSHOT). */
    SCREENSHOT("screenshot", R.string.ios_cc_control_screenshot, Color(0xFF8E8E93), needsAccessibility = true),

    /** Closes Control Center, then locks the phone like the power button (GLOBAL_ACTION_LOCK_SCREEN). */
    LOCK_SCREEN("lock_screen", R.string.ios_cc_control_lock_screen, Color(0xFF5856D6), needsAccessibility = true),

    /** Records the screen to a video (app.lawnchair.ios.controlcenter.OrchardScreenRecorder). */
    SCREEN_RECORDING("screen_recording", R.string.ios_cc_control_screen_recording, Color(0xFFFF3B30)),
    LOCATION("location", R.string.ios_cc_control_location, Color(0xFF007AFF)),
    NIGHT_SHIFT("night_shift", R.string.ios_cc_control_night_shift, Color(0xFFFF9500)),
    NFC("nfc", R.string.ios_cc_control_nfc, Color(0xFF007AFF)),
    VOICE_MEMOS("voice_memos", R.string.ios_cc_control_voice_memos, Color(0xFFFF3B30)),
    WALLET("wallet", R.string.ios_cc_control_wallet, Color(0xFF1C1C1E)),
    DATA_SAVER("data_saver", R.string.ios_cc_control_data_saver, Color(0xFF34C759)),
    WIFI("wifi", R.string.ios_cc_control_wifi, Color(0xFF007AFF)),
    BLUETOOTH("bluetooth", R.string.ios_cc_control_bluetooth, Color(0xFF007AFF)),
    MOBILE_DATA("mobile_data", R.string.ios_cc_control_mobile_data, Color(0xFF34C759)),
    AIRPLANE("airplane", R.string.ios_cc_control_airplane, Color(0xFFFF9500)),

    /** Android's own "where does sound play" sheet: phone speaker, Bluetooth, cast devices. */
    SOUND_OUTPUT("sound_output", R.string.ios_cc_control_sound_output, Color(0xFF007AFF)),

    /** Phones with several users or profiles (GrapheneOS...): opens Android's Users page to switch. */
    SWITCH_USER("switch_user", R.string.ios_cc_control_switch_user, Color(0xFF007AFF)),

    /** Android's own Quick Settings, for anything a phone has that Control Center doesn't. */
    QUICK_SETTINGS("quick_settings", R.string.ios_cc_control_quick_settings, Color(0xFF8E8E93), needsAccessibility = true),
    ;

    /** The glyph in Control Center; [on] matters for controls whose glyph changes (Silent Mode). */
    fun icon(on: Boolean = false): ImageVector = when (this) {
        FLASHLIGHT -> Icons.Rounded.FlashlightOn
        TIMER -> Icons.Rounded.Timer
        CALCULATOR -> Icons.Rounded.Calculate
        CAMERA -> Icons.Rounded.PhotoCamera
        DARK_MODE -> CcGlyphs.DarkMode
        LOW_POWER -> CcGlyphs.Battery
        SILENT -> if (on) CcGlyphs.BellSlash else CcGlyphs.Bell
        CODE_SCANNER -> CcGlyphs.CodeScanner
        ALARM -> CcGlyphs.Alarm
        STOPWATCH -> CcGlyphs.Stopwatch
        HOTSPOT -> CcGlyphs.Hotspot
        TEXT_SIZE -> CcGlyphs.TextSize
        QUICK_NOTE -> CcGlyphs.QuickNote
        SCREENSHOT -> CcGlyphs.Screenshot
        LOCK_SCREEN -> CcGlyphs.Lock
        SCREEN_RECORDING -> Icons.Rounded.RadioButtonChecked
        LOCATION -> Icons.Rounded.NearMe
        NIGHT_SHIFT -> Icons.Rounded.Brightness4
        NFC -> Icons.Rounded.Nfc
        VOICE_MEMOS -> Icons.Rounded.Mic
        WALLET -> Icons.Rounded.CreditCard
        DATA_SAVER -> Icons.Rounded.DataUsage
        WIFI -> Icons.Rounded.Wifi
        BLUETOOTH -> Icons.Rounded.Bluetooth
        MOBILE_DATA -> Icons.Rounded.SignalCellularAlt
        AIRPLANE -> Icons.Rounded.AirplanemodeActive
        QUICK_SETTINGS -> Icons.Rounded.Tune
        SWITCH_USER -> Icons.Rounded.AccountCircle
        SOUND_OUTPUT -> Icons.Rounded.Speaker
    }

    /** The glyph in the settings list (the reference design shows Silent Mode as bell.slash there). */
    val settingsIcon: ImageVector get() = icon(on = this == SILENT)

    /**
     * Whether this control can be offered / shown now: the accessibility ones only while
     * Orchard's accessibility service is on ([accessibilityOn]) and on Android 9+.
     */
    fun isAvailable(accessibilityOn: Boolean): Boolean =
        !needsAccessibility || (accessibilityOn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)

    companion object {
        /** Orchard-style defaults: the classic four, then Dark Mode, Low Power, Silent and the scanner. */
        const val DEFAULT_PREF = "flashlight,timer,calculator,camera,dark_mode,low_power,silent,qr_code,screen_recording"

        val DEFAULT: List<CcControl> by lazy { parse(DEFAULT_PREF) }

        /** Unknown keys (e.g. from a newer version) are skipped, duplicates dropped. */
        fun parse(value: String): List<CcControl> = value.split(',')
            .mapNotNull { key -> entries.firstOrNull { it.key == key.trim() } }
            .distinct()

        fun serialize(controls: List<CcControl>): String = controls.joinToString(",") { it.key }
    }
}
