package app.lawnchair.ios.wallpaper

import androidx.annotation.StringRes
import com.android.launcher3.R
import java.util.Calendar

/**
 * A soft colour field: rest centre as a fraction of the screen width / height, radius as a
 * fraction of the screen's long side. Its alpha falls off smoothly to zero at the radius.
 */
class OrchardBlob(val x: Float, val y: Float, val radius: Float, val color: Int)

/**
 * One appearance (light or dark) of an Orchard wallpaper: a diagonal multi-stop base gradient,
 * a few large blobs on top of it and a gentle vertical shading that keeps the status bar and the
 * dock readable. Instances are immutable singletons owned by [OrchardPalette], so they can be
 * compared by identity.
 */
class OrchardScene(
    val base: IntArray,
    val baseStops: FloatArray,
    /** The base gradient runs from the top-right corner instead of the top-left one. */
    val baseFromTopRight: Boolean,
    val blobs: List<OrchardBlob>,
    /** Tint at the very top, fading out by 30% of the height. */
    val top: Int,
    /** Tint at the very bottom, fading in from 62% of the height. */
    val bottom: Int,
)

/**
 * The Orchard (reference style) abstract wallpapers. Each palette has a light and a dark
 * appearance; the live wallpaper follows the system Light / Dark Mode.
 */
