package app.lawnchair.ios.today

import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.os.Build
import app.lawnchair.preferences.PreferenceManager
import kotlin.math.ceil
import kotlin.math.max

/** One slot of the Today View, in display order. */
internal sealed class TodayEntry {

    /** A widget bound to [TodayWidgetHost]. */
    data class Widget(val appWidgetId: Int) : TodayEntry()

    /**
     * A widget the launcher isn't allowed to bind yet (the system asks the user first). Shown as a
     * card with an "Add" button that starts the bind flow, instead of popping the system dialog
     * up unprompted.
     */
    data class Placeholder(val provider: ComponentName) : TodayEntry()

    fun serialize(): String = when (this) {
        is Widget -> WIDGET_PREFIX + appWidgetId
        is Placeholder -> PLACEHOLDER_PREFIX + provider.flattenToString()
    }

    companion object {
        private const val WIDGET_PREFIX = "w:"
        private const val PLACEHOLDER_PREFIX = "p:"

        fun parse(token: String): TodayEntry? = when {
            token.startsWith(WIDGET_PREFIX) ->
                token.substring(WIDGET_PREFIX.length).toIntOrNull()?.let { Widget(it) }
            token.startsWith(PLACEHOLDER_PREFIX) ->
                ComponentName.unflattenFromString(token.substring(PLACEHOLDER_PREFIX.length))?.let { Placeholder(it) }
            else -> null
        }
    }
}

/**
 * Persists the Today View widget list (app widget ids and order) in
 * [PreferenceManager.iosTodayWidgets].
 */
internal class TodayWidgetStore(context: Context) {

    private val prefs = PreferenceManager.getInstance(context)

    /** False until the default widgets were added once (afterwards an empty list stays empty). */
    val isInitialized: Boolean get() = prefs.iosTodayWidgetsInitialized.get()

    fun load(): MutableList<TodayEntry> =
        prefs.iosTodayWidgets.get()
            .split(SEPARATOR)
            .mapNotNullTo(ArrayList<TodayEntry>()) { TodayEntry.parse(it.trim()) }

    fun save(entries: List<TodayEntry>) {
        prefs.iosTodayWidgets.set(entries.joinToString(SEPARATOR) { it.serialize() })
        if (!prefs.iosTodayWidgetsInitialized.get()) prefs.iosTodayWidgetsInitialized.set(true)
    }

    private companion object {
        const val SEPARATOR = ","
    }
}

/**
 * reference widget sizes: small (2 per row), medium (full width, small height), large (full width,
 * 2 rows), plus banner (full width, half a row) for one row high Android widgets (search bars...).
 */
internal enum class TodaySize { SMALL, MEDIUM, LARGE, BANNER }

/** The Today View size of a widget, from its home screen cell span. */
internal fun todaySizeOf(context: Context, info: AppWidgetProviderInfo): TodaySize {
    val density = context.resources.displayMetrics.density
    var columns = 0
    var rows = 0
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        columns = info.targetCellWidth
        rows = info.targetCellHeight
    }
    // minWidth / minHeight are in pixels.
    if (columns <= 0) columns = cellsFor(info.minWidth / density)
    if (rows <= 0) rows = cellsFor(info.minHeight / density)
    return when {
        rows >= 3 -> TodaySize.LARGE
        columns >= 3 && rows <= 1 -> TodaySize.BANNER
        columns >= 3 -> TodaySize.MEDIUM
        else -> TodaySize.SMALL
    }
}

/** Home screen cells needed for a size in dp (the classic `70 × n − 30` rule). */
private fun cellsFor(dp: Float): Int = max(1, ceil((dp + 30f) / 70f - 0.05f).toInt())
