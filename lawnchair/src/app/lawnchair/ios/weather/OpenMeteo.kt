package app.lawnchair.ios.weather

import androidx.annotation.WorkerThread
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/** A city found by [OpenMeteo.searchCities]. */
internal data class CitySearchResult(
    val name: String,
    /** "Region, Country" to tell same-named cities apart. */
    val detail: String,
    val latitude: Double,
    val longitude: Double,
)

/**
 * Minimal client for the free Open-Meteo APIs (https://open-meteo.com, no key, no account):
 * the forecast API and the geocoding (city search) API. This is the only network access of the
 * weather widgets. Requests carry nothing but the coordinates rounded to two decimals (or the
 * typed city name and the UI language for searches), with a generic User-Agent.
 *
 * Calls block; never call them on the main thread.
 */
internal object OpenMeteo {

    private const val FORECAST_URL = "https://api.open-meteo.com/v1/forecast"
    private const val GEOCODING_URL = "https://geocoding-api.open-meteo.com/v1/search"

    private const val FORECAST_PARAMETERS =
        "&current=temperature_2m,weather_code,is_day,wind_speed_10m" +
            "&hourly=temperature_2m,weather_code,is_day" +
            "&daily=temperature_2m_max,temperature_2m_min" +
            "&timezone=auto&timeformat=unixtime&forecast_days=2"

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val MAX_RESPONSE_BYTES = 512 * 1024
    private const val MAX_SEARCH_RESULTS = 10

    /** Generic on purpose: the platform default would include the device model. */
    private const val USER_AGENT = "WeatherWidget/1.0"

    /**
     * Downloads the forecast for [place] and returns the raw JSON (validated with
     * [WeatherForecast.parse]), which is what gets cached.
     */
    @WorkerThread
    @Throws(IOException::class)
    fun fetchForecast(place: WeatherPlace): String {
        val url = FORECAST_URL +
            "?latitude=" + coordinate(place.latitude) +
            "&longitude=" + coordinate(place.longitude) +
            FORECAST_PARAMETERS
        val body = get(url)
        if (WeatherForecast.parse(body) == null) throw IOException("Unexpected forecast response")
        return body
    }

    /** Cities matching [query] (at least 2 characters), names localized to [language]. */
    @WorkerThread
    @Throws(IOException::class)
    fun searchCities(query: String, language: String): List<CitySearchResult> {
        val url = GEOCODING_URL +
            "?name=" + URLEncoder.encode(query.trim(), "UTF-8") +
            "&count=" + MAX_SEARCH_RESULTS +
            "&language=" + URLEncoder.encode(language.ifBlank { "en" }, "UTF-8") +
            "&format=json"
        val root = try {
            JSONObject(get(url))
        } catch (e: JSONException) {
            throw IOException("Unexpected geocoding response", e)
        }
        val results = root.optJSONArray("results") ?: return emptyList()
        val cities = ArrayList<CitySearchResult>(results.length())
        val seen = HashSet<String>()
        for (i in 0 until results.length()) {
            val result = results.optJSONObject(i) ?: continue
            val name = result.text("name")
            val latitude = result.optDouble("latitude", Double.NaN)
            val longitude = result.optDouble("longitude", Double.NaN)
            if (name.isEmpty() || !WeatherPlace.isValid(latitude, longitude)) continue
            val detail = listOf(result.text("admin1"), result.text("country"))
                .filter { it.isNotEmpty() && it != name }
                .distinct()
                .joinToString(", ")
            val city = CitySearchResult(name, detail, WeatherPlace.round(latitude), WeatherPlace.round(longitude))
            if (seen.add("${city.name}|${city.detail}|${city.latitude},${city.longitude}")) cities += city
        }
        return cities
    }

    private fun coordinate(value: Double): String = String.format(Locale.US, "%.2f", WeatherPlace.round(value))

    /** optString() turns JSON null into "null". */
    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key, "").trim()

    @Throws(IOException::class)
    private fun get(url: String): String {
        val connection = try {
            URI(url).toURL().openConnection() as HttpURLConnection
        } catch (e: URISyntaxException) {
            throw IOException("Bad URL", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("Bad URL", e)
        }
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", USER_AGENT)
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            return connection.inputStream.use { readLimited(it) }
        } catch (e: SecurityException) {
            throw IOException("Network access denied", e)
        } finally {
            connection.disconnect()
        }
    }

    private fun readLimited(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            if (output.size() > MAX_RESPONSE_BYTES) throw IOException("Response too large")
        }
        return output.toString("UTF-8")
    }
}
