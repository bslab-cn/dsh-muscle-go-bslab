package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickApprovalTest {
    @Test
    fun removingASessionInvalidatesDirectActionsAndPendingReceiptsOnlyForThatSession() {
        val coordinator = ApprovalCoordinator(initialGeneration = 100L)
        val link = coordinator.beginConnection("work")
        assertTrue(coordinator.markOnline(link.linkEpoch, "work"))
        val gen = coordinator.onEventStreamReady("client", link.linkEpoch)!!.connectionGen
        fun register(id: String, session: String): ApprovalToken {
            val req = HostRequest.Approval(id, session, "导出", "另存文件")
            return (coordinator.registerIncomingRequest(req, gen) as RegisterRequestResult.Show).token!!
        }
        val a = register("first", "one")
        val b = register("second", "one")
        val c = register("third", "two")
        val attempt = (coordinator.tryStartApproval(a, true, true, false, false) as StartApprovalResult.Started).entry
        assertTrue(coordinator.removeSession("one", gen - 1).isEmpty())
        assertEquals(setOf(a, b), coordinator.removeSession("one", gen).toSet())
        assertTrue(coordinator.finishApproval(attempt, ApprovalRpcOutcome.EXPLICIT_CONFIRMED) is FinishApprovalResult.StaleIgnored)
        assertTrue(coordinator.snapshot().autoApproveSessions.isEmpty())
        assertTrue(coordinator.tryStartApproval(b, true, false, true, false) is StartApprovalResult.Rejected)
        assertEquals(c, coordinator.tokenFor("third"))
        val state = listOf(item(QuickApprovalPhase.EXPIRED_OR_GONE, token = a), item(QuickApprovalPhase.IDLE, token = c))
        assertTrue(QuickApprovalPolicy.resolveSelection(state, a.stableKey(), null).isInvalidTarget)
        assertTrue(QuickApprovalPolicy.resolveSelection(state, null, a.stableKey()).isInvalidTarget)
        assertEquals(c, QuickApprovalPolicy.resolveSelection(state, null, null).activeItem?.token)
    }


    private fun token(hostId: String = "host-a", gen: Long = 10L, sessionId: String = "s1", eventId: String = "e1") =
        ApprovalToken(hostId, gen, sessionId, eventId)

    private fun item(
        phase: QuickApprovalPhase,
        draft: String = "先检查差异，不要直接改文件",
        verified: Boolean = false,
        promptSent: Boolean = false,
        token: ApprovalToken = token(),
    ) = QuickApprovalItem(
        token = token,
        hostName = "Mac Studio",
        sessionTitle = "主会话",
        tool = "bash",
        reason = "执行脚本",
        phase = phase,
        draftInstruction = draft,
        userVerifiedNotExecuted = verified,
        promptSent = promptSent,
    )

    @Test
    fun modifyRejectGuardBlocksLockedOfflineWrongHostStaleAndInvalidPhase() {
        val tok = token()
        val idle = item(QuickApprovalPhase.IDLE, token = tok)

        assertEquals(
            ModifyGuardResult.ALLOWED,
            QuickApprovalPolicy.canProceedModifyReject(idle, false, true, "host-a", 10L, tok),
        )
        assertEquals(
            ModifyGuardResult.LOCKED_KEYGUARD,
            QuickApprovalPolicy.canProceedModifyReject(idle, true, true, "host-a", 10L, tok),
        )
        assertEquals(
            ModifyGuardResult.OFFLINE,
            QuickApprovalPolicy.canProceedModifyReject(idle, false, false, "host-a", 10L, tok),
        )
        assertEquals(
            ModifyGuardResult.WRONG_HOST,
            QuickApprovalPolicy.canProceedModifyReject(idle, false, true, "host-b", 10L, tok),
        )
        assertEquals(
            ModifyGuardResult.STALE_CONNECTION,
            QuickApprovalPolicy.canProceedModifyReject(idle, false, true, "host-a", 11L, tok),
        )
        assertEquals(
            ModifyGuardResult.STALE_CONNECTION,
            QuickApprovalPolicy.canProceedModifyReject(idle, false, true, "host-a", 10L, token(eventId = "other")),
        )
        assertEquals(
            ModifyGuardResult.INVALID_PHASE,
            QuickApprovalPolicy.canProceedModifyReject(item(QuickApprovalPhase.SUBMITTING, token = tok), false, true, "host-a", 10L, tok),
        )
    }

    @Test
    fun modifyPromptRequiresConfirmedRejectOrManualVerificationAndBlocksDuplicatesOrBadSession() {
        val tok = token()

        // Disallowed phases before reject confirmation.
        listOf(
            QuickApprovalPhase.IDLE,
            QuickApprovalPhase.SUBMITTING,
            QuickApprovalPhase.CONFIRMED,
            QuickApprovalPhase.SUBMITTED_UNCONFIRMED,
            QuickApprovalPhase.FAILED,
            QuickApprovalPhase.EXPIRED_OR_GONE,
            QuickApprovalPhase.MODIFY_SENDING_PROMPT,
            QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED,
        ).forEach { phase ->
            assertEquals(
                ModifyGuardResult.INVALID_PHASE,
                QuickApprovalPolicy.canSendModifyPrompt(item(phase, token = tok), "新要求", false, true, "host-a", 10L, true),
            )
        }

        // Unconfirmed reject blocks until user explicitly checks verification.
        val unconfirmedUnchecked = item(QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED, verified = false, token = tok)
        assertFalse(unconfirmedUnchecked.canSendModifyPrompt)
        assertEquals(
            ModifyGuardResult.REJECT_NOT_CONFIRMED,
            QuickApprovalPolicy.canSendModifyPrompt(unconfirmedUnchecked, "新要求", false, true, "host-a", 10L, true),
        )

        val unconfirmedChecked = item(QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED, verified = true, token = tok)
        assertTrue(unconfirmedChecked.canSendModifyPrompt)
        assertEquals(
            ModifyGuardResult.ALLOWED,
            QuickApprovalPolicy.canSendModifyPrompt(unconfirmedChecked, "新要求", false, true, "host-a", 10L, true),
        )

        // Confirmed reject allows send; retry after prompt failure allows manual resend.
        val confirmed = item(QuickApprovalPhase.MODIFY_REJECT_CONFIRMED, token = tok)
        assertEquals(
            ModifyGuardResult.ALLOWED,
            QuickApprovalPolicy.canSendModifyPrompt(confirmed, "新要求", false, true, "host-a", 10L, true),
        )
        assertEquals(
            ModifyGuardResult.ALLOWED,
            QuickApprovalPolicy.canSendModifyPrompt(item(QuickApprovalPhase.MODIFY_PROMPT_FAILED, token = tok), "新要求", false, true, "host-a", 10L, true),
        )

        // Guard rails: blank, missing session, duplicate send, lock, offline, wrong host, stale gen.
        assertEquals(
            ModifyGuardResult.EMPTY_TEXT,
            QuickApprovalPolicy.canSendModifyPrompt(confirmed, "   ", false, true, "host-a", 10L, true),
        )
        assertEquals(
            ModifyGuardResult.SESSION_MISSING,
            QuickApprovalPolicy.canSendModifyPrompt(confirmed, "新要求", false, true, "host-a", 10L, false),
        )
        assertEquals(
            ModifyGuardResult.ALREADY_SENT,
            QuickApprovalPolicy.canSendModifyPrompt(item(QuickApprovalPhase.MODIFY_REJECT_CONFIRMED, promptSent = true, token = tok), "新要求", false, true, "host-a", 10L, true),
        )
        assertEquals(
            ModifyGuardResult.LOCKED_KEYGUARD,
            QuickApprovalPolicy.canSendModifyPrompt(confirmed, "新要求", true, true, "host-a", 10L, true),
        )
        assertEquals(
            ModifyGuardResult.OFFLINE,
            QuickApprovalPolicy.canSendModifyPrompt(confirmed, "新要求", false, false, "host-a", 10L, true),
        )
        assertEquals(
            ModifyGuardResult.WRONG_HOST,
            QuickApprovalPolicy.canSendModifyPrompt(confirmed, "新要求", false, true, "host-b", 10L, true),
        )
        assertEquals(
            ModifyGuardResult.STALE_CONNECTION,
            QuickApprovalPolicy.canSendModifyPrompt(confirmed, "新要求", false, true, "host-a", 99L, true),
        )
    }

    @Test
    fun unconfirmedReceiptRevertsAutoApproveAndAllowsReconnectRedeliveryWithoutSameGenResend() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val conn = coord.beginConnection("host-a")
        assertTrue(coord.markOnline(conn.linkEpoch, "host-a"))
        val gen1 = coord.onEventStreamReady("c1", conn.linkEpoch)!!.connectionGen

        // Enable always-allow via explicit confirmation.
        val t1 = (coord.registerIncomingRequest(HostRequest.Approval("e1", "s1", "bash", "ok"), gen1) as RegisterRequestResult.Show).token!!
        val e1 = (coord.tryStartApproval(t1, allow = true, alwaysForSession = true, fromNotification = false, isKeyguardLocked = false) as StartApprovalResult.Started).entry
        coord.finishApproval(e1, ApprovalRpcOutcome.EXPLICIT_CONFIRMED)
        assertTrue("s1" in coord.snapshot().autoApproveSessions)

        // Second approval auto-approves, but host returns empty/unconfirmed receipt.
        val t2 = (coord.registerIncomingRequest(HostRequest.Approval("e2", "s1", "bash", "cmd"), gen1) as RegisterRequestResult.AutoApprove).token
        val e2 = (coord.tryStartAutoApproval(t2) as StartApprovalResult.Started).entry
        val res = coord.finishApproval(e2, ApprovalRpcOutcome.SUBMITTED_UNCONFIRMED) as FinishApprovalResult.Succeeded
        assertFalse(res.confirmed)
        assertTrue(res.revertedAutoApprove)
        assertFalse("s1" in res.snapshot.autoApproveSessions)

        // Same generation must NOT blindly accept redelivery or duplicate submit.
        assertEquals(
            RegisterRequestResult.Ignored,
            coord.registerIncomingRequest(HostRequest.Approval("e2", "s1", "bash", "cmd"), gen1),
        )
        assertEquals(
            StartApprovalResult.Rejected(ApprovalDecisionResult.NOT_PENDING),
            coord.tryStartApproval(t2, allow = true, alwaysForSession = false, fromNotification = true, isKeyguardLocked = false),
        )

        // After reconnect / new event generation, host MAY redeliver still-pending e2.
        val gen2 = coord.onEventStreamReady("c2", conn.linkEpoch)!!.connectionGen
        val redelivered = coord.registerIncomingRequest(HostRequest.Approval("e2", "s1", "bash", "cmd"), gen2)
        assertTrue(redelivered is RegisterRequestResult.Show)
    }

    @Test
    fun modifyRejectEntryForcesDenyAndDoesNotAutoAllow() {
        val coord = ApprovalCoordinator(initialGeneration = 100L)
        val conn = coord.beginConnection("host-a")
        assertTrue(coord.markOnline(conn.linkEpoch, "host-a"))
        val gen = coord.onEventStreamReady("c1", conn.linkEpoch)!!.connectionGen

        val tok = (coord.registerIncomingRequest(HostRequest.Approval("e-mod", "s1", "bash", "rm"), gen) as RegisterRequestResult.Show).token!!
        val start = coord.tryStartApproval(
            token = tok,
            allow = true, // forced false when isModifyReject = true
            alwaysForSession = true,
            fromNotification = false,
            isKeyguardLocked = false,
            isModifyReject = true,
        ) as StartApprovalResult.Started
        assertFalse(start.entry.allow)
        assertFalse(start.entry.alwaysForSession)
        assertTrue(start.entry.isModifyReject)

        // Duplicate modify/deny click rejected while in flight.
        assertEquals(
            StartApprovalResult.Rejected(ApprovalDecisionResult.ALREADY_IN_FLIGHT),
            coord.tryStartApproval(tok, allow = false, alwaysForSession = false, fromNotification = true, isKeyguardLocked = false),
        )

        val done = coord.finishApproval(start.entry, ApprovalRpcOutcome.EXPLICIT_CONFIRMED) as FinishApprovalResult.Succeeded
        assertTrue(done.confirmed)
        assertFalse(done.enabledAlwaysAllow)
        assertTrue(done.snapshot.autoApproveSessions.isEmpty())
    }

    @Test
    fun countOnlyProgressAndDeduplicatedWidgetSummary() {
        assertTrue(QuickApprovalPolicy.isSafeProgressCountValid(2, 5))
        assertFalse(QuickApprovalPolicy.isSafeProgressCountValid(0, 0))
        assertFalse(QuickApprovalPolicy.isSafeProgressCountValid(6, 5))
        assertFalse(QuickApprovalPolicy.isSafeProgressCountValid(-1, 5))

        assertEquals("任务执行中 · 2/5", QuickApprovalPolicy.formatProgressTitle(2, 5))
        assertEquals("2/5", QuickApprovalPolicy.formatProgressShortChip(2, 5))
        assertEquals("已完成 2/5 项，解锁后打开应用查看详情", QuickApprovalPolicy.formatProgressBody(2, 5))
        assertEquals("任务执行中", QuickApprovalPolicy.formatProgressTitle(0, 0))
        assertEquals("运行中", QuickApprovalPolicy.formatProgressShortChip(0, 0))
        assertEquals("正在后台处理任务，解锁后打开应用查看详情", QuickApprovalPolicy.formatProgressBody(0, 0))

        assertEquals("待连接", QuickApprovalPolicy.buildWidgetStatusText(false, 2, 3))
        assertEquals("待审批 2 · 运行 1", QuickApprovalPolicy.buildWidgetStatusText(true, 1, 2))
        assertEquals("待审批 2", QuickApprovalPolicy.buildWidgetStatusText(true, 0, 2))
        assertEquals("运行中 3", QuickApprovalPolicy.buildWidgetStatusText(true, 3, 0))
        assertEquals("在线待命", QuickApprovalPolicy.buildWidgetStatusText(true, 0, 0))
    }

    @Test
    fun resolveSelectionNeverFallsBackToOtherTasksOrNewGeneration() {
        val oldGenTok = token(gen = 10L, eventId = "e1")
        val newGenTok = token(gen = 11L, eventId = "e1")
        val otherTok = token(gen = 11L, eventId = "e2")

        val newGenItem = item(QuickApprovalPhase.IDLE, token = newGenTok)
        val otherItem = item(QuickApprovalPhase.IDLE, token = otherTok)
        val confirmedItem = item(QuickApprovalPhase.CONFIRMED, token = token(gen = 11L, eventId = "e-done"))
        val expiredItem = item(QuickApprovalPhase.EXPIRED_OR_GONE, token = token(gen = 11L, eventId = "e-exp"))

        val feedItems = listOf(confirmedItem, newGenItem, expiredItem, otherItem)

        // Single-target mode: stale gen pointing to same eventId MUST be rejected as invalid.
        val staleGenSel = QuickApprovalPolicy.resolveSelection(
            items = feedItems,
            targetTokenKey = oldGenTok.stableKey(),
            selectedKey = oldGenTok.stableKey(),
        )
        assertTrue(staleGenSel.isInvalidTarget)
        assertEquals(null, staleGenSel.activeItem)
        assertTrue(staleGenSel.listItems.isEmpty())

        // Single-target mode: missing old card with other active tasks present MUST NOT show other tasks.
        val missingOldSel = QuickApprovalPolicy.resolveSelection(
            items = listOf(otherItem),
            targetTokenKey = token(gen = 10L, eventId = "e-old").stableKey(),
            selectedKey = null,
        )
        assertTrue(missingOldSel.isInvalidTarget)
        assertEquals(null, missingOldSel.activeItem)
        assertTrue(missingOldSel.listItems.isEmpty())

        // Invalid token sentinel always fails closed.
        val sentinelSel = QuickApprovalPolicy.resolveSelection(
            items = feedItems,
            targetTokenKey = QuickApprovalPolicy.INVALID_TOKEN_KEY,
            selectedKey = null,
        )
        assertTrue(sentinelSel.isInvalidTarget)
        assertEquals(null, sentinelSel.activeItem)
        assertTrue(sentinelSel.listItems.isEmpty())

        // Single-target mode with exact match shows only that one item (no switcher list).
        val exactSel = QuickApprovalPolicy.resolveSelection(
            items = feedItems,
            targetTokenKey = newGenTok.stableKey(),
            selectedKey = newGenTok.stableKey(),
        )
        assertFalse(exactSel.isInvalidTarget)
        assertEquals(newGenItem, exactSel.activeItem)
        assertEquals(listOf(newGenItem), exactSel.listItems)

        // Queue mode (widget): filters finished/expired items and picks first actionable when nothing selected.
        val queueInitial = QuickApprovalPolicy.resolveSelection(
            items = feedItems,
            targetTokenKey = null,
            selectedKey = null,
        )
        assertFalse(queueInitial.isInvalidTarget)
        assertEquals(listOf(newGenItem, otherItem), queueInitial.listItems)
        assertEquals(newGenItem, queueInitial.activeItem)

        // Queue mode: when previously selected item disappears, MUST NOT silently switch to another item.
        val queueMissingSelected = QuickApprovalPolicy.resolveSelection(
            items = listOf(otherItem),
            targetTokenKey = null,
            selectedKey = newGenTok.stableKey(),
        )
        assertTrue(queueMissingSelected.isInvalidTarget)
        assertEquals(null, queueMissingSelected.activeItem)
        assertEquals(listOf(otherItem), queueMissingSelected.listItems)
    }
}
