package app.lawnchair.ios

import android.content.ComponentName
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.UserHandle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.annotation.FontRes
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import app.lawnchair.theme.UiColorMode
import com.android.launcher3.R
import com.android.launcher3.model.WidgetItem
import com.android.launcher3.util.Themes
import com.android.launcher3.widget.model.WidgetsListBaseEntry
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Look and data helpers of the Orchard widget gallery: the launcher's widget picker
 * ([com.android.launcher3.widget.picker.WidgetsFullSheet]) restyled as the reference design's "Add Widget" sheet,
 * with a featured section ([IosWidgetGalleryFeaturedView]), a grouped list of apps and a per-app
 * page ([IosWidgetGalleryAppPage]).
 *
 * Colours follow the widget sheet's theme (light #F2F2F7 / dark #1C1C1E sheet), resolved from the
 * themed context like the rest of the launcher instead of the system night mode.
 */
object IosWidgetGallery {

    /** The Orchard widgets, featured first in this order (the Smart Stack first, like the reference design). */
    private val FEATURED_PROVIDER_CLASSES = listOf(
        "app.lawnchair.ios.widgets.IosSmartStackWidgetProvider",
        "app.lawnchair.ios.widgets.IosCalendarWidgetProvider",
        "app.lawnchair.ios.widgets.IosWeatherWidgetProvider",
        "app.lawnchair.ios.widgets.IosClockWidgetProvider",
        "app.lawnchair.ios.widgets.IosBatteryWidgetProvider",
        "app.lawnchair.ios.widgets.IosDigitalClockWidgetProvider",
        "app.lawnchair.ios.widgets.IosContactsWidgetProvider",
        "app.lawnchair.ios.widgets.IosPhotosWidgetProvider",
        "app.lawnchair.ios.widgets.IosMusicWidgetProvider",
    )

    /** Featured widgets: the Orchard ones, then (if any) the system's recommendations. */
    private const val MAX_FEATURED = 10

    private const val SHEET_LIGHT = 0xFFF2F2F7.toInt()
    private const val SHEET_DARK = 0xFF1C1C1E.toInt()
    private const val ROW_LIGHT = 0xFFFFFFFF.toInt()
    private const val ROW_DARK = 0xFF2C2C2E.toInt()
    private const val ROW_PRESSED_LIGHT = 0xFFD1D1D6.toInt()
    private const val ROW_PRESSED_DARK = 0xFF3A3A3C.toInt()
    private const val SEPARATOR_LIGHT = 0xFFC6C6C8.toInt()
    private const val SEPARATOR_DARK = 0xFF38383A.toInt()
    private const val LABEL_LIGHT = 0xFF000000.toInt()
    private const val LABEL_DARK = 0xFFFFFFFF.toInt()
    private const val SECONDARY_LIGHT = 0x993C3C43.toInt()
    private const val SECONDARY_DARK = 0x99EBEBF5.toInt()
    private const val TERTIARY_LIGHT = 0x4D3C3C43
    private const val TERTIARY_DARK = 0x4DEBEBF5
    private const val FILL_LIGHT = 0x1F767680
    private const val FILL_DARK = 0x3D767680
    private const val SEGMENT_LIGHT = 0xFFFFFFFF.toInt()
    private const val SEGMENT_DARK = 0xFF636366.toInt()
    private const val TINT_LIGHT = 0xFF007AFF.toInt()
    private const val TINT_DARK = 0xFF0A84FF.toInt()
    private const val DISABLED_LIGHT = 0xFFD1D1D6.toInt()
    private const val DISABLED_DARK = 0xFF3A3A3C.toInt()

    // region colours

    /**
     * Whether the (widget sheet themed) [context] uses the dark theme. The dark widget theme
     * (WidgetContainerTheme.Dark) derives from AppTheme.Dark, which sets uiColorMode; the light
     * one doesn't set it at all (0 = light), same as the launcher's colour tokens.
     */
    @JvmStatic
    fun isDark(context: Context): Boolean =
        UiColorMode(Themes.getAttrInteger(context, R.attr.uiColorMode)).isDarkTheme

