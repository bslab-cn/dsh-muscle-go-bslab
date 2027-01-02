package com.bslab.dshmuscle.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.data.AmountKind
import com.bslab.dshmuscle.data.LedgerDerive
import com.bslab.dshmuscle.data.LedgerFormat
import com.bslab.dshmuscle.data.LedgerMetric
import com.bslab.dshmuscle.data.TokenLedgerModel
import com.bslab.dshmuscle.data.TokenLedgerSummary
import com.bslab.dshmuscle.data.text

// ---- 2. main figure ----------------------------------------------------------------------------

@Composable
internal fun LedgerHero(summary: TokenLedgerSummary, metric: LedgerMetric) {
    val p = LocalPalette.current
    val all = LedgerDerive.isAll(summary)
    val month = summary.selectedMonth
    val scope = when {
        all -> "全部记录"
        LedgerDerive.isCurrentMonth(summary) -> "本月"
        month != null -> LedgerFormat.monthFull(month)
        else -> "所选月份"
    }
    val amount = LedgerDerive.heroAmount(summary, metric)
    val stats = summary.totals.selected
    Column(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 18.dp)) {
        Text(scope + if (metric == LedgerMetric.Net) "净消耗" else "总用量", style = MaterialTheme.typography.labelLarge, color = p.text2)
        Spacer(Modifier.height(4.dp))
        SerifAmount(amount, 46.sp, Modifier.semantics { contentDescription = "$scope${if (metric == LedgerMetric.Net) "净消耗" else "总用量"} ${amount.text()}" })
        if (stats.archiveTotal > 0L) {
            Spacer(Modifier.height(2.dp))
            Text(
                if (metric == LedgerMetric.Total) "其中归档 ${LedgerFormat.tokens(stats.archiveTotal)}，日期为暂记"
                else if (amount.kind == AmountKind.Unknown) "只有归档，没有缓存明细，净消耗未知" else "不含归档，只是能确认的下限",
                style = MaterialTheme.typography.bodySmall, color = p.muted,
            )
        }
        val line = LedgerDerive.heroCompare(summary, metric)
        if (line != null) {
            Spacer(Modifier.height(10.dp))
            val head = (if (line.verified) "有明细部分" else "") + "较 " + LedgerFormat.monthShort(line.previousMonth) + (if (LedgerDerive.isCurrentMonth(summary)) "同期" else "")
            if (line.noBasis) {
                Text(LedgerFormat.monthShort(line.previousMonth) + (if (LedgerDerive.isCurrentMonth(summary)) "同期" else "") + "没有记录可比", style = MaterialTheme.typography.bodyMedium, color = p.text2)
            } else {
                Text(
                    "$head  ${LedgerFormat.signedPct(line.pct)}（${LedgerFormat.signedTokens(line.delta)}）",
                    style = MaterialTheme.typography.bodyMedium, color = p.text,
                )
            }
            if (line.note != null) Text(line.note, style = MaterialTheme.typography.bodySmall, color = p.muted)
        } else if (all && summary.totals.firstDate != null) {
            Spacer(Modifier.height(10.dp))
            Text("自 ${summary.totals.firstDate} 起，共 ${summary.totals.spanDays} 天", style = MaterialTheme.typography.bodyMedium, color = p.text2)
        }
        val today = LedgerDerive.todayLine(summary, metric)
        if (today != null) {
            Spacer(Modifier.height(6.dp))
            val tail = when {
                !today.hasComparison -> ""
                today.pct == null -> "，昨日同时段没有记录"
                else -> "，较昨日同时段 " + LedgerFormat.signedPct(today.pct)
            }
            Text("今日 ${today.amount.text()}$tail", style = MaterialTheme.typography.bodyMedium, color = p.text2)
        }
    }
}

// ---- 4. changes of the month -------------------------------------------------------------------

@Composable
internal fun LedgerChanges(summary: TokenLedgerSummary) {
    val p = LocalPalette.current
    val all = LedgerDerive.isAll(summary)
    val movers = LedgerDerive.movers(summary)
    val facts = LedgerDerive.monthFacts(summary)
    if (movers.isEmpty() && facts.isEmpty()) return
    LedgerBlock(if (all) "概况" else "这个月的变化") {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (movers.isNotEmpty()) {
                val c = summary.compare
                Text(
                    "模型变化，较 " + LedgerFormat.monthShort(c?.previousMonth ?: "") + (if (c?.archiveAffected == true) "（有明细部分）" else ""),
                    style = MaterialTheme.typography.bodySmall, color = p.muted,
                )
                movers.forEach { (name, delta) ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f), maxLines = 1)
                        Text(LedgerFormat.signedTokens(delta), style = MaterialTheme.typography.bodyMedium, color = p.text)
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            facts.forEach { f ->
                Row(Modifier.fillMaxWidth().heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(f.label, style = MaterialTheme.typography.bodyMedium, color = p.text2, modifier = Modifier.weight(1f))
                    Text(f.text, style = MaterialTheme.typography.bodyMedium, color = p.text)
                }
            }
        }
    }
}

