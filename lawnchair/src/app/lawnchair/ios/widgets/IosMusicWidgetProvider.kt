package app.lawnchair.ios.widgets

import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import com.android.launcher3.R
import com.android.launcher3.notification.NotificationListener
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Orchard small Music / Now Playing widget (2x2): album art, title and artist on a card coloured
 * like the artwork, with play/pause and next buttons. [IosMusicMediumWidgetProvider] is the medium
 * (4x2) variant with larger art, the app's name and a previous button; both share everything
 * below. With nothing playing it shows "Not Playing" with an empty album square.
 *
 * What's playing comes from MediaSessionManager's active sessions, which Android only hands out
 * to an enabled notification listener: Orchard's (the launcher's [NotificationListener], the same
 * access Control Center and the lock screen use). Without that access the widget says so and
 * tapping it opens the notification access settings.
 *
 * Updates are live while at least one music widget exists ([IosMusicSession]: active sessions
 * listener + MediaController callbacks + an observer of the notification access setting, all on
 * the main thread of the launcher process, which normally stays alive as the home app), and
 * stop once the last one is removed. The 30 minute update (updatePeriodMillis) re-registers them
 * after a process restart. Buttons are broadcasts to this provider that dispatch the session's
 * transport controls; tapping the card opens the playing app.
 */
open class IosMusicWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_PLAY_PAUSE -> IosMusicSession.control(context, IosMusicControl.PLAY_PAUSE)
            ACTION_NEXT -> IosMusicSession.control(context, IosMusicControl.NEXT)
            ACTION_PREVIOUS -> IosMusicSession.control(context, IosMusicControl.PREVIOUS)

            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            Intent.ACTION_LOCALE_CHANGED,
            ACTION_REFRESH,
            -> IosMusicSession.refresh(context)

            else -> super.onReceive(context, intent)
        }
    }

    override fun onDisabled(context: Context) {
        // Stops listening unless widgets of the other size remain.
        IosMusicSession.refresh(context)
    }

    companion object {
        internal const val TAG = "IosMusicWidget"

        private const val ACTION_REFRESH = "app.lawnchair.ios.widgets.action.REFRESH_MUSIC"
        internal const val ACTION_PLAY_PAUSE = "app.lawnchair.ios.widgets.action.MUSIC_PLAY_PAUSE"
        internal const val ACTION_NEXT = "app.lawnchair.ios.widgets.action.MUSIC_NEXT"
        internal const val ACTION_PREVIOUS = "app.lawnchair.ios.widgets.action.MUSIC_PREVIOUS"

        /** Re-renders all music widgets. */
        fun requestUpdate(context: Context) {
            context.sendBroadcast(
                Intent(context, IosMusicWidgetProvider::class.java).setAction(ACTION_REFRESH),
            )
        }

        internal fun widgetIds(context: Context): Pair<IntArray, IntArray> = Pair(
            IosWidgetUtils.appWidgetIds(context, IosMusicWidgetProvider::class.java),
            IosWidgetUtils.appWidgetIds(context, IosMusicMediumWidgetProvider::class.java),
        )
    }
}

/** Orchard medium Music widget (4x2): [IosMusicWidgetProvider] with larger art and a previous button. */
class IosMusicMediumWidgetProvider : IosMusicWidgetProvider()

internal enum class IosMusicControl { PLAY_PAUSE, NEXT, PREVIOUS }

/** What the music widgets show; compared to skip redundant renders. */
private data class IosMusicSnapshot(
    /** Whether Orchard can see media sessions (notification access). */
    val access: Boolean,
    val packageName: String? = null,
    val title: String? = null,
    val artist: String? = null,
    /** The session's artwork (compared by identity). */
    val art: Bitmap? = null,
    val playing: Boolean = false,
    val canSkipNext: Boolean = true,
    val canSkipPrevious: Boolean = true,
) {
    val hasMedia: Boolean get() = packageName != null
}

/**
 * The active media session the widgets follow, the same way the lock screen's LockMediaSource
 * does: listens only while music widgets exist. Main thread only; renders are handed to
 * [IosMusicRenderer] on its own thread.
 */
@MainThread
private object IosMusicSession {

    private val handler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var sessions: MediaSessionManager? = null
    private var started = false
    private var listening = false
    private var controller: MediaController? = null

