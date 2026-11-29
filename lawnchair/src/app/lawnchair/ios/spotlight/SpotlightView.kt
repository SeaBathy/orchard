package app.lawnchair.ios.spotlight

import android.Manifest
import android.annotation.SuppressLint
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.provider.Settings
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.lawnchair.ios.HomeBlur
import app.lawnchair.ios.motion.IosMotion
import app.lawnchair.ios.motion.IosProgressSpring
import app.lawnchair.ios.settings.IosSettingsRedirect
import app.lawnchair.ios.settings.SystemLinks
import app.lawnchair.ui.preferences.PreferenceActivity
import app.lawnchair.ui.preferences.destinations.HubTarget
import app.lawnchair.util.ProvideLifecycleState
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.uioverrides.QuickstepLauncher
import com.android.launcher3.util.SystemUiController
import com.android.launcher3.views.BaseDragLayer
import kotlin.math.roundToInt

/** What Spotlight's Compose content asks the view to do. */
internal interface SpotlightActions {
    /** Launches [app]; [iconBounds] (in this view's coordinates) is where its icon is drawn. */
    fun launchApp(app: AppInfo, iconBounds: Rect?)
    fun openSetting(setting: SpotlightSetting)

    /** Opens a conversation or runs a shortcut an app published (see [SpotlightShortcuts]). */
    fun openShortcut(shortcut: SpotlightShortcut)

    /** Hands [query] to the app's own search (see [SpotlightInAppSearch]). */
    fun searchInApp(target: SpotlightSearchableApp, query: String)

    /** Opens the contact's card in the contacts app. */
    fun openContact(contact: SpotlightContact)

    /** Opens the dialer with the contact's number (ACTION_DIAL: the user still presses call). */
    fun callContact(contact: SpotlightContact)

    /** Opens a new message to the contact's number. */
    fun messageContact(contact: SpotlightContact)

    /** Copies a calculation / conversion result, with a short "Copied" toast. */
    fun copyAnswer(answer: SpotlightAnswer)

    /**
     * Shows the system READ_CONTACTS prompt; [onResult] gets whether it was granted. When the
     * system won't show the prompt any more, opens the app's settings page instead (and doesn't
     * call [onResult]).
     */
    fun requestContactsPermission(onResult: (granted: Boolean) -> Unit)

    /** Searches the web for [text], with [url] from the web search provider preference. */
    fun searchWeb(text: String, url: String?)
    fun requestClose()

    /** The user drags the open overlay by [delta] px (negative = up, towards closed); returns the px used. */
    fun dragBy(delta: Float): Float

    /** The user's drag on the overlay ended with [velocity] px/s. */
    fun dragEnd(velocity: Float)
}

/**
 * Orchard Spotlight search over the home screen.
 *
 * Opened by swiping down in the middle of the home screen (the overlay follows the finger, see
 * [beginDrag] / [trackDrag] / [endDrag], used by app.lawnchair.gestures.VerticalSwipeTouchController)
 * or by tapping the home screen's "Search" pill ([show]). The home screen is blurred and dimmed
 * (like [app.lawnchair.ios.ControlCenterView]); the search field sits near the top with the
 * keyboard up, "Suggestions" (four apps) and "Recent Searches" below it while the query is empty,
 * and live results (Top Hit, Contacts, Applications, Settings, Search Web) while typing; the Top
 * Hit can be a calculation or unit conversion (tap to copy) or a contact. See [SpotlightScreen].
 *
 * Tapping a result launches it (an app's launch is recorded in [SpotlightLaunchHistory]) and the
 * overlay goes away once the launcher is hidden; Cancel, Back, tapping the empty background or
 * dragging up closes it. The App Library keeps its own search field.
 *
 * Progress (0 = closed, 1 = open) is owned here and animated with a spring, so the touch
 * controller can drive it 1:1 and it doesn't depend on Compose's frame clock.
 */
