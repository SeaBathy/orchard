package app.lawnchair.ios.widgets

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Tiny transparent activity opened by tapping the calendar widget while calendar access is
 * missing. It shows the system permission prompt and then refreshes the calendar widgets.
 * When the system no longer shows the prompt ("Don't ask again"), it opens the app's settings
 * page instead so the user can grant the permission there.
 */
class IosCalendarPermissionActivity : ComponentActivity() {

    private var requestedAt = 0L

    private val requestPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // A denial that comes back instantly means no prompt was shown at all.
        val deniedWithoutPrompt = !granted &&
            requestedAt != 0L &&
            SystemClock.elapsedRealtime() - requestedAt < AUTO_DENIAL_THRESHOLD_MS &&
            !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALENDAR)
        if (deniedWithoutPrompt) {
            openAppDetails()
        }
        IosCalendarWidgetProvider.requestUpdate(this)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (IosCalendarWidgetProvider.hasCalendarPermission(this)) {
            IosCalendarWidgetProvider.requestUpdate(this)
            finish()
            return
        }
        if (savedInstanceState == null) {
            requestedAt = SystemClock.elapsedRealtime()
            requestPermission.launch(Manifest.permission.READ_CALENDAR)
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
