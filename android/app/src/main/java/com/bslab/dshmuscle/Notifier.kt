package com.bslab.dshmuscle

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import com.bslab.dshmuscle.data.ANDROID_16_SDK_INT
import com.bslab.dshmuscle.data.AtomicProgressConfig
import com.bslab.dshmuscle.data.AtomicProgressPayload
import com.bslab.dshmuscle.data.AtomicStepDecision
import com.bslab.dshmuscle.data.AtomicTaskKey
import com.bslab.dshmuscle.data.ApprovalCopy
import com.bslab.dshmuscle.data.ApprovalDecisionResult
import com.bslab.dshmuscle.data.ApprovalSlotAllocator
import com.bslab.dshmuscle.data.ApprovalToken
import com.bslab.dshmuscle.data.CrossHostAlertKind
import com.bslab.dshmuscle.data.EXTRA_REQUEST_PROMOTED_ONGOING_KEY
import com.bslab.dshmuscle.data.InterruptToken
import com.bslab.dshmuscle.data.LiveTaskPolicy
import com.bslab.dshmuscle.data.LiveTaskUpdateOutcome
import com.bslab.dshmuscle.data.NotificationAction
import com.bslab.dshmuscle.data.NotificationActionDispatcher
import com.bslab.dshmuscle.data.NotificationAlertKind
import com.bslab.dshmuscle.data.NotificationFormatter
import com.bslab.dshmuscle.data.NotificationPrivacyPolicy
import com.bslab.dshmuscle.data.QuickApprovalFeedState
import com.bslab.dshmuscle.data.QuickApprovalHandler
import com.bslab.dshmuscle.data.QuickApprovalPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicInteger

/** Direct synchronous bridge connecting notification actions and quick-approval cards to the active [AppViewModel]. */
object NotificationActionBus {
    private val dispatcher = NotificationActionDispatcher()
    private val lock = Any()
    private var currentOwnerId: Long = 0L
    private var quickHandler: QuickApprovalHandler? = null
    private val _quickState = MutableStateFlow(QuickApprovalFeedState())
    val quickApprovalState: StateFlow<QuickApprovalFeedState> = _quickState

    fun register(
        handler: (NotificationAction) -> ApprovalDecisionResult,
        quickApprovalHandler: QuickApprovalHandler? = null,
    ): Long {
        val id = dispatcher.register(handler)
        synchronized(lock) {
            currentOwnerId = id
            quickHandler = quickApprovalHandler
            // Never inherit stale quickApprovalState from a previous owner.
            _quickState.value = QuickApprovalFeedState(hasActiveConsumer = quickApprovalHandler != null)
        }
        LiveTaskHub.resetForNewOwner()
        return id
    }

    fun unregister(ownerId: Long) {
        dispatcher.unregister(ownerId)
        val clearedOwner = synchronized(lock) {
            if (currentOwnerId == ownerId) {
                currentOwnerId = 0L
                quickHandler = null
                _quickState.value = QuickApprovalFeedState(hasActiveConsumer = false)
                true
            } else {
                false
            }
        }
        if (clearedOwner) {
            LiveTaskHub.resetForNewOwner()
        }
    }

    fun updateQuickApprovalState(ownerId: Long, state: QuickApprovalFeedState) {
        synchronized(lock) {
            if (currentOwnerId == ownerId && ownerId != 0L) {
                _quickState.value = state.copy(hasActiveConsumer = true)
            }
        }
    }

    fun currentQuickHandler(): QuickApprovalHandler? = synchronized(lock) { quickHandler }

    fun hasConsumer(): Boolean = dispatcher.hasConsumer()

    fun dispatch(action: NotificationAction): ApprovalDecisionResult = dispatcher.dispatch(action)
}

