package app.lawnchair.ios.widgets

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.WorkerThread
import app.lawnchair.ios.weather.OpenMeteo
import app.lawnchair.ios.weather.WeatherForecast
import app.lawnchair.ios.weather.WeatherLocator
import app.lawnchair.ios.weather.WeatherPlace
import app.lawnchair.ios.weather.WeatherStore
import app.lawnchair.ios.weather.WeatherWidgetSettings
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Orchard small Weather widget (2x2): city, temperature, condition and today's high / low on
 * a sky gradient matching the conditions. [IosWeatherMediumWidgetProvider] is the medium (4x2)
 * variant with the next hours; both share everything below.
 *
 * Location: each widget has its own place and unit ([WeatherStore]), chosen in
 * [IosWeatherConfigActivity] (the widgets' configure activity, optional: until a place is
 * chosen the widget shows "Tap to set location"; widgets added later start with the place
 * chosen last). A "My Location" widget follows the device's coarse location whenever the
 * system already knows a newer one; no location is ever requested in the background.
 *
 * Data: forecasts come from Open-Meteo ([OpenMeteo]) and are cached per place, so the widgets
 * keep showing the last forecast offline (the current conditions then come from the cached
 * hourly forecast). Downloads run on a dedicated background thread, at most once an hour per
 * place, only while weather widgets exist and the network is up; with Battery Saver on, data
 * up to 3 hours old is kept. The refresh is an inexact, non-wakeup alarm (WorkManager isn't a
 * dependency of the launcher), re-armed after each update and cancelled once the last weather
 * widget is removed.
 *
 * Tapping a widget opens the device's weather app if there is one ([IosWeatherWidgetViews]),
 * else (and always while it has no forecast) the location screen.
 */
