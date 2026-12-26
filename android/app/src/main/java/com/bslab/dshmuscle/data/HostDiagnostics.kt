package com.bslab.dshmuscle.data

enum class DiagCheckStatus {
    Checking,
    Ok,
    Warn,
    Error,
    Unknown,
}

data class HostDiagnosticsSnapshot(
    val relayStatus: DiagCheckStatus = DiagCheckStatus.Checking,
    val relayDetail: String = "检测中…",
    val relayLatencyMs: Long? = null,
    val hostStatus: DiagCheckStatus = DiagCheckStatus.Checking,
    val hostDetail: String = "检测中…",
    val hostLatencyMs: Long? = null,
    val pluginAvailability: HostOpsPluginAvailability = HostOpsPluginAvailability.Unknown,
    val pluginDetail: String = "检测中…",
    val pluginProtocolLabel: String? = null,
) {
    val troubleshootingTips: List<String>
        get() = buildHostTroubleshootingTips(this)
}

/**
 * Produces concise, privacy-safe on-site troubleshooting tips based on the
 * three independent diagnostic layers (relay, host RPC, maintenance plugin).
 */
fun buildHostTroubleshootingTips(report: HostDiagnosticsSnapshot): List<String> {
    val tips = mutableListOf<String>()
    if (report.relayStatus == DiagCheckStatus.Error) {
        tips += "中转不可达：先检查手机 Wi-Fi/蜂窝网络与代理设置，或确认中转服务正常运行。"
    }
    if (report.relayStatus == DiagCheckStatus.Ok &&
        (report.hostStatus == DiagCheckStatus.Error || report.hostStatus == DiagCheckStatus.Warn)
    ) {
        tips += "中转畅通但电脑未实际响应：请确认电脑未休眠、DSH 正在运行，且远程连接已在线。"
    }
    when (report.pluginAvailability) {
        HostOpsPluginAvailability.Missing -> {
            tips += "未检测到 /dsh-host 维护插件：普通聊天不受影响；如需远程更新、重启或息屏，请在电脑端安装并启用维护插件。"
        }
        HostOpsPluginAvailability.Unknown -> {
            if (report.hostStatus == DiagCheckStatus.Ok) {
                tips += "维护插件状态未知：可能缺少可用会话，或回执超时；可打开任一会话后重新检测。"
            }
        }
        HostOpsPluginAvailability.Available -> {
            if (report.pluginProtocolLabel?.contains("旧版") == true) {
                tips += "旧版插件支持查看状态与控屏，重连后无法自动确认是否重启。"
            }
        }
    }
    if (tips.isEmpty() &&
        report.relayStatus == DiagCheckStatus.Ok &&
        report.hostStatus == DiagCheckStatus.Ok &&
        report.pluginAvailability == HostOpsPluginAvailability.Available
    ) {
        tips += "中转、电脑实际响应与维护插件均正常。"
    }
    return tips
}
