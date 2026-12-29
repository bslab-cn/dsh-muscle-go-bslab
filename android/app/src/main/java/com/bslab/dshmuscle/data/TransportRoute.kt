package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.Link

/** Current effective transport path between the phone and the paired computer. */
enum class TransportRoute {
    QuicIpv6Direct,
    QuicLanDirect,
    LanDirect,
    Ipv6Direct,
    P2pDirect,
    MlnkRelay,
    CloudRelay,
    Connecting,
    Reconnecting,
    Offline,
}

object TransportRouteResolver {
    fun resolve(link: Link, negotiatedTransport: String?): TransportRoute = when (link) {
        Link.Offline -> TransportRoute.Offline
        Link.Connecting -> TransportRoute.Connecting
        Link.Reconnecting -> TransportRoute.Reconnecting
        Link.Online -> when (negotiatedTransport?.trim()?.lowercase()) {
            "direct_quic_ipv6" -> TransportRoute.QuicIpv6Direct
            "direct_quic_lan" -> TransportRoute.QuicLanDirect
            "lan", "direct", "direct_lan" -> TransportRoute.LanDirect
            "direct_ipv6" -> TransportRoute.Ipv6Direct
            "p2p" -> TransportRoute.P2pDirect
            "relay_mlnk" -> TransportRoute.MlnkRelay
            else -> TransportRoute.CloudRelay
        }
    }

    fun label(route: TransportRoute): String = when (route) {
        TransportRoute.QuicIpv6Direct -> "QUIC IPv6 穿墙直连"
        TransportRoute.QuicLanDirect -> "QUIC 局域网直连"
        TransportRoute.LanDirect -> "局域网直连"
        TransportRoute.Ipv6Direct -> "IPv6 直连"
        TransportRoute.P2pDirect -> "P2P 点对点直连"
        TransportRoute.MlnkRelay -> "纯二进制云中转"
        TransportRoute.CloudRelay -> "云服务器联通"
        TransportRoute.Connecting -> "连接中…"
        TransportRoute.Reconnecting -> "重连中…"
        TransportRoute.Offline -> "未连接"
    }
}