    @JvmStatic @ColorInt
    fun sheetColor(context: Context): Int = if (isDark(context)) SHEET_DARK else SHEET_LIGHT

    @JvmStatic @ColorInt
    fun rowColor(context: Context): Int = if (isDark(context)) ROW_DARK else ROW_LIGHT

    @JvmStatic @ColorInt
    fun labelColor(context: Context): Int = if (isDark(context)) LABEL_DARK else LABEL_LIGHT

    @JvmStatic @ColorInt
    fun secondaryLabelColor(context: Context): Int = if (isDark(context)) SECONDARY_DARK else SECONDARY_LIGHT

    @JvmStatic @ColorInt
    fun tertiaryLabelColor(context: Context): Int = if (isDark(context)) TERTIARY_DARK else TERTIARY_LIGHT

    @JvmStatic @ColorInt
    fun fillColor(context: Context): Int = if (isDark(context)) FILL_DARK else FILL_LIGHT

    @JvmStatic @ColorInt
    fun tintColor(context: Context): Int = if (isDark(context)) TINT_DARK else TINT_LIGHT

    // endregion

    // region fonts and sizes

    @JvmStatic
    fun regular(context: Context): Typeface = font(context, R.font.inter_regular, Typeface.NORMAL)

    @JvmStatic
    fun semiBold(context: Context): Typeface = font(context, R.font.inter_semi_bold, Typeface.BOLD)

    @JvmStatic
    fun bold(context: Context): Typeface = font(context, R.font.inter_bold, Typeface.BOLD)

    private fun font(context: Context, @FontRes id: Int, fallbackStyle: Int): Typeface =
        runCatching { ResourcesCompat.getFont(context, id) }.getOrNull()
            ?: Typeface.create(Typeface.SANS_SERIF, fallbackStyle)

    @JvmStatic
    fun dp(context: Context, value: Float): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private fun dpF(context: Context, value: Float): Float = value * context.resources.displayMetrics.density

    /** Corner radius of the sheet's top corners. */
    @JvmStatic
    fun sheetCornerRadius(context: Context): Float =
        context.resources.getDimension(R.dimen.ios_widget_gallery_sheet_corner_radius)

    // endregion

    // region drawables and view styling

    /** The sheet: rounded top corners, grouped background colour. */
    @JvmStatic
    fun sheetBackground(context: Context): Drawable = GradientDrawable().apply {
        val r = sheetCornerRadius(context)
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        setColor(sheetColor(context))
    }

    /** The small grabber at the top of the sheet. */
    @JvmStatic
    fun grabberBackground(context: Context): Drawable = GradientDrawable().apply {
        cornerRadius = context.resources.getDimension(R.dimen.ios_widget_gallery_grabber_height) / 2f
        setColor(tertiaryLabelColor(context))
    }

    /** The rounded grey "Search Widgets" field. */
    @JvmStatic
    fun searchFieldBackground(context: Context): Drawable = GradientDrawable().apply {
        cornerRadius = context.resources.getDimension(R.dimen.ios_widget_gallery_search_corner_radius)
        setColor(fillColor(context))
    }

    /** Colours and font of the search field's text, hint, magnifier and clear button. */
    @JvmStatic
    fun styleSearchField(editText: TextView, clearButton: ImageView?) {
        val context = editText.context
        editText.setTextColor(labelColor(context))
        editText.setHintTextColor(secondaryLabelColor(context))
        editText.typeface = regular(context)
        editText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        editText.compoundDrawableTintList = ColorStateList.valueOf(secondaryLabelColor(context))
        editText.highlightColor = ColorUtils.setAlphaComponent(tintColor(context), 0x40)
        clearButton?.imageTintList = ColorStateList.valueOf(secondaryLabelColor(context))
    }

