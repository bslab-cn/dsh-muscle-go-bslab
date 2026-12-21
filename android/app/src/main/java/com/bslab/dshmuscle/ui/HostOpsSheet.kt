@file:OptIn(ExperimentalMaterial3Api::class)

package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.HostDisplayAction

/**
 * Remote desktop DSH maintenance & display control sheet backed by `/dsh-host` RPC.
 */
@Composable
fun HostOpsSheet(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val snap = state.hostOps
    val busy = state.hostOpsBusy
    var confirmForceRestart by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = vm::closeHostOps,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = p.card,
        contentColor = p.text,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.84f)
                .navigationBarsPadding(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.computer, null, tint = p.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("电脑远程维护", style = MaterialTheme.typography.titleMedium, color = p.text)
                    Text(
                        snap?.hostName ?: state.host?.name ?: "电脑端 DSH",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                    )
                }
                IconButton(onClick = { haptics?.tick(); vm.refreshHostOps() }, enabled = !busy) {
                    Icon(Icons.refresh, "检查更新与刷新状态", tint = if (busy) p.stroke else p.muted, modifier = Modifier.size(18.dp))
                }
            }

            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = p.card)
            } else {
                HorizontalDivider(color = p.stroke)
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.hostOpsError?.let { err ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.danger.copy(alpha = 0.12f))
                            .border(1.dp, p.danger.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.warning, null, tint = p.danger, modifier = Modifier.size(16.dp))
                        Text(err, style = MaterialTheme.typography.bodySmall, color = p.text)
                    }
                }

                // 1. Host status & update card
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.cardHigh)
                        .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("运行与版本状态", style = MaterialTheme.typography.labelLarge, color = p.text, modifier = Modifier.weight(1f))
                        if (snap?.hasUpdate == true || snap?.pendingReadyToInstall == true) {
                            Text(
                                if (snap.pendingReadyToInstall) "新包已就绪" else "有新版本",
                                style = MaterialTheme.typography.labelSmall,
                                color = p.mint,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(p.mint.copy(alpha = 0.16f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }

                    if (snap == null) {
                        Text(
                            if (busy) "正在通过 /dsh-host status 读取电脑状态与更新…" else "点击右上角刷新按钮获取电脑状态",
                            style = MaterialTheme.typography.bodySmall,
                            color = p.muted,
                        )
                    } else {
                        StatusKvRow("当前版本", buildString {
                            append(snap.currentVersion ?: "未知")
                            if (!snap.channel.isNullOrBlank()) append(" (${snap.channel})")
                        })
                        snap.updateSummary?.let { StatusKvRow("官方最新", it, highlight = snap.hasUpdate) }
                        snap.pendingInstallSummary?.let { StatusKvRow("待安装缓存", it, highlight = snap.pendingReadyToInstall) }
                        StatusKvRow("活跃状态", "活跃任务 ${snap.activeSessionsCount} 个 · 在线窗口 ${snap.connectedUiClients} 个")
                        snap.screenSummary?.let { StatusKvRow("屏幕保护", it) }
                        snap.autoResumeSummary?.let { StatusKvRow("自动续跑", it) }
                        snap.lastResumeSummary?.let { StatusKvRow("上次续跑", it) }
                    }
                }

                // Pending drain restart banner
                if (snap?.pendingRestartActive == true) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.amber.copy(alpha = 0.14f))
                            .border(1.dp, p.amber.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "排队重启进行中",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = p.amber,
                        )
                        Text(
                            snap.pendingRestartSummary ?: "等待当前在途任务结束后自动重启",
                            style = MaterialTheme.typography.bodySmall,
                            color = p.text,
                        )
                        Text(
                            "取消排队重启",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.amber,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(p.amber.copy(alpha = 0.16f))
                                .border(1.dp, p.amber.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                .clickable {
                                    haptics?.click()
                                    vm.runHostOpsAction("cancel", "已取消排队重启")
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }

                // 2. Display quick control section
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.cardHigh)
                        .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("电脑屏幕控制", style = MaterialTheme.typography.labelLarge, color = p.text)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OpsTile(
                            icon = Icons.screenOff,
                            label = "一键息屏",
                            tint = p.accent,
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) {
                            haptics?.click()
                            vm.runHostOpsAction("sleep", "已发送电脑息屏指令")
                        }
                        OpsTile(
                            icon = Icons.screenOn,
                            label = "一键亮屏",
                            tint = p.mint,
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) {
                            haptics?.click()
                            vm.runHostOpsAction("wake", "已发送电脑亮屏指令")
                        }
                        OpsTile(
                            icon = Icons.lock,
                            label = "安全锁屏",
                            tint = p.amber,
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) {
                            haptics?.click()
                            vm.runHostOpsAction("lock", "已发送安全锁屏指令")
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val autoOn = snap?.autoSleepEnabled == true
                        OpsActionRow(
                            icon = Icons.schedule,
                            title = if (autoOn) "关闭自动兜底息屏" else "开启 45 分钟空闲自动息屏",
                            subtitle = "仅后台空闲时兜底，自动避让远程桌面",
                            tint = if (autoOn) p.muted else p.accent,
                            enabled = !busy,
                        ) {
                            haptics?.tick()
                            val cmd = if (autoOn) "auto-sleep off" else "auto-sleep 45"
                            val msg = if (autoOn) "已关闭自动兜底息屏" else "已开启 45 分钟空闲自动息屏"
                            vm.runHostOpsAction(cmd, msg)
                        }
                    }
                }

                // 3. Maintenance actions section
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.cardHigh)
                        .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("DSH 服务维护", style = MaterialTheme.typography.labelLarge, color = p.text)
                    OpsActionRow(
                        icon = Icons.refresh,
                        title = "零停机刷新桌面界面",
                        subtitle = "热重载电脑端 DSH 页面，不中断任何在途任务",
                        tint = p.accent,
                        enabled = !busy,
                    ) {
                        haptics?.click()
                        vm.runHostOpsAction("reload", "已通知电脑端刷新界面")
                    }
                    OpsActionRow(
                        icon = Icons.schedule,
                        title = "等任务完后自动重启",
                        subtitle = "排空所有活跃任务后再重启应用，不打断正在跑的对话",
                        tint = p.mint,
                        enabled = !busy,
                    ) {
                        haptics?.click()
                        vm.runHostOpsAction("restart wait", "已加入等待空闲自动重启队列")
                    }
                    OpsActionRow(
                        icon = Icons.power,
                        title = "立即强重启（带自动续跑）",
                        subtitle = "立刻重启电脑端 DSH 并在启动后自动续跑在途会话",
                        tint = p.danger,
                        enabled = !busy,
                    ) {
                        haptics?.click()
                        confirmForceRestart = true
                    }
                }

                Text(
                    "提示：聊天框内说出或发送「息屏」「亮屏」「锁屏」等短口令也会直接秒触发，不消耗大模型额度。",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.muted,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }

    if (confirmForceRestart) {
        val activeCount = snap?.activeSessionsCount ?: 0
        AlertDialog(
            onDismissRequest = { confirmForceRestart = false },
            title = { Text("确认立即强重启电脑端 DSH？") },
            text = {
                Text(
                    if (activeCount > 0) {
                        "当前检测到 $activeCount 个活跃任务。强制重启会立即重启电脑端服务（重启后将尝试自动续跑），如不想打断请改用「等任务完后自动重启」。"
                    } else {
                        "将立即重启电脑端 DSH 服务，连接会短暂断开数秒后自动重连。"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmForceRestart = false
                        haptics?.reject()
                        vm.runHostOpsAction("restart force", "已下发电脑端强重启指令", refreshAfter = false)
                    },
                ) {
                    Text("确认强重启", color = p.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmForceRestart = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun StatusKvRow(label: String, value: String, highlight: Boolean = false) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.width(74.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = if (highlight) p.mint else p.text,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun OpsTile(
    icon: ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(p.card)
            .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, label, tint = if (enabled) tint else p.stroke, modifier = Modifier.size(18.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (enabled) p.text else p.muted, maxLines = 1)
    }
}

@Composable
private fun OpsActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.card)
            .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = if (enabled) tint else p.stroke, modifier = Modifier.size(17.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = if (enabled) p.text else p.muted)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = p.muted)
        }
        Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.size(18.dp))
    }
}
