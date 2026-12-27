package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiHostAttentionMonitorTest {
    private var fakeNow = 10_000L
    private val monitor = MultiHostAttentionMonitor(nowMs = { fakeNow })

    private fun host(
        id: String,
        name: String = "Host-$id",
        online: Boolean = true,
        digest: AttentionDigestSnapshot? = null,
    ) = HostDigestSnapshot(deviceId = id, name = name, online = online, digest = digest)

    private fun digest(
        revision: Long,
        approvals: Int = 0,
        questions: Int = 0,
        running: Int = 0,
        completed: Int = 0,
        urgentKind: String? = null,
        urgency: String = "normal",
        token: String? = null,
    ) = AttentionDigestSnapshot(
        revision = revision,
        pendingApprovals = approvals,
        pendingQuestions = questions,
        runningSessions = running,
        completedUnread = completed,
        urgentKind = urgentKind,
        urgency = urgency,
        attentionToken = token,
        updatedAt = fakeNow,
    )

    @Test
    fun firstPollIsSilentBaselineEvenWithBacklog() {
        val events = monitor.onPoll(
            hosts = listOf(
                host("a", digest = digest(revision = 10, approvals = 2, completed = 17, urgentKind = "approval_needed", token = "tok1")),
                host("b", digest = digest(revision = 5, questions = 1, running = 1, completed = 3, urgentKind = "question_needed", token = "tok2")),
            ),
            activeHostId = "a",
        )
        assertTrue(events.isEmpty())
    }

    @Test
    fun activeHostNeverAlertsAndRefreshesBaselineForSwitchAway() {
        // Initial baseline: b is active with completed = 1.
        monitor.onPoll(
            listOf(
                host("a", digest = digest(revision = 1, completed = 0)),
                host("b", digest = digest(revision = 10, completed = 1)),
            ),
            activeHostId = "b",
        )
        // While b is active, b gets 3 more completed items and 1 approval -> no cross-host alert.
        val whileActive = monitor.onPoll(
            listOf(
                host("a", digest = digest(revision = 1, completed = 0)),
                host("b", digest = digest(revision = 14, approvals = 1, completed = 4, urgentKind = "approval_needed", token = "tok-b1")),
            ),
            activeHostId = "b",
        )
        assertTrue(whileActive.isEmpty())

        // User switches active host to a. b's pre-switch backlog should NOT alert.
        val justSwitched = monitor.onPoll(
            listOf(
                host("a", digest = digest(revision = 1, completed = 0)),
                host("b", digest = digest(revision = 14, approvals = 1, completed = 4, urgentKind = "approval_needed", token = "tok-b1")),
            ),
            activeHostId = "a",
        )
        assertTrue(justSwitched.isEmpty())

        // Now b completes another turn -> MUST alert immediately.
        fakeNow += 5_000L
        val afterNewTurn = monitor.onPoll(
            listOf(
                host("a", digest = digest(revision = 1, completed = 0)),
                host("b", digest = digest(revision = 15, approvals = 1, completed = 5, urgentKind = "turn_completed", token = "tok-b2")),
            ),
            activeHostId = "a",
        )
        assertEquals(1, afterNewTurn.size)
        assertEquals("b", afterNewTurn[0].hostId)
        assertEquals(CrossHostAlertKind.TURN_COMPLETED, afterNewTurn[0].kind)
        assertEquals("tok-b2", afterNewTurn[0].attentionToken)
    }

    @Test
    fun priorityOrderApprovalOverQuestionOverFailureOverCompleted() {
        monitor.onPoll(
            listOf(host("b", digest = digest(revision = 1, approvals = 0, questions = 0, running = 1, completed = 0))),
            activeHostId = "a",
        )

        // All jump simultaneously -> APPROVAL_NEEDED wins.
        val ev1 = monitor.onPoll(
            listOf(host("b", digest = digest(revision = 2, approvals = 1, questions = 1, running = 0, completed = 1, urgentKind = "turn_failed", token = "t2"))),
            activeHostId = "a",
        )
        assertEquals(CrossHostAlertKind.APPROVAL_NEEDED, ev1.single().kind)
        assertEquals("critical", ev1.single().urgency)

        // Next: question + failed + completed -> QUESTION_NEEDED wins.
        val ev2 = monitor.onPoll(
            listOf(host("b", digest = digest(revision = 3, approvals = 1, questions = 2, running = 0, completed = 2, urgentKind = "turn_failed", token = "t3"))),
            activeHostId = "a",
        )
        assertEquals(CrossHostAlertKind.QUESTION_NEEDED, ev2.single().kind)

        // Next: failed + completed -> TURN_FAILED wins.
        val ev3 = monitor.onPoll(
            listOf(host("b", digest = digest(revision = 4, approvals = 1, questions = 2, running = 0, completed = 3, urgentKind = "turn_failed", token = "t4"))),
            activeHostId = "a",
        )
        assertEquals(CrossHostAlertKind.TURN_FAILED, ev3.single().kind)
        assertEquals("critical", ev3.single().urgency)
    }

    @Test
    fun detectsRunningToIdleCompletionEvenWithoutUrgentKind() {
        monitor.onPoll(
            listOf(host("b", digest = digest(revision = 10, running = 2, completed = 5))),
            activeHostId = "a",
        )
        val ev = monitor.onPoll(
            listOf(host("b", digest = digest(revision = 11, running = 0, completed = 5, urgentKind = "clear"))),
            activeHostId = "a",
        )
        assertEquals(CrossHostAlertKind.TURN_COMPLETED, ev.single().kind)
    }

    @Test
    fun deduplicatesSameTokenOrRevisionAndThrottlesRapidTurnCompleted() {
        monitor.onPoll(
            listOf(host("b", digest = digest(revision = 1, completed = 0))),
            activeHostId = "a",
        )
        // First completed event.
        val ev1 = monitor.onPoll(
            listOf(host("b", digest = digest(revision = 2, completed = 1, urgentKind = "turn_completed", token = "tok-same"))),
            activeHostId = "a",
        )
        assertEquals(1, ev1.size)

        // New token within 4000ms throttle window -> suppressed.
        fakeNow += 2_000L
        val evThrottled = monitor.onPoll(
            listOf(host("b", digest = digest(revision = 3, completed = 2, urgentKind = "turn_completed", token = "tok-new-1"))),
            activeHostId = "a",
        )
        assertTrue(evThrottled.isEmpty())

        // After throttle window expires -> delivered.
        fakeNow += 2_500L
        val evAfterThrottle = monitor.onPoll(
            listOf(host("b", digest = digest(revision = 4, completed = 3, urgentKind = "turn_completed", token = "tok-new-2"))),
            activeHostId = "a",
        )
        assertEquals(1, evAfterThrottle.size)
        assertEquals("tok-new-2", evAfterThrottle[0].attentionToken)

        // Duplicate same token even with bumped revision and elapsed time -> still suppressed.
        fakeNow += 10_000L
        val evDup = monitor.onPoll(
            listOf(host("b", digest = digest(revision = 5, completed = 4, urgentKind = "turn_completed", token = "tok-same"))),
            activeHostId = "a",
        )
        assertTrue(evDup.isEmpty())
    }

    @Test
    fun offlineThenOnlineResetsBaselineSilently() {
        monitor.onPoll(
            listOf(host("b", online = true, digest = digest(revision = 1, completed = 0))),
            activeHostId = "a",
        )
        // Goes offline.
        assertTrue(monitor.onPoll(listOf(host("b", online = false, digest = null)), activeHostId = "a").isEmpty())

        // Recovers online with new unread items -> baseline only, no alert.
        assertTrue(
            monitor.onPoll(
                listOf(host("b", online = true, digest = digest(revision = 20, approvals = 2, completed = 9, urgentKind = "approval_needed", token = "tok-rec"))),
                activeHostId = "a",
            ).isEmpty(),
        )

        // Subsequent advance alerts normally.
        val next = monitor.onPoll(
            listOf(host("b", online = true, digest = digest(revision = 21, approvals = 3, completed = 9, urgentKind = "approval_needed", token = "tok-rec2"))),
            activeHostId = "a",
        )
        assertEquals(CrossHostAlertKind.APPROVAL_NEEDED, next.single().kind)
    }

    @Test
    fun revisionRegressionRebaselinesSilently() {
        monitor.onPoll(
            listOf(host("b", digest = digest(revision = 50, completed = 10))),
            activeHostId = "a",
        )
        val afterRestart = monitor.onPoll(
            listOf(host("b", digest = digest(revision = 2, approvals = 1, completed = 12, urgentKind = "approval_needed", token = "tok-r"))),
            activeHostId = "a",
        )
        assertTrue(afterRestart.isEmpty())
    }

    @Test
    fun nullDigestFromLegacyRelayIsSafelyIgnored() {
        val ev1 = monitor.onPoll(
            listOf(host("b", online = true, digest = null)),
            activeHostId = "a",
        )
        assertTrue(ev1.isEmpty())
        val ev2 = monitor.onPoll(
            listOf(host("b", online = true, digest = null)),
            activeHostId = "a",
        )
        assertTrue(ev2.isEmpty())
    }

    @Test
    fun resetAndClearHostDropBaselines() {
        monitor.onPoll(
            listOf(host("b", digest = digest(revision = 1, completed = 0))),
            activeHostId = "a",
        )
        monitor.clearHost("b")
        // After clearHost, next poll is baseline only.
        assertTrue(
            monitor.onPoll(
                listOf(host("b", digest = digest(revision = 2, completed = 1, urgentKind = "turn_completed"))),
                activeHostId = "a",
            ).isEmpty(),
        )
        monitor.reset()
        assertTrue(
            monitor.onPoll(
                listOf(host("b", digest = digest(revision = 3, approvals = 1, urgentKind = "approval_needed"))),
                activeHostId = "a",
            ).isEmpty(),
        )
    }

    @Test
    fun recommendedPollIntervalsMatchMatrix() {
        val onlyActive = listOf(host("a", online = true, digest = digest(1, running = 2)))
        assertEquals(30_000L, MultiHostAttentionMonitor.recommendedPollIntervalMs(onlyActive, "a", foreground = true))
        assertEquals(30_000L, MultiHostAttentionMonitor.recommendedPollIntervalMs(onlyActive, "a", foreground = false))

        val otherOffline = listOf(
            host("a", online = true, digest = digest(1)),
            host("b", online = false, digest = digest(2, running = 1)),
        )
        assertEquals(30_000L, MultiHostAttentionMonitor.recommendedPollIntervalMs(otherOffline, "a", foreground = true))

        val otherRunning = listOf(
            host("a", online = true, digest = digest(1)),
            host("b", online = true, digest = digest(2, running = 1)),
        )
        assertEquals(5_000L, MultiHostAttentionMonitor.recommendedPollIntervalMs(otherRunning, "a", foreground = true))
        assertEquals(7_000L, MultiHostAttentionMonitor.recommendedPollIntervalMs(otherRunning, "a", foreground = false))

        val otherIdle = listOf(
            host("a", online = true, digest = digest(1, running = 3)),
            host("b", online = true, digest = digest(2, running = 0)),
        )
        assertEquals(12_000L, MultiHostAttentionMonitor.recommendedPollIntervalMs(otherIdle, "a", foreground = true))
        assertEquals(25_000L, MultiHostAttentionMonitor.recommendedPollIntervalMs(otherIdle, "a", foreground = false))
    }

    @Test
    fun approvalNeededViaUrgentKindWithSameCountWhenRevisionAdvances() {
        monitor.onPoll(
            listOf(host("b", digest = digest(revision = 1, approvals = 1, urgentKind = "clear", token = "t1"))),
            activeHostId = "a",
        )
        val ev = monitor.onPoll(
            listOf(host("b", digest = digest(revision = 2, approvals = 1, urgentKind = "approval_needed", token = "t2"))),
            activeHostId = "a",
        )
        assertEquals(CrossHostAlertKind.APPROVAL_NEEDED, ev.single().kind)
    }

    @Test
    fun questionNeededViaUrgentKindWithSameCountWhenRevisionAdvances() {
        monitor.onPoll(
            listOf(host("b", digest = digest(revision = 1, questions = 1, urgentKind = "clear", token = "t1"))),
            activeHostId = "a",
        )
        val ev = monitor.onPoll(
            listOf(host("b", digest = digest(revision = 2, questions = 1, urgentKind = "question_needed", token = "t2"))),
            activeHostId = "a",
        )
        assertEquals(CrossHostAlertKind.QUESTION_NEEDED, ev.single().kind)
    }
}
