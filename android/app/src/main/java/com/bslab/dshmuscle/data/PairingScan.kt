package com.bslab.dshmuscle.data

import java.net.URI

/** 二维码正文上限，超出视为异常内容直接拒绝。 */
const val MAX_QR_TEXT_CHARS = 4096

/**
 * 解析扫码或相册识别得到的二维码正文。
 *
 * 比粘贴更严格：只接受 `dshmuscle://pair?...` 配对链接和带 server 的 JSON，
 * 不接受裸网址、其他协议或带用户信息的服务器地址，避免被恶意二维码诱导。
 * 本函数只做解析，不登录、不信任，也不记录任何内容。
 */
fun parseScannedPairing(raw: String?, fallbackServer: String? = null): PairingPayload? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty() || text.length > MAX_QR_TEXT_CHARS) return null
    if (text.any { it == '\u0000' }) return null

    val acceptable = when {
        text.startsWith("dshmuscle://", ignoreCase = true) -> {
            val host = runCatching { URI(text).host }.getOrNull()
            host.equals("pair", ignoreCase = true)
        }
        text.startsWith("{") && text.endsWith("}") -> true
        else -> false
    }
    if (!acceptable) return null

    return parsePairingInput(text, fallbackServer = fallbackServer)
}

/**
 * 计算相册图片解码的采样倍率（2 的幂），使边长与总像素都不超过上限，防止大图撑爆内存。
 */
fun computeQrSampleSize(width: Int, height: Int, maxEdge: Int, maxPixels: Long): Int {
    if (width <= 0 || height <= 0) return 1
    var sample = 1
    while (sample < 64) {
        val w = width / sample
        val h = height / sample
        if (w <= maxEdge && h <= maxEdge && w.toLong() * h.toLong() <= maxPixels) break
        sample *= 2
    }
    return sample
}
