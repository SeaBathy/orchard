package app.lawnchair.ios.system

import android.app.AppOpsManager
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.lawnchair.ios.IosAlert
import app.lawnchair.ios.IosFirstRunSetup
import app.lawnchair.ios.IosWallpaper
import app.lawnchair.ios.RemoveAppDialog
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import java.lang.ref.WeakReference
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "Swipe Gestures": the recommended way to get Control Center / Notification Center from the very
 * top edge of the screen, on the Home Screen and in apps.
 *
 * Why it's needed: Orchard hides Android's status bar on the Home Screen, and Android keeps a swipe
 * that starts ON the status bar for itself (it reveals its bar or pulls its own shade). Only
 * Orchard's accessibility service can put touch strips above the status bar
 * ([OrchardTopEdgePanels]); so the setup walks the user through turning it on:
 *
 * 1. a plain explanation, then Android's Accessibility settings ("Orchard Lock Screen & Gestures"
 *    → On);
 * 2. back in Orchard without it on (Android 13+, an APK installed from a file): Android probably
 *    said "Restricted setting". App info → ⋮ → "Allow restricted settings", then step 1 again;
 * 3. back with it on: "All Set" (and "Swipe from Top Edge Everywhere" is switched on).
 *
 * **What is detectable** about restricted settings (no public API reports it):
 * - whether the service is on: Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES (reliable);
 * - the app op Android's Settings app uses for it, "android:access_restricted_settings": readable
 *   for our own uid on most builds (MODE_ERRORED: restricted, the user hasn't seen the warning;
 *   MODE_IGNORED: restricted, the "Allow restricted settings" menu item is available; MODE_ALLOWED:
 *   not restricted). Some builds refuse to read it (SecurityException), hence:
 * - how the APK was installed (PackageManager.getInstallSourceInfo().packageSource, Android 13+):
 *   Android applies the restriction to PACKAGE_SOURCE_LOCAL_FILE / DOWNLOADED_FILE installs.
 * - Android only shows "Allow restricted settings" in App info AFTER the user tried to turn the
 *   service on once and saw the "Restricted setting" dialog, so the flow always tries first and
 *   only then explains App info (we can't see the dialog; we notice the service is still off).
 *
 * Shown once in the first-run onboarding ([offerIfNeeded], after the wallpaper offer, before the
 * gesture tips), from Settings › Control Center › Swipe Gestures (its own Compose dialogs, same
 * steps), and as a one-time tip when Android took a swipe from the very top
 * ([onTopSwipeTakenBySystem]). Main thread only.
 */
object OrchardGestureSetup {

    private const val TAG = "OrchardGestureSetup"

    private const val PREFS = "orchard_gesture_setup"
    private const val KEY_OFFERED = "offered"

    /** Swipe Gestures were on at some point (so their being off now is worth mentioning). */
    private const val KEY_WAS_ENABLED = "was_enabled"
    private const val KEY_OFF_NOTICE_AT = "off_notice_at"
    private const val OFF_NOTICE_INTERVAL_MS = 24 * 60 * 60_000L
    private const val OFF_NOTICE_DELAY_MS = 1_500L

    private const val KEY_REOFFER_AT = "reoffer_at"
    private const val KEY_REOFFER_COUNT = "reoffer_count"
    private const val REOFFER_INTERVAL_MS = 3 * 24 * 60 * 60_000L
    private const val MAX_REOFFERS = 3
    private const val KEY_TOP_TIP_SHOWN = "top_edge_tip_shown"

    /** The app op behind App info › ⋮ › "Allow restricted settings" (AppOpsManager, hidden). */
    private const val KEY_DENIED_SEEN = "restricted_denied_seen"
    private const val KEY_ALLOW_TRIED = "restricted_allow_tried"
    private const val OPSTR_ACCESS_RESTRICTED_SETTINGS = "android:access_restricted_settings"

    private const val OFFER_DELAY_MS = 1_200L
    private const val RETRY_DELAY_MS = 1_000L
    /** Retries (every [RETRY_DELAY_MS]) while the launcher stays resumed, e.g. while the wallpaper alert is up. */
    private const val MAX_ATTEMPTS_PER_RESUME = 180

    /** After coming back from Settings: lets the window focus and the service binding settle. */
    private const val RETURN_DELAY_MS = 400L

    /** A return from Settings later than this isn't part of the flow anymore. */
    private const val PENDING_TIMEOUT_MS = 15 * 60_000L

    private const val TIP_POLL_MS = 500L
    private const val TIP_MAX_POLLS = 60

    enum class RestrictedSettings { NOT_RESTRICTED, RESTRICTED, UNKNOWN }

    /** What the user was sent to Settings for (launcher flow). */
    private enum class Pending { NONE, ACCESSIBILITY, APP_INFO }

    private var pending = Pending.NONE
    private var pendingSince = 0L
    private var current: WeakReference<Dialog>? = null
    private var topTipRequested = false

    // ---------------------------------------------------------------------------------------------
    // State
    // ---------------------------------------------------------------------------------------------

    /** Swipe Gestures are on: Orchard's accessibility service is enabled. */
    @JvmStatic
    fun isEnabled(context: Context): Boolean = OrchardSystem.isServiceEnabled(context)

    /**
     * Whether Android (13+) may block turning the service on until "Allow restricted settings" is
     * chosen in App info. See the class documentation for what can be told.
     */
    @JvmStatic
    fun restrictedSettings(context: Context): RestrictedSettings {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return RestrictedSettings.NOT_RESTRICTED
        val mode = runCatching {
            context.getSystemService(AppOpsManager::class.java)
                ?.unsafeCheckOpNoThrow(OPSTR_ACCESS_RESTRICTED_SETTINGS, Process.myUid(), context.packageName)
        }.getOrNull()
        when (mode) {
            AppOpsManager.MODE_ALLOWED -> return RestrictedSettings.NOT_RESTRICTED
            AppOpsManager.MODE_ERRORED, AppOpsManager.MODE_IGNORED -> return RestrictedSettings.RESTRICTED
        }
        val source = runCatching {
            context.packageManager.getInstallSourceInfo(context.packageName).packageSource
        }.getOrNull()
        return when (source) {
            PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE,
            PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE,
            -> RestrictedSettings.RESTRICTED

            PackageInstaller.PACKAGE_SOURCE_STORE -> RestrictedSettings.NOT_RESTRICTED
            else -> RestrictedSettings.UNKNOWN
        }
    }

    /**
     * Where Android's "restricted setting" block for apps installed from a file stands:
     * [BLOCKED_UNSEEN] the switch is blocked and Android has not shown its "Restricted setting"
     * message yet (App info has no "Allow restricted settings" entry until it has);
     * [CAN_ALLOW] the message was shown, so App info > the three dots > "Allow restricted settings"
     * is there now; [NONE] not blocked (or not known).
     */
    enum class RestrictedStage { NONE, BLOCKED_UNSEEN, CAN_ALLOW }

    @JvmStatic
    fun restrictedStage(context: Context): RestrictedStage {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return RestrictedStage.NONE
        val mode = runCatching {
            context.getSystemService(AppOpsManager::class.java)
                ?.unsafeCheckOpNoThrow(OPSTR_ACCESS_RESTRICTED_SETTINGS, Process.myUid(), context.packageName)
        }.getOrNull()
        when (mode) {
            AppOpsManager.MODE_ERRORED -> return RestrictedStage.BLOCKED_UNSEEN
            AppOpsManager.MODE_IGNORED -> return RestrictedStage.CAN_ALLOW
            AppOpsManager.MODE_ALLOWED -> return RestrictedStage.NONE
        }
        // Newer Android (15+) doesn't let an app read this state at all, and the setup then
        // behaved as if nothing was blocked: it sent people to a greyed-out switch and left
        // them to work out the rest. Go by where Orchard was installed from and by what has
        // happened so far in the setup instead.
        if (restrictedSettings(context) == RestrictedSettings.NOT_RESTRICTED) return RestrictedStage.NONE
        if (isEnabled(context)) return RestrictedStage.NONE
        val p = prefs(context)
        return when {
            p.getBoolean(KEY_ALLOW_TRIED, false) -> RestrictedStage.NONE
            p.getBoolean(KEY_DENIED_SEEN, false) -> RestrictedStage.CAN_ALLOW
            else -> RestrictedStage.BLOCKED_UNSEEN
        }
    }

    /** Back from Android's switch with it still off: Android has shown its "denied" message. */
    @JvmStatic
    fun noteDenied(context: Context) {
        runCatching {
            prefs(context).edit().putBoolean(KEY_DENIED_SEEN, true).putBoolean(KEY_ALLOW_TRIED, false).apply()
        }
    }

    /** Back from App info, where "Allow restricted settings" is: the switch should work now. */
    @JvmStatic
    fun noteAllowTried(context: Context) {
        runCatching { prefs(context).edit().putBoolean(KEY_ALLOW_TRIED, true).apply() }
    }

    /** Whether to explain "Allow restricted settings" when the service is still off after a try. */
    @JvmStatic
    fun mayNeedRestrictedSettings(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            restrictedSettings(context) != RestrictedSettings.NOT_RESTRICTED

    /** The service was just turned on through the setup: the top-edge strips go on with it. */
    @JvmStatic
    fun onEnabled(context: Context) {
        runCatching { PreferenceManager.getInstance(context).iosEdgeSwipeEverywhere.set(true) }
    }

    /** Opens Orchard's App info page (for ⋮ › "Allow restricted settings"). */
    @JvmStatic
    fun openAppInfo(context: Context): Boolean = try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    } catch (e: Exception) {
        Log.w(TAG, "No App info screen", e)
        false
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun wasOffered(context: Context): Boolean =
        runCatching { prefs(context).getBoolean(KEY_OFFERED, false) }.getOrDefault(false)

    /** The setup screen covers Swipe Gestures: the one-time alert about them isn't needed. */
    fun markOfferedBySetup(context: Context) = markOffered(context)

    private fun markOffered(context: Context) {
        runCatching { prefs(context).edit().putBoolean(KEY_OFFERED, true).apply() }
    }

    private fun wasTopTipShown(context: Context): Boolean =
        runCatching { prefs(context).getBoolean(KEY_TOP_TIP_SHOWN, false) }.getOrDefault(false)

    private fun markTopTipShown(context: Context) {
        runCatching { prefs(context).edit().putBoolean(KEY_TOP_TIP_SHOWN, true).apply() }
    }

    /**
     * The onboarding offer is still to come, one of its alerts is showing, or the user is in
     * Settings in the middle of it: the first-run gesture tips wait for it.
     */
    @JvmStatic
    fun isOfferPending(context: Context): Boolean =
        current?.get()?.isShowing == true ||
            pending != Pending.NONE ||
            (!wasOffered(context) && !isEnabled(context))

    // ---------------------------------------------------------------------------------------------
    // Launcher hooks
    // ---------------------------------------------------------------------------------------------

    /**
     * Call once per launcher activity (onCreate): brings the setup back to the screen when the user
     * returns from Android's settings, and makes the one-time onboarding offer.
     */
    @MainThread
    fun attach(launcher: Launcher) {
        launcher.lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && pending != Pending.NONE) {
                    launcher.dragLayer?.postDelayed({ handleReturn(launcher) }, RETURN_DELAY_MS)
                } else if (event == Lifecycle.Event.ON_RESUME) {
                    launcher.dragLayer?.postDelayed({ noticeIfTurnedOff(launcher) }, OFF_NOTICE_DELAY_MS)
                }
            },
        )
        offerIfNeeded(launcher)
    }

    /**
     * Android can switch an accessibility service off by itself (after some updates, when the
     * app was force-stopped or crashed, battery "optimisations" on some phones...). Then swipes
     * from the top inside apps open Android's own panels again and nothing explains why. If
     * Swipe Gestures were on before and are off now, say so on the Home Screen (at most once a
     * day) and offer to turn them back on.
     */
    private fun noticeIfTurnedOff(launcher: Launcher) {
        val p = runCatching { prefs(launcher) }.getOrNull() ?: return
        if (isEnabled(launcher)) {
            if (!p.getBoolean(KEY_WAS_ENABLED, false)) p.edit().putBoolean(KEY_WAS_ENABLED, true).apply()
            return
        }
        if (!p.getBoolean(KEY_WAS_ENABLED, false)) {
            offerAgainIfDue(launcher, p)
            return
        }
        val now = System.currentTimeMillis()
        val last = p.getLong(KEY_OFF_NOTICE_AT, 0L)
        if (last != 0L && now - last in 0 until OFF_NOTICE_INTERVAL_MS) return
        if (!canShowNow(launcher)) return
        p.edit().putLong(KEY_OFF_NOTICE_AT, now).apply()
        runCatching {
            show(
                launcher,
                launcher.getString(R.string.ios_gestures_off_title),
                launcher.getString(R.string.ios_gestures_off_message),
                IosAlert.Action(launcher.getString(R.string.ios_gestures_off_turn_on), IosAlert.Style.BOLD) {
                    startSetup(launcher)
                },
                IosAlert.Action(launcher.getString(R.string.ios_gestures_not_now)),
            )
        }.onFailure { Log.e(TAG, "Failed to show the gestures-off notice", it) }
    }

    /** "Not Now" at the first offer: asked again after a few days, a limited number of times. */
    private fun offerAgainIfDue(launcher: Launcher, p: android.content.SharedPreferences) {
        if (!wasOffered(launcher) || current?.get()?.isShowing == true) return
        val count = p.getInt(KEY_REOFFER_COUNT, 0)
        if (count >= MAX_REOFFERS) return
        val now = System.currentTimeMillis()
        val since = p.getLong(KEY_REOFFER_AT, 0L)
        if (since == 0L) {
            // Start counting from the first time the home screen is seen after "Not Now".
            p.edit().putLong(KEY_REOFFER_AT, now).apply()
            return
        }
        if (now - since in 0 until REOFFER_INTERVAL_MS) return
        if (!canShowNow(launcher)) return
        p.edit().putLong(KEY_REOFFER_AT, now).putInt(KEY_REOFFER_COUNT, count + 1).apply()
        runCatching { showIntro(launcher) }
            .onFailure { Log.e(TAG, "Failed to show the Swipe Gestures offer again", it) }
    }

    /**
     * The onboarding item: once, after the first-run layout and the wallpaper offer, before the
     * gesture tips. Skipped when Swipe Gestures are already on. "Not Now" skips it for good (it
     * stays in Settings › Control Center).
     */
    private fun offerIfNeeded(launcher: Launcher) {
        if (wasOffered(launcher) || isEnabled(launcher)) return
        launcher.lifecycleScope.launch {
            val offerScope = this
            launcher.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(OFFER_DELAY_MS)
                var attempts = 0
                while (!wasOffered(launcher) && attempts++ < MAX_ATTEMPTS_PER_RESUME) {
                    if (isEnabled(launcher)) {
                        markOffered(launcher)
                        break
                    }
                    if (canShowNow(launcher)) {
                        runCatching { showIntro(launcher) }
                            .onSuccess { markOffered(launcher) }
                            .onFailure { Log.e(TAG, "Failed to show the Swipe Gestures offer", it) }
                        break
                    }
                    delay(RETRY_DELAY_MS)
                }
                if (wasOffered(launcher)) offerScope.cancel()
            }
        }
    }

    /**
     * Android took a swipe that started on the (hidden) status bar of the Home Screen and opened
     * its own shade, which Orchard can't put away without the accessibility service. Once that
     * shade is gone, a one-time tip suggests Swipe Gestures.
     */
    @MainThread
    fun onTopSwipeTakenBySystem(launcher: Launcher) {
        if (topTipRequested || wasTopTipShown(launcher) || isEnabled(launcher)) return
        topTipRequested = true
        launcher.lifecycleScope.launch {
            try {
                repeat(TIP_MAX_POLLS) {
                    delay(TIP_POLL_MS)
                    if (wasTopTipShown(launcher) || isEnabled(launcher)) return@launch
                    // Window focus back on an idle Home Screen = Android's shade is closed.
                    if (canShowNow(launcher)) {
                        runCatching { showTopEdgeTip(launcher) }
                            .onSuccess { markTopTipShown(launcher) }
                            .onFailure { Log.e(TAG, "Failed to show the top edge tip", it) }
                        return@launch
                    }
                }
            } finally {
                topTipRequested = false
            }
        }
    }

    /** Only on a visible, idle Home Screen, never over another dialog, folder, drag, ... */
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
            !OrchardDefaultHome.isOfferPending(launcher) &&
            !IosWallpaper.isOfferPending(launcher) &&
            !RemoveAppDialog.isShowing() &&
            current?.get()?.isShowing != true

    // ---------------------------------------------------------------------------------------------
    // Steps (launcher)
    // ---------------------------------------------------------------------------------------------

    private fun showIntro(launcher: Launcher) {
        show(
            launcher,
            launcher.getString(R.string.ios_gestures_title),
            launcher.getString(
                R.string.ios_gestures_intro_message,
                launcher.getString(R.string.ios_system_accessibility_label),
            ),
            IosAlert.Action(launcher.getString(R.string.ios_gestures_set_up), IosAlert.Style.BOLD) {
                openAccessibility(launcher)
            },
            IosAlert.Action(launcher.getString(R.string.ios_gestures_not_now)),
        )
    }

    /** Starts the setup at "turn it on" (the top edge tip, or anything else that already explained why). */
    @MainThread
    fun startSetup(launcher: Launcher) {
        if (isEnabled(launcher)) {
            showAllSet(launcher)
            return
        }
        show(
            launcher,
            launcher.getString(R.string.ios_gestures_turn_on_title),
            launcher.getString(
                R.string.ios_gestures_turn_on_message,
                launcher.getString(R.string.ios_system_accessibility_label),
            ),
            IosAlert.Action(launcher.getString(R.string.ios_gestures_open_accessibility), IosAlert.Style.BOLD) {
                openAccessibility(launcher)
            },
            IosAlert.Action(launcher.getString(R.string.ios_gestures_not_now)),
        )
    }

    private fun openAccessibility(launcher: Launcher) {
        pending = Pending.ACCESSIBILITY
        pendingSince = SystemClock.uptimeMillis()
        if (!OrchardSystem.openAccessibilitySettings(launcher)) pending = Pending.NONE
    }

    private fun goToAppInfo(launcher: Launcher) {
        pending = Pending.APP_INFO
        pendingSince = SystemClock.uptimeMillis()
        if (!openAppInfo(launcher)) pending = Pending.NONE
    }

    /** Back in the launcher after Accessibility / App info. */
    private fun handleReturn(launcher: Launcher) {
        val was = pending
        if (was == Pending.NONE) return
        if (SystemClock.uptimeMillis() - pendingSince > PENDING_TIMEOUT_MS) {
            pending = Pending.NONE
            return
        }
        // Paused again meanwhile: the next resume handles it.
        if (launcher.isDestroyed || launcher.isFinishing || !launcher.hasBeenResumed()) return
        pending = Pending.NONE
        when {
            isEnabled(launcher) -> {
                onEnabled(launcher)
                showAllSet(launcher)
            }

            was == Pending.APP_INFO -> showTurnOnAgain(launcher)
            mayNeedRestrictedSettings(launcher) -> showRestricted(launcher)
            else -> showNotYet(launcher)
        }
    }

    private fun showRestricted(launcher: Launcher) {
        show(
            launcher,
            launcher.getString(R.string.ios_gestures_restricted_title),
            launcher.getString(R.string.ios_gestures_restricted_message),
            IosAlert.Action(launcher.getString(R.string.ios_gestures_open_app_info), IosAlert.Style.BOLD) {
                goToAppInfo(launcher)
            },
            IosAlert.Action(launcher.getString(R.string.ios_gestures_try_again)) { openAccessibility(launcher) },
            IosAlert.Action(launcher.getString(R.string.ios_gestures_not_now)),
        )
    }

    private fun showTurnOnAgain(launcher: Launcher) {
        show(
            launcher,
            launcher.getString(R.string.ios_gestures_again_title),
            launcher.getString(
                R.string.ios_gestures_again_message,
                launcher.getString(R.string.ios_system_accessibility_label),
            ),
            IosAlert.Action(launcher.getString(R.string.ios_gestures_open_accessibility), IosAlert.Style.BOLD) {
                openAccessibility(launcher)
            },
            IosAlert.Action(launcher.getString(R.string.ios_gestures_not_now)),
        )
    }

    private fun showNotYet(launcher: Launcher) {
        show(
            launcher,
            launcher.getString(R.string.ios_gestures_not_yet_title),
            launcher.getString(R.string.ios_gestures_not_yet_message),
            IosAlert.Action(launcher.getString(R.string.ios_gestures_try_again), IosAlert.Style.BOLD) {
                openAccessibility(launcher)
            },
            IosAlert.Action(launcher.getString(R.string.ios_gestures_not_now)),
        )
    }

    private fun showAllSet(launcher: Launcher) {
        show(
            launcher,
            launcher.getString(R.string.ios_gestures_all_set_title),
            launcher.getString(R.string.ios_gestures_all_set_message),
            IosAlert.Action(launcher.getString(R.string.ios_gestures_ok), IosAlert.Style.BOLD),
        )
    }

    private fun showTopEdgeTip(launcher: Launcher) {
        show(
            launcher,
            launcher.getString(R.string.ios_gestures_top_tip_title),
            launcher.getString(R.string.ios_gestures_top_tip_message),
            IosAlert.Action(launcher.getString(R.string.ios_gestures_top_tip_set_up), IosAlert.Style.BOLD) {
                startSetup(launcher)
            },
            IosAlert.Action(launcher.getString(R.string.ios_gestures_not_now)),
        )
    }

    private fun show(launcher: Launcher, title: String, message: String, vararg actions: IosAlert.Action) {
        if (launcher.isFinishing || launcher.isDestroyed) return
        current?.get()?.takeIf { it.isShowing }?.let { runCatching { it.dismiss() } }
        val dialog = IosAlert.create(activity = launcher, title = title, message = message, actions = actions.toList())
        dialog.setOnDismissListener {
            if (current?.get() === dialog) current = null
        }
        current = WeakReference(dialog)
        IosAlert.show(dialog)
    }
}
