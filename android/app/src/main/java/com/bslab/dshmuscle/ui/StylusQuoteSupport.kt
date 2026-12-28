package com.bslab.dshmuscle.ui

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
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

/** Passages marked with the pen, waiting above the input box; they go along with the next message. */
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

    AnimatedVisibility(visible = items.isNotEmpty(), enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        if (items.isEmpty()) return@AnimatedVisibility
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(bottom = 8.dp)
                .panel(RoundedCornerShape(20.dp), p.cardHigh)
                .animateContentSize(),
        ) {
            Row(
                Modifier.fillMaxWidth().clickable { haptics?.tick(); expanded = !expanded }.heightIn(min = 50.dp).padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.highlight, null, tint = p.amber, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text("划了 ${items.size} 处，发送时会带上", style = MaterialTheme.typography.titleSmall, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!expanded) {
                        Text(StylusQuoteBasket.summarySnippet(items.last(), 24), style = MaterialTheme.typography.labelMedium, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                TextAction("放进输入框", { expanded = false; onStageToComposer() })
                Icon(if (expanded) Icons.collapse else Icons.expand, if (expanded) "收起" else "展开", tint = p.muted, modifier = Modifier.padding(end = 10.dp).size(16.dp))
            }
            if (expanded) {
                Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                    items.forEachIndexed { idx, item ->
                        Hairline(start = 14.dp)
                        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${idx + 1}", style = MaterialTheme.typography.labelLarge, color = p.amber, modifier = Modifier.width(22.dp))
                            Column(Modifier.weight(1f)) {
                                Text(StylusQuoteBasket.summarySnippet(item, 60), style = MaterialTheme.typography.bodySmall, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (!item.sourceLabel.isNullOrBlank()) {
                                    Text(item.sourceLabel, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            IconBtn(Icons.close, "去掉第 ${idx + 1} 处", { onRemove(item.id) }, tint = p.muted, size = 38.dp, iconSize = 15.dp)
                        }
                    }
                }
                Hairline()
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)) {
                    TextAction("撤销上一处", onUndo, color = p.text2)
                    Spacer(Modifier.weight(1f))
                    TextAction("全部去掉", { expanded = false; onClear() }, color = p.danger)
                }
            }
        }
    }
}
