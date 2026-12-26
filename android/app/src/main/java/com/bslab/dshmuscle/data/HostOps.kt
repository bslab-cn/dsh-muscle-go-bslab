package com.bslab.dshmuscle.data

import org.json.JSONObject

enum class HostOpsProtocol {
    Unknown,
    ProbeV1,
    LegacyMarkdown,
}

/**
 * Lightweight read-only probe payload returned by `/dsh-host probe` (JSON).
 */
data class HostOpsProbe(
    val dshHostOps: Int,
    val processBootId: String?,
    val currentVersion: String?,
    val reloadSeq: Int?,
    val connectedUiClients: Int?,
    val restarting: Boolean?,
    val activeSessionsCount: Int?,
    val pendingRestartActive: Boolean?,
    val pendingRestartWaitedSec: Int?,
    val pendingRestartRemainingCount: Int?,
    val autoResumeEnabled: Boolean?,
    val rawText: String = "",
)

sealed interface HostOpsProbeParseResult {
    data class V1(val probe: HostOpsProbe) : HostOpsProbeParseResult
    data class Legacy(val snapshot: HostOpsSnapshot) : HostOpsProbeParseResult
    data class Invalid(val reason: String, val rawText: String) : HostOpsProbeParseResult
}

/**
 * Structured snapshot parsed from `/dsh-host status` markdown output or merged
 * with lightweight `/dsh-host probe` JSON receipts.
 */
data class HostOpsSnapshot(
    val hostName: String = "电脑端主机",
    val currentVersion: String? = null,
    val channel: String? = null,
    val latestVersion: String? = null,
    val hasUpdate: Boolean = false,
    val updateSummary: String? = null,
    val pendingInstallSummary: String? = null,
    val pendingReadyToInstall: Boolean = false,
    val activeSessionsCount: Int = 0,
    val connectedUiClients: Int = 0,
    val screenSummary: String? = null,
    val autoSleepEnabled: Boolean = false,
    val autoResumeSummary: String? = null,
    val pendingRestartActive: Boolean = false,
    val pendingRestartSummary: String? = null,
    val lastResumeSummary: String? = null,
    val rawText: String = "",
    val activeSessionsKnown: Boolean = false,
    val connectedUiClientsKnown: Boolean = false,
    val autoResumeEnabled: Boolean? = null,
    val processBootId: String? = null,
    val reloadSeq: Int? = null,
    val restarting: Boolean? = null,
    val pendingRestartWaitedSec: Int? = null,
    val pendingRestartRemainingCount: Int? = null,
    val protocolMode: HostOpsProtocol = HostOpsProtocol.Unknown,
) {
    /** Merges a lightweight probe receipt while keeping richer status/update fields intact. */
    fun mergeProbe(probe: HostOpsProbe): HostOpsSnapshot {
        val nextPendingActive = probe.pendingRestartActive ?: pendingRestartActive
        val nextWaited = probe.pendingRestartWaitedSec ?: if (nextPendingActive) pendingRestartWaitedSec else null
        val nextRemaining = probe.pendingRestartRemainingCount ?: if (nextPendingActive) pendingRestartRemainingCount else null
        val nextPendingSummary = when {
            !nextPendingActive -> null
            nextWaited != null && nextRemaining != null -> "已等待 ${nextWaited} 秒，仍有 $nextRemaining 个任务在运行"
            nextRemaining != null -> "仍有 $nextRemaining 个任务在运行"
            nextWaited != null -> "已等待 ${nextWaited} 秒，正在等待任务完成"
            else -> pendingRestartSummary
        }
        val nextAutoResume = probe.autoResumeEnabled ?: autoResumeEnabled
        val nextAutoResumeSummary = when (probe.autoResumeEnabled) {
            true -> "已开启（探针实时状态）"
            false -> "已关闭（探针实时状态）"
            null -> autoResumeSummary
        }
        return copy(
            currentVersion = probe.currentVersion ?: currentVersion,
            activeSessionsCount = probe.activeSessionsCount ?: activeSessionsCount,
            activeSessionsKnown = (probe.activeSessionsCount != null) || activeSessionsKnown,
            connectedUiClients = probe.connectedUiClients ?: connectedUiClients,
            connectedUiClientsKnown = (probe.connectedUiClients != null) || connectedUiClientsKnown,
            autoResumeEnabled = nextAutoResume,
            autoResumeSummary = nextAutoResumeSummary,
            pendingRestartActive = nextPendingActive,
            pendingRestartSummary = nextPendingSummary,
            pendingRestartWaitedSec = nextWaited,
            pendingRestartRemainingCount = nextRemaining,
            processBootId = probe.processBootId ?: processBootId,
            reloadSeq = probe.reloadSeq ?: reloadSeq,
            restarting = probe.restarting ?: restarting,
            protocolMode = HostOpsProtocol.ProbeV1,
        )
    }
}

