package app.lawnchair.ios.controlcenter

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Control Center glyphs drawn for Orchard, in the spirit of the SF Symbols the reference design uses for the same
 * controls (circle.righthalf.filled, battery.25, bell / bell.slash, personalhotspot, alarm,
 * stopwatch, qrcode.viewfinder, textformat.size, square.and.pencil, moon.stars, a VPN shield).
 *
 * 24x24 viewport with ~2 units of padding, like the Material icons they sit next to. They are
 * single-color: [androidx.compose.material3.Icon] tints fills and strokes alike.
 */
internal object CcGlyphs {

    /** circle.righthalf.filled */
    val DarkMode: ImageVector by lazy {
        glyph("cc_dark_mode") {
            stroke("M12,3A9,9 0 1,1 12,21A9,9 0 1,1 12,3Z", 2f)
            fill("M12,3A9,9 0 0,1 12,21Z")
        }
    }

    /** battery.25: the Low Power Mode glyph. */
    val Battery: ImageVector by lazy {
        glyph("cc_low_power") {
            stroke("M5,7H16A3,3 0 0 1 19,10V14A3,3 0 0 1 16,17H5A3,3 0 0 1 2,14V10A3,3 0 0 1 5,7Z", 1.8f)
            fill("M20.6,10.3A1.4,1.4 0 0 1 22,11.7V12.3A1.4,1.4 0 0 1 20.6,13.7Z")
            fill("M5.5,9.6H8.5A1,1 0 0 1 9.5,10.6V13.4A1,1 0 0 1 8.5,14.4H5.5A1,1 0 0 1 4.5,13.4V10.6A1,1 0 0 1 5.5,9.6Z")
        }
    }

    /** bell: Silent Mode off. */
    val Bell: ImageVector by lazy {
        glyph("cc_bell") { fill(BELL) }
    }

    /** bell.slash: Silent Mode on. The bell is cut where the slash crosses it. */
    val BellSlash: ImageVector by lazy {
        glyph("cc_bell_slash") {
            // Everything except a band around the slash (the line y = x, 1.9 units each side).
            addGroup("", 0f, 0f, 0f, 1f, 1f, 0f, 0f, addPathNodes("M2.69,0L24,0L24,21.31Z M0,2.69L21.31,24L0,24Z"))
            fill(BELL)
            clearGroup()
            stroke("M4,4L20,20", 1.9f)
        }
    }

    /** personalhotspot: two chain links, diagonal. */
    val Hotspot: ImageVector by lazy {
        glyph("cc_hotspot") {
            addGroup("", -45f, 12f, 12f, 1f, 1f, 0f, 0f, emptyList())
            stroke("M5.5,9H10.5A3,3 0 0 1 10.5,15H5.5A3,3 0 0 1 5.5,9Z", 1.9f)
            stroke("M13.5,9H18.5A3,3 0 0 1 18.5,15H13.5A3,3 0 0 1 13.5,9Z", 1.9f)
            clearGroup()
        }
    }

    /** alarm: a clock face with two bells and feet. */
    val Alarm: ImageVector by lazy {
        glyph("cc_alarm") {
            stroke("M12,5.5A7.5,7.5 0 1,1 12,20.5A7.5,7.5 0 1,1 12,5.5Z", 2f)
            stroke("M12,9.5V13L14.5,14.5", 2f)
            stroke("M3.5,7.5A4.5,4.5 0 0 1 7.5,3.5M16.5,3.5A4.5,4.5 0 0 1 20.5,7.5", 2f)
            stroke("M6.6,18.4L5,20M17.4,18.4L19,20", 2f)
        }
    }

    /** stopwatch */
    val Stopwatch: ImageVector by lazy {
        glyph("cc_stopwatch") {
            stroke("M12,6A7.5,7.5 0 1,1 12,21A7.5,7.5 0 1,1 12,6Z", 2f)
            stroke("M9.5,2.5H14.5M12,2.5V6", 2f)
            stroke("M17.6,7.9L19,6.5", 2f)
            stroke("M12,13.5V9.5", 2f)
        }
    }

    /** qrcode.viewfinder: the Code Scanner glyph. */
    val CodeScanner: ImageVector by lazy {
        glyph("cc_code_scanner") {
            stroke(
                "M3,8V5.5A2.5,2.5 0 0 1 5.5,3H8" +
                    "M16,3H18.5A2.5,2.5 0 0 1 21,5.5V8" +
                    "M21,16V18.5A2.5,2.5 0 0 1 18.5,21H16" +
                    "M8,21H5.5A2.5,2.5 0 0 1 3,18.5V16",
                1.8f,
            )
            // Three finder patterns (square, hole, dot: even-odd) and a few modules.
            fill(
                "M6.5,6.5h4.5v4.5h-4.5Z M7.5,7.5h2.5v2.5h-2.5Z M8.2,8.2h1.1v1.1h-1.1Z" +
                    "M13,6.5h4.5v4.5h-4.5Z M14,7.5h2.5v2.5h-2.5Z M14.7,8.2h1.1v1.1h-1.1Z" +
                    "M6.5,13h4.5v4.5h-4.5Z M7.5,14h2.5v2.5h-2.5Z M8.2,14.7h1.1v1.1h-1.1Z" +
                    "M13,13h1.8v1.8h-1.8Z M15.7,13h1.8v1.8h-1.8Z M14.35,15.7h1.8v1.8h-1.8Z",
                evenOdd = true,
            )
        }
    }

