package app.lawnchair.ios.weather

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.android.launcher3.R
import java.time.DateTimeException
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * A place the weather is shown for. Coordinates are always rounded to two decimals (about 1 km):
 * that is all that's ever stored, and all that's sent to Open-Meteo.
 */
internal data class WeatherPlace(
    /** City name; empty for [isCurrentLocation] places, which are shown as "My Location". */
    val name: String,
    val latitude: Double,
    val longitude: Double,
    /** Follows the device's (coarse) location instead of a fixed city. */
    val isCurrentLocation: Boolean,
) {
    /** Forecast cache key: places with the same rounded coordinates share one forecast. */
    val key: String get() = String.format(Locale.US, "%.2f,%.2f", latitude, longitude)

    fun toJson(): JSONObject = JSONObject()
        .put(KEY_NAME, name)
        .put(KEY_LATITUDE, latitude)
        .put(KEY_LONGITUDE, longitude)
        .put(KEY_CURRENT, isCurrentLocation)

    companion object {
        private const val KEY_NAME = "name"
        private const val KEY_LATITUDE = "lat"
        private const val KEY_LONGITUDE = "lon"
        private const val KEY_CURRENT = "current"

        fun round(value: Double): Double = (value * 100.0).roundToLong() / 100.0

        fun city(name: String, latitude: Double, longitude: Double) =
            WeatherPlace(name, round(latitude), round(longitude), isCurrentLocation = false)

        fun currentLocation(latitude: Double, longitude: Double) =
            WeatherPlace("", round(latitude), round(longitude), isCurrentLocation = true)

        fun isValid(latitude: Double, longitude: Double) =
            latitude in -90.0..90.0 && longitude in -180.0..180.0

        fun fromJson(json: JSONObject): WeatherPlace? {
            val latitude = json.optDouble(KEY_LATITUDE, Double.NaN)
            val longitude = json.optDouble(KEY_LONGITUDE, Double.NaN)
            if (!isValid(latitude, longitude)) return null
            return WeatherPlace(
                name = if (json.isNull(KEY_NAME)) "" else json.optString(KEY_NAME, ""),
                latitude = round(latitude),
                longitude = round(longitude),
                isCurrentLocation = json.optBoolean(KEY_CURRENT, false),
            )
        }
    }
}

internal enum class TemperatureUnit(val code: String) {
    CELSIUS("c"),
    FAHRENHEIT("f"),
    ;

    fun fromCelsius(celsius: Double): Double = if (this == FAHRENHEIT) celsius * 9.0 / 5.0 + 32.0 else celsius

    /** A rounded temperature without unit letter, like the reference design: "21°". */
    fun format(celsius: Double): String {
        if (celsius.isNaN() || celsius.isInfinite()) return "--"
        return String.format(Locale.getDefault(), "%d°", fromCelsius(celsius).roundToInt())
    }

    companion object {
        /** Regions using Fahrenheit for everyday temperatures. */
        private val FAHRENHEIT_REGIONS = setOf("US", "AS", "BS", "BZ", "FM", "GU", "KY", "LR", "MH", "MP", "PR", "PW", "VI")

        fun fromCode(code: String?): TemperatureUnit? = entries.firstOrNull { it.code == code }

        /**
         * The unit of the device's region: the Android 14+ "Temperature" regional preference
         * (locale extension "mu") when set, else °F in the US (and the few other °F regions).
         */
        fun localeDefault(): TemperatureUnit {
            val locale = Locale.getDefault(Locale.Category.FORMAT)
            when (locale.getUnicodeLocaleType("mu")) {
                "fahrenhe" -> return FAHRENHEIT
                "celsius" -> return CELSIUS
            }
            return if (locale.country.uppercase(Locale.ROOT) in FAHRENHEIT_REGIONS) FAHRENHEIT else CELSIUS
        }
    }
}

/** What one weather widget shows: a place and a temperature unit. */
internal data class WeatherWidgetSettings(val place: WeatherPlace, val unit: TemperatureUnit) {

    fun toJson(): String = place.toJson().put(KEY_UNIT, unit.code).toString()

    companion object {
        private const val KEY_UNIT = "unit"

        fun fromJson(value: String?): WeatherWidgetSettings? {
            if (value.isNullOrEmpty()) return null
            return try {
                val json = JSONObject(value)
                val place = WeatherPlace.fromJson(json) ?: return null
                val unit = TemperatureUnit.fromCode(json.optString(KEY_UNIT)) ?: TemperatureUnit.localeDefault()
                WeatherWidgetSettings(place, unit)
            } catch (e: JSONException) {
                null
            }
        }
    }
}

