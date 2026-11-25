package app.lawnchair.ios

import android.animation.Animator
import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.annotation.WorkerThread
import androidx.core.graphics.ColorUtils
import app.lawnchair.ios.glass.GlassRenderer
import app.lawnchair.ios.glass.GlassStyle
import app.lawnchair.ios.glass.IosGlass
import app.lawnchair.ios.motion.IosMotion
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.theme.color.tokens.StaticColorToken
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.graphics.IconShape
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.util.Themes
import com.android.launcher3.views.BaseDragLayer
import com.patrykmichalik.opto.core.firstBlocking
import kotlin.math.roundToInt

/**
 * Colors used by Orchard folders.
 *
 * With Liquid Glass on ([IosGlass]) the folder icon and the open panel are clearer glass with the
 * specular rim ([drawPreviewGlass], [drawPanelGlass]); the panel still grows out of the icon.
 */
object IosFolderStyle {

    // Translucency of the folder icon background (white "frosted glass"), depending on the
    // wallpaper behind the home screen. Multiplied by the folder preview opacity preference.
    private const val PREVIEW_ALPHA_DARK_WALLPAPER = 0.32f
    private const val PREVIEW_ALPHA_LIGHT_WALLPAPER = 0.5f

    // Translucency of the open folder panel: a light frosted glass over the dimmed and blurred
    // home screen, in both light and dark themes. Multiplied by the folder background opacity
    // preference.
    private const val PANEL_ALPHA = 0.3f

    // Liquid Glass: much clearer icon and panel (the rim defines the shape).
    private const val GLASS_PREVIEW_ALPHA_DARK_WALLPAPER = 0.16f
    private const val GLASS_PREVIEW_ALPHA_LIGHT_WALLPAPER = 0.3f
    private const val GLASS_PANEL_ALPHA_LIGHT = 0.2f
    private const val GLASS_PANEL_ALPHA_DARK = 0.13f
    private const val GLASS_DARK_MODE_PREVIEW_SCALE = 0.8f

    /** Shared by all folders (drawn one after the other on the main thread). */
    private var glassRenderer: GlassRenderer? = null
    private var glassDensity = 0f
    private val glassPath = Path()
    private val glassBounds = RectF()

    /**
     * Background of the open folder panel; its alpha comes from [panelAlpha]. White in both
     * looks, so the panel's colour animation from the (white) folder icon stays smooth.
     */
    @JvmField
    val PanelColor = StaticColorToken(0xFFFFFFFF)

    /** Corner radius of the open folder panel: rounder, concentric corners with Liquid Glass. */
    @JvmStatic
    fun panelCornerRadius(context: Context): Float = context.resources.getDimension(
        if (IosGlass.isEnabled(context)) R.dimen.ios_glass_folder_corner_radius else R.dimen.ios_folder_corner_radius,
    )

    /**
     * Alpha of the open folder panel background. With a custom folder color, the folder
     * background opacity preference is used as is.
     */
    @JvmStatic
    fun panelAlpha(context: Context): Int {
        val prefs2 = PreferenceManager2.getInstance(context)
        val opacity = prefs2.folderBackgroundOpacity.firstBlocking()
        val hasCustomColor = prefs2.folderColor.firstBlocking().colorPreferenceEntry.lightColor(context) != 0
        val baseAlpha = when {
            hasCustomColor -> 1f
            IosGlass.isEnabled(context) ->
                if (IosGlass.isDark(context)) GLASS_PANEL_ALPHA_DARK else GLASS_PANEL_ALPHA_LIGHT
            else -> PANEL_ALPHA
        }
        return (baseAlpha * opacity * 255).roundToInt().coerceIn(0, 255)
    }

