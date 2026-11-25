package app.lawnchair.ios.widgets

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.DrawableRes
import app.lawnchair.ios.weather.TemperatureUnit
import app.lawnchair.ios.weather.WeatherCondition
import app.lawnchair.ios.weather.WeatherForecast
import app.lawnchair.ios.weather.WeatherHour
import app.lawnchair.ios.weather.WeatherWidgetSettings
import com.android.launcher3.R
import java.time.DateTimeException
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Builds the RemoteViews of the small and medium Weather widgets
 * (layout/ios_widget_weather.xml, layout/ios_widget_weather_medium.xml).
 */
internal object IosWeatherWidgetViews {

    private const val REQUEST_OPEN_WEATHER_APP = 0x105CEA72

    /** Intent.CATEGORY_APP_WEATHER (API 31), spelled out for older SDK levels. */
    private const val CATEGORY_APP_WEATHER = "android.intent.category.APP_WEATHER"

    /** Weather apps that may not declare CATEGORY_APP_WEATHER, in order of preference. */
    private val WEATHER_APP_PACKAGES = listOf(
        "com.google.android.apps.weather",
        "com.sec.android.daemonapp",
        "com.miui.weather2",
        "net.oneplus.weather",
        "com.coloros.weather2",
        "com.huawei.android.totemweather",
        "org.breezyweather",
    )

    /** "Now" and the next 5 hours. */
    private const val HOUR_COUNT = 6

    private class HourViews(val container: Int, val time: Int, val icon: Int, val temperature: Int)

    private val HOUR_VIEWS by lazy {
        listOf(
            HourViews(
                R.id.ios_widget_weather_hour_0,
                R.id.ios_widget_weather_hour_0_time,
                R.id.ios_widget_weather_hour_0_icon,
                R.id.ios_widget_weather_hour_0_temperature,
            ),
            HourViews(
                R.id.ios_widget_weather_hour_1,
                R.id.ios_widget_weather_hour_1_time,
                R.id.ios_widget_weather_hour_1_icon,
                R.id.ios_widget_weather_hour_1_temperature,
            ),
            HourViews(
                R.id.ios_widget_weather_hour_2,
                R.id.ios_widget_weather_hour_2_time,
                R.id.ios_widget_weather_hour_2_icon,
                R.id.ios_widget_weather_hour_2_temperature,
            ),
            HourViews(
                R.id.ios_widget_weather_hour_3,
                R.id.ios_widget_weather_hour_3_time,
                R.id.ios_widget_weather_hour_3_icon,
                R.id.ios_widget_weather_hour_3_temperature,
            ),
            HourViews(
                R.id.ios_widget_weather_hour_4,
                R.id.ios_widget_weather_hour_4_time,
                R.id.ios_widget_weather_hour_4_icon,
                R.id.ios_widget_weather_hour_4_temperature,
            ),
            HourViews(
                R.id.ios_widget_weather_hour_5,
                R.id.ios_widget_weather_hour_5_time,
                R.id.ios_widget_weather_hour_5_icon,
                R.id.ios_widget_weather_hour_5_temperature,
            ),
        )
    }

    /** One column of the hourly forecast. */
    private class HourContent(val time: String, @DrawableRes val icon: Int, val temperature: String)

    /** Everything a widget shows. All of it is applied on every update (see [apply]). */
    private class Content(
        @DrawableRes val background: Int,
        val city: String,
        val followsLocation: Boolean,
        val temperature: String,
        @DrawableRes val icon: Int,
        val condition: String,
        val highLow: String?,
        val hours: List<HourContent>,
        val click: PendingIntent,
        val description: String,
    )

