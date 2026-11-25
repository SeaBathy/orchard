package app.lawnchair.ios

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.UserManager
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import app.lawnchair.ios.glass.GlassDrawable
import app.lawnchair.ios.glass.GlassStyle
import app.lawnchair.ios.glass.IosGlass
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.BaseActivity
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings
import com.android.launcher3.R
import com.android.launcher3.SecondaryDropTarget
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.ItemInfoWithIcon
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.patrykmichalik.opto.core.firstBlocking
import java.lang.ref.WeakReference
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The reference remove / delete alerts of the home screen, used by edit mode (a tap on an icon, see
 * ItemClickHandler) and by the context menus ([IosContextMenu], [IosItemContextMenu]):
 *
 *  - Apps and shortcuts on the home screen, in the dock or in a folder ([showRemoveApp]):
 *    "Remove “App”?" / "Removing from Home Screen will keep the app in your App Library." with
 *    "Delete App" (red, only for apps that can be uninstalled: no system apps), "Remove from
 *    Home Screen" (removes the icon only; the app stays in the App Library) and "Cancel".
 *  - Folders ([showRemoveFolder]): "Remove “Name” Folder?" / its apps stay in the App Library,
 *    "Remove" (red) / "Cancel".
 *  - Widgets ([showRemoveWidget]): "Remove “Name” Widget?" / "Removing this widget will not
 *    delete any apps or data." with "Remove" (red) / "Cancel".
 *
 * "Delete App" (here, and in the App Library menu: [deleteApp]) goes straight to Android's own
 * uninstall confirmation ("Do you want to uninstall this app?") instead of first showing the reference design's
 * second alert ("Delete “App”? Deleting this app will also delete its data."): Android always
 * asks before uninstalling (no launcher can skip that), so the reference alert in front of it would make
 * people confirm the same thing twice. The tap count stays the reference one: Remove App → Delete App →
 * confirm (App Library: Delete App → confirm).
 *
 * "Remove from Home Screen" goes through the same code path as the "Remove" drop target /
 * accessibility action, so the model and database stay in sync.
 */
object RemoveAppDialog {

    private const val TAG = "RemoveAppDialog"

    private var current: WeakReference<Dialog>? = null

    /** Whether [tag] is an icon on the home screen or dock that edit mode can remove. */
    @JvmStatic
    fun isEditableItem(tag: Any?): Boolean =
        tag is WorkspaceItemInfo &&
            (
                tag.container == LauncherSettings.Favorites.CONTAINER_DESKTOP ||
                    tag.container == LauncherSettings.Favorites.CONTAINER_HOTSEAT
                )

    /**
     * Handles a click on a workspace/hotseat item while in edit mode.
     *
     * @return true if the click was consumed (the item must not be launched).
     */
    @JvmStatic
    fun onEditModeItemClick(view: View, launcher: Launcher): Boolean {
        val info = view.tag
        if (!isEditableItem(info)) return false
        if (isShowing()) return true
        showRemoveApp(launcher, view, info as WorkspaceItemInfo)
        return true
    }

    /** Whether one of these alerts is showing. */
    @JvmStatic
    fun isShowing(): Boolean = current?.get()?.isShowing == true

    /** Dismisses the dialog if it is showing, e.g. when edit mode ends. */
    @JvmStatic
    fun dismissCurrent() {
        current?.get()?.let { if (it.isShowing) it.dismiss() }
        current = null
    }

