package app.lawnchair.ios.system

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView

/**
 * One-tap Wi-Fi, Mobile Data, Bluetooth and Airplane Mode for Control Center.
 *
 * Android doesn't let an app switch these. What it does offer is its own small screen for each,
 * with the real switch on it. With Orchard's accessibility service on, Orchard opens that screen
 * behind a short "Wi-Fi: On" curtain, presses the switch and closes the screen again, so for the
 * user it is one tap in Control Center.
 *
 * **Privacy:** this is the one place where the service looks at window content. It asks for it
 * only while a toggle runs (about a second), looks only for Android's own switch (in the Settings
 * app or the system UI) and reads nothing else; outside that moment it has no access to window
 * content at all (the flags are taken away again).
 */
object OrchardToggles {
    private const val TAG = "OrchardToggles"

    enum class Kind(val label: String) {
        WIFI("Wi‑Fi"),
        MOBILE_DATA("Mobile Data"),
        BLUETOOTH("Bluetooth"),
        AIRPLANE("Airplane Mode"),
    }

    private const val SETTINGS = "com.android.settings"
    private const val SYSTEM_UI = "com.android.systemui"
    private const val POLL_MS = 110L
    private const val TIMEOUT_MS = 4000L
    private const val CONFIRM_MS = 900L

    private val handler = Handler(Looper.getMainLooper())
    private var running = false

    /** Whether a tap can be carried out by Orchard itself right now. */
    @JvmStatic
    val isAvailable: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && OrchardAccessibilityService.instance != null

