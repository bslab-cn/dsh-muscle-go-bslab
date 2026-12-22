package com.bslab.dshmuscle.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ConversationMarkdownExporterTest {
    @Test
    fun malformedLastPageCannotSilentlyTruncateExport() = runBlocking {
        val records = JSONArray().put(JSONObject().put("event", userEvent(1, "正文")))
        val page = JSONObject().put("records", records)
        assertFalse(HistoryPage.parse(page).completeResponse)
        page.put("hasMore", false)
        assertTrue(HistoryPage.parse(page).completeResponse)
        records.put(JSONObject())
        try {
            ConversationMarkdownExporter.export("s", "对话", 2, fetchPage = { _, _, _ -> HistoryPage.parse(page) })
            fail("无效的末页记录不能忽略")
        } catch (e: ConversationExportException) {
            assertTrue(e.message.orEmpty().contains("不完整"))
        }
    }

    private fun userEvent(
        seq: Long,
        text: String? = null,
        kind: String = "user",
        time: Long = 1_700_000_000_000L + seq * 1_000L,
        extraContent: List<JSONObject> = emptyList(),
    ): JSONObject {
        val content = JSONArray()
        if (text != null) {
            content.put(JSONObject().put("type", "text").put("text", text))
        }
        extraContent.forEach { content.put(it) }
        return JSONObject()
            .put("seq", seq)
            .put("time", time)
            .put("type", "user/message")
            .put(
                "data",
                JSONObject()
                    .put("source", JSONObject().put("kind", kind))
                    .put("content", content),
            )
    }

    private fun assistantEvent(
        seq: Long,
        text: String? = null,
        reasoning: String? = null,
        interrupted: Boolean = false,
        time: Long = 1_700_000_000_000L + seq * 1_000L,
        extraContent: List<JSONObject> = emptyList(),
    ): JSONObject {
        val content = JSONArray()
        if (reasoning != null) {
            content.put(JSONObject().put("type", "reasoning").put("text", reasoning))
        }
        if (text != null) {
            content.put(JSONObject().put("type", "text").put("text", text))
        }
        extraContent.forEach { content.put(it) }
        return JSONObject()
            .put("seq", seq)
            .put("time", time)
            .put("type", "assistant/message")
            .put("data", JSONObject().put("interrupted", interrupted).put("message", JSONObject().put("content", content)))
    }

    private fun otherEvent(seq: Long, type: String, data: JSONObject = JSONObject()): JSONObject =
        JSONObject().put("seq", seq).put("time", 1_700_000_000_000L + seq * 1_000L).put("type", type).put("data", data)

    @Test
    fun multiPageExportConcatenatesInOrderDeduplicatesAndIgnoresBeyondSnapshot() = runBlocking {
        val allEvents = listOf(
            userEvent(0, "第一条问题"),
            assistantEvent(1, "第一条回答", reasoning = "内部推理不可导出"),
            otherEvent(2, "tool/call", JSONObject().put("name", "bash").put("arguments", "secret")),
            otherEvent(3, "tool/result", JSONObject().put("content", "log output")),
            userEvent(4, "第二条问题"),
            assistantEvent(5, "第二条回答"),
            userEvent(6, "快照之后的最新消息"),
        )
        val requestedCursors = mutableListOf<Long>()
        val result = ConversationMarkdownExporter.export(
            sessionId = "s-1",
            sessionTitle = "多页测试",
            throughSeq = 5L,
            pageSize = 2,
            exportedAtMs = 1_700_000_010_000L,
            timeZone = TimeZone.getTimeZone("UTC"),
            fetchPage = { through, before, _ ->
                assertEquals(5L, through)
                requestedCursors += before
                when (before) {
                    6L -> HistoryPage(
                        // Deliberately unsorted inside page + includes one event > throughSeq
                        events = listOf(allEvents[6], allEvents[5], allEvents[4]),
                        hasMore = true,
                    )
                    4L -> HistoryPage(
                        // Overlapping boundary seq=4 must be deduplicated
                        events = listOf(allEvents[4], allEvents[3], allEvents[2]),
                        hasMore = true,
                    )
                    2L -> HistoryPage(
                        events = listOf(allEvents[1], allEvents[0]),
                        hasMore = false,
                    )
                    else -> fail("Unexpected beforeSeq: $before").let { error("unreachable") }
                }
            },
        )

        assertEquals(listOf(6L, 4L, 2L), requestedCursors)
        assertEquals(3, result.pagesLoaded)
        assertEquals(6, result.eventCount)
        assertEquals(4, result.messageCount)
        val md = result.markdown
        assertTrue(md.indexOf("第一条问题") < md.indexOf("第一条回答"))
        assertTrue(md.indexOf("第一条回答") < md.indexOf("第二条问题"))
        assertTrue(md.indexOf("第二条问题") < md.indexOf("第二条回答"))
        assertEquals(1, Regex("第二条问题").findAll(md).count())
        assertFalse(md.contains("内部推理不可导出"))
        assertFalse(md.contains("tool/call"))
        assertFalse(md.contains("log output"))
        assertFalse(md.contains("快照之后的最新消息"))
    }

    @Test
    fun filteringPreservesCodeBlocksFiltersNonUserAndRedactsAttachmentPathsAndRawData() {
        val codeSample = "```kotlin\nfun greet() {\n    println(\"hi\")\n}\n```"
        val events = listOf(
            userEvent(0, "系统注入", kind = "system"),
            userEvent(
                seq = 1,
                text = "请审查这些附件",
                extraContent = listOf(
                    JSONObject()
                        .put("type", "image")
                        .put("mediaType", "image/png")
                        .put("name", "file:///Users/private/secret/shot.png?token=abc")
                        .put("data", "BASE64_RAW_IMAGE_SECRET"),
                    JSONObject()
                        .put("type", "file")
                        .put("mediaType", "application/pdf")
                        .put("path", "/Users/private/docs/contract.pdf")
                        .put("receiptId", "rcpt-secret-999"),
                    JSONObject()
                        .put("type", "file")
                        .put("name", "voice-note.wav"),
                    JSONObject()
                        .put("type", "video")
                        .put("mediaType", "video/mp4")
                        .put("name", "demo.mp4")
                        .put("url", "content://media/private/123"),
                ),
            ),
            assistantEvent(2, reasoning = "只有思考没有正文"),
            otherEvent(3, "deliverables/presented", JSONObject().put("path", "/Users/private/out.zip")),
            assistantEvent(
                seq = 4,
                text = "没问题，示例代码如下：\n\n$codeSample",
                reasoning = "隐藏草稿思考",
                interrupted = true,
            ),
        )

        val messages = ConversationMarkdownExporter.extractMessages(events)
        assertEquals(2, messages.size)
        val md = ConversationMarkdownExporter.renderMarkdown("代码审查", messages, 1_700_000_010_000L, TimeZone.getTimeZone("UTC"))

        assertFalse(md.contains("系统注入"))
        assertFalse(md.contains("只有思考没有正文"))
        assertFalse(md.contains("隐藏草稿思考"))
        assertFalse(md.contains("/Users/private"))
        assertFalse(md.contains("contract.pdf"))
        assertFalse(md.contains("BASE64_RAW_IMAGE_SECRET"))
        assertFalse(md.contains("rcpt-secret-999"))
        assertFalse(md.contains("token=abc"))
        assertFalse(md.contains("content://media/private/123"))
        assertTrue(md.contains("- [图片] shot.png (image/png)"))
        assertTrue(md.contains("- [文件] (application/pdf)"))
        assertTrue(md.contains("- [音频] voice-note.wav"))
        assertTrue(md.contains("- [视频] demo.mp4 (video/mp4)"))
        assertTrue(md.contains(codeSample))
        assertTrue(md.contains("回复已中断"))
    }

    @Test
    fun paginationIntegrityErrorsFailExplicitly() = runBlocking {
        // 1. Empty page with hasMore = true
        expectExportError {
            ConversationMarkdownExporter.loadAllEvents("s", 5L, fetchPage = { _, _, _ ->
                HistoryPage(events = emptyList(), hasMore = true)
            })
        }

        // 2. No progress (returned seq >= beforeSeq)
        expectExportError {
            ConversationMarkdownExporter.loadAllEvents("s", 5L, fetchPage = { _, before, _ ->
                HistoryPage(events = listOf(userEvent(before, "dup")), hasMore = true)
            })
        }

        // 3. Missing seq field
        expectExportError {
            ConversationMarkdownExporter.loadAllEvents("s", 5L, fetchPage = { _, _, _ ->
                HistoryPage(events = listOf(JSONObject().put("type", "user/message")), hasMore = false)
            })
        }

        // 4. Reached seq 0 yet hasMore is still true
        expectExportError {
            ConversationMarkdownExporter.loadAllEvents("s", 2L, fetchPage = { _, _, _ ->
                HistoryPage(events = listOf(userEvent(0, "origin")), hasMore = true)
            })
        }

        // 5. Exceeds maxPages guard
        expectExportError {
            ConversationMarkdownExporter.loadAllEvents(
                sessionId = "s",
                throughSeq = 10L,
                maxPages = 2,
                fetchPage = { _, before, _ ->
                    HistoryPage(events = listOf(userEvent(before - 1L, "x")), hasMore = true)
                },
            )
        }

        // 6. Empty conversation / only internal events
        val emptyErr = expectExportError {
            ConversationMarkdownExporter.export(
                sessionId = "s",
                sessionTitle = "空会话",
                throughSeq = 1L,
                fetchPage = { _, _, _ ->
                    HistoryPage(events = listOf(otherEvent(0, "turn/start"), assistantEvent(1, reasoning = "only thought")), hasMore = false)
                },
            )
        }
        assertTrue(emptyErr.isEmpty)

        // 7. Negative throughSeq
        val negErr = expectExportError {
            ConversationMarkdownExporter.export("s", "空会话", throughSeq = -1L, fetchPage = { _, _, _ -> error("unreachable") })
        }
        assertTrue(negErr.isEmpty)
    }

    @Test
    fun transientPageErrorRetriesAndPersistentErrorNeverReturnsPartialData() = runBlocking {
        val attempts = AtomicInteger(0)
        val ok = ConversationMarkdownExporter.export(
            sessionId = "s",
            sessionTitle = "重试测试",
            throughSeq = 1L,
            maxRetriesPerPage = 2,
            retryDelayMs = { 0L },
            fetchPage = { _, before, _ ->
                val n = attempts.incrementAndGet()
                if (before == 2L && n == 1) {
                    throw IOException("network reset")
                }
                if (before == 2L) HistoryPage(listOf(assistantEvent(1, "答")), hasMore = true)
                else HistoryPage(listOf(userEvent(0, "问")), hasMore = false)
            },
        )
        assertEquals(2, ok.messageCount)
        assertEquals(3, attempts.get())

        // Second page persistently fails -> must throw, never return partial markdown.
        val failAttempts = AtomicInteger(0)
        expectExportError {
            ConversationMarkdownExporter.export(
                sessionId = "s",
                sessionTitle = "失败测试",
                throughSeq = 1L,
                maxRetriesPerPage = 1,
                retryDelayMs = { 0L },
                fetchPage = { _, before, _ ->
                    failAttempts.incrementAndGet()
                    if (before == 2L) HistoryPage(listOf(assistantEvent(1, "部分回复")), hasMore = true)
                    else throw IOException("5G timeout")
                },
            )
        }
        assertEquals(3, failAttempts.get()) // 1 initial + (1 initial + 1 retry)
    }

    @Test
    fun hostOrSessionSwitchCancelsImmediatelyWithoutRetrying() = runBlocking {
        val valid = AtomicBoolean(true)
        val calls = AtomicInteger(0)
        try {
            ConversationMarkdownExporter.loadAllEvents(
                sessionId = "s",
                throughSeq = 5L,
                maxRetriesPerPage = 3,
                retryDelayMs = { 0L },
                isStillValid = { valid.get() },
                fetchPage = { _, before, _ ->
                    calls.incrementAndGet()
                    valid.set(false)
                    HistoryPage(listOf(userEvent(before - 1L, "msg")), hasMore = true)
                },
            )
            fail("Expected CancellationException when snapshot becomes invalid")
        } catch (_: CancellationException) {
            assertEquals(1, calls.get())
        }
    }

    @Test
    fun sanitizeFileNameProducesSafeCrossPlatformMarkdownNames() {
        assertEquals("项目需求讨论.md", ConversationMarkdownExporter.sanitizeFileName("项目需求讨论"))
        assertEquals("a b c d e f g.md", ConversationMarkdownExporter.sanitizeFileName("""a/b\c:d*e?f"g<>|"""))
        assertEquals("对话记录.md", ConversationMarkdownExporter.sanitizeFileName("   "))
        assertEquals("对话记录.md", ConversationMarkdownExporter.sanitizeFileName(".."))
        assertEquals("对话记录.md", ConversationMarkdownExporter.sanitizeFileName("///"))
        assertEquals("notes.md", ConversationMarkdownExporter.sanitizeFileName("notes.md"))
        assertEquals("_CON.md", ConversationMarkdownExporter.sanitizeFileName("CON"))
        assertEquals("_nul.md", ConversationMarkdownExporter.sanitizeFileName("nul.md"))

        val longTitle = "很长".repeat(50) + "🙂".repeat(10)
        val sanitized = ConversationMarkdownExporter.sanitizeFileName(longTitle)
        assertTrue(sanitized.endsWith(".md"))
        val stem = sanitized.removeSuffix(".md")
        assertTrue(stem.codePointCount(0, stem.length) <= 60)
        // Ensure valid UTF-16 (no dangling surrogate)
        stem.forEachIndexed { idx, ch ->
            if (Character.isHighSurrogate(ch)) {
                assertTrue(idx + 1 < stem.length && Character.isLowSurrogate(stem[idx + 1]))
            }
        }
    }

    private suspend fun expectExportError(block: suspend () -> Any): ConversationExportException {
        try {
            block()
            fail("Expected ConversationExportException")
        } catch (e: ConversationExportException) {
            return e
        }
        error("unreachable")
    }
}