    /**
     * "Remove “App”?" for an app or shortcut ([info], shown by [view]) on the home screen, in the
     * dock or in a folder. Only the actions that apply are offered; nothing is shown if none does.
     */
    @JvmStatic
    fun showRemoveApp(launcher: Launcher, view: View, info: ItemInfo) {
        if (launcher.isFinishing || launcher.isDestroyed || isShowing()) return
        val isApp = info.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
        val canUninstall = canUninstall(launcher, info)
        val canRemove = canRemoveFromHome(launcher, info)
        if (!canUninstall && !canRemove) return

        val label = labelOf(info)
        val actions = buildList {
            if (canUninstall) {
                add(
                    IosAlert.Action(launcher.getString(R.string.ios_alert_delete_app), IosAlert.Style.DESTRUCTIVE) {
                        uninstall(launcher, info)
                    },
                )
            }
            if (canRemove) {
                add(
                    IosAlert.Action(launcher.getString(R.string.ios_alert_remove_from_home)) {
                        removeFromHome(launcher, view, info)
                    },
                )
            }
            add(IosAlert.Action(launcher.getString(R.string.ios_alert_cancel), IosAlert.Style.BOLD))
        }
        show(
            launcher,
            view,
            title = if (label != null) {
                launcher.getString(R.string.ios_alert_remove_title, label)
            } else {
                launcher.getString(R.string.ios_alert_remove_title_generic)
            },
            message = if (isApp && canRemove) launcher.getString(R.string.ios_remove_app_message) else null,
            actions = actions,
        )
    }

    /**
     * "Delete App" from the App Library: Android's own uninstall confirmation, which plays the
     * part of the reference design's "Delete “App”?" alert (see the class documentation).
     */
    @JvmStatic
    fun deleteApp(launcher: Launcher, info: ItemInfo) {
        if (canUninstall(launcher, info)) uninstall(launcher, info)
    }

    /** "Remove Folder?": removes the folder and its icons; the apps stay in the App Library. */
    @JvmStatic
    fun showRemoveFolder(launcher: Launcher, icon: FolderIcon) {
        if (launcher.isFinishing || launcher.isDestroyed || isShowing()) return
        val info = icon.tag as? FolderInfo ?: return
        if (!canRemoveFromHome(launcher, info)) return
        val label = info.title?.toString()?.takeIf { it.isNotBlank() }
        show(
            launcher,
            icon,
            title = if (label != null) {
                launcher.getString(R.string.ios_remove_folder_title, label)
            } else {
                launcher.getString(R.string.ios_remove_folder_title_generic)
            },
            message = launcher.getString(R.string.ios_remove_folder_message),
            actions = listOf(
                IosAlert.Action(launcher.getString(R.string.ios_remove_folder_action), IosAlert.Style.DESTRUCTIVE) {
                    removeFromHome(launcher, icon, info)
                },
                IosAlert.Action(launcher.getString(R.string.ios_alert_cancel), IosAlert.Style.BOLD),
            ),
        )
    }

    /** "Remove Widget?": removes the widget from the home screen (and frees its widget id). */
    @JvmStatic
    fun showRemoveWidget(launcher: Launcher, view: View, info: LauncherAppWidgetInfo) {
        if (launcher.isFinishing || launcher.isDestroyed || isShowing()) return
        if (!canRemoveFromHome(launcher, info)) return
        val label = widgetLabel(launcher, view, info)
        show(
            launcher,
            view,
            title = if (label != null) {
                launcher.getString(R.string.ios_remove_widget_title, label)
            } else {
                launcher.getString(R.string.ios_remove_widget_title_generic)
            },
            message = launcher.getString(R.string.ios_remove_widget_message),
            actions = listOf(
                IosAlert.Action(launcher.getString(R.string.ios_remove_widget_action), IosAlert.Style.DESTRUCTIVE) {
                    removeFromHome(launcher, view, info)
                },
                IosAlert.Action(launcher.getString(R.string.ios_alert_cancel), IosAlert.Style.BOLD),
            ),
        )
    }

    private fun show(
        launcher: Launcher,
        view: View,
        title: CharSequence,
        message: CharSequence?,
        actions: List<IosAlert.Action>,
    ) {
        try {
            val dialog = IosAlert.create(launcher, title, message, actions)
            dialog.setOnDismissListener {
                if (current?.get() === dialog) current = null
            }
            current = WeakReference(dialog)
            IosAlert.show(dialog)
            // A light tick as the alert pops up, like the reference design.
            IosHaptics.tick(view)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show the remove alert", e)
        }
    }

    private fun labelOf(info: ItemInfo): String? =
        info.title?.toString()?.takeIf { it.isNotBlank() }
            ?: info.contentDescription?.toString()?.takeIf { it.isNotBlank() }

