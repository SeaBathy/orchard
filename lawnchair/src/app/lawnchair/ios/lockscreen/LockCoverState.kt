package app.lawnchair.ios.lockscreen

import android.app.PendingIntent
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap

/** One notification as the lock screen shows it, already redacted if it has to be. */
@Immutable
internal data class LockNotification(
    val key: String,
    val title: String,
    val text: String,
    val postTime: Long,
    val contentIntent: PendingIntent?,
    val autoCancel: Boolean,
)

/** The notifications of one app (and user), newest first. */
@Immutable
internal data class LockNotificationGroup(
    val id: String,
    val icon: ImageBitmap?,
    val items: List<LockNotification>,
) {
    val newest: LockNotification get() = items.first()
}

/** The "Now Playing" card. */
@Immutable
internal data class LockMedia(
    val title: String,
    val artist: String,
    val art: ImageBitmap?,
    val playing: Boolean,
)

internal enum class LockHint { SWIPE_UP, FLASHLIGHT, CAMERA }

/** Everything the lock screen UI shows; written by [LockCoverActivity] on the main thread. */
@Stable
internal class LockCoverState {
    var now by mutableLongStateOf(System.currentTimeMillis())

    /** Credentials needed to unlock (padlock closed). */
    var locked by mutableStateOf(true)

    /** A swipe up asked the system to unlock; the content stays out of the way meanwhile. */
    var unlocking by mutableStateOf(false)
    var groups by mutableStateOf(emptyList<LockNotificationGroup>())
    var media by mutableStateOf<LockMedia?>(null)
    var torchOn by mutableStateOf(false)
    var torchAvailable by mutableStateOf(false)
    var showNotifications by mutableStateOf(true)
    var showQuickActions by mutableStateOf(true)

    /** Swiping left opens the camera. */
    var swipeCamera by mutableStateOf(true)
    var hint by mutableStateOf<LockHint?>(null)

    /** Bumped when the screen turns off: the UI snaps back and collapses its stacks. */
    var resetGeneration by mutableIntStateOf(0)
}

/** What the lock screen UI can ask for. */
internal interface LockCoverActions {
    fun onUnlockRequest()
    fun onOpenNotification(notification: LockNotification)
    fun onToggleFlashlight()
    fun onOpenCamera()
    fun onShowHint(hint: LockHint)
    fun onMediaPlayPause()
    fun onMediaNext()
    fun onMediaPrevious()
}
