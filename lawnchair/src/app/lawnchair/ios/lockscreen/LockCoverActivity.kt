package app.lawnchair.ios.lockscreen

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.lawnchair.ios.statusbar.IosStatusBarSignals
import app.lawnchair.ios.statusbar.IosStatusBarView
import app.lawnchair.ios.system.OrchardEdgeGestures
import app.lawnchair.ios.system.OrchardSystem
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.Utilities
import com.android.launcher3.notification.NotificationListener
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel

/**
 * Orchard's Orchard lock screen ([LockCoverScreen]): a purely visual cover shown when locked
 * (showWhenLocked) on top of Android's real keyguard, which stays in charge.
 *
 * - **Unlocking** always goes through the system: [KeyguardManager.requestDismissKeyguard] shows
 *   Android's bouncer (PIN / pattern / password, with fingerprint or face where the device offers
 *   them there); without a secure lock it dismisses the keyguard right away. Orchard never asks
 *   for or checks credentials.
 * - **Leaving by itself:** whenever the keyguard goes away for any reason (bouncer, fingerprint or
 *   face unlock, Smart Lock, another app) ACTION_USER_PRESENT finishes the cover; on resume and
 *   at screen-on it also leaves when a secure keyguard is gone (e.g. fingerprint wake-and-unlock
 *   from screen off). Only with no screen lock at all ("None") does it stay until swiped away.
 * - **No turnScreenOn:** it is started at screen-off; turnScreenOn would wake the phone again.
 * - **Short timeout:** while it occludes the keyguard Android uses the normal screen timeout
 *   instead of the keyguard's ~10 s, so after [IDLE_TIMEOUT_MS] without a touch it turns the
 *   screen off through the accessibility service (GLOBAL_ACTION_LOCK_SCREEN, API 28+).
 * - **Battery:** receivers live only while it exists; time, notifications, media and the torch
 *   are only observed while it is started. No polling.
 * - **Status bar:** Android's status bar is hidden (a swipe from the edge brings it back for a
 *   moment) and an Orchard row is drawn instead ([IosStatusBarView] without the time: the
 *   carrier name left, signal / Wi-Fi / battery right), on top of the Compose content and touch
 *   transparent.
 */
class LockCoverActivity : ComponentActivity() {

    private lateinit var keyguard: KeyguardManager
    private lateinit var power: PowerManager
    private lateinit var notifications: LockNotificationSource
    private lateinit var media: LockMediaSource
    private lateinit var torch: LockTorch

    // The Orchard status row; its signals are only observed while the cover is started.
    private var statusSignals: IosStatusBarSignals? = null

    private val handler = Handler(Looper.getMainLooper())
    private val state = LockCoverState()
    private var preview = false
    private var finishing = false
    private var startedScope: CoroutineScope? = null
    private var timeReceiverRegistered = false

    /** What to do once the system reports the phone unlocked (open a notification, the camera). */
    private var afterUnlock: (() -> Unit)? = null

