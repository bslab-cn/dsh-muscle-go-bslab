package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingScanTest {
    @Test
    fun acceptsPairingUri() {
        val p = parseScannedPairing("dshmuscle://pair?server=https%3A%2F%2Frelay.example.com&fingerprint=abc123&name=Mac")
        assertNotNull(p)
        assertEquals("https://relay.example.com", p!!.server)
        assertEquals("abc123", p.fingerprint)
        assertEquals("Mac", p.hostName)
    }

    @Test
    fun acceptsPairingJson() {
        val p = parseScannedPairing("""{"server":"http://192.168.1.10:8080","fingerprint":"ff00"}""")
        assertNotNull(p)
        assertEquals("http://192.168.1.10:8080", p!!.server)
        assertEquals("ff00", p.fingerprint)
    }

    @Test
    fun rejectsNonPairingContent() {
        assertNull(parseScannedPairing(null))
        assertNull(parseScannedPairing("   "))
        assertNull(parseScannedPairing("https://example.com"))
        assertNull(parseScannedPairing("hello world"))
        assertNull(parseScannedPairing("javascript:alert(1)"))
        assertNull(parseScannedPairing("""{"name":"no server"}"""))
    }

    @Test
    fun rejectsWrongHostOrUserInfo() {
        assertNull(parseScannedPairing("dshmuscle://other?server=https%3A%2F%2Frelay.example.com"))
        assertNull(parseScannedPairing("dshmuscle://pair?server=https%3A%2F%2Ftrusted%40evil.example.com"))
        assertNull(parseScannedPairing("dshmuscle://pair?server=ftp%3A%2F%2Fexample.com"))
    }

    @Test
    fun allImportPathsAreLimitedToServerOrigins() {
        assertEquals("https://host.example", parsePairingInput("HTTPS://host.example/")?.server)
        for (invalid in listOf("https://host.example/sub", "http://host.example:70000",
            "https://host.example?redirect=1", "http://host.example#fragment", "https://name@host.example")) {
            assertNull(parsePairingInput(invalid))
            assertNull(parseScannedPairing(org.json.JSONObject().put("server", invalid).toString()))
        }
    }

    @Test
    fun rejectsOversizedContent() {
        val long = "dshmuscle://pair?server=https%3A%2F%2Fa.example.com&name=" + "x".repeat(MAX_QR_TEXT_CHARS)
        assertNull(parseScannedPairing(long))
    }

    @Test
    fun sampleSizeKeepsSmallImages() {
        assertEquals(1, computeQrSampleSize(800, 600, 2048, 4_000_000L))
        assertEquals(1, computeQrSampleSize(0, 0, 2048, 4_000_000L))
    }

    @Test
    fun sampleSizeShrinksLargeImages() {
        val s = computeQrSampleSize(12000, 9000, 2048, 4_000_000L)
        assertTrue(s >= 8)
        assertTrue((12000 / s) <= 2048 && (9000 / s) <= 2048)
        assertTrue((12000 / s).toLong() * (9000 / s) <= 4_000_000L)
    }

    @Test
    fun acceptsMuscleLinkV1UriAndJson() {
        val uri = "dshmuscle://pair?server=https%3A%2F%2Frelay.example.com" +
            "&host=mac-01&fp=ABCD+EF01+2345&token=pair_xyz" +
            "&direct=192.168.1.10%3A9443%2C%5B240e%3A%3A1%5D%3A9443" +
            "&direct=192.168.1.10%3A9443&proto=mlnk1&hostName=Mac%20Studio"
        val p = parseScannedPairing(uri)
        assertNotNull(p)
        assertEquals("https://relay.example.com", p!!.server)
        assertEquals("mac-01", p.hostId)
        assertEquals("ABCD EF01 2345", p.fingerprint)
        assertEquals("pair_xyz", p.token)
        assertEquals(listOf("192.168.1.10:9443", "[240e::1]:9443"), p.directEndpoints)
        assertEquals("mlnk1", p.protocol)
        assertEquals("Mac Studio", p.hostName)

        val directOnlyUri =
            "dshmuscle://pair?host=mac-02&fp=111122223333&token=tok2&direct=192.168.1.20%3A9443&proto=mlnk1"
        assertNull(parseScannedPairing(directOnlyUri))
        assertTrue(isMissingRelayServerPairing(directOnlyUri))
        assertTrue(!isMissingRelayServerPairing(uri))
        assertTrue(!isMissingRelayServerPairing("hello world"))

        val directWithFallback = parseScannedPairing(
            directOnlyUri,
            fallbackServer = "https://relay.example.com",
        )
        assertNotNull(directWithFallback)
        assertEquals("https://relay.example.com", directWithFallback!!.server)
        assertEquals("mac-02", directWithFallback.hostId)
        assertEquals(listOf("192.168.1.20:9443"), directWithFallback.directEndpoints)
        val importResult = PairingTrustPolicy.importPayload(directWithFallback)
        assertTrue(importResult is PairingImportResult.Accepted)

        val json = parseScannedPairing(
            """{"server":"https://relay.example.com","hostId":"mac-03","fp":"AABBCCDDEEFF","token":"t3","direct":["10.0.0.5:9443","[::1]:9443"],"proto":"mlnk1","hostName":"Office"}"""
        )
        assertNotNull(json)
        assertEquals("mac-03", json!!.hostId)
        assertEquals("AABBCCDDEEFF", json.fingerprint)
        assertEquals("t3", json.token)
        assertEquals(listOf("10.0.0.5:9443", "[::1]:9443"), json.directEndpoints)
        assertEquals("mlnk1", json.protocol)
        assertEquals("Office", json.hostName)
    }
}
