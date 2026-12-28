package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

private const val RIPPLE_DURATION_NANOS = 520_000_000L
private const val MAX_CONCURRENT_RIPPLES = 5

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction.coerceIn(0f, 1f)

@Immutable
data class GlassStyle(
    val active: Boolean = false,
    val translucency: Float = 0.55f,
    val dark: Boolean = true,
    val rippleEnabled: Boolean = true,
) {
    private val t: Float get() = translucency.coerceIn(0f, 1f)

    val cardAlpha: Float
        get() = if (active) lerpFloat(0.82f, 0.42f, t) else 1f

    /** Replies sit straight on the page; only over a wallpaper do they keep a veil for legibility. */
    val aiBubbleAlpha: Float
        get() = if (active) lerpFloat(0.86f, 0.52f, t) else 0f

    /** White on a see-through coloured bubble fades out over a bright wallpaper, so only dark themes let it through. */
    val userBubbleAlpha: Float
        get() = if (active && dark) lerpFloat(0.90f, 0.62f, t) else 1.0f

    val barAlpha: Float
        get() = if (active) lerpFloat(0.78f, 0.34f, t) else 1f

    /**
     * Vertical gradient stroke simulating Apple Liquid Glass refraction:
     * subtle luminous highlight along the top edge, softening into the surface below.
     */
    fun glassBorderBrush(palette: Palette): Brush {
        if (!active) {
            return Brush.verticalGradient(listOf(palette.stroke, palette.stroke))
        }
        val topHighlight = if (dark) {
            Color.White.copy(alpha = lerpFloat(0.20f, 0.30f, t))
        } else {
            Color.White.copy(alpha = lerpFloat(0.55f, 0.78f, t))
        }
        val midEdge = palette.stroke.copy(alpha = if (dark) 0.14f else 0.10f)
        val bottomEdge = if (dark) {
            palette.accent.copy(alpha = 0.10f)
        } else {
            palette.stroke.copy(alpha = 0.08f)
        }
        return Brush.verticalGradient(listOf(topHighlight, midEdge, bottomEdge))
    }
}

val LocalGlassStyle = staticCompositionLocalOf { GlassStyle() }

/** Raised surface: solid by default, translucent with a light edge when a wallpaper theme is on. */
@Composable
fun Modifier.panel(shape: Shape, color: Color = LocalPalette.current.card, bar: Boolean = false): Modifier {
    val glass = LocalGlassStyle.current
    val p = LocalPalette.current
    if (!glass.active) return this.clip(shape).background(color)
    return this
        .clip(shape)
        .background(color.copy(alpha = color.alpha * if (bar) glass.barAlpha else glass.cardAlpha))
        .border(1.dp, glass.glassBorderBrush(p), shape)
}

private class TouchRipple(
    val origin: Offset,
    val startTimeNanos: Long,
)

/**
 * Parent-attached non-blocking touch ripple modifier.
 * Attaching to the parent container (never a sibling overlay) guarantees child hit-testing,
 * clicks, scrolling, and drawer gestures are 100% unaffected, with zero recomposition per frame.
 */
fun Modifier.touchRippleOverlay(
    enabled: Boolean,
    accent: Color,
    dark: Boolean,
): Modifier = if (!enabled) this else composed {
    val ripples = remember { mutableStateListOf<TouchRipple>() }
    val frameNanos = remember { mutableLongStateOf(0L) }
    val active = ripples.isNotEmpty()

    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        while (ripples.isNotEmpty()) {
            withFrameNanos { now ->
                frameNanos.longValue = now
                ripples.removeAll { now - it.startTimeNanos >= RIPPLE_DURATION_NANOS }
            }
        }
    }

    this
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press) {
                        val pos = event.changes.firstOrNull()?.position ?: continue
                        val now = System.nanoTime()
                        ripples.removeAll { now - it.startTimeNanos >= RIPPLE_DURATION_NANOS }
                        if (ripples.size >= MAX_CONCURRENT_RIPPLES) {
                            ripples.removeAt(0)
                        }
                        ripples.add(TouchRipple(origin = pos, startTimeNanos = now))
                        frameNanos.longValue = now
                    }
                }
            }
        }
        .drawWithContent {
            drawContent()
            if (ripples.isEmpty()) return@drawWithContent
            val now = frameNanos.longValue
            val glowMaxRadius = 96.dp.toPx()
            val ringMaxRadius = 74.dp.toPx()
            val ringStroke = 1.6.dp.toPx()
            val highlight = if (dark) Color.White else accent

            for (i in ripples.indices) {
                val ripple = ripples[i]
                val raw = ((now - ripple.startTimeNanos).toFloat() / RIPPLE_DURATION_NANOS.toFloat()).coerceIn(0f, 1f)
                val inv = 1f - raw
                val eased = 1f - inv * inv * inv
                val fade = (inv * inv).coerceIn(0f, 1f)

                val glowRadius = lerpFloat(16.dp.toPx(), glowMaxRadius, eased)
                val glowCenterAlpha = (if (dark) 0.30f else 0.24f) * fade
                val glowEdgeAlpha = (if (dark) 0.12f else 0.10f) * fade
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            highlight.copy(alpha = glowCenterAlpha),
                            accent.copy(alpha = glowEdgeAlpha),
                            Color.Transparent,
                        ),
                        center = ripple.origin,
                        radius = glowRadius,
                    ),
                    radius = glowRadius,
                    center = ripple.origin,
                )

                val ringRadius = lerpFloat(10.dp.toPx(), ringMaxRadius, eased)
                val ringAlpha = (if (dark) 0.52f else 0.44f) * fade
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accent.copy(alpha = ringAlpha),
                            highlight.copy(alpha = ringAlpha * 0.6f),
                        ),
                        center = ripple.origin,
                        radius = ringRadius.coerceAtLeast(1f),
                    ),
                    radius = ringRadius,
                    center = ripple.origin,
                    style = Stroke(width = ringStroke),
                )
            }
        }
}

/**
 * Spring scale micro-compression when pressed.
 * Pass the same [interactionSource] to `clickable`/`combinedClickable`/`Button` so press state syncs.
 */
fun Modifier.liquidPress(
    interactionSource: MutableInteractionSource,
    scaleDown: Float = 0.955f,
): Modifier = pressScale(interactionSource, scaleDown)

/**
 * Convenience overload for call sites that do not share an external [MutableInteractionSource].
 */
fun Modifier.liquidPress(scaleDown: Float = 0.955f): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    liquidPress(source, scaleDown)
}
