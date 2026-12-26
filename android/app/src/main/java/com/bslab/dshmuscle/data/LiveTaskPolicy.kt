package com.bslab.dshmuscle.data

internal const val EXTRA_REQUEST_PROMOTED_ONGOING_KEY = "android.requestPromotedOngoing"
internal const val ANDROID_16_SDK_INT = 36
internal const val LIVE_PROGRESS_TEXT_THROTTLE_MS = 1200L
internal const val LIVE_PROGRESS_COUNT_COALESCE_MS = 250L

internal data class LiveTaskSnapshot(
    val hostId: String,
    val connectionGen: Long,
    val sessionId: String,
    val done: Int,
    val total: Int,
    val selected: Boolean,
)

internal data class LiveTaskRunKey(
    val hostId: String,
    val connectionGen: Long,
    val sessionId: String,
    val startedAtMs: Long,
)

internal data class LiveProgressRecord(
    val hostId: String,
    val connectionGen: Long,
    val sessionId: String,
    val selected: Boolean,
    val done: Int,
    val total: Int,
    val startedAtMs: Long,
    val lastPushMs: Long,
)

internal sealed interface LiveProgressSyncDecision {
    data class PushNow(val startedAtMs: Long, val resetTimer: Boolean) : LiveProgressSyncDecision
    data class Defer(val delayMs: Long) : LiveProgressSyncDecision
    data object Skip : LiveProgressSyncDecision
}

internal enum class SystemLiveTaskStatus {
    PERMISSION_DENIED,
    CHANNEL_DISABLED,
    UNSUPPORTED_OS,
    PROMOTED_DISALLOWED,
    NO_ACTIVE_NOTIFICATION,
    PROMOTED_ACTIVE,
    PROMOTABLE_PENDING,
    PLAIN_ONLY,
}

internal sealed interface LiveTaskUpdateOutcome {
    data object IgnoredStale : LiveTaskUpdateOutcome
    data class ClearedInvalid(val currentGen: Long) : LiveTaskUpdateOutcome
    data class Accepted(val snapshot: LiveTaskSnapshot, val currentGen: Long) : LiveTaskUpdateOutcome
}

/**
 * Pure-Kotlin policy for in-memory live task snapshots, Android 16+ promoted-ongoing gating,
 * and honest system status classification.
 */
internal object LiveTaskPolicy {
    fun isValidTaskKey(hostId: String, connectionGen: Long, sessionId: String): Boolean =
        hostId.isNotBlank() && connectionGen > 0L && sessionId.isNotBlank()

    fun normalizeCounts(done: Int, total: Int): Pair<Int, Int> =
        if (QuickApprovalPolicy.isSafeProgressCountValid(done, total)) done to total else 0 to 0

    fun hasReliableIncompleteProgress(done: Int, total: Int): Boolean =
        total > 0 && done in 0 until total

    fun formatShortCriticalText(done: Int, total: Int): String {
        val (safeDone, safeTotal) = normalizeCounts(done, total)
        return if (safeTotal > 0) "$safeDone/$safeTotal" else ""
    }

    fun shouldRequestPromotedOngoing(
        sdkInt: Int,
        isSelectedActiveTask: Boolean,
        hostId: String,
        connectionGen: Long,
        expectedCurrentGen: Long,
        sessionId: String,
        done: Int,
        total: Int,
        localCapsuleActive: Boolean,
        usingVivoAtomic: Boolean,
        systemCanPostPromoted: Boolean,
    ): Boolean {
        if (sdkInt < ANDROID_16_SDK_INT) return false
        if (!isSelectedActiveTask) return false
        if (!isValidTaskKey(hostId, connectionGen, sessionId)) return false
        if (expectedCurrentGen <= 0L || connectionGen != expectedCurrentGen) return false
        if (!hasReliableIncompleteProgress(done, total)) return false
        if (localCapsuleActive) return false
        if (usingVivoAtomic) return false
        if (!systemCanPostPromoted) return false
        return true
    }

    fun classifySystemSummary(
        notificationsAllowed: Boolean,
        progressChannelEnabled: Boolean,
        sdkInt: Int,
        canPostPromoted: Boolean,
        hasActiveProgressNotification: Boolean,
        hasPromotableCharacteristics: Boolean,
        isPromotedOngoing: Boolean,
    ): SystemLiveTaskStatus = when {
        !notificationsAllowed -> SystemLiveTaskStatus.PERMISSION_DENIED
        !progressChannelEnabled -> SystemLiveTaskStatus.CHANNEL_DISABLED
        sdkInt < ANDROID_16_SDK_INT -> SystemLiveTaskStatus.UNSUPPORTED_OS
        !canPostPromoted -> SystemLiveTaskStatus.PROMOTED_DISALLOWED
        !hasActiveProgressNotification -> SystemLiveTaskStatus.NO_ACTIVE_NOTIFICATION
        isPromotedOngoing -> SystemLiveTaskStatus.PROMOTED_ACTIVE
        hasPromotableCharacteristics -> SystemLiveTaskStatus.PROMOTABLE_PENDING
        else -> SystemLiveTaskStatus.PLAIN_ONLY
    }

