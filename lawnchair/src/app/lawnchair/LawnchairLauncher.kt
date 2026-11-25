/*
 * Copyright 2022, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair

import android.animation.AnimatorSet
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.Pair
import android.view.Display
import android.view.View
import android.view.ViewTreeObserver
import android.window.SplashScreen
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import app.lawnchair.ios.ControlCenterView
import app.lawnchair.ios.EdgePanel
import app.lawnchair.ios.EditModeController
import app.lawnchair.ios.IosFirstRunSetup
import app.lawnchair.ios.IosPageCompactor
import app.lawnchair.ios.JiggleController
import app.lawnchair.ios.PanelDrag
import app.lawnchair.ios.motion.IosHomeZoom
import app.lawnchair.ios.motion.IosOverlayPrewarm
import app.lawnchair.ios.notifications.NotificationCenterView
import app.lawnchair.ios.statusbar.IosStatusBarController
import app.lawnchair.ios.system.OrchardEdgeGestures
import app.lawnchair.ios.system.OrchardTopEdgePanels
import app.lawnchair.ios.today.TodayOverlayManager
import app.lawnchair.LawnchairApp.Companion.showQuickstepWarningIfNecessary
import app.lawnchair.compat.LawnchairQuickstepCompat
import app.lawnchair.data.AppDatabase
import app.lawnchair.data.wallpaper.service.WallpaperService
import app.lawnchair.factory.LawnchairWidgetHolder
import app.lawnchair.gestures.GestureController
import app.lawnchair.gestures.VerticalSwipeTouchController
import app.lawnchair.gestures.config.GestureHandlerConfig
import app.lawnchair.nexuslauncher.OverlayCallbackImpl
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.root.RootHelperManager
import app.lawnchair.root.RootNotAvailableException
import app.lawnchair.theme.ThemeProvider
import app.lawnchair.ui.popup.LauncherOptionsPopup
import app.lawnchair.ui.popup.LawnchairShortcut
import app.lawnchair.util.getThemedIconPacksInstalled
import app.lawnchair.util.unsafeLazy
import app.lawnchair.views.LawnchairFloatingSurfaceView
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.BaseActivity
import com.android.launcher3.BubbleTextView
import com.android.launcher3.GestureNavContract
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.shortcuts.DeepShortcutView
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.statemanager.StateManager.StateHandler
import com.android.launcher3.uioverrides.QuickstepLauncher
import com.android.launcher3.uioverrides.states.AllAppsState
import com.android.launcher3.uioverrides.states.BackgroundAppState
import com.android.launcher3.uioverrides.states.OverviewState
import com.android.launcher3.util.ActivityOptionsWrapper
import com.android.launcher3.util.Executors
import com.android.launcher3.util.RunnableList
import com.android.launcher3.util.SystemUiController.UI_STATE_BASE_WINDOW
import com.android.launcher3.util.Themes
import com.android.launcher3.util.TouchController
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.views.OptionsPopupView
import com.android.launcher3.views.OptionsPopupView.OptionItem
import com.android.launcher3.widget.LauncherWidgetHolder
import com.android.launcher3.widget.RoundedCornerEnforcement
import com.android.systemui.plugins.shared.LauncherOverlayManager
import com.android.systemui.shared.system.QuickStepContract
import com.kieronquinn.app.smartspacer.sdk.client.SmartspacerClient
import com.patrykmichalik.opto.core.firstBlocking
import com.patrykmichalik.opto.core.onEach
import dev.kdrag0n.monet.theme.ColorScheme
import java.util.stream.Stream
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

class LawnchairLauncher : QuickstepLauncher() {
    private val defaultOverlay by unsafeLazy { OverlayCallbackImpl(this) }

    // The "-1 screen": the Today View, or the feed above (wrapped) when "enable feed" is on.
    private val todayOverlay by unsafeLazy { TodayOverlayManager(this, defaultOverlay) }
    private val prefs by unsafeLazy { PreferenceManager.getInstance(this) }
    private val preferenceManager2 by unsafeLazy { PreferenceManager2.getInstance(this) }
    private val insetsController by unsafeLazy { WindowInsetsControllerCompat(launcher.window, rootView) }
    private val themeProvider by unsafeLazy { ThemeProvider.INSTANCE.get(this) }
    private val noStatusBarStateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionStart(toState: LauncherState) {
            app.lawnchair.ios.system.OrchardEdgeLog.add("home: going to state " + toState)
            if (toState is OverviewState) {
                insetsController.show(WindowInsetsCompat.Type.statusBars())
            }
        }
        override fun onStateTransitionComplete(finalState: LauncherState) {
            if (finalState !is OverviewState) {
                insetsController.hide(WindowInsetsCompat.Type.statusBars())
            }
        }
    }
    private val rememberPositionStateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionStart(toState: LauncherState) {
            if (toState is AllAppsState) {
                mAppsView.activeRecyclerView.restoreScrollPosition()
            }
        }
        override fun onStateTransitionComplete(finalState: LauncherState) {}
    }
    private val statusBarClockListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionStart(toState: LauncherState) {
            when (toState) {
                is BackgroundAppState,
                is OverviewState,
                is AllAppsState,
                -> {
                    LawnchairApp.instance.restoreClockInStatusBar()
                }

                else -> {
                    workspace.updateStatusbarClock()
                }
            }
        }
        override fun onStateTransitionComplete(finalState: LauncherState) {}
    }
    private val clearSearchStateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionComplete(finalState: LauncherState) {
            if (finalState == LauncherState.NORMAL && mAppsView != null && mAppsView.isSearching) {
                mAppsView?.post {
                    mAppsView.reset(false, true)
                }
            }
        }
    }

    private val edgeStripStateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionStart(toState: LauncherState) = updateEdgeStripsForState(toState)
        override fun onStateTransitionComplete(finalState: LauncherState) = updateEdgeStripsForState(finalState)
    }

    private val jiggleController by unsafeLazy { JiggleController(this) }
    private val homeZoom by unsafeLazy { IosHomeZoom(this) }
    private var darkStatusBarPref = false
    private var wallpaperIsLight = false

    private fun updateBaseStatusBar(isWorkspaceDarkText: Boolean) {
        systemUiController.updateUiState(
            UI_STATE_BASE_WINDOW,
            isWorkspaceDarkText || darkStatusBarPref || wallpaperIsLight,
        )
    }
    private val editModeController by unsafeLazy { EditModeController(this) }

    private lateinit var colorScheme: ColorScheme
    private var hasBackGesture = false

    val gestureController by unsafeLazy { GestureController(this) }

    // Orchard status bar drawn on the home screen in place of the system one.
    /** See the call in onCreate; also after anything that may have put the default behaviour back. */
    fun keepTopSwipesFromAndroid() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            runCatching {
                window.insetsController?.systemBarsBehavior =
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    val iosStatusBar by unsafeLazy { IosStatusBarController(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (!Utilities.ATLEAST_Q) {
            enableEdgeToEdge(
                navigationBarStyle = SystemBarStyle.auto(
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                ),
            )
        }
        layoutInflater.factory2 = LawnchairLayoutFactory(this)
        super.onCreate(savedInstanceState)

        prefs.launcherTheme.subscribeChanges(this, ::updateTheme)
        prefs.feedProvider.subscribeChanges(this, defaultOverlay::reconnect)
        preferenceManager2.enableFeed.get().distinctUntilChanged().onEach { enable ->
            defaultOverlay.setEnableFeed(enable)
        }.launchIn(scope = lifecycleScope)
        launcher.stateManager.addStateListener(clearSearchStateListener)
        launcher.stateManager.addStateListener(jiggleController)
        launcher.stateManager.addStateListener(editModeController)
        launcher.stateManager.addStateListener(edgeStripStateListener)
        IosPageCompactor.install(this)
        // Before the first frame, so the system status bar never flashes on the home screen.
        app.lawnchair.ios.system.OrchardEdgeLog.add("home: BUILT" + (if (savedInstanceState != null) " again (rebuilt)" else " new"))
        // For the Orchard Report: when Android rebuilt the Home Screen, what about the phone's
        // configuration had changed (theme colours, size, dark mode, language...).
        runCatching {
            val now = android.content.res.Configuration(resources.configuration)
            val before = lastConfiguration
            if (savedInstanceState != null && before != null) {
                val diff = now.diff(before)
                val names = ArrayList<String>()
                fun flag(bit: Int, name: String) { if (diff and bit != 0) names += name }
                flag(android.content.pm.ActivityInfo.CONFIG_UI_MODE, "dark mode / UI mode")
                flag(android.content.pm.ActivityInfo.CONFIG_ORIENTATION, "orientation")
                flag(android.content.pm.ActivityInfo.CONFIG_SCREEN_SIZE, "screen size")
                flag(android.content.pm.ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE, "smallest screen size")
                flag(android.content.pm.ActivityInfo.CONFIG_SCREEN_LAYOUT, "screen layout")
                flag(android.content.pm.ActivityInfo.CONFIG_DENSITY, "display size (density)")
                flag(android.content.pm.ActivityInfo.CONFIG_FONT_SCALE, "font size")
                flag(android.content.pm.ActivityInfo.CONFIG_LOCALE, "language")
                flag(android.content.pm.ActivityInfo.CONFIG_LAYOUT_DIRECTION, "layout direction")
                flag(android.content.pm.ActivityInfo.CONFIG_KEYBOARD, "keyboard")
                flag(android.content.pm.ActivityInfo.CONFIG_KEYBOARD_HIDDEN, "keyboard hidden")
                flag(android.content.pm.ActivityInfo.CONFIG_NAVIGATION, "navigation")
                flag(android.content.pm.ActivityInfo.CONFIG_COLOR_MODE, "colour mode")
                flag(android.content.pm.ActivityInfo.CONFIG_MCC, "SIM country")
                flag(android.content.pm.ActivityInfo.CONFIG_MNC, "SIM network")
                flag(android.content.pm.ActivityInfo.CONFIG_TOUCHSCREEN, "touchscreen")
                flag(android.content.pm.ActivityInfo.CONFIG_FONT_WEIGHT_ADJUSTMENT, "bold text")
                flag(-0x80000000, "theme colours / system overlays (assets)")
                app.lawnchair.ios.system.OrchardEdgeLog.add(
                    "home: rebuild cause: " + (if (recreateCaller != null) "Orchard asked, at " + recreateCaller else "Android (not asked by Orchard)") +
                        "; changed: " + (if (names.isEmpty()) "nothing in the configuration (0x" + Integer.toHexString(diff) + ")" else names.joinToString()),
                )
            }
            // Which of the things behind "assets" really changed: Android's theme colours (a new
            // wallpaper or Dark Mode re-colours the phone) or the list of resource overlays.
            val signature = themeSignature()
            val beforeSignature = lastThemeSignature
            if (savedInstanceState != null && beforeSignature != null) {
                app.lawnchair.ios.system.OrchardEdgeLog.add(
                    if (signature == beforeSignature) {
                        "home: rebuild: theme colours and overlays are the same as before"
                    } else {
                        "home: rebuild: theme was " + beforeSignature + ", now " + signature
                    },
                )
            }
            lastThemeSignature = signature
            recreateCaller = null
            lastConfiguration = now
        }
        iosStatusBar.attach(preferenceManager2.showStatusBar.firstBlocking())
        // Android (DisplayPolicy.requestTransientBars) hands a swipe from the top edge over to its
        // status bar, pulling the notification shade, whenever the focused window does NOT have
        // "show transient bars by swipe" behaviour, even when another window had the touch. With
        // that behaviour on the focused window the swipe stays where it started.
        keepTopSwipesFromAndroid()

        if (prefs.autoLaunchRoot.get()) {
            lifecycleScope.launch {
                try {
                    RootHelperManager.INSTANCE.get(this@LawnchairLauncher)
                } catch (_: RootNotAvailableException) {
                }
            }
        }

        preferenceManager2.showStatusBar.get().distinctUntilChanged().onEach {
            iosStatusBar.setLauncherStatusBarEnabled(it)
            with(insetsController) {
                if (it) {
                    // The Orchard status bar hides the system one on the home screen by itself.
                    if (!iosStatusBar.isActive) show(WindowInsetsCompat.Type.statusBars())
                } else {
                    hide(WindowInsetsCompat.Type.statusBars())
                }
            }
            with(launcher.stateManager) {
                if (it) {
                    removeStateListener(noStatusBarStateListener)
                } else {
                    addStateListener(noStatusBarStateListener)
                }
            }
        }.launchIn(scope = lifecycleScope)

        preferenceManager2.statusBarClock.get().onEach {
            with(launcher.stateManager) {
                if (it) {
                    addStateListener(statusBarClockListener)
                } else {
                    removeStateListener(statusBarClockListener)
                    // Make sure status bar clock is restored when the preference is toggled off
                    LawnchairApp.instance.restoreClockInStatusBar()
                }
            }
        }
        preferenceManager2.rememberPosition.get().onEach {
            with(launcher.stateManager) {
                if (it) {
                    addStateListener(rememberPositionStateListener)
                } else {
                    removeStateListener(rememberPositionStateListener)
                }
            }
        }.launchIn(scope = lifecycleScope)

        prefs.overrideWindowCornerRadius.subscribeValues(this) {
            QuickStepContract.sHasCustomCornerRadius = it
        }
        prefs.windowCornerRadius.subscribeValues(this) {
            QuickStepContract.sCustomCornerRadius = it.toFloat()
        }
        preferenceManager2.roundedWidgets.onEach(launchIn = lifecycleScope) {
            RoundedCornerEnforcement.sRoundedCornerEnabled = it
        }
        val isWorkspaceDarkText = Themes.getAttrBoolean(this, R.attr.isWorkspaceDarkText)
        preferenceManager2.darkStatusBar.onEach(launchIn = lifecycleScope) { darkStatusBar ->
            darkStatusBarPref = darkStatusBar
            updateBaseStatusBar(isWorkspaceDarkText)
        }
        // Like the reference design: dark status bar icons on light wallpapers even though labels stay white.
        // The tone starts from the wallpaper's own hint (IosWallpaperTone) and, when the
        // wallpaper can be read, samples the band behind the status bar; it follows wallpaper
        // changes. The Orchard status bar view picks its glyph color from the resulting flags.
        wallpaperIsLight = iosStatusBar.tone.isLight
        iosStatusBar.tone.listener = { isLight ->
            wallpaperIsLight = isLight
            updateBaseStatusBar(isWorkspaceDarkText)
        }
        updateBaseStatusBar(isWorkspaceDarkText)
        preferenceManager2.backPressGestureHandler.onEach(launchIn = lifecycleScope) { handler ->
            hasBackGesture = handler !is GestureHandlerConfig.NoOp
        }

        LauncherOptionsPopup.restoreMissingPopupOptions(launcher)
        LauncherOptionsPopup.migrateLegacyPreferences(launcher)

        // Handle update from version 12 Alpha 4 to version 12 Alpha 5.
        if (
            prefs.themedIcons.get() &&
            packageManager.getThemedIconPacksInstalled(this).isEmpty()
        ) {
            prefs.themedIcons.set(newValue = false)
        }

        colorScheme = themeProvider.colorScheme

        showQuickstepWarningIfNecessary()

        reloadIconsIfNeeded()

        AppDatabase.INSTANCE.get(this).checkpointSync()

        IosFirstRunSetup.runIfNeeded(this)
        app.lawnchair.ios.spotlight.SpotlightLaunchHistory.warmUp(this)
    }

    override fun collectStateHandlers(out: MutableList<StateHandler<LauncherState>>) {
        super.collectStateHandlers(out)
        out.add(SearchBarStateHandler(this))
    }

    override fun getSupportedShortcuts(): Stream<SystemShortcut.Factory<*>> = Stream.concat(
        super.getSupportedShortcuts(),
        Stream.concat(
            Stream.of(LawnchairShortcut.UNINSTALL, LawnchairShortcut.CUSTOMIZE),
            if (LawnchairApp.isRecentsEnabled) Stream.of(LawnchairShortcut.PAUSE_APPS) else Stream.empty(),
        ),
    )

    /** Android's colour theme changed while the Home Screen was showing: rebuild once it is out of sight. */
    private var themeRebuildPending = false

    override fun updateTheme() {
        if (themeProvider.colorScheme != colorScheme) {
            // Android applies new theme colours as the phone locks and unlocks, and rebuilding
            // the whole Home Screen right then showed as a flash at every unlock. While the Home
            // Screen is on show, the rebuild waits until it is hidden (onStop).
            if (isStarted) {
                themeRebuildPending = true
                app.lawnchair.ios.system.OrchardEdgeLog.add("home: theme colours changed, rebuild put off until hidden")
            } else {
                app.lawnchair.ios.system.OrchardEdgeLog.add("home: theme colours changed, rebuilt while hidden")
                recreate()
            }
        } else {
            super.updateTheme()
        }
    }

    /**
     * A swipe down from Orchard's top-edge strips (app.lawnchair.ios.system.OrchardTopEdgePanels)
     * while the launcher is the resumed activity: drags the same in-drag-layer panel that a swipe
     * on the home screen does (VerticalSwipeTouchController), 1:1 with the finger. [startY] is where
     * the swipe started, in screen (= drag layer) px. Null when the launcher isn't resumed or can't
     * show the panel now (App Library, a folder or another floating view open, edit mode...).
     */
    /** Control Center or Notification Center is open on the home screen. */
    fun isEdgePanelOpen(): Boolean {
        val open = com.android.launcher3.AbstractFloatingView.getOpenView<com.android.launcher3.AbstractFloatingView>(
            this,
            com.android.launcher3.AbstractFloatingView.TYPE_ALL,
        )
        return open is ControlCenterView || open is NotificationCenterView
    }

    fun beginEdgePanelDrag(panel: EdgePanel, startY: Float): PanelDrag? {
        if (!hasBeenResumed() || isDestroyed) return null
        return when (panel) {
            EdgePanel.NOTIFICATION_CENTER -> NotificationCenterView.beginDrag(this, startY)
            EdgePanel.CONTROL_CENTER -> ControlCenterView.beginDrag(this)
        }
    }

    /**
     * The top-edge strips sit over the status bar row, where edit mode puts its "+" / "Done" pills
     * (IosStatusBarController.editModeRow): no strips while edit mode shows.
     */
    private fun updateEdgeStripsForState(state: LauncherState) {
        OrchardEdgeGestures.setSuspended(EDIT_MODE_EDGE_OWNER, hasBeenResumed() && state == LauncherState.EDIT_MODE)
    }

    override fun createTouchControllers(): Array<TouchController> {
        val verticalSwipeController = VerticalSwipeTouchController(this, gestureController)
        return arrayOf<TouchController>(verticalSwipeController) + super.createTouchControllers()
    }

    override fun handleHomeTap() {
        gestureController.onHomePressed()
    }

    override fun registerBackDispatcher() {
        if (LawnchairApp.isAtleastT) {
            super.registerBackDispatcher()
        }
    }

    override fun bindItems(items: List<ItemInfo>, forceAnimateIcons: Boolean) {
        val inflatedItems = items.map { i ->
            Pair.create(
                i,
                itemInflater?.inflateItem(
                    i,
                    modelWriter,
                ),
            )
        }.toList()
        bindInflatedItems(inflatedItems, if (forceAnimateIcons) AnimatorSet() else null)
    }

    override fun handleGestureContract(intent: Intent?) {
        if (!LawnchairApp.isRecentsEnabled && prefs.enableGnc.get()) {
            val gnc = GestureNavContract.fromIntent(intent)
            if (gnc != null) {
                AbstractFloatingView.closeOpenViews(
                    this,
                    false,
                    AbstractFloatingView.TYPE_ICON_SURFACE,
                )
                LawnchairFloatingSurfaceView.show(this, gnc)
                // The app shrinks into its icon: the icons don't zoom underneath it as well.
                homeZoom.onReturningByGesture()
            }
        }
    }

    override fun onUiChangedWhileSleeping() {
        if (Utilities.ATLEAST_S) {
            super.onUiChangedWhileSleeping()
        }
    }

    override fun showDefaultOptions(x: Float, y: Float) {
        val showWallpaperCarousel = "+carousel" in preferenceManager2.launcherPopupOrder.firstBlocking()

        if (showWallpaperCarousel) {
            show<LawnchairLauncher>(
                this,
                getPopupTarget(x, y),
                OptionsPopupView.getOptions(this),
            )
        } else {
            super.showDefaultOptions(x, y)
        }
    }

    private fun <T> show(
        activityContext: ActivityContext?,
        targetRect: RectF,
        items: List<OptionItem>,
        shouldAddArrow: Boolean = false,
        width: Int = 0,
    ): OptionsPopupView<T>? where T : Context?, T : ActivityContext? {
        if (activityContext == null) return null

        val isEmpty = WallpaperService.INSTANCE.get(this).getTopWallpapers().isEmpty()
        val layout = if (isEmpty) R.layout.longpress_options_menu else R.layout.wallpaper_options_popup

        val popup = activityContext.layoutInflater.inflate(layout, activityContext.dragLayer, false) as OptionsPopupView<T>
        popup.setTargetRect(targetRect)
        popup.setShouldAddArrow(shouldAddArrow)

        for (item in items) {
            val deepLayout = if (isEmpty) R.layout.system_shortcut else R.layout.wallpaper_options_popup_item

            val view = popup.inflateAndAdd<DeepShortcutView>(deepLayout, popup)
            if (width > 0) view.layoutParams.width = width
            view.iconView.setBackgroundDrawable(item.icon)
            view.bubbleText.text = item.label
            view.setOnClickListener(popup)
            view.onLongClickListener = popup
            popup.mItemMap[view] = item
        }

        popup.show()
        return popup
    }

    override fun createAppWidgetHolder(): LauncherWidgetHolder {
        val factory = LauncherWidgetHolder.HolderFactory.newFactory(this) as LawnchairWidgetHolder.LawnchairHolderFactory
        return factory.newInstance(
            this,
        ) { appWidgetId: Int ->
            workspace.removeWidget(
                appWidgetId,
            )
        }
    }

    override fun makeDefaultActivityOptions(splashScreenStyle: Int): ActivityOptionsWrapper {
        val callbacks = RunnableList()
        val options = if (Utilities.ATLEAST_Q) {
            LawnchairQuickstepCompat.activityOptionsCompat.makeCustomAnimation(
                this,
                0,
                0,
                Executors.MAIN_EXECUTOR.handler,
                null,
            ) {
                callbacks.executeAllAndDestroy()
            }
        } else {
            ActivityOptions.makeBasic()
        }
        if (Utilities.ATLEAST_T) {
            // Whatever was asked for (splashScreenStyle): never the centered app icon.
            options.splashScreenStyle = iosSplashScreenStyle()
        }

        Utilities.allowBGLaunch(options)
        return ActivityOptionsWrapper(options, callbacks)
    }

    /**
     * The reference design has no app icon splash screen: an app opens on its own background, so launches ask for
     * the solid color splash screen instead of Android 12's centered icon (which is what the
     * system shows for launches from the home screen when nothing or "icon" is asked for).
     */
    private fun iosSplashScreenStyle(): Int = SplashScreen.SPLASH_SCREEN_STYLE_SOLID_COLOR

    override fun getActivityLaunchOptions(v: View?, item: ItemInfo?): ActivityOptionsWrapper {
        return runCatching {
            // Quickstep remote animation (only when Lawnchair is the recents provider).
            super.getActivityLaunchOptions(v, item).also { wrapper ->
                if (Utilities.ATLEAST_T && item != null) {
                    wrapper.options.splashScreenStyle = iosSplashScreenStyle()
                }
            }
        }.getOrElse {
            getActivityLaunchOptionsDefault(v)
        }
    }

    /**
     * Launch options when the Quickstep remote animation isn't available (Lawnchair isn't the
     * recents provider): the app window scales up out of the icon, like the reference design, on the system's
     * own animation, with a solid color splash screen.
     */
    private fun getActivityLaunchOptionsDefault(v: View?): ActivityOptionsWrapper {
        if (v == null) {
            return makeDefaultActivityOptions(SplashScreen.SPLASH_SCREEN_STYLE_SOLID_COLOR)
        }
        var left = 0
        var top = 0
        var width = v.measuredWidth
        var height = v.measuredHeight
        if (v is BubbleTextView) {
            // Launch from center of icon, not entire view
            val icon: Drawable? = v.icon
            if (icon != null) {
                val bounds = icon.bounds
                left = (width - bounds.width()) / 2
                top = v.paddingTop
                width = bounds.width()
                height = bounds.height()
            }
        }
        val options = Utilities.allowBGLaunch(
            ActivityOptions.makeScaleUpAnimation(
                v,
                left,
                top,
                width,
                height,
            ),
        )
        if (Utilities.ATLEAST_T) {
            options.splashScreenStyle = iosSplashScreenStyle()
        }
        options.launchDisplayId = if (v.display != null) v.display.displayId else Display.DEFAULT_DISPLAY
        val callback = RunnableList()
        // Nothing reports the end of the system's animation: run the end callbacks once the home
        // screen is back, like BaseDraggingActivity does for the default options.
        addEventCallback(BaseActivity.EVENT_RESUMED) { callback.executeAllAndDestroy() }
        // The reference design: the home screen zooms in behind the app growing out of its icon.
        homeZoom.onAppLaunching()
        return ActivityOptionsWrapper(options, callback)
    }

    // Orchard home screen zoom without remote animations (see IosHomeZoom): zoomed while hidden,
    // settling back when the home screen shows again; never for configuration changes.
    override fun onStart() {
        super.onStart()
        homeZoom.onStart()
        app.lawnchair.ios.system.OrchardEdgeLog.add("home: shown" + unlockState())
    }

    private fun unlockState(): String = runCatching {
        val locked = getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
        val on = getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
        " (lock screen " + (if (locked) "up" else "gone") + ", screen " + (if (on) "on" else "off") + ")"
    }.getOrDefault("")

    override fun onStop() {
        super.onStop()
        homeZoom.onStop(isChangingConfigurations)
        app.lawnchair.ios.system.OrchardEdgeLog.add(
            "home: hidden" + (if (isChangingConfigurations) " (about to be rebuilt)" else "") + (if (isFinishing) " (closing)" else ""),
        )
        if (themeRebuildPending && !isChangingConfigurations && !isFinishing) {
            themeRebuildPending = false
            app.lawnchair.ios.system.OrchardEdgeLog.add("home: rebuilt for new theme colours (hidden)")
            recreate()
        }
    }

    /** Uptime of the last touch up on the launcher (IosOverlayPrewarm waits for a quiet moment). */
    internal val lastTouchUpTime: Long get() = mLastTouchUpTime

    override fun onResume() {
        super.onResume()
        restartIfPending()
        // Home / Recents over a Control Center or Notification Center shown over an app: it goes.
        OrchardTopEdgePanels.onLauncherResumed()
        updateEdgeStripsForState(stateManager.state)
        homeZoom.onResume()
        // Once per process, when idle: compose Spotlight / Control Center / Notification Center
        // off screen so their first opening doesn't stall.
        IosOverlayPrewarm.onLauncherResumed(this)

        dragLayer.viewTreeObserver.addOnDrawListener(
            object : ViewTreeObserver.OnDrawListener {
                private var handled = false

                override fun onDraw() {
                    if (handled) {
                        return
                    }
                    handled = true

                    dragLayer.post {
                        dragLayer.viewTreeObserver.removeOnDrawListener(this)
                    }
                    depthController
                }
            },
        )
    }

    override fun onPause() {
        super.onPause()
        OrchardEdgeGestures.setSuspended(EDIT_MODE_EDGE_OWNER, false)
    }

    override fun onDestroy() {
        OrchardEdgeGestures.setSuspended(EDIT_MODE_EDGE_OWNER, false)
        homeZoom.onDestroy()
        super.onDestroy()
        // The status bar tone's wallpaper listener is removed by IosStatusBarController (ON_DESTROY).
        // Only actually closes if required, safe to call if not enabled
        SmartspacerClient.close()
    }

    override fun getDefaultOverlay(): LauncherOverlayManager = todayOverlay

    // The Today View's widget configuration results: Launcher.handleActivityResult drops results
    // of requests it didn't start. super still runs (it resets the pending request code).
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        todayOverlay.onActivityResult(requestCode, resultCode, data)
        super.onActivityResult(requestCode, resultCode, data)
    }

    /** Every rebuild Orchard itself asks for is written down with where it came from. */
    /** Android's accent / neutral colours and how many resource overlays apply, for the report. */
    private fun themeSignature(): String = runCatching {
        val colours = if (android.os.Build.VERSION.SDK_INT >= 31) {
            intArrayOf(
                android.R.color.system_accent1_500,
                android.R.color.system_accent2_500,
                android.R.color.system_accent3_500,
                android.R.color.system_neutral1_500,
            ).joinToString("/") { Integer.toHexString(getColor(it) and 0xffffff) }
        } else {
            "-"
        }
        val night = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        colours + (if (night == android.content.res.Configuration.UI_MODE_NIGHT_YES) " dark" else " light") +
            " overlays=" + (applicationInfo.resourceDirs?.size ?: 0)
    }.getOrDefault("unknown")

    override fun recreate() {
        val trace = Throwable().stackTrace.drop(1).take(5).joinToString(" < ") {
            it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber
        }
        recreateCaller = trace
        app.lawnchair.ios.system.OrchardEdgeLog.add("home: REBUILD ASKED by " + trace)
        super.recreate()
    }

    fun recreateIfNotScheduled() {
        if (sRestartFlags == 0) {
            recreate()
        }
    }

    private fun restartIfPending() {
        when {
            sRestartFlags and FLAG_RESTART != 0 -> lawnchairApp.restart(false)

            sRestartFlags and FLAG_RECREATE != 0 -> {
                sRestartFlags = 0
                recreate()
            }
        }
    }

    /**
     * Reloads app icons if there is an active icon pack & [PreferenceManager2.alwaysReloadIcons] is enabled.
     */
    private fun reloadIconsIfNeeded() {
        if (
            preferenceManager2.alwaysReloadIcons.firstBlocking()
        ) {
            LauncherAppState.getInstance(this).reloadIcons()
        }
    }

    companion object {
        private const val FLAG_RECREATE = 1 shl 0
        private const val FLAG_RESTART = 1 shl 1

        /** Suspends Orchard's edge strips (OrchardEdgeGestures) while edit mode shows. */
        private const val EDIT_MODE_EDGE_OWNER = "launcher_edit_mode"

        var sRestartFlags = 0

        /** For the Orchard Report (see onCreate / recreate). */
        private var lastConfiguration: android.content.res.Configuration? = null
        private var recreateCaller: String? = null
        private var lastThemeSignature: String? = null

        val instance get() = LauncherAppState.getInstanceNoCreate()?.launcher as? LawnchairLauncher
    }
}

val Context.launcher: LawnchairLauncher
    get() = BaseActivity.fromContext(this)

val Context.launcherNullable: LawnchairLauncher? get() = try {
    launcher
} catch (_: IllegalArgumentException) {
    null
}
