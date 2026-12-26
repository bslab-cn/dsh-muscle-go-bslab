package com.bslab.dshmuscle.ui

import com.bslab.dshmuscle.data.ChatEngine
import com.bslab.dshmuscle.data.ChatItem
import com.bslab.dshmuscle.data.FileChangeKind
import com.bslab.dshmuscle.data.TOOL_RESULT_TRUNCATION_SUFFIX
import com.bslab.dshmuscle.data.capToolResultText
import com.bslab.dshmuscle.data.extractSessionChanges
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplySelectionTextTest {
    @Test
    fun quotePrefixesEveryLineAndEndsWithBlankLine() {
        assertEquals("> 第一行\n> 第二行\n\n", formatSelectionQuote("第一行\n第二行"))
    }

    @Test
    fun quoteKeepsInnerBlankLinesAsBareMarker() {
        assertEquals("> a\n>\n> b\n\n", formatSelectionQuote("a\n\nb"))
    }

    @Test
    fun quoteTrimsEdgeBlankLinesAndNormalizesCrLf() {
        assertEquals("> a\n> b\n\n", formatSelectionQuote("\n\na\r\nb\r\n\n"))
    }

    @Test
    fun quoteOfBlankSelectionIsEmpty() {
        assertEquals("", formatSelectionQuote("  \n \n"))
        assertEquals("", formatSelectionQuote(""))
    }

    @Test
    fun choiceItemQuoteHandlesGroupTitleAndWhitespace() {
        assertEquals(
            "> 施工方案：[1] 稳妥方案\n\n",
            formatChoiceItemQuote("  施工方案  ", " 1 ", "  稳妥方案  "),
        )
        assertEquals(
            "> [A] 仅选项\n\n",
            formatChoiceItemQuote("   ", "A", " 仅选项 "),
        )
        assertEquals(
            "> [2]\n\n",
            formatChoiceItemQuote("", "2", "   "),
        )
    }

    @Test
    fun questionGroupQuoteFormatsHeadingNotesAndOptions() {
        assertEquals(
            "> 请选择方案\n> 可结合工期考虑\n> - [1] 方案甲\n> - [2] 方案乙\n\n",
            formatQuestionGroupQuote(
                groupTitle = "  请选择方案 ",
                notes = listOf("  ", " 可结合工期考虑 "),
                options = listOf(" 1 " to " 方案甲 ", "2" to "方案乙"),
            ),
        )
        assertEquals("", formatQuestionGroupQuote("  ", listOf(""), emptyList()))
    }

    @Test
    fun menuGoesAboveSelectionWhenThereIsRoom() {
        assertEquals(200f, replyMenuTop(300f, 340f, 80f, 20f, 30f, 50f, 1800f), 0.001f)
    }

    @Test
    fun menuGoesBelowSelectionAndClearsHandlesWhenNoRoomAbove() {
        assertEquals(140f + 30f, replyMenuTop(60f, 140f, 80f, 20f, 30f, 50f, 1800f), 0.001f)
    }

    @Test
    fun menuStaysVisibleWhenSelectionStartsOffscreenAndFillsScreen() {
        val top = replyMenuTop(-900f, 3000f, 80f, 20f, 30f, 50f, 1800f)
        assertTrue(top >= 50f)
        assertTrue(top + 80f <= 1800f)
    }

    @Test
    fun menuStaysVisibleWhenSelectionStartsAboveAndEndsBelowViewport() {
        val top = replyMenuTop(-100f, 2500f, 80f, 20f, 30f, 50f, 1800f)
        assertTrue(top >= 50f)
        assertTrue(top + 80f <= 1800f)
    }

    private fun pin(rows: List<String>, prev: String?) =
        pinHeldRow(rows, "draft:1", "draft:1", prev, { it }, { it.startsWith("msg") })

    @Test
    fun pinKeepsRowsWhenDraftStillLive() {
        val rows = listOf("u1", "draft:1")
        assertEquals(rows, pin(rows, "u1"))
    }

    @Test
    fun pinReplacesFinalMessageThatTookDraftsPlace() {
        assertEquals(listOf("u1", "draft:1"), pin(listOf("u1", "msg9"), "u1"))
    }

    @Test
    fun pinInsertsAtOriginalPositionWhenNoReplacementRow() {
        assertEquals(listOf("u1", "draft:1", "tools"), pin(listOf("u1", "tools"), "u1"))
        assertEquals(listOf("draft:1", "u1"), pin(listOf("u1"), null))
    }

    @Test
    fun pinAppendsWhenPreviousRowIsGone() {
        assertEquals(listOf("a", "draft:1"), pin(listOf("a"), "missing"))
    }

    @Test
    fun linkGuardBlocksLongPressAndActiveSelectionOnly() {
        val g = ReplyLinkGuard()
        g.onDown(selectionActive = false)
        assertFalse(g.blocked())
        g.onLongPress()
        assertTrue(g.blocked())
        g.onDown(selectionActive = true)
        assertTrue(g.blocked())
        g.onDown(selectionActive = false)
        assertFalse(g.blocked())
    }

    @Test
    fun chatEngineIndexesThreeHundredToolsAndCapsSurrogateSafeToolOutput() {
        val engine = ChatEngine()
        val bigWithBoundaryEmoji = "a".repeat(7_999) + "🎄" + "b".repeat(13_000)

        for (n in 1..300) {
            val callEv = JSONObject()
                .put("seq", n.toLong())
                .put("type", "tool/call")
                .put(
                    "data",
                    JSONObject()
                        .put("callId", "c$n")
                        .put("name", "run_command")
                        .put("arguments", "{}"),
                )
            engine.event(callEv)
        }

        // Prepend an older page to shift all indices and verify index rebuild.
        val olderUser = JSONObject()
            .put("seq", 0L)
            .put("type", "user/message")
            .put(
                "data",
                JSONObject()
                    .put("source", JSONObject().put("kind", "user"))
                    .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "hi"))),
            )
        engine.prependPage(listOf(olderUser), more = false)

        for (n in 1..300) {
            val output = if (n == 150) bigWithBoundaryEmoji else "ok-$n"
            val resultEv = JSONObject()
                .put("seq", (300 + n).toLong())
                .put("type", "tool/result")
                .put(
                    "data",
                    JSONObject().put(
                        "message",
                        JSONObject()
                            .put("toolCallId", "c$n")
                            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", output))),
                    ),
                )
            engine.event(resultEv)
        }

        val tools = engine.rows().filterIsInstance<ChatItem.Tool>()
        assertEquals(300, tools.size)
        for (n in 1..300) {
            val tool = tools[n - 1]
            assertEquals("tc$n", tool.key)
            if (n == 150) {
                val res = tool.result.orEmpty()
                assertTrue(res.endsWith(TOOL_RESULT_TRUNCATION_SUFFIX))
                val prefix = res.removeSuffix(TOOL_RESULT_TRUNCATION_SUFFIX)
                assertEquals(7_999, prefix.length)
                assertFalse(Character.isHighSurrogate(prefix.last()))
                assertEquals(capToolResultText(bigWithBoundaryEmoji), res)
            } else {
                assertEquals("ok-$n", tool.result)
            }
        }
    }

    @Test
    fun sessionChangesUnwrapsAgyToolInputAndSkipsReadAndRunTools() {
        val rows = listOf(
            ChatItem.Tool(
                key = "t1",
                name = "agy_tool",
                arguments = """{"tool":"edit_file","input":{"Path":"/a/b.kt","Target":"x","Replacement":"y"}}""",
            ),
            ChatItem.Tool(
                key = "t2",
                name = "agy_tool",
                arguments = """{"tool":"run_command","input":{"CommandLine":"ls -la"}}""",
            ),
            ChatItem.Tool(
                key = "t3",
                name = "agy_tool",
                arguments = """{"tool":"read_file","input":{"Path":"/a/c.kt"}}""",
            ),
            ChatItem.Tool(
                key = "t4",
                name = "run_command",
                arguments = "not-json-should-be-skipped",
            ),
            ChatItem.Tool(
                key = "t5",
                name = "read_file",
                arguments = "not-json-should-be-skipped",
            ),
            ChatItem.Tool(
                key = "t6",
                name = "mcp__host__omni_tool",
                arguments = """{"tool":"write_file","input":{"Path":"/a/new.kt","Content":"hello"}}""",
            ),
        )
        val summary = extractSessionChanges(rows)
        assertEquals(2, summary.files.size)

        val edited = summary.files[0]
        assertEquals("/a/b.kt", edited.path)
        assertEquals(FileChangeKind.Modified, edited.kind)
        assertEquals(1, edited.hunks.size)
        assertEquals("x", edited.hunks[0].oldText)
        assertEquals("y", edited.hunks[0].newText)

        val created = summary.files[1]
        assertEquals("/a/new.kt", created.path)
        assertEquals(FileChangeKind.Created, created.kind)
        assertEquals("hello", created.hunks[0].newText)
    }
}
