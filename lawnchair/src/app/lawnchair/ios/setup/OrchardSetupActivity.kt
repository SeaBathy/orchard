package app.lawnchair.ios.setup

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.lawnchair.ios.setup.OrchardSetup.Step
import app.lawnchair.ios.system.OrchardGestureSetup
import app.lawnchair.ui.theme.InterFontFamily
import com.android.launcher3.R
import kotlinx.coroutines.delay

/**
 * The "Set Up Orchard" screen ([OrchardSetup]): a short checklist. Tapping a row (or "Turn On
 * All", which goes through the needed ones in order) first says in one sentence what to do on
 * Android's screen, then opens it; coming back ticks the row off and moves on to the next.
 */
class OrchardSetupActivity : ComponentActivity() {

    private val roleRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        OrchardSetup.markShown(this)
        val carryOn = intent?.getBooleanExtra(OrchardSetup.EXTRA_CONTINUE, false) == true
        setContent {
            SetupScreen(
                roleRequest = roleRequest,
                carryOn = carryOn,
                onClose = { finish() },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        OrchardSetup.onSetupResumed()
    }
}

private val Blue = Color(0xFF007AFF)
private val Green = Color(0xFF34C759)

private class Palette(dark: Boolean) {
    val background = if (dark) Color.Black else Color(0xFFF2F2F7)
    val card = if (dark) Color(0xFF1C1C1E) else Color.White
    val text = if (dark) Color.White else Color.Black
    val secondary = if (dark) Color(0xFF98989F) else Color(0xFF6C6C70)
    val divider = if (dark) Color(0xFF38383A) else Color(0xFFE5E5EA)
    val pill = if (dark) Color(0xFF2C2C2E) else Color(0xFFE9E9EB)
}

@Composable
private fun SetupScreen(
    roleRequest: ActivityResultLauncher<Intent>,
    /** Reopened by the launcher after the Home step: go on with the next needed one. */
    carryOn: Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as ComponentActivity
    val colors = remember(isSystemInDarkTheme()) { Palette(false) }.let { Palette(isSystemInDarkTheme()) }

    // Bumped on every return to this screen: the rows read Android's state again.
    var refresh by remember { mutableIntStateOf(0) }
    // The step whose one-sentence instruction is showing, before Android's screen opens.
    var asking by rememberSaveable {
        mutableStateOf(if (carryOn) Step.entries.firstOrNull { it.needed && !OrchardSetup.isDone(context, it) } else null)
    }
    // The step whose Android screen was opened last.
    var opened by rememberSaveable { mutableStateOf<Step?>(null) }
    // "Turn On All": keep going through the needed steps.
    var walking by rememberSaveable { mutableStateOf(carryOn) }
    // Android refused a switch (restricted settings): explain the way around it.
    var restricted by rememberSaveable { mutableStateOf<Step?>(null) }
    // Android showed its "Restricted setting" message for this step: guide to App info > the three dots.
    var allowGuide by rememberSaveable { mutableStateOf<Step?>(null) }
    // App info was opened for this step ("Allow restricted settings").
    var awaitingAllow by rememberSaveable { mutableStateOf<Step?>(null) }
    var resumes by remember { mutableIntStateOf(0) }

    fun blockable(step: Step) = step == Step.GESTURES || step == Step.NOTIFICATIONS
    fun stage() = OrchardGestureSetup.restrictedStage(context)
    fun openStep(step: Step) {
        opened = step
        if (step == Step.HOME) OrchardSetup.onHomeStepOpened(walking)
        if (blockable(step)) OrchardSetup.awaitTurnOn(step)
        if (!OrchardSetup.open(activity, step, roleRequest)) {
            opened = null
            walking = false
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refresh++
                resumes++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Some steps finish while this screen stays in front (the helper app installs behind
    // Android's question): the rows look again every second and a half.
    LaunchedEffect(Unit) {
        while (true) {
            delay(1500)
            refresh++
        }
    }

    fun done(step: Step) = OrchardSetup.isDone(context, step)
    fun nextNeeded(): Step? = Step.entries.firstOrNull { it.needed && !done(it) }

    // Back from one of Android's screens.
    val gesturesToast = stringResource(R.string.ios_setup_hint_gestures, stringResource(R.string.ios_system_accessibility_label))
    val notificationsToast = stringResource(R.string.ios_setup_hint_notifications)
    LaunchedEffect(resumes) {
        val allowed = awaitingAllow
        if (allowed != null) {
            // Back from App info.
            awaitingAllow = null
            OrchardGestureSetup.noteAllowTried(context)
            delay(350)
            if (stage() == OrchardGestureSetup.RestrictedStage.NONE && !done(allowed)) {
                // Allowed: straight on to the switch itself, no extra tap.
                android.widget.Toast.makeText(
                    context,
                    if (allowed == Step.GESTURES) gesturesToast else notificationsToast,
                    android.widget.Toast.LENGTH_LONG,
                ).show()
                openStep(allowed)
            } else if (!done(allowed)) {
                allowGuide = allowed
            }
            refresh++
            return@LaunchedEffect
        }
        val last = opened ?: return@LaunchedEffect
        // The switch can take a moment to register.
        delay(350)
        refresh++
        // Still off after Android's own screen: Android refused it (restricted settings).
        if (!done(last) && blockable(last) && OrchardGestureSetup.mayNeedRestrictedSettings(context)) {
            OrchardGestureSetup.noteDenied(context)
        }
        if (!done(last) && blockable(last) && stage() == OrchardGestureSetup.RestrictedStage.CAN_ALLOW) {
            // Android said "Restricted setting": the next thing to do is allow it in App info.
            opened = null
            allowGuide = last
            return@LaunchedEffect
        }
        if (done(last)) {
            if (last == Step.GESTURES) OrchardGestureSetup.onEnabled(context)
            restricted = null
            opened = null
            if (walking) {
                val next = nextNeeded()
                if (next != null) asking = next else walking = false
            }
        } else {
            walking = false
            opened = null
            val blockable = last == Step.GESTURES || last == Step.NOTIFICATIONS
            if (blockable && OrchardGestureSetup.mayNeedRestrictedSettings(context)) restricted = last
        }
    }

    @Suppress("UNUSED_EXPRESSION")
    refresh
    val allNeededDone = nextNeeded() == null

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            .systemBarsPadding(),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(36.dp))
            Text(
                stringResource(R.string.ios_setup_title),
                color = colors.text,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = InterFontFamily,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(if (allNeededDone) R.string.ios_setup_all_done_subtitle else R.string.ios_setup_subtitle),
                color = colors.secondary,
                fontSize = 17.sp,
                lineHeight = 22.sp,
                fontFamily = InterFontFamily,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            Spacer(Modifier.height(24.dp))

            SectionLabel(stringResource(R.string.ios_setup_section_needed), colors)
            Card(colors) {
                val needed = Step.entries.filter { it.needed }
                needed.forEachIndexed { index, step ->
                    StepRow(step, done(step), colors) { asking = step }
                    if (index < needed.lastIndex) Divider(colors)
                }
            }
            Spacer(Modifier.height(22.dp))
            SectionLabel(stringResource(R.string.ios_setup_section_optional), colors)
            Card(colors) {
                val optional = Step.entries.filter { !it.needed }
                optional.forEachIndexed { index, step ->
                    StepRow(step, done(step), colors) { asking = step }
                    if (index < optional.lastIndex) Divider(colors)
                }
            }
            Spacer(Modifier.height(28.dp))

            PrimaryButton(
                text = stringResource(
                    when {
                        allNeededDone -> R.string.ios_setup_done
                        Step.entries.any { it.needed && done(it) } -> R.string.ios_setup_continue
                        else -> R.string.ios_setup_turn_on_all
                    },
                ),
            ) {
                val next = nextNeeded()
                if (next == null) {
                    onClose()
                } else {
                    walking = true
                    asking = next
                }
            }
            if (!allNeededDone) {
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onClose) {
                    Text(stringResource(R.string.ios_setup_not_now), color = Blue, fontSize = 17.sp, fontFamily = InterFontFamily)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    // One sentence about Android's screen, then it opens.
    asking?.let { step ->
        AlertDialog(
            onDismissRequest = {
                asking = null
                walking = false
            },
            containerColor = colors.card,
            title = { Text(stringResource(titleOf(step)), color = colors.text, fontFamily = InterFontFamily, fontWeight = FontWeight.SemiBold) },
            text = {
                val first = blockable(step) && stage() == OrchardGestureSetup.RestrictedStage.BLOCKED_UNSEEN
                Text(
                    if (first) {
                        stringResource(
                            R.string.ios_setup_hint_blocked_first,
                            if (step == Step.GESTURES) stringResource(R.string.ios_system_accessibility_label) else "Orchard",
                        )
                    } else {
                        hintOf(step)
                    },
                    color = colors.text,
                    fontSize = 17.sp,
                    lineHeight = 23.sp,
                    fontFamily = InterFontFamily,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        asking = null
                        restricted = null
                        if (step.inApp) {
                            // A setting of Orchard's own: nothing to open.
                            OrchardSetup.turnOn(context, step)
                            refresh++
                        } else if (blockable(step) && stage() == OrchardGestureSetup.RestrictedStage.CAN_ALLOW) {
                            // Android already said "Restricted setting": allow it first.
                            allowGuide = step
                        } else {
                            openStep(step)
                        }
                    },
                ) {
                    Text(stringResource(R.string.ios_setup_continue), color = Blue, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFamily = InterFontFamily)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        asking = null
                        walking = false
                    },
                ) {
                    Text(stringResource(R.string.ios_setup_not_now), color = Blue, fontSize = 17.sp, fontFamily = InterFontFamily)
                }
            },
        )
    }

    // Android said "Restricted setting": App info > the three dots > Allow restricted settings.
    allowGuide?.let { step ->
        val allowToast = stringResource(R.string.ios_setup_allow_toast)
        val view = androidx.compose.ui.platform.LocalView.current
        LaunchedEffect(step) { view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
        AlertDialog(
            onDismissRequest = {
                allowGuide = null
                walking = false
            },
            containerColor = colors.card,
            title = { Text(stringResource(R.string.ios_setup_allow_title), color = colors.text, fontFamily = InterFontFamily, fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    ThreeDotsHint(colors)
                    Spacer(Modifier.height(14.dp))
                    Text(stringResource(R.string.ios_setup_allow_message), color = colors.text, fontSize = 16.sp, lineHeight = 22.sp, fontFamily = InterFontFamily)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        allowGuide = null
                        awaitingAllow = step
                        if (OrchardGestureSetup.openAppInfo(context)) {
                            // Shown over Android's App info screen, twice so it stays long enough to read.
                            android.widget.Toast.makeText(context, allowToast, android.widget.Toast.LENGTH_LONG).show()
                            android.widget.Toast.makeText(context, allowToast, android.widget.Toast.LENGTH_LONG).show()
                        } else {
                            awaitingAllow = null
                        }
                    },
                ) {
                    Text(stringResource(R.string.ios_setup_restricted_open_app_info), color = Blue, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFamily = InterFontFamily)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        // No such menu on this phone: try the switch itself again.
                        allowGuide = null
                        openStep(step)
                    },
                ) {
                    Text(stringResource(R.string.ios_setup_allow_no_menu), color = Blue, fontSize = 17.sp, fontFamily = InterFontFamily)
                }
            },
        )
    }

    // Android blocked the switch: the way around it.
    restricted?.let { step ->
        AlertDialog(
            onDismissRequest = { restricted = null },
            containerColor = colors.card,
            title = { Text(stringResource(R.string.ios_setup_restricted_title), color = colors.text, fontFamily = InterFontFamily, fontWeight = FontWeight.SemiBold) },
            text = { Text(stringResource(R.string.ios_setup_restricted_message), color = colors.text, fontSize = 16.sp, lineHeight = 22.sp, fontFamily = InterFontFamily) },
            confirmButton = {
                TextButton(onClick = { OrchardGestureSetup.openAppInfo(context) }) {
                    Text(stringResource(R.string.ios_setup_restricted_open_app_info), color = Blue, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFamily = InterFontFamily)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        restricted = null
                        asking = step
                    },
                ) {
                    Text(stringResource(R.string.ios_setup_restricted_try_again), color = Blue, fontSize = 17.sp, fontFamily = InterFontFamily)
                }
            },
        )
    }
}

private fun titleOf(step: Step): Int = when (step) {
    Step.HOME -> R.string.ios_setup_home_title
    Step.GESTURES -> R.string.ios_setup_gestures_title
    Step.NOTIFICATIONS -> R.string.ios_setup_notifications_title
    Step.SWITCHES -> R.string.ios_setup_switches_title
    Step.LOCK_SCREEN -> R.string.ios_setup_lock_title
    Step.BRIGHTNESS -> R.string.ios_setup_brightness_title
    Step.FOCUS -> R.string.ios_setup_focus_title
}

private fun summaryOf(step: Step): Int = when (step) {
    Step.HOME -> R.string.ios_setup_home_summary
    Step.GESTURES -> R.string.ios_setup_gestures_summary
    Step.NOTIFICATIONS -> R.string.ios_setup_notifications_summary
    Step.SWITCHES -> R.string.ios_setup_switches_summary
    Step.LOCK_SCREEN -> R.string.ios_setup_lock_summary
    Step.BRIGHTNESS -> R.string.ios_setup_brightness_summary
    Step.FOCUS -> R.string.ios_setup_focus_summary
}

@Composable
private fun hintOf(step: Step): String = when (step) {
    Step.HOME -> stringResource(R.string.ios_setup_hint_home)
    Step.GESTURES -> stringResource(R.string.ios_setup_hint_gestures, stringResource(R.string.ios_system_accessibility_label))
    Step.NOTIFICATIONS -> stringResource(R.string.ios_setup_hint_notifications)
    Step.SWITCHES -> stringResource(R.string.ios_setup_hint_switches)
    Step.LOCK_SCREEN -> stringResource(R.string.ios_setup_hint_lock)
    Step.BRIGHTNESS -> stringResource(R.string.ios_setup_hint_brightness)
    Step.FOCUS -> stringResource(R.string.ios_setup_hint_focus)
}

@Composable
private fun SectionLabel(text: String, colors: Palette) {
    Text(
        text.uppercase(),
        color = colors.secondary,
        fontSize = 13.sp,
        fontFamily = InterFontFamily,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, bottom = 7.dp),
    )
}

