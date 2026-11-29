package app.lawnchair.ios

import androidx.compose.material.icons.rounded.Favorite
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AirplanemodeActive
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.ScreenLockRotation
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.lawnchair.ios.controlcenter.CcCircleButton
import app.lawnchair.ios.controlcenter.CcControl
import app.lawnchair.ios.controlcenter.CcExpansion
import app.lawnchair.ios.controlcenter.CcGreen
import app.lawnchair.ios.controlcenter.CcModuleCorner
import app.lawnchair.ios.controlcenter.CcOrange
import app.lawnchair.ios.controlcenter.CcPurple
import app.lawnchair.ios.controlcenter.CcRect
import app.lawnchair.ios.controlcenter.CcRed
import app.lawnchair.ios.controlcenter.CcSecondaryText
import app.lawnchair.ios.controlcenter.CcTileColor
import app.lawnchair.ios.controlcenter.CcTileOffIcon
import app.lawnchair.ios.controlcenter.CcToggleCircle
import app.lawnchair.ios.controlcenter.CcBlue
import app.lawnchair.ios.controlcenter.CcVerticalSlider
import app.lawnchair.ios.controlcenter.CcYellow
import app.lawnchair.ios.controlcenter.ExpandedBrightness
import app.lawnchair.ios.controlcenter.ExpandedConnectivityCard
import app.lawnchair.ios.controlcenter.ccLongPress
import app.lawnchair.ios.controlcenter.ccTick
import app.lawnchair.ios.controlcenter.ccTile
import app.lawnchair.ios.motion.IosMotion
import app.lawnchair.ios.motion.traceSection
import app.lawnchair.ios.system.OrchardSystem
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.ui.preferences.PreferenceActivity
import app.lawnchair.ui.theme.InterFontFamily
import app.lawnchair.util.ProvideLifecycleState
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.util.SystemUiController
import com.android.launcher3.views.BaseDragLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The reference Control Center geometry, measured on a 427dp-wide screen (1pt ≈ 1.086dp).
// Everything is multiplied by a scale factor derived from the screen width (see ControlCenter).
private val RefWidth = 427.dp

/** A 1x1 control (always a circle). Pitch = CellSize + CellGap = 90dp. */
private val CellSize = 74.dp
private val CellGap = 16.dp

/** Top of the first module row, measured from the top of the screen. */
private val GridTop = 141.dp

/** The "+" / power row above the modules: touch height, gap to the modules, glyph size. */
private val HeaderHeight = 44.dp
private val HeaderGap = 18.dp
private val HeaderGlyphSize = 22.dp

/** Cell rows of the fixed modules: 2x2 connectivity / media, then Focus and the sliders. */
private const val ModuleRows = 4

/** The original grid (modules + one row of four controls): the scale never drops far below it. */
private const val BaseRows = 5

/** With many control rows on a short screen, shrink at most this much more, then scroll. */
private const val MinFitShrink = 0.85f

/** Round controls per row. */
private const val ControlsPerRow = 4

/** Keeps the panel phone-sized on tablets. */
private const val MaxScale = 1.5f

/** Height of [rows] cell rows and the gaps between them. */
private fun gridHeight(rows: Int): Dp = CellSize * rows + CellGap * (rows - 1).coerceAtLeast(0)

/**
 * Control Center's state and behaviour, wherever it is shown: in the launcher's drag layer
 * ([ControlCenterView]) or in Orchard's overlay window over other apps
 * (app.lawnchair.ios.system.OverlayPanelHost).
 *
 * It comes down with the finger (1:1, [beginDrag] / [trackDrag] / [endDrag]) or with a spring
 * ([show]); progress is owned here ([PanelProgress]), so the hosts don't depend on Compose's frame
 * clock. Everything that opens a screen closes the panel first ([ControlCenterActions.beforeOpen]),
 * so nothing opens hidden behind an overlay window.
 */