    /** The widget's name as the widget picker shows it, else its app's name. */
    private fun widgetLabel(context: Context, view: View, info: LauncherAppWidgetInfo): String? {
        val pm = context.packageManager
        val provider = runCatching { (view as? LauncherAppWidgetHostView)?.appWidgetInfo }.getOrNull()
        (provider as? LauncherAppWidgetProviderInfo)?.let { widget ->
            runCatching { widget.getLabel(pm) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val pkg = info.providerName?.packageName ?: return null
        return runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** Same eligibility rules as Launcher3's "Uninstall" drop target: no system apps. */
    @JvmStatic
    fun canUninstall(context: Context, info: ItemInfo): Boolean {
        if (info.itemType != LauncherSettings.Favorites.ITEM_TYPE_APPLICATION) return false
        return runCatching {
            val restrictions = context.getSystemService(UserManager::class.java)
                ?.getUserRestrictions(info.user)
            if (restrictions != null &&
                (
                    restrictions.getBoolean(UserManager.DISALLOW_APPS_CONTROL, false) ||
                        restrictions.getBoolean(UserManager.DISALLOW_UNINSTALL_APPS, false)
                    )
            ) {
                return@runCatching false
            }
            if (info is ItemInfoWithIcon) {
                val flags = info.runtimeStatusFlags
                if ((flags and ItemInfoWithIcon.FLAG_SYSTEM_MASK) != 0 &&
                    (flags and ItemInfoWithIcon.FLAG_SYSTEM_NO) == 0
                ) {
                    return@runCatching false
                }
            }
            SecondaryDropTarget.getUninstallTarget(context, info) != null
        }.getOrDefault(false)
    }

    /**
     * Whether [info] (on the home screen, in the dock or in a folder there) may be removed from
     * the home screen: not with Lawnchair's "Lock home screen", and apps and folders not with its
     * deck layout, which keeps every app on the home screen (its Remove drop target is a no-op).
     */
    @JvmStatic
    fun canRemoveFromHome(context: Context, info: ItemInfo): Boolean {
        val onHome = info.container == LauncherSettings.Favorites.CONTAINER_DESKTOP ||
            info.container == LauncherSettings.Favorites.CONTAINER_HOTSEAT ||
            (info is WorkspaceItemInfo && info.container >= 0)
        if (!onHome) return false
        val prefs = runCatching { PreferenceManager2.getInstance(context) }.getOrNull() ?: return false
        if (runCatching { prefs.lockHomeScreen.firstBlocking() }.getOrDefault(false)) return false
        val keptByDeck = info.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPLICATION ||
            info.itemType == LauncherSettings.Favorites.ITEM_TYPE_FOLDER
        return !(keptByDeck && runCatching { prefs.deckLayout.firstBlocking() }.getOrDefault(false))
    }

    /**
     * Launches the system uninstall flow (Intent.ACTION_DELETE with a package: URI), which asks
     * for confirmation itself.
     */
    private fun uninstall(launcher: Launcher, info: ItemInfo) {
        try {
            SecondaryDropTarget.performUninstall(
                launcher,
                SecondaryDropTarget.getUninstallTarget(launcher, info),
                info,
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start uninstall for $info", e)
        }
    }

    /**
     * Removes only the home screen item (an icon, also from its folder; a folder with its icons; a
     * widget), like dropping it on "Remove"
     * (DeleteDropTarget -> DropTargetHandler.onAccessibilityDelete -> Launcher.removeItem).
     */
    private fun removeFromHome(launcher: Launcher, view: View, info: ItemInfo) {
        // The item may have been moved/removed/rebound while the dialog was showing.
        if (view.tag !== info || view.parent == null || !canRemoveFromHome(launcher, info)) return
        try {
            launcher.dropTargetHandler.onAccessibilityDelete(
                view,
                info,
                launcher.getString(R.string.item_removed),
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove $info", e)
        }
    }
}

/**
 * Builds Orchard alerts: a small rounded, translucent card with a centered title, an
 * optional message, and full-width actions stacked below hairline dividers.
 * Used by [RemoveAppDialog] and the wallpaper offer ([IosWallpaper]).
 *
 * With Liquid Glass on ([IosGlass]), the reference alert instead: a rounder glass card (with a real
 * blur of what is behind it where the device allows cross-window blur), leading-aligned title and
 * message, and capsule buttons (side by side for two short actions, stacked otherwise).
 */
internal object IosAlert {

    enum class Style { DEFAULT, BOLD, DESTRUCTIVE }

    class Action(
        val text: CharSequence,
        val style: Style = Style.DEFAULT,
        val onClick: () -> Unit = {},
    )

    /**
     * Creates (but doesn't show) the alert. Every action dismisses it before running.
     */
    fun create(
        activity: BaseActivity,
        title: CharSequence,
        message: CharSequence?,
        actions: List<Action>,
    ): Dialog {
        if (IosGlass.isEnabled(activity)) return createGlass(activity, title, message, actions)
        val colors = Palette.of(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(value: Float) = (value * density).roundToInt()

        val dialog = Dialog(activity, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(colors.background)
            }
            clipToOutline = true
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(19f), dp(16f), dp(17f))
        }
        header.addView(
            TextView(activity).apply {
                text = title
                setTextColor(colors.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
            },
        )
        if (!message.isNullOrEmpty()) {
            header.addView(
                TextView(activity).apply {
                    text = message
                    setTextColor(colors.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(2f), 0, 0)
                },
            )
        }
        root.addView(header)

        actions.forEach { action ->
            root.addView(
                View(activity).apply { setBackgroundColor(colors.divider) },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    max(1, (0.5f * density).roundToInt()),
                ),
            )
            root.addView(
                TextView(activity).apply {
                    text = action.text
                    setTextColor(if (action.style == Style.DESTRUCTIVE) colors.destructive else colors.accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    typeface = if (action.style == Style.BOLD) {
                        Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    } else {
                        Typeface.DEFAULT
                    }
                    gravity = Gravity.CENTER
                    minHeight = dp(44f)
                    setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
                    background = RippleDrawable(
                        ColorStateList.valueOf(colors.ripple),
                        null,
                        ColorDrawable(Color.WHITE),
                    )
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        IosHaptics.tick(it)
                        dialog.dismiss()
                        action.onClick()
                    }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }

        dialog.setContentView(root)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        // No EVENT_DESTROYED callback here: BaseActivity never removes those, so one per alert
        // would pile up. The window manager tears the dialog down with the activity anyway.

        dialog.window?.apply {
            // Drop the platform dialog frame; the rounded card is drawn by `root`.
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.3f)
        }
        return dialog
    }

    /** Shows [dialog] at the reference alert width. */
    fun show(dialog: Dialog) {
        dialog.show()
        val res = dialog.context.resources
        val width = if (IosGlass.isEnabled(dialog.context)) {
            res.getDimensionPixelSize(R.dimen.ios_glass_alert_width)
        } else {
            (270f * res.displayMetrics.density).roundToInt()
        }
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** The reference design (Liquid Glass) alert, see the class documentation. */
    private fun createGlass(
        activity: BaseActivity,
        title: CharSequence,
        message: CharSequence?,
        actions: List<Action>,
    ): Dialog {
        val colors = Palette.of(activity)
        val res = activity.resources
        val density = res.displayMetrics.density
        fun dp(value: Float) = (value * density).roundToInt()

        // Translucent window: needed for the background blur behind the card (Android 12+).
        val dialog = Dialog(activity, R.style.ios_glass_alert)
        val blurBehind = IosGlass.canBlurBehindWindows(activity)
        val cornerRadius = res.getDimension(R.dimen.ios_glass_alert_corner_radius)
        val card = GlassDrawable(activity, cornerRadius, GlassStyle.MENU).apply {
            // Over the dimmed screen; without a real blur behind, close to opaque for legibility.
            backdropLuma = GLASS_BACKDROP_LUMA
            if (!blurBehind) tintBoost = GLASS_NO_BLUR_TINT_BOOST
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), dp(22f), dp(22f), dp(18f))
        }
        root.addView(
            TextView(activity).apply {
                text = title
                setTextColor(colors.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.START
            },
        )
        if (!message.isNullOrEmpty()) {
            root.addView(
                TextView(activity).apply {
                    text = message
                    setTextColor(colors.secondaryText)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    gravity = Gravity.START
                    setPadding(0, dp(6f), 0, 0)
                },
            )
        }

        val sideBySide = actions.size == 2 && actions.all { it.text.length <= SIDE_BY_SIDE_MAX_CHARS }
        val buttons = LinearLayout(activity).apply {
            orientation = if (sideBySide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        val gap = dp(8f)
        val buttonHeight = dp(GLASS_BUTTON_HEIGHT_DP)
        actions.forEachIndexed { index, action ->
            val button = TextView(activity).apply {
                text = action.text
                setTextColor(if (action.style == Style.DESTRUCTIVE) colors.destructive else colors.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = if (action.style == Style.BOLD) {
                    Typeface.create("sans-serif-medium", Typeface.NORMAL)
                } else {
                    Typeface.DEFAULT
                }
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                // Long labels in a narrow (side-by-side) button shrink instead of being cut.
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    this, 12, 17, 1, TypedValue.COMPLEX_UNIT_SP,
                )
                setPadding(dp(16f), 0, dp(16f), 0)
                background = RippleDrawable(
                    ColorStateList.valueOf(colors.ripple),
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        this.cornerRadius = buttonHeight / 2f
                        setColor(colors.buttonFill)
                    },
                    null,
                )
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    IosHaptics.tick(it)
                    dialog.dismiss()
                    action.onClick()
                }
            }
            val lp = if (sideBySide) {
                LinearLayout.LayoutParams(0, buttonHeight, 1f).apply {
                    if (index > 0) marginStart = gap
                }
            } else {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, buttonHeight).apply {
                    if (index > 0) topMargin = gap
                }
            }
            buttons.addView(button, lp)
        }
        root.addView(
            buttons,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(20f)
            },
        )

        dialog.setContentView(root)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.let { window ->
            window.setDimAmount(GLASS_DIM)
            IosGlass.styleDialogWindow(window, card, res.getDimensionPixelSize(R.dimen.ios_glass_alert_blur_radius))
        }
        return dialog
    }

    private const val GLASS_BUTTON_HEIGHT_DP = 48f
    private const val SIDE_BY_SIDE_MAX_CHARS = 9
    private const val GLASS_BACKDROP_LUMA = 0.25f
    private const val GLASS_NO_BLUR_TINT_BOOST = 0.7f
    private const val GLASS_DIM = 0.25f

    private class Palette(
        val background: Int,
        val text: Int,
        val divider: Int,
        val accent: Int,
        val destructive: Int,
        val ripple: Int,
        /** Liquid Glass alert: message text and the capsule buttons' fill. */
        val secondaryText: Int,
        val buttonFill: Int,
    ) {
        companion object {
            fun of(context: Context): Palette {
                val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
                return if (night) {
                    Palette(
                        background = 0xF52C2C2E.toInt(),
                        text = Color.WHITE,
                        divider = 0x99545458.toInt(),
                        accent = 0xFF0A84FF.toInt(),
                        destructive = 0xFFFF453A.toInt(),
                        ripple = 0x29FFFFFF,
                        secondaryText = 0xB3FFFFFF.toInt(),
                        buttonFill = 0x3D767680,
                    )
                } else {
                    Palette(
                        background = 0xF5F2F2F7.toInt(),
                        text = Color.BLACK,
                        divider = 0x4D3C3C43,
                        accent = 0xFF007AFF.toInt(),
                        destructive = 0xFFFF3B30.toInt(),
                        ripple = 0x1F000000,
                        secondaryText = 0xB33C3C43.toInt(),
                        buttonFill = 0x29787880,
                    )
                }
            }
        }
    }
}
