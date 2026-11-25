package app.lawnchair.ios.wallpaper

import android.app.Activity
import android.app.WallpaperColors
import android.app.WallpaperInfo
import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.annotation.WorkerThread
import java.util.concurrent.CopyOnWriteArraySet

/**
 * State shared by Orchard's wallpapers: the chosen palette, which of our wallpapers (if any) is
 * currently on the Home Screen, and helpers to apply the live one.
 *
 * Stored in its own preferences file, read by the live wallpaper service and the launcher (same
 * process).
 */
object OrchardWallpapers {

    private const val TAG = "OrchardWallpapers"

    private const val PREFS_NAME = "orchard_wallpaper"
    private const val KEY_PALETTE = "palette"
    private const val KEY_STATIC_ID = "static_id"
    private const val KEY_STATIC_PALETTE = "static_palette"
    private const val KEY_STATIC_DARK = "static_dark"
    private const val KEY_STATIC_WIDTH = "static_width"
    private const val KEY_STATIC_HEIGHT = "static_height"

    /** Which of Orchard's wallpapers is shown on the Home Screen. */
    enum class Source { NONE, LIVE, STATIC }

    /** The static (bitmap) wallpaper we set as a fallback: what was rendered, at which size. */
    class StaticInfo(
        val id: Int,
        val palette: OrchardPalette,
        val dark: Boolean,
        val width: Int,
        val height: Int,
    )

    /** Called on the main thread when the palette or our static wallpaper changes. */
    fun interface Listener {
        fun onOrchardWallpaperChanged()
    }

    private val listeners = CopyOnWriteArraySet<Listener>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val colorsCache = HashMap<OrchardScene, Any>()

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    private fun notifyChanged() {
        mainHandler.post { listeners.forEach { it.onOrchardWallpaperChanged() } }
    }

    // ---------------------------------------------------------------------------------------------
    // Preferences
    // ---------------------------------------------------------------------------------------------

    /** Null while the user is locked (credential encrypted storage not available yet). */
    private fun prefs(context: Context): SharedPreferences? = runCatching {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }.getOrNull()

    /**
     * The chosen palette. If none was chosen yet (e.g. the live wallpaper was picked from the
     * system picker directly), one is picked by the time of day and remembered, so the wallpaper
     * and the blurred dock always agree.
     */
    @JvmStatic
    fun palette(context: Context): OrchardPalette {
        val prefs = prefs(context) ?: return OrchardPalette.forTimeOfDay()
        OrchardPalette.fromId(prefs.getString(KEY_PALETTE, null))?.let { return it }
        val picked = OrchardPalette.forTimeOfDay()
        prefs.edit().putString(KEY_PALETTE, picked.id).apply()
        return picked
    }

    /** Changes the palette; a running live wallpaper switches to it right away. */
    @JvmStatic
    fun setPalette(context: Context, palette: OrchardPalette) {
        prefs(context)?.edit()?.putString(KEY_PALETTE, palette.id)?.apply()
        notifyChanged()
    }

    /** The scene the live wallpaper shows now: chosen palette in the system appearance. */
    @JvmStatic
    fun liveScene(context: Context): OrchardScene = palette(context).scene(isSystemDark(context))

    fun staticInfo(context: Context): StaticInfo? {
        val prefs = prefs(context) ?: return null
        val id = prefs.getInt(KEY_STATIC_ID, 0)
        if (id <= 0) return null
        val palette = OrchardPalette.fromId(prefs.getString(KEY_STATIC_PALETTE, null)) ?: return null
        val width = prefs.getInt(KEY_STATIC_WIDTH, 0)
        val height = prefs.getInt(KEY_STATIC_HEIGHT, 0)
        if (width <= 0 || height <= 0) return null
        return StaticInfo(id, palette, prefs.getBoolean(KEY_STATIC_DARK, false), width, height)
    }

