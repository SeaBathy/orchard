package app.lawnchair.ios

import android.app.Activity
import android.app.Dialog
import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Point
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.lawnchair.ios.wallpaper.OrchardPalette
import app.lawnchair.ios.wallpaper.OrchardWallpaperRenderer
import app.lawnchair.ios.wallpaper.OrchardWallpapers
import app.lawnchair.ios.wallpaper.WallpaperMaterial
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import java.lang.ref.WeakReference
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Orchard's own Orchard-style wallpapers: large, soft colour fields drawn in code
 * ([OrchardWallpaperRenderer], no image assets), in a few palettes ([OrchardPalette]) with a light
 * and a dark appearance.
 *
 * They are offered once, with a small Orchard alert on the home screen after the first-run
 * setup ([IosFirstRunSetup]). The wallpaper only changes if the user taps "Use Wallpaper" and
 * picks a look: then the live "Orchard Dynamic" wallpaper
 * ([app.lawnchair.ios.wallpaper.OrchardWallpaperService]) is opened in the system's preview,
 * where the user confirms it. Devices without live wallpapers get a static rendering instead.
 */
object IosWallpaper {

    private const val TAG = "IosWallpaper"

    /** Lets the home screen settle before the alert pops up. */
    const val DEFAULT_OFFER_DELAY_MS = 1_500L
    private const val RETRY_DELAY_MS = 2_000L

    /** Retries while the launcher stays resumed; after that, waits for the next onResume. */
    private const val MAX_ATTEMPTS_PER_RESUME = 15

    private var current: WeakReference<Dialog>? = null

