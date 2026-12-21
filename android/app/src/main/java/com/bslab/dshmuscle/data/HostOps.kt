package com.bslab.dshmuscle.data

/**
 * Structured snapshot parsed from `/dsh-host status` markdown output so the
 * remote maintenance sheet works over Relay/5G/LAN without direct HTTP access.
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
)

private val hostNameRe = Regex("""电脑端 DSH 状态[（(]([^）)]+)[）)]""")
private val currentVersionRe = Regex("""当前版本[：:]\s*`?([^`\s（(]+)`?(?:[（(]通道[：:]\s*([^）)]+)[）)])?""")
private val latestVersionRe = Regex("""官方最新[：:]\s*(.+)""")
private val backtickRe = Regex("""`([^`]+)`""")
private val pendingInstallRe = Regex("""待安装缓存[：:]\s*(.+)""")
private val activeCountsRe = Regex("""活跃任务[：:]\s*(\d+)\s*个(?:\s*[·•]\s*在线桌面窗口[：:]\s*(\d+)\s*个)?""")
private val screenProtectRe = Regex("""屏幕保护[：:]\s*(.+)""")
private val autoResumeRe = Regex("""重启自动续跑[：:]\s*(.+)""")
private val pendingRestartRe = Regex("""排队重启中[：:]\s*(.+)""")
private val lastResumeRe = Regex("""上次重启自动续跑[：:]\s*(.+)""")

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
    val activeSessions = countsMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    val connectedUi = countsMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0

    val screenLine = screenProtectRe.find(text)?.groupValues?.getOrNull(1)?.trim()
    val autoSleepEnabled = screenLine?.let { it.contains("已开") && !it.contains("已关") } == true

    val autoResumeLine = autoResumeRe.find(text)?.groupValues?.getOrNull(1)?.trim()
    val pendingRestartLine = pendingRestartRe.find(text)?.groupValues?.getOrNull(1)?.trim()
    val lastResumeLine = lastResumeRe.find(text)?.groupValues?.getOrNull(1)?.trim()

    return HostOpsSnapshot(
        hostName = hostName,
        currentVersion = currentVersion,
        channel = channel,
        latestVersion = latestVersion,
        hasUpdate = hasUpdate,
        updateSummary = latestLine,
        pendingInstallSummary = pendingLine,
        pendingReadyToInstall = pendingReady,
        activeSessionsCount = activeSessions,
        connectedUiClients = connectedUi,
        screenSummary = screenLine,
        autoSleepEnabled = autoSleepEnabled,
        autoResumeSummary = autoResumeLine,
        pendingRestartActive = !pendingRestartLine.isNullOrBlank(),
        pendingRestartSummary = pendingRestartLine,
        lastResumeSummary = lastResumeLine,
        rawText = text,
    )
}
