package app.lawnchair.ios.glass

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import android.view.Surface
import androidx.annotation.MainThread
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.util.SimpleBroadcastReceiver
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Device tilt for the Liquid Glass highlights: the specular rim's bright spot turns a few
 * degrees ([offsetDegrees], at most [MAX_OFFSET_DEGREES]) as the phone moves, then drifts back to
 * rest when it is held still, like the reference design.
 *
 * Battery: the rotation vector sensor (game rotation vector, no magnetometer) is only listened to
 * at ~20 Hz while
 *  - at least one [Listener] is registered (glass drawables register only while visible: a
 *    [GlassDrawable] with [GlassDrawable.tiltEnabled] follows its View's aggregated visibility,
 *    which also turns false when the launcher window is hidden),
 *  - the home screen is showing ([bindHomeScreen]: launcher state NORMAL, EDIT_MODE or
 *    SPRING_LOADED),
 *  - Battery Saver is off.
 * Otherwise it is unregistered and the offset returns to 0. While a floating view (folder,
 * overlay) covers the home screen, samples cause no redraws. Listeners are only notified when the
 * offset changed noticeably, so a phone lying still causes no redraws. No allocations per sample.
 *
 * Main thread only.
 */
object GlassTilt {

    /** Notified (main thread) when [offsetDegrees] changed: redraw. */
    fun interface Listener {
        fun onGlassTiltChanged()
    }

    const val MAX_OFFSET_DEGREES = 12f

    /** Current rotation of the glass light direction, in degrees (0 = at rest). */
    @JvmStatic
    var offsetDegrees = 0f
        private set

    private const val SAMPLING_PERIOD_US = 50_000 // 20 Hz
    private const val SMOOTHING = 0.3f // low-pass of the raw samples
    private const val REST_DRIFT = 0.025f // baseline follow rate: back to rest in ~2 s
    private const val GAIN_ROLL = 46f // degrees per unit of sideways gravity change
    private const val GAIN_PITCH = -16f
    private const val NOTIFY_THRESHOLD_DEGREES = 0.2f

    private val listeners = ArrayList<WeakReference<Listener>>()
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    private var appContext: Context? = null
    private var sensorManager: SensorManager? = null
    private var sensor: Sensor? = null
    private var accelerometerOnly = false
    private var sensorRegistered = false
    private var displayRotation = Surface.ROTATION_0

    private var powerSave = false
    private var powerReceiverRegistered = false
    private val powerReceiver = SimpleBroadcastReceiver { onPowerSaveChanged() }

    private var homeLauncher: WeakReference<Launcher>? = null
    private var homeVisible = true
    private val stateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionStart(toState: LauncherState) {
            // Leaving the home screen stops right away; coming back waits for the end.
            if (!isHomeState(toState)) setHomeVisible(false)
        }

