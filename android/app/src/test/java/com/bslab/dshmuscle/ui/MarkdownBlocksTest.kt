package com.bslab.dshmuscle.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownBlocksTest {
    @Test
    fun splitsHeadingsListsQuotesAndParagraphs() {
        val src = """
            ## 用法
            先安装依赖，
            再运行。

            - 单价：12.50
              含税
            - 数量：4,000
                - 备件 20
            1. 导出表格
            2) 运行脚本
            > 注意：不能带
            > 千分位
            ---
            结束
        """.trimIndent()
        val out = parseMarkdownBlocks(src)
        assertEquals(
            listOf(
                Block.Heading(2, "用法"),
                Block.Prose("先安装依赖，\n再运行。"),
                Block.Item(0, null, "单价：12.50\n含税"),
                Block.Item(0, null, "数量：4,000"),
                Block.Item(2, null, "备件 20"),
                Block.Item(0, "1.", "导出表格"),
                Block.Item(0, "2.", "运行脚本"),
                Block.Quote("注意：不能带\n千分位"),
                Block.Rule,
                Block.Prose("结束"),
            ),
            out,
        )
    }

    @Test
    fun choicesAndTicksKeepTheirMarks() {
        val out = parseMarkdownBlocks("- [1] (推荐) 甲\n- [2] 乙\n- [x] 已做\n- [ ] 未做")
        assertEquals(listOf("1", "2", "☑", "☐"), out.map { (it as Block.Item).marker })
        assertEquals("(推荐) 甲", (out[0] as Block.Item).text)
    }

    @Test
    fun codeAndTablesStayWhole() {
        val out = parseMarkdownBlocks("```sh\n# 不是标题\n- 不是列表\n```\n| a | b |\n| --- | ---: |\n| 1 | 2 |\n后文")
        assertEquals(3, out.size)
        assertEquals("# 不是标题\n- 不是列表", (out[0] as Block.Code).text)
        assertEquals(TableAlign.End, (out[1] as Block.Table).aligns[1])
        assertEquals(Block.Prose("后文"), out[2])
    }

    @Test
    fun finishedBlocksDoNotChangeWhileTheReplyGrows() {
        val a = parseMarkdownBlocks("第一段\n\n- 甲\n- 乙")
        val b = parseMarkdownBlocks("第一段\n\n- 甲\n- 乙\n- 丙\n\n第二段")
        assertEquals(a, b.take(a.size))
        assertTrue(b.size > a.size)
    }

    @Test
    fun ordinaryTextIsNotMistakenForLists() {
        val out = parseMarkdownBlocks("2026 年增长 3.5 倍\n-5 度\n**重点** 说明")
        assertEquals(1, out.size)
    }
}
