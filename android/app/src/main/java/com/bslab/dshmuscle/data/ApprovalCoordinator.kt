package com.bslab.dshmuscle.data

import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Uniquely identifies an approval request bound to one host and connection generation. */
data class ApprovalToken(
    val hostId: String,
    val connectionGen: Long,
    val sessionId: String,
    val eventId: String,
) {
    val isValid: Boolean
        get() = hostId.isNotBlank() && connectionGen > 0L && sessionId.isNotBlank() && eventId.isNotBlank()

    fun stableKey(): String =
        "${hostId.length}:$hostId|$connectionGen|${sessionId.length}:$sessionId|${eventId.length}:$eventId"

    fun digestHex(): String = sha256Hex(stableKey())

    fun notificationTag(): String = "$TAG_PREFIX${digestHex()}"

    fun actionUriString(action: String): String =
        "dshmuscle://approval-action/$action/${digestHex()}"

    companion object {
        const val TAG_PREFIX = "dsh_approval:"

        internal fun sha256Hex(input: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            val out = CharArray(bytes.size * 2)
            val hex = "0123456789abcdef"
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                out[i * 2] = hex[v ushr 4]
                out[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(out)
        }
    }
}

/** Uniquely identifies a live-progress interrupt button bound to one host, connection generation, session, and run round. */
data class InterruptToken(
    val hostId: String,
    val connectionGen: Long,
    val sessionId: String,
    val runStartedAtMs: Long = 0L,
) {
    val isValid: Boolean
        get() = hostId.isNotBlank() && connectionGen > 0L && sessionId.isNotBlank()

    fun stableKey(): String =
        if (runStartedAtMs > 0L) {
            "${hostId.length}:$hostId|$connectionGen|${sessionId.length}:$sessionId|$runStartedAtMs"
        } else {
            "${hostId.length}:$hostId|$connectionGen|${sessionId.length}:$sessionId"
        }

    fun actionUriString(): String =
        "dshmuscle://interrupt-action/${ApprovalToken.sha256Hex(stableKey())}"
}

/** Commands dispatched from notification actions or non-exported unlocked confirmation activity. */
sealed interface NotificationAction {
    data class Approve(
        val token: ApprovalToken,
        val allow: Boolean,
        val alwaysForSession: Boolean = false,
    ) : NotificationAction

    data class Interrupt(
        val token: InterruptToken,
    ) : NotificationAction

    data class Reply(
        val sessionId: String,
        val hostId: String?,
        val text: String,
    ) : NotificationAction
}

/** Synchronous outcome of attempting to accept a notification or UI approval action. */
enum class ApprovalDecisionResult {
    ACCEPTED,
    INVALID_TOKEN,
    NO_ACTIVE_CONNECTION,
    NO_CONSUMER,
    STALE_CONNECTION,
    WRONG_HOST,
    NOT_PENDING,
    SESSION_MISMATCH,
    ALREADY_IN_FLIGHT,
    LOCKED_KEYGUARD,
    ALWAYS_ALLOW_DISALLOWED,
}

/**
 * Interprets the host response to `$events/result` for approvals.
 * `answerRemoteEvent` may return null/empty both on success and when the pending event is already
 * gone, so empty responses are treated as [SUBMITTED_UNCONFIRMED] (never as explicit confirmation
 * sufficient to enable session-wide "always allow").
 */
enum class ApprovalRpcOutcome {
    EXPLICIT_CONFIRMED,
    SUBMITTED_UNCONFIRMED,
    EXPLICIT_FAILED,
}

data class ParsedApprovalReceipt(
    val outcome: ApprovalRpcOutcome,
    val detail: String? = null,
)

object ApprovalReceiptParser {
    private val BOOLEAN_KEYS = listOf("ok", "accepted", "applied", "confirmed", "success", "resolved", "handled")
    private val CONFIRM_BOOLEAN_KEYS = listOf("ok", "accepted", "applied", "confirmed", "success")
    private val STATUS_KEYS = listOf("status", "state", "result", "outcome", "kind")
    private val FAILURE_WORDS = setOf(
        "error",
        "failed",
        "failure",
        "expired",
        "stale",
        "cancelled",
        "canceled",
        "missing",
        "not_found",
        "not-found",
        "already_resolved",
        "already-resolved",
        "already_handled",
        "already-handled",
        "rejected",
        "denied",
        "invalid",
        "ignored",
        "noop",
        "unknown",
    )
    private val CONFIRM_WORDS = setOf(
        "ok",
        "accepted",
        "applied",
        "confirmed",
        "success",
        "succeeded",
        "completed",
        "resolved",
        "answered",
    )

    fun parse(raw: Any?): ParsedApprovalReceipt {
        if (raw == null || raw === JSONObject.NULL) {
            return ParsedApprovalReceipt(ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED)
        }
        return when (raw) {
            is Boolean -> ParsedApprovalReceipt(
                if (raw) ApprovalRpcOutcome.EXPLICIT_CONFIRMED else ApprovalRpcOutcome.EXPLICIT_FAILED,
            )
            is String -> parseString(raw)
            is JSONObject -> parseObject(raw)
            else -> ParsedApprovalReceipt(ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED)
        }
    }

    private fun parseString(raw: String): ParsedApprovalReceipt {
        val norm = raw.trim().lowercase()
        return when {
            norm.isEmpty() -> ParsedApprovalReceipt(ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED)
            norm in FAILURE_WORDS -> ParsedApprovalReceipt(ApprovalRpcOutcome.EXPLICIT_FAILED, raw.trim())
            norm in CONFIRM_WORDS -> ParsedApprovalReceipt(ApprovalRpcOutcome.EXPLICIT_CONFIRMED, raw.trim())
            else -> ParsedApprovalReceipt(ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED)
        }
    }

    private fun parseObject(obj: JSONObject): ParsedApprovalReceipt {
        // Explicit failures always win over any other field.
        if (obj.has("error") && !obj.isNull("error")) {
            val errObj = obj.optJSONObject("error")
            val msg = errObj?.optString("message")?.takeIf { it.isNotBlank() }
                ?: obj.optString("error").takeIf { it.isNotBlank() && it != "null" }
            return ParsedApprovalReceipt(ApprovalRpcOutcome.EXPLICIT_FAILED, msg)
        }
        for (key in BOOLEAN_KEYS) {
            if (obj.has(key) && !obj.isNull(key) && obj.opt(key) == false) {
                val msg = obj.optString("message").takeIf { it.isNotBlank() }
                    ?: obj.optString("reason").takeIf { it.isNotBlank() }
                return ParsedApprovalReceipt(ApprovalRpcOutcome.EXPLICIT_FAILED, msg ?: "$key=false")
            }
        }
        for (key in STATUS_KEYS) {
            if (obj.has(key) && !obj.isNull(key)) {
                val v = obj.opt(key)
                if (v is String) {
                    val norm = v.trim().lowercase()
                    if (norm in FAILURE_WORDS) {
                        val msg = obj.optString("message").takeIf { it.isNotBlank() } ?: v.trim()
                        return ParsedApprovalReceipt(ApprovalRpcOutcome.EXPLICIT_FAILED, msg)
                    }
                }
            }
        }

        // Explicit positive confirmation required to enable always-allow.
        for (key in CONFIRM_BOOLEAN_KEYS) {
            if (obj.has(key) && !obj.isNull(key) && obj.opt(key) == true) {
                return ParsedApprovalReceipt(ApprovalRpcOutcome.EXPLICIT_CONFIRMED)
            }
        }
        for (key in STATUS_KEYS) {
            if (obj.has(key) && !obj.isNull(key)) {
                val v = obj.opt(key)
                if (v is String && v.trim().lowercase() in CONFIRM_WORDS) {
                    return ParsedApprovalReceipt(ApprovalRpcOutcome.EXPLICIT_CONFIRMED)
                }
            }
        }

        return ParsedApprovalReceipt(ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED)
    }
}

/** Result returned to the coordinator when a non-approval action is requested. */
data class NonApprovalStartResult(
    val result: ApprovalDecisionResult,
    val clientId: String? = null,
    val connectionGen: Long = 0L,
    val hostId: String? = null,
    val attemptId: Long = 0L,
)

enum class NotificationAlertKind {
    LINK,
    PROGRESS,
    APPROVAL,
    QUESTION,
    REPLY,
    UPDATE,
    RECOVER,
    EXPIRED,
    SUBMITTED_UNCONFIRMED,
}

data class RedactedNotificationText(
    val title: String,
    val body: String,
)

/** Centralized lock-screen privacy and action policy shared by Notifier and unit tests. */
object NotificationPrivacyPolicy {
    const val ACTION_ALLOW = "com.bslab.dshmuscle.action.APPROVE_ALLOW"
    const val ACTION_DENY = "com.bslab.dshmuscle.action.APPROVE_DENY"
    const val ACTION_ALWAYS_LEGACY = "com.bslab.dshmuscle.action.APPROVE_ALWAYS"
    const val ACTION_VIEW = "com.bslab.dshmuscle.action.APPROVE_VIEW"
    const val ACTION_MODIFY = "com.bslab.dshmuscle.action.APPROVE_MODIFY"
    const val ACTION_INTERRUPT = "com.bslab.dshmuscle.action.INTERRUPT"

    val allowedApprovalNotificationActions: Set<String> = setOf(
        ACTION_ALLOW,
        ACTION_DENY,
        ACTION_MODIFY,
        ACTION_VIEW,
    )

    fun supportsActionAuthRequired(sdkInt: Int): Boolean = sdkInt >= 31

    fun usesActivityUnlockFallback(sdkInt: Int): Boolean = sdkInt in 26..30

    fun requiresUnlockForAction(sdkInt: Int): Boolean = sdkInt >= 26

    /** Safe generic summaries used for BOTH default notification body and lock-screen publicVersion. */
    fun publicSummary(kind: NotificationAlertKind): RedactedNotificationText = when (kind) {
        NotificationAlertKind.LINK -> RedactedNotificationText(
            title = "DSH Muscle Go",
            body = "后台连接运行中",
        )
        NotificationAlertKind.PROGRESS -> RedactedNotificationText(
            title = "任务执行中",
            body = "正在后台处理任务，解锁后打开应用查看详情",
        )
        NotificationAlertKind.APPROVAL -> RedactedNotificationText(
            title = "需要确认",
            body = "有一项操作等待处理，解锁后可同意一次、拒绝、修改或查看详情",
        )
        NotificationAlertKind.QUESTION -> RedactedNotificationText(
            title = "收到新提问",
            body = "解锁后打开应用查看并回复",
        )
        NotificationAlertKind.REPLY -> RedactedNotificationText(
            title = "任务提醒",
            body = "有一条新回复，解锁后打开应用查看",
        )
        NotificationAlertKind.UPDATE -> RedactedNotificationText(
            title = "应用提醒",
            body = "发现新版本，解锁后打开应用查看",
        )
        NotificationAlertKind.RECOVER -> RedactedNotificationText(
            title = "需要重新确认",
            body = "请解锁并重新打开应用确认操作",
        )
        NotificationAlertKind.EXPIRED -> RedactedNotificationText(
            title = "操作已失效",
            body = "该请求已过期或已处理，解锁后打开应用查看最新状态",
        )
        NotificationAlertKind.SUBMITTED_UNCONFIRMED -> RedactedNotificationText(
            title = "已提交，等待电脑确认",
            body = "请求已发出但未收到明确确认，请在应用内刷新核对，勿重复提交",
        )
    }
}

/**
 * Allocates collision-free notification IDs and PendingIntent request codes per [ApprovalToken].
 * Reuses the slot only for the exact same token key; distinct tokens always get distinct IDs,
 * tags, and request codes.
 */
data class ApprovalNotificationSlot(
    val notificationId: Int,
    val allowRequestCode: Int,
    val denyRequestCode: Int,
    val viewRequestCode: Int,
    val contentRequestCode: Int,
)

class ApprovalSlotAllocator(
    startNotificationId: Int = 20_000,
    startRequestCode: Int = 100_000,
) {
    private val nextNotificationId = AtomicInteger(startNotificationId)
    private val nextRequestCode = AtomicInteger(startRequestCode)
    private val lock = Any()
    private val slots = LinkedHashMap<String, Pair<ApprovalToken, ApprovalNotificationSlot>>()

    fun getOrAllocate(token: ApprovalToken): ApprovalNotificationSlot {
        val key = token.stableKey()
        synchronized(lock) {
            slots[key]?.let { return it.second }
            val created = ApprovalNotificationSlot(
                notificationId = nextNotificationId.getAndIncrement(),
                allowRequestCode = nextRequestCode.getAndIncrement(),
                denyRequestCode = nextRequestCode.getAndIncrement(),
                viewRequestCode = nextRequestCode.getAndIncrement(),
                contentRequestCode = nextRequestCode.getAndIncrement(),
            )
            slots[key] = token to created
            return created
        }
    }

    fun get(token: ApprovalToken): ApprovalNotificationSlot? = synchronized(lock) {
        slots[token.stableKey()]?.second
    }

    fun remove(token: ApprovalToken): ApprovalNotificationSlot? = synchronized(lock) {
        slots.remove(token.stableKey())?.second
    }

    fun drainAll(): List<Pair<ApprovalToken, ApprovalNotificationSlot>> = synchronized(lock) {
        val list = slots.values.toList()
        slots.clear()
        list
    }
}

/**
 * Direct synchronous bridge from non-exported receivers / confirmation activity to the active
 * consumer. Intentionally has NO in-memory replay queue so actions are never silently dropped or
 * falsely acknowledged when no consumer is alive.
 */
class NotificationActionDispatcher {
    private val lock = Any()
    private var ownerId: Long = 0L
    private var consumer: ((NotificationAction) -> ApprovalDecisionResult)? = null

    fun register(handler: (NotificationAction) -> ApprovalDecisionResult): Long = synchronized(lock) {
        val id = ++ownerId
        consumer = handler
        id
    }

    fun unregister(id: Long) = synchronized(lock) {
        if (ownerId == id) {
            consumer = null
        }
    }

    fun hasConsumer(): Boolean = synchronized(lock) { consumer != null }

    fun dispatch(action: NotificationAction): ApprovalDecisionResult {
        val handler = synchronized(lock) { consumer } ?: return ApprovalDecisionResult.NO_CONSUMER
        return handler(action)
    }
}

/** In-flight approval attempt pinned to its originating host, connection generation, and event. */
data class InFlightApproval(
    val attemptId: Long,
    val token: ApprovalToken,
    val allow: Boolean,
    val alwaysForSession: Boolean,
    val isAutoApprove: Boolean,
    val clientId: String,
    val isModifyReject: Boolean = false,
)

data class ApprovalSnapshot(
    val hostId: String?,
    val linkEpoch: Long,
    val connectionGen: Long,
    val linkOnline: Boolean,
    val clientId: String?,
    val requests: List<HostRequest>,
    val tokensByEventId: Map<String, ApprovalToken>,
    val autoApproveSessions: Set<String>,
    val inFlightApprovalIds: Set<String>,
)

data class ConnectionResetResult(
    val hostId: String?,
    val linkEpoch: Long,
    val connectionGen: Long,
    val tokensToCancel: List<ApprovalToken>,
)

sealed interface RegisterRequestResult {
    data object Ignored : RegisterRequestResult
    data class Show(
        val req: HostRequest,
        val token: ApprovalToken?,
    ) : RegisterRequestResult

    data class AutoApprove(
        val req: HostRequest.Approval,
        val token: ApprovalToken,
    ) : RegisterRequestResult
}

data class CancelEventResult(
    val matched: Boolean,
    val tokenToCancel: ApprovalToken?,
    val snapshot: ApprovalSnapshot,
)

sealed interface StartApprovalResult {
    data class Rejected(val reason: ApprovalDecisionResult) : StartApprovalResult
    data class Started(val entry: InFlightApproval) : StartApprovalResult
}

sealed interface FinishApprovalResult {
    data class StaleIgnored(val token: ApprovalToken) : FinishApprovalResult
    data class AlreadyCancelled(
        val token: ApprovalToken,
        val cancelNotification: Boolean,
        val snapshot: ApprovalSnapshot,
    ) : FinishApprovalResult

    data class Succeeded(
        val token: ApprovalToken,
        val confirmed: Boolean,
        val enabledAlwaysAllow: Boolean,
        val alwaysAllowRejectedUnconfirmed: Boolean,
        val cancelNotification: Boolean,
        val snapshot: ApprovalSnapshot,
        val revertedAutoApprove: Boolean = false,
    ) : FinishApprovalResult

    data class Failed(
        val token: ApprovalToken,
        val revertedAutoApprove: Boolean,
        val keepNotification: Boolean,
        val snapshot: ApprovalSnapshot,
    ) : FinishApprovalResult
}

/**
 * Pure-Kotlin, thread-safe coordinator enforcing reliable approval semantics:
 * - [linkEpoch] tracks one host connection lifecycle (`beginConnection` / `onDisconnectedOrCleared`);
 *   event-stream `ready` resets do NOT invalidate [linkEpoch].
 * - [connectionGen] tracks event-stream / approval generations (seeded above zero so cold restarts
 *   cannot collide with prior process notification tokens).
 * - Already processed/cancelled `(hostId, sessionId, eventId)` requests are rejected if redelivered.
 * - `finishApproval` strictly verifies `inFlight[eventId] === entry` and matching token identity.
 * - Enabling "always allow" requires [ApprovalRpcOutcome.EXPLICIT_CONFIRMED]; empty/unconfirmed
 *   responses submit only the single decision and keep manual approval.
 * - Explicit failure responses never count as success, preserve the pending card, and roll back
 *   session auto-approval.
 */
class ApprovalCoordinator(
    initialGeneration: Long = uniqueSeed(),
) {
    private val lock = Any()
    private val attemptSeq = AtomicLong(1L)
    private val linkEpochSeq = AtomicLong(0L)
    private var hostId: String? = null
    private var linkEpoch: Long = 0L
    private var connectionGen: Long = initialGeneration.coerceAtLeast(1L)
    private var linkOnline: Boolean = false
    private var clientId: String? = null
    private val pending = LinkedHashMap<String, HostRequest>()
    private val tokensByEventId = LinkedHashMap<String, ApprovalToken>()
    private val inFlight = LinkedHashMap<String, InFlightApproval>()
    private val inFlightNonApprovals = LinkedHashMap<String, Long>()
    private val autoApproveSessions = LinkedHashSet<String>()
    private val processedKeys = LinkedHashSet<String>()
    private val unconfirmedInGen = LinkedHashSet<String>()

    fun beginConnection(newHostId: String): ConnectionResetResult = synchronized(lock) {
        val oldTokens = tokensByEventId.values.toList()
        val hostChanged = hostId != newHostId
        linkEpoch = linkEpochSeq.incrementAndGet()
        connectionGen += 1L
        hostId = newHostId
        linkOnline = false
        clientId = null
        pending.clear()
        tokensByEventId.clear()
        inFlight.clear()
        inFlightNonApprovals.clear()
        autoApproveSessions.clear()
        unconfirmedInGen.clear()
        if (hostChanged) {
            processedKeys.clear()
        }
        ConnectionResetResult(
            hostId = hostId,
            linkEpoch = linkEpoch,
            connectionGen = connectionGen,
            tokensToCancel = oldTokens,
        )
    }

    fun markOnline(expectedLinkEpoch: Long, expectedHostId: String): Boolean = synchronized(lock) {
        if (expectedLinkEpoch != linkEpoch || hostId != expectedHostId) return@synchronized false
        linkOnline = true
        true
    }

    /**
     * Called on each `$events` `ready` frame or stream close. Advances [connectionGen] so
     * notification actions created for an earlier event generation immediately become stale,
     * while preserving [linkEpoch] so an in-progress `connect()` keeps initializing normally.
     */
    fun onEventStreamReady(newClientId: String?, expectedLinkEpoch: Long? = null): ConnectionResetResult? =
        synchronized(lock) {
            if (expectedLinkEpoch != null && expectedLinkEpoch != linkEpoch) return@synchronized null
            val oldTokens = tokensByEventId.values.toList()
            connectionGen += 1L
            clientId = newClientId?.takeIf { it.isNotBlank() }
            pending.clear()
            tokensByEventId.clear()
            inFlight.clear()
            inFlightNonApprovals.clear()
            autoApproveSessions.clear()
            unconfirmedInGen.clear()
            ConnectionResetResult(
                hostId = hostId,
                linkEpoch = linkEpoch,
                connectionGen = connectionGen,
                tokensToCancel = oldTokens,
            )
        }

    fun onDisconnectedOrCleared(newHostId: String? = null): ConnectionResetResult = synchronized(lock) {
        val oldTokens = tokensByEventId.values.toList()
        val hostChanged = hostId != newHostId
        linkEpoch = linkEpochSeq.incrementAndGet()
        connectionGen += 1L
        hostId = newHostId
        linkOnline = false
        clientId = null
        pending.clear()
        tokensByEventId.clear()
        inFlight.clear()
        inFlightNonApprovals.clear()
        autoApproveSessions.clear()
        unconfirmedInGen.clear()
        if (hostChanged || newHostId == null) {
            processedKeys.clear()
        }
        ConnectionResetResult(
            hostId = hostId,
            linkEpoch = linkEpoch,
            connectionGen = connectionGen,
            tokensToCancel = oldTokens,
        )
    }

    fun registerIncomingRequest(req: HostRequest, expectedGen: Long): RegisterRequestResult = synchronized(lock) {
        val currentHost = hostId ?: return@synchronized RegisterRequestResult.Ignored
        if (expectedGen != connectionGen) return@synchronized RegisterRequestResult.Ignored
        val dedupKey = processedKey(currentHost, req.sessionId, req.eventId)
        if (dedupKey in processedKeys || dedupKey in unconfirmedInGen) {
            return@synchronized RegisterRequestResult.Ignored
        }
        val existing = pending[req.eventId]
        if (existing != null) {
            // Do not overwrite an active pending or in-flight request with duplicate/conflicting eventId.
            return@synchronized RegisterRequestResult.Ignored
        }

        pending[req.eventId] = req
        if (req is HostRequest.Approval) {
            val token = ApprovalToken(
                hostId = currentHost,
                connectionGen = connectionGen,
                sessionId = req.sessionId,
                eventId = req.eventId,
            )
            tokensByEventId[req.eventId] = token
            if (req.sessionId in autoApproveSessions && linkOnline && !clientId.isNullOrBlank()) {
                return@synchronized RegisterRequestResult.AutoApprove(req = req, token = token)
            }
            return@synchronized RegisterRequestResult.Show(req = req, token = token)
        }
        RegisterRequestResult.Show(req = req, token = null)
    }

    fun cancelByEventId(eventId: String, expectedGen: Long): CancelEventResult = synchronized(lock) {
        if (expectedGen != connectionGen) {
            return@synchronized CancelEventResult(matched = false, tokenToCancel = null, snapshot = snapshotLocked())
        }
        val removedReq = pending.remove(eventId)
        val removedToken = tokensByEventId.remove(eventId)
        inFlight.remove(eventId)
        inFlightNonApprovals.remove(eventId)
        val currentHost = hostId
        if (currentHost != null && removedReq != null) {
            recordProcessedLocked(currentHost, removedReq.sessionId, removedReq.eventId)
        } else if (removedToken != null) {
            recordProcessedLocked(removedToken.hostId, removedToken.sessionId, removedToken.eventId)
        }
        CancelEventResult(
            matched = removedReq != null || removedToken != null,
            tokenToCancel = removedToken,
            snapshot = snapshotLocked(),
        )
    }

    /** Invalidate all entry points, including buttons on already posted notifications. */
    fun removeSession(sessionId: String, expectedGen: Long): List<ApprovalToken> = synchronized(lock) {
        if (expectedGen != connectionGen || sessionId.isBlank()) return@synchronized emptyList()
        autoApproveSessions.remove(sessionId)
        pending.values.filter { it.sessionId == sessionId }.mapNotNull { request ->
            cancelByEventId(request.eventId, expectedGen).tokenToCancel
        }
    }

    fun tryStartApproval(
        token: ApprovalToken,
        allow: Boolean,
        alwaysForSession: Boolean,
        fromNotification: Boolean,
        isKeyguardLocked: Boolean,
        isModifyReject: Boolean = false,
    ): StartApprovalResult = synchronized(lock) {
        if (fromNotification && alwaysForSession) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.ALWAYS_ALLOW_DISALLOWED)
        }
        if (fromNotification && isKeyguardLocked) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.LOCKED_KEYGUARD)
        }
        if (!token.isValid) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.INVALID_TOKEN)
        }
        val currentHost = hostId
        val cid = clientId
        if (currentHost == null || !linkOnline || cid.isNullOrBlank()) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.NO_ACTIVE_CONNECTION)
        }
        if (token.hostId != currentHost) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.WRONG_HOST)
        }
        if (token.connectionGen != connectionGen) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.STALE_CONNECTION)
        }
        val key = processedKey(token.hostId, token.sessionId, token.eventId)
        if (key in processedKeys || key in unconfirmedInGen) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.NOT_PENDING)
        }
        val req = pending[token.eventId] as? HostRequest.Approval
            ?: return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.NOT_PENDING)
        if (req.sessionId != token.sessionId) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.SESSION_MISMATCH)
        }
        val activeToken = tokensByEventId[token.eventId]
        if (activeToken != token) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.STALE_CONNECTION)
        }
        if (token.eventId in inFlight) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.ALREADY_IN_FLIGHT)
        }

        val entry = InFlightApproval(
            attemptId = attemptSeq.getAndIncrement(),
            token = token,
            allow = allow && !isModifyReject,
            alwaysForSession = allow && alwaysForSession && !fromNotification && !isModifyReject,
            isAutoApprove = false,
            clientId = cid,
            isModifyReject = isModifyReject,
        )
        inFlight[token.eventId] = entry
        StartApprovalResult.Started(entry)
    }

    fun tryStartAutoApproval(token: ApprovalToken): StartApprovalResult = synchronized(lock) {
        if (!token.isValid) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.INVALID_TOKEN)
        }
        val currentHost = hostId
        val cid = clientId
        if (currentHost == null || !linkOnline || cid.isNullOrBlank()) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.NO_ACTIVE_CONNECTION)
        }
        if (token.hostId != currentHost) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.WRONG_HOST)
        }
        if (token.connectionGen != connectionGen) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.STALE_CONNECTION)
        }
        if (processedKey(token.hostId, token.sessionId, token.eventId) in processedKeys) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.NOT_PENDING)
        }
        val req = pending[token.eventId] as? HostRequest.Approval
            ?: return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.NOT_PENDING)
        if (req.sessionId != token.sessionId) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.SESSION_MISMATCH)
        }
        if (tokensByEventId[token.eventId] != token) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.STALE_CONNECTION)
        }
        if (token.sessionId !in autoApproveSessions) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.NOT_PENDING)
        }
        if (token.eventId in inFlight) {
            return@synchronized StartApprovalResult.Rejected(ApprovalDecisionResult.ALREADY_IN_FLIGHT)
        }

        val entry = InFlightApproval(
            attemptId = attemptSeq.getAndIncrement(),
            token = token,
            allow = true,
            alwaysForSession = false,
            isAutoApprove = true,
            clientId = cid,
        )
        inFlight[token.eventId] = entry
        StartApprovalResult.Started(entry)
    }

    fun finishApproval(
        entry: InFlightApproval,
        outcome: ApprovalRpcOutcome,
    ): FinishApprovalResult = synchronized(lock) {
        if (entry.token.connectionGen != connectionGen || entry.token.hostId != hostId) {
            return@synchronized FinishApprovalResult.StaleIgnored(entry.token)
        }
        val activeEntry = inFlight[entry.token.eventId]
        if (activeEntry !== entry) {
            return@synchronized FinishApprovalResult.StaleIgnored(entry.token)
        }
        inFlight.remove(entry.token.eventId)

        val stillPending = pending[entry.token.eventId] as? HostRequest.Approval
        val activeToken = tokensByEventId[entry.token.eventId]
        if (stillPending == null || stillPending.sessionId != entry.token.sessionId || activeToken != entry.token) {
            return@synchronized FinishApprovalResult.AlreadyCancelled(
                token = entry.token,
                cancelNotification = activeToken == null || activeToken == entry.token,
                snapshot = snapshotLocked(),
            )
        }

        when (outcome) {
            ApprovalRpcOutcome.EXPLICIT_CONFIRMED -> {
                pending.remove(entry.token.eventId)
                tokensByEventId.remove(entry.token.eventId)
                recordProcessedLocked(entry.token.hostId, entry.token.sessionId, entry.token.eventId)
                val enabledAlways = entry.allow && entry.alwaysForSession && !entry.isAutoApprove
                if (enabledAlways) {
                    autoApproveSessions.add(entry.token.sessionId)
                }
                FinishApprovalResult.Succeeded(
                    token = entry.token,
                    confirmed = true,
                    enabledAlwaysAllow = enabledAlways,
                    alwaysAllowRejectedUnconfirmed = false,
                    cancelNotification = true,
                    snapshot = snapshotLocked(),
                )
            }
            ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED -> {
                // Remove from active pending for THIS generation to prevent blind duplicate resend,
                // but do NOT record in processedKeys so the host may redeliver after reconnect if
                // it is still genuinely pending. Never keep session auto-approval on empty receipt.
                pending.remove(entry.token.eventId)
                tokensByEventId.remove(entry.token.eventId)
                unconfirmedInGen.add(processedKey(entry.token.hostId, entry.token.sessionId, entry.token.eventId))
                val revertedAuto = if (entry.isAutoApprove) {
                    autoApproveSessions.remove(entry.token.sessionId)
                } else {
                    false
                }
                val rejectedAlways = entry.allow && entry.alwaysForSession && !entry.isAutoApprove
                FinishApprovalResult.Succeeded(
                    token = entry.token,
                    confirmed = false,
                    enabledAlwaysAllow = false,
                    alwaysAllowRejectedUnconfirmed = rejectedAlways,
                    cancelNotification = true,
                    snapshot = snapshotLocked(),
                    revertedAutoApprove = revertedAuto,
                )
            }
            ApprovalRpcOutcome.EXPLICIT_FAILED -> {
                val revertedAuto = if (entry.isAutoApprove) {
                    autoApproveSessions.remove(entry.token.sessionId)
                } else {
                    false
                }
                FinishApprovalResult.Failed(
                    token = entry.token,
                    revertedAutoApprove = revertedAuto,
                    keepNotification = true,
                    snapshot = snapshotLocked(),
                )
            }
        }
    }

    fun tryStartNonApproval(eventId: String): NonApprovalStartResult = synchronized(lock) {
        val currentHost = hostId
        val cid = clientId
        if (currentHost == null || !linkOnline || cid.isNullOrBlank()) {
            return@synchronized NonApprovalStartResult(ApprovalDecisionResult.NO_ACTIVE_CONNECTION)
        }
        val req = pending[eventId]
        if (req == null || req is HostRequest.Approval) {
            return@synchronized NonApprovalStartResult(ApprovalDecisionResult.NOT_PENDING)
        }
        if (eventId in inFlightNonApprovals) {
            return@synchronized NonApprovalStartResult(ApprovalDecisionResult.ALREADY_IN_FLIGHT)
        }
        val attemptId = attemptSeq.getAndIncrement()
        inFlightNonApprovals[eventId] = attemptId
        NonApprovalStartResult(
            result = ApprovalDecisionResult.ACCEPTED,
            clientId = cid,
            connectionGen = connectionGen,
            hostId = currentHost,
            attemptId = attemptId,
        )
    }

    fun finishNonApproval(
        eventId: String,
        expectedGen: Long,
        expectedHostId: String,
        attemptId: Long,
        succeeded: Boolean,
    ): ApprovalSnapshot? = synchronized(lock) {
        if (expectedGen != connectionGen || expectedHostId != hostId) return@synchronized null
        val activeAttempt = inFlightNonApprovals[eventId]
        if (activeAttempt != attemptId) return@synchronized null
        inFlightNonApprovals.remove(eventId)
        if (succeeded) {
            val removed = pending.remove(eventId)
            if (removed != null) {
                recordProcessedLocked(expectedHostId, removed.sessionId, removed.eventId)
            }
        }
        snapshotLocked()
    }

    fun nextClientForWaterfall(expectedGen: Long): String? = synchronized(lock) {
        if (expectedGen != connectionGen || !linkOnline) return@synchronized null
        clientId?.takeIf { it.isNotBlank() }
    }

    fun validateInterrupt(token: InterruptToken, isKeyguardLocked: Boolean): ApprovalDecisionResult =
        synchronized(lock) {
            if (isKeyguardLocked) return@synchronized ApprovalDecisionResult.LOCKED_KEYGUARD
            if (!token.isValid) return@synchronized ApprovalDecisionResult.INVALID_TOKEN
            val currentHost = hostId
            if (currentHost == null || !linkOnline) {
                return@synchronized ApprovalDecisionResult.NO_ACTIVE_CONNECTION
            }
            if (token.hostId != currentHost) {
                return@synchronized ApprovalDecisionResult.WRONG_HOST
            }
            if (token.connectionGen != connectionGen) {
                return@synchronized ApprovalDecisionResult.STALE_CONNECTION
            }
            ApprovalDecisionResult.ACCEPTED
        }

    fun disableAutoApprove(sessionId: String): ApprovalSnapshot = synchronized(lock) {
        autoApproveSessions.remove(sessionId)
        snapshotLocked()
    }

    fun tokenFor(eventId: String): ApprovalToken? = synchronized(lock) {
        tokensByEventId[eventId]
    }

    fun currentLinkEpoch(): Long = synchronized(lock) { linkEpoch }

    fun currentConnectionGen(): Long = synchronized(lock) { connectionGen }

    fun currentHostId(): String? = synchronized(lock) { hostId }

    fun snapshot(): ApprovalSnapshot = synchronized(lock) { snapshotLocked() }

    private fun processedKey(hostId: String, sessionId: String, eventId: String): String =
        "${hostId.length}:$hostId|${sessionId.length}:$sessionId|${eventId.length}:$eventId"

    private fun recordProcessedLocked(hostId: String, sessionId: String, eventId: String) {
        processedKeys.add(processedKey(hostId, sessionId, eventId))
        while (processedKeys.size > MAX_PROCESSED_KEYS) {
            val iter = processedKeys.iterator()
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            } else {
                break
            }
        }
    }

    private fun snapshotLocked(): ApprovalSnapshot = ApprovalSnapshot(
        hostId = hostId,
        linkEpoch = linkEpoch,
        connectionGen = connectionGen,
        linkOnline = linkOnline,
        clientId = clientId,
        requests = pending.values.toList(),
        tokensByEventId = tokensByEventId.toMap(),
        autoApproveSessions = autoApproveSessions.toSet(),
        inFlightApprovalIds = inFlight.keys.toSet(),
    )

    companion object {
        private const val MAX_PROCESSED_KEYS = 512
        private val processCounter = AtomicLong(1L)

        /** Generates a strictly positive, non-zero seed that increases across cold restarts. */
        fun uniqueSeed(nowMs: Long = System.currentTimeMillis(), persistedFloor: Long = 0L): Long {
            val timeSeed = (nowMs.coerceAtLeast(1L) shl 10) and 0x3FFF_FFFF_FFFF_FFFFL
            val base = maxOf(timeSeed, persistedFloor.coerceAtLeast(0L) + 1_024L, 1_024L)
            return base + processCounter.getAndIncrement()
        }
    }
}
