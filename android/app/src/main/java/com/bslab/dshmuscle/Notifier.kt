package com.bslab.dshmuscle

import android.Manifest
import android.app.KeyguardManager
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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import com.bslab.dshmuscle.data.ANDROID_16_SDK_INT
import com.bslab.dshmuscle.data.AtomicProgressConfig
import com.bslab.dshmuscle.data.AtomicProgressPayload
import com.bslab.dshmuscle.data.AtomicStepDecision
import com.bslab.dshmuscle.data.AtomicTaskKey
import com.bslab.dshmuscle.data.ApprovalDecisionResult
import com.bslab.dshmuscle.data.ApprovalSlotAllocator
import com.bslab.dshmuscle.data.ApprovalToken
import com.bslab.dshmuscle.data.EXTRA_REQUEST_PROMOTED_ONGOING_KEY
import com.bslab.dshmuscle.data.InterruptToken
import com.bslab.dshmuscle.data.LiveTaskPolicy
import com.bslab.dshmuscle.data.LiveTaskUpdateOutcome
import com.bslab.dshmuscle.data.NotificationAction
import com.bslab.dshmuscle.data.NotificationActionDispatcher
import com.bslab.dshmuscle.data.NotificationAlertKind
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
                if (Notifier.isDeviceKeyguardLocked(context)) {
                    // Fail closed: keep the card untouched and do not execute while locked.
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
            Notifier.ACTION_INTERRUPT -> {
                val token = Notifier.readInterruptToken(intent) ?: return
                if (Notifier.isDeviceKeyguardLocked(context)) {
                    return
                }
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
        LocalIslandHost.start(this)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Notifier.clearLiveProgress(this)
        LocalIslandHost.stop(this)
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
    const val EXTRA_HOST_ID = "dsh_host_id"
    const val EXTRA_CONNECTION_GEN = "dsh_connection_gen"
    const val EXTRA_INTERRUPT_RUN_STARTED_AT_MS = "dsh_interrupt_run_started_at_ms"
    const val EXTRA_OPEN_UPDATE = "dsh_open_update"

    const val ACTION_APPROVE_ALLOW = NotificationPrivacyPolicy.ACTION_ALLOW
    const val ACTION_APPROVE_DENY = NotificationPrivacyPolicy.ACTION_DENY
    const val ACTION_APPROVE_ALWAYS = NotificationPrivacyPolicy.ACTION_ALWAYS_LEGACY
    const val ACTION_APPROVE_VIEW = NotificationPrivacyPolicy.ACTION_VIEW
    const val ACTION_APPROVE_MODIFY = NotificationPrivacyPolicy.ACTION_MODIFY
    const val ACTION_WIDGET_OPEN_QUEUE = "com.bslab.dshmuscle.action.WIDGET_OPEN_QUEUE"
    const val ACTION_INTERRUPT = NotificationPrivacyPolicy.ACTION_INTERRUPT

    private const val ID_LIVE_PROGRESS_FINISH = 4
    private const val INTERRUPT_REQUEST_CODE = 9_001
    private const val RECOVER_TAG_PREFIX = "dsh_recover:"

    private const val ID_RECOVER = 30_000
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
        nm.createNotificationChannel(
            NotificationChannel(CH_PROGRESS, "任务实况进度", NotificationManager.IMPORTANCE_LOW).apply {
                description = "解锁后查看 AI 执行步骤、待办进度与运行耗时（锁屏仅显示脱敏摘要）"
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "审批与回复提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "工具审批（解锁后同意一次/拒绝/修改/查看）、提问与任务完成提醒（仅显示脱敏摘要）"
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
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
    ): Notification.Action {
        val builder = Notification.Action.Builder(null as Icon?, label, pendingIntent)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setAuthenticationRequired(true)
        }
        return builder.build()
    }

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
        startedAtMs: Long,
        progressDone: Int,
        progressTotal: Int,
        viewPi: PendingIntent,
    ): Notification.Builder {
        val hasValidTotal = QuickApprovalPolicy.isSafeProgressCountValid(progressDone, progressTotal)
        val safeTitle = QuickApprovalPolicy.formatProgressTitle(progressDone, progressTotal)
        val safeBody = QuickApprovalPolicy.formatProgressBody(progressDone, progressTotal)
        val publicProgress = Notification.Builder(context, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(safeTitle)
            .setContentText(safeBody)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .build()
        val builder = Notification.Builder(context, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(safeTitle)
            .setContentText(safeBody)
            .setContentIntent(viewPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicProgress)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setUsesChronometer(true)
            .setShowWhen(true)
            .setWhen(startedAtMs)

        if (hasValidTotal) {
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
        @Suppress("UNUSED_PARAMETER") title: String,
        @Suppress("UNUSED_PARAMETER") detail: String,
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
        val localCapsuleActive = runCatching {
            LocalIslandHost.isEnabled(context) && LocalIslandHost.isAllowed(context)
        }.getOrDefault(false)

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
     * notification and publicVersion. Actions are strictly "同意一次", "拒绝", and "修改".
     * Body tap and "修改" open the non-exported translucent [NotificationConfirmActivity].
     */
    fun notifyApproval(
        context: Context,
        token: ApprovalToken,
        @Suppress("UNUSED_PARAMETER") sessionTitle: String,
        @Suppress("UNUSED_PARAMETER") reason: String,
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
            .setContentTitle(safe.title)
            .setContentText(safe.body)
            .setContentIntent(contentPi)
            .setAutoCancel(false)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                buildPublicVersion(context, CH_ALERT, NotificationAlertKind.APPROVAL, Notification.CATEGORY_MESSAGE),
            )
            .setCategory(Notification.CATEGORY_MESSAGE)
            .addAction(buildProtectedAction("同意一次", allowPi))
            .addAction(buildProtectedAction("拒绝", denyPi))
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

    fun alert(
        context: Context,
        @Suppress("UNUSED_PARAMETER") title: String,
        @Suppress("UNUSED_PARAMETER") text: String,
        sessionId: String? = null,
        hostId: String? = null,
        kind: NotificationAlertKind = NotificationAlertKind.REPLY,
    ) {
        if (!canPost(context)) return
        val safe = NotificationPrivacyPolicy.publicSummary(kind)
        val id = nextId.getAndIncrement()
        val n = Notification.Builder(context, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(safe.title)
            .setContentText(safe.body)
            .setContentIntent(
                openActivityIntent(
                    context = context,
                    sessionId = sessionId,
                    requestCode = id,
                    hostId = hostId,
                ),
            )
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                buildPublicVersion(context, CH_ALERT, kind, Notification.CATEGORY_MESSAGE),
            )
            .setCategory(Notification.CATEGORY_MESSAGE)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(id, n)
        }
    }
}
