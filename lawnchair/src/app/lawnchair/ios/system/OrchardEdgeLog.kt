package app.lawnchair.ios.system

import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A short, in-memory record of what happened to the last swipes from the top edge (which window
 * got them, whether Android took them away), shown in Settings > Orchard > "Top Edge Report" so a
 * phone that still shows Android's panel can tell us why. Only gesture positions and outcomes:
 * nothing about apps or screen content, never written to disk or sent anywhere. Main thread only.
 */
object OrchardEdgeLog {
    private const val MAX_LINES = 160
    private val lines = ArrayDeque<String>()
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** What the strips looked like the last time they were laid out. */
    var zonesSummary = "strips: never laid out"

    fun add(message: String) {
        lines.addLast(time.format(Date()) + "  " + message)
        while (lines.size > MAX_LINES) lines.removeFirst()
    }

    fun report(): String = buildString {
        append("Android API ").append(Build.VERSION.SDK_INT).append('\n')
        append("Swipe Gestures: ").append(if (OrchardSystem.isServiceRunning) "ON" else "OFF").append('\n')
        append(zonesSummary).append('\n')
        append("panel window showing: ").append(OverlayPanelHost.isShowing).append("\n\n")
        if (lines.isEmpty()) append("No swipes from the top edge recorded yet.") else lines.forEach { append(it).append('\n') }
    }
}
