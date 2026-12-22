package com.bslab.dshmuscle.data

import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class WorkspaceResumeTest {

    private fun patternBytes(size: Int, seed: Int = 17): ByteArray =
        ByteArray(size) { i -> ((i * 31 + seed) and 0xFF).toByte() }

    private fun tempDir(prefix: String): File =
        kotlin.io.path.createTempDirectory(prefix).toFile()

    @Test
    fun interruptThenRecreateStoreReusesCompletedSegmentsAndFetchesOnlyMissing() = runBlocking {
        val cacheRoot = tempDir("resume-root-")
        val dlDir = tempDir("resume-dl-")
        try {
            val expected = patternBytes(100)
            val first = WorkspaceBytesChunk(expected.copyOfRange(0, 10), eof = false, totalBytes = 100L, version = "version:1:100")
            val input = WorkspaceResumeKeyInput("host-a", "s1", "/proj/big.bin", first.version, 100L, 30, first.bytes)

            // Attempt 1: succeed on segment [10..40) and [40..70), fail on segment [70..100).
            val store1 = WorkspaceResumeStore(cacheRoot)
            val session1 = store1.openSession(input)!!
            val tmp1 = File(dlDir, "a1.part")
            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = first,
                    tempFile = tmp1,
                    chunkSize = 30,
                    maxConcurrency = 1,
                    maxRetriesPerOffset = 0,
                    resumeSession = session1,
                    readChunk = { offset, length ->
                        if (offset >= 70L) throw IOException("simulated disconnect")
                        val end = minOf(expected.size, offset.toInt() + length)
                        // Split into short reads to prove complete segment buffering works.
                        val shortEnd = minOf(end, offset.toInt() + 12)
                        WorkspaceBytesChunk(
                            expected.copyOfRange(offset.toInt(), shortEnd),
                            eof = shortEnd == expected.size,
                            totalBytes = 100L,
                            version = first.version,
                            offset = offset,
                        )
                    },
                )
                fail("expected IOException on segment 70")
            } catch (_: IOException) {
                // Expected interruption.
            } finally {
                session1.close()
            }

            // Attempt 2: fresh store instance simulates process death/restart.
            val store2 = WorkspaceResumeStore(cacheRoot)
            val session2 = store2.openSession(input)!!
            val tmp2 = File(dlDir, "a2.part")
            val fetchedOffsets = ConcurrentHashMap.newKeySet<Long>()
            val reused = AtomicLong(0L)
            try {
                val res = WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = first,
                    tempFile = tmp2,
                    chunkSize = 30,
                    maxConcurrency = 2,
                    maxRetriesPerOffset = 0,
                    resumeSession = session2,
                    onReusedProgress = { delta -> reused.addAndGet(delta) },
                    readChunk = { offset, length ->
                        fetchedOffsets.add(offset)
                        val end = minOf(expected.size, offset.toInt() + length)
                        WorkspaceBytesChunk(
                            expected.copyOfRange(offset.toInt(), end),
                            eof = end == expected.size,
                            totalBytes = 100L,
                            version = first.version,
                            offset = offset,
                        )
                    },
                )
                assertEquals(100L, res.totalBytes)
                assertEquals(60L, reused.get()) // segments [10..40) and [40..70)
                assertTrue(fetchedOffsets.all { it >= 70L })
                assertArrayEquals(expected, tmp2.readBytes())

                // Re-verify first chunk before commit.
                session2.verifyFreshFirstChunk(first)
                session2.deleteCache()
                assertFalse(session2.dir.exists())
            } finally {
                session2.close()
            }
        } finally {
            cacheRoot.deleteRecursively()
            dlDir.deleteRecursively()
        }
    }

    @Test
    fun isolationAndWeakOrMissingVersionsAreEnforced() {
        val root = tempDir("resume-iso-")
        try {
            val first = patternBytes(16)
            val base = WorkspaceResumeKeyInput("host-a", "s1", "/docs/report.pdf", "version:100:500", 500L, 128, first)
            val diffHost = base.copy(hostId = "host-b")
            val diffSession = base.copy(activeSessionId = "s2")
            val diffPath = base.copy(path = "/other/report.pdf")
            val diffVersionSameSize = base.copy(fileVersion = "version:101:500")
            val diffFirst = base.copy(firstChunkBytes = patternBytes(16, seed = 99))

            val keys = listOf(base, diffHost, diffSession, diffPath, diffVersionSameSize, diffFirst)
                .map { WorkspaceResumeStore.computeIsolationKey(it) }
            assertEquals(6, keys.toSet().size)
            keys.forEach { key ->
                assertTrue(WorkspaceResumeStore.isSha256Hex(key))
                assertFalse(key.contains("host-a"))
                assertFalse(key.contains("report"))
            }

            val store = WorkspaceResumeStore(root)
            // Missing, mtime-only, malformed sha256, weak/malformed ETag, unknown prefix, bad bounds -> null.
            val rejectedVersions = listOf(
                null,
                "   ",
                "mtime:1:100",
                "mtimeMs:123456",
                "mtime_ms:123456",
                "sha256:bad",
                "sha256:${"a".repeat(63)}",
                "sha256:${"a".repeat(65)}",
                "sha256:${"g".repeat(64)}",
                "etag:W/\"abc\"",
                "etag:w/\"abc\"",
                "W/\"123\"",
                "etag:\"\"",
                "etag:\"   \"",
                "etag:\"unclosed",
                "version:   ",
                "revision:   ",
                "12345",
                "foo:bar",
            )
            rejectedVersions.forEach { ver ->
                assertNull("expected null for version=$ver", store.openSession(base.copy(fileVersion = ver)))
            }
            assertNull(store.openSession(base.copy(totalBytes = 16L)))
            assertNull(store.openSession(base.copy(hostId = "")))
            assertNull(store.openSession(base.copy(activeSessionId = "")))

            // Strong version formats open cleanly.
            val acceptedVersions = listOf(
                "version:100:500",
                "revision:r42",
                "etag:\"strong-1\"",
                "etag:strong-unquoted",
                "sha256:${"a".repeat(64)}",
            )
            acceptedVersions.forEach { ver ->
                val ok = store.openSession(base.copy(fileVersion = ver))
                assertNotNull("expected session for version=$ver", ok)
                ok!!.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun corruptCachedSegmentIsDeletedAndOnlyThatSegmentIsRefetched() = runBlocking {
        val root = tempDir("resume-corrupt-")
        val dlDir = tempDir("resume-corrupt-dl-")
        try {
            val expected = patternBytes(70)
            val first = WorkspaceBytesChunk(expected.copyOfRange(0, 10), eof = false, totalBytes = 70L, version = "etag:\"v1\"")
            val store = WorkspaceResumeStore(root)
            val input = WorkspaceResumeKeyInput("host-a", "s1", "/a.bin", first.version, 70L, 30, first.bytes)
            val session = store.openSession(input)!!
            try {
                // Seed two cached segments and corrupt the first one.
                session.saveSegment(10L, expected.copyOfRange(10, 40))
                session.saveSegment(40L, expected.copyOfRange(40, 70))
                File(session.dir, "seg-10-30.bin").writeBytes(ByteArray(30) { 0x00 })

                val fetched = AtomicInteger(0)
                val tmp = File(dlDir, "out.part")
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = first,
                    tempFile = tmp,
                    chunkSize = 30,
                    maxConcurrency = 1,
                    resumeSession = session,
                    readChunk = { offset, length ->
                        fetched.incrementAndGet()
                        assertEquals(10L, offset)
                        WorkspaceBytesChunk(
                            expected.copyOfRange(offset.toInt(), offset.toInt() + length),
                            eof = false,
                            totalBytes = 70L,
                            version = first.version,
                            offset = offset,
                        )
                    },
                )
                assertEquals(1, fetched.get())
                assertArrayEquals(expected, tmp.readBytes())
            } finally {
                session.close()
            }
        } finally {
            root.deleteRecursively()
            dlDir.deleteRecursively()
        }
    }

    @Test
    fun finalReverifyAndExplicitSha256CatchVersionChangesAndTampering() = runBlocking {
        val root = tempDir("resume-verify-")
        val dlDir = tempDir("resume-verify-dl-")
        try {
            val expected = patternBytes(60)
            val fullSha = WorkspaceResumeStore.sha256Hex(expected)
            val first = WorkspaceBytesChunk(expected.copyOfRange(0, 10), eof = false, totalBytes = 60L, version = "sha256:$fullSha")
            val store = WorkspaceResumeStore(root)
            val session = store.openSession(
                WorkspaceResumeKeyInput("host-a", "s1", "/z.bin", first.version, 60L, 25, first.bytes),
            )!!
            try {
                // Version change on final re-verify must reject.
                try {
                    session.verifyFreshFirstChunk(first.copy(version = "sha256:${"0".repeat(64)}"))
                    fail("expected version mismatch on final reverify")
                } catch (_: DownloadIntegrityException) {
                    // ok
                }

                // Same size, same version, changed first-chunk bytes must reject.
                try {
                    session.verifyFreshFirstChunk(first.copy(bytes = patternBytes(10, seed = 55)))
                    fail("expected content mismatch on final reverify")
                } catch (_: DownloadIntegrityException) {
                    // ok
                }

                // Incomplete first chunk falsely marked eof=true must reject.
                try {
                    session.verifyFreshFirstChunk(first.copy(eof = true))
                    fail("expected premature eof rejection on final reverify")
                } catch (_: DownloadIntegrityException) {
                    // ok
                }
                try {
                    session.verifyFreshFirstChunk(first.copy(bytes = expected.copyOfRange(0, 5), eof = true))
                    fail("expected short eof rejection on final reverify")
                } catch (_: DownloadIntegrityException) {
                    // ok
                }

                // Whole-file sha256 mismatch caught by downloadToFile.
                val tmp = File(dlDir, "bad.part")
                try {
                    WorkspaceDownloadEngine.downloadToFile(
                        firstChunk = first,
                        tempFile = tmp,
                        chunkSize = 25,
                        resumeSession = session,
                        readChunk = { offset, length ->
                            val end = minOf(expected.size, offset.toInt() + length)
                            val tampered = expected.copyOfRange(offset.toInt(), end)
                            if (offset == 10L) tampered[0] = (tampered[0].toInt() xor 0xFF).toByte()
                            WorkspaceBytesChunk(tampered, eof = end == expected.size, totalBytes = 60L, version = first.version, offset = offset)
                        },
                    )
                    fail("expected whole-file sha256 failure")
                } catch (_: DownloadIntegrityException) {
                    // ok
                }
            } finally {
                session.close()
            }
        } finally {
            root.deleteRecursively()
            dlDir.deleteRecursively()
        }
    }

    @Test
    fun pruneProtectsActiveTasksAndCacheErrorsDoNotThrow() {
        val root = tempDir("resume-prune-")
        try {
            val now = 10_000_000L
            val store = WorkspaceResumeStore(root, maxTotalBytes = 200L, maxAgeMs = 1_000L, maxEntries = 1)
            val s1 = store.openSession(
                WorkspaceResumeKeyInput("host-a", "s1", "/1.bin", "version:1", 100L, 40, patternBytes(10)),
                nowMs = now,
            )!!
            val oldInactive = File(root, "a".repeat(64)).apply {
                mkdirs()
                File(this, "seg-10-40.bin").writeBytes(ByteArray(40))
                setLastModified(now - 5_000L)
            }
            // Active s1 must survive even if its timestamp is artificially old.
            s1.saveSegment(10L, ByteArray(40))
            assertTrue(File(s1.dir, "seg-10-40.bin").isFile)
            s1.dir.setLastModified(now - 9_000L)

            store.prune(nowMs = now)
            assertFalse(oldInactive.exists())
            assertTrue(s1.dir.exists())

            s1.close()
            store.prune(nowMs = now)
            assertFalse(s1.dir.exists())

            // Cache root being a regular file must fail softly (return null, never throw).
            val notADir = File(root, "blocked-file").apply { writeText("x") }
            val brokenStore = WorkspaceResumeStore(notADir)
            assertNull(
                brokenStore.openSession(
                    WorkspaceResumeKeyInput("host-a", "s1", "/x.bin", "version:1", 100L, 40, patternBytes(10)),
                ),
            )
            assertNotEquals("", notADir.readText())

            // Child key directory being a regular file must also fail softly.
            val childRoot = tempDir("resume-child-file-")
            try {
                val input = WorkspaceResumeKeyInput("host-a", "s1", "/child.bin", "version:1", 100L, 40, patternBytes(10))
                val key = WorkspaceResumeStore.computeIsolationKey(input)
                val blockingChild = File(childRoot, key).apply { writeText("occupied") }
                val childStore = WorkspaceResumeStore(childRoot)
                assertNull(childStore.openSession(input))
                assertEquals("occupied", blockingChild.readText())
            } finally {
                childRoot.deleteRecursively()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun expiredSameKeyIsPurgedBeforeOpenInsteadOfRenewed() {
        val root = tempDir("resume-expire-reopen-")
        try {
            val now = 20_000_000L
            val store = WorkspaceResumeStore(root, maxAgeMs = 1_000L)
            val input = WorkspaceResumeKeyInput("host-a", "s1", "/stale.bin", "version:1", 100L, 30, patternBytes(10))
            val s1 = store.openSession(input, nowMs = now)!!
            val seg = patternBytes(30, seed = 7)
            s1.saveSegment(10L, seg)
            s1.close()

            s1.dir.setLastModified(now - 5_000L)

            val s2 = store.openSession(input, nowMs = now)!!
            try {
                assertTrue(s2.dir.exists())
                assertNull(s2.loadSegment(10L, 30))
            } finally {
                s2.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun activeWritesAndNewEntriesRespectCapacityAndDiskSpaceReserve() {
        val capRoot = tempDir("resume-cap-")
        val spaceRoot = tempDir("resume-space-")
        try {
            // Segment [10..39) is 29 data + 71 meta = 100 bytes exact.
            val capStore = WorkspaceResumeStore(
                capRoot,
                maxTotalBytes = 100L,
                maxAgeMs = 10_000L,
                maxEntries = 2,
                minFreeSpaceBytes = 0L,
            )
            val input1 = WorkspaceResumeKeyInput("host-a", "s1", "/full1.bin", "version:1", 100L, 29, patternBytes(10))
            val input2 = WorkspaceResumeKeyInput("host-a", "s1", "/full2.bin", "version:1", 100L, 29, patternBytes(10))
            val s1 = capStore.openSession(input1)!!
            try {
                val seg = patternBytes(29, seed = 3)
                s1.saveSegment(10L, seg)
                assertArrayEquals(seg, s1.loadSegment(10L, 29))

                // Cache is full at 100/100 bytes: neither extra segments nor new entries may be added.
                s1.saveSegment(39L, ByteArray(1) { 0x42 })
                assertNull(s1.loadSegment(39L, 1))
                assertNull(capStore.openSession(input2))
                val actualBytes = s1.dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
                assertTrue("expected <= 100 bytes on disk, got $actualBytes", actualBytes <= 100L)
            } finally {
                s1.close()
            }

            // Disk space reservation prevents opening/writing when usable space is insufficient.
            val fakeRoot = object : File(spaceRoot.path) {
                override fun getUsableSpace(): Long = 500L
            }
            val spaceStore = WorkspaceResumeStore(
                fakeRoot,
                maxTotalBytes = 10_000L,
                minFreeSpaceBytes = 400L,
            )
            val tooLarge = WorkspaceResumeKeyInput("host-a", "s1", "/big.bin", "version:1", 150L, 30, patternBytes(10))
            assertNull(spaceStore.openSession(tooLarge))

            val fitsOpen = WorkspaceResumeKeyInput("host-a", "s1", "/tight.bin", "version:1", 100L, 40, patternBytes(10))
            val sTight = spaceStore.openSession(fitsOpen)!!
            try {
                // Saving 40 data + 71 meta needs 100 + 111 + 400 = 611 > 500 -> skipped.
                sTight.saveSegment(10L, ByteArray(40))
                assertNull(sTight.loadSegment(10L, 40))
            } finally {
                sTight.close()
            }
        } finally {
            capRoot.deleteRecursively()
            spaceRoot.deleteRecursively()
        }
    }

    @Test
    fun concurrentAndCrossStoreSameKeyAreExclusiveAndClosedSessionCannotTouchNextTask() {
        val root = tempDir("resume-excl-")
        try {
            val store1 = WorkspaceResumeStore(root)
            val store2 = WorkspaceResumeStore(File(root, "."))
            val input = WorkspaceResumeKeyInput("host-a", "s1", "/shared.bin", "version:1", 120L, 30, patternBytes(10))

            // Cross-store and same-store duplicate open must return null while active.
            val first = store1.openSession(input)!!
            assertNull(store1.openSession(input))
            assertNull(store2.openSession(input))
            first.close()

            // Concurrent race across both stores: exactly one thread may acquire the key.
            val threadCount = 8
            val start = CountDownLatch(1)
            val done = CountDownLatch(threadCount)
            val winners = AtomicInteger(0)
            val winningSession = java.util.concurrent.atomic.AtomicReference<WorkspaceResumeSession?>(null)
            val threads = (0 until threadCount).map { idx ->
                Thread {
                    start.await()
                    val store = if (idx % 2 == 0) store1 else store2
                    val session = store.openSession(input)
                    if (session != null) {
                        winners.incrementAndGet()
                        winningSession.set(session)
                    }
                    done.countDown()
                }.apply { start() }
            }
            start.countDown()
            done.await()
            threads.forEach { it.join() }
            assertEquals(1, winners.get())
            val oldSession = winningSession.get()!!
            oldSession.saveSegment(10L, patternBytes(30, seed = 11))
            oldSession.close()

            // Next task acquires same key and writes fresh segments.
            val nextSession = store2.openSession(input)!!
            try {
                val seg1 = patternBytes(30, seed = 22)
                val seg2 = patternBytes(30, seed = 33)
                nextSession.saveSegment(10L, seg1)
                nextSession.saveSegment(40L, seg2)

                // Closed old session must not read, overwrite, add files, delete cache, or release lock.
                assertNull(oldSession.loadSegment(10L, 30))
                oldSession.saveSegment(10L, patternBytes(30, seed = 99))
                oldSession.saveSegment(70L, patternBytes(20, seed = 88))
                oldSession.deleteCache()
                oldSession.close()

                assertNull(store1.openSession(input))
                assertTrue(nextSession.dir.exists())
                assertArrayEquals(seg1, nextSession.loadSegment(10L, 30))
                assertArrayEquals(seg2, nextSession.loadSegment(40L, 30))
                assertNull(nextSession.loadSegment(70L, 20))
            } finally {
                nextSession.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
