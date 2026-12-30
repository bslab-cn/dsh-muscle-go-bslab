package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.PocketFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class ChatImageNativeFetchTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("chat-image-native").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun sampleBytes(size: Int) = ByteArray(size) { (it * 17 + 3).toByte() }

    private fun chunkReader(
        data: ByteArray,
        version: String? = "v1",
        calls: AtomicInteger,
    ): suspend (Long, Int) -> WorkspaceBytesChunk = { off, len ->
        calls.incrementAndGet()
        val start = minOf(off.toInt(), data.size)
        val end = minOf(data.size, start + len)
        WorkspaceBytesChunk(
            bytes = data.copyOfRange(start, end),
            eof = end >= data.size,
            totalBytes = data.size.toLong(),
            version = version,
            offset = off,
        )
    }

    @Test
    fun nativeSuccessSkipsReadChunkCleansTempFileAndMatchesProbeFingerprint() = runBlocking {
        val data = sampleBytes(12_345)
        val readCalls = AtomicInteger(0)
        val fetched = ChatImageFetcher.fetchWithNativeFallback(
            chunkSize = 4096,
            tempDir = tempDir,
            downloadNative = { tmp ->
                tmp.writeBytes(data)
                NativeChatImageMeta(totalBytes = data.size.toLong(), mtimeMs = 1_700_000_123L)
            },
            readChunk = chunkReader(data, version = "rpc-v1", calls = readCalls),
        )
        assertArrayEquals(data, fetched.bytes)
        assertEquals(0, readCalls.get())
        assertEquals(0, tempDir.listFiles()?.size ?: 0)

        val liveProbe = ChatImageFetcher.probe(chunkReader(data, version = "rpc-v1", calls = AtomicInteger(0)))
        assertTrue(ChatImageFetcher.fingerprintsMatch(fetched.fingerprint, liveProbe))
        assertTrue(ChatImageFetcher.fingerprintsMatch(liveProbe, fetched.fingerprint))

        // Different size or head must invalidate cached native entry.
        val otherProbe = ChatImageFetcher.probe(chunkReader(sampleBytes(12_346), version = "rpc-v1", calls = AtomicInteger(0)))
        assertFalse(ChatImageFetcher.fingerprintsMatch(fetched.fingerprint, otherProbe))

        // Non-native fingerprints still strictly compare version string.
        val rpcA = ChatImageFetcher.fingerprint("v1", 100L, data)
        val rpcB = ChatImageFetcher.fingerprint("v2", 100L, data)
        assertFalse(ChatImageFetcher.fingerprintsMatch(rpcA, rpcB))
    }

    @Test
    fun nativeFallbackOnNullAndFallbackCodes() = runBlocking {
        val data = sampleBytes(2048)
        val fallbackCases = listOf<suspend (File) -> NativeChatImageMeta?>(
            { null },
            { throw PocketFailure("PERMISSION_DENIED", "no perm") },
            { throw PocketFailure("NOT_FOUND", "missing") },
            { throw PocketFailure("BLOB_UNSUPPORTED", "old host") },
            { throw PocketFailure("TIMEOUT", "timed out") },
        )
        for (native in fallbackCases) {
            val readCalls = AtomicInteger(0)
            val fetched = ChatImageFetcher.fetchWithNativeFallback(
                chunkSize = 1024,
                tempDir = tempDir,
                downloadNative = native,
                readChunk = chunkReader(data, calls = readCalls),
            )
            assertArrayEquals(data, fetched.bytes)
            assertTrue("expected readChunk fallback to run", readCalls.get() > 0)
            assertEquals(0, tempDir.listFiles()?.size ?: 0)
        }
    }

    @Test
    fun nativeExceedingMaxBytesThrowsTooLargeWithoutFallback() = runBlocking {
        val readCalls = AtomicInteger(0)
        try {
            ChatImageFetcher.fetchWithNativeFallback(
                chunkSize = 1024,
                tempDir = tempDir,
                maxBytes = 100L,
                downloadNative = { tmp ->
                    tmp.writeBytes(sampleBytes(120))
                    NativeChatImageMeta(totalBytes = 120L, mtimeMs = 1L)
                },
                readChunk = chunkReader(sampleBytes(120), calls = readCalls),
            )
            fail("expected TooLarge")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.TooLarge, e.kind)
            assertFalse(e.retryable)
        }
        assertEquals(0, readCalls.get())
        assertEquals(0, tempDir.listFiles()?.size ?: 0)
    }

    @Test
    fun nativeEmptyFileThrowsCorruptWithoutFallback() = runBlocking {
        val readCalls = AtomicInteger(0)
        try {
            ChatImageFetcher.fetchWithNativeFallback(
                chunkSize = 1024,
                tempDir = tempDir,
                downloadNative = { tmp ->
                    tmp.writeBytes(ByteArray(0))
                    NativeChatImageMeta(totalBytes = 0L, mtimeMs = 1L)
                },
                readChunk = chunkReader(sampleBytes(10), calls = readCalls),
            )
            fail("expected Corrupt")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Corrupt, e.kind)
        }
        assertEquals(0, readCalls.get())
        assertEquals(0, tempDir.listFiles()?.size ?: 0)
    }

    @Test
    fun nativeCancellationIsNotSwallowed() = runBlocking {
        val readCalls = AtomicInteger(0)
        try {
            ChatImageFetcher.fetchWithNativeFallback(
                chunkSize = 1024,
                tempDir = tempDir,
                downloadNative = { throw CancellationException("cancelled") },
                readChunk = chunkReader(sampleBytes(10), calls = readCalls),
            )
            fail("expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals(0, readCalls.get())
        assertEquals(0, tempDir.listFiles()?.size ?: 0)
    }
}
