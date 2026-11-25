package app.lawnchair.ios.system

import android.app.Dialog
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.lawnchair.ios.IosAlert
import app.lawnchair.ios.IosFirstRunSetup
import app.lawnchair.ios.RemoveAppDialog
import app.lawnchair.util.isDefaultLauncher
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherConstants.ActivityCodes.REQUEST_HOME_ROLE
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import java.lang.ref.WeakReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps Orchard the phone's Home app.
 *
 * Until Orchard holds Android's Home role, the Home gesture (or button) takes people back to the
 * phone's previous home screen, which looks like "swiping out of" Orchard. So whenever Orchard is
 * on screen without being the Home app, it asks to become it, first thing in the onboarding (the
 * wallpaper offer, Swipe Gestures and the tips wait for the answer). "Set as Home Screen" opens
 * Android's own chooser; from then on, leaving Orchard takes a trip to Android's Settings
 * (Default apps › Home app), like with any other launcher.
 *
 * "Not Now" is asked again a day later. Main thread only.
 */
object OrchardDefaultHome {

    private const val TAG = "OrchardDefaultHome"

    private const val PREFS = "orchard_default_home"
    private const val KEY_SNOOZED_AT = "snoozed_at"

    private const val SNOOZE_MS = 24 * 60 * 60_000L
    private const val FIRST_DELAY_MS = 700L
    private const val RETRY_DELAY_MS = 1_000L
    private const val MAX_ATTEMPTS_PER_RESUME = 120

    /** A request that got no answer within this time isn't waited for anymore. */
    private const val AWAIT_TIMEOUT_MS = 5 * 60_000L

    private var current: WeakReference<Dialog>? = null
    private var awaitingSince = 0L

    @JvmStatic
    fun isDefault(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roles = context.getSystemService(RoleManager::class.java)
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
                return@runCatching roles.isRoleHeld(RoleManager.ROLE_HOME)
            }
        }
        context.isDefaultLauncher()
    }.getOrDefault(true)

    /**
     * The question is still to be asked or answered: the rest of the onboarding waits for it.
     */
    @JvmStatic
    fun isOfferPending(context: Context): Boolean =
        current?.get()?.isShowing == true ||
            isAwaiting() ||
            (!isSnoozed(context) && !isDefault(context))

    /** Call once per launcher activity (onCreate). */
    @MainThread
    fun attach(launcher: Launcher) {
        launcher.lifecycleScope.launch {
            launcher.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (isDefault(launcher)) {
                    // Back from Android's chooser with the role: nothing more to ask.
                    awaitingSince = 0L
                    current?.get()?.takeIf { it.isShowing }?.let { runCatching { it.dismiss() } }
                    return@repeatOnLifecycle
                }
                if (awaitingSince != 0L) {
                    // Came back without choosing Orchard: don't nag again today.
                    awaitingSince = 0L
                    snooze(launcher)
                    return@repeatOnLifecycle
                }
                delay(FIRST_DELAY_MS)
                var attempts = 0
                while (attempts++ < MAX_ATTEMPTS_PER_RESUME) {
                    if (isSnoozed(launcher) || isDefault(launcher)) break
                    if (canShowNow(launcher)) {
                        runCatching { showOffer(launcher) }
                            .onFailure {
                                Log.e(TAG, "Failed to show the Home app offer", it)
                                snooze(launcher)
                            }
                        break
                    }
                    delay(RETRY_DELAY_MS)
                }
            }
        }
    }

    /** Opens Android's "choose your Home app" question (or its Settings page on old versions). */
    @MainThread
    fun request(launcher: Launcher) {
        awaitingSince = System.currentTimeMillis()
        val asked = runCatching {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@runCatching false
            val roles = launcher.getSystemService(RoleManager::class.java) ?: return@runCatching false
            if (!roles.isRoleAvailable(RoleManager.ROLE_HOME)) return@runCatching false
            launcher.startActivityForResult(
                roles.createRequestRoleIntent(RoleManager.ROLE_HOME),
                REQUEST_HOME_ROLE,
            )
            true
        }.getOrDefault(false)
        if (asked) return
        runCatching { launcher.startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
            .onFailure {
                Log.e(TAG, "No way to choose the Home app", it)
                awaitingSince = 0L
                snooze(launcher)
            }
    }

    private fun showOffer(launcher: Launcher) {
        if (launcher.isFinishing || launcher.isDestroyed) return
        val dialog = IosAlert.create(
            activity = launcher,
            title = launcher.getString(R.string.ios_default_home_title),
            message = launcher.getString(R.string.ios_default_home_message),
            actions = listOf(
                IosAlert.Action(launcher.getString(R.string.ios_default_home_set), IosAlert.Style.BOLD) {
                    request(launcher)
                },
                IosAlert.Action(launcher.getString(R.string.ios_default_home_not_now)) {
                    snooze(launcher)
                },
            ),
        )
        dialog.setOnDismissListener {
            if (current?.get() === dialog) current = null
            // Dismissed with Back or a tap outside: same as "Not Now".
            if (!isAwaiting() && !isDefault(launcher)) snooze(launcher)
        }
        current = WeakReference(dialog)
        IosAlert.show(dialog)
    }

    private fun canShowNow(launcher: Launcher): Boolean =
        !launcher.isFinishing &&
            !launcher.isDestroyed &&
            launcher.hasBeenResumed() &&
            !launcher.isForceInvisible &&
            launcher.hasWindowFocus() &&
            launcher.isInState(LauncherState.NORMAL) &&
            !launcher.isWorkspaceLoading &&
            !launcher.dragController.isDragging &&
            AbstractFloatingView.getTopOpenView(launcher) == null &&
            !IosFirstRunSetup.isLayingOut &&
            !app.lawnchair.ios.setup.OrchardSetup.isPending(launcher) &&
            !RemoveAppDialog.isShowing() &&
            current?.get()?.isShowing != true

    private fun isAwaiting(): Boolean =
        awaitingSince != 0L && System.currentTimeMillis() - awaitingSince < AWAIT_TIMEOUT_MS

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun isSnoozed(context: Context): Boolean = runCatching {
        val at = prefs(context).getLong(KEY_SNOOZED_AT, 0L)
        val age = System.currentTimeMillis() - at
        at != 0L && age in 0 until SNOOZE_MS
    }.getOrDefault(false)

    /** The setup screen is about to ask this itself: no alert about it for a day. */
    fun deferForSetup(context: Context) = snooze(context)

    private fun snooze(context: Context) {
        runCatching { prefs(context).edit().putLong(KEY_SNOOZED_AT, System.currentTimeMillis()).apply() }
    }
}
