package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectGuardTest {

    @Test
    fun stableSessionResetsStreakAndUsesFastBackoff() {
        val guard = ReconnectGuard(stableOnlineMs = 8_000L, maxRapidDisconnects = 5)
        guard.onOnline(nowMs = 1_000L)
        // Died after 12s online -> healthy drop, fast 800ms start.
        val plan = guard.onDisconnected(nowMs = 13_000L, immediate = false)
        assertEquals(0, guard.currentRapidStreak)
        assertEquals(ReconnectPlan.Retry(ReconnectGuard.NORMAL_DELAYS), plan)
    }

    @Test
    fun rapidDisconnectsEscalateBackoffAndPauseOnCircuitBreaker() {
        val guard = ReconnectGuard(stableOnlineMs = 8_000L, maxRapidDisconnects = 5)

        val expectedFirstDelays = listOf(2_000L, 5_000L, 10_000L, 20_000L)
        for ((idx, expectedFirst) in expectedFirstDelays.withIndex()) {
            val base = (idx + 1) * 10_000L
            guard.onOnline(nowMs = base)
            val plan = guard.onDisconnected(nowMs = base + 350L, immediate = false)
            assertTrue("attempt ${idx + 1} should retry", plan is ReconnectPlan.Retry)
            assertEquals(expectedFirst, (plan as ReconnectPlan.Retry).delaysMs.first())
            assertEquals(idx + 1, guard.currentRapidStreak)
        }

        // 5th consecutive rapid disconnect trips the circuit breaker.
        guard.onOnline(nowMs = 60_000L)
        val paused = guard.onDisconnected(nowMs = 60_200L, immediate = false)
        assertEquals(ReconnectPlan.Pause(5), paused)
    }

    @Test
    fun manualImmediateRetryResetsStreak() {
        val guard = ReconnectGuard(stableOnlineMs = 8_000L, maxRapidDisconnects = 5)
        repeat(4) { step ->
            val base = (step + 1) * 10_000L
            guard.onOnline(nowMs = base)
            guard.onDisconnected(nowMs = base + 200L, immediate = false)
        }
        assertEquals(4, guard.currentRapidStreak)

        val immediate = guard.onDisconnected(nowMs = 90_000L, immediate = true)
        assertEquals(0, guard.currentRapidStreak)
        assertEquals(ReconnectPlan.Retry(ReconnectGuard.IMMEDIATE_DELAYS), immediate)
    }
}
