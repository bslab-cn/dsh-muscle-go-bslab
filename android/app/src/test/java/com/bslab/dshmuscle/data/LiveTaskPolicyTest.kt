package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTaskPolicyTest {

    @Test
    fun promotedOngoingRequiresAllAndroid16Conditions() {
        fun allowed(
            sdkInt: Int = 36,
            isSelectedActiveTask: Boolean = true,
            hostId: String = "host-a",
            connectionGen: Long = 10L,
            expectedCurrentGen: Long = 10L,
            sessionId: String = "s1",
            done: Int = 1,
            total: Int = 4,
            localCapsuleActive: Boolean = false,
            usingVivoAtomic: Boolean = false,
            systemCanPostPromoted: Boolean = true,
        ) = LiveTaskPolicy.shouldRequestPromotedOngoing(
            sdkInt = sdkInt,
            isSelectedActiveTask = isSelectedActiveTask,
            hostId = hostId,
            connectionGen = connectionGen,
            expectedCurrentGen = expectedCurrentGen,
            sessionId = sessionId,
            done = done,
            total = total,
            localCapsuleActive = localCapsuleActive,
            usingVivoAtomic = usingVivoAtomic,
            systemCanPostPromoted = systemCanPostPromoted,
        )

        assertTrue(allowed())
        assertEquals("android.requestPromotedOngoing", EXTRA_REQUEST_PROMOTED_ONGOING_KEY)
        assertEquals("1/4", LiveTaskPolicy.formatShortCriticalText(1, 4))
        assertEquals("", LiveTaskPolicy.formatShortCriticalText(5, 4))

        assertFalse(allowed(sdkInt = 35))
        assertFalse(allowed(isSelectedActiveTask = false))
        assertFalse(allowed(hostId = " "))
        assertFalse(allowed(connectionGen = 0L, expectedCurrentGen = 0L))
        assertFalse(allowed(connectionGen = 9L, expectedCurrentGen = 10L))
        assertFalse(allowed(sessionId = ""))
        assertFalse(allowed(done = 0, total = 0))
        assertFalse(allowed(done = 4, total = 4))
        assertFalse(allowed(done = 5, total = 4))
        assertFalse(allowed(done = -1, total = 4))
        assertFalse(allowed(localCapsuleActive = true))
        assertFalse(allowed(usingVivoAtomic = true))
        assertFalse(allowed(systemCanPostPromoted = false))
    }

    @Test
    fun trackerEnforcesIndependentStaleGenNormalizesCountsAndResetsPerOwner() {
        val tracker = LiveTaskStateTracker()

        assertEquals(LiveTaskUpdateOutcome.IgnoredStale, tracker.update("host-a", 0L, "s1", 1, 3, true))
        assertNull(tracker.currentSnapshot())

        val accepted = tracker.update("host-a", 10L, "s1", 5, 3, true) as LiveTaskUpdateOutcome.Accepted
        assertEquals(LiveTaskSnapshot("host-a", 10L, "s1", 0, 0, true), accepted.snapshot)
        assertEquals(10L, tracker.currentGen())

        // Stale gen cannot overwrite active snapshot.
        assertEquals(LiveTaskUpdateOutcome.IgnoredStale, tracker.update("host-a", 9L, "s2", 1, 2, true))
        assertEquals("s1", tracker.currentSnapshot()?.sessionId)

        // Valid unselected update overwrites snapshot with selected = false.
        val bg = tracker.update("host-a", 10L, "s-bg", 2, 5, false) as LiveTaskUpdateOutcome.Accepted
        assertEquals(LiveTaskSnapshot("host-a", 10L, "s-bg", 2, 5, false), bg.snapshot)

        // Invalid key on current/newer gen clears previous snapshot and advances watermark.
        val clearedInvalid = tracker.update("", 11L, "s3", 1, 2, true) as LiveTaskUpdateOutcome.ClearedInvalid
        assertEquals(11L, clearedInvalid.currentGen)
        assertNull(tracker.currentSnapshot())

        // Stale clear rejected; valid clear keeps watermark so older callback stays blocked.
        assertFalse(tracker.clear(expectedGen = 10L))
        assertFalse(tracker.clear(expectedGen = 0L))
        assertTrue(tracker.clear(expectedGen = 11L))
        assertEquals(LiveTaskUpdateOutcome.IgnoredStale, tracker.update("host-a", 10L, "s1", 1, 2, true))

        // Unconditional clear (e.g. LinkService.onDestroy) clears active task without lowering watermark.
        tracker.update("host-a", 12L, "s4", 1, 2, true)
        assertTrue(tracker.clear(expectedGen = null))
        assertNull(tracker.currentSnapshot())
        assertTrue(tracker.isStaleGen(11L))

        // Owner switch resets watermark so a new AppViewModel is never blocked by prior owner.
        tracker.resetForNewOwner()
        assertEquals(0L, tracker.currentGen())
        val newOwner = tracker.update("host-b", 5L, "s-new", 1, 4, true) as LiveTaskUpdateOutcome.Accepted
        assertEquals(LiveTaskSnapshot("host-b", 5L, "s-new", 1, 4, true), newOwner.snapshot)
    }

    @Test
    fun systemSummaryDistinguishesEveryStateHonestly() {
        fun status(
            allowed: Boolean = true,
            channel: Boolean = true,
            sdkInt: Int = 36,
            canPromote: Boolean = true,
            active: Boolean = true,
            promotable: Boolean = false,
            promoted: Boolean = false,
        ) = LiveTaskPolicy.classifySystemSummary(allowed, channel, sdkInt, canPromote, active, promotable, promoted)

        assertEquals(SystemLiveTaskStatus.PERMISSION_DENIED, status(allowed = false))
        assertEquals(SystemLiveTaskStatus.CHANNEL_DISABLED, status(channel = false))
        assertEquals(SystemLiveTaskStatus.UNSUPPORTED_OS, status(sdkInt = 35))
        assertEquals(SystemLiveTaskStatus.PROMOTED_DISALLOWED, status(canPromote = false))
        assertEquals(SystemLiveTaskStatus.NO_ACTIVE_NOTIFICATION, status(active = false))
        assertEquals(SystemLiveTaskStatus.PROMOTED_ACTIVE, status(promotable = true, promoted = true))
        assertEquals(SystemLiveTaskStatus.PROMOTABLE_PENDING, status(promotable = true, promoted = false))
        assertEquals(SystemLiveTaskStatus.PLAIN_ONLY, status(promotable = false, promoted = false))

        val noActiveText = LiveTaskPolicy.formatSystemSummary(SystemLiveTaskStatus.NO_ACTIVE_NOTIFICATION)
        assertFalse(noActiveText.contains("已上岛"))
        assertFalse(noActiveText.contains("正在展示"))
        val pendingText = LiveTaskPolicy.formatSystemSummary(SystemLiveTaskStatus.PROMOTABLE_PENDING)
        assertFalse(pendingText.contains("已上岛"))
        assertFalse(pendingText.contains("正在展示"))
        assertTrue(pendingText.contains("仍为普通通知"))
        // The system flag confirms promotion, not the rendering of a specific status-bar surface.
        val promotedText = LiveTaskPolicy.formatSystemSummary(SystemLiveTaskStatus.PROMOTED_ACTIVE)
        assertTrue(promotedText.contains("标记为实时更新"))
        assertFalse(promotedText.contains("正在展示"))
        assertFalse(promotedText.contains("已上岛"))
    }

    @Test
    fun scopedInterruptChecksHostGenSessionRoundAndKeyguard() {
        val snap = LiveTaskSnapshot(
            hostId = "host-a",
            connectionGen = 10L,
            sessionId = "s1",
            done = 1,
            total = 4,
            selected = true,
        )
        val validToken = InterruptToken(
            hostId = "host-a",
            connectionGen = 10L,
            sessionId = "s1",
            runStartedAtMs = 1_000L,
        )

        // Exact match accepted (both with and without explicit expectedStartedAtMs).
        assertEquals(
            ApprovalDecisionResult.ACCEPTED,
            LiveTaskPolicy.validateScopedInterrupt(
                token = validToken,
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
                expectedStartedAtMs = 1_000L,
            ),
        )
        assertEquals(
            ApprovalDecisionResult.ACCEPTED,
            LiveTaskPolicy.validateScopedInterrupt(
                token = validToken,
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )

        // Lockscreen / offline / base failure always wins.
        assertEquals(
            ApprovalDecisionResult.LOCKED_KEYGUARD,
            LiveTaskPolicy.validateScopedInterrupt(
                token = validToken,
                baseValidation = ApprovalDecisionResult.LOCKED_KEYGUARD,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )
        assertEquals(
            ApprovalDecisionResult.NO_ACTIVE_CONNECTION,
            LiveTaskPolicy.validateScopedInterrupt(
                token = validToken,
                baseValidation = ApprovalDecisionResult.NO_ACTIVE_CONNECTION,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )

        // Invalid token and missing active state rejected.
        assertEquals(
            ApprovalDecisionResult.INVALID_TOKEN,
            LiveTaskPolicy.validateScopedInterrupt(
                token = InterruptToken("host-a", 10L, " "),
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )
        assertEquals(
            ApprovalDecisionResult.NOT_PENDING,
            LiveTaskPolicy.validateScopedInterrupt(
                token = validToken,
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = null,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )
        assertEquals(
            ApprovalDecisionResult.NOT_PENDING,
            LiveTaskPolicy.validateScopedInterrupt(
                token = validToken,
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "",
                currentLiveStartedAtMs = 1_000L,
            ),
        )
        assertEquals(
            ApprovalDecisionResult.NOT_PENDING,
            LiveTaskPolicy.validateScopedInterrupt(
                token = validToken,
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 0L,
            ),
        )

        // Wrong host and reconnected generation rejected.
        assertEquals(
            ApprovalDecisionResult.WRONG_HOST,
            LiveTaskPolicy.validateScopedInterrupt(
                token = InterruptToken("host-b", 10L, "s1", runStartedAtMs = 1_000L),
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )
        assertEquals(
            ApprovalDecisionResult.STALE_CONNECTION,
            LiveTaskPolicy.validateScopedInterrupt(
                token = InterruptToken("host-a", 9L, "s1", runStartedAtMs = 1_000L),
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )

        // Cross-session on the same host and generation rejected (snapshot or ViewModel mismatch).
        assertEquals(
            ApprovalDecisionResult.SESSION_MISMATCH,
            LiveTaskPolicy.validateScopedInterrupt(
                token = InterruptToken("host-a", 10L, "s-old", runStartedAtMs = 1_000L),
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )
        assertEquals(
            ApprovalDecisionResult.SESSION_MISMATCH,
            LiveTaskPolicy.validateScopedInterrupt(
                token = validToken,
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "s2",
                currentLiveStartedAtMs = 1_000L,
            ),
        )

        // Missing run timestamp fails closed even when expectedStartedAtMs is omitted.
        assertEquals(
            ApprovalDecisionResult.STALE_CONNECTION,
            LiveTaskPolicy.validateScopedInterrupt(
                token = InterruptToken("host-a", 10L, "s1"),
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )

        // New round of the same host/gen/session rejected on first tap even without expectedStartedAtMs.
        assertEquals(
            ApprovalDecisionResult.STALE_CONNECTION,
            LiveTaskPolicy.validateScopedInterrupt(
                token = validToken,
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_001L,
            ),
        )

        // New round of the same session rejected when expectedStartedAtMs differs.
        assertEquals(
            ApprovalDecisionResult.STALE_CONNECTION,
            LiveTaskPolicy.validateScopedInterrupt(
                token = validToken,
                baseValidation = ApprovalDecisionResult.ACCEPTED,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_001L,
                expectedStartedAtMs = 1_000L,
            ),
        )
    }

    @Test
    fun interruptTokenIncludesPositiveRunRoundInUriAndKey() {
        val legacy = InterruptToken(hostId = "host-a", connectionGen = 10L, sessionId = "s1")
        val round1 = InterruptToken(hostId = "host-a", connectionGen = 10L, sessionId = "s1", runStartedAtMs = 1_000L)
        val round1Copy = InterruptToken(hostId = "host-a", connectionGen = 10L, sessionId = "s1", runStartedAtMs = 1_000L)
        val round2 = InterruptToken(hostId = "host-a", connectionGen = 10L, sessionId = "s1", runStartedAtMs = 1_001L)

        assertEquals(0L, legacy.runStartedAtMs)
        assertTrue(legacy.isValid)
        assertEquals(round1.stableKey(), round1Copy.stableKey())
        assertEquals(round1.actionUriString(), round1Copy.actionUriString())
        assertNotEquals(round1.stableKey(), round2.stableKey())
        assertNotEquals(round1.actionUriString(), round2.actionUriString())
        assertNotEquals(legacy.actionUriString(), round1.actionUriString())
        assertTrue(round1.stableKey().endsWith("|1000"))
        assertFalse(legacy.stableKey().endsWith("|0"))
    }

    @Test
    fun postInterruptClearRequiresExactHostGenSessionAndRound() {
        val run = LiveTaskRunKey(
            hostId = "host-a",
            connectionGen = 10L,
            sessionId = "s1",
            startedAtMs = 1_000L,
        )
        val snap = LiveTaskSnapshot("host-a", 10L, "s1", 1, 3, true)

        assertTrue(
            LiveTaskPolicy.shouldClearLiveProgressAfterInterrupt(
                expected = run,
                currentHostId = "host-a",
                currentConnectionGen = 10L,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )

        // Invalid expected key cannot clear.
        assertFalse(
            LiveTaskPolicy.shouldClearLiveProgressAfterInterrupt(
                expected = run.copy(startedAtMs = 0L),
                currentHostId = "host-a",
                currentConnectionGen = 10L,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 0L,
            ),
        )

        // Host switch, reconnect, session switch, or cleared snapshot blocks clear.
        assertFalse(
            LiveTaskPolicy.shouldClearLiveProgressAfterInterrupt(
                expected = run,
                currentHostId = "host-b",
                currentConnectionGen = 10L,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )
        assertFalse(
            LiveTaskPolicy.shouldClearLiveProgressAfterInterrupt(
                expected = run,
                currentHostId = "host-a",
                currentConnectionGen = 11L,
                activeSnapshot = snap.copy(connectionGen = 11L),
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )
        assertFalse(
            LiveTaskPolicy.shouldClearLiveProgressAfterInterrupt(
                expected = run,
                currentHostId = "host-a",
                currentConnectionGen = 10L,
                activeSnapshot = snap.copy(sessionId = "s2"),
                currentLiveSessionId = "s2",
                currentLiveStartedAtMs = 1_000L,
            ),
        )
        assertFalse(
            LiveTaskPolicy.shouldClearLiveProgressAfterInterrupt(
                expected = run,
                currentHostId = "host-a",
                currentConnectionGen = 10L,
                activeSnapshot = null,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = 1_000L,
            ),
        )

        // Same session restarted in the exact same millisecond gets a bumped startedAtMs and is protected.
        val nextRoundStart = LiveTaskPolicy.nextStartedAtMs(nowMs = 1_000L, lastEndedStartedAtMs = 1_000L)
        assertEquals(1_001L, nextRoundStart)
        assertFalse(
            LiveTaskPolicy.shouldClearLiveProgressAfterInterrupt(
                expected = run,
                currentHostId = "host-a",
                currentConnectionGen = 10L,
                activeSnapshot = snap,
                currentLiveSessionId = "s1",
                currentLiveStartedAtMs = nextRoundStart,
            ),
        )
    }

    @Test
    fun evaluateProgressSyncCoalescesCountsHonorsForceAndResetsOnIdentityChange() {
        // Initial push starts a new timer.
        val first = LiveTaskPolicy.evaluateProgressSync(
            previous = null,
            hostId = "host-a",
            connectionGen = 10L,
            sessionId = "s1",
            selected = true,
            done = 0,
            total = 3,
            nowMs = 1_000L,
            force = false,
        )
        assertEquals(LiveProgressSyncDecision.PushNow(startedAtMs = 1_000L, resetTimer = true), first)

        val record = LiveProgressRecord(
            hostId = "host-a",
            connectionGen = 10L,
            sessionId = "s1",
            selected = true,
            done = 0,
            total = 3,
            startedAtMs = 1_000L,
            lastPushMs = 1_000L,
        )

        // Same counts within text throttle window are skipped; after throttle pushed.
        assertEquals(
            LiveProgressSyncDecision.Skip,
            LiveTaskPolicy.evaluateProgressSync(record, "host-a", 10L, "s1", true, 0, 3, 1_500L, force = false),
        )
        assertEquals(
            LiveProgressSyncDecision.PushNow(startedAtMs = 1_000L, resetTimer = false),
            LiveTaskPolicy.evaluateProgressSync(record, "host-a", 10L, "s1", true, 0, 3, 2_200L, force = false),
        )

        // Invalid counts normalize to 0/0 so matching normalized counts stay throttled.
        val zeroRecord = record.copy(done = 0, total = 0)
        assertEquals(
            LiveProgressSyncDecision.Skip,
            LiveTaskPolicy.evaluateProgressSync(zeroRecord, "host-a", 10L, "s1", true, 5, 3, 1_100L, force = false),
        )

        // Count change inside coalesce window defers by remaining ms and flushes promptly on wake.
        assertEquals(
            LiveProgressSyncDecision.Defer(delayMs = 200L),
            LiveTaskPolicy.evaluateProgressSync(record, "host-a", 10L, "s1", true, 1, 3, 1_050L, force = false),
        )
        assertEquals(
            LiveProgressSyncDecision.PushNow(startedAtMs = 1_000L, resetTimer = false),
            LiveTaskPolicy.evaluateProgressSync(
                record,
                "host-a",
                10L,
                "s1",
                true,
                2,
                3,
                1_100L,
                force = false,
                flushPendingCount = true,
            ),
        )
        assertEquals(
            LiveProgressSyncDecision.PushNow(startedAtMs = 1_000L, resetTimer = false),
            LiveTaskPolicy.evaluateProgressSync(record, "host-a", 10L, "s1", true, 2, 3, 1_250L, force = false),
        )

        // Force, selection change, and clock rollback bypass throttling without resetting round timer.
        assertEquals(
            LiveProgressSyncDecision.PushNow(startedAtMs = 1_000L, resetTimer = false),
            LiveTaskPolicy.evaluateProgressSync(record, "host-a", 10L, "s1", true, 0, 3, 1_010L, force = true),
        )
        assertEquals(
            LiveProgressSyncDecision.PushNow(startedAtMs = 1_000L, resetTimer = false),
            LiveTaskPolicy.evaluateProgressSync(record, "host-a", 10L, "s1", false, 0, 3, 1_010L, force = false),
        )
        assertEquals(
            LiveProgressSyncDecision.PushNow(startedAtMs = 1_000L, resetTimer = false),
            LiveTaskPolicy.evaluateProgressSync(record, "host-a", 10L, "s1", true, 0, 3, 900L, force = false),
        )

        // Host, generation, or session switch resets timer and bumps startedAtMs if same millisecond.
        assertEquals(
            LiveProgressSyncDecision.PushNow(startedAtMs = 1_001L, resetTimer = true),
            LiveTaskPolicy.evaluateProgressSync(record, "host-b", 10L, "s1", true, 0, 3, 1_000L, force = false),
        )
        assertEquals(
            LiveProgressSyncDecision.PushNow(startedAtMs = 1_001L, resetTimer = true),
            LiveTaskPolicy.evaluateProgressSync(record, "host-a", 11L, "s1", true, 0, 3, 1_000L, force = false),
        )
        assertEquals(
            LiveProgressSyncDecision.PushNow(startedAtMs = 1_001L, resetTimer = true),
            LiveTaskPolicy.evaluateProgressSync(record, "host-a", 10L, "s2", true, 0, 3, 1_000L, force = false),
        )

        // After a task clears and restarts in the same millisecond, lastEndedStartedAtMs prevents collision.
        assertEquals(
            LiveProgressSyncDecision.PushNow(startedAtMs = 1_001L, resetTimer = true),
            LiveTaskPolicy.evaluateProgressSync(
                previous = null,
                hostId = "host-a",
                connectionGen = 10L,
                sessionId = "s1",
                selected = true,
                done = 0,
                total = 3,
                nowMs = 1_000L,
                force = false,
                lastEndedStartedAtMs = 1_000L,
            ),
        )
    }
}
