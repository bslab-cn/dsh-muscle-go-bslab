package com.bslab.dshmuscle.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ApprovalStreamRecoveryTest {

    @Test
    fun computeBackoffMsDoublesAndCapsAt30Seconds() = runBlocking {
        val defaults = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { false },
            open = { "" },
            close = {},
            deliver = { _, _ -> },
            invalidate = {},
            onSyncing = { _, _ -> },
            maxBackoffMs = 60_000L,
        )
        assertEquals(1_000L, defaults.computeBackoffMs(0))
        assertEquals(2_000L, defaults.computeBackoffMs(1))
        assertEquals(4_000L, defaults.computeBackoffMs(2))
        assertEquals(8_000L, defaults.computeBackoffMs(3))
        assertEquals(16_000L, defaults.computeBackoffMs(4))
        assertEquals(30_000L, defaults.computeBackoffMs(5))
        assertEquals(30_000L, defaults.computeBackoffMs(50))

        val custom = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { false },
            open = { "" },
            close = {},
            deliver = { _, _ -> },
            invalidate = {},
            onSyncing = { _, _ -> },
            initialBackoffMs = 20L,
            maxBackoffMs = 50L,
        )
        assertEquals(20L, custom.computeBackoffMs(0))
        assertEquals(40L, custom.computeBackoffMs(1))
        assertEquals(50L, custom.computeBackoffMs(2))
        assertEquals(50L, custom.computeBackoffMs(10))
    }

    @Test
    fun doesNotDuplicateSubscriptionWhenAlreadyRunningSameEpoch() = runBlocking {
        val opened = AtomicInteger(0)
        val firstOpened = CompletableDeferred<Unit>()
        val closed = mutableListOf<String>()
        val delivered = mutableListOf<Pair<Long, String>>()
        val syncing = mutableListOf<Pair<Long, Boolean>>()

        val recovery = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == 1L },
            open = {
                opened.incrementAndGet()
                firstOpened.complete(Unit)
                "s1"
            },
            close = { closed.add(it) },
            deliver = { epoch, frame -> delivered.add(epoch to frame.optString("type")) },
            invalidate = {},
            onSyncing = { epoch, flag -> syncing.add(epoch to flag) },
            initialBackoffMs = 10L,
            readyTimeoutMs = 500L,
        )

        recovery.start(1L)
        withTimeout(2_000L) { firstOpened.await() }
        awaitUntil { recovery.onFrame("s1", readyFrame("cid-1")) }

        recovery.start(1L)
        recovery.ensureRunning(1L)
        delay(40L)

        assertEquals(1, opened.get())
        assertTrue(closed.isEmpty())
        assertEquals(listOf(1L to "ready"), delivered)
        assertEquals(listOf(1L to true, 1L to false), syncing)

        recovery.stop()
        awaitUntil { closed == listOf("s1") }
    }

    @Test
    fun ensureRunningDuringBackoffDoesNotSpawnDuplicateRetryJob() = runBlocking {
        val opened = AtomicInteger(0)
        val firstAttemptFailed = CompletableDeferred<Unit>()
        val secondAttemptStarted = CompletableDeferred<Unit>()

        val recovery = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == 1L },
            open = {
                val n = opened.incrementAndGet()
                if (n == 1) {
                    firstAttemptFailed.complete(Unit)
                    throw RuntimeException("transient failure")
                }
                secondAttemptStarted.complete(Unit)
                "s2"
            },
            close = {},
            deliver = { _, _ -> },
            invalidate = {},
            onSyncing = { _, _ -> },
            initialBackoffMs = 80L,
            maxBackoffMs = 200L,
            readyTimeoutMs = 500L,
        )

        recovery.start(1L)
        withTimeout(2_000L) { firstAttemptFailed.await() }
        delay(10L)
        recovery.ensureRunning(1L)
        recovery.start(1L)
        recovery.ensureRunning(1L)

        withTimeout(2_000L) { secondAttemptStarted.await() }
        awaitUntil { recovery.onFrame("s2", readyFrame("cid-2")) }
        delay(60L)

        assertEquals(2, opened.get())
        recovery.stop()
    }

    @Test
    fun openFailureRetriesWithBackoffAndStopCancelsBackoff() = runBlocking {
        val opened = AtomicInteger(0)
        val timestamps = mutableListOf<Long>()
        val thirdOpened = CompletableDeferred<Unit>()
        val syncing = mutableListOf<Pair<Long, Boolean>>()

        val recovery = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == 1L },
            open = {
                timestamps.add(System.currentTimeMillis())
                val n = opened.incrementAndGet()
                if (n < 3) throw IllegalStateException("open failed #$n")
                thirdOpened.complete(Unit)
                "s3"
            },
            close = {},
            deliver = { _, _ -> },
            invalidate = {},
            onSyncing = { epoch, flag -> syncing.add(epoch to flag) },
            initialBackoffMs = 25L,
            maxBackoffMs = 100L,
            readyTimeoutMs = 500L,
        )

        recovery.start(1L)
        withTimeout(2_000L) { thirdOpened.await() }
        awaitUntil { recovery.onFrame("s3", readyFrame("cid-3")) }
        assertEquals(3, opened.get())
        assertTrue(timestamps[2] - timestamps[0] >= 50L)
        assertEquals(listOf(1L to true, 1L to false), syncing)
        recovery.stop()

        // Verify backoff wait is cancelled immediately on stop().
        val cancelOpened = AtomicInteger(0)
        val cancelFailedOnce = CompletableDeferred<Unit>()
        val cancellable = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == 2L },
            open = {
                cancelOpened.incrementAndGet()
                cancelFailedOnce.complete(Unit)
                throw IllegalStateException("stay failing")
            },
            close = {},
            deliver = { _, _ -> },
            invalidate = {},
            onSyncing = { _, _ -> },
            initialBackoffMs = 5_000L,
            maxBackoffMs = 30_000L,
            readyTimeoutMs = 500L,
        )
        cancellable.start(2L)
        withTimeout(2_000L) { cancelFailedOnce.await() }
        delay(20L)
        val stopStart = System.currentTimeMillis()
        cancellable.stop()
        delay(30L)
        assertTrue(System.currentTimeMillis() - stopStart < 1_000L)
        assertEquals(1, cancelOpened.get())
    }

    @Test
    fun invalidReadyFramesInvalidateBeforeCloseAndRetry() = runBlocking {
        val invalidFrames = listOf(
            JSONObject().put("type", "ready"),
            JSONObject().put("type", "ready").put("clientId", JSONObject.NULL),
            JSONObject().put("type", "ready").put("clientId", ""),
            JSONObject().put("type", "ready").put("clientId", "   "),
            JSONObject().put("type", "ready").put("clientId", 123),
        )

        val opened = AtomicInteger(0)
        val log = mutableListOf<String>()
        val delivered = mutableListOf<JSONObject>()
        val openSignals = Array(invalidFrames.size + 1) { CompletableDeferred<Unit>() }

        val recovery = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == 1L },
            open = {
                val n = opened.incrementAndGet()
                log.add("open:s$n")
                openSignals[n - 1].complete(Unit)
                "s$n"
            },
            close = { log.add("close:$it") },
            deliver = { _, frame -> delivered.add(frame) },
            invalidate = { log.add("invalidate:$it") },
            onSyncing = { _, _ -> },
            initialBackoffMs = 10L,
            maxBackoffMs = 20L,
            readyTimeoutMs = 500L,
        )

        recovery.start(1L)
        invalidFrames.forEachIndexed { idx, bad ->
            val streamId = "s${idx + 1}"
            withTimeout(2_000L) { openSignals[idx].await() }
            awaitUntil { recovery.onFrame(streamId, bad) }
            withTimeout(2_000L) { openSignals[idx + 1].await() }

            val closeIdx = log.indexOf("close:$streamId")
            assertTrue(closeIdx > 0)
            assertEquals("invalidate:1", log[closeIdx - 1])
        }

        val finalStream = "s${invalidFrames.size + 1}"
        awaitUntil { recovery.onFrame(finalStream, readyFrame("cid-valid")) }
        assertEquals(1, delivered.size)
        assertEquals("cid-valid", delivered[0].optString("clientId"))

        recovery.stop()
    }

    @Test
    fun earlyFramesBufferedOnlyForMatchingNewStreamAndNeverInterceptOthers() = runBlocking {
        val openEntered = CompletableDeferred<Unit>()
        val openRelease = CompletableDeferred<String>()
        val delivered = mutableListOf<String>()
        val syncing = mutableListOf<Pair<Long, Boolean>>()

        val recovery = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == 7L },
            open = {
                openEntered.complete(Unit)
                openRelease.await()
            },
            close = {},
            deliver = { epoch, frame ->
                val label = frame.optString("event").ifEmpty {
                    frame.optString("eventId").ifEmpty { frame.optString("type") }
                }
                delivered.add("$epoch:$label")
            },
            invalidate = {},
            onSyncing = { epoch, flag -> syncing.add(epoch to flag) },
            initialBackoffMs = 10L,
            readyTimeoutMs = 500L,
        )

        recovery.start(7L)
        withTimeout(2_000L) { openEntered.await() }

        // While open() has not returned yet, return false so unrelated streams are never intercepted.
        assertFalse(recovery.onFrame("ws-other", readyFrame("wrong-cid")))
        assertFalse(recovery.onFrame("ev-new", JSONObject().put("type", "emit").put("event", "pre-emit")))
        assertFalse(recovery.onFrame("ev-new", readyFrame("cid-new")))
        assertFalse(recovery.onFrame("ev-new", JSONObject().put("type", "waterfall").put("eventId", "w1")))

        openRelease.complete("ev-new")
        awaitUntil { delivered.size == 3 }

        // Ready is delivered first, syncing completes, then held pre-ready and post-ready frames in FIFO order.
        assertEquals(listOf("7:ready", "7:pre-emit", "7:w1"), delivered)
        assertEquals(listOf(7L to true, 7L to false), syncing)

        // Unrelated business stream is still not intercepted; owned stream is consumed.
        assertFalse(recovery.onFrame("ws-other", JSONObject().put("type", "emit").put("event", "other")))
        assertTrue(recovery.onFrame("ev-new", JSONObject().put("type", "emit").put("event", "live")))
        assertEquals(listOf("7:ready", "7:pre-emit", "7:w1", "7:live"), delivered)

        recovery.stop()
    }

    @Test
    fun earlyBufferKeepsMatchingReadyWhenOtherStreamFloods() = runBlocking {
        val openEntered = CompletableDeferred<Unit>()
        val openRelease = CompletableDeferred<String>()
        val delivered = mutableListOf<String>()

        val recovery = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == 1L },
            open = {
                openEntered.complete(Unit)
                openRelease.await()
            },
            close = {},
            deliver = { _, frame -> delivered.add(frame.optString("clientId")) },
            invalidate = {},
            onSyncing = { _, _ -> },
            maxBufferedFrames = 4,
            maxBufferedStreams = 4,
            readyTimeoutMs = 500L,
        )

        recovery.start(1L)
        withTimeout(2_000L) { openEntered.await() }

        assertFalse(recovery.onFrame("ev-1", readyFrame("kept-cid")))
        repeat(20) { i ->
            assertFalse(recovery.onFrame("noisy", JSONObject().put("type", "emit").put("seq", i)))
        }

        openRelease.complete("ev-1")
        awaitUntil { delivered == listOf("kept-cid") }

        recovery.stop()
    }

    @Test
    fun earlyCloseBeforeOpenReturnsInvalidatesClosesAndRetries() = runBlocking {
        val openEntered1 = CompletableDeferred<Unit>()
        val openRelease1 = CompletableDeferred<String>()
        val open2 = CompletableDeferred<Unit>()
        val opened = AtomicInteger(0)
        val events = mutableListOf<String>()
        val delivered = mutableListOf<String>()

        val recovery = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == 1L },
            open = {
                val n = opened.incrementAndGet()
                if (n == 1) {
                    openEntered1.complete(Unit)
                    openRelease1.await()
                } else {
                    open2.complete(Unit)
                    "s2"
                }
            },
            close = { events.add("close:$it") },
            deliver = { _, frame -> delivered.add(frame.optString("clientId")) },
            invalidate = { events.add("invalidate:$it") },
            onSyncing = { _, _ -> },
            initialBackoffMs = 10L,
            readyTimeoutMs = 500L,
        )

        recovery.start(1L)
        withTimeout(2_000L) { openEntered1.await() }

        assertFalse(recovery.onFrame("s1", readyFrame("dead-cid")))
        assertFalse(recovery.onClosed("s1"))

        openRelease1.complete("s1")
        withTimeout(2_000L) { open2.await() }

        assertEquals(listOf("invalidate:1", "close:s1"), events)
        assertTrue(delivered.isEmpty())

        awaitUntil { recovery.onFrame("s2", readyFrame("live-cid")) }
        assertEquals(listOf("live-cid"), delivered)

        recovery.stop()
    }

    @Test
    fun readyTimeoutInvalidatesBeforeCloseAndRetries() = runBlocking {
        val opened = AtomicInteger(0)
        val open1 = CompletableDeferred<Unit>()
        val open2 = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val delivered = mutableListOf<String>()

        val recovery = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == 3L },
            open = {
                val n = opened.incrementAndGet()
                if (n == 1) open1.complete(Unit) else open2.complete(Unit)
                "s$n"
            },
            close = { events.add("close:$it") },
            deliver = { _, frame -> delivered.add(frame.optString("type")) },
            invalidate = { events.add("invalidate:$it") },
            onSyncing = { _, _ -> },
            initialBackoffMs = 15L,
            maxBackoffMs = 40L,
            readyTimeoutMs = 60L,
        )

        recovery.start(3L)
        withTimeout(2_000L) { open1.await() }
        awaitUntil { recovery.onFrame("s1", JSONObject().put("type", "emit").put("event", "not-ready")) }

        withTimeout(2_000L) { open2.await() }
        assertEquals(listOf("invalidate:3", "close:s1"), events)
        assertTrue(delivered.isEmpty())

        awaitUntil { recovery.onFrame("s2", readyFrame("cid-2")) }
        assertEquals(listOf("ready"), delivered)

        recovery.stop()
    }

    @Test
    fun streamClosedInvalidatesBeforeCloseRetriesAndDoesNotReplay() = runBlocking {
        val opened = AtomicInteger(0)
        val open1 = CompletableDeferred<Unit>()
        val open2 = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val delivered = mutableListOf<String>()

        val recovery = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == 1L },
            open = {
                val n = opened.incrementAndGet()
                if (n == 1) open1.complete(Unit) else open2.complete(Unit)
                "s$n"
            },
            close = { events.add("close:$it") },
            deliver = { _, frame ->
                delivered.add(frame.optString("eventId").ifEmpty { frame.optString("clientId") })
            },
            invalidate = { events.add("invalidate:$it") },
            onSyncing = { _, _ -> },
            initialBackoffMs = 10L,
            maxBackoffMs = 40L,
            readyTimeoutMs = 500L,
        )

        recovery.start(1L)
        withTimeout(2_000L) { open1.await() }
        awaitUntil { recovery.onFrame("s1", readyFrame("cid-1")) }
        assertTrue(recovery.onFrame("s1", JSONObject().put("type", "waterfall").put("eventId", "approval-1")))

        assertTrue(recovery.onClosed("s1"))
        assertFalse(recovery.onClosed("s1"))
        assertFalse(recovery.onFrame("s1", JSONObject().put("type", "emit").put("event", "late")))

        withTimeout(2_000L) { open2.await() }
        assertEquals(listOf("invalidate:1", "close:s1"), events)

        awaitUntil { recovery.onFrame("s2", readyFrame("cid-2")) }
        assertEquals(listOf("cid-1", "approval-1", "cid-2"), delivered)

        recovery.stop()
    }

    @Test
    fun stopAndEpochSwitchProtectLateCallbacksAndCloseLateOpen() = runBlocking {
        var currentEpoch = 1L
        val open1Entered = CompletableDeferred<Unit>()
        val open1Release = CompletableDeferred<String>()
        val open2Entered = CompletableDeferred<Unit>()
        val closed = mutableListOf<String>()
        val delivered = mutableListOf<Pair<Long, String>>()
        val invalidated = mutableListOf<Long>()
        val syncing = mutableListOf<Pair<Long, Boolean>>()

        val recovery = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == currentEpoch },
            open = {
                if (currentEpoch == 1L) {
                    open1Entered.complete(Unit)
                    withContext(NonCancellable) { open1Release.await() }
                } else {
                    open2Entered.complete(Unit)
                    "s2"
                }
            },
            close = { closed.add(it) },
            deliver = { epoch, frame -> delivered.add(epoch to frame.optString("clientId")) },
            invalidate = { invalidated.add(it) },
            onSyncing = { epoch, flag -> syncing.add(epoch to flag) },
            initialBackoffMs = 10L,
            readyTimeoutMs = 500L,
        )

        recovery.start(1L)
        withTimeout(2_000L) { open1Entered.await() }

        // Switch epoch while epoch 1 open() is stuck in a non-cancellable call.
        currentEpoch = 2L
        recovery.start(2L)
        withTimeout(2_000L) { open2Entered.await() }
        awaitUntil { recovery.onFrame("s2", readyFrame("cid-2")) }

        // Epoch 1 open() completes late: must be closed actively with zero callbacks for epoch 1.
        val syncingBeforeLate = syncing.toList()
        open1Release.complete("late-s1")
        awaitUntil { "late-s1" in closed }

        assertFalse(recovery.onFrame("late-s1", readyFrame("cid-1")))
        assertFalse(recovery.onClosed("late-s1"))
        assertTrue(invalidated.isEmpty())
        assertEquals(listOf(2L to "cid-2"), delivered)
        assertEquals(syncingBeforeLate, syncing)

        // Stop closes active stream and blocks any further callbacks or retries.
        recovery.stop()
        awaitUntil { "s2" in closed }
        assertFalse(recovery.onFrame("s2", readyFrame("cid-after-stop")))
        assertFalse(recovery.onClosed("s2"))
        assertEquals(listOf(2L to "cid-2"), delivered)
        assertEquals(syncingBeforeLate, syncing)
        assertTrue(invalidated.isEmpty())
    }

    @Test
    fun nonCurrentEpochDoesNotStartOrRetryAfterClose() = runBlocking {
        var currentEpoch = 10L
        val opened = AtomicInteger(0)
        val open1 = CompletableDeferred<Unit>()
        val closed = mutableListOf<String>()
        val invalidated = mutableListOf<Long>()

        val recovery = ApprovalStreamRecovery(
            scope = this,
            isCurrent = { it == currentEpoch },
            open = {
                opened.incrementAndGet()
                open1.complete(Unit)
                "s1"
            },
            close = { closed.add(it) },
            deliver = { _, _ -> },
            invalidate = { invalidated.add(it) },
            onSyncing = { _, _ -> },
            initialBackoffMs = 10L,
            readyTimeoutMs = 500L,
        )

        recovery.start(99L)
        recovery.ensureRunning(99L)
        delay(25L)
        assertEquals(0, opened.get())

        recovery.start(10L)
        withTimeout(2_000L) { open1.await() }
        awaitUntil { recovery.onFrame("s1", readyFrame("cid-10")) }

        currentEpoch = 11L
        assertTrue(recovery.onClosed("s1"))
        awaitUntil { closed == listOf("s1") }
        delay(40L)

        assertEquals(1, opened.get())
        assertTrue(invalidated.isEmpty())
    }

    private fun readyFrame(clientId: String): JSONObject =
        JSONObject().put("type", "ready").put("clientId", clientId)

    private suspend fun awaitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(5L)
            }
        }
    }
}
