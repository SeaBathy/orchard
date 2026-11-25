package app.lawnchair.ios.lockscreen

import android.app.ActivityOptions
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.annotation.MainThread
import app.lawnchair.NotificationManager
import app.lawnchair.preferences.PreferenceManager
import kotlinx.coroutines.flow.StateFlow

/**
 * Decides when Orchard's Orchard lock screen ([LockCoverActivity]) is shown.
 *
 * It is started when the screen turns OFF (by OrchardAccessibilityService's runtime SCREEN_OFF
 * receiver), so it is already there, on top of Android's keyguard, when the phone wakes; the
 * activity then leaves by itself if the keyguard is gone by then (e.g. fingerprint
 * wake-and-unlock). It is purely visual: Android's keyguard stays underneath and unlocking always
 * goes through KeyguardManager.requestDismissKeyguard (the system bouncer / biometrics).
 *
 * Not shown while a call is ringing or active, or an alarm or ringtone is sounding: their
 * full-screen UI must stay in front.
 */
object LockCover {

    private const val TAG = "LockCover"

    internal const val EXTRA_PREVIEW = "app.lawnchair.ios.lockscreen.PREVIEW"

    /** Screen turned off: show the cover so it is in place at wake. */
    @MainThread
    fun onScreenOff(context: Context) {
        if (!PreferenceManager.getInstance(context).iosLockScreen.get()) return
        if (isCallOrAlarmActive(context)) return
        launch(context, preview = false)
    }

    /**
     * Starts the cover. [preview] (from Settings) shows it over the unlocked phone: it doesn't
     * leave by itself and a swipe up simply closes it.
     */
    fun launch(context: Context, preview: Boolean) {
        val intent = Intent(context, LockCoverActivity::class.java)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_NO_USER_ACTION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
            )
            .putExtra(EXTRA_PREVIEW, preview)
        val options = ActivityOptions.makeCustomAnimation(context, 0, 0).toBundle()
        try {
            context.startActivity(intent, options)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not show the lock screen", e)
        }
    }

    /**
     * Calls, ringing, VoIP and alarms, from permission-free signals: the audio mode, what is
     * playing (usage only, no app names) and call / alarm notifications with a full-screen intent
     * that Orchard's notification listener already has. READ_PHONE_STATE (needed for
     * TelephonyManager.getCallState on API 31+) is deliberately not requested.
     */
    private fun isCallOrAlarmActive(context: Context): Boolean {
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio != null) {
            // RINGTONE, IN_CALL, IN_COMMUNICATION, CALL_SCREENING, CALL_REDIRECT, ...
            if (runCatching { audio.mode }.getOrDefault(AudioManager.MODE_NORMAL) > AudioManager.MODE_NORMAL) return true
            val busyUsage = runCatching {
                audio.activePlaybackConfigurations.any { config ->
                    when (config.audioAttributes.usage) {
                        AudioAttributes.USAGE_ALARM,
                        AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
                        AudioAttributes.USAGE_VOICE_COMMUNICATION,
                        -> true
                        else -> false
                    }
                }
            }.getOrDefault(false)
            if (busyUsage) return true
        }
        return activeNotifications(context).any { sbn ->
            val notification = sbn.notification
            notification.fullScreenIntent != null &&
                (notification.category == Notification.CATEGORY_CALL || notification.category == Notification.CATEGORY_ALARM)
        }
    }

    /** The notifications Orchard's listener knows about, without a binder call. */
    @Suppress("UNCHECKED_CAST")
    internal fun activeNotifications(context: Context): List<StatusBarNotification> = runCatching {
        // Backed by a MutableStateFlow (app.lawnchair.NotificationManager), typed as Flow.
        (NotificationManager.INSTANCE.get(context).notifications as? StateFlow<List<StatusBarNotification>>)?.value
    }.getOrNull().orEmpty()
}