    // Rendering and setting the wallpaper must outlive the activity: new wallpaper colours can
    // make the launcher recreate itself with a new theme.
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * Shows the "Use Orchard wallpaper?" alert once (persisted in
     * [PreferenceManager.iosWallpaperOffered]). It is only shown while the launcher is resumed
     * and showing its home screen; until then it is retried, and again on every later onResume.
     */
    fun offerIfNeeded(launcher: Launcher, delayMs: Long = DEFAULT_OFFER_DELAY_MS) {
        val prefs = PreferenceManager.getInstance(launcher)
        if (prefs.iosWallpaperOffered.get() || !canSetWallpaper(launcher)) return
        launcher.lifecycleScope.launch {
            val offerScope = this
            // Runs each time the launcher reaches RESUMED and is cancelled when it pauses.
            launcher.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(delayMs)
                var attempts = 0
                while (!prefs.iosWallpaperOffered.get() && attempts++ < MAX_ATTEMPTS_PER_RESUME) {
                    if (canShowNow(launcher)) {
                        runCatching { showOffer(launcher) }
                            .onSuccess { prefs.iosWallpaperOffered.set(true) }
                            .onFailure { Log.e(TAG, "Failed to show the wallpaper offer", it) }
                        break
                    }
                    delay(RETRY_DELAY_MS)
                }
                if (prefs.iosWallpaperOffered.get()) offerScope.cancel()
            }
        }
    }

    /**
     * Whether the wallpaper offer is still to come or not answered yet (one of its alerts is
     * showing): the first-run gesture tips ([app.lawnchair.ios.tips.IosGestureTips]) wait for it.
     */
    fun isOfferPending(context: Context): Boolean =
        current?.get()?.isShowing == true ||
            (!PreferenceManager.getInstance(context).iosWallpaperOffered.get() && canSetWallpaper(context))

    private fun canSetWallpaper(context: Context): Boolean = runCatching {
        val manager: WallpaperManager? = WallpaperManager.getInstance(context)
        manager != null && manager.isWallpaperSupported && manager.isSetWallpaperAllowed
    }.getOrDefault(false)

    /** Only on a visible, idle home screen, never over another dialog, folder, drag, ... */
    private fun canShowNow(launcher: Launcher): Boolean =
        !launcher.isFinishing &&
            !launcher.isDestroyed &&
            launcher.hasBeenResumed() &&
            !launcher.isForceInvisible &&
            launcher.hasWindowFocus() &&
            launcher.isInState(LauncherState.NORMAL) &&
            !launcher.isWorkspaceLoading &&
            !launcher.dragController.isDragging &&
            AbstractFloatingView.getTopOpenView(launcher) == null &&
            !app.lawnchair.ios.setup.OrchardSetup.isPending(launcher) &&
            !app.lawnchair.ios.system.OrchardDefaultHome.isOfferPending(launcher) &&
            current?.get()?.isShowing != true

    private fun showOffer(launcher: Launcher) {
        show(
            IosAlert.create(
                activity = launcher,
                title = launcher.getString(R.string.ios_wallpaper_offer_title),
                message = launcher.getString(R.string.ios_wallpaper_offer_message),
                actions = listOf(
                    IosAlert.Action(launcher.getString(R.string.ios_wallpaper_offer_accept), IosAlert.Style.BOLD) {
                        showPaletteChooser(launcher)
                    },
                    IosAlert.Action(launcher.getString(R.string.ios_wallpaper_offer_decline)),
                ),
            ),
        )
    }

    /** Second step: one row per look; the one matching the time of day is suggested (bold). */
    private fun showPaletteChooser(launcher: Launcher) {
        if (launcher.isFinishing || launcher.isDestroyed) return
        val suggested = OrchardPalette.forTimeOfDay()
        val actions = OrchardPalette.entries.map { palette ->
            IosAlert.Action(
                launcher.getString(palette.labelRes),
                if (palette == suggested) IosAlert.Style.BOLD else IosAlert.Style.DEFAULT,
            ) { applyWallpaper(launcher, palette) }
        } + IosAlert.Action(launcher.getString(R.string.ios_wallpaper_palette_cancel))
        runCatching {
            show(
                IosAlert.create(
                    activity = launcher,
                    title = launcher.getString(R.string.ios_wallpaper_palette_title),
                    message = launcher.getString(R.string.ios_wallpaper_palette_message),
                    actions = actions,
                ),
            )
        }.onFailure { Log.e(TAG, "Failed to show the wallpaper styles", it) }
    }

    private fun show(dialog: Dialog) {
        dialog.setOnDismissListener {
            if (current?.get() === dialog) current = null
        }
        current = WeakReference(dialog)
        IosAlert.show(dialog)
    }

    /**
     * Applies [palette]: right away if our live wallpaper is already active, else through the
     * system's live wallpaper preview, else (no live wallpaper support) as a static wallpaper.
     */
    private fun applyWallpaper(launcher: Launcher, palette: OrchardPalette) {
        val app = launcher.applicationContext
        OrchardWallpapers.setPalette(app, palette)
        if (OrchardWallpapers.isLiveWallpaperActive(app)) return
        if (!launcher.isFinishing && !launcher.isDestroyed && OrchardWallpapers.launchLivePicker(launcher)) return
        applyStaticWallpaper(launcher, palette)
    }

    /** Sets the variant matching the system dark mode on the Home and Lock Screen. */
    private fun applyStaticWallpaper(launcher: Launcher, palette: OrchardPalette) {
        val app = launcher.applicationContext
        val (width, height) = wallpaperSize(launcher)
        val dark = OrchardWallpapers.isSystemDark(launcher)
        appScope.launch {
            val bitmap = withContext(Dispatchers.Default) {
                // Smooth gradients scale up cleanly, so fall back to half size if memory is tight.
                renderOrNull(width, height, dark, palette) ?: renderOrNull(width / 2, height / 2, dark, palette)
            }
            val success = if (bitmap == null) {
                false
            } else {
                try {
                    withContext(Dispatchers.IO) {
                        val id = setWallpaper(app, bitmap)
                        if (id > 0) {
                            // Lets the dock and the Search pill show the real blurred material.
                            OrchardWallpapers.recordStaticWallpaper(app, id, palette, dark, bitmap.width, bitmap.height)
                        }
                        id > 0
                    }
                } finally {
                    bitmap.recycle()
                }
            }
            if (success) {
                WallpaperMaterial.refresh()
            } else {
                Toast.makeText(app, R.string.ios_wallpaper_set_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Sets [bitmap] on both the Home and Lock Screen. Returns the new wallpaper's id, or 0 on
     * failure. Blocking: call off the main thread.
     */
    private fun setWallpaper(context: Context, bitmap: Bitmap): Int = runCatching {
        val manager = WallpaperManager.getInstance(context)
        val id = manager.setBitmap(
            bitmap,
            null,
            true,
            WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK,
        )
        if (id == 0) {
            0
        } else {
            // Read it back: this is what identifies "our" wallpaper later.
            runCatching { manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM) }
                .getOrDefault(id)
                .takeIf { it > 0 } ?: id
        }
    }.onFailure { Log.e(TAG, "Could not set the wallpaper", it) }
        .getOrDefault(0)

    /**
     * The display's real size, in portrait. Large screens rotate, so they get a square that
     * covers both orientations.
     */
    private fun wallpaperSize(activity: Activity): Pair<Int, Int> {
        val (w, h) = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = activity.windowManager.maximumWindowMetrics.bounds
                bounds.width() to bounds.height()
            } else {
                val size = Point()
                @Suppress("DEPRECATION")
                activity.windowManager.defaultDisplay.getRealSize(size)
                size.x to size.y
            }
        }.getOrNull()?.takeIf { it.first > 0 && it.second > 0 }
            ?: activity.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        val shortSide = min(w, h)
        val longSide = max(w, h)
        return if (activity.resources.configuration.smallestScreenWidthDp >= 600) {
            longSide to longSide
        } else {
            shortSide to longSide
        }
    }

    private fun renderOrNull(width: Int, height: Int, dark: Boolean, palette: OrchardPalette): Bitmap? = try {
        render(width.coerceAtLeast(1), height.coerceAtLeast(1), dark, palette)
    } catch (e: OutOfMemoryError) {
        Log.w(TAG, "Not enough memory for a ${width}x$height wallpaper", e)
        null
    } catch (e: Exception) {
        Log.e(TAG, "Could not render the wallpaper", e)
        null
    }

    /**
     * Draws a static wallpaper of the given size: the resting frame of the live wallpaper (no
     * parallax shift). Call off the main thread; recycle when done.
     */
    fun render(
        width: Int,
        height: Int,
        dark: Boolean,
        palette: OrchardPalette = OrchardPalette.BLUE_PURPLE,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        OrchardWallpaperRenderer().draw(Canvas(bitmap), width, height, palette.scene(dark))
        return bitmap
    }
}
