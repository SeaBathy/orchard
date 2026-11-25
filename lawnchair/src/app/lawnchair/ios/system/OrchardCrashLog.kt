package app.lawnchair.ios.system

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Remembers Orchard's last crash, so a phone that crashes can show why in Settings > Orchard >
 * "Orchard Report". Only the error's name and where in the code it happened, kept in a small file
 * in Orchard's own storage; nothing is sent anywhere.
 */
object OrchardCrashLog {
    private const val FILE = "orchard_last_crash.txt"
    private const val MAX_LINES = 28
    private var installed = false

    /** Call once, when the app process starts. */
    @JvmStatic
    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun write(context: Context, thread: Thread, error: Throwable) {
        val text = StringBuilder()
        text.append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
        text.append("Android API ").append(Build.VERSION.SDK_INT).append(", thread ").append(thread.name).append('\n')
        var lines = 0
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 4 && lines < MAX_LINES) {
            text.append(if (depth == 0) "" else "Caused by: ").append(current.javaClass.name)
            current.message?.let { text.append(": ").append(it.take(200)) }
            text.append('\n')
            lines++
            for (frame in current.stackTrace) {
                if (lines >= MAX_LINES) break
                text.append("  at ").append(frame.className.substringAfterLast('.')).append('.').append(frame.methodName)
                    .append(':').append(frame.lineNumber).append('\n')
                lines++
            }
            current = current.cause
            depth++
        }
        File(context.filesDir, FILE).writeText(text.toString())
    }

    /** The last crash, or null when there has been none. */
    @JvmStatic
    fun last(context: Context): String? =
        runCatching { File(context.filesDir, FILE).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() } }.getOrNull()

    @JvmStatic
    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE).delete() }
    }
}