// ---- 5. platforms and families ----------------------------------------------------------------

@Composable
internal fun LedgerShares(summary: TokenLedgerSummary, metric: LedgerMetric) {
    val p = LocalPalette.current
    var family by rememberSaveable { mutableStateOf(false) }
    val rows = remember(summary, metric, family) { LedgerDerive.shareRows(summary, family, metric) }
    if (rows.isEmpty()) return
    val hasPrev = rows.any { it.previous != null }
    LedgerBlock(
        title = if (family) "模型家族分布" else "平台分布",
        trailing = {
            Row {
                ToggleWord("平台", !family) { family = false }
                ToggleWord("模型家族", family) { family = true }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            rows.forEach { r ->
                val color = ledgerColor(r.id)
                val label = if (family) TokenLedgerModel.familyLabel(r.id) else TokenLedgerModel.platformLabel(r.id)
                Column(Modifier.semantics(mergeDescendants = true) { contentDescription = "$label 本期 ${r.current.text()}，占比 ${LedgerFormat.pct(r.share, 1)}" + (r.previous?.let { "，上期 ${it.text()}" } ?: "") }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LedgerDot(color)
                        Spacer(Modifier.width(10.dp))
                        Text(label, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f), maxLines = 1)
                        Text(r.current.text(), style = MaterialTheme.typography.bodyMedium, color = p.text)
                        Text(LedgerFormat.pct(r.share, 1), style = MaterialTheme.typography.bodySmall, color = p.text2, modifier = Modifier.width(56.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                    Spacer(Modifier.height(5.dp))
                    val hatch = if (metric == LedgerMetric.Total && r.current.value > 0L) r.share.toFloat() * (r.archiveTotal.toFloat() / r.current.value).coerceIn(0f, 1f) else 0f
                    LedgerBar(r.share.toFloat() - hatch, hatch, color)
                    if (hasPrev) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "上期 " + (r.previous?.takeIf { it.value > 0L || it.kind != com.bslab.dshmuscle.data.AmountKind.Known }?.text() ?: "没有记录"),
                            style = MaterialTheme.typography.bodySmall, color = p.muted,
                        )
                    }
                }
            }
            if (rows.any { it.archiveTotal > 0L } && metric == LedgerMetric.Total) {
                Text("斜纹：归档，日期为暂记", style = MaterialTheme.typography.bodySmall, color = p.muted)
            }
            if (hasPrev && summary.compare?.hours != null) {
                Text("上期按 " + LedgerDerive.windowNote(summary.compare!!) + "计", style = MaterialTheme.typography.bodySmall, color = p.muted)
            }
        }
    }
}

@Composable
internal fun ToggleWord(text: String, on: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        Modifier.heightIn(min = 40.dp).clip(Radius.small).clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 10.dp)
            .semantics { contentDescription = text + if (on) "，已选中" else "" },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (on) p.text else p.muted, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
    }
}

// ---- 6. models ---------------------------------------------------------------------------------

