package app.lawnchair

import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.util.Log
import androidx.annotation.Keep
import app.lawnchair.icons.LawnchairIconProvider
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.LauncherAppState
import com.android.launcher3.icons.LauncherActivityCachingLogic as BaseLogic
import com.android.launcher3.util.ComponentKey

/**
 * Produces the titles of all app entries (home screen, dock, folders, App Library, search): every
 * title comes from the icon cache, which gets it from [getLabel].
 *
 * Priority: the user's own label (Customize > Label), then the generic Orchard name while the
 * app wears one of Orchard's built-in Orchard icons (app.lawnchair.ios.IosIconTheme), then the
 * app's own label.
 */
@Keep
class LauncherActivityCachingLogic(context: Context) : BaseLogic() {

    private val prefs = PreferenceManager.getInstance(context)

    override fun getLabel(info: LauncherActivityInfo): CharSequence {
        val key = ComponentKey(info.componentName, info.user)
        val customLabel = prefs.customAppName[key]
        if (!customLabel.isNullOrEmpty()) {
            return customLabel
        }
        return getDefaultLabel(info)
    }

    companion object {
        private const val TAG = "LauncherActivityCachingLogic"

        /**
         * The title of [info] when the user has not renamed it: the generic Orchard name (e.g.
         * "Mail") while the app is shown with a built-in Orchard icon, the app's own label
         * otherwise.
         */
        @JvmStatic
        fun getDefaultLabel(info: LauncherActivityInfo): CharSequence {
            val iosLabel = try {
                (LauncherAppState.getInstanceNoCreate()?.iconProvider as? LawnchairIconProvider)
                    ?.getIosThemeLabel(info.componentName, info.user)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to resolve the display label of ${info.componentName}", e)
                null
            }
            return if (!iosLabel.isNullOrEmpty()) iosLabel else info.label
        }
    }
}