@Composable
private fun Card(colors: Palette, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.card),
    ) { content() }
}

@Composable
private fun Divider(colors: Palette) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 60.dp)
            .height(0.6.dp)
            .background(colors.divider),
    )
}

@Composable
private fun StepRow(step: Step, done: Boolean, colors: Palette, onTurnOn: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = !done, onClick = onTurnOn)
            .heightIn(min = 72.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(if (done) Green else colors.pill),
            contentAlignment = Alignment.Center,
        ) {
            if (done) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(stringResource(titleOf(step)), color = colors.text, fontSize = 17.sp, fontWeight = FontWeight.Medium, fontFamily = InterFontFamily)
            Text(stringResource(summaryOf(step)), color = colors.secondary, fontSize = 14.sp, lineHeight = 18.sp, fontFamily = InterFontFamily)
        }
        Spacer(Modifier.width(10.dp))
        if (done) {
            Text(stringResource(R.string.ios_setup_on), color = colors.secondary, fontSize = 16.sp, fontFamily = InterFontFamily)
        } else {
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(colors.pill)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text(stringResource(R.string.ios_setup_turn_on), color = Blue, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = InterFontFamily)
            }
        }
    }
}

@Composable
private fun PrimaryButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Blue)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFamily = InterFontFamily)
    }
}

/** A little picture of Android's App info title bar with the three dots pulsing in its corner. */
@Composable
private fun ThreeDotsHint(colors: Palette) {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "three dots")
    val pulse = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(1100),
            androidx.compose.animation.core.RepeatMode.Restart,
        ),
        label = "three dots pulse",
    )
    Box(
        Modifier
            .fillMaxWidth()
            .height(60.dp)
            .background(colors.pill, androidx.compose.foundation.shape.RoundedCornerShape(14.dp)),
    ) {
        Text(
            "App info",
            color = colors.text,
            fontSize = 18.sp,
            fontFamily = InterFontFamily,
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 16.dp),
        )
        Box(
            Modifier.align(Alignment.CenterEnd).padding(end = 10.dp).size(44.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .graphicsLayer {
                        val p = pulse.value
                        scaleX = 0.45f + 0.55f * p
                        scaleY = 0.45f + 0.55f * p
                        alpha = 0.55f * (1f - p)
                    }
                    .background(Blue, androidx.compose.foundation.shape.CircleShape),
            )
            Text("\u22EE", color = Blue, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        }
    }
}