internal class ControlCenterPanel(
    context: Context,
    private val host: PanelHost,
) : PullDownPanel {

    private val density = context.resources.displayMetrics.density
    private val flingVelocity = FLING_VELOCITY_DP * density
    private val maxDragDistance = MAX_DRAG_DISTANCE_DP * density

    val actions = ControlCenterActions(context).apply { beforeOpen = { host.requestClose(true) } }

    /**
     * The optional round controls, as set in Settings > Control Center (read once per opening).
     * Screenshot / Lock Screen only while Orchard's accessibility service runs.
     */
    private val panelContext = context

    private fun readControls(): List<CcControl> =
        CcControl.parse(PreferenceManager.getInstance(panelContext).iosControlCenterControls.get())
            .filter { it.isAvailable(OrchardSystem.isServiceRunning) }

    // State, so a panel that is kept between openings picks up a changed setting.
    private fun readItems(): List<app.lawnchair.ios.controlcenter.CcItem> = app.lawnchair.ios.controlcenter.CcItem.parse(
        PreferenceManager.getInstance(panelContext).iosControlCenterLayout.get(),
        readControls(),
    )

    private var items by mutableStateOf(readItems())

    /** On screen (opening, open or closing). False while the panel is kept ready, invisible. */
    private val active = mutableStateOf(false)

    private fun prepareOpen() {
        items = readItems()
        active.value = true
    }

    /**
     * The controls as rearranged in Control Center itself. Controls that are in the saved list
     * but can't be shown right now (they need Swipe Gestures) keep their place at the end.
     */
    private fun saveItems(visible: List<app.lawnchair.ios.controlcenter.CcItem>) {
        val prefs = PreferenceManager.getInstance(panelContext)
        val shown = visible.mapNotNull { it.control }
        val before = items.mapNotNull { it.control }
        val hidden = CcControl.parse(prefs.iosControlCenterControls.get()).filter { it !in shown && it !in before }
        items = visible
        runCatching {
            prefs.iosControlCenterControls.set(CcControl.serialize(shown + hidden))
            prefs.iosControlCenterLayout.set(app.lawnchair.ios.controlcenter.CcItem.serialize(visible))
        }
    }

    /** A module is expanded (touch and hold): back collapses it instead of closing the panel. */
    private val expanded = mutableStateOf(false)
    private val collapseRequests = mutableIntStateOf(0)
    private val progress = PanelProgress(host::applyBackdrop)

    /** Runs once the panel is gone (Screenshot, Lock Screen). */
    private var afterClose: (() -> Unit)? = null

    /** Velocity (progress per second) of the release that closes the panel: carried into the close spring. */
    private var closeVelocity = 0f

    override var isOpen = false
        private set

    /** How far the finger travels for the panel to be fully open. */
    private val dragDistance: Float
        get() = (host.panelHeight * DRAG_DISTANCE_FRACTION).coerceIn(1f, maxDragDistance)

    override fun beginDrag(startY: Float) {
        prepareOpen()
        isOpen = true
        progress.snapTo(0f)
    }

    override fun show() {
        prepareOpen()
        isOpen = true
        progress.settle(1f, 0f, IosMotion.PANEL_OPEN)
        // A light tick as the panel comes down, like the reference design.
        IosHaptics.tick(host.anchorView)
    }

    override fun trackDrag(displacement: Float) {
        if (!isOpen) return
        progress.snapTo((displacement / dragDistance).coerceIn(0f, 1f))
    }

    override fun endDrag(velocity: Float) {
        if (!isOpen) return
        val pxPerSecond = velocity * 1000f
        val open = when {
            pxPerSecond > flingVelocity -> true
            pxPerSecond < -flingVelocity -> false
            else -> progress.value >= OPEN_THRESHOLD
        }
        if (open) {
            progress.settle(1f, IosMotion.progressVelocity(pxPerSecond, dragDistance), IosMotion.PANEL_OPEN)
            IosHaptics.tick(host.anchorView)
        } else {
            closeVelocity = IosMotion.progressVelocity(pxPerSecond, dragDistance)
            host.requestClose(true)
        }
    }

    override fun cancelDrag() = host.requestClose(true)

    /** The user drags the open panel by [delta] px (negative = up, towards closed), 1:1. */
    private fun userDragBy(delta: Float) {
        if (!isOpen || delta == 0f) return
        progress.snapTo((progress.value + delta / dragDistance).coerceIn(0f, 1f))
    }

    /** ...and lets go with [velocity] px/s: closes on an upward flick or once dragged far enough. */
    private fun userDragEnd(velocity: Float) {
        if (!isOpen) return
        val stayOpen = when {
            velocity < -flingVelocity -> false
            velocity > flingVelocity -> true
            else -> progress.value >= STAY_OPEN_THRESHOLD
        }
        if (stayOpen) {
            if (progress.value != 1f) {
                progress.settle(1f, IosMotion.progressVelocity(velocity, dragDistance), IosMotion.PANEL_OPEN)
            }
        } else {
            closeVelocity = IosMotion.progressVelocity(velocity, dragDistance)
            host.requestClose(true)
        }
    }

    /** Closes, then runs [then] once the panel is off the screen (e.g. a screenshot without it). */
    fun closeThen(then: () -> Unit) {
        when {
            isOpen -> {
                afterClose = then
                host.requestClose(true)
            }
            // Already animating closed: runs at the end of that.
            progress.isSettling -> afterClose = then
            else -> then()
        }
    }

    override fun performClose(animate: Boolean) {
        if (!isOpen) return
        isOpen = false
        // Only an upward release speeds the close up.
        val velocity = closeVelocity.coerceAtMost(0f)
        closeVelocity = 0f
        if (animate && host.canAnimate) {
            progress.settle(0f, velocity, IosMotion.PANEL_CLOSE, ::finishClose)
        } else {
            finishClose()
        }
    }

    private fun finishClose() {
        progress.snapTo(0f)
        active.value = false
        host.onPanelClosed()
        val then = afterClose ?: return
        afterClose = null
        then()
    }

    override fun cancelAnimation() = progress.cancel()

    override fun onBackPressed() {
        if (expanded.value) collapseRequests.intValue++ else host.requestClose(true)
    }

    override fun onAttached() = actions.register()

    override fun onDetached() = actions.unregister()

    @Composable
    override fun Content() {
        ControlCenter(
            actions = actions,
            items = items,
            onItemsChange = ::saveItems,
            active = active.value,
            progress = { progress.value },
            collapseRequests = collapseRequests.intValue,
            onRequestClose = { host.requestClose(true) },
            onDragBy = ::userDragBy,
            onDragEnd = ::userDragEnd,
            onCloseThen = ::closeThen,
            onExpandedChange = { expanded.value = it },
        )
    }

    private companion object {
        const val FLING_VELOCITY_DP = IosMotion.PANEL_FLING_VELOCITY_DP

        /** Fully open after the finger moved this share of the screen height, at most [MAX_DRAG_DISTANCE_DP]. */
        const val DRAG_DISTANCE_FRACTION = 0.4f
        const val MAX_DRAG_DISTANCE_DP = 320f

        /** A released swipe opens the panel past this progress (or with a downward fling). */
        const val OPEN_THRESHOLD = 0.35f

        /** Dragging the open panel up closes it below this progress (or with an upward flick). */
        const val STAY_OPEN_THRESHOLD = 0.75f

        // Springs: IosMotion.PANEL_OPEN (a hint of bounce with a fling) / PANEL_CLOSE (faster,
        // critically damped), shared with Spotlight, Notification Center and the Today View.
    }
}

/**
 * An Orchard Control Center that slides down over the home screen ([ControlCenterPanel] in the
 * launcher's drag layer). Opened by swiping down from the top-right of the home screen, or from the
 * top-right edge of the screen with "Swipe from Top Edge Everywhere" (OrchardTopEdgePanels).
 */
