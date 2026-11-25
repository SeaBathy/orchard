package app.lawnchair.ios.today

import android.annotation.SuppressLint
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.RemoteViews
import app.lawnchair.ios.widgets.IosSmartStackView
import kotlin.math.abs

/**
 * The widget host of the Today View: a regular [AppWidgetHost], so any third-party widget works.
 *
 * It has its own host id instead of the launcher's (LauncherWidgetHolder.APPWIDGET_HOST_ID):
 * on every workspace load the launcher deletes the ids of its host that aren't in its favorites
 * database (DatabaseHelper.removeGhostWidgets), which would wipe the Today View widgets.
 * Listening follows the launcher's started state (see [TodayViewController]).
 */
internal class TodayWidgetHost(
    context: Context,
    private val providersChangedListener: () -> Unit,
) : AppWidgetHost(context.applicationContext, HOST_ID) {

    /** Widget providers were installed, updated or removed (only reported while listening). */
    override fun onProvidersChanged() {
        providersChangedListener()
    }

    override fun onCreateView(
        context: Context,
        appWidgetId: Int,
        appWidget: AppWidgetProviderInfo?,
    ): AppWidgetHostView = TodayWidgetHostView(context)

    companion object {
        /** Not used elsewhere: launcher 1024, QSB 1026, smartspace 1027, headless widgets 1028. */
        const val HOST_ID = 1030
    }
}

/**
 * A widget in the Today View. Long-pressing it calls [onLongPress] (the "Remove Widget" menu)
 * and keeps the rest of the gesture away from the widget, so it doesn't also get a click; in
 * edit mode ([touchesDisabled]) the widget isn't interactive at all.
 */
@SuppressLint("ViewConstructor")
internal class TodayWidgetHostView(context: Context) : AppWidgetHostView(context) {

    var onLongPress: ((TodayWidgetHostView) -> Unit)? = null

    var touchesDisabled = false

    /** Last size reported to the widget (AppWidgetHostView.updateAppWidgetSize), in pixels. */
    var reportedWidth = 0
    var reportedHeight = 0

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var longPressed = false
    private val checkLongPress = Runnable { triggerLongPress() }

    /** A Smart Stack is drawn by the launcher (swipeable) instead of from its RemoteViews. */
    private var smartStack: IosSmartStackView? = null

    /** Whether this shows a Smart Stack (its long-press menu offers "Edit Stack"). */
    val isSmartStack: Boolean get() = smartStack != null

    override fun setAppWidget(appWidgetId: Int, info: AppWidgetProviderInfo?) {
        super.setAppWidget(appWidgetId, info)
        smartStack = IosSmartStackView.attach(this, smartStack, appWidgetId, info)
    }

    override fun updateAppWidget(remoteViews: RemoteViews?) {
        if (smartStack != null) return
        super.updateAppWidget(remoteViews)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // A swipe on a Smart Stack turns the stack: no long press once it moves.
        if (ev.actionMasked == MotionEvent.ACTION_MOVE && smartStack != null &&
            abs(ev.y - downY) > touchSlop / 2f
        ) {
            removeCallbacks(checkLongPress)
        }
        return dispatchTouchEventInternal(ev)
    }

    private fun dispatchTouchEventInternal(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                longPressed = false
                removeCallbacks(checkLongPress)
                if (onLongPress != null && !touchesDisabled) {
                    postDelayed(checkLongPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(ev.x - downX) > touchSlop || abs(ev.y - downY) > touchSlop) {
                    removeCallbacks(checkLongPress)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            -> removeCallbacks(checkLongPress)
        }
        if (touchesDisabled || longPressed) {
            val action = ev.actionMasked
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) longPressed = false
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun triggerLongPress() {
        val listener = onLongPress ?: return
        if (!isAttachedToWindow || touchesDisabled) return
        longPressed = true
        cancelChildTouches()
        parent?.requestDisallowInterceptTouchEvent(true)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        listener(this)
    }

    /** Ends the gesture for the widget's own views (pressed states, pending clicks). */
    private fun cancelChildTouches() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(checkLongPress)
        longPressed = false
        super.onDetachedFromWindow()
    }
}
