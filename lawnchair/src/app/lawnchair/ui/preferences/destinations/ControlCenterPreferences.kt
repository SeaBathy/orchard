package app.lawnchair.ui.preferences.destinations

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SwipeDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.unit.dp
import app.lawnchair.ios.controlcenter.CcControl
import app.lawnchair.ios.controlcenter.CcGlyphs
import app.lawnchair.ios.settings.IosColors
import app.lawnchair.ios.settings.IosHubRow
import app.lawnchair.ios.settings.IosSettingsDefaults
import app.lawnchair.ios.settings.IosTextStyles
import app.lawnchair.ios.settings.IosVectorTile
import app.lawnchair.ios.settings.SystemLink
import app.lawnchair.ios.settings.SystemLinks
import app.lawnchair.ios.settings.iosValueColor
import app.lawnchair.ios.settings.rememberControlCenterAccess
import app.lawnchair.ios.settings.rememberSystemLinks
import app.lawnchair.ios.system.OrchardGestureSetup
import app.lawnchair.ios.system.OrchardSystem
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences.preferenceManager
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.components.NavigationActionPreference
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceGroupDescription
import app.lawnchair.ui.preferences.components.layout.PreferenceGroupHeading
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.preferences.components.reorderable.ReorderHapticFeedbackType
import app.lawnchair.ui.preferences.components.reorderable.a11yDrag
import app.lawnchair.ui.preferences.components.reorderable.rememberReorderHapticFeedback
import app.lawnchair.ui.preferences.navigation.Gestures
import app.lawnchair.ui.theme.dividerColor
import app.lawnchair.ui.theme.preferenceGroupColor
import com.android.launcher3.R
import sh.calvin.reorderable.ReorderableColumn
import sh.calvin.reorderable.ReorderableScope

/** Start of the label in a control row: 16 + 22 (badge) + 12 + 29 (tile) + 16. */
private val ControlLabelStart = 95.dp

/**
 * "Control Center" in the Settings hub: explains how to open the launcher's Control Center
 * (swipe down from the top-right corner), lets the user pick and order its round controls like
 * The reference design (Included Controls / More Controls) and shows/grants the permissions it needs.
 */