@SuppressLint("ViewConstructor")
class ControlCenterView private constructor(private val launcher: Launcher) :
    AbstractFloatingView(launcher, null),
    PanelDrag {

    private val host = object : PanelHost {
        override val anchorView: View get() = launcher.dragLayer
        override val panelHeight: Float
            get() = (this@ControlCenterView.height.takeIf { it > 0 } ?: launcher.dragLayer.height).coerceAtLeast(1).toFloat()

        // Compose pauses its frame clock once the launcher stops, so only animate while visible.
        override val canAnimate: Boolean get() = isAttachedToWindow && launcher.isStarted
        override fun applyBackdrop(progress: Float) = setBackgroundBlur(progress)
        override fun requestClose(animate: Boolean) = close(animate)
        override fun onPanelClosed() = park()
    }

    private val panel = ControlCenterPanel(launcher, host)

    /**
     * Closed but kept in the drag layer, invisible, with its composition alive. Building Control
     * Center from scratch costs a couple of long frames right as the finger starts pulling; a
     * parked panel only has to become visible.
     */
    private var parked = false

    private fun park() {
        mIsOpen = false
        panel.cancelAnimation()
        setBackgroundBlur(0f)
        if (parent == null) return
        launcher.systemUiController.updateUiState(SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET, 0)
        parked = true
        visibility = INVISIBLE
    }

    private fun unpark() {
        panel.cancelAnimation()
        parked = false
        mIsOpen = true
        alpha = 1f
        visibility = VISIBLE
        bringToFront()
        launcher.systemUiController.updateUiState(
            SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET,
            SystemUiController.FLAG_DARK_STATUS or SystemUiController.FLAG_DARK_NAV,
        )
    }

    private fun attachParked() {
        mIsOpen = false
        parked = true
        visibility = INVISIBLE
        launcher.dragLayer.addView(this)
        warmDraw()
    }

    /**
     * Parked right after being built: shown fully transparent for a couple of frames first, so
     * the first real opening doesn't also pay for the first draw (text, icons, shaders).
     */
    private fun warmDraw() {
        alpha = 0f
        visibility = VISIBLE
        postOnAnimation {
            postOnAnimation {
                if (parked) visibility = INVISIBLE
                alpha = 1f
            }
        }
    }

    // A parked (or warming) panel never takes a touch.
    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean = if (parked) false else super.dispatchTouchEvent(ev)

    init {
        layoutParams = BaseDragLayer.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { ignoreInsets = true }
        addView(
            ComposeView(launcher).apply {
                setContent {
                    ProvideLifecycleState { panel.Content() }
                }
            },
            LayoutParams(MATCH_PARENT, MATCH_PARENT),
        )
    }

    private fun attach() {
        mIsOpen = true
        launcher.dragLayer.addView(this)
        launcher.systemUiController.updateUiState(
            SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET,
            SystemUiController.FLAG_DARK_STATUS or SystemUiController.FLAG_DARK_NAV,
        )
    }

    override fun trackDrag(displacement: Float) {
        if (mIsOpen) panel.trackDrag(displacement)
    }

    override fun endDrag(velocity: Float) {
        if (mIsOpen) panel.endDrag(velocity)
    }

    override fun cancelDrag() = close(true)

    override fun handleClose(animate: Boolean) {
        if (!mIsOpen) return
        mIsOpen = false
        panel.performClose(animate)
    }

    override fun onBackInvoked() = panel.onBackPressed()

    private fun removeSelf() {
        mIsOpen = false
        panel.cancelAnimation()
        if (parent == null) return
        launcher.systemUiController.updateUiState(SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET, 0)
        launcher.dragLayer.removeView(this)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        panel.onAttached()
    }

    // Also runs if the launcher is recreated while the panel is open.
    override fun onDetachedFromWindow() {
        panel.onDetached()
        setBackgroundBlur(0f)
        super.onDetachedFromWindow()
    }

    // Frosted look: blur the home screen icons behind the panel. Through HomeBlur, so that the
    // panel closing doesn't wipe a blur another surface started meanwhile.
    private fun setBackgroundBlur(progress: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val radius = 60f * progress
        HomeBlur.set(this, radius, if (radius < 1f) emptyList() else HomeBlur.homeScreenViews(launcher))
    }

    // A parked panel is not a floating view as far as the launcher is concerned.
    override fun isOfType(type: Int) = !parked && type and TYPE_COMPOSE_VIEW != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent?) = false

    companion object {
        /** This launcher's Control Center view, if one is in its drag layer (open, closing or parked). */
        private fun find(launcher: Launcher): ControlCenterView? {
            val layer = launcher.dragLayer ?: return null
            for (i in layer.childCount - 1 downTo 0) {
                (layer.getChildAt(i) as? ControlCenterView)?.let { return it }
            }
            return null
        }

        /** The kept panel made visible again, or a new one. */
        private fun obtain(launcher: Launcher): ControlCenterView {
            val existing = find(launcher)
            if (existing != null) {
                existing.unpark()
                return existing
            }
            return traceSection(TRACE_CREATE) { ControlCenterView(launcher).also { it.attach() } }
        }

        /** Builds the panel ahead of time, invisible, so the first pull is as quick as the next ones. */
        @JvmStatic
        fun prewarm(launcher: Launcher) {
            if (launcher.isDestroyed || launcher.dragLayer == null || find(launcher) != null) return
            ControlCenterView(launcher).attachParked()
        }

        /** Opens with a spring (a fling on the home screen). */
        @JvmStatic
        fun show(launcher: Launcher) {
            // Already open, or still animating closed.
            val existing = find(launcher)
            if (existing != null && !existing.parked) return
            obtain(launcher).panel.show()
        }

        /** Creation + first composition, in systrace / Perfetto (see IosOverlayPrewarm). */
        private const val TRACE_CREATE = "Orchard.controlcenter.create"

        /**
         * Adds the panel fully closed for a swipe down (the home screen's top-right, or the
         * top-edge strip while the launcher is in front); drive it with [trackDrag] and finish with
         * [endDrag]. Returns null if it can't open now (not on the home screen, something open).
         */
        @JvmStatic
        fun beginDrag(launcher: Launcher): ControlCenterView? {
            if (!launcher.isInState(LauncherState.NORMAL)) return null
            // Only OPEN views block the drag (the Today View keeps its panel attached while closed).
            if (getOpenView<AbstractFloatingView>(launcher, TYPE_ALL) != null) return null
            // The kept panel (or one still animating closed) is picked up by the new drag.
            return obtain(launcher).also { it.panel.beginDrag(0f) }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ControlCenter(
    actions: ControlCenterActions,
    items: List<app.lawnchair.ios.controlcenter.CcItem>,
    /** Things were rearranged, resized, removed or added in edit mode. */
    onItemsChange: (List<app.lawnchair.ios.controlcenter.CcItem>) -> Unit,
    /** On screen; false while the composed panel is only kept ready for the next opening. */
    active: Boolean,
    /** 0 = closed, 1 = open; owned by [ControlCenterPanel]. Only read in draw / layer blocks. */
    progress: () -> Float,
    collapseRequests: Int,
    onRequestClose: () -> Unit,
    /** The open panel dragged by px (negative = up) / released with px/s: see ControlCenterPanel. */
    onDragBy: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
    /** Closes the panel, then runs the action once it is off the screen. */
    onCloseThen: (() -> Unit) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
) {
    val dragVelocity = remember { androidx.compose.ui.input.pointer.util.VelocityTracker() }
    // The reference design: "+" puts Control Center in edit mode (controls jiggle, drag to rearrange, "-" to
    // remove, "Add a Control" at the bottom); a tap on empty space ends it.
    var editing by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    // The reference pages: 0 = the user's own page, 1 = Connectivity. The icons on the right edge switch.
    var page by remember { mutableStateOf(0) }
    var torchLevel by remember { mutableStateOf(1f) }
    var state by remember { mutableStateOf(actions.read()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current

    // Touch and hold on a module expands it into a bigger card (the reference design); 0..1, springy.
    var expansion by remember { mutableStateOf<CcExpansion?>(null) }
    val expandProgress = remember { Animatable(0f) }

    // Keep toggles in sync with changes made in system panels or elsewhere, while visible.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, active) {
        if (!active) {
            // Kept ready but off screen: no polling, and the next opening starts collapsed.
            editing = false
            adding = false
            page = 0
            expandProgress.snapTo(0f)
            expansion = null
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                state = withContext(Dispatchers.IO) { actions.read() }
                delay(700)
            }
        }
    }
    fun refresh() {
        scope.launch {
            delay(150)
            state = withContext(Dispatchers.IO) { actions.read() }
        }
    }
    fun launch(action: () -> Unit) {
        onRequestClose()
        action()
    }
    // A collapse interrupted by an expand (or the other way round) is cancelled by animateTo.
    fun expand(which: CcExpansion) {
        IosHaptics.press(view)
        expansion = which
        scope.launch {
            // A module zooms open like a folder (IosMotion.FOLDER_OPEN), and back.
            expandProgress.animateTo(1f, IosMotion.FOLDER_OPEN.spec())
        }
    }
    fun collapse() {
        if (expansion == null) return
        scope.launch {
            expandProgress.animateTo(0f, IosMotion.FOLDER_CLOSE.spec())
            expansion = null
        }
    }
    LaunchedEffect(expansion) { onExpandedChange(expansion != null) }
    LaunchedEffect(collapseRequests) { if (collapseRequests > 0) collapse() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind { drawRect(Color.Black.copy(alpha = 0.45f * progress())) }
            .pointerInput(Unit) {
                detectTapGestures {
                    // Editing: a tap on empty space is "Done". Otherwise it closes the panel.
                    if (editing) {
                        editing = false
                        adding = false
                    } else {
                        onRequestClose()
                    }
                }
            }
            // A drag on empty space moves the panel with the finger (up = towards closed)...
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { dragVelocity.resetTracking() },
                    onDragEnd = { onDragEnd(dragVelocity.calculateVelocity().y) },
                    onDragCancel = { onDragEnd(0f) },
                    onVerticalDrag = { change, amount ->
                        dragVelocity.addPosition(change.uptimeMillis, change.position)
                        onDragBy(amount)
                    },
                )
            }
            // ...and so does a swipe up from the bottom of the screen, over anything (the reference design).
            .bottomEdgeCloseDrag(zone = 140.dp, onDragBy = onDragBy, onDragEnd = onDragEnd),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                // Only side insets (landscape cutouts / nav bar); the top position is measured from
                // the top of the screen and checked against the status bar below.
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .graphicsLayer {
                    val p = progress()
                    alpha = p
                    val scale = 0.86f + 0.14f * p
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(1f, 0f)
                    // Lifts a little on its way out, so it visibly follows a swipe up.
                    translationY = -(1f - p) * 56.dp.toPx()
                },
        ) {
            // Our Orchard status bar hides the system one on home; use the stable inset height. (An
            // overlay window over other apps gets no status bar inset: LocalPanelInsets has it.)
            val statusTop = maxOf(
                WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding(),
                LocalPanelInsets.current.top,
            )
            // Modules, then the user's round controls in rows of four.
            val controls = remember(items) { items.mapNotNull { it.control } }
            val packed = remember(items) { app.lawnchair.ios.controlcenter.CcItem.pack(items) }
            val rows = maxOf(packed.rowCount, 1)
            // Scale with the screen width, but keep the whole grid on screen (landscape) and
            // phone-sized on tablets. With many controls on a short screen, shrink only a little
            // below the original grid's fit and scroll the rest. Never negative, even for a
            // transient 0x0 layout pass.
            val available = maxHeight - 24.dp
            val s = minOf(
                maxWidth / RefWidth,
                maxOf(
                    available / (GridTop + gridHeight(rows)),
                    available / (GridTop + gridHeight(BaseRows)) * MinFitShrink,
                ),
                MaxScale,
            ).coerceAtLeast(0f)
            val cell = CellSize * s
            val gap = CellGap * s
            val module = cell * 2 + gap
            val headerHeight = HeaderHeight * s
            val headerGap = HeaderGap * s
            // Modules start GridTop (141dp) from the top of the screen, with the header row just
            // above them; on a short screen the header is pushed below the status bar instead.
            val headerTop = maxOf((GridTop - HeaderHeight - HeaderGap) * s, statusTop)
            val gridWidth = cell * 4 + gap * 3
            val bottomInset = 24.dp * s
            val overflows = headerTop + headerHeight + headerGap + gridHeight(rows) * s + bottomInset > maxHeight
            val scroll = rememberScrollState()

            // Wraps its rows (4 cells + 3 gaps = 344dp) and is centered, giving ~41dp side margins.
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .graphicsLayer {
                        // Behind an expanded module the rest of Control Center blurs and dims.
                        val e = expandProgress.value.coerceIn(0f, 1f)
                        alpha = 1f - 0.7f * e
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            val radius = 20.dp.toPx() * e
                            renderEffect = if (radius >= 1f) BlurEffect(radius, radius, TileMode.Decal) else null
                        }
                    }
                    .verticalScroll(scroll, enabled = overflows)
                    .padding(top = headerTop, bottom = bottomInset),
            ) {
                HeaderRow(
                    width = gridWidth,
                    height = headerHeight,
                    scale = s,
                    onAdd = {
                        editing = !editing
                        adding = false
                    },
                    onPower = {
                        if (OrchardSystem.isServiceRunning) {
                            onCloseThen {
                                OrchardSystem.performGlobalAction(
                                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_POWER_DIALOG,
                                )
                            }
                        }
                    },
                )
                Spacer(Modifier.height(headerGap))
                if (page == 1 && !editing) {
                    @Composable
                    fun wide(label: String, icon: ImageVector, on: Boolean, tint: Color, onClick: () -> Unit) {
                        androidx.compose.runtime.CompositionLocalProvider(
                            app.lawnchair.ios.controlcenter.LocalCcWideTile provides
                                app.lawnchair.ios.controlcenter.CcWideTile(module, label, s),
                        ) {
                            CcCircleButton(cell, icon, on, onTint = tint, onClick = onClick)
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            wide("Airplane Mode", Icons.Rounded.AirplanemodeActive, state.airplane, CcOrange) {
                                if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.AIRPLANE, !state.airplane, ::refresh)) launch(actions::openAirplane)
                            }
                            wide("Mobile Data", Icons.Rounded.CellTower, state.cellular, CcGreen) {
                                if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.MOBILE_DATA, !state.cellular, ::refresh)) launch(actions::openCellular)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            wide("Wi\u2011Fi", Icons.Rounded.Wifi, state.wifi, CcBlue) {
                                if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.WIFI, !state.wifi, ::refresh)) launch(actions::openWifi)
                            }
                            wide("Bluetooth", Icons.Rounded.Bluetooth, state.bluetooth, CcBlue) {
                                if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.BLUETOOTH, !state.bluetooth, ::refresh)) launch(actions::openBluetooth)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            wide("Personal Hotspot", CcControl.HOTSPOT.icon(), state.hotspot, CcGreen) { launch(actions::openHotspot) }
                            wide("VPN", CcControl.LOCK_SCREEN.icon(), state.vpn, CcBlue) { launch(actions::openVpn) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            wide("Location", CcControl.LOCATION.icon(), state.location, CcBlue) { launch(actions::openLocation) }
                            wide("NFC", CcControl.NFC.icon(), false, CcBlue) { launch(actions::openNfc) }
                        }
                    }
                } else
                app.lawnchair.ios.controlcenter.CcLayoutGrid(
                    items = items,
                    editing = editing,
                    cell = cell,
                    gap = gap,
                    onChange = { if (it != items) onItemsChange(it) },
                ) { entry, width, _ ->
                    val wideTile = if (entry.wide && entry.resizable) {
                        app.lawnchair.ios.controlcenter.CcWideTile(
                            width,
                            when (entry.module) {
                                app.lawnchair.ios.controlcenter.CcModule.ROTATION -> "Orientation Lock"
                                app.lawnchair.ios.controlcenter.CcModule.MIRRORING -> "Screen Mirroring"
                                else -> entry.control?.let { androidx.compose.ui.res.stringResource(it.labelRes) }.orEmpty()
                            },
                            s,
                        )
                    } else {
                        null
                    }
                    androidx.compose.runtime.CompositionLocalProvider(
                        app.lawnchair.ios.controlcenter.LocalCcWideTile provides wideTile,
                    ) {
                        when (entry.module) {
                            app.lawnchair.ios.controlcenter.CcModule.CONNECTIVITY ->
                                ConnectivityBlock(module, s, state, actions, ::launch, ::refresh) { expand(CcExpansion.CONNECTIVITY) }

                            app.lawnchair.ios.controlcenter.CcModule.MEDIA -> MediaBlock(module, s, state, actions, ::refresh)

                            app.lawnchair.ios.controlcenter.CcModule.ROTATION ->
                                CcCircleButton(cell, Icons.Rounded.ScreenLockRotation, state.rotationLocked, onTint = CcOrange) {
                                    actions.toggleRotationLock()
                                    refresh()
                                }

                            app.lawnchair.ios.controlcenter.CcModule.MIRRORING ->
                                CcCircleButton(cell, Icons.Rounded.ScreenShare, false) {
                                    launch(actions::openScreenMirroring)
                                }

                            app.lawnchair.ios.controlcenter.CcModule.FOCUS ->
                                if (entry.wide) {
                                    androidx.compose.runtime.CompositionLocalProvider(
                                        app.lawnchair.ios.controlcenter.LocalCcWideTile provides null,
                                    ) {
                                        FocusTile(module, cell, s, state.focus) {
                                            actions.toggleFocus()
                                            refresh()
                                        }
                                    }
                                } else {
                                    CcCircleButton(cell, Icons.Rounded.DarkMode, state.focus, onTint = CcPurple) {
                                        actions.toggleFocus()
                                        refresh()
                                    }
                                }

                            app.lawnchair.ios.controlcenter.CcModule.BRIGHTNESS -> CcVerticalSlider(
                                width = cell,
                                height = module,
                                scale = s,
                                value = state.brightness,
                                icon = Icons.Rounded.LightMode,
                                onStart = { actions.beginBrightnessChange() },
                                onChange = {
                                    state = state.copy(brightness = it)
                                    actions.setBrightness(it)
                                },
                                modifier = Modifier.ccLongPress { expand(CcExpansion.BRIGHTNESS) },
                            )

                            app.lawnchair.ios.controlcenter.CcModule.VOLUME -> CcVerticalSlider(
                                width = cell,
                                height = module,
                                scale = s,
                                value = state.volume,
                                icon = Icons.Rounded.VolumeUp,
                                onStart = { true },
                                onChange = {
                                    state = state.copy(volume = it)
                                    actions.setVolume(it)
                                },
                                // Touch and hold: where the sound plays (speaker, Bluetooth, cast).
                                modifier = Modifier.ccLongPress {
                                    val hold = app.lawnchair.preferences.PreferenceManager.getInstance(context)
                                        .iosControlCenterVolumeHoldOutput.get()
                                    if (hold) launch(actions::openSoundOutput)
                                },
                            )

                            null -> entry.control?.let { control ->
                                ControlButton(
                                    control = control,
                                    size = cell,
                                    state = state,
                                    actions = actions,
                                    launch = ::launch,
                                    closeThen = onCloseThen,
                                    refresh = ::refresh,
                                    onFlashlight = {
                                        actions.toggleFlashlight()
                                        state = state.copy(flashlight = actions.torchOn)
                                    },
                                    onFlashlightHold = {
                                        // Only on phones whose flashlight has brightness steps.
                                        if (actions.torchMaxLevel > 1) expand(CcExpansion.FLASHLIGHT)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // The page icons on the right edge (the reference design): the user's page and Connectivity.
            if (!editing && expansion == null) {
                Column(
                    Modifier.align(Alignment.CenterEnd).padding(end = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    listOf(Icons.Rounded.Favorite, Icons.Rounded.CellTower).forEachIndexed { index, icon ->
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .clickable(interactionSource = null, indication = null) { page = index },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                icon,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = if (page == index) 1f else 0.38f),
                                modifier = Modifier.size(if (page == index) 22.dp else 18.dp),
                            )
                        }
                    }
                }
            }

            if (editing && expansion == null && !adding) {
                app.lawnchair.ios.controlcenter.CcAddControlPill(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 84.dp),
                ) { adding = true }
            }
            if (editing && adding) {
                val available = remember(controls) {
                    CcControl.entries.filter { it !in controls && it.isAvailable(OrchardSystem.isServiceRunning) }
                }
                app.lawnchair.ios.controlcenter.CcAddControlSheet(
                    available = available,
                    onAdd = { added ->
                        onItemsChange(items + app.lawnchair.ios.controlcenter.CcItem(control = added))
                        adding = false
                    },
                    onDismiss = { adding = false },
                    modules = app.lawnchair.ios.controlcenter.CcModule.entries.filter { m -> items.none { it.module == m } },
                    onAddModule = { added ->
                        onItemsChange(items + app.lawnchair.ios.controlcenter.CcItem(module = added, wide = added.wideByDefault))
                        adding = false
                    },
                )
            }

            val expanded = expansion
            if (expanded != null) {
                // Where the modules are now (they scroll with the grid when it overflows).
                val scrolled = with(density) { scroll.value.toDp() }
                val gridLeft = (maxWidth - gridWidth) / 2
                val modulesTop = headerTop + headerHeight + headerGap - scrolled
                val minTop = statusTop + 8.dp * s
                // The module that is expanding grows out of wherever it sits in the grid now.
                fun origin(of: app.lawnchair.ios.controlcenter.CcModule): Pair<Dp, Dp> {
                    val index = items.indexOfFirst { it.module == of }
                    if (index < 0) return gridLeft to modulesTop
                    return (gridLeft + (cell + gap) * packed.cols[index]) to (modulesTop + (cell + gap) * packed.rows[index])
                }
                // Tapping anywhere around the expanded module collapses it.
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) { detectTapGestures { collapse() } },
                )
                when (expanded) {
                    CcExpansion.CONNECTIVITY -> ExpandedConnectivityCard(
                        source = origin(app.lawnchair.ios.controlcenter.CcModule.CONNECTIVITY).let { CcRect(it.first, it.second, module, module) },
                        left = gridLeft,
                        preferredTop = origin(app.lawnchair.ios.controlcenter.CcModule.CONNECTIVITY).second,
                        minTop = minTop,
                        width = gridWidth,
                        scale = s,
                        state = state,
                        actions = actions,
                        launch = ::launch,
                        progress = { expandProgress.value },
                    )

                    CcExpansion.FLASHLIGHT -> {
                        val index = items.indexOfFirst { it.control == CcControl.FLASHLIGHT }
                        val x = if (index >= 0) gridLeft + (cell + gap) * packed.cols[index] else gridLeft
                        val y = if (index >= 0) modulesTop + (cell + gap) * packed.rows[index] else modulesTop
                        app.lawnchair.ios.controlcenter.ExpandedFlashlight(
                            source = CcRect(x, y, cell, cell),
                            minTop = minTop,
                            width = gridWidth,
                            scale = s,
                            value = if (state.flashlight) torchLevel else 0f,
                            onChange = {
                                torchLevel = it
                                actions.setTorchLevel(it)
                                state = state.copy(flashlight = actions.torchOn)
                            },
                            progress = { expandProgress.value },
                        )
                    }

                    CcExpansion.BRIGHTNESS -> ExpandedBrightness(
                        source = origin(app.lawnchair.ios.controlcenter.CcModule.BRIGHTNESS).let { CcRect(it.first, it.second, cell, module) },
                        minTop = minTop,
                        width = gridWidth,
                        scale = s,
                        state = state,
                        actions = actions,
                        launch = ::launch,
                        onBrightnessStart = { actions.beginBrightnessChange() },
                        onBrightnessChange = {
                            state = state.copy(brightness = it)
                            actions.setBrightness(it)
                        },
                        progress = { expandProgress.value },
                    )
                }
            }
        }
    }
}

