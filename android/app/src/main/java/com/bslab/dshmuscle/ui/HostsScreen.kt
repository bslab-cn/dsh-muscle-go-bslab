package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.Link
import com.bslab.dshmuscle.UiState
import uniffi.dsh_ffi.FfiHostSummary

@Composable
fun HostsScreen(
    state: UiState,
    onRefresh: () -> Unit,
    onPick: (FfiHostSummary) -> Unit,
    onSettings: () -> Unit,
    onCancelPairingPin: () -> Unit = {},
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val onlineCount = state.hosts.count { it.online }
    val totalCount = state.hosts.size
    val activeHostId = state.host?.deviceId
    val isLinkOnline = state.link == Link.Online
    val liveRunningCount = state.sessions.count { it.running }
    val livePendingCount = state.requests.size
    val totalRunningCount = state.hosts.sumOf { host ->
        if (!host.online) 0
        else if (host.deviceId == activeHostId && isLinkOnline) liveRunningCount
        else host.attentionDigest?.runningSessions?.toInt() ?: 0
    }
    val totalPendingCount = state.hosts.sumOf { host ->
        if (!host.online) 0
        else if (host.deviceId == activeHostId && isLinkOnline) livePendingCount
        else {
            val d = host.attentionDigest
            (d?.pendingApprovals?.toInt() ?: 0) + (d?.pendingQuestions?.toInt() ?: 0)
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(
            title = "多机总控",
            subtitle = listOfNotNull(state.account, state.server.removePrefix("https://")).joinToString(" · "),
        ) {
            BarIcon(Icons.refresh, "刷新", onRefresh)
            Box {
                BarIcon(Icons.settings, "设置", onSettings)
                if (state.availableUpdate != null) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 10.dp, end = 10.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(p.accent),
                    )
                }
            }
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = p.ink)
        else Spacer(Modifier.height(2.dp))

        if (state.hosts.isEmpty() && !state.busy) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyHint("还没有电脑", "在电脑端 DSH 装好远程插件并登录同一账号，再下拉刷新")
            }
            return
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .constrainMaxWidth(layout.contentMaxWidthDp)
                .fillMaxWidth(),
        ) {
            state.pairingExpectation?.let { pin ->
                item(key = "pairing-pin") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.accent.copy(alpha = 0.12f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "配对指纹校验已开启",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = p.text,
                            )
                            Text(
                                "首次信任只接受指纹为 ${pin.fingerprint} 的电脑，匹配后仍需你手动确认。",
                                style = MaterialTheme.typography.labelSmall,
                                color = p.muted,
                            )
                        }
                        TextButton(onClick = onCancelPairingPin) { Text("取消校验", color = p.muted) }
                    }
                }
            }
            item(key = "overview") {
                OverviewBar(
                    onlineCount = onlineCount,
                    totalCount = totalCount,
                    activeHostName = state.host?.name,
                    runningCount = totalRunningCount,
                    pendingApprovalCount = totalPendingCount,
                )
            }
            items(state.hosts, key = { it.deviceId }) { host ->
                val isActive = host.deviceId == activeHostId
                val isConnected = isActive && isLinkOnline
                val digest = host.attentionDigest
                HostCard(
                    host = host,
                    isActive = isActive,
                    isConnected = isConnected,
                    runningCount = when {
                        isConnected -> liveRunningCount
                        host.online -> digest?.runningSessions?.toInt() ?: 0
                        else -> 0
                    },
                    pendingApprovalCount = when {
                        isConnected -> livePendingCount
                        host.online -> digest?.pendingApprovals?.toInt() ?: 0
                        else -> 0
                    },
                    pendingQuestionCount = when {
                        isConnected -> 0
                        host.online -> digest?.pendingQuestions?.toInt() ?: 0
                        else -> 0
                    },
                    completedUnreadCount = when {
                        !host.online -> 0
                        else -> digest?.completedUnread?.toInt() ?: 0
                    },
                    clickable = host.online && !state.busy,
                    onClick = { onPick(host) },
                )
            }
        }
        }
    }
}

