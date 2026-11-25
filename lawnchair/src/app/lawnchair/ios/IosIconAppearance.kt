package app.lawnchair.ios

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import app.lawnchair.icons.ExtendedBitmapDrawable
import app.lawnchair.icons.isThemedIconsEnabled
import app.lawnchair.icons.shouldWrapAdaptive
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.icons.BitmapInfo
import com.android.launcher3.util.MainThreadInitializedObject
import com.android.launcher3.util.SafeCloseable
import kotlin.math.roundToInt

/**
 * The reference design / the reference design "Customize" icon appearance of the home screen: Light, Dark, Automatic
 * (follows the system dark mode, the default), Tinted (one hue, picked with a hue and a brightness
 * slider) and the reference design's Clear (frosted glass tiles with light glyphs).
 *
 * Everything is baked into the cached icon bitmaps, once per icon, when the icon cache loads it:
 * - Orchard's own icons ([IosIconTheme]) use their artwork: the light or the dark variant
 *   (drawable-night, forced through [resources] whatever the system mode is), and for Tinted and
 *   Clear the glyph is derived from the dark variant (its lit parts, see [IosIconBaker]).
 * - Other apps ([apply], called by app.lawnchair.icons.LawnchairIconProvider): Dark puts the
 *   foreground on a dark tile (or darkens full bleed icons); Tinted and Clear use the adaptive
 *   icon's monochrome layer when there is one, else derive the glyph from what the foreground adds
 *   to the background (or from the contrast with the tile colour for full bleed / legacy icons).
 * - The live clock and the calendar follow too (IosClockIcon, IosCalendarIcon).
 *
 * The resolved appearance ([Look.stateKey]) is part of the launcher's global icon state
 * (LawnchairIconProvider.getSystemIconState): changing it, or the system dark mode while it is
 * Automatic, clears and rebuilds the icon cache and rebinds the icons without restarting.
 *
 * Material You themed icons, when turned on, take priority: the appearance is then Light.
 */
class IosIconAppearance private constructor(private val context: Context) : SafeCloseable {

    /** The appearance chosen in the settings (pref [PreferenceManager.iosIconAppearance]). */
    enum class Mode(val key: String) {
        LIGHT("light"),
        DARK("dark"),
        AUTOMATIC("auto"),
        TINTED("tinted"),
        CLEAR("clear"),
        ;

        companion object {
            @JvmStatic
            fun fromKey(key: String?): Mode = entries.firstOrNull { it.key == key } ?: AUTOMATIC
        }
    }

    /** What icons are actually rendered with ([Mode.AUTOMATIC] resolved to light or dark). */
    enum class Style { LIGHT, DARK, TINTED, CLEAR }

    /**
     * A resolved appearance. The tint is quantized (whole degrees, percent brightness) so that
     * the rendering always matches [stateKey].
     *
     * @param night the system dark mode, which picks the light or dark Clear glass.
     */
    class Look(val style: Style, rawHue: Float, rawBrightness: Float, val night: Boolean) {
        val hue: Float = (((rawHue.roundToInt() % 360) + 360) % 360).toFloat()
        val brightness: Float = (rawBrightness.coerceIn(0f, 1f) * 100f).roundToInt() / 100f

        /** Whether third-party icons are restyled at all. */
        val transformsIcons: Boolean get() = style != Style.LIGHT

        /** Whether Orchard's icons start from their dark (drawable-night) artwork. */
        val usesDarkArtwork: Boolean get() = style != Style.LIGHT

        /** Whether the icons are reduced to a glyph (Tinted / Clear). */
        val needsGlyph: Boolean get() = style == Style.TINTED || style == Style.CLEAR

        /** Clear in dark mode: smoky dark glass instead of the light one. */
        val darkGlass: Boolean get() = style == Style.CLEAR && night

        /** Tinted: the glyph colour. */
        @ColorInt
        val tintColor: Int = IosIconAppearance.tintColor(hue, brightness)

        /** Tinted: the dark tile gradient, with a hint of the hue. */
        @ColorInt
        val tileTopColor: Int = ColorUtils.blendARGB(
            Color.rgb(0x2C, 0x2C, 0x2E),
            Color.HSVToColor(floatArrayOf(hue, 0.65f, 0.36f)),
            0.45f,
        )

        @ColorInt
        val tileBottomColor: Int = ColorUtils.blendARGB(
            Color.rgb(0x0A, 0x0A, 0x0B),
            Color.HSVToColor(floatArrayOf(hue, 0.7f, 0.16f)),
            0.5f,
        )

        val stateKey: String = when (style) {
            Style.LIGHT -> "light"
            Style.DARK -> "dark"
            Style.TINTED -> "tinted-${hue.roundToInt()}-${(brightness * 100f).roundToInt()}"
            Style.CLEAR -> if (night) "clear-dark" else "clear-light"
        }

        override fun equals(other: Any?): Boolean = other is Look && other.stateKey == stateKey

        override fun hashCode(): Int = stateKey.hashCode()