/**
 * Orchard conditions for the WMO weather codes reported by Open-Meteo, with their texts,
 * icons and card backgrounds by day and by night.
 */
internal enum class WeatherCondition(
    @StringRes private val dayText: Int,
    @StringRes private val nightText: Int,
    @DrawableRes private val dayIcon: Int,
    @DrawableRes private val nightIcon: Int,
    @DrawableRes private val dayBackground: Int,
    @DrawableRes private val nightBackground: Int,
    /** Calm-sky conditions that become "Windy" with strong wind. */
    val canBeWindy: Boolean = false,
) {
    CLEAR(
        R.string.ios_weather_condition_sunny, R.string.ios_weather_condition_clear,
        R.drawable.ios_weather_ic_sun, R.drawable.ios_weather_ic_moon,
        R.drawable.ios_widget_weather_bg_clear_day, R.drawable.ios_widget_weather_bg_clear_night,
        canBeWindy = true,
    ),
    MOSTLY_CLEAR(
        R.string.ios_weather_condition_mostly_sunny, R.string.ios_weather_condition_mostly_clear,
        R.drawable.ios_weather_ic_cloud_sun, R.drawable.ios_weather_ic_cloud_moon,
        R.drawable.ios_widget_weather_bg_clear_day, R.drawable.ios_widget_weather_bg_clear_night,
        canBeWindy = true,
    ),
    PARTLY_CLOUDY(
        R.string.ios_weather_condition_partly_cloudy, R.string.ios_weather_condition_partly_cloudy,
        R.drawable.ios_weather_ic_cloud_sun, R.drawable.ios_weather_ic_cloud_moon,
        R.drawable.ios_widget_weather_bg_clear_day, R.drawable.ios_widget_weather_bg_clear_night,
        canBeWindy = true,
    ),
    CLOUDY(
        R.string.ios_weather_condition_cloudy, R.string.ios_weather_condition_cloudy,
        R.drawable.ios_weather_ic_cloud, R.drawable.ios_weather_ic_cloud,
        R.drawable.ios_widget_weather_bg_cloudy_day, R.drawable.ios_widget_weather_bg_cloudy_night,
        canBeWindy = true,
    ),
    FOGGY(
        R.string.ios_weather_condition_foggy, R.string.ios_weather_condition_foggy,
        R.drawable.ios_weather_ic_fog, R.drawable.ios_weather_ic_fog,
        R.drawable.ios_widget_weather_bg_fog_day, R.drawable.ios_widget_weather_bg_cloudy_night,
    ),
    DRIZZLE(
        R.string.ios_weather_condition_drizzle, R.string.ios_weather_condition_drizzle,
        R.drawable.ios_weather_ic_rain, R.drawable.ios_weather_ic_rain,
        R.drawable.ios_widget_weather_bg_rain_day, R.drawable.ios_widget_weather_bg_rain_night,
    ),
    FREEZING_DRIZZLE(
        R.string.ios_weather_condition_freezing_drizzle, R.string.ios_weather_condition_freezing_drizzle,
        R.drawable.ios_weather_ic_rain, R.drawable.ios_weather_ic_rain,
        R.drawable.ios_widget_weather_bg_rain_day, R.drawable.ios_widget_weather_bg_rain_night,
    ),
    RAIN(
        R.string.ios_weather_condition_rain, R.string.ios_weather_condition_rain,
        R.drawable.ios_weather_ic_rain, R.drawable.ios_weather_ic_rain,
        R.drawable.ios_widget_weather_bg_rain_day, R.drawable.ios_widget_weather_bg_rain_night,
    ),
    HEAVY_RAIN(
        R.string.ios_weather_condition_heavy_rain, R.string.ios_weather_condition_heavy_rain,
        R.drawable.ios_weather_ic_rain, R.drawable.ios_weather_ic_rain,
        R.drawable.ios_widget_weather_bg_rain_day, R.drawable.ios_widget_weather_bg_rain_night,
    ),
    FREEZING_RAIN(
        R.string.ios_weather_condition_freezing_rain, R.string.ios_weather_condition_freezing_rain,
        R.drawable.ios_weather_ic_rain, R.drawable.ios_weather_ic_rain,
        R.drawable.ios_widget_weather_bg_rain_day, R.drawable.ios_widget_weather_bg_rain_night,
    ),
    SHOWERS(
        R.string.ios_weather_condition_showers, R.string.ios_weather_condition_showers,
        R.drawable.ios_weather_ic_rain, R.drawable.ios_weather_ic_rain,
        R.drawable.ios_widget_weather_bg_rain_day, R.drawable.ios_widget_weather_bg_rain_night,
    ),
    FLURRIES(
        R.string.ios_weather_condition_flurries, R.string.ios_weather_condition_flurries,
        R.drawable.ios_weather_ic_snow, R.drawable.ios_weather_ic_snow,
        R.drawable.ios_widget_weather_bg_snow_day, R.drawable.ios_widget_weather_bg_cloudy_night,
    ),
    SNOW(
        R.string.ios_weather_condition_snow, R.string.ios_weather_condition_snow,
        R.drawable.ios_weather_ic_snow, R.drawable.ios_weather_ic_snow,
        R.drawable.ios_widget_weather_bg_snow_day, R.drawable.ios_widget_weather_bg_cloudy_night,
    ),
    HEAVY_SNOW(
        R.string.ios_weather_condition_heavy_snow, R.string.ios_weather_condition_heavy_snow,
        R.drawable.ios_weather_ic_snow, R.drawable.ios_weather_ic_snow,
        R.drawable.ios_widget_weather_bg_snow_day, R.drawable.ios_widget_weather_bg_cloudy_night,
    ),
    SNOW_SHOWERS(
        R.string.ios_weather_condition_snow_showers, R.string.ios_weather_condition_snow_showers,
        R.drawable.ios_weather_ic_snow, R.drawable.ios_weather_ic_snow,
        R.drawable.ios_widget_weather_bg_snow_day, R.drawable.ios_widget_weather_bg_cloudy_night,
    ),
    THUNDERSTORMS(
        R.string.ios_weather_condition_thunderstorms, R.string.ios_weather_condition_thunderstorms,
        R.drawable.ios_weather_ic_thunder, R.drawable.ios_weather_ic_thunder,
        R.drawable.ios_widget_weather_bg_storm, R.drawable.ios_widget_weather_bg_storm,
    ),
    WINDY(
        R.string.ios_weather_condition_windy, R.string.ios_weather_condition_windy,
        R.drawable.ios_weather_ic_wind, R.drawable.ios_weather_ic_wind,
        R.drawable.ios_widget_weather_bg_cloudy_day, R.drawable.ios_widget_weather_bg_cloudy_night,
    ),
    ;

    @StringRes
    fun text(isDay: Boolean): Int = if (isDay) dayText else nightText

    @DrawableRes
    fun icon(isDay: Boolean): Int = if (isDay) dayIcon else nightIcon

    @DrawableRes
    fun background(isDay: Boolean): Int = if (isDay) dayBackground else nightBackground

    companion object {
        /** See the "Weather variable documentation" (WMO code table) of the Open-Meteo API. */
        fun fromWmoCode(code: Int): WeatherCondition = when (code) {
            0 -> CLEAR
            1 -> MOSTLY_CLEAR
            2 -> PARTLY_CLOUDY
            3 -> CLOUDY
            45, 48 -> FOGGY
            51, 53, 55 -> DRIZZLE
            56, 57 -> FREEZING_DRIZZLE
            61, 63 -> RAIN
            65, 82 -> HEAVY_RAIN
            66, 67 -> FREEZING_RAIN
            80, 81 -> SHOWERS
            71, 77 -> FLURRIES
            73 -> SNOW
            75 -> HEAVY_SNOW
            85, 86 -> SNOW_SHOWERS
            95, 96, 99 -> THUNDERSTORMS
            else -> CLOUDY
        }
    }
}

