@file:OptIn(ExperimentalMaterial3Api::class)

package com.bslab.dshmuscle.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.clampZoomOffset
import com.bslab.dshmuscle.data.zoomAroundFocus
import kotlinx.coroutines.launch

/** Wallpapers and glass belong to the pages; a picture is judged on a plain ground. */
private val StageGlass = GlassStyle(active = false, dark = true, rippleEnabled = false)

/**
 * Dark ground for pictures, video, documents and the remote desktop, whatever the app theme is.
 * Taps on blank areas stop here instead of reaching the page underneath.
 */
@Composable
internal fun Stage(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    LightStatusBarIcons(active = true, navigation = true)
    StageColors {
        Box(modifier.fillMaxSize().background(LocalPalette.current.ink).pointerInput(Unit) {}, content = content)
    }
}

@Composable
internal fun StageColors(content: @Composable () -> Unit) {
    val p = LocalStagePalette.current
    CompositionLocalProvider(
        LocalPalette provides p,
        LocalGlassStyle provides StageGlass,
        LocalContentColor provides p.text,
    ) {
        MaterialTheme(
            colorScheme = remember(p) { materialScheme(p, dark = true) },
            typography = MaterialTheme.typography,
            shapes = MaterialTheme.shapes,
            content = content,
        )
    }
}

/**
 * Title above, tools below; on a phone held sideways the tools move to the right edge so the picture
 * keeps the full height. [body] stays the same node in both arrangements, so turning the phone never
 * restarts a video or reloads a page.
 */
@Composable
internal fun StageLayout(
    side: Boolean,
    modifier: Modifier = Modifier,
    top: @Composable () -> Unit,
    bottom: @Composable () -> Unit = {},
    rail: @Composable () -> Unit = {},
    body: @Composable BoxScope.() -> Unit,
) {
    Layout(
        modifier = modifier.fillMaxSize(),
        content = {
            Box { top() }
            Box(contentAlignment = Alignment.Center, content = body)
            Box { bottom() }
            Box { rail() }
        },
    ) { parts, c ->
        val w = c.maxWidth
        val h = c.maxHeight
        if (side) {
            val railPart = parts[3].measure(Constraints(maxWidth = w, minHeight = h, maxHeight = h))
            val inner = (w - railPart.width).coerceAtLeast(0)
            val strip = Constraints(minWidth = inner, maxWidth = inner, maxHeight = h)
            val topPart = parts[0].measure(strip)
            val bottomPart = parts[2].measure(strip)
            val bodyPart = parts[1].measure(Constraints.fixed(inner, (h - topPart.height - bottomPart.height).coerceAtLeast(0)))
            layout(w, h) {
                bodyPart.place(0, topPart.height)
                topPart.place(0, 0)
                bottomPart.place(0, h - bottomPart.height)
                railPart.place(inner, 0)
            }
        } else {
            val strip = Constraints(minWidth = w, maxWidth = w, maxHeight = h)
            val topPart = parts[0].measure(strip)
            val railPart = parts[3].measure(strip)
            val bottomPart = parts[2].measure(strip)
            val bodyPart = parts[1].measure(Constraints.fixed(w, (h - topPart.height - bottomPart.height - railPart.height).coerceAtLeast(0)))
            layout(w, h) {
                bodyPart.place(0, topPart.height)
                topPart.place(0, 0)
                bottomPart.place(0, h - railPart.height - bottomPart.height)
                railPart.place(0, h - railPart.height)
            }
        }
    }
}