private val hostNameRe = Regex("""电脑端 DSH 状态[（(]([^）)]+)[）)]""")
private val currentVersionRe = Regex("""当前版本[：:]\s*`?([^`\s（(]+)`?(?:[（(]通道[：:]\s*([^）)]+)[）)])?""")
private val latestVersionRe = Regex("""官方最新[：:]\s*(.+)""")
private val backtickRe = Regex("""`([^`]+)`""")
private val pendingInstallRe = Regex("""待安装缓存[：:]\s*(.+)""")
private val activeCountsRe = Regex("""活跃任务[：:]\s*(\d+)\s*个(?:\s*[·•]\s*在线桌面窗口[：:]\s*(\d+)\s*个)?""")
private val screenProtectRe = Regex("""屏幕保护[：:]\s*(.+)""")
private val autoResumeRe = Regex("""重启自动续跑[：:]\s*(.+)""")
private val pendingRestartRe = Regex("""排队重启中[：:]\s*(.+)""")
private val pendingWaitedRe = Regex("""(?:已等(?:待)?)\s*(\d+)\s*秒""")
private val pendingRemainingRe = Regex("""(?:剩余|仍有|还剩)\s*(\d+)\s*个""")
private val lastResumeRe = Regex("""上次重启自动续跑[：:]\s*(.+)""")
private val offWordRe = Regex("""\boff\b""")
private val onWordRe = Regex("""\bon\b""")

fun parseAutoResumeBoolean(raw: String?): Boolean? {
    val text = raw?.trim()?.lowercase().orEmpty()
    if (text.isEmpty()) return null
    return when {
        "已关" in text || "关闭" in text || "未开" in text || "disabled" in text ||
            offWordRe.containsMatchIn(text) -> false
        "已开" in text || "开启" in text || "enabled" in text ||
            onWordRe.containsMatchIn(text) -> true
        else -> null
    }
}

fun looksLikeHostOpsStatusMarkdown(rawText: String): Boolean {
    val text = rawText.trim()
    if (text.isEmpty()) return false
    return hostNameRe.containsMatchIn(text) ||
        currentVersionRe.containsMatchIn(text) ||
        activeCountsRe.containsMatchIn(text) ||
        screenProtectRe.containsMatchIn(text) ||
        autoResumeRe.containsMatchIn(text) ||
        pendingRestartRe.containsMatchIn(text) ||
        text.contains("电脑端 DSH 状态")
}

private fun JSONObject.optCleanString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val raw = opt(key) as? String ?: return null
    return raw.trim().ifEmpty { null }
}

private fun JSONObject.optExactInt(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return when (val raw = opt(key)) {
        is Int -> raw
        is Long -> raw.toInt()
        is Number -> raw.toInt()
        is String -> raw.trim().toIntOrNull()
        else -> null
    }
}

private fun JSONObject.optExactBoolean(key: String): Boolean? {
    if (!has(key) || isNull(key)) return null
    return when (val raw = opt(key)) {
        is Boolean -> raw
        is String -> when (raw.trim().lowercase()) {
            "true", "1", "on", "yes" -> true
            "false", "0", "off", "no" -> false
            else -> null
        }
        else -> null
    }
}

