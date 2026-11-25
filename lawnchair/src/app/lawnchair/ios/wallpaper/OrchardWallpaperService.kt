package app.lawnchair.ios.wallpaper

import android.app.WallpaperColors
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder
import androidx.annotation.RequiresApi
import com.android.launcher3.util.SimpleBroadcastReceiver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * "Orchard Dynamic": a reference style live wallpaper of large, soft colour fields
 * ([OrchardPalette]) that drift very slowly, ease into place when the screen turns on, follow the
 * system Light / Dark Mode and shift slightly with the home screen pages.
 *
 * Runs in the launcher's process, so the launcher can render the very same picture for its
 * blurred dock and Search pill ([WallpaperMaterial]).
 *
 * Battery: nothing runs while the wallpaper is not visible. While visible, the scene is rendered
 * in software at about 1/4 of the screen resolution, at most 10 times per second for the drift
 * (30 for the wake animation), into a small bitmap that is scaled up with bilinear filtering on
 * the GPU (hardware canvas). Parallax only re-draws that bitmap with another offset. Battery
 * Saver turns the motion off, also when it is switched on (or off) while the wallpaper is shown.
 */
class OrchardWallpaperService : WallpaperService() {

    private val engines = ArrayList<OrchardEngine>()

    override fun onCreateEngine(): Engine = OrchardEngine()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Light / Dark Mode switches.
        engines.toList().forEach { it.reloadScene() }
    }

    private inner class OrchardEngine : Engine() {

        private val renderThread = HandlerThread(
            "OrchardWallpaper",
            Process.THREAD_PRIORITY_DEFAULT + Process.THREAD_PRIORITY_LESS_FAVORABLE,
        ).apply { start() }
        private val handler = Handler(renderThread.looper)
        private val powerManager: PowerManager? = getSystemService(PowerManager::class.java)

        /** Hardware canvas (GPU upscaling) from P on; never mixed with software on one surface. */
        private val useHardwareCanvas = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        private val driftFrameMs = if (useHardwareCanvas) DRIFT_FRAME_MS else DRIFT_FRAME_MS_SOFTWARE

        // ---- shared between the main thread and the render thread ----
        private val surfaceLock = Any()
        private var surfaceReady = false // guarded by surfaceLock
        private var surfaceWidth = 0 // guarded by surfaceLock
        private var surfaceHeight = 0 // guarded by surfaceLock

        @Volatile private var xOffset = 0.5f

        @Volatile private var scene: OrchardScene = OrchardWallpapers.liveScene(this@OrchardWallpaperService)

        // ---- render thread only ----
        private val renderer = OrchardWallpaperRenderer()
        private val buffers = arrayOfNulls<Bitmap>(2)
        private val bufferCanvas = Canvas()
        private var front = -1
        private var renderedScene: OrchardScene? = null
        private var visible = false
        private var animate = false
        private var sceneTime = 0f
        private var lastTick = 0L
        private var lastSceneRender = 0L
        private var lastPresent = 0L
        private var presentedShift = Float.NaN
        private var wakeStart = 0L
        private var wakeAmount = 0f
        private var wakeDuration = WAKE_DURATION_MS
        private var scheduledAt = -1L
        private val presentPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        private val presentMatrix = Matrix()
        private val frameRunnable = Runnable {
            scheduledAt = -1L
            doFrame(forceScene = false)
        }
        private val presentRequest = Runnable {
            if (visible) requestFrame(lastPresent + FRAME_MS - SystemClock.uptimeMillis())
        }

        // ---- main thread only ----
        private var shownOnce = false
        private var screenOffSinceShown = false
        private var hiddenSince = 0L
        private var receiverRegistered = false
        private val screenReceiver = SimpleBroadcastReceiver { intent ->
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> screenOffSinceShown = true
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> updateAnimation()
            }
        }
        private val prefsListener = OrchardWallpapers.Listener { reloadScene() }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            engines += this
            setOffsetNotificationsEnabled(true)
            OrchardWallpapers.addListener(prefsListener)
            val actions = if (isPreview) {
                arrayOf(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            } else {
                arrayOf(Intent.ACTION_SCREEN_OFF, PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            }
            runCatching { screenReceiver.register(this@OrchardWallpaperService, *actions) }
                .onSuccess { receiverRegistered = true }
            if (!isPreview) {
                WallpaperMaterial.onLiveEngineChanged()
            }
        }

        override fun onDestroy() {
            engines -= this
            OrchardWallpapers.removeListener(prefsListener)
            if (receiverRegistered) {
                screenReceiver.unregisterReceiverSafely(this@OrchardWallpaperService)
                receiverRegistered = false
            }
            synchronized(surfaceLock) { surfaceReady = false }
            handler.removeCallbacksAndMessages(null)
            handler.post { releaseBuffers() }
            renderThread.quitSafely()
            if (!isPreview) WallpaperMaterial.onLiveEngineChanged()
            super.onDestroy()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            synchronized(surfaceLock) {
                surfaceWidth = width
                surfaceHeight = height
                surfaceReady = width > 0 && height > 0
            }
            handler.post {
                renderedScene = null
                requestFrame(0)
            }
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            // The system shows the wallpaper once this returns: have a frame on screen by then.
            val done = CountDownLatch(1)
            handler.postAtFrontOfQueue {
                try {
                    doFrame(forceScene = true)
                } finally {
                    done.countDown()
                }
            }
            runCatching { done.await(REDRAW_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            // Blocks until a frame in progress is done; no drawing after this returns.
            synchronized(surfaceLock) { surfaceReady = false }
            handler.post { cancelFrame() }
            super.onSurfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            val now = SystemClock.uptimeMillis()
            var wake = 0f
            if (visible) {
                wake = when {
                    // Orchard-style wake: the screen turned on (or we are shown for the first time).
                    // Only while the lock screen is up. Phones can show the wallpaper again right
                    // at the unlock (a second engine for the Home Screen, or a visibility flip):
                    // the wake played there too and read as a flash as the Home Screen appeared.
                    !shownOnce || screenOffSinceShown -> if (
                        runCatching {
                            getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
                        }.getOrDefault(false)
                    ) {
                        // No wake animation any more. It starts dimmed and takes a second to
                        // brighten: with a fingerprint the phone is unlocked within that second,
                        // so it finished on the Home Screen and read as a flash after unlocking.
                        0f
                    } else {
                        0f
                    }
                    // Back on the home screen after a while (closing an app): a gentle settle.
                    // (A gentle "settle" used to play here each time the wallpaper came back into
                    // view. Android reports that far more often than "an app closed": it read as
                    // the wallpaper pulsing at random, sometimes over and over.)
                    else -> 0f
                }
                shownOnce = true
                screenOffSinceShown = false
                // Light / Dark Mode may have changed while we were hidden.
                reloadScene()
            } else {
                hiddenSince = now
            }
            val canAnimate = computeCanAnimate(visible)
            if (!isPreview) {
                val main = android.os.Handler(android.os.Looper.getMainLooper())
                val line = "wallpaper: " + (if (visible) "visible" else "hidden") + " wake=" + wake
                main.post { app.lawnchair.ios.system.OrchardEdgeLog.add(line) }
            }
            handler.post { setVisibleOnRenderThread(visible, canAnimate, wake) }
        }

        /** Main thread. */
        private fun computeCanAnimate(visible: Boolean): Boolean {
            val pm = powerManager
            return visible && (pm == null || (!pm.isPowerSaveMode && pm.isInteractive))
        }

        /** Main thread: Battery Saver was switched on or off, maybe while the wallpaper is shown. */
        private fun updateAnimation() {
            val canAnimate = computeCanAnimate(isVisible)
            handler.post { setAnimateOnRenderThread(canAnimate) }
        }

        override fun onOffsetsChanged(
            xOffset: Float,
            yOffset: Float,
            xOffsetStep: Float,
            yOffsetStep: Float,
            xPixelOffset: Int,
            yPixelOffset: Int,
        ) {
            if (xOffset.isNaN() || xOffset == this.xOffset) return
            this.xOffset = xOffset
            if (!isPreview) WallpaperMaterial.onLiveWallpaperOffset(xOffset)
            handler.removeCallbacks(presentRequest)
            handler.post(presentRequest)
        }

        @RequiresApi(Build.VERSION_CODES.O_MR1)
        override fun onComputeColors(): WallpaperColors? =
            runCatching { OrchardWallpapers.colorsFor(scene) }
                .onFailure { Log.w(TAG, "Could not compute the wallpaper colours", it) }
                .getOrNull()

        /** Main thread: picks up palette and Light / Dark Mode changes. */
        fun reloadScene() {
            val newScene = OrchardWallpapers.liveScene(this@OrchardWallpaperService)
            if (newScene === scene) return
            scene = newScene
            handler.post { requestFrame(0) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                runCatching { notifyColorsChanged() }
            }
        }

        // -----------------------------------------------------------------------------------------
        // Render thread
        // -----------------------------------------------------------------------------------------

        private fun setVisibleOnRenderThread(visible: Boolean, canAnimate: Boolean, wake: Float) {
            this.visible = visible
            animate = canAnimate
            val now = SystemClock.uptimeMillis()
            lastTick = now
            if (visible) {
                if (wake > 0f && canAnimate) {
                    wakeStart = now
                    wakeAmount = wake
                    wakeDuration = if (wake >= 1f) WAKE_DURATION_MS else SETTLE_DURATION_MS
                }
                requestFrame(0)
            } else {
                // Pause completely; the clock stops too.
                cancelFrame()
                wakeAmount = 0f
            }
        }

        /** Stops the drift (and a wake animation in progress) or resumes it, while shown. */
        private fun setAnimateOnRenderThread(canAnimate: Boolean) {
            if (!visible || animate == canAnimate) return
            animate = canAnimate
            // The scene clock doesn't count the time the motion was off.
            lastTick = SystemClock.uptimeMillis()
            if (canAnimate) {
                // The first frame of the resumed drift, which then schedules the next ones.
                requestFrame(0)
            } else {
                // Drops the next drift frame and draws the settled picture (also ending a wake
                // animation in progress); no more frames are scheduled while the motion is off.
                cancelFrame()
                wakeAmount = 0f
                doFrame(forceScene = true)
            }
        }

        private fun doFrame(forceScene: Boolean) {
            try {
                drawFrame(forceScene)
            } catch (e: Exception) {
                // Never take the launcher process down because of the wallpaper.
                Log.e(TAG, "Wallpaper frame failed", e)
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "Out of memory drawing the wallpaper", e)
                releaseBuffers()
            }
        }

        private fun drawFrame(forceScene: Boolean) {
            val now = SystemClock.uptimeMillis()
            if (visible && animate) {
                sceneTime += (now - lastTick).coerceIn(0L, MAX_TIME_STEP_MS) / 1000f
            }
            lastTick = now
            val displacement = wakeDisplacement(now)
            val waking = displacement > 0f
            val currentScene = scene
            var sceneNeeded = forceScene || waking || currentScene !== renderedScene ||
                (visible && animate && now - lastSceneRender >= driftFrameMs)
            val shift = OrchardWallpaperRenderer.parallaxShift(xOffset)
            var presented = false
            if (sceneNeeded || front < 0 || shift != presentedShift) {
                synchronized(surfaceLock) {
                    if (surfaceReady) {
                        if (ensureBuffers(surfaceWidth, surfaceHeight)) sceneNeeded = true
                        if (sceneNeeded || front < 0) renderScene(currentScene, displacement, now)
                        presented = present(shift, now)
                    }
                }
            }
            if (presented && sceneNeeded && !waking && !isPreview) {
                WallpaperMaterial.onLiveSceneTime(sceneTime)
            }
            if (visible) {
                when {
                    waking -> requestFrame(FRAME_MS)
                    animate -> requestFrame(max(0L, lastSceneRender + driftFrameMs - now))
                }
            }
        }

        /** Allocates the two low resolution scene buffers. Returns true if they are new. */
        private fun ensureBuffers(width: Int, height: Int): Boolean {
            val scale = max(RENDER_SCALE, height / MAX_BUFFER_HEIGHT.toFloat())
            val overscanWidth = width * (1f + 2f * OrchardWallpaperRenderer.PARALLAX_OVERSCAN)
            val bufferWidth = max(1, (overscanWidth / scale).roundToInt())
            val bufferHeight = max(1, (height / scale).roundToInt())
            val current = buffers[0]
            if (current != null && current.width == bufferWidth && current.height == bufferHeight) return false
            releaseBuffers()
            for (i in buffers.indices) {
                buffers[i] = Bitmap.createBitmap(bufferWidth, bufferHeight, Bitmap.Config.ARGB_8888)
            }
            return true
        }

        private fun releaseBuffers() {
            for (i in buffers.indices) {
                buffers[i]?.recycle()
                buffers[i] = null
            }
            front = -1
            renderedScene = null
        }

        /**
         * Renders into the back buffer. Two buffers, because the GPU may still be uploading the
         * one that was just presented.
         */
        private fun renderScene(scene: OrchardScene, displacement: Float, now: Long) {
            val target = if (front == 0) 1 else 0
            val bitmap = buffers[target] ?: return
            bufferCanvas.setBitmap(bitmap)
            renderer.draw(
                bufferCanvas,
                bitmap.width,
                bitmap.height,
                scene,
                sceneLeft = -OrchardWallpaperRenderer.PARALLAX_OVERSCAN,
                sceneRight = 1f + OrchardWallpaperRenderer.PARALLAX_OVERSCAN,
                timeSec = sceneTime,
                displacement = displacement,
            )
            bufferCanvas.setBitmap(null)
            front = target
            renderedScene = scene
            lastSceneRender = now
        }

        /** Scales the visible part of the front buffer up to the surface. */
        private fun present(shift: Float, now: Long): Boolean {
            if (front < 0) return false
            val bitmap = buffers[front] ?: return false
            val holder = surfaceHolder
            val canvas = (if (useHardwareCanvas) holder.lockHardwareCanvas() else holder.lockCanvas())
                ?: return false
            try {
                val total = 1f + 2f * OrchardWallpaperRenderer.PARALLAX_OVERSCAN
                val visibleWidth = bitmap.width / total
                val left = (shift + OrchardWallpaperRenderer.PARALLAX_OVERSCAN) / total * bitmap.width
                presentMatrix.setTranslate(-left, 0f)
                presentMatrix.postScale(canvas.width / visibleWidth, canvas.height / bitmap.height.toFloat())
                canvas.drawBitmap(bitmap, presentMatrix, presentPaint)
            } finally {
                holder.unlockCanvasAndPost(canvas)
            }
            presentedShift = shift
            lastPresent = now
            return true
        }

        private fun wakeDisplacement(now: Long): Float {
            if (wakeAmount <= 0f) return 0f
            val progress = (now - wakeStart) / wakeDuration.toFloat()
            if (progress >= 1f) {
                wakeAmount = 0f
                return 0f
            }
            // Ease out (cubic): quick start, gentle landing.
            val eased = 1f - (1f - progress.coerceAtLeast(0f)).pow(3)
            return wakeAmount * (1f - eased)
        }

        private fun requestFrame(delayMs: Long) {
            val at = SystemClock.uptimeMillis() + min(max(0L, delayMs), MAX_FRAME_DELAY_MS)
            if (scheduledAt in 0..at) return
            handler.removeCallbacks(frameRunnable)
            handler.postAtTime(frameRunnable, at)
            scheduledAt = at
        }

        private fun cancelFrame() {
            handler.removeCallbacks(frameRunnable)
            scheduledAt = -1L
        }
    }

    private companion object {
        const val TAG = "OrchardWallpaper"

        /** Wake animation and parallax: at most 30 fps. */
        const val FRAME_MS = 33L

        /** The drift is very slow; 10 fps is indistinguishable from more. */
        const val DRIFT_FRAME_MS = 100L
        const val DRIFT_FRAME_MS_SOFTWARE = 200L
        const val MAX_FRAME_DELAY_MS = 1_000L
        const val MAX_TIME_STEP_MS = 100L
        const val WAKE_DURATION_MS = 1_000L

        /** Returning to the home screen after at least this long: a smaller, quicker settle. */
        const val SETTLE_MIN_HIDDEN_MS = 3_000L
        const val SETTLE_AMOUNT = 0.3f
        const val SETTLE_DURATION_MS = 700L
        const val REDRAW_TIMEOUT_MS = 200L

        /** Scene buffer at 1/4 of the screen resolution ... */
        const val RENDER_SCALE = 4f

        /** ... but never taller than this. */
        const val MAX_BUFFER_HEIGHT = 640
    }
}
