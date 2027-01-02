package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.FileDownload
import com.bslab.dshmuscle.PocketFailure
import com.bslab.dshmuscle.runCancellableBlockingIo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

    @Test
    fun pathMatcherHandlesUnixWindowsAndUncPaths() {
        assertTrue(WorkspacePathMatcher.pathContains("/Users/alice/proj", "/Users/alice/proj/img/a.png"))
        assertTrue(WorkspacePathMatcher.pathContains("/Users/alice/proj/", "/Users/alice/proj/a.png"))
        assertFalse(WorkspacePathMatcher.pathContains("/Users/alice/proj", "/Users/alice/proj2/a.png"))
        assertFalse(WorkspacePathMatcher.pathContains("/Users/alice/proj", "/Users/alice/proj/../secret.png"))

        // Windows drive paths: case-insensitive, mixed separators, file:///C:/ form, drive root
        assertTrue(WorkspacePathMatcher.pathContains("""C:\Users\Alice\Proj""", """c:/users/alice/proj/out/1.png"""))
        assertTrue(WorkspacePathMatcher.pathContains("""C:\Users\Alice\Proj\""", """/C:/Users/Alice/Proj/1.png"""))
        assertTrue(WorkspacePathMatcher.pathContains("""D:\""", """d:\pics\1.png"""))
        assertFalse(WorkspacePathMatcher.pathContains("""C:\Users\Alice\Proj""", """D:\Users\Alice\Proj\1.png"""))
        assertFalse(WorkspacePathMatcher.pathContains("""C:\work""", """C:\work2\1.png"""))
        assertFalse(WorkspacePathMatcher.pathContains("""C:\work""", """C:\work\..\other\1.png"""))

        // UNC paths
        assertTrue(WorkspacePathMatcher.pathContains("""\\nas\share\proj""", """//NAS/Share/proj/img/1.png"""))
        assertFalse(WorkspacePathMatcher.pathContains("""\\nas\share\proj""", """\\nas\share\proj2\1.png"""))

        // Parent directory extraction
        assertEquals("/Users/alice/pics", WorkspacePathMatcher.parentDirectory("/Users/alice/pics/1.png"))
        assertEquals("""D:\work\pics""", WorkspacePathMatcher.parentDirectory("""D:\work\pics\1.png"""))
        assertEquals("""C:\""", WorkspacePathMatcher.parentDirectory("""C:\1.png"""))
        assertEquals("/", WorkspacePathMatcher.parentDirectory("/1.png"))
        assertEquals("", WorkspacePathMatcher.parentDirectory("1.png"))

        // Download path normalization strips file:// and leading / before Windows drive
        assertEquals(
            "C:/Users/alice/my pic.png",
            WorkspacePathMatcher.normalizeDownloadPath("file:///C:/Users/alice/my%20pic.png#p1") {
                ChatImageRefs.percentDecode(it) ?: it
            },
        )
        assertEquals(
            "/Users/alice/a.png",
            WorkspacePathMatcher.normalizeDownloadPath("file://localhost/Users/alice/a.png") { it },
        )
    }

    @Test
    fun deniedDownloadRoutesToCoveringSessionAndPreservesSpecificReasonInLocalization() = runBlocking {
        val dir = Files.createTempDirectory("dsh_dl_denied_test").toFile()
        try {
            val payload = byteArrayOf(1, 2, 3, 4)
            val resumeStore = WorkspaceResumeStore(File(dir, "resume"))
            val calls = mutableListOf<String>()

            // 1) Cross-workspace routing works for ACP_WORKSPACE_PATH_DENIED and Windows paths
            val routedCoord = WorkspaceDownloadCoordinator(
                resumeStore = resumeStore,
                transientErrorCodes = emptySet(),
                hasHostOps = { false },
                fetchCommands = { emptyList() },
                onHostOpsDiscovered = { _, _ -> },
                executeCommand = { _, _ -> null },
                readWorkspaceBytes = { sid, _, offset, _ ->
                    calls += sid
                    if (sid == "s1") {
                        throw PocketFailure("ACP_WORKSPACE_PATH_DENIED", "The requested workspace path is outside the ACP workspace.")
                    }
                    WorkspaceBytesChunk(payload, eof = true, totalBytes = payload.size.toLong(), version = "v1", offset = offset)
                },
                findCoveringSession = { path, exclude ->
                    if (exclude == "s1" && WorkspacePathMatcher.pathContains("""D:\media""", path)) "s2" else null
                },
                isLanRpcActive = { false },
                commitAtomically = { tmp, dest -> tmp.copyTo(dest, overwrite = true); tmp.delete(); true },
            )
            val dest1 = File(dir, "ok.png")
            routedCoord.downloadToDestination(
                hostId = "h1",
                sessionId = "s1",
                cleanPath = """D:\media\pics\1.png""",
                fileName = "1.png",
                tmpFile = File(dir, "ok.part"),
                destFile = dest1,
                cacheBaseDir = dir,
                startedAtMs = 1000L,
                isCurrent = { true },
                onProgress = {},
            )
            assertEquals(listOf("s1", "s2"), calls)
            assertTrue(dest1.exists())

            // 2) No covering session -> specific folder hint survives TextLocalization.localizeThrowable
            val deniedCoord = WorkspaceDownloadCoordinator(
                resumeStore = resumeStore,
                transientErrorCodes = emptySet(),
                hasHostOps = { false },
                fetchCommands = { emptyList() },
                onHostOpsDiscovered = { _, _ -> },
                executeCommand = { _, _ -> null },
                readWorkspaceBytes = { _, _, _, _ ->
                    throw PocketFailure("WORKSPACE_PATH_DENIED", "The requested workspace path is outside the workspace.")
                },
                findCoveringSession = { _, _ -> null },
                isLanRpcActive = { false },
                commitAtomically = { _, _ -> true },
            )
            try {
                deniedCoord.downloadToDestination(
                    hostId = "h1",
                    sessionId = "s1",
                    cleanPath = """D:\media\pics\1.png""",
                    fileName = "1.png",
                    tmpFile = File(dir, "fail.part"),
                    destFile = File(dir, "fail.png"),
                    cacheBaseDir = dir,
                    startedAtMs = 1000L,
                    isCurrent = { true },
                    onProgress = {},
                )
                fail("expected PocketFailure")
            } catch (e: PocketFailure) {
                val localized = TextLocalization.localizeThrowable(e)
                assertTrue("Expected parent directory hint, got: $localized", """D:\media\pics""" in localized)
                assertTrue("Expected workspace guidance, got: $localized", "添加为工作区" in localized)
            }

            // 3) Symlink denial is NOT mislabeled as "add workspace"
            val symlinkCoord = WorkspaceDownloadCoordinator(
                resumeStore = resumeStore,
                transientErrorCodes = emptySet(),
                hasHostOps = { false },
                fetchCommands = { emptyList() },
                onHostOpsDiscovered = { _, _ -> },
                executeCommand = { _, _ -> null },
                readWorkspaceBytes = { _, _, _, _ ->
                    throw PocketFailure("WORKSPACE_PATH_DENIED", "Symbolic links are not supported.")
                },
                findCoveringSession = { _, _ -> null },
                isLanRpcActive = { false },
                commitAtomically = { _, _ -> true },
            )
            try {
                symlinkCoord.downloadToDestination(
                    hostId = "h1",
                    sessionId = "s1",
                    cleanPath = "/Users/alice/link/1.png",
                    fileName = "1.png",
                    tmpFile = File(dir, "sym.part"),
                    destFile = File(dir, "sym.png"),
                    cacheBaseDir = dir,
                    startedAtMs = 1000L,
                    isCurrent = { true },
                    onProgress = {},
                )
                fail("expected PocketFailure")
            } catch (e: PocketFailure) {
                val localized = TextLocalization.localizeThrowable(e)
                assertTrue("Expected symlink message, got: $localized", "软链接" in localized)
            }

            // 4) Protected path translation
            val protectedLocalized = TextLocalization.localizeThrowable(
                PocketFailure("CODEX_WORKSPACE_PATH_DENIED", "The requested workspace path is protected."),
            )
            assertTrue("Expected protected message, got: $protectedLocalized", "受保护目录" in protectedLocalized)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun nativeBinaryDownloaderStreamsWithResumeAndMapsRoutes() = runBlocking {
        val dir = Files.createTempDirectory("dsh_dl_native_test").toFile()
        try {
            val resumeStore = WorkspaceResumeStore(File(dir, "resume"))
            val offsets = mutableListOf<Long>()
            val progress = mutableListOf<FileDownload>()
            var attempt = 0
            var directChecks = 0
            val fullData = ByteArray(1024) { (it % 127).toByte() }

            val coord = WorkspaceDownloadCoordinator(
                resumeStore = resumeStore,
                transientErrorCodes = setOf("NETWORK_ERROR"),
                hasHostOps = { false },
                fetchCommands = { error("legacy probe must not run for native binary") },
                onHostOpsDiscovered = { _, _ -> },
                executeCommand = { _, _ -> error("legacy command must not run") },
                readWorkspaceBytes = { _, _, _, _ -> error("legacy chunk must not run") },
                findCoveringSession = { _, _ -> null },
                isLanRpcActive = { false },
                commitAtomically = { tmp, dest -> tmp.copyTo(dest, overwrite = true); tmp.delete(); true },
                isNativeDirectActive = {
                    directChecks++
                    true
                },
                nativeBinaryDownloader = { _, tmpFile, resumeOffset, onProgress ->
                    offsets += resumeOffset
                    attempt++
                    if (attempt == 1) {
                        tmpFile.writeBytes(fullData.copyOfRange(0, 512))
                        onProgress(512L, 1024L)
                        throw PocketFailure("NETWORK_ERROR", "transient drop")
                    }
                    assertEquals(512L, resumeOffset)
                    tmpFile.appendBytes(fullData.copyOfRange(512, 1024))
                    onProgress(1024L, 1024L)
                    NativeBlobDownloadResult(totalBytes = 1024L, sha256 = "abc", route = "direct_ipv6")
                },
            )

            val dest = File(dir, "movie.bin")
            coord.downloadToDestination(
                hostId = "h1",
                sessionId = "s1",
                cleanPath = "movie.bin",
                fileName = "movie.bin",
                tmpFile = File(dir, "movie.part"),
                destFile = dest,
                cacheBaseDir = dir,
                startedAtMs = 1000L,
                isCurrent = { true },
                onProgress = { progress += it },
            )
            assertEquals(1, directChecks)
            assertEquals(listOf(0L, 512L), offsets)
            assertTrue(dest.exists())
            assertTrue(fullData.contentEquals(dest.readBytes()))
            assertTrue(progress.last().lanDirect)
            assertEquals(DownloadRoute.LanHttp, progress.last().route)
            assertEquals(512L, progress.last().reusedBytes)

            // OFFSET_OUT_OF_RANGE / CHECKSUM_MISMATCH deletes partial file + sidecar and retries cleanly from 0
            val resetOffsets = mutableListOf<Long>()
            var resetAttempt = 0
            val resetTmp = File(dir, "reset.part")
            val resetSidecar = File("${resetTmp.absolutePath}.mlnk-meta")
            val resetDest = File(dir, "reset.bin")
            val resetCoord = WorkspaceDownloadCoordinator(
                resumeStore = resumeStore,
                transientErrorCodes = setOf("NETWORK_ERROR"),
                hasHostOps = { false },
                fetchCommands = { error("must not fall back") },
                onHostOpsDiscovered = { _, _ -> },
                executeCommand = { _, _ -> error("must not fall back") },
                readWorkspaceBytes = { _, _, _, _ -> error("must not fall back") },
                findCoveringSession = { _, _ -> null },
                isLanRpcActive = { false },
                commitAtomically = { tmp, d -> tmp.copyTo(d, overwrite = true); tmp.delete(); true },
                nativeBinaryDownloader = { _, tmpFile, resumeOffset, _ ->
                    resetOffsets += resumeOffset
                    resetAttempt++
                    when (resetAttempt) {
                        1 -> {
                            tmpFile.writeBytes(byteArrayOf(1, 2, 3, 4))
                            resetSidecar.writeText("""{"size":8,"mtimeMs":1}""")
                            throw PocketFailure("NETWORK_ERROR", "drop")
                        }
                        2 -> {
                            assertEquals(4L, resumeOffset)
                            throw PocketFailure("OFFSET_OUT_OF_RANGE", "remote shrank")
                        }
                        else -> {
                            assertEquals(0L, resumeOffset)
                            assertFalse(resetSidecar.exists())
                            tmpFile.writeBytes(byteArrayOf(9, 8))
                            NativeBlobDownloadResult(totalBytes = 2L, sha256 = "def", route = "relay_mlnk")
                        }
                    }
                },
            )
            resetCoord.downloadToDestination(
                hostId = "h1",
                sessionId = "s1",
                cleanPath = "reset.bin",
                fileName = "reset.bin",
                tmpFile = resetTmp,
                destFile = resetDest,
                cacheBaseDir = dir,
                startedAtMs = 1000L,
                isCurrent = { true },
                onProgress = {},
            )
            assertEquals(listOf(0L, 4L, 0L), resetOffsets)
            assertTrue(byteArrayOf(9, 8).contentEquals(resetDest.readBytes()))

            // PERMISSION_DENIED / NOT_FOUND / BLOB_UNSUPPORTED fall back cleanly to legacy chunk download
            val legacyData = byteArrayOf(7, 8, 9)
            for (fallbackCode in listOf("BLOB_UNSUPPORTED", "PERMISSION_DENIED", "NOT_FOUND")) {
                val fbTmp = File(dir, "fb-$fallbackCode.part")
                val fbSidecar = File("${fbTmp.absolutePath}.mlnk-meta")
                val fallbackCoord = WorkspaceDownloadCoordinator(
                    resumeStore = resumeStore,
                    transientErrorCodes = emptySet(),
                    hasHostOps = { false },
                    fetchCommands = { emptyList() },
                    onHostOpsDiscovered = { _, _ -> },
                    executeCommand = { _, _ -> null },
                    readWorkspaceBytes = { _, _, offset, _ ->
                        WorkspaceBytesChunk(legacyData, eof = true, totalBytes = legacyData.size.toLong(), version = "v1", offset = offset)
                    },
                    findCoveringSession = { _, _ -> null },
                    isLanRpcActive = { false },
                    commitAtomically = { tmp, d -> tmp.copyTo(d, overwrite = true); tmp.delete(); true },
                    nativeBinaryDownloader = { _, tmpFile, _, _ ->
                        tmpFile.writeBytes(byteArrayOf(0))
                        fbSidecar.writeText("{}")
                        throw PocketFailure(fallbackCode, "fallback")
                    },
                )
                val legacyDest = File(dir, "legacy-$fallbackCode.bin")
                fallbackCoord.downloadToDestination(
                    hostId = "h1",
                    sessionId = "s1",
                    cleanPath = "legacy.bin",
                    fileName = "legacy.bin",
                    tmpFile = fbTmp,
                    destFile = legacyDest,
                    cacheBaseDir = dir,
                    startedAtMs = 1000L,
                    isCurrent = { true },
                    onProgress = {},
                )
                assertFalse(fbSidecar.exists())
                assertTrue(legacyData.contentEquals(legacyDest.readBytes()))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun nativeBinaryDownloadCancellationCleansTempFilesWithoutRetryOrFallback() = runBlocking {
        val dir = Files.createTempDirectory("dsh_dl_cancel_test").toFile()
        try {
            val resumeStore = WorkspaceResumeStore(File(dir, "resume"))
            val tmpFile = File(dir, "video.part")
            val sidecarFile = File("${tmpFile.absolutePath}.mlnk-meta")
            val destFile = File(dir, "video.mp4")
            var nativeCalls = 0
            var fallbackCalls = 0

            val coord = WorkspaceDownloadCoordinator(
                resumeStore = resumeStore,
                transientErrorCodes = setOf("NETWORK_ERROR", "CANCELLED"),
                hasHostOps = { false },
                fetchCommands = {
                    fallbackCalls++
                    emptyList()
                },
                onHostOpsDiscovered = { _, _ -> },
                executeCommand = { _, _ ->
                    fallbackCalls++
                    null
                },
                readWorkspaceBytes = { _, _, _, _ ->
                    fallbackCalls++
                    error("must not fall back to chunk download on cancel")
                },
                findCoveringSession = { _, _ -> null },
                isLanRpcActive = { false },
                commitAtomically = { _, _ ->
                    fallbackCalls++
                    false
                },
                nativeBinaryDownloader = { _, tmp, _, _ ->
                    nativeCalls++
                    tmp.writeBytes(byteArrayOf(1, 2, 3, 4))
                    sidecarFile.writeText("""{"size":1024,"mtimeMs":123}""")
                    throw PocketFailure("CANCELLED", "下载已取消")
                },
            )

            try {
                coord.downloadToDestination(
                    hostId = "h1",
                    sessionId = "s1",
                    cleanPath = "/tmp/video.mp4",
                    fileName = "video.mp4",
                    tmpFile = tmpFile,
                    destFile = destFile,
                    cacheBaseDir = dir,
                    startedAtMs = 1000L,
                    isCurrent = { true },
                    onProgress = {},
                )
                fail("expected CancellationException")
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Expected.
            }

            assertEquals("must not retry on CANCELLED", 1, nativeCalls)
            assertEquals("must not fall back or commit on CANCELLED", 0, fallbackCalls)
            assertFalse("temp file must be deleted on cancel", tmpFile.exists())
            assertFalse("sidecar meta file must be deleted on cancel", sidecarFile.exists())
            assertFalse("dest file must not be created on cancel", destFile.exists())

            // Direct CancellationException thrown by downloader must also clean up temp and sidecar files.
            val ceTmp = File(dir, "ce.part")
            val ceSidecar = File("${ceTmp.absolutePath}.mlnk-meta")
            val ceDest = File(dir, "ce.mp4")
            val ceCoord = WorkspaceDownloadCoordinator(
                resumeStore = resumeStore,
                transientErrorCodes = setOf("NETWORK_ERROR"),
                hasHostOps = { false },
                fetchCommands = { error("must not fall back") },
                onHostOpsDiscovered = { _, _ -> },
                executeCommand = { _, _ -> error("must not fall back") },
                readWorkspaceBytes = { _, _, _, _ -> error("must not fall back") },
                findCoveringSession = { _, _ -> null },
                isLanRpcActive = { false },
                commitAtomically = { _, _ -> error("must not commit") },
                nativeBinaryDownloader = { _, tmp, _, _ ->
                    tmp.writeBytes(byteArrayOf(5, 6, 7))
                    ceSidecar.writeText("""{"size":1024,"mtimeMs":456}""")
                    throw CancellationException("下载已取消")
                },
            )
            try {
                ceCoord.downloadToDestination(
                    hostId = "h1",
                    sessionId = "s1",
                    cleanPath = "/tmp/ce.mp4",
                    fileName = "ce.mp4",
                    tmpFile = ceTmp,
                    destFile = ceDest,
                    cacheBaseDir = dir,
                    startedAtMs = 1000L,
                    isCurrent = { true },
                    onProgress = {},
                )
                fail("expected CancellationException")
            } catch (_: CancellationException) {
                // Expected.
            }
            assertFalse("temp file must be deleted on CancellationException", ceTmp.exists())
            assertFalse("sidecar meta file must be deleted on CancellationException", ceSidecar.exists())
            assertFalse("dest file must not be created on CancellationException", ceDest.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun runCancellableBlockingIoSignalsCancelImmediatelyWhileWorkerBlocks() = runBlocking {
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val startedLatch = CountDownLatch(1)
            val releaseLatch = CountDownLatch(1)
            val workerExitedLatch = CountDownLatch(1)
            val cancelSignalled = AtomicBoolean(false)
            val cancelSignalledLatch = CountDownLatch(1)
            val callerCancelled = AtomicBoolean(false)

            val job = launch(Dispatchers.Default) {
                try {
                    runCancellableBlockingIo(
                        scope = ioScope,
                        onCancel = {
                            cancelSignalled.set(true)
                            cancelSignalledLatch.countDown()
                            releaseLatch.countDown()
                        },
                    ) {
                        startedLatch.countDown()
                        try {
                            releaseLatch.await(10, TimeUnit.SECONDS)
                        } finally {
                            workerExitedLatch.countDown()
                        }
                    }
                } catch (_: CancellationException) {
                    callerCancelled.set(true)
                }
            }

            assertTrue("blocking worker should start", startedLatch.await(2, TimeUnit.SECONDS))
            job.cancel()

            assertTrue(
                "onCancel must fire immediately while worker is blocked",
                cancelSignalledLatch.await(1, TimeUnit.SECONDS),
            )
            assertTrue(cancelSignalled.get())
            assertTrue(
                "blocking worker must exit cleanly after cancel signal",
                workerExitedLatch.await(1, TimeUnit.SECONDS),
            )
            job.join()
            assertTrue("caller coroutine must observe CancellationException", callerCancelled.get())
        } finally {
            ioScope.cancel()
        }
    }
}
