package app.lawnchair.ios

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LightingColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.util.Log
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.WorkerThread
import androidx.core.content.res.ResourcesCompat
import app.lawnchair.ios.glass.GlassDrawable
import app.lawnchair.ios.glass.GlassStyle
import app.lawnchair.ios.glass.IosGlass
import app.lawnchair.preferences2.PreferenceManager2
import com.android.app.animation.Interpolators
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.BubbleTextView
import com.android.launcher3.CheckLongPressHelper
import com.android.launcher3.DropTarget
import com.android.launcher3.LauncherAnimUtils
import com.android.launcher3.LauncherAppState
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.WorkspaceLayoutManager
import com.android.launcher3.anim.SpringAnimationBuilder
import com.android.launcher3.config.FeatureFlags
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.dragndrop.DragOptions
import com.android.launcher3.folder.Folder
import com.android.launcher3.icons.FastBitmapDrawable
import com.android.launcher3.model.AddWorkspaceItemsTask
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.WorkspaceItemSpaceFinder
import com.android.launcher3.model.data.AppInfo as LauncherAppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.popup.PopupContainerWithArrow
import com.android.launcher3.popup.PopupPopulator
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.shortcuts.DeepShortcutView
import com.android.launcher3.util.GridOccupancy
import com.android.launcher3.util.ShortcutUtil
import com.android.launcher3.util.IntArray as LauncherIntArray
import com.android.launcher3.views.BaseDragLayer
import com.patrykmichalik.opto.core.firstBlocking
import java.lang.ref.WeakReference
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Orchard context menu for app icons, used by PopupContainerWithArrow (its "Orchard" mode)
 * on the home screen launcher instead of Launcher3's Material popup with an arrow:
 *  - a rounded (13dp), light frosted card about 250dp wide, below the icon (or above it when
 *    there is no room, with the rows reversed so the first ones stay next to the icon), no arrow;
 *  - 44dp rows with the title on the leading side and a glyph on the trailing side, hairlines
 *    between rows and a thick 8dp separator between groups;
 *  - rows, in the reference order: the app's own shortcuts (filled in by PopupPopulator) at the top,
 *    then "Share App" (apps installed from a store), "App Info" (an Android extra) and "Edit
 *    Home Screen", then "Remove App" in red; in the App Library "Add to Home Screen", "Share
 *    App", "App Info", then "Delete App" in red (see [getSystemShortcuts]). Widgets and folders
 *    get their own menu ([IosItemContextMenu]);
 *  - the home screen behind is dimmed and blurred while the pressed icon stays sharp on top
 *    ([IosContextMenuBackdrop]).
 *
 * The drag hand-off is unchanged: moving the finger after the long press closes the menu and
 * starts dragging the icon, like the stock popup.
 */
object IosContextMenu {

    private const val TAG = "IosContextMenu"

    /** Strength of the soft shadow under the card (outline alpha). */
    private const val SHADOW_ALPHA = 0.25f

    /** Brightness behind the glass menu: the home screen dimmed by the backdrop's scrim. */
    private const val MENU_BACKDROP_LUMA = 0.25f

    private var regularTypeface: Typeface? = null

    /** Whether app icon long presses on [launcher] use the reference context menu. */
    @JvmStatic
    @Suppress("UNUSED_PARAMETER")
    fun isEnabled(launcher: Launcher): Boolean = true

    /**
     * Like the reference design, there is no menu while the home screen is being edited (or an item is being
     * dragged): a long press picks the icon up right away.
     */
    @JvmStatic
    fun canShowFor(launcher: Launcher): Boolean =
        !launcher.isInState(LauncherState.EDIT_MODE) && !launcher.isInState(LauncherState.SPRING_LOADED)

    /** Lawnchair's "Lock home screen": no edit mode, no moving or removing items. */
    @JvmStatic
    fun isHomeScreenLocked(context: Context): Boolean = runCatching {
        PreferenceManager2.getInstance(context).lockHomeScreen.firstBlocking()
    }.getOrDefault(false)

    // region Motion

    /** The menu springs out of the icon like the reference design: stiffness ~600, damping ratio ~0.78. */
    private const val MENU_SPRING_STIFFNESS = 600f
    private const val MENU_SPRING_DAMPING_RATIO = 0.78f

    /**
     * Springs the scale of [menu] (around its pivot, i.e. out of the icon) from its current value
     * to 1, with the slight overshoot of the reference context menu.
     */
    @JvmStatic
    fun createMenuOpenScaleAnimator(menu: View): Animator =
        SpringAnimationBuilder(menu.context)
            .setStartValue(menu.scaleX)
            .setEndValue(1f)
            .setStiffness(MENU_SPRING_STIFFNESS)
            .setDampingRatio(MENU_SPRING_DAMPING_RATIO)
            .setMinimumVisibleChange(1f / 500f)
            .build(menu, LauncherAnimUtils.SCALE_PROPERTY)

    /**
     * One crisp "confirm" tick when the menu appears, like the reference design, instead of Android's long press
     * buzz (LauncherDragController skips its own while a reference menu is open).
     */
    @JvmStatic
    fun performRevealHaptic(view: View) {
        IosHaptics.confirm(view)
    }

    /** Whether an Orchard context menu (app icon, widget or folder) is showing on [launcher]. */
    @JvmStatic
    fun isMenuOpen(launcher: Launcher): Boolean =
        PopupContainerWithArrow.getOpen(launcher)?.isIosStyle == true || IosItemContextMenu.isOpen(launcher)

    // endregion

    // region Shortcut glyphs

    /** Share of the glyph box an icon may cover; above that it is artwork (a photo, a tile). */
    private const val MAX_GLYPH_COVERAGE = 0.45f

