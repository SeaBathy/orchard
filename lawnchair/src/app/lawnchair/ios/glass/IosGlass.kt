package app.lawnchair.ios.glass

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.annotation.ColorInt
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import app.lawnchair.preferences.PreferenceManager
import kotlin.math.min

/**
 * # Orchard "Liquid Glass" (reference look)
 *
 * One API for every glass surface in the launcher. Glass is much more transparent than the reference design
 * frosted material: a light blur of what is behind (where it is known), very little, backdrop
 * adaptive tint (lighter over light content, darker over dark content), a bright ~1dp specular
 * rim strongest at the top-left and bottom-right corners plus a faint inner glow, lensing of the
 * backdrop at the rim (Android 13+, AGSL) and, on the home screen, highlights that turn a few
 * degrees with device tilt.
 *
 * The whole look is behind one preference ([isEnabled], Settings > Home Screen & App Library >
 * Liquid Glass, default on). Off brings back the reference frosted look: callers keep their old code
 * path for that case (or use [GlassStyle.frosted] / [background]).
 *
 * ## Views
 * ```
 * view.background = GlassDrawable(context, cornerRadiusPx, GlassStyle.PANEL)
 * // capsule button with a ripple, over a dark dimmed backdrop:
 * val glass = GlassDrawable(context, IosGlass.CAPSULE, GlassStyle.REGULAR).apply { backdropLuma = 0.2f }
 * button.background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), glass, null)
 * // rim only, over content that draws its own background (e.g. a widget):
 * hostView.foreground = GlassDrawable(context, radius, GlassStyle.PANEL).apply { drawFill = false }
 * // one call that honours the preference (glass, or the reference frosted fill):
 * view.background = IosGlass.background(context, radius, GlassStyle.MENU)
 * ```
 * [GlassDrawable] options: `backdropHost` (constructor: sample the wallpaper behind that view and
 * refract it — home screen surfaces only), [GlassDrawable.backdropLuma] (tell it how bright the
 * backdrop is, e.g. 0.2 over a dimmed + blurred home screen), [GlassDrawable.darkOverride],
 * [GlassDrawable.tintOverride], [GlassDrawable.surfaceAlpha], [GlassDrawable.tintBoost],
 * [GlassDrawable.drawFill] / [GlassDrawable.drawHighlights], [GlassDrawable.tiltEnabled].
 *
 * For custom drawing (several shapes per view, animated paths) use [GlassRenderer] directly:
 * [GlassRenderer.drawBackdrop], [GlassRenderer.drawTint], [GlassRenderer.drawHighlights] (rounded
 * rect or any Path).
 *
 * ## Compose
 * ```
 * Box(Modifier.liquidGlass(RoundedCornerShape(24.dp), GlassStyle.PANEL, backdropLuma = 0.2f))
 * ```
 * [liquidGlass] draws behind the content, honours the preference (frosted fill when off), follows
 * the system appearance (or `dark = true/false`) and accepts any [androidx.compose.ui.graphics.Shape].
 *
 * ## Styles ([GlassStyle])
 *  - [GlassStyle.CLEAR]: most transparent; dock, folder icons.
 *  - [GlassStyle.REGULAR]: controls; Search pill, buttons, badges, search fields.
 *  - [GlassStyle.PANEL]: large panels over a dimmed backdrop; open folder, Today / notification
 *    cards, App Library tiles, Control Center modules. White content.
 *  - [GlassStyle.MENU]: text-heavy surfaces; context menus, alerts, sheets.
 *
 * ## Overlays (Control Center, Spotlight, Notification Center, lock screen)
 * Keep blurring the home screen behind you through [app.lawnchair.ios.HomeBlur]; the glass on top
 * then needs no backdrop sample: use PANEL / MENU with `backdropLuma` around 0.2 - 0.3 (the dim of
 * your scrim) so the tint and the dark edge match. Dialog windows: [styleDialogWindow] adds a
 * real cross-window blur behind the card on Android 12+ when the device allows it. A view whose
 * content is a picture of its own backdrop can get the lens with [createLensEffect].
 *
 * ## Performance
 * Shaders are compiled once (one shared AGSL program), drawing allocates nothing, surfaces only
 * redraw when their state changes, the wallpaper material moves, or (tilt-enabled home screen
 * surfaces only) the device tilts while the home screen is visible and Battery Saver is off.
 */
object IosGlass {

    /** Corner radius meaning "half the smaller side": a capsule (or a circle). */
    const val CAPSULE = Float.MAX_VALUE

    /** Assumed backdrop brightness when nothing better is known: a dimmed / blurred screen. */
    const val DEFAULT_BACKDROP_LUMA = 0.3f

    /** Label colour on light glass (content over light backdrops). */
    @ColorInt
    const val LABEL_ON_LIGHT = 0xE01C1C1E.toInt()

    /** Label colour on dark glass. */
    @ColorInt
    const val LABEL_ON_DARK = 0xFFFFFFFF.toInt()

