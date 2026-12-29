package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.Link
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.dsh_ffi.TransportStats

class TransportRouteTest {
    @Test
    fun onlineDefaultsToCloudRelayWhenTransportIsRelayOrUnknown() {
        assertEquals(TransportRoute.CloudRelay, TransportRouteResolver.resolve(Link.Online, "relay"))
        assertEquals(TransportRoute.CloudRelay, TransportRouteResolver.resolve(Link.Online, "relay_legacy"))
        assertEquals(TransportRoute.CloudRelay, TransportRouteResolver.resolve(Link.Online, null))
        assertEquals("云服务器联通", TransportRouteResolver.label(TransportRoute.CloudRelay))
    }

    @Test
    fun onlineDistinguishesLanIpv6QuicP2pAndMlnkRelay() {
        assertEquals(TransportRoute.QuicIpv6Direct, TransportRouteResolver.resolve(Link.Online, "direct_quic_ipv6"))
        assertEquals(TransportRoute.QuicLanDirect, TransportRouteResolver.resolve(Link.Online, "direct_quic_lan"))
        assertEquals(TransportRoute.LanDirect, TransportRouteResolver.resolve(Link.Online, "lan"))
        assertEquals(TransportRoute.LanDirect, TransportRouteResolver.resolve(Link.Online, "direct"))
        assertEquals(TransportRoute.LanDirect, TransportRouteResolver.resolve(Link.Online, "direct_lan"))
        assertEquals(TransportRoute.Ipv6Direct, TransportRouteResolver.resolve(Link.Online, "direct_ipv6"))
        assertEquals(TransportRoute.P2pDirect, TransportRouteResolver.resolve(Link.Online, "p2p"))
        assertEquals(TransportRoute.MlnkRelay, TransportRouteResolver.resolve(Link.Online, "relay_mlnk"))
        assertEquals("QUIC IPv6 穿墙直连", TransportRouteResolver.label(TransportRoute.QuicIpv6Direct))
        assertEquals("QUIC 局域网直连", TransportRouteResolver.label(TransportRoute.QuicLanDirect))
        assertEquals("局域网直连", TransportRouteResolver.label(TransportRoute.LanDirect))
        assertEquals("IPv6 直连", TransportRouteResolver.label(TransportRoute.Ipv6Direct))
        assertEquals("P2P 点对点直连", TransportRouteResolver.label(TransportRoute.P2pDirect))
        assertEquals("纯二进制云中转", TransportRouteResolver.label(TransportRoute.MlnkRelay))
    }

    @Test
    fun nonOnlineStatesNeverClaimDirectOrRelay() {
        assertEquals(TransportRoute.Connecting, TransportRouteResolver.resolve(Link.Connecting, "lan"))
        assertEquals(TransportRoute.Reconnecting, TransportRouteResolver.resolve(Link.Reconnecting, "direct_ipv6"))
        assertEquals(TransportRoute.Offline, TransportRouteResolver.resolve(Link.Offline, "relay_mlnk"))
        assertEquals("连接中…", TransportRouteResolver.label(TransportRoute.Connecting))
        assertEquals("重连中…", TransportRouteResolver.label(TransportRoute.Reconnecting))
        assertEquals("未连接", TransportRouteResolver.label(TransportRoute.Offline))
    }

    @Test
    fun formatTransportDiagnosticsIncludesRttCompressionSavingsResumeAndQuicPunch() {
        val stats = TransportStats(
            route = "relay_mlnk",
            protocol = "mlnk-v1",
            deflateEnabled = true,
            rttMs = 12uL,
            txWireBytes = 250uL,
            rxWireBytes = 150uL,
            txRawBytes = 500uL,
            rxRawBytes = 500uL,
            resumeSupported = true,
            quicPunchSupported = true,
        )
        val (route, detail) = formatTransportDiagnostics(stats, Link.Online, null)
        assertEquals(TransportRoute.MlnkRelay, route)
        assertTrue(detail.contains("纯二进制云中转"))
        assertTrue(detail.contains("12 ms"))
        assertTrue(detail.contains("透明压缩已开启（省流 60%）"))
        assertTrue(detail.contains("断网续传就绪"))
        assertTrue(detail.contains("QUIC 双向穿墙就绪"))

        val (quicRoute, quicDetail) = formatTransportDiagnostics(
            stats.copy(route = "direct_quic_ipv6", rttMs = 8uL, deflateEnabled = false, resumeSupported = false),
            Link.Online,
            null,
        )
        assertEquals(TransportRoute.QuicIpv6Direct, quicRoute)
        assertEquals("QUIC IPv6 穿墙直连 · 8 ms · QUIC 双向穿墙就绪", quicDetail)

        val (noBytesRoute, noBytesDetail) = formatTransportDiagnostics(
            stats.copy(
                route = "direct_ipv6",
                rttMs = null,
                txRawBytes = 0uL,
                rxRawBytes = 0uL,
                resumeSupported = false,
                quicPunchSupported = false,
            ),
            Link.Online,
            null,
        )
        assertEquals(TransportRoute.Ipv6Direct, noBytesRoute)
        assertEquals("IPv6 直连 · 透明压缩已开启", noBytesDetail)
    }
}
