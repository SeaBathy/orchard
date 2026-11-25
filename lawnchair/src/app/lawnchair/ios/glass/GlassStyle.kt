package app.lawnchair.ios.glass

import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils

/**
 * How a Liquid Glass surface is tinted and lit. See [IosGlass] for the overview.
 *
 * The tint follows the backdrop: [lightModeOverDark] / [lightModeOverLight] (and the dark mode
 * pair) are the tints over a dark (luma 0.2) and a light (luma 0.8) backdrop, blended in between,
 * so glass gets a little lighter over light content and darker over dark content.
 *
 * @property rim peak alpha of the specular rim (top-left; the bottom-right one is ~60% of it).
 * @property glow strength of the soft inner glow just inside the rim.
 * @property refractionDp how far content behind is bent at the rim, for surfaces that draw a
 *     wallpaper sample (Android 13+). 0 = no lensing.
 * @property lensWidthDp width of the band along the edge where content bends.
 * @property frostedLight / [frostedDark] the reference frosted fill used when Liquid Glass is off
 *     (see [IosGlass.isEnabled]); handy for adopters that want one code path.
 */
class GlassStyle(
    val name: String,
    @ColorInt val lightModeOverDark: Int,
    @ColorInt val lightModeOverLight: Int,
    @ColorInt val darkModeOverDark: Int,
    @ColorInt val darkModeOverLight: Int,
    val rim: Float,
    val glow: Float,
    val refractionDp: Float = 0f,
    val lensWidthDp: Float = 0f,
    @ColorInt val frostedLight: Int,
    @ColorInt val frostedDark: Int,
) {

    /** The glass tint for the appearance ([dark]) and the [backdropLuma] (0..1) behind it. */
    @ColorInt
    fun tint(dark: Boolean, backdropLuma: Float): Int {
        val luma = if (backdropLuma.isNaN()) IosGlass.DEFAULT_BACKDROP_LUMA else backdropLuma
        val t = smoothstep(0.2f, 0.8f, luma)
        return if (dark) {
            ColorUtils.blendARGB(darkModeOverDark, darkModeOverLight, t)
        } else {
            ColorUtils.blendARGB(lightModeOverDark, lightModeOverLight, t)
        }
    }

    /** The reference frosted fill of this kind of surface (Liquid Glass off). */
    @ColorInt
    fun frosted(dark: Boolean): Int = if (dark) frostedDark else frostedLight

    override fun toString(): String = "GlassStyle($name)"

    companion object {

        /**
         * The most transparent glass: the dock, folder icons, App Library tiles. Over a wallpaper
         * sample it is little more than the bent, lightly blurred wallpaper plus the rim.
         */
        @JvmField
        val CLEAR = GlassStyle(
            name = "clear",
            lightModeOverDark = 0x0FFFFFFF,
            lightModeOverLight = 0x38FFFFFF,
            darkModeOverDark = 0x38000000,
            darkModeOverLight = 0x14000000,
            rim = 0.95f,
            glow = 0.4f,
            refractionDp = 7f,
            lensWidthDp = 18f,
            frostedLight = 0x33FFFFFF,
            frostedDark = 0x591C1C1E,
        )

        /** Controls: the Search pill, buttons, badges, the App Library search field. */
        @JvmField
        val REGULAR = GlassStyle(
            name = "regular",
            lightModeOverDark = 0x1FFFFFFF,
            lightModeOverLight = 0x52FFFFFF,
            darkModeOverDark = 0x4D1C1C1E,
            darkModeOverLight = 0x293A3A3C,
            rim = 0.9f,
            glow = 0.32f,
            refractionDp = 4.5f,
            lensWidthDp = 11f,
            frostedLight = 0x3BFFFFFF,
            frostedDark = 0x4D000000,
        )

        /**
         * Large panels over a dimmed / blurred backdrop: the open folder, Today View cards,
         * notification cards. White content stays readable.
         */
        @JvmField
        val PANEL = GlassStyle(
            name = "panel",
            lightModeOverDark = 0x24FFFFFF,
            lightModeOverLight = 0x42FFFFFF,
            darkModeOverDark = 0x40232326,
            darkModeOverLight = 0x332C2C2E,
            rim = 0.8f,
            glow = 0.26f,
            frostedLight = 0x4DFFFFFF,
            frostedDark = 0x4D1C1C1E,
        )

        /**
         * Text-heavy surfaces: context menus, alerts, sheets. More opaque so black (light mode)
         * or white (dark mode) text stays crisp, still clearly translucent with a rim.
         */
        @JvmField
        val MENU = GlassStyle(
            name = "menu",
            lightModeOverDark = 0xA6F7F7FA.toInt(),
            lightModeOverLight = 0xB8FFFFFF.toInt(),
            darkModeOverDark = 0xA61C1C1E.toInt(),
            darkModeOverLight = 0xB82C2C2E.toInt(),
            rim = 0.7f,
            glow = 0.18f,
            frostedLight = 0xD9FFFFFF.toInt(),
            frostedDark = 0xE62C2C2E.toInt(),
        )

        internal fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
            val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
    }
}
