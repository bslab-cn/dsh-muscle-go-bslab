package com.bslab.dshmuscle.data

import java.util.concurrent.atomic.AtomicLong

const val HOST_OPS_UNVERIFIED_RECONNECT_LABEL = "连接已恢复，重启结果未核实"

enum class HostOpsPluginAvailability(val label: String) {
    Available("可用"),
    Missing("缺失"),
    Unknown("未知"),
}

enum class HostOpsReloadStatus {
    Confirmed,
    NoWindow,
    SignalOnly,
    Unverified,
    Failed,
}

data class HostOpsReloadResult(
    val hostId: String,
    val status: HostOpsReloadStatus,
    val summary: String,
    val detail: String? = null,
    val notifiedWindows: Int? = null,
    val seqBefore: Int? = null,
    val seqAfter: Int? = null,
    val rawReply: String? = null,
    val timestampMs: Long = 0L,
) {
    val isConfirmed: Boolean get() = status == HostOpsReloadStatus.Confirmed
}

enum class HostOpsRestartMode(val subcommand: String, val label: String) {
    Wait("restart wait", "等任务完后自动重启"),
    Force("restart force", "立即强制重启"),
}

enum class HostOpsRestartPhase {
    Idle,
    Preparing,
    Sending,
    Queued,
    QueueDisappearedUnverified,
    WaitingReconnect,
    Verifying,
    ConfirmedRestarted,
    UnverifiedMissingBootId,
    TimedOut,
    Cancelled,
    Failed,
    ;

    val isActive: Boolean
        get() = this == Preparing || this == Sending || this == Queued || this == WaitingReconnect || this == Verifying
}

data class HostOpsRestartState(
    val hostId: String,
    val hostName: String,
    val mode: HostOpsRestartMode,
    val phase: HostOpsRestartPhase,
    val message: String,
    val detail: String? = null,
    val baselineBootId: String? = null,
    val latestBootId: String? = null,
    val waitedSec: Int = 0,
    val remainingCount: Int? = null,
    val sawQueue: Boolean = false,
    val sawDisconnect: Boolean = false,
    val legacyMode: Boolean = false,
    val pollCount: Int = 0,
    val startedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
)

enum class HostOpsAutoResumeStatus {
    Confirmed,
    Mismatch,
    Unverified,
    Failed,
}

data class HostOpsAutoResumeResult(
    val hostId: String,
    val requestedEnabled: Boolean,
    val actualEnabled: Boolean?,
    val status: HostOpsAutoResumeStatus,
    val message: String,
    val rawReply: String? = null,
    val timestampMs: Long = 0L,
)

data class HostOpsConfirmCopy(
    val title: String,
    val body: String,
    val confirmLabel: String,
    val recommendWait: Boolean,
    val isImmediateRestart: Boolean,
)

data class HostOpsPollConfig(
    val probeIntervalMs: Long = 4_000L,
    val legacyIntervalMs: Long = 20_000L,
    val legacyMaxPolls: Int = 3,
    val reconnectTimeoutMs: Long = 90_000L,
    val queueMaxTrackMs: Long = 180_000L,
    val probeTimeoutMs: Long = 6_000L,
    val statusTimeoutMs: Long = 15_000L,
)

/**
 * Pure-Kotlin generation guard ensuring late maintenance probe/command results
 * from a previous host or superseded operation are discarded cleanly.
 */
class HostOpsObservationGuard {
    private val lock = Any()
    private val seq = AtomicLong(0L)
    private var currentHostId: String? = null
    private var activeOpSeq: Long = 0L

    data class Ticket(val hostId: String, val opSeq: Long)

    fun start(hostId: String): Ticket = synchronized(lock) {
        val next = seq.incrementAndGet()
        currentHostId = hostId
        activeOpSeq = next
        Ticket(hostId, next)
    }

    fun isCurrent(ticket: Ticket): Boolean = synchronized(lock) {
        currentHostId == ticket.hostId && activeOpSeq == ticket.opSeq
    }

    fun isSameHost(ticket: Ticket): Boolean = synchronized(lock) {
        currentHostId == ticket.hostId
    }

    fun setHost(hostId: String?) = synchronized(lock) {
        if (currentHostId != hostId) {
            currentHostId = hostId
            activeOpSeq = seq.incrementAndGet()
        }
    }