    /**
     * Background color (with alpha) of the folder icon on the home screen: translucent white,
     * lighter on light wallpapers, like the reference frosted folder.
     */
    @JvmStatic
    fun previewColor(context: Context): Int {
        val lightWallpaper = Themes.getAttrBoolean(context, R.attr.isWorkspaceDarkText)
        val baseAlpha = if (IosGlass.isEnabled(context)) {
            val glassAlpha = if (lightWallpaper) GLASS_PREVIEW_ALPHA_LIGHT_WALLPAPER else GLASS_PREVIEW_ALPHA_DARK_WALLPAPER
            if (IosGlass.isDark(context)) glassAlpha * GLASS_DARK_MODE_PREVIEW_SCALE else glassAlpha
        } else if (lightWallpaper) {
            PREVIEW_ALPHA_LIGHT_WALLPAPER
        } else {
            PREVIEW_ALPHA_DARK_WALLPAPER
        }
        val opacity = PreferenceManager2.getInstance(context).folderPreviewBackgroundOpacity.firstBlocking()
        val alpha = (baseAlpha * opacity * 255).roundToInt().coerceIn(0, 255)
        return ColorUtils.setAlphaComponent(Color.WHITE, alpha)
    }

    /**
     * Liquid Glass rim and inner glow on a folder icon's background shape (drawn by
     * PreviewBackground after its fill). No-op with Liquid Glass off.
     */
    @JvmStatic
    fun drawPreviewGlass(
        context: Context,
        canvas: Canvas,
        shape: IconShape.ShapeDelegate,
        offsetX: Float,
        offsetY: Float,
        radius: Float,
    ) {
        if (radius <= 0f || !isMainThread() || !IosGlass.isEnabled(context)) return
        val renderer = renderer(context, GlassStyle.CLEAR)
        glassPath.rewind()
        shape.addToPath(glassPath, offsetX, offsetY, radius)
        glassBounds.set(offsetX, offsetY, offsetX + 2f * radius, offsetY + 2f * radius)
        renderer.drawHighlights(canvas, glassPath, glassBounds, 1f, 0f)
    }

    /**
     * Liquid Glass rim and inner glow of the open folder panel, drawn by Folder after its
     * background: along the reveal [clipPath] while the folder opens / closes, else along the
     * panel [background]. No-op with Liquid Glass off or an invisible panel.
     */
    @JvmStatic
    fun drawPanelGlass(context: Context, canvas: Canvas, background: GradientDrawable, clipPath: Path?) {
        if (background.alpha == 0 || !isMainThread() || !IosGlass.isEnabled(context)) return
        val renderer = renderer(context, GlassStyle.PANEL)
        if (clipPath != null) {
            @Suppress("DEPRECATION")
            clipPath.computeBounds(glassBounds, true)
            if (glassBounds.isEmpty) return
            renderer.drawHighlights(canvas, clipPath, glassBounds, 1f, 0f)
        } else {
            val bounds = background.bounds
            if (bounds.isEmpty) return
            glassBounds.set(bounds)
            renderer.drawHighlights(canvas, glassBounds, background.cornerRadius, 1f, 0f)
        }
    }

    /** The shared renderer is main thread only (icons may be drawn into bitmaps elsewhere). */
    private fun isMainThread() = Looper.myLooper() == Looper.getMainLooper()

    private fun renderer(context: Context, style: GlassStyle): GlassRenderer {
        val density = context.resources.displayMetrics.density
        val renderer = glassRenderer?.takeIf { glassDensity == density }
            ?: GlassRenderer(context).also {
                glassRenderer = it
                glassDensity = density
            }
        renderer.style = style
        renderer.dark = IosGlass.isDark(context)
        return renderer
    }
}

/**
 * Orchard automatic folder names, based on the category of the apps in the folder.
 */
object IosFolderNames {

