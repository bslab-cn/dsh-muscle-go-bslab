package com.bslab.dshmuscle.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.HostTime
import com.bslab.dshmuscle.data.ParsedQuotaPool
import com.bslab.dshmuscle.data.QuotaPaceStatus
import com.bslab.dshmuscle.data.QuotaPacing
import com.bslab.dshmuscle.data.SubscriptionQuota
import com.bslab.dshmuscle.data.computeQuotaPacing
import com.bslab.dshmuscle.data.inferQuotaWindowMs
import com.bslab.dshmuscle.data.parsePluginQuotas

private enum class QuotaSheetTab(val label: String) {
    Live("实时额度"),
    Ledger("Token 账本"),
}

@Composable
fun QuotaUsageSheet(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val proj = state.chat?.projections
    val pools = remember(state.pluginQuotas, state.catalog) { parsePluginQuotas(state.pluginQuotas, state.catalog) }
    var showRaw by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(QuotaSheetTab.Live) }

    androidx.compose.runtime.LaunchedEffect(tab) {
        if (tab == QuotaSheetTab.Ledger && !state.tokenLedger.loaded && !state.tokenLedger.loading) {
            vm.refreshTokenLedger()
        }
    }

    Sheet(
        onDismiss = vm::closeQuotas,
        title = "额度与用量",
        headerAction = {
            IconBtn(
                Icons.refresh,
                if (tab == QuotaSheetTab.Ledger) "刷新 Token 账本" else "刷新额度",
                {
                    if (tab == QuotaSheetTab.Ledger) {
                        vm.refreshTokenLedger(forceRefresh = true)
                    } else {
                        vm.refreshQuotas()
                    }
                },
                tint = p.text2,
                iconSize = 18.dp,
            )
        },
    ) {
        val busy = if (tab == QuotaSheetTab.Ledger) state.tokenLedger.loading else state.quotasBusy
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = Color.Transparent)
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SegmentedBar(
                items = QuotaSheetTab.entries,
                selected = tab,
                label = { it.label },
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth(),
            )
            if (tab == QuotaSheetTab.Ledger) {
                TokenLedgerSection(
                    ledger = state.tokenLedger,
                    onSelectView = vm::selectTokenLedgerView,
                    onSelectMonth = vm::selectTokenLedgerMonth,
                    onRefresh = { force -> vm.refreshTokenLedger(forceRefresh = force) },
                )
            } else {
            if (proj != null) {
                Block("这个会话") {
                    proj.context?.let { ctx ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("上下文已用", style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f))
                            Text("${formatTokens(ctx.used)} / ${formatTokens(ctx.window)}", style = MaterialTheme.typography.bodySmall, color = p.muted)
                            Spacer(Modifier.width(10.dp))
                            Text("${(ctx.fraction * 100).toInt()}%", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = if (ctx.fraction > 0.8f) p.amber else p.text)
                        }
                        LinearProgressIndicator(
                            progress = { ctx.fraction },
                            color = if (ctx.fraction > 0.8f) p.amber else p.accent,
                            trackColor = lerp(p.line, p.muted, 0.12f),
                            gapSize = 0.dp,
                            drawStopIndicator = {},
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                        )
                    }
                    FactRow("输入", formatTokens(proj.inputTokens))
                    FactRow("输出", formatTokens(proj.outputTokens))
                    proj.cacheHitPercent?.let { FactRow("缓存命中", "$it%（${formatTokens(proj.cacheReadTokens)}）") }
                    SoftButton("压缩上下文，腾出空间", { vm.closeQuotas(); vm.compact() }, Modifier.fillMaxWidth(), height = 44.dp, icon = Icons.compress)
                }
            }
            state.subscriptionQuotas.forEach { SubscriptionBlock(it) }
            pools.forEach { PoolBlock(it) }
            if (state.subscriptionQuotas.isEmpty() && pools.isEmpty() && !state.quotasBusy) {
                Text("还没有读到额度，点右上角刷新试试。", style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp))
            }
            if (state.pluginQuotas.any { it.text.isNotBlank() }) {
                TextAction(if (showRaw) "收起原始数据" else "查看原始数据", { showRaw = !showRaw }, color = p.text2)
                AnimatedVisibility(showRaw) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.pluginQuotas.filter { it.text.isNotBlank() }.forEach { CodeBox(it.source, it.text) }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun Block(title: String, note: String? = null, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().clip(Radius.medium).background(if (p.isDark) p.ink else p.ink).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (!note.isNullOrBlank()) Text(note, style = MaterialTheme.typography.bodySmall, color = p.muted, maxLines = 1)
        }
        content()
    }
}

@Composable
private fun PoolBlock(pool: ParsedQuotaPool) {
    Block(pool.name, pool.resetHint?.let { HostTime.friendlyOrRaw(it) } ?: pool.group) {
        pool.metrics.forEach { m ->
            val pacing = computeQuotaPacing(m.remainPercent, m.resetHint ?: pool.resetHint, m.windowMs ?: inferQuotaWindowMs(m.label))
            QuotaBarRow(label = m.label, remainPercent = m.remainPercent, subtext = m.resetHint?.let { HostTime.friendlyOrRaw(it) }, pacing = pacing)
        }
    }
}

