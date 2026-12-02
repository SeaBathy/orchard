package app.lawnchair.ui.preferences.destinations

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lawnchair.ios.notifications.CodeCopier
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import com.android.launcher3.R

/**
 * "Verification Codes": the Copy banner when a code arrives and the Copy button on Notification
 * Center cards ([CodeCopier]). The banner is a notification of Orchard's own, so on Android 13 and
 * newer it needs the notification permission, asked when the switch is turned on.
 */
@Composable
fun VerificationCodePreferences() {
    val context = LocalContext.current
    val prefs = preferenceManager()
    val banner = prefs.iosCodeBanner.getAdapter()
    var allowed by remember { mutableStateOf(CodeCopier.canPostBanner(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = CodeCopier.canPostBanner(context)
        onPauseOrDispose { }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        if (granted) banner.onChange(true)
    }
    PreferenceGroup(
        heading = stringResource(id = R.string.ios_code_heading),
        description = stringResource(id = R.string.ios_code_footer),
    ) {
        SwitchPreference(
            checked = banner.state.value && allowed,
            onCheckedChange = { on ->
                if (on && !allowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    banner.onChange(on)
                }
            },
            label = stringResource(id = R.string.ios_code_banner_setting),
        )
        SwitchPreference(
            adapter = prefs.iosCodeCopyButton.getAdapter(),
            label = stringResource(id = R.string.ios_code_button_setting),
        )
    }
}
