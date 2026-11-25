package app.lawnchair.ios

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import app.lawnchair.icons.CustomAdaptiveIconDrawable
import app.lawnchair.icons.ExtendedBitmapDrawable
import app.lawnchair.ios.IosIconAppearance.Look
import app.lawnchair.ios.IosIconAppearance.Style
import app.lawnchair.ios.glass.GlassRenderer
import app.lawnchair.ios.glass.GlassStyle
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Where the glyph of an icon comes from when it is tinted or turned into glass. */
internal enum class GlyphSource {
    /** Orchard's own artwork, from its dark variant: whatever is lit is the glyph. */
    ORCHARD,

    /** An adaptive icon: its monochrome layer, else what the foreground adds to the background. */
    ADAPTIVE,

    /** A legacy (non adaptive) icon, laid out on a tile like the launcher's icon wrapper does. */
    LEGACY,
}

/**
 * The layers of an icon to restyle, in adaptive icon layer coordinates (108 x 108 dp, of which
 * the central 72 x 72 are visible). For [GlyphSource.LEGACY] the [foreground] is the legacy icon.
 */
internal class IconLayers(
    val background: Drawable?,
    val foreground: Drawable?,
    val monochrome: Drawable?,
    val source: GlyphSource,
)

/**
 * Bakes the Dark / Tinted / Clear icon appearances ([IosIconAppearance]) into bitmaps.
 *
 * The result of [bakedIcon] is an adaptive icon whose background layer is the baked picture
 * (the visible area, edge pixels repeated into the extra layer inset) and whose foreground is
 * empty: the launcher masks it to its icon shape like any other icon, and the app launch / drag
 * animations, which draw the layers themselves, show the same picture. Baking happens on the
 * first draw, which is the icon cache rendering the icon (model thread), then the bitmap is
 * reused: nothing is computed per frame.
 *
 * All pixel work is on unpremultiplied ARGB ints ([Bitmap.getPixels]), channels in 0..1.
 */
internal object IosIconBaker {

    private const val TAG = "IosIconBaker"

    /** Adaptive icon layers are 1.5x the visible size (25% extra inset on each side). */
    private const val LAYER_SCALE = 1.5f
    private const val EXTRA_INSET = 0.25f
    private const val LAYER_DP = 108f

    private const val MIN_SIZE = 16
    private const val MAX_SIZE = 512
    private const val MAX_SILHOUETTE_SIZE = 256

    /** A monochrome layer covering less than this is ignored (broken / empty layer). */
    private const val MIN_MONO_COVERAGE = 0.004f

    /** A derived glyph covering more than this of the icon is really a full bleed picture. */
    private const val MAX_GLYPH_COVERAGE = 0.6f

    /** Size of a legacy icon's content on its tile, relative to the visible icon. */
    private const val LEGACY_CONTENT_SIZE = 0.68f

    /** Radius (relative to the size) inside which every icon shape is filled, for statistics. */
    private const val INNER_RADIUS = 0.45f

    // The dark tile of Orchard's dark artwork (ios_icon_bgd_dark), top to bottom.
    private const val DARK_TILE_TOP = 0xFF3A3A3E.toInt()
    private const val DARK_TILE_MID = 0xFF2B2B2E.toInt()
    private const val DARK_TILE_BOTTOM = 0xFF0D0D0F.toInt()
    private const val DARK_TILE_MID_STOP = 0.18f

    // ---------------------------------------------------------------------------------------------
    // Drawables
    // ---------------------------------------------------------------------------------------------

    /** An adaptive icon showing [layers] with [look] (Dark / Tinted / Clear). */
    fun bakedIcon(context: Context, layers: IconLayers, look: Look): Drawable = IosLayeredIconDrawable(
        bakedLayer(context, layers, look, glyphOnly = false),
        ColorDrawable(Color.TRANSPARENT),
        translucent = look.style == Style.CLEAR,
    )

    /**
     * An adaptive icon layer showing [layers] with [look]. With [glyphOnly] the tile is left out
     * (transparent), e.g. for the clock hands drawn over the clock face.
     */
    fun bakedLayer(context: Context, layers: IconLayers, look: Look, glyphOnly: Boolean): Drawable {
        val appContext = context.applicationContext ?: context
        val intrinsic = (LAYER_DP * appContext.resources.displayMetrics.density).roundToInt()
        return BakedLayerDrawable(intrinsic) { size ->
            try {
                bake(appContext, layers, look, size, glyphOnly)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to bake the ${look.stateKey} icon", e)
                null
            }
        }
    }