@SuppressLint("ViewConstructor")
class SpotlightView private constructor(private val launcher: Launcher) : AbstractFloatingView(launcher, null) {

    private val density = resources.displayMetrics.density

    /** How far a swipe has to go for the overlay to be fully open. */
    private val trackDistance = TRACK_DISTANCE_DP * density
    private val flingVelocity = FLING_VELOCITY_DP * density
    private val maxBlurRadius = BLUR_RADIUS_DP * density

    /** The App Library's wallpaper depth (zoom + blur on devices with cross-window blur). */
    private val wallpaperDepth = runCatching { LauncherState.ALL_APPS.getDepth<Launcher>(launcher) }
        .getOrDefault(0f)
        .coerceIn(0f, 1f)

    private val search = SpotlightSearch(launcher)
    private val progressState = mutableFloatStateOf(0f)
    private val progress: Float get() = progressState.floatValue

    /** Incremented to focus the search field and bring the keyboard up. */
    private val focusToken = mutableIntStateOf(0)

    /** Incremented each time Spotlight is put away or brought back (see SpotlightScreen). */
    private val session = mutableIntStateOf(0)

    /** Closed but kept in the drag layer, invisible, with its composition alive. */
    private var parked = false

    /** Open / close spring. Never past fully open: the reference design's Spotlight glides in without a bounce. */
    private val settleSpring = IosProgressSpring(onUpdate = ::setProgress)

    /** Velocity (progress per second) for the next close animation. */
    private var closeVelocity = 0f

    /** A result was opened; the overlay goes away once the launcher is hidden or comes back. */
    private var launchPending = false

    /** The user is dragging the open overlay (the keyboard was put away for it). */
    private var userDragging = false
    private var lastBlurRadius = -1
    private var lastDepth = -1f

    /** The pending READ_CONTACTS request (see [requestContactsPermission]). */
    private var permissionRequest: ActivityResultLauncher<String>? = null
    private var permissionRequestCount = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Stand-in for the tapped icon, so the app opens out of it (see [launchApp]). */
    private val launchProxy = View(launcher).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val composeView = ComposeView(launcher)

    private val actions = object : SpotlightActions {
        override fun launchApp(app: AppInfo, iconBounds: Rect?) = this@SpotlightView.launchApp(app, iconBounds)
        override fun openSetting(setting: SpotlightSetting) = this@SpotlightView.openSetting(setting)
        override fun openShortcut(shortcut: SpotlightShortcut) = this@SpotlightView.openShortcut(shortcut)
        override fun searchInApp(target: SpotlightSearchableApp, query: String) =
            startIntent(SpotlightInAppSearch.intent(target, query))
        override fun openContact(contact: SpotlightContact) = this@SpotlightView.openContact(contact)
        override fun callContact(contact: SpotlightContact) = this@SpotlightView.callContact(contact)
        override fun messageContact(contact: SpotlightContact) = this@SpotlightView.messageContact(contact)
        override fun copyAnswer(answer: SpotlightAnswer) = this@SpotlightView.copyAnswer(answer)
        override fun requestContactsPermission(onResult: (granted: Boolean) -> Unit) =
            this@SpotlightView.requestContactsPermission(onResult)
        override fun searchWeb(text: String, url: String?) = this@SpotlightView.searchWeb(text, url)
        override fun requestClose() = this@SpotlightView.close(true)
        override fun dragBy(delta: Float): Float = userDragBy(delta)
        override fun dragEnd(velocity: Float) = userDragEnd(velocity)
    }