    /** textformat.size: a small and a big "A". */
    val TextSize: ImageVector by lazy {
        glyph("cc_text_size") {
            stroke("M11.5,19L16.5,5L21.5,19M13.3,14H19.7", 2f)
            stroke("M2.5,19L5.75,10L9,19M3.6,16H7.9", 1.8f)
        }
    }

    /** square.and.pencil: the Quick Note glyph. */
    val QuickNote: ImageVector by lazy {
        glyph("cc_quick_note") {
            stroke("M11,4H6.5A2.5,2.5 0 0 0 4,6.5V17.5A2.5,2.5 0 0 0 6.5,20H17.5A2.5,2.5 0 0 0 20,17.5V13", 1.9f)
            fill("M9,15L9.8,12.4L17.6,4.6L19.4,6.4L11.6,14.2Z")
        }
    }

    /** moon.stars: Night Light. */
    val NightLight: ImageVector by lazy {
        glyph("cc_night_light") {
            fill("M10.8,5A8,8 0 1 0 19,13.2A6,6 0 0 1 10.8,5Z")
            fill("M18.5,3.6Q18.9,5.6 20.9,6Q18.9,6.4 18.5,8.4Q18.1,6.4 16.1,6Q18.1,5.6 18.5,3.6Z")
        }
    }

    /** Viewfinder corners around a shutter ring: the Screenshot control. */
    val Screenshot: ImageVector by lazy {
        glyph("cc_screenshot") {
            stroke(
                "M3,8V5.5A2.5,2.5 0 0 1 5.5,3H8" +
                    "M16,3H18.5A2.5,2.5 0 0 1 21,5.5V8" +
                    "M21,16V18.5A2.5,2.5 0 0 1 18.5,21H16" +
                    "M8,21H5.5A2.5,2.5 0 0 1 3,18.5V16",
                1.8f,
            )
            stroke("M12,8.25A3.75,3.75 0 1,1 12,15.75A3.75,3.75 0 1,1 12,8.25Z", 1.8f)
        }
    }

    /** lock.fill: the Lock Screen control. */
    val Lock: ImageVector by lazy {
        glyph("cc_lock") {
            stroke("M8.25,10.5V7.75A3.75,3.75 0 0 1 15.75,7.75V10.5", 2f)
            fill("M7.5,10H16.5A2,2 0 0 1 18.5,12V19A2,2 0 0 1 16.5,21H7.5A2,2 0 0 1 5.5,19V12A2,2 0 0 1 7.5,10Z")
        }
    }

    /** A shield with a check mark: VPN. */
    val Vpn: ImageVector by lazy {
        glyph("cc_vpn") {
            stroke("M12,3L19,5.8V11.2C19,15.6 16.1,19.2 12,20.8C7.9,19.2 5,15.6 5,11.2V5.8Z", 1.9f)
            stroke("M9,11.8L11.2,14L15.2,9.8", 1.9f)
        }
    }

    private const val BELL =
        "M12,2.5C11.17,2.5 10.5,3.17 10.5,4V4.68C7.6,5.36 5.75,7.92 5.75,11V15.2L4.2,17.1" +
            "C3.82,17.57 4.15,18.25 4.75,18.25H19.25C19.85,18.25 20.18,17.57 19.8,17.1L18.25,15.2V11" +
            "C18.25,7.92 16.4,5.36 13.5,4.68V4C13.5,3.17 12.83,2.5 12,2.5Z" +
            "M12,22C13.24,22 14.25,21.1 14.25,20H9.75C9.75,21.1 10.76,22 12,22Z"
}

private inline fun glyph(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()

// Positional arguments: pathData, fill type, name, fill, fill alpha, stroke, stroke alpha,
// stroke width, cap, join.

private fun ImageVector.Builder.fill(pathData: String, evenOdd: Boolean = false) {
    addPath(
        addPathNodes(pathData),
        if (evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
        "",
        SolidColor(Color.Black),
        1f,
        null,
        1f,
        0f,
        StrokeCap.Butt,
        StrokeJoin.Miter,
    )
}

private fun ImageVector.Builder.stroke(pathData: String, width: Float) {
    addPath(
        addPathNodes(pathData),
        PathFillType.NonZero,
        "",
        null,
        1f,
        SolidColor(Color.Black),
        1f,
        width,
        StrokeCap.Round,
        StrokeJoin.Round,
    )
}
