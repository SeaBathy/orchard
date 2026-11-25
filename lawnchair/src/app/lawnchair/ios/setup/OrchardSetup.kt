package app.lawnchair.ios.setup

import android.app.Activity
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.lawnchair.ios.IosFirstRunSetup
import app.lawnchair.ios.notifications.NotificationCenterAccess
import app.lawnchair.ios.system.OrchardDefaultHome
import app.lawnchair.ios.system.OrchardGestureSetup
import app.lawnchair.ios.system.OrchardSystem
import com.android.launcher3.Launcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "Set Up Orchard": everything Android has to be asked for before all of Orchard works,
 * in one place ([OrchardSetupActivity]) instead of one alert after the other.
 *
 * Needed: being the Home app, Swipe Gestures (the accessibility service) and notification
 * access. Optional: the brightness slider and Do Not Disturb. Each is a switch on one of
 * Android's own screens; the setup opens them one by one and ticks them off.
 */
object OrchardSetup {

    private const val TAG = "OrchardSetup"
    private const val PREFS = "orchard_setup"
    private const val KEY_SHOWN = "shown"
    private const val SHOW_DELAY_MS = 900L
    private const val RETRY_MS = 700L
    private const val MAX_TRIES = 60

    enum class Step(val needed: Boolean) {
        HOME(true),
        GESTURES(true),
        NOTIFICATIONS(true),
        SWITCHES(false),
        LOCK_SCREEN(false),
        BRIGHTNESS(false),
        FOCUS(false),
        ;

        /** Turned on inside Orchard (a setting of its own), not on one of Android's screens. */
        val inApp: Boolean get() = this == LOCK_SCREEN
    }

    /** Turns an [Step.inApp] step on. */
    fun turnOn(context: Context, step: Step) {
        if (step == Step.LOCK_SCREEN) {
            runCatching { app.lawnchair.preferences.PreferenceManager.getInstance(context).iosLockScreen.set(true) }
        }
    }

    fun isDone(context: Context, step: Step): Boolean = runCatching {
        when (step) {
            Step.HOME -> OrchardDefaultHome.isDefault(context)
            Step.GESTURES -> OrchardSystem.isServiceEnabled(context)
            Step.NOTIFICATIONS -> NotificationCenterAccess.isGranted(context)
            Step.SWITCHES -> app.lawnchair.ios.system.OrchardSwitchesHelper.isInstalled(context)
            Step.LOCK_SCREEN -> app.lawnchair.preferences.PreferenceManager.getInstance(context).iosLockScreen.get()
            Step.BRIGHTNESS -> Settings.System.canWrite(context)
            Step.FOCUS ->
                context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
        }
    }.getOrDefault(false)

    /** Something Orchard needs is still off. */
    @JvmStatic
    fun isNeeded(context: Context): Boolean = Step.entries.any { it.needed && !isDone(context, it) }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun wasShown(context: Context): Boolean =
        runCatching { prefs(context).getBoolean(KEY_SHOWN, false) }.getOrDefault(true)

    internal fun markShown(context: Context) {
        runCatching { prefs(context).edit().putBoolean(KEY_SHOWN, true).apply() }
    }

    /**
     * The setup screen is still to come: the first-run alerts (Home app, wallpaper, the reference design
     * Gestures, tips) wait for it.
     */
    @JvmStatic
    fun isPending(context: Context): Boolean = !wasShown(context) && isNeeded(context)

    @JvmStatic
    fun intent(context: Context): Intent = Intent(context, OrchardSetupActivity::class.java)

    /** Extra: open straight into "Turn On All" (after the Home step closed the screen). */
    internal const val EXTRA_CONTINUE = "continue"

    private const val CONTINUE_WINDOW_MS = 2 * 60_000L
    private const val CONTINUE_DELAY_MS = 450L

    /** Uptime at which the Home step was opened during "Turn On All"; 0 = not waiting. */
    private var homeStepOpenedAt = 0L

    internal fun onHomeStepOpened(walking: Boolean) {
        homeStepOpenedAt = if (walking) android.os.SystemClock.uptimeMillis() else 0L
    }

    /** The setup screen is in front again by itself: nothing for the launcher to reopen. */
    internal fun onSetupResumed() {
        homeStepOpenedAt = 0L
        awaiting = null
    }

    /** The step whose Android screen the setup opened, so Orchard can come back when it is on. */
    private var awaiting: Step? = null
    private var awaitingSince = 0L

    internal fun awaitTurnOn(step: Step) {
        awaiting = step
        awaitingSince = android.os.SystemClock.uptimeMillis()
    }

