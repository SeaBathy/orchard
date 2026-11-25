package app.lawnchair.ios.widgets

import android.content.Context
import android.graphics.Color
import androidx.annotation.DrawableRes
import com.android.launcher3.R

/** How a widget's tile looks in the "Edit Stack" sheet. */
internal class SmartStackTile(
    val background: Int,
    @DrawableRes val glyphRes: Int,
    val glyphTint: Int?,
    val calendarDay: Boolean = false,
    val clockFace: Boolean = false,
)

/**
 * The editing model behind the "Edit Stack" sheet ([app.lawnchair.ios.IosSmartStackEditor]) of
 * the Smart Stack [appWidgetId]: its widgets in order and Smart Rotate. Changes are saved through
 * [IosSmartStack] (which tells the stack to update) as they happen; a drag is saved once it ends
 * ([commitOrder]).
 */
internal class IosSmartStackEditing(private val context: Context, private val appWidgetId: Int) {

    /** A widget of the list; [index] identifies it for [add]. */
    class Entry(val page: SmartStackPage, val label: String, val tile: SmartStackTile) {
        val index: Int get() = page.ordinal
    }

    private val config = IosSmartStack.config(context, appWidgetId)

    /** The stack's widgets, top to bottom. */
    val pages: MutableList<Entry> = config.pages.map(::entry).toMutableList()

    var smartRotate: Boolean = config.smartRotate
        private set

    private var orderDirty = false

    /** Orchard's widgets the stack doesn't hold. */
    fun missingPages(): List<Entry> =
        SmartStackPage.values().filter { page -> pages.none { it.page == page } }.map(::entry)

    /** Adds the widget [index] (see [Entry.index]) at the end of the stack. */
    fun add(index: Int) {
        val page = SmartStackPage.values().getOrNull(index) ?: return
        if (pages.any { it.page == page }) return
        pages += entry(page)
        save()
    }

    /** Takes the widget at [position] out of the stack; the last one stays. */
    fun remove(position: Int) {
        if (pages.size <= 1 || position !in pages.indices) return
        pages.removeAt(position)
        save()
    }

    /** Moves a widget while it is dragged; saved by [commitOrder]. */
    fun move(from: Int, to: Int) {
        if (from !in pages.indices || to !in pages.indices || from == to) return
        pages.add(to, pages.removeAt(from))
        orderDirty = true
    }

    fun commitOrder() {
        if (!orderDirty) return
        orderDirty = false
        save()
    }

    fun setSmartRotate(enabled: Boolean) {
        smartRotate = enabled
        IosSmartStack.setSmartRotate(context, appWidgetId, enabled)
    }

    private fun save() {
        IosSmartStack.savePages(context, appWidgetId, pages.map { it.page })
    }

    private fun entry(page: SmartStackPage) = Entry(page, context.getString(page.labelRes), tileOf(page))

    private fun tileOf(page: SmartStackPage): SmartStackTile = when (page) {
        SmartStackPage.WEATHER -> SmartStackTile(WEATHER_BLUE, R.drawable.ios_weather_ic_cloud_sun, null)
        SmartStackPage.CALENDAR -> SmartStackTile(Color.WHITE, 0, null, calendarDay = true)
        SmartStackPage.BATTERY -> SmartStackTile(BATTERY_GREEN, R.drawable.ios_widget_battery_phone, Color.WHITE)
        SmartStackPage.CLOCK -> SmartStackTile(Color.BLACK, 0, null, clockFace = true)
    }

    private companion object {
        const val WEATHER_BLUE = 0xFF3E8EF0.toInt()
        const val BATTERY_GREEN = 0xFF34C759.toInt()
    }
}
