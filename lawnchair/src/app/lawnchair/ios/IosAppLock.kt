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
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.util.ComponentKey
import com.patrykmichalik.opto.core.firstBlocking

/**
 * "Locked Apps": apps the user chose in Settings ask for the phone's fingerprint, face or screen
 * lock before Orchard opens them, or for a PIN chosen in Orchard ([IosAppLockPins]). The same
 * check guards the list of locked apps itself, and Orchard's Notification Center and lock screen
 * keep the text of their notifications hidden.
 *
 * By itself this guards what goes through Orchard (Home Screen, Dock, App Library, Search,
 * Orchard's Notification Center). With "Lock From Everywhere" the accessibility service also
 * asks when a locked app comes to the front any other way ([IosAppLockGuard]).
 */
object IosAppLock {

    private const val TAG = "IosAppLock"

    /**
     * The launch that was just confirmed: passes [intercept] for a moment. Not only once: while
     * the PIN screen is still closing the launcher isn't resumed yet and puts the launch off until
     * it is, which brings the same intent here a second time.
     */
    private var approved: Intent? = null
    private var approvedAt = 0L

    /** Whether locked apps can work on this Android version (the system prompt needs Android 11). */
    @JvmStatic
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    private fun lockedKeys(context: Context): Set<String> = runCatching {
        PreferenceManager2.getInstance(context).lockedApps.firstBlocking()
    }.getOrDefault(emptySet())

    /** The packages of the locked apps (a ComponentKey is "package/class#user"). */
    @JvmStatic
    fun lockedPackages(context: Context): Set<String> {
        if (!isSupported()) return emptySet()
        val keys = lockedKeys(context)
        if (keys.isEmpty()) return emptySet()
        return keys.mapNotNullTo(HashSet()) { key -> key.substringBefore('/').takeIf { it.isNotEmpty() && it != key } }
    }

    /** Whether notifications of locked apps keep their text hidden in Orchard (a setting, on by default). */
    @JvmStatic
    fun hidesNotifications(context: Context): Boolean =
        runCatching { PreferenceManager.getInstance(context).iosAppLockHideNotifications.get() }.getOrDefault(true)

    /** The locked packages whose notification text Orchard hides; empty when that is turned off. */
    @JvmStatic
    fun packagesWithHiddenNotifications(context: Context): Set<String> =
        if (hidesNotifications(context)) lockedPackages(context) else emptySet()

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
            if (android.os.SystemClock.elapsedRealtime() - approvedAt < APPROVED_MS) return false
            approved = null
        }
        if (!isLocked(launcher, item, intent)) return false
        val packageName = (item?.targetComponent ?: intent.component)?.packageName
        if (!canAuthenticate(launcher, packageName)) {
            // No PIN and no screen lock on the phone: nothing to ask for, so nothing to protect with.
            return false
        }
        val name = item?.title?.toString()?.takeIf { it.isNotBlank() }
        authenticate(launcher, name, packageName = packageName) {
            approved = intent
            approvedAt = android.os.SystemClock.elapsedRealtime()
            runCatching { launcher.startActivitySafely(view, intent, item) }
                .onFailure { Log.w(TAG, "Could not open the app after unlocking", it) }
        }
        return true
    }

    /**
     * Runs [onSuccess] at once if [packageName] isn't locked (or the phone has no screen lock),
     * otherwise after the fingerprint / screen lock was confirmed. Nothing happens if it is
     * cancelled.
     */
    @JvmStatic
    fun whenUnlocked(context: Context, packageName: String, appName: String?, onSuccess: () -> Unit) {
        if (packageName !in lockedPackages(context) || !canAuthenticate(context, packageName)) {
            onSuccess()
            return
        }
        authenticate(context, appName, packageName = packageName, onSuccess = onSuccess)
    }

    /**
     * Whether there is something to ask for before [packageName] (null: Orchard's own pages)
     * opens: a PIN chosen in Orchard, or the phone's fingerprint, face or screen lock.
     */
    @JvmStatic
    @JvmOverloads
    fun canAuthenticate(context: Context, packageName: String? = null): Boolean =
        IosAppLockPins.guards(context, packageName) || deviceLockAvailable(context)

    /** Whether the phone has a fingerprint, face or screen lock that the system prompt can ask for. */
    @JvmStatic
    fun deviceLockAvailable(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val manager = context.getSystemService(BiometricManager::class.java) ?: return false
        return runCatching { manager.canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS }.getOrDefault(false)
    }

    /**
     * Asks before [packageName] (null: Orchard's own pages) opens, titled "Unlock <name>" (or
     * "Unlock App"): Orchard's PIN screen when a PIN applies, otherwise Android's own unlock
     * prompt, of which Orchard only learns whether it succeeded. [onCancel] runs when it was
     * dismissed or could not be shown.
     */
    @JvmStatic
    @JvmOverloads
    fun authenticate(
        context: Context,
        name: String?,
        onCancel: () -> Unit = {},
        packageName: String? = null,
        onSuccess: () -> Unit,
    ) {
        val done = {
            if (packageName != null) IosAppLockGuard.markUnlocked(packageName)
            onSuccess()
        }
        if (IosAppLockPins.guards(context, packageName)) {
            AppLockActivity.ask(context, packageName, title(context, name), onCancel, done)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            done()
            return
        }
        ask(context, title(context, name), done, onCancel)
    }

    /** "Unlock <name>", or "Unlock App" without a name. */
    @JvmStatic
    fun title(context: Context, name: String?): String = if (name != null) {
        context.getString(R.string.ios_app_lock_prompt_title, name)
    } else {
        context.getString(R.string.ios_app_lock_prompt_title_generic)
    }

    /** Android's own unlock prompt with [title]: the master that also resets a forgotten PIN. */
    internal fun askDevice(context: Context, title: String, onCancel: () -> Unit, onSuccess: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onCancel()
            return
        }
        ask(context, title, onSuccess, onCancel)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun ask(context: Context, title: String, onSuccess: () -> Unit, onCancel: () -> Unit) {
        runCatching {
            BiometricPrompt.Builder(context)
                .setTitle(title)
                .setAllowedAuthenticators(AUTHENTICATORS)
                .build()
                .authenticate(
                    CancellationSignal(),
                    context.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            onSuccess()
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            onCancel()
                        }
                    },
                )
        }.onFailure {
            Log.w(TAG, "Could not show the unlock prompt", it)
            onCancel()
        }
    }

    private const val APPROVED_MS = 5_000L

    private const val AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
}
