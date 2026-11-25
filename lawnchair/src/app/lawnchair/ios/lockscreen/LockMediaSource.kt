package app.lawnchair.ios.lockscreen

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.android.launcher3.notification.NotificationListener
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * "Now Playing" for the lock screen, the same way Control Center gets it: MediaSessionManager's
 * active sessions, which Android hands out to an enabled notification listener (the launcher's
 * NotificationListener component). Listens only between [start] and [stop] (lock screen
 * visible). Without notification access there is simply no card.
 */
internal class LockMediaSource(context: Context) {

    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(context, NotificationListener::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private var onChange: ((LockMedia?) -> Unit)? = null
    private var artSource: Bitmap? = null
    private var art: ImageBitmap? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        pick(controllers.orEmpty())
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()

        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()

        override fun onSessionDestroyed() = pick(activeSessions())
    }

    fun start(onChange: (LockMedia?) -> Unit) {
        this.onChange = onChange
        runCatching { sessions?.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, handler) }
        pick(activeSessions())
    }

    fun stop() {
        runCatching { sessions?.removeOnActiveSessionsChangedListener(sessionsListener) }
        setController(null)
        onChange = null
        artSource = null
        art = null
    }

    fun playPause() {
        val controller = controller ?: return
        if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) {
            controller.transportControls.pause()
        } else {
            controller.transportControls.play()
        }
    }

    fun next() {
        controller?.transportControls?.skipToNext()
    }

    fun previous() {
        controller?.transportControls?.skipToPrevious()
    }

    // Throws without notification access.
    private fun activeSessions(): List<MediaController> =
        runCatching { sessions?.getActiveSessions(listenerComponent) }.getOrNull().orEmpty()

    private fun pick(controllers: List<MediaController>) {
        val withMetadata = controllers.filter { it.metadata != null }
        val best = withMetadata.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: withMetadata.firstOrNull { it.playbackState?.state in PAUSED_STATES }
        setController(best)
        publish()
    }

    private fun setController(newController: MediaController?) {
        val old = controller
        if (old != null && newController != null && old.sessionToken == newController.sessionToken) return
        old?.unregisterCallback(controllerCallback)
        controller = newController
        newController?.registerCallback(controllerCallback, handler)
    }

    private fun publish() {
        val listener = onChange ?: return
        val controller = controller
        val metadata = controller?.metadata
        if (controller == null || metadata == null) {
            listener(null)
            return
        }
        val description = metadata.description
        listener(
            LockMedia(
                title = description?.title?.toString().orEmpty(),
                artist = description?.subtitle?.toString().orEmpty(),
                art = artFor(metadata),
                playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING,
            ),
        )
    }

    private fun artFor(metadata: MediaMetadata): ImageBitmap? {
        val source = runCatching {
            metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata.description?.iconBitmap
        }.getOrNull()
        if (source === artSource) return art
        artSource = source
        art = source?.let { scaleDown(it).asImageBitmap() }
        return art
    }

    private fun scaleDown(bitmap: Bitmap): Bitmap {
        val largest = max(bitmap.width, bitmap.height)
        if (largest <= MAX_ART_PX || bitmap.isRecycled) return bitmap
        val scale = MAX_ART_PX.toFloat() / largest
        return runCatching {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1),
                true,
            )
        }.getOrDefault(bitmap)
    }

    private companion object {
        const val MAX_ART_PX = 192
        val PAUSED_STATES = setOf(
            PlaybackState.STATE_PAUSED,
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING,
        )
    }
}

/**
 * The flashlight for the lock screen button: CameraManager.setTorchMode (no camera permission),
 * state from a TorchCallback registered only between [start] and [stop].
 */
internal class LockTorch(context: Context) {

    private val camera = context.getSystemService(CameraManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var onChange: ((Boolean) -> Unit)? = null
    private var on = false

    /** The back camera with a flash, else any camera with a flash, else null. */
    val cameraId: String? by lazy {
        runCatching {
            val manager = camera ?: return@runCatching null
            val withFlash = manager.cameraIdList.filter {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            withFlash.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: withFlash.firstOrNull()
        }.getOrNull()
    }

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == this@LockTorch.cameraId) update(enabled)
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId == this@LockTorch.cameraId) update(false)
        }
    }

    fun start(onChange: (Boolean) -> Unit) {
        this.onChange = onChange
        if (cameraId == null) return
        runCatching { camera?.registerTorchCallback(callback, handler) }
    }

    fun stop() {
        runCatching { camera?.unregisterTorchCallback(callback) }
        onChange = null
    }

    fun toggle(): Boolean {
        val id = cameraId ?: return false
        val target = !on
        return runCatching { camera?.setTorchMode(id, target) }
            .onSuccess { update(target) }
            .isSuccess
    }

    private fun update(enabled: Boolean) {
        on = enabled
        onChange?.invoke(enabled)
    }
}
