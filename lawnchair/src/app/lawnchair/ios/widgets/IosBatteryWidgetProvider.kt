package app.lawnchair.ios.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.BatteryManager
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import com.android.launcher3.R
import java.text.NumberFormat
import kotlin.math.roundToInt

/**
 * Orchard small "Batteries" widget (2x2): a level ring around a phone glyph and the
 * percentage below it. The ring is green while charging and red when the battery is low.
 *
 * ACTION_BATTERY_CHANGED can't be received by manifest receivers, so the widget is refreshed:
 * - live, by [BatteryMonitor], a receiver registered at runtime on the application context
 *   while at least one battery widget exists (the provider lives in the launcher process, which
 *   normally stays alive as the home app);
 * - by the manifest power broadcasts and every 30 minutes (updatePeriodMillis), which also
 *   re-arm the monitor after the process was restarted.
 */
class IosBatteryWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            Intent.ACTION_POWER_CONNECTED,
            Intent.ACTION_POWER_DISCONNECTED,
            Intent.ACTION_BATTERY_LOW,
            Intent.ACTION_BATTERY_OKAY,
            -> updateAll(context)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateAll(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        BatteryMonitor.start(context)
    }

    override fun onDisabled(context: Context) {
        BatteryMonitor.stop(context)
    }

    internal data class BatteryState(val level: Int, val charging: Boolean) {
        companion object {
            fun fromIntent(intent: Intent?): BatteryState? {
                if (intent == null) return null
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                if (level < 0 || scale <= 0) return null
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
                val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
                return BatteryState(
                    level = (level * 100f / scale).roundToInt().coerceIn(0, 100),
                    // Like the reference design, show the charging look whenever the phone is on power.
                    charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING,
                )
            }

            fun read(context: Context): BatteryState {
                val sticky = try {
                    // Null receiver: only reads the current sticky broadcast, registers nothing.
                    context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                } catch (e: RuntimeException) {
                    null
                }
                fromIntent(sticky)?.let { return it }
                val batteryManager = context.getSystemService(BatteryManager::class.java)
                val level = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 0
                return BatteryState(level.coerceIn(0, 100), batteryManager?.isCharging == true)
            }
        }
    }

    /** Live ACTION_BATTERY_CHANGED listener. Only touched from the main thread. */
    private object BatteryMonitor {
        private var registered = false
        var lastState: BatteryState? = null

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val state = BatteryState.fromIntent(intent) ?: return
                // ACTION_BATTERY_CHANGED fires for voltage/temperature changes too; only redraw
                // when something visible changed.
                if (state != lastState) {
                    updateAll(context, state)
                }
            }
        }

        fun start(context: Context) {
            if (registered) return
            try {
                // ACTION_BATTERY_CHANGED is a protected system broadcast: no export flag needed.
                context.applicationContext.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                registered = true
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to listen to battery changes", e)
            }
        }

        fun stop(context: Context) {
            lastState = null
            if (!registered) return
            registered = false
            try {
                context.applicationContext.unregisterReceiver(receiver)
            } catch (e: IllegalArgumentException) {
                // Already unregistered.
            }
        }
    }

    companion object {
        private const val TAG = "IosBatteryWidget"

        private const val REQUEST_CODE = 0x105CBA77
        private const val LOW_LEVEL = 20

        /** Nominal on-screen ring size the bitmap is rendered for. */
        private const val RING_BITMAP_SIZE_DP = 96f
        private const val MAX_RING_BITMAP_PX = 320

        /** Must match drawable/ios_widget_battery_track.xml (stroke 9 in a 100 viewport). */
        private const val RING_STROKE_FRACTION = 0.09f

        private val RING_IDS = intArrayOf(
            R.id.ios_widget_battery_ring,
            R.id.ios_widget_battery_ring_charging,
            R.id.ios_widget_battery_ring_low,
        )

        internal fun updateAll(context: Context, state: BatteryState = BatteryState.read(context)) {
            val ids = IosWidgetUtils.appWidgetIds(context, IosBatteryWidgetProvider::class.java)
            if (ids.isEmpty()) {
                BatteryMonitor.stop(context)
                return
            }
            BatteryMonitor.start(context)
            BatteryMonitor.lastState = state
            AppWidgetManager.getInstance(context).updateAppWidget(ids, buildViews(context, state))
        }

        /** The current battery state's views, for the Smart Stack's Batteries page ([IosSmartStack]). */
        internal fun buildCurrentViews(context: Context): RemoteViews = buildViews(context, BatteryState.read(context))

        private fun buildViews(context: Context, state: BatteryState): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.ios_widget_battery)

            // Three ring views with different tints (label / green / red) so the colours follow
            // light and dark mode; show the one matching the state with the current level.
            val ringId = when {
                state.charging -> R.id.ios_widget_battery_ring_charging
                state.level <= LOW_LEVEL -> R.id.ios_widget_battery_ring_low
                else -> R.id.ios_widget_battery_ring
            }
            RING_IDS.forEach { id ->
                views.setViewVisibility(id, if (id == ringId) View.VISIBLE else View.GONE)
            }
            views.setImageViewBitmap(ringId, drawRing(context, state.level))

            val levelText = NumberFormat.getPercentInstance().format(state.level / 100.0)
            views.setTextViewText(R.id.ios_widget_battery_level, levelText)
            views.setViewVisibility(R.id.ios_widget_battery_bolt, if (state.charging) View.VISIBLE else View.GONE)
            val description = if (state.charging) {
                R.string.ios_widget_battery_level_charging
            } else {
                R.string.ios_widget_battery_level
            }
            views.setContentDescription(android.R.id.background, context.getString(description, levelText))

            IosWidgetUtils.activityPendingIntent(
                context,
                REQUEST_CODE,
                Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
                Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS),
                Intent(Settings.ACTION_SETTINGS),
            )?.let { views.setOnClickPendingIntent(android.R.id.background, it) }
            return views
        }

        /** White progress arc with round caps; coloured by the tint of the ImageView showing it. */
        private fun drawRing(context: Context, level: Int): Bitmap {
            val size = (RING_BITMAP_SIZE_DP * context.resources.displayMetrics.density)
                .roundToInt()
                .coerceIn(48, MAX_RING_BITMAP_PX)
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val sweep = 360f * level.coerceIn(0, 100) / 100f
            if (sweep > 0f) {
                val stroke = size * RING_STROKE_FRACTION
                val inset = stroke / 2f
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = stroke
                    strokeCap = Paint.Cap.ROUND
                    color = Color.WHITE
                }
                Canvas(bitmap).drawArc(RectF(inset, inset, size - inset, size - inset), -90f, sweep, false, paint)
            }
            return bitmap
        }
    }
}
