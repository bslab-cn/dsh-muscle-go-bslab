@file:OptIn(ExperimentalMaterial3Api::class)

package com.bslab.dshmuscle.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.Link
import com.bslab.dshmuscle.Notifier
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.DiagCheckStatus
import com.bslab.dshmuscle.data.HostDiagnosticsSnapshot
import com.bslab.dshmuscle.data.HostOpsPluginAvailability
import com.bslab.dshmuscle.data.TextLocalization

@Composable
fun DiagnosticsSheet(
    state: UiState,
    vm: AppViewModel,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val ctx = LocalContext.current

    var report by remember { mutableStateOf(HostDiagnosticsSnapshot()) }
    var refreshTick by remember { mutableStateOf(0) }
    var checking by remember { mutableStateOf(false) }

    LaunchedEffect(refreshTick, state.host?.deviceId, state.link) {
        checking = true
        var next = HostDiagnosticsSnapshot()
        report = next

        // 1. Relay server reachability & latency
        val t0 = System.currentTimeMillis()
        runCatching { vm.measureRelayLatencyMs() }
            .onSuccess { ms ->
                next = next.copy(
                    relayStatus = DiagCheckStatus.Ok,
                    relayDetail = "畅通 · ${ms.coerceAtLeast(1)} ms",
                    relayLatencyMs = ms,
                )
            }
            .onFailure { e ->
                val elapsed = System.currentTimeMillis() - t0
                next = next.copy(
                    relayStatus = DiagCheckStatus.Error,
                    relayDetail = "${TextLocalization.localizeThrowable(e, "连接失败")} (${elapsed} ms)",
                    relayLatencyMs = null,
                )
            }
        report = next

        // 2. Actual desktop host RPC responsiveness & latency (distinct from relay!)
        val currentHost = state.host
        if (currentHost == null) {
            next = next.copy(
                hostStatus = DiagCheckStatus.Unknown,
                hostDetail = "未选择电脑主机",
                hostLatencyMs = null,
                pluginAvailability = HostOpsPluginAvailability.Unknown,
                pluginDetail = "未选择电脑主机",
                pluginProtocolLabel = null,
            )
            report = next
            checking = false
            return@LaunchedEffect
        }
        if (state.link != Link.Online) {
            next = next.copy(
                hostStatus = DiagCheckStatus.Warn,
                hostDetail = state.linkNote ?: "当前未在线，暂无法实测电脑响应",
                hostLatencyMs = null,
                pluginAvailability = HostOpsPluginAvailability.Unknown,
                pluginDetail = "电脑未在线，插件状态未知",
                pluginProtocolLabel = null,
            )
            report = next
            checking = false
            return@LaunchedEffect
        }

        val h0 = System.currentTimeMillis()
        runCatching { vm.probeHostRpcLatencyMs() }
            .onSuccess { ms ->
                next = next.copy(
                    hostStatus = DiagCheckStatus.Ok,
                    hostDetail = "实际响应正常 · ${currentHost.name} · ${ms.coerceAtLeast(1)} ms",
                    hostLatencyMs = ms,
                )
            }
            .onFailure { e ->
                val elapsed = System.currentTimeMillis() - h0
                next = next.copy(
                    hostStatus = DiagCheckStatus.Error,
                    hostDetail = "${TextLocalization.localizeThrowable(e, "电脑无响应")} (${elapsed} ms)",
                    hostLatencyMs = null,
                )
            }
        report = next

        // 3. Maintenance plugin availability (/dsh-host probe)
        val (avail, detail, protoLabel) = vm.probeHostOpsPluginForDiagnostics()
        next = next.copy(
            pluginAvailability = avail,
            pluginDetail = detail,
            pluginProtocolLabel = protoLabel,
        )
        report = next
        checking = false
    }

    val powerMgr = ctx.getSystemService(PowerManager::class.java)
    val batteryIgnored = remember(refreshTick) {
        powerMgr?.isIgnoringBatteryOptimizations(ctx.packageName) == true
    }
    val notificationsOk = remember(refreshTick) {
        NotificationManagerCompat.from(ctx).areNotificationsEnabled()
    }
    val promotedLiveOk = remember(refreshTick) {
        Notifier.canPostPromotedLiveUpdates(ctx)
    }
    val installOk = remember(refreshTick) {
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()
    }
    val micOk = remember(refreshTick) {
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = LocalWindowLayout.current.sheetMaxWidthDp?.dp ?: BottomSheetDefaults.SheetMaxWidth,
        containerColor = p.card,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("连接与保活诊断", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = p.text)
                    Text("分层排查中转、电脑实际响应、维护插件与系统权限", style = MaterialTheme.typography.labelSmall, color = p.muted)
                }
                Text(
                    if (checking) "检测中…" else "重新检测",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (checking) p.muted else p.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(p.accent.copy(alpha = 0.14f))
                        .clickable(enabled = !checking) { refreshTick++ }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }

            // 1. Relay server layer
            DiagRow(
                title = "中转服务器",
                detail = report.relayDetail,
                ok = when (report.relayStatus) {
                    DiagCheckStatus.Ok -> true
                    DiagCheckStatus.Error, DiagCheckStatus.Warn -> false
                    else -> null
                },
                actionLabel = if (report.relayStatus == DiagCheckStatus.Error) "重试" else null,
                onAction = { refreshTick++ },
            )

            // 2. Real desktop host RPC responsiveness layer
            DiagRow(
                title = "电脑实际响应与延迟",
                detail = report.hostDetail,
                ok = when (report.hostStatus) {
                    DiagCheckStatus.Ok -> true
                    DiagCheckStatus.Error, DiagCheckStatus.Warn -> false
                    else -> null
                },
                actionLabel = when {
                    state.host != null && state.link != Link.Online -> "重连"
                    report.hostStatus == DiagCheckStatus.Error -> "重试"
                    else -> null
                },
                onAction = {
                    if (state.host != null && state.link != Link.Online) {
                        vm.retryLink()
                    } else {
                        refreshTick++
                    }
                },
            )

            // 3. Maintenance plugin availability (/dsh-host)
            DiagRow(
                title = "维护插件（/dsh-host）",
                detail = "${report.pluginAvailability.label} · ${report.pluginDetail}",
                ok = when (report.pluginAvailability) {
                    HostOpsPluginAvailability.Available -> true
                    HostOpsPluginAvailability.Missing -> false
                    HostOpsPluginAvailability.Unknown -> null
                },
                actionLabel = when {
                    report.pluginAvailability == HostOpsPluginAvailability.Available -> "打开维护"
                    report.pluginAvailability == HostOpsPluginAvailability.Missing -> "查看说明"
                    state.link == Link.Online -> "重试"
                    else -> null
                },
                onAction = {
                    if (report.pluginAvailability == HostOpsPluginAvailability.Unknown) {
                        refreshTick++
                    } else {
                        onDismiss()
                        vm.openHostOps()
                    }
                },
            )

            // On-site troubleshooting tips (no sensitive info)
            val tips = report.troubleshootingTips
            if (tips.isNotEmpty()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.cardHigh)
                        .border(0.75.dp, p.stroke, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("现场排查建议", style = MaterialTheme.typography.labelLarge, color = p.text)
                    tips.forEach { tip ->
                        Text("• $tip", style = MaterialTheme.typography.labelSmall, color = p.muted)
                    }
                }
            }

            DiagRow(
                title = "后台电池优化白名单",
                detail = if (batteryIgnored) "已放行（锁屏后不易断连与漏审批）" else "未放行，系统切后台后可能自动休眠杀进程",
                ok = batteryIgnored,
                actionLabel = if (!batteryIgnored) "去开启" else null,
                onAction = {
                    runCatching {
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:${ctx.packageName}")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        ctx.startActivity(intent)
                    }.onFailure {
                        runCatching {
                            ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                },
            )
            DiagRow(
                title = "系统通知权限",
                detail = if (notificationsOk) "已开启（支持审批提醒与锁屏实时进度条）" else "未开启，后台回复完成和审批弹窗将无法提醒",
                ok = notificationsOk,
                actionLabel = if (!notificationsOk) "去开启" else null,
                onAction = {
                    runCatching {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        ctx.startActivity(intent)
                    }
                },
            )
            if (Build.VERSION.SDK_INT >= 36) {
                DiagRow(
                    title = "实况进度胶囊（Android 16）",
                    detail = if (promotedLiveOk) {
                        "已开启（支持系统原生实况进度胶囊与锁屏置顶）"
                    } else {
                        "未开启，开启后可尝试在状态栏/实况胶囊显示任务进度"
                    },
                    ok = promotedLiveOk,
                    actionLabel = if (!promotedLiveOk) "去开启" else "查看",
                    onAction = {
                        runCatching {
                            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                                putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            ctx.startActivity(intent)
                        }.onFailure {
                            runCatching {
                                val fallback = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                ctx.startActivity(fallback)
                            }
                        }
                    },
                )
            }
            DiagRow(
                title = "安装未知应用权限（APK 直装）",
                detail = if (installOk) "已开启（下载 APK 后可直接拉起安装）" else "未开启，下载 APK 后需先授权才能安装",
                ok = installOk,
                actionLabel = if (!installOk) "去开启" else null,
                onAction = {
                    if (Build.VERSION.SDK_INT >= 26) {
                        runCatching {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${ctx.packageName}"),
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            ctx.startActivity(intent)
                        }
                    }
                },
            )
            DiagRow(
                title = "麦克风权限（语音输入 / 控电脑）",
                detail = if (micOk) "已授权" else "未授权，语音输入和语音控屏前需开启",
                ok = micOk,
                actionLabel = if (!micOk) "去设置" else null,
                onAction = {
                    runCatching {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${ctx.packageName}"),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        ctx.startActivity(intent)
                    }
                },
            )
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun DiagRow(
    title: String,
    detail: String,
    ok: Boolean?,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val dotColor = when (ok) {
        true -> p.mint
        false -> p.amber
        null -> p.muted
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.cardHigh)
            .border(0.75.dp, p.stroke, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Dot(dotColor, size = 8)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = p.text)
            Text(detail, style = MaterialTheme.typography.labelSmall, color = p.muted)
        }
        if (actionLabel != null && onAction != null) {
            Text(
                actionLabel,
                style = MaterialTheme.typography.labelMedium,
                color = p.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.accent.copy(alpha = 0.14f))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}