    /** Adaptive icon layers are 108dp with the logo in the middle ~60dp: draw them larger. */
    private const val ADAPTIVE_LAYER_SCALE = 1.8f

    /** Other icons are drawn a little smaller than the box, like SF Symbols. */
    private const val PLAIN_ICON_SCALE = 0.85f

    /**
     * Loads the glyph of an app shortcut for its menu row: the monochrome layer of its icon if it
     * has one, else the silhouette of its foreground (or of the whole icon if it isn't adaptive),
     * as an alpha mask to tint like the text. Returns null when the icon doesn't make a glyph
     * (e.g. a contact photo): the row then keeps the regular icon.
     */
    @JvmStatic
    @WorkerThread
    fun loadShortcutGlyph(context: Context, shortcut: ShortcutInfo): Bitmap? = try {
        val res = context.resources
        val size = res.getDimensionPixelSize(R.dimen.ios_context_menu_icon_size)
        val icon = context.getSystemService(LauncherApps::class.java)
            ?.getShortcutIconDrawable(shortcut, res.displayMetrics.densityDpi)
        if (size > 0 && icon != null) renderGlyph(icon, size) else null
    } catch (e: Exception) {
        Log.w(TAG, "Failed to load the glyph of shortcut ${shortcut.id}", e)
        null
    }

    /** Shows [glyph] (from [loadShortcutGlyph]) in [row], tinted like its title. */
    @JvmStatic
    fun applyShortcutGlyph(row: DeepShortcutView, glyph: Bitmap) {
        val color = row.bubbleText.currentTextColor
        row.iconView.backgroundTintList = null
        row.iconView.background = BitmapDrawable(row.resources, glyph).apply { setTint(color) }
    }

    private fun renderGlyph(icon: Drawable, size: Int): Bitmap? {
        val layer: Drawable
        val scale: Float
        if (icon is AdaptiveIconDrawable) {
            val mono = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) icon.monochrome else null
            layer = mono ?: icon.foreground ?: return null
            scale = ADAPTIVE_LAYER_SCALE
        } else {
            layer = icon
            scale = PLAIN_ICON_SCALE
        }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val drawSize = (size * scale).roundToInt()
        val offset = (size - drawSize) / 2
        layer.setBounds(offset, offset, offset + drawSize, offset + drawSize)
        layer.draw(Canvas(bitmap))

