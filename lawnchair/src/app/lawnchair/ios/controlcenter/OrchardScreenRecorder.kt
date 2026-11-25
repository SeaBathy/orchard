package app.lawnchair.ios.controlcenter

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import com.android.launcher3.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Control Center's Screen Recording (the reference design): records the screen, without sound, to a video in
 * Movies/Orchard that shows up in the Photos / Gallery app. Tap the control to start (Android asks
 * each time whether the screen may be recorded), tap it again or the notification to stop.
 */
object OrchardScreenRecorder {
    @Volatile
    var isRecording = false
        internal set

    fun toggle(context: Context) {
        if (isRecording) {
            stop(context)
        } else {
            context.startActivity(
                Intent(context, ScreenRecordPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun stop(context: Context) {
        runCatching {
            context.startService(Intent(context, ScreenRecordService::class.java).setAction(ScreenRecordService.ACTION_STOP))
        }
    }
}

/** Shows Android's "record your screen?" prompt, then hands the answer to [ScreenRecordService]. */
class ScreenRecordPermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Nothing of its own to show: no black bars behind Android's question.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        if (savedInstanceState != null) return
        // With sound from the microphone when allowed (asked once; the recording works without).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_MIC_ASKED, false)
        ) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_MIC_ASKED, true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
            return
        }
        askForScreen()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MIC) askForScreen()
    }

    private fun askForScreen() {
        val manager = getSystemService(MediaProjectionManager::class.java)!!
        val started = runCatching { startActivityForResult(manager.createScreenCaptureIntent(), REQUEST) }.isSuccess
        if (!started) {
            Toast.makeText(this, R.string.ios_cc_toast_unavailable, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST && resultCode == RESULT_OK && data != null) {
            val intent = Intent(this, ScreenRecordService::class.java)
                .setAction(ScreenRecordService.ACTION_START)
                .putExtra(ScreenRecordService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(ScreenRecordService.EXTRA_RESULT_DATA, data)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            }.onFailure { Log.w("OrchardScreenRecord", "Couldn't start recording", it) }
        }
        finish()
    }

    private companion object {
        const val REQUEST = 71
        const val REQUEST_MIC = 72
        const val PREFS = "orchard_screen_recording"
        const val KEY_MIC_ASKED = "mic_asked"
    }
}