/**
 * One of the user's round controls. Controls that only open a system screen (Android doesn't let
 * apps switch dark theme, Battery Saver or the hotspot) show the live state and close Control
 * Center first, like the other shortcuts. Screenshot and Lock Screen (Orchard's accessibility
 * service) run once the panel is off the screen.
 */
@Composable
private fun ControlButton(
    control: CcControl,
    size: Dp,
    state: ControlCenterState,
    actions: ControlCenterActions,
    launch: (() -> Unit) -> Unit,
    closeThen: (() -> Unit) -> Unit,
    refresh: () -> Unit,
    onFlashlight: () -> Unit,
    onFlashlightHold: () -> Unit = {},
) {
    when (control) {
        CcControl.FLASHLIGHT -> Box(Modifier.ccLongPress(onFlashlightHold)) {
            CcCircleButton(size, control.icon(), state.flashlight, onClick = onFlashlight)
        }
        CcControl.TIMER -> CcCircleButton(size, control.icon(), false) { launch(actions::openTimer) }
        CcControl.CALCULATOR -> CcCircleButton(size, control.icon(), false) { launch(actions::openCalculator) }
        CcControl.CAMERA -> CcCircleButton(size, control.icon(), false) { launch(actions::openCamera) }
        CcControl.DARK_MODE -> CcCircleButton(size, control.icon(), state.darkMode) { launch(actions::openDarkModeSettings) }
        CcControl.LOW_POWER -> CcCircleButton(size, control.icon(), state.lowPower, onTint = CcYellow) {
            launch(actions::openLowPowerSettings)
        }
        CcControl.SILENT -> CcCircleButton(size, control.icon(on = state.silent), state.silent, onTint = CcRed) {
            actions.toggleSilentMode()
            refresh()
        }
        CcControl.CODE_SCANNER -> CcCircleButton(size, control.icon(), false) { launch(actions::openCodeScanner) }
        CcControl.ALARM -> CcCircleButton(size, control.icon(), false) { launch(actions::openAlarms) }
        CcControl.STOPWATCH -> CcCircleButton(size, control.icon(), false) { launch(actions::openStopwatch) }
        CcControl.HOTSPOT -> CcCircleButton(size, control.icon(), state.hotspot, onTint = CcGreen) { launch(actions::openHotspot) }
        CcControl.TEXT_SIZE -> CcCircleButton(size, control.icon(), false) { launch(actions::openTextSize) }
        CcControl.QUICK_NOTE -> CcCircleButton(size, control.icon(), false) { launch(actions::openQuickNote) }
        CcControl.SCREENSHOT -> CcCircleButton(size, control.icon(), false) {
            // After the close animation, and a moment for the last frame without the panel to
            // reach the screen: SystemUI captures the display, not Orchard.
            closeThen { MainHandler.postDelayed({ OrchardSystem.takeScreenshot() }, SCREENSHOT_DELAY_MS) }
        }
        CcControl.LOCK_SCREEN -> CcCircleButton(size, control.icon(), false) { closeThen { OrchardSystem.lockScreen() } }
        CcControl.SCREEN_RECORDING -> CcCircleButton(size, control.icon(), state.screenRecording, onTint = CcRed) {
            if (state.screenRecording) {
                actions.stopScreenRecording()
                MainHandler.postDelayed(refresh, 400L)
            } else {
                // Android asks whether the screen may be recorded: Control Center gets out of the way first.
                closeThen { actions.startScreenRecording() }
            }
        }
        CcControl.LOCATION -> CcCircleButton(size, control.icon(), state.location, onTint = Color(0xFF007AFF)) { launch(actions::openLocation) }
        CcControl.NIGHT_SHIFT -> CcCircleButton(size, control.icon(), state.nightLight, onTint = CcOrange) { launch(actions::openNightLight) }
        CcControl.NFC -> CcCircleButton(size, control.icon(), false) { launch(actions::openNfc) }
        CcControl.VOICE_MEMOS -> CcCircleButton(size, control.icon(), false) { launch(actions::openVoiceMemos) }
        CcControl.WALLET -> CcCircleButton(size, control.icon(), false) { launch(actions::openWallet) }
        CcControl.DATA_SAVER -> CcCircleButton(size, control.icon(), false) { launch(actions::openDataSaver) }
        CcControl.WIFI -> CcCircleButton(size, control.icon(), state.wifi, onTint = Color(0xFF007AFF)) {
            if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.WIFI, !state.wifi, refresh)) launch(actions::openWifi)
        }
        CcControl.BLUETOOTH -> CcCircleButton(size, control.icon(), state.bluetooth, onTint = Color(0xFF007AFF)) {
            if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.BLUETOOTH, !state.bluetooth, refresh)) launch(actions::openBluetooth)
        }
        CcControl.MOBILE_DATA -> CcCircleButton(size, control.icon(), state.cellular, onTint = CcGreen) {
            if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.MOBILE_DATA, !state.cellular, refresh)) launch(actions::openCellular)
        }
        CcControl.AIRPLANE -> CcCircleButton(size, control.icon(), state.airplane, onTint = CcOrange) {
            if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.AIRPLANE, !state.airplane, refresh)) launch(actions::openAirplane)
        }
        CcControl.SWITCH_USER -> CcCircleButton(size, control.icon(), false) { launch(actions::openUsers) }
        CcControl.SOUND_OUTPUT -> CcCircleButton(size, control.icon(), false) { launch(actions::openSoundOutput) }
        CcControl.QUICK_SETTINGS -> CcCircleButton(size, control.icon(), false) {
            closeThen {
                OrchardSystem.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            }
        }
    }
}