    /**
     * @param settings null while the widget has no location yet ("Tap to set location").
     * @param forecast the cached forecast of the widget's place, if any.
     * @param updating whether that forecast is being downloaded right now.
     * @param openWeatherApp the tap action once there is a forecast (null: no weather app).
     */
    fun build(
        context: Context,
        appWidgetId: Int,
        medium: Boolean,
        settings: WeatherWidgetSettings?,
        forecast: WeatherForecast?,
        updating: Boolean,
        now: Long,
        openWeatherApp: () -> PendingIntent?,
    ): RemoteViews {
        val content = content(context, appWidgetId, medium, settings, forecast, updating, now, openWeatherApp)
        val views = RemoteViews(
            context.packageName,
            if (medium) R.layout.ios_widget_weather_medium else R.layout.ios_widget_weather,
        )
        apply(views, content, medium)
        return views
    }

    private fun content(
        context: Context,
        appWidgetId: Int,
        medium: Boolean,
        settings: WeatherWidgetSettings?,
        forecast: WeatherForecast?,
        updating: Boolean,
        now: Long,
        openWeatherApp: () -> PendingIntent?,
    ): Content {
        val configure = IosWeatherConfigActivity.pendingIntent(context, appWidgetId)
        val noTemperature = context.getString(R.string.ios_widget_weather_no_temperature)

        if (settings == null) {
            val title = context.getString(R.string.ios_widget_weather_label)
            val message = context.getString(R.string.ios_widget_weather_set_location)
            return Content(
                background = R.drawable.ios_widget_weather_bg_clear_day,
                city = title,
                followsLocation = false,
                temperature = noTemperature,
                icon = R.drawable.ios_weather_ic_cloud_sun,
                condition = message,
                highLow = null,
                hours = emptyList(),
                click = configure,
                description = "$title, $message",
            )
        }

        val place = settings.place
        val city = if (place.isCurrentLocation) {
            context.getString(R.string.ios_widget_weather_my_location)
        } else {
            place.name
        }
        val current = forecast?.currentAt(now)
        if (forecast == null || current == null) {
            val message = context.getString(
                if (updating) R.string.ios_widget_weather_updating else R.string.ios_widget_weather_unavailable,
            )
            return Content(
                background = R.drawable.ios_widget_weather_bg_clear_day,
                city = city,
                followsLocation = place.isCurrentLocation,
                temperature = noTemperature,
                icon = R.drawable.ios_weather_ic_cloud,
                condition = message,
                highLow = null,
                hours = emptyList(),
                click = configure,
                description = "$city, $message",
            )
        }

        val unit = settings.unit
        val condition = forecast.conditionOf(current)
        val temperature = unit.format(current.temperature)
        val conditionText = context.getString(condition.text(current.isDay))
        // Like the reference design, the day's range always includes the current temperature.
        val highLow = forecast.dayAt(now)?.let { day ->
            context.getString(
                R.string.ios_widget_weather_high_low,
                unit.format(maxOf(day.high, current.temperature)),
                unit.format(minOf(day.low, current.temperature)),
            )
        }
        return Content(
            background = condition.background(current.isDay),
            city = city,
            followsLocation = place.isCurrentLocation,
            temperature = temperature,
            icon = condition.icon(current.isDay),
            condition = conditionText,
            highLow = highLow,
            hours = if (medium) hours(context, forecast, current, condition, unit, now) else emptyList(),
            click = openWeatherApp() ?: configure,
            description = listOfNotNull(city, temperature, conditionText, highLow).joinToString(", "),
        )
    }

    /** "Now" and the next hours, labelled in the place's time zone (like the reference design). */
    private fun hours(
        context: Context,
        forecast: WeatherForecast,
        current: WeatherHour,
        currentCondition: WeatherCondition,
        unit: TemperatureUnit,
        now: Long,
    ): List<HourContent> {
        val next = forecast.nextHours(now, HOUR_COUNT - 1)
        if (next.isEmpty()) return emptyList()
        val formatter = hourFormatter(context)
        val result = ArrayList<HourContent>(HOUR_COUNT)
        result += HourContent(
            time = context.getString(R.string.ios_widget_weather_now),
            icon = currentCondition.icon(current.isDay),
            temperature = unit.format(current.temperature),
        )
        for (hour in next) {
            val label = try {
                formatter.format(Instant.ofEpochSecond(hour.time).atZone(forecast.zone))
            } catch (e: DateTimeException) {
                ""
            }
            result += HourContent(
                time = label,
                icon = forecast.conditionOf(hour).icon(hour.isDay),
                temperature = unit.format(hour.temperature),
            )
        }
        return result
    }

