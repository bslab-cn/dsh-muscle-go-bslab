package com.bslab.dshmuscle.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Supervises the single `$events` subscription across initial open failures, missing/invalid
 * `ready` frames, ready timeouts, and `StreamClosed` notifications.
 *
 * All public entry points are intended to be invoked on the main thread and never block on I/O.
 * Recovery runs in a single coroutine per active `linkEpoch`, guarantees strict
 * `invalidate -> close -> backoff -> open` ordering on failures, buffers early frames received
 * while `open()` is in flight without intercepting other streams, and never replays decisions.
 */
class ApprovalStreamRecovery(
    private val scope: CoroutineScope,
    private val isCurrent: (Long) -> Boolean,
    private val open: suspend () -> String,
    private val close: suspend (String) -> Unit,
    private val deliver: (Long, JSONObject) -> Unit,
    private val invalidate: (Long) -> Unit,
    private val onSyncing: (Long, Boolean) -> Unit,
    initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
    maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
    readyTimeoutMs: Long = DEFAULT_READY_TIMEOUT_MS,
    maxBufferedFrames: Int = DEFAULT_MAX_BUFFERED_FRAMES,
    maxBufferedStreams: Int = DEFAULT_MAX_BUFFERED_STREAMS,
) {
    private val effectiveMaxBackoffMs = maxBackoffMs.coerceIn(0L, MAX_BACKOFF_CAP_MS)
    private val effectiveInitialBackoffMs = initialBackoffMs.coerceIn(0L, effectiveMaxBackoffMs)
    private val effectiveReadyTimeoutMs = readyTimeoutMs.coerceAtLeast(1L)
    private val effectiveMaxBufferedFrames = maxBufferedFrames.coerceAtLeast(1)
    private val effectiveMaxBufferedStreams = maxBufferedStreams.coerceAtLeast(1)

    private val lock = Any()
    private var runGen: Long = 0L
    private var attemptSeq: Long = 0L
    private var activeEpoch: Long? = null
    private var phase: Phase = Phase.IDLE
    private var supervisorJob: Job? = null
    private var activeAttempt: AttemptState? = null
    private var syncingReported: Boolean = false
    private var failureCount: Int = 0

    // Bounded early buffer populated only while an `open()` call has not returned its stream ID.
    private val earlyBuffer = LinkedHashMap<String, ArrayDeque<BufferedItem>>()
    private var earlyBufferedCount: Int = 0

    // Strictly ordered delivery queue so re-entrant callbacks cannot overtake buffered frames.
    private val deliveryQueue = ArrayDeque<DeliveryTask>()
    private var drainingDelivery: Boolean = false

    fun start(linkEpoch: Long) {
        if (!isCurrent(linkEpoch)) return
        startInternal(linkEpoch)
    }

    fun ensureRunning(linkEpoch: Long) {
        if (!isCurrent(linkEpoch)) return
        startInternal(linkEpoch)
    }

    fun stop() {
        val teardown = synchronized(lock) {
            tearDownLocked()
        }
        teardown.job?.cancel()
        teardown.streamToClose?.let { streamId ->
            scope.launch { safeClose(streamId) }
        }
    }

    fun onFrame(streamId: String, value: JSONObject): Boolean {
        if (streamId.isBlank()) return false

        val decision = synchronized(lock) {
            val attempt = activeAttempt ?: return@synchronized FrameDecision.NotMine
            val epoch = activeEpoch ?: return@synchronized FrameDecision.NotMine
            if (attempt.detached || attempt.outcome != null) {
                return@synchronized FrameDecision.NotMine
            }
            when (phase) {
                Phase.OPENING -> {
                    recordEarlyEventLocked(streamId, BufferedItem.Frame(value))
                    FrameDecision.NotMine
                }
                Phase.WAIT_READY, Phase.READY -> {
                    if (attempt.streamId != streamId) {
                        FrameDecision.NotMine
                    } else {
                        FrameDecision.Mine(runGen, epoch, attempt)
                    }
                }
                Phase.IDLE, Phase.BACKOFF -> FrameDecision.NotMine
            }
        }

        val mine = when (decision) {
            FrameDecision.NotMine -> return false
            is FrameDecision.Mine -> decision
        }

        if (!isCurrent(mine.linkEpoch)) {
            failAttempt(mine.gen, mine.attempt, AttemptOutcome.StreamClosed)
            return false
        }

        val process = synchronized(lock) {
            if (runGen != mine.gen || activeAttempt !== mine.attempt || mine.attempt.detached || mine.attempt.outcome != null) {
                return@synchronized ProcessResult.Ignored(consumed = false)
            }
            processFrameLocked(mine.gen, mine.linkEpoch, mine.attempt, value)
        }

        return when (process) {
            is ProcessResult.Ignored -> process.consumed
            ProcessResult.Held -> true
            ProcessResult.InvalidReady -> true
            ProcessResult.Enqueued -> {
                drainDeliveryQueue()
                true
            }
        }
    }

    fun onClosed(streamId: String): Boolean {
        if (streamId.isBlank()) return false

        val closedActive = synchronized(lock) {
            val attempt = activeAttempt ?: return@synchronized false
            if (attempt.detached || attempt.outcome != null) return@synchronized false
            when (phase) {
                Phase.OPENING -> {
                    recordEarlyEventLocked(streamId, BufferedItem.Closed)
                    false
                }
                Phase.WAIT_READY, Phase.READY -> {
                    if (attempt.streamId != streamId) {
                        false
                    } else {
                        failAttemptLocked(attempt, AttemptOutcome.StreamClosed)
                        true
                    }
                }
                Phase.IDLE, Phase.BACKOFF -> false
            }
        }
        return closedActive
    }

    internal fun computeBackoffMs(attempt: Int): Long {
        val cap = effectiveMaxBackoffMs
        if (cap <= 0L || effectiveInitialBackoffMs <= 0L) return 0L
        var delayMs = effectiveInitialBackoffMs.coerceAtMost(cap)
        val steps = attempt.coerceAtLeast(0)
        repeat(steps) {
            if (delayMs >= cap) return cap
            delayMs = if (delayMs > cap / 2L) cap else delayMs * 2L
        }
        return delayMs
    }

    private fun startInternal(linkEpoch: Long) {
        val launchInfo = synchronized(lock) {
            if (activeEpoch == linkEpoch && phase != Phase.IDLE && supervisorJob?.isActive == true) {
                return@synchronized null
            }
            val teardown = tearDownLocked()
            val newGen = ++runGen
            val firstAttempt = AttemptState(id = ++attemptSeq)
            activeEpoch = linkEpoch
            activeAttempt = firstAttempt
            phase = Phase.OPENING
            syncingReported = false
            failureCount = 0
            LaunchInfo(
                teardown = teardown,
                gen = newGen,
                firstAttempt = firstAttempt,
            )
        } ?: return

        launchInfo.teardown.job?.cancel()
        launchInfo.teardown.streamToClose?.let { oldStream ->
            scope.launch { safeClose(oldStream) }
        }

        val job = scope.launch(start = CoroutineStart.LAZY) {
            runSupervisor(launchInfo.gen, linkEpoch, launchInfo.firstAttempt)
        }
        val shouldStart = synchronized(lock) {
            if (runGen == launchInfo.gen && activeEpoch == linkEpoch) {
                supervisorJob = job
                true
            } else {
                false
            }
        }
        if (shouldStart) {
            job.start()
        } else {
            job.cancel()
        }
    }

    private suspend fun runSupervisor(gen: Long, linkEpoch: Long, initialAttempt: AttemptState) {
        var pendingAttempt: AttemptState? = initialAttempt
        while (true) {
            if (!isRunCurrent(gen, linkEpoch)) {
                val attempt = pendingAttempt
                if (attempt != null) {
                    discardAttemptIfMatch(gen, attempt)
                }
                finishRunIfMatch(gen)
                return
            }

            val attempt = pendingAttempt ?: beginAttempt(gen, linkEpoch) ?: return
            pendingAttempt = null

            emitSyncingIfNeeded(gen, linkEpoch, syncing = true)
            if (!isRunCurrent(gen, linkEpoch)) {
                discardAttemptIfMatch(gen, attempt)
                finishRunIfMatch(gen)
                return
            }

            val openedId = try {
                open()
            } catch (ce: CancellationException) {
                discardAttemptIfMatch(gen, attempt)
                throw ce
            } catch (_: Throwable) {
                discardAttemptIfMatch(gen, attempt)
                if (!waitForRetry(gen, linkEpoch)) return
                continue
            }

            if (openedId.isBlank()) {
                discardAttemptIfMatch(gen, attempt)
                if (!waitForRetry(gen, linkEpoch)) return
                continue
            }

            val adopted = adoptOpenedStream(gen, linkEpoch, attempt, openedId)
            if (adopted == null) {
                safeClose(openedId)
                return
            }

            val immediateOutcome = processAdoptedBuffer(gen, linkEpoch, attempt, adopted)
            immediateOutcome ?: awaitAttemptFailure(gen, attempt)

            if (!detachForRecovery(gen, attempt, openedId)) {
                return
            }

            val stillCurrent = isRunStillMatched(gen, linkEpoch) && isCurrent(linkEpoch)
            if (stillCurrent) {
                // Strict order: clear old authorizations before closing and retrying.
                invalidate(linkEpoch)
                if (isRunCurrent(gen, linkEpoch)) {
                    emitSyncingIfNeeded(gen, linkEpoch, syncing = true)
                }
            }

            safeClose(openedId)

            if (!stillCurrent || !isRunCurrent(gen, linkEpoch)) {
                finishRunIfMatch(gen)
                return
            }

            if (!waitForRetry(gen, linkEpoch)) return
        }
    }

    private fun processAdoptedBuffer(
        gen: Long,
        linkEpoch: Long,
        attempt: AttemptState,
        buffered: List<BufferedItem>,
    ): AttemptOutcome? {
        if (buffered.isEmpty()) return null
        val alreadyClosed = buffered.any { it === BufferedItem.Closed }
        if (alreadyClosed) {
            // Stream closed before open() returned; skip delivering stale frames and recover immediately.
            synchronized(lock) {
                if (runGen == gen && activeAttempt === attempt && attempt.outcome == null) {
                    failAttemptLocked(attempt, AttemptOutcome.StreamClosed)
                }
            }
            return AttemptOutcome.StreamClosed
        }

        var needsDrain = false
        for (item in buffered) {
            val frame = (item as? BufferedItem.Frame)?.value ?: continue
            if (!isCurrent(linkEpoch)) {
                failAttempt(gen, attempt, AttemptOutcome.StreamClosed)
                return AttemptOutcome.StreamClosed
            }
            val result = synchronized(lock) {
                if (runGen != gen || activeAttempt !== attempt || attempt.detached || attempt.outcome != null) {
                    return@synchronized ProcessResult.Ignored(consumed = false)
                }
                processFrameLocked(gen, linkEpoch, attempt, frame)
            }
            when (result) {
                is ProcessResult.Ignored -> return synchronized(lock) { attempt.outcome }
                ProcessResult.Held -> Unit
                ProcessResult.InvalidReady -> return AttemptOutcome.InvalidReady
                ProcessResult.Enqueued -> needsDrain = true
            }
        }
        if (needsDrain) {
            drainDeliveryQueue()
        }
        return synchronized(lock) { attempt.outcome }
    }

    private suspend fun awaitAttemptFailure(gen: Long, attempt: AttemptState): AttemptOutcome {
        val alreadyReady = synchronized(lock) {
            if (runGen != gen || activeAttempt !== attempt || attempt.detached) {
                return@synchronized null
            }
            attempt.outcome?.let { return it }
            attempt.ready
        } ?: return AttemptOutcome.StreamClosed

        if (!alreadyReady) {
            val readyArrived = withTimeoutOrNull(effectiveReadyTimeoutMs) {
                attempt.readySignal.await()
            }
            if (readyArrived == null) {
                synchronized(lock) {
                    if (runGen == gen && activeAttempt === attempt && !attempt.detached &&
                        !attempt.ready && attempt.outcome == null
                    ) {
                        failAttemptLocked(attempt, AttemptOutcome.ReadyTimeout)
                    }
                }
            }
        }
        return attempt.failureSignal.await()
    }

    private suspend fun waitForRetry(gen: Long, linkEpoch: Long): Boolean {
        if (!isRunCurrent(gen, linkEpoch)) {
            finishRunIfMatch(gen)
            return false
        }
        val waitMs = synchronized(lock) {
            if (runGen != gen || activeEpoch != linkEpoch) return@synchronized null
            phase = Phase.BACKOFF
            val d = computeBackoffMs(failureCount)
            failureCount += 1
            d
        } ?: return false
        emitSyncingIfNeeded(gen, linkEpoch, syncing = true)
        delay(waitMs)
        return isRunCurrent(gen, linkEpoch)
    }

    private fun beginAttempt(gen: Long, linkEpoch: Long): AttemptState? = synchronized(lock) {
        if (runGen != gen || activeEpoch != linkEpoch) return@synchronized null
        clearEarlyBufferLocked()
        val attempt = AttemptState(id = ++attemptSeq)
        activeAttempt = attempt
        phase = Phase.OPENING
        attempt
    }

    private fun adoptOpenedStream(
        gen: Long,
        linkEpoch: Long,
        attempt: AttemptState,
        streamId: String,
    ): List<BufferedItem>? {
        if (!isCurrent(linkEpoch)) {
            synchronized(lock) {
                if (runGen == gen && activeAttempt === attempt) {
                    attempt.detached = true
                    activeAttempt = null
                    activeEpoch = null
                    phase = Phase.IDLE
                    supervisorJob = null
                    syncingReported = false
                    clearEarlyBufferLocked()
                    deliveryQueue.clear()
                }
            }
            return null
        }
        return synchronized(lock) {
            if (runGen != gen || activeEpoch != linkEpoch || activeAttempt !== attempt || attempt.detached) {
                return@synchronized null
            }
            val matched = earlyBuffer.remove(streamId)?.toList().orEmpty()
            clearEarlyBufferLocked()
            attempt.streamId = streamId
            phase = Phase.WAIT_READY
            matched
        }
    }

    private fun discardAttemptIfMatch(gen: Long, attempt: AttemptState) {
        synchronized(lock) {
            if (runGen == gen && activeAttempt === attempt) {
                attempt.detached = true
                activeAttempt = null
                phase = Phase.BACKOFF
                clearEarlyBufferLocked()
                attempt.preReadyFrames.clear()
                deliveryQueue.clear()
            }
        }
    }

    private fun detachForRecovery(gen: Long, attempt: AttemptState, streamId: String): Boolean =
        synchronized(lock) {
            if (runGen != gen || activeAttempt !== attempt || attempt.detached || attempt.streamId != streamId) {
                return@synchronized false
            }
            attempt.detached = true
            attempt.preReadyFrames.clear()
            deliveryQueue.clear()
            activeAttempt = null
            phase = Phase.BACKOFF
            true
        }

    private fun finishRunIfMatch(gen: Long) {
        synchronized(lock) {
            if (runGen == gen) {
                activeEpoch = null
                activeAttempt = null
                phase = Phase.IDLE
                supervisorJob = null
                syncingReported = false
                clearEarlyBufferLocked()
                deliveryQueue.clear()
            }
        }
    }

    private fun tearDownLocked(): TearDownInfo {
        runGen += 1L
        val oldJob = supervisorJob
        supervisorJob = null
        val oldAttempt = activeAttempt
        activeAttempt = null
        val streamToClose = if (oldAttempt != null && !oldAttempt.detached) {
            oldAttempt.detached = true
            oldAttempt.streamId
        } else {
            null
        }
        if (oldAttempt != null) {
            if (oldAttempt.outcome == null) {
                oldAttempt.outcome = AttemptOutcome.StreamClosed
            }
            oldAttempt.preReadyFrames.clear()
            oldAttempt.readySignal.complete(Unit)
            oldAttempt.failureSignal.complete(AttemptOutcome.StreamClosed)
        }
        activeEpoch = null
        phase = Phase.IDLE
        syncingReported = false
        clearEarlyBufferLocked()
        deliveryQueue.clear()
        return TearDownInfo(job = oldJob, streamToClose = streamToClose)
    }

    private fun processFrameLocked(
        gen: Long,
        linkEpoch: Long,
        attempt: AttemptState,
        value: JSONObject,
    ): ProcessResult {
        if (isReadyFrame(value)) {
            if (!hasValidClientId(value)) {
                failAttemptLocked(attempt, AttemptOutcome.InvalidReady)
                return ProcessResult.InvalidReady
            }
            val firstReady = !attempt.ready
            if (firstReady) {
                attempt.ready = true
                phase = Phase.READY
                failureCount = 0
                attempt.readySignal.complete(Unit)
            }
            deliveryQueue.addLast(DeliveryTask.Frame(gen, linkEpoch, attempt, value))
            if (firstReady) {
                deliveryQueue.addLast(DeliveryTask.SyncDone(gen, linkEpoch, attempt))
                while (attempt.preReadyFrames.isNotEmpty()) {
                    deliveryQueue.addLast(
                        DeliveryTask.Frame(gen, linkEpoch, attempt, attempt.preReadyFrames.removeFirst()),
                    )
                }
            }
            return ProcessResult.Enqueued
        }

        if (!attempt.ready) {
            attempt.preReadyFrames.addLast(value)
            while (attempt.preReadyFrames.size > effectiveMaxBufferedFrames) {
                attempt.preReadyFrames.removeFirst()
            }
            return ProcessResult.Held
        }

        deliveryQueue.addLast(DeliveryTask.Frame(gen, linkEpoch, attempt, value))
        return ProcessResult.Enqueued
    }

    private fun drainDeliveryQueue() {
        val shouldStart = synchronized(lock) {
            if (drainingDelivery) return@synchronized false
            drainingDelivery = true
            true
        }
        if (!shouldStart) return

        try {
            while (true) {
                val task = synchronized(lock) {
                    if (deliveryQueue.isEmpty()) {
                        drainingDelivery = false
                        return@synchronized null
                    }
                    deliveryQueue.removeFirst()
                } ?: return

                when (task) {
                    is DeliveryTask.Frame -> {
                        if (!isAttemptStillActive(task.gen, task.linkEpoch, task.attempt)) continue
                        if (!isCurrent(task.linkEpoch)) {
                            failAttempt(task.gen, task.attempt, AttemptOutcome.StreamClosed)
                            continue
                        }
                        deliver(task.linkEpoch, task.value)
                    }
                    is DeliveryTask.SyncDone -> {
                        if (!isAttemptStillActive(task.gen, task.linkEpoch, task.attempt)) continue
                        if (!isCurrent(task.linkEpoch)) {
                            failAttempt(task.gen, task.attempt, AttemptOutcome.StreamClosed)
                            continue
                        }
                        emitSyncingIfNeeded(task.gen, task.linkEpoch, syncing = false)
                    }
                }
            }
        } finally {
            synchronized(lock) {
                drainingDelivery = false
            }
        }
    }

    private fun failAttempt(gen: Long, attempt: AttemptState, reason: AttemptOutcome) {
        synchronized(lock) {
            if (runGen == gen && activeAttempt === attempt && !attempt.detached && attempt.outcome == null) {
                failAttemptLocked(attempt, reason)
            }
        }
    }

    private fun failAttemptLocked(attempt: AttemptState, reason: AttemptOutcome) {
        attempt.outcome = reason
        attempt.preReadyFrames.clear()
        deliveryQueue.clear()
        attempt.readySignal.complete(Unit)
        attempt.failureSignal.complete(reason)
    }

    private fun recordEarlyEventLocked(streamId: String, item: BufferedItem) {
        val existing = earlyBuffer[streamId]
        if (existing != null) {
            if (existing.lastOrNull() === BufferedItem.Closed) return
            existing.addLast(item)
            earlyBufferedCount += 1
        } else {
            while (earlyBuffer.size >= effectiveMaxBufferedStreams) {
                val iter = earlyBuffer.entries.iterator()
                if (!iter.hasNext()) break
                val evicted = iter.next()
                earlyBufferedCount -= evicted.value.size
                iter.remove()
            }
            val queue = ArrayDeque<BufferedItem>()
            queue.addLast(item)
            earlyBuffer[streamId] = queue
            earlyBufferedCount += 1
        }

        while (earlyBufferedCount > effectiveMaxBufferedFrames) {
            var largestKey: String? = null
            var largestQueue: ArrayDeque<BufferedItem>? = null
            for ((key, queue) in earlyBuffer) {
                if (largestQueue == null || queue.size > largestQueue.size) {
                    largestKey = key
                    largestQueue = queue
                }
            }
            if (largestKey == null || largestQueue == null || largestQueue.isEmpty()) break
            largestQueue.removeFirst()
            earlyBufferedCount -= 1
            if (largestQueue.isEmpty()) {
                earlyBuffer.remove(largestKey)
            }
        }
    }

    private fun clearEarlyBufferLocked() {
        earlyBuffer.clear()
        earlyBufferedCount = 0
    }

    private fun emitSyncingIfNeeded(gen: Long, linkEpoch: Long, syncing: Boolean) {
        val shouldEmit = synchronized(lock) {
            if (runGen != gen || activeEpoch != linkEpoch || syncingReported == syncing) {
                false
            } else {
                syncingReported = syncing
                true
            }
        }
        if (shouldEmit && isCurrent(linkEpoch)) {
            onSyncing(linkEpoch, syncing)
        }
    }

    private fun isRunStillMatched(gen: Long, linkEpoch: Long): Boolean = synchronized(lock) {
        runGen == gen && activeEpoch == linkEpoch
    }

    private fun isRunCurrent(gen: Long, linkEpoch: Long): Boolean =
        isRunStillMatched(gen, linkEpoch) && isCurrent(linkEpoch)

    private fun isAttemptStillActive(gen: Long, linkEpoch: Long, attempt: AttemptState): Boolean =
        synchronized(lock) {
            runGen == gen && activeEpoch == linkEpoch && activeAttempt === attempt &&
                !attempt.detached && attempt.outcome == null
        }

    private suspend fun safeClose(streamId: String) {
        withContext(NonCancellable) {
            try {
                close(streamId)
            } catch (_: Throwable) {
                // Best-effort close must never derail recovery or leak stale-stream errors.
            }
        }
    }

    private enum class Phase {
        IDLE,
        OPENING,
        WAIT_READY,
        READY,
        BACKOFF,
    }

    private enum class AttemptOutcome {
        StreamClosed,
        ReadyTimeout,
        InvalidReady,
    }

    private sealed interface BufferedItem {
        data class Frame(val value: JSONObject) : BufferedItem
        data object Closed : BufferedItem
    }

    private sealed interface FrameDecision {
        data object NotMine : FrameDecision
        data class Mine(
            val gen: Long,
            val linkEpoch: Long,
            val attempt: AttemptState,
        ) : FrameDecision
    }

    private sealed interface ProcessResult {
        data class Ignored(val consumed: Boolean) : ProcessResult
        data object Held : ProcessResult
        data object InvalidReady : ProcessResult
        data object Enqueued : ProcessResult
    }

    private sealed interface DeliveryTask {
        data class Frame(
            val gen: Long,
            val linkEpoch: Long,
            val attempt: AttemptState,
            val value: JSONObject,
        ) : DeliveryTask

        data class SyncDone(
            val gen: Long,
            val linkEpoch: Long,
            val attempt: AttemptState,
        ) : DeliveryTask
    }

    private class AttemptState(
        val id: Long,
        var streamId: String? = null,
        var ready: Boolean = false,
        var detached: Boolean = false,
        var outcome: AttemptOutcome? = null,
        val readySignal: CompletableDeferred<Unit> = CompletableDeferred(),
        val failureSignal: CompletableDeferred<AttemptOutcome> = CompletableDeferred(),
        val preReadyFrames: ArrayDeque<JSONObject> = ArrayDeque(),
    )

    private data class TearDownInfo(
        val job: Job?,
        val streamToClose: String?,
    )

    private data class LaunchInfo(
        val teardown: TearDownInfo,
        val gen: Long,
        val firstAttempt: AttemptState,
    )

    companion object {
        const val DEFAULT_INITIAL_BACKOFF_MS = 1_000L
        const val DEFAULT_MAX_BACKOFF_MS = 30_000L
        const val MAX_BACKOFF_CAP_MS = 30_000L
        const val DEFAULT_READY_TIMEOUT_MS = 15_000L
        const val DEFAULT_MAX_BUFFERED_FRAMES = 64
        const val DEFAULT_MAX_BUFFERED_STREAMS = 8

        internal fun isReadyFrame(value: JSONObject): Boolean =
            value.opt("type") == "ready"

        internal fun hasValidClientId(value: JSONObject): Boolean {
            val raw = value.opt("clientId")
            return raw is String && raw.isNotBlank()
        }
    }
}
