package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandCenterModelTest {
    private fun row(id: String, title: String, updated: Long, running: Boolean = false) =
        SessionRow(id, title, updated, running, null, null)

    private val choiceText = "怎么推进？\n\n- [1] (推荐) 先做方案A\n- [2] 做方案B\n- [3] 暂缓\n"

    @Test
    fun emptyInputGivesEmptySnapshot() {
        val snap = CommandCenterModel.build(emptyList(), emptyList(), emptyMap())
        assertTrue(snap.isEmpty)
        assertEquals(0, snap.pendingActionCount)
    }

    @Test
    fun collectsThreeKindsAndCountsOnlyPendingActions() {
        val sessions = listOf(
            row("a", "审批线程", 10, running = true),
            row("b", "拍板线程", 20),
            row("c", "运行线程", 30, running = true),
        )
        val requests = listOf<HostRequest>(HostRequest.Approval("e1", "a", "Bash", "运行 ls"))
        val snap = CommandCenterModel.build(requests, sessions, mapOf("b" to choiceText))
        assertEquals(1, snap.approvals.size)
        assertEquals("审批线程", snap.approvals[0].threadTitle)
        assertEquals("Bash", snap.approvals[0].tool)
        assertEquals("运行 ls", snap.approvals[0].reason)
        assertEquals(1, snap.choices.size)
        assertEquals("拍板线程", snap.choices[0].threadTitle)
        assertEquals(3, snap.choices[0].optionCount)
        assertTrue(snap.choices[0].options.first().startsWith("[1]"))
        assertEquals(listOf("c"), snap.running.map { it.sessionId })
        assertEquals(2, snap.pendingActionCount)
    }

    @Test
    fun runningThreadIsNotOfferedAsChoiceAndNoDuplicates() {
        val sessions = listOf(row("a", "A", 1, running = true), row("b", "B", 2))
        val snap = CommandCenterModel.build(
            requests = listOf(HostRequest.Approval("e1", "b", "Edit", "改文件")),
            sessions = sessions,
            latestReplies = mapOf("a" to choiceText, "b" to choiceText),
        )
        assertTrue(snap.choices.isEmpty())
        assertEquals(listOf("b"), snap.approvals.map { it.sessionId })
        assertEquals(listOf("a"), snap.running.map { it.sessionId })
    }

    @Test
    fun repliesWithoutChoicesAreIgnored() {
        val snap = CommandCenterModel.build(emptyList(), listOf(row("a", "A", 1)), mapOf("a" to "已完成，没有选项。"))
        assertTrue(snap.choices.isEmpty())
        assertEquals(0, snap.pendingActionCount)
    }

    @Test
    fun choicesAndRunningAreNewestFirst() {
        val sessions = listOf(
            row("old", "旧", 1), row("new", "新", 9),
            row("r1", "跑1", 5, running = true), row("r2", "跑2", 8, running = true),
        )
        val snap = CommandCenterModel.build(
            emptyList(), sessions, mapOf("old" to choiceText, "new" to choiceText),
        )
        assertEquals(listOf("new", "old"), snap.choices.map { it.sessionId })
        assertEquals(listOf("r2", "r1"), snap.running.map { it.sessionId })
    }

    @Test
    fun currentChatUsesLiveTitleAndRunningFlag() {
        val snap = CommandCenterModel.build(
            requests = emptyList(),
            sessions = emptyList(),
            latestReplies = emptyMap(),
            currentSessionId = "cur",
            currentTitle = "当前会话",
            currentRunning = true,
        )
        assertEquals(listOf("当前会话"), snap.running.map { it.threadTitle })
        assertEquals(0, snap.pendingActionCount)
    }

    @Test
    fun approvalsKeepRequestOrder() {
        val requests = listOf<HostRequest>(
            HostRequest.Approval("e1", "a", "T1", "r1"),
            HostRequest.Ask("q", "a", emptyList()),
            HostRequest.Approval("e2", "b", "T2", "r2"),
        )
        val snap = CommandCenterModel.build(requests, emptyList(), emptyMap())
        assertEquals(listOf("e1", "e2"), snap.approvals.map { it.request.eventId })
        assertEquals(2, snap.pendingActionCount)
    }

    @Test
    fun pendingQuestionsAreListedAndCounted() {
        val ask = HostRequest.Ask(
            "q1", "a",
            listOf(Question("1", "用哪种币种？", null, null, listOf(QuestionOption("美元", null)), false)),
        )
        val sessions = listOf(row("a", "报价", 3, running = true), row("b", "官网", 2))
        val snap = CommandCenterModel.build(listOf(ask), sessions, mapOf("b" to choiceText))
        assertEquals(listOf("用哪种币种？"), snap.questions.map { it.question })
        assertTrue("a waiting thread is not also listed as running", snap.running.isEmpty())
        assertEquals(2, snap.pendingActionCount)
        assertEquals("2 项待答", snap.badgeText)
        assertEquals("2 项等你回答", snap.headline)
        assertEquals(listOf("报价", "官网"), snap.waitingTitles)
    }

    @Test
    fun badgeTextNamesTheKindOfAnswer() {
        val approval = HostRequest.Approval("e1", "a", "bash", "ls")
        val onlyApproval = CommandCenterModel.build(listOf(approval), emptyList(), emptyMap())
        assertEquals("1 项待批", onlyApproval.badgeText)
        assertEquals("1 项等你批准", onlyApproval.headline)
        val mixed = CommandCenterModel.build(listOf(approval), listOf(row("b", "B", 1)), mapOf("b" to choiceText))
        assertEquals("2 项待办", mixed.badgeText)
        assertEquals("", CommandCenterModel.build(emptyList(), emptyList(), emptyMap()).badgeText)
    }

    @Test
    fun openQuestionsShowAsWaitingWithNumberedPreviewAndProseExplanationsDoNot() {
        val openQ = """
            ### 下一步你想怎么推进？
            1. 手头有没有现成的小音箱？
            2. 打算放主卧还是书桌？
        """.trimIndent()
        val prose = """
            问题是由解析误判和单组点选交互过激两处叠加造成的：
            1. 把编号追问误判成了单选按钮
            2. 单组卡片一点即发裸数字
        """.trimIndent()
        val snap = CommandCenterModel.build(
            requests = emptyList(),
            sessions = listOf(row("q", "小玉米", 20), row("p", "分析", 10)),
            latestReplies = mapOf("q" to openQ, "p" to prose),
        )
        assertEquals(listOf("q"), snap.choices.map { it.sessionId })
        assertEquals("1 项待答", snap.badgeText)
        assertTrue(snap.choices[0].options.first().startsWith("1. "))
    }
}
