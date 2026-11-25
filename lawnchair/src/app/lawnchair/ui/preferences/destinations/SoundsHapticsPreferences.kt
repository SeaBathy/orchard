package app.lawnchair.ui.preferences.destinations

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lawnchair.ios.settings.IosActionRow
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosSliderGlyph
import app.lawnchair.ios.settings.IosSliderRow
import app.lawnchair.ios.settings.IosSoundState
import app.lawnchair.ios.settings.IosSwitchRow
import app.lawnchair.ios.settings.IosSystemSettings
import app.lawnchair.ios.settings.IosVolume
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.iosToast
import app.lawnchair.ios.settings.openSystemLink
import app.lawnchair.ios.settings.rememberSoundState
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import android.content.pm.PackageManager
import com.android.launcher3.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sounds & Haptics, like the reference design: Silent Mode and the volume sliders work for any app; ringtones,
 * Vibrate on Ring, System Haptics, touch sounds and dial pad tones are public system settings
 * Orchard changes once "Modify system settings" is allowed (one card asks). Fully silent (no
 * vibration) needs Do Not Disturb access, like Control Center's Silent Mode.
 */
@Composable
fun SoundsHapticsPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state = rememberSoundState()
    val prefs = preferenceManager()
    val silentHaptics = prefs.iosControlCenterSilentHaptics.getAdapter()
    val hapticsInSilent = silentHaptics.state.value
    val scope = rememberCoroutineScope()

    var toneRefresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        toneRefresh++
        onPauseOrDispose { }
    }
    var tones by remember { mutableStateOf(ToneTitles()) }
    val none = stringResource(id = R.string.ios_set_tone_none)
    LaunchedEffect(toneRefresh) {
        tones = withContext(Dispatchers.IO) {
            ToneTitles(
                ringtone = toneTitle(context, RingtoneManager.TYPE_RINGTONE) ?: none,
                textTone = toneTitle(context, RingtoneManager.TYPE_NOTIFICATION) ?: none,
                alarm = toneTitle(context, RingtoneManager.TYPE_ALARM) ?: none,
            )
        }
    }

    var pickingType by rememberSaveable { mutableIntStateOf(RingtoneManager.TYPE_RINGTONE) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val data = result.data ?: return@rememberLauncherForActivityResult
        val uri = IntentCompat.getParcelableExtra(data, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        val type = pickingType
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { RingtoneManager.setActualDefaultRingtoneUri(context, type, uri) }.isSuccess
            }
            if (!ok) iosToast(context, R.string.ios_set_toast_not_allowed)
            toneRefresh++
        }
    }
    val pickTone: (Int, String) -> Unit = { type, title ->
        if (!state.canWrite) {
            iosToast(context, R.string.ios_set_toast_allow_first)
        } else {
            pickingType = type
            val current = runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, type) }.getOrNull()
            val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, type)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, title)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, current)
            try {
                picker.launch(intent)
            } catch (e: ActivityNotFoundException) {
                openSystemLink(context, SystemLink.SOUNDS)
            }
        }
    }
    val putSwitch: (String, Boolean) -> Unit = { name, on ->
        if (!IosSystemSettings.putInt(context, name, if (on) 1 else 0)) {
            iosToast(context, if (state.canWrite) R.string.ios_set_toast_not_allowed else R.string.ios_set_toast_allow_first)
        }
    }
    val hasTelephony = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_sounds),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        if (!state.canWrite) {
            WriteSettingsCard(message = stringResource(id = R.string.ios_set_write_card_sounds))
        }

        PreferenceGroup(
            description = stringResource(id = R.string.ios_set_silent_footer),
        ) {
            IosSwitchRow(
                title = stringResource(id = R.string.ios_set_silent_mode),
                checked = state.silent,
                onCheckedChange = { on ->
                    if (!IosSoundState.setSilent(context, on, hapticsInSilent)) {
                        iosToast(context, R.string.ios_set_toast_dnd_needed)
                        openSystemLink(context, SystemLink.DND_ACCESS)
                    }
                },
            )
            IosSwitchRow(
                title = stringResource(id = R.string.ios_set_haptics_in_silent),
                checked = hapticsInSilent,
                onCheckedChange = { on ->
                    silentHaptics.onChange(on)
                    if (state.silent) IosSoundState.setSilent(context, true, on)
                },
            )
            if (!hapticsInSilent && !state.dndAccess) {
                IosActionRow(
                    text = stringResource(id = R.string.ios_set_allow_dnd),
                    onClick = { openSystemLink(context, SystemLink.DND_ACCESS) },
                )
            }
        }

        state.ring?.let { ring ->
            PreferenceGroup(
                heading = stringResource(id = R.string.ios_set_ring_volume),
                description = stringResource(id = R.string.ios_set_ring_volume_footer),
            ) {
                VolumeSlider(
                    volume = ring,
                    enabled = !state.volumeFixed,
                    description = stringResource(id = R.string.ios_set_ring_volume),
                    startIcon = Icons.AutoMirrored.Rounded.VolumeDown,
                    endIcon = Icons.AutoMirrored.Rounded.VolumeUp,
                )
            }
        }
        state.media?.let { media ->
            PreferenceGroup(heading = stringResource(id = R.string.ios_set_media_volume)) {
                VolumeSlider(
                    volume = media,
                    enabled = !state.volumeFixed,
                    description = stringResource(id = R.string.ios_set_media_volume),
                    startIcon = Icons.Rounded.MusicNote,
                    endIcon = Icons.AutoMirrored.Rounded.VolumeUp,
                )
            }
        }
        state.alarm?.let { alarm ->
            PreferenceGroup(heading = stringResource(id = R.string.ios_set_alarm_volume)) {
                VolumeSlider(
                    volume = alarm,
                    enabled = !state.volumeFixed,
                    description = stringResource(id = R.string.ios_set_alarm_volume),
                    startIcon = Icons.Rounded.Alarm,
                    endIcon = Icons.AutoMirrored.Rounded.VolumeUp,
                )
            }
        }

        val ringtoneLabel = stringResource(id = R.string.ios_set_ringtone)
        val textToneLabel = stringResource(id = R.string.ios_set_text_tone)
        val alarmLabel = stringResource(id = R.string.ios_set_alarm_sound)
        PreferenceGroup(
            heading = stringResource(id = R.string.ios_set_patterns_heading),
        ) {
            if (hasTelephony) {
                IosHubRow(
                    title = ringtoneLabel,
                    value = tones.ringtone,
                    onClick = { pickTone(RingtoneManager.TYPE_RINGTONE, ringtoneLabel) },
                )
            }
            IosHubRow(
                title = textToneLabel,
                value = tones.textTone,
                onClick = { pickTone(RingtoneManager.TYPE_NOTIFICATION, textToneLabel) },
            )
            IosHubRow(
                title = alarmLabel,
                value = tones.alarm,
                onClick = { pickTone(RingtoneManager.TYPE_ALARM, alarmLabel) },
            )
            if (hasTelephony) {
                IosSwitchRow(
                    title = stringResource(id = R.string.ios_set_vibrate_on_ring),
                    checked = state.vibrateWhenRinging,
                    onCheckedChange = { putSwitch(Settings.System.VIBRATE_WHEN_RINGING, it) },
                    enabled = state.canWrite,
                )
            }
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_set_system_heading),
            description = stringResource(id = R.string.ios_set_system_haptics_footer),
        ) {
            IosSwitchRow(
                title = stringResource(id = R.string.ios_set_system_haptics),
                checked = state.hapticFeedback,
                onCheckedChange = { putSwitch(Settings.System.HAPTIC_FEEDBACK_ENABLED, it) },
                enabled = state.canWrite,
            )
            IosSwitchRow(
                title = stringResource(id = R.string.ios_set_touch_sounds),
                checked = state.touchSounds,
                onCheckedChange = { on ->
                    putSwitch(Settings.System.SOUND_EFFECTS_ENABLED, on)
                    runCatching {
                        val audio = context.getSystemService(AudioManager::class.java)
                        if (on) audio?.loadSoundEffects() else audio?.unloadSoundEffects()
                    }
                },
                enabled = state.canWrite,
            )
            if (hasTelephony) {
                IosSwitchRow(
                    title = stringResource(id = R.string.ios_set_dial_pad_tones),
                    checked = state.dialPadTones,
                    onCheckedChange = { putSwitch(Settings.System.DTMF_TONE_WHEN_DIALING, it) },
                    enabled = state.canWrite,
                )
            }
        }

        PreferenceGroup(
            description = stringResource(id = R.string.ios_set_more_sounds_footer),
        ) {
            IosHubRow(
                title = stringResource(id = R.string.ios_set_more_sounds),
                onClick = { openSystemLink(context, SystemLink.SOUNDS) },
            )
        }
    }
}

