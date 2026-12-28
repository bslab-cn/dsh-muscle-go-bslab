package com.bslab.dshmuscle.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * Decides whether a growing list keeps showing its newest line. Reading wins: as soon as the person
 * moves up it stops, and it only resumes once they are back at the end.
 */
@Stable
class TailFollow(initial: Boolean = true) {
    var following by mutableStateOf(initial)
        private set

    /** [deltaY] is the finger movement; positive means dragging the content down to read earlier text. */
    fun onUserDrag(deltaY: Float, canGoBack: Boolean) {
        if (deltaY > 0f && canGoBack) following = false
    }

    /** Called when scrolling settles. [toEnd] is the distance to the end in px, or null when far away. */
    fun onSettled(toEnd: Int?, snapPx: Int) {
        if (toEnd != null && toEnd <= snapPx) following = true
    }

    /** The person opened something; growth below it must not push it out of view. */
    fun pause() {
        following = false
    }

    fun resume() {
        following = true
    }

    companion object {
        val Saver: Saver<TailFollow, Boolean> = Saver(save = { it.following }, restore = { TailFollow(it) })
    }
}

/** Pixels hidden below the last visible line, or null when later items are not even laid out. */
internal fun LazyListState.distanceToEnd(): Int? {
    val info = layoutInfo
    val last = info.visibleItemsInfo.lastOrNull() ?: return 0
    if (last.index < info.totalItemsCount - 1) return null
    return (last.offset + last.size - (info.viewportEndOffset - info.afterContentPadding)).coerceAtLeast(0)
}

/** Jumps to the very end of the last item, not merely to where it begins. */
internal suspend fun LazyListState.jumpToEnd() {
    val total = layoutInfo.totalItemsCount
    if (total > 0) scrollToItem(total - 1, END_OFFSET)
}

/** Same as [jumpToEnd] with motion; long distances are cut short so it never takes more than a moment. */
internal suspend fun LazyListState.glideToEnd() {
    val total = layoutInfo.totalItemsCount
    if (total == 0) return
    val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
    if (total - 1 - lastVisible > 3) scrollToItem(total - 2)
    repeat(4) {
        val left = distanceToEnd()
        if (left == 0) return
        val viewport = layoutInfo.viewportSize.height.coerceAtLeast(1)
        val step = left ?: viewport
        if (step > viewport * 3) return@repeat
        animateScrollBy(step.toFloat())
    }
    jumpToEnd()
}

private const val END_OFFSET = 1_000_000

/** Pins a growing [scroll] area to its end until the person scrolls up; resumes at the end. */
@Composable
fun FollowTail(scroll: ScrollState, enabled: Boolean = true) {
    val slop = with(LocalDensity.current) { 24.dp.roundToPx() }
    val follow = remember(scroll) { mutableStateOf(true) }
    LaunchedEffect(scroll, enabled) {
        if (!enabled) return@LaunchedEffect
        snapshotFlow { Triple(scroll.isScrollInProgress, scroll.value, scroll.maxValue) }
            .collect { (moving, value, max) ->
                // Growth alone changes `max` without moving; only real scrolling may change the decision.
                if (moving) follow.value = value >= max - slop
            }
    }
    LaunchedEffect(scroll, scroll.maxValue, enabled) {
        if (enabled && follow.value && !scroll.isScrollInProgress) scroll.scrollTo(scroll.maxValue)
    }
}
