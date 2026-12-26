package com.bslab.dshmuscle.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** Persisted snapshot metadata for the home-screen widget. Contains no file paths, bodies, or commands. */
data class WidgetSnapshot(
    val hostName: String = "",
    val online: Boolean = false,
    val runningCount: Int = 0,
    val pendingApprovals: Int = 0,
    val updatedAtMs: Long = 0L,
    val processInstanceId: String? = null,
    val approvalSyncing: Boolean = false,
    val hostSwitched: Boolean = false,
    val cleared: Boolean = false,
)

enum class WidgetSyncStatus {
    EMPTY,
    LIVE,
    SYNCING,
    HOST_SWITCHED,
    OFFLINE,
    PROCESS_RESTARTED,
    INVALID_TIMESTAMP,
    STALE,
}

enum class WidgetDotTone {
    ONLINE,
    VERIFY,
    OFFLINE,
}

data class WidgetDisplayState(
    val status: WidgetSyncStatus,
    val hostName: String,
    val statusText: String,
    val syncTimeText: String?,
    val dotTone: WidgetDotTone,
    val runningCount: Int,
    val pendingApprovals: Int,
    val canOpenQuickQueue: Boolean,
)

/** Pure freshness, transition, and formatting rules for the home-screen widget. */
object WidgetSnapshotPolicy {
    const val DEFAULT_HOST_LABEL = "DSH Muscle Go · BSLab"
    const val STALE_AFTER_MS = 15L * 60_000L
    const val MAX_HOST_NAME_CHARS = 32

    val CURRENT_PROCESS_INSTANCE_ID: String = UUID.randomUUID().toString()

    private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val MONTH_DAY_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d HH:mm")
    private val FULL_DATE_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/M/d HH:mm")