    fun cancelActive() = synchronized(lock) {
        activeOpSeq = seq.incrementAndGet()
    }
}

private val windowCountPatterns = listOf(
    Regex("""已向电脑端\s*(\d+)\s*个界面窗口发送刷新指令"""),
    Regex("""已通知\s*(\d+)\s*个(?:在线)?(?:桌面)?窗口"""),
    Regex("""通知了\s*(\d+)\s*个(?:在线)?(?:桌面)?窗口"""),
    Regex("""(?:在线)?桌面窗口[：:]\s*(\d+)\s*个"""),
    Regex("""(\d+)\s*个(?:在线)?桌面窗口"""),
    Regex("""(\d+)\s*个窗口"""),
    Regex("""connectedUiClients["']?\s*[:=]\s*(\d+)"""),
)

private val reloadErrorHintRe = Regex("""失败|错误|异常|不支持|未安装|unknown command|error|failed""", RegexOption.IGNORE_CASE)
private val reloadNoWindowHintRe = Regex("""无在线桌面窗口|没有在线桌面窗口|无桌面窗口|没有桌面窗口|无在线窗口|无窗口|当前没有窗口|0\s*个(?:在线)?(?:桌面)?窗口""")
private val reloadSignalOnlyHintRe = Regex("""仅发送|只发出|仅发出|信号已发|已发送.*信号|已下发.*信号|未确认""")
private val reloadReplyNotifiedHintRe = Regex("""已向电脑端.*发送刷新指令|通知了|已通知|刷新完成|重载完成|已重载|已刷新""")
private val queueCancelHintRe = Regex("""已取消|cancelled|canceled""", RegexOption.IGNORE_CASE)
private val queueStartedHintRe = Regex("""已加入|排队|等待.*(?:空闲|完成|结束)|queued|waiting""", RegexOption.IGNORE_CASE)
private val immediateRestartHintRe = Regex("""已安排电脑端安全重启|电脑端重启已在执行中|立即重启|马上重启|正在重启|无活跃任务.*重启|开始重启|restarting""", RegexOption.IGNORE_CASE)

fun parseNotifiedWindowCount(rawReply: String?): Int? {
    val text = rawReply?.trim().orEmpty()
    if (text.isEmpty()) return null
    for (re in windowCountPatterns) {
        val m = re.find(text)
        val n = m?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (n != null && n >= 0) return n
    }
    return null
}

fun isMissingHostOpsPluginMessage(code: String?, message: String?): Boolean {
    val c = code?.trim()?.uppercase().orEmpty()
    val m = message?.trim()?.lowercase().orEmpty()
    if (c == "METHOD_NOT_ALLOWED") return true
    return "unknown command" in m ||
        "command not found" in m ||
        "未注册" in m ||
        "不支持该命令" in m ||
        "找不到命令" in m ||
        ("dsh-host" in m && ("unknown" in m || "not found" in m || "不存在" in m || "未找到" in m))
}

fun isRestartAlreadyPendingFromReply(rawReply: String?): Boolean {
    val text = rawReply?.trim().orEmpty()
    if (text.isEmpty()) return false
    return queueStartedHintRe.containsMatchIn(text) && !immediateRestartHintRe.containsMatchIn(text)
}

fun isImmediateRestartReply(rawReply: String?): Boolean {
    val text = rawReply?.trim().orEmpty()
    if (text.isEmpty()) return false
    return immediateRestartHintRe.containsMatchIn(text)
}

fun restartPreflightError(
    parsed: HostOpsProbeParseResult?,
    mode: HostOpsRestartMode = HostOpsRestartMode.Wait,
    callerBusy: Boolean = false,
): String? = when {
    parsed is HostOpsProbeParseResult.Legacy && callerBusy && mode == HostOpsRestartMode.Wait ->
        "旧版电脑插件无法等待当前会话。请等本轮结束后再操作，未发送重启指令。"
    parsed is HostOpsProbeParseResult.V1 && parsed.probe.restarting == true -> "电脑端正在重启，请等待重新连接"
    parsed is HostOpsProbeParseResult.V1 && parsed.probe.restarting == false -> null
    parsed is HostOpsProbeParseResult.Legacy && parsed.snapshot.currentVersion != null -> null
    else -> "无法确认电脑端状态，未发送重启指令"
}

