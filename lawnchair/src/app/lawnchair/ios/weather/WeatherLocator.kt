package app.lawnchair.ios.weather

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coarse device location for "My Location" weather widgets, from the platform LocationManager
 * only (no Google Play services). Only ACCESS_COARSE_LOCATION is ever used: the system then
 * hands out approximate locations, which are rounded further to two decimals by [WeatherPlace].
 */
internal object WeatherLocator {

    private const val TAG = "WeatherLocator"

    /** A last known location this recent is used instead of asking for a new one. */
    private const val FRESH_LOCATION_MS = 15 * 60 * 1000L

    /** Fallback when no new location could be found. */
    private const val FALLBACK_LOCATION_MS = 24 * 60 * 60 * 1000L

    private const val LOCATE_TIMEOUT_MS = 15_000L

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun isLocationEnabled(context: Context): Boolean {
        val manager = context.getSystemService(LocationManager::class.java) ?: return false
        return try {
            LocationManagerCompat.isLocationEnabled(manager)
        } catch (e: RuntimeException) {
            false
        }
    }

    /**
     * The most recent location the system already knows (from any app's earlier requests), if it
     * isn't older than [maxAgeMs]. Never turns anything on, so it's fine from the background;
     * note that without background location access the system may return nothing while the
     * launcher isn't in the foreground.
     */
    @SuppressLint("MissingPermission")
    fun lastKnown(context: Context, maxAgeMs: Long): Location? {
        if (!hasPermission(context)) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val providers = buildList {
            add(LocationManager.NETWORK_PROVIDER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            // Coarse access to the passive / GPS providers only exists from Android 12 on.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.PASSIVE_PROVIDER)
                add(LocationManager.GPS_PROVIDER)
            }
        }
        val best = providers.mapNotNull { provider ->
            try {
                manager.getLastKnownLocation(provider)
            } catch (e: SecurityException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        }.maxByOrNull { it.time } ?: return null
        val age = System.currentTimeMillis() - best.time
        return best.takeIf { age <= maxAgeMs }
    }

    /**
     * The device's coarse location for the location screen (foreground): a recent last known
     * location, else a new one from the network (or fused) provider, else an older last known
     * location. Null if there is none, location is off or the permission is missing.
     */
    suspend fun locate(context: Context): Location? {
        lastKnown(context, FRESH_LOCATION_MS)?.let { return it }
        if (!hasPermission(context)) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val provider = pickProvider(manager)
        val location = provider?.let { withTimeoutOrNull(LOCATE_TIMEOUT_MS) { requestSingle(context, manager, it) } }
        return location ?: lastKnown(context, FALLBACK_LOCATION_MS)
    }

    private fun pickProvider(manager: LocationManager): String? {
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            // No network location (e.g. no location services installed): coarse GPS, Android 12+.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.GPS_PROVIDER)
        }
        return candidates.firstOrNull { provider ->
            try {
                manager.isProviderEnabled(provider)
            } catch (e: RuntimeException) {
                false
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingle(context: Context, manager: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine { continuation ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val signal = CancellationSignal()
                continuation.invokeOnCancellation { signal.cancel() }
                try {
                    manager.getCurrentLocation(provider, signal, ContextCompat.getMainExecutor(context)) { location: Location? ->
                        if (continuation.isActive) continuation.resume(location)
                    }
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Couldn't request a location from $provider", e)
                    if (continuation.isActive) continuation.resume(null)
                }
            } else {
                val listener = SingleUpdateListener { location ->
                    if (continuation.isActive) continuation.resume(location)
                }
                continuation.invokeOnCancellation {
                    try {
                        manager.removeUpdates(listener)
                    } catch (e: RuntimeException) {
                        // Already removed.
                    }
                }
                try {
                    @Suppress("DEPRECATION")
                    manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Couldn't request a location from $provider", e)
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }

    /**
     * Pre-Android 11 single update listener. Implements every callback explicitly: on those
     * versions LocationListener has no default methods.
     */
    private class SingleUpdateListener(private val onResult: (Location?) -> Unit) : LocationListener {
        override fun onLocationChanged(location: Location) = onResult(location)

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

        override fun onProviderEnabled(provider: String) = Unit

        override fun onProviderDisabled(provider: String) = onResult(null)
    }
}
