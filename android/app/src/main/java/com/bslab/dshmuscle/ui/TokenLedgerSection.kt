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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.LedgerFormat
import com.bslab.dshmuscle.data.LedgerMetric
import com.bslab.dshmuscle.data.TokenLedgerSummary

data class TokenLedgerUiState(
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val installed: Boolean = true,
    val error: String? = null,
    val view: String = "month",
    val selectedMonth: String? = null,
    val summary: TokenLedgerSummary? = null,
)

/**
 * The Token ledger page. One column, thin lines, no cards. Time range and basis are chosen in the control row only;
 * refreshing stays with the button at the top right of the sheet.
 */
@Composable
fun TokenLedgerSection(
    ledger: TokenLedgerUiState,
    onSelectView: (String) -> Unit,
    onSelectMonth: (String) -> Unit,
    onRefresh: (forceRefresh: Boolean) -> Unit,
) {
    var metric by rememberSaveable { mutableStateOf(LedgerMetric.Total) }
    Column(Modifier.fillMaxWidth()) {
        val summary = ledger.summary
        when {
            !ledger.installed -> LedgerMessage(
                "没有检测到 Token 账本插件",
                "电脑端还没有启用 dsh-token-ledger-bslab。启用后，这里会显示各平台的用量、趋势和估值。",
                "重新检测",
            ) { onRefresh(true) }
            summary == null -> when {
                ledger.loading -> LedgerMessage("正在汇总账本", "第一次读取要扫描电脑上的日志，通常几秒内完成。", null) {}
                !ledger.error.isNullOrBlank() -> LedgerMessage("账本读取失败", ledger.error, "重试") { onRefresh(true) }
                else -> LedgerMessage("还没有账本数据", "向电脑拉取最新的汇总。", "拉取账本") { onRefresh(false) }
            }
            else -> LedgerContent(ledger, summary, metric, { metric = it }, onSelectView, onSelectMonth, onRefresh)
        }
    }
}

@Composable
private fun LedgerContent(
    ledger: TokenLedgerUiState,
    summary: TokenLedgerSummary,
    metric: LedgerMetric,
    onMetric: (LedgerMetric) -> Unit,
    onSelectView: (String) -> Unit,
    onSelectMonth: (String) -> Unit,
    onRefresh: (Boolean) -> Unit,
) {
    val p = LocalPalette.current
    if (!ledger.error.isNullOrBlank()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics(mergeDescendants = true) { contentDescription = "刷新失败，仍显示上次结果。${ledger.error}" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("刷新失败，仍显示上次的结果", style = MaterialTheme.typography.labelLarge, color = p.amber)
                Text(ledger.error, style = MaterialTheme.typography.bodySmall, color = p.muted, maxLines = 2)
            }
            TextAction("重试", { onRefresh(true) }, color = p.amber)
        }
    }
    LedgerControls(ledger, summary, metric, onMetric, onSelectView, onSelectMonth)
    // The page keeps the old figures while a new range is on its way, but dimmed so they are not mistaken for the new ones.
    val stale = ledger.loading && (summary.view != ledger.view || (ledger.view == "month" && summary.selectedMonth != ledger.selectedMonth))
    Column(Modifier.fillMaxWidth().alpha(if (stale) 0.45f else 1f)) {
        LedgerHero(summary, metric)
        if (summary.totals.selected.totalTokens <= 0L && summary.byModel.isEmpty()) {
            Text(
                if (summary.view == "all") "还没有任何记录" else "这个月没有记录",
                style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(bottom = 24.dp),
            )
        } else {
            LedgerChartBlock(summary, metric)
            LedgerChanges(summary)
            LedgerShares(summary, metric)
            LedgerModels(summary, metric)
            LedgerComposition(summary)
            LedgerValuation(summary, onSelectMonth) { onSelectView("all") }
            LedgerDimensions(summary, metric)
            LedgerActivity(summary)
            LedgerRecords(summary)
        }
        LedgerFooter(summary)
    }
}

@OptIn(ExperimentalLayoutApi::class)
/** Range (arrows and a month picker with "全部") and basis. The only place the time range is chosen. */
@Composable
private fun LedgerControls(
    ledger: TokenLedgerUiState,
    summary: TokenLedgerSummary,
    metric: LedgerMetric,
    onMetric: (LedgerMetric) -> Unit,
    onSelectView: (String) -> Unit,
    onSelectMonth: (String) -> Unit,
) {
    val p = LocalPalette.current
    val months = remember(summary.availableMonths) { summary.availableMonths.sorted() }
    val all = ledger.view == "all"
    val current = (ledger.selectedMonth ?: summary.selectedMonth)
    val idx = months.indexOf(current)
    var open by remember { mutableStateOf(false) }
    val label = if (all) "全部" else current?.let { LedgerFormat.monthFull(it) } ?: "选择月份"
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Step("‹", "上一个月", enabled = !all && idx > 0) { onSelectMonth(months[idx - 1]) }
        Box {
            Row(
                Modifier.heightIn(min = 48.dp).clip(Radius.small).clickable(role = Role.Button) { open = true }.padding(horizontal = 8.dp)
                    .semantics { contentDescription = "时间范围，当前$label，点按选择" },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (all || current == null) label else LedgerFormat.monthCompact(current), style = MaterialTheme.typography.titleSmall, color = p.text, maxLines = 1)
                Text(" ▾", style = MaterialTheme.typography.labelMedium, color = p.muted)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = p.card) {
                DropdownMenuItem(
                    text = { Text("全部", color = if (all) p.accent else p.text, fontWeight = if (all) FontWeight.SemiBold else FontWeight.Normal) },
                    onClick = { open = false; onSelectView("all") },
                )
                months.reversed().forEach { m ->
                    val on = !all && m == current
                    DropdownMenuItem(
                        text = { Text(LedgerFormat.monthFull(m), color = if (on) p.accent else p.text, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal) },
                        onClick = { open = false; onSelectMonth(m) },
                    )
                }
            }
        }
        Step("›", "下一个月", enabled = !all && idx in 0 until months.lastIndex) { onSelectMonth(months[idx + 1]) }
      }
        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            SegmentedBar(
                items = listOf(LedgerMetric.Total, LedgerMetric.Net),
                selected = metric,
                label = { if (it == LedgerMetric.Total) "总用量" else "净消耗" },
                onSelect = onMetric,
                modifier = Modifier.width(148.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)),
            )
        }
    }
}

@Composable
private fun Step(glyph: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        Modifier.size(width = 38.dp, height = 48.dp).clip(Radius.small).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, style = MaterialTheme.typography.headlineSmall, color = if (enabled) p.text2 else p.muted.copy(alpha = 0.35f))
    }
}

@Composable
private fun LedgerMessage(title: String, body: String?, action: String?, onAction: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LedgerHairline()
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = p.text)
        if (!body.isNullOrBlank()) Text(body, style = MaterialTheme.typography.bodyMedium, color = p.text2)
        if (action != null) TextAction(action, onAction)
    }
}
