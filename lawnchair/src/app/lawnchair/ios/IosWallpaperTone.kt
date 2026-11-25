package app.lawnchair.ios

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.os.Build

/**
 * The reference design keeps home screen labels white on every wallpaper, but switches the status bar (and
 * vibrancy materials like the Search pill) to dark on light wallpapers. Labels are forced
 * light in this launcher, so the theme's "dark workspace text" flag can't be used for that;
 * read the wallpaper's own hint instead.
 */
object IosWallpaperTone {

    fun isLight(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val colors = runCatching {
            WallpaperManager.getInstance(context).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
        }.getOrNull() ?: return false
        return colors.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0
    }
}