    /**
     * The controller's metadata and state as last delivered. Kept instead of calling
     * controller.metadata again: that's a binder call returning a new artwork Bitmap each time,
     * which would defeat the snapshot comparison and re-render on every playback state change.
     */
    private var metadata: MediaMetadata? = null
    private var playbackState: PlaybackState? = null
    private var lastSnapshot: IosMusicSnapshot? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        pick(controllers.orEmpty())
        publish(force = false)
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            this@IosMusicSession.metadata = metadata
            publish(force = false)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            playbackState = state
            publish(force = false)
        }

        override fun onSessionDestroyed() {
            pick(activeSessions())
            publish(force = false)
        }
    }

    /** Notification access granted or revoked in Settings. */
    private val accessObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            if (!started) return
            attach()
            publish(force = false)
        }
    }

    /** Starts or stops listening depending on whether widgets exist, and re-renders them all. */
    fun refresh(context: Context) {
        if (!ensureStarted(context)) return
        publish(force = true)
    }

    fun control(context: Context, control: IosMusicControl) {
        if (!ensureStarted(context)) return
        val current = controller ?: activeSessions().let { pick(it); controller } ?: return
        try {
            val transport = current.transportControls
            when (control) {
                IosMusicControl.PLAY_PAUSE -> if (isPlaying(current.playbackState)) transport.pause() else transport.play()
                IosMusicControl.NEXT -> transport.skipToNext()
                IosMusicControl.PREVIOUS -> transport.skipToPrevious()
            }
        } catch (e: RuntimeException) {
            Log.w(IosMusicWidgetProvider.TAG, "Couldn't send $control to ${current.packageName}", e)
        }
    }

    /** Returns false (after stopping) when no music widget exists. */
    private fun ensureStarted(context: Context): Boolean {
        val app = context.applicationContext
        appContext = app
        val (small, medium) = IosMusicWidgetProvider.widgetIds(app)
        if (small.isEmpty() && medium.isEmpty()) {
            stop()
            return false
        }
        if (!started) {
            started = true
            sessions = app.getSystemService(MediaSessionManager::class.java)
            try {
                app.contentResolver.registerContentObserver(
                    Settings.Secure.getUriFor(SETTING_ENABLED_LISTENERS),
                    false,
                    accessObserver,
                )
            } catch (e: RuntimeException) {
                Log.w(IosMusicWidgetProvider.TAG, "Unable to observe notification access", e)
            }
        }
        attach()
        return true
    }

    private fun stop() {
        if (!started) return
        started = false
        appContext?.let { context ->
            try {
                context.contentResolver.unregisterContentObserver(accessObserver)
            } catch (e: RuntimeException) {
                // Already unregistered.
            }
        }
        detach()
        lastSnapshot = null
    }

    /** Listens to the active sessions while notification access is granted. */
    private fun attach() {
        val context = appContext ?: return
        val hasAccess = hasNotificationAccess(context)
        if (!hasAccess) {
            detach()
            return
        }
        if (listening) return
        val manager = sessions ?: return
        try {
            manager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent(context), handler)
            listening = true
        } catch (e: SecurityException) {
            Log.w(IosMusicWidgetProvider.TAG, "No notification access for media sessions", e)
            return
        } catch (e: RuntimeException) {
            Log.w(IosMusicWidgetProvider.TAG, "Unable to listen to media sessions", e)
            return
        }
        pick(activeSessions())
    }

    private fun detach() {
        if (listening) {
            listening = false
            try {
                sessions?.removeOnActiveSessionsChangedListener(sessionsListener)
            } catch (e: RuntimeException) {
                // Already removed.
            }
        }
        setController(null)
    }

    // Throws without notification access.
    private fun activeSessions(): List<MediaController> {
        val context = appContext ?: return emptyList()
        return runCatching { sessions?.getActiveSessions(listenerComponent(context)) }.getOrNull().orEmpty()
    }

    /** Prefers a playing session with metadata, then a paused one (like LockMediaSource). */
    private fun pick(controllers: List<MediaController>) {
        val withMetadata = controllers.filter { it.metadata != null }
        val best = withMetadata.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: withMetadata.firstOrNull { isPlaying(it.playbackState) }
            ?: withMetadata.firstOrNull { it.playbackState?.state in PAUSED_STATES }
        setController(best)
    }

    private fun setController(newController: MediaController?) {
        val old = controller
        if (old != null && newController != null && old.sessionToken == newController.sessionToken) return
        try {
            old?.unregisterCallback(controllerCallback)
        } catch (e: RuntimeException) {
            // The session is gone.
        }
        controller = newController
        metadata = newController?.metadata
        playbackState = newController?.playbackState
        newController?.registerCallback(controllerCallback, handler)
    }

    private fun publish(force: Boolean) {
        val context = appContext ?: return
        if (!started) return
        val snapshot = snapshot()
        if (!force && snapshot == lastSnapshot) return
        lastSnapshot = snapshot
        IosMusicRenderer.render(context, snapshot)
    }

    private fun snapshot(): IosMusicSnapshot {
        val current = controller
        val metadata = this.metadata
        if (current == null || metadata == null) return IosMusicSnapshot(access = listening)
        val description = metadata.description
        val state = playbackState
        val actions = state?.actions ?: 0L
        return IosMusicSnapshot(
            access = true,
            packageName = current.packageName,
            title = description?.title?.toString() ?: metadata.getString(MediaMetadata.METADATA_KEY_TITLE),
            artist = description?.subtitle?.toString() ?: metadata.getString(MediaMetadata.METADATA_KEY_ARTIST),
            art = runCatching {
                metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: description?.iconBitmap
            }.getOrNull(),
            playing = isPlaying(state),
            // Sessions that don't report their actions get enabled buttons.
            canSkipNext = actions == 0L || actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L,
            canSkipPrevious = actions == 0L || actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L,
        )
    }

    /** Playing, or about to (the button then shows pause, like the reference design). */
    private fun isPlaying(state: PlaybackState?): Boolean = when (state?.state) {
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_FAST_FORWARDING,
        PlaybackState.STATE_REWINDING,
        -> true
        else -> false
    }

    private val PAUSED_STATES = setOf(
        PlaybackState.STATE_PAUSED,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
    )

    /** Settings.Secure.ENABLED_NOTIFICATION_LISTENERS (hidden constant, readable by apps). */
    private const val SETTING_ENABLED_LISTENERS = "enabled_notification_listeners"
}

