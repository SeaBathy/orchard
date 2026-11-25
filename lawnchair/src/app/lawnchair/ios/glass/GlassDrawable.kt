package app.lawnchair.ios.glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import app.lawnchair.ios.wallpaper.WallpaperMaterial
import app.lawnchair.ios.wallpaper.WallpaperMaterialPainter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A Liquid Glass rounded rect (or capsule) for Views: use it as a background (or foreground,
 * with [drawFill] off for a rim only). See [IosGlass] for the overview.
 *
 * With a [backdropHost], the glass shows the lightly blurred wallpaper behind that view (only
 * with one of Orchard's wallpapers, see [WallpaperMaterial]), bent at the rim on Android 13+, and
 * its tint adapts to that wallpaper's brightness; it then redraws by itself when the wallpaper
 * material changes. Bounds are in the host's coordinates (as for any background, or inside an
 * InsetDrawable).
 *
 * Live tilt ([tiltEnabled]) and wallpaper tracking are only active while the drawable is visible,
 * which a View reports through [setVisible] for its background / foreground: use those two only
 * on drawables a View owns as background or foreground.
 *
 * @param cornerRadius corner radius in px; [IosGlass.CAPSULE] for a capsule / circle.
 */
open class GlassDrawable @JvmOverloads constructor(
    context: Context,
    cornerRadius: Float,
    style: GlassStyle = GlassStyle.REGULAR,
    private val backdropHost: View? = null,
) : Drawable(), GlassTilt.Listener, WallpaperMaterial.Listener {

    private val appContext: Context = context.applicationContext ?: context

    /** The (themed) context the drawable was made for: its configuration decides dark mode. */
    private val themeContext: Context = context
    private val renderer = GlassRenderer(context).also { it.style = style }
    private val painter: WallpaperMaterialPainter? =
        backdropHost?.let { WallpaperMaterialPainter(it).apply { glassSample = true } }
    private val rect = RectF()
    private var drawableAlpha = 255

    /** Brightness of a non-Orchard wallpaper behind a sampling surface (read once). */
    private val fallbackLuma: Float = if (backdropHost != null) IosGlass.wallpaperLuma(context) else Float.NaN

    private var tiltRegistered = false
    private var materialRegistered = false

    /** Corner radius in px, clamped to half the smaller side ([IosGlass.CAPSULE] = capsule). */
    var cornerRadius: Float = cornerRadius
        set(value) {
            if (field == value) return
            field = value
            invalidateSelf()
        }

    /** Corners at least this fraction of the smaller side (0 = [cornerRadius] as is). */
    var minCornerFraction: Float = 0f
        set(value) {
            field = value
            invalidateSelf()
        }

    var style: GlassStyle
        get() = renderer.style
        set(value) {
            if (renderer.style === value) return
            renderer.style = value
            invalidateSelf()
        }

    /** Force the light (false) or dark (true) appearance; null follows the system. */
    var darkOverride: Boolean? = null
        set(value) {
            field = value
            invalidateSelf()
        }

    /**
     * Brightness (0..1) of what is behind, when the caller knows it (e.g. 0.2 over a dimmed
     * backdrop). NaN (default): sampled from the wallpaper for a [backdropHost], else
     * [IosGlass.DEFAULT_BACKDROP_LUMA].
     */
    var backdropLuma: Float = Float.NaN
        set(value) {
            field = value
            invalidateSelf()
        }

    /** A custom tint colour (its alpha is replaced by [CUSTOM_TINT_ALPHA]); null = the style's. */
    var tintOverride: Int? = null
        set(value) {
            field = value
            invalidateSelf()
        }

    /** Overall opacity of the glass (0..1), on top of [setAlpha]. */
    var surfaceAlpha: Float = 1f
        set(value) {
            field = value
            invalidateSelf()
        }

    /** Moves the tint toward opaque: 0 = the style's tint, 1 = solid. */
    var tintBoost: Float = 0f
        set(value) {
            field = value
            invalidateSelf()
        }

    /** Draw the backdrop sample and tint; off for a rim-only overlay (e.g. a foreground). */
    var drawFill: Boolean = true
        set(value) {
            field = value
            invalidateSelf()
        }

    /** Draw the rim / glow. */
    var drawHighlights: Boolean = true
        set(value) {
            field = value
            invalidateSelf()
        }

    /** Alpha of the outline (shadow) this drawable reports; 0 = no shadow. */
    var outlineAlpha: Float = 0f

    /** The rim follows device tilt while visible ([GlassTilt]); home screen surfaces only. */
    var tiltEnabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) unregisterTilt()
            invalidateSelf()
        }

    /**
     * Maps the dock transparency preference onto the glass: at its default the glass is drawn as
     * designed, lower values fade it out (0 = invisible), higher ones strengthen the tint up to
     * solid at 100.
     */
    fun applyOpacityPreference(percent: Int, defaultPercent: Int) {
        val def = defaultPercent.coerceIn(1, 99)
        val p = percent.coerceIn(0, 100)
        surfaceAlpha = (p / def.toFloat()).coerceIn(0f, 1f)
        tintBoost = if (p > def) (p - def) / (100f - def) else 0f
    }

    /** The radius actually drawn for the current bounds. */
    fun resolvedCornerRadius(): Float {
        val minSide = min(bounds.width(), bounds.height()).toFloat()
        return max(cornerRadius, minSide * minCornerFraction).coerceIn(0f, minSide / 2f)
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        ensureRegistrations()
        rect.set(bounds)
        val radius = resolvedCornerRadius()
        val alpha = drawableAlpha / 255f * surfaceAlpha.coerceIn(0f, 1f)
        if (alpha <= 0f) return
        val dark = darkOverride ?: IosGlass.isDark(themeContext)
        renderer.dark = dark

        var luma = backdropLuma
        var sampled = false
        if (drawFill && painter != null) {
            sampled = renderer.drawBackdrop(canvas, rect, radius, alpha, painter)
            if (luma.isNaN() && sampled) luma = painter.sampleLuma(rect).takeIf { it >= 0f } ?: Float.NaN
        }
        if (luma.isNaN()) luma = if (painter != null) fallbackLuma else IosGlass.DEFAULT_BACKDROP_LUMA

        if (drawFill) {
            var tint = tintOverride?.let { ColorUtils.setAlphaComponent(it, CUSTOM_TINT_ALPHA) }
                ?: renderer.style.tint(dark, luma)
            if (painter != null && !sampled) tint = scaleAlpha(tint, GlassRenderer.NO_BACKDROP_TINT_SCALE)
            if (tintBoost > 0f) {
                val base = Color.alpha(tint) / 255f
                tint = ColorUtils.setAlphaComponent(tint, ((base + (1f - base) * tintBoost) * 255f).roundToInt())
            }
            renderer.drawTint(canvas, rect, radius, tint, alpha)
        }
        if (drawHighlights) {
            val tilt = if (tiltEnabled) GlassTilt.offsetDegrees else 0f
            renderer.drawHighlights(canvas, rect, radius, alpha, tilt, GlassRenderer.edgeAlphaFor(luma))
        }
    }

    /**
     * Brightness of what is behind the glass right now (wallpaper sample, else the wallpaper's
     * colours, else [backdropLuma] / the default). Cheap; e.g. to pick a label colour.
     */
    fun currentBackdropLuma(): Float {
        if (!backdropLuma.isNaN()) return backdropLuma
        if (painter != null && !bounds.isEmpty) {
            rect.set(bounds)
            val sampled = painter.sampleLuma(rect)
            if (sampled >= 0f) return sampled
        }
        return if (painter != null) fallbackLuma else IosGlass.DEFAULT_BACKDROP_LUMA
    }

    // ---------------------------------------------------------------------------------------------
    // Visibility: tilt and wallpaper tracking
    // ---------------------------------------------------------------------------------------------

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (!visible) {
            unregisterTilt()
            unregisterMaterial()
        }
        // Registration happens on the next draw while visible (an undrawn drawable stays quiet).
        return changed
    }

    private fun ensureRegistrations() {
        if (!isVisible) return
        if (tiltEnabled && !tiltRegistered) {
            tiltRegistered = true
            GlassTilt.addListener(appContext, this)
        }
        if (backdropHost != null && !materialRegistered) {
            materialRegistered = true
            WallpaperMaterial.addListener(appContext, this)
        }
    }

    private fun unregisterTilt() {
        if (!tiltRegistered) return
        tiltRegistered = false
        GlassTilt.removeListener(this)
    }

    private fun unregisterMaterial() {
        if (!materialRegistered) return
        materialRegistered = false
        WallpaperMaterial.removeListener(this)
    }

    override fun onGlassTiltChanged() {
        invalidateSelf()
    }

    override fun onWallpaperMaterialChanged() {
        invalidateSelf()
    }

    // ---------------------------------------------------------------------------------------------
    // Drawable
    // ---------------------------------------------------------------------------------------------

    override fun setAlpha(alpha: Int) {
        if (drawableAlpha == alpha) return
        drawableAlpha = alpha
        invalidateSelf()
    }

    override fun getAlpha(): Int = drawableAlpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        renderer.setColorFilter(colorFilter)
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, resolvedCornerRadius())
        outline.alpha = outlineAlpha
    }

    companion object {
        /** Alpha of a custom [tintOverride] colour. */
        const val CUSTOM_TINT_ALPHA = 0x40

        private fun scaleAlpha(@ColorInt color: Int, factor: Float): Int =
            ColorUtils.setAlphaComponent(color, (Color.alpha(color) * factor).roundToInt().coerceIn(0, 255))
    }
}
