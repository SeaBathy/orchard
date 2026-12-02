package app.lawnchair.ios.notifications

import android.app.ActivityOptions
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.runtime.Composable
import app.lawnchair.ios.IosHaptics
import app.lawnchair.ios.PanelHost
import app.lawnchair.ios.PanelProgress
import app.lawnchair.ios.PullDownPanel
import app.lawnchair.ios.motion.IosMotion
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.Launcher
import com.android.launcher3.R

/** What the Notification Center's Compose content asks the panel to do. */
internal interface NotificationCenterActions {
    /** Opens the notification (its content intent) and lets the panel go away. */
    fun open(item: NcNotification)

    /** Sends one of the notification's actions; [reply] is the inline reply text for a reply action. */
    fun runAction(item: NcNotification, action: NcAction, reply: String?)

    fun clear(keys: List<String>)
    fun snooze(keys: List<String>)

    /** The notification settings of [item]'s app (its channel when known). */
    fun openSettings(item: NcNotification)
    fun openAccessSettings()
    fun openDotsSettings()

    /** "Not Now" on the access card: closes the panel (the card comes back next time). */
    fun dismissAccessCard()

    /**
     * "Use Android's Notifications" (on the access card after a "Not Now"): turns the reference design
     * Notification Center off and pulls Android's shade instead, now and from then on.
     */
    fun useAndroidNotifications()
    fun requestClose()

    /** The user drags the open panel by [delta] px (negative = up, towards closed); returns the px used. */
    fun dragBy(delta: Float): Float

    /** The user's drag on the panel ended with [velocity] px/s. */
    fun dragEnd(velocity: Float)

    /** Copies a verification code from a card. */
    fun copyCode(code: String) {}

    /**
     * Whether a reply action shows the inline reply field. Not over other apps: the keyboard's
     * window is below Orchard's overlay window, so a reply action opens the notification instead.
     */
    val supportsInlineReply: Boolean get() = true
}

/**
 * The Orchard Notification Center's state and behaviour, wherever it is shown: over the home screen in
 * the launcher's drag layer ([NotificationCenterView]) or over other apps in Orchard's overlay
 * window (app.lawnchair.ios.system.OverlayPanelHost).
 *
 * The sheet follows the finger 1:1 ([beginDrag] / [trackDrag] / [endDrag]) and settles open or
 * closed by distance / velocity. Progress (0 = closed, 1 = open) is owned here and animated with a
 * spring ([PanelProgress]), so the touch source can drive it directly and it doesn't depend on
 * Compose's frame clock. Swiping up (once the list can't scroll further) or Back closes it;
 * opening a notification closes it (the launcher host once the app is in front, the overlay host
 * right away, [Host.beforeLaunch]).
 */