private val MainHandler by lazy { Handler(Looper.getMainLooper()) }

/** From the panel gone to the screenshot. */
private const val SCREENSHOT_DELAY_MS = 120L

/**
 * The reference row above the modules: "+" on the left (opens the launcher settings, the closest
 * thing to the reference design's "customize Control Center") and a power glyph on the right (decorative).
 */
@Composable
private fun HeaderRow(width: Dp, height: Dp, scale: Float, onAdd: () -> Unit, onPower: () -> Unit) {
    Row(
        modifier = Modifier
            .width(width)
            .height(height),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HeaderGlyph(Icons.Rounded.Add, height, scale, Alignment.CenterStart, ccTick(onAdd))
        // The reference design: the power button here leads to "slide to power off"; this opens Android's power
        // menu (through Orchard's accessibility service; without it the tap does nothing).
        HeaderGlyph(Icons.Rounded.PowerSettingsNew, height, scale, Alignment.CenterEnd, ccTick(onPower))
    }
}

@Composable
private fun HeaderGlyph(icon: ImageVector, touchSize: Dp, scale: Float, alignment: Alignment, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(touchSize)
            .clickable(interactionSource = null, indication = null, onClick = onClick)
            .padding(horizontal = 4.dp * scale),
        contentAlignment = alignment,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(HeaderGlyphSize * scale))
    }
}

