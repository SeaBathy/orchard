package app.lawnchair.ui.preferences.destinations

import android.content.Context
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.SystemLinks
import app.lawnchair.ios.settings.rememberDeveloperOptionsEnabled
import app.lawnchair.ios.settings.rememberLiveSystemState
import app.lawnchair.ios.settings.rememberSystemLinks
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.LocalNavController
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import com.android.launcher3.R
import java.util.Locale

/**
 * "General" in the Settings hub, like the reference Settings > General: About, Storage and Date & Time are
 * Orchard's own pages; Software Update, Keyboard, Language & Region, Default Apps and (when
 * enabled) Developer Options open the matching screen of Android's Settings app (missing screens
 * are hidden). Keyboard and Language show their current value.
 */
@Composable
fun SystemGeneralPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val links: SystemLinks = rememberSystemLinks()
    val developerOptionsEnabled = rememberDeveloperOptionsEnabled()
    val sections = remember(links, developerOptionsEnabled) {
        systemGeneralSections(links, developerOptionsEnabled)
    }
    val keyboard = rememberLiveSystemState(
        uris = listOf(Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD)),
        read = ::currentKeyboardName,
    )
    val language = Locale.getDefault().getDisplayName(Locale.getDefault())
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_general),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        sections.forEach { section ->
            PreferenceGroup {
                section.forEach { entry ->
                    val target = entry.target
                    IosHubRow(
                        title = stringResource(id = entry.title),
                        value = when (entry.key) {
                            "keyboard" -> keyboard
                            "language" -> language
                            else -> null
                        },
                        onClick = {
                            when (target) {
                                is HubTarget.System -> links.launch(context, target.link)
                                is HubTarget.Screen -> navController.navigate(target.route)
                                HubTarget.Airplane -> links.launchAirplaneMode(context)
                                HubTarget.MobileData -> links.launchMobileData(context)
                            }
                        },
                    )
                }
            }
        }
    }
}

/** The label of the keyboard in use (Settings.Secure.DEFAULT_INPUT_METHOD is readable by apps). */
private fun currentKeyboardName(context: Context): String? = runCatching {
    val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        ?: return@runCatching null
    val imm = context.getSystemService(InputMethodManager::class.java) ?: return@runCatching null
    imm.enabledInputMethodList.firstOrNull { it.id == id }?.loadLabel(context.packageManager)?.toString()
}.getOrNull()