open class IosWeatherWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            Intent.ACTION_LOCALE_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            ACTION_REFRESH,
            -> enqueueUpdate(this, context)

            else -> super.onReceive(context, intent)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        WeatherStore(context).deleteSettings(appWidgetIds)
    }

    override fun onDisabled(context: Context) {
        // The last widget of this size is gone: the update cancels the refresh alarm unless
        // widgets of the other size still exist.
        enqueueUpdate(this, context)
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        WeatherStore(context).moveSettings(oldWidgetIds, newWidgetIds)
    }

    companion object {
        private const val TAG = "IosWeatherWidget"

        private const val ACTION_REFRESH = "app.lawnchair.ios.widgets.action.REFRESH_WEATHER"
        private const val REQUEST_REFRESH = 0x105CEA70

        private const val MINUTE_MS = 60 * 1000L
        private const val HOUR_MS = 60 * MINUTE_MS

        /** Forecasts are downloaded at most this often per place. */
        private const val REFRESH_INTERVAL_MS = HOUR_MS

        /** With Battery Saver on, forecasts this recent aren't refreshed. */
        private const val POWER_SAVE_REFRESH_INTERVAL_MS = 3 * HOUR_MS

        /** Minimum time between two download attempts of a place (after errors). */
        private const val MIN_ATTEMPT_INTERVAL_MS = 5 * MINUTE_MS

        /** Next check while a place's forecast is missing or stale (offline, errors...). */
        private const val RETRY_DELAY_MS = 15 * MINUTE_MS

        /** "My Location" widgets move to a last known location up to this old. */
        private const val LOCATION_MAX_AGE_MS = 6 * HOUR_MS

        /**
         * How long a broadcast is kept alive (goAsync) while its update runs. Kept under the
         * 10 s limit of foreground broadcasts; a slow download simply finishes afterwards.
         */
        private const val BROADCAST_HOLD_MS = 8_000L

        /** Serial, so updates never overlap; not a launcher executor, as downloads block. */
        private val executor: ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "IosWeatherWidget").apply { isDaemon = true }
        }

        /** True while an update is queued but hasn't started yet (it covers later requests). */
        private val updateQueued = AtomicBoolean(false)

        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

        /** Re-renders all weather widgets, downloading forecasts that are due (e.g. after settings changed). */
        fun requestUpdate(context: Context) {
            context.sendBroadcast(
                Intent(context, IosWeatherWidgetProvider::class.java).setAction(ACTION_REFRESH),
            )
        }

        private fun enqueueUpdate(receiver: BroadcastReceiver, context: Context) {
            if (!updateQueued.compareAndSet(false, true)) return
            val appContext = context.applicationContext
            val pendingResult = receiver.goAsync()
            val finished = AtomicBoolean(false)
            val finish = Runnable {
                if (finished.compareAndSet(false, true)) pendingResult?.finish()
            }
            mainHandler.postDelayed(finish, BROADCAST_HOLD_MS)
            executor.execute {
                updateQueued.set(false)
                try {
                    updateAll(appContext)
                } catch (e: RuntimeException) {
                    Log.e(TAG, "Failed to update weather widgets", e)
                } finally {
                    mainHandler.removeCallbacks(finish)
                    finish.run()
                }
            }
        }

        @WorkerThread
        private fun updateAll(context: Context) {
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val smallIds = IosWidgetUtils.appWidgetIds(context, IosWeatherWidgetProvider::class.java)
            val mediumIds = IosWidgetUtils.appWidgetIds(context, IosWeatherMediumWidgetProvider::class.java)
            // Smart Stacks with a Weather page have a place of their own, kept up to date here too;
            // they draw their pages themselves (IosSmartStack), told once the data changed.
            val stackIds = IosSmartStack.weatherStackIds(context)
            val store = WeatherStore(context)
            if (smallIds.isEmpty() && mediumIds.isEmpty() && stackIds.isEmpty()) {
                alarmManager?.cancel(refreshPendingIntent(context))
                store.pruneForecasts(emptySet())
                return
            }

            val settings = loadSettings(store, smallIds + mediumIds + stackIds)
            followDeviceLocation(context, store, settings)

            val now = System.currentTimeMillis()
            val places = settings.values.map { it.place }.distinctBy { it.key }
            val refreshInterval = refreshInterval(context)
            val online = isOnline(context)
            val due = places.filter { online && isDue(store, it.key, now, refreshInterval) }

            // Show what we have right away ("Updating…" for places without a forecast yet).
            val dueKeys = due.mapTo(HashSet()) { it.key }
            render(context, store, smallIds, mediumIds, settings, dueKeys)
            if (due.isNotEmpty()) {
                for (place in due) download(store, place)
                render(context, store, smallIds, mediumIds, settings, emptySet())
            }
            if (stackIds.isNotEmpty()) IosSmartStack.notifyChanged(context)
            store.pruneForecasts(places.mapTo(HashSet()) { it.key })

            if (places.isEmpty()) {
                // Only unconfigured widgets: nothing to refresh until a place is chosen.
                alarmManager?.cancel(refreshPendingIntent(context))
                return
            }
            val delay = places.minOf { nextCheckDelay(store, it.key, System.currentTimeMillis(), refreshInterval) }
            alarmManager?.set(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + delay,
                refreshPendingIntent(context),
            )
        }

        /** The settings of each widget; widgets without any start with the last chosen ones. */
        private fun loadSettings(store: WeatherStore, ids: IntArray): MutableMap<Int, WeatherWidgetSettings> {
            val result = HashMap<Int, WeatherWidgetSettings>()
            val inherited by lazy { store.lastSettings() }
            for (id in ids) {
                val own = store.settings(id)
                    ?: inherited?.also { store.saveSettings(id, it, remember = false) }
                if (own != null) result[id] = own
            }
            return result
        }

        /** Moves "My Location" widgets to the newest location the system already knows. */
        private fun followDeviceLocation(context: Context, store: WeatherStore, settings: MutableMap<Int, WeatherWidgetSettings>) {
            if (settings.values.none { it.place.isCurrentLocation }) return
            val location = WeatherLocator.lastKnown(context, LOCATION_MAX_AGE_MS) ?: return
            val place = WeatherPlace.currentLocation(location.latitude, location.longitude)
            for (entry in settings.entries) {
                val current = entry.value
                if (!current.place.isCurrentLocation || current.place.key == place.key) continue
                val updated = current.copy(place = place)
                entry.setValue(updated)
                store.saveSettings(entry.key, updated, remember = false)
            }
        }

        private fun isDue(store: WeatherStore, key: String, now: Long, refreshInterval: Long): Boolean {
            if (age(store.fetchedAt(key), now) < refreshInterval) return false
            return age(store.lastAttempt(key), now) >= MIN_ATTEMPT_INTERVAL_MS
        }

        private fun nextCheckDelay(store: WeatherStore, key: String, now: Long, refreshInterval: Long): Long {
            val age = age(store.fetchedAt(key), now)
            return if (age < refreshInterval) refreshInterval - age else RETRY_DELAY_MS
        }

        /** Time since [time] (wall clock), "forever" if never or in the future (clock changed). */
        private fun age(time: Long, now: Long): Long = if (time in 1..now) now - time else Long.MAX_VALUE

        private fun refreshInterval(context: Context): Long {
            val powerSave = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
            return if (powerSave) POWER_SAVE_REFRESH_INTERVAL_MS else REFRESH_INTERVAL_MS
        }

        private fun isOnline(context: Context): Boolean {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return true
            return try {
                val network = manager.activeNetwork ?: return false
                manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            } catch (e: SecurityException) {
                true
            }
        }

        @WorkerThread
        private fun download(store: WeatherStore, place: WeatherPlace) {
            store.setLastAttempt(place.key, System.currentTimeMillis())
            try {
                val json = OpenMeteo.fetchForecast(place)
                store.saveForecast(place.key, json, System.currentTimeMillis())
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't download the forecast: ${e.message}")
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't download the forecast", e)
            }
        }

        @WorkerThread
        private fun render(
            context: Context,
            store: WeatherStore,
            smallIds: IntArray,
            mediumIds: IntArray,
            settings: Map<Int, WeatherWidgetSettings>,
            updatingKeys: Set<String>,
        ) {
            val manager = AppWidgetManager.getInstance(context)
            val now = System.currentTimeMillis()
            val forecasts = HashMap<String, WeatherForecast?>()
            // Resolved once per pass, and only if a widget has a forecast to tap through to.
            val weatherApp by lazy { IosWeatherWidgetViews.weatherAppPendingIntent(context) }
            fun forecastOf(place: WeatherPlace): WeatherForecast? {
                if (!forecasts.containsKey(place.key)) forecasts[place.key] = store.forecast(place.key)
                return forecasts[place.key]
            }
            for ((ids, medium) in listOf(smallIds to false, mediumIds to true)) {
                for (id in ids) {
                    val widgetSettings = settings[id]
                    val views = IosWeatherWidgetViews.build(
                        context = context,
                        appWidgetId = id,
                        medium = medium,
                        settings = widgetSettings,
                        forecast = widgetSettings?.let { forecastOf(it.place) },
                        updating = widgetSettings != null && widgetSettings.place.key in updatingKeys,
                        now = now,
                        openWeatherApp = { weatherApp },
                    )
                    try {
                        manager.updateAppWidget(id, views)
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Couldn't update weather widget $id", e)
                    }
                }
            }
        }

        private fun refreshPendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_REFRESH,
            Intent(context, IosWeatherWidgetProvider::class.java).setAction(ACTION_REFRESH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/** Orchard medium Weather widget (4x2): [IosWeatherWidgetProvider] plus the next hours. */
class IosWeatherMediumWidgetProvider : IosWeatherWidgetProvider()
