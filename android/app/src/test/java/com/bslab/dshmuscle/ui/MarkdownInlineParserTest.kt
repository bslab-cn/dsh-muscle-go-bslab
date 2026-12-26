package com.bslab.dshmuscle.ui

import androidx.compose.ui.graphics.Color
import com.bslab.dshmuscle.data.ChatEngine
import com.bslab.dshmuscle.data.ChatImageRefs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownInlineParserTest {

    @Test
    fun parsesVideoLinksNestedInsideBoldHeadersFromRealSession() {
        val src = """
            1. **① 初版基线渲染（[镜头1_场景测试样片.mp4](</Users/demo/workspace/video-demo/clips/镜头1_场景测试样片.mp4>)）**：用于基线对比。
            2. **② 调整参数未挂关键帧（[对照样本_未挂关键帧_720p.mp4](</Users/demo/workspace/video-demo/preview/对照样本_未挂关键帧_720p.mp4>)）**：观察连贯性。
            3. **③ 三维预演脚本与渲染（[生成三维预演.py](</Users/demo/workspace/video-demo/preview/生成三维预演.py>) / [三维分色预演_720p.mp4](</Users/demo/workspace/video-demo/preview/三维分色预演_720p.mp4>)）**：
        """.trimIndent()

        val built = buildInlineAnnotatedString(src, Color.DarkGray, Color.Cyan)
        assertTrue(built.hasLinks)
        val rendered = built.annotated.text
        // Must NOT leak raw Markdown angle-bracket target paths into visible text
        assertFalse(rendered.contains("</Users/demo/"))
        assertTrue(rendered.contains("镜头1_场景测试样片.mp4"))
        assertTrue(rendered.contains("对照样本_未挂关键帧_720p.mp4"))
        assertTrue(rendered.contains("三维分色预演_720p.mp4"))

        val fileAnns = built.annotated.getStringAnnotations(INLINE_FILE_TAG, 0, rendered.length)
        assertEquals(4, fileAnns.size)
        assertEquals(
            "/Users/demo/workspace/video-demo/clips/镜头1_场景测试样片.mp4",
            fileAnns[0].item,
        )
        assertEquals(
            "/Users/demo/workspace/video-demo/preview/对照样本_未挂关键帧_720p.mp4",
            fileAnns[1].item,
        )
        assertEquals(
            "/Users/demo/workspace/video-demo/preview/三维分色预演_720p.mp4",
            fileAnns[3].item,
        )

        // Every character of each video label resolves via findInlineLinkAtOffset (multi-line wrap proof)
        for (ann in fileAnns) {
            for (offset in ann.start until ann.end) {
                val hit = findInlineLinkAtOffset(built.annotated, offset)
                assertEquals(InlineLinkKind.File(ann.item), hit)
            }
        }
        assertNull(findInlineLinkAtOffset(built.annotated, 0))
    }

    @Test
    fun parsesMixedBulletWithMultipleVideosCodeSpansAndTrailingBold() {
        val src = "   - **汇总一处渲染记录**：因 `45cm` 动画时长仅需 `1.3` 秒（原片保留在 [三维控构原片_720p.mp4](</Users/demo/workspace/video-demo/三维控构原片_720p.mp4>)），产出 [三维控构精剪_720p.mp4](</Users/demo/workspace/video-demo/三维控构精剪_720p.mp4>)，并合成了 [同屏对比_四阶段演示_720p.mp4](</Users/demo/workspace/video-demo/同屏对比_四阶段演示_720p.mp4>) 供审看。后续直接设 **`4` 秒（仅 `12` 点数）**。"
        val built = buildInlineAnnotatedString(src, Color.DarkGray, Color.Cyan)
        assertTrue(built.hasLinks)
        val fileAnns = built.annotated.getStringAnnotations(INLINE_FILE_TAG, 0, built.annotated.length)
        assertEquals(3, fileAnns.size)
        assertEquals("三维控构原片_720p.mp4", built.annotated.text.substring(fileAnns[0].start, fileAnns[0].end))
        assertEquals("三维控构精剪_720p.mp4", built.annotated.text.substring(fileAnns[1].start, fileAnns[1].end))
        assertEquals("同屏对比_四阶段演示_720p.mp4", built.annotated.text.substring(fileAnns[2].start, fileAnns[2].end))
    }

    @Test
    fun preservesLiteralPercentAndAsciiParenthesesInFilePaths() {
        val src = "查看 [（12-2026）2%样例规范.docx](</Users/demo/Documents/标准文档/（12-2026）2%样例规范.docx>) 与 [**样片 (1).mp4**](/Users/demo/Videos/样片 (1).mp4) 及 `[假链接](/tmp/nope.mp4)`"
        val built = buildInlineAnnotatedString(src, Color.DarkGray, Color.Cyan)
        val fileAnns = built.annotated.getStringAnnotations(INLINE_FILE_TAG, 0, built.annotated.length)
        // Code span link must NOT be clickable
        assertEquals(2, fileAnns.size)

        // openTarget escapes `%` -> `%25` so downstream percentDecode restores literal `2%样例` without U+FFFD
        val decodedDocx = ChatImageRefs.percentDecode(fileAnns[0].item)
        assertEquals("/Users/demo/Documents/标准文档/（12-2026）2%样例规范.docx", decodedDocx)

        assertEquals("样片 (1).mp4", built.annotated.text.substring(fileAnns[1].start, fileAnns[1].end))
        assertEquals("/Users/demo/Videos/样片 (1).mp4", ChatImageRefs.percentDecode(fileAnns[1].item))
    }

    @Test
    fun sortsApkAndVideosFirstAndMergesClippedAttachmentLinks() {
        val body = """
            代码 [生成三维预演.py](</tmp/生成三维预演.py>)
            文档 [手册.md](</tmp/手册.md#L10-L20>)
            视频 [三维控构精剪_720p.mp4](</tmp/三维控构精剪_720p.mp4>)
            安装包 [app.apk](</tmp/app.apk>)
        """.trimIndent()
        val full = body + "\n请审看 [同屏对比_四阶段演示_720p.mp4](</tmp/同屏对比_四阶段演示_720p.mp4>)："
        val links = mergeAndSortFileLinks(body, full)
        assertEquals(
            listOf(
                "/tmp/app.apk",
                "/tmp/三维控构精剪_720p.mp4",
                "/tmp/同屏对比_四阶段演示_720p.mp4",
                "/tmp/生成三维预演.py",
                "/tmp/手册.md",
            ),
            links.map { it.path },
        )
    }

    @Test
    fun backgroundPhoneBridgeEventsDoNotInvalidateSettledRowsSnapshot() {
        val engine = ChatEngine()
        val assistantEv = JSONObject()
            .put("seq", 10L)
            .put("time", 1000L)
            .put("type", "assistant/message")
            .put(
                "data",
                JSONObject().put(
                    "message",
                    JSONObject().put(
                        "content",
                        JSONArray().put(JSONObject().put("type", "text").put("text", "成片 [demo.mp4](/tmp/demo.mp4)")),
                    ),
                ),
            )
        engine.event(assistantEv)
        val rowsBefore = engine.rows()
        assertNotNull(rowsBefore)
        assertEquals(1, rowsBefore.size)

        val pollRun = JSONObject()
            .put("seq", 11L)
            .put("time", 2000L)
            .put("type", "command/run")
            .put("data", JSONObject().put("commandId", "cmd-pb-1").put("name", "phone-bridge"))
        val pollDone = JSONObject()
            .put("seq", 12L)
            .put("time", 10000L)
            .put("type", "command/done")
            .put("data", JSONObject().put("commandId", "cmd-pb-1").put("kind", "success").put("text", """{"ok":true,"command":null}"""))

        engine.event(pollRun)
        assertSame(rowsBefore, engine.rows())
        engine.event(pollDone)
        assertSame(rowsBefore, engine.rows())
    }
}
