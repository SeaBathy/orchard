package app.lawnchair.ui.preferences.destinations

import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import app.lawnchair.ios.settings.IosAccessCard
import app.lawnchair.ios.settings.IosActionRow
import app.lawnchair.ios.settings.IosBluetooth
import app.lawnchair.ios.settings.IosBluetoothState
import app.lawnchair.ios.settings.IosBtDevice
import app.lawnchair.ios.settings.IosBtKind
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosSwitchRow
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.findIosActivity
import app.lawnchair.ios.settings.iosValueColor
import app.lawnchair.ios.settings.openSystemLink
import app.lawnchair.ios.settings.rememberBluetoothState
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import com.android.launcher3.R

/**
 * Bluetooth, like the reference design: the switch and MY DEVICES (paired devices, Connected / Not Connected).
 * Android 13+ only lets apps switch Bluetooth through a small system dialog (shown in place);
 * Android 12 and lower switch it directly. The device list needs the "Nearby devices"
 * (BLUETOOTH_CONNECT) permission, asked once with a card. Connecting, pairing and forgetting
 * devices happen in Android's Bluetooth screen.
 */
@Composable
fun BluetoothPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findIosActivity() }
    val state = rememberBluetoothState()
    var deniedForGood by rememberSaveable { mutableStateOf(false) }
    var enableAfterPermission by rememberSaveable { mutableStateOf(false) }
    var requestStartedAt by remember { mutableLongStateOf(0L) }
    var permissionAskedAt by remember { mutableLongStateOf(0L) }
    var rationaleBefore by remember { mutableStateOf(false) }

    val toggleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        // Some devices have no such dialog and answer right away: use Android's screen then.
        val instant = SystemClock.elapsedRealtime() - requestStartedAt < INSTANT_ANSWER_MS
        if (result.resultCode != Activity.RESULT_OK && instant) {
            openSystemLink(context, SystemLink.BLUETOOTH)
        }
    }
    val requestToggle: (Boolean) -> Unit = { on ->
        if (!IosBluetooth.setEnabledDirectly(context, on)) {
            if (!IosBluetooth.hasConnectPermission(context)) {
                // The system dialog itself needs the permission.
                openSystemLink(context, SystemLink.BLUETOOTH)
            } else {
                val intent = Intent(if (on) BluetoothAdapter.ACTION_REQUEST_ENABLE else IosBluetooth.ACTION_REQUEST_DISABLE)
                requestStartedAt = SystemClock.elapsedRealtime()
                val launched = runCatching { toggleLauncher.launch(intent) }.isSuccess
                if (!launched) openSystemLink(context, SystemLink.BLUETOOTH)
            }
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val permission = IosBluetooth.connectPermission
        // Only "denied for good" when Android stopped asking: the rationale flag flipped from true
        // to false, or the answer came back at once without a dialog. Dismissing the dialog with
        // Back (rationale false before and after) must still let the user be asked again.
        val rationaleNow = permission != null && activity != null &&
            ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        val instant = SystemClock.elapsedRealtime() - permissionAskedAt < 400L
        deniedForGood = !granted && permission != null && activity != null &&
            !rationaleNow && (rationaleBefore || instant)
        if (granted && enableAfterPermission) requestToggle(true)
        enableAfterPermission = false
    }
    val askPermission: (Boolean) -> Unit = { thenEnable ->
        val permission = IosBluetooth.connectPermission
        when {
            permission == null -> if (thenEnable) requestToggle(true)
            deniedForGood -> openSystemLink(context, SystemLink.APP_DETAILS)
            else -> {
                enableAfterPermission = thenEnable
                rationaleBefore = activity != null &&
                    ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
                permissionAskedAt = SystemClock.elapsedRealtime()
                val launched = runCatching { permissionLauncher.launch(permission) }.isSuccess
                if (!launched) openSystemLink(context, SystemLink.APP_DETAILS)
            }
        }
    }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_bluetooth),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        if (!state.supported) {
            PreferenceGroup {
                IosHubRow(title = stringResource(id = R.string.ios_set_bt_unsupported), onClick = null)
            }
        } else {
            BluetoothContent(
                state = state,
                deniedForGood = deniedForGood,
                onToggle = { on -> if (on && !state.permission) askPermission(true) else requestToggle(on) },
                onAskPermission = { askPermission(false) },
                onOpenBluetooth = { openSystemLink(context, SystemLink.BLUETOOTH) },
                onPair = { openSystemLink(context, SystemLink.BLUETOOTH_PAIRING) },
            )
        }
    }
}

