package com.bslab.dshmuscle.data

import java.net.URI

/** What one explicit pairing import promises about the computer that may be trusted next. */
data class PairingExpectation(
    val server: String,
    /** Canonical `ABCD EF01 2345`. */
    val fingerprint: String,
    val hostName: String? = null,
)

sealed interface PairingImportResult {
    data class Accepted(val expectation: PairingExpectation?) : PairingImportResult
    data class Rejected(val message: String) : PairingImportResult
}

sealed interface HostTrustCheck {
    data class Proceed(val matchedPairing: Boolean) : HostTrustCheck
    data class Block(val message: String) : HostTrustCheck
}

object PairingFingerprint {
    private val PATTERN = Regex("^([0-9A-Fa-f]{4})[ :-]?([0-9A-Fa-f]{4})[ :-]?([0-9A-Fa-f]{4})$")

    /** 12 hex digits in three groups of four, any case; returns upper-case `ABCD EF01 2345` or null. */
    fun normalize(raw: String?): String? {
        val compact = raw?.trim().orEmpty().replace(Regex("\\s+"), " ")
        val match = PATTERN.matchEntire(compact) ?: return null
        return match.groupValues.drop(1).joinToString(" ") { it.uppercase() }
    }
}

object PairingTrustPolicy {
    /** Scheme, host and non-default port; paths and a trailing slash do not matter. */
    fun serverKey(url: String?): String? {
        val candidate = url?.trim().orEmpty()
        if (candidate.isEmpty()) return null
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val port = uri.port.takeIf {
            it > 0 && !(scheme == "https" && it == 443) && !(scheme == "http" && it == 80)
        }
        return buildString {
            append(scheme).append("://").append(host)
            if (port != null) append(':').append(port)
        }
    }

    fun sameServer(a: String?, b: String?): Boolean {
        val ka = serverKey(a)
        return ka != null && ka == serverKey(b)
    }

    /** A link without a fingerprint keeps manual trust and clears any older expectation. */
    fun importPayload(payload: PairingPayload): PairingImportResult {
        val raw = payload.fingerprint?.trim().orEmpty()
        if (raw.isEmpty()) return PairingImportResult.Accepted(null)
        val canonical = PairingFingerprint.normalize(raw)
            ?: return PairingImportResult.Rejected(
                "配对内容里的设备指纹格式不对（应为 12 位十六进制，例如 ABCD EF01 2345），已拒绝导入。请重新生成配对信息。",
            )
        if (serverKey(payload.server) == null) {
            return PairingImportResult.Rejected("配对内容里的服务器地址无效，已拒绝导入。")
        }
        return PairingImportResult.Accepted(
            PairingExpectation(server = payload.server, fingerprint = canonical, hostName = payload.hostName),
        )
    }

    /**
     * Gate for the trust step. It applies to the server the import was made for, whether or not the
     * computer was trusted before: an explicitly imported fingerprint is always compared, and a match
     * never skips the manual confirmation or the changed-key warning. A mismatch or an unreadable key
     * blocks. [needsTrust] is kept for callers but no longer lets a mismatch through.
     */
    fun checkHost(
        expectation: PairingExpectation?,
        currentServer: String?,
        hostFingerprint: String?,
        needsTrust: Boolean,
    ): HostTrustCheck {
        if (expectation == null) return HostTrustCheck.Proceed(false)
        if (!sameServer(expectation.server, currentServer)) return HostTrustCheck.Proceed(false)
        val actual = PairingFingerprint.normalize(hostFingerprint)
            ?: return HostTrustCheck.Block("读不到这台电脑的有效指纹，无法与配对链接核对，已阻止信任和连接。")
        if (actual != expectation.fingerprint) {
            return HostTrustCheck.Block(
                "这台电脑的指纹与配对链接中的指纹不一致，已阻止信任和连接。" +
                    "请确认选对了电脑，或重新生成配对信息。",
            )
        }
        return HostTrustCheck.Proceed(true)
    }
}
