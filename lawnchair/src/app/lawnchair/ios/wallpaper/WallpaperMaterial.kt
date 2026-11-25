package app.lawnchair.ios.wallpaper

import android.app.WallpaperManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.Display
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import app.lawnchair.ios.glass.IosGlass
import app.lawnchair.ios.wallpaper.OrchardWallpapers.Source
import com.android.launcher3.util.SimpleBroadcastReceiver
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Orchard "regular material" for the dock and the Search pill: a blurred, more saturated copy
 * of the wallpaper behind them.
 *
 * Only possible when the wallpaper is one of Orchard's own ([OrchardWallpapers.Source]): then the
 * launcher knows exactly what is behind its views and renders the same scene itself
 * ([OrchardWallpaperRenderer]), small (about 1/8 of the screen), saturated and blurred. Views draw
 * the part behind them with [WallpaperMaterialPainter]; when [snapshot] is null (someone else's
 * wallpaper) they keep their translucent fallback look.
 *
 * With Liquid Glass on ([app.lawnchair.ios.glass.IosGlass]) a second, lightly blurred and barely
 * saturated sample is rendered from the same picture ([Snapshot.glassBitmap]): glass keeps what
 * is behind it recognisable, the frosted sample stays for the backdrops that want it.
 *
 * Main thread API. Rendering happens on a background thread.
 */
object WallpaperMaterial {

    private const val TAG = "WallpaperMaterial"

    /** Snapshot height target: the material is very blurry, a few hundred pixels are plenty. */
    private const val TARGET_HEIGHT = 300f
    private const val MIN_SCALE = 4f
    private const val BLUR_RADIUS_DP = 20f
    private const val BLUR_PASSES = 3
    private const val SATURATION = 1.5f

    /** Liquid Glass sample: a light blur, close to the real wallpaper's colours. */
    private const val GLASS_BLUR_RADIUS_DP = 6f
    private const val GLASS_SATURATION = 1.12f

    /** Re-render the live material when the drifting wallpaper has moved on this far. */
    private const val SCENE_TIME_REFRESH_SEC = 2f
    private const val REFRESH_DEBOUNCE_MS = 32L

    /** Notified on the main thread when the material changes (redraw) or goes away. */
    fun interface Listener {
        fun onWallpaperMaterialChanged()
    }