    /**
     * Returns the category name for a folder holding [items]. The first app with a known
     * [ApplicationInfo.category] wins (the app that was dropped onto comes first), and the name
     * falls back to "Utilities", so it is never blank.
     */
    @JvmStatic
    @WorkerThread
    fun categoryName(context: Context, items: List<WorkspaceItemInfo>): String {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val category = items.asSequence()
            .mapNotNull { item ->
                val packageName = item.targetComponent?.packageName ?: return@mapNotNull null
                runCatching {
                    launcherApps?.getApplicationInfo(packageName, 0, item.user)?.category
                }.getOrNull()
            }
            .firstOrNull { it != ApplicationInfo.CATEGORY_UNDEFINED }
        val name = when (category) {
            ApplicationInfo.CATEGORY_GAME -> R.string.ios_folder_name_games
            ApplicationInfo.CATEGORY_AUDIO,
            ApplicationInfo.CATEGORY_VIDEO -> R.string.ios_folder_name_entertainment
            ApplicationInfo.CATEGORY_IMAGE -> R.string.ios_folder_name_creativity
            ApplicationInfo.CATEGORY_SOCIAL -> R.string.ios_folder_name_social
            ApplicationInfo.CATEGORY_NEWS -> R.string.ios_folder_name_information_reading
            ApplicationInfo.CATEGORY_MAPS -> R.string.ios_folder_name_travel
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> R.string.ios_folder_name_productivity
            // CATEGORY_ACCESSIBILITY, unknown and undefined categories.
            else -> R.string.ios_folder_name_utilities
        }
        return context.getString(name)
    }
}

/**
 * Dims, and on Android 12+ blurs, the home screen behind an open folder.
 *
 * The scrim is a plain view inserted in the drag layer directly below the folder. It never
 * consumes touches; taps outside the folder are still handled by the folder itself.
 */
class IosFolderBackdrop(private val launcher: Launcher) {

    private val scrim = View(launcher).apply {
        setBackgroundColor(Color.BLACK)
        alpha = 0f
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private var progress = 0f
    private var blurHomeScreen = false

    /**
     * Adds the scrim right below [folder], which must already be attached to the drag layer.
     */
    fun attach(folder: View, blurHomeScreen: Boolean) {
        val dragLayer = launcher.dragLayer ?: return
        if (folder.parent !== dragLayer) return
        if (this.blurHomeScreen && !blurHomeScreen) applyBlur(0f)
        this.blurHomeScreen = blurHomeScreen
        if (scrim.parent === dragLayer) return
        (scrim.parent as? ViewGroup)?.removeView(scrim)
        val lp = BaseDragLayer.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { ignoreInsets = true }
        dragLayer.addView(scrim, dragLayer.indexOfChild(folder), lp)
    }

    /**
     * Animates the backdrop in (or out) from its current state, on the folder's own spring
     * (without its overshoot), so dim and blur track the panel.
     */
    fun createAnimator(show: Boolean, duration: Long): Animator =
        ValueAnimator.ofFloat(progress, if (show) 1f else 0f).apply {
            this.duration = duration
            val spring = IosMotion.folder(show)
            interpolator = if (duration == spring.settleMs) {
                spring.clampedInterpolator()
            } else {
                spring.interpolator(duration, clampOvershoot = true)
            }
            addUpdateListener { setProgress(it.animatedValue as Float) }
        }

    /** Removes the scrim and any blur immediately. */
    fun detach() {
        setProgress(0f)
        HomeBlur.clear(this)
        (scrim.parent as? ViewGroup)?.removeView(scrim)
    }

    private fun setProgress(value: Float) {
        progress = value
        scrim.alpha = value * SCRIM_ALPHA
        if (blurHomeScreen) applyBlur(value)
    }

    /**
     * Through [HomeBlur]: the most recently opened folder's blur shows, and one still fading out
     * (or another surface's) neither overrides nor clears it.
     */
    private fun applyBlur(value: Float) {
        val radius = Utilities.dpToPx(BLUR_RADIUS_DP) * value
        HomeBlur.set(this, radius, if (radius < 1f) emptyList() else HomeBlur.homeScreenViews(launcher))
    }

    companion object {
        private const val SCRIM_ALPHA = 0.4f
        private const val BLUR_RADIUS_DP = 20f
    }
}
