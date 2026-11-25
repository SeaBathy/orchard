package app.lawnchair.ios.motion

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewTreeObserver
import app.lawnchair.LawnchairApp
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherAnimUtils.HOTSEAT_SCALE_PROPERTY_FACTORY
import com.android.launcher3.LauncherAnimUtils.SCALE_INDEX_REVEAL_ANIM
import com.android.launcher3.LauncherAnimUtils.WORKSPACE_SCALE_PROPERTY_FACTORY

/**
 * The Orchard home screen zoom, for when Orchard isn't the system's recents provider: Launcher3's
 * remote app transitions (which do this in QuickstepTransitionManager) need a signature
 * permission then, and the system animates the app windows by itself (a scale-up from the icon,
 * see LawnchairLauncher.getActivityLaunchOptions). What the launcher can still do is animate its
 * own content around those windows:
 *
 *  - Opening an app ([onAppLaunching]): the icons and the dock zoom in towards the user
 *    (scale 1 → [IosMotion.HOME_ZOOM_SCALE]) and dim ([IosMotion.HOME_ZOOM_ALPHA]) while the
 *    app grows out of its icon.
 *  - Coming back ([onStop] → [onStart] / [onResume]): the home screen starts zoomed and dimmed
 *    and settles to rest on a critically damped spring ([IosMotion.HOME_ZOOM], ~0.35 s to the
 *    eye), the "zoom out" reference plays when an app closes or the phone unlocks.
 *
 * Scale goes through the workspace / hotseat [SCALE_INDEX_REVEAL_ANIM] channel (multiplied with
 * the state scales, unused on this path), alpha through the workspace view and the hotseat's
 * icons (state transitions don't touch those), so neither fights a state change. Nothing runs on
 * configuration changes, with animations off, or when Orchard is the recents provider (the remote
 * animations do it there).
 */
class IosHomeZoom(private val launcher: Launcher) {

    /** 0 = at rest, 1 = fully zoomed in and dimmed. */
    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var animationTarget = 0f

    /** The launcher was hidden (an app, the lock screen...): zoom out when it shows again. */
    private var returnPending = false
    private var preDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var layersOn = false

    /** If an app launch didn't hide the launcher after all (failed, translucent), come back. */
    private val launchCheck = Runnable {
        val dragLayer = launcher.dragLayer ?: return@Runnable
        if (!returnPending && launcher.isStarted && dragLayer.windowVisibility == View.VISIBLE) {
            animateTo(0f)
        }
    }

    private val enabled: Boolean
        get() = !LawnchairApp.isRecentsEnabled && ValueAnimator.areAnimatorsEnabled()

    /** An app is being started from the home screen with the system's (non-remote) animation. */
    fun onAppLaunching() {
        if (!enabled || !launcher.hasBeenResumed()) return
        cancelPendingReturn()
        animateTo(1f)
        val dragLayer = launcher.dragLayer ?: return
        dragLayer.removeCallbacks(launchCheck)
        dragLayer.postDelayed(launchCheck, LAUNCH_CHECK_MS)
    }

    /** Activity.onStop: the launcher is no longer visible. */
    fun onStop(changingConfigurations: Boolean) {
        launcher.dragLayer?.removeCallbacks(launchCheck)
        // Screen off (the phone is locking): no zoom when it unlocks. The system first shows the
        // window's last drawn picture (the home screen at rest), so starting again from "zoomed
        // and faded out" made the home screen flash for a frame before it faded in.
        val screenOff = runCatching {
            launcher.getSystemService(android.os.PowerManager::class.java)?.isInteractive == false
        }.getOrDefault(false) ||
            // ...or the lock screen is up: phones start and stop the launcher again behind it
            // when the screen wakes, with the screen already on.
            runCatching {
                launcher.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
            }.getOrDefault(false)
        if (changingConfigurations || !enabled || screenOff) {
            cancelPendingReturn()
            if (progress != 0f || animator != null) snapTo(0f)
            return
        }
        // Invisible now: be zoomed in for the first frame the user sees again.
        cancelPendingReturn()
        snapTo(1f)
        returnPending = true
    }