internal class NotificationCenterPanel(
    private val context: Context,
    private val host: Host,
    /** The launcher, for the same app icons as the home screen; null if it isn't running. */
    launcherProvider: () -> Launcher?,
) : PullDownPanel {

    interface Host : PanelHost {
        /**
         * Something is about to open from the panel (an activity, a notification's or action's
         * activity intent): the overlay host closes the panel now, the launcher keeps it until it
         * is hidden.
         */
        fun beforeLaunch()

        /** Something was started; the launcher host closes the panel once it is hidden. */
        fun onLaunching()

        /** Nothing could be started after all. */
        fun onLaunchFailed()

        /** "Use Android's Notifications" on the access card: pull Android's own notification shade. */
        fun openShade()

        /** See [NotificationCenterActions.supportsInlineReply]. */
        val supportsInlineReply: Boolean
    }

    private val density = context.resources.displayMetrics.density
    private val flingVelocity = FLING_VELOCITY_DP * density
    private val maxAnchor = MAX_ANCHOR_DP * density

    val store = NotificationCenterStore(context, launcherProvider)
    private val progress = PanelProgress(host::applyBackdrop)

    /** Where the sheet's bottom edge starts for the opening swipe, so it doesn't jump to the finger. */
    private var dragAnchor = 0f

    /** Velocity (progress per second) for the next close animation. */
    private var closeVelocity = 0f

    override var isOpen = false
        private set

    private val sheetHeight: Float get() = host.panelHeight.coerceAtLeast(1f)

    private val actions = object : NotificationCenterActions {
        override fun open(item: NcNotification) = openNotification(item)
        override fun runAction(item: NcNotification, action: NcAction, reply: String?) = sendAction(item, action, reply)
        override fun clear(keys: List<String>) = store.dismiss(keys)
        override fun snooze(keys: List<String>) = store.snooze(keys, SNOOZE_MS)
        override fun openSettings(item: NcNotification) = openNotificationSettings(item)
        override fun openAccessSettings() = this@NotificationCenterPanel.openAccessSettings()
        override fun openDotsSettings() = this@NotificationCenterPanel.openDotsSettings()
        override fun dismissAccessCard() = this@NotificationCenterPanel.dismissAccessCard()
        override fun useAndroidNotifications() = this@NotificationCenterPanel.useAndroidNotifications()
        override fun requestClose() = host.requestClose(true)
        override fun dragBy(delta: Float): Float = userDragBy(delta)
        override fun dragEnd(velocity: Float) = userDragEnd(velocity)
        override fun copyCode(code: String) = CodeCopier.copy(context, code)
        override val supportsInlineReply: Boolean get() = host.supportsInlineReply
    }

    // ---------------------------------------------------------------------------------------------
    // Opening / closing
    // ---------------------------------------------------------------------------------------------

    override fun beginDrag(startY: Float) {
        isOpen = true
        dragAnchor = startY.coerceIn(0f, maxAnchor)
        progress.snapTo(0f)
    }

    override fun show() {
        isOpen = true
        dragAnchor = 0f
        progress.snapTo(0f)
        settle(open = true, velocity = 0f)
        IosHaptics.tick(host.anchorView)
    }

    /**
     * Follows a swipe down started by [beginDrag]: [displacement] is how far the finger has moved
     * down, in px. The sheet's bottom edge moves with the finger.
     */
    override fun trackDrag(displacement: Float) {
        if (!isOpen) return
        progress.snapTo(((dragAnchor + displacement) / sheetHeight).coerceIn(0f, 1f))
    }

    /**
     * The swipe that [beginDrag] started ended with [velocity] (px/ms, positive = down): opens
     * fully or closes, depending on the fling or how far it got.
     */
    override fun endDrag(velocity: Float) {
        if (!isOpen) return
        val pxPerSecond = velocity * 1000f
        val open = when {
            pxPerSecond > flingVelocity -> true
            pxPerSecond < -flingVelocity -> false
            else -> progress.value >= OPEN_THRESHOLD
        }
        if (open) {
            settle(open = true, velocity = pxPerSecond / sheetHeight)
            IosHaptics.tick(host.anchorView)
        } else {
            closeVelocity = pxPerSecond / sheetHeight
            host.requestClose(true)
        }
    }

    override fun cancelDrag() = host.requestClose(true)

    private fun userDragBy(delta: Float): Float {
        if (!isOpen || delta == 0f) return 0f
        val before = progress.value.coerceIn(0f, 1f)
        val after = (before + delta / sheetHeight).coerceIn(0f, 1f)
        progress.snapTo(after)
        return (after - before) * sheetHeight
    }

    private fun userDragEnd(velocity: Float) {
        if (!isOpen) return
        val stayOpen = when {
            velocity < -flingVelocity -> false
            velocity > flingVelocity -> true
            else -> progress.value >= STAY_OPEN_THRESHOLD
        }
        if (stayOpen) {
            if (progress.value != 1f) settle(open = true, velocity = velocity / sheetHeight)
        } else {
            closeVelocity = velocity / sheetHeight
            host.requestClose(true)
        }
    }

    override fun performClose(animate: Boolean) {
        if (!isOpen) return
        isOpen = false
        hideKeyboard()
        val velocity = closeVelocity.coerceAtMost(0f)
        closeVelocity = 0f
        if (animate && host.canAnimate) settle(open = false, velocity = velocity) else finishClose()
    }

    private fun finishClose() {
        progress.snapTo(0f)
        host.onPanelClosed()
    }

    /** Springs the progress to open (1) or closed (0, then the host removes the panel); [velocity] in progress/s. */
    private fun settle(open: Boolean, velocity: Float) {
        if (open) {
            progress.settle(1f, velocity, IosMotion.PANEL_OPEN)
        } else {
            progress.settle(0f, velocity, IosMotion.PANEL_CLOSE, ::finishClose)
        }
    }

    override fun cancelAnimation() = progress.cancel()

    override fun onBackPressed() = host.requestClose(true)

    override fun onAttached() = store.start()

    override fun onDetached() {
        progress.cancel()
        store.stop()
    }

    private fun hideKeyboard() {
        val token = host.anchorView?.windowToken ?: return
        runCatching {
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
        }
    }

    @Composable
    override fun Content() {
        NotificationCenterScreen(
            store = store,
            progress = { progress.value },
            actions = actions,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Notifications
    // ---------------------------------------------------------------------------------------------

    private fun openNotification(item: NcNotification) {
        if (!isOpen) return
        // A locked app's notification asks for the fingerprint / screen lock first.
        app.lawnchair.ios.IosAppLock.whenUnlocked(context, item.packageName, item.appName) { openUnlockedNotification(item) }
    }

    private fun openUnlockedNotification(item: NcNotification) {
        if (!isOpen) return
        val intent = item.contentIntent
        val sent = if (intent != null) sendPendingIntent(intent, null) else launchApp(item)
        if (!sent) {
            Toast.makeText(context, R.string.activity_not_found, Toast.LENGTH_SHORT).show()
            return
        }
        // The shade cancels auto-cancel notifications on click; do the same (while the store
        // still runs: the overlay host may take the panel away right below).
        if (item.autoCancel && item.clearable) store.dismiss(listOf(item.key))
        // In the same frame as the send: the overlay closes as the app comes up (its window is
        // still on screen while it animates out, so the send above counts as from a visible window).
        host.beforeLaunch()
        onLaunching()
    }

    private fun sendAction(item: NcNotification, action: NcAction, reply: String?) {
        if (!isOpen) return
        val replyInput = action.replyInput
        val fillIn = if (reply != null && replyInput != null) {
            Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND).also { intent ->
                val results = Bundle().apply { putCharSequence(replyInput.resultKey, reply) }
                RemoteInput.addResultsToIntent(action.remoteInputs.toTypedArray(), intent, results)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
                }
            }
        } else {
            null
        }
        if (!sendPendingIntent(action.intent, fillIn)) {
            Toast.makeText(context, R.string.activity_not_found, Toast.LENGTH_SHORT).show()
            return
        }
        hideKeyboard()
        // Actions that open an app close the panel (the launcher host when it stops, the overlay
        // host right away); background ones (mark as read, archive, reply...) leave it open, like
        // The reference design. Before Android 12 there is no telling, so the overlay closes for every action.
        val opensActivity = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || action.intent.isActivity
        if (opensActivity) host.beforeLaunch()
    }

    /**
     * Sends [intent] as the user's tap: the launcher is in front (or the overlay is on screen and
     * Orchard is bound as an accessibility service), so it lets the target start an activity from
     * the background (needed on Android 14+, where the sender has to opt in).
     */
    private fun sendPendingIntent(intent: PendingIntent, fillIn: Intent?): Boolean = try {
        intent.send(context, 0, fillIn, null, null, null, launchOptions())
        true
    } catch (e: PendingIntent.CanceledException) {
        Log.w(TAG, "Pending intent was cancelled", e)
        false
    } catch (e: RuntimeException) {
        Log.w(TAG, "Could not send pending intent", e)
        false
    }

    @Suppress("DEPRECATION")
    private fun launchOptions(): Bundle? {
        val options = ActivityOptions.makeBasic()
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> options.setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
            )

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> options.setPendingIntentBackgroundActivityLaunchAllowed(true)
        }
        return options.toBundle()
    }

    /** A notification without a content intent: opens its app. */
    private fun launchApp(item: NcNotification): Boolean = runCatching {
        val apps = context.getSystemService(LauncherApps::class.java) ?: return@runCatching false
        val activity = apps.getActivityList(item.packageName, item.user).firstOrNull() ?: return@runCatching false
        apps.startMainActivity(activity.componentName, item.user, null, launchOptions())
        true
    }.getOrDefault(false)

    private fun openNotificationSettings(item: NcNotification) {
        if (!isOpen) return
        val channelId = item.channelId
        val intents = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (channelId != null) {
                    add(
                        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, item.packageName)
                            .putExtra(Settings.EXTRA_CHANNEL_ID, channelId),
                    )
                }
                add(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, item.packageName))
            }
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${item.packageName}")))
        }
        startFirst(intents)
    }

    private fun openAccessSettings() {
        if (!isOpen) return
        val component = NotificationCenterAccess.listenerComponent(context).flattenToString()
        val intents = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component),
                )
            }
            add(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    .putExtra(EXTRA_FRAGMENT_HIGHLIGHT_KEY, component)
                    .putExtra(EXTRA_FRAGMENT_ARGS, Bundle().apply { putString(EXTRA_FRAGMENT_HIGHLIGHT_KEY, component) }),
            )
        }
        startFirst(intents)
    }

    private fun openDotsSettings() {
        if (!isOpen) return
        val highlight = Bundle().apply { putString(EXTRA_FRAGMENT_HIGHLIGHT_KEY, "notification_badging") }
        startFirst(
            listOf(
                Intent(ACTION_NOTIFICATION_SETTINGS).putExtra(EXTRA_FRAGMENT_ARGS, highlight),
                Intent(Settings.ACTION_SETTINGS),
            ),
        )
    }

    private fun dismissAccessCard() {
        // Only closes: the next swipe brings the card back (with the "Use Android's
        // Notifications" link), Android's shade never takes over by itself.
        NotificationCenterAccess.setCardDismissed(context, true)
        host.requestClose(true)
    }

    private fun useAndroidNotifications() {
        // Off first: the hosts' openShade (and every later swipe) then goes to Android's shade.
        PreferenceManager.getInstance(context).iosNotificationCenter.set(false)
        host.requestClose(true)
        host.openShade()
        Toast.makeText(context, R.string.ios_nc_use_android_toast, Toast.LENGTH_LONG).show()
    }

    /** Starts the first of [intents] that resolves; the panel closes first (overlay) or once hidden. */
    private fun startFirst(intents: List<Intent>) {
        host.beforeLaunch()
        onLaunching()
        val started = intents.any { tryStart(it) }
        if (!started) {
            Toast.makeText(context, R.string.activity_not_found, Toast.LENGTH_SHORT).show()
            host.onLaunchFailed()
        }
    }

    private fun tryStart(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "Not allowed to start $intent", e)
        false
    }

    private fun onLaunching() {
        hideKeyboard()
        host.onLaunching()
    }

    private companion object {
        const val TAG = "NotificationCenter"

        const val FLING_VELOCITY_DP = 500f

        /** The sheet's edge starts at most this far down for the opening swipe (status bar area). */
        const val MAX_ANCHOR_DP = 48f

        /**
         * A released swipe-down opens the panel past this progress (or with a downward fling):
         * about a sixth of the screen, like the reference design (the progress includes the start in the status bar).
         */
        const val OPEN_THRESHOLD = 0.18f

        /** Dragging the open panel up closes it below this progress (or with an upward fling). */
        const val STAY_OPEN_THRESHOLD = 0.88f

        // Springs: IosMotion.PANEL_OPEN (a hint of bounce with a fling) / PANEL_CLOSE (faster,
        // critically damped), shared with Control Center, Spotlight and the Today View.

        const val SNOOZE_MS = 60 * 60 * 1000L

        const val ACTION_NOTIFICATION_SETTINGS = "android.settings.NOTIFICATION_SETTINGS"
        const val EXTRA_FRAGMENT_ARGS = ":settings:fragment_args"
        const val EXTRA_FRAGMENT_HIGHLIGHT_KEY = ":settings:fragment_args_key"
    }
}
