package app.lawnchair.ios.widgets

import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Tiny transparent activity that asks for photo access for the Photos widgets
 * ([IosPhotosWidgetProvider]) and then refreshes them. Opened by tapping "Tap to choose photos",
 * and the widgets' (optional) configure activity, so editing a widget opens it too.
 *
 * On Android 14+ it asks for READ_MEDIA_IMAGES together with READ_MEDIA_VISUAL_USER_SELECTED, so
 * the system dialog offers "Select photos" as well as "Allow all"; with "Selected photos" access
 * already granted, asking again lets the user change the selection. Android 13 asks for
 * READ_MEDIA_IMAGES, older versions READ_EXTERNAL_STORAGE. When the system no longer shows the
 * prompt ("Don't ask again"), it opens the app's settings page instead.
 *
 * Never cancels adding a widget: the widget is useful without access (it then offers this screen).
 */
class IosPhotosPermissionActivity : ComponentActivity() {

    private var requestedAt = 0L

    private val requestPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val access = IosPhotosWidgetProvider.photoAccess(this)
        if (access == IosPhotosWidgetProvider.PhotoAccess.NONE) {
            // A denial that comes back instantly means no prompt was shown at all.
            val deniedWithoutPrompt = results.values.none { it } &&
                requestedAt != 0L &&
                SystemClock.elapsedRealtime() - requestedAt < AUTO_DENIAL_THRESHOLD_MS &&
                IosPhotosWidgetProvider.permissionsToRequest().none { shouldShowRequestPermissionRationale(it) }
            if (deniedWithoutPrompt) openAppDetails()
        }
        IosPhotosWidgetProvider.requestUpdate(this)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // As a configure activity: always keep the widget.
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))

        if (IosPhotosWidgetProvider.photoAccess(this) == IosPhotosWidgetProvider.PhotoAccess.FULL) {
            IosPhotosWidgetProvider.requestUpdate(this)
            finish()
            return
        }
        if (savedInstanceState == null) {
            requestedAt = SystemClock.elapsedRealtime()
            requestPermissions.launch(IosPhotosWidgetProvider.permissionsToRequest())
        }
    }

    private fun openAppDetails() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            // No settings app to send the user to; nothing else to do.
        }
    }

    private companion object {
        const val AUTO_DENIAL_THRESHOLD_MS = 400L
    }
}
