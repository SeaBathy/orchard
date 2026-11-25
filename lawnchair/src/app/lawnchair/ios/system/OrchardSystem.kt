package app.lawnchair.ios.system

import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.annotation.MainThread

/**
 * Small API around [OrchardAccessibilityService] for the rest of Orchard: is it turned on, take
 * the user to the switch, and the global actions Control Center can use.
 */
object OrchardSystem {

    private const val TAG = "OrchardSystem"

    // Highlights a row in AOSP-based Settings apps (SettingsActivity / SubSettingLauncher).
    private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    private const val EXTRA_SHOW_FRAGMENT_ARGUMENTS = ":settings:show_fragment_args"

    // Settings.ACTION_ACCESSIBILITY_DETAILS_SETTINGS is @SystemApi and usually guarded by a
    // signature permission, so it is only tried, with the regular list as the fallback.
    private const val ACTION_ACCESSIBILITY_DETAILS_SETTINGS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"

    fun serviceComponent(context: Context) = ComponentName(context, OrchardAccessibilityService::class.java)

    /** Whether the service is running right now (bound by the system). */
    val isServiceRunning: Boolean get() = OrchardAccessibilityService.instance != null

    /** Whether the user turned the service on in Android's Accessibility settings. */
    fun isServiceEnabled(context: Context): Boolean {
        if (isServiceRunning) return true
        val enabled = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull() ?: return false
        val component = serviceComponent(context)
        return enabled.split(':').any { ComponentName.unflattenFromString(it.trim()) == component }
    }

    /**
     * Opens Android's Accessibility settings, at Orchard's service where the Settings app supports
     * it. Show the in-app explanation (Settings > Lock Screen) before calling this.
     */
    fun openAccessibilitySettings(context: Context): Boolean {
        val component = serviceComponent(context).flattenToString()
        val details = Intent(ACTION_ACCESSIBILITY_DETAILS_SETTINGS)
            .putExtra(Intent.EXTRA_COMPONENT_NAME, component)
        val list = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .putExtra(EXTRA_FRAGMENT_ARG_KEY, component)
            .putExtra(EXTRA_SHOW_FRAGMENT_ARGUMENTS, Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, component) })
        for (intent in listOf(details, list)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return true
            } catch (e: ActivityNotFoundException) {
                // Try the next one.
            } catch (e: SecurityException) {
                // The details screen is permission-protected on most devices.
            }
        }
        Log.w(TAG, "No Accessibility settings screen")
        return false
    }

    /** Locks the phone and turns the screen off, like the power button. API 28+. */
    @MainThread
    fun lockScreen(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)

    /**
     * Takes a screenshot through the system (saved and shown by SystemUI like the button combo;
     * Orchard never sees the pixels). API 28+.
     */
    @MainThread
    fun takeScreenshot(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)

    /** Any AccessibilityService.GLOBAL_ACTION_*; false while the service is off. */
    @MainThread
    fun performGlobalAction(action: Int): Boolean {
        val service = OrchardAccessibilityService.instance ?: return false
        return runCatching { service.performGlobalAction(action) }.getOrDefault(false)
    }
}