@Composable
fun ControlCenterPreferences(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val links = rememberSystemLinks()
    val access = rememberControlCenterAccess()
    val prefs = preferenceManager()
    val silentHaptics = prefs.iosControlCenterSilentHaptics.getAdapter()
    val edgeSwipe = prefs.iosEdgeSwipeEverywhere.getAdapter()
    // Orchard's accessibility service ("Swipe Gestures"): the top-edge strips and the Screenshot /
    // Lock Screen controls.
    var accessibilityOn by remember { mutableStateOf(OrchardSystem.isServiceEnabled(context)) }
    // The Swipe Gestures setup (app.lawnchair.ios.system.OrchardGestureSetup, same steps as the
    // onboarding): the dialog showing, and what the user was sent to Android's settings for.
    var setupStep by rememberSaveable { mutableStateOf(GestureSetupStep.NONE) }
    var awaiting by rememberSaveable { mutableStateOf(GestureSetupAwait.NONE) }
    LifecycleResumeEffect(Unit) {
        val on = OrchardSystem.isServiceEnabled(context)
        accessibilityOn = on
        val was = awaiting
        if (was != GestureSetupAwait.NONE) {
            awaiting = GestureSetupAwait.NONE
            setupStep = when {
                on -> {
                    OrchardGestureSetup.onEnabled(context)
                    GestureSetupStep.ALL_SET
                }
                was == GestureSetupAwait.APP_INFO -> GestureSetupStep.AGAIN
                OrchardGestureSetup.mayNeedRestrictedSettings(context) -> GestureSetupStep.RESTRICTED
                else -> GestureSetupStep.NOT_YET
            }
        }
        onPauseOrDispose { }
    }
    val openAccessibility: () -> Unit = {
        setupStep = GestureSetupStep.NONE
        if (OrchardSystem.openAccessibilitySettings(context)) awaiting = GestureSetupAwait.ACCESSIBILITY
    }
    val goToAppInfo: () -> Unit = {
        setupStep = GestureSetupStep.NONE
        if (OrchardGestureSetup.openAppInfo(context)) awaiting = GestureSetupAwait.APP_INFO
    }

    PreferenceLayout(
        label = stringResource(id = R.string.ios_hub_control_center),
        modifier = modifier,
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        // Swipe Gestures: the recommended way to open Control Center / Notification Center from
        // the very top edge (Android keeps a swipe on its status bar for itself otherwise).
        PreferenceCategoryGroup(
            description = stringResource(
                id = if (accessibilityOn) R.string.ios_gestures_row_footer_on else R.string.ios_gestures_row_footer_off,
            ),
        ) {
            IosHubRow(
                title = stringResource(id = R.string.ios_gestures_title),
                onClick = {
                    if (accessibilityOn) {
                        OrchardSystem.openAccessibilitySettings(context)
                    } else {
                        setupStep = GestureSetupStep.INTRO
                    }
                },
                icon = { IosVectorTile(image = Icons.Rounded.Gesture, color = IosColors.Blue) },
                value = stringResource(id = if (accessibilityOn) R.string.ios_gestures_row_on else R.string.ios_gestures_row_off),
            )
        }

        PreferenceCategoryGroup(
            description = stringResource(id = R.string.ios_hub_cc_open_footer),
        ) {
            IosHubRow(
                title = stringResource(id = R.string.ios_hub_cc_open_title),
                subtitle = stringResource(id = R.string.ios_hub_cc_open_subtitle),
                onClick = null,
                icon = { IosVectorTile(image = Icons.Rounded.SwipeDown, color = IosColors.Gray) },
            )
        }

        // "Swipe from Top Edge Everywhere" (app.lawnchair.ios.system.OrchardTopEdgePanels). Turning
        // on Accessibility access goes through the Swipe Gestures setup.
        PreferenceGroup(
            heading = stringResource(id = R.string.ios_cc_edge_header),
            description = stringResource(
                id = if (accessibilityOn) R.string.ios_cc_edge_footer else R.string.ios_cc_edge_footer_off,
            ),
        ) {
            SwitchPreference(
                checked = accessibilityOn && edgeSwipe.state.value,
                onCheckedChange = edgeSwipe::onChange,
                label = stringResource(id = R.string.ios_cc_edge_switch),
                enabled = accessibilityOn,
            )
            if (!accessibilityOn) {
                ClickablePreference(label = stringResource(id = R.string.ios_gestures_turn_on_title)) {
                    setupStep = GestureSetupStep.INTRO
                }
            }
        }

        ControlCenterControls(prefs, accessibilityOn)

        val switchesContext = androidx.compose.ui.platform.LocalContext.current
        val switchesInstalled = app.lawnchair.ios.settings.rememberLiveSystemState {
            app.lawnchair.ios.system.OrchardSwitchesHelper.isInstalled(it)
        }
        PreferenceGroup(
            heading = stringResource(id = R.string.ios_cc_one_tap_heading),
            description = stringResource(id = R.string.ios_cc_switches_footer),
        ) {
            app.lawnchair.ui.preferences.components.controls.ClickablePreference(
                label = stringResource(
                    id = if (switchesInstalled) R.string.ios_cc_switches_installed else R.string.ios_cc_switches_install,
                ),
                onClick = {
                    if (!switchesInstalled) {
                        app.lawnchair.ios.system.OrchardSwitchesHelper.install(switchesContext)
                    }
                },
            )
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_cc_one_tap_heading_other),
            description = stringResource(
                id = if (accessibilityOn) R.string.ios_cc_one_tap_footer else R.string.ios_cc_one_tap_footer_off,
            ),
        ) {
            SwitchPreference(
                adapter = prefs.iosOneTapSwitches.getAdapter(),
                label = stringResource(id = R.string.ios_cc_one_tap),
                enabled = accessibilityOn,
            )
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_cc_control_silent),
            description = stringResource(id = R.string.ios_cc_silent_haptics_footer),
        ) {
            SwitchPreference(
                adapter = silentHaptics,
                label = stringResource(id = R.string.ios_cc_silent_haptics),
            )
        }

        PreferenceGroup(
            heading = stringResource(id = R.string.ios_cc_volume_heading),
            description = stringResource(id = R.string.ios_cc_volume_hold_footer),
        ) {
            SwitchPreference(
                adapter = prefs.iosControlCenterVolumeHoldOutput.getAdapter(),
                label = stringResource(id = R.string.ios_cc_volume_hold),
            )
        }

        PreferenceCategoryGroup(
            heading = stringResource(id = R.string.ios_hub_cc_access_header),
            description = stringResource(id = R.string.ios_hub_cc_access_footer),
        ) {
            ControlCenterAccessRow(
                title = R.string.ios_hub_cc_brightness,
                image = Icons.Rounded.LightMode,
                color = IosColors.Blue,
                allowed = access.modifySystemSettings,
                link = SystemLink.WRITE_SETTINGS_ACCESS,
                links = links,
            )
            ControlCenterAccessRow(
                title = R.string.ios_hub_cc_focus,
                image = Icons.Rounded.DarkMode,
                color = IosColors.Indigo,
                allowed = access.doNotDisturb,
                link = SystemLink.DND_ACCESS,
                links = links,
            )
            // Fully silent Silent Mode (haptics off) goes through Do Not Disturb too.
            if (!silentHaptics.state.value) {
                ControlCenterAccessRow(
                    title = R.string.ios_cc_control_silent,
                    image = CcGlyphs.BellSlash,
                    color = IosColors.Red,
                    allowed = access.doNotDisturb,
                    link = SystemLink.DND_ACCESS,
                    links = links,
                )
            }
            ControlCenterAccessRow(
                title = R.string.ios_hub_cc_now_playing,
                image = Icons.Rounded.PlayCircle,
                color = IosColors.Red,
                allowed = access.notificationAccess,
                link = SystemLink.NOTIFICATION_LISTENER_ACCESS,
                links = links,
            )
        }

        PreferenceGroup(
            description = stringResource(id = R.string.ios_hub_cc_gestures_footer),
        ) {
            NavigationActionPreference(
                label = stringResource(id = R.string.gestures_label),
                destination = Gestures,
            )
        }
    }

    GestureSetupDialog(
        step = setupStep,
        onOpenAccessibility = openAccessibility,
        onOpenAppInfo = goToAppInfo,
        onDismiss = { setupStep = GestureSetupStep.NONE },
    )
}