        override fun onStateTransitionComplete(finalState: LauncherState) {
            setHomeVisible(isHomeState(finalState))
        }
    }

    private val rotation = FloatArray(9)
    private var hasSample = false
    private var smoothX = 0f
    private var smoothY = 0f
    private var restX = 0f
    private var restY = 0f
    private var notifiedOffset = 0f

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            onSample(event)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    // ---------------------------------------------------------------------------------------------
    // API
    // ---------------------------------------------------------------------------------------------

    /** Adds a listener (weakly referenced) that wants live tilt updates while it is visible. */
    @JvmStatic
    @MainThread
    fun addListener(context: Context, listener: Listener) {
        if (appContext == null) appContext = context.applicationContext ?: context
        if (listeners.none { it.get() === listener }) listeners += WeakReference(listener)
        update()
    }

    @JvmStatic
    @MainThread
    fun removeListener(listener: Listener) {
        if (listeners.removeAll { it.get() === listener || it.get() == null }) update()
    }

    /**
     * Ties tilt tracking to [context]'s launcher state: only on the home screen (and its edit
     * mode). Call when the home screen's views attach; no-op for non-launcher contexts.
     */
    @JvmStatic
    @MainThread
    fun bindHomeScreen(context: Context) {
        val launcher = runCatching { Launcher.getLauncher(context) }.getOrNull() ?: return
        val current = homeLauncher?.get()
        if (current === launcher) return
        current?.stateManager?.removeStateListener(stateListener)
        homeLauncher = WeakReference(launcher)
        launcher.stateManager.addStateListener(stateListener)
        setHomeVisible(isHomeState(launcher.stateManager.state))
    }

    /** Undoes [bindHomeScreen] (the home screen's views detached). */
    @JvmStatic
    @MainThread
    fun unbindHomeScreen(context: Context) {
        val launcher = runCatching { Launcher.getLauncher(context) }.getOrNull() ?: return
        if (homeLauncher?.get() !== launcher) return
        launcher.stateManager.removeStateListener(stateListener)
        homeLauncher = null
        setHomeVisible(true)
    }

    // ---------------------------------------------------------------------------------------------
    // Registration
    // ---------------------------------------------------------------------------------------------

    private fun isHomeState(state: LauncherState?): Boolean =
        state == LauncherState.NORMAL || state == LauncherState.EDIT_MODE || state == LauncherState.SPRING_LOADED

    private fun setHomeVisible(visible: Boolean) {
        if (homeVisible == visible) return
        homeVisible = visible
        update()
    }

    private fun onPowerSaveChanged() {
        val context = appContext ?: return
        val saving = runCatching { context.getSystemService(PowerManager::class.java)?.isPowerSaveMode }
            .getOrNull() ?: false
        if (saving == powerSave) return
        powerSave = saving
        update()
    }

    private fun update() {
        listeners.removeAll { it.get() == null }
        val context = appContext ?: return
        val wanted = listeners.isNotEmpty()

        if (wanted && !powerReceiverRegistered) {
            runCatching { powerReceiver.register(context, PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) }
                .onSuccess { powerReceiverRegistered = true }
            powerSave = runCatching { context.getSystemService(PowerManager::class.java)?.isPowerSaveMode }
                .getOrNull() ?: false
        } else if (!wanted && powerReceiverRegistered) {
            powerReceiver.unregisterReceiverSafely(context)
            powerReceiverRegistered = false
        }

        val listen = wanted && homeVisible && !powerSave
        if (listen && !sensorRegistered) {
            registerSensor(context)
        } else if (!listen && sensorRegistered) {
            unregisterSensor()
        }
    }

    private fun registerSensor(context: Context) {
        val manager = sensorManager
            ?: context.getSystemService(SensorManager::class.java)?.also { sensorManager = it }
            ?: return
        val chosen = sensor ?: (
            manager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
                ?: manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
                ?: manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            )?.also {
            sensor = it
            accelerometerOnly = it.type == Sensor.TYPE_ACCELEROMETER
        } ?: return
        displayRotation = runCatching {
            context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
        }.getOrNull() ?: Surface.ROTATION_0
        hasSample = false
        sensorRegistered = runCatching {
            manager.registerListener(sensorListener, chosen, SAMPLING_PERIOD_US, handler)
        }.getOrDefault(false)
    }

    private fun unregisterSensor() {
        runCatching { sensorManager?.unregisterListener(sensorListener) }
        sensorRegistered = false
        hasSample = false
        if (offsetDegrees != 0f) {
            offsetDegrees = 0f
            notifiedOffset = 0f
            notifyListeners()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Samples
    // ---------------------------------------------------------------------------------------------

    private fun onSample(event: SensorEvent) {
        if (!sensorRegistered) return
        // "Up" (opposite to gravity) in device coordinates.
        var upX: Float
        var upY: Float
        if (accelerometerOnly) {
            val v = event.values
            if (v.size < 3) return
            val norm = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            if (norm < 0.5f) return
            upX = v[0] / norm
            upY = v[1] / norm
        } else {
            SensorManager.getRotationMatrixFromVector(rotation, event.values)
            // Third row: the world's up axis expressed in device coordinates.
            upX = rotation[6]
            upY = rotation[7]
        }
        // Device axes to screen axes.
        when (displayRotation) {
            Surface.ROTATION_90 -> {
                val x = upX
                upX = upY
                upY = -x
            }
            Surface.ROTATION_180 -> {
                upX = -upX
                upY = -upY
            }
            Surface.ROTATION_270 -> {
                val x = upX
                upX = -upY
                upY = x
            }
        }
        if (!hasSample) {
            hasSample = true
            smoothX = upX
            smoothY = upY
            restX = upX
            restY = upY
            return
        }
        smoothX += SMOOTHING * (upX - smoothX)
        smoothY += SMOOTHING * (upY - smoothY)
        restX += REST_DRIFT * (smoothX - restX)
        restY += REST_DRIFT * (smoothY - restY)
        val offset = ((smoothX - restX) * GAIN_ROLL + (smoothY - restY) * GAIN_PITCH)
            .coerceIn(-MAX_OFFSET_DEGREES, MAX_OFFSET_DEGREES)
        if (abs(offset - notifiedOffset) < NOTIFY_THRESHOLD_DEGREES) return
        // A folder / overlay covers the home screen: no redraws underneath.
        if (isHomeCovered()) return
        offsetDegrees = offset
        notifiedOffset = offset
        notifyListeners()
    }

    private fun isHomeCovered(): Boolean {
        val launcher = homeLauncher?.get() ?: return false
        return runCatching { AbstractFloatingView.getTopOpenView(launcher) != null }.getOrDefault(false)
    }

    private fun notifyListeners() {
        // Index loop: a listener may unregister itself; no iterator allocation per sample.
        var i = 0
        while (i < listeners.size) {
            val listener = listeners[i].get()
            if (listener == null) {
                listeners.removeAt(i)
                continue
            }
            listener.onGlassTiltChanged()
            i++
        }
    }
}