        val pixels = IntArray(size * size)
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
        val covered = pixels.count { (it ushr 24) >= 0x80 }
        if (covered == 0 || covered > MAX_GLYPH_COVERAGE * pixels.size) {
            bitmap.recycle()
            return null
        }
        val mask = bitmap.extractAlpha()
        bitmap.recycle()
        return mask
    }

    // endregion

    // region Rows

    /**
     * The system actions of the menu for [item], in display order (the reference design), below the app's own
     * shortcuts:
     *  - home screen, dock, folder: "Share App", "App Info", "Edit Home Screen" in one group, the
     *    destructive "Remove App" in a second one;
     *  - App Library: "Add to Home Screen" (if the app isn't on the home screen yet), "Share App",
     *    "App Info", then the destructive "Delete App".
     * "Share App" is only offered for apps installed from an app store ([storeLinkFor]). Only the
     * actions that apply are returned.
     */
    @JvmStatic
    fun getSystemShortcuts(launcher: Launcher, item: ItemInfo, originalView: View): List<SystemShortcut<*>> {
        val placement = placementOf(item)
        val locked = isHomeScreenLocked(launcher)
        val isApp = item.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
        val shortcuts = ArrayList<SystemShortcut<*>>()
        if (placement == Placement.APP_LIBRARY && isApp && item is LauncherAppInfo && !locked &&
            !isDeckLayout(launcher) && !isOnHomeScreen(launcher, item)
        ) {
            shortcuts += AddToHomeScreen(launcher, item, originalView)
        }
        val packageName = item.targetComponent?.packageName
        if (packageName != null && isApp) {
            storeLinkFor(launcher, packageName)?.let { link ->
                shortcuts += ShareApp(launcher, item, originalView, link)
            }
        }
        if (item.targetComponent != null) {
            shortcuts += IosAppInfo(launcher, item, originalView)
        }
        if (placement != Placement.APP_LIBRARY && !locked) {
            shortcuts += EditHomeScreen(launcher, item, originalView)
        }
        createRemoveShortcut(launcher, item, originalView, placement)?.let { shortcuts += it }
        return shortcuts
    }

    // App stores whose apps "Share App" can link to, by installer package.
    private const val PLAY_STORE_LINK = "https://play.google.com/store/apps/details?id="
    private val PLAY_INSTALLERS = setOf(
        "com.android.vending",
        // Older Play installs are attributed to the feedback package.
        "com.google.android.feedback",
        // Aurora Store installs Play Store apps.
        "com.aurora.store",
    )
    private val FDROID_INSTALLERS = setOf(
        "org.fdroid.fdroid",
        "org.fdroid.basic",
        "com.looker.droidify",
        "com.machiav3lli.fdroid",
    )
    private const val GALAXY_STORE = "com.sec.android.app.samsungapps"
    private const val AMAZON_APPSTORE = "com.amazon.venezia"

    /**
     * The store page of [packageName] to share, or null if the app wasn't installed from an app
     * store (sideloaded APKs, preinstalled apps never updated from a store, ...). The installer is
     * read with [PackageManager.getInstallSourceInfo] on Android 11+.
     */
    @JvmStatic
    fun storeLinkFor(context: Context, packageName: String): String? {
        val installer = installerOf(context, packageName) ?: return null
        return when (installer) {
            in PLAY_INSTALLERS -> PLAY_STORE_LINK + packageName
            in FDROID_INSTALLERS -> "https://f-droid.org/packages/$packageName/"
            GALAXY_STORE -> "https://galaxystore.samsung.com/detail/$packageName"
            AMAZON_APPSTORE -> "https://www.amazon.com/gp/mas/dl/android?p=$packageName"
            else -> null
        }
    }

    private fun installerOf(context: Context, packageName: String): String? = try {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val source = pm.getInstallSourceInfo(packageName)
            source.installingPackageName ?: source.initiatingPackageName
        } else {
            @Suppress("DEPRECATION")
            pm.getInstallerPackageName(packageName)
        }
    } catch (e: PackageManager.NameNotFoundException) {
        null
    } catch (e: Exception) {
        Log.w(TAG, "Failed to read the installer of $packageName", e)
        null
    }

    /** Whether [app] already has an icon on the home screen, in the dock or in a folder there. */
    private fun isOnHomeScreen(launcher: Launcher, app: LauncherAppInfo): Boolean {
        val component = app.targetComponent ?: return false
        val workspace = launcher.workspace ?: return false
        fun matches(info: ItemInfo?): Boolean =
            info != null &&
                info.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPLICATION &&
                info.targetComponent == component &&
                info.user == app.user
        var found = false
        workspace.mapOverItems { info, _ ->
            found = if (info is FolderInfo) info.getAppContents().any { matches(it) } else matches(info)
            found
        }
        return found
    }

    /** Whether [shortcut] goes in the red, destructive group at the end of the menu. */
    @JvmStatic
    fun isDestructive(shortcut: SystemShortcut<*>): Boolean = shortcut is RemoveApp

    /**
     * Returns how many of the app's [available] shortcuts fit (at most 4), keeping the whole menu
     * on screen above or below [icon].
     */
    @JvmStatic
    fun fitDeepShortcutCount(
        launcher: Launcher,
        icon: BubbleTextView,
        available: Int,
        systemShortcuts: List<SystemShortcut<*>>,
    ): Int {
        var count = available.coerceIn(0, PopupPopulator.MAX_SHORTCUTS)
        if (count == 0) return 0
        val res = launcher.resources
        val dragLayer = launcher.dragLayer ?: return count
        if (dragLayer.height <= 0) return count
        val bounds = Rect().also { getIconBounds(dragLayer, icon, it) }
        val insets = dragLayer.insets
        val margin = res.getDimensionPixelSize(R.dimen.ios_context_menu_screen_margin)
        val gap = res.getDimensionPixelSize(R.dimen.ios_context_menu_icon_gap)
        val room = max(
            dragLayer.height - insets.bottom - margin - bounds.bottom - gap,
            bounds.top - gap - insets.top - margin,
        )
        val rowHeight = res.getDimensionPixelSize(R.dimen.ios_context_menu_row_height) + hairline(launcher)
        val groupGap = res.getDimensionPixelSize(R.dimen.ios_context_menu_group_gap)
        val systemGroups = (if (systemShortcuts.any { !isDestructive(it) }) 1 else 0) +
            (if (systemShortcuts.any { isDestructive(it) }) 1 else 0)
        while (count > 0 && (count + systemShortcuts.size) * rowHeight + systemGroups * groupGap > room) {
            count--
        }
        return count
    }

    /**
     * Turns the popup container into the rounded, frosted card; with Liquid Glass ([IosGlass]),
     * a rounder, translucent glass card with the specular rim.
     */
    @JvmStatic
    fun styleMenu(menu: LinearLayout) {
        val context = menu.context
        val palette = Palette.of(context)
        val glass = IosGlass.isEnabled(context)
        val radius = context.resources.getDimension(
            if (glass) R.dimen.ios_glass_menu_corner_radius else R.dimen.ios_context_menu_corner_radius,
        )
        menu.orientation = LinearLayout.VERTICAL
        menu.background = if (glass) {
            // Over the dimmed, blurred home screen (IosContextMenuBackdrop).
            GlassDrawable(context, radius, GlassStyle.MENU).apply { backdropLuma = MENU_BACKDROP_LUMA }
        } else {
            GradientDrawable().apply {
                cornerRadius = radius
                setColor(palette.background)
            }
        }
        // A custom outline: the translucent background alone would cast no shadow at all.
        menu.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
                outline.alpha = SHADOW_ALPHA
            }
        }
        menu.clipToOutline = true
        menu.elevation = context.resources.getDimension(R.dimen.ios_context_menu_elevation)
    }

    /**
     * Adds a new group of rows to [menu], below a thick separator if there is a group above.
     */
    @JvmStatic
    fun addGroup(menu: ViewGroup): LinearLayout {
        val context = menu.context
        if (menu.childCount > 0) {
            val separator = View(context).apply {
                setBackgroundColor(Palette.of(context).groupSeparator)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val height = context.resources.getDimensionPixelSize(R.dimen.ios_context_menu_group_gap)
            menu.addView(separator, LinearLayout.LayoutParams(MATCH_PARENT, height))
        }
        val group = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        menu.addView(group, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return group
    }

    /**
     * Adds a row to [group], below a hairline if it isn't the first one.
     *
     * @param systemAction true for the system actions (monochrome glyph tinted like the text,
     *        the whole row is the click target), false for the app's own shortcuts (colored icon,
     *        the label is the click target, see DeepShortcutView#applyShortcutInfo).
     * @param destructive red title and glyph.
     */
    @JvmStatic
    fun addRow(group: ViewGroup, systemAction: Boolean, destructive: Boolean): DeepShortcutView {
        val context = group.context
        val palette = Palette.of(context)
        if (group.childCount > 0) {
            val divider = View(context).apply {
                setBackgroundColor(palette.separator)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            group.addView(divider, LinearLayout.LayoutParams(MATCH_PARENT, hairline(context)))
        }
        val row = LayoutInflater.from(context)
            .inflate(R.layout.ios_context_menu_row, group, false) as DeepShortcutView
        group.addView(row)

        val color = if (destructive) palette.destructive else palette.text
        val label = row.bubbleText
        label.typeface = typeface(context)
        label.setTextColor(color)
        val highlight = createHighlight(palette)
        if (systemAction) {
            row.background = highlight
            row.isFocusable = true
            row.iconView.backgroundTintList = ColorStateList.valueOf(color)
        } else {
            label.background = highlight
        }
        return row
    }

    /**
     * Reverses the order of the groups and of the rows in each group, for a menu shown above
     * its icon: like the reference design, the first rows stay closest to the icon.
     */
    @JvmStatic
    fun reverseRows(menu: ViewGroup) {
        reverseChildren(menu)
        for (i in 0 until menu.childCount) {
            val child = menu.getChildAt(i)
            if (child is LinearLayout) reverseChildren(child)
        }
    }

    private fun reverseChildren(group: ViewGroup) {
        if (group.childCount < 2) return
        val children = List(group.childCount) { group.getChildAt(it) }
        group.removeAllViews()
        // addView(View) keeps each child's own layout params.
        children.asReversed().forEach { group.addView(it) }
    }

    /**
     * Bounds of the icon image of [icon] (not the whole cell with its label), in [dragLayer]
     * coordinates.
     */
    @JvmStatic
    fun getIconBounds(dragLayer: BaseDragLayer<*>, icon: BubbleTextView, out: Rect) {
        val scale = dragLayer.getDescendantRectRelativeToSelf(icon, out)
        val iconSize = (icon.icon?.bounds?.width()?.takeIf { it > 0 } ?: icon.iconSize) * scale
        // The icon is the top compound drawable: centered horizontally, at the top padding.
        val contentLeft = out.left + icon.paddingLeft * scale
        val contentWidth = (icon.width - icon.paddingLeft - icon.paddingRight) * scale
        val left = contentLeft + (contentWidth - iconSize) / 2f
        val top = out.top + icon.paddingTop * scale
        out.set(
            left.roundToInt(),
            top.roundToInt(),
            (left + iconSize).roundToInt(),
            (top + iconSize).roundToInt(),
        )
    }

    /** Flat gray highlight of a pressed (or focused) row, like the reference design; no ripple. */
    private fun createHighlight(palette: Palette) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(palette.highlight))
        addState(intArrayOf(android.R.attr.state_focused), ColorDrawable(palette.highlight))
        addState(intArrayOf(android.R.attr.state_hovered), ColorDrawable(palette.highlight))
        addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        setExitFadeDuration(150)
    }

    private fun hairline(context: Context): Int =
        max(1, (0.5f * context.resources.displayMetrics.density).roundToInt())

    private fun typeface(context: Context): Typeface =
        regularTypeface ?: (
            runCatching { ResourcesCompat.getFont(context, R.font.inter_regular) }.getOrNull()
                ?: Typeface.DEFAULT
            ).also { regularTypeface = it }

    // endregion

    // region Actions

    /** Where the pressed icon lives, which decides what "Remove App" can do. */
    private enum class Placement { HOME, FOLDER, APP_LIBRARY }

    private fun placementOf(item: ItemInfo): Placement = when {
        item !is WorkspaceItemInfo -> Placement.APP_LIBRARY
        item.container == LauncherSettings.Favorites.CONTAINER_DESKTOP ||
            item.container == LauncherSettings.Favorites.CONTAINER_HOTSEAT -> Placement.HOME
        // A folder on the home screen or in the dock.
        item.container >= 0 -> Placement.FOLDER
        // Predictions, search results, ...
        else -> Placement.APP_LIBRARY
    }

    /**
     * "Remove App" (home screen, dock, folder) or "Delete App" (App Library), red, if the item
     * can be removed from the home screen or uninstalled ([RemoveAppDialog] decides which
     * actions its alert offers).
     */
    private fun createRemoveShortcut(
        launcher: Launcher,
        item: ItemInfo,
        originalView: View,
        placement: Placement,
    ): SystemShortcut<*>? {
        val canUninstall = RemoveAppDialog.canUninstall(launcher, item)
        return if (placement == Placement.APP_LIBRARY) {
            if (!canUninstall) return null
            RemoveApp(launcher, item, originalView, R.drawable.ic_ios_menu_delete, R.string.ios_menu_delete_app, placement)
        } else {
            if (!canUninstall && !RemoveAppDialog.canRemoveFromHome(launcher, item)) return null
            val isApp = item.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
            RemoveApp(
                launcher, item, originalView, R.drawable.ic_ios_menu_remove,
                if (isApp) R.string.ios_menu_remove_app else R.string.ios_menu_remove_shortcut,
                placement,
            )
        }
    }

    private fun isDeckLayout(context: Context): Boolean = runCatching {
        PreferenceManager2.getInstance(context).deckLayout.firstBlocking()
    }.getOrDefault(false)

    /** "Edit Home Screen": closes the menu (and an open folder) and starts jiggle mode. */
    private class EditHomeScreen(launcher: Launcher, item: ItemInfo, originalView: View) :
        SystemShortcut<Launcher>(
            R.drawable.ic_ios_menu_edit_home,
            R.string.ios_menu_edit_home_screen,
            launcher,
            item,
            originalView,
        ) {
        override fun onClick(view: View) {
            AbstractFloatingView.closeAllOpenViews(mTarget)
            if (!mTarget.isInState(LauncherState.EDIT_MODE)) {
                mTarget.stateManager.goToState(LauncherState.EDIT_MODE)
            }
        }
    }

    /**
     * "Share App": shares the app's store page ([storeLinkFor]: the Play Store link for apps from
     * Google Play) through the system share sheet.
     */
    private class ShareApp(
        launcher: Launcher,
        item: ItemInfo,
        originalView: View,
        private val link: String,
    ) : SystemShortcut<Launcher>(
        R.drawable.ic_ios_menu_share,
        R.string.ios_menu_share_app,
        launcher,
        item,
        originalView,
    ) {
        override fun onClick(view: View) {
            // Only the menu: an open folder stays open, as in the reference design.
            AbstractFloatingView.closeOpenViews(mTarget, true, AbstractFloatingView.TYPE_ACTION_POPUP)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, link)
                mItemInfo.title?.toString()?.takeIf { it.isNotBlank() }?.let { label ->
                    putExtra(Intent.EXTRA_TITLE, label)
                    putExtra(Intent.EXTRA_SUBJECT, label)
                }
            }
            try {
                mTarget.startActivity(Intent.createChooser(send, null))
            } catch (e: ActivityNotFoundException) {
                Log.w(IosContextMenu.TAG, "No app to share $link", e)
            } catch (e: SecurityException) {
                Log.w(IosContextMenu.TAG, "Failed to share $link", e)
            }
        }
    }

    /**
     * "Add to Home Screen" (App Library): puts the app on the first free spot of the last home
     * screen page, or on a new page after it if that one is full, then shows the home screen, where
     * the new icon pops in on its page.
     */
    private class AddToHomeScreen(launcher: Launcher, item: LauncherAppInfo, originalView: View) :
        SystemShortcut<Launcher>(
            R.drawable.ios_menu_glyph_add_home,
            R.string.ios_menu_add_to_home_screen,
            launcher,
            item,
            originalView,
        ) {
        override fun onClick(view: View) {
            val app = mItemInfo as? LauncherAppInfo ?: return
            AbstractFloatingView.closeAllOpenViews(mTarget)
            try {
                // The task skips apps that are already on the home screen (by intent and user).
                val entry = android.util.Pair.create<ItemInfo, Any?>(app, null)
                mTarget.model.enqueueModelUpdateTask(AddWorkspaceItemsTask(listOf(entry), LastPageSpaceFinder()))
            } catch (e: Exception) {
                Log.e(IosContextMenu.TAG, "Failed to add $app to the home screen", e)
                return
            }
            if (!mTarget.isInState(LauncherState.NORMAL)) {
                mTarget.stateManager.goToState(LauncherState.NORMAL)
            }
        }
    }

    /**
     * Where "Add to Home Screen" puts an app: the first free cell, in reading order, of the last
     * home screen page; if it is full (or there is no page yet), a new page at the end.
     */
    private class LastPageSpaceFinder : WorkspaceItemSpaceFinder() {
        override fun findSpaceForItem(
            app: LauncherAppState,
            dataModel: BgDataModel,
            workspaceScreens: LauncherIntArray,
            addedWorkspaceScreensFinal: LauncherIntArray,
            spanX: Int,
            spanY: Int,
        ): IntArray {
            val idp = app.invariantDeviceProfile
            // The last page that is shown ("Edit Pages" may hide some, see IosHomePages).
            val hidden = IosHomePages.hiddenScreenIds(app.context).toHashSet()
            var lastScreen = -1
            for (i in 0 until workspaceScreens.size()) {
                val screenId = workspaceScreens.get(i)
                if (screenId !in hidden) lastScreen = max(lastScreen, screenId)
            }
            if (lastScreen >= 0) {
                val occupancy = GridOccupancy(idp.numColumns, idp.numRows)
                synchronized(dataModel) {
                    for (info in dataModel.itemsIdMap) {
                        if (info.container == LauncherSettings.Favorites.CONTAINER_DESKTOP &&
                            info.screenId == lastScreen
                        ) {
                            occupancy.markCells(info, true)
                        }
                    }
                }
                if (lastScreen == WorkspaceLayoutManager.FIRST_SCREEN_ID &&
                    FeatureFlags.topQsbOnFirstScreenEnabled(app.context)
                ) {
                    // The first row of the first page holds the smartspace / search bar.
                    occupancy.markCells(0, 0, idp.numColumns, 1, true)
                }
                val cell = IntArray(2)
                if (occupancy.findVacantCell(cell, spanX, spanY)) {
                    return intArrayOf(lastScreen, cell[0], cell[1])
                }
            }
            // A new page at the end.
            val screenId = app.model.modelDbController.newScreenId
            workspaceScreens.add(screenId)
            addedWorkspaceScreensFinal.add(screenId)
            return intArrayOf(screenId, 0, 0)
        }
    }

    /** Launcher3's "App info" with the reference title and glyph. */
    private class IosAppInfo(launcher: Launcher, item: ItemInfo, originalView: View) :
        SystemShortcut.AppInfo<Launcher>(launcher, item, originalView) {
        override fun setIconAndLabelFor(iconView: View, labelView: TextView) {
            iconView.setBackgroundResource(R.drawable.ic_ios_menu_info)
            labelView.setText(R.string.ios_menu_app_info)
        }
    }

    /**
     * "Remove App" (red): asks what to do with the app with the reference alert ([RemoveAppDialog]:
     * "Delete App" / "Remove from Home Screen" / "Cancel"). "Delete App" in the App Library goes
     * to Android's uninstall confirmation directly (see [RemoveAppDialog]).
     */
    private class RemoveApp(
        launcher: Launcher,
        item: ItemInfo,
        originalView: View,
        iconRes: Int,
        labelRes: Int,
        private val placement: Placement,
    ) : SystemShortcut<Launcher>(iconRes, labelRes, launcher, item, originalView) {
        override fun onClick(view: View) {
            AbstractFloatingView.closeOpenViews(mTarget, true, AbstractFloatingView.TYPE_ACTION_POPUP)
            if (placement == Placement.APP_LIBRARY) {
                RemoveAppDialog.deleteApp(mTarget, mItemInfo)
            } else {
                RemoveAppDialog.showRemoveApp(mTarget, mOriginalView, mItemInfo)
            }
        }
    }

    // endregion

    /** Colors of the menu, like the reference context menu material. */
    private class Palette(
        val background: Int,
        val text: Int,
        val destructive: Int,
        val separator: Int,
        val groupSeparator: Int,
        val highlight: Int,
    ) {
        companion object {
            private val LIGHT = Palette(
                background = 0xD9FFFFFF.toInt(),
                text = Color.BLACK,
                destructive = 0xFFFF3B30.toInt(),
                separator = 0x4D3C3C43,
                groupSeparator = 0x14000000,
                highlight = 0x1F000000,
            )
            private val DARK = Palette(
                background = 0xE62C2C2E.toInt(),
                text = Color.WHITE,
                destructive = 0xFFFF453A.toInt(),
                separator = 0x99545458.toInt(),
                groupSeparator = 0x47000000,
                highlight = 0x24FFFFFF,
            )

            // Liquid Glass: lighter hairlines and group gaps on the clearer card.
            private val LIGHT_GLASS = Palette(
                background = LIGHT.background,
                text = Color.BLACK,
                destructive = 0xFFFF3B30.toInt(),
                separator = 0x293C3C43,
                groupSeparator = 0x0F000000,
                highlight = 0x1A000000,
            )
            private val DARK_GLASS = Palette(
                background = DARK.background,
                text = Color.WHITE,
                destructive = 0xFFFF453A.toInt(),
                separator = 0x40FFFFFF,
                groupSeparator = 0x24000000,
                highlight = 0x1FFFFFFF,
            )

            fun of(context: Context): Palette {
                val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
                return if (IosGlass.isEnabled(context)) {
                    if (night) DARK_GLASS else LIGHT_GLASS
                } else if (night) {
                    DARK
                } else {
                    LIGHT
                }
            }
        }
    }
}

