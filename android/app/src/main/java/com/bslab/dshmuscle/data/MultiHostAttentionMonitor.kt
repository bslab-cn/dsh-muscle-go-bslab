package com.bslab.dshmuscle.data

import uniffi.dsh_ffi.FfiAttentionDigest
import uniffi.dsh_ffi.FfiHostSummary

data class AttentionDigestSnapshot(
    val revision: Long,
    val pendingApprovals: Int = 0,
    val pendingQuestions: Int = 0,
    val runningSessions: Int = 0,
    val completedUnread: Int = 0,
    val urgentKind: String? = null,
    val urgency: String = "",
    val attentionToken: String? = null,
    val updatedAt: Long = 0L,
)

data class HostDigestSnapshot(
    val deviceId: String,
    val name: String,
    val online: Boolean,
    val digest: AttentionDigestSnapshot?,
)

enum class CrossHostAlertKind {
    APPROVAL_NEEDED,
    QUESTION_NEEDED,
    TURN_FAILED,
    TURN_COMPLETED,
}

data class CrossHostAlertEvent(
    val hostId: String,
    val hostName: String,
    val kind: CrossHostAlertKind,
    val urgency: String,
    val attentionToken: String?,
    val revision: Long,
    val pendingApprovals: Int,
    val pendingQuestions: Int,
    val runningSessions: Int,
    val completedUnread: Int,
    val tagKey: String,
    val title: String,
    val body: String,
)

fun FfiAttentionDigest.toSnapshot(): AttentionDigestSnapshot = AttentionDigestSnapshot(
    revision = revision.toLong(),
    pendingApprovals = pendingApprovals.toInt(),
    pendingQuestions = pendingQuestions.toInt(),
    runningSessions = runningSessions.toInt(),
    completedUnread = completedUnread.toInt(),
    urgentKind = urgentKind,
    urgency = urgency,
    attentionToken = attentionToken,
    updatedAt = updatedAt.toLong(),
)

fun FfiHostSummary.toDigestSnapshot(): HostDigestSnapshot = HostDigestSnapshot(
    deviceId = deviceId,
    name = name,
    online = online,
    digest = attentionDigest?.toSnapshot(),
)

/**
 * Pure state machine that tracks per-host attention digests and emits incremental
 * cross-host alert events without flooding historical backlog on boot or reconnect.
 */
