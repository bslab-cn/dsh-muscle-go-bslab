package com.bslab.dshmuscle.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class WorkspaceDownloadTest {

    private fun patternBytes(size: Int): ByteArray =
        ByteArray(size) { i -> ((i * 31 + 17) and 0xFF).toByte() }

    private fun tempDir(prefix: String): File =
        kotlin.io.path.createTempDirectory(prefix).toFile()

    @Test
    fun knownLengthConcurrentShortReadsOutOfOrderReassembleExactBytes() = runBlocking {
        val dir = tempDir("dl-ok-")
        val tmp = File(dir, "file.part")
        val dest = File(dir, "file.bin")
        try {
            val expected = patternBytes(100)
            val first = WorkspaceBytesChunk(expected.copyOfRange(0, 12), eof = false, totalBytes = 100L)
            val active = AtomicInteger(0)
            val maxActive = AtomicInteger(0)

            val result = WorkspaceDownloadEngine.downloadToFile(
                firstChunk = first,
                tempFile = tmp,
                chunkSize = 16,
                maxConcurrency = 4,
                retryDelayMs = { 0L },
                readChunk = { offset, length ->
                    val cur = active.incrementAndGet()
                    maxActive.updateAndGet { prev -> maxOf(prev, cur) }
                    try {
                        // Reverse delays so later chunks complete before earlier ones.
                        delay(((100L - offset) / 10L).coerceAtLeast(1L))
                        // Intentionally return short slices (at most 5 bytes per read).
                        val sliceLen = minOf(5, length, (expected.size - offset.toInt()))
                        val end = offset.toInt() + sliceLen
                        WorkspaceBytesChunk(
                            bytes = expected.copyOfRange(offset.toInt(), end),
                            eof = end == expected.size,
                            totalBytes = expected.size.toLong(),
                        )
                    } finally {
                        active.decrementAndGet()
                    }
                },
            )

            assertEquals(100L, result.totalBytes)
            assertTrue("concurrency must not exceed 4", maxActive.get() <= 4)
            WorkspaceDownloadEngine.commitTempFileAtomically(tmp, dest)
            assertFalse(tmp.exists())
            assertArrayEquals(expected, dest.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun emptyChunkRetriesThenSucceedsOrFailsPreservingOldFile() = runBlocking {
        val dir = tempDir("dl-empty-")
        val tmp = File(dir, "report.part")
        val dest = File(dir, "report.pdf")
        try {
            val oldContent = "old-good-file".toByteArray()
            dest.writeBytes(oldContent)
            val expected = patternBytes(40)
            val first = WorkspaceBytesChunk(expected.copyOfRange(0, 10), eof = false, totalBytes = 40L)
            val attempts = ConcurrentHashMap<Long, AtomicInteger>()

            // Transient empty chunk at offset 10 recovers on retry 2.
            WorkspaceDownloadEngine.downloadToFile(
                firstChunk = first,
                tempFile = tmp,
                chunkSize = 15,
                maxRetriesPerOffset = 2,
                retryDelayMs = { 0L },
                readChunk = { offset, length ->
                    val n = attempts.computeIfAbsent(offset) { AtomicInteger(0) }.incrementAndGet()
                    if (offset == 10L && n == 1) {
                        WorkspaceBytesChunk(ByteArray(0), eof = false, totalBytes = 40L)
                    } else {
                        val end = minOf(expected.size, offset.toInt() + length)
                        WorkspaceBytesChunk(
                            expected.copyOfRange(offset.toInt(), end),
                            eof = end == expected.size,
                            totalBytes = 40L,
                        )
                    }
                },
            )
            assertArrayEquals(expected, tmp.readBytes())

            // Persistent empty chunk fails and leaves existing dest completely untouched.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = first,
                    tempFile = tmp,
                    chunkSize = 15,
                    maxRetriesPerOffset = 2,
                    retryDelayMs = { 0L },
                    readChunk = { _, _ ->
                        WorkspaceBytesChunk(ByteArray(0), eof = false, totalBytes = 40L)
                    },
                )
                fail("expected DownloadIntegrityException on persistent empty chunks")
            } catch (_: DownloadIntegrityException) {
                assertArrayEquals(oldContent, dest.readBytes())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun prematureEofAndOversizedChunkAndSizeOrVersionChangeFailStrictly() = runBlocking {
        val dir = tempDir("dl-invalid-")
        val tmp = File(dir, "x.part")
        try {
            val data = patternBytes(40)

            // Premature EOF on first chunk.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 10), eof = true, totalBytes = 40L),
                    tempFile = tmp,
                    readChunk = { _, _ -> error("unreachable") },
                )
                fail("expected premature EOF failure")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // Premature EOF on subsequent chunk with empty payload.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 10), eof = false, totalBytes = 40L),
                    tempFile = tmp,
                    chunkSize = 15,
                    retryDelayMs = { 0L },
                    readChunk = { _, _ -> WorkspaceBytesChunk(ByteArray(0), eof = true, totalBytes = 40L) },
                )
                fail("expected premature empty EOF failure")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // Premature EOF on partial subsequent chunk.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 10), eof = false, totalBytes = 40L),
                    tempFile = tmp,
                    chunkSize = 15,
                    retryDelayMs = { 0L },
                    readChunk = { offset, _ ->
                        WorkspaceBytesChunk(data.copyOfRange(offset.toInt(), offset.toInt() + 5), eof = true, totalBytes = 40L)
                    },
                )
                fail("expected premature partial EOF failure")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // Oversized chunk exceeding requested length.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 10), eof = false, totalBytes = 40L),
                    tempFile = tmp,
                    chunkSize = 10,
                    retryDelayMs = { 0L },
                    readChunk = { _, _ -> WorkspaceBytesChunk(ByteArray(15), eof = false, totalBytes = 40L) },
                )
                fail("expected oversized chunk failure")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // Source file total size changed mid-download.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 10), eof = false, totalBytes = 40L),
                    tempFile = tmp,
                    chunkSize = 15,
                    retryDelayMs = { 0L },
                    readChunk = { offset, length ->
                        val end = minOf(data.size, offset.toInt() + length)
                        WorkspaceBytesChunk(data.copyOfRange(offset.toInt(), end), eof = false, totalBytes = 41L)
                    },
                )
                fail("expected size change failure")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // Source file version changed mid-download.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 10), eof = false, totalBytes = 40L, version = "etag:v1"),
                    tempFile = tmp,
                    chunkSize = 15,
                    retryDelayMs = { 0L },
                    readChunk = { offset, length ->
                        val end = minOf(data.size, offset.toInt() + length)
                        WorkspaceBytesChunk(
                            data.copyOfRange(offset.toInt(), end),
                            eof = end == data.size,
                            totalBytes = 40L,
                            version = "etag:v2",
                        )
                    },
                )
                fail("expected version change failure")
            } catch (_: DownloadIntegrityException) {
                // ok
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unknownLengthRequiresExplicitEofAndRejectsTotalFlip() = runBlocking {
        val dir = tempDir("dl-unknown-")
        val tmp = File(dir, "u.part")
        try {
            val expected = patternBytes(30)
            val first = WorkspaceBytesChunk(expected.copyOfRange(0, 10), eof = false, totalBytes = null)
            val emptyOnce = AtomicInteger(0)

            val res = WorkspaceDownloadEngine.downloadToFile(
                firstChunk = first,
                tempFile = tmp,
                chunkSize = 12,
                maxRetriesPerOffset = 2,
                retryDelayMs = { 0L },
                readChunk = { offset, length ->
                    if (offset == 10L && emptyOnce.getAndIncrement() == 0) {
                        WorkspaceBytesChunk(ByteArray(0), eof = false, totalBytes = null)
                    } else {
                        val end = minOf(expected.size, offset.toInt() + length)
                        WorkspaceBytesChunk(expected.copyOfRange(offset.toInt(), end), eof = end == expected.size, totalBytes = null)
                    }
                },
            )
            assertEquals(30L, res.totalBytes)
            assertArrayEquals(expected, tmp.readBytes())

            // Unknown total switching to non-null total must fail.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = first,
                    tempFile = tmp,
                    chunkSize = 12,
                    retryDelayMs = { 0L },
                    readChunk = { _, _ -> WorkspaceBytesChunk(expected.copyOfRange(10, 20), eof = false, totalBytes = 30L) },
                )
                fail("expected total-flip failure")
            } catch (_: DownloadIntegrityException) {
                // ok
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun legitimateZeroByteFilesSucceedAndInvalidZeroLengthFails() = runBlocking {
        val dir = tempDir("dl-zero-")
        val tmp = File(dir, "z.part")
        try {
            val r1 = WorkspaceDownloadEngine.downloadToFile(
                firstChunk = WorkspaceBytesChunk(ByteArray(0), eof = true, totalBytes = 0L),
                tempFile = tmp,
                readChunk = { _, _ -> error("unreachable") },
            )
            assertEquals(0L, r1.totalBytes)
            assertEquals(0L, tmp.length())

            val r2 = WorkspaceDownloadEngine.downloadToFile(
                firstChunk = WorkspaceBytesChunk(ByteArray(0), eof = true, totalBytes = null),
                tempFile = tmp,
                readChunk = { _, _ -> error("unreachable") },
            )
            assertEquals(0L, r2.totalBytes)
            assertEquals(0L, tmp.length())

            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(byteArrayOf(1), eof = true, totalBytes = 0L),
                    tempFile = tmp,
                    readChunk = { _, _ -> error("unreachable") },
                )
                fail("expected zero-length mismatch failure")
            } catch (_: DownloadIntegrityException) {
                // ok
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun transientNetworkErrorRetriesOnlyFailedOffsetAndCancellationPropagates() = runBlocking {
        val dir = tempDir("dl-retry-")
        val tmp = File(dir, "r.part")
        try {
            val expected = patternBytes(50)
            val hits = ConcurrentHashMap<Long, AtomicInteger>()

            val res = WorkspaceDownloadEngine.downloadToFile(
                firstChunk = WorkspaceBytesChunk(expected.copyOfRange(0, 10), eof = false, totalBytes = 50L),
                tempFile = tmp,
                chunkSize = 20,
                maxRetriesPerOffset = 2,
                retryDelayMs = { 0L },
                readChunk = { offset, length ->
                    val count = hits.computeIfAbsent(offset) { AtomicInteger(0) }.incrementAndGet()
                    if (offset == 30L && count == 1) {
                        throw IOException("connection reset")
                    }
                    val end = minOf(expected.size, offset.toInt() + length)
                    WorkspaceBytesChunk(expected.copyOfRange(offset.toInt(), end), eof = end == expected.size, totalBytes = 50L)
                },
            )
            assertEquals(50L, res.totalBytes)
            assertEquals(1, hits[10L]?.get())
            assertEquals(2, hits[30L]?.get())
            assertArrayEquals(expected, tmp.readBytes())

            // Cancellation must propagate immediately without retrying.
            val cancelHits = AtomicInteger(0)
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(expected.copyOfRange(0, 10), eof = false, totalBytes = 50L),
                    tempFile = tmp,
                    chunkSize = 20,
                    maxRetriesPerOffset = 3,
                    retryDelayMs = { 0L },
                    readChunk = { _, _ ->
                        cancelHits.incrementAndGet()
                        throw CancellationException("user cancelled")
                    },
                )
                fail("expected CancellationException")
            } catch (_: CancellationException) {
                assertTrue(cancelHits.get() <= 2) // at most one per concurrent worker
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun lanTicketAndResponseValidationRejectMismatchAndPartialResponses() {
        val zeroTicket = LanTicket.parse("""{"ok":true,"size":0,"urls":["http://192.168.1.10:8080/a"]}""")
        assertNotNull(zeroTicket)
        assertEquals(0L, zeroTicket!!.expectedSize)

        assertNull(LanTicket.parse("""{"ok":true,"size":-1,"urls":["http://192.168.1.10:8080/a"]}"""))
        assertNull(LanTicket.parse("""{"ok":true,"size":"bad","urls":["http://192.168.1.10:8080/a"]}"""))
        assertNull(LanTicket.parse("""{"ok":false,"size":10,"urls":["http://192.168.1.10:8080/a"]}"""))

        assertFalse(LanDownloadValidator.validateResponse(206, 100L, 50L, null).accepted)
        assertFalse(LanDownloadValidator.validateResponse(200, 100L, 100L, "gzip").accepted)
        assertFalse(LanDownloadValidator.validateResponse(200, 100L, 99L, null).accepted)
        assertFalse(LanDownloadValidator.validateResponse(200, -1L, null, null).accepted)

        val ok = LanDownloadValidator.validateResponse(200, 100L, 100L, "identity")
        assertTrue(ok.accepted)
        assertEquals(100L, ok.expectedLength)
        assertTrue(LanDownloadValidator.verifyReceivedLength(100L, ok.expectedLength))
        assertFalse(LanDownloadValidator.verifyReceivedLength(99L, ok.expectedLength))
        assertFalse(LanDownloadValidator.verifyReceivedLength(101L, ok.expectedLength))
        assertTrue(LanDownloadValidator.verifyReceivedLength(0L, 0L))
    }

    @Test
    fun workspaceBytesChunkStrictParsingAndIsolationPaths() {
        val b64 = Base64.getEncoder().encodeToString("abc".toByteArray())
        val valid = WorkspaceBytesChunk.parseWithDecoder(
            JSONObject().put("data", b64).put("bytes", 3L).put("eof", true).put("etag", "v1"),
        ) { Base64.getDecoder().decode(it) }
        assertArrayEquals("abc".toByteArray(), valid.bytes)
        assertEquals(3L, valid.totalBytes)
        assertTrue(valid.eof)
        assertEquals("etag:v1", valid.version)

        val zero = WorkspaceBytesChunk.parseWithDecoder(
            JSONObject().put("data", "").put("bytes", 0L).put("eof", true),
        ) { Base64.getDecoder().decode(it) }
        assertEquals(0, zero.bytes.size)
        assertEquals(0L, zero.totalBytes)
        assertNull(zero.version)

        // Missing data / negative bytes / invalid array byte must throw.
        listOf(
            JSONObject().put("bytes", 0L).put("eof", true),
            JSONObject().put("data", "").put("bytes", -5L).put("eof", true),
            JSONObject().put("data", "").put("bytes", "oops").put("eof", true),
            JSONObject().put("data", JSONArray().put(300)).put("bytes", 1L).put("eof", true),
        ).forEach { bad ->
            try {
                WorkspaceBytesChunk.parseWithDecoder(bad) { Base64.getDecoder().decode(it) }
                fail("expected DownloadIntegrityException for $bad")
            } catch (_: DownloadIntegrityException) {
                // ok
            }
        }

        // Same filename on different hosts or paths must never collide.
        val k1 = WorkspaceDownloadPaths.isolationKey("host-a", "s1", "/proj/report.pdf")
        val k2 = WorkspaceDownloadPaths.isolationKey("host-b", "s1", "/proj/report.pdf")
        val k3 = WorkspaceDownloadPaths.isolationKey("host-a", "s1", "/other/report.pdf")
        val k4 = WorkspaceDownloadPaths.isolationKey("host-a", "s1", "docs/report.pdf")
        val k5 = WorkspaceDownloadPaths.isolationKey("host-a", "s2", "docs/report.pdf")
        assertEquals(5, setOf(k1, k2, k3, k4, k5).size)
        assertEquals(k1, WorkspaceDownloadPaths.isolationKey("host-a", "s2", "/proj/report.pdf"))

        assertEquals("download.bin", WorkspaceDownloadPaths.sanitizeFileName(".."))
        assertEquals("a_b.pdf", WorkspaceDownloadPaths.sanitizeFileName("/tmp/dir/a:b.pdf"))
    }

    @Test
    fun offsetMismatchFirstChunkOverLimitTotalLossAndVersionPresenceChangesFailStrictly() = runBlocking {
        val dir = tempDir("dl-strict-")
        val tmp = File(dir, "s.part")
        try {
            val data = patternBytes(40)

            // Parse optional offset field strictly.
            val b64 = Base64.getEncoder().encodeToString("ab".toByteArray())
            val withOffset = WorkspaceBytesChunk.parseWithDecoder(
                JSONObject().put("data", b64).put("bytes", 10L).put("offset", 4L).put("eof", false),
            ) { Base64.getDecoder().decode(it) }
            assertEquals(4L, withOffset.offset)
            try {
                WorkspaceBytesChunk.parseWithDecoder(
                    JSONObject().put("data", b64).put("bytes", 10L).put("offset", -1L).put("eof", false),
                ) { Base64.getDecoder().decode(it) }
                fail("expected negative offset rejection")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // First chunk with non-zero offset rejected.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 10), eof = false, totalBytes = 40L, offset = 2L),
                    tempFile = tmp,
                    chunkSize = 15,
                    readChunk = { _, _ -> error("unreachable") },
                )
                fail("expected first chunk offset mismatch")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // Known-length first chunk exceeding requested chunkSize rejected.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 20), eof = false, totalBytes = 40L),
                    tempFile = tmp,
                    chunkSize = 15,
                    readChunk = { _, _ -> error("unreachable") },
                )
                fail("expected first chunk over request limit")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // Exact same byte count but wrong offset rejected.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 10), eof = false, totalBytes = 40L, offset = 0L),
                    tempFile = tmp,
                    chunkSize = 15,
                    readChunk = { offset, length ->
                        val end = minOf(data.size, offset.toInt() + length)
                        WorkspaceBytesChunk(
                            bytes = data.copyOfRange(offset.toInt(), end),
                            eof = end == data.size,
                            totalBytes = 40L,
                            offset = offset + 1L,
                        )
                    },
                )
                fail("expected wrong offset rejection")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // Known totalBytes disappearing mid-download rejected.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 10), eof = false, totalBytes = 40L),
                    tempFile = tmp,
                    chunkSize = 15,
                    readChunk = { offset, length ->
                        val end = minOf(data.size, offset.toInt() + length)
                        WorkspaceBytesChunk(data.copyOfRange(offset.toInt(), end), eof = end == data.size, totalBytes = null)
                    },
                )
                fail("expected total loss rejection")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // Version disappearing (present -> null) rejected.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 10), eof = false, totalBytes = 40L, version = "mtime:1:40"),
                    tempFile = tmp,
                    chunkSize = 15,
                    readChunk = { offset, length ->
                        val end = minOf(data.size, offset.toInt() + length)
                        WorkspaceBytesChunk(data.copyOfRange(offset.toInt(), end), eof = end == data.size, totalBytes = 40L, version = null)
                    },
                )
                fail("expected version disappearance rejection")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // Version appearing (null -> present) rejected.
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = WorkspaceBytesChunk(data.copyOfRange(0, 10), eof = false, totalBytes = 40L, version = null),
                    tempFile = tmp,
                    chunkSize = 15,
                    readChunk = { offset, length ->
                        val end = minOf(data.size, offset.toInt() + length)
                        WorkspaceBytesChunk(data.copyOfRange(offset.toInt(), end), eof = end == data.size, totalBytes = 40L, version = "mtime:1:40")
                    },
                )
                fail("expected version appearance rejection")
            } catch (_: DownloadIntegrityException) {
                // ok
            }

            // LAN response with neither ticket size nor Content-Length rejected.
            assertFalse(LanDownloadValidator.validateResponse(200, null, null, null).accepted)
            // Redirect status rejected.
            assertFalse(LanDownloadValidator.validateResponse(302, 10L, 10L, null).accepted)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `lan ticket detailed parser and download route formatter surface relay fallback reasons clearly`() {
        val ok = LanTicket.parseDetailed("""{"ok":true,"urls":["http://192.168.1.10:50123/file?token=abc"],"size":1024}""")
        assertTrue(ok is LanTicketParseResult.Ok)
        assertEquals(1024L, (ok as LanTicketParseResult.Ok).ticket.expectedSize)

        val errJson = LanTicket.parseDetailed("""{"ok":false,"error":"仅支持绝对路径文件"}""")
        assertTrue(errJson is LanTicketParseResult.Rejected)
        assertEquals("仅支持绝对路径文件", (errJson as LanTicketParseResult.Rejected).reason)

        val unknownCmd = LanTicket.parseDetailed("unknown command: dsh-host")
        assertTrue(unknownCmd is LanTicketParseResult.Rejected)
        assertEquals("未检测到电脑端直连插件", (unknownCmd as LanTicketParseResult.Rejected).reason)

        assertEquals(
            "未检测到电脑端直连插件",
            DownloadRouteFormatter.classifyTicketError(IllegalStateException("unknown command /dsh-host")),
        )
        assertEquals(
            "局域网取票超时",
            DownloadRouteFormatter.classifyTicketError(IllegalStateException("RPC timeout")),
        )

        val probingLine = DownloadRouteFormatter.formatStatsLine(
            route = DownloadRoute.Probing,
            fallbackReason = null,
            lanDirect = false,
            reusedBytes = 0L,
            received = 0L,
            total = null,
            bytesPerSec = 0L,
        )
        assertEquals("正在探测局域网直连…", probingLine)

        val lanHttpLine = DownloadRouteFormatter.formatStatsLine(
            route = DownloadRoute.LanHttp,
            fallbackReason = null,
            lanDirect = true,
            reusedBytes = 0L,
            received = 1024L * 1024L,
            total = 2L * 1024L * 1024L,
            bytesPerSec = 20L * 1024L * 1024L,
        )
        assertTrue(lanHttpLine.startsWith("⚡ 局域网直连 · "))

        val lanRpcLine = DownloadRouteFormatter.formatStatsLine(
            route = DownloadRoute.LanRpc,
            fallbackReason = null,
            lanDirect = true,
            reusedBytes = 0L,
            received = 512L * 1024L,
            total = 1024L * 1024L,
            bytesPerSec = 8L * 1024L * 1024L,
        )
        assertTrue(lanRpcLine.startsWith("⚡ 局域网通道 · "))

        val relayLine = DownloadRouteFormatter.formatStatsLine(
            route = DownloadRoute.Relay,
            fallbackReason = "未检测到电脑端直连插件",
            lanDirect = false,
            reusedBytes = 0L,
            received = 1024L * 1024L,
            total = 10L * 1024L * 1024L,
            bytesPerSec = 573L * 1024L,
        )
        assertTrue(relayLine.startsWith("☁ 公网中继（未检测到电脑端直连插件） · "))

        // App updater downloads (route == null, lanDirect == false) keep a clean stats line without relay labels.
        val updaterLine = DownloadRouteFormatter.formatStatsLine(
            route = null,
            fallbackReason = null,
            lanDirect = false,
            reusedBytes = 0L,
            received = 1024L * 1024L,
            total = 6L * 1024L * 1024L,
            bytesPerSec = 2L * 1024L * 1024L,
        )
        assertFalse(updaterLine.contains("公网中继"))
        assertFalse(updaterLine.contains("局域网"))
    }
}