    /**
     * Android just connected Orchard's accessibility service ([gestures]) or its notification
     * listener: if the setup sent the user to that switch, the setup comes back to the front by
     * itself, so nobody has to find their way back from Android's Settings.
     */
    @JvmStatic
    fun onTurnedOn(context: Context, gestures: Boolean) {
        val step = if (gestures) Step.GESTURES else Step.NOTIFICATIONS
        if (awaiting != step) return
        awaiting = null
        if (android.os.SystemClock.uptimeMillis() - awaitingSince > CONTINUE_WINDOW_MS * 3) return
        val app = context.applicationContext
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            runCatching {
                app.startActivity(
                    intent(app).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    ),
                )
            }.onFailure { Log.w(TAG, "Could not come back to the setup", it) }
        }, 500L)
    }

    /**
     * Call once per launcher activity. Opens the setup at the first start ([maybeShow]) and
     * brings it back when choosing Orchard as the Home app closed it mid-way.
     */
    @MainThread
    fun attach(launcher: Launcher) {
        launcher.lifecycle.addObserver(
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event != Lifecycle.Event.ON_RESUME) return@LifecycleEventObserver
                val since = homeStepOpenedAt
                if (since == 0L) return@LifecycleEventObserver
                homeStepOpenedAt = 0L
                val recent = android.os.SystemClock.uptimeMillis() - since < CONTINUE_WINDOW_MS
                if (!recent || !isDone(launcher, Step.HOME) || !isNeeded(launcher)) return@LifecycleEventObserver
                launcher.dragLayer?.postDelayed({
                    if (!launcher.isFinishing && !launcher.isDestroyed) {
                        runCatching { launcher.startActivity(intent(launcher).putExtra(EXTRA_CONTINUE, true)) }
                            .onFailure { Log.e(TAG, "Could not reopen the setup", it) }
                    }
                }, CONTINUE_DELAY_MS)
            },
        )
        maybeShow(launcher)
    }

    /**
     * Call once per launcher activity: opens the setup the first time the home screen is up
     * (also after an update from a version without it, if something needed is off).
     */
    @MainThread
    fun maybeShow(launcher: Launcher) {
        if (!isPending(launcher)) return
        launcher.lifecycleScope.launch {
            launcher.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(SHOW_DELAY_MS)
                var tries = 0
                while (isPending(launcher) && tries++ < MAX_TRIES) {
                    val ready = !launcher.isFinishing &&
                        launcher.hasWindowFocus() &&
                        !launcher.isWorkspaceLoading &&
                        !IosFirstRunSetup.isLayingOut
                    if (ready) {
                        markShown(launcher)
                        // The setup covers these two: no alert about them right after it.
                        OrchardDefaultHome.deferForSetup(launcher)
                        OrchardGestureSetup.markOfferedBySetup(launcher)
                        runCatching { launcher.startActivity(intent(launcher)) }
                            .onFailure { Log.e(TAG, "Could not open the setup", it) }
                        break
                    }
                    delay(RETRY_MS)
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Opening Android's screens
    // ---------------------------------------------------------------------------------------------

    /** Opens Android's screen for [step]. [roleRequest] takes the "choose your Home app" question. */
    fun open(activity: Activity, step: Step, roleRequest: ActivityResultLauncher<Intent>): Boolean = runCatching {
        when (step) {
            Step.HOME -> openHome(activity, roleRequest)
            Step.GESTURES -> OrchardSystem.openAccessibilitySettings(activity)
            Step.NOTIFICATIONS -> openNotificationAccess(activity)
            Step.SWITCHES -> {
                app.lawnchair.ios.system.OrchardSwitchesHelper.install(activity)
                true
            }
            Step.LOCK_SCREEN -> {
                turnOn(activity, step)
                true
            }
            Step.BRIGHTNESS -> startFirst(
                activity,
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${activity.packageName}")),
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS),
            )
            Step.FOCUS -> startFirst(activity, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
    }.getOrElse {
        Log.e(TAG, "Could not open the screen for $step", it)
        false
    }

    private fun openHome(activity: Activity, roleRequest: ActivityResultLauncher<Intent>): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roles = activity.getSystemService(RoleManager::class.java)
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
                roleRequest.launch(roles.createRequestRoleIntent(RoleManager.ROLE_HOME))
                return true
            }
        }
        return startFirst(activity, Intent(Settings.ACTION_HOME_SETTINGS))
    }

    private fun openNotificationAccess(activity: Activity): Boolean {
        val component = NotificationCenterAccess.listenerComponent(activity).flattenToString()
        val intents = ArrayList<Intent>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            intents += Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
        }
        intents += Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        return startFirst(activity, *intents.toTypedArray())
    }

    private fun startFirst(activity: Activity, vararg intents: Intent): Boolean {
        for (intent in intents) {
            try {
                activity.startActivity(intent)
                return true
            } catch (e: ActivityNotFoundException) {
                // Try the next one.
            } catch (e: SecurityException) {
                // Try the next one.
            }
        }
        return false
    }
}
