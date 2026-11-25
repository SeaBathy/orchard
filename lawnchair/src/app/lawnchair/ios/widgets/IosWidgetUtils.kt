package app.lawnchair.ios.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import com.android.launcher3.util.Executors.ORDERED_BG_EXECUTOR

/**
 * Shared helpers for the Orchard home screen widgets ("Orchard" widgets in the widget picker).
 *
 * The widgets are plain [android.appwidget.AppWidgetProvider]s rendering RemoteViews, so they
 * work in the launcher's regular widget host, persist across restarts and can be resized
 * like any third-party widget.
 */
internal object IosWidgetUtils {

    private const val TAG = "IosWidgets"

    fun appWidgetIds(context: Context, provider: Class<*>): IntArray = try {
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, provider))
    } catch (e: RuntimeException) {
        Log.w(TAG, "Unable to query widget ids for ${provider.simpleName}", e)
        IntArray(0)
    }

    /**
     * Returns an immutable PendingIntent starting the first of [candidates] that resolves to an
     * activity, or null when none does (the widget then simply has no tap action).
     */
    fun activityPendingIntent(context: Context, requestCode: Int, vararg candidates: Intent): PendingIntent? {
        val pm = context.packageManager
        val intent = candidates.firstOrNull { candidate ->
            try {
                candidate.resolveActivity(pm) != null
            } catch (e: RuntimeException) {
                false
            }
        } ?: return null
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /**
     * Runs [block] on a serial background thread while keeping the broadcast alive, so content
     * provider queries don't run on the main thread and updates are applied in order.
     */
    fun runAsync(receiver: BroadcastReceiver, context: Context, block: (Context) -> Unit) {
        val appContext = context.applicationContext
        val pendingResult = receiver.goAsync()
        ORDERED_BG_EXECUTOR.execute {
            try {
                block(appContext)
            } catch (e: RuntimeException) {
                Log.e(TAG, "Failed to update widgets", e)
            } finally {
                pendingResult?.finish()
            }
        }
    }
}
