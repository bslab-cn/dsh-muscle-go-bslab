package com.bslab.dshmuscle.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.Link
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.HostOpsAutoResumeStatus
import com.bslab.dshmuscle.data.HostOpsPluginAvailability
import com.bslab.dshmuscle.data.HostOpsProtocol
import com.bslab.dshmuscle.data.HostOpsReloadStatus
import com.bslab.dshmuscle.data.HostOpsRestartMode
import com.bslab.dshmuscle.data.HostOpsRestartPhase
import com.bslab.dshmuscle.data.describeRestartConfirmation

/**
 * Remote desktop DSH update, restart, maintenance & display control sheet backed by `/dsh-host`.
 * Preserves same-host results across close/reopen.
 */
@Composable
fun HostOpsSheet(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val host = state.host
    val snap = state.hostOps
    val sessionId = vm.remoteScreenSessionId()
    val hasHost = host != null
    val isOnline = hasHost && state.link == Link.Online
    val hasSession = sessionId != null
    val pluginMissing = state.hostOpsPluginStatus == HostOpsPluginAvailability.Missing
    val canOperate = isOnline && hasSession && !pluginMissing

    val actionBusy = state.hostOpsActionBusy
    val statusBusy = state.hostOpsStatusBusy
    val anyBusy = actionBusy || statusBusy || state.hostOpsBusy
    val restartState = state.hostOpsRestartState
    val canStartAction = canOperate && !actionBusy && !statusBusy && restartState?.phase?.isActive != true
    val legacyCallerBusy = snap?.protocolMode == HostOpsProtocol.LegacyMarkdown && vm.hostOpsCallerBusy(sessionId)
    val taskCount = if (snap?.activeSessionsKnown == true) {
        snap.activeSessionsCount + if (legacyCallerBusy) 1 else 0
    } else null
    val queuedActive = snap?.pendingRestartActive == true || restartState?.phase == HostOpsRestartPhase.Queued

    var confirmMode by remember(host?.deviceId) { mutableStateOf<HostOpsRestartMode?>(null) }

    val canRefresh = canOperate && !statusBusy && !actionBusy
    Sheet(
        onDismiss = vm::closeHostOps,
        title = host?.name ?: "电脑维护",
        subtitle = when {
            host == null -> "还没有连接电脑"
            isOnline -> "已连接"
            state.link == Link.Offline -> "不在线"
            else -> "正在连接"
        },
        headerAction = {
            if (hasHost && !isOnline) TextAction("重连", vm::retryLink)
            else IconBtn(Icons.refresh, "检查更新和状态", { vm.refreshHostOpsStatus() }, tint = p.text2, enabled = canRefresh, iconSize = 18.dp)
        },
    ) {
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (anyBusy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = Color.Transparent)
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            when {
                !hasHost -> NoticeBar("先连接一台电脑", body = "连上之后才能检查更新、刷新界面或重启。", tone = Tone.Wait, icon = Icons.info)
                !isOnline -> NoticeBar("电脑现在不在线", body = state.linkNote ?: "等它自动重连，或点右上角「重连」。", tone = Tone.Wait, icon = Icons.info)
                !hasSession -> NoticeBar("先打开一个会话", body = "维护指令要通过会话发给电脑。", tone = Tone.Wait, icon = Icons.info)
                pluginMissing -> NoticeBar("电脑上没装维护插件", body = "不影响聊天。想远程刷新、更新、重启或控制屏幕，请在电脑端装好并启用 dsh-host 插件。", tone = Tone.Wait, icon = Icons.info)
            }
            state.hostOpsError?.let { NoticeBar(it, tone = Tone.Danger, icon = Icons.warning, lines = 12) }

            if (restartState != null || snap?.pendingRestartActive == true) {
                val phase = restartState?.phase ?: if (snap?.pendingRestartActive == true) HostOpsRestartPhase.Queued else HostOpsRestartPhase.Idle
                val tone = when (phase) {
                    HostOpsRestartPhase.Failed -> Tone.Danger
                    HostOpsRestartPhase.Queued,
                    HostOpsRestartPhase.QueueDisappearedUnverified,
                    HostOpsRestartPhase.UnverifiedMissingBootId,
                    HostOpsRestartPhase.TimedOut,
                    -> Tone.Wait
                    else -> Tone.Soft
                }
                val remaining = restartState?.remainingCount
                    ?: snap?.pendingRestartRemainingCount
                    ?: if (snap?.activeSessionsKnown == true) snap.activeSessionsCount else null
                val waited = restartState?.waitedSec ?: snap?.pendingRestartWaitedSec
                val quiet = phase == HostOpsRestartPhase.ConfirmedRestarted || phase == HostOpsRestartPhase.Cancelled ||
                    phase == HostOpsRestartPhase.UnverifiedMissingBootId || phase == HostOpsRestartPhase.Queued
                val lines = listOfNotNull(
                    restartState?.message?.takeIf { !quiet },
                    if (queuedActive && (remaining != null || waited != null)) {
                        listOfNotNull(remaining?.let { "还有 $it 个任务在跑" }, waited?.let { "已等 $it 秒" }).joinToString(" · ")
                    } else null,
                    restartState?.detail?.takeIf { it.isNotBlank() && phase != HostOpsRestartPhase.Queued && phase != HostOpsRestartPhase.Cancelled && it != restartState.message },
                )
                NoticeBar(
                    title = when (phase) {
                        HostOpsRestartPhase.Preparing -> "正在检查电脑状态"
                        HostOpsRestartPhase.Sending -> "正在发送重启指令"
                        HostOpsRestartPhase.Queued -> "排队等待空闲后重启"
                        HostOpsRestartPhase.QueueDisappearedUnverified -> "排队已消失 · 待核实"
                        HostOpsRestartPhase.WaitingReconnect -> "等待重连"
                        HostOpsRestartPhase.Verifying -> "正在核实重启结果"
                        HostOpsRestartPhase.ConfirmedRestarted -> "已确认重启完成"
                        HostOpsRestartPhase.UnverifiedMissingBootId -> "连接已恢复，重启结果未核实"
                        HostOpsRestartPhase.TimedOut -> "等待核实超时"
                        HostOpsRestartPhase.Cancelled -> "已取消排队重启"
                        HostOpsRestartPhase.Failed -> "重启操作失败"
                        HostOpsRestartPhase.Idle -> "当前状态"
                    },
                    body = lines.joinToString("\n").ifBlank { null },
                    tone = tone,
                    lines = 12,
                ) {
                    if (queuedActive) TextAction(if (actionBusy) "取消中" else "取消重启", { vm.cancelHostQueuedRestart() }, enabled = canOperate && !actionBusy, color = p.amber)
                    if (restartState != null && (phase == HostOpsRestartPhase.TimedOut || phase == HostOpsRestartPhase.QueueDisappearedUnverified || phase == HostOpsRestartPhase.UnverifiedMissingBootId)) {
                        TextAction("再核实一次", { vm.resumeHostOpsVerification() }, enabled = canOperate && !actionBusy)
                    }
                }
            }

            Column {
                Row(Modifier.padding(start = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("版本")
                    if (snap != null && (snap.pendingReadyToInstall || snap.hasUpdate)) {
                        Spacer(Modifier.width(8.dp))
                        Tag(if (snap.pendingReadyToInstall) "新版已就绪" else "有新版本", Tone.Soft)
                    }
                }
                RowGroup(color = p.cardHigh) { row {
                    if (snap == null) {
                        ListRow(
                            if (statusBusy) "正在检查" else "检查更新和状态",
                            subtitle = "看电脑端 DSH 的版本、有没有新版、还有几个任务在跑",
                            chevron = !statusBusy,
                            enabled = canRefresh,
                            onClick = { vm.refreshHostOpsStatus() },
                        )
                    } else {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FactRow("当前版本", (snap.currentVersion ?: "未知") + if (snap.channel.isNullOrBlank()) "" else "（${snap.channel}）")
                            snap.updateSummary?.let { FactRow("最新版本", it, if (snap.hasUpdate) p.accent else p.text) }
                            snap.pendingInstallSummary?.let { FactRow("待安装", it, if (snap.pendingReadyToInstall) p.accent else p.text) }
                            FactRow("正在跑", if (taskCount != null) "$taskCount 个任务" else "未知")
                            FactRow("电脑窗口", if (snap.connectedUiClientsKnown) "${snap.connectedUiClients} 个" else "未知")
                            snap.screenSummary?.let { FactRow("屏幕", it) }
                            snap.lastResumeSummary?.let { FactRow("上次续跑", it) }
                            FactRow(
                                "重启核实",
                                when (snap.protocolMode) {
                                    HostOpsProtocol.ProbeV1 -> if (!snap.processBootId.isNullOrBlank()) "能自动确认" else "电脑没有提供启动标识"
                                    HostOpsProtocol.LegacyMarkdown -> "插件较旧，只能确认重新连上"
                                    HostOpsProtocol.Unknown -> "未知"
                                },
                            )
                        }
                    }
                } }
            }

            RowGroup(title = "刷新与重启", color = p.cardHigh, inset = 52.dp) {
                row {
                    ListRow("刷新电脑上的界面", icon = Icons.refresh, subtitle = "只重新加载窗口，任务照常跑", enabled = canStartAction, onClick = { vm.reloadHostDesktopUi() })
                }
                state.hostOpsReloadResult?.let { reload ->
                    row {
                        val c = when (reload.status) {
                            HostOpsReloadStatus.Confirmed -> p.mint
                            HostOpsReloadStatus.Failed -> p.danger
                            HostOpsReloadStatus.NoWindow, HostOpsReloadStatus.SignalOnly, HostOpsReloadStatus.Unverified -> p.amber
                        }
                        Column(Modifier.fillMaxWidth().padding(start = 52.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)) {
                            Text(reload.summary, style = MaterialTheme.typography.bodyMedium, color = c)
                            reload.detail?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = p.text2) }
                        }
                    }
                }
                row {
                    ListRow(
                        "忙完再重启",
                        icon = Icons.schedule,
                        subtitle = when {
                            legacyCallerBusy -> "插件较旧，请等这轮对话结束再点"
                            taskCount == 0 -> "现在没有任务，确认后马上重启"
                            else -> "等所有任务结束，期间可以取消"
                        },
                        enabled = canStartAction && !queuedActive && !legacyCallerBusy,
                        onClick = { confirmMode = HostOpsRestartMode.Wait },
                    )
                }
                row {
                    ListRow(
                        "马上重启",
                        icon = Icons.power,
                        subtitle = "会打断正在跑的任务，随后自动重连",
                        titleColor = p.danger,
                        iconTint = p.danger,
                        enabled = canStartAction,
                        onClick = { confirmMode = HostOpsRestartMode.Force },
                    )
                }
                row {
                    val on = snap?.autoResumeEnabled
                    if (on != null) {
                        ToggleRow("重启后接着跑", on, { vm.setHostAutoResume(it) }, icon = Icons.replay, subtitle = "没做完的会话自动继续", enabled = canStartAction)
                    } else {
                        ListRow("重启后接着跑", icon = Icons.replay, subtitle = snap?.autoResumeSummary ?: "先检查一次状态，才知道开没开", enabled = canStartAction) {
                            TextAction("打开", { vm.setHostAutoResume(true) }, enabled = canStartAction)
                            TextAction("关闭", { vm.setHostAutoResume(false) }, enabled = canStartAction, color = p.text2)
                        }
                    }
                }
            }
            state.hostOpsAutoResumeResult?.let { ar ->
                Text(
                    ar.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = when (ar.status) {
                        HostOpsAutoResumeStatus.Confirmed -> p.mint
                        HostOpsAutoResumeStatus.Failed -> p.danger
                        HostOpsAutoResumeStatus.Mismatch, HostOpsAutoResumeStatus.Unverified -> p.amber
                    },
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }

            Column {
                SectionLabel("电脑屏幕", Modifier.padding(start = 6.dp, bottom = 8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionTile(Icons.screenOff, "息屏", Modifier.weight(1f), enabled = canStartAction) { vm.runHostOpsAction("sleep", "已让电脑息屏") }
                    ActionTile(Icons.screenOn, "亮屏", Modifier.weight(1f), enabled = canStartAction) { vm.runHostOpsAction("wake", "已让电脑亮屏") }
                    ActionTile(Icons.lock, "锁屏", Modifier.weight(1f), enabled = canStartAction) { vm.runHostOpsAction("lock", "已让电脑锁屏") }
                }
                Spacer(Modifier.height(8.dp))
                val autoOn = snap?.autoSleepEnabled == true
                RowGroup(color = p.cardHigh) {
                    row {
                        ToggleRow(
                            "空闲 45 分钟自动息屏",
                            autoOn,
                            { on -> vm.runHostOpsAction(if (on) "auto-sleep 45" else "auto-sleep off", if (on) "已开启空闲自动息屏" else "已关闭空闲自动息屏") },
                            subtitle = "用远程桌面时不会触发",
                            enabled = canStartAction,
                        )
                    }
                }
            }
        }
    }

    confirmMode?.let { mode ->
        val copy = describeRestartConfirmation(
            hostName = host?.name ?: snap?.hostName ?: "当前电脑",
            mode = mode,
            activeSessionsCount = taskCount,
            activeCountKnown = snap?.activeSessionsKnown == true,
            autoResumeEnabled = snap?.autoResumeEnabled,
        )
        AlertDialog(
            onDismissRequest = { confirmMode = null },
            containerColor = p.card,
            shape = Radius.large,
            title = { Text(copy.title, style = MaterialTheme.typography.titleLarge, color = p.text) },
            text = { Text(copy.body, style = MaterialTheme.typography.bodyMedium, color = p.text2) },
            confirmButton = {
                TextButton(onClick = {
                    confirmMode = null
                    if (mode == HostOpsRestartMode.Force) haptics?.reject() else haptics?.click()
                    vm.requestHostRestart(mode)
                }) { Text(copy.confirmLabel, style = MaterialTheme.typography.labelLarge, color = if (copy.isImmediateRestart) p.danger else p.accent) }
            },
            dismissButton = {
                Row {
                    if (mode == HostOpsRestartMode.Force && copy.recommendWait) {
                        TextButton(onClick = { haptics?.click(); confirmMode = HostOpsRestartMode.Wait }) {
                            Text("改成忙完再重启", style = MaterialTheme.typography.labelLarge, color = p.accent)
                        }
                    }
                    TextButton(onClick = { confirmMode = null }) { Text("取消", style = MaterialTheme.typography.labelLarge, color = p.text2) }
                }
            },
        )
    }
}
