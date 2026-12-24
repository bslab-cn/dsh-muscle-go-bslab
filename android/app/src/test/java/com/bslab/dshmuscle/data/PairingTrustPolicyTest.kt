package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTrustPolicyTest {
    private val fp = "ABCD EF01 2345"
    private val server = "https://relay.example.com"

    private fun payload(fingerprint: String?, serverUrl: String = server) =
        PairingPayload(server = serverUrl, fingerprint = fingerprint, hostName = "办公室电脑")

    private fun expectation() = PairingExpectation(server, fp, "办公室电脑")

    @Test
    fun legalFingerprintFormsAreNormalized() {
        assertEquals(fp, PairingFingerprint.normalize("ABCD EF01 2345"))
        assertEquals(fp, PairingFingerprint.normalize("abcdef012345"))
        assertEquals(fp, PairingFingerprint.normalize("abcd ef01 2345"))
        assertEquals(fp, PairingFingerprint.normalize("ABCD-EF01-2345"))
        assertEquals(fp, PairingFingerprint.normalize("abcd:ef01:2345"))
        assertEquals(fp, PairingFingerprint.normalize("  abcd   ef01\t2345 "))
    }

    @Test
    fun malformedFingerprintsAreRejected() {
        assertNull(PairingFingerprint.normalize(null))
        assertNull(PairingFingerprint.normalize(""))
        assertNull(PairingFingerprint.normalize("ABCD EF01 234"))
        assertNull(PairingFingerprint.normalize("ABCD EF01 23456"))
        assertNull(PairingFingerprint.normalize("ABCD EF01 234G"))
        assertNull(PairingFingerprint.normalize("ABCDE F012 345"))
        assertNull(PairingFingerprint.normalize("ABCD EF01 2345 6789"))
    }

    @Test
    fun importWithValidFingerprintCreatesAnExpectationBoundToThatServer() {
        val result = PairingTrustPolicy.importPayload(payload("abcdef012345"))
        val accepted = result as PairingImportResult.Accepted
        assertEquals(fp, accepted.expectation!!.fingerprint)
        assertEquals(server, accepted.expectation!!.server)
    }

    @Test
    fun importWithBadFingerprintIsRejectedAndNeverPins() {
        val result = PairingTrustPolicy.importPayload(payload("not-a-fingerprint"))
        assertTrue(result is PairingImportResult.Rejected)
    }

    @Test
    fun importWithoutFingerprintKeepsManualTrustAndClearsOldExpectation() {
        val result = PairingTrustPolicy.importPayload(payload(null))
        assertEquals(PairingImportResult.Accepted(null), result)
    }

    @Test
    fun importWithInvalidServerIsRejected() {
        val result = PairingTrustPolicy.importPayload(payload("abcdef012345", "not a url"))
        assertTrue(result is PairingImportResult.Rejected)
    }

    @Test
    fun matchingComputerProceedsButStillNeedsManualConfirmation() {
        val check = PairingTrustPolicy.checkHost(expectation(), server, "ABCD EF01 2345", needsTrust = true)
        assertEquals(HostTrustCheck.Proceed(true), check)
    }

    @Test
    fun hostFingerprintFormatDifferencesStillMatch() {
        val check = PairingTrustPolicy.checkHost(expectation(), server, "abcdef012345", needsTrust = true)
        assertEquals(HostTrustCheck.Proceed(true), check)
    }

    @Test
    fun mismatchingComputerIsBlocked() {
        val check = PairingTrustPolicy.checkHost(expectation(), server, "FFFF FFFF FFFF", needsTrust = true)
        assertTrue(check is HostTrustCheck.Block)
        assertTrue((check as HostTrustCheck.Block).message.contains("不一致"))
    }

    @Test
    fun unreadableHostFingerprintIsBlockedNotTrusted() {
        assertTrue(PairingTrustPolicy.checkHost(expectation(), server, null, needsTrust = true) is HostTrustCheck.Block)
        assertTrue(PairingTrustPolicy.checkHost(expectation(), server, "garbage", needsTrust = true) is HostTrustCheck.Block)
    }

    @Test
    fun changedKeyOfAKnownComputerIsStillGatedByTheImport() {
        // needsTrust is true for a changed key too, so a mismatching key cannot slip through.
        val blocked = PairingTrustPolicy.checkHost(expectation(), server, "0000 0000 0000", needsTrust = true)
        assertTrue(blocked is HostTrustCheck.Block)
    }

    @Test
    fun alreadyTrustedComputerWithMismatchingFingerprintIsStillBlocked() {
        val check = PairingTrustPolicy.checkHost(expectation(), server, "0000 0000 0000", needsTrust = false)
        assertTrue(check is HostTrustCheck.Block)
        val message = (check as HostTrustCheck.Block).message
        assertFalse(message.contains("0000 0000 0000"))
        assertFalse(message.contains(fp))
    }

    @Test
    fun alreadyTrustedComputerWithMatchingFingerprintIsMatchedAgain() {
        val check = PairingTrustPolicy.checkHost(expectation(), server, "abcdef012345", needsTrust = false)
        assertEquals(HostTrustCheck.Proceed(true), check)
    }

    @Test
    fun alreadyTrustedComputerWithUnreadableFingerprintIsBlocked() {
        assertTrue(PairingTrustPolicy.checkHost(expectation(), server, null, needsTrust = false) is HostTrustCheck.Block)
    }

    @Test
    fun blockMessagesNeverContainRawFingerprints() {
        val mismatch = PairingTrustPolicy.checkHost(expectation(), server, "FFFF FFFF FFFF", needsTrust = true) as HostTrustCheck.Block
        assertFalse(mismatch.message.contains("FFFF"))
        assertFalse(mismatch.message.contains(fp))
        val unreadable = PairingTrustPolicy.checkHost(expectation(), server, "garbage", needsTrust = true) as HostTrustCheck.Block
        assertFalse(unreadable.message.contains("garbage"))
    }

    @Test
    fun expectationDoesNotApplyToAnotherServer() {
        val check = PairingTrustPolicy.checkHost(expectation(), "https://other.example.org", "0000 0000 0000", needsTrust = true)
        assertEquals(HostTrustCheck.Proceed(false), check)
    }

    @Test
    fun noExpectationMeansPlainManualTrust() {
        assertEquals(HostTrustCheck.Proceed(false), PairingTrustPolicy.checkHost(null, server, "0000 0000 0000", needsTrust = true))
    }

    @Test
    fun matchedProceedNeverReportsAPinAlreadyHappened() {
        // The policy only decides; pinning happens solely in the confirm step.
        val check = PairingTrustPolicy.checkHost(expectation(), server, fp, needsTrust = true)
        assertTrue(check is HostTrustCheck.Proceed)
        assertFalse(check is HostTrustCheck.Block)
    }

    @Test
    fun serverKeyIgnoresCaseSlashPathAndDefaultPorts() {
        assertTrue(PairingTrustPolicy.sameServer("https://Relay.Example.com/", "https://relay.example.com:443"))
        assertTrue(PairingTrustPolicy.sameServer("http://192.168.1.10:8080", "http://192.168.1.10:8080/"))
        assertFalse(PairingTrustPolicy.sameServer("http://192.168.1.10:8080", "http://192.168.1.10"))
        assertFalse(PairingTrustPolicy.sameServer("https://a.example.com", "http://a.example.com"))
        assertFalse(PairingTrustPolicy.sameServer("https://a.example.com", "https://b.example.com"))
        assertFalse(PairingTrustPolicy.sameServer(null, "https://a.example.com"))
        assertFalse(PairingTrustPolicy.sameServer("", ""))
    }
}