fun isCancelConfirmedByReply(rawReply: String?): Boolean {
    val text = rawReply?.trim().orEmpty()
    if (text.isEmpty()) return false
    return queueCancelHintRe.containsMatchIn(text)
}

fun shouldPollHostOpsNow(
    protocol: HostOpsProtocol,
    elapsedSinceLastPollMs: Long,
    pollCount: Int,
    config: HostOpsPollConfig = HostOpsPollConfig(),
): Boolean {
    return if (protocol == HostOpsProtocol.LegacyMarkdown) {
        pollCount < config.legacyMaxPolls && elapsedSinceLastPollMs >= config.legacyIntervalMs
    } else {
        elapsedSinceLastPollMs >= config.probeIntervalMs
    }
}

fun describeRestartConfirmation(
    hostName: String,
    mode: HostOpsRestartMode,
    activeSessionsCount: Int?,
    activeCountKnown: Boolean,
    autoResumeEnabled: Boolean?,
): HostOpsConfirmCopy {
    val safeHost = hostName.ifBlank { "当前电脑" }
    val activeDesc = if (activeCountKnown && activeSessionsCount != null) {
        "$activeSessionsCount 个活跃任务"
    } else {
        "活跃任务数未知（建议先刷新状态核实）"
    }
    val resumeDesc = when (autoResumeEnabled) {
        true -> "当前已开启自动续跑，重启后将尝试恢复在途会话。"
        false -> "当前未开启自动续跑，重启后需手动继续未完成会话。"
        null -> "当前自动续跑状态未知，重启前请留意未保存任务。"
    }
    val hasActive = activeCountKnown && (activeSessionsCount ?: 0) > 0
    val isIdle = activeCountKnown && activeSessionsCount == 0

    return when (mode) {
        HostOpsRestartMode.Wait -> {
            if (isIdle) {
                HostOpsConfirmCopy(
                    title = "确认立即重启电脑端 DSH？",
                    body = "目标主机：$safeHost\n当前状态：$activeDesc\n\n因为当前处于空闲状态，点击“等待空闲后重启”也会立刻执行重启，连接会短暂断开数秒后自动重连。\n$resumeDesc",
                    confirmLabel = "确认立即重启",
                    recommendWait = false,
                    isImmediateRestart = true,
                )
            } else {
                HostOpsConfirmCopy(
                    title = "确认排队等待空闲后重启？",
                    body = "目标主机：$safeHost\n当前状态：$activeDesc\n\n将在活跃任务结束后自动重启。如果检查时任务已全部完成，电脑端会立即重启并短暂断连。\n$resumeDesc",
                    confirmLabel = "确认排队重启",
                    recommendWait = hasActive,
                    isImmediateRestart = false,
                )
            }
        }
        HostOpsRestartMode.Force -> {
            val extra = if (hasActive) {
                "\n当前仍有 $activeSessionsCount 个活跃任务，强烈建议优先改用「等任务完后自动重启」。"
            } else if (!activeCountKnown) {
                "\n尚未拿到准确活跃任务数，强重启可能打断正在执行的对话。"
            } else {
                ""
            }
            HostOpsConfirmCopy(
                title = "确认立即强制重启电脑端 DSH？",
                body = "目标主机：$safeHost\n当前状态：$activeDesc\n\n将立即重启电脑端 DSH 服务，连接会短暂断开数秒后尝试重连。$extra\n$resumeDesc",
                confirmLabel = "确认强制重启",
                recommendWait = hasActive || !activeCountKnown,
                isImmediateRestart = true,
            )
        }
    }
}