    /**
     * Restyles an icon that keeps its own shape (icon packs, unwrapped legacy icons): the result
     * has the same alpha as [icon], only its colours change. Done right away (icon cache time).
     */
    fun silhouette(context: Context, icon: Drawable, look: Look, isFromIconPack: Boolean): Drawable {
        if (!look.transformsIcons) return icon
        val src = softwareBitmap(icon) ?: return icon
        val w = src.width
        val h = src.height
        val n = w * h
        val px = IntArray(n)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val out = IntArray(n)
        when (look.style) {
            Style.DARK -> for (i in 0 until n) out[i] = darken(px[i])
            Style.TINTED, Style.CLEAR -> {
                val opaque = IntArray(n) { (px[it] or OPAQUE) }
                val tile = ringAverage(opaque, w, h, 0.30f, 0.42f) { (px[it] ushr 24) > 200 }
                val glyph = FloatArray(n) { smoothstep(0.08f, 0.32f, distance(opaque[it], tile)) }
                if (look.style == Style.TINTED) {
                    paintTinted(out, glyph, w, h, look, glyphOnly = false)
                } else {
                    paintClear(out, glyph, w, h, look.darkGlass, glyphOnly = false)
                }
                // Keep the icon's own shape.
                for (i in 0 until n) {
                    val a = ((out[i] ushr 24) * (px[i] ushr 24) + 127) / 255
                    out[i] = (a shl 24) or (out[i] and RGB)
                }
            }

            Style.LIGHT -> return icon
        }
        val result = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
        return ExtendedBitmapDrawable(context.resources, result, isFromIconPack)
    }

    // ---------------------------------------------------------------------------------------------
    // Baking
    // ---------------------------------------------------------------------------------------------

    /** Renders the visible area ([requestedSize] square, unmasked) of [layers] with [look]. */
    fun bake(context: Context, layers: IconLayers, look: Look, requestedSize: Int, glyphOnly: Boolean): Bitmap {
        val s = requestedSize.coerceIn(MIN_SIZE, MAX_SIZE)
        val n = s * s
        val bitmap = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val bgPx = IntArray(n)
        val hasBg = renderLayer(layers.background, bitmap, canvas, bgPx)
        val fgPx = IntArray(n)
        var legacyFullBleed = false
        val hasFg = if (layers.source == GlyphSource.LEGACY) {
            val legacy = layers.foreground
            if (legacy != null) {
                legacyFullBleed = renderLegacy(legacy, bitmap, canvas, fgPx)
                true
            } else {
                false
            }
        } else {
            renderLayer(layers.foreground, bitmap, canvas, fgPx)
        }
        val mono = layers.monochrome
        val monoPx = if (look.needsGlyph && mono != null) {
            IntArray(n).takeIf { renderLayer(mono, bitmap, canvas, it) }
        } else {
            null
        }

        // Background over the base (black like CustomAdaptiveIconDrawable, white like the legacy
        // icon wrapper), foreground over that.
        val base = if (layers.source == GlyphSource.LEGACY) Color.WHITE else Color.BLACK
        val back = IntArray(n)
        val comp = IntArray(n)
        for (i in 0 until n) {
            val b = if (hasBg) over(bgPx[i], base) else base
            back[i] = b
            comp[i] = if (hasFg) over(fgPx[i], b) else b
        }

        val out = IntArray(n)
        when (look.style) {
            Style.TINTED, Style.CLEAR -> {
                val glyph = glyphMask(layers.source, comp, back, monoPx, s, legacyFullBleed)
                if (look.style == Style.TINTED) {
                    paintTinted(out, glyph, s, s, look, glyphOnly)
                } else {
                    paintClear(out, glyph, s, s, look.darkGlass, glyphOnly)
                }
            }

            Style.DARK -> if (layers.source == GlyphSource.ORCHARD) {
                // Orchard's dark artwork is used as is (it never gets here, but be safe).
                System.arraycopy(comp, 0, out, 0, n)
            } else {
                paintDark(out, comp, back, fgPx, hasBg, hasFg, s, layers.source, legacyFullBleed)
            }

            Style.LIGHT -> System.arraycopy(comp, 0, out, 0, n)
        }
        bitmap.setPixels(out, 0, s, 0, 0, s, s)
        if (look.style == Style.CLEAR && !glyphOnly) drawGlassRim(context, bitmap, look.darkGlass)
        return bitmap
    }

