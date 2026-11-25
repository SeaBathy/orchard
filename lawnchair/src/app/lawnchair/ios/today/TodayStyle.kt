package app.lawnchair.ios.today

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewOutlineProvider
import androidx.annotation.ColorInt
import androidx.annotation.FontRes
import androidx.core.content.res.ResourcesCompat
import app.lawnchair.ios.glass.GlassDrawable
import app.lawnchair.ios.glass.GlassStyle
import app.lawnchair.ios.glass.IosGlass
import com.android.launcher3.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Colors, fonts and drawables of the Today View (always white text on a dimmed backdrop).
 *
 * With Liquid Glass on ([IosGlass]) the cards, the Search field, the pills and the widget menu
 * are glass ([fieldBackground], [cardBackground], [menuBackground], [widgetBackground],
 * [widgetRim]); otherwise the reference translucent fills below.
 */
internal object TodayStyle {

    /** reference widget corner radius (same as the Orchard widgets' card, ios_widget_corner_radius). */
    const val CARD_RADIUS_DP = 22f

    /** Placeholder / unavailable widget cards: a light glass over the blurred backdrop. */
    const val CARD_COLOR = 0x26FFFFFF

    /** The "Search" field and the "Edit" / "Add Widget" pills. */
    const val FIELD_COLOR = 0x33FFFFFF
    const val RIPPLE_LIGHT = 0x33FFFFFF
    const val RIPPLE_DARK = 0x26000000

    val SECONDARY_TEXT = 0xB3FFFFFF.toInt()
    const val TEXT_SHADOW = 0x40000000

    /** Long-press menu: dark material, like the reference context menus over a dark backdrop. */
    val MENU_COLOR = 0xF0303033.toInt()
    const val MENU_SEPARATOR = 0x33FFFFFF
    val DESTRUCTIVE = 0xFFFF453A.toInt()

    /** Widget gallery sheet. */
    val SHEET_COLOR = 0xF71C1C1E.toInt()
    val TINT = 0xFF0A84FF.toInt()

    fun semiBold(context: Context): Typeface = font(context, R.font.inter_semi_bold, "sans-serif-medium")

    fun regular(context: Context): Typeface = font(context, R.font.inter_regular, "sans-serif")

    private fun font(context: Context, @FontRes id: Int, fallback: String): Typeface =
        runCatching { ResourcesCompat.getFont(context, id) }.getOrNull()
            ?: Typeface.create(fallback, Typeface.NORMAL)

    fun roundRect(@ColorInt color: Int, radius: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius
        setColor(color)
    }

    /** Brightness behind the Today View's glass: the blurred wallpaper under a dim. */
    private const val GLASS_BACKDROP_LUMA = 0.22f

    /** Shadow strength under the glass widget menu. */
    private const val GLASS_MENU_SHADOW_ALPHA = 0.3f

    /** The "Search" field and the "Edit" / "Done" / "Add Widget" pills: glass capsules. */
    fun fieldBackground(context: Context, radius: Float): Drawable =
        if (IosGlass.isEnabled(context)) lightGlass(context, IosGlass.CAPSULE) else roundRect(FIELD_COLOR, radius)

    /** Placeholder / status cards. */
    fun cardBackground(context: Context, radius: Float): Drawable =
        if (IosGlass.isEnabled(context)) lightGlass(context, radius) else roundRect(CARD_COLOR, radius)

    /** The widget long-press menu (white text): dark glass. */
    fun menuBackground(context: Context, radius: Float): Drawable {
        if (!IosGlass.isEnabled(context)) return roundRect(MENU_COLOR, radius)
        val glassRadius = context.resources.getDimension(R.dimen.ios_glass_menu_corner_radius)
        return GlassDrawable(context, glassRadius, GlassStyle.MENU).apply {
            darkOverride = true
            backdropLuma = GLASS_BACKDROP_LUMA
            outlineAlpha = GLASS_MENU_SHADOW_ALPHA
        }
    }

    /** Glass platter behind a hosted widget (seen where the widget is transparent); null if off. */
    fun widgetBackground(context: Context, radius: Float): Drawable? =
        if (IosGlass.isEnabled(context)) lightGlass(context, radius) else null

    /** The specular rim over a hosted widget (a foreground: no fill); null if off. */
    fun widgetRim(context: Context, radius: Float): Drawable? =
        if (IosGlass.isEnabled(context)) lightGlass(context, radius).apply { drawFill = false } else null

    private fun lightGlass(context: Context, radius: Float) = GlassDrawable(context, radius, GlassStyle.PANEL).apply {
        // Light glass over the dark backdrop, whatever the system appearance (white text).
        darkOverride = false
        backdropLuma = GLASS_BACKDROP_LUMA
    }

    fun ripple(content: Drawable, @ColorInt rippleColor: Int): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(rippleColor), content, null)

    /** A ripple clipped to the view bounds, without a background of its own. */
    fun boundedRipple(@ColorInt rippleColor: Int): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(rippleColor), null, ColorDrawable(Color.WHITE))

    fun roundedOutline(radius: Float): ViewOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
    }
}

/**
 * Today View widget column geometry, like the reference design: two small square widgets per row with an 18dp gap
 * and ~22dp side margins, medium widgets as wide as the row, large ones two rows high.
 */
internal object TodayGeometry {

    const val SIDE_DP = 22f
    const val GAP_DP = 18f

    /** Keeps the column phone-sized on tablets and in landscape. */
    const val MAX_CONTENT_DP = 440f

    /** Width of the widget column for [width] available pixels. */
    fun contentWidth(density: Float, width: Int): Int {
        val side = (SIDE_DP * density).roundToInt()
        val maxWidth = (MAX_CONTENT_DP * density).roundToInt()
        return max(0, min(width - 2 * side, maxWidth))
    }

    fun gap(density: Float): Int = (GAP_DP * density).roundToInt()

    /** Side of a small (square) widget in a column [contentWidth] pixels wide. */
    fun smallSize(density: Float, contentWidth: Int): Int = max(0, (contentWidth - gap(density)) / 2)

    /** Height of a full-width widget of [size], for small widgets of side [small]. */
    fun wideHeight(size: TodaySize, small: Int, gap: Int): Int = when (size) {
        TodaySize.SMALL, TodaySize.MEDIUM -> small
        TodaySize.LARGE -> small * 2 + gap
        // Two banners stack to the height of a row of small widgets.
        TodaySize.BANNER -> max(0, (small - gap) / 2)
    }
}
