package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkLivenessTest {

    @Test
    fun networkTransportChange_triggersOnlyOnMeaningfulSwitch() {
        val coord = LinkLivenessCoordinator()
        // Initial baseline does not fire a spurious probe.
        assertFalse(coord.recordNetworkAndShouldProbe("net-1", NetworkTransportKind.Wifi, hasInternet = true))
        // Same network & transport (e.g., RSSI / bandwidth update) is ignored.
        assertFalse(coord.recordNetworkAndShouldProbe("net-1", NetworkTransportKind.Wifi, hasInternet = true))
        // Wi-Fi -> Cellular switch triggers probe.
        assertTrue(coord.recordNetworkAndShouldProbe("net-2", NetworkTransportKind.Cellular, hasInternet = true))
        // Same cellular handle does not re-trigger.
        assertFalse(coord.recordNetworkAndShouldProbe("net-2", NetworkTransportKind.Cellular, hasInternet = true))
        // Network without internet is ignored.
        assertFalse(coord.recordNetworkAndShouldProbe("net-3", NetworkTransportKind.Wifi, hasInternet = false))
    }

    @Test
    fun tryBegin_enforcesOfflineSkipSingleFlightAndDebounce() {
        val coord = LinkLivenessCoordinator(debounceMs = 2_500L)

        // Offline skips probe.
        val offline = coord.tryBegin("h1", 1L, 10L, false, "回到前台", nowMs = 1_000L)
        assertTrue(offline is LivenessTriggerDecision.Skip)

        // First online trigger runs immediately.
        val first = coord.tryBegin("h1", 1L, 10L, true, "回到前台", nowMs = 1_000L)
        assertTrue(first is LivenessTriggerDecision.ProbeNow)
        val ticket = (first as LivenessTriggerDecision.ProbeNow).ticket

        // Single-flight blocks concurrent trigger even with bypassDebounce.
        val concurrent = coord.tryBegin("h1", 1L, 10L, true, "网络切换", nowMs = 2_000L, bypassDebounce = true)
        assertTrue(concurrent is LivenessTriggerDecision.Skip)

        // Finish alive -> debounce still suppresses immediate repeat trigger.
        val done = coord.finish(ticket, LivenessProbeOutcome.Alive, "h1", 1L, 10L, true)
        assertTrue(done is LivenessFinishResult.Alive)

        val debounced = coord.tryBegin("h1", 1L, 10L, true, "回到前台", nowMs = 2_000L)
        assertTrue(debounced is LivenessTriggerDecision.Skip)

        // After debounce window, next trigger is allowed.
        val afterWindow = coord.tryBegin("h1", 1L, 10L, true, "回到前台", nowMs = 3_600L)
        assertTrue(afterWindow is LivenessTriggerDecision.ProbeNow)
    }

    @Test
    fun transientSingleFailureRetriesBeforeConfirmingDead() {
        val coord = LinkLivenessCoordinator(debounceMs = 1_000L, failuresToDisconnect = 2, retryDelayMs = 1_200L)
        val start = coord.tryBegin("h1", 1L, 10L, true, "网络切换", nowMs = 5_000L) as LivenessTriggerDecision.ProbeNow

        // First failure MUST retry, not immediately disconnect.
        val r1 = coord.finish(start.ticket, LivenessProbeOutcome.Failed, "h1", 1L, 10L, true)
        assertTrue(r1 is LivenessFinishResult.Retry)
        val retry = r1 as LivenessFinishResult.Retry
        assertEquals(1_200L, retry.delayMs)
        assertEquals(2, retry.ticket.attempt)

        // Second consecutive failure confirms dead and reuses reconnect.
        val r2 = coord.finish(retry.ticket, LivenessProbeOutcome.Failed, "h1", 1L, 10L, true)
        assertTrue(r2 is LivenessFinishResult.ConfirmDead)
        assertEquals("网络切换", (r2 as LivenessFinishResult.ConfirmDead).reason)
    }

    @Test
    fun hostOrGenerationChangeDiscardsStaleProbe() {
        val coord = LinkLivenessCoordinator()
        val t1 = (coord.tryBegin("h1", 1L, 10L, true, "回到前台", nowMs = 5_000L) as LivenessTriggerDecision.ProbeNow).ticket

        // Host switched while probe was in flight -> ignored!
        assertTrue(coord.finish(t1, LivenessProbeOutcome.Failed, "h2", 1L, 10L, true) is LivenessFinishResult.IgnoreStale)

        val t2 = (coord.tryBegin("h2", 2L, 20L, true, "回到前台", nowMs = 10_000L) as LivenessTriggerDecision.ProbeNow).ticket
        // Connection generation changed while probe was in flight -> ignored!
        assertTrue(coord.finish(t2, LivenessProbeOutcome.Failed, "h2", 2L, 21L, true) is LivenessFinishResult.IgnoreStale)

        val t3 = (coord.tryBegin("h2", 2L, 21L, true, "回到前台", nowMs = 15_000L) as LivenessTriggerDecision.ProbeNow).ticket
        // Already offline -> ignored!
        assertTrue(coord.finish(t3, LivenessProbeOutcome.Failed, "h2", 2L, 21L, false) is LivenessFinishResult.IgnoreStale)
    }
}
