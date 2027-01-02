package com.bslab.dshmuscle

import com.bslab.dshmuscle.data.ChatItem
import com.bslab.dshmuscle.data.DownloadRoute
import com.bslab.dshmuscle.data.DownloadRouteFormatter
import com.bslab.dshmuscle.data.HostApi
import com.bslab.dshmuscle.data.LanDirectClient
import com.bslab.dshmuscle.data.WorkspaceBytesChunk
import com.bslab.dshmuscle.data.WorkspaceDownloadCoordinator
import com.bslab.dshmuscle.data.WorkspaceResumeStore
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uniffi.dsh_ffi.FfiHostEvent

class FastSessionV262Test {

    @Test
    fun historyPagePrefersSessionEventsAndFallsBackOnlyOnMethodNotFound() = runBlocking {
        val pageJson = JSONObject()
            .put("hasMore", true)
            .put(
                "records",
                JSONArray().put(
                    JSONObject()
                        .put("type", "event")
                        .put("event", JSONObject().put("seq", 42).put("type", "turn/start")),
                ),
            )

        // 1) Prefers session/events
        val callsA = mutableListOf<String>()
        val pageA = HostApi.callHistoryPageWithFallback(
            call = { endpoint, payload ->
                callsA += endpoint
                assertEquals("s1", payload.getJSONObject("request").getJSONObject("address").getString("sessionId"))
                assertEquals(20, payload.getJSONObject("request").getInt("maxMessages"))
                pageJson
            },
            sessionId = "s1",
            throughSeq = 100L,
            beforeSeq = 50L,
            maxMessages = 20,
        )
        assertEquals(listOf("session/events"), callsA)
        assertTrue(pageA.hasMore)
        assertEquals(1, pageA.events.size)
        assertEquals(42L, pageA.events[0].getLong("seq"))

        // 2) Falls back to session/page on method_not_found
        val callsB = mutableListOf<String>()
        val pageB = HostApi.callHistoryPageWithFallback(
            call = { endpoint, _ ->
                callsB += endpoint
                if (endpoint == "session/events") {
                    throw PocketFailure("method_not_found", "unknown method session/events")
                }
                pageJson
            },
            sessionId = "s1",
            throughSeq = 100L,
            beforeSeq = 50L,
            maxMessages = 20,
        )
        assertEquals(listOf("session/events", "session/page"), callsB)
        assertEquals(1, pageB.events.size)

        // 3) Does NOT fall back on unrelated failure
        val callsC = mutableListOf<String>()
        try {
            HostApi.callHistoryPageWithFallback(
                call = { endpoint, _ ->
                    callsC += endpoint
                    throw PocketFailure("TIMEOUT", "gateway timed out")
                },
                sessionId = "s1",
                throughSeq = 100L,
                beforeSeq = 50L,
                maxMessages = 20,
            )
            fail("expected PocketFailure TIMEOUT")
        } catch (pf: PocketFailure) {
            assertEquals("TIMEOUT", pf.code)
        }
        assertEquals(listOf("session/events"), callsC)
    }

    @Test
    fun lanDirectClientWhitelistsSessionEvents() {
        assertTrue(LanDirectClient.isSafeToRetryAfterWrite("session/events"))
        assertTrue(LanDirectClient.isSafeToRetryAfterWrite("session/page"))
    }

    @Test
    fun sequentialHostEventDispatcherPreservesFifoOrderOffCallerThread() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val count = 200
            val latch = CountDownLatch(count + 1)
            val callerThread = Thread.currentThread().id
            val seen = Collections.synchronizedList(mutableListOf<Int>())
            val disconnectAtCount = Collections.synchronizedList(mutableListOf<Int>())
            val ranOnCaller = Collections.synchronizedList(mutableListOf<Boolean>())

            val dispatcher = SequentialHostEventDispatcher(
                scope = scope,
                onDisconnected = {
                    disconnectAtCount += seen.size
                    latch.countDown()
                },
            ) { ev ->
                seen += ev.dataJson.toInt()
                ranOnCaller += (Thread.currentThread().id == callerThread)
                latch.countDown()
            }

