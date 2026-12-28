package com.bslab.dshmuscle.ui

import com.bslab.dshmuscle.data.ChatItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnDoneTest {
    private val user = ChatItem.User("u1", "编译")
    private val tool = ChatItem.Tool("t1", "bash", "{}", "ok", false)
    private fun reply(interrupted: Boolean = false) = ChatItem.Assistant("a1", "好了", "", interrupted)

    private val asked = listOf<ChatItem>(user)
    private val working = listOf<ChatItem>(user, tool)
    private val answered = listOf<ChatItem>(user, tool, reply())

    @Test
    fun anOrdinaryTurnCountsOnce() {
        val watch = TurnWatch()
        assertFalse(watch.finished("s1", false, emptyList()))
        assertFalse(watch.finished("s1", true, asked))
        assertFalse(watch.finished("s1", true, working))
        assertTrue(watch.finished("s1", false, answered))
        assertFalse(watch.finished("s1", false, answered))
    }

    @Test
    fun busyWhileLoadingIsNotHavingSeenIt() {
        val watch = TurnWatch()
        // Opened from an outdated session list, then the snapshot says it is idle.
        assertFalse(watch.finished("s1", true, emptyList(), loading = true))
        assertFalse(watch.finished("s1", false, answered))
    }

    @Test
    fun aTurnThatEndedWhileAwayDoesNotCount() {
        val watch = TurnWatch()
        watch.finished("s1", false, asked)
        watch.finished("s1", true, working)
        // Back in front: a new watch, or one that was told to forget.
        watch.forget()
        assertFalse(watch.finished("s1", false, answered))
    }

    @Test
    fun aTurnStillRunningWhenTheWatchStartsCounts() {
        val watch = TurnWatch()
        assertFalse(watch.finished("s1", true, working))
        assertTrue(watch.finished("s1", false, answered))
    }

    @Test
    fun leftoverBusyAfterAnOutageDoesNotCount() {
        val watch = TurnWatch()
        watch.finished("s1", false, asked)
        watch.finished("s1", true, working)
        assertFalse(watch.finished("s1", true, working, online = false))
        assertFalse(watch.finished("s1", true, working))
        assertFalse(watch.finished("s1", true, working))
        assertFalse(watch.finished("s1", false, answered))
    }

    @Test
    fun aTurnThatGoesOnAfterAnOutageCountsOnceItMoves() {
        val watch = TurnWatch()
        watch.finished("s1", true, asked, online = false)
        assertFalse(watch.finished("s1", true, asked))
        assertFalse(watch.finished("s1", true, working))
        assertTrue(watch.finished("s1", false, answered))
    }

    @Test
    fun switchingConversationsIsNotAnEnd() {
        val watch = TurnWatch()
        watch.finished("s1", false, asked)
        watch.finished("s1", true, working)
        assertFalse(watch.finished("s2", false, answered))
        assertFalse(watch.finished("s1", false, answered))
    }

    @Test
    fun aCleanTurnIsSuccess() {
        assertTrue(turnEndedWell(listOf(user, tool, reply()), waiting = false))
    }

    @Test
    fun stoppedFailedOrWaitingIsNot() {
        assertFalse(turnEndedWell(listOf(user, tool, ChatItem.Outcome("o", "已中断", false)), waiting = false))
        assertFalse(turnEndedWell(listOf(user, ChatItem.Outcome("o", "出错：模型请求失败", true)), waiting = false))
        assertFalse(turnEndedWell(listOf(user, reply(interrupted = true)), waiting = false))
        assertFalse(turnEndedWell(listOf(user, reply()), waiting = true))
    }

    @Test
    fun earlierTroubleAndQueuedMessagesDoNotDecide() {
        val old = ChatItem.Outcome("o0", "出错：旧的", true)
        assertTrue(turnEndedWell(listOf(user, old, ChatItem.User("u2", "再来"), reply()), waiting = false))
        val queued = ChatItem.User("q", "顺便", queued = true)
        assertFalse(turnEndedWell(listOf(user, ChatItem.Outcome("o", "已中断", false), queued), waiting = false))
    }

    @Test
    fun ringsLeaveAsTheMarkArrives() {
        assertEquals(1f, ringScale(0f), 0.001f)
        assertEquals(0f, markShare(0f), 0.001f)
        assertTrue(ringScale(0.45f) > 0f && markShare(0.45f) > 0f)
        assertEquals(0f, ringScale(1f), 0.001f)
        assertEquals(1f, markShare(1f), 0.001f)
    }
}
