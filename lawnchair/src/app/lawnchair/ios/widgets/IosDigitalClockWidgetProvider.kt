package app.lawnchair.ios.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.widget.RemoteViews
import com.android.launcher3.R
import java.util.Locale

/**
 * Orchard medium digital clock widget (4x2): big time (12/24h aware through TextClock)
 * and a localized "Monday, November 22" date line. Both TextClocks update themselves.
 */
class IosDigitalClockWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == Intent.ACTION_LOCALE_CHANGED) {
            // The date pattern is resolved for the current locale, so rebuild it.
            val ids = IosWidgetUtils.appWidgetIds(context, IosDigitalClockWidgetProvider::class.java)
            if (ids.isNotEmpty()) {
                onUpdate(context, AppWidgetManager.getInstance(context), ids)
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetManager.updateAppWidget(appWidgetIds, buildViews(context))
    }

    companion object {
        private const val REQUEST_CODE = 0x105C10C1
        private const val DATE_SKELETON = "EEEEMMMMd"

        /** The widget's views; also the wide Smart Stack's clock page ([IosSmartStack]). */
        internal fun buildViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.ios_widget_clock_digital)
            val datePattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), DATE_SKELETON)
            views.setCharSequence(R.id.ios_widget_clock_date, "setFormat12Hour", datePattern)
            views.setCharSequence(R.id.ios_widget_clock_date, "setFormat24Hour", datePattern)
            IosClockWidgetProvider.clockAppIntent(context, REQUEST_CODE)?.let {
                views.setOnClickPendingIntent(android.R.id.background, it)
            }
            return views
        }
    }
}
