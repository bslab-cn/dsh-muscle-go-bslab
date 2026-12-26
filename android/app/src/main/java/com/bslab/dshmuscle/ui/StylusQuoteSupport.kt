package com.bslab.dshmuscle.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.StylusQuoteBasket
import com.bslab.dshmuscle.data.StylusQuoteItem

/** Ambient hook allowing Markdown prose/code blocks and file viewers to push stylus highlights. */
class StylusQuoteSink(
    val onAddQuote: (text: String, sourceLabel: String?) -> Unit,
    val onUndoQuote: () -> Boolean,
)

val LocalStylusQuoteSink = compositionLocalOf<StylusQuoteSink?> { null }

private val HighlighterFill = Color(0x66FFD60A)
private val HighlighterBorder = Color(0xCCFFD60A)

/**
 * Finger/stylus split highlighter modifier:
 * - [PointerType.Touch] is never consumed or modified (zero scroll/link/selection conflict).
 * - [PointerType.Stylus] drags past 10.dp lock pointer events, highlight the snapped span live,
 *   and push the extracted quote into [StylusQuoteSink] on release.
 * - [PointerType.Eraser] taps undo the latest quote in the basket.
 */
fun Modifier.stylusTextHighlight(
    textProvider: () -> String,
    layoutProvider: () -> TextLayoutResult?,
    sourceLabel: String? = null,
    wholeLinesOnly: Boolean = false,
    lineNumberBase: Int = 1,
    sourcePathForLines: String? = null,
    onHighlightRangeChanged: (IntRange?) -> Unit,
): Modifier = composed {
    val sink = LocalStylusQuoteSink.current ?: return@composed this
    val haptics = LocalHaptics.current
    val latestText by rememberUpdatedState(textProvider)
    val latestLayout by rememberUpdatedState(layoutProvider)
    val latestSink by rememberUpdatedState(sink)
    val latestRangeCb by rememberUpdatedState(onHighlightRangeChanged)

    this.pointerInput(sourceLabel, wholeLinesOnly, lineNumberBase, sourcePathForLines) {
        val dragThresholdPx = 10.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            when (down.type) {
                PointerType.Eraser -> {
                    down.consume()
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        c.consume()
                        if (!c.pressed) {
                            if (latestSink.onUndoQuote()) {
                                haptics?.tick()
                            }
                            break
                        }
                    }
                }
                PointerType.Stylus -> {
                    val startPos = down.position
                    var dragging = false
                    var lastRange: IntRange? = null
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        val dist = (c.position - startPos).getDistance()
                        if (!dragging && dist >= dragThresholdPx) {
                            dragging = true
                        }
                        if (dragging) {
                            c.consume()
                            val text = latestText()
                            val layout = latestLayout()
                            if (text.isNotEmpty() && layout != null && layout.lineCount > 0) {
                                val a = layout.getOffsetForPosition(startPos).coerceIn(0, text.lastIndex)
                                val b = layout.getOffsetForPosition(c.position).coerceIn(0, text.lastIndex)
                                val range = if (wholeLinesOnly) {
                                    snapToLineOffsets(text, a, b)
                                } else {
                                    StylusQuoteBasket.expandOffsetRangeToNaturalBounds(text, a, b)
                                }
                                if (range != lastRange) {
                                    lastRange = range
                                    latestRangeCb(range)
                                }
                            }
                        }
                        if (!c.pressed) {
                            if (dragging) {
                                val text = latestText()
                                val range = lastRange
                                if (text.isNotEmpty() && range != null && !range.isEmpty() && range.first in text.indices) {
                                    val safeEnd = range.last.coerceAtMost(text.lastIndex)
                                    val snippet = text.substring(range.first, safeEnd + 1)
                                    val resolvedSource = if (wholeLinesOnly && !sourcePathForLines.isNullOrBlank()) {
                                        val (_, lineRange) = StylusQuoteBasket.extractWholeLines(
                                            text,
                                            range.first,
                                            safeEnd,
                                            lineNumberBase,
                                        )
                                        StylusQuoteBasket.formatSourceLineLabel(sourcePathForLines, lineRange)
                                    } else {
                                        sourceLabel
                                    }
                                    if (snippet.isNotBlank()) {
                                        latestSink.onAddQuote(snippet, resolvedSource)
                                        haptics?.tick()
                                    }
                                }
                            }
                            latestRangeCb(null)
                            break
                        }
                    }
                }
                else -> return@awaitEachGesture
            }
        }
    }
}