/** The dialog of the Swipe Gestures setup showing on the Control Center page. */
private enum class GestureSetupStep { NONE, INTRO, RESTRICTED, AGAIN, NOT_YET, ALL_SET }

/** What the user was sent to Android's settings for, checked when the page resumes. */
private enum class GestureSetupAwait { NONE, ACCESSIBILITY, APP_INFO }

/**
 * The Swipe Gestures setup as dialogs (the onboarding shows the same steps as reference alerts on the
 * home screen, app.lawnchair.ios.system.OrchardGestureSetup): why → Accessibility → (Android 13+,
 * if it is still off) "Allow restricted settings" in App info → Accessibility again → All Set.
 */
@Composable
private fun GestureSetupDialog(
    step: GestureSetupStep,
    onOpenAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (step == GestureSetupStep.NONE) return
    val serviceName = stringResource(id = R.string.ios_system_accessibility_label)
    val title: String
    val text: String
    val confirm: Pair<String, () -> Unit>
    var extra: Pair<String, () -> Unit>? = null
    var dismissLabel: String? = stringResource(id = R.string.ios_gestures_not_now)
    when (step) {
        GestureSetupStep.INTRO -> {
            title = stringResource(id = R.string.ios_gestures_title)
            text = stringResource(id = R.string.ios_gestures_intro_message, serviceName)
            confirm = stringResource(id = R.string.ios_gestures_set_up) to onOpenAccessibility
        }
        GestureSetupStep.RESTRICTED -> {
            title = stringResource(id = R.string.ios_gestures_restricted_title)
            text = stringResource(id = R.string.ios_gestures_restricted_message)
            confirm = stringResource(id = R.string.ios_gestures_open_app_info) to onOpenAppInfo
            extra = stringResource(id = R.string.ios_gestures_try_again) to onOpenAccessibility
        }
        GestureSetupStep.AGAIN -> {
            title = stringResource(id = R.string.ios_gestures_again_title)
            text = stringResource(id = R.string.ios_gestures_again_message, serviceName)
            confirm = stringResource(id = R.string.ios_gestures_open_accessibility) to onOpenAccessibility
        }
        GestureSetupStep.NOT_YET -> {
            title = stringResource(id = R.string.ios_gestures_not_yet_title)
            text = stringResource(id = R.string.ios_gestures_not_yet_message)
            confirm = stringResource(id = R.string.ios_gestures_try_again) to onOpenAccessibility
        }
        else -> {
            title = stringResource(id = R.string.ios_gestures_all_set_title)
            text = stringResource(id = R.string.ios_gestures_all_set_message)
            confirm = stringResource(id = R.string.ios_gestures_ok) to onDismiss
            dismissLabel = null
        }
    }
    val extraAction = extra
    val dismissText = dismissLabel
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title) },
        text = { Text(text = text) },
        confirmButton = {
            TextButton(onClick = confirm.second) {
                Text(text = confirm.first)
            }
        },
        dismissButton = {
            Row {
                if (dismissText != null) {
                    TextButton(onClick = onDismiss) { Text(text = dismissText) }
                }
                if (extraAction != null) {
                    TextButton(onClick = extraAction.second) { Text(text = extraAction.first) }
                }
            }
        },
    )
}