/** One hour of the forecast (or the current conditions). Temperatures are in °C. */
internal class WeatherHour(
    /** Unix time in seconds. */
    val time: Long,
    val temperature: Double,
    val code: Int,
    val isDay: Boolean,
)

/** One day of the forecast: [start] is the place's local midnight (Unix seconds). */
internal class WeatherDay(val start: Long, val high: Double, val low: Double)

/** A parsed Open-Meteo forecast response. */
internal class WeatherForecast(
    /** Time zone of the place (hours are shown in the place's local time, like the reference design). */
    val zone: ZoneId,
    val current: WeatherHour,
    /** Current wind speed in km/h, NaN if unknown. */
    private val windSpeed: Double,
    val hourly: List<WeatherHour>,
    val daily: List<WeatherDay>,
) {

    /**
     * The current conditions at [nowMillis]: the reported ones while recent, else (old cached
     * data, e.g. offline) the forecast for the hour containing [nowMillis]; null when the
     * forecast doesn't cover it any more.
     */
    fun currentAt(nowMillis: Long): WeatherHour? {
        val now = nowMillis / 1000
        if (now - current.time in -HOUR..MAX_CURRENT_AGE) return current
        val index = hourIndexAt(now)
        return if (index >= 0) hourly[index] else null
    }

    /** The condition of [hour]; the current conditions become "Windy" with strong wind. */
    fun conditionOf(hour: WeatherHour): WeatherCondition {
        val condition = WeatherCondition.fromWmoCode(hour.code)
        if (hour === current && condition.canBeWindy && windSpeed >= WINDY_KMH) return WeatherCondition.WINDY
        return condition
    }

    /** Up to [count] forecast hours after the one containing [nowMillis]. */
    fun nextHours(nowMillis: Long, count: Int): List<WeatherHour> {
        val now = nowMillis / 1000
        val index = hourIndexAt(now)
        if (index < 0) return hourly.filter { it.time > now }.take(count)
        return hourly.subList(index + 1, minOf(hourly.size, index + 1 + count))
    }

    /** The day containing [nowMillis] (in the place's time zone), if forecast. */
    fun dayAt(nowMillis: Long): WeatherDay? {
        val now = nowMillis / 1000
        val index = daily.indexOfLast { it.start <= now }
        if (index < 0) return null
        // Days are 23 to 25 hours long around DST changes.
        val end = daily.getOrNull(index + 1)?.start ?: (daily[index].start + DAY + HOUR)
        return daily[index].takeIf { now < end }
    }

    private fun hourIndexAt(now: Long): Int {
        val index = hourly.indexOfLast { it.time <= now }
        return if (index >= 0 && now - hourly[index].time < HOUR) index else -1
    }

    companion object {
        private const val HOUR = 3600L
        private const val DAY = 24 * HOUR

        /** Reported current conditions are used for this long, then the hourly forecast. */
        private const val MAX_CURRENT_AGE = 90 * 60L

        /** The reference design calls it "Windy" from about 40 km/h (25 mph) of sustained wind. */
        private const val WINDY_KMH = 40.0

        /** Parses an Open-Meteo forecast response; null if it isn't one. */
        fun parse(json: String): WeatherForecast? = try {
            parse(JSONObject(json))
        } catch (e: JSONException) {
            null
        }

        private fun parse(root: JSONObject): WeatherForecast? {
            val currentJson = root.optJSONObject("current") ?: return null
            val currentTemperature = currentJson.optDouble("temperature_2m", Double.NaN)
            val currentTime = currentJson.optLong("time", 0L)
            if (currentTemperature.isNaN() || currentTime <= 0L) return null
            val current = WeatherHour(
                time = currentTime,
                temperature = currentTemperature,
                code = currentJson.optInt("weather_code", -1),
                isDay = currentJson.optInt("is_day", 1) != 0,
            )

            val hourly = ArrayList<WeatherHour>()
            root.optJSONObject("hourly")?.let { json ->
                val times = json.optJSONArray("time") ?: return@let
                val temperatures = json.optJSONArray("temperature_2m") ?: return@let
                val codes = json.optJSONArray("weather_code")
                val days = json.optJSONArray("is_day")
                for (i in 0 until times.length()) {
                    val time = times.optLong(i, 0L)
                    val temperature = temperatures.optDouble(i, Double.NaN)
                    if (time <= 0L || temperature.isNaN()) continue
                    hourly += WeatherHour(time, temperature, codes.intAt(i, -1), days.intAt(i, 1) != 0)
                }
            }

            val daily = ArrayList<WeatherDay>()
            root.optJSONObject("daily")?.let { json ->
                val times = json.optJSONArray("time") ?: return@let
                val highs = json.optJSONArray("temperature_2m_max") ?: return@let
                val lows = json.optJSONArray("temperature_2m_min") ?: return@let
                for (i in 0 until times.length()) {
                    val start = times.optLong(i, 0L)
                    val high = highs.optDouble(i, Double.NaN)
                    val low = lows.optDouble(i, Double.NaN)
                    if (start <= 0L || high.isNaN() || low.isNaN()) continue
                    daily += WeatherDay(start, high, low)
                }
            }

            return WeatherForecast(
                zone = zoneOf(root),
                current = current,
                windSpeed = currentJson.optDouble("wind_speed_10m", Double.NaN),
                hourly = hourly.sortedBy { it.time },
                daily = daily.sortedBy { it.start },
            )
        }

        private fun JSONArray?.intAt(index: Int, fallback: Int): Int = this?.optInt(index, fallback) ?: fallback

        private fun zoneOf(root: JSONObject): ZoneId {
            val id = if (root.isNull("timezone")) "" else root.optString("timezone", "")
            if (id.isNotEmpty()) {
                try {
                    return ZoneId.of(id)
                } catch (e: DateTimeException) {
                    // Unknown to this device's tz database: fall back to the fixed offset.
                }
            }
            return try {
                ZoneOffset.ofTotalSeconds(root.optInt("utc_offset_seconds", 0))
            } catch (e: DateTimeException) {
                ZoneOffset.UTC
            }
        }
    }
}