@Composable
internal fun LedgerModels(summary: TokenLedgerSummary, metric: LedgerMetric) {
    val p = LocalPalette.current
    var more by rememberSaveable { mutableStateOf(false) }
    val ranked = remember(summary, metric) {
        summary.byModel.filter { it.totalTokens > 0L }.sortedByDescending { if (metric == LedgerMetric.Net) it.netTokens else it.totalTokens }
    }
    if (ranked.isEmpty()) return
    val shown = if (more) ranked else ranked.take(6)
    fun v(m: com.bslab.dshmuscle.data.TokenModelRow) = if (metric == LedgerMetric.Net) m.netTokens else m.totalTokens
    val top = v(ranked.first()).coerceAtLeast(1L).toFloat()
    LedgerBlock("模型排行") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            shown.forEach { m ->
                val amount = com.bslab.dshmuscle.data.ledgerAmount(m.totalTokens, m.netTokens, m.archiveTotal, metric)
                val color = ledgerColor(m.platform)
                val solid = if (metric == LedgerMetric.Net) m.netTokens / top else m.verifiedTokens / top
                val hatch = if (metric == LedgerMetric.Total) m.archiveTotal / top else 0f
                val sub = buildList {
                    add(TokenLedgerModel.platformLabel(m.platform))
                    LedgerDerive.modelValueText(m)?.let { add(if (it == "未定价") it else "估值 $it") }
                    if (m.archiveTotal > 0L && m.totalTokens > 0L) add("归档 " + LedgerFormat.pct(m.archiveTotal.toDouble() / m.totalTokens))
                }.joinToString(" · ")
                Column(Modifier.semantics(mergeDescendants = true) { contentDescription = "${m.displayName}，${amount.text()}，$sub" }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(m.displayName, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Spacer(Modifier.width(8.dp))
                        Text(amount.text(), style = MaterialTheme.typography.bodyMedium, color = p.text)
                    }
                    Spacer(Modifier.height(4.dp))
                    LedgerBar(solid, hatch, color, height = 3.dp)
                    Spacer(Modifier.height(3.dp))
                    Text(sub, style = MaterialTheme.typography.bodySmall, color = p.muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            if (ranked.size > 6) {
                Box(Modifier.heightIn(min = 44.dp).fillMaxWidth().clickable(role = Role.Button) { more = !more }, contentAlignment = Alignment.CenterStart) {
                    Text(if (more) "收起" else "展开全部 ${ranked.size} 个", style = MaterialTheme.typography.labelLarge, color = p.accent)
                }
            }
        }
    }
}

// ---- 7. composition ---------------------------------------------------------------------------

@Composable
internal fun LedgerComposition(summary: TokenLedgerSummary) {
    val p = LocalPalette.current
    val parts = remember(summary) { LedgerDerive.composition(summary) }
    if (parts.isEmpty()) return
    val reasoning = LedgerDerive.reasoningTokens(summary)
    val total = parts.sumOf { it.value }.toFloat()
    val dark = p.isDark
    fun colorOf(id: String): Color = when (id) {
        "uncached" -> p.text
        "read" -> p.accent
        "write" -> androidx.compose.ui.graphics.lerp(p.accent, p.card, 0.5f)
        "output" -> if (dark) Color(0xFFD1B27A) else Color(0xFFB0894A)
        else -> p.muted
    }
    LedgerBlock("用量构成") {
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(10.dp).clip(Radius.small)) {
            var x = 0f
            parts.forEach { seg ->
                val w = size.width * (seg.value / total)
                if (w <= 0f) return@forEach
                if (seg.id == "archive") drawHatch(androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Size(w, size.height), p.muted, gap = 4f, stroke = 1.2f)
                else drawRect(colorOf(seg.id), androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Size(w, size.height))
                x += w
            }
        }
        Spacer(Modifier.height(10.dp))
        parts.filter { it.value > 0L }.forEach { seg ->
            Column {
                Row(Modifier.fillMaxWidth().heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically) {
                    LedgerDot(colorOf(seg.id))
                    Spacer(Modifier.width(10.dp))
                    Text(seg.label, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f))
                    Text(LedgerFormat.tokens(seg.value), style = MaterialTheme.typography.bodyMedium, color = p.text)
                    Text(LedgerFormat.pct(seg.value.toDouble() / total, 1), style = MaterialTheme.typography.bodySmall, color = p.text2, modifier = Modifier.width(56.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                }
                if (seg.id == "output" && reasoning > 0L) {
                    Text("其中推理 " + LedgerFormat.tokens(reasoning), style = MaterialTheme.typography.bodySmall, color = p.muted, modifier = Modifier.padding(start = 18.dp, bottom = 4.dp))
                }
            }
        }
    }
}

// ---- 8. valuation -----------------------------------------------------------------------------

@Composable
internal fun LedgerValuation(summary: TokenLedgerSummary, onSelectMonth: (String) -> Unit, onSelectAll: () -> Unit) {
    val p = LocalPalette.current
    val v = remember(summary) { LedgerDerive.valuation(summary) } ?: return
    val all = LedgerDerive.isAll(summary)
    val scope = if (all) "全部累计" else summary.selectedMonth?.let { LedgerFormat.monthFull(it) } ?: "所选月份"
    val main = LedgerDerive.valueText(v.totalUsd, v.unpricedTokens)
    LedgerBlock("估值") {
        Text(scope, style = MaterialTheme.typography.bodySmall, color = p.muted)
        Text(
            main,
            style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Serif, fontSize = 36.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
            color = p.text,
            modifier = Modifier.semantics { contentDescription = "${scope}估值 $main" },
        )
        if (v.archiveUsd > 0.0) {
            Text(
                if (v.detailUsd > 0.0) "其中有明细 ${LedgerFormat.usd(v.detailUsd)}，归档推算 ${LedgerFormat.usd(v.archiveUsd)}" else "全部来自归档推算，这段时间没有留下用量明细",
                style = MaterialTheme.typography.bodySmall, color = p.text2,
            )
        }
        if (!all && v.allTimeUsd > 0.0) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onSelectAll)
                    .semantics(mergeDescendants = true) { contentDescription = "全部累计估值 ${LedgerFormat.usd(v.allTimeUsd)}，点按查看" },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("全部累计", style = MaterialTheme.typography.bodyMedium, color = p.text2, modifier = Modifier.weight(1f))
                Text(LedgerFormat.usd(v.allTimeUsd), style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal), color = p.text)
            }
        } else Spacer(Modifier.height(8.dp))
        if (v.multiple != null) {
            Text("约为参考月费的 ${LedgerFormat.multiple(v.multiple)}", style = MaterialTheme.typography.bodyMedium, color = p.text)
            v.detailMultiple?.let { Text("只算有明细 ${LedgerFormat.multiple(it)}", style = MaterialTheme.typography.bodySmall, color = p.muted) }
            if (v.feeUsd > 0.0) Text("参考月费合计 ${LedgerFormat.usd(v.feeUsd)}，手机上看不到电脑里录入的实付", style = MaterialTheme.typography.bodySmall, color = p.muted)
        }
        if (v.unpricedTokens > 0L) {
            Text("${LedgerFormat.tokens(v.unpricedTokens)} 未定价，未计入", style = MaterialTheme.typography.bodySmall, color = p.text2, modifier = Modifier.padding(top = 2.dp))
        }
        if (v.rows.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            v.rows.filter { it.used }.forEach { r ->
                val value = LedgerDerive.valueText(r.totalUsd, summary.byPlatform[r.id]?.unpricedTokens ?: 0L)
                val sub = buildList {
                    add(if (r.feeUsd > 0.0) "参考月费 " + LedgerFormat.usd(r.feeUsd) + (if (all) "（累计）" else "") else "未设月费")
                    if (r.archiveUsd > 0.0) add("含推算 " + LedgerFormat.usd(r.archiveUsd))
                    r.multiple?.let { add(LedgerFormat.multiple(it)) }
                }.joinToString(" · ")
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics(mergeDescendants = true) { contentDescription = "${TokenLedgerModel.platformLabel(r.id)} $value，$sub" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LedgerDot(ledgerColor(r.id))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(TokenLedgerModel.platformLabel(r.id), style = MaterialTheme.typography.bodyMedium, color = p.text)
                        Text(sub, style = MaterialTheme.typography.bodySmall, color = p.muted)
                    }
                    Text(value, style = MaterialTheme.typography.bodyMedium, color = p.text)
                }
            }
        }
        if (v.months.size > 1) {
            Spacer(Modifier.height(16.dp))
            Text("逐月估值", style = MaterialTheme.typography.labelLarge, color = p.text2)
            Spacer(Modifier.height(4.dp))
            v.months.forEach { m ->
                val on = !all && m.month == summary.selectedMonth
                val value = LedgerDerive.valueText(m.totalUsd, m.unpricedTokens)
                val sub = when {
                    m.archiveUsd > 0.0 && m.detailUsd > 0.0 -> "有明细 ${LedgerFormat.usd(m.detailUsd)} · 推算 ${LedgerFormat.usd(m.archiveUsd)}"
                    m.archiveUsd > 0.0 -> "归档推算"
                    m.detailUsd > 0.0 -> "有明细"
                    else -> null
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 46.dp).clickable(role = Role.Button) { onSelectMonth(m.month) }
                        .semantics(mergeDescendants = true) { contentDescription = "${LedgerFormat.monthFull(m.month)}估值 $value" + (sub?.let { "，$it" } ?: "") + if (on) "，当前月份" else "" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(LedgerFormat.monthFull(m.month), style = MaterialTheme.typography.bodyMedium, color = if (on) p.accent else p.text, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                        if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = p.muted)
                    }
                    Text(value, style = MaterialTheme.typography.bodyMedium, color = p.text, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("按各家公开价估算，不是实际账单。归档只有总数，金额按同一模型的明细构成推算。", style = MaterialTheme.typography.bodySmall, color = p.muted)
    }
}
