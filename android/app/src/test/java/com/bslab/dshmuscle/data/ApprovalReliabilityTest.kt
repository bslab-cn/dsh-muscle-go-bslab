package com.bslab.dshmuscle.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class ApprovalReliabilityTest {

    private fun approval(eventId: String, sessionId: String = "s1", tool: String = "bash", reason: String = "run cmd") =
        HostRequest.Approval(eventId = eventId, sessionId = sessionId, tool = tool, reason = reason)

    private fun ask(eventId: String, sessionId: String = "s1") =
        HostRequest.Ask(
            eventId = eventId,
            sessionId = sessionId,
            questions = listOf(Question("q1", "continue?", null, null, listOf(QuestionOption("yes", null)), false)),
        )

    private fun setupOnline(coord: ApprovalCoordinator, hostId: String = "host-a", clientId: String = "c1"): Long {
        val conn = coord.beginConnection(hostId)
        assertTrue(coord.markOnline(conn.linkEpoch, hostId))
        val ready = coord.onEventStreamReady(clientId, conn.linkEpoch)
        assertNotNull(ready)
        return ready!!.connectionGen
    }

    @Test
    fun approvalSuccessCancelsOnlyAfterConfirmedReceipt() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val gen = setupOnline(coord)

        val reg = coord.registerIncomingRequest(approval("e1", "s1"), gen)
        assertTrue(reg is RegisterRequestResult.Show)
        val token = (reg as RegisterRequestResult.Show).token!!

        val started = coord.tryStartApproval(
            token = token,
            allow = true,
            alwaysForSession = false,
            fromNotification = true,
            isKeyguardLocked = false,
        )
        assertTrue(started is StartApprovalResult.Started)
        val entry = (started as StartApprovalResult.Started).entry

        // Before RPC receipt: request must remain pending and tracked as in-flight.
        val midSnap = coord.snapshot()
        assertEquals(1, midSnap.requests.size)
        assertEquals(setOf("e1"), midSnap.inFlightApprovalIds)
        assertNotNull(coord.tokenFor("e1"))

        val done = coord.finishApproval(entry, ApprovalRpcOutcome.EXPLICIT_CONFIRMED)
        assertTrue(done is FinishApprovalResult.Succeeded)
        val succeeded = done as FinishApprovalResult.Succeeded
        assertTrue(succeeded.confirmed)
        assertTrue(succeeded.cancelNotification)
        assertFalse(succeeded.enabledAlwaysAllow)
        assertFalse(succeeded.alwaysAllowRejectedUnconfirmed)
        assertTrue(succeeded.snapshot.requests.isEmpty())
        assertTrue(succeeded.snapshot.inFlightApprovalIds.isEmpty())
        assertNull(coord.tokenFor("e1"))

        // Replay after completion must be rejected.
        val replay = coord.tryStartApproval(token, allow = true, alwaysForSession = false, fromNotification = true, isKeyguardLocked = false)
        assertEquals(StartApprovalResult.Rejected(ApprovalDecisionResult.NOT_PENDING), replay)
    }

    @Test
    fun approvalFailureKeepsNotificationAndAllowsRetry() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val gen = setupOnline(coord)
        val token = (coord.registerIncomingRequest(approval("e1", "s1"), gen) as RegisterRequestResult.Show).token!!

        val entry1 = (coord.tryStartApproval(token, allow = true, alwaysForSession = true, fromNotification = false, isKeyguardLocked = false) as StartApprovalResult.Started).entry
        // Always-allow must NOT activate while in-flight.
        assertFalse("s1" in coord.snapshot().autoApproveSessions)

        val failed = coord.finishApproval(entry1, ApprovalRpcOutcome.EXPLICIT_FAILED) as FinishApprovalResult.Failed
        assertTrue(failed.keepNotification)
        assertFalse(failed.revertedAutoApprove)
        assertEquals(1, failed.snapshot.requests.size)
        assertTrue(failed.snapshot.inFlightApprovalIds.isEmpty())
        // Always-allow must NOT activate after failure.
        assertFalse("s1" in failed.snapshot.autoApproveSessions)

        // Retry manually and succeed with explicit confirmation -> now always-allow takes effect.
        val entry2 = (coord.tryStartApproval(token, allow = true, alwaysForSession = true, fromNotification = false, isKeyguardLocked = false) as StartApprovalResult.Started).entry
        val succeeded = coord.finishApproval(entry2, ApprovalRpcOutcome.EXPLICIT_CONFIRMED) as FinishApprovalResult.Succeeded
        assertTrue(succeeded.confirmed)
        assertTrue(succeeded.enabledAlwaysAllow)
        assertTrue("s1" in succeeded.snapshot.autoApproveSessions)
    }

    @Test
    fun emptyReceiptSubmitsSingleApprovalWithoutEnablingAlwaysAllow() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val gen = setupOnline(coord)
        val t1 = (coord.registerIncomingRequest(approval("e1", "s1"), gen) as RegisterRequestResult.Show).token!!

        val entry = (coord.tryStartApproval(t1, allow = true, alwaysForSession = true, fromNotification = false, isKeyguardLocked = false) as StartApprovalResult.Started).entry
        val res = coord.finishApproval(entry, ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED) as FinishApprovalResult.Succeeded
        assertFalse(res.confirmed)
        assertFalse(res.enabledAlwaysAllow)
        assertTrue(res.alwaysAllowRejectedUnconfirmed)
        assertTrue(res.cancelNotification)
        assertFalse("s1" in res.snapshot.autoApproveSessions)

        // Subsequent approval in same session must still require manual approval.
        val next = coord.registerIncomingRequest(approval("e2", "s1"), gen)
        assertTrue(next is RegisterRequestResult.Show)
    }

    @Test
    fun receiptParserClassifiesExplicitConfirmedUnconfirmedAndExplicitFailures() {
        assertEquals(ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED, ApprovalReceiptParser.parse(null).outcome)
        assertEquals(ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED, ApprovalReceiptParser.parse(JSONObject.NULL).outcome)
        assertEquals(ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED, ApprovalReceiptParser.parse("").outcome)
        assertEquals(ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED, ApprovalReceiptParser.parse(JSONObject()).outcome)

        assertEquals(ApprovalRpcOutcome.EXPLICIT_CONFIRMED, ApprovalReceiptParser.parse(true).outcome)
        assertEquals(ApprovalRpcOutcome.EXPLICIT_CONFIRMED, ApprovalReceiptParser.parse("accepted").outcome)
        assertEquals(ApprovalRpcOutcome.EXPLICIT_CONFIRMED, ApprovalReceiptParser.parse(JSONObject().put("ok", true)).outcome)
        assertEquals(ApprovalRpcOutcome.EXPLICIT_CONFIRMED, ApprovalReceiptParser.parse(JSONObject().put("applied", true)).outcome)
        assertEquals(ApprovalRpcOutcome.EXPLICIT_CONFIRMED, ApprovalReceiptParser.parse(JSONObject().put("status", "confirmed")).outcome)

        assertEquals(ApprovalRpcOutcome.EXPLICIT_FAILED, ApprovalReceiptParser.parse(false).outcome)
        assertEquals(ApprovalRpcOutcome.EXPLICIT_FAILED, ApprovalReceiptParser.parse("expired").outcome)
        assertEquals(ApprovalRpcOutcome.EXPLICIT_FAILED, ApprovalReceiptParser.parse(JSONObject().put("ok", false)).outcome)
        assertEquals(ApprovalRpcOutcome.EXPLICIT_FAILED, ApprovalReceiptParser.parse(JSONObject().put("applied", false)).outcome)
        assertEquals(
            ApprovalRpcOutcome.EXPLICIT_FAILED,
            ApprovalReceiptParser.parse(JSONObject().put("ok", true).put("error", "already expired")).outcome,
        )
        assertEquals(
            ApprovalRpcOutcome.EXPLICIT_FAILED,
            ApprovalReceiptParser.parse(JSONObject().put("ok", true).put("status", "stale")).outcome,
        )
        assertEquals(
            ApprovalRpcOutcome.EXPLICIT_FAILED,
            ApprovalReceiptParser.parse(JSONObject().put("kind", "rejected").put("message", "gone")).outcome,
        )
        // `$events/result` returns `{ ok: true, value: undefined }` which unwraps to null after gateway ok check.
        assertEquals(
            ApprovalRpcOutcome.EXPLICIT_CONFIRMED,
            ApprovalReceiptParser.parse(HostApi.normalizeEventsResultReceipt(null)).outcome,
        )
        assertEquals(
            ApprovalRpcOutcome.EXPLICIT_CONFIRMED,
            ApprovalReceiptParser.parse(HostApi.normalizeEventsResultReceipt(JSONObject.NULL)).outcome,
        )
        assertEquals(
            ApprovalRpcOutcome.EXPLICIT_FAILED,
            ApprovalReceiptParser.parse(HostApi.normalizeEventsResultReceipt(JSONObject().put("status", "stale"))).outcome,
        )
    }

    @Test
    fun concurrentApprovalSubmissionsAcceptExactlyOne() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val gen = setupOnline(coord)
        val token = (coord.registerIncomingRequest(approval("e1", "s1"), gen) as RegisterRequestResult.Show).token!!

        val pool = Executors.newFixedThreadPool(4)
        try {
            val startLatch = CountDownLatch(1)
            val doneLatch = CountDownLatch(4)
            val accepted = AtomicInteger(0)
            val duplicate = AtomicInteger(0)

            repeat(4) { idx ->
                pool.submit {
                    startLatch.await()
                    val res = coord.tryStartApproval(
                        token = token,
                        allow = idx % 2 == 0,
                        alwaysForSession = false,
                        fromNotification = true,
                        isKeyguardLocked = false,
                    )
                    when (res) {
                        is StartApprovalResult.Started -> accepted.incrementAndGet()
                        is StartApprovalResult.Rejected -> {
                            if (res.reason == ApprovalDecisionResult.ALREADY_IN_FLIGHT) {
                                duplicate.incrementAndGet()
                            }
                        }
                    }
                    doneLatch.countDown()
                }
            }
            startLatch.countDown()
            doneLatch.await()
            assertEquals(1, accepted.get())
            assertEquals(3, duplicate.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun linkEpochSurvivesEventStreamReadyButInvalidatesOnDisconnectOrHostSwitch() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val conn = coord.beginConnection("host-a")
        val initialEpoch = conn.linkEpoch
        assertTrue(coord.markOnline(initialEpoch, "host-a"))

        // Event stream ready bumps connectionGen but MUST NOT invalidate linkEpoch.
        val ready = coord.onEventStreamReady("c1", expectedLinkEpoch = initialEpoch)!!
        assertEquals(initialEpoch, coord.currentLinkEpoch())
        assertTrue(ready.connectionGen > conn.connectionGen)

        // Disconnect invalidates linkEpoch and rejects stale ready/markOnline from old epoch.
        val disc = coord.onDisconnectedOrCleared("host-a")
        assertTrue(disc.linkEpoch > initialEpoch)
        assertFalse(coord.markOnline(initialEpoch, "host-a"))
        assertNull(coord.onEventStreamReady("stale-c", expectedLinkEpoch = initialEpoch))

        // Host switch creates another distinct linkEpoch.
        val switchConn = coord.beginConnection("host-b")
        assertTrue(switchConn.linkEpoch > disc.linkEpoch)
        assertFalse(coord.markOnline(disc.linkEpoch, "host-a"))
        assertTrue(coord.markOnline(switchConn.linkEpoch, "host-b"))
    }

    @Test
    fun coldStartUniqueSeedNeverStartsAtZeroAndIncreases() {
        val s1 = ApprovalCoordinator.uniqueSeed(nowMs = 1_700_000_000_000L, persistedFloor = 0L)
        val s2 = ApprovalCoordinator.uniqueSeed(nowMs = 1_700_000_000_000L, persistedFloor = s1)
        val s3 = ApprovalCoordinator.uniqueSeed(nowMs = 1L, persistedFloor = s2)
        assertTrue(s1 > 0L)
        assertTrue(s2 > s1)
        assertTrue(s3 > s2)
    }

    @Test
    fun processedAndCancelledEventsRejectRedeliveryWhileUnfinishedMayRedeliverOnNewGen() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val conn = coord.beginConnection("host-a")
        assertTrue(coord.markOnline(conn.linkEpoch, "host-a"))
        val gen1 = coord.onEventStreamReady("c1", conn.linkEpoch)!!.connectionGen

        // Processed approval cannot be redelivered on same host/new stream gen.
        val tDone = (coord.registerIncomingRequest(approval("e-done", "s1"), gen1) as RegisterRequestResult.Show).token!!
        val eDone = (coord.tryStartApproval(tDone, allow = true, alwaysForSession = false, fromNotification = false, isKeyguardLocked = false) as StartApprovalResult.Started).entry
        coord.finishApproval(eDone, ApprovalRpcOutcome.EXPLICIT_CONFIRMED)

        // Cancelled approval cannot be redelivered either.
        coord.registerIncomingRequest(approval("e-cancel", "s1"), gen1)
        coord.cancelByEventId("e-cancel", gen1)

        // Unfinished pending approval may be redelivered on a new event-stream generation.
        coord.registerIncomingRequest(approval("e-pending", "s1"), gen1)

        val gen2 = coord.onEventStreamReady("c2", conn.linkEpoch)!!.connectionGen
        assertEquals(RegisterRequestResult.Ignored, coord.registerIncomingRequest(approval("e-done", "s1"), gen2))
        assertEquals(RegisterRequestResult.Ignored, coord.registerIncomingRequest(approval("e-cancel", "s1"), gen2))
        assertTrue(coord.registerIncomingRequest(approval("e-pending", "s1"), gen2) is RegisterRequestResult.Show)

        // Duplicate eventId while already pending must be ignored (no overwrite/cross-session hijack).
        assertEquals(RegisterRequestResult.Ignored, coord.registerIncomingRequest(approval("e-pending", "s2"), gen2))
    }

    @Test
    fun finishApprovalRequiresExactInFlightInstanceAndMatchingToken() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val gen = setupOnline(coord)
        val token = (coord.registerIncomingRequest(approval("e1", "s1"), gen) as RegisterRequestResult.Show).token!!

        val realEntry = (coord.tryStartApproval(token, allow = true, alwaysForSession = false, fromNotification = false, isKeyguardLocked = false) as StartApprovalResult.Started).entry
        val forgedEntry = realEntry.copy(attemptId = realEntry.attemptId + 999L, alwaysForSession = true)

        // Forged/different instance must be ignored without touching pending, inFlight, or always-allow.
        val forgedRes = coord.finishApproval(forgedEntry, ApprovalRpcOutcome.EXPLICIT_CONFIRMED)
        assertTrue(forgedRes is FinishApprovalResult.StaleIgnored)
        assertEquals(1, coord.snapshot().requests.size)
        assertEquals(setOf("e1"), coord.snapshot().inFlightApprovalIds)
        assertTrue(coord.snapshot().autoApproveSessions.isEmpty())

        // The real entry still completes normally.
        val realRes = coord.finishApproval(realEntry, ApprovalRpcOutcome.EXPLICIT_CONFIRMED)
        assertTrue(realRes is FinishApprovalResult.Succeeded)
        assertTrue(coord.snapshot().requests.isEmpty())
    }

    @Test
    fun rejectsCrossSessionWrongHostAndStaleGenerationAndIgnoresLateCallback() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val conn = coord.beginConnection("host-a")
        assertTrue(coord.markOnline(conn.linkEpoch, "host-a"))
        val gen1 = coord.onEventStreamReady("c1", conn.linkEpoch)!!.connectionGen
        val token1 = (coord.registerIncomingRequest(approval("e1", "s1"), gen1) as RegisterRequestResult.Show).token!!

        // Cross-session mismatch
        val wrongSession = token1.copy(sessionId = "s2")
        assertEquals(
            StartApprovalResult.Rejected(ApprovalDecisionResult.SESSION_MISMATCH),
            coord.tryStartApproval(wrongSession, allow = true, alwaysForSession = false, fromNotification = true, isKeyguardLocked = false),
        )

        // Start in-flight on gen1 before stream resets
        val oldEntry = (coord.tryStartApproval(token1, allow = true, alwaysForSession = true, fromNotification = false, isKeyguardLocked = false) as StartApprovalResult.Started).entry

        // Late ready frame carrying old expectedLinkEpoch must be ignored
        assertNull(coord.onEventStreamReady("stale-client", expectedLinkEpoch = conn.linkEpoch + 99L))

        // New stream ready advances gen, cancels old token, clears pending & auto-allow
        val ready2 = coord.onEventStreamReady("c2", expectedLinkEpoch = conn.linkEpoch)!!
        assertTrue(ready2.connectionGen > gen1)
        assertEquals(listOf(token1), ready2.tokensToCancel)
        assertTrue(coord.snapshot().requests.isEmpty())

        // Host redelivers unfinished eventId "e1" on gen2
        val token2 = (coord.registerIncomingRequest(approval("e1", "s1"), ready2.connectionGen) as RegisterRequestResult.Show).token!!

        // Stale gen1 button click must be rejected
        assertEquals(
            StartApprovalResult.Rejected(ApprovalDecisionResult.STALE_CONNECTION),
            coord.tryStartApproval(token1, allow = true, alwaysForSession = false, fromNotification = true, isKeyguardLocked = false),
        )

        // Late RPC callback from gen1 must NOT remove gen2's request or enable auto-allow
        val lateResult = coord.finishApproval(oldEntry, ApprovalRpcOutcome.EXPLICIT_CONFIRMED)
        assertTrue(lateResult is FinishApprovalResult.StaleIgnored)
        assertEquals(1, coord.snapshot().requests.size)
        assertTrue(coord.snapshot().autoApproveSessions.isEmpty())
        assertEquals(token2, coord.tokenFor("e1"))

        // Switch host -> wrong host rejected & state cleared
        val switchReset = coord.beginConnection("host-b")
        assertEquals(listOf(token2), switchReset.tokensToCancel)
        assertTrue(coord.markOnline(switchReset.linkEpoch, "host-b"))
        val readyHostB = coord.onEventStreamReady("cb", switchReset.linkEpoch)!!
        assertEquals(
            StartApprovalResult.Rejected(ApprovalDecisionResult.WRONG_HOST),
            coord.tryStartApproval(token2, allow = true, alwaysForSession = false, fromNotification = true, isKeyguardLocked = false),
        )
        assertTrue(readyHostB.connectionGen > switchReset.connectionGen)
    }

    @Test
    fun hostCancelDuringInFlightPreventsAlwaysAllowActivation() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val gen = setupOnline(coord)
        val token = (coord.registerIncomingRequest(approval("e1", "s1"), gen) as RegisterRequestResult.Show).token!!

        val entry = (coord.tryStartApproval(token, allow = true, alwaysForSession = true, fromNotification = false, isKeyguardLocked = false) as StartApprovalResult.Started).entry
        val cancelRes = coord.cancelByEventId("e1", gen)
        assertTrue(cancelRes.matched)
        assertEquals(token, cancelRes.tokenToCancel)
        assertTrue(cancelRes.snapshot.requests.isEmpty())

        // Entry was removed by cancelByEventId -> strictly ignored, never activates always-allow.
        val lateSuccess = coord.finishApproval(entry, ApprovalRpcOutcome.EXPLICIT_CONFIRMED)
        assertTrue(lateSuccess is FinishApprovalResult.StaleIgnored)
        assertFalse("s1" in coord.snapshot().autoApproveSessions)
    }

    @Test
    fun autoApproveFailureRollsBackAndDisconnectReturnsOnlyPendingToken() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val gen = setupOnline(coord, hostId = "host-a")

        // First approval enables always-allow only after explicit confirmation.
        val t1 = (coord.registerIncomingRequest(approval("e1", "s1"), gen) as RegisterRequestResult.Show).token!!
        val e1 = (coord.tryStartApproval(t1, allow = true, alwaysForSession = true, fromNotification = false, isKeyguardLocked = false) as StartApprovalResult.Started).entry
        coord.finishApproval(e1, ApprovalRpcOutcome.EXPLICIT_CONFIRMED)
        assertTrue("s1" in coord.snapshot().autoApproveSessions)

        // Second approval in same session triggers AutoApprove.
        val reg2 = coord.registerIncomingRequest(approval("e2", "s1"), gen)
        assertTrue(reg2 is RegisterRequestResult.AutoApprove)
        val t2 = (reg2 as RegisterRequestResult.AutoApprove).token
        val e2 = (coord.tryStartAutoApproval(t2) as StartApprovalResult.Started).entry

        // Auto-approve RPC fails -> rolls back auto-allow and keeps e2 pending for manual review.
        val fail2 = coord.finishApproval(e2, ApprovalRpcOutcome.EXPLICIT_FAILED) as FinishApprovalResult.Failed
        assertTrue(fail2.revertedAutoApprove)
        assertTrue(fail2.keepNotification)
        assertFalse("s1" in fail2.snapshot.autoApproveSessions)
        assertEquals(1, fail2.snapshot.requests.size)

        // Next approval must show manually.
        val reg3 = coord.registerIncomingRequest(approval("e3", "s1"), gen)
        assertTrue(reg3 is RegisterRequestResult.Show)

        // Enable again, then disconnect -> auto-allow cleared and ONLY retained pending t2 is returned for cancel.
        val t3 = (reg3 as RegisterRequestResult.Show).token!!
        val e3 = (coord.tryStartApproval(t3, allow = true, alwaysForSession = true, fromNotification = false, isKeyguardLocked = false) as StartApprovalResult.Started).entry
        coord.finishApproval(e3, ApprovalRpcOutcome.EXPLICIT_CONFIRMED)
        assertTrue("s1" in coord.snapshot().autoApproveSessions)

        val disc = coord.onDisconnectedOrCleared("host-a")
        assertTrue(coord.snapshot().autoApproveSessions.isEmpty())
        assertTrue(coord.snapshot().requests.isEmpty())
        assertFalse(coord.snapshot().linkOnline)
        assertEquals(listOf(t2), disc.tokensToCancel)
    }

    @Test
    fun disconnectWithNoPendingApprovalsReturnsEmptyCancelList() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val gen = setupOnline(coord, hostId = "host-a")
        val t1 = (coord.registerIncomingRequest(approval("e1", "s1"), gen) as RegisterRequestResult.Show).token!!
        val e1 = (coord.tryStartApproval(t1, allow = true, alwaysForSession = false, fromNotification = false, isKeyguardLocked = false) as StartApprovalResult.Started).entry
        coord.finishApproval(e1, ApprovalRpcOutcome.EXPLICIT_CONFIRMED)

        val disc = coord.onDisconnectedOrCleared("host-a")
        assertTrue(disc.tokensToCancel.isEmpty())
        assertTrue(coord.snapshot().requests.isEmpty())
        assertTrue(coord.snapshot().autoApproveSessions.isEmpty())
    }

    @Test
    fun notificationPolicyBlocksAlwaysAllowAndKeyguardLockedAndPreservesNonApprovalAndNextAndInterrupt() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val gen = setupOnline(coord, hostId = "host-a")
        val token = (coord.registerIncomingRequest(approval("e1", "s1"), gen) as RegisterRequestResult.Show).token!!

        // Notification cannot use always-allow.
        assertEquals(
            StartApprovalResult.Rejected(ApprovalDecisionResult.ALWAYS_ALLOW_DISALLOWED),
            coord.tryStartApproval(token, allow = true, alwaysForSession = true, fromNotification = true, isKeyguardLocked = false),
        )
        // Notification cannot execute while locked.
        assertEquals(
            StartApprovalResult.Rejected(ApprovalDecisionResult.LOCKED_KEYGUARD),
            coord.tryStartApproval(token, allow = true, alwaysForSession = false, fromNotification = true, isKeyguardLocked = true),
        )

        // Allowed notification actions exclude legacy always-allow.
        assertFalse(NotificationPrivacyPolicy.ACTION_ALWAYS_LEGACY in NotificationPrivacyPolicy.allowedApprovalNotificationActions)
        assertEquals(
            setOf(
                NotificationPrivacyPolicy.ACTION_ALLOW,
                NotificationPrivacyPolicy.ACTION_DENY,
                NotificationPrivacyPolicy.ACTION_MODIFY,
                NotificationPrivacyPolicy.ACTION_VIEW,
            ),
            NotificationPrivacyPolicy.allowedApprovalNotificationActions,
        )

        // API version gating (26-30 non-exported activity unlock fallback, 31+ setAuthenticationRequired).
        assertTrue(NotificationPrivacyPolicy.usesActivityUnlockFallback(26))
        assertTrue(NotificationPrivacyPolicy.usesActivityUnlockFallback(30))
        assertFalse(NotificationPrivacyPolicy.supportsActionAuthRequired(30))
        assertTrue(NotificationPrivacyPolicy.supportsActionAuthRequired(31))
        assertFalse(NotificationPrivacyPolicy.usesActivityUnlockFallback(31))
        assertTrue(NotificationPrivacyPolicy.requiresUnlockForAction(26))

        // Safe redacted summaries must exist for every alert kind.
        for (kind in NotificationAlertKind.entries) {
            val s = NotificationPrivacyPolicy.publicSummary(kind)
            assertTrue(s.title.isNotBlank())
            assertTrue(s.body.isNotBlank())
        }

        // Waterfall next client available only for active gen.
        assertEquals("c1", coord.nextClientForWaterfall(gen))
        assertNull(coord.nextClientForWaterfall(gen + 1))

        // Non-approval Ask request: wrong attemptId ignored, fail keeps it pending, success removes it.
        coord.registerIncomingRequest(ask("q-ev1", "s1"), gen)
        val nonStart1 = coord.tryStartNonApproval("q-ev1")
        assertEquals(ApprovalDecisionResult.ACCEPTED, nonStart1.result)
        assertNull(
            coord.finishNonApproval(
                "q-ev1",
                nonStart1.connectionGen,
                nonStart1.hostId!!,
                nonStart1.attemptId + 99L,
                succeeded = true,
            ),
        )
        assertTrue(coord.snapshot().requests.any { it.eventId == "q-ev1" })

        val afterFail = coord.finishNonApproval(
            "q-ev1",
            nonStart1.connectionGen,
            nonStart1.hostId!!,
            nonStart1.attemptId,
            succeeded = false,
        )!!
        assertTrue(afterFail.requests.any { it.eventId == "q-ev1" })

        val nonStart2 = coord.tryStartNonApproval("q-ev1")
        assertEquals(ApprovalDecisionResult.ACCEPTED, nonStart2.result)
        val afterOk = coord.finishNonApproval(
            "q-ev1",
            nonStart2.connectionGen,
            nonStart2.hostId!!,
            nonStart2.attemptId,
            succeeded = true,
        )!!
        assertFalse(afterOk.requests.any { it.eventId == "q-ev1" })

        // Interrupt validation.
        val validInterrupt = InterruptToken("host-a", gen, "s1")
        assertEquals(ApprovalDecisionResult.LOCKED_KEYGUARD, coord.validateInterrupt(validInterrupt, isKeyguardLocked = true))
        assertEquals(ApprovalDecisionResult.WRONG_HOST, coord.validateInterrupt(validInterrupt.copy(hostId = "host-b"), isKeyguardLocked = false))
        assertEquals(ApprovalDecisionResult.STALE_CONNECTION, coord.validateInterrupt(validInterrupt.copy(connectionGen = gen - 1), isKeyguardLocked = false))
        assertEquals(ApprovalDecisionResult.ACCEPTED, coord.validateInterrupt(validInterrupt, isKeyguardLocked = false))
    }

    @Test
    fun dispatcherNeverBuffersWhenNoConsumerIsAlive() {
        val dispatcher = NotificationActionDispatcher()
        val action = NotificationAction.Approve(
            token = ApprovalToken("host-a", 1L, "s1", "e1"),
            allow = true,
            alwaysForSession = false,
        )
        assertFalse(dispatcher.hasConsumer())
        assertEquals(ApprovalDecisionResult.NO_CONSUMER, dispatcher.dispatch(action))

        val received = AtomicInteger(0)
        val owner1 = dispatcher.register {
            received.incrementAndGet()
            ApprovalDecisionResult.ACCEPTED
        }
        // Previously dropped action must NOT replay upon registration.
        assertEquals(0, received.get())

        val owner2 = dispatcher.register {
            received.addAndGet(10)
            ApprovalDecisionResult.ACCEPTED
        }
        // Unregistering stale owner1 must not clear owner2.
        dispatcher.unregister(owner1)
        assertTrue(dispatcher.hasConsumer())
        assertEquals(ApprovalDecisionResult.ACCEPTED, dispatcher.dispatch(action))
        assertEquals(10, received.get())

        dispatcher.unregister(owner2)
        assertFalse(dispatcher.hasConsumer())
        assertEquals(ApprovalDecisionResult.NO_CONSUMER, dispatcher.dispatch(action))
    }

    @Test
    fun approvalTokensAndSlotAllocatorAvoidHashCollisions() {
        val t1 = ApprovalToken("a|b", 1L, "c", "e1")
        val t2 = ApprovalToken("a", 1L, "b|c", "e1")
        assertNotEquals(t1.stableKey(), t2.stableKey())
        assertNotEquals(t1.notificationTag(), t2.notificationTag())
        assertNotEquals(
            t1.actionUriString(NotificationPrivacyPolicy.ACTION_ALLOW),
            t2.actionUriString(NotificationPrivacyPolicy.ACTION_ALLOW),
        )

        val allocator = ApprovalSlotAllocator()
        val s1 = allocator.getOrAllocate(t1)
        val s1Again = allocator.getOrAllocate(t1)
        val s2 = allocator.getOrAllocate(t2)

        assertEquals(s1, s1Again)
        assertNotEquals(s1.notificationId, s2.notificationId)
        val codes = setOf(
            s1.allowRequestCode, s1.denyRequestCode, s1.viewRequestCode, s1.contentRequestCode,
            s2.allowRequestCode, s2.denyRequestCode, s2.viewRequestCode, s2.contentRequestCode,
        )
        assertEquals(8, codes.size)

        val drained = allocator.drainAll()
        assertEquals(2, drained.size)
        assertNull(allocator.get(t1))
        assertNull(allocator.get(t2))
    }
}