@Composable
private fun SubscriptionBlock(q: SubscriptionQuota) {
    Block(q.label, q.plan) {
        q.windows.forEach { w ->
            val remain = (100.0 - w.usedPercent).coerceIn(0.0, 100.0).toInt()
            QuotaBarRow(
                label = windowLabel(w.id),
                remainPercent = remain,
                subtext = w.resetAt?.let { "${HostTime.friendlyOrRaw(it)} 重置" },
                pacing = computeQuotaPacing(remain, w.resetAt, inferQuotaWindowMs(w.id)),
            )
        }
    }
}

@Composable
private fun QuotaBarRow(
    label: String,
    remainPercent: Int,
    subtext: String? = null,
    pacing: QuotaPacing? = null,
) {
    val p = LocalPalette.current
    val color = when (quotaLevel(remainPercent)) {
        QuotaLevel.Critical -> p.danger
        QuotaLevel.Low -> p.amber
        QuotaLevel.Normal -> p.accent
    }
    val paceColor = when {
        remainPercent <= 5 -> p.danger
        pacing?.status == QuotaPaceStatus.SURPLUS -> p.mint
        pacing?.status == QuotaPaceStatus.BURNING_FAST -> p.amber
        else -> p.muted
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f))
            if (!subtext.isNullOrBlank()) {
                Text(
                    subtext,
                    style = MaterialTheme.typography.labelMedium,
                    color = p.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                "$remainPercent%",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (color == p.accent) p.text else color,
            )
        }
        val fillFraction = (remainPercent / 100f).coerceIn(0f, 1f)
        val showRace = pacing?.showTimeMarker == true
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (showRace) 22.dp else 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val trackWidth = maxWidth
            val tickColor = p.text.copy(alpha = 0.35f)
            val trackColor = lerp(p.line, p.muted, 0.12f)
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (showRace) 22.dp else 10.dp),
            ) {
                val barHeight = 6.dp.toPx()
                val barTop = if (showRace) size.height - barHeight - 2.dp.toPx() else (size.height - barHeight) / 2f
                val corner = CornerRadius(barHeight / 2f, barHeight / 2f)
                // Track
                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(0f, barTop),
                    size = Size(size.width, barHeight),
                    cornerRadius = corner,
                )
                // Fill
                if (fillFraction > 0f) {
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(0f, barTop),
                        size = Size(size.width * fillFraction, barHeight),
                        cornerRadius = corner,
                    )
                }
                // Subtle tick under tortoise so exact time baseline remains crisp
                if (showRace && pacing != null) {
                    val x = (size.width * pacing.markerFraction).coerceIn(1.dp.toPx(), size.width - 1.dp.toPx())
                    val lineWidth = 1.5.dp.toPx()
                    drawRoundRect(
                        color = tickColor,
                        topLeft = Offset(x - lineWidth / 2f, barTop - 1.5.dp.toPx()),
                        size = Size(lineWidth, barHeight + 3.dp.toPx()),
                        cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                    )
                }
            }
            if (showRace && pacing != null) {
                val iconBox = 16.dp
                val maxOffset = (trackWidth - iconBox).coerceAtLeast(0.dp)
                val tortoiseX = (trackWidth * pacing.markerFraction - iconBox / 2).coerceIn(0.dp, maxOffset)
                val rabbitX = (trackWidth * fillFraction.coerceIn(0.02f, 0.98f) - iconBox / 2).coerceIn(0.dp, maxOffset)
                val neckAndNeck = kotlin.math.abs(fillFraction - pacing.markerFraction) < 0.06f
                Text(
                    text = "🐢",
                    fontSize = 13.fsp,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset(x = tortoiseX, y = 0.dp),
                )
                Text(
                    text = "🐇",
                    fontSize = 13.fsp,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset(x = rabbitX, y = if (neckAndNeck) (-2).dp else 0.dp),
                )
            }
        }
        if (showRace && pacing != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pacing.raceLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = paceColor,
                    modifier = Modifier.weight(1f),
                )
                if (!pacing.etaHint.isNullOrBlank()) {
                    Text(
                        pacing.etaHint,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (pacing.etaHint.startsWith("预计撑")) p.amber else p.muted,
                    )
                }
            }
        }
    }
}

private fun windowLabel(id: String): String = when (id.lowercase()) {
    "5h", "five_hour", "fivehour" -> "5 小时剩余"
    "7d", "weekly", "week" -> "周剩余"
    "daily", "day", "24h" -> "24 小时剩余"
    else -> id
}

private fun formatTokens(n: Long): String = when {
    n >= 1_000_000 -> String.format("%.2fM", n / 1_000_000.0)
    n >= 1_000 -> String.format("%.1fK", n / 1_000.0)
    else -> n.toString()
}
