package app.lawnchair.ios.settings

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.util.Log
import java.util.Calendar

/**
 * Focus (Do Not Disturb) for Orchard's Settings page. Needs notification policy access
 * (ACCESS_NOTIFICATION_POLICY, granted once by the user in Android's settings).
 *
 * "For 1 Hour" / "Until This Evening" are done by Orchard itself: an inexact alarm
 * (AlarmManager.setAndAllowWhileIdle, no exact-alarm permission) turns it off again, so it may end
 * a few minutes late while the phone is idle. The end time survives reboots and app updates
 * ([IosFocusTimerReceiver]).
 */
object IosFocus {
    private const val TAG = "IosFocus"
    private const val PREFS_NAME = "orchard_ios_settings"
    private const val KEY_UNTIL = "focus_until"
    private const val KEY_DURATION = "focus_duration"
    private const val REQUEST_CODE = 4107
    const val ACTION_END = "app.lawnchair.ios.settings.action.FOCUS_END"

    /** The reference design "Until this evening" ends at 7 PM; after that it's "Until tomorrow morning" (8 AM). */
    private const val EVENING_HOUR = 19
    private const val MORNING_HOUR = 8

    enum class Duration { UNTIL_OFF, ONE_HOUR, EVENING }

    enum class Result {
        DONE,
        NO_ACCESS,

        /** Turned on by the user or a schedule: Android doesn't let an app turn it off. */
        STILL_ON,
        FAILED,
    }

    private fun manager(context: Context): NotificationManager? = context.getSystemService(NotificationManager::class.java)

    private fun prefs(context: Context): SharedPreferences? = runCatching {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }.getOrNull()

    fun hasAccess(context: Context): Boolean =
        runCatching { manager(context)?.isNotificationPolicyAccessGranted == true }.getOrDefault(false)

    fun isOn(context: Context): Boolean {
        val filter = runCatching { manager(context)?.currentInterruptionFilter }.getOrNull()
            ?: return false
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    /** When Orchard will turn Focus off, 0 if it won't. */
    fun scheduledEnd(context: Context): Long {
        val until = prefs(context)?.getLong(KEY_UNTIL, 0L) ?: 0L
        return if (until > System.currentTimeMillis()) until else 0L
    }

    /** True for "Until This Evening" (before 7 PM), false for "Until Tomorrow Morning". */
    fun isEveningOption(now: Calendar = Calendar.getInstance()): Boolean = now.get(Calendar.HOUR_OF_DAY) < EVENING_HOUR

    /** End time for [duration] starting now; 0 = until turned off. */
    fun endTime(duration: Duration, now: Calendar = Calendar.getInstance()): Long = when (duration) {
        Duration.UNTIL_OFF -> 0L
        Duration.ONE_HOUR -> now.timeInMillis + 60 * 60 * 1000L
        Duration.EVENING -> (now.clone() as Calendar).apply {
            val evening = isEveningOption(now)
            if (!evening) add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, if (evening) EVENING_HOUR else MORNING_HOUR)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    /** Which of the options matches a scheduled end time (for the check mark). */
    fun durationFor(context: Context, endsAt: Long): Duration {
        // The option the user picked (guessing from the time left mixes them up, e.g. "Until This
        // Evening" chosen less than an hour before 7 PM).
        if (endsAt > 0L) {
            prefs(context)?.getString(KEY_DURATION, null)
                ?.let { name -> Duration.entries.firstOrNull { it.name == name } }
                ?.let { return it }
        }
        return durationFor(endsAt)
    }

    fun durationFor(endsAt: Long): Duration = when {
        endsAt <= 0L -> Duration.UNTIL_OFF
        endsAt - System.currentTimeMillis() <= 60 * 60 * 1000L + 60_000L -> Duration.ONE_HOUR
        else -> Duration.EVENING
    }

    /**
     * Turns Do Not Disturb on with the user's own "priority" rules (the people and apps allowed in
     * Android's Do Not Disturb settings still come through, like a reference Focus).
     */
    fun turnOn(context: Context, duration: Duration): Result {
        val nm = manager(context) ?: return Result.FAILED
        if (!hasAccess(context)) return Result.NO_ACCESS
        val ok = runCatching { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY) }
            .onFailure { Log.w(TAG, "Can't turn on Do Not Disturb", it) }
            .isSuccess
        if (!ok) return Result.FAILED
        val until = endTime(duration)
        if (until > 0L) {
            schedule(context, until)
            prefs(context)?.edit()?.putString(KEY_DURATION, duration.name)?.apply()
        } else {
            cancelSchedule(context)
        }
        return Result.DONE
    }

    fun turnOff(context: Context): Result {
        val nm = manager(context) ?: return Result.FAILED
        if (!hasAccess(context)) return Result.NO_ACCESS
        cancelSchedule(context)
        val ok = runCatching { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL) }
            .onFailure { Log.w(TAG, "Can't turn off Do Not Disturb", it) }
            .isSuccess
        return when {
            !ok -> Result.FAILED
            isOn(context) -> Result.STILL_ON
            else -> Result.DONE
        }
    }

    /** Forgets a pending end time once Focus was turned off some other way. */
    fun forgetIfOff(context: Context) {
        if (!isOn(context) && (prefs(context)?.contains(KEY_UNTIL) == true)) cancelSchedule(context)
    }

    private fun pendingIntent(context: Context, create: Boolean): PendingIntent? {
        val intent = Intent(context, IosFocusTimerReceiver::class.java).setAction(ACTION_END)
        val mode = if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        val flags = PendingIntent.FLAG_IMMUTABLE or mode
        return runCatching { PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags) }.getOrNull()
    }

    private fun schedule(context: Context, until: Long) {
        prefs(context)?.edit()?.putLong(KEY_UNTIL, until)?.apply()
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = pendingIntent(context, create = true) ?: return
        runCatching { alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, until, pending) }
            .onFailure { Log.w(TAG, "Can't schedule the end of Focus", it) }
    }

    private fun cancelSchedule(context: Context) {
        prefs(context)?.edit()?.remove(KEY_UNTIL)?.remove(KEY_DURATION)?.apply()
        val pending = pendingIntent(context, create = false) ?: return
        runCatching { context.getSystemService(AlarmManager::class.java)?.cancel(pending) }
        pending.cancel()
    }

    internal fun onTimerFired(context: Context) {
        val until = prefs(context)?.getLong(KEY_UNTIL, 0L) ?: 0L
        if (until <= 0L) return
        if (System.currentTimeMillis() < until - 30_000L) {
            // Woken too early (e.g. the clock changed): wait for the real end.
            schedule(context, until)
            return
        }
        prefs(context)?.edit()?.remove(KEY_UNTIL)?.apply()
        if (hasAccess(context) && isOn(context)) {
            runCatching { manager(context)?.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL) }
                .onFailure { Log.w(TAG, "Can't end Focus", it) }
        }
    }

    /** Alarms don't survive a reboot or an app update: set it again (or end Focus if it's due). */
    internal fun restore(context: Context) {
        val until = prefs(context)?.getLong(KEY_UNTIL, 0L) ?: 0L
        if (until <= 0L) return
        if (System.currentTimeMillis() >= until) onTimerFired(context) else schedule(context, until)
    }
}

/** Ends a timed Focus ([IosFocus]) and restores its alarm after a reboot or an app update. */
class IosFocusTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            IosFocus.ACTION_END -> IosFocus.onTimerFired(context)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> IosFocus.restore(context)
        }
    }
}
