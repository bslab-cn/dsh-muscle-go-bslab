package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatHtmlRefsTest {
    private val toolResult = """
        已生成本地预览文件：
        - 标题：示例
        - 路径：/Users/a/ws/示例 页.html
        - 链接：[示例 页.html](file:///Users/a/ws/%E7%A4%BA%E4%BE%8B%20%E9%A1%B5.html)
        可在给用户的回复中直接独占一行贴入内嵌预览卡片：
        <agent-embed src="file:///Users/a/ws/%E7%A4%BA%E4%BE%8B%20%E9%A1%B5.html"></agent-embed>
    """.trimIndent()

    @Test
    fun normalizesOnlyLocalHtmlPaths() {
        assertEquals("/w/a b.html", ChatHtmlRefs.normalizePath("file:///w/a%20b.html"))
        assertEquals("/w/页面.HTM", ChatHtmlRefs.normalizePath("/w/%E9%A1%B5%E9%9D%A2.HTM"))
        assertEquals("/w/a.html", ChatHtmlRefs.normalizePath("</w/a.html>"))
        assertEquals("/w/a.html", ChatHtmlRefs.normalizePath("file:///w/a.html#top"))
        assertEquals("C:/w/a.html", ChatHtmlRefs.normalizePath("file:///C:/w/a.html"))
        assertNull(ChatHtmlRefs.normalizePath("https://e.com/a.html"))
        assertNull(ChatHtmlRefs.normalizePath("http://e.com/a.html"))
        assertNull(ChatHtmlRefs.normalizePath("javascript:/a.html"))
        assertNull(ChatHtmlRefs.normalizePath("data:text/html,<p>x</p>"))
        assertNull(ChatHtmlRefs.normalizePath("relative/a.html"))
        assertNull(ChatHtmlRefs.normalizePath("/w/../a.html"))
        assertNull(ChatHtmlRefs.normalizePath("/w/a.svg"))
        assertNull(ChatHtmlRefs.normalizePath("/w/a.html.png"))
        assertNull(ChatHtmlRefs.normalizePath("/w/a.html?x=1"))
        assertNull(ChatHtmlRefs.normalizePath(""))
    }

    @Test
    fun extractsLinksStandalonePathsAndEmbedsWithoutDuplicates() {
        val text = listOf(
            "说明",
            "[打开](file:///w/a%20b.html)",
            "/w/a b.html",
            "<agent-embed src=\"file:///w/a%20b.html\"></agent-embed>",
            "- 路径：/w/c.htm",
            "![图表](/w/d.html)",
            "file:///w/e.html",
        ).joinToString("\n")
        val refs = ChatHtmlRefs.extract(text)
        assertEquals(listOf("/w/a b.html", "/w/c.htm", "/w/d.html", "/w/e.html"), refs.map { it.path })
        assertEquals("", refs[0].label)
        assertEquals("图表", refs[2].label)
    }

    @Test
    fun supportsSingleQuotedAndSelfClosingEmbeds() {
        val refs = ChatHtmlRefs.extract("<agent-embed src='file:///w/q.html'/>\n<AGENT-EMBED   src=\"/w/r.html\" />")
        assertEquals(listOf("/w/q.html", "/w/r.html"), refs.map { it.path })
    }

    @Test
    fun ignoresCodeTablesRemoteLinksAndOtherFiles() {
        val text = listOf(
            "```html",
            "[x](/w/code.html)",
            "/w/fence.html",
            "<agent-embed src=\"file:///w/fence2.html\"></agent-embed>",
            "```",
            "`[c](/w/inline.html)`",
            "`<agent-embed src=\"file:///w/ic.html\"></agent-embed>`",
            "`/w/inline2.html`",
            "| [t](/w/t.html) |",
            "[远程](https://e.com/a.html)",
            "<agent-embed src=\"https://e.com/a.html\"></agent-embed>",
            "[图](/w/a.png)",
            "[文档](/w/a.pdf)",
            "[e](/w/../x.html)",
            "见 /w/prose.html 即可",
            "../escape.html",
        ).joinToString("\n")
        assertTrue(ChatHtmlRefs.extract(text).isEmpty())
    }

    @Test
    fun textWithoutHtmlYieldsNothing() {
        assertTrue(ChatHtmlRefs.extract("").isEmpty())
        assertTrue(ChatHtmlRefs.extract("普通文字 [a](/w/a.png)").isEmpty())
    }

    @Test
    fun capsCardsPerReply() {
        val text = (1..20).joinToString("\n") { "[p$it](/w/p$it.html)" }
        assertEquals(ChatHtmlRefs.MAX_CARDS_PER_TURN, ChatHtmlRefs.extract(text).size)
    }

    @Test
    fun stripsOnlyLocalHtmlEmbedTags() {
        val text = listOf(
            "好的",
            "<agent-embed src=\"file:///w/a.html\"></agent-embed>",
            "<agent-embed src=\"https://e.com/a.html\"></agent-embed>",
            "```",
            "<agent-embed src=\"file:///w/f.html\"></agent-embed>",
            "```",
            "结束 <agent-embed src=\"/w/b.htm\"/> 好",
            "<agent-embed src=\"file:///w/stream.ht",
        ).joinToString("\n")
        assertEquals(
            listOf(
                "好的",
                "<agent-embed src=\"https://e.com/a.html\"></agent-embed>",
                "```",
                "<agent-embed src=\"file:///w/f.html\"></agent-embed>",
                "```",
                "结束  好",
            ),
            ChatHtmlRefs.stripEmbeds(text).lines(),
        )
        val plain = "没有标签"
        assertSame(plain, ChatHtmlRefs.stripEmbeds(plain))
    }

    @Test
    fun readsSuccessfulPreviewToolResults() {
        val ref = ChatHtmlRefs.fromPreviewTool("dsh_push_preview", toolResult, failed = false)
        assertNotNull(ref)
        assertEquals("/Users/a/ws/示例 页.html", ref!!.path)
        assertEquals("示例", ref.label)
        assertEquals(ref, ChatHtmlRefs.fromPreviewTool("mcp__dsh__dsh_push_preview", toolResult, false))
        assertEquals(ref, ChatHtmlRefs.fromPreviewTool("dsh-muscle_dsh_push_preview", toolResult, false))
    }

    @Test
    fun previewToolFallsBackToLinkThenPath() {
        val linkOnly = "已生成本地预览文件：\n- 链接：[a.html](file:///w/a%20b.html)"
        assertEquals("/w/a b.html", ChatHtmlRefs.fromPreviewTool("dsh_push_preview", linkOnly, false)!!.path)
        val pathOnly = "已生成本地预览文件：\n- 标题：a\n- 路径：/w/p q.html"
        assertEquals("/w/p q.html", ChatHtmlRefs.fromPreviewTool("dsh_push_preview", pathOnly, false)!!.path)
    }

    @Test
    fun previewToolRejectsFailuresOtherToolsAndForeignResults() {
        assertNull(ChatHtmlRefs.fromPreviewTool("dsh_push_preview", toolResult, failed = true))
        assertNull(ChatHtmlRefs.fromPreviewTool("dsh_push_preview", null, false))
        assertNull(ChatHtmlRefs.fromPreviewTool("agy_image", toolResult, false))
        assertNull(ChatHtmlRefs.fromPreviewTool("run_command", toolResult, false))
        assertNull(ChatHtmlRefs.fromPreviewTool("not_dsh_push_preview_x", toolResult, false))
        assertNull(ChatHtmlRefs.fromPreviewTool("dsh_push_preview", "[工具返回异常] $toolResult", false))
        assertNull(ChatHtmlRefs.fromPreviewTool("dsh_push_preview", "出错了\n- 路径：/w/a.html", false))
        assertNull(ChatHtmlRefs.fromPreviewTool("dsh_push_preview", "已生成本地预览文件：\n- 路径：https://e.com/a.html", false))
        assertNull(ChatHtmlRefs.fromPreviewTool("dsh_push_preview", "已生成本地预览文件：\n- 路径：/w/a.png", false))
    }

    @Test
    fun normalizesRelativePathsOnlyWhenAllowedAndSafe() {
        assertEquals("output/步数趋势.htm", ChatHtmlRefs.normalizePath("./output/步数趋势.htm", allowRelative = true))
        assertEquals("步数趋势.HTM", ChatHtmlRefs.normalizePath("步数趋势.HTM", allowRelative = true))
        assertEquals("out/a b.html", ChatHtmlRefs.normalizePath("out/a%20b.html", allowRelative = true))
        assertNull(ChatHtmlRefs.normalizePath("./output/步数趋势.htm"))
        for (bad in listOf(
            "../a.html", "a/../../b.html", "~/a.html", "//host/a.html", "\\\\host\\a.html", "https://e.com/a.html",
            "javascript:a.html", "data:text/html,x.html", "vbscript:a.html", "content://m/a.html", "intent://a.html",
            "https%3A%2F%2Fe.com%2Fa.html", "a/%2e%2e/b.html", "a/b.txt", "#a.html", "",
        )) {
            assertNull(bad, ChatHtmlRefs.normalizePath(bad, allowRelative = true))
        }
    }

    @Test
    fun explicitMarkdownLinksMayBeRelativeButPlainTextMayNot() {
        val refs = ChatHtmlRefs.extract(
            listOf(
                "[趋势图](./output/步数趋势.htm)",
                "[远程](https://e.com/x.html)",
                "[上级](../x.html)",
                "裸文本 other/plain.html",
                "other/line.html",
            ).joinToString("\n"),
        )
        assertEquals(listOf("output/步数趋势.htm"), refs.map { it.path })
        assertEquals("趋势图", refs[0].label)
    }

    @Test
    fun relativeDeliverablesGetCardsAndKeepCase() {
        val ref = ChatHtmlRefs.deliverableRef(ChatItem.Deliverable("k", "步数趋势.HTM", "步数趋势.HTM"))
        assertEquals("步数趋势.HTM", ref!!.path)
        assertEquals("", ref.label)
        assertEquals("out/步数.htm", ChatHtmlRefs.deliverableRef(ChatItem.Deliverable("k", "步数", "./out/步数.htm"))!!.path)
        assertNull(ChatHtmlRefs.deliverableRef(ChatItem.Deliverable("k", "x", "../out/x.htm")))
        assertNull(ChatHtmlRefs.deliverableRef(ChatItem.Deliverable("k", "x", "javascript:x.html")))
        val rows = listOf<ChatItem>(
            ChatItem.User("u", "x"),
            ChatItem.Deliverable("d1", "步数趋势.HTM", "步数趋势.HTM"),
            ChatItem.Deliverable("d2", "步数趋势.HTM", "./步数趋势.HTM"),
        )
        assertEquals(listOf("u", "d1"), ChatHtmlRefs.withHtmlPreviews(rows).map { it.key })
    }

    @Test
    fun fileSchemeColonIsNotAPathLabel() {
        assertEquals(listOf("/w/e.html"), ChatHtmlRefs.extract("file:///w/e.html").map { it.path })
        assertEquals(listOf("/w/e.html"), ChatHtmlRefs.extract("- file: /w/e.html").map { it.path })
        assertEquals(listOf("/w/e.html"), ChatHtmlRefs.extract("path：/w/e.html").map { it.path })
    }

    private fun reply(text: String, reasoning: String = "", interrupted: Boolean = false) =
        ChatItem.Assistant("a", text, reasoning, interrupted)

    private fun shownText(rows: List<ChatItem>): String? = (rows.firstOrNull { it is ChatItem.Assistant } as? ChatItem.Assistant)?.text

    @Test
    fun cardRepeatsAreRemovedFromTheDisplayedReplyOnly() {
        val original = reply(
            listOf(
                "页面已生成",
                "[步数趋势.html](file:///w/a.html)",
                "- 路径：/w/a.html",
                "<agent-embed src=\"file:///w/a.html\"></agent-embed>",
                "详见 [这里](file:///w/a.html) 的说明",
                "![图](/w/p.png) 和 [文档](/w/r.pdf)",
                "```",
                "[代码](/w/a.html)",
                "```",
            ).joinToString("\n"),
        )
        val out = ChatHtmlRefs.withHtmlPreviews(listOf(ChatItem.User("u", "x"), original))
        assertEquals(listOf("u", "a", "hp:a:0"), out.map { it.key })
        assertEquals(
            listOf(
                "页面已生成",
                "详见 [这里](file:///w/a.html) 的说明",
                "![图](/w/p.png) 和 [文档](/w/r.pdf)",
                "```",
                "[代码](/w/a.html)",
                "```",
            ),
            shownText(out)!!.lines(),
        )
        assertTrue(original.text.contains("<agent-embed"))
    }

    @Test
    fun embedInsideMixedLineIsDroppedButSentenceStays() {
        val out = ChatHtmlRefs.withHtmlPreviews(
            listOf(reply("看下 <agent-embed src=\"file:///w/a.html\"></agent-embed> 这个页面")),
        )
        assertEquals("看下  这个页面", shownText(out))
        assertEquals(2, out.size)
    }

    @Test
    fun replyThatOnlyRepeatsTheCardDisappears() {
        for (text in listOf(
            "<agent-embed src=\"file:///w/a.html\"></agent-embed>",
            "[a.html](file:///w/a.html)",
            "- 链接：[a.html](/w/a.html)\n路径：/w/a.html",
            "/w/a.html",
        )) {
            val out = ChatHtmlRefs.withHtmlPreviews(listOf(ChatItem.User("u", "x"), reply(text)))
            assertEquals(text, listOf("u", "hp:a:0"), out.map { it.key })
        }
    }

    @Test
    fun emptyReplyIsKeptWhenItHasReasoningOrWasInterrupted() {
        val link = "[a.html](file:///w/a.html)"
        val withReasoning = ChatHtmlRefs.withHtmlPreviews(listOf(reply(link, reasoning = "想法")))
        assertEquals(listOf("a", "hp:a:0"), withReasoning.map { it.key })
        assertEquals("", shownText(withReasoning))
        val interrupted = ChatHtmlRefs.withHtmlPreviews(listOf(reply(link, interrupted = true)))
        assertEquals(listOf("a", "hp:a:0"), interrupted.map { it.key })
    }

    @Test
    fun remainingEmbedsHaveUsableFileLinksAndCodeStaysInert() {
        val example = "``<agent-embed src=\"/w/example.html\"/>``"
        val pages = (1..ChatHtmlRefs.MAX_CARDS_PER_TURN + 1).joinToString("\n") {
            "<agent-embed src=\"file:///w/page%20($it).html\"></agent-embed>"
        }
        val rows = ChatHtmlRefs.withHtmlPreviews(listOf(reply("$example\n$pages")))
        val body = ChatHtmlRefs.stripEmbeds(shownText(rows)!!, linkRemaining = true)
        assertTrue(body.startsWith(example))
        assertEquals(listOf("/w/page (7).html"), ChatImageRefs.fileLinks(body).map { it.path })
        assertEquals(6, rows.filterIsInstance<ChatItem.Deliverable>().size)
    }

    @Test
    fun overlappingEmbedAndLinkKeepSurroundingWords() {
        val text = "[<agent-embed src=\"/w/report.html\"/>](/w/report.html) 附注"
        val rows = ChatHtmlRefs.withHtmlPreviews(listOf(reply(text)))
        assertTrue(shownText(rows)!!.endsWith("附注"))
        assertEquals(1, rows.filterIsInstance<ChatItem.Deliverable>().size)
    }

    @Test
    fun pagesBeyondTheCardLimitKeepTheirLinksAndButtons() {
        val total = ChatHtmlRefs.MAX_CARDS_PER_TURN + 2
        val text = (1..total).joinToString("\n") { "[p$it](/w/p$it.html)" }
        val out = ChatHtmlRefs.withHtmlPreviews(listOf(ChatItem.User("u", "x"), reply(text)))
        assertEquals(ChatHtmlRefs.MAX_CARDS_PER_TURN, out.count { it.key.startsWith("hp:") })
        assertEquals(
            listOf("[p7](/w/p7.html)", "[p8](/w/p8.html)"),
            shownText(out)!!.lines(),
        )
    }

    @Test
    fun userThinkingAndToolRowsAreNeverCleaned() {
        val link = "[a.html](file:///w/a.html)"
        val user = ChatItem.User("u", link)
        val tool = ChatItem.Tool("t", "run_command", "", result = link)
        val out = ChatHtmlRefs.withHtmlPreviews(listOf(user, reply(link, reasoning = link), tool))
        assertEquals(user, out[0])
        assertEquals(link, (out[1] as ChatItem.Assistant).reasoning)
        assertEquals(tool, out.last())
    }

    @Test
    fun successfulPreviewToolRowsGetOneCardAndFailedOnesNone() {
        val ok = ChatItem.Tool("t1", "mcp__dsh__dsh_push_preview", "{}", result = toolResult)
        val failed = ChatItem.Tool("t2", "dsh_push_preview", "{}", result = toolResult, failed = true)
        val other = ChatItem.Tool("t3", "run_command", "{}", result = toolResult)
        val rows = listOf<ChatItem>(ChatItem.User("u", "x"), ok, failed, other, reply("[x](file:///Users/a/ws/%E7%A4%BA%E4%BE%8B%20%E9%A1%B5.html)"))
        val out = ChatHtmlRefs.withHtmlPreviews(rows)
        assertEquals(listOf("u", "t1", "hp:t1", "t2", "t3"), out.map { it.key })
    }

    @Test
    fun deliverableRefsNeedLocalHtml() {
        val ref = ChatHtmlRefs.deliverableRef(ChatItem.Deliverable("k", "仪表盘", "file:///w/dash%20board.html"))
        assertEquals("/w/dash board.html", ref!!.path)
        assertEquals("仪表盘", ref.label)
        assertEquals("", ChatHtmlRefs.deliverableRef(ChatItem.Deliverable("k", "a.html", "/w/a.html"))!!.label)
        assertNull(ChatHtmlRefs.deliverableRef(ChatItem.Deliverable("k", "r", "/w/r.pdf")))
        assertNull(ChatHtmlRefs.deliverableRef(ChatItem.Deliverable("k", "r", "https://e.com/a.html")))
    }

    @Test
    fun insertsOneCardPerPagePerTurnAndDropsDuplicateDeliveries() {
        val rows = listOf<ChatItem>(
            ChatItem.User("u1", "做网页"),
            ChatItem.Assistant("a1", "好了\n<agent-embed src=\"file:///w/a.html\"></agent-embed>\n[b](/w/b.html)", "", false),
            ChatItem.Deliverable("d1", "a.html", "/w/a.html"),
            ChatItem.Deliverable("d2", "c.html", "/w/c.html"),
            ChatItem.Deliverable("d3", "r.pdf", "/w/r.pdf"),
            ChatItem.Deliverable("d4", "c.html", "file:///w/c.html"),
            ChatItem.User("u2", "再来"),
            ChatItem.Assistant("a2", "[a](/w/a.html)", "", false),
            ChatItem.Assistant("a3", "```\n/w/x.html\n```", "", false),
        )
        val out = ChatHtmlRefs.withHtmlPreviews(rows)
        assertEquals(
            listOf("u1", "a1", "hp:a1:0", "hp:a1:1", "d2", "d3", "u2", "hp:a2:0", "a3"),
            out.map { it.key },
        )
        assertEquals(out.size, out.map { it.key }.toSet().size)
        val card = out[2] as ChatItem.Deliverable
        assertEquals("/w/a.html", card.path)
    }

    @Test
    fun realDeliverableComesFirstAndSuppressesTextCard() {
        val rows = listOf<ChatItem>(
            ChatItem.User("u", "x"),
            ChatItem.Deliverable("d1", "a.html", "/w/a.html"),
            ChatItem.Assistant("a1", "[a](/w/a.html)", "", false),
        )
        // The reply only repeated a page whose card already exists, so no empty bubble remains.
        assertEquals(listOf("u", "d1"), ChatHtmlRefs.withHtmlPreviews(rows).map { it.key })
    }

    @Test
    fun userMessagesNeverCreateCards() {
        val rows = listOf<ChatItem>(ChatItem.User("u", "看 [a](/w/a.html)"))
        assertEquals(listOf("u"), ChatHtmlRefs.withHtmlPreviews(rows).map { it.key })
    }

    @Test
    fun rowsWithoutHtmlAreReturnedAsIs() {
        val rows = listOf<ChatItem>(ChatItem.User("u", "hi"), ChatItem.Assistant("a", "hello ![x](/w/a.png)", "", false))
        assertSame(rows, ChatHtmlRefs.withHtmlPreviews(rows))
    }

    @Test
    fun historyAndLiveRepliesAreTreatedAlike() {
        val body = "完成\n[页面](file:///w/a.html)"
        val a = ChatHtmlRefs.withHtmlPreviews(listOf(ChatItem.User("u", "x"), ChatItem.Assistant("h", body, "", false)))
        val b = ChatHtmlRefs.withHtmlPreviews(listOf(ChatItem.User("u", "x"), ChatItem.Assistant("l", body, "", false)))
        assertEquals(listOf("u", "h", "hp:h:0"), a.map { it.key })
        assertEquals(listOf("u", "l", "hp:l:0"), b.map { it.key })
    }
}