    /**
     * Background of a row in the grouped app list: rounded top for the first row, rounded bottom
     * for the last, a hairline separator (from [separatorInsetStart]) between rows and the reference design
     * grey highlight while pressed. Uses the list states set by WidgetsListHeader.
     */
    @JvmStatic
    fun rowBackground(context: Context, separatorInsetStart: Int): Drawable {
        val dark = isDark(context)
        val normal = if (dark) ROW_DARK else ROW_LIGHT
        val pressed = if (dark) ROW_PRESSED_DARK else ROW_PRESSED_LIGHT
        val separator = if (dark) SEPARATOR_DARK else SEPARATOR_LIGHT
        val radius = context.resources.getDimension(R.dimen.ios_widget_gallery_row_corner_radius)
        val hairline = max(1, (0.5f * context.resources.displayMetrics.density).roundToInt())

        fun layer(color: Int, roundTop: Boolean, roundBottom: Boolean, withSeparator: Boolean): Drawable {
            val top = if (roundTop) radius else 0f
            val bottom = if (roundBottom) radius else 0f
            val shape = GradientDrawable().apply {
                cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
                setColor(color)
            }
            if (!withSeparator) return shape
            return LayerDrawable(arrayOf(shape, ColorDrawable(separator))).apply {
                setLayerGravity(1, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
                setLayerHeight(1, hairline)
                setLayerInsetRelative(1, separatorInsetStart, 0, 0, 0)
            }
        }

        val list = StateListDrawable()
        list.setExitFadeDuration(200)
        // state -> (round top, round bottom, separator)
        val positions = listOf(
            android.R.attr.state_single to Triple(true, true, false),
            android.R.attr.state_first to Triple(true, false, true),
            android.R.attr.state_last to Triple(false, true, false),
            android.R.attr.state_middle to Triple(false, false, true),
        )
        for ((state, shape) in positions) {
            list.addState(
                intArrayOf(android.R.attr.state_pressed, state),
                layer(pressed, shape.first, shape.second, shape.third),
            )
            list.addState(intArrayOf(state), layer(normal, shape.first, shape.second, shape.third))
        }
        list.addState(intArrayOf(android.R.attr.state_pressed), layer(pressed, true, true, false))
        list.addState(intArrayOf(), layer(normal, true, true, false))
        return list
    }

    /** Text and chevron colours of an app row. */
    @JvmStatic
    fun styleAppRow(title: TextView, subtitle: TextView?, chevron: ImageView?) {
        val context = title.context
        title.setTextColor(labelColor(context))
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        title.typeface = regular(context)
        subtitle?.let {
            it.setTextColor(secondaryLabelColor(context))
            it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            it.typeface = regular(context)
        }
        chevron?.imageTintList = ColorStateList.valueOf(tertiaryLabelColor(context))
    }

    /**
     * Work profile tabs as two reference segments: a grey track, the selected one with a raised
     * white (dark: grey) thumb.
     */
    @JvmStatic
    fun styleSegmentedTabs(strip: View?, vararg tabs: TextView?) {
        if (strip == null) return
        val context = strip.context
        strip.setBackgroundColor(sheetColor(context))
        val dark = isDark(context)
        val radius = dpF(context, 9f)
        val inset = dp(context, 2f)
        for (tab in tabs) {
            if (tab == null) continue
            val track = GradientDrawable().apply {
                cornerRadius = radius
                setColor(fillColor(context))
            }
            val thumb = GradientDrawable().apply {
                cornerRadius = radius - inset
                setColor(if (dark) SEGMENT_DARK else SEGMENT_LIGHT)
            }
            val selected = LayerDrawable(arrayOf(track, thumb)).apply {
                setLayerInset(1, inset, inset, inset, inset)
            }
            val background = StateListDrawable().apply {
                setEnterFadeDuration(150)
                setExitFadeDuration(150)
                addState(intArrayOf(android.R.attr.state_selected), selected)
                addState(intArrayOf(), track)
            }
            tab.background = background
            tab.setTextColor(labelColor(context))
            tab.typeface = semiBold(context)
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            tab.stateListAnimator = null
        }
    }

    /** The big blue "Add Widget" capsule (darker while pressed, grey when disabled). */
    @JvmStatic
    fun addButtonBackground(context: Context): Drawable {
        val radius = context.resources.getDimension(R.dimen.ios_widget_gallery_add_button_height) / 2f
        val tint = tintColor(context)
        fun capsule(color: Int) = GradientDrawable().apply {
            cornerRadius = radius
            setColor(color)
        }
        return StateListDrawable().apply {
            setExitFadeDuration(150)
            addState(
                intArrayOf(-android.R.attr.state_enabled),
                capsule(if (isDark(context)) DISABLED_DARK else DISABLED_LIGHT),
            )
            addState(intArrayOf(android.R.attr.state_pressed), capsule(ColorUtils.blendARGB(tint, 0xFF000000.toInt(), 0.18f)))
            addState(intArrayOf(), capsule(tint))
        }
    }

    /** Circle behind the app page's back chevron. */
    @JvmStatic
    fun circleButtonBackground(context: Context): Drawable {
        fun oval(color: Int) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        val fill = fillColor(context)
        return StateListDrawable().apply {
            setExitFadeDuration(150)
            addState(
                intArrayOf(android.R.attr.state_pressed),
                oval(ColorUtils.setAlphaComponent(fill, minOf(255, android.graphics.Color.alpha(fill) * 2))),
            )
            addState(intArrayOf(), oval(fill))
        }
    }

    // endregion

    // region data

    /**
     * The featured widgets of [user]: the Orchard widgets (Calendar, Clock, Batteries, Clock
     * (Digital)) first, then the system's recommendations, without duplicates or shortcuts.
     */
    @JvmStatic
    fun featuredWidgets(
        context: Context,
        entries: List<WidgetsListBaseEntry>,
        recommended: List<WidgetItem>,
        user: UserHandle,
    ): List<WidgetItem> {
        val ownPackage = context.packageName
        val own = HashMap<String, WidgetItem>()
        for (entry in entries) {
            if (entry.mPkgItem.packageName != ownPackage || entry.mPkgItem.user != user) continue
            for (item in entry.mWidgets) {
                if (item.widgetInfo == null || item.user != user) continue
                if (item.componentName.packageName != ownPackage) continue
                own.putIfAbsent(item.componentName.className, item)
            }
        }
        val result = ArrayList<WidgetItem>(MAX_FEATURED)
        val seen = HashSet<ComponentName>()
        for (cls in FEATURED_PROVIDER_CLASSES) {
            val item = own[cls] ?: continue
            if (seen.add(item.componentName)) result += item
        }
        for (item in recommended) {
            if (result.size >= MAX_FEATURED) break
            if (item.widgetInfo == null || item.user != user) continue
            if (seen.add(item.componentName)) result += item
        }
        return result
    }

    /** The text under a widget on its app page: its description, else its size class. */
    @JvmStatic
    fun describe(context: Context, item: WidgetItem): CharSequence {
        val description = item.description
        if (!description.isNullOrBlank()) return description
        if (item.isShortcut) return context.getString(R.string.ios_widget_gallery_shortcut)
        return context.getString(
            when {
                item.spanX <= 2 && item.spanY <= 2 -> R.string.ios_widget_gallery_size_small
                item.spanY <= 2 -> R.string.ios_widget_gallery_size_medium
                item.spanY <= 4 && item.spanX <= 4 -> R.string.ios_widget_gallery_size_large
                else -> R.string.ios_widget_gallery_size_extra_large
            },
        )
    }

    // endregion
}