    /**
     * A blurred, saturated rendering of the wallpaper.
     *
     * Live wallpaper: covers the screen plus the parallax overscan on both sides. Static
     * wallpaper: covers the whole wallpaper bitmap we set ([staticWidth] x [staticHeight]).
     */
    class Snapshot internal constructor(
        @JvmField val bitmap: Bitmap,
        /** Same picture, lightly blurred (Liquid Glass), same size; null with Liquid Glass off. */
        @JvmField val glassBitmap: Bitmap?,
        val source: Source,
        val displayWidth: Int,
        val displayHeight: Int,
        private val staticWidth: Int,
        private val staticHeight: Int,
    ) {
        /**
         * Computes the affine mapping from screen pixels to [bitmap] pixels:
         * `bitmapX = out[0] * screenX + out[1]`, `bitmapY = out[2] * screenY + out[3]`.
         */
        fun computeMapping(screenWidth: Int, screenHeight: Int, xOffset: Float, out: FloatArray) {
            val w = screenWidth.coerceAtLeast(1).toFloat()
            val h = screenHeight.coerceAtLeast(1).toFloat()
            if (source == Source.STATIC) {
                // The system scales the bitmap to fill the screen (centre crop). Our bitmap has
                // the portrait screen size on phones, so this is 1:1 there.
                val s = max(w / staticWidth, h / staticHeight)
                val left = (staticWidth - w / s) * 0.5f
                val top = (staticHeight - h / s) * 0.5f
                val kx = bitmap.width / staticWidth.toFloat()
                val ky = bitmap.height / staticHeight.toFloat()
                out[0] = kx / s
                out[1] = left * kx
                out[2] = ky / s
                out[3] = top * ky
            } else {
                // Same window as the live wallpaper shows for the current page (parallax).
                val overscan = OrchardWallpaperRenderer.PARALLAX_OVERSCAN
                val total = 1f + 2f * overscan
                val shift = OrchardWallpaperRenderer.parallaxShift(xOffset)
                out[0] = bitmap.width / (total * w)
                out[1] = (shift + overscan) / total * bitmap.width
                out[2] = bitmap.height / h
                out[3] = 0f
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker: Handler by lazy {
        val thread = HandlerThread("OrchardMaterial", Process.THREAD_PRIORITY_BACKGROUND)
        thread.start()
        Handler(thread.looper)
    }

    /** Only used on the worker thread. */
    private val workerRenderer by lazy { OrchardWallpaperRenderer() }

    private val listeners = ArrayList<Listener>()
    private var appContext: Context? = null
    private var started = false

    /** The current material, or null when the wallpaper isn't ours (or not rendered yet). */
    @JvmStatic
    var snapshot: Snapshot? = null
        private set

    private var generation = 0
    private var displayWidth = 0
    private var displayHeight = 0
    private var lastNight: Boolean? = null

    /** Latest x offset our live wallpaper received (it follows the home screen pages). */
    @JvmStatic
    var liveXOffset = 0.5f
        private set

    @Volatile private var liveSceneTime = 0f

    @Volatile private var requestedSceneTime = 0f
    private val sceneTimeRefreshPending = AtomicBoolean(false)

    /**
     * Set when the wallpaper itself may have changed. While clear, the worker reuses
     * [cachedSource] (no binder calls for the periodic re-renders following the drift).
     */
    private val sourceDirty = AtomicBoolean(true)

    /** Worker thread only. */
    private var cachedSource = Source.NONE

    private var colorsListener: Any? = null
    private val wallpaperReceiver = SimpleBroadcastReceiver { refresh() }
    private val prefsListener = OrchardWallpapers.Listener { refresh() }
    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            val context = appContext ?: return
            val night = OrchardWallpapers.isSystemDark(context)
            if (night != lastNight) {
                lastNight = night
                // The live wallpaper switches appearance; the overlays follow too.
                refresh(immediate = false)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }
    private val refreshRunnable = Runnable { startRender() }

    // ---------------------------------------------------------------------------------------------
    // Listeners
    // ---------------------------------------------------------------------------------------------

    /** Starts tracking the wallpaper while at least one listener is registered. */
    @JvmStatic
    @MainThread
    fun addListener(context: Context, listener: Listener) {
        if (listener in listeners) return
        listeners += listener
        if (!started) start(context.applicationContext ?: context)
    }

    @JvmStatic
    @MainThread
    fun removeListener(listener: Listener) {
        if (listeners.remove(listener) && listeners.isEmpty()) stop()
    }

    /**
     * Copy of [listeners] for [notifyListeners] (a listener may unregister while notified),
     * reused: this runs on every frame of a page scroll with our live wallpaper (parallax), so
     * it must not allocate.
     */
    private var notifyBuffer = arrayOfNulls<Listener>(8)

    private fun notifyListeners() {
        val count = listeners.size
        if (count == 0) return
        if (notifyBuffer.size < count) notifyBuffer = arrayOfNulls(count * 2)
        val buffer = notifyBuffer
        for (i in 0 until count) buffer[i] = listeners[i]
        try {
            for (i in 0 until count) buffer[i]?.onWallpaperMaterialChanged()
        } finally {
            java.util.Arrays.fill(buffer, 0, count, null)
        }
    }

    private fun start(context: Context) {
        started = true
        appContext = context
        lastNight = OrchardWallpapers.isSystemDark(context)
        if (displayWidth <= 0 || displayHeight <= 0) initialDisplaySize(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            val listener = WallpaperManager.OnColorsChangedListener { _, which ->
                if (which and WallpaperManager.FLAG_SYSTEM != 0) refresh()
            }
            runCatching { WallpaperManager.getInstance(context).addOnColorsChangedListener(listener, mainHandler) }
                .onSuccess { colorsListener = listener }
        }
        // Also covers API 26 (no colours listener) and live wallpaper switches with equal colours.
        @Suppress("DEPRECATION")
        val wallpaperChanged = Intent.ACTION_WALLPAPER_CHANGED
        runCatching { wallpaperReceiver.register(context, wallpaperChanged) }
        context.registerComponentCallbacks(configCallbacks)
        OrchardWallpapers.addListener(prefsListener)
        sourceDirty.set(true)
        refresh(immediate = true)
    }

    private fun stop() {
        val context = appContext
        started = false
        mainHandler.removeCallbacks(refreshRunnable)
        generation++ // drops renders in flight
        if (context != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                (colorsListener as? WallpaperManager.OnColorsChangedListener)?.let { listener ->
                    runCatching { WallpaperManager.getInstance(context).removeOnColorsChangedListener(listener) }
                }
            }
            wallpaperReceiver.unregisterReceiverSafely(context)
            runCatching { context.unregisterComponentCallbacks(configCallbacks) }
        }
        colorsListener = null
        OrchardWallpapers.removeListener(prefsListener)
        // The (small) snapshot is kept: when the launcher recreates its views, the new dock shows
        // it right away instead of flashing the fallback, until the refresh on start replaces it.
        // Snapshots are never recycled explicitly (a display list may still reference one); the
        // GC frees them once replaced.
    }

    // ---------------------------------------------------------------------------------------------
    // Inputs
    // ---------------------------------------------------------------------------------------------

    /** The wallpaper, palette or appearance may have changed: re-render the material. */
    @JvmStatic
    @MainThread
    fun refresh() {
        sourceDirty.set(true)
        refresh(immediate = false)
    }

    /** Re-renders without re-detecting which wallpaper is set (unless already pending). */
    private fun refresh(immediate: Boolean) {
        if (!started) return
        mainHandler.removeCallbacks(refreshRunnable)
        if (immediate) {
            startRender()
        } else {
            mainHandler.postDelayed(refreshRunnable, REFRESH_DEBOUNCE_MS)
        }
    }

    /** Size of the display the views are on (the live wallpaper surface has that size). */
    @MainThread
    internal fun onDisplaySize(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || (width == displayWidth && height == displayHeight)) return
        displayWidth = width
        displayHeight = height
        val current = snapshot
        if (current == null || current.source == Source.LIVE) refresh(immediate = false)
    }

    /** Our live (non-preview) engine was created or destroyed: the wallpaper may have changed. */
    @MainThread
    internal fun onLiveEngineChanged() {
        refresh()
    }

    /** Our live wallpaper received a new x offset (home screen page scroll). */
    @MainThread
    internal fun onLiveWallpaperOffset(xOffset: Float) {
        if (xOffset == liveXOffset) return
        liveXOffset = xOffset
        if (snapshot?.source == Source.LIVE) notifyListeners()
    }

    /** Any thread: the live wallpaper rendered a resting frame at this scene time. */
    internal fun onLiveSceneTime(timeSec: Float) {
        liveSceneTime = timeSec
        if (abs(timeSec - requestedSceneTime) < SCENE_TIME_REFRESH_SEC) return
        if (sceneTimeRefreshPending.compareAndSet(false, true)) {
            mainHandler.post {
                sceneTimeRefreshPending.set(false)
                if (snapshot?.source == Source.LIVE) refresh(immediate = false)
            }
        }
    }

    /** A first guess before any view reports its display size ([onDisplaySize]). */
    @Suppress("DEPRECATION")
    private fun initialDisplaySize(context: Context) {
        val size = Point()
        runCatching {
            context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
                ?.getRealSize(size)
        }
        if (size.x > 0 && size.y > 0) {
            displayWidth = size.x
            displayHeight = size.y
        } else {
            val metrics = context.resources.displayMetrics
            displayWidth = metrics.widthPixels
            displayHeight = metrics.heightPixels
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Rendering
    // ---------------------------------------------------------------------------------------------

    private class Request(
        val generation: Int,
        val displayWidth: Int,
        val displayHeight: Int,
        val sceneTime: Float,
        val density: Float,
        val glass: Boolean,
    )

    private fun startRender() {
        val context = appContext ?: return
        if (!started) return
        val sceneTime = liveSceneTime
        requestedSceneTime = sceneTime
        val request = Request(
            generation = ++generation,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            sceneTime = sceneTime,
            density = context.resources.displayMetrics.density,
            glass = runCatching { IosGlass.isEnabled(context) }.getOrDefault(false),
        )
        worker.post {
            val result = runCatching { render(context, request) }
                .onFailure { Log.w(TAG, "Could not render the wallpaper material", it) }
                .getOrNull()
            mainHandler.post {
                if (request.generation != generation) return@post
                val changed = result != null || snapshot != null
                snapshot = result
                if (changed) notifyListeners()
            }
        }
    }

    @WorkerThread
    private fun render(context: Context, request: Request): Snapshot? {
        // Renders run one after the other on the worker, so a flag set before this task was
        // posted is always seen here (or by an earlier task that detected after it was set).
        val source = if (sourceDirty.getAndSet(false)) {
            OrchardWallpapers.currentSource(context).also { cachedSource = it }
        } else {
            cachedSource
        }
        return when (source) {
            Source.NONE -> null
            Source.LIVE -> {
                val w = request.displayWidth
                val h = request.displayHeight
                if (w <= 0 || h <= 0) return null
                val overscan = OrchardWallpaperRenderer.PARALLAX_OVERSCAN
                val scale = max(MIN_SCALE, max(w, h) / TARGET_HEIGHT)
                val bitmaps = renderBlurred(
                    width = (w * (1f + 2f * overscan) / scale).roundToInt(),
                    height = (h / scale).roundToInt(),
                    scene = OrchardWallpapers.liveScene(context),
                    sceneLeft = -overscan,
                    sceneRight = 1f + overscan,
                    timeSec = request.sceneTime,
                    blurRadius = blurRadius(request.density, scale),
                    glassBlurRadius = glassBlurRadius(request, scale),
                )
                Snapshot(bitmaps.first, bitmaps.second, Source.LIVE, w, h, 0, 0)
            }
            Source.STATIC -> {
                val info = OrchardWallpapers.staticInfo(context) ?: return null
                val scale = max(MIN_SCALE, max(info.width, info.height) / TARGET_HEIGHT)
                val bitmaps = renderBlurred(
                    width = (info.width / scale).roundToInt(),
                    height = (info.height / scale).roundToInt(),
                    scene = info.palette.scene(info.dark),
                    sceneLeft = 0f,
                    sceneRight = 1f,
                    timeSec = 0f,
                    blurRadius = blurRadius(request.density, scale),
                    glassBlurRadius = glassBlurRadius(request, scale),
                )
                Snapshot(
                    bitmaps.first,
                    bitmaps.second,
                    Source.STATIC,
                    request.displayWidth,
                    request.displayHeight,
                    info.width,
                    info.height,
                )
            }
        }
    }

    private fun blurRadius(density: Float, scale: Float): Int =
        (BLUR_RADIUS_DP * density / scale).roundToInt().coerceIn(2, 24)

    /** Blur radius of the Liquid Glass sample, or 0 when Liquid Glass is off (no glass sample). */
    private fun glassBlurRadius(request: Request, scale: Float): Int =
        if (request.glass) (GLASS_BLUR_RADIUS_DP * request.density / scale).roundToInt().coerceIn(1, 12) else 0

    /**
     * Renders the scene small, boosts its saturation (vibrancy) and blurs it. With a
     * [glassBlurRadius] > 0, also returns a lightly blurred, barely saturated copy (Liquid Glass).
     */
    @WorkerThread
    private fun renderBlurred(
        width: Int,
        height: Int,
        scene: OrchardScene,
        sceneLeft: Float,
        sceneRight: Float,
        timeSec: Float,
        blurRadius: Int,
        glassBlurRadius: Int,
    ): Pair<Bitmap, Bitmap?> {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val glass = if (glassBlurRadius > 0) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) else null
        try {
            workerRenderer.draw(Canvas(raw), w, h, scene, sceneLeft, sceneRight, timeSec, 0f)
            Canvas(out).drawBitmap(raw, 0f, 0f, saturationPaint(SATURATION))
            if (glass != null) Canvas(glass).drawBitmap(raw, 0f, 0f, saturationPaint(GLASS_SATURATION))
        } finally {
            raw.recycle()
        }
        boxBlur(out, blurRadius, BLUR_PASSES)
        if (glass != null) boxBlur(glass, glassBlurRadius, BLUR_PASSES)
        return out to glass
    }

    private fun saturationPaint(saturation: Float) = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(saturation) })
    }

    /** Separable box blur, [passes] times (3 passes are close to a Gaussian). Opaque bitmaps. */
    private fun boxBlur(bitmap: Bitmap, radius: Int, passes: Int) {
        val w = bitmap.width
        val h = bitmap.height
        if (radius < 1 || w < 2 || h < 2) return
        val pixels = IntArray(w * h)
        val scratch = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        repeat(passes) {
            // Each pass blurs rows and writes them transposed: twice = horizontal + vertical.
            blurRowsTransposed(pixels, scratch, w, h, radius)
            blurRowsTransposed(scratch, pixels, h, w, radius)
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    private fun blurRowsTransposed(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val r = min(radius, w - 1)
        val div = 2 * r + 1
        val half = div / 2
        for (y in 0 until h) {
            val row = y * w
            var sr = 0
            var sg = 0
            var sb = 0
            for (i in -r..r) {
                val c = src[row + i.coerceIn(0, w - 1)]
                sr += (c shr 16) and 0xFF
                sg += (c shr 8) and 0xFF
                sb += c and 0xFF
            }
            for (x in 0 until w) {
                dst[x * h + y] = (0xFF shl 24) or
                    (((sr + half) / div) shl 16) or
                    (((sg + half) / div) shl 8) or
                    ((sb + half) / div)
                val add = src[row + min(x + r + 1, w - 1)]
                val remove = src[row + max(x - r, 0)]
                sr += ((add shr 16) and 0xFF) - ((remove shr 16) and 0xFF)
                sg += ((add shr 8) and 0xFF) - ((remove shr 8) and 0xFF)
                sb += (add and 0xFF) - (remove and 0xFF)
            }
        }
    }
}
