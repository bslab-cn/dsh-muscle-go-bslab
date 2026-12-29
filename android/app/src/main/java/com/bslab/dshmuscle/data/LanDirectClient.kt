package com.bslab.dshmuscle.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import org.json.JSONObject

data class LanDirectTicket(
    val lanUrls: List<String>,
    val token: String,
    val expiresAtMs: Long,
    val rpcReady: Boolean,
)

sealed interface LanRpcOutcome {
    /** [valueJson] is the raw JSON text of the response `value` (may be `null`). */
    data class Success(val valueJson: String) : LanRpcOutcome
    data class BusinessError(val code: String, val message: String) : LanRpcOutcome
    data object Fallback : LanRpcOutcome
}

class LanConnectException(message: String, cause: Throwable? = null) : IOException(message, cause)

data class LanHttpResponse(val status: Int, val body: String)

/** Minimal HTTP seam so the client can be tested without a real network. */
fun interface LanHttpTransport {
    @Throws(IOException::class)
    fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): LanHttpResponse
}

class UrlConnectionLanTransport : LanHttpTransport {
    override fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): LanHttpResponse {
        val conn = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
            }
            try {
                conn.connect()
            } catch (e: IOException) {
                throw LanConnectException(e.message ?: "LAN connect failed", e)
            }
            if (body != null) {
                val out = try {
                    conn.outputStream
                } catch (e: java.net.ConnectException) {
                    throw LanConnectException(e.message ?: "LAN connect failed", e)
                } catch (e: java.net.NoRouteToHostException) {
                    throw LanConnectException(e.message ?: "LAN no route to host", e)
                } catch (e: java.net.UnknownHostException) {
                    throw LanConnectException(e.message ?: "LAN unknown host", e)
                }
                out.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            return LanHttpResponse(status, text)
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * LAN-first direct channel to the paired computer. Any transport / auth / gateway failure
 * deactivates the session so callers seamlessly fall back to the encrypted cloud relay.
 */
class LanDirectClient(
    private val transport: LanHttpTransport = UrlConnectionLanTransport(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val allowLoopback: Boolean = false,
    @Volatile var onRouteChanged: (String) -> Unit = {},
    @Volatile var onRenewalNeeded: () -> Unit = {},
) {
    private class Session(val baseUrl: String, val token: String, val expiresAtMs: Long)

    @Volatile private var session: Session? = null
    @Volatile private var route: String = ROUTE_RELAY
    @Volatile private var lastRenewalSignalMs: Long = 0L
    private val lock = Any()

    val isActive: Boolean get() = session != null
    val currentRoute: String get() = route

    fun needsRenewal(nowMs: Long = clock(), leadMs: Long = RENEWAL_LEAD_MS): Boolean {
        val s = session ?: return false
        return s.expiresAtMs - nowMs in 1..leadMs
    }

    fun parseTicket(raw: String?): LanDirectTicket? {
        if (raw.isNullOrBlank()) return null
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { JSONObject(raw.substring(start, end + 1)) }.getOrNull() ?: return null
        if (!obj.optBoolean("ok", false)) return null
        val arr = obj.optJSONArray("lanUrls") ?: return null
        val urls = (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf(String::isNotEmpty) }
        val token = obj.optString("token").trim()
        if (urls.isEmpty() || token.isEmpty()) return null
        return LanDirectTicket(urls, token, obj.optLong("expiresAtMs", 0L), obj.optBoolean("rpcReady", false))
    }

    /** Probes each private http LAN url in order; the first healthy one becomes the active session. */
    fun probeAndActivate(ticket: LanDirectTicket, nowMs: Long = clock()): Boolean {
        if (!ticket.rpcReady || ticket.token.isBlank() || ticket.expiresAtMs <= nowMs) return false
        for (raw in ticket.lanUrls) {
            val base = raw.trim().trimEnd('/')
            if (!isAllowedLanUrl(base)) continue
            val ok = try {
                val resp = transport.request(
                    "GET", "$base/health", authHeaders(ticket.token), null, PROBE_TIMEOUT_MS, PROBE_TIMEOUT_MS,
                )
                resp.status == 200 && runCatching {
                    val o = JSONObject(resp.body)
                    o.optBoolean("ok", false) && o.optBoolean("lan", false) && o.optBoolean("rpcReady", false)
                }.getOrDefault(false)
            } catch (_: Exception) {
                false
            }
            if (ok) {
                synchronized(lock) {
                    session = Session(base, ticket.token, ticket.expiresAtMs)
                    lastRenewalSignalMs = 0L
                }
                setRoute(ROUTE_LAN)
                return true
            }
        }
        return false
    }

    fun tryCallRpc(endpoint: String, argsJson: String): LanRpcOutcome {
        if (endpoint == "commands/execute" && argsJson.contains("/lan-direct")) return LanRpcOutcome.Fallback
        if (endpoint == "\$events/result") return LanRpcOutcome.Fallback
        if (argsJson.contains(".dsh-remote-message-file/")) return LanRpcOutcome.Fallback
        val s = session ?: return LanRpcOutcome.Fallback
        val now = clock()
        if (now >= s.expiresAtMs) {
            deactivate()
            return LanRpcOutcome.Fallback
        }
        if (s.expiresAtMs - now <= RENEWAL_LEAD_MS) {
            val shouldSignal = synchronized(lock) {
                if (now - lastRenewalSignalMs >= RENEWAL_SIGNAL_COOLDOWN_MS) {
                    lastRenewalSignalMs = now
                    true
                } else {
                    false
                }
            }
            if (shouldSignal) runCatching { onRenewalNeeded() }
        }
        val body = try {
            JSONObject().put("endpoint", endpoint).put("args", JSONObject(argsJson)).toString()
        } catch (_: Exception) {
            return LanRpcOutcome.Fallback
        }
        val resp = try {
            transport.request(
                "POST", "${s.baseUrl}/rpc",
                authHeaders(s.token) + ("Content-Type" to "application/json"),
                body, RPC_CONNECT_TIMEOUT_MS, readTimeoutMsFor(endpoint, argsJson),
            )
        } catch (_: LanConnectException) {
            return failover(s)
        } catch (_: Exception) {
            return failoverOrAmbiguous(s, endpoint, argsJson)
        }
        if (resp.status == 401 || resp.status == 403 || resp.status == 404) return failover(s)
        if (resp.status != 200) return failoverOrAmbiguous(s, endpoint, argsJson)
        val obj = try {
            JSONObject(resp.body)
        } catch (_: Exception) {
            return failoverOrAmbiguous(s, endpoint, argsJson)
        }
        if (obj.optBoolean("ok", false)) {
            val v = obj.opt("value")
            val json = if (v == null || v === JSONObject.NULL) {
                "null"
            } else if (v is String) {
                JSONObject.quote(v)
            } else {
                v.toString()
            }
            return LanRpcOutcome.Success(json)
        }
        val err = obj.opt("error")
        val code: String
        val message: String
        if (err is JSONObject) {
            code = err.opt("code")?.toString().orEmpty()
            message = err.optString("message")
        } else {
            code = err?.toString().orEmpty()
            message = code
        }
        if (code == "gateway_unavailable" || code == "401" || code == "unauthorized") return failover(s)
        if (code == "TIMEOUT") return failoverOrAmbiguous(s, endpoint, argsJson)
        if (code in RELAY_FALLBACK_ERROR_CODES) return LanRpcOutcome.Fallback
        return LanRpcOutcome.BusinessError(code, message)
    }

    fun deactivate() {
        synchronized(lock) { session = null }
        setRoute(ROUTE_RELAY)
    }

    private fun failover(s: Session): LanRpcOutcome {
        synchronized(lock) { if (session === s) session = null }
        setRoute(ROUTE_RELAY)
        return LanRpcOutcome.Fallback
    }

    private fun failoverOrAmbiguous(s: Session, endpoint: String, argsJson: String = ""): LanRpcOutcome {
        if (isSafeToRetryAfterWrite(endpoint, argsJson)) return failover(s)
        synchronized(lock) { if (session === s) session = null }
        setRoute(ROUTE_RELAY)
        return LanRpcOutcome.BusinessError(
            "TIMEOUT",
            "局域网响应超时，结果未确认，为防重复执行未自动重发",
        )
    }

    private fun setRoute(next: String) {
        val changed = synchronized(lock) {
            val c = route != next
            route = next
            c
        }
        if (changed) runCatching { onRouteChanged(next) }
    }

    private fun authHeaders(token: String) = mapOf("Authorization" to "Bearer $token")

    private fun isAllowedLanUrl(url: String): Boolean {
        if (!url.startsWith("http://", ignoreCase = true)) return false
        val host = runCatching { URL(url).host }.getOrNull().orEmpty()
        val p = host.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4 || p.any { it !in 0..255 }) return false
        return when {
            p[0] == 10 -> true
            p[0] == 172 && p[1] in 16..31 -> true
            p[0] == 192 && p[1] == 168 -> true
            p[0] == 169 && p[1] == 254 -> true
            p[0] == 127 -> allowLoopback
            else -> false
        }
    }

    companion object {
        const val ROUTE_LAN = "lan"
        const val ROUTE_RELAY = "relay"
        const val PROBE_TIMEOUT_MS = 800
        const val RPC_CONNECT_TIMEOUT_MS = 1500
        const val RPC_READ_TIMEOUT_MS = 65_000
        const val HEAVY_RPC_READ_TIMEOUT_MS = 90_000
        const val SPEECH_RPC_READ_TIMEOUT_MS = 180_000
        const val PHONE_BRIDGE_FAST_READ_TIMEOUT_MS = 6_000
        const val PHONE_BRIDGE_UPLOAD_READ_TIMEOUT_MS = 10_000
        const val PHONE_BRIDGE_POLL_READ_TIMEOUT_MS = 14_500
        const val PHONE_BRIDGE_BRIEF_READ_TIMEOUT_MS = 15_000
        const val RENEWAL_LEAD_MS = 5 * 60_000L
        const val RENEWAL_SIGNAL_COOLDOWN_MS = 30_000L
        private val SAFE_TO_RETRY_AFTER_WRITE_ENDPOINTS = setOf(
            "session/list",
            "session/projections",
            "session/events",
            "session/page",
            "session/search",
            "models/catalog",
            "session/modelCatalog",
            "permissionPresets/catalog",
            "agentPresets/list",
            "commands/list",
            "directoryPicker/list",
            "workspaceFiles/list",
            "workspaceFiles/read",
            "workspaceFiles/readBytes",
            "fileReferences/list",
            "fileUploads/upload",
            "goals/get",
            "schedule/catalog",
            "schedule/history",
            "deviceHub/list",
            "appAuth/list",
            "appAuth/usage",
            "terminal/list",
            "settings/describe",
            "speech/transcribe",
            "cotTranslation/translate",
            "officeKit/render",
            "officeToPdf/render",
        )
        private val RELAY_FALLBACK_ERROR_CODES = setOf(
            "directory-picker/unavailable",
            "directory-picker-unavailable",
            "gateway/invocation-unavailable",
            "gateway/interactions-forbidden",
            "lan_relay_required",
        )
        private val IDEMPOTENT_PHONE_BRIDGE_ACTIONS = setOf(
            "poll",
            "result",
            "result_chunk",
            "result_attachment",
            "status",
            "voice_status",
            "cancel_task",
            "emergency_stop",
            "brief_summarize",
        )

        internal fun parsePhoneBridgePayload(endpoint: String, argsJson: String): JSONObject? {
            if (endpoint != "commands/execute" || !argsJson.contains("phone-bridge")) return null
            val line = runCatching { JSONObject(argsJson).optString("line") }.getOrNull()?.trim() ?: return null
            if (!line.startsWith("/phone-bridge")) return null
            val rawPayload = line.removePrefix("/phone-bridge").trim()
            if (rawPayload.isEmpty()) return JSONObject().put("action", "status")
            return runCatching { JSONObject(rawPayload) }.getOrNull()
        }

        @JvmOverloads
        fun readTimeoutMsFor(endpoint: String, argsJson: String = ""): Int = when (endpoint) {
            "speech/transcribe" -> SPEECH_RPC_READ_TIMEOUT_MS
            "officeKit/render", "officeToPdf/render" -> HEAVY_RPC_READ_TIMEOUT_MS
            "fileUploads/upload" -> if (argsJson.contains("pb-result-")) PHONE_BRIDGE_UPLOAD_READ_TIMEOUT_MS else HEAVY_RPC_READ_TIMEOUT_MS
            "commands/execute" -> {
                val pb = parsePhoneBridgePayload(endpoint, argsJson)
                if (pb == null) {
                    RPC_READ_TIMEOUT_MS
                } else {
                    when (pb.optString("action")) {
                        "poll" -> PHONE_BRIDGE_POLL_READ_TIMEOUT_MS
                        "brief_summarize" -> PHONE_BRIDGE_BRIEF_READ_TIMEOUT_MS
                        else -> PHONE_BRIDGE_FAST_READ_TIMEOUT_MS
                    }
                }
            }
            else -> RPC_READ_TIMEOUT_MS
        }

        @JvmOverloads
        fun isSafeToRetryAfterWrite(endpoint: String, argsJson: String = ""): Boolean {
            if (endpoint in SAFE_TO_RETRY_AFTER_WRITE_ENDPOINTS) return true
            val pb = parsePhoneBridgePayload(endpoint, argsJson) ?: return false
            val action = pb.optString("action")
            if (action in IDEMPOTENT_PHONE_BRIDGE_ACTIONS) return true
            return action == "voice_task" && pb.optString("requestId").isNotBlank()
        }
    }
}
