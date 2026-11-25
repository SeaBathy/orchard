package app.lawnchair.ios.today

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.lifecycleScope
import app.lawnchair.LawnchairLauncher
import app.lawnchair.nexuslauncher.OverlayCallbackImpl
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import com.android.systemui.plugins.shared.LauncherOverlayManager
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlayTouchProxy
import com.patrykmichalik.opto.core.firstBlocking
import java.io.PrintWriter
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * The launcher's overlay manager (the "-1 screen" left of the first home page).
 *
 * Wraps the Google feed client ([OverlayCallbackImpl], everything is forwarded to it as before)
 * and adds the Today View ([TodayViewController]), and picks which of them the workspace
 * uses:
 * - the feed when it is attached; when "enable feed" is on, the feed wins and the Today View
 *   is off (even while the feed app isn't connected);
 * - otherwise the Today View, unless [PreferenceManager.iosTodayView] is off;
 * - else nothing (the first page just rubber-bands).
 */
class TodayOverlayManager(
    private val launcher: LawnchairLauncher,
    private val feed: OverlayCallbackImpl,
) : LauncherOverlayManager {

    private val prefs = PreferenceManager.getInstance(launcher)
    private val prefs2 = PreferenceManager2.getInstance(launcher)
    private val today = TodayViewController(launcher)

    private var todayPref = prefs.iosTodayView.get()
    private var feedEnabled = prefs2.enableFeed.firstBlocking()

    /** What was last passed to Launcher.setLauncherOverlay (each call resets the workspace's overlay state). */
    private var installed: LauncherOverlayTouchProxy? = null
    private var destroyed = false

    init {
        feed.feedStateListener = { applyOverlay() }
        prefs.iosTodayView.subscribeChanges(launcher) {
            todayPref = prefs.iosTodayView.get()
            applyOverlay()
        }
        prefs2.enableFeed.get()
            .distinctUntilChanged()
            .onEach { enabled ->
                feedEnabled = enabled
                applyOverlay()
            }
            .launchIn(launcher.lifecycleScope)
        // This is created from getDefaultOverlay, in the middle of Launcher.onCreate.
        Handler(Looper.getMainLooper()).post { applyOverlay() }
    }

    private fun applyOverlay() {
        if (destroyed || launcher.workspace == null || launcher.dragLayer == null) return
        val feedAttached = feed.isFeedAttached
        val useToday = todayPref && !feedEnabled && !feedAttached
        today.setActive(useToday)
        val target: LauncherOverlayTouchProxy? = when {
            feedAttached -> feed
            useToday -> today
            else -> null
        }
        if (target !== installed) {
            installed = target
            launcher.setLauncherOverlay(target)
        }
    }

    override fun onDeviceProvideChanged() {
        feed.onDeviceProvideChanged()
        today.onDeviceProfileChanged()
    }

    override fun onAttachedToWindow() {
        feed.onAttachedToWindow()
        applyOverlay()
    }

    override fun onDetachedFromWindow() {
        feed.onDetachedFromWindow()
    }

    override fun dump(prefix: String, w: PrintWriter) {
        feed.dump(prefix, w)
        w.println("${prefix}TodayOverlayManager: today=${installed === today} feedAttached=${feed.isFeedAttached}")
    }

    override fun openOverlay() {
        if (installed === today) today.open() else feed.openOverlay()
    }

    override fun hideOverlay(animate: Boolean) {
        today.hide(animate)
        feed.hideOverlay(animate)
    }

    override fun hideOverlay(duration: Int) {
        today.hide(duration > 0)
        feed.hideOverlay(duration)
    }

    override fun startSearch(config: ByteArray?, extras: Bundle?): Boolean = feed.startSearch(config, extras)

    /**
     * The launcher's activity results, for the Today View's widget configuration (see
     * [TodayViewController.onActivityResult]). Returns true if the result was the Today View's.
     */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean =
        today.onActivityResult(requestCode, resultCode, data)

    override fun onActivityCreated(activity: Activity, bundle: Bundle?) {
        feed.onActivityCreated(activity, bundle)
    }

    override fun onActivityStarted(activity: Activity) {
        feed.onActivityStarted(activity)
        today.onStart()
    }

    override fun onActivityResumed(activity: Activity) {
        feed.onActivityResumed(activity)
        today.onResume()
    }

    override fun onActivityPaused(activity: Activity) {
        feed.onActivityPaused(activity)
    }

    override fun onActivityStopped(activity: Activity) {
        feed.onActivityStopped(activity)
        today.onStop()
    }

    override fun onActivitySaveInstanceState(activity: Activity, bundle: Bundle) {
        feed.onActivitySaveInstanceState(activity, bundle)
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (!destroyed) {
            destroyed = true
            feed.feedStateListener = null
            today.setActive(false)
            today.destroy()
            if (installed === today) {
                installed = null
                launcher.setLauncherOverlay(null)
            }
        }
        feed.onActivityDestroyed(activity)
    }
}