    /** Draws an adaptive icon layer so that the bitmap covers its visible area. */
    private fun renderLayer(d: Drawable?, bitmap: Bitmap, canvas: Canvas, out: IntArray): Boolean {
        if (d == null) return false
        val s = bitmap.width
        val inset = (s * EXTRA_INSET).roundToInt()
        drawAt(d, -inset, -inset, s + inset, s + inset, bitmap, canvas, out)
        return true
    }

    /**
     * Lays a legacy icon out on the visible area: full bleed if it is a full square picture, else
     * its content scaled to [LEGACY_CONTENT_SIZE] and centered. Returns whether it is full bleed.
     */
    private fun renderLegacy(d: Drawable, bitmap: Bitmap, canvas: Canvas, out: IntArray): Boolean {
        val s = bitmap.width
        val iw = d.intrinsicWidth
        val ih = d.intrinsicHeight
        var w = s
        var h = s
        if (iw > 0 && ih > 0) {
            if (iw > ih) {
                h = max(1, (s.toLong() * ih / iw).toInt())
            } else if (ih > iw) {
                w = max(1, (s.toLong() * iw / ih).toInt())
            }
        }
        val left = (s - w) / 2
        val top = (s - h) / 2
        drawAt(d, left, top, left + w, top + h, bitmap, canvas, out)

        // Content bounds, and how much of them is opaque.
        var x0 = s
        var y0 = s
        var x1 = -1
        var y1 = -1
        var opaque = 0
        for (y in 0 until s) {
            for (x in 0 until s) {
                val a = out[y * s + x] ushr 24
                if (a > 24) {
                    if (x < x0) x0 = x
                    if (x > x1) x1 = x
                    if (y < y0) y0 = y
                    if (y > y1) y1 = y
                }
                if (a > 128) opaque++
            }
        }
        if (x1 < x0 || y1 < y0) return false
        val bw = x1 - x0 + 1
        val bh = y1 - y0 + 1
        if (opaque >= 0.9f * bw * bh && bw.toFloat() * bh >= 0.8f * s * s) return true

        val k = LEGACY_CONTENT_SIZE * s / max(bw, bh)
        val cx = (x0 + x1 + 1) / 2f
        val cy = (y0 + y1 + 1) / 2f
        val l = s / 2f + (left - cx) * k
        val t = s / 2f + (top - cy) * k
        drawAt(
            d,
            l.roundToInt(),
            t.roundToInt(),
            (l + w * k).roundToInt(),
            (t + h * k).roundToInt(),
            bitmap,
            canvas,
            out,
        )
        return false
    }

