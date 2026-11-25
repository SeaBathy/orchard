package app.lawnchair.ios.widgets

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import android.widget.RemoteViews
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import androidx.core.content.edit
import app.lawnchair.ios.weather.WeatherStore
import com.android.launcher3.R
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The widgets a Smart Stack can hold: Orchard's own widgets. */
internal enum class SmartStackPage(val key: String, @StringRes val labelRes: Int) {
    WEATHER("weather", R.string.ios_widget_weather_label),
    CALENDAR("calendar", R.string.ios_widget_calendar_label),
    BATTERY("battery", R.string.ios_widget_battery_label),
    CLOCK("clock", R.string.ios_widget_clock_label),
    ;

    companion object {
        fun fromKey(key: String?): SmartStackPage? = values().firstOrNull { it.key == key }
    }
}

/** What a Smart Stack shows: its widgets in order, whether Smart Rotate is on, the last shown one. */
internal class SmartStackConfig(
    val pages: List<SmartStackPage>,
    val smartRotate: Boolean,
    val current: SmartStackPage?,
)

/**
 * The Smart Stack: several of Orchard's widgets ([SmartStackPage]) in one widget, swiped
 * through vertically, optionally rotated by the time of day ("Smart Rotate": Weather / Calendar in
 * the morning, Batteries during the day, Clock in the evening).
 *
 * It is a regular app widget ([IosSmartStackWidgetProvider], small and medium) so it is in the
 * widget gallery, persists with the home screen and can be resized. Orchard's widget hosts (the
 * home screen and the Today View) don't show its RemoteViews but draw it themselves
 * ([IosSmartStackView]): each page is the RemoteViews of the matching Orchard widget, applied
 * locally, so the stack can follow the finger with a spring and show its page dots. Other hosts
 * get the current page as plain RemoteViews.
 *
 * The configuration of each stack (by app widget id) lives in a private SharedPreferences file and
 * is edited from the stack's long-press menu ("Edit Stack", [app.lawnchair.ios.IosSmartStackEditor]).
 */
internal object IosSmartStack {

    private const val TAG = "IosSmartStack"
    private const val PREFS_NAME = "ios_smart_stacks"
    private const val PREFIX_PAGES = "pages:"
    private const val PREFIX_ROTATE = "rotate:"
    private const val PREFIX_CURRENT = "current:"

    /** [Listener] argument: every stack changed (e.g. new weather data). */
    const val ALL_STACKS = -1

    /** In the order of the day: what Smart Rotate shows from the morning on. */
    val DEFAULT_PAGES = listOf(SmartStackPage.WEATHER, SmartStackPage.CALENDAR, SmartStackPage.BATTERY, SmartStackPage.CLOCK)

    private val PROVIDERS = listOf(IosSmartStackWidgetProvider::class.java, IosSmartStackMediumWidgetProvider::class.java)

    fun interface Listener {
        /** [appWidgetId] changed (configuration or data), or [ALL_STACKS]. Main thread. */
        fun onSmartStackChanged(appWidgetId: Int)
    }

    private val listeners = LinkedHashSet<Listener>()

    // region Providers

    fun isSmartStackProvider(context: Context, provider: ComponentName?): Boolean =
        provider != null && provider.packageName == context.packageName &&
            PROVIDERS.any { it.name == provider.className }

    /** Every Smart Stack, in any of Orchard's widget hosts. */
    fun stackIds(context: Context): IntArray =
        PROVIDERS.map { IosWidgetUtils.appWidgetIds(context, it) }.fold(IntArray(0)) { all, ids -> all + ids }

    /** The stacks showing the Weather widget (their place / forecast is kept up to date). */
    fun weatherStackIds(context: Context): IntArray =
        stackIds(context).filter { SmartStackPage.WEATHER in config(context, it).pages }.toIntArray()

    /** Wide (medium) pages for a stack this size, else the small widgets. */
    fun isWide(width: Int, height: Int): Boolean = height > 0 && width >= height * WIDE_RATIO