private fun snapToLineOffsets(text: String, rawA: Int, rawB: Int): IntRange {
    var start = minOf(rawA, rawB).coerceIn(0, text.lastIndex)
    var end = maxOf(rawA, rawB).coerceIn(start, text.lastIndex)
    while (start > 0 && text[start - 1] != '\n') start--
    while (end < text.lastIndex && text[end + 1] != '\n') end++
    return start..end
}

/** Draws translucent fluorescent highlight boxes behind [range] using [layout]. */
fun Modifier.drawStylusHighlight(
    layout: TextLayoutResult?,
    range: IntRange?,
): Modifier = if (layout == null || range == null || range.isEmpty()) {
    this
} else {
    this.drawBehind {
        val textLen = layout.layoutInput.text.length
        if (textLen <= 0) return@drawBehind
        val startOffset = range.first.coerceIn(0, textLen - 1)
        val endOffset = range.last.coerceIn(startOffset, textLen - 1)
        val firstLine = layout.getLineForOffset(startOffset).coerceIn(0, layout.lineCount - 1)
        val lastLine = layout.getLineForOffset(endOffset).coerceIn(firstLine, layout.lineCount - 1)
        val padX = 2.dp.toPx()
        val radius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        for (line in firstLine..lastLine) {
            val lineStart = layout.getLineStart(line)
            val lineEnd = (layout.getLineEnd(line, visibleEnd = true) - 1).coerceAtLeast(lineStart)
            val segStart = if (line == firstLine) startOffset else lineStart
            val segEnd = if (line == lastLine) endOffset else lineEnd
            val startBox = layout.getBoundingBox(segStart.coerceIn(0, textLen - 1))
            val endBox = layout.getBoundingBox(segEnd.coerceIn(0, textLen - 1))
            val left = minOf(startBox.left, endBox.left) - padX
            val right = maxOf(startBox.right, endBox.right) + padX
            val top = layout.getLineTop(line)
            val bottom = layout.getLineBottom(line)
            val w = (right - left).coerceAtLeast(6.dp.toPx())
            val h = (bottom - top).coerceAtLeast(10.dp.toPx())
            drawRoundRect(
                color = HighlighterFill,
                topLeft = Offset(left, top),
                size = Size(w, h),
                cornerRadius = radius,
            )
            drawRoundRect(
                color = HighlighterBorder,
                topLeft = Offset(left, top + h - 1.5.dp.toPx()),
                size = Size(w, 1.5.dp.toPx()),
                cornerRadius = radius,
            )
        }
    }
}

/** Floating capsule mounted above the chat composer showing queued stylus highlights. */
@Composable
fun StylusQuoteBasketBar(
    items: List<StylusQuoteItem>,
    onUndo: () -> Unit,
    onRemove: (Long) -> Unit,
    onClear: () -> Unit,
    onStageToComposer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    var expanded by remember { mutableStateOf(false) }

    AnimatedVisibility(
        visible = items.isNotEmpty(),
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        if (items.isEmpty()) return@AnimatedVisibility
        val latest = items.last()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 3.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF2B240D).copy(alpha = 0.92f))
                .border(1.dp, Color(0xAAFFD60A), RoundedCornerShape(14.dp))
                .animateContentSize()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "🖊️ 已划选 ${items.size} 处重点",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFFFE566),
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    StylusQuoteBasket.summarySnippet(latest, 18),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (expanded) Icons.collapse else Icons.expand,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = Color(0xFFFFE566),
                    modifier = Modifier.size(16.dp),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "直接按遥控口播或点发送自动合并",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.55f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                BasketPill("撤销", Color.White.copy(alpha = 0.9f), Color.White.copy(alpha = 0.14f)) {
                    haptics?.tick()
                    onUndo()
                }
                BasketPill("清空", Color(0xFFFF8A80), Color(0x33FF5252)) {
                    haptics?.tick()
                    expanded = false
                    onClear()
                }
                BasketPill("填入草稿", Color(0xFF1A1606), Color(0xFFFFD60A)) {
                    haptics?.click()
                    expanded = false
                    onStageToComposer()
                }
            }
            if (expanded) {
                HorizontalDivider(color = Color(0x44FFD60A))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items.forEachIndexed { idx, item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.08f))
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                StylusQuoteBasket.circledIndex(idx),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFFFFD60A),
                                fontWeight = FontWeight.Bold,
                            )
                            Column(Modifier.weight(1f)) {
                                if (!item.sourceLabel.isNullOrBlank()) {
                                    Text(
                                        item.sourceLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = p.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    StylusQuoteBasket.summarySnippet(item, 60),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.9f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                "✕",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        haptics?.tick()
                                        onRemove(item.id)
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BasketPill(
    label: String,
    textColor: Color,
    bg: Color,
    onClick: () -> Unit,
) {
    Text(
        label,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Medium,
        color = textColor,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    )
}