            for (i in 0 until count) {
                assertTrue(dispatcher.enqueue(FfiHostEvent("harness.remote.frame", i.toString())))
            }
            assertTrue(dispatcher.enqueueDisconnected("eof"))
            assertTrue("timed out draining events", latch.await(5, TimeUnit.SECONDS))
            assertEquals((0 until count).toList(), seen)
            assertEquals(listOf(count), disconnectAtCount)
            assertTrue("expected events to run off caller thread", ranOnCaller.none { it })
            dispatcher.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun chatLoadTimeoutPolicyTransitionsLoadingToErrorAndRecoversOnRetry() {
        val loadingState = ChatState(sessionId = "s1", title = "Demo", loading = true)
        val timedOut = ChatLoadTimeoutPolicy.onSnapshotTimeout(loadingState)
        assertFalse(timedOut.loading)
        assertEquals(ChatLoadTimeoutPolicy.FOLLOW_LOAD_TIMEOUT_MESSAGE, timedOut.loadError)

        // Already loaded state is untouched
        val loadedState = ChatState(
            sessionId = "s1",
            title = "Demo",
            rows = listOf(ChatItem.User("u1", "hi")),
            loading = false,
            loadError = null,
        )
        assertEquals(loadedState, ChatLoadTimeoutPolicy.onSnapshotTimeout(loadedState))

        // Retry resets loading = true and clears loadError
        val retried = ChatLoadTimeoutPolicy.onRetry(timedOut)
        assertTrue(retried.loading)
        assertNull(retried.loadError)
    }

    @Test
    fun viewedPinPolicySkipsAcknowledgeWhenLoadErrorPresent() {
        val errorChat = ChatState(
            sessionId = "s1",
            title = "Demo",
            loading = false,
            running = false,
            loadError = ChatLoadTimeoutPolicy.FOLLOW_LOAD_TIMEOUT_MESSAGE,
        )
        assertFalse(
            ViewedPinPolicy.shouldAcknowledgeViewed(
                visible = true,
                inWorkspace = true,
                linkOnline = true,
                chat = errorChat,
                pinnedIds = listOf("s1"),
                pendingRequestSessionIds = emptySet(),
                runningSessionIds = emptySet(),
            ),
        )

        val blankErrorChat = errorChat.copy(loadError = "   ")
        assertTrue(
            ViewedPinPolicy.shouldAcknowledgeViewed(
                visible = true,
                inWorkspace = true,
                linkOnline = true,
                chat = blankErrorChat,
                pinnedIds = listOf("s1"),
                pendingRequestSessionIds = emptySet(),
                runningSessionIds = emptySet(),
            ),
        )

        val healthyChat = errorChat.copy(loadError = null)
        assertTrue(
            ViewedPinPolicy.shouldAcknowledgeViewed(
                visible = true,
                inWorkspace = true,
                linkOnline = true,
                chat = healthyChat,
                pinnedIds = listOf("s1"),
                pendingRequestSessionIds = emptySet(),
                runningSessionIds = emptySet(),
            ),
        )
    }

    @Test
    fun downloadRouteFormatterShowsDirectOpeningLabelWithoutMisleadingProbeText() {
        assertTrue(DownloadRouteFormatter.isDirectTransportRoute("direct_lan"))
        assertTrue(DownloadRouteFormatter.isDirectTransportRoute("direct_ipv6"))
        assertTrue(DownloadRouteFormatter.isDirectTransportRoute("direct_quic_lan"))
        assertTrue(DownloadRouteFormatter.isDirectTransportRoute("direct_quic_ipv6"))
        assertFalse(DownloadRouteFormatter.isDirectTransportRoute("relay_mlnk"))
        assertFalse(DownloadRouteFormatter.isDirectTransportRoute("offline"))

        assertEquals(
            "局域网直连 · 正在打开电脑文件…",
            DownloadRouteFormatter.formatStatsLine(
                route = DownloadRoute.LanDirectOpening,
                fallbackReason = null,
                lanDirect = true,
                reusedBytes = 0L,
                received = 0L,
                total = null,
                bytesPerSec = 0L,
            ),
        )
        assertEquals(
            "正在探测局域网直连…",
            DownloadRouteFormatter.formatStatsLine(
                route = DownloadRoute.Probing,
                fallbackReason = null,
                lanDirect = false,
                reusedBytes = 0L,
                received = 0L,
                total = null,
                bytesPerSec = 0L,
            ),
        )
    }