/**
 * What sits behind an open [IosContextMenu]: a black scrim dimming everything below the menu
 * and, on Android 12+, a blur ([RenderEffect]) on what the pressed icon belongs to: the home
 * screen (workspace, dock, page indicator), the open folder, or the App Library. A copy of the
 * icon is drawn sharp above the scrim, so the icon looks lifted out of the blurred home screen;
 * while the finger is still down the drag view plays that role and the copy is hidden.
 *
 * Neither view takes touches: the menu itself closes on taps outside of it.
 */
class IosContextMenuBackdrop(private val launcher: Launcher, private val icon: BubbleTextView) {

    private val scrim = View(launcher).apply {
        setBackgroundColor(Color.BLACK)
        alpha = 0f
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val iconCopy = LiftedIconView(launcher, icon)
    private val blurTargets: List<View> = findBlurTargets()
    private val blurRadiusPx = BLUR_RADIUS_DP * launcher.resources.displayMetrics.density

    private var progress = 0f
    private var attached = false
    private var blurApplied = false
    private var fadeIconCopy = false

    private fun findBlurTargets(): List<View> {
        Folder.getOpen(launcher)?.let { return listOf(it) }
        if (launcher.isInState(LauncherState.ALL_APPS)) return listOfNotNull(launcher.appsView)
        // Other states (e.g. overview) drive their own effects on the home screen.
        if (!launcher.isInState(LauncherState.NORMAL)) return emptyList()
        val workspace = launcher.workspace ?: return emptyList()
        return listOfNotNull(workspace, launcher.hotseat, workspace.pageIndicator as? View)
    }

    /**
     * Adds the scrim and the icon copy right below [menu], which must already be in the drag
     * layer. Returns false if that isn't the case. Also moves them there if they were added for
     * the hold before the menu existed ([attachForHold]).
     */
    fun attach(menu: View): Boolean {
        val dragLayer = launcher.dragLayer ?: return false
        if (menu.parent !== dragLayer) return false
        removeViews()
        addViews(dragLayer, dragLayer.indexOfChild(menu))
        attached = true
        takeOverBlur()
        return true
    }

    /**
     * Adds the scrim and the icon copy on top of the drag layer while the icon is still being
     * held, before there is a menu ([IosContextMenuHold]).
     */
    fun attachForHold(): Boolean {
        val dragLayer = launcher.dragLayer ?: return false
        removeViews()
        addViews(dragLayer, dragLayer.childCount)
        attached = true
        takeOverBlur()
        return true
    }

    /**
     * Makes this backdrop the one driving the blur: another one may still be fading out (e.g. a
     * cancelled hold) and must neither override nor clear this one's blur.
     */
    private fun takeOverBlur() {
        val previous = activeBlur?.get()
        if (previous !== this) {
            previous?.releaseBlur()
            activeBlur = WeakReference(this)
        }
    }

    private fun releaseBlur() {
        HomeBlur.clear(this)
        blurApplied = false
    }

    /** Dim and blur while the icon is held, from 0 (none) to 1 (as with the menu open). */
    fun setHoldProgress(value: Float) {
        if (attached) setProgress(value)
    }

    /** Pressed darkening of the icon copy, from 0 (none) to 1 (like a pressed icon). */
    fun setIconCopyDarkness(darkness: Float) {
        iconCopy.darkness = darkness
    }

    private fun addViews(dragLayer: BaseDragLayer<*>, index: Int) {
        val scrimParams = BaseDragLayer.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { ignoreInsets = true }
        dragLayer.addView(scrim, index, scrimParams)

        val bounds = Rect()
        IosContextMenu.getIconBounds(dragLayer, icon, bounds)
        if (!bounds.isEmpty) {
            val copyParams = BaseDragLayer.LayoutParams(bounds.width(), bounds.height()).apply {
                customPosition = true
                x = bounds.left
                y = bounds.top
                ignoreInsets = true
            }
            dragLayer.addView(iconCopy, index + 1, copyParams)
        }
    }

    /**
     * Shows or hides the sharp copy of the icon. Returns whether the copy is now showing (false
     * when it couldn't be added), i.e. whether the real icon may be hidden.
     */
    fun setIconCopyVisible(visible: Boolean): Boolean {
        val show = visible && iconCopy.parent != null
        iconCopy.animate().cancel()
        iconCopy.visibility = if (show) View.VISIBLE else View.INVISIBLE
        if (show) iconCopy.alpha = 1f
        return show
    }

    /**
     * Animates the dim and blur in or out from their current state. When hiding, the icon copy
     * fades out with them (unless [fadeCopy] is false), revealing the real icon below.
     */
    @JvmOverloads
    fun createAnimator(show: Boolean, duration: Long, fadeCopy: Boolean = !show): Animator {
        fadeIconCopy = fadeCopy
        return ValueAnimator.ofFloat(progress, if (show) 1f else 0f).apply {
            this.duration = duration
            interpolator = if (show) Interpolators.DECELERATE else Interpolators.ACCELERATE_DECELERATE
            // Ignored once detached, so a late frame can't bring the blur back.
            addUpdateListener { if (attached) setProgress(it.animatedValue as Float) }
        }
    }

    /** Removes the scrim, the icon copy and the blur immediately. Safe to call repeatedly. */
    fun detach() {
        fadeIconCopy = false
        setProgress(0f)
        attached = false
        removeViews()
        if (activeBlur?.get() === this) activeBlur = null
        HomeBlur.clear(this)
        blurApplied = false
    }

    private fun removeViews() {
        (scrim.parent as? ViewGroup)?.removeView(scrim)
        (iconCopy.parent as? ViewGroup)?.removeView(iconCopy)
    }

    private fun setProgress(value: Float) {
        progress = value
        scrim.alpha = value * SCRIM_ALPHA
        if (fadeIconCopy) iconCopy.alpha = value
        applyBlur(value)
    }

    private fun applyBlur(value: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || blurTargets.isEmpty()) return
        // A newer backdrop (see takeOverBlur) owns the blur now.
        if (activeBlur?.get() !== this) return
        val radius = blurRadiusPx * value
        if (radius < 1f) {
            // Only clear an effect applied here; through HomeBlur, other blurs (e.g. an open
            // folder's) come back instead of being wiped.
            if (!blurApplied) return
            blurApplied = false
            HomeBlur.clear(this)
        } else {
            blurApplied = true
            HomeBlur.set(this, radius, blurTargets)
        }
    }