        override fun toString(): String = "Look($stateKey)"
    }

    private val prefs = PreferenceManager.getInstance(context)

    private val resourcesLock = Any()
    private var resourcesBase: Configuration? = null
    private var lightResources: Resources? = null
    private var darkResources: Resources? = null

    /** The appearance icons are rendered with right now. Cheap; any thread. */
    fun current(): Look {
        val night = isNight(context.resources.configuration)
        if (context.isThemedIconsEnabled()) {
            return Look(Style.LIGHT, DEFAULT_HUE, DEFAULT_BRIGHTNESS, night)
        }
        val style = when (Mode.fromKey(prefs.iosIconAppearance.get())) {
            Mode.LIGHT -> Style.LIGHT
            Mode.DARK -> Style.DARK
            Mode.AUTOMATIC -> if (night) Style.DARK else Style.LIGHT
            Mode.TINTED -> Style.TINTED
            Mode.CLEAR -> Style.CLEAR
        }
        return Look(style, prefs.iosIconTintHue.get(), prefs.iosIconTintBrightness.get(), night)
    }

    /**
     * Part of the launcher's global icon state ([com.android.launcher3.icons.IconProvider.getSystemIconState]):
     * any change clears and rebuilds the icon cache.
     */
    val systemState: String
        get() = "look:${current().stateKey}:$RENDER_VERSION"

    /**
     * The app's resources with the light ([night] false) or dark (true) configuration whatever the
     * system mode is, to load Orchard's light or drawable-night artwork. Cached.
     */
    fun resources(night: Boolean): Resources {
        val base = context.resources.configuration
        synchronized(resourcesLock) {
            val cached = resourcesBase
            if (cached == null || (cached.diff(base) and ActivityInfo.CONFIG_UI_MODE.inv()) != 0) {
                resourcesBase = Configuration(base)
                lightResources = null
                darkResources = null
            }
            (if (night) darkResources else lightResources)?.let { return it }
            val config = Configuration(base)
            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            val res = context.createConfigurationContext(config).resources
            if (night) darkResources = res else lightResources = res
            return res
        }
    }

    /**
     * Restyles an icon that is not one of Orchard's own: an app's icon, or an icon pack / custom
     * icon ([fromIconPack], whose shape is kept). Returns [icon] itself for the Light appearance.
     * The actual work happens when the icon cache draws the result (once per icon).
     *
     * @param monochrome the app's monochrome icon layer (adaptive layer coordinates), if any.
     */
    fun apply(icon: Drawable, look: Look, fromIconPack: Boolean, monochrome: Drawable?): Drawable {
        // Extenders (dynamic clocks, Material You themed icons) render themselves.
        if (!look.transformsIcons || icon is BitmapInfo.Extender) return icon
        return try {
            when {
                icon is AdaptiveIconDrawable -> IosIconBaker.bakedIcon(
                    context,
                    IconLayers(icon.background, icon.foreground, monochrome, GlyphSource.ADAPTIVE),
                    look,
                )

                // Icon pack icons keep their own shape, and so do legacy icons while the
                // launcher does not wrap them in a tile.
                fromIconPack || (icon as? ExtendedBitmapDrawable)?.isFromIconPack == true ||
                    !shouldWrapAdaptive(context) -> IosIconBaker.silhouette(context, icon, look, fromIconPack)

                else -> IosIconBaker.bakedIcon(context, IconLayers(null, icon, null, GlyphSource.LEGACY), look)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to apply the icon appearance", e)
            icon
        }
    }

    override fun close() {}

    companion object {
        private const val TAG = "IosIconAppearance"

        /** Default tint: a warm gold. */
        const val DEFAULT_HUE = 35f
        const val DEFAULT_BRIGHTNESS = 0.8f

        /** Bump when the derived artwork changes, so that cached icons are re-rendered. */
        private const val RENDER_VERSION = 1

        @JvmField
        val INSTANCE = MainThreadInitializedObject(::IosIconAppearance)

        /**
         * The Tinted glyph colour for a [hue] (degrees) and [brightness] (0..1): from a muted,
         * dim tone at 0 to a vivid, bright one at 1.
         */
        @JvmStatic
        @ColorInt
        fun tintColor(hue: Float, brightness: Float): Int {
            val b = brightness.coerceIn(0f, 1f)
            return Color.HSVToColor(floatArrayOf(((hue % 360f) + 360f) % 360f, 0.18f + 0.66f * b, 0.6f + 0.4f * b))
        }

        /**
         * A preview of Orchard's Messages icon with the given appearance, for the settings
         * (drawn at any size; Tinted / Clear are baked on first draw).
         */
        fun previewIcon(context: Context, style: Style, hue: Float, brightness: Float, night: Boolean): Drawable? =
            IosIconTheme.INSTANCE.get(context).renderIcon(
                IosIconTheme.Icon.MESSAGES,
                context.resources.displayMetrics.densityDpi,
                Look(style, hue, brightness, night),
                live = false,
            )

        internal fun isNight(config: Configuration): Boolean =
            (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
}
