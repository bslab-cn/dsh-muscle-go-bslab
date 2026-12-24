package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatImageRefsTest {
    @Test
    fun normalizesAbsoluteRelativeAndFileUriPaths() {
        assertEquals("/Users/a/图 1.png", ChatImageRefs.normalizePath("/Users/a/图 1.png"))
        assertEquals("/Users/a/图 1.png", ChatImageRefs.normalizePath("file:///Users/a/%E5%9B%BE%201.png#frag"))
        assertEquals("out/a b.PNG", ChatImageRefs.normalizePath("<./out/a b.PNG>"))
        assertEquals("shots/x(1).jpeg", ChatImageRefs.normalizePath("shots/x(1).jpeg"))
        assertEquals("C:/Users/a.png", ChatImageRefs.normalizePath("file:///C:/Users/a.png"))
        assertEquals("C:\\Users\\a.gif", ChatImageRefs.normalizePath("C:\\Users\\a.gif"))
        assertEquals("/a/b.webp", ChatImageRefs.normalizePath("file://localhost/a/b.webp"))
    }

    @Test
    fun keepsLiteralPercentSignsThatAreNotEscapes() {
        assertEquals("/tmp/100%.png", ChatImageRefs.normalizePath("/tmp/100%.png"))
        assertEquals("/tmp/a%2.png", ChatImageRefs.normalizePath("/tmp/a%2.png"))
        assertEquals("/tmp/a b.png", ChatImageRefs.normalizePath("/tmp/a%20b.png"))
    }

    @Test
    fun rejectsUnsafeOrNonImageTargets() {
        assertNull(ChatImageRefs.normalizePath("https://example.com/a.png"))
        assertNull(ChatImageRefs.normalizePath("http://example.com/a.png"))
        assertNull(ChatImageRefs.normalizePath("data:image/png;base64,AAAA"))
        assertNull(ChatImageRefs.normalizePath("content://media/a.png"))
        assertNull(ChatImageRefs.normalizePath("javascript:a.png"))
        assertNull(ChatImageRefs.normalizePath("file://otherhost/a.png"))
        assertNull(ChatImageRefs.normalizePath("../a.png"))
        assertNull(ChatImageRefs.normalizePath("/a/../b.png"))
        assertNull(ChatImageRefs.normalizePath("a/%2e%2e/b.png"))
        assertNull(ChatImageRefs.normalizePath("~/a.png"))
        assertNull(ChatImageRefs.normalizePath("//host/a.png"))
        assertNull(ChatImageRefs.normalizePath("/a%00.png"))
        assertNull(ChatImageRefs.normalizePath("/a/%FF.png"))
        assertNull(ChatImageRefs.normalizePath("/tmp/a.svg"))
        assertNull(ChatImageRefs.normalizePath("/tmp/a.txt"))
        assertNull(ChatImageRefs.normalizePath(""))
        assertNull(ChatImageRefs.normalizePath("/tmp/" + "a".repeat(3000) + ".png"))
    }

    @Test
    fun scansBalancedParenthesesAngleTargetsAndTitles() {
        val links = ChatImageRefs.scanLinks("![](</Users/a/我的 图(2).jpg>) 与 ![p](/Users/a/p (1).webp \"标题\") 和 [x](/a.png)")
        assertEquals(3, links.size)
        assertTrue(links[0].bang)
        assertEquals("/Users/a/我的 图(2).jpg", links[0].target)
        assertEquals("/Users/a/p (1).webp", links[1].target)
        assertEquals("p", links[1].label)
        assertFalse(links[2].bang)
    }

    @Test
    fun extractsOrderedDedupedRefsOutsideCodeAndTables() {
        val text = """
            这是说明
            ![封面](/Users/a/cover.png)
            [查看图片](file:///Users/a/cover.png)
            ![](</Users/a/我的 图(2).jpg>)
            `![no](/Users/a/code.png)`
            ![ext](https://example.com/x.png)
            ```
            ![fence](/Users/a/fence.png)
            ```
            | 列 |
            |---|
            | ![t](/Users/a/table.png) |
            [文档](/Users/a/doc.pdf)
            ![p](/Users/a/p (1).webp "标题")
        """.trimIndent()
        val refs = ChatImageRefs.extract(text)
        assertEquals(
            listOf("/Users/a/cover.png", "/Users/a/我的 图(2).jpg", "/Users/a/p (1).webp"),
            refs.map { it.path },
        )
        assertEquals("封面", refs[0].label)
        assertEquals("", refs[1].label)
        assertEquals("p", refs[2].label)
    }

    @Test
    fun genericLabelsAndFileNamesAreNotCaptions() {
        assertEquals("", ChatImageRefs.cleanLabel("查看图片", "/a/b.png"))
        assertEquals("", ChatImageRefs.cleanLabel("b.png", "/a/b.png"))
        assertEquals("", ChatImageRefs.cleanLabel("  ", "/a/b.png"))
        assertEquals("海边日落", ChatImageRefs.cleanLabel(" 海边日落 ", "/a/b.png"))
    }

    @Test
    fun capsNumberOfPreviewsPerReply() {
        val text = (1..30).joinToString("\n") { "![i$it](/w/img$it.png)" }
        assertEquals(ChatImageRefs.MAX_REFS, ChatImageRefs.extract(text).size)
    }

    @Test
    fun replyWithoutLinksYieldsNothing() {
        assertTrue(ChatImageRefs.extract("普通文字，没有图片。 [a] (b)").isEmpty())
        assertTrue(ChatImageRefs.extract("").isEmpty())
    }

    @Test
    fun removesOnlyPreviewedImageLinksAndKeepsOtherText() {
        val text = listOf(
            "说明文字",
            "![封面](/Users/a/cover.png)",
            "- [查看图片](/Users/a/cover.png)",
            "结果见 ![图](/Users/a/cover.png) 和 [原图](/Users/a/cover.png) 以及 [文档](/Users/a/doc.pdf)",
            "```",
            "![code](/Users/a/cover.png)",
            "```",
            "`![c](/Users/a/cover.png)`",
            "| ![t](/Users/a/cover.png) |",
        ).joinToString("\n")
        val cleaned = ChatImageRefs.removePreviewedLinks(text, setOf("/Users/a/cover.png"))
        assertEquals(
            listOf(
                "说明文字",
                "结果见  和 [原图](/Users/a/cover.png) 以及 [文档](/Users/a/doc.pdf)",
                "```",
                "![code](/Users/a/cover.png)",
                "```",
                "`![c](/Users/a/cover.png)`",
                "| ![t](/Users/a/cover.png) |",
            ),
            cleaned.lines(),
        )
    }

    @Test
    fun lineWithNumberIsNotMistakenForListMarkerResidue() {
        val cleaned = ChatImageRefs.removePreviewedLinks("2024 ![x](/a/b.png)", setOf("/a/b.png"))
        assertEquals("2024 ", cleaned)
    }

    @Test
    fun leavesTextUntouchedWhenNothingIsPreviewed() {
        val text = "![x](/a/b.png)\n普通"
        assertEquals(text, ChatImageRefs.removePreviewedLinks(text, emptySet()))
        assertEquals(text, ChatImageRefs.removePreviewedLinks(text, setOf("/other.png")))
    }

    @Test
    fun deliverableImagesAreRecognisedByExtension() {
        val image = ChatImageRefs.imageDeliverableRef(ChatItem.Deliverable("k1", "封面图", "/w/x.PNG"))
        assertNotNull(image)
        assertEquals("/w/x.PNG", image!!.path)
        assertEquals("封面图", image.label)
        assertEquals("", ChatImageRefs.imageDeliverableRef(ChatItem.Deliverable("k2", "x.PNG", "/w/x.PNG"))!!.label)
        assertNull(ChatImageRefs.imageDeliverableRef(ChatItem.Deliverable("k3", "r.pdf", "/w/r.pdf")))
        assertNull(ChatImageRefs.imageDeliverableRef(ChatItem.Deliverable("k4", "x", "https://a/x.png")))
    }

    @Test
    fun hidesDeliverablesDuplicatedInTheSameTurnOnly() {
        val rows = listOf<ChatItem>(
            ChatItem.User("u1", "画图"),
            ChatItem.Assistant("a1", "完成 ![x](/w/a.png)", "", false),
            ChatItem.Deliverable("d1", "a.png", "/w/a.png"),
            ChatItem.Deliverable("d2", "b.png", "/w/b.png"),
            ChatItem.Deliverable("d3", "b.png", "file:///w/b.png"),
            ChatItem.Deliverable("d4", "r.pdf", "/w/r.pdf"),
            ChatItem.Deliverable("d4b", "r.pdf", "/w/r.pdf"),
            ChatItem.User("u2", "再来"),
            ChatItem.Deliverable("d5", "a.png", "/w/a.png"),
        )
        assertEquals(setOf("d1", "d3"), ChatImageRefs.hiddenDeliverableKeys(rows))
    }

    @Test
    fun hiddenKeysAreEmptyWithoutDeliverables() {
        val rows = listOf<ChatItem>(ChatItem.User("u", "x"), ChatItem.Assistant("a", "![x](/w/a.png)", "", false))
        assertTrue(ChatImageRefs.hiddenDeliverableKeys(rows).isEmpty())
    }

    @Test
    fun historyAndLiveRowsGoThroughTheSameExtraction() {
        val body = "好了\n![图](/w/a.png)\n![图2](/w/b.png)"
        val history = ChatItem.Assistant("h", body, "", false)
        val live = ChatItem.Assistant("l", body, "", false)
        assertEquals(ChatImageRefs.extract(history.text), ChatImageRefs.extract(live.text))
        assertEquals(2, ChatImageRefs.extract(live.text).size)
    }

    @Test
    fun gridLayoutShapes() {
        assertEquals(1, ChatImageLayout.columns(1))
        assertEquals(2, ChatImageLayout.columns(2))
        assertEquals(3, ChatImageLayout.columns(3))
        assertEquals(2, ChatImageLayout.columns(4))
        assertEquals(3, ChatImageLayout.columns(5))
        assertEquals(3, ChatImageLayout.columns(12))
        assertEquals(listOf(3, 2), ChatImageLayout.rows(listOf(1, 2, 3, 4, 5)).map { it.size })
        assertEquals(listOf(1, 2, 3, 4, 5), ChatImageLayout.rows(listOf(1, 2, 3, 4, 5)).flatten())
        assertTrue(ChatImageLayout.rows(emptyList<Int>()).isEmpty())
    }
}
