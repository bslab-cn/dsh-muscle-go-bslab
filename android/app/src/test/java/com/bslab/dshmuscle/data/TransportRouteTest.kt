package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.Link
import org.junit.Assert.assertEquals
import org.junit.Test

class TransportRouteTest {
    @Test
    fun onlineDefaultsToCloudRelayWhenTransportIsRelayOrUnknown() {
        assertEquals(TransportRoute.CloudRelay, TransportRouteResolver.resolve(Link.Online, "relay"))
        assertEquals(TransportRoute.CloudRelay, TransportRouteResolver.resolve(Link.Online, null))
        assertEquals("云服务器联通", TransportRouteResolver.label(TransportRoute.CloudRelay))
    }

    @Test
    fun onlineRecognizesLanAndP2p() {
        assertEquals(TransportRoute.LanDirect, TransportRouteResolver.resolve(Link.Online, "lan"))
        assertEquals(TransportRoute.LanDirect, TransportRouteResolver.resolve(Link.Online, "direct"))
        assertEquals(TransportRoute.P2pDirect, TransportRouteResolver.resolve(Link.Online, "p2p"))
        assertEquals("LAN 局域网直连", TransportRouteResolver.label(TransportRoute.LanDirect))
        assertEquals("P2P 点对点直连", TransportRouteResolver.label(TransportRoute.P2pDirect))
    }

    @Test
    fun nonOnlineStatesNeverClaimDirectOrRelay() {
        assertEquals(TransportRoute.Connecting, TransportRouteResolver.resolve(Link.Connecting, "lan"))
        assertEquals(TransportRoute.Reconnecting, TransportRouteResolver.resolve(Link.Reconnecting, "lan"))
        assertEquals(TransportRoute.Offline, TransportRouteResolver.resolve(Link.Offline, "relay"))
        assertEquals("连接中…", TransportRouteResolver.label(TransportRoute.Connecting))
        assertEquals("重连中…", TransportRouteResolver.label(TransportRoute.Reconnecting))
        assertEquals("未连接", TransportRouteResolver.label(TransportRoute.Offline))
    }
}