fun evaluateReloadResult(
    hostId: String,
    beforeProbe: HostOpsProbe?,
    afterProbe: HostOpsProbe?,
    rawReply: String?,
    errorMessage: String? = null,
    nowMs: Long = 0L,
): HostOpsReloadResult {
    val cleanReply = rawReply?.trim()?.takeIf { it.isNotEmpty() }
    val seqBefore = beforeProbe?.reloadSeq
    val seqAfter = afterProbe?.reloadSeq
    val replyCount = parseNotifiedWindowCount(cleanReply)

    fun result(status: HostOpsReloadStatus, summary: String, count: Int? = null, detail: String? = cleanReply) =
        HostOpsReloadResult(hostId, status, summary, detail, count, seqBefore, seqAfter, cleanReply, nowMs)

    if (!errorMessage.isNullOrBlank()) {
        return result(HostOpsReloadStatus.Failed, "刷新桌面界面失败", detail = errorMessage)
    }
    if (cleanReply != null && reloadErrorHintRe.containsMatchIn(cleanReply)) {
        return result(HostOpsReloadStatus.Failed, "电脑端未能刷新桌面界面")
    }
    // A window may disconnect while reloading, or connect after the signal was sent.
    // Only the command receipt counts recipients. The later probe measures current presence.
    val reply = cleanReply.orEmpty()
    if (replyCount != null && replyCount > 0 && reloadReplyNotifiedHintRe.containsMatchIn(reply) &&
        !reloadSignalOnlyHintRe.containsMatchIn(reply)
    ) {
        val detail = if (seqBefore != null && seqAfter != null && seqAfter > seqBefore) {
            "刷新序号 $seqBefore → $seqAfter"
        } else cleanReply
        return result(HostOpsReloadStatus.Confirmed, "已通知 $replyCount 个桌面窗口刷新", replyCount, detail)
    }
    if (replyCount == 0 || reloadNoWindowHintRe.containsMatchIn(reply) || afterProbe?.connectedUiClients == 0) {
        return result(HostOpsReloadStatus.NoWindow, "当前没有在线桌面窗口，未确认刷新", 0)
    }
    val advanced = seqBefore != null && seqAfter != null && seqAfter > seqBefore
    if (advanced || reloadSignalOnlyHintRe.containsMatchIn(reply)) {
        return result(HostOpsReloadStatus.SignalOnly, "已发出刷新信号，未确认有窗口收到")
    }
    return result(HostOpsReloadStatus.Unverified, "未收到明确的桌面刷新回执")
}

fun evaluateAutoResumeResult(
    hostId: String,
    requestedEnabled: Boolean,
    rawReply: String?,
    afterProbe: HostOpsProbe?,
    errorMessage: String? = null,
    nowMs: Long = 0L,
    legacyEnabled: Boolean? = null,
): HostOpsAutoResumeResult {
    val cleanReply = rawReply?.trim()?.takeIf { it.isNotEmpty() }
    val wantLabel = if (requestedEnabled) "开启" else "关闭"
    if (!errorMessage.isNullOrBlank()) {
        return HostOpsAutoResumeResult(
            hostId = hostId,
            requestedEnabled = requestedEnabled,
            actualEnabled = afterProbe?.autoResumeEnabled,
            status = HostOpsAutoResumeStatus.Failed,
            message = "${wantLabel}自动续跑失败：$errorMessage",
            rawReply = cleanReply,
            timestampMs = nowMs,
        )
    }

    val actual = afterProbe?.autoResumeEnabled ?: legacyEnabled
    return when {
        actual == requestedEnabled -> HostOpsAutoResumeResult(
            hostId = hostId,
            requestedEnabled = requestedEnabled,
            actualEnabled = actual,
            status = HostOpsAutoResumeStatus.Confirmed,
            message = "已确认自动续跑为「${wantLabel}」",
            rawReply = cleanReply,
            timestampMs = nowMs,
        )
        actual == !requestedEnabled -> HostOpsAutoResumeResult(
            hostId = hostId,
            requestedEnabled = requestedEnabled,
            actualEnabled = actual,
            status = HostOpsAutoResumeStatus.Mismatch,
            message = "已请求${wantLabel}，但电脑端仍返回「${if (actual) "开启" else "关闭"}」",
            rawReply = cleanReply,
            timestampMs = nowMs,
        )
        else -> HostOpsAutoResumeResult(
            hostId = hostId,
            requestedEnabled = requestedEnabled,
            actualEnabled = null,
            status = HostOpsAutoResumeStatus.Unverified,
            message = "已发送${wantLabel}指令，但未从电脑端核实到最新状态",
            rawReply = cleanReply,
            timestampMs = nowMs,
        )
    }
}

/**
 * Evaluates a read-only probe result while observing a restart command on the SAME host.
 * Strictly requires a non-blank NEW `processBootId` (different from baseline) to confirm restart.
 */
