package app.lawnchair.ios

import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.util.Log
import android.view.View
import androidx.annotation.RequiresApi
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.util.ComponentKey
import com.patrykmichalik.opto.core.firstBlocking

/**
 * "Locked Apps": apps the user chose in Settings ask for the phone's fingerprint, face or screen
 * lock before Orchard opens them.
 *
 * This guards launches from Orchard only (Home Screen, Dock, App Library, Search). An app that is
 * already open, or opened from a notification or from Android's Recents, is not asked again:
 * Android gives a home app no way to guard those.
 */
object IosAppLock {

    private const val TAG = "IosAppLock"

    /** The launch that was just confirmed: passes [intercept] once. */
    private var approved: Intent? = null

    /** Whether locked apps can work on this Android version (the system prompt needs Android 11). */
    @JvmStatic
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    private fun lockedKeys(context: Context): Set<String> = runCatching {
        PreferenceManager2.getInstance(context).lockedApps.firstBlocking()
    }.getOrDefault(emptySet())

    private fun isLocked(context: Context, item: ItemInfo?, intent: Intent): Boolean {
        if (!isSupported()) return false
        val component = item?.targetComponent ?: intent.component ?: return false
        val user = item?.user ?: return false
        val keys = lockedKeys(context)
        if (keys.isEmpty()) return false
        return ComponentKey(component, user).toString() in keys
    }

    /**
     * Called before Orchard starts an app. Returns true when the launch was held back to ask for
     * the fingerprint / screen lock first; it is started again once that succeeds.
     */
    @JvmStatic
    fun intercept(launcher: Launcher, view: View?, intent: Intent, item: ItemInfo?): Boolean {
        if (approved === intent) {
            approved = null
            return false
        }
        if (!isLocked(launcher, item, intent)) return false
        if (!canAuthenticate(launcher)) {
            // No screen lock set up on the phone: nothing to ask for, so nothing to protect with.
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ask(launcher, item) {
                approved = intent
                runCatching { launcher.startActivitySafely(view, intent, item) }
                    .onFailure { Log.w(TAG, "Could not open the app after unlocking", it) }
                approved = null
            }
        }
        return true
    }

    private fun canAuthenticate(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val manager = context.getSystemService(BiometricManager::class.java) ?: return false
        return runCatching { manager.canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS }.getOrDefault(false)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun ask(launcher: Launcher, item: ItemInfo?, onSuccess: () -> Unit) {
        val name = item?.title?.toString()?.takeIf { it.isNotBlank() }
        val title = if (name != null) {
            launcher.getString(R.string.ios_app_lock_prompt_title, name)
        } else {
            launcher.getString(R.string.ios_app_lock_prompt_title_generic)
        }
        runCatching {
            BiometricPrompt.Builder(launcher)
                .setTitle(title)
                .setAllowedAuthenticators(AUTHENTICATORS)
                .build()
                .authenticate(
                    CancellationSignal(),
                    launcher.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            onSuccess()
                        }
                    },
                )
        }.onFailure { Log.w(TAG, "Could not show the unlock prompt", it) }
    }

    private const val AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
}
