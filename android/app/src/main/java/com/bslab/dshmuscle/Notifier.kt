package com.bslab.dshmuscle

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Commands dispatched directly from lock-screen / shade notification buttons. */
sealed interface NotificationAction {
    data class Approve(
        val eventId: String,
        val sessionId: String,
        val allow: Boolean,
        val alwaysForSession: Boolean,
    ) : NotificationAction

    data class Interrupt(val sessionId: String) : NotificationAction
}

/** In-process event bus connecting [NotificationActionReceiver] to [AppViewModel]. */
object NotificationActionBus {
    private val _actions = MutableSharedFlow<NotificationAction>(extraBufferCapacity = 16)
    val actions: SharedFlow<NotificationAction> = _actions

    fun dispatch(action: NotificationAction) {
        _actions.tryEmit(action)
    }
}

/** Handles one-tap notification actions (Approve / Always Allow / Deny / Interrupt) without unlocking. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val sessionId = intent.getStringExtra(Notifier.EXTRA_SESSION_ID).orEmpty()
        when (action) {
            Notifier.ACTION_APPROVE_ALLOW,
            Notifier.ACTION_APPROVE_ALWAYS,
            Notifier.ACTION_APPROVE_DENY -> {
                val eventId = intent.getStringExtra(Notifier.EXTRA_EVENT_ID).orEmpty()
                if (eventId.isBlank()) return
                Notifier.cancelApproval(context, eventId)
                NotificationActionBus.dispatch(
                    NotificationAction.Approve(
                        eventId = eventId,
                        sessionId = sessionId,
                        allow = action != Notifier.ACTION_APPROVE_DENY,
                        alwaysForSession = action == Notifier.ACTION_APPROVE_ALWAYS,
                    ),
                )
            }
            Notifier.ACTION_INTERRUPT -> {
                if (sessionId.isNotBlank()) {
                    NotificationActionBus.dispatch(NotificationAction.Interrupt(sessionId))
                }
            }
        }
    }
}

/** Keeps the process (and so the encrypted tunnel) alive while backgrounded. */
class LinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val host = intent?.getStringExtra(EXTRA_HOST) ?: "电脑"
        val n = Notifier.buildLinkNotification(this, host)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(Notifier.ID_LINK, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Notifier.ID_LINK, n)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Notifier.clearLiveProgress(this)
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_HOST = "host"

        fun start(context: Context, host: String) {
            val intent = Intent(context, LinkService::class.java).putExtra(EXTRA_HOST, host)
            runCatching { context.startForegroundService(intent) }
        }

        fun stop(context: Context) {
            Notifier.clearLiveProgress(context)
            context.stopService(Intent(context, LinkService::class.java))
        }
    }
}

object Notifier {
    const val CH_LINK = "link"
    const val CH_PROGRESS = "live_progress"
    const val CH_ALERT = "alert"
    const val CH_UPDATE = "app_update"

    const val ID_LINK = 1
    const val ID_LIVE_PROGRESS = 2
    const val ID_APP_UPDATE = 3

    const val EXTRA_SESSION_ID = "dsh_session_id"
    const val EXTRA_EVENT_ID = "dsh_event_id"
    const val EXTRA_OPEN_UPDATE = "dsh_open_update"

    const val ACTION_APPROVE_ALLOW = "com.bslab.dshmuscle.action.APPROVE_ALLOW"
    const val ACTION_APPROVE_ALWAYS = "com.bslab.dshmuscle.action.APPROVE_ALWAYS"
    const val ACTION_APPROVE_DENY = "com.bslab.dshmuscle.action.APPROVE_DENY"
    const val ACTION_INTERRUPT = "com.bslab.dshmuscle.action.INTERRUPT"

    private var nextId = 100