@Composable
private fun ConnectivityBlock(
    size: Dp,
    scale: Float,
    state: ControlCenterState,
    actions: ControlCenterActions,
    launch: (() -> Unit) -> Unit,
    refresh: () -> Unit,
    onLongPress: () -> Unit,
) {
    // 164dp module: 20dp inset, 12dp between the four circles -> 56dp circles.
    val inset = 20.dp * scale
    val spacing = 12.dp * scale
    val button = (size - inset * 2 - spacing) / 2
    Column(
        modifier = Modifier
            .size(size)
            // Touch and hold anywhere on the module, even on a toggle, for the bigger card.
            .ccLongPress(onLongPress)
            .ccTile(RoundedCornerShape(CcModuleCorner * scale)) {}
            .padding(inset),
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(spacing)) {
            CcToggleCircle(button, Icons.Rounded.AirplanemodeActive, state.airplane, CcOrange) {
                if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.AIRPLANE, !state.airplane, refresh)) launch(actions::openAirplane)
            }
            CcToggleCircle(button, Icons.Rounded.CellTower, state.cellular, CcGreen) {
                if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.MOBILE_DATA, !state.cellular, refresh)) launch(actions::openCellular)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(spacing)) {
            CcToggleCircle(button, Icons.Rounded.Wifi, state.wifi, CcBlue) {
                if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.WIFI, !state.wifi, refresh)) launch(actions::openWifi)
            }
            CcToggleCircle(button, Icons.Rounded.Bluetooth, state.bluetooth, CcBlue) {
                if (!actions.toggleSystem(app.lawnchair.ios.system.OrchardToggles.Kind.BLUETOOTH, !state.bluetooth, refresh)) launch(actions::openBluetooth)
            }
        }
    }
}