    /** Whether the Liquid Glass look is on (preference, default on). Main thread. */
    @JvmStatic
    fun isEnabled(context: Context): Boolean = runCatching {
        PreferenceManager.getInstance(context).iosLiquidGlass.get()
    }.getOrDefault(true)

    /** Whether [context] is in the dark appearance. */
    @JvmStatic
    fun isDark(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /** Whether lensing (refraction at the rim) is supported: AGSL, Android 13+. */
    @JvmStatic
    fun isLensSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && GlassLens.isAvailable

    /** Whether content on glass over a backdrop of [luma] should be dark (else white). */
    @JvmStatic
    fun prefersDarkContent(luma: Float): Boolean = !luma.isNaN() && luma > DARK_CONTENT_LUMA

    private const val DARK_CONTENT_LUMA = 0.6f

    /**
     * Brightness (0..1) of the current home screen wallpaper, from its colours (any wallpaper,
     * user photos included). A binder call: not for the draw path.
     */
    @JvmStatic
    fun wallpaperLuma(context: Context): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return DEFAULT_BACKDROP_LUMA
        val colors = runCatching {
            WallpaperManager.getInstance(context).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
        }.getOrNull() ?: return DEFAULT_BACKDROP_LUMA
        val hints = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) colors.colorHints else 0
        if (hints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0) return LIGHT_WALLPAPER_LUMA
        val primary = colors.primaryColor.toArgb()
        val luma = (0.299f * Color.red(primary) + 0.587f * Color.green(primary) + 0.114f * Color.blue(primary)) / 255f
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            hints and WallpaperColors.HINT_SUPPORTS_DARK_THEME != 0
        ) {
            min(luma, DARK_WALLPAPER_MAX_LUMA)
        } else {
            luma
        }
    }

    private const val LIGHT_WALLPAPER_LUMA = 0.78f
    private const val DARK_WALLPAPER_MAX_LUMA = 0.3f

    /** A [GlassDrawable]; see the class for the options. */
    @JvmStatic
    @JvmOverloads
    fun drawable(
        context: Context,
        cornerRadius: Float,
        style: GlassStyle = GlassStyle.REGULAR,
        backdropHost: View? = null,
    ): GlassDrawable = GlassDrawable(context, cornerRadius, style, backdropHost)

    /**
     * A background honouring the preference: glass ([GlassDrawable], with [backdropLuma] if
     * given) when Liquid Glass is on, else the style's reference frosted fill.
     */
    @JvmStatic
    @JvmOverloads
    fun background(
        context: Context,
        cornerRadius: Float,
        style: GlassStyle,
        backdropLuma: Float = Float.NaN,
        darkOverride: Boolean? = null,
    ): Drawable {
        if (isEnabled(context)) {
            return GlassDrawable(context, cornerRadius, style).apply {
                this.backdropLuma = backdropLuma
                this.darkOverride = darkOverride
            }
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            this.cornerRadius = if (cornerRadius == CAPSULE) FROSTED_CAPSULE_RADIUS else cornerRadius
            setColor(style.frosted(darkOverride ?: isDark(context)))
        }
    }

    /** GradientDrawable clamps its radius to half the smaller side: a capsule. */
    private const val FROSTED_CAPSULE_RADIUS = 10_000f

    /** Whether windows can blur what is behind them right now (Android 12+, device setting). */
    @JvmStatic
    fun canBlurBehindWindows(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return runCatching {
            context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled == true
        }.getOrDefault(false)
    }

    /**
     * Makes [background] the window background of a dialog [window] and, on Android 12+ with
     * cross-window blur available, blurs what is behind the card by [blurRadiusPx] (the blur takes
     * the drawable's rounded outline). Returns whether the blur is on; without it, make the glass
     * more opaque (e.g. [GlassDrawable.tintBoost]) so text stays readable.
     */
    @JvmStatic
    @MainThread
    fun styleDialogWindow(window: Window, background: GlassDrawable, blurRadiusPx: Int): Boolean {
        window.setBackgroundDrawable(background)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !canBlurBehindWindows(window.context)) return false
        return runCatching { window.setBackgroundBlurRadius(blurRadiusPx) }.isSuccess
    }

    /**
     * Android 13+: a [RenderEffect] for a view whose own content is the backdrop: blurs it lightly
     * ([blurRadius] px) and bends it at the rim of the rounded rect ([left]..[bottom], view px).
     * Allocates: cache it per size. Null if the shader is unavailable.
     */
    @JvmStatic
    @MainThread
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun createLensEffect(
        context: Context,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        cornerRadius: Float,
        style: GlassStyle = GlassStyle.REGULAR,
        blurRadius: Float = 0f,
    ): RenderEffect? {
        val density = context.resources.displayMetrics.density
        val r = cornerRadius.coerceIn(0f, min(right - left, bottom - top) / 2f)
        val lensWidth = min(style.lensWidthDp * density, r * 0.95f)
        return GlassLens.createEffect(
            left,
            top,
            right,
            bottom,
            r,
            lensWidth,
            style.refractionDp * density,
            0.12f,
            blurRadius,
        )
    }
}
