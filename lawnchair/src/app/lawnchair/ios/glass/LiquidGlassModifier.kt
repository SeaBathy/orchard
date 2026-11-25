package app.lawnchair.ios.glass

import android.content.res.Configuration
import android.graphics.RectF
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSimple
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.LayoutDirection

/**
 * Draws Liquid Glass behind the content, in [shape]: the style's backdrop adaptive tint, the
 * inner glow and the specular rim (see [IosGlass]). With Liquid Glass turned off in the settings
 * it draws the style's reference frosted fill instead, so one modifier covers both looks.
 *
 * There is no backdrop sample in Compose: keep blurring what is behind your overlay (HomeBlur)
 * and pass the brightness of that backdrop as [backdropLuma] (e.g. 0.2 - 0.3 under a dark scrim).
 *
 * @param dark force the dark (true) or light (false) appearance; null follows the system.
 * @param tilt rim follows device tilt (home screen surfaces only, see [GlassTilt]).
 */
fun Modifier.liquidGlass(
    shape: Shape,
    style: GlassStyle = GlassStyle.PANEL,
    backdropLuma: Float = Float.NaN,
    dark: Boolean? = null,
    tilt: Boolean = false,
): Modifier = this then LiquidGlassElement(shape, style, backdropLuma, dark, tilt)

private data class LiquidGlassElement(
    val shape: Shape,
    val style: GlassStyle,
    val backdropLuma: Float,
    val dark: Boolean?,
    val tilt: Boolean,
) : ModifierNodeElement<LiquidGlassNode>() {

    override fun create() = LiquidGlassNode(shape, style, backdropLuma, dark, tilt)

    override fun update(node: LiquidGlassNode) {
        node.update(shape, style, backdropLuma, dark, tilt)
    }
}

private class LiquidGlassNode(
    private var shape: Shape,
    private var style: GlassStyle,
    private var backdropLuma: Float,
    private var dark: Boolean?,
    private var tilt: Boolean,
) : Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode,
    GlassTilt.Listener {

    private var renderer: GlassRenderer? = null
    private val rect = RectF()
    private val pathBounds = RectF()
    private var tiltRegistered = false

    // Outline cache: rebuilt only when the size, direction or shape change.
    private var outline: Outline? = null
    private var outlineSize = Size.Unspecified
    private var outlineDirection: LayoutDirection? = null
    private var outlineShape: Shape? = null
    private var outlinePath: android.graphics.Path? = null

    fun update(shape: Shape, style: GlassStyle, backdropLuma: Float, dark: Boolean?, tilt: Boolean) {
        if (this.shape != shape) {
            this.shape = shape
            outline = null
        }
        this.style = style
        this.backdropLuma = backdropLuma
        this.dark = dark
        this.tilt = tilt
        updateTilt()
        invalidateDraw()
    }

    override fun onAttach() {
        updateTilt()
    }

    override fun onDetach() {
        if (tiltRegistered) {
            tiltRegistered = false
            GlassTilt.removeListener(this)
        }
    }

    private fun updateTilt() {
        if (!isAttached) return
        if (tilt && !tiltRegistered) {
            tiltRegistered = true
            GlassTilt.addListener(currentValueOf(LocalContext), this)
        } else if (!tilt && tiltRegistered) {
            tiltRegistered = false
            GlassTilt.removeListener(this)
        }
    }

    override fun onGlassTiltChanged() {
        invalidateDraw()
    }

    /** The shape's outline for the current size, cached (with its path for complex shapes). */
    private fun ContentDrawScope.resolveOutline(): Outline {
        val cached = outline
        if (cached != null && outlineSize == size && outlineDirection == layoutDirection && outlineShape === shape) {
            return cached
        }
        val created = shape.createOutline(size, layoutDirection, this)
        outline = created
        outlineSize = size
        outlineDirection = layoutDirection
        outlineShape = shape
        outlinePath = when (created) {
            is Outline.Generic -> created.path.asAndroidPath()
            is Outline.Rounded -> if (created.roundRect.isSimple) {
                null
            } else {
                Path().apply { addRoundRect(created.roundRect) }.asAndroidPath()
            }
            else -> null
        }
        return created
    }

    override fun ContentDrawScope.draw() {
        val context = currentValueOf(LocalContext)
        val configuration = currentValueOf(LocalConfiguration)
        val isDark = dark ?: (
            (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            )

        val current: Outline = resolveOutline()

        if (!IosGlass.isEnabled(context)) {
            drawOutline(current, Color(style.frosted(isDark)))
            drawContent()
            return
        }

        val glass = renderer ?: GlassRenderer(context).also { renderer = it }
        glass.style = style
        glass.dark = isDark
        val luma = if (backdropLuma.isNaN()) IosGlass.DEFAULT_BACKDROP_LUMA else backdropLuma
        val tint = style.tint(isDark, luma)
        val tiltDegrees = if (tilt) GlassTilt.offsetDegrees else 0f
        val edge = GlassRenderer.edgeAlphaFor(luma)
        val path = outlinePath
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            if (path != null) {
                @Suppress("DEPRECATION")
                path.computeBounds(pathBounds, true)
                glass.drawTint(native, path, tint, 1f)
                glass.drawHighlights(native, path, pathBounds, 1f, tiltDegrees, edge)
            } else {
                val radius = when (current) {
                    is Outline.Rounded -> current.roundRect.topLeftCornerRadius.x
                    else -> 0f
                }
                val bounds = current.bounds
                rect.set(bounds.left, bounds.top, bounds.right, bounds.bottom)
                glass.drawTint(native, rect, radius, tint, 1f)
                glass.drawHighlights(native, rect, radius, 1f, tiltDegrees, edge)
            }
        }
        drawContent()
    }
}