class ScreenRecordService : Service() {

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var output: Uri? = null
    private var descriptor: ParcelFileDescriptor? = null
    private val handler = Handler(Looper.getMainLooper())

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            // Android ended it (the user pressed "Stop sharing", the screen locked...).
            handler.post { finishRecording() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (recorder != null) return START_NOT_STICKY
                // Must be in the foreground, as a media projection service, before the projection is taken.
                val started = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && micAllowed()) {
                            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        }
                        startForeground(NOTIFICATION_ID, notification(), type)
                    } else {
                        startForeground(NOTIFICATION_ID, notification())
                    }
                }.onFailure { Log.w(TAG, "Couldn't go foreground", it) }.isSuccess
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                if (!started || data == null || !runCatching { begin(code, data) }
                        .onFailure { Log.w(TAG, "Couldn't record", it) }.isSuccess
                ) {
                    Toast.makeText(this, R.string.ios_cc_screen_recording_failed, Toast.LENGTH_SHORT).show()
                    discard()
                    stopNow()
                }
            }

            ACTION_STOP -> finishRecording()
            else -> if (recorder == null) stopNow()
        }
        return START_NOT_STICKY
    }

    private fun begin(code: Int, data: Intent) {
        val manager = getSystemService(MediaProjectionManager::class.java)!!
        val projection = manager.getMediaProjection(code, data) ?: error("no projection")
        this.projection = projection
        projection.registerCallback(projectionCallback, handler)

        val metrics = resources.displayMetrics
        val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getSystemService(android.view.WindowManager::class.java)!!.maximumWindowMetrics.bounds
        } else {
            android.graphics.Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
        // At most 1080 px on the short side, even numbers (the encoder wants those).
        val scale = minOf(1f, 1080f / minOf(bounds.width(), bounds.height()))
        val width = (bounds.width() * scale).toInt() / 2 * 2
        val height = (bounds.height() * scale).toInt() / 2 * 2

        val name = "Screen Recording " + SimpleDateFormat("yyyy-MM-dd 'at' HH.mm.ss", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Orchard")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("no file")
        output = uri
        val pfd = contentResolver.openFileDescriptor(uri, "w") ?: error("no descriptor")
        descriptor = pfd

        // With the microphone when allowed; if the phone can't record sound right now (a call,
        // another recorder), the same recording without it.
        val recorder = runCatching { newRecorder(width, height, pfd, withSound = micAllowed()) }
            .getOrElse { newRecorder(width, height, pfd, withSound = false) }
        this.recorder = recorder
        display = projection.createVirtualDisplay(
            "OrchardScreenRecording",
            width,
            height,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            recorder.surface,
            null,
            null,
        )
        recorder.start()
        OrchardScreenRecorder.isRecording = true
    }

    private fun micAllowed(): Boolean =
        checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun newRecorder(width: Int, height: Int, pfd: ParcelFileDescriptor, withSound: Boolean): MediaRecorder {
        @Suppress("DEPRECATION")
        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()
        try {
            if (withSound) recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (withSound) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioEncodingBitRate(128_000)
                recorder.setAudioSamplingRate(44_100)
            }
            recorder.setVideoSize(width, height)
            recorder.setVideoFrameRate(30)
            recorder.setVideoEncodingBitRate(8_000_000)
            recorder.setOutputFile(pfd.fileDescriptor)
            recorder.prepare()
            return recorder
        } catch (e: Exception) {
            runCatching { recorder.release() }
            throw e
        }
    }

    private fun finishRecording() {
        val wasRecording = OrchardScreenRecorder.isRecording
        OrchardScreenRecorder.isRecording = false
        val saved = wasRecording && runCatching { recorder?.stop() }.isSuccess
        release()
        val uri = output
        output = null
        if (uri != null) {
            if (saved) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching {
                        contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
                    }
                }
                Toast.makeText(this, R.string.ios_cc_screen_recording_saved, Toast.LENGTH_LONG).show()
            } else {
                runCatching { contentResolver.delete(uri, null, null) }
            }
        }
        stopNow()
    }

    private fun discard() {
        OrchardScreenRecorder.isRecording = false
        release()
        output?.let { uri -> runCatching { contentResolver.delete(uri, null, null) } }
        output = null
    }

    private fun release() {
        runCatching { display?.release() }
        display = null
        runCatching { recorder?.reset() }
        runCatching { recorder?.release() }
        recorder = null
        runCatching { descriptor?.close() }
        descriptor = null
        projection?.let { p ->
            runCatching { p.unregisterCallback(projectionCallback) }
            runCatching { p.stop() }
        }
        projection = null
    }

    private fun stopNow() {
        runCatching {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        if (recorder != null) finishRecording()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)!!
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.ios_cc_control_screen_recording), NotificationManager.IMPORTANCE_LOW),
            )
        }
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, ScreenRecordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.presence_video_busy)
            .setContentTitle(getString(R.string.ios_cc_screen_recording_title))
            .setContentText(getString(R.string.ios_cc_screen_recording_text))
            .setContentIntent(stop)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "OrchardScreenRecord"
        private const val CHANNEL = "orchard_screen_recording"
        private const val NOTIFICATION_ID = 7107
        const val ACTION_START = "app.lawnchair.ios.SCREEN_RECORD_START"
        const val ACTION_STOP = "app.lawnchair.ios.SCREEN_RECORD_STOP"
        const val EXTRA_RESULT_CODE = "code"
        const val EXTRA_RESULT_DATA = "data"
    }
}