    fun setup(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_LINK, "后台加密连接", NotificationManager.IMPORTANCE_MIN).apply {
                description = "保持与电脑主机的端到端加密隧道在线"
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_PROGRESS, "锁屏任务实况进度", NotificationManager.IMPORTANCE_LOW).apply {
                description = "在锁屏与通知栏实时显示 AI 执行步骤、待办进度与运行耗时"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "审批与回复提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "工具审批（支持通知栏一键允许/拒绝）、提问与任务完成提醒"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_UPDATE, "应用版本更新", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "发现新版本时提醒下载更新，可随时在设置中关闭"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    private fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openActivityIntent(context: Context, sessionId: String?, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (!sessionId.isNullOrBlank()) {
            intent.putExtra(EXTRA_SESSION_ID, sessionId)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun broadcastAction(
        context: Context,
        action: String,
        requestCode: Int,
        sessionId: String?,
        eventId: String? = null,
    ): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java)
            .setAction(action)
            .putExtra(EXTRA_SESSION_ID, sessionId.orEmpty())
        if (!eventId.isNullOrBlank()) {
            intent.putExtra(EXTRA_EVENT_ID, eventId)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun buildAction(
        label: String,
        pendingIntent: PendingIntent,
        allowOnLockScreen: Boolean = true,
    ): Notification.Action {
        val builder = Notification.Action.Builder(null as Icon?, label, pendingIntent)
        if (Build.VERSION.SDK_INT >= 31 && allowOnLockScreen) {
            builder.setAuthenticationRequired(false)
        }
        return builder.build()
    }

    fun buildLinkNotification(context: Context, host: String): Notification =
        Notification.Builder(context, CH_LINK)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("已连接 $host")
            .setContentText("DSH Muscle Go -bslab 正在后台保持端到端加密隧道")
            .setContentIntent(openActivityIntent(context, null, ID_LINK))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()

    /**
     * Posts or updates a persistent lock-screen live progress notification while AI is running.
     * Shows native chronometer timer, determinate todo progress bar (when available), current tool/step,
     * and a one-tap "中断执行" action.
     */
    fun updateLiveProgress(
        context: Context,
        sessionId: String,
        title: String,
        detail: String,
        startedAtMs: Long,
        progressDone: Int = 0,
        progressTotal: Int = 0,
    ) {
        if (!canPost(context)) return
        val interruptPi = broadcastAction(
            context = context,
            action = ACTION_INTERRUPT,
            requestCode = 9001,
            sessionId = sessionId,
        )
        val builder = Notification.Builder(context, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("⚡ 正在执行 · $title")
            .setContentText(detail)
            .setStyle(Notification.BigTextStyle().bigText(detail))
            .setContentIntent(openActivityIntent(context, sessionId, ID_LIVE_PROGRESS))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setUsesChronometer(true)
            .setShowWhen(true)
            .setWhen(startedAtMs)
            .addAction(buildAction("中断执行", interruptPi, allowOnLockScreen = true))

        if (progressTotal > 0) {
            builder.setProgress(progressTotal, progressDone.coerceIn(0, progressTotal), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .notify(ID_LIVE_PROGRESS, builder.build())
        }
    }

    fun clearLiveProgress(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java).cancel(ID_LIVE_PROGRESS)
        }
    }

    private fun approvalNotificationId(eventId: String): Int =
        20_000 + (eventId.hashCode() and 0x7FFF)

    /**
     * Posts a high-priority lock-screen approval notification with one-tap
     * "允许", "始终允许" and "拒绝" buttons usable without unlocking.
     */
    fun notifyApproval(
        context: Context,
        eventId: String,
        sessionId: String,
        sessionTitle: String,
        reason: String,
    ) {
        if (!canPost(context)) return
        val nid = approvalNotificationId(eventId)
        val body = reason.ifBlank { "电脑端请求执行操作，请确认是否放行" }
        val allowPi = broadcastAction(context, ACTION_APPROVE_ALLOW, nid * 3 + 1, sessionId, eventId)
        val alwaysPi = broadcastAction(context, ACTION_APPROVE_ALWAYS, nid * 3 + 2, sessionId, eventId)
        val denyPi = broadcastAction(context, ACTION_APPROVE_DENY, nid * 3 + 3, sessionId, eventId)

        val n = Notification.Builder(context, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("需要批准 · $sessionTitle")
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(openActivityIntent(context, sessionId, nid))
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .addAction(buildAction("允许", allowPi, allowOnLockScreen = true))
            .addAction(buildAction("始终允许", alwaysPi, allowOnLockScreen = true))
            .addAction(buildAction("拒绝", denyPi, allowOnLockScreen = true))
            .build()

        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(nid, n)
        }
    }

    fun cancelApproval(context: Context, eventId: String) {
        runCatching {
            context.getSystemService(NotificationManager::class.java).cancel(approvalNotificationId(eventId))
        }
    }

    fun notifyAppUpdate(context: Context, versionTag: String, summary: String) {
        if (!canPost(context)) return
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_OPEN_UPDATE, true)
        val pi = PendingIntent.getActivity(
            context,
            ID_APP_UPDATE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val body = summary.ifBlank { "点击应用内下载并自动校验一键升级" }
        val n = Notification.Builder(context, CH_UPDATE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("发现新版本 $versionTag")
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_RECOMMENDATION)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(ID_APP_UPDATE, n)
        }
    }

    fun cancelAppUpdate(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java).cancel(ID_APP_UPDATE)
        }
    }

    fun alert(context: Context, title: String, text: String, sessionId: String? = null) {
        if (!canPost(context)) return
        val id = nextId++
        val n = Notification.Builder(context, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openActivityIntent(context, sessionId, id))
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(id, n)
        }
    }
}
