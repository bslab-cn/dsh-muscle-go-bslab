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
}
