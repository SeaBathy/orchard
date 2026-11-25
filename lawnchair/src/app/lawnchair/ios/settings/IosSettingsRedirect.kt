package app.lawnchair.ios.settings

import android.content.Context
import android.content.Intent
import android.os.Process
import app.lawnchair.ui.preferences.PreferenceActivity
import com.android.launcher3.LauncherSettings
import com.android.launcher3.model.data.ItemInfo

/**
 * Like the reference design-clone launchers, the home screen's Settings icon opens the Orchard Settings hub
 * (PreferenceActivity) instead of Android's Settings app. The hub links to every system screen
 * and has an "All Android Settings" row that opens the real app, so nothing is lost.
 *
 * Used by com.android.launcher3.touch.ItemClickHandler.
 */
object IosSettingsRedirect {

    /**
     * Whether tapping [item] (which would start [intent]) means opening the system Settings app
     * from its launcher icon. Only plain app icons of the main user are redirected; deep
     * shortcuts (e.g. a pinned "Battery" shortcut) and work-profile icons start normally.
     */
    @JvmStatic
    fun isSystemSettingsLaunch(context: Context, item: ItemInfo?, intent: Intent?): Boolean {
        val component = intent?.component ?: return false
        if (item != null) {
            if (item.itemType != LauncherSettings.Favorites.ITEM_TYPE_APPLICATION) return false
            val user = item.user
            if (user != null && user != Process.myUserHandle()) return false
        }
        val settingsPackage = SystemSettingsPackage.get(context) ?: return false
        if (component.packageName != settingsPackage) return false
        return SystemSettingsPackage.isMainLauncherActivity(context, component)
    }

    /** Opens the Settings hub (PreferenceActivity's start destination). */
    @JvmStatic
    fun createHubIntent(context: Context): Intent {
        // Resolve the hub's system links while the activity is starting.
        SystemLinks.prewarm(context)
        return Intent(context, PreferenceActivity::class.java)
    }
}
