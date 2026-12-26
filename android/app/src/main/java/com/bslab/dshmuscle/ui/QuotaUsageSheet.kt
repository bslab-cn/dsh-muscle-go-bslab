@file:OptIn(ExperimentalMaterial3Api::class)

package com.bslab.dshmuscle.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.ParsedQuotaPool
import com.bslab.dshmuscle.data.QuotaPaceStatus
import com.bslab.dshmuscle.data.QuotaPacing
import com.bslab.dshmuscle.data.SubscriptionQuota
import com.bslab.dshmuscle.data.computeQuotaPacing
import com.bslab.dshmuscle.data.inferQuotaWindowMs
import com.bslab.dshmuscle.data.parsePluginQuotas

@Composable
fun QuotaUsageSheet(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val proj = state.chat?.projections
    val parsedPools = remember(state.pluginQuotas, state.catalog) { parsePluginQuotas(state.pluginQuotas, state.catalog) }
    var showRaw by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = vm::closeQuotas,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = LocalWindowLayout.current.sheetMaxWidthDp?.dp ?: BottomSheetDefaults.SheetMaxWidth,
        containerColor = p.card,
        contentColor = p.text,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.76f)
                .navigationBarsPadding(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.model, null, tint = p.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("模型额度与用量", style = MaterialTheme.typography.titleMedium, color = p.text, modifier = Modifier.weight(1f))
                IconButton(onClick = { vm.refreshQuotas() }) {
                    Icon(Icons.refresh, "刷新", tint = p.muted, modifier = Modifier.size(18.dp))
                }
            }

            if (state.quotasBusy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = p.card)
            else HorizontalDivider(color = p.stroke)

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 1. Current session context & tokens
                if (proj != null) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.cardHigh)
                            .border(1.dp, p.stroke, RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("当前会话上下文", style = MaterialTheme.typography.titleMedium, color = p.text, modifier = Modifier.weight(1f))
                            Text(
                                "压缩",
                                style = MaterialTheme.typography.labelMedium,
                                color = p.accent,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(p.accent.copy(alpha = 0.14f))
                                    .clickable {
                                        vm.closeQuotas()
                                        vm.compact()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                        proj.context?.let { ctx ->
                            val pct = (ctx.fraction * 100).toInt()
                            val barColor = if (ctx.fraction > 0.8f) p.amber else p.accent
                            LinearProgressIndicator(
                                progress = { ctx.fraction },
                                color = barColor,
                                trackColor = p.stroke,
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            )
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${formatTokens(ctx.used)} / ${formatTokens(ctx.window)}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono),
                                    color = p.muted,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "$pct%",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono),
                                    color = barColor,
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text("输入 ${formatTokens(proj.inputTokens)}", style = MaterialTheme.typography.labelMedium, color = p.muted)
                            Text("输出 ${formatTokens(proj.outputTokens)}", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        }
                        proj.cacheHitPercent?.let { pct ->
                            val cacheColor = when {
                                pct >= 80 -> p.mint
                                pct >= 40 -> p.amber
                                else -> p.muted
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "缓存命中 $pct%",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono),
                                    color = cacheColor,
                                )
                                Text(
                                    "命中 ${formatTokens(proj.cacheReadTokens)}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono),
                                    color = p.muted,
                                )
                            }
                        }
                    }
                }

                // 2. Official subscription quotas (appAuth/usage)
                if (state.subscriptionQuotas.isNotEmpty()) {
                    Text("订阅额度", style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.padding(start = 2.dp, top = 2.dp))
                    state.subscriptionQuotas.forEach { q -> SubscriptionQuotaCard(q) }
                }

                // 3. Structured pool quotas parsed from /omni & /agy
                if (parsedPools.isNotEmpty()) {
                    Text("号池剩余额度", style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.padding(start = 2.dp, top = 2.dp))
                    parsedPools.forEach { pool -> PoolQuotaCard(pool) }
                }

                if (state.subscriptionQuotas.isEmpty() && parsedPools.isEmpty() && !state.quotasBusy) {
                    EmptyHint("暂未读取到额度数据", "点右上角刷新重试", Modifier.fillMaxWidth())
                }

                // 4. Optional collapsed raw details (hidden by default so the screen stays clean)
                if (state.pluginQuotas.isNotEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showRaw = !showRaw }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (showRaw) "收起原始诊断信息" else "查看原始诊断信息",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(if (showRaw) Icons.collapse else Icons.expand, null, tint = p.muted, modifier = Modifier.size(16.dp))
                    }
                    AnimatedVisibility(showRaw) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            state.pluginQuotas.forEach { report ->
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(p.code)
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(report.source, style = MaterialTheme.typography.labelMedium, color = p.accent)
                                    Text(report.text, style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono), color = p.muted)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PoolQuotaCard(pool: ParsedQuotaPool) {
    val p = LocalPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.cardHigh)
            .border(1.dp, p.stroke, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                pool.name,
                style = MaterialTheme.typography.titleMedium,
                color = p.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                pool.resetHint ?: pool.group,
                style = MaterialTheme.typography.labelMedium,
                color = p.muted,
                maxLines = 1,
            )
        }
        pool.metrics.forEach { m ->
            val effectiveReset = m.resetHint ?: pool.resetHint
            val pacing = computeQuotaPacing(m.remainPercent, effectiveReset, m.windowMs ?: inferQuotaWindowMs(m.label))
            QuotaBarRow(label = m.label, remainPercent = m.remainPercent, subtext = m.resetHint, pacing = pacing)
        }
    }
}

@Composable
private fun SubscriptionQuotaCard(q: SubscriptionQuota) {
    val p = LocalPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.cardHigh)
            .border(1.dp, p.stroke, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(q.label, style = MaterialTheme.typography.titleMedium, color = p.text, modifier = Modifier.weight(1f))
            q.plan?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = p.accent) }
        }
        q.windows.forEach { w ->
            val remain = (100.0 - w.usedPercent).coerceIn(0.0, 100.0).toInt()
            val pacing = computeQuotaPacing(remain, w.resetAt, inferQuotaWindowMs(w.id))
            QuotaBarRow(
                label = windowLabel(w.id),
                remainPercent = remain,
                subtext = w.resetAt?.take(16)?.replace('T', ' ')?.let { "重置 $it" },
                pacing = pacing,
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
    val color = when {
        remainPercent <= 15 -> p.danger
        remainPercent <= 35 -> p.amber
        else -> p.mint
    }
    val paceColor = when {
        remainPercent <= 5 -> p.danger
        pacing?.status == QuotaPaceStatus.SURPLUS -> p.mint
        pacing?.status == QuotaPaceStatus.BURNING_FAST -> p.amber
        else -> p.muted
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.weight(1f))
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
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono),
                color = color,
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
                    color = p.stroke,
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
                    fontSize = 12.sp,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset(x = tortoiseX, y = 0.dp),
                )
                Text(
                    text = "🐇",
                    fontSize = 12.sp,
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
                    style = MaterialTheme.typography.labelSmall,
                    color = paceColor,
                    modifier = Modifier.weight(1f),
                )
                if (!pacing.etaHint.isNullOrBlank()) {
                    Text(
                        pacing.etaHint,
                        style = MaterialTheme.typography.labelSmall,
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
