package com.bslab.dshmuscle.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import com.bslab.dshmuscle.data.TransportRoute
import com.bslab.dshmuscle.data.formatTransportDiagnostics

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
                transportStatus = DiagCheckStatus.Unknown,
                transportRoute = TransportRoute.Offline,
                transportDetail = "未选择电脑主机",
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
            val (offlineRoute, offlineDetail) = formatTransportDiagnostics(null, state.link, state.negotiatedTransport)
            next = next.copy(
                transportStatus = DiagCheckStatus.Warn,
                transportRoute = offlineRoute,
                transportDetail = offlineDetail,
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

        val stats = vm.probeTransportStats()
        val (activeRoute, routeDetail) = formatTransportDiagnostics(stats, state.link, state.negotiatedTransport)
        next = next.copy(
            transportStatus = when (activeRoute) {
                TransportRoute.QuicIpv6Direct,
                TransportRoute.QuicLanDirect,
                TransportRoute.LanDirect,
                TransportRoute.Ipv6Direct,
                TransportRoute.P2pDirect,
                TransportRoute.MlnkRelay,
                -> DiagCheckStatus.Ok
                else -> DiagCheckStatus.Warn
            },
            transportRoute = activeRoute,
            transportDetail = routeDetail,
        )
        report = next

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

    Sheet(
        onDismiss = onDismiss,
        title = "连接诊断",
        subtitle = if (checking) "正在逐项检查" else null,
        headerAction = { TextAction(if (checking) "检查中" else "重新检查", { refreshTick++ }, enabled = !checking) },
    ) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // 0. Active transport channel, real tunnel RTT, compression & resume status
            DiagRow(
                title = "当前传输通道",
                detail = report.transportDetail,
                ok = when (report.transportStatus) {
                    DiagCheckStatus.Ok -> true
                    DiagCheckStatus.Error, DiagCheckStatus.Warn -> false
                    else -> null
                },
                dotColorOverride = when (report.transportRoute) {
                    TransportRoute.QuicIpv6Direct,
                    TransportRoute.QuicLanDirect,
                    TransportRoute.LanDirect,
                    TransportRoute.Ipv6Direct,
                    TransportRoute.P2pDirect,
                    -> p.mint
                    TransportRoute.MlnkRelay -> p.accent
                    TransportRoute.CloudRelay -> p.muted
                    TransportRoute.Connecting, TransportRoute.Reconnecting -> p.amber
                    TransportRoute.Offline, null -> null
                },
            )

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
                title = "电脑响应",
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
                title = "维护插件",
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
                Column(Modifier.fillMaxWidth().clip(Radius.medium).background(p.amberSoft).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    tips.forEach { tip -> Text(tip, style = MaterialTheme.typography.bodySmall, color = p.text) }
                }
            }

            DiagRow(
                title = "后台持续运行",
                detail = if (batteryIgnored) "锁屏后也能保持连接" else "切到后台可能会断开，漏掉审批",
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
                title = "通知",
                detail = if (notificationsOk) "能收到审批和进度提醒" else "回复完成和审批都不会提醒你",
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
                    title = "状态栏实时进度",
                    detail = if (promotedLiveOk) {
                        "状态栏和锁屏能看到任务进度"
                    } else {
                        "开启后可在状态栏看到任务进度"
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
                title = "安装更新包",
                detail = if (installOk) "下载后可以直接安装" else "安装新版本前需要先允许",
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
                title = "麦克风",
                detail = if (micOk) "可以语音输入" else "语音输入前需要允许",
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
    dotColorOverride: androidx.compose.ui.graphics.Color? = null,
) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(dotColorOverride ?: if (ok == true) p.mint else if (ok == false) p.amber else p.muted, size = 8)
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = p.text)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = p.text2)
        }
        if (actionLabel != null && onAction != null) TextAction(actionLabel, onAction)
    }
}
