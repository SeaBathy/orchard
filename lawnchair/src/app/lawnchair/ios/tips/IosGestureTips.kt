package app.lawnchair.ios.tips

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.lawnchair.gestures.config.GestureHandlerConfig
import app.lawnchair.ios.IosAppLibrary
import app.lawnchair.ios.IosFirstRunSetup
import app.lawnchair.ios.IosWallpaper
import app.lawnchair.ios.RemoveAppDialog
import app.lawnchair.ios.system.OrchardGestureSetup
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.patrykmichalik.opto.core.firstBlocking
import java.lang.ref.WeakReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * First-run gesture tips, in the style of a tips app, for people new to these gestures: a
 * short, skippable sequence of cards at the bottom of the home screen ([GestureTipsView]), each
 * with an animated finger showing the swipe:
 *  1. swipe down from the top-right corner for Control Center;
 *  2. swipe down from anywhere else along the top for notifications;
 *  3. swipe down anywhere below on the home screen to search (when that swipe opens search);
 *  4. swipe right for widgets (Today View, when it is on);
 *  5. swipe up for all apps (when that swipe opens the App Library).
 *
 * They come once ([PreferenceManager.iosGestureTipsShown]), after the first-run layout
 * ([IosFirstRunSetup]) is written and the wallpaper offer ([IosWallpaper]) answered, on an idle
 * home screen; Settings → Orchard → "Show Gesture Tips" plays them again ([replay]).
 *
 * The cards never block the launcher: only the card itself takes touches, every gesture works
 * around it, and doing what a card says moves on to the next one (the card hides while Control
 * Center, Spotlight... is open). The step survives an activity recreation (rotation, theme change):
 * the new activity shows the same card again.
 */
object IosGestureTips {

    private const val TAG = "IosGestureTips"

    /** Lets the home screen settle (and the first-run alerts come) before the first card. */
    private const val START_DELAY_MS = 1_500L

    /** After a recreation with a card showing: bring it back quickly. */
    private const val RESUME_DELAY_MS = 300L
    private const val RETRY_DELAY_MS = 1_000L

    /** The card being shown (index in the steps), kept across activity recreations; -1: none. */
    private var activeStep = -1
    private var current: WeakReference<GestureTipsView>? = null

    /**
     * Watches [launcher] for the moment the tips can be shown: each time it is resumed, as long as
     * they are wanted. Call once per launcher activity (onCreate).
     */
    @MainThread
    fun start(launcher: Launcher) {
        launcher.lifecycleScope.launch {
            // Runs each time the launcher reaches RESUMED and is cancelled when it pauses.
            launcher.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(if (activeStep >= 0) RESUME_DELAY_MS else START_DELAY_MS)
                while (isWanted(launcher) && !isShowing(launcher)) {
                    if (canShowNow(launcher)) {
                        try {
                            show(launcher)
                        } catch (e: Exception) {
                            // Never retried in a loop: the tips are optional.
                            Log.e(TAG, "Failed to show the gesture tips", e)
                            activeStep = -1
                            PreferenceManager.getInstance(launcher).iosGestureTipsShown.set(true)
                        }
                        break
                    }
                    delay(RETRY_DELAY_MS)
                }
            }
        }
    }

    /**
     * Plays the tips again from the first one (Settings → Orchard → "Show Gesture Tips") and
     * goes to the home screen, where they show once it is idle.
     */
    @JvmStatic
    fun replay(context: Context) {
        PreferenceManager.getInstance(context).iosGestureTipsShown.set(false)
        if (current?.get()?.isAttachedToWindow != true) activeStep = -1
        try {
            context.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .setPackage(context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open the home screen", e)
        }
    }

    private fun isWanted(context: Context): Boolean =
        activeStep >= 0 || !PreferenceManager.getInstance(context).iosGestureTipsShown.get()

    private fun isShowing(launcher: Launcher): Boolean =
        current?.get()?.let { it.isAttachedToWindow && it.launcher === launcher } == true

    /** Only on a visible, idle home screen, after the first-run layout and wallpaper offer. */
    private fun canShowNow(launcher: Launcher): Boolean {
        val dragLayer = launcher.dragLayer ?: return false
        return !launcher.isFinishing &&
            !launcher.isDestroyed &&
            launcher.hasBeenResumed() &&
            !launcher.isForceInvisible &&
            launcher.hasWindowFocus() &&
            dragLayer.width > 0 &&
            launcher.isInState(LauncherState.NORMAL) &&
            !launcher.isWorkspaceLoading &&
            !launcher.dragController.isDragging &&
            AbstractFloatingView.getTopOpenView(launcher) == null &&
            !IosFirstRunSetup.isLayingOut &&
            !app.lawnchair.ios.setup.OrchardSetup.isPending(launcher) &&
            !app.lawnchair.ios.system.OrchardDefaultHome.isOfferPending(launcher) &&
            !IosWallpaper.isOfferPending(launcher) &&
            // The "Swipe Gestures" onboarding item comes first (it changes what the tips say).
            !OrchardGestureSetup.isOfferPending(launcher) &&
            !RemoveAppDialog.isShowing()
    }

    private fun show(launcher: Launcher) {
        val steps = GestureTip.available(launcher)
        val prefs = PreferenceManager.getInstance(launcher)
        if (steps.isEmpty()) {
            activeStep = -1
            prefs.iosGestureTipsShown.set(true)
            return
        }
        activeStep = activeStep.coerceIn(0, steps.lastIndex)
        // Shown once: a recreation keeps the card (activeStep), a new process doesn't.
        prefs.iosGestureTipsShown.set(true)
        val view = GestureTipsView(
            launcher,
            steps,
            activeStep,
            object : GestureTipsView.Listener {
                override fun onStepChanged(index: Int) {
                    activeStep = index
                }

                override fun onFinished() {
                    activeStep = -1
                }
            },
        )
        current = WeakReference(view)
        view.attach()
    }
}

