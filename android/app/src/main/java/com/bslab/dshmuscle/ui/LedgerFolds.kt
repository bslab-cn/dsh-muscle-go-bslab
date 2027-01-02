package com.bslab.dshmuscle.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.DimLine
import com.bslab.dshmuscle.data.LedgerDerive
import com.bslab.dshmuscle.data.LedgerFormat
import com.bslab.dshmuscle.data.LedgerMetric
import com.bslab.dshmuscle.data.TokenLedgerSummary
import com.bslab.dshmuscle.data.text
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
private fun DimList(title: String, lines: List<DimLine>) {
    val p = LocalPalette.current
    Text(title, style = MaterialTheme.typography.bodySmall, color = p.muted, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
    lines.forEach { l ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 30.dp).semantics(mergeDescendants = true) { contentDescription = "${l.label} ${l.amount.text()}，占 ${LedgerFormat.pct(l.share)}" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(l.label, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f))
            Text(l.amount.text(), style = MaterialTheme.typography.bodyMedium, color = p.text)
            Text(LedgerFormat.pct(l.share), style = MaterialTheme.typography.bodySmall, color = p.text2, modifier = Modifier.width(48.dp), textAlign = TextAlign.End)
        }
    }
}

/** 9. Thinking levels and session types, closed by default. */
@Composable
internal fun LedgerDimensions(summary: TokenLedgerSummary, metric: LedgerMetric) {
    val effort = remember(summary, metric) { LedgerDerive.dimLines(summary, origin = false, metric = metric) }
    val origin = remember(summary, metric) { LedgerDerive.dimLines(summary, origin = true, metric = metric) }
    if (effort.isEmpty() && origin.isEmpty()) return
    LedgerFold("思考档位与会话类型") {
        Column {
            if (effort.isNotEmpty()) DimList("思考档位", effort)
            if (origin.isNotEmpty()) DimList("会话类型", origin)
        }
    }
}

/** 10. When and how steadily it is used. Only the part with a breakdown. */
@Composable
internal fun LedgerActivity(summary: TokenLedgerSummary) {
    val p = LocalPalette.current
    val periods = remember(summary) { LedgerDerive.periods(summary) }
    val peak = LedgerDerive.peakDay(summary)
    val h = summary.heatmap
    if (periods.isEmpty() && h.activeDays <= 0 && peak == null) return
    LedgerFold("活跃") {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (periods.isNotEmpty()) {
                Text("各时段用量（有明细部分）", style = MaterialTheme.typography.bodySmall, color = p.muted, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
                periods.forEach { r ->
                    Column(Modifier.padding(bottom = 6.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(r.label, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f))
                            Text(LedgerFormat.tokens(r.tokens), style = MaterialTheme.typography.bodyMedium, color = p.text)
                            Text(LedgerFormat.pct(r.share), style = MaterialTheme.typography.bodySmall, color = p.text2, modifier = Modifier.width(48.dp), textAlign = TextAlign.End)
                        }
                        Spacer(Modifier.height(4.dp))
                        LedgerBar(r.share.toFloat(), 0f, p.text2, height = 3.dp)
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            listOfNotNull(
                if (h.currentStreak > 0 || h.longestStreak > 0) "连续使用" to "${h.currentStreak} 天（最长 ${h.longestStreak} 天）" else null,
                if (h.activeDays > 0) "累计活跃天数" to "${h.activeDays} 天" else null,
                peak?.let { "最高单日（不含归档）" to LedgerFormat.dayText(it.date) + "　" + LedgerFormat.tokens(it.totalTokens) },
            ).forEach { (k, v) ->
                Row(Modifier.fillMaxWidth().heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(k, style = MaterialTheme.typography.bodyMedium, color = p.text2, modifier = Modifier.weight(1f))
                    Text(v, style = MaterialTheme.typography.bodyMedium, color = p.text)
                }
            }
        }
    }
}

/** 11. Two conversions and a plain list of records reached. */
@Composable
internal fun LedgerRecords(summary: TokenLedgerSummary) {
    val p = LocalPalette.current
    val conv = remember(summary) { LedgerDerive.conversions(summary) }
    val records = remember(summary) { LedgerDerive.records(summary) }
    if (conv.isEmpty() && records.isEmpty()) return
    LedgerFold("换算与年度记录") {
        Column {
            if (conv.isNotEmpty()) {
                Text("换算", style = MaterialTheme.typography.bodySmall, color = p.muted, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
                conv.forEach { f ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(f.label, style = MaterialTheme.typography.bodyMedium, color = p.text2, modifier = Modifier.weight(1f))
                        Text(f.text, style = MaterialTheme.typography.bodyMedium, color = p.text)
                    }
                }
            }
            if (records.isNotEmpty()) {
                Text("已达到的记录", style = MaterialTheme.typography.bodySmall, color = p.muted, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
                records.forEach { r ->
                    Text(r, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.heightIn(min = 30.dp).padding(top = 4.dp))
                }
            }
        }
    }
}

private val stampFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("M 月 d 日 HH:mm")

internal fun ledgerStamp(iso: String?): String? = runCatching {
    stampFormat.format(Instant.parse(iso).atZone(ZoneId.systemDefault()))
}.getOrNull()

/** 12. Where the numbers come from and when they were made. */
@Composable
internal fun LedgerFooter(summary: TokenLedgerSummary) {
    val p = LocalPalette.current
    LedgerHairline()
    Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "数据来自电脑端 Token 账本插件，汇总本机 Codex、反重力、独立 Claude 与 DSH 直连的日志。估值按公开牌价，不是实际账单。",
            style = MaterialTheme.typography.bodySmall, color = p.muted,
        )
        Text("归档是旧日志清理后留下的总账，只有总数，没有缓存明细，日期按线程更新时间暂记。", style = MaterialTheme.typography.bodySmall, color = p.muted)
        ledgerStamp(summary.generatedAt)?.let { Text("更新于 $it", style = MaterialTheme.typography.bodySmall, color = p.muted) }
    }
}
