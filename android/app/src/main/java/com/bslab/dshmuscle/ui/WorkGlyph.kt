package com.bslab.dshmuscle.ui

import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.DisposableEffect
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** The one width of the state mark, so the words beside it never move when the state changes. */
internal val WorkGlyphWidth = 28.dp
internal val WorkGlyphGap = 6.dp

private const val RINGS_GONE_AT = 0.55f
private const val MARK_STARTS_AT = 0.38f

/** Radius of the rings at [settled] (0 busy, 1 done), as a share of their full size. */
internal fun ringScale(settled: Float): Float = 1f - (settled / RINGS_GONE_AT).coerceIn(0f, 1f)

/** How much of the finished mark is drawn at [settled]; it starts before the rings are gone. */
internal fun markShare(settled: Float): Float = ((settled - MARK_STARTS_AT) / (1f - MARK_STARTS_AT)).coerceIn(0f, 1f)

/**
 * Water rings while [busy]; on finishing they draw back to the centre and [mark] appears out of it.
 * A row that is already finished when it shows up is drawn finished, and a change half way through
 * carries on from what is on screen.
 */
@Composable
internal fun WorkGlyph(busy: Boolean, mark: ImageVector, tint: Color, modifier: Modifier = Modifier) {
    val settle = remember { Animatable(if (busy) 0f else 1f) }
    // With animations off the mark follows [busy] in the same frame instead of one effect later.
    val still = rememberReducedMotion()
    fun settled(): Float = when {
        !still -> settle.value
        busy -> 0f
        else -> 1f
    }
    val justReturned = rememberJustReturned()
    LaunchedEffect(busy) {
        val target = if (busy) 0f else 1f
        if (justReturned()) settle.snapTo(target)
        else settle.animateTo(target, Motion.settleTween(abs(target - settle.value)))
    }
    val moving by remember { derivedStateOf { settle.value < 1f } }
    val unsettled = !still && moving
    val phase = waterPhase(running = busy || unsettled)
    val water = LocalPalette.current.mint
    Box(modifier.size(WorkGlyphWidth, 22.dp), contentAlignment = Alignment.Center) {
        if (busy || unsettled) {
            Canvas(Modifier.size(WorkGlyphWidth, WorkGlyphWidth * 0.6f)) {
                val scale = ringScale(settled())
                if (scale > 0f) drawWater(water, phase?.value ?: 0.35f, scale = scale)
            }
        }
        if (mark === Icons.check) {
            // Drawn as a stroke that grows; at full length it is the same shape as the icon.
            val full = remember { Path() }
            val part = remember { Path() }
            val measure = remember { PathMeasure() }
            Canvas(Modifier.size(17.dp)) {
                val share = markShare(settled())
                if (share <= 0f) return@Canvas
                val u = size.width / 24f
                full.reset()
                full.moveTo(4f * u, 12f * u)
                full.lineTo(9f * u, 17f * u)
                full.lineTo(20f * u, 6f * u)
                part.reset()
                measure.setPath(full, false)
                measure.getSegment(0f, measure.length * share, part, true)
                drawPath(part, tint, style = Stroke(1.75f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        } else {
            Icon(
                mark,
                null,
                tint = tint,
                modifier = Modifier.size(17.dp).graphicsLayer {
                    val share = markShare(settled())
                    alpha = share
                    scaleX = 0.5f + 0.5f * share
                    scaleY = 0.5f + 0.5f * share
                },
            )
        }
    }
}

/** How long after coming back a change still counts as something that happened while away. */
private const val CATCH_UP_MS = 1_000L

/** True right after the app returns to the front, while the screen catches up with what it missed. */
@Composable
private fun rememberJustReturned(): () -> Boolean {
    val owner = LocalLifecycleOwner.current
    val times = remember { LongArray(2) } // left at, back at
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) times[0] = SystemClock.uptimeMillis()
            if (event == Lifecycle.Event.ON_START && times[0] != 0L) times[1] = SystemClock.uptimeMillis()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return { times[1] != 0L && SystemClock.uptimeMillis() - times[1] < CATCH_UP_MS }
}