    private fun drawAt(
        d: Drawable,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        bitmap: Bitmap,
        canvas: Canvas,
        out: IntArray,
    ) {
        bitmap.eraseColor(Color.TRANSPARENT)
        val drawable = softwareDrawable(d)
        val old = Rect(drawable.bounds)
        drawable.setBounds(left, top, right, bottom)
        drawable.draw(canvas)
        drawable.bounds = old
        bitmap.getPixels(out, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    // ---------------------------------------------------------------------------------------------
    // Glyph
    // ---------------------------------------------------------------------------------------------

    /** The glyph of an icon, 0..1 per pixel. */
    private fun glyphMask(
        source: GlyphSource,
        comp: IntArray,
        back: IntArray,
        mono: IntArray?,
        s: Int,
        legacyFullBleed: Boolean,
    ): FloatArray {
        val n = s * s
        val glyph = FloatArray(n)

        // 1. The app's own monochrome layer.
        if (mono != null && source != GlyphSource.ORCHARD) {
            var coverage = 0f
            for (i in 0 until n) {
                val a = (mono[i] ushr 24) / 255f
                glyph[i] = a
                coverage += a
            }
            if (coverage / n > MIN_MONO_COVERAGE) return glyph
        }

        // 2. Orchard's dark artwork: whatever is lit (light or saturated) is glyph, the dark tile
        //    is not. Dim parts (minor clock ticks) come out as a fainter tint.
        if (source == GlyphSource.ORCHARD) {
            for (i in 0 until n) glyph[i] = smoothstep(0.21f, 0.78f, brightness(comp[i]))
            return glyph
        }

        // 3. What the foreground adds to the background (works on gradients and patterns).
        if (!legacyFullBleed) {
            val coverage = fillInner(glyph, s) { i -> smoothstep(0.05f, 0.28f, distance(comp[i], back[i])) }
            if (coverage <= MAX_GLYPH_COVERAGE) return glyph
        }

        // 4. Full bleed picture: the contrast with the tile colour seen along the edge.
        val tile = ringAverage(comp, s, s, 0.38f, 0.46f) { true }
        for (i in 0 until n) glyph[i] = smoothstep(0.08f, 0.32f, distance(comp[i], tile))
        return glyph
    }

    /** Fills [values] with [value] and returns its mean inside the inner circle. */
    private inline fun fillInner(values: FloatArray, s: Int, value: (Int) -> Float): Float {
        val c = (s - 1) / 2f
        val r = s * INNER_RADIUS
        val r2 = r * r
        var sum = 0f
        var count = 0
        for (y in 0 until s) {
            val dy = y - c
            for (x in 0 until s) {
                val i = y * s + x
                val v = value(i)
                values[i] = v
                val dx = x - c
                if (dx * dx + dy * dy <= r2) {
                    sum += v
                    count++
                }
            }
        }
        return if (count > 0) sum / count else 0f
    }

    /**
     * Robust average colour of the opaque [px] in a ring ([inner]..[outer] of the smaller side
     * from the center): the mean, then the mean of the pixels close to it.
     */
    private inline fun ringAverage(
        px: IntArray,
        w: Int,
        h: Int,
        inner: Float,
        outer: Float,
        include: (Int) -> Boolean,
    ): Int {
        val cx = (w - 1) / 2f
        val cy = (h - 1) / 2f
        val m = min(w, h)
        val rIn = m * inner
        val rOut = m * outer
        val rIn2 = rIn * rIn
        val rOut2 = rOut * rOut
        var r = 0f
        var g = 0f
        var b = 0f
        var count = 0
        for (y in 0 until h) {
            val dy = y - cy
            for (x in 0 until w) {
                val dx = x - cx
                val d2 = dx * dx + dy * dy
                val i = y * w + x
                if (d2 < rIn2 || d2 > rOut2 || !include(i)) continue
                val c = px[i]
                r += red(c)
                g += green(c)
                b += blue(c)
                count++
            }
        }
        if (count == 0) return px[(h / 2) * w + w / 2] or OPAQUE
        val mean = rgb(r / count, g / count, b / count)
        r = 0f
        g = 0f
        b = 0f
        var inliers = 0
        for (y in 0 until h) {
            val dy = y - cy
            for (x in 0 until w) {
                val dx = x - cx
                val d2 = dx * dx + dy * dy
                val i = y * w + x
                if (d2 < rIn2 || d2 > rOut2 || !include(i)) continue
                val c = px[i]
                if (distance(c, mean) > 0.2f) continue
                r += red(c)
                g += green(c)
                b += blue(c)
                inliers++
            }
        }
        return if (inliers > 0) rgb(r / inliers, g / inliers, b / inliers) else mean
    }

    // ---------------------------------------------------------------------------------------------
    // Appearances
    // ---------------------------------------------------------------------------------------------

    /** Tinted: the glyph in the tint colour on a dark, slightly hued tile. */
    private fun paintTinted(out: IntArray, glyph: FloatArray, w: Int, h: Int, look: Look, glyphOnly: Boolean) {
        val tint = look.tintColor
        // A touch lighter at the top, like the reference tinted glyphs.
        val tintTop = lerpColor(tint, Color.WHITE, 0.12f)
        for (y in 0 until h) {
            val t = if (h > 1) y / (h - 1f) else 0f
            val tile = lerpColor(look.tileTopColor, look.tileBottomColor, t)
            val glyphColor = lerpColor(tintTop, tint, t)
            for (x in 0 until w) {
                val i = y * w + x
                val g = glyph[i]
                out[i] = if (glyphOnly) {
                    ((g * 255f).roundToInt().coerceIn(0, 255) shl 24) or (glyphColor and RGB)
                } else {
                    lerpColor(tile, glyphColor, g)
                }
            }
        }
    }

    /**
     * Clear (the reference design): a translucent glass tile (light, or smoky dark in dark mode) with the glyph
     * in white. On the light glass the glyph gets a faint shadow so it reads on bright wallpapers.
     */
    private fun paintClear(out: IntArray, glyph: FloatArray, w: Int, h: Int, dark: Boolean, glyphOnly: Boolean) {
        val glassR = if (dark) 0x1C / 255f else 1f
        val glassG = if (dark) 0x1C / 255f else 1f
        val glassB = if (dark) 0x1E / 255f else 1f
        val glyphAlpha = if (dark) 0.92f else 0.96f
        val shadowDy = max(1, (h * 0.012f).roundToInt())
        for (y in 0 until h) {
            val t = if (h > 1) y / (h - 1f) else 0f
            val glassA = when {
                glyphOnly -> 0f
                dark -> 0.40f + 0.15f * t
                else -> 0.40f - 0.18f * t
            }
            for (x in 0 until w) {
                val i = y * w + x
                var a = glassA
                var r = glassR
                var g = glassG
                var b = glassB
                // Shadow: the glyph shifted down, in translucent black.
                if (!dark && y >= shadowDy) {
                    val sa = glyph[i - shadowDy * w] * 0.22f
                    if (sa > 0f) {
                        val oa = sa + a * (1f - sa)
                        if (oa > 0f) {
                            val k = a * (1f - sa) / oa
                            r *= k
                            g *= k
                            b *= k
                        }
                        a = oa
                    }
                }
                // Glyph: white over everything.
                val ga = glyph[i] * glyphAlpha
                if (ga > 0f) {
                    val keep = a * (1f - ga)
                    val oa = ga + keep
                    r = (ga + r * keep) / oa
                    g = (ga + g * keep) / oa
                    b = (ga + b * keep) / oa
                    a = oa
                }
                out[i] = argb(a, r, g, b)
            }
        }
    }

    /** The specular rim and inner glow of Liquid Glass along the icon shape. */
    private fun drawGlassRim(context: Context, bitmap: Bitmap, dark: Boolean) {
        val mask = CustomAdaptiveIconDrawable.sMask ?: return
        val s = bitmap.width.toFloat()
        val path = Path()
        val matrix = Matrix()
        matrix.setScale(s / CustomAdaptiveIconDrawable.MASK_SIZE, s / CustomAdaptiveIconDrawable.MASK_SIZE)
        mask.transform(matrix, path)
        val renderer = GlassRenderer(context)
        renderer.style = GlassStyle.CLEAR
        renderer.dark = dark
        renderer.drawHighlights(
            Canvas(bitmap),
            path,
            RectF(0f, 0f, s, s),
            1f,
            0f,
            if (dark) 0f else 0.08f,
        )
    }

    /**
     * Dark for apps without dark artwork, the way the reference design builds it: the foreground moves onto
     * Orchard's dark tile; a white glyph on a coloured background takes that colour (as Apple's
     * dark icons do), a black glyph turns light; full bleed pictures are dimmed and desaturated.
     */
    private fun paintDark(
        out: IntArray,
        comp: IntArray,
        back: IntArray,
        fg: IntArray,
        hasBg: Boolean,
        hasFg: Boolean,
        s: Int,
        source: GlyphSource,
        legacyFullBleed: Boolean,
    ) {
        val n = s * s
        val c = (s - 1) / 2f
        val r = s * INNER_RADIUS
        val r2 = r * r
        var count = 0
        var backLuma = 0f
        var backSat = 0f
        var fgAlpha = 0f
        var fgLuma = 0f
        var fgSat = 0f
        for (y in 0 until s) {
            val dy = y - c
            for (x in 0 until s) {
                val dx = x - c
                if (dx * dx + dy * dy > r2) continue
                val i = y * s + x
                val b = back[i]
                backLuma += luma(b)
                backSat += saturation(b)
                count++
                val f = fg[i]
                val fa = (f ushr 24) / 255f
                if (fa > 0f) {
                    fgAlpha += fa
                    fgLuma += fa * luma(f)
                    fgSat += fa * saturation(f)
                }
            }
        }
        if (count == 0) count = 1
        val lb = backLuma / count
        val sb = backSat / count
        val coverage = fgAlpha / count
        val lf = if (fgAlpha > 0f) fgLuma / fgAlpha else 0f
        val sf = if (fgAlpha > 0f) fgSat / fgAlpha else 0f

        val fullBleed = when (source) {
            GlyphSource.LEGACY -> legacyFullBleed
            else -> !hasBg || !hasFg || coverage > 0.85f
        }
        if (fullBleed) {
            for (i in 0 until n) out[i] = darken(comp[i]) or OPAQUE
            return
        }
        if (source == GlyphSource.ADAPTIVE && lb < 0.30f) {
            // Already a dark icon.
            System.arraycopy(comp, 0, out, 0, n)
            return
        }
        val lightNeutral = source == GlyphSource.ADAPTIVE && lf > 0.70f && sf < 0.20f && sb > 0.22f
        val darkNeutral = lf < 0.30f && sf < 0.22f
        for (y in 0 until s) {
            val tile = darkTile(if (s > 1) y / (s - 1f) else 0f)
            for (x in 0 until s) {
                val i = y * s + x
                val f = fg[i]
                val fa = (f ushr 24) / 255f
                if (fa <= 0f) {
                    out[i] = tile
                    continue
                }
                val glyph = when {
                    lightNeutral -> {
                        val k = (luma(f) / max(lf, 0.05f)).coerceIn(0f, 1f)
                        scale(brighten(back[i], 0.55f), k)
                    }

                    darkNeutral -> rgb(0.94f - 0.84f * red(f), 0.94f - 0.84f * green(f), 0.94f - 0.84f * blue(f))
                    else -> f or OPAQUE
                }
                out[i] = lerpColor(tile, glyph, fa)
            }
        }
    }

    private fun darkTile(t: Float): Int = if (t <= DARK_TILE_MID_STOP) {
        lerpColor(DARK_TILE_TOP, DARK_TILE_MID, t / DARK_TILE_MID_STOP)
    } else {
        lerpColor(DARK_TILE_MID, DARK_TILE_BOTTOM, (t - DARK_TILE_MID_STOP) / (1f - DARK_TILE_MID_STOP))
    }

    // ---------------------------------------------------------------------------------------------
    // Bitmaps
    // ---------------------------------------------------------------------------------------------

    /** Hardware bitmaps can't be drawn into a software canvas: copy them. */
    private fun softwareDrawable(d: Drawable): Drawable {
        if (d !is BitmapDrawable) return d
        val b = d.bitmap ?: return d
        if (b.config != Bitmap.Config.HARDWARE) return d
        val copy = b.copy(Bitmap.Config.ARGB_8888, false) ?: return d
        return BitmapDrawable(null, copy).also { it.bounds = d.bounds }
    }

    /** [d] as a software bitmap of at most [MAX_SILHOUETTE_SIZE] px. */
    private fun softwareBitmap(d: Drawable): Bitmap? {
        if (d is BitmapDrawable) {
            val b = d.bitmap ?: return null
            val sw = if (b.config == Bitmap.Config.HARDWARE) {
                b.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            } else {
                b
            }
            val largest = max(sw.width, sw.height)
            if (largest <= MAX_SILHOUETTE_SIZE) return sw
            val k = MAX_SILHOUETTE_SIZE / largest.toFloat()
            return Bitmap.createScaledBitmap(
                sw,
                max(1, (sw.width * k).roundToInt()),
                max(1, (sw.height * k).roundToInt()),
                true,
            )
        }
        var w = d.intrinsicWidth.takeIf { it > 0 } ?: 192
        var h = d.intrinsicHeight.takeIf { it > 0 } ?: 192
        val largest = max(w, h)
        if (largest > MAX_SILHOUETTE_SIZE) {
            val k = MAX_SILHOUETTE_SIZE / largest.toFloat()
            w = max(1, (w * k).roundToInt())
            h = max(1, (h * k).roundToInt())
        }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val old = Rect(d.bounds)
        d.setBounds(0, 0, w, h)
        d.draw(Canvas(bitmap))
        d.bounds = old
        return bitmap
    }

    // ---------------------------------------------------------------------------------------------
    // Colour helpers (unpremultiplied ARGB ints, channels 0..1)
    // ---------------------------------------------------------------------------------------------

    private const val OPAQUE = -0x1000000 // 0xFF000000
    private const val RGB = 0x00FFFFFF

    private fun red(c: Int): Float = ((c shr 16) and 0xFF) / 255f
    private fun green(c: Int): Float = ((c shr 8) and 0xFF) / 255f
    private fun blue(c: Int): Float = (c and 0xFF) / 255f

    private fun luma(c: Int): Float = 0.2126f * red(c) + 0.7152f * green(c) + 0.0722f * blue(c)

    private fun saturation(c: Int): Float {
        val r = red(c)
        val g = green(c)
        val b = blue(c)
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        return if (mx > 0f) (mx - mn) / mx else 0f
    }

    /** Light or saturated: luma, or most of the strongest channel (so pure blue counts as lit). */
    private fun brightness(c: Int): Float = max(luma(c), 0.85f * max(red(c), max(green(c), blue(c))))

    private fun distance(a: Int, b: Int): Float {
        val dr = red(a) - red(b)
        val dg = green(a) - green(b)
        val db = blue(a) - blue(b)
        return sqrt((dr * dr + dg * dg + db * db) / 3f)
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun rgb(r: Float, g: Float, b: Float): Int = OPAQUE or
        (channel(r) shl 16) or (channel(g) shl 8) or channel(b)

    private fun argb(a: Float, r: Float, g: Float, b: Float): Int =
        (channel(a) shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)

    private fun channel(v: Float): Int = (v * 255f).roundToInt().coerceIn(0, 255)

    /** [top] (unpremultiplied, any alpha) over the opaque [bottom]. */
    private fun over(top: Int, bottom: Int): Int {
        val ta = top ushr 24
        if (ta == 255) return top
        if (ta == 0) return bottom or OPAQUE
        val inv = 255 - ta
        val r = (((top shr 16) and 0xFF) * ta + ((bottom shr 16) and 0xFF) * inv + 127) / 255
        val g = (((top shr 8) and 0xFF) * ta + ((bottom shr 8) and 0xFF) * inv + 127) / 255
        val b = ((top and 0xFF) * ta + (bottom and 0xFF) * inv + 127) / 255
        return OPAQUE or (r shl 16) or (g shl 8) or b
    }

    /** Opaque mix of two colours (their alpha is ignored). */
    private fun lerpColor(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        return rgb(
            red(a) + (red(b) - red(a)) * k,
            green(a) + (green(b) - green(a)) * k,
            blue(a) + (blue(b) - blue(a)) * k,
        )
    }

    /** Dimmed and slightly desaturated, alpha kept. */
    private fun darken(c: Int): Int {
        val l = luma(c)
        val r = (red(c) * 0.88f + l * 0.12f) * 0.62f
        val g = (green(c) * 0.88f + l * 0.12f) * 0.62f
        val b = (blue(c) * 0.88f + l * 0.12f) * 0.62f
        return (c and OPAQUE) or (rgb(r, g, b) and RGB)
    }

    /** Lifts [c] toward white until its luma is at least [minLuma]. */
    private fun brighten(c: Int, minLuma: Float): Int {
        val l = luma(c)
        if (l >= minLuma) return c or OPAQUE
        val k = (minLuma - l) / (1f - l).coerceAtLeast(0.001f)
        return rgb(
            red(c) + (1f - red(c)) * k,
            green(c) + (1f - green(c)) * k,
            blue(c) + (1f - blue(c)) * k,
        )
    }

    private fun scale(c: Int, k: Float): Int = rgb(red(c) * k, green(c) * k, blue(c) * k)
}

/**
 * An adaptive icon layer showing a baked picture of the visible area (see [IosIconBaker]): the
 * picture covers the central 2/3 of the layer bounds, its edge pixels are repeated outside. The
 * bitmap is baked on the first draw and reused, also by the copies made through the constant
 * state (launch / drag animations); it is baked again only for a clearly larger size.
 */
internal class BakedLayerDrawable private constructor(private val state: BakedState) : Drawable() {

    constructor(intrinsicSize: Int, bake: (Int) -> Bitmap?) : this(BakedState(intrinsicSize, bake))

    /** The bake function and the baked bitmap, shared by all copies. */
    class BakedState(val intrinsicSize: Int, private val bake: (Int) -> Bitmap?) : ConstantState() {
        private var bitmap: Bitmap? = null

        @Synchronized
        fun bitmapFor(size: Int): Bitmap? {
            val current = bitmap
            if (current != null && current.width >= size * 0.9f) return current
            val baked = bake(size) ?: return current
            bitmap = baked
            return baked
        }

        override fun newDrawable(): Drawable = BakedLayerDrawable(this)

        override fun getChangingConfigurations(): Int = 0
    }

    private var shader: BitmapShader? = null
    private var shaderBitmap: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val shaderMatrix = Matrix()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val visibleW = b.width() / 1.5f
        val visibleH = b.height() / 1.5f
        val bmp = state.bitmapFor(max(visibleW, visibleH).roundToInt().coerceAtLeast(1)) ?: return
        var s = shader
        if (s == null || shaderBitmap !== bmp) {
            s = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shader = s
            shaderBitmap = bmp
        }
        shaderMatrix.setScale(visibleW / bmp.width, visibleH / bmp.height)
        shaderMatrix.postTranslate(b.exactCenterX() - visibleW / 2f, b.exactCenterY() - visibleH / 2f)
        s.setLocalMatrix(shaderMatrix)
        paint.shader = s
        canvas.drawRect(b, paint)
    }

    override fun getConstantState(): ConstantState = state

    override fun getIntrinsicWidth(): Int = state.intrinsicSize

    override fun getIntrinsicHeight(): Int = state.intrinsicSize

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun getAlpha(): Int = paint.alpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * [CustomAdaptiveIconDrawable] that can be translucent: CustomAdaptiveIconDrawable composes its
 * layers over black, which would make the reference Clear glass opaque. With [translucent] the
 * layers are composed over transparency instead (into a bitmap, masked with an anti-aliased path).
 */
internal open class IosLayeredIconDrawable(
    background: Drawable?,
    foreground: Drawable?,
    private val translucent: Boolean,
) : CustomAdaptiveIconDrawable(background, foreground) {

    private var layersBitmap: Bitmap? = null
    private var layersShader: BitmapShader? = null
    private var layersValid = false
    private val layersPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val layersMatrix = Matrix()

    override fun draw(canvas: Canvas) {
        if (!translucent) {
            super.draw(canvas)
            return
        }
        val b = bounds
        if (b.isEmpty) return
        var bmp = layersBitmap
        if (bmp == null || bmp.width != b.width() || bmp.height != b.height()) {
            bmp = Bitmap.createBitmap(b.width(), b.height(), Bitmap.Config.ARGB_8888)
            layersBitmap = bmp
            layersShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            layersValid = false
        }
        if (!layersValid) {
            bmp.eraseColor(Color.TRANSPARENT)
            // Layer bounds are relative to the drawable's own origin (see CustomAdaptiveIconDrawable).
            val layerCanvas = Canvas(bmp)
            background?.draw(layerCanvas)
            foreground?.draw(layerCanvas)
            layersValid = true
        }
        val shader = layersShader ?: return
        layersMatrix.setTranslate(b.left.toFloat(), b.top.toFloat())
        shader.setLocalMatrix(layersMatrix)
        layersPaint.shader = shader
        canvas.drawPath(iconMask, layersPaint)
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        layersValid = false
    }

    override fun invalidateSelf() {
        layersValid = false
        super.invalidateSelf()
    }

    override fun setAlpha(alpha: Int) {
        super.setAlpha(alpha)
        layersPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        super.setColorFilter(colorFilter)
        layersPaint.colorFilter = colorFilter
    }

    /**
     * Copies stay translucent (CustomAdaptiveIconDrawable's own state would make a plain, opaque
     * copy). The app launch animation clones the icon through this (FloatingIconView).
     */
    override fun getConstantState(): ConstantState? {
        val bg = background
        val fg = foreground
        val bgState = bg?.constantState
        val fgState = fg?.constantState
        if ((bg != null && bgState == null) || (fg != null && fgState == null)) return null
        return LayeredState(bgState, fgState, translucent)
    }

    private class LayeredState(
        private val backgroundState: ConstantState?,
        private val foregroundState: ConstantState?,
        private val translucent: Boolean,
    ) : ConstantState() {
        override fun newDrawable(): Drawable = IosLayeredIconDrawable(
            backgroundState?.newDrawable(),
            foregroundState?.newDrawable(),
            translucent,
        )

        override fun getChangingConfigurations(): Int = 0
    }
}