fun evaluateRestartObservation(
    current: HostOpsRestartState,
    probeResult: HostOpsProbeParseResult?,
    linkOnline: Boolean,
    elapsedMs: Long,
    nowMs: Long,
    config: HostOpsPollConfig = HostOpsPollConfig(),
): HostOpsRestartState {
    if (!current.phase.isActive && current.phase != HostOpsRestartPhase.QueueDisappearedUnverified) {
        return current
    }

    val nextSawDisconnect = current.sawDisconnect || !linkOnline
    val nextPollCount = if (probeResult != null) current.pollCount + 1 else current.pollCount

    // Still disconnected: check bounded reconnect timeout.
    if (!linkOnline) {
        if (elapsedMs >= config.reconnectTimeoutMs) {
            return current.copy(
                phase = HostOpsRestartPhase.TimedOut,
                message = "等待重连与核实超时，请手动刷新状态确认电脑端是否已恢复",
                detail = "已等待 ${elapsedMs / 1000} 秒，未在超时前恢复同一主机连接。",
                sawDisconnect = true,
                pollCount = nextPollCount,
                updatedAtMs = nowMs,
            )
        }
        return current.copy(
            phase = HostOpsRestartPhase.WaitingReconnect,
            message = "正在等待电脑端重连…",
            detail = "已等待 ${elapsedMs / 1000} 秒（会自动重连，不会重复发送重启指令）",
            sawDisconnect = true,
            pollCount = nextPollCount,
            updatedAtMs = nowMs,
        )
    }

    if (probeResult == null) {
        val timeout = if (current.phase == HostOpsRestartPhase.Queued) config.queueMaxTrackMs else config.reconnectTimeoutMs
        if (elapsedMs >= timeout) {
            return current.copy(
                phase = HostOpsRestartPhase.TimedOut,
                message = if (current.phase == HostOpsRestartPhase.Queued) {
                    "排队观察已超时（未再重发指令），请手动刷新查看进度"
                } else {
                    "等待电脑端响应超时，重启结果未核实"
                },
                detail = "已观察 ${elapsedMs / 1000} 秒。",
                sawDisconnect = nextSawDisconnect,
                updatedAtMs = nowMs,
            )
        }
        return current.copy(sawDisconnect = nextSawDisconnect, updatedAtMs = nowMs)
    }

    when (probeResult) {
        is HostOpsProbeParseResult.V1 -> {
            val probe = probeResult.probe
            val newBootId = probe.processBootId
            val baseBootId = current.baselineBootId

            // Only a NEW non-blank processBootId on the same host confirms restart!
            if (!baseBootId.isNullOrBlank() && !newBootId.isNullOrBlank() && newBootId != baseBootId && probe.restarting != true) {
                return current.copy(
                    phase = HostOpsRestartPhase.ConfirmedRestarted,
                    message = "已确认电脑端 DSH 重启完成",
                    detail = probe.currentVersion?.let { "当前版本 $it · 在线桌面窗口 ${probe.connectedUiClients ?: 0} 个" },
                    latestBootId = newBootId,
                    remainingCount = probe.activeSessionsCount,
                    sawDisconnect = nextSawDisconnect,
                    legacyMode = false,
                    pollCount = nextPollCount,
                    updatedAtMs = nowMs,
                )
            }

            // Still queued on host: show remaining running tasks and waited seconds.
            if (probe.pendingRestartActive == true) {
                val waited = probe.pendingRestartWaitedSec ?: ((elapsedMs / 1000L).toInt())
                val remaining = probe.pendingRestartRemainingCount ?: probe.activeSessionsCount
                if (elapsedMs >= config.queueMaxTrackMs) {
                    return current.copy(
                        phase = HostOpsRestartPhase.TimedOut,
                        message = "排队重启已观察满 ${config.queueMaxTrackMs / 1000} 秒，任务仍在运行（队列保留在电脑端）",
                        detail = remaining?.let { "仍有 $it 个任务在运行，已等待 $waited 秒，可稍后刷新或取消排队。" },
                        latestBootId = newBootId ?: current.latestBootId,
                        waitedSec = waited,
                        remainingCount = remaining,
                        sawQueue = true,
                        sawDisconnect = nextSawDisconnect,
                        legacyMode = false,
                        pollCount = nextPollCount,
                        updatedAtMs = nowMs,
                    )
                }
                return current.copy(
                    phase = HostOpsRestartPhase.Queued,
                    message = if (remaining != null) {
                        "排队等待中：仍有 $remaining 个任务在运行"
                    } else {
                        "排队等待中：正在等待活跃任务结束"
                    },
                    detail = "已等待 ${waited} 秒，完成后将自动重启。",
                    latestBootId = newBootId ?: current.latestBootId,
                    waitedSec = waited,
                    remainingCount = remaining,
                    sawQueue = true,
                    sawDisconnect = nextSawDisconnect,
                    legacyMode = false,
                    pollCount = nextPollCount,
                    updatedAtMs = nowMs,
                )
            }

            // Host explicitly says it is restarting right now.
            if (probe.restarting == true) {
                if (elapsedMs >= config.reconnectTimeoutMs) {
                    return current.copy(
                        phase = HostOpsRestartPhase.TimedOut,
                        message = "电脑端长时间处于重启状态，核实超时",
                        detail = "已等待 ${elapsedMs / 1000} 秒，请稍后手动检查状态。",
                        latestBootId = newBootId ?: current.latestBootId,
                        sawDisconnect = nextSawDisconnect,
                        legacyMode = false,
                        pollCount = nextPollCount,
                        updatedAtMs = nowMs,
                    )
                }
                return current.copy(
                    phase = HostOpsRestartPhase.Verifying,
                    message = "电脑端正在重启，等待新进程启动完成…",
                    detail = "已等待 ${elapsedMs / 1000} 秒，未重复发送指令。",
                    latestBootId = newBootId ?: current.latestBootId,
                    sawDisconnect = nextSawDisconnect,
                    legacyMode = false,
                    pollCount = nextPollCount,
                    updatedAtMs = nowMs,
                )
            }

            // Missing processBootId (baseline or current): cannot verify restart!
            if (baseBootId.isNullOrBlank() || newBootId.isNullOrBlank()) {
                return current.copy(
                    phase = HostOpsRestartPhase.UnverifiedMissingBootId,
                    message = HOST_OPS_UNVERIFIED_RECONNECT_LABEL,
                    detail = "电脑没有返回启动标识，暂时无法确认重启。",
                    latestBootId = newBootId ?: current.latestBootId,
                    remainingCount = probe.activeSessionsCount,
                    sawDisconnect = nextSawDisconnect,
                    pollCount = nextPollCount,
                    updatedAtMs = nowMs,
                )
            }

            // Same processBootId and queue disappeared without restart!
            if (current.sawQueue && !nextSawDisconnect) {
                return current.copy(
                    phase = HostOpsRestartPhase.QueueDisappearedUnverified,
                    message = "排队已消失，重启结果待核实",
                    detail = "电脑端仍是原来的进程，可能排队已取消或正准备重启，请稍后核实。",
                    latestBootId = newBootId,
                    remainingCount = probe.activeSessionsCount,
                    sawDisconnect = false,
                    legacyMode = false,
                    pollCount = nextPollCount,
                    updatedAtMs = nowMs,
                )
            }

            // Same processBootId after a reconnect -> ordinary network reconnect, NOT a restart!
            if (nextSawDisconnect) {
                return if (elapsedMs >= config.reconnectTimeoutMs) {
                    current.copy(
                        phase = HostOpsRestartPhase.TimedOut,
                        message = "连接已恢复，但电脑端仍是原来的进程（未确认重启）",
                        detail = "普通网络重连不能算作重启成功，请手动核实电脑端状态。",
                        latestBootId = newBootId,
                        sawDisconnect = true,
                        legacyMode = false,
                        pollCount = nextPollCount,
                        updatedAtMs = nowMs,
                    )
                } else {
                    current.copy(
                        phase = HostOpsRestartPhase.Verifying,
                        message = "连接已恢复，正在核实是否为新进程…",
                        detail = "当前进程与操作前一致，暂未判定为已重启。",
                        latestBootId = newBootId,
                        sawDisconnect = true,
                        legacyMode = false,
                        pollCount = nextPollCount,
                        updatedAtMs = nowMs,
                    )
                }
            }

            // Still online with same bootId, not yet queued/restarting.
            return if (elapsedMs >= config.reconnectTimeoutMs) {
                current.copy(
                    phase = HostOpsRestartPhase.TimedOut,
                    message = "等待重启响应超时，电脑端仍是原来的进程",
                    detail = "未检测到新进程启动，也没有重发指令，请手动检查电脑端状态。",
                    latestBootId = newBootId,
                    legacyMode = false,
                    pollCount = nextPollCount,
                    updatedAtMs = nowMs,
                )
            } else {
                current.copy(
                    phase = HostOpsRestartPhase.Verifying,
                    message = "正在核实电脑端重启状态…",
                    detail = "已等待 ${elapsedMs / 1000} 秒，启动标识尚未变化。",
                    latestBootId = newBootId,
                    legacyMode = false,
                    pollCount = nextPollCount,
                    updatedAtMs = nowMs,
                )
            }
        }

        is HostOpsProbeParseResult.Legacy -> {
            val snap = probeResult.snapshot
            if (snap.pendingRestartActive) {
                val waited = snap.pendingRestartWaitedSec ?: ((elapsedMs / 1000L).toInt())
                val remaining = snap.pendingRestartRemainingCount ?: if (snap.activeSessionsKnown) snap.activeSessionsCount else null
                if (nextPollCount >= config.legacyMaxPolls || elapsedMs >= config.queueMaxTrackMs) {
                    return current.copy(
                        phase = HostOpsRestartPhase.TimedOut,
                        message = "旧版插件排队观察已暂停，请稍后手动刷新状态",
                        detail = snap.pendingRestartSummary ?: "为避免频繁触发更新检查，已停止自动轮询。",
                        waitedSec = waited,
                        remainingCount = remaining,
                        sawQueue = true,
                        sawDisconnect = nextSawDisconnect,
                        legacyMode = true,
                        pollCount = nextPollCount,
                        updatedAtMs = nowMs,
                    )
                }
                return current.copy(
                    phase = HostOpsRestartPhase.Queued,
                    message = if (remaining != null) {
                        "排队等待中：仍有 $remaining 个任务在运行（旧版插件）"
                    } else {
                        "排队等待中（旧版插件）"
                    },
                    detail = snap.pendingRestartSummary ?: "已等待 ${waited} 秒，将低频观察状态。",
                    waitedSec = waited,
                    remainingCount = remaining,
                    sawQueue = true,
                    sawDisconnect = nextSawDisconnect,
                    legacyMode = true,
                    pollCount = nextPollCount,
                    updatedAtMs = nowMs,
                )
            }

            if (current.sawQueue && !nextSawDisconnect) {
                return current.copy(
                    phase = HostOpsRestartPhase.QueueDisappearedUnverified,
                    message = "排队已消失，重启结果待核实（旧版插件）",
                    detail = "旧版插件未提供启动标识，无法确认是否已重启或已取消。",
                    sawDisconnect = false,
                    legacyMode = true,
                    pollCount = nextPollCount,
                    updatedAtMs = nowMs,
                )
            }

            // Legacy plugin has no processBootId -> strictly unverified!
            return current.copy(
                phase = HostOpsRestartPhase.UnverifiedMissingBootId,
                message = HOST_OPS_UNVERIFIED_RECONNECT_LABEL,
                detail = "旧版插件未提供启动标识，只能确认已恢复响应，不能确认是否已完成重启。",
                sawDisconnect = nextSawDisconnect,
                legacyMode = true,
                pollCount = nextPollCount,
                updatedAtMs = nowMs,
            )
        }

        is HostOpsProbeParseResult.Invalid -> {
            if (elapsedMs >= config.reconnectTimeoutMs) {
                return current.copy(
                    phase = HostOpsRestartPhase.TimedOut,
                    message = "等待核实超时：电脑端回执异常",
                    detail = probeResult.reason,
                    sawDisconnect = nextSawDisconnect,
                    pollCount = nextPollCount,
                    updatedAtMs = nowMs,
                )
            }
            return current.copy(
                phase = HostOpsRestartPhase.Verifying,
                message = "已收到回应，但回执格式暂不可核实",
                detail = probeResult.reason,
                sawDisconnect = nextSawDisconnect,
                pollCount = nextPollCount,
                updatedAtMs = nowMs,
            )
        }
    }
}
