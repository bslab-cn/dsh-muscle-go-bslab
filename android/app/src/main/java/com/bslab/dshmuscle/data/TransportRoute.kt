package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.Link

/** Current effective transport path between the phone and the paired computer. */
enum class TransportRoute {
    LanDirect,
    P2pDirect,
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
            "lan", "direct" -> TransportRoute.LanDirect
            "p2p" -> TransportRoute.P2pDirect
            else -> TransportRoute.CloudRelay
        }
    }

    fun label(route: TransportRoute): String = when (route) {
        TransportRoute.LanDirect -> "LAN 局域网直连"
        TransportRoute.P2pDirect -> "P2P 点对点直连"
        TransportRoute.CloudRelay -> "云服务器联通"
        TransportRoute.Connecting -> "连接中…"
        TransportRoute.Reconnecting -> "重连中…"
        TransportRoute.Offline -> "未连接"
    }
}