    /** Remembers the static wallpaper we just set (its id identifies it later). */
    fun recordStaticWallpaper(
        context: Context,
        id: Int,
        palette: OrchardPalette,
        dark: Boolean,
        width: Int,
        height: Int,
    ) {
        prefs(context)?.edit()
            ?.putInt(KEY_STATIC_ID, id)
            ?.putString(KEY_STATIC_PALETTE, palette.id)
            ?.putBoolean(KEY_STATIC_DARK, dark)
            ?.putInt(KEY_STATIC_WIDTH, width)
            ?.putInt(KEY_STATIC_HEIGHT, height)
            ?.apply()
        notifyChanged()
    }

    // ---------------------------------------------------------------------------------------------
    // Current wallpaper
    // ---------------------------------------------------------------------------------------------

    @JvmStatic
    fun serviceComponent(context: Context): ComponentName =
        ComponentName(context, OrchardWallpaperService::class.java)

    private fun isOurService(context: Context, info: WallpaperInfo): Boolean =
        info.packageName == context.packageName &&
            info.serviceName == OrchardWallpaperService::class.java.name

    /** True if our live wallpaper is the current Home Screen wallpaper. Binder call. */
    @JvmStatic
    fun isLiveWallpaperActive(context: Context): Boolean {
        val info = runCatching { WallpaperManager.getInstance(context).wallpaperInfo }.getOrNull()
        return info != null && isOurService(context, info)
    }

    /** Which of our wallpapers is on the Home Screen. Binder calls: call off the main thread. */
    @WorkerThread
    fun currentSource(context: Context): Source {
        val manager = runCatching { WallpaperManager.getInstance(context) }.getOrNull() ?: return Source.NONE
        val info = runCatching { manager.wallpaperInfo }.getOrNull()
        if (info != null) return if (isOurService(context, info)) Source.LIVE else Source.NONE
        val static = staticInfo(context) ?: return Source.NONE
        val id = runCatching { manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM) }.getOrDefault(-1)
        return if (id > 0 && id == static.id) Source.STATIC else Source.NONE
    }

    /** The system Light / Dark Mode (not a launcher theme override). */
    @JvmStatic
    fun isSystemDark(context: Context): Boolean {
        val mask = Configuration.UI_MODE_NIGHT_MASK
        return when (Resources.getSystem().configuration.uiMode and mask) {
            Configuration.UI_MODE_NIGHT_YES -> true
            Configuration.UI_MODE_NIGHT_NO -> false
            else -> (context.resources.configuration.uiMode and mask) == Configuration.UI_MODE_NIGHT_YES
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Applying the live wallpaper
    // ---------------------------------------------------------------------------------------------

    /**
     * Opens the system's live wallpaper preview for "Orchard Dynamic"; the user confirms there.
     * Returns false if the device has no live wallpaper support or no picker for it.
     */
    @MainThread
    fun launchLivePicker(activity: Activity): Boolean {
        val pm = activity.packageManager
        if (!pm.hasSystemFeature(PackageManager.FEATURE_LIVE_WALLPAPER)) return false
        val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, serviceComponent(activity))
        // No resolveActivity() pre-check: package visibility could hide the system picker.
        return try {
            activity.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No live wallpaper picker", e)
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "Live wallpaper picker not allowed", e)
            false
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Wallpaper colours (system theming, status bar tone)
    // ---------------------------------------------------------------------------------------------

    /**
     * Colours of [scene] as the system would extract them from a static image of it, including
     * the "supports dark text / dark theme" hints.
     */
    @RequiresApi(Build.VERSION_CODES.O_MR1)
    fun colorsFor(scene: OrchardScene): WallpaperColors {
        synchronized(colorsCache) {
            (colorsCache[scene] as? WallpaperColors)?.let { return it }
        }
        val bitmap = Bitmap.createBitmap(COLORS_SAMPLE_WIDTH, COLORS_SAMPLE_HEIGHT, Bitmap.Config.ARGB_8888)
        val colors = try {
            OrchardWallpaperRenderer().draw(Canvas(bitmap), bitmap.width, bitmap.height, scene)
            WallpaperColors.fromBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
        synchronized(colorsCache) { colorsCache[scene] = colors }
        return colors
    }

    private const val COLORS_SAMPLE_WIDTH = 54
    private const val COLORS_SAMPLE_HEIGHT = 117
}