/**
 * Orchard Settings > Control Center: "Included Controls" with red minus buttons and drag handles,
 * "More Controls" with green plus buttons. Saved to the pref Control Center reads when it opens.
 * Screenshot and Lock Screen are only offered while Orchard's accessibility service is on
 * ([accessibilityOn]); Control Center skips them otherwise.
 */
@Composable
private fun ControlCenterControls(prefs: PreferenceManager, accessibilityOn: Boolean) {
    val adapter = prefs.iosControlCenterControls.getAdapter()
    val stored = adapter.state.value
    val included = remember(stored) { CcControl.parse(stored) }
    val more = remember(included, accessibilityOn) {
        CcControl.entries.filter { it !in included && it.isAvailable(accessibilityOn) }
    }
    val save: (List<CcControl>) -> Unit = { adapter.onChange(CcControl.serialize(it)) }

    IncludedControls(included = included, onChange = save)

    if (more.isNotEmpty()) {
        PreferenceGroup(
            heading = stringResource(id = R.string.ios_cc_controls_more),
            dividerStartIndent = ControlLabelStart - 16.dp,
        ) {
            more.forEach { control ->
                key(control) {
                    ControlRow(control = control, included = false, onToggle = { save(included + control) })
                }
            }
        }
    }

    ExpandAndShrink(visible = included != CcControl.DEFAULT) {
        PreferenceGroup {
            ClickablePreference(label = stringResource(id = R.string.ios_cc_controls_reset)) {
                save(CcControl.DEFAULT)
            }
        }
    }
}

@Composable
private fun IncludedControls(included: List<CcControl>, onChange: (List<CcControl>) -> Unit) {
    var items by remember { mutableStateOf(included) }
    LaunchedEffect(included) { items = included }
    val haptic = rememberReorderHapticFeedback()
    val cardColor = preferenceGroupColor()
    val separator = dividerColor()

    Column {
        PreferenceGroupHeading(heading = stringResource(id = R.string.ios_cc_controls_included))
        Surface(
            modifier = Modifier.padding(horizontal = IosSettingsDefaults.CardHorizontalMargin),
            shape = IosSettingsDefaults.CardShape,
            color = cardColor,
        ) {
            if (items.isEmpty()) {
                PreferenceTemplate(
                    title = { Text(text = stringResource(id = R.string.ios_cc_controls_none), color = iosValueColor()) },
                )
            } else {
                ReorderableColumn(
                    list = items,
                    onSettle = { from, to ->
                        val moved = items.toMutableList().apply { add(to, removeAt(from)) }
                        items = moved
                        onChange(moved)
                    },
                    onMove = { haptic.performHapticFeedback(ReorderHapticFeedbackType.MOVE) },
                ) { index, control, isDragging ->
                    val reorderScope: ReorderableScope = this
                    key(control) {
                        ControlRow(
                            control = control,
                            included = true,
                            onToggle = { onChange(items - control) },
                            modifier = Modifier
                                .graphicsLayer { shadowElevation = if (isDragging) 8.dp.toPx() else 0f }
                                .background(cardColor)
                                .drawBehind {
                                    // reference hairline above every row but the first, from the label on.
                                    if (index > 0 && !isDragging) {
                                        drawRect(
                                            color = separator,
                                            topLeft = Offset(ControlLabelStart.toPx(), 0f),
                                            size = androidx.compose.ui.geometry.Size(size.width - ControlLabelStart.toPx(), 1f),
                                        )
                                    }
                                }
                                .a11yDrag(
                                    index = index,
                                    items = items,
                                    onMoveUp = {
                                        items = it
                                        onChange(it)
                                    },
                                    onMoveDown = {
                                        items = it
                                        onChange(it)
                                    },
                                ),
                            trailing = {
                                DragHandle(
                                    scope = reorderScope,
                                    label = stringResource(id = R.string.ios_cc_controls_reorder, stringResource(id = control.labelRes)),
                                    onDragStarted = { haptic.performHapticFeedback(ReorderHapticFeedbackType.START) },
                                    onDragStopped = { haptic.performHapticFeedback(ReorderHapticFeedbackType.END) },
                                )
                            },
                        )
                    }
                }
            }
        }
        PreferenceGroupDescription(description = stringResource(id = R.string.ios_cc_controls_footer))
    }
}