    fun formatSystemSummary(status: SystemLiveTaskStatus): String = when (status) {
        SystemLiveTaskStatus.PERMISSION_DENIED -> "通知权限已关闭，无法发送系统任务通知"
        SystemLiveTaskStatus.CHANNEL_DISABLED -> "任务实况进度通知渠道已关闭"
        SystemLiveTaskStatus.UNSUPPORTED_OS -> "当前系统低于 Android 16，仅支持普通进度通知"
        SystemLiveTaskStatus.PROMOTED_DISALLOWED -> "系统未允许实时通知，当前仅支持普通进度通知"
        SystemLiveTaskStatus.NO_ACTIVE_NOTIFICATION -> "系统已允许实时通知，当前无进行中的任务通知"
        SystemLiveTaskStatus.PROMOTED_ACTIVE -> "系统已将这条通知标记为实时更新"
        SystemLiveTaskStatus.PROMOTABLE_PENDING -> "通知符合实时更新条件，当前仍为普通通知"
        SystemLiveTaskStatus.PLAIN_ONLY -> "当前为普通进度通知"
    }

    /**
     * Validates a notification Interrupt action against both the base connection/keyguard check
     * and the currently active live task snapshot, session, and optional run start timestamp.
     */
    fun validateScopedInterrupt(
        token: InterruptToken,
        baseValidation: ApprovalDecisionResult,
        activeSnapshot: LiveTaskSnapshot?,
        currentLiveSessionId: String?,
        currentLiveStartedAtMs: Long,
        expectedStartedAtMs: Long? = null,
    ): ApprovalDecisionResult {
        if (baseValidation != ApprovalDecisionResult.ACCEPTED) return baseValidation
        if (!token.isValid) return ApprovalDecisionResult.INVALID_TOKEN
        if (activeSnapshot == null ||
            currentLiveSessionId.isNullOrBlank() ||
            currentLiveStartedAtMs <= 0L
        ) {
            return ApprovalDecisionResult.NOT_PENDING
        }
        if (token.hostId != activeSnapshot.hostId) {
            return ApprovalDecisionResult.WRONG_HOST
        }
        if (token.connectionGen != activeSnapshot.connectionGen) {
            return ApprovalDecisionResult.STALE_CONNECTION
        }
        if (token.sessionId != activeSnapshot.sessionId || token.sessionId != currentLiveSessionId) {
            return ApprovalDecisionResult.SESSION_MISMATCH
        }
        if (token.runStartedAtMs <= 0L || token.runStartedAtMs != currentLiveStartedAtMs) {
            return ApprovalDecisionResult.STALE_CONNECTION
        }
        if (expectedStartedAtMs != null &&
            (expectedStartedAtMs <= 0L || currentLiveStartedAtMs != expectedStartedAtMs)
        ) {
            return ApprovalDecisionResult.STALE_CONNECTION
        }
        return ApprovalDecisionResult.ACCEPTED
    }

    /**
     * Post-await guard ensuring an async `api.cancel()` completion only clears the exact task run
     * that initiated it (same host, generation, session, and start timestamp).
     */
    fun shouldClearLiveProgressAfterInterrupt(
        expected: LiveTaskRunKey,
        currentHostId: String?,
        currentConnectionGen: Long,
        activeSnapshot: LiveTaskSnapshot?,
        currentLiveSessionId: String?,
        currentLiveStartedAtMs: Long,
    ): Boolean {
        if (expected.hostId.isBlank() ||
            expected.connectionGen <= 0L ||
            expected.sessionId.isBlank() ||
            expected.startedAtMs <= 0L
        ) {
            return false
        }
        if (currentHostId != expected.hostId || currentConnectionGen != expected.connectionGen) {
            return false
        }
        if (activeSnapshot == null) return false
        if (activeSnapshot.hostId != expected.hostId ||
            activeSnapshot.connectionGen != expected.connectionGen ||
            activeSnapshot.sessionId != expected.sessionId
        ) {
            return false
        }
        return currentLiveSessionId == expected.sessionId &&
            currentLiveStartedAtMs == expected.startedAtMs
    }

    /**
     * Returns a strictly positive run start timestamp, bumping by 1 ms only when a new round
     * begins in the exact same millisecond as the previous round.
     */
    fun nextStartedAtMs(nowMs: Long, lastEndedStartedAtMs: Long): Long {
        val safeNow = nowMs.coerceAtLeast(1L)
        return if (lastEndedStartedAtMs > 0L && lastEndedStartedAtMs in safeNow..(safeNow + 1_000L)) {
            lastEndedStartedAtMs + 1L
        } else {
            safeNow
        }
    }

