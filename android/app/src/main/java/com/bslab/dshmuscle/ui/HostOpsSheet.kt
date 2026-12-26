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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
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

    ModalBottomSheet(
        onDismissRequest = vm::closeHostOps,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = LocalWindowLayout.current.sheetMaxWidthDp?.dp ?: BottomSheetDefaults.SheetMaxWidth,
        containerColor = p.card,
        contentColor = p.text,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .navigationBarsPadding(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.computer, null, tint = if (isOnline) p.accent else p.muted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("电脑端更新与重启", style = MaterialTheme.typography.titleMedium, color = p.text)
                    Text(
                        when {
                            host == null -> "未连接电脑"
                            isOnline -> "${host.name} · 在线"
                            else -> "${host.name} · ${if (state.link == Link.Offline) "已离线" else "连接中"}"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                    )
                }
                if (hasHost && !isOnline) {
                    Text(
                        "重连",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(p.accent.copy(alpha = 0.14f))
                            .clickable { haptics?.tick(); vm.retryLink() }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            if (anyBusy) {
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
                // Guidance banners for empty host / offline / missing session / missing plugin
                if (!hasHost) {
                    NoticeBanner(
                        title = "尚未连接电脑主机",
                        body = "请先返回主机列表选择并连接一台电脑端 DSH，再进行更新检查、界面刷新或重启操作。",
                        tint = p.amber,
                    )
                } else if (!isOnline) {
                    NoticeBanner(
                        title = "电脑端当前未在线",
                        body = state.linkNote ?: "请等待自动重连或点击右上角“重连”。离线期间无法下发维护指令。",
                        tint = p.amber,
                    )
                } else if (!hasSession) {
                    NoticeBanner(
                        title = "缺少可用会话",
                        body = "远程维护指令需要通过会话通道发送，请先打开或新建一个会话后再操作。",
                        tint = p.amber,
                    )
                } else if (pluginMissing) {
                    NoticeBanner(
                        title = "未检测到维护插件（/dsh-host）",
                        body = "普通聊天不受影响。如需远程刷新桌面界面、检查更新、重启或控屏，请在电脑端安装并启用 dsh-host 维护插件。",
                        tint = p.danger,
                    )
                }

                state.hostOpsError?.let { err ->
                    NoticeBanner(
                        title = "操作提示",
                        body = err,
                        tint = p.danger,
                    )
                }

                // 1. Maintenance actions on top (separated from update/status check!)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.cardHigh)
                        .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("维护与重启", style = MaterialTheme.typography.labelLarge, color = p.text, modifier = Modifier.weight(1f))
                        Text(
                            if (statusBusy) "检查中…" else "检查更新 / 刷新状态",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (canOperate && !statusBusy && !actionBusy) p.accent else p.muted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background((if (canOperate && !statusBusy && !actionBusy) p.accent else p.stroke).copy(alpha = 0.16f))
                                .clickable(enabled = canOperate && !statusBusy && !actionBusy) {
                                    haptics?.tick()
                                    vm.refreshHostOpsStatus()
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }

                    // Active restart / queue / verification tracking card
                    if (restartState != null || snap?.pendingRestartActive == true) {
                        val phase = restartState?.phase ?: if (snap?.pendingRestartActive == true) HostOpsRestartPhase.Queued else HostOpsRestartPhase.Idle
                        val cardTint = when (phase) {
                            HostOpsRestartPhase.ConfirmedRestarted -> p.mint
                            HostOpsRestartPhase.Failed -> p.danger
                            HostOpsRestartPhase.Cancelled -> p.muted
                            HostOpsRestartPhase.Queued,
                            HostOpsRestartPhase.QueueDisappearedUnverified,
                            HostOpsRestartPhase.UnverifiedMissingBootId,
                            HostOpsRestartPhase.TimedOut,
                            -> p.amber
                            else -> p.accent
                        }
                        val remaining = restartState?.remainingCount
                            ?: snap?.pendingRestartRemainingCount
                            ?: if (snap?.activeSessionsKnown == true) snap.activeSessionsCount else null
                        val waited = restartState?.waitedSec ?: snap?.pendingRestartWaitedSec

                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(cardTint.copy(alpha = 0.12f))
                                .border(1.dp, cardTint.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                when (phase) {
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
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = cardTint,
                            )
                            val showMessage = phase != HostOpsRestartPhase.ConfirmedRestarted &&
                                phase != HostOpsRestartPhase.Cancelled &&
                                phase != HostOpsRestartPhase.UnverifiedMissingBootId &&
                                phase != HostOpsRestartPhase.Queued
                            if (showMessage) {
                                restartState?.message?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = p.text)
                                }
                            }
                            if (queuedActive && (remaining != null || waited != null)) {
                                Text(
                                    buildString {
                                        if (remaining != null) append("仍在运行任务：$remaining 个")
                                        if (remaining != null && waited != null) append(" · ")
                                        if (waited != null) append("已等待 ${waited} 秒")
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = p.muted,
                                )
                            }
                            restartState?.detail?.takeIf {
                                it.isNotBlank() && phase != HostOpsRestartPhase.Queued &&
                                    phase != HostOpsRestartPhase.Cancelled && it != restartState.message
                            }?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = p.muted)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (queuedActive) {
                                    Text(
                                        if (actionBusy) "取消中…" else "取消排队重启",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (canOperate && !actionBusy) p.amber else p.muted,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(p.amber.copy(alpha = 0.18f))
                                            .border(1.dp, p.amber.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                            .clickable(enabled = canOperate && !actionBusy) {
                                                haptics?.click()
                                                vm.cancelHostQueuedRestart()
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                                if (restartState != null && (phase == HostOpsRestartPhase.TimedOut || phase == HostOpsRestartPhase.QueueDisappearedUnverified || phase == HostOpsRestartPhase.UnverifiedMissingBootId)) {
                                    Text(
                                        "再次核实",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (canOperate && !actionBusy) p.accent else p.muted,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(p.accent.copy(alpha = 0.16f))
                                            .clickable(enabled = canOperate && !actionBusy) {
                                                haptics?.tick()
                                                vm.resumeHostOpsVerification()
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }
                    }

                    // Reload desktop UI action (explicitly separated from check update/status)
                    OpsActionRow(
                        icon = Icons.refresh,
                        title = "刷新桌面界面",
                        subtitle = "重新加载电脑端 DSH 界面，后台任务继续运行",
                        tint = p.accent,
                        enabled = canStartAction,
                    ) {
                        haptics?.click()
                        vm.reloadHostDesktopUi()
                    }

                    // Persistent explicit reload result
                    state.hostOpsReloadResult?.let { reload ->
                        val rTint = when (reload.status) {
                            HostOpsReloadStatus.Confirmed -> p.mint
                            HostOpsReloadStatus.Failed -> p.danger
                            HostOpsReloadStatus.NoWindow,
                            HostOpsReloadStatus.SignalOnly,
                            HostOpsReloadStatus.Unverified,
                            -> p.amber
                        }
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(rTint.copy(alpha = 0.12f))
                                .border(1.dp, rTint.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                reload.summary,
                                style = MaterialTheme.typography.labelLarge,
                                color = rTint,
                            )
                            reload.detail?.takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = p.text)
                            }
                        }
                    }

                    OpsActionRow(
                        icon = Icons.schedule,
                        title = "等任务完后自动重启",
                        subtitle = if (legacyCallerBusy) {
                            "旧版插件无法等待当前会话，请等本轮结束后再操作"
                        } else if (taskCount == 0) {
                            "当前空闲，点击后需二次确认并将立即重启"
                        } else {
                            "等待所有任务结束，期间可取消排队"
                        },
                        tint = p.mint,
                        enabled = canStartAction && !queuedActive && !legacyCallerBusy,
                    ) {
                        haptics?.click()
                        confirmMode = HostOpsRestartMode.Wait
                    }

                    OpsActionRow(
                        icon = Icons.power,
                        title = "立即强制重启",
                        subtitle = "立刻重启电脑端 DSH，连接会短暂断开后自动重连",
                        tint = p.danger,
                        enabled = canStartAction,
                    ) {
                        haptics?.click()
                        confirmMode = HostOpsRestartMode.Force
                    }

                    // Explicit Auto-Resume status & user-initiated toggle
                    HorizontalDivider(color = p.stroke)
                    val autoResumeEnabled = snap?.autoResumeEnabled
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("重启自动续跑", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            Text(
                                when (autoResumeEnabled) {
                                    true -> "当前状态：已开启（重启后自动续跑在途会话）"
                                    false -> "当前状态：已关闭（重启后需手动继续会话）"
                                    null -> snap?.autoResumeSummary ?: "当前状态：未知（请先检查更新或刷新状态）"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = p.muted,
                            )
                        }
                        if (autoResumeEnabled == null) {
                            Text(
                                "开启",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (canStartAction) p.accent else p.muted,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(p.accent.copy(alpha = 0.14f))
                                    .clickable(enabled = canStartAction) {
                                        haptics?.tick()
                                        vm.setHostAutoResume(true)
                                    }
                                    .padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                            Text(
                                "关闭",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (canStartAction) p.muted else p.stroke,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(p.card)
                                    .border(1.dp, p.stroke, RoundedCornerShape(8.dp))
                                    .clickable(enabled = canStartAction) {
                                        haptics?.tick()
                                        vm.setHostAutoResume(false)
                                    }
                                    .padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                        } else {
                            val targetEnable = !autoResumeEnabled
                            Text(
                                if (targetEnable) "改为开启" else "改为关闭",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (canStartAction) p.accent else p.muted,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(p.accent.copy(alpha = 0.14f))
                                    .clickable(enabled = canStartAction) {
                                        haptics?.tick()
                                        vm.setHostAutoResume(targetEnable)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                    state.hostOpsAutoResumeResult?.let { ar ->
                        val arColor = when (ar.status) {
                            HostOpsAutoResumeStatus.Confirmed -> p.mint
                            HostOpsAutoResumeStatus.Failed -> p.danger
                            HostOpsAutoResumeStatus.Mismatch, HostOpsAutoResumeStatus.Unverified -> p.amber
                        }
                        Text(ar.message, style = MaterialTheme.typography.labelSmall, color = arColor)
                    }
                }

                // 2. Host status & update card (below maintenance actions)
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
                        Text("版本与运行状态", style = MaterialTheme.typography.labelLarge, color = p.text, modifier = Modifier.weight(1f))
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
                            when {
                                !hasHost -> "连接电脑后可在此查看版本、更新缓存与活跃任务数。"
                                !isOnline -> "电脑端离线，重连后可点击上方“检查更新 / 刷新状态”。"
                                !hasSession -> "请先打开或新建一个会话后再读取状态。"
                                statusBusy -> "正在读取电脑端版本与状态…"
                                else -> "点击上方“检查更新 / 刷新状态”获取版本与更新信息。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = p.muted,
                        )
                    } else {
                        StatusKvRow("当前版本", buildString {
                            append(snap.currentVersion ?: "未知")
                            if (!snap.channel.isNullOrBlank()) append(" (${snap.channel})")
                        })
                        StatusKvRow(
                            "维护协议",
                            when (snap.protocolMode) {
                                HostOpsProtocol.ProbeV1 -> if (!snap.processBootId.isNullOrBlank()) "支持自动确认重启" else "电脑未提供启动标识"
                                HostOpsProtocol.LegacyMarkdown -> "旧版插件，仅能确认恢复连接"
                                HostOpsProtocol.Unknown -> "未知"
                            },
                        )
                        snap.updateSummary?.let { StatusKvRow("官方最新", it, highlight = snap.hasUpdate) }
                        snap.pendingInstallSummary?.let { StatusKvRow("待安装缓存", it, highlight = snap.pendingReadyToInstall) }
                        StatusKvRow(
                            "活跃状态",
                            buildString {
                                append("活跃任务 ")
                                append(if (taskCount != null) "$taskCount 个" else "未知")
                                append(" · 在线窗口 ")
                                append(if (snap.connectedUiClientsKnown) "${snap.connectedUiClients} 个" else "未知")
                            },
                        )
                        snap.screenSummary?.let { StatusKvRow("屏幕保护", it) }
                        snap.lastResumeSummary?.let { StatusKvRow("上次续跑", it) }
                    }
                }

                // 3. Display quick control section (preserved)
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
                            enabled = canStartAction,
                            modifier = Modifier.weight(1f),
                        ) {
                            haptics?.click()
                            vm.runHostOpsAction("sleep", "已发送电脑息屏指令")
                        }
                        OpsTile(
                            icon = Icons.screenOn,
                            label = "一键亮屏",
                            tint = p.mint,
                            enabled = canStartAction,
                            modifier = Modifier.weight(1f),
                        ) {
                            haptics?.click()
                            vm.runHostOpsAction("wake", "已发送电脑亮屏指令")
                        }
                        OpsTile(
                            icon = Icons.lock,
                            label = "安全锁屏",
                            tint = p.amber,
                            enabled = canStartAction,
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
                            enabled = canStartAction,
                        ) {
                            haptics?.tick()
                            val cmd = if (autoOn) "auto-sleep off" else "auto-sleep 45"
                            val msg = if (autoOn) "已关闭自动兜底息屏" else "已开启 45 分钟空闲自动息屏"
                            vm.runHostOpsAction(cmd, msg)
                        }
                    }
                }

                Text(
                    "关闭面板后仍可查看结果，切换电脑后自动清除。",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.muted,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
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
            title = { Text(copy.title) },
            text = { Text(copy.body) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmMode = null
                        if (mode == HostOpsRestartMode.Force) haptics?.reject() else haptics?.click()
                        vm.requestHostRestart(mode)
                    },
                ) {
                    Text(
                        copy.confirmLabel,
                        color = if (copy.isImmediateRestart) p.danger else p.mint,
                    )
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (mode == HostOpsRestartMode.Force && copy.recommendWait) {
                        TextButton(
                            onClick = {
                                haptics?.click()
                                confirmMode = HostOpsRestartMode.Wait
                            },
                        ) {
                            Text("改用等待空闲", color = p.mint)
                        }
                    }
                    TextButton(onClick = { confirmMode = null }) {
                        Text("取消")
                    }
                }
            },
        )
    }
}

@Composable
private fun NoticeBanner(title: String, body: String, tint: Color) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(tint.copy(alpha = 0.12f))
            .border(1.dp, tint.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.warning, null, tint = tint, modifier = Modifier.size(16.dp).padding(top = 1.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = tint)
            Text(body, style = MaterialTheme.typography.bodySmall, color = p.text)
        }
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