private fun listenerComponent(context: Context) = ComponentName(context, NotificationListener::class.java)

private fun hasNotificationAccess(context: Context): Boolean = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        context.getSystemService(NotificationManager::class.java)
            ?.isNotificationListenerAccessGranted(listenerComponent(context)) == true
    } else {
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }
} catch (e: RuntimeException) {
    false
}

/** Builds and pushes the music widgets' RemoteViews on a background thread. */
private object IosMusicRenderer {

    private const val REQUEST_PLAY_PAUSE = 0x105CB0A0
    private const val REQUEST_NEXT = 0x105CB0A1
    private const val REQUEST_PREVIOUS = 0x105CB0A2
    private const val REQUEST_OPEN_PLAYER = 0x105CB0A3
    private const val REQUEST_OPEN_MUSIC_APP = 0x105CB0A4
    private const val REQUEST_ACCESS = 0x105CB0A5

    /** Album art is drawn at most this big (it's shown at ~60-140dp). */
    private const val MAX_ART_PX = 360
    private const val ART_CORNER_FRACTION = 0.08f

    /** Above this luminance white text gets hard to read: such colours are darkened. */
    private const val MAX_CARD_LUMINANCE = 0.18
    private const val DISABLED_ALPHA = 90

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "IosMusicWidget").apply { isDaemon = true }
    }

    // Only touched on the executor's thread.
    private var artPrepared = false
    private var artSource: Bitmap? = null
    private var art: Bitmap? = null
    private var artColor = 0
    private val appLabels = HashMap<String, String>()

    fun render(context: Context, snapshot: IosMusicSnapshot) {
        executor.execute {
            try {
                renderNow(context, snapshot)
            } catch (e: RuntimeException) {
                Log.e(IosMusicWidgetProvider.TAG, "Failed to update music widgets", e)
            }
        }
    }

    @WorkerThread
    private fun renderNow(context: Context, snapshot: IosMusicSnapshot) {
        val (smallIds, mediumIds) = IosMusicWidgetProvider.widgetIds(context)
        if (smallIds.isEmpty() && mediumIds.isEmpty()) return
        prepareArt(context, snapshot.art)
        val manager = AppWidgetManager.getInstance(context)
        for ((ids, medium) in listOf(smallIds to false, mediumIds to true)) {
            if (ids.isEmpty()) continue
            try {
                manager.updateAppWidget(ids, buildViews(context, snapshot, medium))
            } catch (e: RuntimeException) {
                Log.w(IosMusicWidgetProvider.TAG, "Couldn't update music widgets", e)
            }
        }
    }

    /** Scales and rounds the artwork and picks the card colour, once per artwork. */
    private fun prepareArt(context: Context, source: Bitmap?) {
        if (artPrepared && source === artSource) return
        artPrepared = true
        artSource = source
        art = null
        artColor = context.getColor(R.color.ios_widget_music_default_tint)
        if (source == null || source.isRecycled || source.width <= 0 || source.height <= 0) return
        try {
            val scaled = roundedSquare(source)
            art = scaled
            artColor = cardColor(scaled, artColor)
        } catch (e: RuntimeException) {
            Log.w(IosMusicWidgetProvider.TAG, "Couldn't process the album art", e)
        } catch (e: OutOfMemoryError) {
            Log.w(IosMusicWidgetProvider.TAG, "Album art too large")
        }
    }

    /** Centre-cropped square of at most [MAX_ART_PX] with Orchard-style rounded corners. */
    private fun roundedSquare(source: Bitmap): Bitmap {
        val size = min(MAX_ART_PX, min(source.width, source.height)).coerceAtLeast(1)
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val scale = size.toFloat() / min(source.width, source.height)
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate((size - source.width * scale) / 2f, (size - source.height * scale) / 2f)
        }
        // Hardware bitmaps can't be drawn through a shader: copy them first.
        val drawable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: return output
        } else {
            source
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(drawable, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(matrix) }
        }
        val radius = size * ART_CORNER_FRACTION
        Canvas(output).drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), radius, radius, paint)
        if (drawable !== source) drawable.recycle()
        return output
    }

    /** The artwork's dominant colour, darkened until white text reads well on it. */
    private fun cardColor(bitmap: Bitmap, fallback: Int): Int {
        val palette = try {
            Palette.from(bitmap).maximumColorCount(12).generate()
        } catch (e: RuntimeException) {
            null
        }
        var color = (palette?.dominantSwatch ?: palette?.mutedSwatch)?.rgb ?: return fallback
        color = color or Color.BLACK
        var steps = 0
        while (ColorUtils.calculateLuminance(color) > MAX_CARD_LUMINANCE && steps < 8) {
            color = ColorUtils.blendARGB(color, Color.BLACK, 0.15f)
            steps++
        }
        return color
    }

    private fun buildViews(context: Context, snapshot: IosMusicSnapshot, medium: Boolean): RemoteViews {
        val views = RemoteViews(
            context.packageName,
            if (medium) R.layout.ios_widget_music_medium else R.layout.ios_widget_music,
        )
        // Always set every state explicitly: hosts re-apply updates onto the existing views.
        if (!snapshot.hasMedia) {
            views.setViewVisibility(R.id.ios_widget_music_tint, View.GONE)
            views.setViewVisibility(R.id.ios_widget_music_playing, View.GONE)
            views.setViewVisibility(R.id.ios_widget_music_idle, View.VISIBLE)
            val notPlaying = context.getString(R.string.ios_widget_music_not_playing)
            val (subtitle, click) = if (!snapshot.access) {
                context.getString(R.string.ios_widget_music_grant_access) to accessPendingIntent(context)
            } else {
                val musicApp = musicAppPendingIntent(context)
                (if (musicApp != null) context.getString(R.string.ios_widget_music_open_app) else null) to musicApp
            }
            views.setViewVisibility(R.id.ios_widget_music_idle_subtitle, if (subtitle == null) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.ios_widget_music_idle_subtitle, subtitle.orEmpty())
            views.setContentDescription(
                android.R.id.background,
                if (subtitle == null) notPlaying else "$notPlaying. $subtitle",
            )
            click?.let { views.setOnClickPendingIntent(android.R.id.background, it) }
            return views
        }

        views.setViewVisibility(R.id.ios_widget_music_idle, View.GONE)
        views.setViewVisibility(R.id.ios_widget_music_tint, View.VISIBLE)
        views.setViewVisibility(R.id.ios_widget_music_playing, View.VISIBLE)
        views.setInt(R.id.ios_widget_music_tint, "setColorFilter", artColor)
        val artwork = art
        if (artwork != null) {
            views.setImageViewBitmap(R.id.ios_widget_music_art, artwork)
        } else {
            views.setImageViewResource(R.id.ios_widget_music_art, R.drawable.ios_widget_music_art_empty)
        }

        val title = snapshot.title?.takeIf { it.isNotBlank() } ?: context.getString(R.string.ios_widget_music_unknown_title)
        val artist = snapshot.artist?.takeIf { it.isNotBlank() }
        views.setTextViewText(R.id.ios_widget_music_title, title)
        views.setTextViewText(R.id.ios_widget_music_artist, artist.orEmpty())
        views.setViewVisibility(R.id.ios_widget_music_artist, if (artist == null) View.GONE else View.VISIBLE)
        if (medium) {
            views.setTextViewText(R.id.ios_widget_music_app, snapshot.packageName?.let { appLabel(context, it) }.orEmpty())
        }
        views.setContentDescription(
            android.R.id.background,
            context.getString(R.string.ios_widget_music_now_playing, title, artist.orEmpty()),
        )

        views.setImageViewResource(
            R.id.ios_widget_music_play_pause,
            if (snapshot.playing) R.drawable.ios_widget_music_pause else R.drawable.ios_widget_music_play,
        )
        views.setContentDescription(
            R.id.ios_widget_music_play_pause,
            context.getString(if (snapshot.playing) R.string.ios_widget_music_pause else R.string.ios_widget_music_play),
        )
        views.setOnClickPendingIntent(
            R.id.ios_widget_music_play_pause,
            controlPendingIntent(context, IosMusicWidgetProvider.ACTION_PLAY_PAUSE, REQUEST_PLAY_PAUSE),
        )
        views.setOnClickPendingIntent(
            R.id.ios_widget_music_next,
            controlPendingIntent(context, IosMusicWidgetProvider.ACTION_NEXT, REQUEST_NEXT),
        )
        views.setInt(R.id.ios_widget_music_next, "setImageAlpha", if (snapshot.canSkipNext) 255 else DISABLED_ALPHA)
        if (medium) {
            views.setOnClickPendingIntent(
                R.id.ios_widget_music_previous,
                controlPendingIntent(context, IosMusicWidgetProvider.ACTION_PREVIOUS, REQUEST_PREVIOUS),
            )
            views.setInt(R.id.ios_widget_music_previous, "setImageAlpha", if (snapshot.canSkipPrevious) 255 else DISABLED_ALPHA)
        }
        openPlayerPendingIntent(context, snapshot.packageName)?.let {
            views.setOnClickPendingIntent(android.R.id.background, it)
        }
        return views
    }

    private fun appLabel(context: Context, packageName: String): String = appLabels.getOrPut(packageName) {
        try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            ""
        }
    }

    private fun controlPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, IosMusicWidgetProvider::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /**
     * Opens the playing app. Started through Orchard's own PendingIntent (the visible home app
     * may start activities), not the session's, which may be blocked as a background start.
     */
    private fun openPlayerPendingIntent(context: Context, packageName: String?): PendingIntent? {
        val launch = packageName?.let {
            try {
                context.packageManager.getLaunchIntentForPackage(it)
            } catch (e: RuntimeException) {
                null
            }
        }
        return if (launch != null) {
            IosWidgetUtils.activityPendingIntent(context, REQUEST_OPEN_PLAYER, launch)
        } else {
            musicAppPendingIntent(context)
        }
    }

    private fun musicAppPendingIntent(context: Context): PendingIntent? = IosWidgetUtils.activityPendingIntent(
        context,
        REQUEST_OPEN_MUSIC_APP,
        Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC),
    )

    /** Orchard's notification access page, else the list of notification listeners. */
    private fun accessPendingIntent(context: Context): PendingIntent? {
        val candidates = ArrayList<Intent>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            candidates += Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listenerComponent(context).flattenToString())
        }
        candidates += Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        return IosWidgetUtils.activityPendingIntent(context, REQUEST_ACCESS, *candidates.toTypedArray())
    }
}
