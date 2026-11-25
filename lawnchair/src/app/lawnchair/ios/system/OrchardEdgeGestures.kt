package app.lawnchair.ios.system

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.annotation.MainThread
import kotlin.math.roundToInt

/** A strip along one screen edge where Orchard catches touches system-wide. */
data class EdgeZone(
    val edge: Edge,
    /** Where the strip starts along the edge, 0..1 (from the left for TOP/BOTTOM, the top for LEFT/RIGHT). */
    val start: Float = 0f,
    /** Where the strip ends along the edge, 0..1. */
    val end: Float = 1f,
    /** How far the strip reaches into the screen. */
    val thicknessDp: Float = 16f,
) {
    enum class Edge { LEFT, TOP, RIGHT, BOTTOM }
}

/** Receives the touches that land in a registered [EdgeZone]. */
fun interface EdgeGestureListener {
    /**
     * A touch event inside [zone], on the main thread. Use [MotionEvent.getRawX] /
     * [MotionEvent.getRawY] for screen coordinates. Return true from ACTION_DOWN to receive the
     * rest of the gesture (it keeps coming even when the finger leaves the strip).
     *
     * The strip only ever sees touches on itself, never what is on screen.
     */
    fun onEdgeTouch(zone: EdgeZone, event: MotionEvent): Boolean
}

/**
 * System-wide edge gestures for Control Center / Notification Center: register a zone and get the
 * touches that start in it, in any app. Implemented with invisible TYPE_ACCESSIBILITY_OVERLAY
 * windows of [OrchardAccessibilityService], so zones are only live while that service runs
 * ([isAvailable]); registrations are kept and come back when it is turned on again.
 *
 * Zones are suspended while Orchard's lock screen cover is up ([setSuspended]) so no panel can
 * be pulled over a locked phone. Main thread only.
 */
object OrchardEdgeGestures {

    private const val TAG = "OrchardEdgeGestures"

    /** A registered zone; [close] removes it. */
    class Registration internal constructor(
        val zone: EdgeZone,
        internal val listener: EdgeGestureListener,
    ) : AutoCloseable {
        override fun close() = OrchardEdgeGestures.unregister(this)
    }

    private val registrations = LinkedHashSet<Registration>()
    private val suspendedBy = HashSet<Any>()
    private var host: EdgeZoneHost? = null

    /** Whether zones are live (the accessibility service is on and nothing suspends them). */
    val isAvailable: Boolean get() = host != null && suspendedBy.isEmpty()

    @MainThread
    fun register(zone: EdgeZone, listener: EdgeGestureListener): Registration {
        val registration = Registration(zone, listener)
        registrations += registration
        if (suspendedBy.isEmpty()) host?.add(registration)
        return registration
    }

    @MainThread
    fun unregister(registration: Registration) {
        if (registrations.remove(registration)) host?.remove(registration)
    }

    /** Hides every zone while any [owner] asks for it (e.g. the lock screen cover). */
    @MainThread
    fun setSuspended(owner: Any, suspended: Boolean) {
        val wasSuspended = suspendedBy.isNotEmpty()
        if (suspended) suspendedBy += owner else suspendedBy -= owner
        val isSuspended = suspendedBy.isNotEmpty()
        if (wasSuspended == isSuspended) return
        val current = host ?: return
        if (isSuspended) current.removeAll() else registrations.forEach(current::add)
    }

    internal fun attach(service: OrchardAccessibilityService) {
        host?.removeAll()
        host = EdgeZoneHost(service).also { newHost ->
            if (suspendedBy.isEmpty()) registrations.forEach(newHost::add)
        }
    }

    internal fun detach(service: OrchardAccessibilityService) {
        val current = host ?: return
        if (current.service !== service) return
        current.removeAll()
        host = null
    }

    internal fun onDisplayChanged() {
        host?.relayoutAll()
    }

    /**
     * A plain tap landed on a strip at ([x], [y]): it was meant for what is under it, such as the
     * phone call or screen recording chip in Android's status bar. The strips step aside for a
     * moment and the tap is repeated for the window below.
     */
    @MainThread
    fun passTapThrough(x: Float, y: Float) {
        host?.passTapThrough(x, y)
    }

    private class EdgeZoneHost(val service: OrchardAccessibilityService) {
        // The accessibility service's WindowManager carries the token that allows
        // TYPE_ACCESSIBILITY_OVERLAY windows without SYSTEM_ALERT_WINDOW.
        private val windowManager = service.getSystemService(WindowManager::class.java)
        private val views = LinkedHashMap<Registration, View>()