    private const val WIDE_RATIO = 1.5f

    // endregion

    // region Configuration

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun config(context: Context, appWidgetId: Int): SmartStackConfig {
        val prefs = prefs(context)
        val pages = prefs.getString(PREFIX_PAGES + appWidgetId, null)
            ?.split(',')
            ?.mapNotNull { SmartStackPage.fromKey(it) }
            ?.distinct()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_PAGES
        return SmartStackConfig(
            pages = pages,
            smartRotate = prefs.getBoolean(PREFIX_ROTATE + appWidgetId, true),
            current = SmartStackPage.fromKey(prefs.getString(PREFIX_CURRENT + appWidgetId, null)),
        )
    }

    /** Saves the widgets of a stack, in order (at least one). */
    fun savePages(context: Context, appWidgetId: Int, pages: List<SmartStackPage>) {
        if (pages.isEmpty()) return
        prefs(context).edit { putString(PREFIX_PAGES + appWidgetId, pages.distinct().joinToString(",") { it.key }) }
        notifyChanged(context, appWidgetId)
        // A Weather page needs a forecast for the stack's place.
        if (SmartStackPage.WEATHER in pages) IosWeatherWidgetProvider.requestUpdate(context)
    }

    fun setSmartRotate(context: Context, appWidgetId: Int, enabled: Boolean) {
        prefs(context).edit { putBoolean(PREFIX_ROTATE + appWidgetId, enabled) }
        notifyChanged(context, appWidgetId)
    }

    /** Remembers the page a stack shows (after a swipe or a rotation), for the next start. */
    fun setCurrent(context: Context, appWidgetId: Int, page: SmartStackPage) {
        prefs(context).edit { putString(PREFIX_CURRENT + appWidgetId, page.key) }
    }

    fun delete(context: Context, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        prefs(context).edit {
            appWidgetIds.forEach { id ->
                remove(PREFIX_PAGES + id)
                remove(PREFIX_ROTATE + id)
                remove(PREFIX_CURRENT + id)
            }
        }
    }

    /** Widgets restored from a backup get new ids. */
    fun move(context: Context, oldIds: IntArray, newIds: IntArray) {
        val prefs = prefs(context)
        val all = prefs.all
        prefs.edit {
            for (i in oldIds.indices) {
                if (i >= newIds.size) break
                for (prefix in arrayOf(PREFIX_PAGES, PREFIX_ROTATE, PREFIX_CURRENT)) {
                    val value = all[prefix + oldIds[i]] ?: continue
                    remove(prefix + oldIds[i])
                    when (value) {
                        is String -> putString(prefix + newIds[i], value)
                        is Boolean -> putBoolean(prefix + newIds[i], value)
                    }
                }
            }
        }
    }

    // endregion

    // region Change notifications

    @MainThread
    fun addListener(listener: Listener) {
        listeners += listener
    }

    @MainThread
    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    /**
     * Tells the stacks drawn by the launcher to rebuild their pages, and re-renders the plain
     * RemoteViews of the stacks for other hosts. Any thread.
     */
    fun notifyChanged(context: Context, appWidgetId: Int = ALL_STACKS) {
        MAIN_EXECUTOR.execute { ArrayList(listeners).forEach { it.onSmartStackChanged(appWidgetId) } }
        IosSmartStackWidgetProvider.requestUpdate(context)
    }

    // endregion

    // region Pages

    /**
     * The RemoteViews of [page] in the stack [appWidgetId]: the matching Orchard widget, medium
     * when [wide] (the small Calendar and Batteries widgets then get the medium card). May query
     * content providers: not on the main thread.
     */
    @WorkerThread
    fun buildPage(context: Context, appWidgetId: Int, page: SmartStackPage, wide: Boolean): RemoteViews = when (page) {
        SmartStackPage.CLOCK ->
            if (wide) IosDigitalClockWidgetProvider.buildViews(context) else IosClockWidgetProvider.buildViews(context)
        SmartStackPage.CALENDAR -> IosCalendarWidgetProvider.buildCurrentViews(context).also { if (wide) widen(it) }
        SmartStackPage.BATTERY -> IosBatteryWidgetProvider.buildCurrentViews(context).also { if (wide) widen(it) }
        SmartStackPage.WEATHER -> buildWeather(context, appWidgetId, wide)
    }

