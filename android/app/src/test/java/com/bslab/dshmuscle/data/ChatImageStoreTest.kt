package com.bslab.dshmuscle.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

private fun fakeReader(
    data: ByteArray,
    version: String? = "v1",
    reportTotal: Boolean = true,
    calls: MutableList<Pair<Long, Int>>? = null,
): suspend (Long, Int) -> WorkspaceBytesChunk = { off, len ->
    calls?.add(off to len)
    val start = minOf(off.toInt(), data.size)
    val end = minOf(data.size, start + len)
    WorkspaceBytesChunk(
        bytes = data.copyOfRange(start, end),
        eof = end >= data.size,
        totalBytes = if (reportTotal) data.size.toLong() else null,
        version = version,
        offset = off,
    )
}

private fun pattern(size: Int) = ByteArray(size) { (it * 31 + 7).toByte() }

class ChatImageFetcherTest {
    @Test
    fun reassemblesChunksInOrderAndMatchesProbeFingerprint() = runBlocking {
        val data = pattern(10_000)
        val calls = mutableListOf<Pair<Long, Int>>()
        val fetched = ChatImageFetcher.fetch(4096, readChunk = fakeReader(data, calls = calls))
        assertArrayEquals(data, fetched.bytes)
        assertEquals(listOf(0L, 4096L, 8192L), calls.map { it.first })
        assertEquals(10_000 - 8192, calls.last().second.coerceAtMost(10_000 - 8192))
        assertEquals(fetched.fingerprint, ChatImageFetcher.probe(fakeReader(data)))
    }

    @Test
    fun fingerprintIsIndependentOfChunkSize() = runBlocking {
        val data = pattern(9_000)
        val small = ChatImageFetcher.fetch(1000, readChunk = fakeReader(data))
        val large = ChatImageFetcher.fetch(65_536, readChunk = fakeReader(data))
        assertEquals(small.fingerprint, large.fingerprint)
        assertEquals(small.fingerprint, ChatImageFetcher.probe(fakeReader(data)))
    }

    @Test
    fun fingerprintChangesWithContentSizeAndVersion() = runBlocking {
        val a = pattern(5_000)
        val b = a.copyOf().also { it[10] = (it[10] + 1).toByte() }
        val fpA = ChatImageFetcher.probe(fakeReader(a))
        assertNotEquals(fpA, ChatImageFetcher.probe(fakeReader(b)))
        assertNotEquals(fpA, ChatImageFetcher.probe(fakeReader(pattern(5_001))))
        assertNotEquals(fpA, ChatImageFetcher.probe(fakeReader(a, version = "v2")))
        assertEquals(fpA, ChatImageFetcher.probe(fakeReader(a)))
    }

