package com.bslab.dshmuscle.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RequestGateTest {
    @Test
    fun newRequestMakesTheOldTokenStale() {
        val gate = RequestGate()
        val first = gate.begin()
        assertTrue(gate.isCurrent(first))
        val second = gate.begin()
        assertFalse(gate.isCurrent(first))
        assertTrue(gate.isCurrent(second))
    }

    @Test
    fun invalidateStalesEveryOutstandingToken() {
        val gate = RequestGate()
        val token = gate.begin()
        gate.invalidate()
        assertFalse(gate.isCurrent(token))
    }

    @Test
    fun successOfCurrentRequestIsReported() = runBlocking {
        val gate = RequestGate()
        val token = gate.begin()
        val result = gate.runGuarded(token) { 42 }
        assertEquals(GuardedLoad.Success(42), result)
    }

    @Test
    fun errorOfCurrentRequestIsReportedSoLoadingCanEndAndRetryImmediately() = runBlocking {
        val gate = RequestGate()
        val token = gate.begin()
        val boom = IllegalStateException("network")
        val failed = gate.runGuarded<Int>(token) { throw boom }
        assertEquals(GuardedLoad.Failed(boom), failed)

        // The next tap starts a fresh round at once and is not affected by the failed one.
        val retry = gate.begin()
        assertTrue(gate.isCurrent(retry))
        assertEquals(GuardedLoad.Success("ok"), gate.runGuarded(retry) { "ok" })
    }

    @Test
    fun lateAnswerFromAnOlderRoundIsIgnored() = runBlocking {
        val gate = RequestGate()
        val old = gate.begin()
        val newer = gate.begin()
        assertEquals(GuardedLoad.Stale, gate.runGuarded(old) { "old page" })
        assertEquals(GuardedLoad.Stale, gate.runGuarded<String>(old) { throw IllegalStateException("old error") })
        assertTrue(gate.isCurrent(newer))
    }

    @Test
    fun answerAfterSessionSwitchIsIgnored() = runBlocking {
        val gate = RequestGate()
        val token = gate.begin()
        val result = gate.runGuarded(token) {
            gate.invalidate() // the person opened another session while the request was in flight
            "page of the previous session"
        }
        assertEquals(GuardedLoad.Stale, result)
    }

    @Test
    fun errorAfterSessionSwitchIsNotReportedIntoTheNewSession() = runBlocking {
        val gate = RequestGate()
        val token = gate.begin()
        val result = gate.runGuarded<Int>(token) {
            gate.invalidate()
            throw IllegalStateException("late")
        }
        assertEquals(GuardedLoad.Stale, result)
    }

    @Test
    fun cancellationIsRethrownAndNeverBecomesAnError() = runBlocking {
        val gate = RequestGate()
        val token = gate.begin()
        var propagated = false
        try {
            gate.runGuarded<Int>(token) { throw CancellationException("cancelled") }
            fail("cancellation must propagate")
        } catch (expected: CancellationException) {
            propagated = true
            assertEquals("cancelled", expected.message)
        }
        assertTrue(propagated)
    }
}
