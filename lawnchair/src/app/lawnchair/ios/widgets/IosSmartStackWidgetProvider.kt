package app.lawnchair.ios.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.WorkerThread
import app.lawnchair.ios.IosWallpaperTone
import app.lawnchair.ios.weather.WeatherStore
import com.android.launcher3.R
import com.android.launcher3.util.Executors.ORDERED_BG_EXECUTOR
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The small (2x2) Smart Stack widget, see [IosSmartStack]. [IosSmartStackMediumWidgetProvider] is
 * the medium (4x2) one.
 *
 * Orchard's own hosts draw stacks themselves ([IosSmartStackView]) and ignore what is rendered
 * here; for any other host this renders the page the stack is on (Smart Rotate's pick for the
 * hour) with the page dots, every 30 minutes and whenever a stack or its data changes.
 */
open class IosSmartStackWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        IosWidgetUtils.runAsync(this, context) { updateAll(it) }
        // Weather pages need a forecast for the stack's place (downloaded by the Weather widgets).
        IosWeatherWidgetProvider.requestUpdate(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        IosWidgetUtils.runAsync(this, context) { updateAll(it) }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        IosSmartStack.delete(context, appWidgetIds)
        WeatherStore(context).deleteSettings(appWidgetIds)
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        IosSmartStack.move(context, oldWidgetIds, newWidgetIds)
        WeatherStore(context).moveSettings(oldWidgetIds, newWidgetIds)
    }

    companion object {
        private const val TAG = "IosSmartStackWidget"

        /** True while an update is queued but hasn't started yet (it covers later requests). */
        private val updateQueued = AtomicBoolean(false)

        /** Re-renders every stack's plain RemoteViews in the background. Any thread. */
        fun requestUpdate(context: Context) {
            if (!updateQueued.compareAndSet(false, true)) return
            val appContext = context.applicationContext
            ORDERED_BG_EXECUTOR.execute {
                updateQueued.set(false)
                try {
                    updateAll(appContext)
                } catch (e: RuntimeException) {
                    Log.e(TAG, "Failed to update Smart Stacks", e)
                }
            }
        }

        @WorkerThread
        private fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val darkDots = IosWallpaperTone.isLight(context)
            for ((ids, wide) in IosSmartStack.idsByProvider(context)) {
                for (id in ids) {
                    try {
                        manager.updateAppWidget(id, buildViews(context, id, wide, darkDots))
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Couldn't update Smart Stack $id", e)
                    }
                }
            }
        }

        @WorkerThread
        private fun buildViews(context: Context, appWidgetId: Int, wide: Boolean, darkDots: Boolean): RemoteViews {
            val config = IosSmartStack.config(context, appWidgetId)
            val page = IosSmartStack.initialPage(config)
            val views = RemoteViews(context.packageName, R.layout.ios_widget_smart_stack)
            views.removeAllViews(R.id.ios_smart_stack_page)
            views.addView(R.id.ios_smart_stack_page, IosSmartStack.buildPage(context, appWidgetId, page, wide))
            val dots = IosSmartStack.drawDots(context, config.pages.size, config.pages.indexOf(page), darkDots)
            if (dots != null) {
                views.setImageViewBitmap(R.id.ios_smart_stack_dots, dots)
                views.setViewVisibility(R.id.ios_smart_stack_dots, View.VISIBLE)
            } else {
                views.setViewVisibility(R.id.ios_smart_stack_dots, View.GONE)
            }
            return views
        }
    }
}

/** The medium (4x2) Smart Stack: [IosSmartStackWidgetProvider] with the medium widgets. */
class IosSmartStackMediumWidgetProvider : IosSmartStackWidgetProvider()
