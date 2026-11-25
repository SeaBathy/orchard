package app.lawnchair.ios.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import android.widget.RemoteViews
import com.android.launcher3.R

/**
 * Orchard small analog clock widget (2x2). The AnalogClock in the layout ticks on its own,
 * so the provider only has to set the tap action (open the clock app).
 */
class IosClockWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetManager.updateAppWidget(appWidgetIds, buildViews(context))
    }

    companion object {
        private const val REQUEST_CODE = 0x105C10C0

        /** The widget's views; also a page of the Smart Stack ([IosSmartStack]). */
        internal fun buildViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.ios_widget_clock_analog)
            clockAppIntent(context, REQUEST_CODE)?.let {
                views.setOnClickPendingIntent(android.R.id.background, it)
            }
            return views
        }

        private const val PERMISSION_SET_ALARM = "com.android.alarm.permission.SET_ALARM"

        /** Opens the clock app (its alarms screen), like tapping the clock widget on the reference design. */
        internal fun clockAppIntent(context: Context, requestCode: Int): PendingIntent? {
            val showAlarms = Intent(AlarmClock.ACTION_SHOW_ALARMS)
            // Clock apps guard ACTION_SHOW_ALARMS with SET_ALARM; without it, just launch the app.
            val canShowAlarms = context.checkSelfPermission(PERMISSION_SET_ALARM) == PackageManager.PERMISSION_GRANTED
            val clockPackage = showAlarms.resolveActivity(context.packageManager)?.packageName
            val launchClockApp = clockPackage?.let { context.packageManager.getLaunchIntentForPackage(it) }
            val candidates = if (canShowAlarms) listOfNotNull(showAlarms, launchClockApp) else listOfNotNull(launchClockApp)
            return IosWidgetUtils.activityPendingIntent(context, requestCode, *candidates.toTypedArray())
        }
    }
}