class MultiHostAttentionMonitor(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val baselines = mutableMapOf<String, AttentionDigestSnapshot>()
    private val onlineStates = mutableMapOf<String, Boolean>()
    private val emittedKeys = LinkedHashSet<String>()
    private val lastCompletedAtByHost = mutableMapOf<String, Long>()

    @Synchronized
    fun onPoll(
        hosts: List<HostDigestSnapshot>,
        activeHostId: String?,
    ): List<CrossHostAlertEvent> {
        val now = nowMs()
        val seenIds = HashSet<String>(hosts.size)
        val events = mutableListOf<CrossHostAlertEvent>()

        for (host in hosts) {
            seenIds.add(host.deviceId)
            val wasOnline = onlineStates[host.deviceId]
            onlineStates[host.deviceId] = host.online

            if (!host.online) {
                // Host went offline: drop baseline so recovery only establishes a fresh baseline.
                baselines.remove(host.deviceId)
                continue
            }

            val cur = host.digest ?: continue

            // Always refresh baseline silently for the currently active host so switching away
            // immediately yields an accurate pre-switch baseline.
            if (host.deviceId == activeHostId) {
                baselines[host.deviceId] = cur
                continue
            }

            // First observation or first snapshot after recovering from offline: baseline only.
            val prev = baselines[host.deviceId]
            if (prev == null || wasOnline == false) {
                baselines[host.deviceId] = cur
                continue
            }

            // Host restarted / digest revision went backwards: re-baseline silently.
            if (cur.revision < prev.revision) {
                baselines[host.deviceId] = cur
                continue
            }

            val kind = detectAlertKind(prev, cur)
            baselines[host.deviceId] = cur
            if (kind == null) continue

            val token = cur.attentionToken?.takeIf { it.isNotBlank() }
            val tokenOrRev = token ?: "rev:${cur.revision}"
            val dedupKey = "${host.deviceId}|${kind.name}|$tokenOrRev"
            if (!emittedKeys.add(dedupKey)) {
                continue
            }
            trimEmittedKeysIfNeeded()

            if (kind == CrossHostAlertKind.TURN_COMPLETED) {
                val lastAt = lastCompletedAtByHost[host.deviceId]
                if (lastAt != null && now - lastAt in 0L until TURN_COMPLETED_THROTTLE_MS) {
                    continue
                }
                lastCompletedAtByHost[host.deviceId] = now
            }

            events.add(buildEvent(host, kind, cur, token))
        }

        // Clean up baselines for hosts removed from the listing.
        baselines.keys.retainAll(seenIds)
        onlineStates.keys.retainAll(seenIds)
        lastCompletedAtByHost.keys.retainAll(seenIds)

        return events
    }

    @Synchronized
    fun onPollHosts(
        hosts: List<FfiHostSummary>,
        activeHostId: String?,
    ): List<CrossHostAlertEvent> = onPoll(hosts.map { it.toDigestSnapshot() }, activeHostId)

    @Synchronized
    fun clearHost(hostId: String) {
        baselines.remove(hostId)
        onlineStates.remove(hostId)
        lastCompletedAtByHost.remove(hostId)
        emittedKeys.removeAll { it.startsWith("$hostId|") }
    }

    @Synchronized
    fun reset() {
        baselines.clear()
        onlineStates.clear()
        emittedKeys.clear()
        lastCompletedAtByHost.clear()
    }

    private fun detectAlertKind(
        prev: AttentionDigestSnapshot,
        cur: AttentionDigestSnapshot,
    ): CrossHostAlertKind? = when {
        cur.pendingApprovals > prev.pendingApprovals ||
            (cur.revision > prev.revision && cur.urgentKind == "approval_needed" && cur.pendingApprovals > 0) ->
            CrossHostAlertKind.APPROVAL_NEEDED

        cur.pendingQuestions > prev.pendingQuestions ||
            (cur.revision > prev.revision && cur.urgentKind == "question_needed" && cur.pendingQuestions > 0) ->
            CrossHostAlertKind.QUESTION_NEEDED

        cur.revision > prev.revision && cur.urgentKind == "turn_failed" ->
            CrossHostAlertKind.TURN_FAILED

        cur.completedUnread > prev.completedUnread ||
            (cur.revision > prev.revision && cur.urgentKind == "turn_completed") ||
            (prev.runningSessions > 0 && cur.runningSessions == 0 &&
                cur.completedUnread >= prev.completedUnread && cur.revision > prev.revision) ->
            CrossHostAlertKind.TURN_COMPLETED

        else -> null
    }

    private fun buildEvent(
        host: HostDigestSnapshot,
        kind: CrossHostAlertKind,
        cur: AttentionDigestSnapshot,
        token: String?,
    ): CrossHostAlertEvent {
        val (tagKey, title, body, urgency) = when (kind) {
            CrossHostAlertKind.APPROVAL_NEEDED -> AlertCopy(
                tagKey = "approval",
                title = "${host.name} · 需要审批",
                body = "有 ${cur.pendingApprovals.coerceAtLeast(1)} 项待审批操作，点击切换处理",
                urgency = "critical",
            )
            CrossHostAlertKind.QUESTION_NEEDED -> AlertCopy(
                tagKey = "question",
                title = "${host.name} · 等待回答",
                body = "有 ${cur.pendingQuestions.coerceAtLeast(1)} 个待回答问题，点击切换回复",
                urgency = "critical",
            )
            CrossHostAlertKind.TURN_FAILED -> AlertCopy(
                tagKey = "failed",
                title = "${host.name} · 任务失败",
                body = "有任务执行失败，点击切换查看详情",
                urgency = "critical",
            )
            CrossHostAlertKind.TURN_COMPLETED -> AlertCopy(
                tagKey = "completed",
                title = "${host.name} · 任务已完成",
                body = if (cur.completedUnread > 0) {
                    "当前共 ${cur.completedUnread} 条未读完成结果，点击切换查看"
                } else {
                    "任务已执行完成，点击切换查看"
                },
                urgency = cur.urgency.ifBlank { "normal" },
            )
        }
        return CrossHostAlertEvent(
            hostId = host.deviceId,
            hostName = host.name,
            kind = kind,
            urgency = urgency,
            attentionToken = token,
            revision = cur.revision,
            pendingApprovals = cur.pendingApprovals,
            pendingQuestions = cur.pendingQuestions,
            runningSessions = cur.runningSessions,
            completedUnread = cur.completedUnread,
            tagKey = tagKey,
            title = title,
            body = body,
        )
    }

    private fun trimEmittedKeysIfNeeded() {
        while (emittedKeys.size > MAX_EMITTED_KEYS) {
            val it = emittedKeys.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            } else {
                break
            }
        }
    }

    private data class AlertCopy(
        val tagKey: String,
        val title: String,
        val body: String,
        val urgency: String,
    )

    companion object {
        const val TURN_COMPLETED_THROTTLE_MS = 4_000L
        private const val MAX_EMITTED_KEYS = 512

        fun recommendedPollIntervalMs(
            hosts: List<HostDigestSnapshot>,
            activeHostId: String?,
            foreground: Boolean,
        ): Long {
            val others = hosts.filter { it.online && it.deviceId != activeHostId }
            if (others.isEmpty()) return 30_000L
            val anyRunning = others.any { (it.digest?.runningSessions ?: 0) > 0 }
            return if (anyRunning) {
                if (foreground) 5_000L else 7_000L
            } else {
                if (foreground) 12_000L else 25_000L
            }
        }

        fun recommendedPollIntervalMsForHosts(
            hosts: List<FfiHostSummary>,
            activeHostId: String?,
            foreground: Boolean,
        ): Long = recommendedPollIntervalMs(
            hosts = hosts.map { it.toDigestSnapshot() },
            activeHostId = activeHostId,
            foreground = foreground,
        )
    }
}
