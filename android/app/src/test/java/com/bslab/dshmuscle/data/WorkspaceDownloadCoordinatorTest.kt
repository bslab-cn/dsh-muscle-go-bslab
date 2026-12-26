package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.FileDownload
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WorkspaceDownloadCoordinatorTest {
    @Test
    fun pruneDownloadCacheRemovesStalePartsAndKeepsLatestAndPinned() {
        val dir = Files.createTempDirectory("dsh_dl_prune_test").toFile()
        try {
            val now = 10_000_000L
            val keep = File(dir, "keep.bin").apply { writeBytes(ByteArray(32)); setLastModified(now - 5_000_000L) }
            val stalePart = File(dir, "old.part").apply { writeBytes(ByteArray(16)); setLastModified(now - 2 * 60 * 60_000L) }
            val freshPart = File(dir, "live.part").apply { writeBytes(ByteArray(16)); setLastModified(now - 5 * 60_000L) }
            val extras = (1..14).map { idx ->
                File(dir, "f_$idx.bin").apply {
                    writeBytes(ByteArray(16))
                    setLastModified(now - idx * 1000L)
                }
            }

            WorkspaceDownloadCoordinator.pruneDownloadCache(dir, keep = keep, nowMs = now)

            assertTrue(keep.exists())
            assertFalse(stalePart.exists())
            assertTrue(freshPart.exists())
            // Keeps at most 11 newest extra files (indices 0..10)
            assertTrue(extras[0].exists())
            assertTrue(extras[10].exists())
            assertFalse(extras[11].exists())
            assertFalse(extras[13].exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reprobesHostOpsAndFallsBackWithReasonWhenUnavailable() = runBlocking {
        val dir = Files.createTempDirectory("dsh_dl_coord_test").toFile()
        try {
            var commandsFetched = 0
            val progress = mutableListOf<FileDownload>()
            val resumeStore = WorkspaceResumeStore(File(dir, "resume"))
            val coord = WorkspaceDownloadCoordinator(
                resumeStore = resumeStore,
                transientErrorCodes = emptySet(),
                hasHostOps = { false },
                fetchCommands = {
                    commandsFetched++
                    emptyList()
                },
                onHostOpsDiscovered = { _, _ -> },
                executeCommand = { _, _ -> null },
                readWorkspaceBytes = { _, _, _, _ -> error("not used") },
                findCoveringSession = { _, _ -> null },
                isLanRpcActive = { false },
                commitAtomically = { _, _ -> true },
            )
            val tmp = File(dir, "a.part")
            val result = coord.tryLanDirectDownload(
                sid = "s1",
                cleanPath = "/tmp/demo.mp4",
                tmp = tmp,
                fileName = "demo.mp4",
                startedAt = 1000L,
                onProgress = { progress += it },
            )
            assertEquals(1, commandsFetched)
            assertTrue(result is WorkspaceDownloadCoordinator.LanDirectAttempt.Fallback)
            assertEquals("未检测到电脑端直连插件", (result as WorkspaceDownloadCoordinator.LanDirectAttempt.Fallback).reason)
        } finally {
            dir.deleteRecursively()
        }
    }
}
