package app.lawnchair.ios.widgets

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.provider.CalendarContract
import android.text.format.DateUtils
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.WorkerThread
import com.android.launcher3.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Orchard small calendar widget (2x2): red weekday, big day of month and the next event of
 * today (or "No more events today").
 *
 * The weekday and day are TextClocks, so they roll over at midnight without any alarm. The
 * event line is refreshed:
 * - every 30 minutes (updatePeriodMillis),
 * - on date/time/time zone/locale changes and calendar provider changes (manifest receivers),
 * - by an inexact alarm when the shown event ends and at midnight.
 *
 * READ_CALENDAR is never requested automatically. Without it the widget shows a hint and
 * tapping it opens [IosCalendarPermissionActivity].
 */
class IosCalendarWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_LOCALE_CHANGED,
            Intent.ACTION_PROVIDER_CHANGED,
            ACTION_REFRESH,
            -> IosWidgetUtils.runAsync(this, context) { updateAll(it) }

            else -> super.onReceive(context, intent)
        }
    }

    override fun onDisabled(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(refreshPendingIntent(context))
    }

    companion object {
        private data class CalendarEvent(
            val id: Long,
            val title: String?,
            val begin: Long,
            val end: Long,
            val allDay: Boolean,
            val color: Int,
        )

        private const val TAG = "IosCalendarWidget"

        private const val ACTION_REFRESH = "app.lawnchair.ios.widgets.action.REFRESH_CALENDAR"

        private const val REQUEST_REFRESH = 0x105CA1E0
        private const val REQUEST_OPEN_CALENDAR = 0x105CA1E1
        private const val REQUEST_OPEN_EVENT = 0x105CA1E2
        private const val REQUEST_PERMISSION = 0x105CA1E3

        private const val MIN_REFRESH_DELAY_MS = DateUtils.MINUTE_IN_MILLIS

        private val PROJECTION = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.DISPLAY_COLOR,
        )
        private const val COLUMN_EVENT_ID = 0
        private const val COLUMN_TITLE = 1
        private const val COLUMN_BEGIN = 2
        private const val COLUMN_END = 3
        private const val COLUMN_ALL_DAY = 4
        private const val COLUMN_COLOR = 5

        private const val SELECTION = "${CalendarContract.Instances.VISIBLE} = 1 AND " +
            "(${CalendarContract.Instances.SELF_ATTENDEE_STATUS} IS NULL OR " +
            "${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != " +
            "${CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED})"

        /** Asks the provider to re-render all calendar widgets (e.g. after access was granted). */
        fun requestUpdate(context: Context) {
            context.sendBroadcast(
                Intent(context, IosCalendarWidgetProvider::class.java).setAction(ACTION_REFRESH),
            )
        }

        internal fun hasCalendarPermission(context: Context) =
            context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

        @WorkerThread
        private fun updateAll(context: Context) {
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val ids = IosWidgetUtils.appWidgetIds(context, IosCalendarWidgetProvider::class.java)
            if (ids.isEmpty()) {
                alarmManager?.cancel(refreshPendingIntent(context))
                return
            }

            val now = System.currentTimeMillis()
            val hasPermission = hasCalendarPermission(context)
            val event = if (hasPermission) loadNextEvent(context, now) else null
            AppWidgetManager.getInstance(context).updateAppWidget(ids, buildViews(context, hasPermission, event))

            // Refresh when the shown event ends, and at midnight for the new day's events.
            val zone = ZoneId.systemDefault()
            val nextMidnight = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val eventEnd = event?.takeUnless { it.allDay }?.end ?: Long.MAX_VALUE
            val triggerAt = minOf(eventEnd, nextMidnight).coerceAtLeast(now + MIN_REFRESH_DELAY_MS) + 1000
            alarmManager?.set(AlarmManager.RTC, triggerAt, refreshPendingIntent(context))
        }

        /**
         * The widget's views with today's next event, for the Smart Stack's Calendar page
         * ([IosSmartStack]). Queries the calendar provider: not on the main thread.
         */
        @WorkerThread
        internal fun buildCurrentViews(context: Context): RemoteViews {
            val hasPermission = hasCalendarPermission(context)
            val event = if (hasPermission) loadNextEvent(context, System.currentTimeMillis()) else null
            return buildViews(context, hasPermission, event)
        }

        private fun buildViews(context: Context, hasPermission: Boolean, event: CalendarEvent?): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.ios_widget_calendar)

            // Always set every state explicitly: hosts re-apply updates onto the existing views.
            val rootClick = if (hasPermission) calendarAppPendingIntent(context) else null
            views.setOnClickPendingIntent(android.R.id.background, rootClick ?: permissionPendingIntent(context))

            if (event == null) {
                val message = if (hasPermission) {
                    R.string.ios_widget_calendar_no_events
                } else {
                    R.string.ios_widget_calendar_grant_access
                }
                views.setViewVisibility(R.id.ios_widget_calendar_event, View.GONE)
                views.setViewVisibility(R.id.ios_widget_calendar_message, View.VISIBLE)
                views.setTextViewText(R.id.ios_widget_calendar_message, context.getString(message))
                return views
            }

            views.setViewVisibility(R.id.ios_widget_calendar_message, View.GONE)
            views.setViewVisibility(R.id.ios_widget_calendar_event, View.VISIBLE)
            views.setTextViewText(
                R.id.ios_widget_calendar_event_title,
                event.title?.takeIf { it.isNotBlank() } ?: context.getString(R.string.ios_widget_calendar_untitled),
            )
            views.setTextViewText(
                R.id.ios_widget_calendar_event_time,
                if (event.allDay) {
                    context.getString(R.string.ios_widget_calendar_all_day)
                } else {
                    DateUtils.formatDateRange(context, event.begin, event.end, DateUtils.FORMAT_SHOW_TIME)
                },
            )
            views.setInt(R.id.ios_widget_calendar_event_bar, "setColorFilter", event.color)
            val eventClick = eventPendingIntent(context, event) ?: rootClick ?: permissionPendingIntent(context)
            views.setOnClickPendingIntent(R.id.ios_widget_calendar_event, eventClick)
            return views
        }

        /**
         * Returns the event to show: the first timed event of today that hasn't ended yet
         * (in progress or upcoming), otherwise today's first all-day event, otherwise null.
         */
        @WorkerThread
        private fun loadNextEvent(context: Context, now: Long): CalendarEvent? {
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val startOfDay = today.atStartOfDay(zone).toInstant().toEpochMilli()
            val endOfDay = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            // All-day instances are stored in UTC, so widen the window by a day on each side
            // and filter below.
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
                ContentUris.appendId(it, startOfDay - DateUtils.DAY_IN_MILLIS)
                ContentUris.appendId(it, endOfDay + DateUtils.DAY_IN_MILLIS)
            }.build()

            try {
                context.contentResolver.query(
                    uri,
                    PROJECTION,
                    SELECTION,
                    null,
                    "${CalendarContract.Instances.BEGIN} ASC",
                )?.use { cursor ->
                    var allDayEvent: CalendarEvent? = null
                    while (cursor.moveToNext()) {
                        val begin = cursor.getLong(COLUMN_BEGIN)
                        val end = cursor.getLong(COLUMN_END)
                        val allDay = cursor.getInt(COLUMN_ALL_DAY) != 0
                        if (allDay) {
                            if (allDayEvent != null) continue
                            // All-day events span [start date, end date) in UTC.
                            val startDate = Instant.ofEpochMilli(begin).atZone(ZoneOffset.UTC).toLocalDate()
                            val endDate = Instant.ofEpochMilli(end).atZone(ZoneOffset.UTC).toLocalDate()
                                .let { if (it.isAfter(startDate)) it else startDate.plusDays(1) }
                            if (today.isBefore(startDate) || !today.isBefore(endDate)) continue
                        } else if (end <= now || begin >= endOfDay) {
                            continue
                        }
                        val colorValue = if (cursor.isNull(COLUMN_COLOR)) 0 else cursor.getInt(COLUMN_COLOR)
                        val event = CalendarEvent(
                            id = cursor.getLong(COLUMN_EVENT_ID),
                            title = cursor.getString(COLUMN_TITLE),
                            begin = begin,
                            end = end,
                            allDay = allDay,
                            color = if (colorValue == 0) {
                                context.getColor(R.color.ios_widget_red)
                            } else {
                                colorValue or Color.BLACK
                            },
                        )
                        if (!allDay) return event
                        allDayEvent = event
                    }
                    return allDayEvent
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Calendar access revoked", e)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to query calendar instances", e)
            }
            return null
        }

        private fun calendarAppPendingIntent(context: Context): PendingIntent? {
            val todayUri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time").also {
                ContentUris.appendId(it, System.currentTimeMillis())
            }.build()
            return IosWidgetUtils.activityPendingIntent(
                context,
                REQUEST_OPEN_CALENDAR,
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR),
                Intent(Intent.ACTION_VIEW, todayUri),
            )
        }

        private fun eventPendingIntent(context: Context, event: CalendarEvent): PendingIntent? {
            val intent = Intent(
                Intent.ACTION_VIEW,
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event.id),
            )
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.end)
                .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, event.allDay)
            return IosWidgetUtils.activityPendingIntent(context, REQUEST_OPEN_EVENT, intent)
        }

        private fun permissionPendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            REQUEST_PERMISSION,
            Intent(context, IosCalendarPermissionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun refreshPendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_REFRESH,
            Intent(context, IosCalendarWidgetProvider::class.java).setAction(ACTION_REFRESH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