@Composable
private fun MediaBlock(size: Dp, scale: Float, state: ControlCenterState, actions: ControlCenterActions, refresh: () -> Unit) {
    val media = state.media
    val view = LocalView.current
    Column(
        modifier = Modifier
            .size(size)
            .ccTile(RoundedCornerShape(CcModuleCorner * scale)) {
                if (!state.mediaAccess) {
                    IosHaptics.tick(view)
                    actions.openNotificationAccess()
                }
            }
            .padding(16.dp * scale),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp * scale)
                .clip(RoundedCornerShape(9.dp * scale))
                .background(CcTileOffIcon),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp * scale))
        }
        Column {
            Text(
                text = media?.title?.ifEmpty { null } ?: "Not Playing",
                color = Color.White,
                fontFamily = InterFontFamily,
                fontSize = (15f * scale).sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = when {
                !state.mediaAccess -> "Tap to allow access"
                media != null -> media.artist
                else -> ""
            }
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    color = CcSecondaryText,
                    fontFamily = InterFontFamily,
                    fontSize = (13f * scale).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val enabled = media != null
            val tint = Color.White.copy(alpha = if (enabled) 1f else 0.35f)
            MediaButton(Icons.Rounded.SkipPrevious, tint, enabled, 28.dp * scale) {
                actions.mediaPrevious()
                refresh()
            }
            MediaButton(if (media?.playing == true) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, tint, enabled, 34.dp * scale) {
                actions.mediaPlayPause()
                refresh()
            }
            MediaButton(Icons.Rounded.SkipNext, tint, enabled, 28.dp * scale) {
                actions.mediaNext()
                refresh()
            }
        }
    }
}

