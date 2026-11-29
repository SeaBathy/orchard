package app.lawnchair.ios.motion

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import app.lawnchair.LawnchairLauncher
import app.lawnchair.ios.ControlCenterPanel
import app.lawnchair.ios.notifications.NotificationCenterPanel
import app.lawnchair.ios.spotlight.SpotlightActions
import app.lawnchair.ios.spotlight.SpotlightAnswer
import app.lawnchair.ios.spotlight.SpotlightContact
import app.lawnchair.ios.spotlight.SpotlightRecentSearches
import app.lawnchair.ios.spotlight.SpotlightScreen
import app.lawnchair.ios.spotlight.SpotlightSearch
import app.lawnchair.ios.spotlight.SpotlightSetting
import app.lawnchair.util.ProvideLifecycleState
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.launcher3.views.BaseDragLayer
import java.lang.ref.WeakReference
import kotlinx.coroutines.launch

/**
 * Takes the first-use stalls out of Orchard's Compose overlays.
 *
 * The very first Spotlight opening used to block the main thread for ~950 ms (class loading and
 * JIT of Compose, text and the screen's own code, font loading, the first composition); Control
 * Center and Notification Center paid the same on their first pull. Once per process, a few
 * seconds after the launcher first resumes and only while it sits idle on the home screen (no
 * touch for a while, no transition, nothing open), this composes each overlay once in an
 * invisible, untouchable container behind the home screen, lets one frame measure, lay out and
 * record it, then discards it. One overlay per idle slot, so no single stall gets long. Nothing
 * is shown, no touch or focus is taken and no state changes: the screens get no-op actions,
 * progress 0, no focus request, and their stores are never started.
 *
 * In the background it also loads the Inter fonts and Spotlight's data (settings index, original
 * app labels, recent searches; launch history is warmed in LawnchairLauncher.onCreate).
 *
 * The Today View pre-builds its own panel when idle (TodayViewController.schedulePrebuild).
 *
 * Measuring: logcat tag `OrchardPrewarm` prints each step's composition and first-frame time;
 * systrace / Perfetto show `Orchard.prewarm.<overlay>.compose` (composition) followed by that
 * frame's traversal, and `Orchard.spotlight.create` / `Orchard.controlcenter.create` /
 * `Orchard.notificationcenter.create` for each real opening. To see the unwarmed cost, open an
 * overlay within ~2 s of a cold start (before the first step runs); to see the warmed one, open
 * it after the `OrchardPrewarm` lines appeared.
 */
internal object IosOverlayPrewarm {

    private const val TAG = "OrchardPrewarm"

    /** After the first resume, before anything is warmed. */
    private const val FIRST_DELAY_MS = 4000L

    /** The launcher wasn't idle: look again after this. */
    private const val RETRY_DELAY_MS = 1500L

    /** Between two steps (each on its own idle main thread). */
    private const val STEP_GAP_MS = 500L

    /** No touch on the launcher for this long before a step runs. */
    private const val QUIET_MS = 3500L

    /** A step's container goes away at the latest after this, drawn or not. */
    private const val MAX_FRAME_WAIT_MS = 1000L

    /** Give up after this many busy checks (the user is constantly interacting). */
    private const val MAX_RETRIES = 200

    private enum class Step { BACKGROUND, SPOTLIGHT, CONTROL_CENTER, NOTIFICATION_CENTER }

    /** Process wide: each step runs once per process, whichever launcher instance is current. */
    private val pending = ArrayList<Step>(Step.values().asList())
    private var launcherRef: WeakReference<LawnchairLauncher>? = null
    private var scheduled = false
    private var running = false
    private var retries = 0
    private val handler = Handler(Looper.getMainLooper())

    private val addIdleHandler = Runnable { Looper.myQueue().addIdleHandler(idleHandler) }
    private val idleHandler = MessageQueue.IdleHandler {
        runNextStep()
        false
    }

    private val interFonts = intArrayOf(
        R.font.inter_regular,
        R.font.inter_medium,
        R.font.inter_semi_bold,
        R.font.inter_bold,
    )