/** One card of the gesture tips, see [IosGestureTips]. */
internal enum class GestureTip(@StringRes val titleRes: Int, @StringRes val textRes: Int) {
    CONTROL_CENTER(R.string.ios_tips_control_center_title, R.string.ios_tips_control_center_text),
    NOTIFICATIONS(R.string.ios_tips_notifications_title, R.string.ios_tips_notifications_text),
    SEARCH(R.string.ios_tips_search_title, R.string.ios_tips_search_text),
    TODAY(R.string.ios_tips_today_title, R.string.ios_tips_today_text),
    APP_LIBRARY(R.string.ios_tips_app_library_title, R.string.ios_tips_app_library_text),
    ;

    /**
     * Whether what the card teaches just happened: the panel it opens is the top floating view
     * (matched by class name, so this stays independent of those panels' code), or the state it
     * leads to is reached. [top] is the top open floating view, if any.
     */
    fun isPerformed(launcher: Launcher, top: AbstractFloatingView?): Boolean {
        val topName = top?.javaClass?.simpleName
        return when (this) {
            CONTROL_CENTER -> topName == "ControlCenterView"
            // The Orchard Notification Center, or the Android shade: the launcher, still resumed,
            // loses the window focus to it.
            NOTIFICATIONS -> topName == "NotificationCenterView" ||
                (top == null && launcher.hasBeenResumed() && !launcher.hasWindowFocus() && !RemoveAppDialog.isShowing())
            SEARCH -> topName == "SpotlightView" ||
                (launcher.isInState(LauncherState.ALL_APPS) && launcher.appsView?.isSearching == true)
            TODAY -> topName == "TodayPanelView"
            APP_LIBRARY -> launcher.isInState(LauncherState.ALL_APPS)
        }
    }

    companion object {
        /** The cards that apply to this launcher's settings, in order. */
        fun available(launcher: Launcher): List<GestureTip> {
            val prefs = PreferenceManager.getInstance(launcher)
            val prefs2 = PreferenceManager2.getInstance(launcher)
            return buildList {
                add(CONTROL_CENTER)
                add(NOTIFICATIONS)
                val swipeDownSearches = runCatching {
                    prefs2.swipeDownGestureHandler.firstBlocking() == GestureHandlerConfig.OpenAppSearch
                }.getOrDefault(true)
                if (swipeDownSearches) add(SEARCH)
                // The Google feed takes the swipe right while it is on.
                val feed = runCatching { prefs2.enableFeed.firstBlocking() }.getOrDefault(false)
                if (prefs.iosTodayView.get() && !feed) add(TODAY)
                val swipeUpOpensLibrary = runCatching {
                    prefs2.swipeUpGestureHandler.firstBlocking() == GestureHandlerConfig.OpenAppDrawer
                }.getOrDefault(true)
                if (swipeUpOpensLibrary && IosAppLibrary.isEnabled(launcher)) add(APP_LIBRARY)
            }
        }
    }
}