    /** Activity.onStart: the zoom out starts with the first frame drawn. */
    fun onStart() {
        if (!returnPending) return
        // Coming back from behind the lock screen: at rest, no zoom (see onStop).
        val locked = runCatching {
            launcher.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
        }.getOrDefault(false)
        if (locked) {
            cancelPendingReturn()
            snapTo(0f)
            return
        }
        val dragLayer = launcher.dragLayer
        if (dragLayer == null) {
            returnHome()
            return
        }
        if (preDrawListener != null) return
        val observer = dragLayer.viewTreeObserver
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                removePreDrawListener()
                returnHome()
                return true
            }
        }
        preDrawListener = listener
        observer.addOnPreDrawListener(listener)
    }

    /** Activity.onResume: at the latest now. */
    fun onResume() {
        if (returnPending) {
            returnHome()
        } else if (progress > 0f && (animator == null || animationTarget > 0f)) {
            // Back without a stop (a trampoline, a translucent activity, a failed launch...).
            launcher.dragLayer?.removeCallbacks(launchCheck)
            animateTo(0f)
        }
        scheduleRestCheck()
    }

    /**
     * Safety net. The scale channel is shared with Quickstep's workspace reveal animation, and
     * some paths back to the home screen (becoming the Home app for the first time, a role or
     * permission dialog over the launcher...) could leave the icons zoomed in at full opacity
     * until the next app launch. A moment after the home screen is back, if nothing is animating
     * and it isn't exactly at rest, it is put there.
     */
    private val restCheck = Runnable {
        val workspace = launcher.workspace ?: return@Runnable
        if (!launcher.hasBeenResumed() || returnPending || animator != null) return@Runnable
        val scale = WORKSPACE_SCALE_PROPERTY_FACTORY.get(SCALE_INDEX_REVEAL_ANIM).get(workspace)
        val hotseatScale = launcher.hotseat?.let { HOTSEAT_SCALE_PROPERTY_FACTORY.get(SCALE_INDEX_REVEAL_ANIM).get(it) } ?: 1f
        val off = kotlin.math.abs(scale - 1f) > REST_TOLERANCE || kotlin.math.abs(hotseatScale - 1f) > REST_TOLERANCE
        if (progress != 0f || off) {
            android.util.Log.w(
                "IosHomeZoom",
                "Home screen left zoomed (progress=$progress, scale=$scale, dock=$hotseatScale): back to rest",
            )
            // From wherever it visibly is, not from where this class thinks it is.
            progress = ((scale - 1f) / (IosMotion.HOME_ZOOM_SCALE - 1f)).coerceIn(0f, 1f)
                .coerceAtLeast(if (off) 0.05f else 0f)
                .coerceAtLeast(progress)
            animateTo(0f)
        }
    }

    private fun scheduleRestCheck() {
        val dragLayer = launcher.dragLayer ?: return
        dragLayer.removeCallbacks(restCheck)
        dragLayer.postDelayed(restCheck, REST_CHECK_MS)
        // And once more, after any reveal animation that started late has finished.
        dragLayer.postDelayed(restCheck, REST_CHECK_MS * 3)
    }

    /**
     * The user is swiping home and the system animates the app into its icon on the home screen
     * (LawnchairLauncher.handleGestureContract): the home screen is shown at rest right away.
     */
    fun onReturningByGesture() {
        launcher.dragLayer?.removeCallbacks(launchCheck)
        cancelPendingReturn()
        if (progress != 0f || animator != null) snapTo(0f)
    }

    /** Activity.onDestroy. */
    fun onDestroy() {
        launcher.dragLayer?.removeCallbacks(launchCheck)
        launcher.dragLayer?.removeCallbacks(restCheck)
        removePreDrawListener()
        returnPending = false
        animator?.cancel()
        animator = null
    }

    private fun returnHome() {
        removePreDrawListener()
        if (!returnPending) return
        returnPending = false
        if (!enabled) {
            snapTo(0f)
            return
        }
        animateTo(0f)
    }

    private fun cancelPendingReturn() {
        removePreDrawListener()
        returnPending = false
    }

    private fun removePreDrawListener() {
        val listener = preDrawListener ?: return
        preDrawListener = null
        launcher.dragLayer?.viewTreeObserver?.let { if (it.isAlive) it.removeOnPreDrawListener(listener) }
    }

    private fun snapTo(value: Float) {
        if (value != progress) app.lawnchair.ios.system.OrchardEdgeLog.add("home: zoom set to $value (was $progress)")
        animator?.cancel()
        animator = null
        if (value > 0f) alignPivots()
        apply(value)
        setLayers(false)
    }

    private fun animateTo(target: Float) {
        if (target != progress) app.lawnchair.ios.system.OrchardEdgeLog.add("home: zoom animates to $target (from $progress)")
        animator?.cancel()
        animator = null
        if (progress == target) {
            setLayers(false)
            return
        }
        alignPivots()
        setLayers(true)
        animationTarget = target
        val anim = IosMotion.HOME_ZOOM.animator(progress, target)
        anim.addUpdateListener { apply(it.animatedValue as Float) }
        anim.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (animator === animation) animator = null
                if (!cancelled) {
                    apply(target)
                    setLayers(false)
                }
            }
        })
        animator = anim
        anim.start()
    }

    private fun apply(value: Float) {
        progress = value
        val workspace = launcher.workspace ?: return
        val scale = 1f + (IosMotion.HOME_ZOOM_SCALE - 1f) * value
        val alpha = 1f - (1f - IosMotion.HOME_ZOOM_ALPHA) * value
        WORKSPACE_SCALE_PROPERTY_FACTORY.get(SCALE_INDEX_REVEAL_ANIM).setValue(workspace, scale)
        workspace.alpha = alpha
        val hotseat = launcher.hotseat ?: return
        HOTSEAT_SCALE_PROPERTY_FACTORY.get(SCALE_INDEX_REVEAL_ANIM).setValue(hotseat, scale)
        // With a taskbar the hotseat icons' alpha belongs to it (TaskbarLauncherStateController).
        if (!launcher.deviceProfile.isTaskbarPresent) hotseat.shortcutsAndWidgets.alpha = alpha
    }

    /** The dock zooms about the workspace's pivot, so both move like a single picture. */
    private fun alignPivots() {
        val workspace = launcher.workspace ?: return
        val hotseat = launcher.hotseat ?: return
        workspace.setPivotToScaleWithSelf(hotseat)
    }

    /** Hardware layers while animating: scale and alpha then only recomposite. */
    private fun setLayers(on: Boolean) {
        if (layersOn == on) return
        layersOn = on
        val type = if (on) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        launcher.workspace?.setLayerType(type, null)
        launcher.hotseat?.setLayerType(type, null)
    }

    private companion object {
        /** After this long, a launch that left the launcher visible is undone. */
        const val LAUNCH_CHECK_MS = 900L

        /** How long after the home screen is back the "at rest?" check runs (see restCheck). */
        const val REST_CHECK_MS = 700L

        /** A scale this close to 1 counts as at rest. */
        const val REST_TOLERANCE = 0.02f
    }
}