    /**
     * Decides whether a live-progress sync should push immediately, schedule a bounded trailing
     * flush for count changes, or throttle text/timer-only churn.
     */
    fun evaluateProgressSync(
        previous: LiveProgressRecord?,
        hostId: String,
        connectionGen: Long,
        sessionId: String,
        selected: Boolean,
        done: Int,
        total: Int,
        nowMs: Long,
        force: Boolean,
        flushPendingCount: Boolean = false,
        lastEndedStartedAtMs: Long = 0L,
        textThrottleMs: Long = LIVE_PROGRESS_TEXT_THROTTLE_MS,
        countCoalesceMs: Long = LIVE_PROGRESS_COUNT_COALESCE_MS,
    ): LiveProgressSyncDecision {
        val identityChanged = previous == null ||
            previous.hostId != hostId ||
            previous.connectionGen != connectionGen ||
            previous.sessionId != sessionId ||
            previous.startedAtMs <= 0L
        if (identityChanged) {
            val prevStartedAt = previous?.startedAtMs ?: 0L
            val startedFloor = if (lastEndedStartedAtMs > 0L && lastEndedStartedAtMs >= prevStartedAt) {
                lastEndedStartedAtMs
            } else {
                prevStartedAt
            }
            return LiveProgressSyncDecision.PushNow(
                startedAtMs = nextStartedAtMs(nowMs, startedFloor),
                resetTimer = true,
            )
        }
        val (safeDone, safeTotal) = normalizeCounts(done, total)
        val selectedChanged = previous.selected != selected
        val countChanged = previous.done != safeDone || previous.total != safeTotal
        val clockMovedBack = nowMs < previous.lastPushMs
        val elapsedMs = if (clockMovedBack) Long.MAX_VALUE else nowMs - previous.lastPushMs

        if (force || selectedChanged || clockMovedBack || previous.lastPushMs <= 0L) {
            return LiveProgressSyncDecision.PushNow(
                startedAtMs = previous.startedAtMs,
                resetTimer = false,
            )
        }
        if (countChanged) {
            return if (flushPendingCount || elapsedMs >= countCoalesceMs) {
                LiveProgressSyncDecision.PushNow(
                    startedAtMs = previous.startedAtMs,
                    resetTimer = false,
                )
            } else {
                LiveProgressSyncDecision.Defer(delayMs = (countCoalesceMs - elapsedMs).coerceAtLeast(1L))
            }
        }
        if (elapsedMs >= textThrottleMs) {
            return LiveProgressSyncDecision.PushNow(
                startedAtMs = previous.startedAtMs,
                resetTimer = false,
            )
        }
        return LiveProgressSyncDecision.Skip
    }
}

/**
 * Thread-safe generation guard and single-task snapshot holder.
 * Protects against stale generations independently of vendor configs, and resets cleanly
 * when the owning AppViewModel changes.
 */
internal class LiveTaskStateTracker {
    private val lock = Any()
    private var lastGen: Long = 0L
    private var current: LiveTaskSnapshot? = null

    fun currentSnapshot(): LiveTaskSnapshot? = synchronized(lock) { current }

    fun currentGen(): Long = synchronized(lock) { lastGen }

    fun isStaleGen(gen: Long): Boolean = synchronized(lock) { gen <= 0L || gen < lastGen }

    fun update(
        hostId: String,
        connectionGen: Long,
        sessionId: String,
        done: Int,
        total: Int,
        selected: Boolean,
    ): LiveTaskUpdateOutcome = synchronized(lock) {
        if (connectionGen <= 0L || connectionGen < lastGen) {
            return@synchronized LiveTaskUpdateOutcome.IgnoredStale
        }
        if (connectionGen > lastGen) {
            lastGen = connectionGen
        }
        if (!LiveTaskPolicy.isValidTaskKey(hostId, connectionGen, sessionId)) {
            current = null
            return@synchronized LiveTaskUpdateOutcome.ClearedInvalid(lastGen)
        }
        val (safeDone, safeTotal) = LiveTaskPolicy.normalizeCounts(done, total)
        val snapshot = LiveTaskSnapshot(
            hostId = hostId,
            connectionGen = connectionGen,
            sessionId = sessionId,
            done = safeDone,
            total = safeTotal,
            selected = selected,
        )
        current = snapshot
        LiveTaskUpdateOutcome.Accepted(snapshot = snapshot, currentGen = lastGen)
    }

    fun clear(expectedGen: Long? = null): Boolean = synchronized(lock) {
        if (expectedGen != null) {
            if (expectedGen <= 0L || expectedGen < lastGen) {
                return@synchronized false
            }
            if (expectedGen > lastGen) {
                lastGen = expectedGen
            }
        }
        current = null
        true
    }

    fun resetForNewOwner() = synchronized(lock) {
        lastGen = 0L
        current = null
    }
}