        fun add(registration: Registration) {
            if (views.containsKey(registration)) return
            val wm = windowManager ?: return
            val view = EdgeZoneView(service, registration) { v, focusable -> setFocusable(v, registration, focusable) }
            try {
                wm.addView(view, layoutParams(registration.zone))
                views[registration] = view
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    runCatching {
                        view.windowInsetsController?.systemBarsBehavior =
                            android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    }
                }
            } catch (e: RuntimeException) {
                Log.w(OrchardEdgeGestures.TAG, "Could not add an edge zone", e)
            }
        }

        /**
         * Over another app, a touch on a strip makes the strip the focused window until the finger
         * lifts: Android hands a swipe from the top edge to its notification shade unless the
         * focused window has "transient bars by swipe" behaviour, which the strip has and most
         * apps don't. Never over the launcher (its window has that behaviour itself).
         */
        fun setFocusable(view: View, registration: Registration, focusable: Boolean) {
            if (views[registration] !== view) return
            val wm = windowManager ?: return
            val params = layoutParams(registration.zone)
            if (focusable) {
                params.flags = (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()) or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            }
            runCatching { wm.updateViewLayout(view, params) }
        }

        fun remove(registration: Registration) {
            val view = views.remove(registration) ?: return
            runCatching { windowManager?.removeViewImmediate(view) }
        }

        fun removeAll() {
            views.keys.toList().forEach { remove(it) }
        }

        private var passing = false

        fun passTapThrough(x: Float, y: Float) {
            if (passing || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
            val wm = windowManager ?: return
            passing = true
            views.forEach { (registration, view) ->
                val params = layoutParams(registration.zone)
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                runCatching { wm.updateViewLayout(view, params) }
            }
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            handler.postDelayed({
                runCatching {
                    val path = android.graphics.Path().apply { moveTo(x, y) }
                    val tap = android.accessibilityservice.GestureDescription.Builder()
                        .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0L, 60L))
                        .build()
                    service.dispatchGesture(tap, null, null)
                }.onFailure { Log.w(OrchardEdgeGestures.TAG, "Could not pass the tap on", it) }
            }, 90L)
            handler.postDelayed({
                passing = false
                relayoutAll()
            }, 600L)
        }

        fun relayoutAll() {
            val wm = windowManager ?: return
            views.forEach { (registration, view) ->
                runCatching { wm.updateViewLayout(view, layoutParams(registration.zone)) }
            }
        }

        private fun screenBounds(): Rect {
            val wm = windowManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
                return wm.maximumWindowMetrics.bounds
            }
            val metrics = service.resources.displayMetrics
            return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }

        // Absolute screen coordinates on purpose: edges don't flip in RTL.
        @SuppressLint("RtlHardcoded")
        private fun layoutParams(zone: EdgeZone): WindowManager.LayoutParams {
            val bounds = screenBounds()
            val thickness = (zone.thicknessDp * service.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
            val start = zone.start.coerceIn(0f, 1f)
            val end = zone.end.coerceIn(start, 1f)
            val horizontal = zone.edge == EdgeZone.Edge.TOP || zone.edge == EdgeZone.Edge.BOTTOM
            val length = if (horizontal) bounds.width() else bounds.height()
            val from = (length * start).roundToInt()
            val size = (length * (end - start)).roundToInt().coerceAtLeast(1)
            val params = WindowManager.LayoutParams(
                if (horizontal) size else thickness,
                if (horizontal) thickness else size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            )
            params.gravity = Gravity.TOP or Gravity.LEFT
            when (zone.edge) {
                EdgeZone.Edge.TOP -> { params.x = from; params.y = 0 }
                EdgeZone.Edge.BOTTOM -> { params.x = from; params.y = bounds.height() - thickness }
                EdgeZone.Edge.LEFT -> { params.x = 0; params.y = from }
                EdgeZone.Edge.RIGHT -> { params.x = bounds.width() - thickness; params.y = from }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            params.title = "OrchardEdgeZone"
            return params
        }
    }

    @SuppressLint("ViewConstructor")
    private class EdgeZoneView(
        context: Context,
        private val registration: Registration,
        private val setFocusable: (View, Boolean) -> Unit,
    ) : View(context) {
        private var focusTaken = false

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val launcher = app.lawnchair.LawnchairLauncher.instance
                    val onHome = launcher != null && !launcher.isDestroyed && launcher.hasBeenResumed() && launcher.hasWindowFocus()
                    if (registration.zone.edge == EdgeZone.Edge.TOP && !onHome && !OverlayPanelHost.isShowing) {
                        focusTaken = true
                        setFocusable(this, true)
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (focusTaken) {
                    focusTaken = false
                    // After the panel window (if one opened) has the focus.
                    postDelayed({ setFocusable(this, false) }, 250L)
                }
            }
            return registration.listener.onEdgeTouch(registration.zone, event)
        }
    }
}