    @Test
    fun rejectsImagesAboveDeclaredLimitWithoutDownloadingMore() = runBlocking {
        val calls = mutableListOf<Pair<Long, Int>>()
        try {
            ChatImageFetcher.fetch(10, maxBytes = 50, readChunk = fakeReader(pattern(100), calls = calls))
            fail("expected TooLarge")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.TooLarge, e.kind)
            assertFalse(e.retryable)
        }
        assertEquals(1, calls.size)
    }

    @Test
    fun enforcesLimitEvenWhenHostOmitsTotalSize() = runBlocking {
        try {
            ChatImageFetcher.fetch(10, maxBytes = 50, readChunk = fakeReader(pattern(100), reportTotal = false))
            fail("expected TooLarge")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.TooLarge, e.kind)
        }
    }

    @Test
    fun acceptsFileWithoutReportedTotal() = runBlocking {
        val data = pattern(35)
        val fetched = ChatImageFetcher.fetch(10, maxBytes = 50, readChunk = fakeReader(data, reportTotal = false))
        assertArrayEquals(data, fetched.bytes)
    }

    @Test
    fun detectsFileReplacedWhileReading() = runBlocking {
        val data = pattern(30)
        val base = fakeReader(data, version = "v1")
        val reader: suspend (Long, Int) -> WorkspaceBytesChunk = { off, len ->
            val c = base(off, len)
            if (off > 0) c.copy(version = "v2") else c
        }
        try {
            ChatImageFetcher.fetch(10, readChunk = reader)
            fail("expected Changed")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Changed, e.kind)
            assertTrue(e.retryable)
        }
    }

    @Test
    fun treatsShortReadsAsRetryableNetworkFailure() = runBlocking {
        val reader: suspend (Long, Int) -> WorkspaceBytesChunk = { off, _ ->
            if (off == 0L) WorkspaceBytesChunk(pattern(10), false, 100L, "v1", 0L)
            else WorkspaceBytesChunk(ByteArray(0), false, 100L, "v1", off)
        }
        try {
            ChatImageFetcher.fetch(10, readChunk = reader)
            fail("expected failure")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Network, e.kind)
            assertTrue(e.retryable)
        }
    }

    @Test
    fun rejectsSizeMismatchAndEmptyFiles() = runBlocking {
        val mismatch: suspend (Long, Int) -> WorkspaceBytesChunk = { off, _ ->
            WorkspaceBytesChunk(pattern(10), true, 5L, null, off)
        }
        try {
            ChatImageFetcher.fetch(10, readChunk = mismatch)
            fail("expected Corrupt")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Corrupt, e.kind)
        }
        try {
            ChatImageFetcher.fetch(10, readChunk = fakeReader(ByteArray(0)))
            fail("expected Corrupt")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Corrupt, e.kind)
        }
    }

    @Test
    fun readerFailuresPropagate() = runBlocking {
        val reader: suspend (Long, Int) -> WorkspaceBytesChunk = { _, _ ->
            throw ChatImageException(ChatImageErrorKind.Denied, "denied")
        }
        try {
            ChatImageFetcher.fetch(10, readChunk = reader)
            fail("expected Denied")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Denied, e.kind)
            assertFalse(e.retryable)
        }
    }
}

class ChatImageKeyAndDecodingTest {
    @Test
    fun keysIsolateHostSessionAndPath() {
        val base = ChatImageKey("host1", "s1", "/w/a.png")
        assertNotEquals(base.storageKey, base.copy(hostId = "host2").storageKey)
        assertNotEquals(base.storageKey, base.copy(sessionId = "s2").storageKey)
        assertNotEquals(base.storageKey, base.copy(path = "/w/b.png").storageKey)
        assertNotEquals(
            ChatImageKey("a", "bc", "/x.png").storageKey,
            ChatImageKey("ab", "c", "/x.png").storageKey,
        )
        assertEquals(base.storageKey, ChatImageKey("host1", "s1", "/w/a.png").storageKey)
    }

    @Test
    fun sampleSizeKeepsLongestEdgeWithinBudget() {
        assertEquals(1, ChatImageDecoding.sampleSize(1600, 900))
        assertEquals(2, ChatImageDecoding.sampleSize(1601, 10))
        assertEquals(4, ChatImageDecoding.sampleSize(4000, 3000))
        assertEquals(8, ChatImageDecoding.sampleSize(12_000, 100))
        assertEquals(1, ChatImageDecoding.sampleSize(0, 10))
    }

    @Test
    fun pixelBudgetRejectsHugeImages() {
        assertTrue(ChatImageDecoding.withinPixelBudget(8000, 8000))
        assertFalse(ChatImageDecoding.withinPixelBudget(10_000, 10_000))
        assertFalse(ChatImageDecoding.withinPixelBudget(0, 10))
    }