    /**
     * Switches [kind] to [turnOn]. Returns false when it can't be started (the caller then opens
     * Android's screen the old way). [onDone] runs when it is over, either way.
     */
    @JvmStatic
    fun toggle(kind: Kind, turnOn: Boolean, onDone: () -> Unit): Boolean {
        val service = OrchardAccessibilityService.instance ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        if (running) return true
        // Turning Airplane Mode on: Android offers no switch Orchard can press dependably, so its
        // own page opens (the caller's fallback).
        if (kind == Kind.AIRPLANE && turnOn) return false
        if (kind == Kind.BLUETOOTH && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            service.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            // First time: Android asks to allow "Nearby devices", in the open. No curtain.
            return runCatching {
                service.startActivity(BluetoothToggleActivity.intent(service, turnOn))
                handler.postDelayed(onDone, 2500L)
            }.isSuccess
        }
        val intent = when (kind) {
            Kind.WIFI -> Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            Kind.MOBILE_DATA -> Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            Kind.AIRPLANE -> Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            Kind.BLUETOOTH -> BluetoothToggleActivity.intent(service, turnOn)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

        running = true
        val curtain = Curtain(service, kind.label + ": " + if (turnOn) "On" else "Off")
        curtain.show()
        setReading(service, true)
        val started = runCatching { service.startActivity(intent) }
            .onFailure { Log.w(TAG, "Could not open the screen for $kind", it) }
            .isSuccess
        if (!started) {
            finish(service, curtain, onDone)
            return false
        }
        Run(service, kind, turnOn, curtain, onDone).start()
        return true
    }

    private fun finish(service: AccessibilityService, curtain: Curtain, onDone: () -> Unit) {
        setReading(service, false)
        running = false
        curtain.hide()
        runCatching(onDone)
    }

    /** Window content only while a toggle runs. */
    private fun setReading(service: AccessibilityService, on: Boolean) {
        runCatching {
            val info = service.serviceInfo ?: return
            val extra = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                // Android's switch widgets themselves are "not important" views (the row speaks for them).
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            info.flags = if (on) info.flags or extra else info.flags and extra.inv()
            info.eventTypes = 0
            service.serviceInfo = info
        }
    }

    private class Run(
        private val service: AccessibilityService,
        private val kind: Kind,
        private val turnOn: Boolean,
        private val curtain: Curtain,
        private val onDone: () -> Unit,
    ) : Runnable {
        private enum class Phase { FIND, CONFIRM, DISMISS }

        private var phase = Phase.FIND
        private val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        private var confirmUntil = 0L
        private var succeeded = false

        fun start() {
            handler.postDelayed(this, 250L)
        }

        override fun run() {
            val now = SystemClock.uptimeMillis()
            val roots = roots()
            try {
                when (phase) {
                    Phase.FIND -> if (find(roots)) {
                        succeeded = true
                        // Mobile data asks "turn off?"; Bluetooth's question closes by itself.
                        phase = when (kind) {
                            Kind.MOBILE_DATA -> Phase.CONFIRM.also { confirmUntil = now + CONFIRM_MS }
                            Kind.BLUETOOTH -> {
                                end(350L)
                                return
                            }
                            else -> Phase.DISMISS
                        }
                        handler.postDelayed(this, 320L)
                        return
                    }

                    Phase.CONFIRM -> {
                        val ok = roots.firstNotNullOfOrNull { byId(it, "android:id/button1") }
                        if (ok != null) {
                            click(ok)
                            phase = Phase.DISMISS
                            handler.postDelayed(this, 320L)
                            return
                        }
                        if (now >= confirmUntil) phase = Phase.DISMISS
                    }

                    Phase.DISMISS -> {
                        val done = roots.firstNotNullOfOrNull {
                            byId(it, "$SETTINGS:id/done") ?: byId(it, "$SYSTEM_UI:id/done_button")
                        }
                        // No "Back": with Control Center in front that would close Control Center.
                        if (done != null) click(done)
                        end(380L)
                        return
                    }
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Toggle step failed", e)
            }
            if (now >= deadline) {
                // Android's screen stays up: the switch is right there to tap by hand.
                Log.w(TAG, "Gave up on $kind in phase $phase")
                end(0L)
                return
            }
            handler.postDelayed(this, POLL_MS)
        }

        private fun end(delay: Long) {
            handler.postDelayed({ finish(service, curtain, onDone) }, delay)
        }

        private fun roots(): List<AccessibilityNodeInfo> {
            val fromWindows = runCatching { service.windows.mapNotNull { it.root } }.getOrDefault(emptyList())
            if (fromWindows.isNotEmpty()) return fromWindows
            return listOfNotNull(runCatching { service.rootInActiveWindow }.getOrNull())
        }

        /** Finds Android's switch for [kind] and sets it. True once that is done. */
        private fun find(roots: List<AccessibilityNodeInfo>): Boolean {
            for (root in roots) {
                val pkg = root.packageName?.toString() ?: continue
                val found: AccessibilityNodeInfo? = when (kind) {
                    // Only a switch that can be named exactly: on a phone whose Android lays this
                    // out differently, nothing is pressed and Android's sheet simply stays open.
                    Kind.WIFI -> if (pkg == SYSTEM_UI) byId(root, "$SYSTEM_UI:id/wifi_toggle") else null

                    Kind.MOBILE_DATA -> if (pkg == SYSTEM_UI) byId(root, "$SYSTEM_UI:id/mobile_toggle") else null
                    // Only "off": Android's internet dialog offers a "Turn off airplane mode" button.
                    Kind.AIRPLANE -> if (pkg == SYSTEM_UI) byId(root, "$SYSTEM_UI:id/apm_button")?.let { return click(it) } else null
                    Kind.BLUETOOTH -> if (pkg == SETTINGS) byId(root, "android:id/button1") else null
                }
                val node = found ?: continue
                if (kind == Kind.BLUETOOTH) return click(node)
                if (node.isChecked == turnOn) return true
                return click(node)
            }
            return false
        }

        private fun byId(root: AccessibilityNodeInfo, id: String): AccessibilityNodeInfo? =
            runCatching { root.findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isVisibleToUser } }.getOrNull()

        /** Clicks [node] or the nearest thing around it that takes clicks. */
        private fun click(node: AccessibilityNodeInfo): Boolean {
            var current: AccessibilityNodeInfo? = node
            repeat(5) {
                val target = current ?: return false
                if (target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                current = target.parent
            }
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    /** A dark sheet over everything with an Orchard "Wi-Fi: On" card, while Android's screen is up under it. */
    private class Curtain(private val service: AccessibilityService, private val text: String) {
        private val wm = service.getSystemService(WindowManager::class.java)
        private var view: FrameLayout? = null

        fun show() {
            val density = service.resources.displayMetrics.density
            val root = FrameLayout(service)
            root.setBackgroundColor(0xFB0B0B0F.toInt())
            val card = TextView(service).apply {
                text = this@Curtain.text
                setTextColor(0xFFFFFFFF.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                gravity = Gravity.CENTER
                val h = (26 * density).toInt()
                val v = (16 * density).toInt()
                setPadding(h, v, h, v)
                background = GradientDrawable().apply {
                    cornerRadius = 22 * density
                    setColor(0xFF2C2C2E.toInt())
                }
            }
            root.addView(card, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            )
            params.title = "OrchardToggle"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            root.alpha = 0f
            val added = runCatching { wm?.addView(root, params) }.isSuccess
            if (added) {
                view = root
                root.animate().alpha(1f).setDuration(90L).start()
            }
        }

        fun hide() {
            val root = view ?: return
            view = null
            root.animate().alpha(0f).setDuration(220L).withEndAction {
                runCatching { wm?.removeViewImmediate(root) }
            }.start()
        }
    }
}

/**
 * Asks Android to turn Bluetooth on or off (its own "Allow?" question, which [OrchardToggles]
 * answers), after the "Nearby devices" permission the first time.
 */
class BluetoothToggleActivity : Activity() {
    private var turnOn = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        turnOn = intent?.getBooleanExtra(EXTRA_ON, true) != false
        // Nothing of its own to show: no black bars behind Android's question.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        if (savedInstanceState != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_PERMISSION)
        } else {
            ask()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSION && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) ask() else finish()
    }

    private fun ask() {
        val action = if (turnOn) BluetoothAdapter.ACTION_REQUEST_ENABLE else ACTION_REQUEST_DISABLE
        val ok = runCatching { startActivityForResult(Intent(action), REQUEST_TOGGLE) }.isSuccess
        if (!ok) {
            runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        finish()
    }

    companion object {
        private const val EXTRA_ON = "on"
        private const val REQUEST_PERMISSION = 1
        private const val REQUEST_TOGGLE = 2
        private const val ACTION_REQUEST_DISABLE = "android.bluetooth.adapter.action.REQUEST_DISABLE"

        fun intent(context: Context, turnOn: Boolean): Intent =
            Intent(context, BluetoothToggleActivity::class.java)
                .putExtra(EXTRA_ON, turnOn)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