    /**
     * Draws the icon of [source] scaled to its own bounds. It draws its own copy of the icon
     * drawable, so the pressed state of the real icon doesn't show here (the copy has its own
     * [darkness], which fades out while the icon is lifted during the hold).
     */
    private class LiftedIconView(context: Context, private val source: BubbleTextView) : View(context) {

        private var copy: Drawable? = null
        private val darkPaint = Paint()

        var darkness = 0f
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = INVISIBLE
        }

        private fun iconDrawable(icon: FastBitmapDrawable): Drawable {
            copy?.let { return it }
            val newCopy = icon.constantState?.newDrawable(resources)?.mutate() ?: return icon
            // Animated icons (e.g. the clock) invalidate through their callback.
            newCopy.callback = this
            copy = newCopy
            return newCopy
        }

        override fun verifyDrawable(who: Drawable): Boolean = who === copy || super.verifyDrawable(who)

        override fun onDraw(canvas: Canvas) {
            val icon = source.icon ?: return
            val bounds = icon.bounds
            if (bounds.width() <= 0 || bounds.height() <= 0) return
            val drawable = iconDrawable(icon)
            if (drawable !== icon && drawable.bounds != bounds) drawable.bounds = bounds
            val save = if (darkness > 0f) {
                val channel = (255 * (1f - FastBitmapDrawable.PRESSED_DARKEN_AMOUNT * darkness)).roundToInt()
                darkPaint.colorFilter = LightingColorFilter(Color.rgb(channel, channel, channel), 0)
                canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), darkPaint)
            } else {
                canvas.save()
            }
            canvas.scale(width.toFloat() / bounds.width(), height.toFloat() / bounds.height())
            canvas.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
            drawable.draw(canvas)
            canvas.restoreToCount(save)
        }
    }

    companion object {
        private const val SCRIM_ALPHA = 0.3f
        private const val BLUR_RADIUS_DP = 20f

        /** The backdrop currently driving the blur (the newest one). */
        private var activeBlur: WeakReference<IosContextMenuBackdrop>? = null
    }
}

