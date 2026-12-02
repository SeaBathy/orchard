package app.lawnchair.ios.notifications

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import app.lawnchair.getAppName
import app.lawnchair.ui.preferences.components.isNotificationServiceEnabled
import com.android.launcher3.Launcher
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.notification.NotificationListener
import com.android.launcher3.util.SettingsCache
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.app.NotificationManager as SystemNotificationManager
import app.lawnchair.NotificationManager as LauncherNotifications

/** An action button of a notification (shown when the card is long-pressed). */
@Immutable
internal data class NcAction(
    val title: String,
    val intent: PendingIntent,
    /** All of the action's remote inputs (they all go into the reply intent). */
    val remoteInputs: List<RemoteInput>,
    /** The free-form input an inline reply fills, if the action takes one. */
    val replyInput: RemoteInput?,
) {
    val isReply: Boolean get() = replyInput != null
}

/** One notification as the Notification Center shows it. */
@Immutable
internal data class NcNotification(
    val key: String,
    /** The app stack this notification belongs to (package + user). */
    val stackId: String,
    val packageName: String,
    val user: UserHandle,
    val appName: String,
    val title: String,
    /** Collapsed card text (shown up to four lines). */
    val body: String,
    /** Expanded card text: the full big text, or the last messages of a conversation. */
    val expandedBody: String,
    val time: Long,
    val clearable: Boolean,
    val autoCancel: Boolean,
    val contentIntent: PendingIntent?,
    val actions: List<NcAction>,
    val channelId: String?,
    /** A verification code in the text, offered with a Copy button (CodeCopier). */
    val code: String? = null,
)

/** The notifications of one app, newest first: shown as a stack like the reference design. */
@Immutable
internal data class NcStack(
    val id: String,
    val packageName: String,
    val user: UserHandle,
    val appName: String,
    val items: List<NcNotification>,
) {
    val top: NcNotification get() = items.first()
    val keys: List<String> get() = items.map { it.key }
    val clearableKeys: List<String> get() = items.filter { it.clearable }.map { it.key }
}

internal enum class NcAccess {
    /** Notification access granted (and the listener is, or should be, connected). */
    GRANTED,

    /** No notification access: the panel explains and links to Settings. */
    MISSING,

    /**
     * Access granted, but notification dots are off: the launcher's listener unbinds itself then
     * (see NotificationListener.onNotificationSettingsChanged), so there is nothing to show.
     */
    DOTS_OFF,
}

@Immutable
internal data class NcState(
    val access: NcAccess = NcAccess.GRANTED,
    val stacks: List<NcStack> = emptyList(),
    /** The first list arrived (avoids flashing the empty state). */
    val loaded: Boolean = false,
    /**
     * The user said "Not Now" to the access card before: it comes back (the panel never falls
     * back to Android's shade by itself), with a small "Use Android's Notifications" link instead.
     */
    val accessDeclined: Boolean = false,
)

/**
 * Notification access helpers and the "Not Now" choice of the access card. "Not Now" only closes
 * the panel: the next swipe opens the Notification Center with the card again, then with a small
 * "Use Android's Notifications" link (which turns "Use Orchard Notification Center" off). Android's
 * shade never replaces the panel by itself while that setting is on.
 */
internal object NotificationCenterAccess {

    private const val PREFS = "orchard_notification_center"
    private const val KEY_CARD_DISMISSED = "access_card_dismissed"

    fun isGranted(context: Context): Boolean = runCatching { isNotificationServiceEnabled(context) }.getOrDefault(false)

    fun isCardDismissed(context: Context): Boolean = runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CARD_DISMISSED, false)
    }.getOrDefault(false)

    fun setCardDismissed(context: Context, dismissed: Boolean) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_CARD_DISMISSED, dismissed)
                .apply()
        }
    }

    fun listenerComponent(context: Context) = ComponentName(context, NotificationListener::class.java)
}

/**
 * The Notification Center's data, only alive while the panel is attached ([start] / [stop]): no
 * work at all while it is closed.
 *
 * Notifications come from the launcher's own NotificationListenerService (the one behind the icon
 * dots) through [LauncherNotifications], which already mirrors every active notification as a flow;
 * this filters them (no ongoing / foreground service / media notifications, no group summaries
 * whose children are shown, nothing the user's Do Not Disturb hides from the list), turns them
 * into cards off the main thread, and groups them per app into stacks, newest first. It updates
 * live while the panel is open.
 */
