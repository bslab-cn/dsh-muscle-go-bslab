package com.bslab.dshmuscle

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketRepositoryTest {

    private fun credsJson(
        serverOrigin: String = "https://relay.example.com",
        deviceId: String = "device-1",
        accessToken: String = "at-1",
        refreshToken: String = "rt-1",
        accessTokenExpiresAt: Long = 1_000L,
    ): String = JSONObject()
        .put("serverOrigin", serverOrigin)
        .put("account", "user@example.com")
        .put("deviceId", deviceId)
        .put(
            "tokens",
            JSONObject()
                .put("accessToken", accessToken)
                .put("accessTokenExpiresAt", accessTokenExpiresAt)
                .put("refreshToken", refreshToken)
                .put("refreshTokenExpiresAt", accessTokenExpiresAt + 86_400_000L),
        )
        .toString()

    @Test
    fun firstWriteAllowedAndBlankIncomingRejected() {
        val valid = credsJson()
        assertTrue(shouldPersistCredentials(valid, null))
        assertTrue(shouldPersistCredentials(valid, ""))
        assertTrue(shouldPersistCredentials(valid, "   "))
        assertFalse(shouldPersistCredentials(null, null))
        assertFalse(shouldPersistCredentials("", valid))
        assertFalse(shouldPersistCredentials("   ", valid))
    }

    @Test
    fun identicalSnapshotSkipsRedundantWrite() {
        val current = credsJson(accessTokenExpiresAt = 5_000L, refreshToken = "rt-same")
        assertFalse(shouldPersistCredentials(current, current))
    }

    @Test
    fun newerExpiryAllowedAndOlderSnapshotBlocked() {
        val older = credsJson(accessToken = "at-old", refreshToken = "rt-old", accessTokenExpiresAt = 1_000L)
        val newer = credsJson(accessToken = "at-new", refreshToken = "rt-new", accessTokenExpiresAt = 2_000L)

        assertTrue(shouldPersistCredentials(newer, older))
        assertFalse(shouldPersistCredentials(older, newer))
    }

    @Test
    fun sameExpirySkipsWriteExceptZeroExpiryWithNewRefreshToken() {
        val a = credsJson(accessToken = "at-a", refreshToken = "rt-a", accessTokenExpiresAt = 5_000L)
        val b = credsJson(accessToken = "at-b", refreshToken = "rt-b", accessTokenExpiresAt = 5_000L)
        assertFalse(shouldPersistCredentials(b, a))

        val zeroA = credsJson(accessToken = "at-a", refreshToken = "rt-a", accessTokenExpiresAt = 0L)
        val zeroB = credsJson(accessToken = "at-b", refreshToken = "rt-b", accessTokenExpiresAt = 0L)
        assertTrue(shouldPersistCredentials(zeroB, zeroA))
        assertFalse(shouldPersistCredentials(zeroA, zeroA))
    }

    @Test
    fun switchingServerOrDeviceAlwaysPersistsEvenWithOlderExpiry() {
        val current = credsJson(
            serverOrigin = "https://relay-a.example.com",
            deviceId = "device-a",
            refreshToken = "rt-new",
            accessTokenExpiresAt = 9_999L,
        )
        val switchedDevice = credsJson(
            serverOrigin = "https://relay-a.example.com",
            deviceId = "device-b",
            refreshToken = "rt-fresh",
            accessTokenExpiresAt = 1_000L,
        )
        val switchedServer = credsJson(
            serverOrigin = "https://relay-b.example.com",
            deviceId = "device-a",
            refreshToken = "rt-fresh",
            accessTokenExpiresAt = 1_000L,
        )

        assertTrue(shouldPersistCredentials(switchedDevice, current))
        assertTrue(shouldPersistCredentials(switchedServer, current))
    }

    @Test
    fun corruptedJsonHandledSafely() {
        val valid = credsJson(accessTokenExpiresAt = 5_000L)
        assertFalse(shouldPersistCredentials("{not-json", valid))
        assertTrue(shouldPersistCredentials(valid, "{corrupted"))
        assertFalse(shouldPersistCredentials("{not-json", "{corrupted"))
    }
}
