package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolStepsTest {
    private fun tool(name: String, args: String, result: String? = "ok", failed: Boolean = false) =
        ToolSteps.resolve(ChatItem.Tool("k", name, args, result, failed))

    @Test
    fun plainToolsGetKindAndTarget() {
        val read = tool("read_file", """{"file_path":"/Users/me/work/外贸报价/报价单.xlsx"}""")
        assertEquals(StepKind.Read, read.kind)
        assertEquals("外贸报价/报价单.xlsx", read.summary)
        val run = tool("bash", """{"command":"python3 check.py","description":"核对总价"}""")
        assertEquals(StepKind.Command, run.kind)
        assertEquals("核对总价", run.summary)
        assertEquals(StepKind.Edit, tool("mcp__fs__apply_patch", "{}").kind)
    }

    @Test
    fun bridgedStepsAreUnwrapped() {
        val agy = tool("agy_tool", """{"tool":"view_file","input":{"AbsolutePath":"/a/b/c.md"}}""")
        assertEquals(StepKind.Read, agy.kind)
        assertEquals("b/c.md", agy.summary)
        val mcp = tool("omni_tool", """{"tool":"call_mcp_tool","input":{"ToolName":"write_file","Arguments":{"path":"/x/y.txt"}}}""")
        assertEquals(StepKind.Write, mcp.kind)
        assertEquals("y.txt", mcp.summary)
        val page = tool("omni_tool", """{"tool":"mcp__browseros-neo__act","input":{"kind":"click"}}""")
        assertEquals(StepKind.Page, page.kind)
        assertEquals("点击网页", page.displayName)
        val failedRun = tool("omni_tool", """{"tool":"commandExecution","input":{"command":"ls","exitCode":2}}""")
        assertTrue(failedRun.failed)
        assertEquals("查看目录", failedRun.displayName)
    }

    @Test
    fun summaryCountsDistinctFilesAndOrdersBySize() {
        val steps = listOf(
            tool("read_file", """{"path":"/w/a.md"}"""),
            tool("read_file", """{"path":"/w/a.md"}"""),
            tool("read_file", """{"path":"/w/b.md"}"""),
            tool("bash", """{"command":"make"}"""),
            tool("bash", """{"command":"make test"}"""),
            tool("bash", """{"command":"make lint"}"""),
        )
        assertEquals("运行 3 条命令，读取 2 个文件", ToolSteps.summarize(steps, hasThoughts = true))
        assertEquals("思考过程", ToolSteps.summarize(emptyList(), hasThoughts = true))
        assertEquals("更新了进度", ToolSteps.summarize(listOf(tool("todo_write", "{}")), hasThoughts = true))
    }

    @Test
    fun longMixesAreCutToThreeKinds() {
        val steps = listOf("read_file", "bash", "web_search", "grep", "write_file").map { tool(it, """{"path":"/a/$it"}""") }
        val text = ToolSteps.summarize(steps, hasThoughts = false)
        assertTrue(text.endsWith(" 等"))
        assertEquals(3, text.removeSuffix(" 等").split("，").size)
    }

    @Test
    fun runningLineSaysWhatIsHappening() {
        assertEquals("正在运行：核对总价", ToolSteps.runningLine(tool("bash", """{"description":"核对总价"}""", result = null)))
        assertEquals("正在读取 w/a.md", ToolSteps.runningLine(tool("read", """{"path":"/w/a.md"}""", result = null)))
        assertFalse(tool("bash", "{}", result = null).done)
        assertEquals("准备执行命令…", ToolSteps.preparingLabel("bash"))
    }
}
