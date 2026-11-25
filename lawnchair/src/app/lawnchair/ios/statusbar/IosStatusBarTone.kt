package app.lawnchair.ios.statusbar

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import app.lawnchair.ios.IosWallpaperTone
import app.lawnchair.util.FileAccessManager
import app.lawnchair.util.FileAccessState
import com.android.launcher3.Utilities
import com.android.launcher3.util.Executors
import kotlin.math.max

/**
 * Whether the wallpaper is light right under the status bar, which makes reference switch the status
 * bar to dark glyphs (home screen labels stay white).
 *
 * Starts from the wallpaper's own [IosWallpaperTone] hint (which also covers our live
 * wallpapers, they report their colors). For a static wallpaper the launcher may read (wallpaper
 * access granted), the top band that ends up behind the status bar is sampled instead, which is
 * a lot more accurate than a hint computed over the whole image.
 */
internal class IosStatusBarTone(
    context: Context,
    /** Status bar height and screen size, read on the main thread when sampling starts. */
    private val geometry: () -> IntArray,
) {
    private val context: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var colorsListener: WallpaperManager.OnColorsChangedListener? = null

    var isLight: Boolean = IosWallpaperTone.isLight(context)
        private set

    /** Called on the main thread when [isLight] changes. */
    var listener: ((Boolean) -> Unit)? = null

    fun start() {
        if (colorsListener != null || !Utilities.ATLEAST_O_MR1) {
            refresh()
            return
        }
        colorsListener = WallpaperManager.OnColorsChangedListener { _, which ->
            if (which and WallpaperManager.FLAG_SYSTEM != 0) refresh()
        }.also {
            runCatching { WallpaperManager.getInstance(context).addOnColorsChangedListener(it, mainHandler) }
        }
        refresh()
    }

    fun destroy() {
        generation++
        colorsListener?.let {
            if (Utilities.ATLEAST_O_MR1) {
                runCatching { WallpaperManager.getInstance(context).removeOnColorsChangedListener(it) }
            }
        }
        colorsListener = null
        listener = null
    }

    fun refresh() {
        val token = ++generation
        val hint = IosWallpaperTone.isLight(context)
        val size = geometry()
        val barHeight = size[0]
        val screenWidth = size[1]
        val screenHeight = size[2]
        if (!canSample() || barHeight <= 0 || screenWidth <= 0 || screenHeight <= 0) {
            publish(hint)
            return
        }
        // Publish once the sample is in (falling back to the hint), so it doesn't flip twice.
        Executors.THREAD_POOL_EXECUTOR.execute {
            val sampled = sampleTopBand(barHeight, screenWidth, screenHeight)
            mainHandler.post { if (token == generation) publish(sampled ?: hint) }
        }
    }

    private fun publish(light: Boolean) {
        if (light == isLight) return
        isLight = light
        listener?.invoke(light)
    }

    private fun canSample(): Boolean = runCatching {
        // Live wallpapers can't be read as a bitmap; their reported colors are used as is.
        WallpaperManager.getInstance(context).wallpaperInfo == null &&
            FileAccessManager.getInstance(context).wallpaperAccessState.value == FileAccessState.Full
    }.getOrDefault(false)

    /**
     * Mean luminance of the part of the wallpaper behind the status bar. The system scales the
     * wallpaper to fill the screen height and centers it vertically, so the band is the top
     * [barHeight] / [screenHeight] of the visible part. The whole width is sampled: it scrolls
     * with the home screen pages.
     */
    private fun sampleTopBand(barHeight: Int, screenWidth: Int, screenHeight: Int): Boolean? {
        val manager = WallpaperManager.getInstance(context)
        return try {
            val drawable = manager.drawable ?: return null
            val dw = drawable.intrinsicWidth
            val dh = drawable.intrinsicHeight
            if (dw <= 0 || dh <= 0) return null
            val scale = max(screenWidth / dw.toFloat(), screenHeight / dh.toFloat())
            val visibleHeight = screenHeight / scale
            val bandTop = (dh - visibleHeight) / 2f
            val bandHeight = max(1f, barHeight / scale)

            val sample = Bitmap.createBitmap(SAMPLE_WIDTH, SAMPLE_HEIGHT, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(sample)
            canvas.scale(SAMPLE_WIDTH / dw.toFloat(), SAMPLE_HEIGHT / bandHeight)
            canvas.translate(0f, -bandTop)
            drawable.setBounds(0, 0, dw, dh)
            drawable.draw(canvas)

            val pixels = IntArray(SAMPLE_WIDTH * SAMPLE_HEIGHT)
            sample.getPixels(pixels, 0, SAMPLE_WIDTH, 0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT)
            sample.recycle()
            var total = 0f
            var dark = 0
            for (pixel in pixels) {
                val luminance = Color.luminance(pixel)
                total += luminance
                if (luminance < DARK_PIXEL_LUMINANCE) dark++
            }
            val mean = total / pixels.size
            mean > LIGHT_MEAN_LUMINANCE && dark < pixels.size * MAX_DARK_FRACTION
        } catch (_: Throwable) {
            // No wallpaper access after all, a hardware bitmap, out of memory, ...
            null
        } finally {
            // Don't keep the full-size wallpaper bitmap cached in the launcher process.
            runCatching { manager.forgetLoadedWallpaper() }
        }
    }

    companion object {
        private const val SAMPLE_WIDTH = 48
        private const val SAMPLE_HEIGHT = 4

        // Close to WallpaperColors' "supports dark text" rule, a bit more willing since it's
        // only the band right under the glyphs.
        private const val LIGHT_MEAN_LUMINANCE = 0.6f
        private const val DARK_PIXEL_LUMINANCE = 0.3f
        private const val MAX_DARK_FRACTION = 0.15f
    }
}
