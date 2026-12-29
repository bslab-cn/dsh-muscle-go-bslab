package com.bslab.dshmuscle.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * 解析后的配对载荷。
 * 支持从 `dshmuscle://pair?...` URI、JSON 字符串或直接服务器 URL 中提取。
 */
data class PairingPayload(
    val server: String,
    val fingerprint: String? = null,
    val email: String? = null,
    val hostName: String? = null,
    val hostId: String? = null,
    val token: String? = null,
    val directEndpoints: List<String> = emptyList(),
    val protocol: String? = null,
)

const val MISSING_RELAY_SERVER_MESSAGE =
    "配对链接缺少中转服务器地址，请先填写服务器地址或在电脑端配置 --relay-url"

/**
 * 解析用户粘贴的配对链接、二维码内容或直接服务器地址。
 *
 * 支持格式：
 * 1. `dshmuscle://pair?server=...&fingerprint=...&email=...&name=...`
 * 2. JSON 文本，例如 `{"server":"https://...","fingerprint":"...","email":"...","name":"..."}`
 * 3. 直接的 `https://...` 或 `http://...` 地址
 *
 * 若 `mlnk` 直连配对内容省略了 `server`，仅在提供有效 [fallbackServer] 时借用其作为账号认证服务器地址。
 */
fun parsePairingInput(raw: String, fallbackServer: String? = null): PairingPayload? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null

    // 1. 自定义配对 URI: dshmuscle://pair?...
    if (trimmed.startsWith("dshmuscle://", ignoreCase = true)) {
        return parsePairingUri(trimmed, fallbackServer)
    }

    // 2. JSON 文本
    if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
        return parsePairingJson(trimmed, fallbackServer)
    }

    // 3. 直接 URL
    if (trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("http://", ignoreCase = true)
    ) {
        val normalized = normalizeServerUrl(trimmed) ?: return null
        return PairingPayload(server = normalized)
    }

    return null
}

/** 判断原始输入是否为缺少 `server` 字段的直连型 `mlnk` 配对内容。 */
fun isMissingRelayServerPairing(raw: String?): Boolean {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    if (parsePairingInput(trimmed) != null) return false
    return parsePairingInput(trimmed, fallbackServer = "https://fallback.invalid") != null
}

/**
 * 判断给定地址是否属于局域网私网地址，
 * 用于在登录界面高亮「局域网零中转直连」。
 */
fun isLocalDirectUrl(url: String): Boolean {
    val host = extractHost(url) ?: return false
    val lower = host.lowercase()

    if (lower.endsWith(".local")) return true
    if (lower.startsWith("192.168.") || lower.startsWith("10.")) return true

    val parts = lower.split('.')
    if (parts.size == 4) {
        val a = parts[0].toIntOrNull()
        val b = parts[1].toIntOrNull()
        val c = parts[2].toIntOrNull()
        val d = parts[3].toIntOrNull()
        if (a != null && b != null && c != null && d != null &&
            a in 0..255 && b in 0..255 && c in 0..255 && d in 0..255
        ) {
            // 172.16.0.0/12
            if (a == 172 && b in 16..31) return true
        }
    }

    return false
}

@Deprecated("Use isLocalDirectUrl instead", ReplaceWith("isLocalDirectUrl(url)"))
fun isLanOrTailscaleUrl(url: String): Boolean = isLocalDirectUrl(url)

private fun parsePairingUri(raw: String, fallbackServer: String?): PairingPayload? {
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    val query = uri.rawQuery ?: return null
    val params = mutableMapOf<String, String>()
    val directEndpoints = mutableListOf<String>()
    for (pair in query.split('&')) {
        if (pair.isBlank()) continue
        val idx = pair.indexOf('=')
        if (idx <= 0) continue
        val key = decode(pair.substring(0, idx)).lowercase()
        val value = decode(pair.substring(idx + 1)).trim()
        if (value.isEmpty()) continue
        if (key == "direct") {
            value.split(',').forEach { part ->
                val trimmed = part.trim()
                if (trimmed.isNotEmpty() && trimmed !in directEndpoints) {
                    directEndpoints.add(trimmed)
                }
            }
        } else {
            params[key] = value
        }
    }

    val protocol = params["proto"] ?: params["protocol"]
    val rawServer = params["server"]
    val server = if (!rawServer.isNullOrBlank()) {
        normalizeServerUrl(rawServer) ?: return null
    } else if (protocol != null && protocol.startsWith("mlnk", ignoreCase = true) && directEndpoints.isNotEmpty()) {
        fallbackServer?.let(::normalizeServerUrl) ?: return null
    } else {
        return null
    }
    return PairingPayload(
        server = server,
        fingerprint = params["fp"] ?: params["fingerprint"],
        email = params["email"],
        hostName = params["name"] ?: params["hostname"],
        hostId = params["host"] ?: params["hostid"],
        token = params["token"],
        directEndpoints = directEndpoints,
        protocol = protocol,
    )
}

private fun parsePairingJson(raw: String, fallbackServer: String?): PairingPayload? {
    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null

    fun optNonBlank(vararg keys: String): String? {
        for (key in keys) {
            val v = json.optString(key).trim()
            if (v.isNotEmpty()) return v
        }
        return null
    }

    val directEndpoints = mutableListOf<String>()
    when (val rawDirect = json.opt("direct")) {
        is JSONArray -> {
            for (i in 0 until rawDirect.length()) {
                val ep = rawDirect.optString(i).trim()
                if (ep.isNotEmpty() && ep !in directEndpoints) directEndpoints.add(ep)
            }
        }
        is String -> {
            rawDirect.split(',').forEach { part ->
                val ep = part.trim()
                if (ep.isNotEmpty() && ep !in directEndpoints) directEndpoints.add(ep)
            }
        }
    }

    val protocol = optNonBlank("proto", "protocol")
    val rawServer = json.optString("server").trim()
    val server = if (rawServer.isNotEmpty()) {
        normalizeServerUrl(rawServer) ?: return null
    } else if (protocol != null && protocol.startsWith("mlnk", ignoreCase = true) && directEndpoints.isNotEmpty()) {
        fallbackServer?.let(::normalizeServerUrl) ?: return null
    } else {
        return null
    }

    return PairingPayload(
        server = server,
        fingerprint = optNonBlank("fp", "fingerprint"),
        email = optNonBlank("email"),
        hostName = optNonBlank("name", "hostName", "host_name"),
        hostId = optNonBlank("host", "hostId", "host_id"),
        token = optNonBlank("token"),
        directEndpoints = directEndpoints,
        protocol = protocol,
    )
}

private fun normalizeServerUrl(raw: String): String? {
    val candidate = raw.trim().trimEnd('/')
    val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    if (uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawQuery != null ||
        uri.rawFragment != null || !uri.rawPath.isNullOrEmpty() || uri.port > 65535 || uri.port == 0
    ) return null
    return scheme + "://" + uri.rawAuthority
}

private fun extractHost(url: String): String? {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return null
    val withScheme = if (trimmed.contains("://")) trimmed else "http://$trimmed"
    return runCatching { URI(withScheme).host }.getOrNull()
}

private fun decode(value: String): String =
    runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)