    @Test
    fun workspaceDownloadCoordinatorFallsBackOnPermissionDeniedAndTimeoutWithReason() = runBlocking {
        val dir = Files.createTempDirectory("dsh_dl_fb_v262").toFile()
        try {
            val payload = byteArrayOf(1, 2, 3, 4, 5)
            val resumeStore = WorkspaceResumeStore(File(dir, "resume"))

            for ((code, expectedHint) in listOf(
                "PERMISSION_DENIED" to "原生通道无权限或打开超时",
                "TIMEOUT" to "原生通道打开超时",
            )) {
                val progress = mutableListOf<FileDownload>()
                val coord = WorkspaceDownloadCoordinator(
                    resumeStore = resumeStore,
                    transientErrorCodes = emptySet(),
                    hasHostOps = { false },
                    fetchCommands = { emptyList() },
                    onHostOpsDiscovered = { _, _ -> },
                    executeCommand = { _, _ -> null },
                    readWorkspaceBytes = { _, _, offset, _ ->
                        WorkspaceBytesChunk(payload, eof = true, totalBytes = payload.size.toLong(), version = "v1", offset = offset)
                    },
                    findCoveringSession = { _, _ -> null },
                    isLanRpcActive = { false },
                    commitAtomically = { tmp, dest -> tmp.copyTo(dest, overwrite = true); tmp.delete(); true },
                    nativeBinaryDownloader = { _, tmpFile, _, _ ->
                        tmpFile.writeBytes(byteArrayOf(0))
                        throw PocketFailure(code, "simulated $code")
                    },
                )
                val dest = File(dir, "out-$code.bin")
                coord.downloadToDestination(
                    hostId = "h1",
                    sessionId = "s1",
                    cleanPath = "demo.bin",
                    fileName = "demo.bin",
                    tmpFile = File(dir, "out-$code.part"),
                    destFile = dest,
                    cacheBaseDir = dir,
                    startedAtMs = 1000L,
                    isCurrent = { true },
                    onProgress = { progress += it },
                )
                assertTrue(dest.exists())
                assertTrue(payload.contentEquals(dest.readBytes()))
                val reasons = progress.mapNotNull { it.fallbackReason }
                assertTrue("Expected fallback reason containing '$expectedHint', got $reasons", reasons.any { expectedHint in it })
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clearAllPinnedSessionsClearsAutoAndManualPinsAndSkipsAlreadyUnpinned() = runBlocking {
        val hostPinned = linkedSetOf("auto-1", "auto-2", "manual-1")
        val unpinCalls = mutableListOf<String>()

        val remaining = clearAllPinnedSessions(
            initialPinned = listOf("auto-1", "auto-2", "manual-1"),
            clearAutoPinHostState = {
                // Host /autopin clear removes auto pins but leaves manual-1 pinned.
                hostPinned.remove("auto-1")
                hostPinned.remove("auto-2")
            },
            unpinOne = { sid ->
                unpinCalls += sid
                hostPinned.remove(sid)
                hostPinned.toList()
            },
        )

        assertTrue(remaining.isEmpty())
        assertTrue(hostPinned.isEmpty())
        // First unpin syncs host state (which already dropped auto-2), so auto-2 is skipped and manual-1 is unpinned.
        assertEquals(listOf("auto-1", "manual-1"), unpinCalls)
    }
}
