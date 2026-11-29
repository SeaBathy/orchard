package app.lawnchair.ios.system

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import app.lawnchair.ios.lockscreen.LockCover
import app.lawnchair.preferences.PreferenceChangeListener
import app.lawnchair.preferences.PreferenceManager

/**
 * Orchard's accessibility service. Opt-in (the user turns it on in Android's Accessibility
 * settings after the explanation in Settings > Lock Screen) and deliberately blind:
 *
 * - It subscribes to no accessibility events (`accessibilityEventTypes` is not declared, so it is
 *   0, and [onServiceConnected] forces it to 0 again) and `canRetrieveWindowContent` is false, so
 *   it never sees what is on screen, what is typed or which app is open. [onAccessibilityEvent]
 *   is empty and nothing is logged.
 * - Being bound by the system is what it is for:
 *   1. **Lock screen.** AccessibilityManagerService binds accessibility services with
 *      `Context.BIND_ALLOW_BACKGROUND_ACTIVITY_STARTS` (AccessibilityServiceConnection.bindLocked,
 *      AOSP main), which grants the bound process a background-activity-start token. That is the
 *      "app is bound by a service that has been granted permission to start background
 *      activities" exemption in the Android docs (Restrictions on starting activities from the
 *      background), and it applies to plain `startActivity` calls from this process on
 *      Android 10-16. While Orchard is the default home app it is exempt anyway ("Home app" in
 *      BackgroundActivityStartController), the binding covers the other case and keeps the
 *      process alive. Manifest receivers can't get SCREEN_OFF, so the service also holds the
 *      runtime SCREEN_OFF receiver that shows the cover ([LockCover.onScreenOff]). That
 *      receiver is the only thing running while the screen is on and the phone unlocked.
 *   2. **Edge gestures.** Touch-only overlay strips (TYPE_ACCESSIBILITY_OVERLAY) at the screen
 *      edges for Control Center / Notification Center, see [OrchardEdgeGestures]; with "Swipe
 *      from Top Edge Everywhere" two strips along the top edge open them from the very top, on the
 *      home screen and over other apps (in an overlay window), see [OrchardTopEdgePanels] and
 *      [OverlayPanelHost]. The strips only ever see touches on themselves.
 *   3. **Global actions** for Control Center (lock screen, screenshot), see [OrchardSystem].
 */
class OrchardAccessibilityService : AccessibilityService() {

    private var prefs: PreferenceManager? = null
    private var screenOffReceiver: BroadcastReceiver? = null
    private val lockScreenPrefListener = PreferenceChangeListener { updateScreenOffReceiver() }
    private val appLockPrefListener = PreferenceChangeListener { updateAppLockEvents() }
    private var appLockScreenOffReceiver: BroadcastReceiver? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // Turned on from "Set Up Orchard": back to it without the user having to find the way.
        app.lawnchair.ios.setup.OrchardSetup.onTurnedOn(this, true)
        val prefs = PreferenceManager.getInstance(this)
        this.prefs = prefs
        prefs.iosLockScreen.addListener(lockScreenPrefListener)
        updateScreenOffReceiver()
        prefs.iosAppLockEverywhere.addListener(appLockPrefListener)
        prefs.iosAppLockProtect.addListener(appLockPrefListener)
        updateAppLockEvents()
        OrchardEdgeGestures.attach(this)
        OrchardTopEdgePanels.attach(this)
    }

    @MainThread
    private fun updateScreenOffReceiver() {
        val wanted = prefs?.iosLockScreen?.get() == true
        val current = screenOffReceiver
        if (wanted && current == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_SCREEN_OFF) {
                        LockCover.onScreenOff(this@OrchardAccessibilityService)
                    }
                }
            }
            // SCREEN_OFF is a protected broadcast only the system can send.
            ContextCompat.registerReceiver(
                this,
                receiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_EXPORTED,
            )
            screenOffReceiver = receiver
        } else if (!wanted && current != null) {
            runCatching { unregisterReceiver(current) }
            screenOffReceiver = null
        }
    }

    /**
     * Whatever the XML says, the service receives no accessibility events at all, unless the user
     * turned on "Lock From Everywhere" or "Lock Settings and Uninstalling" for Locked Apps: then it is told when another window comes
     * to the front (which app, never what is in it), see [app.lawnchair.ios.IosAppLockGuard].
     */
    @MainThread
    private fun updateAppLockEvents() {
        val wanted = prefs?.iosAppLockEverywhere?.get() == true || prefs?.iosAppLockProtect?.get() == true
        val types = if (wanted) AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED else 0
        serviceInfo?.let { info ->
            if (info.eventTypes != types) {
                info.eventTypes = types
                serviceInfo = info
            }
        }
        val current = appLockScreenOffReceiver
        if (wanted && current == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    app.lawnchair.ios.IosAppLockGuard.onScreenOff()
                }
            }
            ContextCompat.registerReceiver(
                this,
                receiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_EXPORTED,
            )
            appLockScreenOffReceiver = receiver
        } else if (!wanted && current != null) {
            runCatching { unregisterReceiver(current) }
            appLockScreenOffReceiver = null
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        OrchardEdgeGestures.onDisplayChanged()
        OrchardTopEdgePanels.onConfigurationChanged()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        tearDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        tearDown()
        super.onDestroy()
    }

    private fun tearDown() {
        prefs?.iosLockScreen?.removeListener(lockScreenPrefListener)
        prefs?.iosAppLockEverywhere?.removeListener(appLockPrefListener)
        prefs?.iosAppLockProtect?.removeListener(appLockPrefListener)
        appLockScreenOffReceiver?.let { runCatching { unregisterReceiver(it) } }
        appLockScreenOffReceiver = null
        prefs = null
        screenOffReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenOffReceiver = null
        // Strips and an open overlay panel first, while the window token is still valid.
        OrchardTopEdgePanels.detach(this)
        OrchardEdgeGestures.detach(this)
        if (instance === this) instance = null
    }

    /**
     * Only called while one of the two Locked Apps protections is on, and only for a window coming to the front.
     * The app's package and the window's class name are all that is looked at; nothing is logged.
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val packageName = event.packageName?.toString() ?: return
        app.lawnchair.ios.IosAppLockGuard.onWindow(this, packageName, event.className?.toString())
    }

    override fun onInterrupt() = Unit

    companion object {
        /** The connected service, or null while it is turned off. Main thread only. */
        @SuppressLint("StaticFieldLeak")
        @Volatile
        internal var instance: OrchardAccessibilityService? = null
            private set
    }
}
