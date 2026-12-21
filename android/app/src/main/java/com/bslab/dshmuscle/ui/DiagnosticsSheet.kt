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
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.TextLocalization
import kotlinx.coroutines.launch

@Composable
fun DiagnosticsSheet(
    state: UiState,
    vm: AppViewModel,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var pingState by remember { mutableStateOf("检测中…") }
    var pingOk by remember { mutableStateOf<Boolean?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(refreshTick) {
        pingState = "检测中…"
        pingOk = null
        val t0 = System.currentTimeMillis()
        runCatching { vm.measureRelayLatencyMs() }
            .onSuccess { ms ->
                pingOk = true
                pingState = "畅通 · ${ms.coerceAtLeast(1)} ms"
            }
            .onFailure { e ->
                val elapsed = System.currentTimeMillis() - t0
                pingOk = false
                pingState = "${TextLocalization.localizeThrowable(e, "连接失败")} (${elapsed} ms)"
            }
    }

    val powerMgr = ctx.getSystemService(PowerManager::class.java)
    val batteryIgnored = remember(refreshTick) {
        powerMgr?.isIgnoringBatteryOptimizations(ctx.packageName) == true
    }
    val notificationsOk = remember(refreshTick) {
        NotificationManagerCompat.from(ctx).areNotificationsEnabled()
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
                Column {
                    Text("连接与保活诊断", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = p.text)
                    Text("一键排查断线、漏通知、装包与麦克风权限", style = MaterialTheme.typography.labelSmall, color = p.muted)
                }
                Text(
                    "重新检测",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(p.accent.copy(alpha = 0.14f))
                        .clickable { scope.launch { refreshTick++ } }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }

            DiagRow(
                title = "中继服务器延迟",
                detail = pingState,
                ok = pingOk,
            )
            DiagRow(
                title = "电脑端隧道状态",
                detail = when (state.link) {
                    Link.Online -> "已在线 · ${state.host?.name ?: "电脑"}"
                    Link.Reconnecting, Link.Connecting -> state.linkNote ?: "正在连接…"
                    Link.Offline -> state.linkNote ?: "已离线"
                },
                ok = state.link == Link.Online,
                actionLabel = if (state.link != Link.Online) "重连" else null,
                onAction = { vm.retryLink() },
            )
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
                detail = if (notificationsOk) "已开启（支持审批提醒与实时进度条）" else "未开启，后台回复完成和审批弹窗将无法提醒",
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
