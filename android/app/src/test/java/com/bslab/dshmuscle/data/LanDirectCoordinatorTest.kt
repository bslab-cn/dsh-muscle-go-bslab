package com.bslab.dshmuscle.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanDirectCoordinatorTest {
    @Test
    fun upgradesOnWifiRespectsCooldownAndDeactivatesOnCellular() = runBlocking {
        var now = 100_000L
        var ticketCalls = 0
        val routes = mutableListOf<String>()
        val transport = LanHttpTransport { method, url, _, _, _, _ ->
            if (method == "GET" && url.endsWith("/health")) {
                LanHttpResponse(200, """{"ok":true,"lan":true,"rpcReady":true}""")
            } else {
                LanHttpResponse(200, """{"ok":true,"value":{"ok":1}}""")
            }
        }
        val client = LanDirectClient(transport = transport, clock = { now })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val coord = LanDirectCoordinator(
                scope = scope,
                lanDirect = client,
                ioDispatcher = Dispatchers.Unconfined,
                clock = { now },
                canUpgrade = { true },
                resolveSessionId = { "sid-1" },
                fetchTicketRaw = {
                    ticketCalls++
                    """{"ok":true,"lanUrls":["http://192.168.1.10:48791"],"token":"tok$ticketCalls","expiresAtMs":${now + 30 * 60_000L},"rpcReady":true}"""
                },
                onRouteChanged = { routes += it },
            )
            // Not WiFi yet -> upgrade ignored
            coord.maybeUpgrade()
            assertEquals(0, ticketCalls)
            assertFalse(coord.isActive)

            // Switch to WiFi -> forces immediate upgrade
            coord.onTransportKindChanged(NetworkTransportKind.Wifi)
            delay(10)
            assertEquals(1, ticketCalls)
            assertTrue(coord.isActive)
            assertEquals(listOf("lan"), routes)

            // Switch to Cellular -> deactivates LAN immediately
            coord.onTransportKindChanged(NetworkTransportKind.Cellular)
            delay(10)
            assertFalse(coord.isActive)
            assertEquals(listOf("lan", "relay"), routes)

            // Dispose detaches route callback cleanly
            coord.dispose()
            client.deactivate()
            assertEquals(listOf("lan", "relay"), routes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun renewsActiveSessionBeforeExpiryWithoutDroppingToRelay() = runBlocking {
        var now = 100_000L
        var issued = 0
        val routes = mutableListOf<String>()
        val transport = LanHttpTransport { method, url, _, _, _, _ ->
            if (method == "GET" && url.endsWith("/health")) {
                LanHttpResponse(200, """{"ok":true,"lan":true,"rpcReady":true}""")
            } else {
                LanHttpResponse(200, """{"ok":true,"value":{"ok":1}}""")
            }
        }
        val client = LanDirectClient(transport = transport, clock = { now })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val coord = LanDirectCoordinator(
                scope = scope,
                lanDirect = client,
                ioDispatcher = Dispatchers.Unconfined,
                clock = { now },
                canUpgrade = { true },
                resolveSessionId = { "sid-1" },
                fetchTicketRaw = {
                    issued++
                    """{"ok":true,"lanUrls":["http://192.168.1.10:48791"],"token":"tok$issued","expiresAtMs":${now + 30 * 60_000L},"rpcReady":true}"""
                },
                onRouteChanged = { routes += it },
            )
            coord.seedNetworkKind(NetworkTransportKind.Wifi)
            coord.maybeUpgrade(force = true)
            assertEquals(1, issued)
            assertTrue(coord.isActive)

            // Advance 27 minutes -> inside 5-minute renewal window; RPC triggers proactive renewal
            now += 27 * 60_000L
            assertEquals(LanRpcOutcome.Success("""{"ok":1}"""), client.tryCallRpc("session/list", "{}"))
            delay(10)
            assertEquals(2, issued)
            assertFalse(client.needsRenewal(now))
            assertEquals(listOf("lan"), routes)
        } finally {
            scope.cancel()
        }
    }
}