/** Something to do with the file on show. */
internal class ViewerAction(
    val icon: ImageVector,
    val label: String,
    val tint: Color? = null,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

private val WeChatGreen = Color(0xFF46D07F)
private val QQBlue = Color(0xFF5CBFF6)

/** Same order everywhere: the two chats first, then other apps. */
internal fun shareActions(
    onShareWeChat: (() -> Unit)?,
    onShareQQ: (() -> Unit)?,
    onShare: (() -> Unit)?,
    onOpenExternal: (() -> Unit)?,
): List<ViewerAction> = listOfNotNull(
    onShareWeChat?.let { ViewerAction(Icons.chat, "微信", WeChatGreen, onClick = it) },
    onShareQQ?.let { ViewerAction(Icons.chat, "QQ", QQBlue, onClick = it) },
    onShare?.let { ViewerAction(Icons.share, "分享", onClick = it) },
    onOpenExternal?.let { ViewerAction(Icons.external, "其他应用", onClick = it) },
)

@Composable
internal fun ViewerTitle(title: String, subtitle: String?, onClose: () -> Unit, icon: ImageVector = Icons.close, trailing: @Composable () -> Unit = {}) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 2.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBtn(icon, "关闭", onClose, size = 48.dp)
        Column(Modifier.weight(1f).padding(start = 4.dp, end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontSize = 15.5.fsp, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

/** Row of tools at the bottom, or a column at the right edge; whatever does not fit goes behind "更多". */
@Composable
internal fun ViewerTools(actions: List<ViewerAction>, vertical: Boolean) {
    if (actions.isEmpty()) return
    val p = LocalPalette.current
    val room = if (vertical) Int.MAX_VALUE else if (LocalWindowLayout.current.widthDp >= 600) 8 else 5
    val direct = if (actions.size <= room) actions else actions.take(room - 1)
    val rest = actions.drop(direct.size)
    if (vertical) {
        Column(
            Modifier.width(78.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            direct.forEach { a -> Tool(a.icon, a.label, Modifier.fillMaxWidth(), tint = p.text2, iconTint = a.tint ?: p.text, enabled = a.enabled, onClick = a.onClick) }
        }
        return
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp)) {
            direct.forEach { a -> Tool(a.icon, a.label, Modifier.weight(1f), tint = p.text2, iconTint = a.tint ?: p.text, enabled = a.enabled, onClick = a.onClick) }
            if (rest.isNotEmpty()) {
                var open by remember { mutableStateOf(false) }
                Box(Modifier.weight(1f)) {
                    Tool(Icons.moreH, "更多", Modifier.fillMaxWidth(), tint = p.text2, iconTint = p.text) { open = true }
                    AppMenu(open, { open = false }) {
                        rest.forEach { a -> MenuRow(a.icon, a.label) { open = false; a.onClick() } }
                    }
                }
            }
        }
    }
}

/** Icon with a caption underneath, for tool rows. */
@Composable
internal fun Tool(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = LocalPalette.current.text2,
    iconTint: Color = tint,
    enabled: Boolean = true,
    background: Color = Color.Transparent,
    padding: Dp = 7.dp,
    onClick: () -> Unit,
) {
    val haptics = LocalHaptics.current
    Column(
        modifier
            .clip(Radius.small)
            .background(background)
            .clickable(enabled = enabled, role = Role.Button) { haptics?.tick(); onClick() }
            .padding(vertical = padding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        val fade = if (enabled) 1f else 0.4f
        Icon(icon, null, tint = iconTint.copy(alpha = iconTint.alpha * fade), modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = tint.copy(alpha = tint.alpha * fade), maxLines = 1, softWrap = false)
    }
}

/** Frame shared by the picture, video, sound and document viewers. */
@Composable
internal fun ViewerFrame(
    title: String,
    subtitle: String?,
    onClose: () -> Unit,
    actions: List<ViewerAction>,
    controls: @Composable () -> Unit = {},
    body: @Composable BoxScope.() -> Unit,
) {
    val side = LocalWindowLayout.current.isCompactHeight
    Stage {
        StageLayout(
            side = side,
            modifier = Modifier.safeDrawingPadding(),
            top = { ViewerTitle(title, subtitle, onClose) },
            bottom = controls,
            rail = { ViewerTools(actions, vertical = side) },
            body = body,
        )
    }
}

/** Waiting, empty or failed, with one way out. */
@Composable
internal fun StageMessage(text: String, busy: Boolean = false, failed: Boolean = false, action: String? = null, onAction: () -> Unit = {}) {
    val p = LocalPalette.current
    Column(
        Modifier.widthIn(max = 380.dp).padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(28.dp), color = p.accent, strokeWidth = 2.5.dp)
        } else if (failed) {
            Icon(Icons.warning, null, tint = p.danger, modifier = Modifier.size(28.dp))
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (failed) p.text else p.text2, textAlign = TextAlign.Center)
        if (action != null) SoftButton(action, onAction, tone = Tone.Soft, height = 46.dp)
    }
}

/** Zoom and pan that stay under the fingers and never leave the picture. */
@Stable
internal class ZoomState(private val maxScale: Float = 5f) {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    var box by mutableStateOf(IntSize.Zero)
        private set

    /** Proportions of what is drawn inside the box. */
    var picture by mutableStateOf(IntSize.Zero)

    val zoomed: Boolean get() = scale > 1.02f

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    fun resize(size: IntSize) {
        box = size
        moveTo(Offset(size.width / 2f, size.height / 2f), Offset.Zero, scale)
    }

    fun transform(focus: Offset, pan: Offset, zoom: Float) = moveTo(focus, pan, (scale * zoom).coerceIn(1f, maxScale))

    suspend fun toggle(at: Offset) {
        val from = scale
        val to = if (zoomed) 1f else 2.5f
        animate(0f, 1f, animationSpec = tween(220, easing = FastOutSlowInEasing)) { t, _ -> moveTo(at, Offset.Zero, from + (to - from) * t) }
        if (to == 1f) reset()
    }

    private fun moveTo(focus: Offset, pan: Offset, next: Float) {
        val w = box.width.toFloat()
        val h = box.height.toFloat()
        val (x, y) = zoomAroundFocus(offset.x, offset.y, scale, next, focus.x, focus.y, w, h, pan.x, pan.y)
        val (cx, cy) = clampZoomOffset(x, y, w, h, next, picture.width, picture.height)
        scale = next
        offset = Offset(cx, cy)
    }
}

/** Pinch, drag and double-tap on the area that shows the picture. */
internal fun Modifier.zoomGestures(state: ZoomState): Modifier = composed {
    val scope = rememberCoroutineScope()
    this
        .onSizeChanged(state::resize)
        .pointerInput(state) { detectTapGestures(onDoubleTap = { at -> scope.launch { state.toggle(at) } }) }
        .pointerInput(state) { detectTransformGestures { focus, pan, zoom, _ -> state.transform(focus, pan, zoom) } }
}

internal fun Modifier.zoomed(state: ZoomState): Modifier = graphicsLayer {
    scaleX = state.scale
    scaleY = state.scale
    translationX = state.offset.x
    translationY = state.offset.y
}

internal fun mediaTime(ms: Int): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Position line with the elapsed and total time at its ends. */
@Composable
internal fun MediaScrubber(
    positionMs: Int,
    durationMs: Int,
    enabled: Boolean,
    onSeeking: (Int) -> Unit,
    onSeek: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val safe = durationMs.coerceAtLeast(1)
    Column(modifier.fillMaxWidth()) {
        Slider(
            value = positionMs.coerceIn(0, safe).toFloat(),
            onValueChange = { onSeeking(it.toInt()) },
            onValueChangeFinished = onSeek,
            enabled = enabled,
            valueRange = 0f..safe.toFloat(),
            thumb = { Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(15.dp).clip(CircleShape).background(if (enabled) p.accent else p.muted)) } },
            track = { s ->
                val span = s.valueRange.endInclusive - s.valueRange.start
                val done = if (span > 0f) ((s.value - s.valueRange.start) / span).coerceIn(0f, 1f) else 0f
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(p.cardHigh)) {
                    Box(Modifier.fillMaxWidth(done).fillMaxHeight().background(if (enabled) p.accent else p.muted))
                }
            },
            modifier = Modifier.fillMaxWidth().height(30.dp).semanticsLabel("播放进度"),
        )
        Row(Modifier.fillMaxWidth()) {
            Text(mediaTime(positionMs), style = MaterialTheme.typography.labelMedium, color = p.text2)
            Spacer(Modifier.weight(1f))
            Text(if (durationMs > 0) mediaTime(durationMs) else "--:--", style = MaterialTheme.typography.labelMedium, color = p.muted)
        }
    }
}
