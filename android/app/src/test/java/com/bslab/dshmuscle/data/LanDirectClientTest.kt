package com.bslab.dshmuscle.data

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LanDirectClientTest {
    private val rpcHits = AtomicInteger()
    @Volatile private var rpcStatus = 200
    @Volatile private var rpcBody = """{"ok":true,"value":{"x":1}}"""
    @Volatile private var healthBody = """{"ok":true,"lan":true,"rpcReady":true}"""
    @Volatile private var lastAuth: String? = null
    private var now = 1_000L
    private val routes = mutableListOf<String>()

    private class MiniServer(val handler: (path: String, auth: String?) -> Pair<Int, String>) {
        val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port get() = socket.localPort
        private val t = Thread {
            while (!socket.isClosed) {
                val c = try { socket.accept() } catch (_: Exception) { break }
                Thread { serve(c) }.start()
            }
        }.apply { isDaemon = true; start() }

        private fun serve(c: Socket) = c.use {
            val input = it.getInputStream()
            fun line(): String {
                val sb = StringBuilder()
                while (true) {
                    val ch = input.read()
                    if (ch < 0 || ch == '\n'.code) break
                    if (ch != '\r'.code) sb.append(ch.toChar())
                }
                return sb.toString()
            }
            val first = line().split(" ")
            var auth: String? = null
            var len = 0
            while (true) {
                val h = line()
                if (h.isEmpty()) break
                if (h.startsWith("Authorization:", true)) auth = h.substringAfter(":").trim()
                if (h.startsWith("Content-Length:", true)) len = h.substringAfter(":").trim().toInt()
            }
            repeat(len) { input.read() }
            val (status, body) = handler(first.getOrElse(1) { "" }, auth)
            val bytes = body.toByteArray()
            val out = it.getOutputStream()
            out.write("HTTP/1.1 $status X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(bytes)
            out.flush()
        }

        fun stop() = socket.close()
    }

    private lateinit var server: MiniServer

    @Before
    fun setUp() {
        server = MiniServer { path, auth ->
            lastAuth = auth
            if (path == "/health") 200 to healthBody
            else { rpcHits.incrementAndGet(); rpcStatus to rpcBody }
        }
    }

    @After
    fun tearDown() = server.stop()

    private fun url() = "http://127.0.0.1:${server.port}"
    private fun client() = LanDirectClient(clock = { now }, allowLoopback = true, onRouteChanged = { routes += it })
    private fun ticket(exp: Long = 10_000L) = LanDirectTicket(listOf(url()), "tok", exp, true)

    @Test
    fun parseTicketToleratesNoise() {
        val t = client().parseTicket("""noise {"ok":true,"lanUrls":["http://192.168.1.10:48791"],"token":"ab","expiresAtMs":1798074000000,"rpcReady":true} tail""")
        assertNotNull(t)
        assertEquals(listOf("http://192.168.1.10:48791"), t!!.lanUrls)
        assertEquals("ab", t.token)
        assertEquals(1798074000000L, t.expiresAtMs)
        assertTrue(t.rpcReady)
        assertNull(client().parseTicket(null))
        assertNull(client().parseTicket("garbage"))
        assertNull(client().parseTicket("""{"ok":false}"""))
    }

    @Test
    fun probeActivatesLan() {
        val c = client()
        assertTrue(c.probeAndActivate(ticket(), now))
        assertTrue(c.isActive)
        assertEquals(listOf("lan"), routes)
        assertEquals("Bearer tok", lastAuth)
    }

    @Test
    fun probeRejectsPublicAndHttpsAndFailures() {
        val c = LanDirectClient(clock = { now }, onRouteChanged = { routes += it })
        assertFalse(c.probeAndActivate(LanDirectTicket(listOf("http://192.0.2.1:1", "https://192.168.1.10:1"), "t", 10_000, true), now))
        assertFalse(c.isActive)
        healthBody = """{"ok":false}"""
        assertFalse(client().probeAndActivate(ticket(), now))
        assertTrue(routes.isEmpty())
    }

    @Test
    fun rpcHitsLan() {
        val c = client()
        c.probeAndActivate(ticket(), now)
        val out = c.tryCallRpc("session/list", "{}")
        assertEquals(LanRpcOutcome.Success("""{"x":1}"""), out)
        assertEquals(1, rpcHits.get())
    }

    @Test
    fun disconnectFallsBackToRelay() {
        val c = client()
        c.probeAndActivate(ticket(), now)
        server.stop()
        assertEquals(LanRpcOutcome.Fallback, c.tryCallRpc("session/list", "{}"))
        assertFalse(c.isActive)
        assertEquals(listOf("lan", "relay"), routes)
    }

    @Test
    fun unauthorizedDeactivates() {
        val c = client()
        c.probeAndActivate(ticket(), now)
        rpcStatus = 401
        assertEquals(LanRpcOutcome.Fallback, c.tryCallRpc("a", "{}"))
        assertFalse(c.isActive)
        assertEquals("relay", routes.last())
    }

    @Test
    fun gatewayUnavailableDeactivates() {
        val c = client()
        c.probeAndActivate(ticket(), now)
        rpcBody = """{"ok":false,"error":{"code":"gateway_unavailable","message":"x"}}"""
        assertEquals(LanRpcOutcome.Fallback, c.tryCallRpc("a", "{}"))
        assertFalse(c.isActive)
    }

    @Test
    fun businessErrorPassesThrough() {
        val c = client()
        c.probeAndActivate(ticket(), now)
        rpcBody = """{"ok":false,"error":{"code":"not_found","message":"nope"}}"""
        assertEquals(LanRpcOutcome.BusinessError("not_found", "nope"), c.tryCallRpc("a", "{}"))
        assertTrue(c.isActive)
    }

    @Test
    fun lanDirectCommandNeverRecurses() {
        val c = client()
        c.probeAndActivate(ticket(), now)
        val out = c.tryCallRpc("commands/execute", """{"agentId":"s","line":"/lan-direct ticket"}""")
        assertEquals(LanRpcOutcome.Fallback, out)
        assertEquals(0, rpcHits.get())
        assertTrue(c.isActive)
    }

    @Test
    fun expiredFallsBack() {
        val c = client()
        c.probeAndActivate(ticket(exp = 5_000L), now)
        now = 6_000L
        assertEquals(LanRpcOutcome.Fallback, c.tryCallRpc("a", "{}"))
        assertEquals(0, rpcHits.get())
        assertFalse(c.isActive)
        assertEquals("relay", routes.last())
    }

    @Test
    fun inactiveFallsBack() {
        assertEquals(LanRpcOutcome.Fallback, client().tryCallRpc("a", "{}"))
    }

    @Test
    fun proactiveRenewalSignalsBeforeExpiryAndHotSwapsWithoutDroppingRoute() {
        var renewals = 0
        val c = LanDirectClient(
            clock = { now },
            allowLoopback = true,
            onRouteChanged = { routes += it },
            onRenewalNeeded = { renewals++ },
        )
        now = 1_000L
        assertTrue(c.probeAndActivate(ticket(exp = 1_000L + 30 * 60_000L), now))
        assertFalse(c.needsRenewal(now))

        // 3 minutes remaining -> inside 5-minute lead window
        now = 1_000L + 27 * 60_000L
        assertTrue(c.needsRenewal(now))
        assertEquals(LanRpcOutcome.Success("""{"x":1}"""), c.tryCallRpc("session/list", "{}"))
        assertEquals(1, renewals)
        // Immediate second RPC within cooldown does not spam renewal callback
        assertEquals(LanRpcOutcome.Success("""{"x":1}"""), c.tryCallRpc("session/list", "{}"))
        assertEquals(1, renewals)

        // Hot-swapping a fresh ticket keeps route on "lan" with no drop to "relay"
        val freshExp = now + 30 * 60_000L
        assertTrue(c.probeAndActivate(LanDirectTicket(listOf(url()), "tok2", freshExp, true), now))
        assertFalse(c.needsRenewal(now))
        assertEquals(listOf("lan"), routes)
        assertEquals("Bearer tok2", lastAuth)
    }

    @Test
    fun directoryPickerUnavailableFallsBackPerCallWithoutDeactivatingLan() {
        val c = client()
        c.probeAndActivate(ticket(), now)
        rpcBody = """{"ok":false,"error":{"code":"directory-picker/unavailable","message":"serves native"}}"""
        assertEquals(LanRpcOutcome.Fallback, c.tryCallRpc("directoryPicker/list", "{}"))
        assertTrue(c.isActive)
        assertEquals(listOf("lan"), routes)

        rpcBody = """{"ok":false,"error":{"code":"gateway/interactions-forbidden","message":"other peer"}}"""
        assertEquals(LanRpcOutcome.Fallback, c.tryCallRpc("custom/op", "{}"))
        assertTrue(c.isActive)
    }

    @Test
    fun eventsResultAndRemoteMessageFilesBypassLanWithoutDroppingRoute() {
        val c = client()
        c.probeAndActivate(ticket(), now)
        assertEquals(
            LanRpcOutcome.Fallback,
            c.tryCallRpc("\$events/result", """{"clientId":"c1","eventId":"e1","outcome":{"kind":"result"}}"""),
        )
        assertEquals(
            LanRpcOutcome.Fallback,
            c.tryCallRpc("workspaceFiles/readBytes", """{"path":".dsh-remote-message-file/sha256:abc/a.png"}"""),
        )
        assertEquals(0, rpcHits.get())
        assertTrue(c.isActive)
        assertEquals(listOf("lan"), routes)
    }

    @Test
    fun tieredReadTimeoutsArePassedToTransport() {
        val seenTimeouts = mutableListOf<Int>()
        val t = LanHttpTransport { method, _, _, _, _, readTimeoutMs ->
            if (method == "GET") LanHttpResponse(200, """{"ok":true,"lan":true,"rpcReady":true}""")
            else {
                seenTimeouts += readTimeoutMs
                LanHttpResponse(200, """{"ok":true,"value":{}}""")
            }
        }
        val c = LanDirectClient(transport = t, clock = { now }, allowLoopback = true)
        assertTrue(c.probeAndActivate(ticket(), now))
        assertEquals(LanRpcOutcome.Success("{}"), c.tryCallRpc("speech/transcribe", "{}"))
        assertEquals(LanRpcOutcome.Success("{}"), c.tryCallRpc("officeKit/render", "{}"))
        assertEquals(LanRpcOutcome.Success("{}"), c.tryCallRpc("officeToPdf/render", "{}"))
        assertEquals(LanRpcOutcome.Success("{}"), c.tryCallRpc("fileUploads/upload", "{}"))
        assertEquals(LanRpcOutcome.Success("{}"), c.tryCallRpc("session/list", "{}"))
        assertEquals(listOf(180_000, 90_000, 90_000, 90_000, 65_000), seenTimeouts)
    }

    @Test
    fun connectExceptionSafelyFallsBackEvenForNonIdempotentWrites() {
        val t = LanHttpTransport { method, _, _, _, _, _ ->
            if (method == "GET") LanHttpResponse(200, """{"ok":true,"lan":true,"rpcReady":true}""")
            else throw LanConnectException("refused")
        }
        val c = LanDirectClient(transport = t, clock = { now }, allowLoopback = true, onRouteChanged = { routes += it })
        assertTrue(c.probeAndActivate(ticket(), now))
        assertEquals(LanRpcOutcome.Fallback, c.tryCallRpc("session/prompt", """{"request":{}}"""))
        assertFalse(c.isActive)
        assertEquals(listOf("lan", "relay"), routes)
    }

    @Test
    fun postWriteTimeoutAndServerErrorsAvoidDoubleSendForWritesWhileRetryingReads() {
        // 1. SocketTimeoutException after write: non-idempotent write returns BusinessError("TIMEOUT"), read returns Fallback
        val timeoutTransport = LanHttpTransport { method, _, _, _, _, _ ->
            if (method == "GET") LanHttpResponse(200, """{"ok":true,"lan":true,"rpcReady":true}""")
            else throw java.net.SocketTimeoutException("read timed out")
        }
        val cPromptTimeout = LanDirectClient(transport = timeoutTransport, clock = { now }, allowLoopback = true)
        assertTrue(cPromptTimeout.probeAndActivate(ticket(), now))
        val promptErr = cPromptTimeout.tryCallRpc("session/prompt", "{}")
        assertTrue(promptErr is LanRpcOutcome.BusinessError)
        assertEquals("TIMEOUT", (promptErr as LanRpcOutcome.BusinessError).code)
        assertTrue(SendFailureClassifier.isOutcomeUnknown(promptErr.code))
        assertFalse(cPromptTimeout.isActive)

        val cCmdTimeout = LanDirectClient(transport = timeoutTransport, clock = { now }, allowLoopback = true)
        assertTrue(cCmdTimeout.probeAndActivate(ticket(), now))
        val cmdErr = cCmdTimeout.tryCallRpc("commands/execute", """{"line":"/compact"}""")
        assertTrue(cmdErr is LanRpcOutcome.BusinessError)
        assertEquals("TIMEOUT", (cmdErr as LanRpcOutcome.BusinessError).code)
        assertFalse(cCmdTimeout.isActive)

        val cReadTimeout = LanDirectClient(transport = timeoutTransport, clock = { now }, allowLoopback = true)
        assertTrue(cReadTimeout.probeAndActivate(ticket(), now))
        assertEquals(LanRpcOutcome.Fallback, cReadTimeout.tryCallRpc("session/list", "{}"))
        assertFalse(cReadTimeout.isActive)

        // 2. HTTP 500: write returns BusinessError("TIMEOUT"), read returns Fallback
        rpcStatus = 500
        rpcBody = "internal error"
        val cWrite500 = client()
        assertTrue(cWrite500.probeAndActivate(ticket(), now))
        val err500 = cWrite500.tryCallRpc("session/prompt", "{}")
        assertTrue(err500 is LanRpcOutcome.BusinessError)
        assertEquals("TIMEOUT", (err500 as LanRpcOutcome.BusinessError).code)
        assertFalse(cWrite500.isActive)

        val cRead500 = client()
        assertTrue(cRead500.probeAndActivate(ticket(), now))
        assertEquals(LanRpcOutcome.Fallback, cRead500.tryCallRpc("session/list", "{}"))
        assertFalse(cRead500.isActive)

        // 3. Desktop envelope code="TIMEOUT": write returns BusinessError("TIMEOUT"), idempotent speech/transcribe returns Fallback
        rpcStatus = 200
        rpcBody = """{"ok":false,"error":{"code":"TIMEOUT","message":"lan rpc timed out"}}"""
        val cWriteCode = client()
        assertTrue(cWriteCode.probeAndActivate(ticket(), now))
        val errCode = cWriteCode.tryCallRpc("session/prompt", "{}")
        assertTrue(errCode is LanRpcOutcome.BusinessError)
        assertEquals("TIMEOUT", (errCode as LanRpcOutcome.BusinessError).code)
        assertFalse(cWriteCode.isActive)

        val cSpeechCode = client()
        assertTrue(cSpeechCode.probeAndActivate(ticket(), now))
        assertEquals(LanRpcOutcome.Fallback, cSpeechCode.tryCallRpc("speech/transcribe", "{}"))
        assertFalse(cSpeechCode.isActive)
    }

    @Test
    fun http401FallsBackEvenForNonIdempotentWrites() {
        val c = client()
        assertTrue(c.probeAndActivate(ticket(), now))
        rpcStatus = 401
        assertEquals(LanRpcOutcome.Fallback, c.tryCallRpc("session/prompt", "{}"))
        assertFalse(c.isActive)
        assertEquals(listOf("lan", "relay"), routes)
    }
}
