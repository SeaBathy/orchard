package app.lawnchair.ios.notifications

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.service.notification.StatusBarNotification
import android.widget.Toast
import app.lawnchair.getAppName
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.R

/**
 * One-tap copying of verification codes, like the reference design's "From Messages" code.
 *
 * Android draws the banners of other apps itself, so Orchard can't put a button on them. When a
 * notification with a code arrives ([VerificationCodes]), Orchard shows a small banner of its own
 * right after it, "Copy 482913": one tap copies the code. The code is only kept in that banner,
 * which goes away with the original notification or after ten minutes. Notification Center cards
 * with a code get a Copy button too ([NotificationCenterScreen]).
 */
object CodeCopier {

    private const val CHANNEL = "orchard_codes"
    private const val TAG = "orchard_code"
    private const val TIMEOUT_MS = 10 * 60_000L

    /** The code each notification (by key) was last shown for, so updates don't show it again. */
    private val shown = HashMap<String, String>()

    @JvmStatic
    fun bannerEnabled(context: Context): Boolean =
        runCatching { PreferenceManager.getInstance(context).iosCodeBanner.get() }.getOrDefault(true)

    @JvmStatic
    fun canPostBanner(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** From Orchard's notification listener: a notification was posted or updated. */
    @JvmStatic
    fun onPosted(context: Context, sbn: StatusBarNotification) {
        if (sbn.packageName == context.packageName) return
        if (!bannerEnabled(context) || !canPostBanner(context)) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        // Only new codes: not notifications that were already there when Orchard started.
        if (System.currentTimeMillis() - sbn.postTime > TIMEOUT_MS) return
        if (sbn.packageName in app.lawnchair.ios.IosAppLock.packagesWithHiddenNotifications(context)) return
        val code = codeOf(n) ?: return
        if (shown[sbn.key] == code) return
        shown[sbn.key] = code
        if (shown.size > 20) shown.keys.firstOrNull()?.let { shown.remove(it) }
        post(context, sbn, code)
    }

    /** The original notification went away: so does Orchard's banner for it. */
    @JvmStatic
    fun onRemoved(context: Context, sbn: StatusBarNotification) {
        if (sbn.packageName == context.packageName) return
        if (shown.remove(sbn.key) == null) return
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(TAG, sbn.key.hashCode()) }
    }

    /** The code in a notification's own text (also the newest message of a conversation). */
    @JvmStatic
    fun codeOf(n: Notification): String? {
        val extras = n.extras ?: return null
        val lastMessage = runCatching {
            @Suppress("DEPRECATION")
            val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            (messages?.lastOrNull() as? Bundle)?.getCharSequence("text")
        }.getOrNull()
        return VerificationCodes.find(
            extras.getCharSequence(Notification.EXTRA_TITLE),
            lastMessage ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT),
        )
    }

    /** Copies [code] and says so (Android 13 and newer show their own "Copied" note). */
    @JvmStatic
    fun copy(context: Context, code: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(context.getString(R.string.ios_code_clip_label), code)
        // Kept out of the clipboard preview on Android 13 and newer.
        clip.description.extras = PersistableBundle().apply {
            putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
        }
        runCatching { clipboard.setPrimaryClip(clip) }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(context, R.string.ios_code_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun post(context: Context, sbn: StatusBarNotification, code: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL,
                context.getString(R.string.ios_code_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
            manager.createNotificationChannel(channel)
        }
        val id = sbn.key.hashCode()
        val tap = PendingIntent.getActivity(
            context,
            id,
            CopyCodeActivity.intent(context, code, sbn.key),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val from = runCatching { sbn.getAppName(context).toString() }.getOrDefault("")
        val title = context.getString(R.string.ios_code_banner_title, code)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context).setPriority(Notification.PRIORITY_HIGH)
        }
        // On a locked phone the banner says "Verification code" and not the code itself.
        val public = (
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(context, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(context)
            )
            .setSmallIcon(R.drawable.ic_orchard_code)
            .setContentTitle(context.getString(R.string.ios_code_banner_public))
            .build()
        val notification = builder
            .setSmallIcon(R.drawable.ic_orchard_code)
            .setContentTitle(title)
            .setContentText(from)
            .setContentIntent(tap)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.ios_code_copy), tap).build())
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setTimeoutAfterCompat(TIMEOUT_MS)
            .build()
        runCatching { manager.notify(TAG, id, notification) }
    }

    private fun Notification.Builder.setTimeoutAfterCompat(ms: Long): Notification.Builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setTimeoutAfter(ms) else this

    /** Removes Orchard's banner for the notification with [key] (after copying from it). */
    internal fun cancel(context: Context, key: String?) {
        if (key == null) return
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(TAG, key.hashCode()) }
    }
}

/**
 * Copies the code from Orchard's banner. A tap on a notification may only start an activity, so
 * this one shows nothing, copies and closes again.
 */
class CopyCodeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val code = intent?.getStringExtra(EXTRA_CODE)
        if (savedInstanceState == null && !code.isNullOrEmpty()) {
            CodeCopier.copy(this, code)
            CodeCopier.cancel(this, intent?.getStringExtra(EXTRA_KEY))
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val EXTRA_CODE = "code"
        private const val EXTRA_KEY = "key"

        fun intent(context: Context, code: String, key: String): Intent =
            Intent(context, CopyCodeActivity::class.java)
                .putExtra(EXTRA_CODE, code)
                .putExtra(EXTRA_KEY, key)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
