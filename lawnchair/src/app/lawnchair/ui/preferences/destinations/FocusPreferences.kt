package app.lawnchair.ui.preferences.destinations

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.lawnchair.ios.settings.IosAccessCard
import app.lawnchair.ios.settings.IosCheckRow
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.IosFocus
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosSwitchRow
import app.lawnchair.ios.settings.IosVectorTile
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.iosToast
import app.lawnchair.ios.settings.openSystemLink
import app.lawnchair.ios.settings.rememberFocusState
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import com.android.launcher3.R
import java.text.DateFormat

/**
 * Focus, like the reference design: Do Not Disturb on / off right here (after allowing Do Not Disturb access once,
 * with one card), and "For 1 Hour" / "Until This Evening", which Orchard ends itself. Who may
 * still reach you and schedules stay in Android's Do Not Disturb settings.
 */
@Composable
fun FocusPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state = rememberFocusState()
    // Bumped after each change: the end time lives in Orchard's prefs, not in a system broadcast.
    var version by remember { mutableIntStateOf(0) }
    val endsAt = remember(state, version) { if (state.on) IosFocus.scheduledEnd(context) else 0L }
    LaunchedEffect(state.on) {
        if (!state.on) IosFocus.forgetIfOff(context)
    }

    val handle: (IosFocus.Result) -> Unit = { result ->
        when (result) {
            IosFocus.Result.DONE -> Unit
            IosFocus.Result.NO_ACCESS -> openSystemLink(context, SystemLink.DND_ACCESS)
            IosFocus.Result.STILL_ON -> {
                iosToast(context, R.string.ios_set_toast_focus_system)
                openSystemLink(context, SystemLink.FOCUS)
            }
            IosFocus.Result.FAILED -> iosToast(context, R.string.ios_set_toast_not_allowed)
        }
        version++
    }
    val turnOn: (IosFocus.Duration) -> Unit = { duration -> handle(IosFocus.turnOn(context, duration)) }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_focus),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        if (!state.access) {
            IosAccessCard(
                title = stringResource(id = R.string.ios_set_focus_card_title),
                message = stringResource(id = R.string.ios_set_focus_card_message),
                action = stringResource(id = R.string.ios_set_write_card_action),
                icon = Icons.Rounded.DarkMode,
                iconColor = IosColors.Indigo,
                onClick = { openSystemLink(context, SystemLink.DND_ACCESS) },
            )
        }

        PreferenceCategoryGroup(
            description = stringResource(id = R.string.ios_set_focus_footer),
        ) {
            IosSwitchRow(
                title = stringResource(id = R.string.ios_set_dnd),
                subtitle = focusStatus(context, state.on, endsAt),
                checked = state.on,
                onCheckedChange = { on ->
                    handle(if (on) IosFocus.turnOn(context, IosFocus.Duration.UNTIL_OFF) else IosFocus.turnOff(context))
                },
                icon = { IosVectorTile(image = Icons.Rounded.DarkMode, color = IosColors.Indigo) },
            )
        }

        val selected = if (state.on) IosFocus.durationFor(context, endsAt) else null
        val evening = remember(version, state) { IosFocus.isEveningOption() }
        PreferenceGroup(
            heading = stringResource(id = R.string.ios_set_focus_turn_on),
            description = stringResource(id = R.string.ios_set_focus_turn_on_footer),
        ) {
            IosCheckRow(
                title = stringResource(id = R.string.ios_set_focus_until_off),
                checked = selected == IosFocus.Duration.UNTIL_OFF,
                onClick = { turnOn(IosFocus.Duration.UNTIL_OFF) },
            )
            IosCheckRow(
                title = stringResource(id = R.string.ios_set_focus_one_hour),
                checked = selected == IosFocus.Duration.ONE_HOUR,
                onClick = { turnOn(IosFocus.Duration.ONE_HOUR) },
            )
            IosCheckRow(
                title = stringResource(
                    id = if (evening) R.string.ios_set_focus_evening else R.string.ios_set_focus_morning,
                ),
                checked = selected == IosFocus.Duration.EVENING,
                onClick = { turnOn(IosFocus.Duration.EVENING) },
            )
        }

        ExpandAndShrink(visible = state.access) {
            PreferenceGroup(
                description = stringResource(id = R.string.ios_set_focus_people_footer),
            ) {
                IosHubRow(
                    title = stringResource(id = R.string.ios_set_focus_people),
                    onClick = { openSystemLink(context, SystemLink.FOCUS) },
                )
            }
        }
    }
}

/** "On until 3:45 PM" / "On" / null (off). */
private fun focusStatus(context: Context, on: Boolean, endsAt: Long): String? = when {
    !on -> null
    endsAt > 0L -> context.getString(
        R.string.ios_set_focus_on_until,
        DateUtils.formatSameDayTime(endsAt, System.currentTimeMillis(), DateFormat.MEDIUM, DateFormat.SHORT),
    )
    else -> context.getString(R.string.ios_hub_value_on)
}