    private val keyguardReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                // The keyguard is gone, whichever way the user unlocked.
                Intent.ACTION_USER_PRESENT -> if (!preview) completeUnlock()
                Intent.ACTION_SCREEN_ON -> onScreenOn()
                Intent.ACTION_SCREEN_OFF -> onScreenOff()
            }
        }
    }

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            state.now = System.currentTimeMillis()
        }
    }

    private val idleTimeout = Runnable {
        if (!preview && !finishing && !state.unlocking && power.isInteractive) {
            OrchardSystem.lockScreen()
        }
    }

    private val clearHint = Runnable { state.hint = null }

    /** What the UI can ask for (kept private: the types are internal to the lock screen). */
    private val actions = object : LockCoverActions {
        override fun onUnlockRequest() = requestUnlock(null)

        override fun onOpenNotification(notification: LockNotification) = openNotification(notification)

        override fun onToggleFlashlight() {
            torch.toggle()
        }

        override fun onOpenCamera() = openCamera()

        override fun onShowHint(hint: LockHint) = showHint(hint)

        override fun onMediaPlayPause() = media.playPause()

        override fun onMediaNext() = media.next()

        override fun onMediaPrevious() = media.previous()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keyguard = requireNotNull(getSystemService(KeyguardManager::class.java))
        power = requireNotNull(getSystemService(PowerManager::class.java))
        notifications = LockNotificationSource(this)
        media = LockMediaSource(this)
        torch = LockTorch(this)
        preview = intent?.getBooleanExtra(LockCover.EXTRA_PREVIEW, false) == true

        disableTransitions()
        showOverKeyguard()
        setUpWindow()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        // Protected system broadcasts. Exported because USER_PRESENT comes from SystemUI's uid,
        // which a not-exported receiver would refuse.
        ContextCompat.registerReceiver(this, keyguardReceiver, filter, ContextCompat.RECEIVER_EXPORTED)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                // No "back" out of a lock screen; a hint says how to unlock instead.
                override fun handleOnBackPressed() {
                    if (preview) finishCover() else showHint(LockHint.SWIPE_UP)
                }
            },
        )

        // Locked, only Control Center's strip is active (OrchardTopEdgePanels), like on an
        // the Orchard lock screen; Notification Center never opens over a locked phone.

        setContent {
            LockCoverScreen(state = state, actions = actions)
        }
        addStatusRow()
    }

    /**
     * The Orchard lock screen's status row, as a View on top of the Compose content: not clickable, so
     * touches go through to the content below (ViewGroups offer a DOWN to the next child when the
     * top one doesn't take it). As tall as the status bar, which is hidden here.
     */
    private fun addStatusRow() {
        val prefs = PreferenceManager.getInstance(this)
        lateinit var row: IosStatusBarView
        val signals = IosStatusBarSignals(this) { row.invalidate() }
        row = IosStatusBarView(
            this,
            signals,
            // White, like the lock screen's clock and text.
            darkGlyphs = { false },
            showBatteryPercent = { prefs.iosStatusBarBatteryPercent.get() },
            // The reference design shows the carrier (or nothing) where the time would be: the big clock is below.
            leftLabel = { signals.carrierName },
        )
        row.setShown(shown = true, animate = false)
        ViewCompat.setOnApplyWindowInsetsListener(row) { view, insets ->
            val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val height = max(bars.top, cutout.top).takeIf { it > 0 } ?: view.layoutParams.height
            row.setInsets(Rect(max(bars.left, cutout.left), height, max(bars.right, cutout.right), 0))
            if (view.layoutParams.height != height) {
                view.layoutParams = view.layoutParams.apply { this.height = height }
            }
            // The view's own handling (cutout layout, cross-fade with the system bar on Android 11+).
            ViewCompat.onApplyWindowInsets(view, insets)
        }
        addContentView(row, FrameLayout.LayoutParams(MATCH_PARENT, fallbackStatusBarHeight(), Gravity.TOP))
        statusSignals = signals
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun fallbackStatusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else (24 * resources.displayMetrics.density).roundToInt()
    }

    private fun disableTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
    }

    private fun showOverKeyguard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(false)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
    }

    private fun setUpWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // The wallpaper (also a live one) is drawn behind the transparent window.
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.also {
                it.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            // The home indicator and an Orchard status row (addStatusRow) are drawn by the
            // cover; a swipe from the edge brings Android's bars back for a moment.
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Shown again at screen-off while still up (e.g. under the camera): start over.
        preview = intent.getBooleanExtra(LockCover.EXTRA_PREVIEW, false)
        resetForSleep()
    }

    override fun onStart() {
        super.onStart()
        val prefs = PreferenceManager.getInstance(this)
        state.showNotifications = prefs.iosLockScreenNotifications.get()
        state.showQuickActions = prefs.iosLockScreenQuickActions.get()
        state.swipeCamera = prefs.iosLockScreenSwipeCamera.get()
        state.torchAvailable = torch.cameraId != null
        state.now = System.currentTimeMillis()
        statusSignals?.start()

        if (!timeReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            ContextCompat.registerReceiver(this, timeReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            timeReceiverRegistered = true
        }

        refreshLockState()
        val scope = MainScope()
        startedScope = scope
        if (state.showNotifications) {
            notifications.start(scope) { state.groups = it }
        } else {
            state.groups = emptyList()
        }
        media.start { state.media = it }
        if (state.showQuickActions) torch.start { state.torchOn = it }
    }

    override fun onResume() {
        super.onResume()
        if (keyguardGone()) {
            completeUnlock()
            return
        }
        refreshLockState()
        scheduleIdleTimeout()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(idleTimeout)
    }

    override fun onStop() {
        super.onStop()
        startedScope?.cancel()
        startedScope = null
        media.stop()
        torch.stop()
        statusSignals?.stop()
        if (timeReceiverRegistered) {
            runCatching { unregisterReceiver(timeReceiver) }
            timeReceiverRegistered = false
        }
        // Navigated away (Home with no keyguard, a call on a phone without screen lock, leaving
        // the preview...): the cover is done. Not at screen-off, when onStop comes from sleep.
        if (!isChangingConfigurations && power.isInteractive && (preview || !keyguard.isKeyguardLocked)) {
            finishCover()
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(keyguardReceiver) }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        scheduleIdleTimeout()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // No timeout while the bouncer (or anything else) is in front.
        if (hasFocus) scheduleIdleTimeout() else handler.removeCallbacks(idleTimeout)
    }

    private fun onScreenOn() {
        if (keyguardGone()) {
            completeUnlock()
            return
        }
        state.now = System.currentTimeMillis()
        refreshLockState()
    }

    private fun onScreenOff() {
        resetForSleep()
    }

    private fun resetForSleep() {
        afterUnlock = null
        state.unlocking = false
        state.hint = null
        state.resetGeneration++
        handler.removeCallbacks(idleTimeout)
    }

    /**
     * True when the cover has nothing left to cover: the screen is on and a secure keyguard is
     * gone (unlocked, e.g. fingerprint from screen off, or still within the lock delay).
     */
    private fun keyguardGone(): Boolean =
        !preview && power.isInteractive && !keyguard.isKeyguardLocked && keyguard.isDeviceSecure

    private fun refreshLockState() {
        val locked = keyguard.isKeyguardLocked
        state.locked = !preview && locked && keyguard.isDeviceLocked
        // Android's lock screen privacy applies while a secure keyguard is showing.
        notifications.setPublicMode(!preview && locked && keyguard.isKeyguardSecure)
    }

    private fun scheduleIdleTimeout() {
        handler.removeCallbacks(idleTimeout)
        if (!preview && !finishing && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            handler.postDelayed(idleTimeout, IDLE_TIMEOUT_MS)
        }
    }

    // ---- Actions ----

    private fun openNotification(notification: LockNotification) = requestUnlock {
        notification.contentIntent?.let { pendingIntent ->
            // Visible, so the cover may lend its background-start privileges (opt-in, API 34+).
            val options = Utilities.allowBGLaunch(ActivityOptions.makeBasic()).toBundle()
            try {
                pendingIntent.send(this, 0, null, null, null, null, options)
            } catch (e: PendingIntent.CanceledException) {
                Log.w(TAG, "Notification intent was cancelled", e)
            }
        }
        if (notification.autoCancel) {
            NotificationListener.getInstanceIfConnected()?.let { listener ->
                runCatching { listener.cancelNotification(notification.key) }
            }
        }
    }

    private fun openCamera() {
        if (!preview && keyguard.isKeyguardLocked && keyguard.isKeyguardSecure) {
            // The camera app's secure mode runs over the keyguard without unlocking, like the reference design.
            val secure = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            if (startSafely(secure)) return
        }
        requestUnlock {
            startSafely(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun showHint(hint: LockHint) {
        state.hint = hint
        handler.removeCallbacks(clearHint)
        handler.postDelayed(clearHint, HINT_DURATION_MS)
    }

    // ---- Unlocking ----

    /**
     * Asks Android to unlock, then runs [then] and closes the cover. With a secure lock this shows
     * the system bouncer over the cover; if the user backs out, the cover comes back.
     */
    private fun requestUnlock(then: (() -> Unit)?) {
        if (finishing) return
        if (then != null) afterUnlock = then
        if (state.unlocking) return
        state.unlocking = true
        handler.removeCallbacks(idleTimeout)
        if (preview || !keyguard.isKeyguardLocked) {
            completeUnlock()
            return
        }
        if (then == null && afterUnlock == null && keyguard.isKeyguardSecure) {
            // A plain unlock with a PIN, pattern or password. The cover steps aside as soon as
            // Android's own PIN screen is up, instead of waiting underneath it. When it waited,
            // Android took the PIN screen away with a pale fade onto the cover, then closed the
            // cover with a second animation, and only then showed the Home Screen: a flash after
            // every unlock. Without the cover underneath, Android goes from the PIN straight to
            // the Home Screen. (Backing out of the PIN screen shows Android's own lock screen;
            // the cover is back the next time the screen turns off.)
            keyguard.requestDismissKeyguard(this, null)
            handler.postDelayed({ finishCover() }, LEAVE_UNDER_BOUNCER_MS)
            return
        }
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = completeUnlock()

                override fun onDismissCancelled() = onDismissEnded()

                override fun onDismissError() = onDismissEnded()
            },
        )
    }

    /** Cancelled or failed: fine if the keyguard went away anyway, else back to the cover. */
    private fun onDismissEnded() {
        if (finishing) return
        if (!keyguard.isKeyguardLocked) {
            completeUnlock()
        } else {
            afterUnlock = null
            state.unlocking = false
            scheduleIdleTimeout()
        }
    }

    private fun completeUnlock() {
        if (finishing) return
        state.locked = false
        val then = afterUnlock
        afterUnlock = null
        then?.invoke()
        finishCover()
    }

    private fun finishCover() {
        if (finishing) return
        finishing = true
        handler.removeCallbacksAndMessages(null)
        // Nothing of the cover is drawn while Android animates its window away (after a
        // fingerprint unlock the clock used to hang over the Home Screen for a moment).
        runCatching { window.decorView.alpha = 0f }
        finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun startSafely(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }

    private companion object {
        const val TAG = "LockCoverActivity"

        /** Like the keyguard's own display timeout (SystemUI config_lockScreenDisplayTimeout). */
        const val IDLE_TIMEOUT_MS = 10_000L
        /** How long after asking for the PIN screen the cover leaves (the PIN screen covers it by then). */
        private const val LEAVE_UNDER_BOUNCER_MS = 320L
        const val HINT_DURATION_MS = 2_500L
        const val EDGE_GESTURE_OWNER = "lock_cover"
    }
}