    fun sanitizeHostName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val collapsed = buildString(raw.length) {
            var prevSpace = false
            for (ch in raw) {
                val isSpace = ch.isWhitespace() || ch.isISOControl()
                if (isSpace) {
                    if (isNotEmpty() && !prevSpace) {
                        append(' ')
                        prevSpace = true
                    }
                } else {
                    append(ch)
                    prevSpace = false
                }
            }
        }.trim()
        return if (collapsed.length > MAX_HOST_NAME_CHARS) {
            collapsed.take(MAX_HOST_NAME_CHARS).trimEnd()
        } else {
            collapsed
        }
    }

    private fun normalizeHostKey(raw: String?): String =
        sanitizeHostName(raw).lowercase(Locale.ROOT)

    fun formatSyncTime(
        updatedAtMs: Long,
        nowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String? {
        if (updatedAtMs <= 0L || nowMs <= 0L || updatedAtMs > nowMs) return null
        val updated = Instant.ofEpochMilli(updatedAtMs).atZone(zoneId)
        val now = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val formatted = when {
            updated.toLocalDate() == now.toLocalDate() -> TIME_FORMATTER.format(updated)
            updated.year == now.year -> MONTH_DAY_TIME_FORMATTER.format(updated)
            else -> FULL_DATE_TIME_FORMATTER.format(updated)
        }
        return "更新于 $formatted"
    }

    /**
     * Computes the next persisted snapshot.
     * - On logout (`clearSnapshot = true`), drops host name, counts, and timestamps.
     * - While offline, syncing, or switching hosts, zeroes out counts and preserves the last sync time.
     * - Only confirmed online non-syncing updates advance `updatedAtMs` and clear `hostSwitched`.
     */
    fun prepareWrite(
        previous: WidgetSnapshot,
        hostName: String,
        online: Boolean,
        runningCount: Int,
        pendingApprovals: Int,
        nowMs: Long,
        processInstanceId: String = CURRENT_PROCESS_INSTANCE_ID,
        approvalSyncing: Boolean = false,
        clearSnapshot: Boolean = false,
    ): WidgetSnapshot {
        if (clearSnapshot) {
            return WidgetSnapshot(cleared = true)
        }
        val cleanHost = sanitizeHostName(hostName)
        val prevHost = sanitizeHostName(previous.hostName)
        val hostChanged = prevHost.isNotEmpty() &&
            cleanHost.isNotEmpty() &&
            normalizeHostKey(prevHost) != normalizeHostKey(cleanHost)

        if (online && !approvalSyncing) {
            return WidgetSnapshot(
                hostName = cleanHost,
                online = true,
                runningCount = runningCount.coerceAtLeast(0),
                pendingApprovals = pendingApprovals.coerceAtLeast(0),
                updatedAtMs = nowMs.takeIf { it > 0L } ?: 0L,
                processInstanceId = processInstanceId,
                approvalSyncing = false,
                hostSwitched = false,
                cleared = false,
            )
        }

        return WidgetSnapshot(
            hostName = cleanHost.ifEmpty { prevHost },
            online = online,
            runningCount = 0,
            pendingApprovals = 0,
            updatedAtMs = previous.updatedAtMs.takeIf { it > 0L } ?: 0L,
            processInstanceId = processInstanceId,
            approvalSyncing = approvalSyncing,
            hostSwitched = previous.hostSwitched || hostChanged,
            cleared = false,
        )
    }

    fun resolve(
        snapshot: WidgetSnapshot,
        nowMs: Long,
        currentProcessInstanceId: String = CURRENT_PROCESS_INSTANCE_ID,
        expectedHostName: String? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): WidgetDisplayState {
        val cleanHost = sanitizeHostName(snapshot.hostName)
        val hostDisplay = cleanHost.ifEmpty { DEFAULT_HOST_LABEL }
        val syncTimeText = formatSyncTime(snapshot.updatedAtMs, nowMs, zoneId)

        val isEmpty = snapshot.cleared || (
            cleanHost.isEmpty() &&
                !snapshot.online &&
                !snapshot.approvalSyncing &&
                !snapshot.hostSwitched &&
                snapshot.updatedAtMs <= 0L &&
                snapshot.processInstanceId.isNullOrBlank()
            )
        if (isEmpty) {
            return WidgetDisplayState(
                status = WidgetSyncStatus.EMPTY,
                hostName = DEFAULT_HOST_LABEL,
                statusText = "未登录，打开同步",
                syncTimeText = null,
                dotTone = WidgetDotTone.OFFLINE,
                runningCount = 0,
                pendingApprovals = 0,
                canOpenQuickQueue = false,
            )
        }

        val cleanExpectedHost = sanitizeHostName(expectedHostName)
        val hostMismatch = cleanExpectedHost.isNotEmpty() &&
            cleanHost.isNotEmpty() &&
            normalizeHostKey(cleanExpectedHost) != normalizeHostKey(cleanHost)
        if (snapshot.hostSwitched || hostMismatch) {
            return WidgetDisplayState(
                status = WidgetSyncStatus.HOST_SWITCHED,
                hostName = cleanExpectedHost.ifEmpty { hostDisplay },
                statusText = "已切换主机，待重连",
                syncTimeText = syncTimeText,
                dotTone = WidgetDotTone.VERIFY,
                runningCount = 0,
                pendingApprovals = 0,
                canOpenQuickQueue = false,
            )
        }

        if (!snapshot.online) {
            return WidgetDisplayState(
                status = WidgetSyncStatus.OFFLINE,
                hostName = hostDisplay,
                statusText = "已离线，打开重连",
                syncTimeText = syncTimeText,
                dotTone = WidgetDotTone.OFFLINE,
                runningCount = 0,
                pendingApprovals = 0,
                canOpenQuickQueue = false,
            )
        }

        if (snapshot.processInstanceId.isNullOrBlank() ||
            snapshot.processInstanceId != currentProcessInstanceId
        ) {
            return WidgetDisplayState(
                status = WidgetSyncStatus.PROCESS_RESTARTED,
                hostName = hostDisplay,
                statusText = "待核实，打开重连",
                syncTimeText = syncTimeText,
                dotTone = WidgetDotTone.VERIFY,
                runningCount = 0,
                pendingApprovals = 0,
                canOpenQuickQueue = false,
            )
        }

        val hasInvalidTimestamp = nowMs <= 0L ||
            snapshot.updatedAtMs < 0L ||
            snapshot.updatedAtMs > nowMs ||
            (snapshot.updatedAtMs == 0L && !snapshot.approvalSyncing)
        if (hasInvalidTimestamp) {
            return WidgetDisplayState(
                status = WidgetSyncStatus.INVALID_TIMESTAMP,
                hostName = hostDisplay,
                statusText = "时间异常，打开重连",
                syncTimeText = null,
                dotTone = WidgetDotTone.VERIFY,
                runningCount = 0,
                pendingApprovals = 0,
                canOpenQuickQueue = false,
            )
        }

        if (snapshot.updatedAtMs > 0L && nowMs - snapshot.updatedAtMs > STALE_AFTER_MS) {
            return WidgetDisplayState(
                status = WidgetSyncStatus.STALE,
                hostName = hostDisplay,
                statusText = "已过期，打开重连",
                syncTimeText = syncTimeText,
                dotTone = WidgetDotTone.VERIFY,
                runningCount = 0,
                pendingApprovals = 0,
                canOpenQuickQueue = false,
            )
        }

        if (snapshot.approvalSyncing) {
            return WidgetDisplayState(
                status = WidgetSyncStatus.SYNCING,
                hostName = hostDisplay,
                statusText = "正在同步，请稍候",
                syncTimeText = syncTimeText,
                dotTone = WidgetDotTone.VERIFY,
                runningCount = 0,
                pendingApprovals = 0,
                canOpenQuickQueue = false,
            )
        }

        val safeRun = snapshot.runningCount.coerceAtLeast(0)
        val safePending = snapshot.pendingApprovals.coerceAtLeast(0)
        val summary = QuickApprovalPolicy.buildWidgetStatusText(
            online = true,
            runningCount = safeRun,
            pendingApprovals = safePending,
        )
        return WidgetDisplayState(
            status = WidgetSyncStatus.LIVE,
            hostName = hostDisplay,
            statusText = summary,
            syncTimeText = syncTimeText,
            dotTone = WidgetDotTone.ONLINE,
            runningCount = safeRun,
            pendingApprovals = safePending,
            canOpenQuickQueue = safePending > 0,
        )
    }
}
