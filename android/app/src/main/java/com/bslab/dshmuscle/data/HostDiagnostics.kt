package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.Link
import uniffi.dsh_ffi.TransportStats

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
    val transportStatus: DiagCheckStatus = DiagCheckStatus.Checking,
    val transportRoute: TransportRoute? = null,
    val transportDetail: String = "检测中…",
) {
    val troubleshootingTips: List<String>
        get() = buildHostTroubleshootingTips(this)
}

fun formatTransportDiagnostics(
    stats: TransportStats?,
    fallbackLink: Link,
    fallbackTransport: String?,
): Pair<TransportRoute, String> {
    val routeRaw = stats?.route?.takeIf { it.isNotBlank() && it != "offline" } ?: fallbackTransport
    val route = TransportRouteResolver.resolve(fallbackLink, routeRaw)
    val parts = mutableListOf(TransportRouteResolver.label(route))
    val rtt = stats?.rttMs
    if (rtt != null) {
        parts += "${rtt.toLong().coerceAtLeast(1L)} ms"
    }
    if (stats?.protocol == "mlnk-v1") {
        if (stats.deflateEnabled) {
            val raw = stats.txRawBytes.toLong() + stats.rxRawBytes.toLong()
            val wire = stats.txWireBytes.toLong() + stats.rxWireBytes.toLong()
            if (raw > 0L && wire < raw) {
                val pct = (((raw - wire) * 100L) / raw).coerceIn(1L, 99L)
                parts += "透明压缩已开启（省流 ${pct}%）"
            } else {
                parts += "透明压缩已开启"
            }
        }
        if (stats.resumeSupported) {
            parts += "断网续传就绪"
        }
        if (stats.quicPunchSupported) {
            parts += "QUIC 双向穿墙就绪"
        }
    }
    return route to parts.joinToString(" · ")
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
