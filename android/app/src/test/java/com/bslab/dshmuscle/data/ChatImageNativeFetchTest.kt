package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.PocketFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test
    fun revalidateFallsBackToNativeOnProbeDeniedAndPreservesCacheOnNetworkErrors() = runBlocking {
        val data = sampleBytes(512)
        val fresh = sampleBytes(768)
        val knownFp = ChatImageFetcher.nativeFingerprint(100L, data.size.toLong(), data)

        // Probe Denied with native channel available falls through to native fetch instead of throwing Denied.
        val afterProbeDenied = ChatImageFetcher.revalidateOrFetch(
            knownFp = knownFp,
            chunkSize = 256,
            tempDir = tempDir,
            downloadNative = { tmp ->
                tmp.writeBytes(fresh)
                NativeChatImageMeta(totalBytes = fresh.size.toLong(), mtimeMs = 200L)
            },
            readChunk = { _, _ -> throw ChatImageException(ChatImageErrorKind.Denied, "outside root") },
        )
        assertTrue(afterProbeDenied is ChatImageFetcher.RevalidateResult.Fresh)
        assertArrayEquals(fresh, (afterProbeDenied as ChatImageFetcher.RevalidateResult.Fresh).image.bytes)

        // Probe Denied without native channel still throws Denied so stale cache is evicted.
        try {
            ChatImageFetcher.revalidateOrFetch(
                knownFp = knownFp,
                chunkSize = 256,
                tempDir = tempDir,
                downloadNative = null,
                readChunk = { _, _ -> throw ChatImageException(ChatImageErrorKind.Denied, "missing") },
            )
            fail("expected Denied without native channel")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Denied, e.kind)
        }

        // Probe Denied where native returns null and RPC fallback also throws Denied still throws Denied.
        try {
            ChatImageFetcher.revalidateOrFetch(
                knownFp = knownFp,
                chunkSize = 256,
                tempDir = tempDir,
                downloadNative = { null },
                readChunk = { _, _ -> throw ChatImageException(ChatImageErrorKind.Denied, "deleted") },
            )
            fail("expected Denied when both native and RPC deny")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Denied, e.kind)
        }

        // Probe Network error keeps existing cache.
        val afterProbeNet = ChatImageFetcher.revalidateOrFetch(
            knownFp = knownFp,
            chunkSize = 256,
            tempDir = tempDir,
            downloadNative = { throw AssertionError("should not call native on probe network error") },
            readChunk = { _, _ -> throw ChatImageException(ChatImageErrorKind.Network, "offline") },
        )
        assertTrue(afterProbeNet is ChatImageFetcher.RevalidateResult.UseCache)
        assertNotNull((afterProbeNet as ChatImageFetcher.RevalidateResult.UseCache).networkError)

        // Probe mismatch + fetch Network error keeps existing cache.
        val probeCalls = AtomicInteger(0)
        val afterFetchNet = ChatImageFetcher.revalidateOrFetch(
            knownFp = knownFp,
            chunkSize = 256,
            tempDir = tempDir,
            downloadNative = { throw PocketFailure("DISCONNECTED", "link dropped") },
            readChunk = { off, len ->
                if (probeCalls.incrementAndGet() == 1) {
                    WorkspaceBytesChunk(
                        bytes = fresh.copyOfRange(0, minOf(len, fresh.size)),
                        eof = fresh.size <= len,
                        totalBytes = fresh.size.toLong(),
                        version = "v2",
                        offset = off,
                    )
                } else {
                    throw ChatImageException(ChatImageErrorKind.Network, "link dropped")
                }
            },
        )
        assertTrue(afterFetchNet is ChatImageFetcher.RevalidateResult.UseCache)
        assertNotNull((afterFetchNet as ChatImageFetcher.RevalidateResult.UseCache).networkError)

        // Probe match reuses cache without networkError or fetch.
        val matched = ChatImageFetcher.revalidateOrFetch(
            knownFp = knownFp,
            chunkSize = 256,
            tempDir = tempDir,
            downloadNative = { throw AssertionError("should not download when fingerprint matches") },
            readChunk = chunkReader(data, version = "rpc-v1", calls = AtomicInteger(0)),
        )
        assertTrue(matched is ChatImageFetcher.RevalidateResult.UseCache)
        assertNull((matched as ChatImageFetcher.RevalidateResult.UseCache).networkError)

        // No cache + fetch Network error surfaces Network so tile can auto-retry on reconnect.
        try {
            ChatImageFetcher.revalidateOrFetch(
                knownFp = null,
                chunkSize = 256,
                tempDir = tempDir,
                downloadNative = null,
                readChunk = { _, _ -> throw ChatImageException(ChatImageErrorKind.Network, "offline") },
            )
            fail("expected Network without cache")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Network, e.kind)
        }

        // Probe mismatch + fetch Denied still throws Denied so deleted file is evicted.
        try {
            ChatImageFetcher.revalidateOrFetch(
                knownFp = knownFp,
                chunkSize = 256,
                tempDir = tempDir,
                downloadNative = { null },
                readChunk = { off, len ->
                    if (off == 0L && len == ChatImageFetcher.PROBE_BYTES) {
                        WorkspaceBytesChunk(
                            bytes = fresh.copyOfRange(0, minOf(len, fresh.size)),
                            eof = fresh.size <= len,
                            totalBytes = fresh.size.toLong(),
                            version = "v2",
                            offset = off,
                        )
                    } else {
                        throw ChatImageException(ChatImageErrorKind.Denied, "gone")
                    }
                },
            )
            fail("expected Denied from fetch")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Denied, e.kind)
        }
    }

    @Test
    fun normalizeNativeAbsolutePathPreservesPercentAndHash() {
        assertEquals(
            "/Users/a/100%完成.png",
            ChatImageFetcher.normalizeNativeAbsolutePath("/Users/a/100%完成.png"),
        )
        assertEquals(
            "/tmp/race/图#1.png",
            ChatImageFetcher.normalizeNativeAbsolutePath("/tmp/race/图#1.png"),
        )
        assertEquals(
            "/Users/a/space file (1).png",
            ChatImageFetcher.normalizeNativeAbsolutePath("  /Users/a/space file (1).png  "),
        )
        assertEquals(
            "/Users/a/100%25%231.png",
            ChatImageFetcher.normalizeNativeAbsolutePath("file:///Users/a/100%25%231.png"),
        )
        assertEquals(
            "/tmp/图#1.png",
            ChatImageFetcher.normalizeNativeAbsolutePath("file://localhost/tmp/图#1.png"),
        )
        assertEquals(
            "C:/Users/a/图#1.png",
            ChatImageFetcher.normalizeNativeAbsolutePath("file:///C:/Users/a/图#1.png"),
        )
        assertEquals(
            "C:\\Users\\a\\100%完成.png",
            ChatImageFetcher.normalizeNativeAbsolutePath("C:\\Users\\a\\100%完成.png"),
        )
        assertEquals(
            "\\\\server\\share\\pic#1.png",
            ChatImageFetcher.normalizeNativeAbsolutePath("\\\\server\\share\\pic#1.png"),
        )
        assertNull(ChatImageFetcher.normalizeNativeAbsolutePath("relative/pic.png"))
        assertNull(ChatImageFetcher.normalizeNativeAbsolutePath("./pic.png"))
        assertNull(ChatImageFetcher.normalizeNativeAbsolutePath("   "))
        assertNull(ChatImageFetcher.normalizeNativeAbsolutePath("file://C:/a.png"))
    }

    @Test
    fun classifyRpcFailureMapsPermanentDenialsAndRetryableNetworkErrors() {
        val deniedCodes = listOf(
            "PERMISSION_DENIED",
            "NOT_FOUND",
            "notfound",
            "OUTSIDE_ROOT",
            "OUTSIDE-ROOT",
            "FORBIDDEN",
            "SENSITIVE_PATH_DENIED",
            "INVALID_PATH",
            "NOT_A_FILE",
            "ENOENT",
            "EACCES",
            "EPERM",
        )
        for (code in deniedCodes) {
            assertEquals(
                "expected Denied for code=$code",
                ChatImageErrorKind.Denied,
                ChatImageFetcher.classifyRpcFailure(code, "some error"),
            )
        }

        val deniedMessages = listOf(
            "path is outside-root directory",
            "Cannot read outside the workspace",
            "resolves outside allowed_roots",
            "No such file or directory",
            "Permission denied while opening image",
        )
        for (msg in deniedMessages) {
            assertEquals(
                "expected Denied for RPC_ERROR msg=$msg",
                ChatImageErrorKind.Denied,
                ChatImageFetcher.classifyRpcFailure("RPC_ERROR", msg),
            )
            assertEquals(
                "expected Denied for empty code msg=$msg",
                ChatImageErrorKind.Denied,
                ChatImageFetcher.classifyRpcFailure("", msg),
            )
        }

        assertEquals(
            ChatImageErrorKind.Network,
            ChatImageFetcher.classifyRpcFailure("TIMEOUT", "request timed out"),
        )
        assertEquals(
            ChatImageErrorKind.Network,
            ChatImageFetcher.classifyRpcFailure("DISCONNECTED", "no such file in cache?"),
        )
        assertEquals(
            ChatImageErrorKind.Network,
            ChatImageFetcher.classifyRpcFailure("RPC_ERROR", "connection reset by peer"),
        )
    }
}