internal class NotificationCenterStore(
    /** The launcher, or Orchard's accessibility service when the panel is shown over other apps. */
    private val context: Context,
    /** The launcher (for its app list and icons), if it is running. */
    private val launcherProvider: () -> Launcher? = { context as? Launcher },
) {

    var state by mutableStateOf(
        NcState(access = currentAccess(), accessDeclined = NotificationCenterAccess.isCardDismissed(context)),
    )
        private set

    private var scope: CoroutineScope? = null

    /** Keys dismissed or snoozed from the panel: hidden right away, until the listener confirms. */
    private val hidden = MutableStateFlow<Set<String>>(emptySet())

    /** The latest unfiltered list (main thread), for group summary clean-up. */
    private var raw: List<StatusBarNotification> = emptyList()

    /** The launcher's apps by stack id, for names and the same icons as the home screen. */
    @Volatile
    private var appsByStack: Map<String, AppInfo> = emptyMap()
    private val appNames = ConcurrentHashMap<String, String>()

    private val icons = mutableStateMapOf<String, Drawable>()
    private val iconRequests = HashSet<String>()
    private var rebindRequested = false

    @MainThread
    fun start() {
        if (scope != null) return
        val newScope = MainScope()
        scope = newScope
        appsByStack = runCatching { launcherProvider()?.appsView?.appsStore?.apps }.getOrNull().orEmpty()
            .mapNotNull { app ->
                val pkg = app.componentName?.packageName ?: return@mapNotNull null
                val user = app.user ?: return@mapNotNull null
                stackId(pkg, user) to app
            }
            .toMap()
        val source = LauncherNotifications.INSTANCE.get(context).notifications
        newScope.launch {
            combine(source, hidden) { list, hiddenKeys -> list to hiddenKeys }
                .collectLatest { (list, hiddenKeys) ->
                    raw = list
                    val access = currentAccess()
                    requestRebindIfNeeded(access)
                    val stacks = if (access == NcAccess.GRANTED) {
                        withContext(Dispatchers.Default) { build(list, hiddenKeys) }
                    } else {
                        emptyList()
                    }
                    state = NcState(
                        access = access,
                        stacks = stacks,
                        loaded = true,
                        accessDeclined = NotificationCenterAccess.isCardDismissed(context),
                    )
                    // Forget hidden keys once the notification is really gone.
                    if (hiddenKeys.isNotEmpty()) {
                        val present = list.mapTo(HashSet()) { it.key }
                        if (hiddenKeys.any { it !in present }) {
                            hidden.value = hiddenKeys.filterTo(HashSet()) { it in present }
                        }
                    }
                }
        }
    }

    @MainThread
    fun stop() {
        scope?.cancel()
        scope = null
    }

    // ---------------------------------------------------------------------------------------------
    // Actions
    // ---------------------------------------------------------------------------------------------

    /**
     * Dismisses [keys] like swiping them away in the shade (only clearable ones are actually
     * removed by the system). A group summary goes too once none of its children are left.
     */
    @MainThread
    fun dismiss(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val gone = HashSet(keys)
        val alreadyHidden = hidden.value
        hidden.value = alreadyHidden + gone
        val listener = NotificationListener.getInstanceIfConnected() ?: return
        val all = raw
        val touchedGroups = all.filter { it.key in gone && it.isGroup }.mapTo(HashSet()) { it.groupKey }
        val summaries = if (touchedGroups.isEmpty()) {
            emptyList()
        } else {
            all.filter { summary ->
                summary.isSummary() && summary.isClearable && summary.isGroup &&
                    summary.groupKey in touchedGroups && summary.key !in gone &&
                    all.none { child ->
                        !child.isSummary() && child.isGroup && child.groupKey == summary.groupKey &&
                            child.key !in gone && child.key !in alreadyHidden
                    }
            }.map { it.key }
        }
        val toCancel = (gone + summaries).toTypedArray()
        scope?.launch(Dispatchers.IO) {
            runCatching { listener.cancelNotifications(toCancel) }
                .onFailure { Log.w(TAG, "Could not dismiss notifications", it) }
        }
    }

    /** Snoozes [keys] for [durationMs]: they come back afterwards, like the shade's snooze. */
    @MainThread
    fun snooze(keys: Collection<String>, durationMs: Long) {
        if (keys.isEmpty()) return
        hidden.value = hidden.value + keys
        val listener = NotificationListener.getInstanceIfConnected() ?: return
        val list = keys.toList()
        scope?.launch(Dispatchers.IO) {
            list.forEach { key ->
                runCatching { listener.snoozeNotification(key, durationMs) }
                    .onFailure { Log.w(TAG, "Could not snooze $key", it) }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Icons
    // ---------------------------------------------------------------------------------------------

    /** The icon of a stack's app, once loaded (see [requestIcon]). Observable from Compose. */
    fun icon(stackId: String): Drawable? = icons[stackId]

    /**
     * Loads the icon of a stack's app: the launcher's own icon (icon theme included) when the app
     * is on the home screen / in the App Library, otherwise the app icon from LauncherApps or the
     * PackageManager, on a background thread.
     */
    @MainThread
    fun requestIcon(stackId: String, packageName: String, user: UserHandle) {
        if (icons.containsKey(stackId) || !iconRequests.add(stackId)) return
        appsByStack[stackId]?.let { app ->
            runCatching { app.newIcon(context) }.getOrNull()?.let {
                icons[stackId] = it
                return
            }
        }
        val currentScope = scope ?: run {
            iconRequests.remove(stackId)
            return
        }
        currentScope.launch {
            val drawable = withContext(Dispatchers.IO) { loadIcon(packageName, user) }
            if (drawable != null) icons[stackId] = drawable
        }
    }

    @WorkerThread
    private fun loadIcon(packageName: String, user: UserHandle): Drawable? {
        val density = context.resources.displayMetrics.densityDpi
        runCatching {
            context.getSystemService(LauncherApps::class.java)
                ?.getActivityList(packageName, user)
                ?.firstOrNull()
                ?.getBadgedIcon(density)
        }.getOrNull()?.let { return it }
        return runCatching {
            val pm = context.packageManager
            pm.getUserBadgedIcon(pm.getApplicationIcon(packageName), user)
        }.getOrNull()
    }

    // ---------------------------------------------------------------------------------------------
    // Access
    // ---------------------------------------------------------------------------------------------

    private fun currentAccess(): NcAccess {
        if (!NotificationCenterAccess.isGranted(context)) return NcAccess.MISSING
        if (NotificationListener.getInstanceIfConnected() == null && !notificationDotsEnabled()) {
            return NcAccess.DOTS_OFF
        }
        return NcAccess.GRANTED
    }

    private fun notificationDotsEnabled(): Boolean = runCatching {
        SettingsCache.INSTANCE.get(context).getValue(SettingsCache.NOTIFICATION_BADGING_URI)
    }.getOrDefault(true)

    /** Access granted and dots on, but the listener isn't connected (yet): ask for it once. */
    private fun requestRebindIfNeeded(access: NcAccess) {
        if (access != NcAccess.GRANTED || rebindRequested) return
        if (NotificationListener.getInstanceIfConnected() != null) return
        rebindRequested = true
        runCatching {
            NotificationListenerService.requestRebind(NotificationCenterAccess.listenerComponent(context))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Building the list (background thread)
    // ---------------------------------------------------------------------------------------------

    /** Packages whose notification text is not shown (see app.lawnchair.ios.IosAppLock). */
    private var hiddenPackages: Set<String> = emptySet()

    /** Cards with a verification code get a Copy button (a setting). */
    private var copyButtonEnabled = true

    @WorkerThread
    private fun build(list: List<StatusBarNotification>, hiddenKeys: Set<String>): List<NcStack> {
        if (list.isEmpty()) return emptyList()
        val rankingMap = runCatching { NotificationListener.getInstanceIfConnected()?.currentRanking }.getOrNull()
        val ranking = NotificationListenerService.Ranking()
        val locked = runCatching {
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        }.getOrDefault(false)
        // Locked Apps: their notifications are listed without their text.
        hiddenPackages = runCatching { app.lawnchair.ios.IosAppLock.packagesWithHiddenNotifications(context) }
            .getOrDefault(emptySet())
        copyButtonEnabled = runCatching {
            app.lawnchair.preferences.PreferenceManager.getInstance(context).iosCodeCopyButton.get()
        }.getOrDefault(true)
        // Groups whose children are posted: their summary isn't shown (the children are).
        val groupsWithChildren = HashSet<String>()
        list.forEach { sbn ->
            if (sbn.isGroup && !sbn.isSummary()) sbn.groupKey?.let { groupsWithChildren += it }
        }
        val items = list.mapNotNull { sbn ->
            if (sbn.key in hiddenKeys) return@mapNotNull null
            val found = rankingMap != null && runCatching { rankingMap.getRanking(sbn.key, ranking) }.getOrDefault(false)
            runCatching { toModel(sbn, if (found) ranking else null, locked, groupsWithChildren) }
                .onFailure { Log.w(TAG, "Skipping notification ${sbn.key}", it) }
                .getOrNull()
        }
        return items.groupBy { it.stackId }
            .map { (id, group) ->
                val sorted = group.sortedByDescending { it.time }
                val first = sorted.first()
                NcStack(id = id, packageName = first.packageName, user = first.user, appName = first.appName, items = sorted)
            }
            .sortedByDescending { it.top.time }
    }

    @WorkerThread
    private fun toModel(
        sbn: StatusBarNotification,
        ranking: NotificationListenerService.Ranking?,
        locked: Boolean,
        groupsWithChildren: Set<String>,
    ): NcNotification? {
        val n = sbn.notification ?: return null
        val flags = n.flags
        // Ongoing things (calls, navigation, downloads, foreground services) stay in the shade.
        if (flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0) return null
        val extras = n.extras ?: Bundle.EMPTY
        // Media: the Control Center shows Now Playing.
        if (isMedia(n, extras)) return null
        if (sbn.isSummary() && sbn.isGroup && sbn.groupKey in groupsWithChildren) return null
        if (ranking != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (ranking.isSuspended) return null
            // Do Not Disturb set to hide notifications from the list.
            if (ranking.suppressedVisualEffects and SystemNotificationManager.Policy.SUPPRESSED_EFFECT_NOTIFICATION_LIST != 0) {
                return null
            }
        }

        // Lock screen visibility only matters while the keyguard is up (normally never on the
        // home screen); then secret notifications are hidden and private ones show their public
        // version.
        var source = n
        var redacted = false
        if (locked) {
            when (effectiveVisibility(n, ranking)) {
                Notification.VISIBILITY_SECRET -> return null
                Notification.VISIBILITY_PRIVATE -> {
                    val publicVersion = n.publicVersion
                    if (publicVersion != null) source = publicVersion else redacted = true
                }
            }
        }

        val stackId = stackId(sbn.packageName, sbn.user)
        val appName = appName(sbn, stackId)
        val appLocked = sbn.packageName in hiddenPackages
        if (appLocked) redacted = true
        val content = when {
            appLocked -> Texts(appName, context.getString(com.android.launcher3.R.string.ios_lock_notification_hidden), "")
            redacted -> Texts(appName, "", "")
            else -> texts(source)
        }
        val title = content.title
        if (title.isEmpty() && content.body.isEmpty() && !redacted) return null

        val actions = if (redacted) {
            emptyList()
        } else {
            n.actions.orEmpty().mapNotNull { action ->
                val intent = action?.actionIntent ?: return@mapNotNull null
                val actionTitle = action.title?.toString()?.trim().orEmpty()
                if (actionTitle.isEmpty()) return@mapNotNull null
                val inputs = action.remoteInputs?.toList().orEmpty()
                NcAction(
                    title = actionTitle,
                    intent = intent,
                    remoteInputs = inputs,
                    replyInput = inputs.firstOrNull { it.allowFreeFormInput },
                )
            }
        }

        return NcNotification(
            key = sbn.key,
            stackId = stackId,
            packageName = sbn.packageName,
            user = sbn.user,
            appName = appName,
            title = title,
            body = content.body,
            expandedBody = content.expanded.ifEmpty { content.body },
            time = sbn.postTime,
            clearable = sbn.isClearable,
            autoCancel = flags and Notification.FLAG_AUTO_CANCEL != 0,
            contentIntent = n.contentIntent,
            actions = actions,
            channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.channelId else null,
            code = if (redacted || !copyButtonEnabled) null else runCatching { CodeCopier.codeOf(source) }.getOrNull(),
        )
    }

    private fun effectiveVisibility(n: Notification, ranking: NotificationListenerService.Ranking?): Int {
        var visibility = n.visibility
        val channel = if (ranking != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { ranking.channel }.getOrNull()
        } else {
            null
        }
        val channelVisibility = channel?.lockscreenVisibility ?: VISIBILITY_NO_OVERRIDE
        if (channelVisibility != VISIBILITY_NO_OVERRIDE) visibility = minOf(visibility, channelVisibility)
        return visibility
    }

    private fun isMedia(n: Notification, extras: Bundle): Boolean {
        if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return true
        if (n.category == Notification.CATEGORY_TRANSPORT) return true
        val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        return template.contains("MediaStyle")
    }

    private fun appName(sbn: StatusBarNotification, stackId: String): String {
        // Some system notifications ask to be shown under another name (android.substName).
        if (sbn.notification?.extras?.containsKey(EXTRA_SUBSTITUTE_APP_NAME) == true) {
            runCatching { sbn.getAppName(context).toString() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return appNames.getOrPut(stackId) {
            appsByStack[stackId]?.title?.toString()?.takeIf { it.isNotBlank() }
                ?: runCatching { context.getAppName(sbn.packageName).toString() }.getOrDefault(sbn.packageName)
        }
    }

    private class Texts(val title: String, val body: String, val expanded: String)

    private fun texts(n: Notification): Texts {
        val extras = n.extras ?: Bundle.EMPTY
        var title = extras.text(Notification.EXTRA_TITLE_BIG).ifEmpty { extras.text(Notification.EXTRA_TITLE) }
        val text = extras.text(Notification.EXTRA_TEXT)
        val bigText = extras.text(Notification.EXTRA_BIG_TEXT)
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotEmpty() } }
            .orEmpty()

        val messaging = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }.getOrNull()
        val messages = messaging?.messages.orEmpty().filter { !it.text.isNullOrBlank() }
        if (messaging != null && messages.isNotEmpty()) {
            val group = messaging.isGroupConversation
            val conversation = messaging.conversationTitle?.toString()?.trim().orEmpty()
            fun line(message: NotificationCompat.MessagingStyle.Message): String {
                val body = message.text?.toString()?.trim().orEmpty()
                val sender = message.person?.name?.toString()?.trim()
                return if (group && !sender.isNullOrEmpty()) "$sender: $body" else body
            }
            val last = messages.last()
            if (group && conversation.isNotEmpty()) {
                title = conversation
            } else if (title.isEmpty()) {
                title = last.person?.name?.toString()?.trim().orEmpty()
            }
            // Collapsed: the last few messages, one line each, so several new messages can be
            // read at a glance. Expanded: the recent conversation in full.
            fun short(text: String) = text.replace('\n', ' ').let {
                if (it.length > COLLAPSED_MESSAGE_CHARS) it.take(COLLAPSED_MESSAGE_CHARS).trimEnd() + "\u2026" else it
            }
            val recent = messages.takeLast(COLLAPSED_MESSAGES)
            return Texts(
                title = title,
                body = if (recent.size == 1) line(last) else recent.joinToString("\n") { short(line(it)) },
                expanded = messages.takeLast(MAX_EXPANDED_MESSAGES).joinToString("\n") { line(it) },
            )
        }

        val body = bigText.ifEmpty { text }.ifEmpty { lines.joinToString("\n") }
        val expanded = bigText.ifEmpty { lines.joinToString("\n") }.ifEmpty { text }
        return Texts(title = title, body = body, expanded = expanded)
    }

    private fun Bundle.text(key: String): String = runCatching { getCharSequence(key)?.toString()?.trim() }.getOrNull().orEmpty()

    private fun StatusBarNotification.isSummary(): Boolean =
        notification != null && notification.flags and Notification.FLAG_GROUP_SUMMARY != 0

    companion object {
        private const val TAG = "NotificationCenter"
        private const val EXTRA_SUBSTITUTE_APP_NAME = "android.substName"

        /** NotificationManager.VISIBILITY_NO_OVERRIDE (a channel without its own visibility). */
        private const val VISIBILITY_NO_OVERRIDE = -1000
        private const val MAX_EXPANDED_MESSAGES = 12

        /** Messages of a conversation shown on its collapsed card, and how long each may be. */
        private const val COLLAPSED_MESSAGES = 3
        private const val COLLAPSED_MESSAGE_CHARS = 48

        fun stackId(packageName: String, user: UserHandle) = "$packageName|${user.hashCode()}"
    }
}