private data class ToneTitles(
    val ringtone: String? = null,
    val textTone: String? = null,
    val alarm: String? = null,
)

/** The default sound's title; null when it's set to None. */
private fun toneTitle(context: Context, type: Int): String? {
    val uri = runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, type) }.getOrNull() ?: return null
    // Picker URIs carry the title, which avoids reading the media database.
    runCatching { uri.getQueryParameter("title") }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
    return runCatching { RingtoneManager.getRingtone(context, uri)?.getTitle(context) }.getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?: context.getString(R.string.ios_set_tone_unknown)
}

/**
 * A volume slider for one stream. Follows the finger while dragging and the real volume
 * otherwise (hardware buttons, Control Center).
 */
@Composable
private fun VolumeSlider(
    volume: IosVolume,
    enabled: Boolean,
    description: String,
    startIcon: ImageVector,
    endIcon: ImageVector,
) {
    val context = LocalContext.current
    var dragging by remember { mutableStateOf(false) }
    var fraction by remember { mutableFloatStateOf(volume.fraction) }
    var lastLevel by remember { mutableIntStateOf(volume.level) }
    var warned by remember { mutableStateOf(false) }
    LaunchedEffect(volume, dragging) {
        if (!dragging) {
            fraction = volume.fraction
            lastLevel = volume.level
        }
    }
    IosSliderRow(
        value = fraction,
        onValueChange = { value ->
            dragging = true
            fraction = value
            val level = volume.levelFor(value)
            if (level != lastLevel) {
                lastLevel = level
                if (!IosSoundState.setVolume(context, volume.stream, level) && !warned) {
                    // E.g. Do Not Disturb blocks it: say so once per drag.
                    warned = true
                    iosToast(context, R.string.ios_set_toast_volume_blocked)
                }
            }
        },
        onValueChangeFinished = {
            dragging = false
            warned = false
        },
        enabled = enabled,
        contentDescription = description,
        start = { IosSliderGlyph(image = startIcon, size = 18.dp) },
        end = { IosSliderGlyph(image = endIcon, size = 22.dp) },
    )
}