    @Test
    fun errorKindsDecideRetry() {
        assertTrue(ChatImageException(ChatImageErrorKind.Network, "x").retryable)
        assertTrue(ChatImageException(ChatImageErrorKind.Changed, "x").retryable)
        assertFalse(ChatImageException(ChatImageErrorKind.Denied, "x").retryable)
        assertFalse(ChatImageException(ChatImageErrorKind.TooLarge, "x").retryable)
        assertFalse(ChatImageException(ChatImageErrorKind.Corrupt, "x").retryable)
    }
}

class BoundedLruTest {
    @Test
    fun evictsLeastRecentlyUsedByWeight() {
        val lru = BoundedLru<String, Int>(10) { it.toLong() }
        lru.put("a", 4)
        lru.put("b", 4)
        lru.put("c", 4)
        assertNull(lru.get("a"))
        assertNotNull(lru.get("b"))
        lru.get("b")
        lru.put("d", 4)
        assertNull(lru.get("c"))
        assertNotNull(lru.get("b"))
        assertNotNull(lru.get("d"))
        assertEquals(8L, lru.totalWeight)
        assertEquals(2, lru.size)
    }

    @Test
    fun skipsEntriesLargerThanTheWholeBudgetAndTracksReplacement() {
        val lru = BoundedLru<String, Int>(10) { it.toLong() }
        lru.put("big", 11)
        assertNull(lru.get("big"))
        lru.put("a", 6)
        lru.put("a", 3)
        assertEquals(3L, lru.totalWeight)
        assertEquals(3, lru.remove("a"))
        assertEquals(0L, lru.totalWeight)
        lru.put("x", 5)
        lru.clear()
        assertEquals(0, lru.size)
        assertEquals(0L, lru.totalWeight)
    }
}

class ChatImageDiskTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("chat-image-disk").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun storesAndReturnsBytesWithFingerprint() {
        val disk = ChatImageDisk(dir)
        val bytes = pattern(300)
        disk.put("k1", "fp1", bytes)
        val e = disk.get("k1")
        assertNotNull(e)
        assertEquals("fp1", e!!.fingerprint)
        assertArrayEquals(bytes, e.bytes)
        assertNull(disk.get("missing"))
        disk.put("k1", "fp2", pattern(10))
        assertEquals("fp2", disk.get("k1")!!.fingerprint)
    }

    @Test
    fun differentHostsOrSessionsNeverShareEntries() {
        val disk = ChatImageDisk(dir)
        val k1 = ChatImageKey("hostA", "s1", "/w/a.png").storageKey
        val k2 = ChatImageKey("hostB", "s1", "/w/a.png").storageKey
        val k3 = ChatImageKey("hostA", "s2", "/w/a.png").storageKey
        disk.put(k1, "fp-A1", pattern(20))
        assertNull(disk.get(k2))
        assertNull(disk.get(k3))
        disk.put(k2, "fp-B1", pattern(30))
        assertEquals("fp-A1", disk.get(k1)!!.fingerprint)
        assertEquals("fp-B1", disk.get(k2)!!.fingerprint)
    }

    @Test
    fun prunesOldestFilesBeyondCountLimit() {
        val disk = ChatImageDisk(dir, maxBytes = 1_000_000, maxFiles = 2)
        disk.put("a", "fa", pattern(10))
        val first = dir.listFiles()!!.toSet()
        first.forEach { it.setLastModified(1_000L) }
        disk.put("b", "fb", pattern(10))
        val second = dir.listFiles()!!.toSet() - first
        second.forEach { it.setLastModified(2_000L) }
        disk.put("c", "fc", pattern(10))
        assertNull(disk.get("a"))
        assertNotNull(disk.get("b"))
        assertNotNull(disk.get("c"))
    }

    @Test
    fun prunesByTotalSizeAndSkipsOversizedEntries() {
        val disk = ChatImageDisk(dir, maxBytes = 100, maxFiles = 50)
        disk.put("huge", "f", pattern(500))
        assertNull(disk.get("huge"))
        disk.put("a", "fa", pattern(60))
        dir.listFiles()!!.forEach { it.setLastModified(1_000L) }
        disk.put("b", "fb", pattern(60))
        assertNull(disk.get("a"))
        assertNotNull(disk.get("b"))
    }

    @Test
    fun corruptFilesAreDroppedInsteadOfThrowing() {
        val disk = ChatImageDisk(dir)
        disk.put("k", "fp", pattern(10))
        dir.listFiles()!!.forEach { it.writeBytes(ByteArray(0)) }
        assertNull(disk.get("k"))
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test
    fun copyToStreamsPayloadAndRejectsOversizedFiles() {
        val disk = ChatImageDisk(dir)
        val bytes = pattern(70_000)
        disk.put("k", "fp-z", bytes)
        val out = File(dir, "out.bin")
        assertEquals("fp-z", disk.copyTo("k", out))
        assertArrayEquals(bytes, out.readBytes())
        assertEquals("fp-z", disk.fingerprintOf("k"))
        assertNull(disk.copyTo("missing", File(dir, "o2.bin")))
        val small = ChatImageDisk(File(dir, "small"), maxBytes = 1_000_000)
        small.put("k", "fp", pattern(500))
        val limited = ChatImageDisk(File(dir, "small"), maxBytes = 100)
        assertNull(limited.get("k"))
    }

    @Test
    fun clearRemovesEverything() {
        val disk = ChatImageDisk(dir)
        disk.put("k", "fp", pattern(10))
        disk.clear()
        assertNull(disk.get("k"))
    }
}

class SingleFlightTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun concurrentCallersShareOneRun() = runBlocking {
        val flight = SingleFlight<String, Int>(scope)
        val runs = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val a = async(Dispatchers.Default) { flight.run("k") { runs.incrementAndGet(); gate.await(); 42 } }
        val b = async(Dispatchers.Default) { flight.run("k") { runs.incrementAndGet(); gate.await(); 42 } }
        withTimeout(5_000) { while (runs.get() == 0) delay(10) }
        delay(150)
        gate.complete(Unit)
        assertEquals(42, a.await())
        assertEquals(42, b.await())
        assertEquals(1, runs.get())
        withTimeout(5_000) { while (flight.activeCount != 0) delay(10) }
    }

    @Test
    fun differentKeysRunIndependentlyAndResultsAreNotCached() = runBlocking {
        val flight = SingleFlight<String, Int>(scope)
        val runs = AtomicInteger()
        assertEquals(1, flight.run("a") { runs.incrementAndGet() })
        assertEquals(2, flight.run("a") { runs.incrementAndGet() })
        assertEquals(3, flight.run("b") { runs.incrementAndGet() })
    }

    @Test
    fun lastWaiterCancellingStopsTheWork() = runBlocking {
        val flight = SingleFlight<String, Int>(scope)
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val caller = async(Dispatchers.Default) {
            flight.run("k") {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }
        }
        withTimeout(5_000) { started.await() }
        caller.cancel()
        withTimeout(5_000) { stopped.await() }
        withTimeout(5_000) { while (flight.activeCount != 0) delay(10) }
    }

    @Test
    fun workSurvivesWhileAnotherWaiterRemains() = runBlocking {
        val flight = SingleFlight<String, Int>(scope)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val first = async(Dispatchers.Default) { flight.run("k") { started.complete(Unit); gate.await(); 7 } }
        withTimeout(5_000) { started.await() }
        val second = async(Dispatchers.Default) { flight.run("k") { -1 } }
        delay(150)
        first.cancel()
        delay(100)
        gate.complete(Unit)
        assertEquals(7, second.await())
    }

    @Test
    fun failuresPropagateAndClearTheFlight() = runBlocking {
        val flight = SingleFlight<String, Int>(scope)
        try {
            flight.run("k") { throw ChatImageException(ChatImageErrorKind.Network, "boom") }
            fail("expected failure")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Network, e.kind)
        }
        assertEquals(5, flight.run("k") { 5 })
    }
}