/**
 * Like the reference design, the context menu starts coming while the icon is still being held: from
 * [HOLD_DELAY_MS] after touch down until the long press fires, the home screen behind the icon
 * dims and blurs progressively (up to [HOLD_PROGRESS] of the open menu's) while a sharp copy of
 * the icon lifts out of it, its pressed darkening fading away.
 *
 * The [IosContextMenuBackdrop] used for that is handed over to the menu when it opens ([claim]),
 * which takes it the rest of the way. If no menu opens (the finger is lifted or moves away, the
 * page scrolls, or the long press starts a drag without a menu), it fades away again.
 *
 * Fed from [BubbleTextView.onTouchEvent]; only one icon can be held at a time.
 */
object IosContextMenuHold {

    private const val HOLD_DELAY_MS = 150L
    private const val HOLD_PROGRESS = 0.5f
    private const val MIN_HOLD_DURATION_MS = 80L
    private const val CANCEL_DURATION_MS = 150L

    private var icon: BubbleTextView? = null
    private var backdrop: IosContextMenuBackdrop? = null
    private var holdAnimator: ValueAnimator? = null
    private var iconHidden = false
    private var dragController: DragController<*>? = null

    private val startHoldRunnable = Runnable { startHold() }

    private val detachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {}

        override fun onViewDetachedFromWindow(v: View) {
            if (v === icon) cancel(animate = false)
        }
    }

    // A long press that starts a drag without a menu (the menu would have claimed the backdrop).
    private val dragListener = object : DragController.DragListener {
        override fun onDragStart(dragObject: DropTarget.DragObject?, options: DragOptions?) {
            cancel(animate = true)
        }

        override fun onDragEnd() {}
    }

    /** Called for every touch event of an app icon. */
    @JvmStatic
    fun onIconTouchEvent(view: BubbleTextView, ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancel(animate = false)
                if (canHold(view)) {
                    icon = view
                    view.addOnAttachStateChangeListener(detachListener)
                    view.postDelayed(startHoldRunnable, HOLD_DELAY_MS)
                }
            }

            MotionEvent.ACTION_MOVE -> if (view === icon) {
                // Same rule as CheckLongPressHelper: moving out of the icon cancels the long press.
                val slop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
                if (!Utilities.pointInView(view, ev.x, ev.y, slop)) cancel(animate = true)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (view === icon) cancel(animate = true)
        }
    }

    /**
     * Hands the hold's backdrop (already dimming and blurring, with the icon copy showing) over to
     * the menu opening for [view], or returns null if there is none. The real icon is visible
     * again when this returns; the menu hides it behind the copy itself.
     */
    @JvmStatic
    fun claim(view: BubbleTextView): IosContextMenuBackdrop? {
        if (view !== icon) return null
        val claimed = backdrop
        backdrop = null
        reset()
        claimed?.setIconCopyDarkness(0f)
        return claimed
    }

    /**
     * Shows the real icon of [view] again if the hold hid it, e.g. so that the drag preview,
     * drawn from the view when the long press fires, has the icon. The copy stays above it.
     */
    @JvmStatic
    fun releaseIcon(view: BubbleTextView) {
        if (view === icon && iconHidden) {
            iconHidden = false
            view.setIconVisible(true)
        }
    }

    private fun canHold(view: BubbleTextView): Boolean {
        if (!ValueAnimator.areAnimatorsEnabled() || !view.isAttachedToWindow || !view.isLongClickable) return false
        val launcher = launcherOf(view) ?: return false
        val item = view.tag as? ItemInfo ?: return false
        return IosContextMenu.isEnabled(launcher) &&
            IosContextMenu.canShowFor(launcher) &&
            ShortcutUtil.supportsShortcuts(item) &&
            (launcher.isInState(LauncherState.NORMAL) || launcher.isInState(LauncherState.ALL_APPS)) &&
            !launcher.dragController.isDragging &&
            PopupContainerWithArrow.getOpen(launcher) == null
    }

    private fun startHold() {
        val view = icon ?: return
        val launcher = launcherOf(view)
        if (launcher == null || !canHold(view)) {
            cancel(animate = false)
            return
        }
        val holdBackdrop = IosContextMenuBackdrop(launcher, view)
        if (!holdBackdrop.attachForHold()) {
            holdBackdrop.detach()
            cancel(animate = false)
            return
        }
        backdrop = holdBackdrop
        // The copy starts as dark as the pressed icon and brightens as it lifts.
        val darkness = view.icon?.pressedDarkness ?: 0f
        holdBackdrop.setIconCopyDarkness(darkness)
        if (holdBackdrop.setIconCopyVisible(true)) {
            iconHidden = true
            view.setIconVisible(false)
        }
        dragController = launcher.dragController.also { it.addDragListener(dragListener) }

        val longPressTimeout = (
            ViewConfiguration.getLongPressTimeout() * CheckLongPressHelper.DEFAULT_LONG_PRESS_TIMEOUT_FACTOR
            ).toLong()
        holdAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = max(MIN_HOLD_DURATION_MS, longPressTimeout - HOLD_DELAY_MS)
            interpolator = Interpolators.LINEAR
            addUpdateListener {
                val fraction = it.animatedValue as Float
                holdBackdrop.setHoldProgress(fraction * HOLD_PROGRESS)
                holdBackdrop.setIconCopyDarkness(darkness * (1f - fraction))
            }
            start()
        }
    }

    /** Stops the hold: the dim and blur fade away (or go at once) and the real icon is back. */
    private fun cancel(animate: Boolean) {
        val holdBackdrop = backdrop
        val iconShown = icon?.isShown == true
        backdrop = null
        reset()
        if (holdBackdrop == null) return
        if (!animate) {
            holdBackdrop.detach()
            return
        }
        // While the real icon is there, the copy stays opaque above it until the blur is gone,
        // then goes with it; if the icon is gone (being dragged), the copy fades out.
        holdBackdrop.createAnimator(false, CANCEL_DURATION_MS, !iconShown).apply {
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    holdBackdrop.detach()
                }
            })
            start()
        }
    }

    /** Forgets the held icon (showing it again if needed), keeping [backdrop] as it is. */
    private fun reset() {
        val view = icon
        icon = null
        holdAnimator?.cancel()
        holdAnimator = null
        dragController?.removeDragListener(dragListener)
        dragController = null
        if (view != null) {
            view.removeCallbacks(startHoldRunnable)
            view.removeOnAttachStateChangeListener(detachListener)
            if (iconHidden) view.setIconVisible(true)
        }
        iconHidden = false
    }

    private fun launcherOf(view: View): Launcher? {
        var context: Context? = view.context
        while (context is ContextWrapper) {
            if (context is Launcher) return context
            context = context.baseContext
        }
        return null
    }
}
