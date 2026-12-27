package com.bslab.dshmuscle.ui

import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bslab.dshmuscle.LiveTaskHub
import com.bslab.dshmuscle.Notifier

@Composable
internal fun NotificationSettings(
    crossHostAlertsEnabled: Boolean,
    onCrossHostAlertsChange: (Boolean) -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var expanded by rememberSaveable { mutableStateOf(false) }
    var notifEnabled by remember(context) { mutableStateOf(areNotificationsReady(context)) }
    var systemSummary by remember(context) { mutableStateOf(LiveTaskHub.systemSummary(context)) }
    var statusFeedback by remember { mutableStateOf<String?>(null) }

    fun refreshStatus() {
        notifEnabled = areNotificationsReady(context)
        systemSummary = LiveTaskHub.systemSummary(context)
    }

    val currentRefreshOnResume by rememberUpdatedState<() -> Unit> { refreshStatus() }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                currentRefreshOnResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val (statusBadgeText, statusBadgeColor) = if (notifEnabled) {
        "已开启" to p.mint
    } else {
        "未开启" to p.amber
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(p.card.copy(alpha = 0.9f))
            .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    haptics?.tick()
                    expanded = !expanded
                    if (expanded) refreshStatus()
                }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("通知与锁屏提醒", style = MaterialTheme.typography.titleMedium, color = p.text)
                Text(
                    "实时进度、跨机提醒与锁屏快捷审批",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.muted,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                statusBadgeText,
                style = MaterialTheme.typography.labelMedium,
                color = statusBadgeColor,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(statusBadgeColor.copy(alpha = 0.14f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                if (expanded) Icons.collapse else Icons.expand,
                contentDescription = if (expanded) "收起通知设置" else "展开通知设置",
                tint = p.muted,
                modifier = Modifier.size(20.dp),
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HorizontalDivider(color = p.stroke)

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("跨电脑任务提醒", style = MaterialTheme.typography.bodyMedium, color = p.text)
                        Text(
                            "其他在线电脑有审批、提问、失败或完成时提醒并支持一键切机",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Switch(
                        checked = crossHostAlertsEnabled,
                        onCheckedChange = { enabled ->
                            haptics?.tick()
                            onCrossHostAlertsChange(enabled)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = p.ink,
                            checkedTrackColor = p.accent,
                        ),
                    )
                }

                HorizontalDivider(color = p.stroke)

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("系统通知通道状态", style = MaterialTheme.typography.bodyMedium, color = p.text)
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(p.accent.copy(alpha = 0.14f))
                            .clickable {
                                haptics?.tick()
                                refreshStatus()
                            }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.refresh, null, tint = p.accent, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("刷新状态", style = MaterialTheme.typography.labelMedium, color = p.accent)
                    }
                }

                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(p.cardHigh.copy(alpha = 0.65f))
                        .border(1.dp, p.stroke, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(
                        systemSummary.ifBlank { "暂未获取到系统通知状态" },
                        style = MaterialTheme.typography.labelMedium,
                        color = p.text,
                    )
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            haptics?.tick()
                            val ok = Notifier.sendTestNotification(context)
                            statusFeedback = if (ok) {
                                "已发送测试通知，下拉或锁屏可直接点击按钮验证。"
                            } else {
                                "通知权限未开启，请先前往系统通知设置授权。"
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, p.stroke),
                    ) {
                        Text("发送测试通知", style = MaterialTheme.typography.labelMedium, color = p.accent)
                    }
                    OutlinedButton(
                        onClick = {
                            haptics?.tick()
                            statusFeedback = openAppNotificationSettings(context)
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, p.stroke),
                    ) {
                        Text("系统通知设置", style = MaterialTheme.typography.labelMedium, color = p.accent)
                    }
                }

                statusFeedback?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.labelMedium, color = p.amber)
                }

                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        "切后台或息屏时，执行进度可直接在通知栏查看并点「中断执行」；工具审批可直接点「同意一次 / 拒绝 / 修改」。",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                    )
                    Text(
                        "若锁屏未展开详情，请在系统通知设置中确认开启「锁屏通知」与「显示通知内容」。",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                    )
                }
            }
        }
    }
}

private fun areNotificationsReady(context: Context): Boolean {
    if (!Notifier.canPost(context)) return false
    val nm = context.getSystemService(NotificationManager::class.java) ?: return false
    return runCatching { nm.areNotificationsEnabled() }.getOrDefault(false)
}

private fun openAppNotificationSettings(context: Context): String? {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    return try {
        context.startActivity(intent)
        null
    } catch (_: ActivityNotFoundException) {
        "当前系统不支持直接跳转通知设置，请在系统设置 → 应用管理中手动开启。"
    } catch (_: SecurityException) {
        "系统限制了跳转通知设置，请在系统设置 → 应用管理中手动开启。"
    } catch (_: Exception) {
        "打开系统通知设置失败，请稍后重试。"
    }
}