    /** "15" with the 24-hour clock, else the locale's compact hour ("3PM"). */
    private fun hourFormatter(context: Context): DateTimeFormatter {
        val locale = Locale.getDefault()
        val is24Hour = DateFormat.is24HourFormat(context)
        val pattern = if (is24Hour) {
            "HH"
        } else {
            DateFormat.getBestDateTimePattern(locale, "ha").filterNot { it.isWhitespace() }
        }
        return try {
            DateTimeFormatter.ofPattern(pattern, locale)
        } catch (e: IllegalArgumentException) {
            // ICU pattern letters java.time doesn't know (e.g. day periods).
            DateTimeFormatter.ofPattern(if (is24Hour) "HH" else "ha", locale)
        }
    }

    /**
     * Sets every view: hosts re-apply updates onto the existing views, so nothing may be left
     * over from a previous state.
     */
    private fun apply(views: RemoteViews, content: Content, medium: Boolean) {
        views.setInt(android.R.id.background, "setBackgroundResource", content.background)
        views.setTextViewText(R.id.ios_widget_weather_city, content.city)
        views.setTextViewCompoundDrawablesRelative(
            R.id.ios_widget_weather_city,
            0,
            0,
            if (content.followsLocation) R.drawable.ios_weather_ic_location_small else 0,
            0,
        )
        views.setTextViewText(R.id.ios_widget_weather_temperature, content.temperature)
        views.setImageViewResource(R.id.ios_widget_weather_icon, content.icon)
        views.setTextViewText(R.id.ios_widget_weather_condition, content.condition)
        if (content.highLow != null) {
            views.setTextViewText(R.id.ios_widget_weather_high_low, content.highLow)
            views.setViewVisibility(R.id.ios_widget_weather_high_low, View.VISIBLE)
        } else {
            views.setTextViewText(R.id.ios_widget_weather_high_low, "")
            views.setViewVisibility(R.id.ios_widget_weather_high_low, View.GONE)
        }

        if (medium) {
            views.setViewVisibility(
                R.id.ios_widget_weather_hours,
                if (content.hours.isEmpty()) View.GONE else View.VISIBLE,
            )
            HOUR_VIEWS.forEachIndexed { index, ids ->
                val hour = content.hours.getOrNull(index)
                if (hour == null) {
                    // Keeps the columns' widths when fewer hours are known.
                    views.setViewVisibility(ids.container, View.INVISIBLE)
                } else {
                    views.setViewVisibility(ids.container, View.VISIBLE)
                    views.setTextViewText(ids.time, hour.time)
                    views.setImageViewResource(ids.icon, hour.icon)
                    views.setTextViewText(ids.temperature, hour.temperature)
                }
            }
        }

        views.setOnClickPendingIntent(android.R.id.background, content.click)
        views.setContentDescription(android.R.id.background, content.description)
    }

    /**
     * Opens the weather app: the default (or only) app declaring CATEGORY_APP_WEATHER, else a
     * well-known one. Null if there's none; the widget then opens its location screen.
     */
    fun weatherAppPendingIntent(context: Context): PendingIntent? {
        val packageManager = context.packageManager
        val candidates = ArrayList<Intent>()
        candidates += Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, CATEGORY_APP_WEATHER)
        for (packageName in WEATHER_APP_PACKAGES) {
            val launchIntent = try {
                packageManager.getLaunchIntentForPackage(packageName)
            } catch (e: RuntimeException) {
                null
            }
            if (launchIntent != null) candidates += launchIntent
        }
        return IosWidgetUtils.activityPendingIntent(context, REQUEST_OPEN_WEATHER_APP, *candidates.toTypedArray())
    }
}