    /** The widget layouts align their card to ios_widget_card_bounds: give it medium proportions. */
    private fun widen(views: RemoteViews) {
        views.setImageViewResource(R.id.ios_widget_card_bounds, R.drawable.ios_widget_card_bounds_medium)
    }

    /**
     * The Weather widget for the stack's own place (chosen from its "Tap to set location", like a
     * Weather widget; the last chosen place until then). Forecasts are downloaded by
     * [IosWeatherWidgetProvider], which also handles the stacks showing Weather.
     */
    private fun buildWeather(context: Context, appWidgetId: Int, wide: Boolean): RemoteViews {
        val store = WeatherStore(context)
        val settings = store.settings(appWidgetId) ?: store.lastSettings()
        val forecast = settings?.let { runCatching { store.forecast(it.place.key) }.getOrNull() }
        return IosWeatherWidgetViews.build(
            context = context,
            appWidgetId = appWidgetId,
            medium = wide,
            settings = settings,
            forecast = forecast,
            updating = false,
            now = System.currentTimeMillis(),
            openWeatherApp = { IosWeatherWidgetViews.weatherAppPendingIntent(context) },
        )
    }

    /** The page Smart Rotate shows at [hour] (0-23), if the stack has one for that time. */
    fun preferredPage(pages: List<SmartStackPage>, hour: Int): SmartStackPage? {
        val order = when (hour) {
            in 5..8 -> listOf(SmartStackPage.WEATHER, SmartStackPage.CALENDAR)
            in 9..11 -> listOf(SmartStackPage.CALENDAR, SmartStackPage.WEATHER)
            in 12..17 -> listOf(SmartStackPage.BATTERY)
            else -> listOf(SmartStackPage.CLOCK)
        }
        return order.firstOrNull { it in pages }
    }

    fun currentHour(): Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

    /** The page a stack starts on: Smart Rotate's pick, else the last shown one, else the first. */
    fun initialPage(config: SmartStackConfig): SmartStackPage {
        if (config.smartRotate) preferredPage(config.pages, currentHour())?.let { return it }
        return config.current?.takeIf { it in config.pages } ?: config.pages.first()
    }

    /**
     * The page dots as a bitmap (for the plain RemoteViews): [count] dots in a column, [active]
     * opaque, dark ones over light wallpapers.
     */
    fun drawDots(context: Context, count: Int, active: Int, dark: Boolean): Bitmap? {
        if (count < 2) return null
        val density = context.resources.displayMetrics.density
        val radius = DOT_RADIUS_DP * density
        val spacing = DOT_SPACING_DP * density
        val width = ceil(radius * 2 + 2).toInt()
        val height = ceil((count - 1) * spacing + radius * 2 + 2).toInt()
        return try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val color = if (dark) Color.BLACK else Color.WHITE
            for (i in 0 until count) {
                paint.color = color
                paint.alpha = ((if (i == active) 1f else INACTIVE_DOT_ALPHA) * 255).roundToInt()
                canvas.drawCircle(width / 2f, 1 + radius + i * spacing, radius, paint)
            }
            bitmap
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't draw the page dots", e)
            null
        }
    }

    const val DOT_RADIUS_DP = 2.5f
    const val DOT_SPACING_DP = 8f
    const val INACTIVE_DOT_ALPHA = 0.35f

    // endregion

    /** The Smart Stack app widget ids, with whether they're the medium (wide) ones. */
    fun idsByProvider(context: Context): List<Pair<IntArray, Boolean>> = listOf(
        IosWidgetUtils.appWidgetIds(context, IosSmartStackWidgetProvider::class.java) to false,
        IosWidgetUtils.appWidgetIds(context, IosSmartStackMediumWidgetProvider::class.java) to true,
    )
}
