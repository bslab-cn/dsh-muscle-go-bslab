package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IslandVisibilityTest {

    private fun token(
        hostId: String = "host-a",
        gen: Long = 10L,
        sessionId: String = "s1",
        eventId: String = "e1",
    ) = ApprovalToken(hostId, gen, sessionId, eventId)

    private fun approvalItem(
        token: ApprovalToken = token(),
        phase: QuickApprovalPhase = QuickApprovalPhase.IDLE,
    ) = QuickApprovalItem(
        token = token,
        hostName = "Mac",
        sessionTitle = "敏感标题不应外泄",
        tool = "bash",
        reason = "敏感原因不应外泄",
        phase = phase,
    )

    private fun feed(
        hasActiveConsumer: Boolean = true,
        linkOnline: Boolean = true,
        hostId: String? = "host-a",
        gen: Long = 10L,
        items: List<QuickApprovalItem> = emptyList(),
    ) = QuickApprovalFeedState(
        hasActiveConsumer = hasActiveConsumer,
        linkOnline = linkOnline,
        hostName = "Mac",
        hostId = hostId,
        connectionGen = gen,
        items = items,
    )

    private fun progress(
        hostId: String = "host-a",
        gen: Long = 10L,
        sessionId: String = "s1",
        done: Int = 1,
        total: Int = 4,
    ) = IslandTaskSnapshot(
        key = IslandTaskKey(hostId = hostId, connectionGen = gen, sessionId = sessionId),
        done = done,
        total = total,
    )

    @Test
    fun clampOffsetBoundsAndDefault() {
        assertEquals(4, ISLAND_OFFSET_DEFAULT_DP)
        assertEquals(0, clampIslandOffsetDp(-12))
        assertEquals(0, clampIslandOffsetDp(0))
        assertEquals(36, clampIslandOffsetDp(36))
        assertEquals(72, clampIslandOffsetDp(72))
        assertEquals(72, clampIslandOffsetDp(120))
    }

    @Test
    fun hidesWhenDisabledNoPermissionScreenOffLockedOfflineOrNoTask() {
        val activeFeed = feed(items = listOf(approvalItem()))
        val activeProgress = progress()

        assertNull(IslandVisibilityPolicy.resolve(false, true, true, true, activeFeed, activeProgress, IslandDismissState()).render)
        assertNull(IslandVisibilityPolicy.resolve(true, false, true, true, activeFeed, activeProgress, IslandDismissState()).render)
        assertNull(IslandVisibilityPolicy.resolve(true, true, false, true, activeFeed, activeProgress, IslandDismissState()).render)
        assertNull(IslandVisibilityPolicy.resolve(true, true, true, false, activeFeed, activeProgress, IslandDismissState()).render)
        assertNull(IslandVisibilityPolicy.resolve(true, true, true, true, feed(linkOnline = false, items = listOf(approvalItem())), activeProgress, IslandDismissState()).render)
        assertNull(IslandVisibilityPolicy.resolve(true, true, true, true, feed(hasActiveConsumer = false, items = listOf(approvalItem())), activeProgress, IslandDismissState()).render)
        assertNull(IslandVisibilityPolicy.resolve(true, true, true, true, feed(items = emptyList()), null, IslandDismissState()).render)
    }

    @Test
    fun ignoresMismatchedHostStaleGenAndNonActionableApprovals() {
        val mismatchedHost = approvalItem(token = token(hostId = "host-b", gen = 10L))
        val staleGen = approvalItem(token = token(hostId = "host-a", gen = 9L))
        val invalidToken = approvalItem(token = token(eventId = " "))
        val submitting = approvalItem(token = token(eventId = "e-sub"), phase = QuickApprovalPhase.SUBMITTING)
        val confirmed = approvalItem(token = token(eventId = "e-ok"), phase = QuickApprovalPhase.CONFIRMED)
        val expired = approvalItem(token = token(eventId = "e-exp"), phase = QuickApprovalPhase.EXPIRED_OR_GONE)

        val badFeed = feed(items = listOf(mismatchedHost, staleGen, invalidToken, submitting, confirmed, expired))
        assertTrue(IslandVisibilityPolicy.eligibleApprovals(badFeed).isEmpty())

        // Progress from wrong host or stale gen is ignored too.
        assertNull(IslandVisibilityPolicy.resolve(true, true, true, true, badFeed, progress(hostId = "host-b"), IslandDismissState()).render)
        assertNull(IslandVisibilityPolicy.resolve(true, true, true, true, badFeed, progress(gen = 9L), IslandDismissState()).render)

        // Valid FAILED approval remains actionable (retryable).
        val failed = approvalItem(token = token(eventId = "e-fail"), phase = QuickApprovalPhase.FAILED)
        val res = IslandVisibilityPolicy.resolve(true, true, true, true, feed(items = listOf(failed)), null, IslandDismissState())
        assertEquals(IslandTargetKind.APPROVAL, res.render?.kind)
        assertEquals(1, res.render?.pending)
        assertEquals(failed.token, res.render?.primaryApprovalToken)
    }

    @Test
    fun approvalTakesPriorityEvenWithoutProgressAndNormalizesInvalidProgressCounts() {
        val tok = token(eventId = "e-urgent")
        val f = feed(items = listOf(approvalItem(tok)))

        val approvalOnly = IslandVisibilityPolicy.resolve(true, true, true, true, f, null, IslandDismissState()).render!!
        assertEquals(IslandTargetKind.APPROVAL, approvalOnly.kind)
        assertEquals(0, approvalOnly.done)
        assertEquals(0, approvalOnly.total)
        assertEquals(1, approvalOnly.pending)
        assertEquals(tok, approvalOnly.primaryApprovalToken)

        val withBadCounts = IslandVisibilityPolicy.resolve(true, true, true, true, f, progress(done = 8, total = 3), IslandDismissState()).render!!
        assertEquals(IslandTargetKind.APPROVAL, withBadCounts.kind)
        assertEquals(0, withBadCounts.done)
        assertEquals(0, withBadCounts.total)
        assertEquals(1, withBadCounts.pending)
    }

    @Test
    fun dismissSuppressesCountUpdatesAndRestoresOnNewTaskApprovalOrReconnect() {
        // Progress dismiss: count changes do NOT re-show, switching task or reconnecting DOES.
        val p1 = progress(sessionId = "s1", gen = 10L, done = 1, total = 4)
        val shownP1 = IslandVisibilityPolicy.resolve(true, true, true, true, feed(), p1, IslandDismissState())
        assertEquals(IslandTargetKind.PROGRESS, shownP1.render?.kind)

        val dismissedP1 = IslandVisibilityPolicy.dismissCurrent(shownP1.render, shownP1.dismiss)
        val p1Advanced = IslandVisibilityPolicy.resolve(true, true, true, true, feed(), progress(sessionId = "s1", gen = 10L, done = 3, total = 4), dismissedP1)
        assertNull(p1Advanced.render)

        // Lock/unlock preserves dismissed state for the same task.
        val whileLocked = IslandVisibilityPolicy.resolve(true, true, false, false, feed(), p1, p1Advanced.dismiss)
        assertNull(whileLocked.render)
        val afterUnlock = IslandVisibilityPolicy.resolve(true, true, true, true, feed(), p1, whileLocked.dismiss)
        assertNull(afterUnlock.render)

        // Switching task restores display.
        val p2 = progress(sessionId = "s2", gen = 10L, done = 0, total = 2)
        val shownP2 = IslandVisibilityPolicy.resolve(true, true, true, true, feed(), p2, afterUnlock.dismiss)
        assertEquals(IslandTargetKind.PROGRESS, shownP2.render?.kind)
        assertEquals("s2", shownP2.render?.taskKey?.sessionId)

        // Reconnect (new connectionGen) restores display even for same sessionId.
        val reconnected = IslandVisibilityPolicy.resolve(true, true, true, true, feed(gen = 11L), progress(sessionId = "s1", gen = 11L, done = 1, total = 4), dismissedP1)
        assertEquals(IslandTargetKind.PROGRESS, reconnected.render?.kind)
        assertEquals(11L, reconnected.render?.taskKey?.connectionGen)

        // Approval dismiss: stays hidden even when progress changes; new approval wakes it targeting the new token only.
        val tokA = token(eventId = "eA")
        val tokB = token(eventId = "eB")
        val feedA = feed(items = listOf(approvalItem(tokA)))
        val shownA = IslandVisibilityPolicy.resolve(true, true, true, true, feedA, p1, IslandDismissState())
        val dismissedA = IslandVisibilityPolicy.dismissCurrent(shownA.render, shownA.dismiss)
        val stillHiddenA = IslandVisibilityPolicy.resolve(true, true, true, true, feedA, progress(done = 2, total = 4), dismissedA)
        assertNull(stillHiddenA.render)

        val feedAB = feed(items = listOf(approvalItem(tokA), approvalItem(tokB)))
        val wokenB = IslandVisibilityPolicy.resolve(true, true, true, true, feedAB, progress(done = 2, total = 4), stillHiddenA.dismiss)
        assertNotNull(wokenB.render)
        assertEquals(IslandTargetKind.APPROVAL, wokenB.render?.kind)
        assertEquals(tokB, wokenB.render?.primaryApprovalToken)
        assertEquals(2, wokenB.render?.pending)

        // Once approval A clears, progress for s1 becomes visible again if A was the only pending approval.
        val afterACleared = IslandVisibilityPolicy.resolve(true, true, true, true, feed(items = emptyList()), progress(done = 2, total = 4), stillHiddenA.dismiss)
        assertEquals(IslandTargetKind.PROGRESS, afterACleared.render?.kind)
        assertEquals(2, afterACleared.render?.done)
    }

    @Test
    fun clickRevalidationPreventsFallingIntoNextApprovalOrStaleTarget() {
        val tokA = token(eventId = "eA")
        val tokB = token(eventId = "eB")
        val feedA = feed(items = listOf(approvalItem(tokA)))
        val renderedA = IslandVisibilityPolicy.resolve(true, true, true, true, feedA, null, IslandDismissState()).render!!

        // Valid click opens exact token A.
        assertEquals(
            IslandClickAction.OpenApproval(tokA),
            IslandVisibilityPolicy.resolveClickAction(renderedA, true, true, true, true, feedA, null),
        )

        // If A disappeared and only B remains, clicking the stale snapshot MUST NOT open B.
        val feedOnlyB = feed(items = listOf(approvalItem(tokB)))
        assertEquals(
            IslandClickAction.None,
            IslandVisibilityPolicy.resolveClickAction(renderedA, true, true, true, true, feedOnlyB, null),
        )

        // If locked, permission revoked, or disabled at click time, refuse navigation.
        assertEquals(IslandClickAction.None, IslandVisibilityPolicy.resolveClickAction(renderedA, false, true, true, true, feedA, null))
        assertEquals(IslandClickAction.None, IslandVisibilityPolicy.resolveClickAction(renderedA, true, false, true, true, feedA, null))
        assertEquals(IslandClickAction.None, IslandVisibilityPolicy.resolveClickAction(renderedA, true, true, false, true, feedA, null))
        assertEquals(IslandClickAction.None, IslandVisibilityPolicy.resolveClickAction(renderedA, true, true, true, false, feedA, null))

        // Progress click requires matching hostId, connectionGen, and sessionId.
        val p1 = progress(sessionId = "s1", gen = 10L)
        val renderedP1 = IslandVisibilityPolicy.resolve(true, true, true, true, feed(), p1, IslandDismissState()).render!!
        assertEquals(
            IslandClickAction.OpenProgress("host-a", "s1"),
            IslandVisibilityPolicy.resolveClickAction(renderedP1, true, true, true, true, feed(), p1),
        )
        assertEquals(
            IslandClickAction.None,
            IslandVisibilityPolicy.resolveClickAction(renderedP1, true, true, true, true, feed(), progress(sessionId = "s2", gen = 10L)),
        )
        assertEquals(
            IslandClickAction.None,
            IslandVisibilityPolicy.resolveClickAction(renderedP1, true, true, true, true, feed(gen = 11L), progress(sessionId = "s1", gen = 11L)),
        )
    }

    @Test
    fun hidesAndBlocksClickWhileAppIsVisibleThenRestoresAfterReturningBackground() {
        val tokA = token(eventId = "eA")
        val feedA = feed(items = listOf(approvalItem(tokA)))
        val p1 = progress(sessionId = "s1", gen = 10L)

        // App visible hides both approval and progress capsules and blocks clicks.
        val whileVisible = IslandVisibilityPolicy.resolve(
            enabled = true,
            allowed = true,
            screenOn = true,
            unlocked = true,
            feed = feedA,
            progress = p1,
            dismiss = IslandDismissState(),
            appVisible = true,
        )
        assertNull(whileVisible.render)

        val renderedA = IslandVisibilityPolicy.resolve(
            enabled = true,
            allowed = true,
            screenOn = true,
            unlocked = true,
            feed = feedA,
            progress = p1,
            dismiss = IslandDismissState(),
            appVisible = false,
        ).render!!
        assertEquals(
            IslandClickAction.None,
            IslandVisibilityPolicy.resolveClickAction(
                clicked = renderedA,
                enabled = true,
                allowed = true,
                screenOn = true,
                unlocked = true,
                feed = feedA,
                progress = p1,
                appVisible = true,
            ),
        )

        // Dismissed state is preserved across app foreground/background, and stale keys are pruned when cleared in-app.
        val dismissedA = IslandVisibilityPolicy.dismissCurrent(renderedA, IslandDismissState())
        val stillHiddenInBg = IslandVisibilityPolicy.resolve(
            enabled = true,
            allowed = true,
            screenOn = true,
            unlocked = true,
            feed = feedA,
            progress = p1,
            dismiss = dismissedA,
            appVisible = false,
        )
        // A dismissed approval still takes precedence until it leaves the queue.
        assertNull(stillHiddenInBg.render)
        assertEquals(dismissedA.approvalTokenKeys, stillHiddenInBg.dismiss.approvalTokenKeys)

        val prunedWhileVisible = IslandVisibilityPolicy.resolve(
            enabled = true,
            allowed = true,
            screenOn = true,
            unlocked = true,
            feed = feed(items = emptyList()),
            progress = p1,
            dismiss = stillHiddenInBg.dismiss,
            appVisible = true,
        )
        assertNull(prunedWhileVisible.render)
        assertTrue(prunedWhileVisible.dismiss.approvalTokenKeys.isEmpty())

        // After returning to background with an active undismissed task, capsule restores.
        val restored = IslandVisibilityPolicy.resolve(
            enabled = true,
            allowed = true,
            screenOn = true,
            unlocked = true,
            feed = feed(items = emptyList()),
            progress = p1,
            dismiss = prunedWhileVisible.dismiss,
            appVisible = false,
        )
        assertEquals(IslandTargetKind.PROGRESS, restored.render?.kind)
        assertEquals("s1", restored.render?.taskKey?.sessionId)
    }

    @Test
    fun gestureIdentityGuardsOpenAndDismissAcrossTargetSwitchesAndCountUpdates() {
        val tokA = token(eventId = "eA")
        val tokB = token(eventId = "eB")
        val feedA = feed(items = listOf(approvalItem(tokA)))
        val feedAB = feed(items = listOf(approvalItem(tokA), approvalItem(tokB)))
        val feedB = feed(items = listOf(approvalItem(tokB)))

        val stateA = IslandVisibilityPolicy.resolve(true, true, true, true, feedA, null, IslandDismissState()).render!!
        val stateAWithB = IslandVisibilityPolicy.resolve(true, true, true, true, feedAB, null, IslandDismissState()).render!!
        val stateB = IslandVisibilityPolicy.resolve(true, true, true, true, feedB, null, IslandDismissState()).render!!

        val p1 = progress(sessionId = "s1", gen = 10L, done = 1, total = 4)
        val p1Advanced = progress(sessionId = "s1", gen = 10L, done = 3, total = 4)
        val p2 = progress(sessionId = "s2", gen = 10L, done = 0, total = 2)
        val stateP1 = IslandVisibilityPolicy.resolve(true, true, true, true, feed(), p1, IslandDismissState()).render!!
        val stateP1Advanced = IslandVisibilityPolicy.resolve(true, true, true, true, feed(), p1Advanced, IslandDismissState()).render!!
        val stateP2 = IslandVisibilityPolicy.resolve(true, true, true, true, feed(), p2, IslandDismissState()).render!!

        // Identity matching rules.
        assertTrue(IslandVisibilityPolicy.sameTargetIdentity(stateA, stateAWithB))
        assertTrue(!IslandVisibilityPolicy.sameTargetIdentity(stateA, stateB))
        assertTrue(!IslandVisibilityPolicy.sameTargetIdentity(stateA, stateP1))
        assertTrue(IslandVisibilityPolicy.sameTargetIdentity(stateP1, stateP1Advanced))
        assertTrue(!IslandVisibilityPolicy.sameTargetIdentity(stateP1, stateP2))
        assertTrue(!IslandVisibilityPolicy.sameTargetIdentity(null, stateA))

        // DOWN-A then B replaces A -> MUST NOT open B or dismiss B.
        assertEquals(
            IslandClickAction.None,
            IslandVisibilityPolicy.resolveGestureClickAction(
                pressedSnapshot = stateA,
                current = stateB,
                enabled = true,
                allowed = true,
                screenOn = true,
                unlocked = true,
                feed = feedB,
                progress = null,
            ),
        )
        val dismissAfterSwitch = IslandVisibilityPolicy.dismissGestureTarget(
            pressedSnapshot = stateA,
            current = stateB,
            dismiss = IslandDismissState(),
        )
        assertTrue(dismissAfterSwitch.approvalTokenKeys.isEmpty())

        // DOWN-A then B arrives alongside A (primary still A): click opens A, long-press dismisses ONLY A so B remains visible.
        assertEquals(
            IslandClickAction.OpenApproval(tokA),
            IslandVisibilityPolicy.resolveGestureClickAction(
                pressedSnapshot = stateA,
                current = stateAWithB,
                enabled = true,
                allowed = true,
                screenOn = true,
                unlocked = true,
                feed = feedAB,
                progress = null,
            ),
        )
        val dismissOnlyA = IslandVisibilityPolicy.dismissGestureTarget(
            pressedSnapshot = stateA,
            current = stateAWithB,
            dismiss = IslandDismissState(),
        )
        val afterDismissA = IslandVisibilityPolicy.resolve(true, true, true, true, feedAB, null, dismissOnlyA)
        assertEquals(IslandTargetKind.APPROVAL, afterDismissA.render?.kind)
        assertEquals(tokB, afterDismissA.render?.primaryApprovalToken)

        // Normal progress count updates keep both tap and long-press working.
        assertEquals(
            IslandClickAction.OpenProgress("host-a", "s1"),
            IslandVisibilityPolicy.resolveGestureClickAction(
                pressedSnapshot = stateP1,
                current = stateP1Advanced,
                enabled = true,
                allowed = true,
                screenOn = true,
                unlocked = true,
                feed = feed(),
                progress = p1Advanced,
            ),
        )
        val dismissP1 = IslandVisibilityPolicy.dismissGestureTarget(
            pressedSnapshot = stateP1,
            current = stateP1Advanced,
            dismiss = IslandDismissState(),
        )
        assertEquals(p1.key, dismissP1.taskKey)

        // Switching progress session or from progress to approval blocks stale gesture.
        assertEquals(
            IslandClickAction.None,
            IslandVisibilityPolicy.resolveGestureClickAction(
                pressedSnapshot = stateP1,
                current = stateP2,
                enabled = true,
                allowed = true,
                screenOn = true,
                unlocked = true,
                feed = feed(),
                progress = p2,
            ),
        )
        assertEquals(
            IslandClickAction.None,
            IslandVisibilityPolicy.resolveGestureClickAction(
                pressedSnapshot = stateP1,
                current = stateA,
                enabled = true,
                allowed = true,
                screenOn = true,
                unlocked = true,
                feed = feedA,
                progress = p1,
            ),
        )
        assertNull(
            IslandVisibilityPolicy.dismissGestureTarget(
                pressedSnapshot = stateP1,
                current = stateP2,
                dismiss = IslandDismissState(),
            ).taskKey,
        )
        assertEquals(
            IslandClickAction.None,
            IslandVisibilityPolicy.resolveGestureClickAction(
                pressedSnapshot = stateA,
                current = stateA,
                enabled = true,
                allowed = true,
                screenOn = true,
                unlocked = true,
                feed = feedA,
                progress = null,
                appVisible = true,
            ),
        )
    }
}