    /** LawnchairLauncher.onResume. */
    @MainThread
    fun onLauncherResumed(launcher: LawnchairLauncher) {
        if (pending.isEmpty()) return
        launcherRef = WeakReference(launcher)
        if (!scheduled && !running) schedule(FIRST_DELAY_MS)
    }

    private fun schedule(delayMs: Long) {
        scheduled = true
        handler.removeCallbacks(addIdleHandler)
        handler.postDelayed(addIdleHandler, delayMs)
    }

    private fun runNextStep() {
        scheduled = false
        val launcher = launcherRef?.get() ?: return
        val step = pending.firstOrNull() ?: return
        if (!isQuiet(launcher)) {
            if (++retries <= MAX_RETRIES) schedule(RETRY_DELAY_MS)
            return
        }
        pending.removeAt(0)
        retries = 0
        running = true
        try {
            when (step) {
                Step.BACKGROUND -> warmInBackground(launcher)
                Step.SPOTLIGHT -> {
                    val search = SpotlightSearch(launcher)
                    composeOffscreen(launcher, "spotlight") {
                        SpotlightScreen(search = search, progress = { 0f }, focusToken = 0, actions = NoSpotlightActions)
                    }
                    // The view the next pull will actually use, kept invisible in the drag layer.
                    runCatching { app.lawnchair.ios.spotlight.SpotlightView.prewarm(launcher) }
                }
                Step.CONTROL_CENTER -> {
                    val panel = ControlCenterPanel(launcher, WarmHost(launcher))
                    composeOffscreen(launcher, "controlcenter") { panel.Content() }
                    // The panel the next pull will actually use, kept invisible in the drag layer.
                    runCatching { app.lawnchair.ios.ControlCenterView.prewarm(launcher) }
                }
                Step.NOTIFICATION_CENTER -> {
                    val panel = NotificationCenterPanel(launcher, WarmHost(launcher)) { launcher }
                    composeOffscreen(launcher, "notificationcenter") { panel.Content() }
                }
            }
        } catch (t: Throwable) {
            // A warm-up must never take the launcher down.
            Log.w(TAG, "Prewarm of $step failed", t)
            stepDone()
        }
    }

    private fun stepDone() {
        running = false
        if (pending.isNotEmpty()) schedule(STEP_GAP_MS)
    }

    /** On the home screen, untouched for a while, nothing moving or open. */
    private fun isQuiet(launcher: LawnchairLauncher): Boolean {
        if (launcher.isDestroyed || !launcher.hasBeenResumed()) return false
        if (!launcher.isInState(LauncherState.NORMAL) || launcher.stateManager.isInTransition) return false
        if (launcher.isTouchInProgress) return false
        if (SystemClock.uptimeMillis() - launcher.lastTouchUpTime < QUIET_MS) return false
        if (AbstractFloatingView.getTopOpenView(launcher) != null) return false
        if (launcher.workspace?.isPageInTransition == true) return false
        val dragLayer = launcher.dragLayer ?: return false
        return dragLayer.windowVisibility == View.VISIBLE && dragLayer.hasWindowFocus()
    }

    private fun warmInBackground(launcher: LawnchairLauncher) {
        val appContext = launcher.applicationContext
        UI_HELPER_EXECUTOR.execute {
            Trace.beginSection("Orchard.prewarm.fonts")
            try {
                // Compose loads resource fonts through Resources.getFont (cached per process).
                for (id in interFonts) runCatching { appContext.resources.getFont(id) }
            } finally {
                Trace.endSection()
            }
        }
        // Spotlight's data: the settings index (SystemLinks), the original app labels and the
        // recent searches are cached per process once read.
        val search = SpotlightSearch(launcher)
        val apps = search.appsSnapshot()
        launcher.lifecycleScope.launch {
            runCatching {
                search.loadConfig()
                if (apps.isNotEmpty()) search.loadOriginalLabels(apps)
                SpotlightRecentSearches.load(appContext)
            }.onFailure { Log.w(TAG, "Spotlight data prewarm failed", it) }
        }
        stepDone()
    }