    private val stateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionStart(toState: LauncherState) {
            if (toState != LauncherState.NORMAL) close(false)
        }
    }

    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        // Leaving the home screen (an app opened, screen off): like the reference design, Spotlight is gone when
        // the user comes back. ON_RESUME after a launch: back from a translucent activity (e.g.
        // a chooser) opened from a result.
        val closeNow = event == Lifecycle.Event.ON_STOP ||
            (event == Lifecycle.Event.ON_RESUME && launchPending)
        if (closeNow) close(false)
    }

    /** Closes the overlay if a launch didn't take the user anywhere. */
    private val launchTimeout = Runnable {
        if (launchPending && mIsOpen && launcher.hasBeenResumed()) close(true)
    }

    init {
        layoutParams = BaseDragLayer.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { ignoreInsets = true }
        composeView.setContent {
            ProvideLifecycleState {
                SpotlightScreen(
                    search = search,
                    progress = { progressState.floatValue },
                    focusToken = focusToken.intValue,
                    actions = actions,
                    session = session.intValue,
                )
            }
        }
        val content = FrameLayout(launcher).apply {
            addView(composeView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(launchProxy, FrameLayout.LayoutParams(0, 0))
        }
        addView(content, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    // ---------------------------------------------------------------------------------------------
    // Opening / closing
    // ---------------------------------------------------------------------------------------------

    private fun attach() {
        mIsOpen = true
        launcher.dragLayer.addView(this)
        launcher.systemUiController.updateUiState(
            SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET,
            SystemUiController.FLAG_DARK_STATUS or SystemUiController.FLAG_DARK_NAV,
        )
        setProgress(0f)
    }

    /**
     * Follows a swipe down on the home screen started by [beginDrag]: [displacement] is how far
     * the finger has moved down, in px.
     */
    fun trackDrag(displacement: Float) {
        if (!mIsOpen) return
        cancelSettle()
        // Fully open is the end of the travel: no rubber band past it (it read as a bounce).
        setProgress((displacement / trackDistance).coerceIn(0f, 1f))
    }

    /**
     * The swipe that [beginDrag] started ended with [velocity] (px/ms, positive = down): opens
     * fully (with the keyboard) or closes, depending on the fling or how far it got.
     */
    fun endDrag(velocity: Float) {
        if (!mIsOpen) return
        val pxPerSecond = velocity * 1000f
        val open = when {
            pxPerSecond > flingVelocity -> true
            pxPerSecond < -flingVelocity -> false
            else -> progress >= OPEN_THRESHOLD
        }
        if (open) {
            // Asking for the keyboard stalls the main thread for about a tenth of a second
            // (measured): at the moment the finger lifts that reads as a hitch, so it waits
            // until Spotlight has landed.
            settle(open = true, velocity = pxPerSecond / trackDistance) { requestKeyboard() }
        } else {
            closeVelocity = pxPerSecond / trackDistance
            close(true)
        }
    }

    private fun userDragBy(delta: Float): Float {
        if (!mIsOpen || delta == 0f) return 0f
        if (delta < 0f && !userDragging) {
            userDragging = true
            hideKeyboard()
        }
        cancelSettle()
        val before = progress.coerceIn(0f, 1f)
        val after = (before + delta / trackDistance).coerceIn(0f, 1f)
        setProgress(after)
        return (after - before) * trackDistance
    }

    private fun userDragEnd(velocity: Float) {
        userDragging = false
        if (!mIsOpen) return
        val stayOpen = when {
            velocity < -flingVelocity -> false
            velocity > flingVelocity -> true
            else -> progress >= STAY_OPEN_THRESHOLD
        }
        if (stayOpen) {
            if (progress != 1f) settle(open = true, velocity = velocity / trackDistance)
        } else {
            closeVelocity = velocity / trackDistance
            close(true)
        }
    }

    private fun requestKeyboard() {
        focusToken.intValue++
    }

    override fun handleClose(animate: Boolean) {
        if (!mIsOpen) return
        mIsOpen = false
        launchPending = false
        removeCallbacks(launchTimeout)
        hideKeyboard()
        val velocity = closeVelocity.coerceAtMost(0f)
        closeVelocity = 0f
        // Like Control Center: only animate while the launcher is visible.
        if (animate && isAttachedToWindow && launcher.isStarted) settle(open = false, velocity = velocity) else removeSelf()
    }

    /**
     * Takes Spotlight off the screen. The view stays in the drag layer, invisible and composed
     * ("parked"), so the next pull only has to show it instead of building it again.
     */
    private fun removeSelf() {
        mIsOpen = false
        cancelSettle()
        applyBackdrop(0f)
        if (parent == null || parked) return
        launcher.systemUiController.updateUiState(SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET, 0)
        parked = true
        launchPending = false
        userDragging = false
        removeCallbacks(launchTimeout)
        clearFocus()
        visibility = INVISIBLE
        setProgress(0f)
        // Empties the field and resets the list while nobody is looking.
        session.intValue++
    }

    private fun unpark() {
        cancelSettle()
        parked = false
        mIsOpen = true
        launchPending = false
        userDragging = false
        alpha = 1f
        visibility = VISIBLE
        bringToFront()
        launcher.systemUiController.updateUiState(
            SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET,
            SystemUiController.FLAG_DARK_STATUS or SystemUiController.FLAG_DARK_NAV,
        )
        setProgress(0f)
        // Fresh suggestions and recents for this opening.
        session.intValue++
    }

    private fun attachParked() {
        mIsOpen = false
        parked = true
        visibility = INVISIBLE
        launcher.dragLayer.addView(this)
        setProgress(0f)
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

    /**
     * Springs the progress to open (1) or closed (0, then removes the view); [velocity] in
     * progress/s, the release velocity carried into the motion. IosMotion.PANEL_OPEN /
     * PANEL_CLOSE, like Control Center and Notification Center.
     */
    private fun settle(open: Boolean, velocity: Float, onOpened: (() -> Unit)? = null) {
        val from = progress.coerceIn(0f, 1f)
        if (open && from >= 1f) {
            setProgress(1f)
            onOpened?.invoke()
            return
        }
        settleSpring.animate(
            from = from,
            to = if (open) 1f else 0f,
            // A hard fling would slam into the end stop: keep the hand-off gentle.
            velocity = velocity.coerceIn(-MAX_SETTLE_VELOCITY, MAX_SETTLE_VELOCITY),
            spring = IosMotion.panel(open),
        ) {
            if (open) onOpened?.invoke() else removeSelf()
        }
    }

    private fun cancelSettle() = settleSpring.cancel()

    private fun setProgress(value: Float) {
        progressState.floatValue = value
        applyBackdrop(value.coerceIn(0f, 1f))
    }

    /**
     * Blurs the home screen icons (and, with cross-window blur, the wallpaper) by [fraction].
     * Through [HomeBlur], so that Spotlight closing doesn't wipe a blur another surface started
     * meanwhile.
     */
    private fun applyBackdrop(fraction: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val radius = (maxBlurRadius * fraction).roundToInt()
            if (radius != lastBlurRadius) {
                lastBlurRadius = radius
                val targets = if (radius < 1) emptyList() else HomeBlur.homeScreenViews(launcher)
                HomeBlur.set(this, radius.toFloat(), targets)
            }
        }
        val depth = wallpaperDepth * fraction
        if (depth != lastDepth) {
            lastDepth = depth
            runCatching { (launcher as? QuickstepLauncher)?.depthController?.widgetDepth?.value = depth }
        }
    }

    private fun hideKeyboard() {
        val token = windowToken ?: return
        runCatching {
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Results
    // ---------------------------------------------------------------------------------------------

    private fun launchApp(app: AppInfo, iconBounds: Rect?) {
        if (!mIsOpen) return
        val base = app.intent ?: return
        SpotlightLaunchHistory.record(launcher, app.toComponentKey())
        // Same redirects as the home screen (ItemClickHandler): the launcher's own icon and the
        // system Settings icon open the Orchard Settings hub.
        val target = base.component
        val isOwnIcon = target != null &&
            target.packageName == launcher.packageName &&
            target.className == launcher.componentName.className
        val intent = if (isOwnIcon || IosSettingsRedirect.isSystemSettingsLaunch(launcher, app, base)) {
            IosSettingsRedirect.createHubIntent(launcher)
        } else {
            Intent(base)
        }
        val source = prepareLaunchProxy(app, iconBounds)
        onLaunching()
        val started = runCatching { launcher.startActivitySafely(source, intent, app) }
            .onFailure { Log.w(TAG, "Could not launch $intent", it) }
            .getOrNull() != null
        if (!started) onLaunchFailed()
    }

    /**
     * Places the invisible [launchProxy] over the tapped icon so the launch animation (Quickstep's
     * icon animation, or the scale-up fallback) starts from it, like launches from the home screen.
     */
    private fun prepareLaunchProxy(app: AppInfo, bounds: Rect?): View? {
        if (bounds == null || bounds.width() <= 0 || bounds.height() <= 0 || !isAttachedToWindow) return null
        launchProxy.tag = app
        (launchProxy.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.width = bounds.width()
            lp.height = bounds.height()
            lp.leftMargin = bounds.left
            lp.topMargin = bounds.top
        }
        launchProxy.measure(
            MeasureSpec.makeMeasureSpec(bounds.width(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(bounds.height(), MeasureSpec.EXACTLY),
        )
        launchProxy.layout(bounds.left, bounds.top, bounds.right, bounds.bottom)
        return launchProxy
    }

    private fun openSetting(setting: SpotlightSetting) {
        if (!mIsOpen) return
        when (val target = setting.entry.target) {
            is HubTarget.System -> {
                val links = setting.links ?: SystemLinks.cachedOrResolve(launcher)
                onLaunching()
                // SystemLinks shows its own toast when nothing could be started.
                if (!links.launch(launcher, target.link)) onLaunchFailed()
            }

            is HubTarget.Screen -> startIntent(PreferenceActivity.createIntent(launcher, target.route))

            HubTarget.Airplane -> {
                val links = setting.links ?: SystemLinks.cachedOrResolve(launcher)
                onLaunching()
                if (!links.launchAirplaneMode(launcher)) onLaunchFailed()
            }

            HubTarget.MobileData -> {
                val links = setting.links ?: SystemLinks.cachedOrResolve(launcher)
                onLaunching()
                if (!links.launchMobileData(launcher)) onLaunchFailed()
            }
        }
    }

    private fun openContact(contact: SpotlightContact) {
        if (!mIsOpen) return
        startIntent(Intent(Intent.ACTION_VIEW, contact.viewUri))
    }

    private fun callContact(contact: SpotlightContact) {
        if (!mIsOpen) return
        val number = contact.phone?.takeIf { it.isNotBlank() } ?: return
        // DIAL, not CALL: no CALL_PHONE permission, and the user confirms in the dialer.
        startIntent(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
    }

    private fun messageContact(contact: SpotlightContact) {
        if (!mIsOpen) return
        val number = contact.phone?.takeIf { it.isNotBlank() } ?: return
        startIntent(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)))
    }

    private fun copyAnswer(answer: SpotlightAnswer) {
        if (!mIsOpen) return
        val clipboard = launcher.getSystemService(ClipboardManager::class.java) ?: return
        val copied = runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText(answer.expression, answer.copyText))
        }.onFailure { Log.w(TAG, "Could not copy the result", it) }.isSuccess
        if (copied) Toast.makeText(launcher, R.string.ios_spotlight_copied, Toast.LENGTH_SHORT).show()
    }

    /**
     * Asks for READ_CONTACTS through the launcher's ActivityResultRegistry (the launcher is a
     * ComponentActivity; the system prompt only pauses it, so Spotlight stays open). A denial
     * that comes back instantly means the system didn't show the prompt ("don't ask again"):
     * the app's settings page opens instead, like the calendar widget does.
     */
    private fun requestContactsPermission(onResult: (granted: Boolean) -> Unit) {
        if (!mIsOpen) return
        if (SpotlightContacts.hasPermission(launcher)) {
            onResult(true)
            return
        }
        hideKeyboard()
        permissionRequest?.unregister()
        val requestedAt = SystemClock.elapsedRealtime()
        lateinit var request: ActivityResultLauncher<String>
        // A key per request, so the deferred unregister below can't drop a newer request.
        request = launcher.activityResultRegistry.register(
            "$PERMISSION_REQUEST_KEY#${++permissionRequestCount}",
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            val finished = request
            // Not from inside the registry's dispatch.
            mainHandler.post {
                finished.unregister()
                if (permissionRequest === finished) permissionRequest = null
            }
            val shownPrompt = granted ||
                SystemClock.elapsedRealtime() - requestedAt >= AUTO_DENIAL_THRESHOLD_MS ||
                launcher.shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)
            if (shownPrompt) {
                onResult(granted)
            } else if (mIsOpen) {
                startIntent(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", launcher.packageName, null)),
                )
            }
        }
        permissionRequest = request
        runCatching { request.launch(Manifest.permission.READ_CONTACTS) }.onFailure {
            Log.w(TAG, "Could not request the contacts permission", it)
            request.unregister()
            permissionRequest = null
        }
    }

    private fun searchWeb(text: String, url: String?) {
        if (!mIsOpen || text.isBlank()) return
        onLaunching()
        val browser = url?.let { runCatching { Intent(Intent.ACTION_VIEW, Uri.parse(it)) }.getOrNull() }
        val webSearch = Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, text)
        if ((browser == null || !tryStart(browser)) && !tryStart(webSearch)) {
            Toast.makeText(launcher, R.string.activity_not_found, Toast.LENGTH_SHORT).show()
            onLaunchFailed()
        }
    }

    private fun openShortcut(shortcut: SpotlightShortcut) {
        if (!mIsOpen) return
        onLaunching()
        if (!SpotlightShortcuts.open(launcher, shortcut)) {
            Toast.makeText(launcher, R.string.activity_not_found, Toast.LENGTH_SHORT).show()
            onLaunchFailed()
        }
    }

    private fun startIntent(intent: Intent) {
        onLaunching()
        if (!tryStart(intent)) {
            Toast.makeText(launcher, R.string.activity_not_found, Toast.LENGTH_SHORT).show()
            onLaunchFailed()
        }
    }

    private fun tryStart(intent: Intent): Boolean = try {
        launcher.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "No activity for $intent", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "Not allowed to start $intent", e)
        false
    }

    private fun onLaunching() {
        hideKeyboard()
        launchPending = true
        removeCallbacks(launchTimeout)
        postDelayed(launchTimeout, LAUNCH_TIMEOUT_MS)
    }

    private fun onLaunchFailed() {
        launchPending = false
        removeCallbacks(launchTimeout)
    }

    // ---------------------------------------------------------------------------------------------
    // AbstractFloatingView / View
    // ---------------------------------------------------------------------------------------------

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        launcher.stateManager.addStateListener(stateListener)
        launcher.lifecycle.addObserver(lifecycleObserver)
    }

    // Also runs if the launcher is recreated while Spotlight is open.
    override fun onDetachedFromWindow() {
        launcher.stateManager.removeStateListener(stateListener)
        launcher.lifecycle.removeObserver(lifecycleObserver)
        removeCallbacks(launchTimeout)
        cancelSettle()
        applyBackdrop(0f)
        // The permission (if granted) still applies; only this view stops listening.
        permissionRequest?.unregister()
        permissionRequest = null
        super.onDetachedFromWindow()
    }

    // A parked Spotlight is not a floating view as far as the launcher is concerned.
    override fun isOfType(type: Int) = !parked && type and TYPE_COMPOSE_VIEW != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent?) = false

    companion object {
        private const val TAG = "SpotlightView"

        /** This launcher's Spotlight view, if one is in its drag layer (open, closing or parked). */
        private fun find(launcher: Launcher): SpotlightView? {
            val layer = launcher.dragLayer ?: return null
            for (i in layer.childCount - 1 downTo 0) {
                (layer.getChildAt(i) as? SpotlightView)?.let { return it }
            }
            return null
        }

        /** The kept view made visible again, or a new one. */
        private fun obtain(launcher: Launcher): SpotlightView {
            val existing = find(launcher)
            if (existing != null) {
                existing.unpark()
                return existing
            }
            return SpotlightView(launcher).also { it.attach() }
        }

        /** Builds Spotlight ahead of time, invisible, so the first pull is as quick as the next ones. */
        @JvmStatic
        fun prewarm(launcher: Launcher) {
            if (launcher.isDestroyed || launcher.dragLayer == null || find(launcher) != null) return
            SpotlightView(launcher).attachParked()
        }

        private const val TRACK_DISTANCE_DP = 200f
        private const val FLING_VELOCITY_DP = 500f
        private const val BLUR_RADIUS_DP = 30f

        /** A released swipe-down opens Spotlight past this progress (or with a downward fling). */
        private const val OPEN_THRESHOLD = 0.35f

        /** Dragging the open overlay up closes it below this progress (or with an upward fling). */
        private const val STAY_OPEN_THRESHOLD = 0.7f

        /** Progress per second carried from the finger into the settle spring, at most. */
        private const val MAX_SETTLE_VELOCITY = 6f

        private const val LAUNCH_TIMEOUT_MS = 1500L

        private const val PERMISSION_REQUEST_KEY = "ios_spotlight_contacts_permission"

        /** A permission denial faster than this came without a prompt (see [requestContactsPermission]). */
        private const val AUTO_DENIAL_THRESHOLD_MS = 400L

        /**
         * Opens Spotlight with a reference spring and the keyboard up (the home screen "Search" pill and
         * the "open app search" gesture action). Returns false when the launcher isn't on the home
         * screen, so the caller can fall back to the App Library search.
         */
        @JvmStatic
        fun show(launcher: Launcher): Boolean {
            if (!launcher.isInState(LauncherState.NORMAL)) return false
            // Already open: nothing to do. (One still animating closed is picked up again below.)
            val existing = find(launcher)
            if (existing != null && !existing.parked && existing.isOpen) return true
            closeAllOpenViews(launcher, false)
            // "Orchard.spotlight.create" in systrace / Perfetto: the cost of creating and
            // composing the overlay (first time: see app.lawnchair.ios.motion.IosOverlayPrewarm).
            Trace.beginSection(TRACE_CREATE)
            val view = try {
                obtain(launcher)
            } finally {
                Trace.endSection()
            }
            view.settle(open = true, velocity = 0f)
            view.requestKeyboard()
            return true
        }

        private const val TRACE_CREATE = "Orchard.spotlight.create"

        /**
         * Adds Spotlight fully closed for a swipe down on the home screen; drive it with
         * [trackDrag] and finish with [endDrag]. Returns null if it can't open right now.
         */
        @JvmStatic
        fun beginDrag(launcher: Launcher): SpotlightView? {
            if (!launcher.isInState(LauncherState.NORMAL)) return null
            // Only OPEN views block the drag: closed-but-attached panels (the Today View keeps
            // its panel attached while closed) must not, or slow swipes never track.
            if (getOpenView<AbstractFloatingView>(launcher, TYPE_ALL) != null) return null
            // The kept Spotlight (or one still animating closed) is picked up by the new drag.
            Trace.beginSection(TRACE_CREATE)
            try {
                return obtain(launcher)
            } finally {
                Trace.endSection()
            }
        }
    }
}
