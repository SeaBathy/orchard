package app.lawnchair.ios.lockscreen

import android.app.Notification
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.lawnchair.NotificationManager
import app.lawnchair.getAppName
import com.android.launcher3.LauncherAppState
import com.android.launcher3.R
import com.android.launcher3.notification.NotificationListener
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The lock screen's notification list, read from the launcher's own NotificationListenerService
 * (via app.lawnchair.NotificationManager, no extra listener) and filtered like Android's lock
 * screen does it.
 *
 * Privacy, while the keyguard is showing and secure ([setPublicMode]), mirroring SystemUI
 * (NotificationLockscreenUserManagerImpl / KeyguardNotificationVisibilityProvider):
 * - nothing at all if the user turned lock screen notifications off
 *   ("lock_screen_show_notifications") or device policy disables them;
 * - VISIBILITY_SECRET notifications (by the app or the user's channel setting) are skipped;
 * - content is redacted (Notification.publicVersion, else app name + "Notification") when the
 *   user or channel forces it (VISIBILITY_PRIVATE override), or when the app marked it
 *   VISIBILITY_PRIVATE and the user hides sensitive content
 *   ("lock_screen_allow_private_notifications", default hidden like SystemUI) or policy forces
 *   redaction;
 * - notifications of other profiles (work profile) are always redacted.
 * Silent notifications follow "lock_screen_show_silent_notifications"; DND-hidden, minimized,
 * suspended, ongoing and media notifications are left out (Now Playing has its own card).
 */
internal class LockNotificationSource(private val context: Context) {

    private val publicMode = MutableStateFlow(true)
    private val icons = ConcurrentHashMap<String, IconHolder>()
    private val appNames = ConcurrentHashMap<String, String>()

    /** True while the keyguard is showing and secure: lock screen privacy rules apply. */
    fun setPublicMode(value: Boolean) {
        publicMode.value = value
    }

    /** Publishes the grouped list on the main thread until [scope] is cancelled. */
    fun start(scope: CoroutineScope, onChange: (List<LockNotificationGroup>) -> Unit): Job = scope.launch {
        combine(NotificationManager.INSTANCE.get(context).notifications, publicMode) { list, isPublic -> list to isPublic }
            .collectLatest { (list, isPublic) ->
                val groups = withContext(Dispatchers.Default) { build(list, isPublic) }
                onChange(groups)
            }
    }

    /** Packages whose notification text is not shown (see app.lawnchair.ios.IosAppLock). */
    private var hiddenPackages: Set<String> = emptySet()

    private fun build(all: List<StatusBarNotification>, publicMode: Boolean): List<LockNotificationGroup> {
        if (all.isEmpty()) return emptyList()
        val policy = LockscreenPolicy.read(context)
        if (publicMode && !policy.showNotifications) return emptyList()
        val rankingMap = runCatching { NotificationListener.getInstanceIfConnected()?.currentRanking }.getOrNull()
        val ranking = NotificationListenerService.Ranking()
        val groupsWithChildren = all.filterNot { it.isGroupSummary() }.mapTo(HashSet()) { it.groupKey }
        val me = Process.myUserHandle()
        // Locked Apps: their notifications are listed without their text, also while unlocked.
        hiddenPackages = runCatching { app.lawnchair.ios.IosAppLock.packagesWithHiddenNotifications(context) }
            .getOrDefault(emptySet())
        val items = ArrayList<Pair<StatusBarNotification, LockNotification>>()
        for (sbn in all) {
            val rank = if (rankingMap?.getRanking(sbn.key, ranking) == true) ranking else null
            val item = toItem(sbn, rank, policy, publicMode, groupsWithChildren, me) ?: continue
            items += sbn to item
        }
        return items.groupBy { (sbn, _) -> appKey(sbn) }
            .map { (id, list) ->
                LockNotificationGroup(
                    id = id,
                    icon = icon(list.first().first),
                    items = list.map { it.second }.sortedByDescending { it.postTime },
                )
            }
            .sortedByDescending { it.newest.postTime }
    }

    private fun toItem(
        sbn: StatusBarNotification,
        rank: NotificationListenerService.Ranking?,
        policy: LockscreenPolicy,
        publicMode: Boolean,
        groupsWithChildren: Set<String>,
        me: UserHandle,
    ): LockNotification? {
        val notification = sbn.notification ?: return null
        if (sbn.isGroupSummary() && sbn.groupKey in groupsWithChildren) return null
        if ((notification.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE)) != 0) return null
        if (notification.isMedia()) return null
        if (rank != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && rank.isSuspended) return null
            val importance = rank.importance
            if (importance != android.app.NotificationManager.IMPORTANCE_UNSPECIFIED &&
                importance <= android.app.NotificationManager.IMPORTANCE_MIN
            ) {
                return null
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                (rank.suppressedVisualEffects and android.app.NotificationManager.Policy.SUPPRESSED_EFFECT_NOTIFICATION_LIST) != 0
            ) {
                return null
            }
            if (rank.isAmbient && !policy.showSilent) return null
        }

        // The user's (or device policy's) lock screen visibility for this app / channel.
        val override = rank?.let { r ->
            r.lockscreenVisibilityOverride.takeIf { it != NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE }
                ?: r.channel?.lockscreenVisibility?.takeIf { it != NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE }
        }
        val secret = notification.visibility == Notification.VISIBILITY_SECRET || override == Notification.VISIBILITY_SECRET
        if (publicMode && secret) return null
        val redact = publicMode && (
            sbn.user != me ||
                override == Notification.VISIBILITY_PRIVATE ||
                (notification.visibility == Notification.VISIBILITY_PRIVATE && !policy.allowPrivate)
            )

        val title: String
        val text: String
        if (sbn.packageName in hiddenPackages) {
            title = appName(sbn)
            text = context.getString(R.string.ios_lock_notification_hidden)
        } else if (redact) {
            val publicExtras = notification.publicVersion?.extras
            title = publicExtras.text(Notification.EXTRA_TITLE) ?: appName(sbn)
            text = publicExtras.text(Notification.EXTRA_TEXT) ?: context.getString(R.string.ios_lock_notification_hidden)
        } else {
            val extras = notification.extras
            val rawTitle = extras.text(Notification.EXTRA_TITLE) ?: extras.text(Notification.EXTRA_TITLE_BIG)
            // A conversation shows its last few messages, not only the newest one.
            val messages = runCatching {
                androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
                    ?.messages.orEmpty().mapNotNull { it.text?.toString()?.trim()?.takeIf(String::isNotEmpty) }
            }.getOrDefault(emptyList())
            val rawText = messages.takeLast(3).takeIf { it.size > 1 }?.joinToString("\n")
                ?: extras.text(Notification.EXTRA_BIG_TEXT) ?: extras.text(Notification.EXTRA_TEXT)
            if (rawTitle == null && rawText == null) return null
            title = rawTitle ?: appName(sbn)
            text = rawText.orEmpty()
        }
        return LockNotification(
            key = sbn.key,
            title = title,
            text = text,
            postTime = sbn.postTime,
            contentIntent = notification.contentIntent,
            autoCancel = (notification.flags and Notification.FLAG_AUTO_CANCEL) != 0,
        )
    }

    private fun appKey(sbn: StatusBarNotification) = "${sbn.packageName}/${sbn.user.hashCode()}"

    private fun appName(sbn: StatusBarNotification): String = appNames.getOrPut(sbn.packageName) {
        runCatching { sbn.getAppName(context).toString() }.getOrDefault(sbn.packageName)
    }

    private class IconHolder(val bitmap: ImageBitmap?)

    private fun icon(sbn: StatusBarNotification): ImageBitmap? = icons.getOrPut(appKey(sbn)) {
        IconHolder(loadIcon(sbn.packageName, sbn.user))
    }.bitmap

    /** The app's launcher icon (with Orchard's icon theme / pack where it applies). */
    private fun loadIcon(packageName: String, user: UserHandle): ImageBitmap? = runCatching {
        val size = (ICON_SIZE_DP * context.resources.displayMetrics.density).roundToInt()
        val activity = runCatching {
            context.getSystemService(LauncherApps::class.java)?.getActivityList(packageName, user)?.firstOrNull()
        }.getOrNull()
        var drawable: Drawable = activity?.let { info ->
            runCatching { LauncherAppState.getInstanceNoCreate()?.iconProvider?.getIcon(info.activityInfo) }.getOrNull()
                ?: info.getIcon(0)
        } ?: context.packageManager.getApplicationIcon(packageName)
        if (user != Process.myUserHandle()) {
            drawable = context.packageManager.getUserBadgedIcon(drawable, user)
        }
        renderIcon(drawable, size).asImageBitmap()
    }.getOrNull()

    /** Adaptive icons edge to edge (the card clips them to a rounded square), others as they are. */
    private fun renderIcon(drawable: Drawable, size: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (drawable is AdaptiveIconDrawable) {
            // The visible 72dp of the 108dp layers fill the square.
            val inset = size / 4
            listOfNotNull(drawable.background, drawable.foreground).forEach { layer ->
                layer.setBounds(-inset, -inset, size + inset, size + inset)
                layer.draw(canvas)
            }
        } else {
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
        }
        return bitmap
    }

    /** Android's lock screen notification settings, read each time the list is rebuilt. */
    private class LockscreenPolicy(
        val showNotifications: Boolean,
        val allowPrivate: Boolean,
        val showSilent: Boolean,
    ) {
        companion object {
            // Settings.Secure keys, @hide but @Readable (readable by apps on API 31+ too).
            private const val SHOW_NOTIFICATIONS = "lock_screen_show_notifications"
            private const val ALLOW_PRIVATE_NOTIFICATIONS = "lock_screen_allow_private_notifications"
            private const val SHOW_SILENT_NOTIFICATIONS = "lock_screen_show_silent_notifications"

            fun read(context: Context): LockscreenPolicy {
                val resolver = context.contentResolver
                fun secureInt(key: String, default: Int) = runCatching { Settings.Secure.getInt(resolver, key, default) }.getOrDefault(default)
                val disabled = runCatching {
                    context.getSystemService(DevicePolicyManager::class.java)?.getKeyguardDisabledFeatures(null)
                }.getOrNull() ?: 0
                return LockscreenPolicy(
                    showNotifications = secureInt(SHOW_NOTIFICATIONS, 1) != 0 &&
                        (disabled and DevicePolicyManager.KEYGUARD_DISABLE_SECURE_NOTIFICATIONS) == 0,
                    // Unset or unreadable counts as "hide sensitive content", like SystemUI.
                    allowPrivate = secureInt(ALLOW_PRIVATE_NOTIFICATIONS, 0) != 0 &&
                        (disabled and DevicePolicyManager.KEYGUARD_DISABLE_UNREDACTED_NOTIFICATIONS) == 0,
                    showSilent = secureInt(SHOW_SILENT_NOTIFICATIONS, 1) != 0,
                )
            }
        }
    }

    companion object {
        private const val ICON_SIZE_DP = 40f
        private const val EXTRA_TEMPLATE = "android.template"

        private fun StatusBarNotification.isGroupSummary() =
            (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0

        private fun Notification.isMedia(): Boolean =
            extras.containsKey(Notification.EXTRA_MEDIA_SESSION) ||
                extras.getString(EXTRA_TEMPLATE)?.contains("MediaStyle") == true

        private fun Bundle?.text(key: String): String? =
            this?.getCharSequence(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }
}