fun parseHostOpsProbe(rawText: String?): HostOpsProbeParseResult {
    val text = rawText?.trim().orEmpty()
    if (text.isEmpty()) {
        return HostOpsProbeParseResult.Invalid("电脑端返回了空内容", "")
    }
    if (text.startsWith("{")) {
        val obj = runCatching { JSONObject(text) }.getOrNull()
        if (obj != null) {
            val protoVer = obj.optExactInt("dshHostOps")
            val hasKnownProbeFields = obj.has("processBootId") || obj.has("reloadSeq") || obj.has("restarting")
            if (protoVer != null && protoVer >= 1) {
                return HostOpsProbeParseResult.V1(
                    HostOpsProbe(
                        dshHostOps = protoVer,
                        processBootId = obj.optCleanString("processBootId"),
                        currentVersion = obj.optCleanString("currentVersion"),
                        reloadSeq = obj.optExactInt("reloadSeq")?.coerceAtLeast(0),
                        connectedUiClients = obj.optExactInt("connectedUiClients")?.coerceAtLeast(0),
                        restarting = obj.optExactBoolean("restarting"),
                        activeSessionsCount = obj.optExactInt("activeSessionsCount")?.coerceAtLeast(0),
                        pendingRestartActive = obj.optExactBoolean("pendingRestartActive"),
                        pendingRestartWaitedSec = obj.optExactInt("pendingRestartWaitedSec")?.coerceAtLeast(0),
                        pendingRestartRemainingCount = obj.optExactInt("pendingRestartRemainingCount")?.coerceAtLeast(0),
                        autoResumeEnabled = obj.optExactBoolean("autoResumeEnabled"),
                        rawText = text,
                    ),
                )
            }
            if (hasKnownProbeFields) {
                return HostOpsProbeParseResult.Invalid("探针协议版本缺失或不受支持", text)
            }
        }
    }
    if (looksLikeHostOpsStatusMarkdown(text)) {
        val snap = parseHostOpsStatus(text).copy(protocolMode = HostOpsProtocol.LegacyMarkdown)
        return HostOpsProbeParseResult.Legacy(snap)
    }
    return HostOpsProbeParseResult.Invalid("未识别的电脑端维护回执", text)
}

fun parseHostOpsStatus(rawText: String): HostOpsSnapshot {
    val text = rawText.trim()
    if (text.isEmpty()) return HostOpsSnapshot()

    val hostName = hostNameRe.find(text)?.groupValues?.getOrNull(1)?.trim()?.ifEmpty { null } ?: "电脑端主机"
    val verMatch = currentVersionRe.find(text)
    val currentVersion = verMatch?.groupValues?.getOrNull(1)?.trim()?.ifEmpty { null }
    val channel = verMatch?.groupValues?.getOrNull(2)?.trim()?.ifEmpty { null }

    val latestLine = latestVersionRe.find(text)?.groupValues?.getOrNull(1)?.trim()
    val latestVersion = latestLine?.let { backtickRe.find(it)?.groupValues?.getOrNull(1)?.trim() }
    val hasUpdate = latestLine?.contains("有新版本") == true

    val pendingLine = pendingInstallRe.find(text)?.groupValues?.getOrNull(1)?.trim()
    val pendingReady = pendingLine?.contains("已就绪") == true

    val countsMatch = activeCountsRe.find(text)
    val activeSessionsRaw = countsMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
    val connectedUiRaw = countsMatch?.groupValues?.getOrNull(2)?.toIntOrNull()

    val screenLine = screenProtectRe.find(text)?.groupValues?.getOrNull(1)?.trim()
    val autoSleepEnabled = screenLine?.let { it.contains("已开") && !it.contains("已关") } == true

    val autoResumeLine = autoResumeRe.find(text)?.groupValues?.getOrNull(1)?.trim()
    val autoResumeEnabled = parseAutoResumeBoolean(autoResumeLine)
    val pendingRestartLine = pendingRestartRe.find(text)?.groupValues?.getOrNull(1)?.trim()
    val waitedSec = pendingRestartLine?.let { pendingWaitedRe.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
    val remainingCount = pendingRestartLine?.let { pendingRemainingRe.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
    val lastResumeLine = lastResumeRe.find(text)?.groupValues?.getOrNull(1)?.trim()

    val protocolMode = if (looksLikeHostOpsStatusMarkdown(text)) {
        HostOpsProtocol.LegacyMarkdown
    } else {
        HostOpsProtocol.Unknown
    }

    return HostOpsSnapshot(
        hostName = hostName,
        currentVersion = currentVersion,
        channel = channel,
        latestVersion = latestVersion,
        hasUpdate = hasUpdate,
        updateSummary = latestLine,
        pendingInstallSummary = pendingLine,
        pendingReadyToInstall = pendingReady,
        activeSessionsCount = activeSessionsRaw ?: 0,
        connectedUiClients = connectedUiRaw ?: 0,
        screenSummary = screenLine,
        autoSleepEnabled = autoSleepEnabled,
        autoResumeSummary = autoResumeLine,
        pendingRestartActive = !pendingRestartLine.isNullOrBlank(),
        pendingRestartSummary = pendingRestartLine,
        lastResumeSummary = lastResumeLine,
        rawText = text,
        activeSessionsKnown = activeSessionsRaw != null,
        connectedUiClientsKnown = connectedUiRaw != null,
        autoResumeEnabled = autoResumeEnabled,
        pendingRestartWaitedSec = waitedSec,
        pendingRestartRemainingCount = remainingCount,
        protocolMode = protocolMode,
    )
}