    /**
     * Composes [content] in an invisible container at the back of the drag layer, waits for the
     * frame that measures, lays out and records it, then removes it (the composition is
     * disposed with it).
     */
    private fun composeOffscreen(launcher: LawnchairLauncher, name: String, content: @Composable () -> Unit) {
        val dragLayer = launcher.dragLayer
        if (dragLayer == null) {
            stepDone()
            return
        }
        val container = WarmContainer(launcher)
        val composeView = ComposeView(launcher)
        composeView.setContent { ProvideLifecycleState(content) }
        container.addView(composeView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val start = SystemClock.uptimeMillis()
        Trace.beginSection("Orchard.prewarm.$name.compose")
        try {
            // Attaching composes synchronously.
            dragLayer.addView(
                container,
                0,
                BaseDragLayer.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { ignoreInsets = true },
            )
        } catch (t: Throwable) {
            (container.parent as? ViewGroup)?.removeView(container)
            throw t
        } finally {
            Trace.endSection()
        }
        val composed = SystemClock.uptimeMillis()

        val finish = object : Runnable {
            private var finished = false
            var drawListener: ViewTreeObserver.OnDrawListener? = null

            override fun run() {
                if (finished) return
                finished = true
                dragLayer.removeCallbacks(this)
                drawListener?.let { listener ->
                    dragLayer.viewTreeObserver.let { if (it.isAlive) it.removeOnDrawListener(listener) }
                }
                (container.parent as? ViewGroup)?.removeView(container)
                Log.i(
                    TAG,
                    "$name: composed in ${composed - start} ms, measured + drawn in " +
                        "${SystemClock.uptimeMillis() - composed} ms",
                )
                stepDone()
            }
        }
        // The frame after the attach measures, lays out and records the container; finish once
        // that draw pass is over (a listener can't remove itself while being dispatched).
        val listener = ViewTreeObserver.OnDrawListener { dragLayer.post(finish) }
        finish.drawListener = listener
        dragLayer.viewTreeObserver.addOnDrawListener(listener)
        dragLayer.postDelayed(finish, MAX_FRAME_WAIT_MS)
    }

    /** Invisible, never touched, never focused, hidden from accessibility. */
    private class WarmContainer(context: Context) : FrameLayout(context) {
        init {
            alpha = 0f
            isClickable = false
            isFocusable = false
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        // Touches go to the views below, as if this weren't there.
        override fun dispatchTouchEvent(ev: MotionEvent?): Boolean = false

        override fun dispatchGenericMotionEvent(event: MotionEvent?): Boolean = false
    }

    /** A host for the pull-down panels that never shows, animates or closes anything. */
    private class WarmHost(private val launcher: LawnchairLauncher) : NotificationCenterPanel.Host {
        override val anchorView: View? get() = null
        override val panelHeight: Float
            get() = (launcher.dragLayer?.height ?: 0).coerceAtLeast(1).toFloat()
        override val canAnimate: Boolean get() = false
        override fun applyBackdrop(progress: Float) = Unit
        override fun requestClose(animate: Boolean) = Unit
        override fun onPanelClosed() = Unit
        override fun beforeLaunch() = Unit
        override fun onLaunching() = Unit
        override fun onLaunchFailed() = Unit
        override fun openShade() = Unit
        override val supportsInlineReply: Boolean get() = false
    }

    private object NoSpotlightActions : SpotlightActions {
        override fun launchApp(app: AppInfo, iconBounds: Rect?) = Unit
        override fun openSetting(setting: SpotlightSetting) = Unit
        override fun openShortcut(shortcut: app.lawnchair.ios.spotlight.SpotlightShortcut) = Unit
        override fun searchInApp(target: app.lawnchair.ios.spotlight.SpotlightSearchableApp, query: String) = Unit
        override fun openContact(contact: SpotlightContact) = Unit
        override fun callContact(contact: SpotlightContact) = Unit
        override fun messageContact(contact: SpotlightContact) = Unit
        override fun copyAnswer(answer: SpotlightAnswer) = Unit
        override fun requestContactsPermission(onResult: (granted: Boolean) -> Unit) = Unit
        override fun searchWeb(text: String, url: String?) = Unit
        override fun requestClose() = Unit
        override fun dragBy(delta: Float): Float = 0f
        override fun dragEnd(velocity: Float) = Unit
    }
}
