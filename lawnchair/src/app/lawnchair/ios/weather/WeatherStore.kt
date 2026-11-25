package app.lawnchair.ios.weather

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Persistent state of the weather widgets, in a private SharedPreferences file:
 * - the settings of each widget (by app widget id),
 * - the last chosen settings, used by widgets added later (like the reference design remembering the location),
 * - the last forecast per place (raw Open-Meteo JSON, by [WeatherPlace.key]) with its download
 *   time, shown offline, and the time of the last download attempt (to back off on errors).
 */
internal class WeatherStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun settings(appWidgetId: Int): WeatherWidgetSettings? =
        WeatherWidgetSettings.fromJson(prefs.getString(widgetKey(appWidgetId), null))

    /** The settings chosen most recently for any widget, if any. */
    fun lastSettings(): WeatherWidgetSettings? = WeatherWidgetSettings.fromJson(prefs.getString(KEY_LAST_SETTINGS, null))

    /**
     * Saves the settings of a widget; [remember] also makes them the default of widgets added
     * later (when the user picked them, not for automatic location updates).
     */
    fun saveSettings(appWidgetId: Int, settings: WeatherWidgetSettings, remember: Boolean) {
        val json = settings.toJson()
        prefs.edit {
            putString(widgetKey(appWidgetId), json)
            if (remember) putString(KEY_LAST_SETTINGS, json)
        }
    }

    fun deleteSettings(appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        prefs.edit { appWidgetIds.forEach { remove(widgetKey(it)) } }
    }

    /** Widgets restored from a backup get new ids. */
    fun moveSettings(oldIds: IntArray, newIds: IntArray) {
        val moved = oldIds.indices.filter { it < newIds.size }.mapNotNull { i ->
            prefs.getString(widgetKey(oldIds[i]), null)?.let { newIds[i] to it }
        }
        if (moved.isEmpty()) return
        prefs.edit {
            oldIds.forEach { remove(widgetKey(it)) }
            moved.forEach { (id, json) -> putString(widgetKey(id), json) }
        }
    }

    fun forecast(placeKey: String): WeatherForecast? =
        prefs.getString(PREFIX_FORECAST + placeKey, null)?.let { WeatherForecast.parse(it) }

    /** When the cached forecast of the place was downloaded (wall clock millis), 0 if never. */
    fun fetchedAt(placeKey: String): Long = prefs.getLong(PREFIX_FETCHED + placeKey, 0L)

    fun saveForecast(placeKey: String, json: String, fetchedAt: Long) {
        prefs.edit {
            putString(PREFIX_FORECAST + placeKey, json)
            putLong(PREFIX_FETCHED + placeKey, fetchedAt)
        }
    }

    fun lastAttempt(placeKey: String): Long = prefs.getLong(PREFIX_ATTEMPT + placeKey, 0L)

    fun setLastAttempt(placeKey: String, time: Long) {
        prefs.edit { putLong(PREFIX_ATTEMPT + placeKey, time) }
    }

    /** Drops the cached forecasts of places no widget shows any more. */
    fun pruneForecasts(keepPlaceKeys: Set<String>) {
        val prefixes = arrayOf(PREFIX_FORECAST, PREFIX_FETCHED, PREFIX_ATTEMPT)
        val stale = prefs.all.keys.filter { key ->
            val prefix = prefixes.firstOrNull { key.startsWith(it) } ?: return@filter false
            key.substring(prefix.length) !in keepPlaceKeys
        }
        if (stale.isNotEmpty()) prefs.edit { stale.forEach { remove(it) } }
    }

    private companion object {
        const val PREFS_NAME = "ios_weather_widgets"
        const val KEY_LAST_SETTINGS = "last_settings"
        const val PREFIX_WIDGET = "widget:"
        const val PREFIX_FORECAST = "forecast:"
        const val PREFIX_FETCHED = "fetched:"
        const val PREFIX_ATTEMPT = "attempt:"

        fun widgetKey(appWidgetId: Int) = PREFIX_WIDGET + appWidgetId
    }
}