/**
 * Handles notification action broadcasts on API 31+ where the system enforces
 * `setAuthenticationRequired(true)`. Never cancels an approval card before the host confirms
 * the RPC receipt, and never queues actions into an in-memory buffer when no consumer is alive.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        when (action) {
            Notifier.ACTION_APPROVE_ALWAYS -> {
                // Legacy "always allow" notification buttons are disallowed.
                val token = Notifier.readApprovalToken(intent)
                if (token != null) {
                    Notifier.cancelApproval(context, token)
                    Notifier.notifyRecoverableReminder(
                        context = context,
                        sessionId = token.sessionId,
                        hostId = token.hostId,
                        kind = NotificationAlertKind.EXPIRED,
                    )
                }
            }
            Notifier.ACTION_APPROVE_ALLOW,
            Notifier.ACTION_APPROVE_DENY -> {
                val token = Notifier.readApprovalToken(intent)
                if (token == null) {
                    val sessionId = intent.getStringExtra(Notifier.EXTRA_SESSION_ID).orEmpty()
                    val hostId = intent.getStringExtra(Notifier.EXTRA_HOST_ID)
                    Notifier.notifyRecoverableReminder(
                        context = context,
                        sessionId = sessionId,
                        hostId = hostId,
                        kind = NotificationAlertKind.EXPIRED,
                    )
                    return
                }
                val allow = action == Notifier.ACTION_APPROVE_ALLOW
                val result = NotificationActionBus.dispatch(
                    NotificationAction.Approve(
                        token = token,
                        allow = allow,
                        alwaysForSession = false,
                    ),
                )
                Notifier.handleDispatchOutcomeForApproval(context, token, result)
            }
            Notifier.ACTION_TEST_DISMISS -> {
                Notifier.cancelTestNotification(context)
            }
            Notifier.ACTION_TEST_PHRASE -> {
                val phrase = intent.getStringExtra(Notifier.EXTRA_QUICK_PHRASE).orEmpty().ifBlank { "同意继续" }
                Notifier.sendTestNotification(context = context, replyEcho = "已一键点击「$phrase」")
            }
            Notifier.ACTION_QUICK_PHRASE -> {
                val phrase = intent.getStringExtra(Notifier.EXTRA_QUICK_PHRASE).orEmpty().trim()
                val sessionId = intent.getStringExtra(Notifier.EXTRA_SESSION_ID).orEmpty()
                val hostId = intent.getStringExtra(Notifier.EXTRA_HOST_ID)
                val notifId = intent.getIntExtra(Notifier.EXTRA_NOTIFICATION_ID, -1)
                val origTitle = intent.getStringExtra(Notifier.EXTRA_REPLY_TITLE).orEmpty()
                val origBody = intent.getStringExtra(Notifier.EXTRA_REPLY_BODY).orEmpty()
                if (phrase.isBlank() || sessionId.isBlank()) return
                val result = NotificationActionBus.dispatch(
                    NotificationAction.Reply(
                        sessionId = sessionId,
                        hostId = hostId,
                        text = phrase,
                    ),
                )
                Notifier.updateDirectReplyResult(
                    context = context,
                    notificationId = notifId,
                    title = origTitle,
                    originalBody = origBody,
                    replyText = phrase,
                    sessionId = sessionId,
                    hostId = hostId,
                    accepted = result == ApprovalDecisionResult.ACCEPTED,
                )
            }
            Notifier.ACTION_DISMISS_ALERT -> {
                val notifId = intent.getIntExtra(Notifier.EXTRA_NOTIFICATION_ID, -1)
                if (notifId >= 0) {
                    Notifier.cancelAlertNotification(context, notifId)
                }
            }
            Notifier.ACTION_TEST_REPLY -> {
                val replyText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(Notifier.KEY_DIRECT_REPLY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                Notifier.sendTestNotification(
                    context = context,
                    replyEcho = if (replyText.isNotBlank()) replyText else "（空内容）",
                )
            }
            Notifier.ACTION_DIRECT_REPLY -> {
                val replyText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(Notifier.KEY_DIRECT_REPLY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                val sessionId = intent.getStringExtra(Notifier.EXTRA_SESSION_ID).orEmpty()
                val hostId = intent.getStringExtra(Notifier.EXTRA_HOST_ID)
                val notifId = intent.getIntExtra(Notifier.EXTRA_NOTIFICATION_ID, -1)
                val origTitle = intent.getStringExtra(Notifier.EXTRA_REPLY_TITLE).orEmpty()
                val origBody = intent.getStringExtra(Notifier.EXTRA_REPLY_BODY).orEmpty()
                if (replyText.isBlank() || sessionId.isBlank()) return
                val result = NotificationActionBus.dispatch(
                    NotificationAction.Reply(
                        sessionId = sessionId,
                        hostId = hostId,
                        text = replyText,
                    ),
                )
                Notifier.updateDirectReplyResult(
                    context = context,
                    notificationId = notifId,
                    title = origTitle,
                    originalBody = origBody,
                    replyText = replyText,
                    sessionId = sessionId,
                    hostId = hostId,
                    accepted = result == ApprovalDecisionResult.ACCEPTED,
                )
            }
            Notifier.ACTION_INTERRUPT -> {
                val token = Notifier.readInterruptToken(intent) ?: return
                val result = NotificationActionBus.dispatch(NotificationAction.Interrupt(token))
                if (result == ApprovalDecisionResult.NO_CONSUMER ||
                    result == ApprovalDecisionResult.NO_ACTIVE_CONNECTION
                ) {
                    Notifier.notifyRecoverableReminder(
                        context = context,
                        sessionId = token.sessionId,
                        hostId = token.hostId,
                        kind = NotificationAlertKind.RECOVER,
                    )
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
    const val CH_PROGRESS = "live_progress_v3"
    private const val LEGACY_CH_PROGRESS = "live_progress"
    private const val LEGACY_CH_PROGRESS_V2 = "live_progress_v2"
    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    const val CH_ALERT = "alert_v2"
    private const val LEGACY_CH_ALERT = "alert"
    const val CH_UPDATE = "app_update"

    const val ID_LINK = 1
    const val ID_LIVE_PROGRESS = 2
    const val ID_APP_UPDATE = 3
    private const val ID_TEST_NOTIFICATION = 5

    const val EXTRA_SESSION_ID = "dsh_session_id"
    const val EXTRA_EVENT_ID = "dsh_event_id"
    const val EXTRA_HOST_ID = "dsh_host_id"
    const val EXTRA_ATTENTION_TOKEN = "dsh_attention_token"
    const val EXTRA_OPEN_HOST_ONLY = "dsh_open_host_only"
    const val EXTRA_CONNECTION_GEN = "dsh_connection_gen"
    const val EXTRA_INTERRUPT_RUN_STARTED_AT_MS = "dsh_interrupt_run_started_at_ms"
    const val EXTRA_OPEN_UPDATE = "dsh_open_update"
    const val EXTRA_NOTIFICATION_ID = "dsh_notification_id"
    const val EXTRA_REPLY_TITLE = "dsh_reply_title"
    const val EXTRA_REPLY_BODY = "dsh_reply_body"
    const val EXTRA_QUICK_PHRASE = "dsh_quick_phrase"
    const val KEY_DIRECT_REPLY = "dsh_direct_reply_text"

    const val ACTION_APPROVE_ALLOW = NotificationPrivacyPolicy.ACTION_ALLOW
    const val ACTION_APPROVE_DENY = NotificationPrivacyPolicy.ACTION_DENY
    const val ACTION_APPROVE_ALWAYS = NotificationPrivacyPolicy.ACTION_ALWAYS_LEGACY
    const val ACTION_APPROVE_VIEW = NotificationPrivacyPolicy.ACTION_VIEW
    const val ACTION_APPROVE_MODIFY = NotificationPrivacyPolicy.ACTION_MODIFY
    const val ACTION_WIDGET_OPEN_QUEUE = "com.bslab.dshmuscle.action.WIDGET_OPEN_QUEUE"
    const val ACTION_INTERRUPT = NotificationPrivacyPolicy.ACTION_INTERRUPT
    const val ACTION_DIRECT_REPLY = "com.bslab.dshmuscle.action.DIRECT_REPLY"
    const val ACTION_QUICK_PHRASE = "com.bslab.dshmuscle.action.QUICK_PHRASE"
    const val ACTION_DISMISS_ALERT = "com.bslab.dshmuscle.action.DISMISS_ALERT"
    const val ACTION_TEST_REPLY = "com.bslab.dshmuscle.action.TEST_REPLY"
    const val ACTION_TEST_PHRASE = "com.bslab.dshmuscle.action.TEST_PHRASE"
    const val ACTION_TEST_DISMISS = "com.bslab.dshmuscle.action.TEST_DISMISS"

    private const val ID_LIVE_PROGRESS_FINISH = 4
    private const val INTERRUPT_REQUEST_CODE = 9_001
    private const val RECOVER_TAG_PREFIX = "dsh_recover:"
    private const val CROSS_HOST_TAG_PREFIX = "dsh_cross_host:"

    private const val ID_RECOVER = 30_000
    private const val ID_CROSS_HOST = 32_000
    private val nextId = AtomicInteger(100)
    private val nextRecoverRequestCode = AtomicInteger(31_000)
    private val approvalSlots = ApprovalSlotAllocator()

    fun setup(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_LINK, "后台加密连接", NotificationManager.IMPORTANCE_MIN).apply {
                description = "保持与电脑主机的端到端加密隧道在线"
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            },
        )
        runCatching { nm.deleteNotificationChannel(LEGACY_CH_PROGRESS) }
        runCatching { nm.deleteNotificationChannel(LEGACY_CH_PROGRESS_V2) }
        nm.createNotificationChannel(
            NotificationChannel(CH_PROGRESS, "任务实况进度", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "锁屏与后台显示 AI 真实任务进度与运行耗时，支持直接中断执行"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
            },
        )
        runCatching { nm.deleteNotificationChannel(LEGACY_CH_ALERT) }
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "审批与回复提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "工具审批（锁屏可直接拒绝/允许一次/修改）、提问与任务完成提醒"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_UPDATE, "应用版本更新", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "发现新版本时提醒下载更新，可随时在设置中关闭"
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            },
        )
    }

    internal fun isDeviceKeyguardLocked(context: Context): Boolean {
        val km = context.getSystemService(KeyguardManager::class.java) ?: return true
        return km.isKeyguardLocked || km.isDeviceLocked
    }

    internal fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun isProgressChannelEnabled(context: Context, nm: NotificationManager): Boolean =
        canPost(context) &&
            runCatching {
                nm.areNotificationsEnabled() &&
                    nm.getNotificationChannel(CH_PROGRESS)?.importance?.let {
                        it != NotificationManager.IMPORTANCE_NONE
                    } == true
            }.getOrDefault(false)

    /** Reports whether Android 16+ promoted ongoing (Live Updates) permission is granted. */
    fun canPostPromotedLiveUpdates(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 36) return false
        return runCatching {
            context.getSystemService(NotificationManager::class.java)?.canPostPromotedNotifications() == true
        }.getOrDefault(false)
    }

    private fun buildPublicVersion(
        context: Context,
        channelId: String,
        kind: NotificationAlertKind,
        category: String? = null,
    ): Notification {
        val redacted = NotificationPrivacyPolicy.publicSummary(kind)
        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(redacted.title)
            .setContentText(redacted.body)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
        if (!category.isNullOrBlank()) {
            builder.setCategory(category)
        }
        return builder.build()
    }

    private fun putApprovalExtras(intent: Intent, token: ApprovalToken) {
        intent.putExtra(EXTRA_HOST_ID, token.hostId)
        intent.putExtra(EXTRA_CONNECTION_GEN, token.connectionGen)
        intent.putExtra(EXTRA_SESSION_ID, token.sessionId)
        intent.putExtra(EXTRA_EVENT_ID, token.eventId)
    }

    private fun putInterruptExtras(intent: Intent, token: InterruptToken) {
        intent.putExtra(EXTRA_HOST_ID, token.hostId)
        intent.putExtra(EXTRA_CONNECTION_GEN, token.connectionGen)
        intent.putExtra(EXTRA_SESSION_ID, token.sessionId)
        intent.putExtra(EXTRA_INTERRUPT_RUN_STARTED_AT_MS, token.runStartedAtMs)
    }

    fun readApprovalToken(intent: Intent?): ApprovalToken? {
        if (intent == null) return null
        val hostId = intent.getStringExtra(EXTRA_HOST_ID).orEmpty()
        val connectionGen = intent.getLongExtra(EXTRA_CONNECTION_GEN, 0L)
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID).orEmpty()
        val eventId = intent.getStringExtra(EXTRA_EVENT_ID).orEmpty()
        return ApprovalToken(
            hostId = hostId,
            connectionGen = connectionGen,
            sessionId = sessionId,
            eventId = eventId,
        ).takeIf { it.isValid }
    }

    fun readInterruptToken(intent: Intent?): InterruptToken? {
        if (intent == null) return null
        val hostId = intent.getStringExtra(EXTRA_HOST_ID).orEmpty()
        val connectionGen = intent.getLongExtra(EXTRA_CONNECTION_GEN, 0L)
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID).orEmpty()
        val runStartedAtMs = intent.getLongExtra(EXTRA_INTERRUPT_RUN_STARTED_AT_MS, 0L)
        if (runStartedAtMs <= 0L) return null
        return InterruptToken(
            hostId = hostId,
            connectionGen = connectionGen,
            sessionId = sessionId,
            runStartedAtMs = runStartedAtMs,
        ).takeIf { it.isValid }
    }

    private fun openActivityIntent(
        context: Context,
        sessionId: String?,
        requestCode: Int,
        hostId: String? = null,
        approvalToken: ApprovalToken? = null,
        action: String? = null,
        dataUri: Uri? = null,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (!action.isNullOrBlank()) {
            intent.action = action
        }
        if (dataUri != null) {
            intent.data = dataUri
        }
        if (approvalToken != null) {
            putApprovalExtras(intent, approvalToken)
        } else {
            if (!sessionId.isNullOrBlank()) intent.putExtra(EXTRA_SESSION_ID, sessionId)
            if (!hostId.isNullOrBlank()) intent.putExtra(EXTRA_HOST_ID, hostId)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /**
     * Builds a PendingIntent for sensitive notification actions:
     * - API 31+: broadcast to non-exported [NotificationActionReceiver] with `setAuthenticationRequired(true)`.
     * - API 26-30: activity launch to non-exported [NotificationConfirmActivity], which enforces
     *   `KeyguardManager.requestDismissKeyguard` before dispatching to [NotificationActionBus].
     */
    private fun sensitiveActionIntent(
        context: Context,
        action: String,
        requestCode: Int,
        dataUri: Uri,
        approvalToken: ApprovalToken? = null,
        interruptToken: InterruptToken? = null,
    ): PendingIntent {
        val useBroadcast = NotificationPrivacyPolicy.supportsActionAuthRequired(Build.VERSION.SDK_INT)
        val intent = if (useBroadcast) {
            Intent(context, NotificationActionReceiver::class.java)
        } else {
            Intent(context, NotificationConfirmActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        intent.action = action
        intent.data = dataUri
        if (approvalToken != null) {
            putApprovalExtras(intent, approvalToken)
        }
        if (interruptToken != null) {
            putInterruptExtras(intent, interruptToken)
        }
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return if (useBroadcast) {
            PendingIntent.getBroadcast(context, requestCode, intent, flags)
        } else {
            PendingIntent.getActivity(context, requestCode, intent, flags)
        }
    }

    private fun buildProtectedAction(
        label: String,
        pendingIntent: PendingIntent,
    ): Notification.Action = Notification.Action.Builder(null as Icon?, label, pendingIntent).build()

    fun handleDispatchOutcomeForApproval(
        context: Context,
        token: ApprovalToken,
        result: ApprovalDecisionResult,
    ) {
        when (result) {
            ApprovalDecisionResult.ACCEPTED -> Unit // Wait for confirmed RPC receipt before canceling.
            ApprovalDecisionResult.NO_CONSUMER,
            ApprovalDecisionResult.NO_ACTIVE_CONNECTION -> {
                notifyRecoverableReminder(
                    context = context,
                    sessionId = token.sessionId,
                    hostId = token.hostId,
                    kind = NotificationAlertKind.RECOVER,
                )
            }
            ApprovalDecisionResult.STALE_CONNECTION,
            ApprovalDecisionResult.WRONG_HOST,
            ApprovalDecisionResult.NOT_PENDING -> {
                cancelApproval(context, token)
                notifyRecoverableReminder(
                    context = context,
                    sessionId = token.sessionId,
                    hostId = token.hostId,
                    kind = NotificationAlertKind.EXPIRED,
                )
            }
            ApprovalDecisionResult.SESSION_MISMATCH,
            ApprovalDecisionResult.INVALID_TOKEN,
            ApprovalDecisionResult.ALWAYS_ALLOW_DISALLOWED -> {
                notifyRecoverableReminder(
                    context = context,
                    sessionId = token.sessionId,
                    hostId = token.hostId,
                    kind = NotificationAlertKind.EXPIRED,
                )
            }
            ApprovalDecisionResult.ALREADY_IN_FLIGHT,
            ApprovalDecisionResult.LOCKED_KEYGUARD -> Unit
        }
    }

    fun buildLinkNotification(context: Context, @Suppress("UNUSED_PARAMETER") host: String): Notification {
        val safe = NotificationPrivacyPolicy.publicSummary(NotificationAlertKind.LINK)
        return Notification.Builder(context, CH_LINK)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(safe.title)
            .setContentText(safe.body)
            .setContentIntent(openActivityIntent(context, null, ID_LINK))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setGroup("dsh_service_link")
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setPublicVersion(buildPublicVersion(context, CH_LINK, NotificationAlertKind.LINK, Notification.CATEGORY_SERVICE))
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    /** Launches the non-exported translucent quick approval card with non-sensitive token IDs only. */
    private fun openQuickCardIntent(
        context: Context,
        approvalToken: ApprovalToken,
        action: String,
        requestCode: Int,
        dataUri: Uri,
    ): PendingIntent {
        val intent = Intent(context, NotificationConfirmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .setAction(action)
            .setData(dataUri)
        putApprovalExtras(intent, approvalToken)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /**
     * Posts or updates a persistent live progress notification while AI is running.
     * Displays count-only progress and determinate progress bar when a valid total is available;
     * never includes session titles, tool names, todo text, or reply snippets.
     */
    private fun buildPlainProgressBuilder(
        context: Context,
        hostId: String,
        connectionGen: Long,
        sessionId: String,
        title: String,
        detail: String,
        startedAtMs: Long,
        progressDone: Int,
        progressTotal: Int,
        viewPi: PendingIntent,
    ): Notification.Builder {
        val hasValidTotal = QuickApprovalPolicy.isSafeProgressCountValid(progressDone, progressTotal)
        val fallbackTitle = QuickApprovalPolicy.formatProgressTitle(progressDone, progressTotal)
        val fallbackBody = QuickApprovalPolicy.formatProgressBody(progressDone, progressTotal)
        val cleanTitle = title.trim().replace(Regex("\\s+"), " ").take(48)
        val displayTitle = when {
            cleanTitle.isNotBlank() && hasValidTotal -> "$cleanTitle · $progressDone/$progressTotal"
            cleanTitle.isNotBlank() -> cleanTitle
            else -> fallbackTitle
        }
        val displayBody = detail.trim().replace(Regex("\\s+"), " ").take(120).ifBlank { fallbackBody }

        val builder = Notification.Builder(context, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(displayTitle)
            .setContentText(displayBody)
            .setContentIntent(viewPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setGroup("dsh_live_progress")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setUsesChronometer(true)
            .setShowWhen(true)
            .setWhen(startedAtMs)

        if (Build.VERSION.SDK_INT >= 36) {
            val shortChip = QuickApprovalPolicy.formatProgressShortChip(progressDone, progressTotal)
            builder.setShortCriticalText(shortChip)
            builder.addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
            val progressStyle = Notification.ProgressStyle().apply {
                if (hasValidTotal) {
                    addProgressSegment(Notification.ProgressStyle.Segment(progressTotal))
                    setProgress(progressDone)
                    setStyledByProgress(true)
                } else {
                    setProgressIndeterminate(true)
                }
            }
            builder.setStyle(progressStyle)
        } else if (hasValidTotal) {
            builder.setProgress(progressTotal, progressDone, false)
        } else {
            builder.setProgress(0, 0, true)
        }

        val interruptToken = InterruptToken(
            hostId = hostId,
            connectionGen = connectionGen,
            sessionId = sessionId,
            runStartedAtMs = startedAtMs,
        )
        if (interruptToken.isValid && interruptToken.runStartedAtMs > 0L) {
            val interruptPi = sensitiveActionIntent(
                context = context,
                action = ACTION_INTERRUPT,
                requestCode = INTERRUPT_REQUEST_CODE,
                dataUri = Uri.parse(interruptToken.actionUriString()),
                interruptToken = interruptToken,
            )
            builder.addAction(buildProtectedAction("中断执行", interruptPi))
        }
        return builder
    }

    private fun postAtomicFinish(
        context: Context,
        nm: NotificationManager,
        config: AtomicProgressConfig,
        payload: AtomicProgressPayload,
        previousKey: AtomicTaskKey?,
    ) {
        runCatching {
            val finishUri = Uri.parse(
                "dshmuscle://progress-finish/${Uri.encode(previousKey?.hostId.orEmpty())}/${previousKey?.connectionGen ?: 0L}/${Uri.encode(previousKey?.sessionId.orEmpty())}",
            )
            val finishPi = openActivityIntent(
                context = context,
                sessionId = previousKey?.sessionId,
                requestCode = ID_LIVE_PROGRESS_FINISH,
                hostId = previousKey?.hostId?.takeIf { it.isNotBlank() },
                dataUri = finishUri,
            )
            val endBuilder = Notification.Builder(context, CH_PROGRESS)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(payload.title)
                .setContentText(payload.content)
                .setContentIntent(finishPi)
                .setOngoing(false)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setCategory(Notification.CATEGORY_PROGRESS)
            if (VivoAtomicProgress.attachExtras(
                    context = context,
                    builder = endBuilder,
                    config = config,
                    operation = payload.operation,
                    title = payload.title,
                    content = payload.content,
                    viewPendingIntent = finishPi,
                )
            ) {
                nm.notify(ID_LIVE_PROGRESS, endBuilder.build())
            }
        }
    }

    @Synchronized
    fun updateLiveProgress(
        context: Context,
        hostId: String,
        connectionGen: Long,
        sessionId: String,
        title: String,
        detail: String,
        startedAtMs: Long,
        progressDone: Int = 0,
        progressTotal: Int = 0,
        isSelectedActiveTask: Boolean = false,
    ) {
        val outcome = LiveTaskHub.update(
            hostId = hostId,
            connectionGen = connectionGen,
            sessionId = sessionId,
            done = progressDone,
            total = progressTotal,
            selected = isSelectedActiveTask,
        )
        val nm = context.getSystemService(NotificationManager::class.java)
        val channelReady = nm != null && isProgressChannelEnabled(context, nm)
        val localCapsuleActive = false

        val accepted = when (outcome) {
            LiveTaskUpdateOutcome.IgnoredStale -> return
            is LiveTaskUpdateOutcome.ClearedInvalid -> {
                if (nm != null) {
                    val previousKey = VivoAtomicProgress.activeKey()
                    val finishPayload = VivoAtomicProgress.finishActive(connectionGen)
                    val atomicConfig = if (finishPayload != null) VivoAtomicProgress.resolveConfig(context) else null
                    if (finishPayload != null && atomicConfig != null && channelReady) {
                        postAtomicFinish(context, nm, atomicConfig, finishPayload, previousKey)
                    }
                    runCatching { nm.cancel(ID_LIVE_PROGRESS) }
                }
                return
            }
            is LiveTaskUpdateOutcome.Accepted -> outcome
        }

        val snap = accepted.snapshot
        if (localCapsuleActive && VivoAtomicProgress.activeKey() != null) {
            val previousKey = VivoAtomicProgress.activeKey()
            val finishPayload = VivoAtomicProgress.finishActive(snap.connectionGen)
            val prevConfig = if (finishPayload != null) VivoAtomicProgress.resolveConfig(context) else null
            if (finishPayload != null && prevConfig != null && nm != null && channelReady) {
                postAtomicFinish(context, nm, prevConfig, finishPayload, previousKey)
            }
        }

        val atomicConfig = if (!localCapsuleActive) VivoAtomicProgress.resolveConfig(context) else null
        val step = if (atomicConfig != null) {
            if (VivoAtomicProgress.isStaleGen(snap.connectionGen)) {
                return
            }
            VivoAtomicProgress.decideProgress(
                hostId = snap.hostId,
                connectionGen = snap.connectionGen,
                sessionId = snap.sessionId,
                done = snap.done,
                total = snap.total,
                isSelectedActiveTask = snap.selected,
            )
        } else {
            AtomicStepDecision.PlainOnly
        }
        if (step is AtomicStepDecision.IgnoredStale || step is AtomicStepDecision.IgnoredDuplicate) {
            return
        }
        if (nm == null || !channelReady) {
            if (step is AtomicStepDecision.Emit) {
                VivoAtomicProgress.resetActiveOnly()
            }
            return
        }

        if (atomicConfig != null) {
            when (step) {
                is AtomicStepDecision.FinishOnly ->
                    postAtomicFinish(context, nm, atomicConfig, step.finishPrevious, step.previousKey)
                is AtomicStepDecision.Emit -> step.finishPrevious?.let { prev ->
                    postAtomicFinish(context, nm, atomicConfig, prev, step.previousKey)
                }
                else -> Unit
            }
        }

        val viewPi = openActivityIntent(
            context = context,
            sessionId = snap.sessionId,
            requestCode = ID_LIVE_PROGRESS,
            hostId = snap.hostId.takeIf { it.isNotBlank() },
        )
        val builder = buildPlainProgressBuilder(
            context = context,
            hostId = snap.hostId,
            connectionGen = snap.connectionGen,
            sessionId = snap.sessionId,
            title = title,
            detail = detail,
            startedAtMs = startedAtMs,
            progressDone = snap.done,
            progressTotal = snap.total,
            viewPi = viewPi,
        )

        var attachedAtomic = false
        if (atomicConfig != null && step is AtomicStepDecision.Emit) {
            attachedAtomic = VivoAtomicProgress.attachExtras(
                context = context,
                builder = builder,
                config = atomicConfig,
                operation = step.current.operation,
                title = step.current.title,
                content = step.current.content,
                viewPendingIntent = viewPi,
            )
            if (!attachedAtomic) {
                VivoAtomicProgress.resetActiveOnly()
            }
        }

        val systemCanPostPromoted = if (Build.VERSION.SDK_INT >= ANDROID_16_SDK_INT) {
            runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)
        } else {
            false
        }
        val shouldPromote = LiveTaskPolicy.shouldRequestPromotedOngoing(
            sdkInt = Build.VERSION.SDK_INT,
            isSelectedActiveTask = snap.selected,
            hostId = snap.hostId,
            connectionGen = snap.connectionGen,
            expectedCurrentGen = accepted.currentGen,
            sessionId = snap.sessionId,
            done = snap.done,
            total = snap.total,
            localCapsuleActive = localCapsuleActive,
            usingVivoAtomic = attachedAtomic,
            systemCanPostPromoted = systemCanPostPromoted,
        )

        var attachedPromoted = false
        var activeBuilder = builder
        if (shouldPromote && Build.VERSION.SDK_INT >= ANDROID_16_SDK_INT) {
            val shortText = LiveTaskPolicy.formatShortCriticalText(snap.done, snap.total)
            attachedPromoted = runCatching {
                builder.addExtras(
                    Bundle().apply {
                        putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING_KEY, true)
                    },
                )
                if (shortText.isNotEmpty()) {
                    builder.setShortCriticalText(shortText)
                }
                true
            }.getOrDefault(false)
            if (!attachedPromoted) {
                activeBuilder = buildPlainProgressBuilder(
                    context = context,
                    hostId = snap.hostId,
                    connectionGen = snap.connectionGen,
                    sessionId = snap.sessionId,
                    title = title,
                    detail = detail,
                    startedAtMs = startedAtMs,
                    progressDone = snap.done,
                    progressTotal = snap.total,
                    viewPi = viewPi,
                )
            }
        }

        val posted = runCatching { nm.notify(ID_LIVE_PROGRESS, activeBuilder.build()) }.isSuccess
        if (!posted && (attachedAtomic || attachedPromoted)) {
            if (attachedAtomic) {
                VivoAtomicProgress.resetActiveOnly()
            }
            val fallbackBuilder = buildPlainProgressBuilder(
                context = context,
                hostId = snap.hostId,
                connectionGen = snap.connectionGen,
                sessionId = snap.sessionId,
                title = title,
                detail = detail,
                startedAtMs = startedAtMs,
                progressDone = snap.done,
                progressTotal = snap.total,
                viewPi = viewPi,
            )
            runCatching { nm.notify(ID_LIVE_PROGRESS, fallbackBuilder.build()) }
        }
    }

    @Synchronized
    fun clearLiveProgress(context: Context, expectedGen: Long? = null) {
        if (!LiveTaskHub.clear(expectedGen)) return
        val nm = context.getSystemService(NotificationManager::class.java)
        val previousKey = VivoAtomicProgress.activeKey()
        val finishPayload = VivoAtomicProgress.finishActive(expectedGen)
        val atomicConfig = if (finishPayload != null) VivoAtomicProgress.resolveConfig(context) else null
        if (nm != null && finishPayload != null && atomicConfig != null && isProgressChannelEnabled(context, nm)) {
            postAtomicFinish(context, nm, atomicConfig, finishPayload, previousKey)
        }
        if (nm != null) {
            runCatching { nm.cancel(ID_LIVE_PROGRESS) }
        }
    }

    /**
     * Posts a high-priority approval notification using safe redacted copy in both the primary
     * notification and publicVersion. Actions are strictly "拒绝", "允许一次" and "修改",
     * in the same order as inside the app.
     * Body tap and "修改" open the non-exported translucent [NotificationConfirmActivity].
     */
    fun notifyApproval(
        context: Context,
        token: ApprovalToken,
        sessionTitle: String,
        reason: String,
    ): Boolean {
        if (!canPost(context) || !token.isValid) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        val channelEnabled = runCatching {
            nm.areNotificationsEnabled() &&
                nm.getNotificationChannel(CH_ALERT)?.importance?.let {
                    it != NotificationManager.IMPORTANCE_NONE
                } == true
        }.getOrDefault(false)
        if (!channelEnabled) return false
        val safe = NotificationPrivacyPolicy.publicSummary(NotificationAlertKind.APPROVAL)
        val cleanSession = sessionTitle.trim().replace(Regex("\\s+"), " ").take(36)
        val displayTitle = if (cleanSession.isNotBlank()) "待审批 · $cleanSession" else safe.title
        val displayBody = reason.trim().replace(Regex("\\s+"), " ").take(160).ifBlank { safe.body }
        val slot = approvalSlots.getOrAllocate(token)
        val allowPi = sensitiveActionIntent(
            context = context,
            action = ACTION_APPROVE_ALLOW,
            requestCode = slot.allowRequestCode,
            dataUri = Uri.parse(token.actionUriString(ACTION_APPROVE_ALLOW)),
            approvalToken = token,
        )
        val denyPi = sensitiveActionIntent(
            context = context,
            action = ACTION_APPROVE_DENY,
            requestCode = slot.denyRequestCode,
            dataUri = Uri.parse(token.actionUriString(ACTION_APPROVE_DENY)),
            approvalToken = token,
        )
        val modifyPi = openQuickCardIntent(
            context = context,
            approvalToken = token,
            action = ACTION_APPROVE_MODIFY,
            requestCode = slot.viewRequestCode,
            dataUri = Uri.parse(token.actionUriString(ACTION_APPROVE_MODIFY)),
        )
        val contentPi = openQuickCardIntent(
            context = context,
            approvalToken = token,
            action = ACTION_APPROVE_VIEW,
            requestCode = slot.contentRequestCode,
            dataUri = Uri.parse(token.actionUriString("content")),
        )

        val n = Notification.Builder(context, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(displayTitle)
            .setContentText(displayBody)
            .setStyle(Notification.BigTextStyle().bigText(displayBody))
            .setContentIntent(contentPi)
            .setAutoCancel(false)
            .setGroup("dsh_approval_${slot.notificationId}")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .addAction(buildProtectedAction(ApprovalCopy.DENY, denyPi))
            .addAction(buildProtectedAction(ApprovalCopy.ALLOW_ONCE, allowPi))
            .addAction(buildProtectedAction("修改", modifyPi))
            .build()

        return runCatching {
            nm.notify(token.notificationTag(), slot.notificationId, n)
        }.isSuccess
    }

    fun cancelApproval(context: Context, token: ApprovalToken) {
        val slot = approvalSlots.remove(token)
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (slot != null) {
                nm.cancel(token.notificationTag(), slot.notificationId)
            }
            val targetTag = token.notificationTag()
            nm.activeNotifications
                ?.filter { it.tag == targetTag }
                ?.forEach { nm.cancel(it.tag, it.id) }
        }
    }

    fun cancelApprovals(context: Context, tokens: Collection<ApprovalToken>) {
        tokens.forEach { cancelApproval(context, it) }
    }

    fun cancelAllApprovals(context: Context) {
        val tracked = approvalSlots.drainAll()
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            tracked.forEach { (token, slot) ->
                nm.cancel(token.notificationTag(), slot.notificationId)
            }
            nm.activeNotifications
                ?.filter { it.tag?.startsWith(ApprovalToken.TAG_PREFIX) == true }
                ?.forEach { nm.cancel(it.tag, it.id) }
        }
    }

    fun notifyRecoverableReminder(
        context: Context,
        sessionId: String,
        hostId: String?,
        kind: NotificationAlertKind = NotificationAlertKind.RECOVER,
    ) {
        if (!canPost(context)) return
        val safe = NotificationPrivacyPolicy.publicSummary(kind)
        val reqCode = nextRecoverRequestCode.getAndIncrement()
        val tag = "$RECOVER_TAG_PREFIX${hostId.orEmpty()}:${sessionId.ifBlank { "none" }}"
        val contentPi = openActivityIntent(
            context = context,
            sessionId = sessionId.takeIf { it.isNotBlank() },
            requestCode = reqCode,
            hostId = hostId?.takeIf { it.isNotBlank() },
            dataUri = Uri.parse("dshmuscle://recover/${Uri.encode(hostId.orEmpty())}/${Uri.encode(sessionId)}/$reqCode"),
        )
        val n = Notification.Builder(context, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(safe.title)
            .setContentText(safe.body)
            .setContentIntent(contentPi)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                buildPublicVersion(context, CH_ALERT, kind, Notification.CATEGORY_REMINDER),
            )
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(tag, ID_RECOVER, n)
        }
    }

    fun notifyAppUpdate(
        context: Context,
        versionTag: String,
        summary: String,
    ) {
        if (!canPost(context)) return
        val safeVersion = com.bslab.dshmuscle.data.AppUpdater.sanitizeNotificationText(versionTag, maxChars = 24)
        val safeTitle = if (safeVersion.isNotBlank()) "发现新版本 $safeVersion" else "发现新版本"
        val safeBody = com.bslab.dshmuscle.data.AppUpdater.sanitizeNotificationText(summary, maxChars = 80)
            .ifBlank { "点击应用内下载并查看更新内容" }
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_OPEN_UPDATE, true)
        val pi = PendingIntent.getActivity(
            context,
            ID_APP_UPDATE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(context, CH_UPDATE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(safeTitle)
            .setContentText(safeBody)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                buildPublicVersion(context, CH_UPDATE, NotificationAlertKind.UPDATE, Notification.CATEGORY_RECOMMENDATION),
            )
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

    /** Posts a high-priority cross-host alert notification that switches directly to the target computer when tapped. */
    fun notifyCrossHostAlert(
        context: Context,
        hostId: String,
        hostName: String,
        title: String,
        body: String,
        attentionToken: String?,
        kind: CrossHostAlertKind,
        tagKey: String,
    ): Boolean {
        if (!canPost(context) || hostId.isBlank()) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        val channelEnabled = runCatching {
            nm.areNotificationsEnabled() &&
                nm.getNotificationChannel(CH_ALERT)?.importance?.let {
                    it != NotificationManager.IMPORTANCE_NONE
                } == true
        }.getOrDefault(false)
        if (!channelEnabled) return false

        val cleanTagKey = tagKey.ifBlank { kind.name.lowercase() }
        val tag = "$CROSS_HOST_TAG_PREFIX$hostId:$cleanTagKey"
        val reqCode = 40_000 + (tag.hashCode() and 0x3FFF)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .setData(Uri.parse("dshmuscle://cross-host/${Uri.encode(hostId)}/${Uri.encode(cleanTagKey)}"))
            .putExtra(EXTRA_HOST_ID, hostId)
            .putExtra(EXTRA_OPEN_HOST_ONLY, true)
        if (!attentionToken.isNullOrBlank()) {
            intent.putExtra(EXTRA_ATTENTION_TOKEN, attentionToken)
        }
        val pi = PendingIntent.getActivity(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val subTag = when (kind) {
            CrossHostAlertKind.APPROVAL_NEEDED -> "$hostName · 待审批"
            CrossHostAlertKind.QUESTION_NEEDED -> "$hostName · 待提问"
            CrossHostAlertKind.TURN_FAILED -> "$hostName · 任务失败"
            CrossHostAlertKind.TURN_COMPLETED -> "$hostName · 已完成"
        }
        val safeTitle = title.trim().ifBlank { subTag }.take(60)
        val safeBody = body.trim().ifBlank { "点击切换到该电脑查看详情" }.take(160)
        val n = Notification.Builder(context, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(BRAND_NOTIFICATION_COLOR)
            .setSubText(subTag)
            .setContentTitle(safeTitle)
            .setContentText(safeBody)
            .setStyle(Notification.BigTextStyle().bigText(safeBody))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setGroup("dsh_cross_host_$hostId")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .build()
        return runCatching {
            nm.notify(tag, ID_CROSS_HOST, n)
        }.isSuccess
    }

    fun cancelCrossHostAlerts(context: Context, hostId: String) {
        if (hostId.isBlank()) return
        val prefix = "$CROSS_HOST_TAG_PREFIX$hostId:"
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return@runCatching
            nm.activeNotifications
                ?.filter { it.tag?.startsWith(prefix) == true }
                ?.forEach { nm.cancel(it.tag, it.id) }
        }
    }

    private fun buildDirectReplyAction(
        context: Context,
        action: String,
        requestCode: Int,
        label: String,
        hint: String,
        sessionId: String? = null,
        hostId: String? = null,
        notificationId: Int = -1,
        origTitle: String? = null,
        origBody: String? = null,
    ): Notification.Action {
        val remoteInput = RemoteInput.Builder(KEY_DIRECT_REPLY)
            .setLabel(hint)
            .build()
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            this.action = action
            if (!sessionId.isNullOrBlank()) putExtra(EXTRA_SESSION_ID, sessionId)
            if (!hostId.isNullOrBlank()) putExtra(EXTRA_HOST_ID, hostId)
            if (notificationId >= 0) putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            if (!origTitle.isNullOrBlank()) putExtra(EXTRA_REPLY_TITLE, origTitle)
            if (!origBody.isNullOrBlank()) putExtra(EXTRA_REPLY_BODY, origBody)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(context, requestCode, intent, flags)
        return Notification.Action.Builder(null as Icon?, label, pi)
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()
    }

    private const val BRAND_NOTIFICATION_COLOR = 0xFF15597F.toInt()

    private fun applyMessageStyle(
        builder: Notification.Builder,
        senderName: String,
        messageText: String,
        replyEcho: String? = null,
        subTag: String? = null,
    ) {
        builder.setColor(BRAND_NOTIFICATION_COLOR)
        if (!subTag.isNullOrBlank()) {
            builder.setSubText(subTag)
        }
        val cleanMsg = NotificationFormatter.cleanMarkdown(messageText, maxChars = 140)
            .ifBlank { messageText.trim().take(140) }
        val combined = if (!replyEcho.isNullOrBlank()) {
            "$cleanMsg\n已回复：${replyEcho.trim().take(80)}"
        } else {
            cleanMsg
        }
        builder.setContentTitle(senderName.ifBlank { "DSH 助手" })
        builder.setContentText(cleanMsg)
        builder.setStyle(
            Notification.BigTextStyle()
                .bigText(combined)
                .setBigContentTitle(senderName.ifBlank { "DSH 助手" }),
        )
    }

    private fun buildQuickPhraseAction(
        context: Context,
        requestCode: Int,
        label: String,
        phrase: String,
        sessionId: String,
        hostId: String?,
        notificationId: Int,
        origTitle: String,
        origBody: String,
    ): Notification.Action {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_QUICK_PHRASE
            putExtra(EXTRA_QUICK_PHRASE, phrase)
            putExtra(EXTRA_SESSION_ID, sessionId)
            if (!hostId.isNullOrBlank()) putExtra(EXTRA_HOST_ID, hostId)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            putExtra(EXTRA_REPLY_TITLE, origTitle)
            putExtra(EXTRA_REPLY_BODY, origBody)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return buildProtectedAction(label, pi)
    }

    fun sendTestNotification(context: Context, replyEcho: String? = null): Boolean {
        if (!canPost(context)) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!nm.areNotificationsEnabled()) return false
        val agreePi = PendingIntent.getBroadcast(
            context,
            ID_TEST_NOTIFICATION + 10,
            Intent(context, NotificationActionReceiver::class.java).apply {
                action = ACTION_TEST_PHRASE
                putExtra(EXTRA_QUICK_PHRASE, "同意继续")
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val denyPi = PendingIntent.getBroadcast(
            context,
            ID_TEST_NOTIFICATION + 11,
            Intent(context, NotificationActionReceiver::class.java).apply {
                action = ACTION_TEST_PHRASE
                putExtra(EXTRA_QUICK_PHRASE, "拒绝")
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val dismissPi = PendingIntent.getBroadcast(
            context,
            ID_TEST_NOTIFICATION,
            Intent(context, NotificationActionReceiver::class.java).apply {
                action = ACTION_TEST_DISMISS
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val body = if (replyEcho.isNullOrBlank()) {
            "直接点下方「拒绝」「同意继续」或「关闭」，原地响应不跳转窗口。"
        } else {
            "原地一键操作成功（未跳回应用窗口），点「关闭」即可收起。"
        }
        val builder = Notification.Builder(context, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("DSH 通知一键操作测试")
            .setContentText(if (replyEcho.isNullOrBlank()) body else replyEcho)
            .setAutoCancel(false)
            .setOnlyAlertOnce(replyEcho != null)
            .setGroup("dsh_test_notification")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .addAction(buildProtectedAction("拒绝", denyPi))
            .addAction(buildProtectedAction("同意继续", agreePi))
            .addAction(buildProtectedAction("关闭", dismissPi))
        applyMessageStyle(
            builder = builder,
            senderName = "DSH 通知一键操作测试",
            messageText = body,
            replyEcho = replyEcho,
        )
        return runCatching {
            nm.notify(ID_TEST_NOTIFICATION, builder.build())
        }.isSuccess
    }

    fun cancelTestNotification(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(ID_TEST_NOTIFICATION)
        }
    }

    fun cancelAlertNotification(context: Context, notificationId: Int) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
        }
    }

    private fun buildDismissAlertAction(context: Context, notificationId: Int): Notification.Action {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_DISMISS_ALERT
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            notificationId + 20_000,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return buildProtectedAction("关闭", pi)
    }

    fun updateDirectReplyResult(
        context: Context,
        notificationId: Int,
        title: String,
        originalBody: String,
        replyText: String,
        sessionId: String,
        hostId: String?,
        accepted: Boolean,
    ) {
        if (notificationId < 0 || !canPost(context)) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val displayTitle = title.ifBlank { "DSH 回复" }
        val statusEcho = if (accepted) replyText else "发送失败（未连接电脑）：$replyText"
        val builder = Notification.Builder(context, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(displayTitle)
            .setContentText(if (accepted) "已发送：$replyText" else "未连接电脑，点此打开应用重发")
            .setContentIntent(
                openActivityIntent(
                    context = context,
                    sessionId = sessionId,
                    requestCode = notificationId,
                    hostId = hostId,
                ),
            )
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setGroup("dsh_reply_$notificationId")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_MESSAGE)
        if (accepted) {
            builder.addAction(
                buildDirectReplyAction(
                    context = context,
                    action = ACTION_DIRECT_REPLY,
                    requestCode = notificationId + 10_000,
                    label = "继续回复",
                    hint = "继续发消息给电脑…",
                    sessionId = sessionId,
                    hostId = hostId,
                    notificationId = notificationId,
                    origTitle = displayTitle,
                    origBody = originalBody.ifBlank { "已发送" },
                ),
            )
            builder.addAction(buildDismissAlertAction(context, notificationId))
        }
        applyMessageStyle(
            builder = builder,
            senderName = displayTitle,
            messageText = originalBody.ifBlank { "电脑端消息" },
            replyEcho = statusEcho,
        )
        runCatching { nm.notify(notificationId, builder.build()) }
    }

    fun alert(
        context: Context,
        title: String,
        text: String,
        sessionId: String? = null,
        hostId: String? = null,
        kind: NotificationAlertKind = NotificationAlertKind.REPLY,
    ) {
        if (!canPost(context)) return
        val safe = NotificationPrivacyPolicy.publicSummary(kind)
        val defaultTag = when (kind) {
            NotificationAlertKind.REPLY -> "回复完成"
            NotificationAlertKind.APPROVAL -> "需要确认"
            else -> "DSH"
        }
        val (displayTitle, subTag) = NotificationFormatter.splitTitleAndTag(title, safe.title, defaultTag)
        val displayBody = NotificationFormatter.cleanMarkdown(text, maxChars = 140).ifBlank { safe.body }
        val id = nextId.getAndIncrement()
        val builder = Notification.Builder(context, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(BRAND_NOTIFICATION_COLOR)
            .setSubText(subTag)
            .setContentTitle(displayTitle)
            .setContentText(displayBody)
            .setContentIntent(
                openActivityIntent(
                    context = context,
                    sessionId = sessionId,
                    requestCode = id,
                    hostId = hostId,
                ),
            )
            .setAutoCancel(true)
            .setGroup("dsh_reply_$id")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_MESSAGE)
        if (!sessionId.isNullOrBlank()) {
            builder.addAction(
                buildQuickPhraseAction(
                    context = context,
                    requestCode = id + 30_000,
                    label = "同意继续",
                    phrase = "同意，继续",
                    sessionId = sessionId,
                    hostId = hostId,
                    notificationId = id,
                    origTitle = displayTitle,
                    origBody = displayBody,
                ),
            )
            builder.addAction(
                buildDirectReplyAction(
                    context = context,
                    action = ACTION_DIRECT_REPLY,
                    requestCode = id + 10_000,
                    label = "快捷回复",
                    hint = "直接在通知栏回复电脑…",
                    sessionId = sessionId,
                    hostId = hostId,
                    notificationId = id,
                    origTitle = displayTitle,
                    origBody = displayBody,
                ),
            )
            builder.addAction(buildDismissAlertAction(context, id))
        }
        applyMessageStyle(
            builder = builder,
            senderName = displayTitle,
            messageText = displayBody,
            subTag = subTag,
        )
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(id, builder.build())
        }
    }
}