@Composable
private fun BluetoothContent(
    state: IosBluetoothState,
    deniedForGood: Boolean,
    onToggle: (Boolean) -> Unit,
    onAskPermission: () -> Unit,
    onOpenBluetooth: () -> Unit,
    onPair: () -> Unit,
) {
    PreferenceGroup(
        description = state.adapterName?.let { stringResource(id = R.string.ios_set_bt_name_footer, it) }
            ?: stringResource(
                id = if (IosBluetooth.canToggleDirectly) R.string.ios_set_bt_footer else R.string.ios_set_bt_footer_dialog,
            ),
    ) {
        IosSwitchRow(
            title = stringResource(id = R.string.ios_hub_bluetooth),
            checked = state.enabled,
            enabled = !state.transitioning,
            onCheckedChange = onToggle,
        )
    }

    if (state.enabled) {
        if (!state.permission) {
            IosAccessCard(
                title = stringResource(id = R.string.ios_set_bt_card_title),
                message = stringResource(id = R.string.ios_set_bt_card_message),
                action = stringResource(
                    id = if (deniedForGood) R.string.ios_set_open_app_settings else R.string.ios_set_write_card_action,
                ),
                icon = Icons.Rounded.Bluetooth,
                iconColor = IosColors.Blue,
                onClick = onAskPermission,
            )
        } else {
            PreferenceGroup(
                heading = stringResource(id = R.string.ios_set_bt_my_devices),
                description = stringResource(id = R.string.ios_set_bt_devices_footer),
            ) {
                if (state.devices.isEmpty()) {
                    IosHubRow(title = stringResource(id = R.string.ios_set_bt_no_devices), onClick = null)
                }
                state.devices.forEach { device ->
                    BluetoothDeviceRow(
                        device = device,
                        onClick = onOpenBluetooth,
                    )
                }
            }
        }
        PreferenceGroup(
            heading = stringResource(id = R.string.ios_set_bt_other_devices),
            description = stringResource(id = R.string.ios_set_bt_pair_footer),
        ) {
            IosActionRow(
                text = stringResource(id = R.string.ios_set_bt_pair),
                onClick = onPair,
            )
        }
    }
}

private const val INSTANT_ANSWER_MS = 500L

@Composable
private fun BluetoothDeviceRow(
    device: IosBtDevice,
    onClick: () -> Unit,
) {
    IosHubRow(
        title = device.name,
        value = stringResource(id = if (device.connected) R.string.ios_set_bt_connected else R.string.ios_set_bt_not_connected),
        onClick = onClick,
        icon = {
            Icon(
                imageVector = device.kind.icon,
                contentDescription = null,
                tint = iosValueColor(),
                modifier = Modifier.size(24.dp),
            )
        },
    )
}

private val IosBtKind.icon: ImageVector
    get() = when (this) {
        IosBtKind.HEADPHONES -> Icons.Rounded.Headphones
        IosBtKind.SPEAKER -> Icons.Rounded.Speaker
        IosBtKind.CAR -> Icons.Rounded.DirectionsCar
        IosBtKind.WATCH -> Icons.Rounded.Watch
        IosBtKind.PHONE -> Icons.Rounded.Smartphone
        IosBtKind.COMPUTER -> Icons.Rounded.Computer
        IosBtKind.KEYBOARD -> Icons.Rounded.Keyboard
        IosBtKind.MOUSE -> Icons.Rounded.Mouse
        IosBtKind.HEALTH -> Icons.Rounded.Favorite
        IosBtKind.OTHER -> Icons.Rounded.Bluetooth
    }
