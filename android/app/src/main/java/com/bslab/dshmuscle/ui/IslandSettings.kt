package com.bslab.dshmuscle.ui

import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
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
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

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

    RowGroup(
        title = "通知",
        footer = statusFeedback
            ?: "电脑干活时，通知栏能看到进度并随时中断；有操作等你批准时，可以直接点「拒绝」或「允许一次」。锁屏看不到内容的话，请在系统设置里打开「锁屏显示通知内容」。",
    ) {
        row {
            ListRow(
                "系统通知",
                subtitle = systemSummary.takeIf { it.isNotBlank() },
                subtitleLines = 6,
                value = if (notifEnabled) "已开启" else "去开启",
                valueColor = if (notifEnabled) p.mint else p.amber,
                onClick = { statusFeedback = openAppNotificationSettings(context) },
            )
        }
        row {
            ToggleRow(
                "其他电脑也提醒",
                crossHostAlertsEnabled,
                onCrossHostAlertsChange,
                subtitle = "别的在线电脑等你批准、提问、出错或完成时",
            )
        }
        row {
            ListRow("发一条测试通知", chevron = true, onClick = {
                statusFeedback = if (Notifier.sendTestNotification(context)) "已发出，下拉通知栏或锁屏看看。" else "还没有通知权限，请先在系统设置里打开。"
            })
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
