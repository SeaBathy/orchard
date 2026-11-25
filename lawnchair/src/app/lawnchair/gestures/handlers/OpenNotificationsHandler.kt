package app.lawnchair.gestures.handlers

import android.annotation.SuppressLint
import android.content.Context
import app.lawnchair.LawnchairLauncher
import app.lawnchair.ios.notifications.NotificationCenterView
import com.android.launcher3.LauncherState
import java.lang.reflect.InvocationTargetException

/**
 * "Open notifications": the Orchard Notification Center while it is on (Orchard never pulls Android's
 * shade from the home screen then), Android's notification shade when it is off.
 */
class OpenNotificationsHandler(context: Context) : GestureHandler(context) {

    override suspend fun onTrigger(launcher: LawnchairLauncher) {
        if (NotificationCenterView.isEnabled(launcher) && launcher.isInState(LauncherState.NORMAL)) {
            if (NotificationCenterView.show(launcher)) return
        }
        expandSystemShade(context)
    }

    companion object {
        /** Pulls down Android's own notification shade (EXPAND_STATUS_BAR). */
        @SuppressLint("WrongConstant")
        @JvmStatic
        fun expandSystemShade(context: Context) {
            try {
                Class.forName("android.app.StatusBarManager")
                    .getMethod("expandNotificationsPanel")
                    .apply { isAccessible = true }
                    .invoke(context.getSystemService("statusbar"))
            } catch (e: IllegalAccessException) {
                e.printStackTrace()
            } catch (e: InvocationTargetException) {
                e.printStackTrace()
            } catch (e: NoSuchMethodException) {
                e.printStackTrace()
            } catch (e: ClassNotFoundException) {
                e.printStackTrace()
            }
        }
    }
}
