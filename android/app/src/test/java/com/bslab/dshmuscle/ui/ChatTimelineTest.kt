package com.bslab.dshmuscle.ui

import com.bslab.dshmuscle.data.ChatItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTimelineTest {
    private fun user(k: String) = ChatItem.User(k, "问 $k")
    private fun say(k: String, text: String, reasoning: String = "") = ChatItem.Assistant(k, text, reasoning, false)
    private fun tool(k: String, done: Boolean = true) = ChatItem.Tool(k, "bash", "{}", if (done) "ok" else null)

    @Test
    fun workBetweenTwoMessagesBecomesOneLine() {
        val rows = listOf(
            user("u1"),
            say("a1", "", "先想"),
            tool("t1"), tool("t2"),
            say("a2", "", "再想"),
            tool("t3"),
            say("a3", "结果", "最后想"),
        )
        val out = buildTimeline(rows, turnRunning = false)
        assertEquals(listOf("u1", "ps-a1", "a3"), out.map { it.key })
        val process = out[1] as DisplayRow.Process
        assertFalse(process.live)
        assertEquals(5, process.parts.size)
        assertEquals(listOf("t1", "t2"), (process.parts[1] as ProcessPart.Tools).tools.map { it.key })
        assertEquals("the reply itself no longer carries the thinking", "", ((out[2] as DisplayRow.Single).item as ChatItem.Assistant).reasoning)
    }

    @Test
    fun keyStaysStableWhileTheTurnGrows() {
        val step1 = buildTimeline(listOf(user("u"), say("a1", "", "想"), tool("t1", done = false)), turnRunning = true)
        val step2 = buildTimeline(listOf(user("u"), say("a1", "", "想"), tool("t1"), tool("t2", done = false)), turnRunning = true)
        assertEquals(step1.last().key, step2.last().key)
        assertTrue((step2.last() as DisplayRow.Process).live)
        assertTrue(timelineShowsActivity(step2))
    }

    @Test
    fun pendingToolJoinsTheCurrentWork() {
        val draft = ChatItem.Draft("d1", "", "", tool = "bash")
        val out = buildTimeline(listOf(user("u"), tool("t1"), draft), turnRunning = true)
        val process = out.last() as DisplayRow.Process
        assertEquals("bash", (process.parts.single() as ProcessPart.Tools).pendingTool)
        val alone = buildTimeline(listOf(user("u"), ChatItem.Draft("d1", "", "", tool = null)), turnRunning = true)
        assertEquals("an empty draft draws nothing by itself", listOf("u"), alone.map { it.key })
        assertFalse(timelineShowsActivity(alone))
    }

    @Test
    fun liveThinkingAndStreamingTextAreSeparate() {
        val thinking = buildTimeline(listOf(user("u"), ChatItem.Draft("d", "", "想着", null)), turnRunning = true)
        assertTrue(((thinking.last() as DisplayRow.Process).parts.single() as ProcessPart.Thought).live)
        val writing = buildTimeline(listOf(user("u"), ChatItem.Draft("d", "写着", "想完了", null)), turnRunning = true)
        assertEquals(listOf("u", "ps-d", "d"), writing.map { it.key })
        assertFalse((writing[1] as DisplayRow.Process).live)
        assertTrue(timelineShowsActivity(writing))
    }

    @Test
    fun conciseModeHidesWorkButKeepsErrorsAndText() {
        val rows = listOf(
            user("u"), say("a1", "", "想"), tool("t"),
            ChatItem.Outcome("o1", "提示", error = false), ChatItem.Outcome("o2", "失败", error = true),
            say("a2", "结果", "想"),
        )
        val out = buildTimeline(rows, turnRunning = false, concise = true)
        assertEquals(listOf("u", "o2", "a2"), out.map { it.key })
    }

    @Test
    fun imagesAreGroupedAndHiddenFilesSkipped() {
        val rows = listOf(
            tool("t"),
            ChatItem.Deliverable("i1", "a.png", "/w/a.png"), ChatItem.Deliverable("i2", "b.png", "/w/b.png"),
            ChatItem.Deliverable("f1", "c.pdf", "/w/c.pdf"), ChatItem.Deliverable("f2", "d.pdf", "/w/d.pdf"),
        )
        val out = buildTimeline(rows, turnRunning = false, hiddenDeliverables = setOf("f2"))
        assertEquals(listOf("ps-t", "ig-i1", "f1"), out.map { it.key })
        assertEquals(2, (out[1] as DisplayRow.ImageGroup).refs.size)
    }
}
