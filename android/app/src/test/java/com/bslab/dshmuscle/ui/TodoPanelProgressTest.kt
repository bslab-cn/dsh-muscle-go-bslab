package com.bslab.dshmuscle.ui

import com.bslab.dshmuscle.data.TodoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TodoPanelProgressTest {

    @Test
    fun emptyListDoesNotReportAllDone() {
        val summary = summarizeTodoProgress(emptyList())
        assertEquals(0, summary.done)
        assertEquals(0, summary.total)
        assertFalse(summary.allDone)
        assertEquals(0f, summary.fraction, 0.0001f)
        assertEquals("进度", summary.headline)
    }

    @Test
    fun inProgressListReportsActiveStepAndPartialFraction() {
        val todos = listOf(
            TodoItem("第一步", "completed"),
            TodoItem("第二步", "completed"),
            TodoItem("第三步", "completed"),
            TodoItem("第四步", "completed"),
            TodoItem("第五步", "completed"),
            TodoItem("正在收尾", "in_progress"),
        )
        val summary = summarizeTodoProgress(todos)
        assertEquals(5, summary.done)
        assertEquals(6, summary.total)
        assertFalse(summary.allDone)
        assertEquals(5f / 6f, summary.fraction, 0.0001f)
        assertEquals("正在收尾", summary.headline)
    }

    @Test
    fun completedListReportsAllDoneForGreenCheckIcon() {
        val todos = (1..6).map { TodoItem("步骤 $it", "completed") }
        val summary = summarizeTodoProgress(todos)
        assertEquals(6, summary.done)
        assertEquals(6, summary.total)
        assertTrue(summary.allDone)
        assertEquals(1f, summary.fraction, 0.0001f)
        assertEquals("全部完成", summary.headline)
    }
}
