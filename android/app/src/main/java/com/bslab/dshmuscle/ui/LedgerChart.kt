package com.bslab.dshmuscle.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.data.ChartMode
import com.bslab.dshmuscle.data.LedgerDerive
import com.bslab.dshmuscle.data.LedgerFormat
import com.bslab.dshmuscle.data.LedgerMetric
import com.bslab.dshmuscle.data.TokenLedgerModel
import com.bslab.dshmuscle.data.TokenLedgerSummary
import com.bslab.dshmuscle.data.text
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Stacked thin bars, one per day (or per month in the all-time view). Tap a bar for its numbers, tap again to clear. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LedgerChartBlock(summary: TokenLedgerSummary, metric: LedgerMetric) {
    val p = LocalPalette.current
    val chart = remember(summary, metric) { LedgerDerive.chart(summary, metric) }
    var selected by remember(summary, metric) { mutableStateOf<String?>(null) }
    val measurer = rememberTextMeasurer()
    val dark = p.isDark
    val platformIds = remember(summary) { LedgerDerive.platformIds(summary) }
    val title = when (chart.mode) {
        ChartMode.Monthly -> "逐月用量"
        ChartMode.Recent30 -> "近 30 天用量"
        ChartMode.Daily -> "逐日用量"
    }

    LedgerBlock(title) {
        if (chart.bars.isEmpty() || chart.max <= 0L) {
            Text(
                if (metric == LedgerMetric.Net) "这段时间没有可确认的净消耗" else "这段时间没有用量",
                style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(vertical = 24.dp),
            )
            return@LedgerBlock
        }
        val summaryText = buildString {
            append(title).append("，共 ").append(chart.bars.size).append(" 根柱，最高 ").append(LedgerFormat.tokens(chart.max))
            append("。点按柱子查看当天各平台用量。")
        }
        val axisStyle = TextStyle(fontSize = 10.sp, color = p.muted)
        val labelStyle = TextStyle(fontSize = 10.sp, color = p.muted)
        val tickMax = chart.ticks.last().coerceAtLeast(1L)
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(176.dp)
                .semantics { contentDescription = summaryText }
                .pointerInput(chart) {
                    detectTapGestures { pos ->
                        val gutter = 40.dp.toPx()
                        val n = chart.bars.size
                        val slot = (size.width - gutter) / n
                        val idx = ((pos.x - gutter) / slot).toInt()
                        if (pos.x >= gutter && idx in 0 until n) {
                            val key = chart.bars[idx].entry.key
                            selected = if (selected == key) null else key
                        }
                    }
                },
        ) {
            val gutter = 40.dp.toPx()
            val bottomPad = 20.dp.toPx()
            val topPad = 10.dp.toPx()
            val plotH = size.height - bottomPad - topPad
            val plotW = size.width - gutter
            val n = chart.bars.size
            val slot = plotW / n
            val barW = (slot * 0.6f).coerceAtMost(14.dp.toPx()).coerceAtLeast(2.dp.toPx())
            fun yOf(v: Long) = topPad + plotH * (1f - v.toFloat() / tickMax)

            // grid and integer axis
            chart.ticks.forEach { t ->
                val y = yOf(t)
                drawLine(p.stroke, Offset(gutter, y), Offset(size.width, y), strokeWidth = 1f)
                val lbl = measurer.measure(LedgerFormat.axis(t), axisStyle)
                drawText(lbl, topLeft = Offset(gutter - 6.dp.toPx() - lbl.size.width, y - lbl.size.height / 2f))
            }

            // x labels
            val labelW = (if (chart.mode == ChartMode.Monthly) 34.dp else 20.dp).toPx()
            val stride = ceil(labelW / slot).toInt().coerceAtLeast(1)

            chart.bars.forEachIndexed { i, bar ->
                val x0 = gutter + slot * i
                val cx = x0 + slot / 2f
                val isSel = selected == bar.entry.key
                if (isSel) drawRect(p.tint, Offset(x0, topPad), Size(slot, plotH))
                if (bar.monthStart) {
                    drawLine(
                        p.muted, Offset(x0, topPad), Offset(x0, topPad + plotH), strokeWidth = 1f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)),
                    )
                }
                // stack: verified parts by platform first, then the archive parts hatched
                var acc = 0L
                val ids = TokenLedgerModel.orderedIds(platformIds, bar.entry.byPlatform.keys)
                val solid = ids.map { id ->
                    val sl = bar.entry.byPlatform[id]
                    id to when {
                        sl == null -> 0L
                        metric == LedgerMetric.Net -> sl.netTokens
                        else -> sl.verifiedTokens
                    }
                }
                for ((id, v) in solid) {
                    if (v <= 0L) continue
                    val top = yOf(acc + v)
                    val bot = yOf(acc)
                    drawRect(LedgerColors.of(id, dark), Offset(cx - barW / 2, top), Size(barW, (bot - top).coerceAtLeast(1f)))
                    acc += v
                }
                if (metric == LedgerMetric.Total) {
                    for (id in ids) {
                        val a = bar.entry.byPlatform[id]?.archiveTotal ?: 0L
                        if (a <= 0L) continue
                        val top = yOf(acc + a)
                        val bot = yOf(acc)
                        drawHatch(Offset(cx - barW / 2, top), Size(barW, (bot - top).coerceAtLeast(2f)), LedgerColors.of(id, dark), gap = 4f, stroke = 1.1f)
                        acc += a
                    }
                }
                // platforms not present in the per-platform map still count toward the bar
                val rest = bar.value - acc
                if (rest > 0L) {
                    val top = yOf(acc + rest)
                    val bot = yOf(acc)
                    drawRect(LedgerColors.of("other", dark), Offset(cx - barW / 2, top), Size(barW, (bot - top).coerceAtLeast(1f)))
                }
                if (bar.isPeak) {
                    val ty = (yOf(bar.value) - 3.dp.toPx()).coerceAtLeast(1f)
                    val tri = Path().apply {
                        moveTo(cx - 3.5.dp.toPx(), ty - 5.dp.toPx())
                        lineTo(cx + 3.5.dp.toPx(), ty - 5.dp.toPx())
                        lineTo(cx, ty)
                        close()
                    }
                    drawPath(tri, p.text2)
                }
                val nearBoundary = !bar.monthStart && chart.bars.indices.any { j -> chart.bars[j].monthStart && kotlin.math.abs(j - i) < stride }
                if ((i % stride == 0 && !nearBoundary) || bar.monthStart) {
                    val text = if (bar.monthStart && chart.mode == ChartMode.Recent30) LedgerFormat.monthShort(bar.entry.key.take(7)).replace(" ", "") else bar.label
                    val lbl = measurer.measure(text, labelStyle)
                    val lx = (cx - lbl.size.width / 2f).coerceIn(gutter - 4.dp.toPx(), size.width - lbl.size.width)
                    drawText(lbl, topLeft = Offset(lx, topPad + plotH + 4.dp.toPx()))
                }
            }
        }

        val sel = chart.bars.firstOrNull { it.entry.key == selected }
        if (sel != null) {
            val lines = LedgerDerive.barBreakdown(summary, sel.entry, metric)
            val whole = com.bslab.dshmuscle.data.ledgerAmount(sel.entry.totalTokens, sel.entry.netTokens, sel.entry.archiveTotal, metric)
            val name = if (chart.mode == ChartMode.Monthly) LedgerFormat.monthFull(sel.entry.key) else LedgerFormat.dayText(sel.entry.key)
            Column(
                Modifier.fillMaxWidth().padding(top = 10.dp).semantics { contentDescription = "$name，合计 ${whole.text()}" },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = MaterialTheme.typography.labelLarge, color = p.text, modifier = Modifier.weight(1f))
                    Text(whole.text(), style = MaterialTheme.typography.labelLarge, color = p.text)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    lines.forEach { (id, amount, arch) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LedgerDot(ledgerColor(id))
                            androidx.compose.foundation.layout.Spacer(Modifier.padding(start = 6.dp))
                            Text(
                                TokenLedgerModel.platformLabel(id) + " " + amount.text() + if (arch > 0L && metric == LedgerMetric.Total) "（含归档 ${LedgerFormat.tokens(arch)}）" else "",
                                style = MaterialTheme.typography.bodySmall, color = p.text2,
                            )
                        }
                    }
                }
                if (sel.entry.archiveTotal > 0L) Text("归档部分只有暂记日期，不代表当天真实用量", style = MaterialTheme.typography.bodySmall, color = p.muted)
            }
        }

        // legend
        FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            platformIds.filter { id -> chart.bars.any { (it.entry.byPlatform[id]?.totalTokens ?: 0L) > 0L } }.forEach { id ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LedgerDot(ledgerColor(id))
                    androidx.compose.foundation.layout.Spacer(Modifier.padding(start = 5.dp))
                    Text(TokenLedgerModel.platformLabel(id), style = MaterialTheme.typography.bodySmall, color = p.text2)
                }
            }
            if (chart.bars.any { it.entry.archiveTotal > 0L } && metric == LedgerMetric.Total) {
                Text("斜纹：归档，日期为暂记", style = MaterialTheme.typography.bodySmall, color = p.muted)
            }
            if (chart.bars.any { it.isPeak }) Text("▾ 有明细的最高一天", style = MaterialTheme.typography.bodySmall, color = p.muted)
        }
    }
}