@Composable
private fun OverviewBar(
    onlineCount: Int,
    totalCount: Int,
    activeHostName: String?,
    runningCount: Int,
    pendingApprovalCount: Int,
) {
    val p = LocalPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(p.card)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OverviewStat(
            label = "在线主机",
            value = "$onlineCount/$totalCount",
            dotColor = if (onlineCount > 0) p.mint else p.muted,
            modifier = Modifier.weight(1f),
        )
        OverviewStat(
            label = "当前连接",
            value = activeHostName ?: "未连接",
            dotColor = if (activeHostName != null) p.accent else p.muted,
            modifier = Modifier.weight(1.3f),
        )
        OverviewStat(
            label = "待审批",
            value = "$pendingApprovalCount",
            dotColor = if (pendingApprovalCount > 0) p.danger else p.muted,
            highlight = pendingApprovalCount > 0,
            modifier = Modifier.weight(0.85f),
        )
        OverviewStat(
            label = "运行中",
            value = "$runningCount",
            dotColor = if (runningCount > 0) p.accent else p.muted,
            modifier = Modifier.weight(0.85f),
        )
    }
}

@Composable
private fun OverviewStat(
    label: String,
    value: String,
    dotColor: Color,
    highlight: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(dotColor)
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = p.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (highlight) p.danger else p.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HostCard(
    host: FfiHostSummary,
    isActive: Boolean,
    isConnected: Boolean,
    runningCount: Int,
    pendingApprovalCount: Int,
    pendingQuestionCount: Int = 0,
    completedUnreadCount: Int = 0,
    clickable: Boolean,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    Card(onClick = onClick.takeIf { clickable }) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                        .background(if (host.online) p.accent.copy(alpha = 0.16f) else p.cardHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.computer, null, tint = if (host.online) p.accent else p.muted)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(host.name, style = MaterialTheme.typography.titleMedium, color = p.text)
                    Text(
                        listOfNotNull(
                            platformName(host.platform),
                            host.harnessVersion?.let { "DSH $it" },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(if (host.online) p.mint else p.muted)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (host.online) "在线" else "离线",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (host.online) p.mint else p.muted,
                    )
                }
            }

            if (isActive || runningCount > 0 || pendingApprovalCount > 0 || pendingQuestionCount > 0 || completedUnreadCount > 0) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (isActive) {
                        StatusCapsule(
                            if (isConnected) "当前连接" else "上次连接",
                            p.accent,
                            p.accent.copy(alpha = 0.14f),
                        )
                    }
                    if (runningCount > 0) {
                        StatusCapsule("运行中 $runningCount", p.mint, p.mint.copy(alpha = 0.14f))
                    }
                    if (pendingApprovalCount > 0) {
                        StatusCapsule("待审批 $pendingApprovalCount", p.danger, p.danger.copy(alpha = 0.14f))
                    }
                    if (pendingQuestionCount > 0) {
                        StatusCapsule("待提问 $pendingQuestionCount", p.amber, p.amber.copy(alpha = 0.14f))
                    }
                    if (completedUnreadCount > 0) {
                        StatusCapsule("新完成 $completedUnreadCount", p.accent, p.accent.copy(alpha = 0.14f))
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCapsule(text: String, textColor: Color, bgColor: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = textColor,
        )
    }
}

private fun platformName(raw: String) = when (raw.lowercase()) {
    "darwin", "macos", "mac" -> "macOS"
    "win32", "windows" -> "Windows"
    "linux" -> "Linux"
    else -> raw
}

/** First contact (or a changed key): the person compares the fingerprint with the computer. */
@Composable
fun TrustDialog(host: FfiHostSummary, changed: Boolean, onTrust: () -> Unit, onCancel: () -> Unit) {
    val p = LocalPalette.current
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = p.card,
        icon = { Icon(if (changed) Icons.warning else Icons.lock, null, tint = if (changed) p.danger else p.accent) },
        title = { Text(if (changed) "电脑身份变了" else "确认这台电脑", color = p.text) },
        text = {
            Column {
                Text(
                    if (changed) "「${host.name}」的身份密钥和上次不同。只有在你重装过电脑端远程插件时才继续，否则可能有人冒充。"
                    else "首次连接「${host.name}」。请核对下面的指纹与电脑端远程插件显示的一致。",
                    color = p.muted,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    host.fingerprint.orEmpty(),
                    fontFamily = Mono,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 2.sp,
                    color = if (changed) p.danger else p.text,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.cardHigh).padding(14.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onTrust) { Text(if (changed) "我确认已重装，信任" else "一致，信任并连接", color = if (changed) p.danger else p.accent) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消", color = p.muted) } },
    )
}