enum class OrchardPalette(
    val id: String,
    @StringRes val labelRes: Int,
    val light: OrchardScene,
    val dark: OrchardScene,
) {
    BLUE_PURPLE(
        id = "blue_purple",
        labelRes = R.string.ios_wallpaper_palette_blue_purple,
        light = OrchardScene(
            base = rgb(0x9DBEFF, 0xB3A4FF, 0xE2AEF2, 0xFFC6DF),
            baseStops = floatArrayOf(0f, 0.36f, 0.7f, 1f),
            baseFromTopRight = false,
            blobs = listOf(
                OrchardBlob(0.92f, 0.10f, 0.50f, argb(0x3F7CFF, 0.85f)), // vivid blue, top right
                OrchardBlob(0.02f, 0.40f, 0.46f, argb(0x7B5CFF, 0.75f)), // violet, left
                OrchardBlob(0.88f, 0.74f, 0.48f, argb(0xFF6FB4, 0.70f)), // pink, bottom right
                OrchardBlob(0.14f, 0.95f, 0.42f, argb(0x52C2FF, 0.66f)), // sky blue, bottom left
                OrchardBlob(0.34f, 0.16f, 0.34f, argb(0xFFFFFF, 0.45f)), // soft glow, top left
            ),
            top = 0x14FFFFFF,
            bottom = 0x1A3A2A8C,
        ),
        dark = OrchardScene(
            base = rgb(0x050A28, 0x0F1856, 0x261462, 0x14082F),
            baseStops = floatArrayOf(0f, 0.4f, 0.72f, 1f),
            baseFromTopRight = false,
            blobs = listOf(
                OrchardBlob(0.92f, 0.10f, 0.50f, argb(0x2F5BFF, 0.72f)),
                OrchardBlob(0.03f, 0.42f, 0.46f, argb(0x6C38E8, 0.62f)),
                OrchardBlob(0.86f, 0.76f, 0.48f, argb(0xB4319F, 0.50f)),
                OrchardBlob(0.16f, 0.96f, 0.42f, argb(0x1B7AFF, 0.46f)),
                OrchardBlob(0.42f, 0.28f, 0.30f, argb(0x6D88FF, 0.22f)),
            ),
            top = 0x00000000,
            bottom = 0x52000000,
        ),
    ),

    SUNSET(
        id = "sunset",
        labelRes = R.string.ios_wallpaper_palette_sunset,
        light = OrchardScene(
            base = rgb(0xFFC58C, 0xFFA08E, 0xFF92B2, 0xCFA0FF),
            baseStops = floatArrayOf(0f, 0.35f, 0.68f, 1f),
            baseFromTopRight = true,
            blobs = listOf(
                OrchardBlob(0.08f, 0.10f, 0.48f, argb(0xFF7A30, 0.80f)), // orange, top left
                OrchardBlob(0.96f, 0.38f, 0.46f, argb(0xFF4E6E, 0.72f)), // coral, right
                OrchardBlob(0.06f, 0.78f, 0.44f, argb(0xFFC23E, 0.70f)), // amber, bottom left
                OrchardBlob(0.90f, 0.96f, 0.42f, argb(0x9D6CFF, 0.56f)), // violet, bottom right
                OrchardBlob(0.56f, 0.20f, 0.32f, argb(0xFFF2DE, 0.45f)), // warm glow
            ),
            top = 0x10FFFFFF,
            bottom = 0x1F5A1E3C,
        ),
        dark = OrchardScene(
            base = rgb(0x14050F, 0x3B0B25, 0x5C1331, 0x1F0A2C),
            baseStops = floatArrayOf(0f, 0.38f, 0.7f, 1f),
            baseFromTopRight = true,
            blobs = listOf(
                OrchardBlob(0.08f, 0.10f, 0.48f, argb(0xFF5A20, 0.56f)),
                OrchardBlob(0.96f, 0.40f, 0.46f, argb(0xE0295F, 0.56f)),
                OrchardBlob(0.06f, 0.80f, 0.44f, argb(0xFF9E1C, 0.40f)),
                OrchardBlob(0.90f, 0.96f, 0.42f, argb(0x6B2CC8, 0.46f)),
                OrchardBlob(0.56f, 0.24f, 0.30f, argb(0xFF8A5C, 0.18f)),
            ),
            top = 0x00000000,
            bottom = 0x52000000,
        ),
    ),

    TEAL_GREEN(
        id = "teal_green",
        labelRes = R.string.ios_wallpaper_palette_teal_green,
        light = OrchardScene(
            base = rgb(0xA2F0DB, 0x92D9F3, 0xACE9C3, 0xDAF6AC),
            baseStops = floatArrayOf(0f, 0.36f, 0.7f, 1f),
            baseFromTopRight = false,
            blobs = listOf(
                OrchardBlob(0.90f, 0.10f, 0.48f, argb(0x14C8A7, 0.80f)), // teal, top right
                OrchardBlob(0.03f, 0.38f, 0.44f, argb(0x309CFF, 0.64f)), // azure, left
                OrchardBlob(0.86f, 0.74f, 0.46f, argb(0x5FD46B, 0.66f)), // green, bottom right
                OrchardBlob(0.18f, 0.96f, 0.42f, argb(0x00B9C5, 0.60f)), // cyan, bottom left
                OrchardBlob(0.30f, 0.18f, 0.32f, argb(0xFFFFFF, 0.45f)), // soft glow
            ),
            top = 0x12FFFFFF,
            bottom = 0x1A0B4A3A,
        ),
        dark = OrchardScene(
            base = rgb(0x011510, 0x032B31, 0x06302B, 0x041910),
            baseStops = floatArrayOf(0f, 0.4f, 0.72f, 1f),
            baseFromTopRight = false,
            blobs = listOf(
                OrchardBlob(0.90f, 0.10f, 0.48f, argb(0x00A484, 0.60f)),
                OrchardBlob(0.03f, 0.40f, 0.44f, argb(0x1470C3, 0.50f)),
                OrchardBlob(0.86f, 0.76f, 0.46f, argb(0x2B9B49, 0.48f)),
                OrchardBlob(0.18f, 0.96f, 0.42f, argb(0x10B6B9, 0.40f)),
                OrchardBlob(0.44f, 0.30f, 0.30f, argb(0x50E0C1, 0.16f)),
            ),
            top = 0x00000000,
            bottom = 0x4D000000,
        ),
    ),

    GRAPHITE(
        id = "graphite",
        labelRes = R.string.ios_wallpaper_palette_graphite,
        light = OrchardScene(
            base = rgb(0xE6E8ED, 0xCBCFD7, 0xB0B5C0, 0x989EAA),
            baseStops = floatArrayOf(0f, 0.36f, 0.7f, 1f),
            baseFromTopRight = true,
            blobs = listOf(
                OrchardBlob(0.18f, 0.10f, 0.46f, argb(0xFFFFFF, 0.72f)), // silver glow, top left
                OrchardBlob(0.94f, 0.38f, 0.46f, argb(0x8C96AC, 0.55f)), // steel, right
                OrchardBlob(0.08f, 0.70f, 0.44f, argb(0xC9CDD7, 0.60f)), // light grey, left
                OrchardBlob(0.86f, 0.94f, 0.44f, argb(0x6D7585, 0.45f)), // slate, bottom right
                OrchardBlob(0.54f, 0.50f, 0.30f, argb(0xBAC4DA, 0.35f)), // faint blue tint
            ),
            top = 0x10FFFFFF,
            bottom = 0x24000000,
        ),
        dark = OrchardScene(
            base = rgb(0x090A0D, 0x16181D, 0x202329, 0x0D0E11),
            baseStops = floatArrayOf(0f, 0.38f, 0.7f, 1f),
            baseFromTopRight = true,
            blobs = listOf(
                OrchardBlob(0.18f, 0.10f, 0.46f, argb(0x4B5160, 0.56f)),
                OrchardBlob(0.94f, 0.40f, 0.46f, argb(0x2F3643, 0.60f)),
                OrchardBlob(0.08f, 0.72f, 0.44f, argb(0x5C6373, 0.36f)),
                OrchardBlob(0.86f, 0.94f, 0.44f, argb(0x1D212A, 0.60f)),
                OrchardBlob(0.54f, 0.46f, 0.30f, argb(0x6F7D9A, 0.14f)),
            ),
            top = 0x00000000,
            bottom = 0x47000000,
        ),
    ),
    ;

    fun scene(dark: Boolean): OrchardScene = if (dark) this.dark else light

    companion object {
        fun fromId(id: String?): OrchardPalette? = entries.firstOrNull { it.id == id }

        /**
         * Fresh in the morning, warm in the evening, the signature blue/purple otherwise.
         * Graphite is only used when picked explicitly: as an automatic default it reads dull.
         */
        fun forTimeOfDay(hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): OrchardPalette =
            when (hour) {
                in 5..9 -> TEAL_GREEN
                in 17..20 -> SUNSET
                else -> BLUE_PURPLE
            }
    }
}

private fun rgb(vararg colors: Int): IntArray = IntArray(colors.size) { colors[it] or (0xFF shl 24) }

private fun argb(rgb: Int, alpha: Float): Int =
    (rgb and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24)