/** A control in the list: red minus / green plus, the icon tile, the name, then [trailing]. */
@Composable
private fun ControlRow(
    control: CcControl,
    included: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val label = stringResource(id = control.labelRes)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = IosSettingsDefaults.RowMinHeight)
            // In More Controls the whole row adds the control, like tapping its green button.
            .then(if (included) Modifier else Modifier.clickable(onClick = onToggle))
            .padding(start = 11.dp, end = if (trailing == null) 16.dp else 0.dp),
    ) {
        EditBadge(
            add = !included,
            description = stringResource(
                id = if (included) R.string.ios_cc_controls_remove else R.string.ios_cc_controls_add,
                label,
            ),
            onClick = onToggle,
        )
        Spacer(Modifier.width(7.dp))
        IosVectorTile(image = control.settingsIcon, color = control.tileColor)
        Spacer(Modifier.width(IosSettingsDefaults.LeadingGap))
        Text(
            text = label,
            style = IosTextStyles.Body,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 12.dp),
        )
        trailing?.invoke()
    }
}

/** reference edit-mode badge: a red circle with a minus, or a green one with a plus (32dp touch target). */
@Composable
private fun EditBadge(add: Boolean, description: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = description
                role = Role.Button
            },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (add) IosColors.Green else IosColors.Red),
        ) {
            Icon(
                imageVector = if (add) Icons.Rounded.Add else Icons.Rounded.Remove,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** The reference reorder grip (three grey lines); dragging it moves the row right away. */
@Composable
private fun DragHandle(
    scope: ReorderableScope,
    label: String,
    onDragStarted: () -> Unit,
    onDragStopped: () -> Unit,
) {
    val color = iosValueColor()
    Box(
        contentAlignment = Alignment.Center,
        modifier = with(scope) {
            Modifier
                .size(width = 56.dp, height = IosSettingsDefaults.RowMinHeight)
                .draggableHandle(
                    onDragStarted = { onDragStarted() },
                    onDragStopped = { onDragStopped() },
                )
                .semantics { contentDescription = label }
        },
    ) {
        Canvas(Modifier.size(width = 20.dp, height = 12.dp)) {
            val stroke = 1.6.dp.toPx()
            for (i in 0..2) {
                val y = stroke / 2 + (size.height - stroke) * i / 2f
                drawLine(
                    color = color,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

@Composable
private fun ControlCenterAccessRow(
    @StringRes title: Int,
    image: ImageVector,
    color: Color,
    allowed: Boolean,
    link: SystemLink,
    links: SystemLinks,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val open: () -> Unit = { links.launch(context, link) }
    IosHubRow(
        title = stringResource(id = title),
        onClick = open.takeIf { links.isAvailable(link) },
        modifier = modifier,
        icon = { IosVectorTile(image = image, color = color) },
        value = stringResource(id = if (allowed) R.string.ios_hub_allowed else R.string.ios_hub_not_allowed),
    )
}