@Composable
private fun MediaButton(icon: ImageVector, tint: Color, enabled: Boolean, size: Dp, onClick: () -> Unit) {
    Icon(
        icon,
        contentDescription = null,
        tint = tint,
        modifier = Modifier
            .size(size)
            .clickable(
                interactionSource = null,
                indication = null,
                enabled = enabled,
                onClick = ccTick(onClick),
            ),
    )
}

/** The reference Focus module: a full capsule, two cells wide, with the moon in a concentric circle. */
@Composable
private fun FocusTile(width: Dp, height: Dp, scale: Float, on: Boolean, onClick: () -> Unit) {
    val circle = height * 0.6f
    val inset = (height - circle) / 2
    val textColor = if (on) Color.Black else Color.White
    Row(
        modifier = Modifier
            .width(width)
            .height(height)
            // CircleShape on a wide box = corner radius height / 2, i.e. a capsule.
            .ccTile(CircleShape, if (on) Color.White else CcTileColor, ccTick(onClick))
            .padding(start = inset, end = 12.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(circle).clip(CircleShape).background(if (on) CcPurple else CcTileOffIcon),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.DarkMode, contentDescription = null, tint = Color.White, modifier = Modifier.size(circle * 0.52f))
        }
        Spacer(Modifier.width(9.dp * scale))
        // Like the reference design: just "Focus" when off, the active mode's name (up to two lines) when on.
        Text(
            text = if (on) "Do Not Disturb" else "Focus",
            color = textColor,
            fontFamily = InterFontFamily,
            fontSize = (14f * scale).sp,
            lineHeight = (16f * scale).sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
