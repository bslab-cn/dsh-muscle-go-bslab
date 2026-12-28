package com.bslab.dshmuscle.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * One place for how things move: quick, firm, no trailing wobble. Compose scales these by the system
 * animator setting, so with animations off every one of them lands on its final value at once.
 */
internal object Motion {
    /** Controls shrink to this while held. */
    const val PRESS_SCALE = 0.93f
    const val PRESS_IN_MS = 70

    /** Busy to done, both overlapping halves included. */
    const val SETTLE_MS = 300

    val pressIn = tween<Float>(PRESS_IN_MS, easing = LinearOutSlowInEasing)
    val pressOut = spring<Float>(dampingRatio = 0.9f, stiffness = 1100f)
    /** Even pace: the rings are visibly on their way back from the first frame. */
    fun settleTween(distance: Float) = tween<Float>((SETTLE_MS * distance.coerceIn(0f, 1f)).toInt(), easing = LinearEasing)
}

/**
 * False while whatever hosts this content cannot be seen (the closed drawer), so endless animations
 * stop asking for frames.
 */
internal val LocalMotionVisible = compositionLocalOf { true }

/**
 * Press feedback. Even a tap shorter than a frame shows the full dip: the way down always finishes
 * before the way back starts, and a new press takes over from wherever the last one got to.
 */
internal fun Modifier.pressScale(source: InteractionSource, down: Float): Modifier = composed {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(source, down) {
        var dip: Job? = null
        var rise: Job? = null
        source.interactions.collect { event ->
            when (event) {
                is PressInteraction.Press -> {
                    rise?.cancel()
                    dip = launch { scale.animateTo(down, Motion.pressIn) }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    val going = dip
                    rise = launch {
                        going?.join()
                        scale.animateTo(1f, Motion.pressOut)
                    }
                }
            }
        }
    }
    graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}
