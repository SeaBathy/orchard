package app.lawnchair.ios

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences.PreferenceManager

/**
 * "Lock From Everywhere" and "Lock Settings and Uninstalling" for Locked Apps.
 *
 * Orchard itself only sees what is opened through it. While one of these settings is on, its
 * accessibility service is also told when another window comes to the front
 * ([app.lawnchair.ios.system.OrchardAccessibilityService]); this class then puts the lock
 * ([AppLockActivity]) over a locked app that was opened from Recents, a notification or another
 * app. Only the package (and, for the uninstall dialog, the window's class name) is looked at.
 *
 * It cannot stop someone who restarts the phone in safe mode or uses a computer (ADB): that is
 * what the phone's own screen lock is for. Main thread only.
 */
object IosAppLockGuard {

    /** The locked app that was unlocked and is still in front. */
    private var unlocked: String? = null

    /** The app the lock is showing over right now. */
    private var asking: String? = null

    private var guarded: Set<String> = emptySet()
    private var installers: Set<String> = emptySet()
    private var guardedAt = 0L
    private val realApps = HashMap<String, Boolean>()

    /** When [unlocked] was set: the Home Screen showing for a moment right after does not lock it again. */
    private var unlockedAt = 0L

    /** Until when the uninstall dialog opens without asking (it closes itself while the lock is up). */
    private var uninstallFreeUntil = 0L

    /** [packageName] was just unlocked through Orchard: it is not asked again while it stays in front. */
    @JvmStatic
    fun markUnlocked(packageName: String) {
        unlocked = packageName
        unlockedAt = SystemClock.elapsedRealtime()
    }

    @JvmStatic
    fun onScreenOff() {
        unlocked = null
        uninstallFreeUntil = 0L
    }

    /** A window of [packageName] came to the front. */
    @JvmStatic
    fun onWindow(service: AccessibilityService, packageName: String, className: String?) {
        if (packageName == service.packageName) {
            // Back on the Home Screen: everything is locked again. Not in the moment between the
            // lock closing and the app that was just unlocked from the Home Screen opening.
            val justUnlocked = SystemClock.elapsedRealtime() - unlockedAt < JUST_UNLOCKED_MS
            if (className == LawnchairLauncher::class.java.name && asking == null && !justUnlocked) unlocked = null
            return
        }
        // Orchard itself is pressing one of Android's switches for Control Center.
        if (app.lawnchair.ios.system.OrchardToggles.isRunning) return
        refresh(service)
        var needsLock = packageName in guarded
        val uninstall = !needsLock && packageName in installers && className?.contains("ninstall") == true
        if (uninstall) needsLock = SystemClock.elapsedRealtime() >= uninstallFreeUntil
        if (!needsLock) {
            // Another real app (not the keyboard or a system window) in front: lock again.
            if (isRealApp(service, packageName)) unlocked = null
            return
        }
        if (packageName == unlocked || packageName == asking) return
        if (!IosAppLock.canAuthenticate(service, packageName)) return
        asking = packageName
        AppLockActivity.ask(
            service,
            packageName,
            IosAppLock.title(service, label(service, packageName)),
            onCancel = {
                asking = null
                goHome(service)
            },
        ) {
            asking = null
            markUnlocked(packageName)
            // Android's uninstall dialog closed itself under the lock: the next try goes through.
            if (uninstall) uninstallFreeUntil = SystemClock.elapsedRealtime() + UNINSTALL_FREE_MS
        }
    }

    private fun refresh(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (guardedAt != 0L && now - guardedAt < REFRESH_MS) return
        guardedAt = now
        val prefs = PreferenceManager.getInstance(context)
        val set = HashSet<String>()
        if (prefs.iosAppLockEverywhere.get()) set += IosAppLock.lockedPackages(context)
        val uninstallers = HashSet<String>()
        if (prefs.iosAppLockProtect.get()) {
            val pm = context.packageManager
            runCatching { pm.resolveActivity(Intent(Settings.ACTION_SETTINGS), 0)?.activityInfo?.packageName }
                .getOrNull()?.let(set::add)
            uninstallers += listOf("com.google.android.packageinstaller", "com.android.packageinstaller")
            runCatching {
                val delete = Intent(Intent.ACTION_DELETE, Uri.fromParts("package", context.packageName, null))
                pm.resolveActivity(delete, 0)?.activityInfo?.packageName
            }.getOrNull()?.takeIf { it != "android" }?.let(uninstallers::add)
        }
        set.remove(context.packageName)
        guarded = set
        installers = uninstallers
    }

    /** Whether [packageName] is an app the user opens (has an icon, or is a home app). */
    private fun isRealApp(context: Context, packageName: String): Boolean = realApps.getOrPut(packageName) {
        val pm = context.packageManager
        runCatching {
            pm.getLaunchIntentForPackage(packageName) != null ||
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                    .any { it.activityInfo?.packageName == packageName }
        }.getOrDefault(false)
    }

    private fun label(context: Context, packageName: String): String? = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrNull()

    private fun goHome(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private const val REFRESH_MS = 2_000L
    private const val JUST_UNLOCKED_MS = 3_000L
    private const val UNINSTALL_FREE_MS = 60_000L
}
