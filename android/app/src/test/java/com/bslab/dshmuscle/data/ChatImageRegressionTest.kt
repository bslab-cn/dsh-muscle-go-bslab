package com.bslab.dshmuscle.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private fun bytes(n: Int) = ByteArray(n) { (it + 1).toByte() }

private fun expectKind(kind: ChatImageErrorKind, block: suspend () -> Unit) = runBlocking {
    try {
        block()
        fail("expected $kind")
    } catch (e: ChatImageException) {
        assertEquals(kind, e.kind)
    }
}

class ChatImageRegressionTest {
    private val agyResult = "![海岸](file:///works/海岸%20(横).png)\nPath: /works/海岸 (横).png\nInfo: 1024x768"

    private fun agyTool(key: String = "t1", name: String = "agy_image", result: String? = agyResult, failed: Boolean = false) =
        ChatItem.Tool(key, name, "{}", result, failed)

    @Test
    fun encodedExternalLinksAndHiddenSchemesAreRejected() {
        assertNull(ChatImageRefs.normalizePath("https%3A%2F%2Fexample.invalid/img.png"))
        assertNull(ChatImageRefs.normalizePath("file%3A//host/img.png"))
        assertNull(ChatImageRefs.normalizePath("data%3Aimage/png.png"))
        assertEquals("C:/a/b.png", ChatImageRefs.normalizePath("C:/a/b.png"))
    }

    @Test
    fun pathIsDecodedExactlyOnce() {
        assertEquals("/a/100%25/b%231.png", ChatImageRefs.normalizePath("/a/100%2525/b%25231.png"))
        val path = "/a/100%/b#1.png"
        assertEquals(path, ChatImageRefs.normalizePath(ChatImageRefs.openTarget(path)))
    }

    @Test
    fun tildeFencesHideTheirContent() {
        val text = "~~~md\n![a](/a.png)\n~~~\n![b](/b.png)\n```\n![c](/c.png)\n```"
        assertEquals(listOf("/b.png"), ChatImageRefs.extract(text).map { it.path })
        assertEquals(text, ChatImageRefs.removePreviewedLinks(text, setOf("/a.png", "/c.png")))
    }

    @Test
    fun fileButtonsHandleParenthesesSkipCodeAndPreviewedImages() {
        val text = listOf(
            "[海岸 (横)](/works/海岸 (横).pdf)",
            "`[c](/a/code.pdf)`",
            "```",
            "[f](/a/fence.pdf)",
            "```",
            "~~~",
            "[g](/a/g.pdf)",
            "~~~",
            "![封面](/a/cover.png)",
            "[外](https://x/y.pdf)",
            "[重复](file:///works/%E6%B5%B7%E5%B2%B8%20(%E6%A8%AA).pdf)",
        ).joinToString("\n")
        val all = ChatImageRefs.fileLinks(text)
        assertEquals(listOf("/works/海岸 (横).pdf", "/a/cover.png"), all.map { it.path })
        assertEquals("海岸 (横)", all[0].label)
        assertEquals(listOf("/works/海岸 (横).pdf"), ChatImageRefs.fileLinks(text, setOf("/a/cover.png")).map { it.path })
    }

    @Test
    fun agyImageResultBecomesADeliveredImage() {
        val rows = listOf<ChatItem>(ChatItem.User("u", "画"), agyTool())
        val prepared = ChatImageRefs.withToolImages(rows)
        assertEquals(3, prepared.size)
        assertSame(rows[1], prepared[1])
        val d = prepared[2] as ChatItem.Deliverable
        assertEquals("ti:t1:0", d.key)
        val ref = ChatImageRefs.imageDeliverableRef(d)!!
        assertEquals("/works/海岸 (横).png", ref.path)
        assertEquals("海岸", ref.label)
    }

    @Test
    fun otherToolsFailuresAndLateEmbedsAreIgnored() {
        assertTrue(ChatImageRefs.toolImageRefs(agyTool(failed = true)).isEmpty())
        assertTrue(ChatImageRefs.toolImageRefs(agyTool(result = null)).isEmpty())
        assertTrue(ChatImageRefs.toolImageRefs(agyTool(result = "[工具返回异常 · x]\n![a](/a.png)")).isEmpty())
        assertTrue(ChatImageRefs.toolImageRefs(agyTool(name = "read_file")).isEmpty())
        assertTrue(ChatImageRefs.toolImageRefs(agyTool(result = "Path: x\n![a](/a.png)")).isEmpty())
        assertTrue(ChatImageRefs.toolImageRefs(agyTool(result = "![a](https://x/a.png)")).isEmpty())
        assertTrue(ChatImageRefs.toolImageRefs(agyTool(result = "`![a](/a.png)`")).isEmpty())
        assertEquals(1, ChatImageRefs.toolImageRefs(agyTool(name = "mcp__agy__agy_image")).size)
        assertEquals(1, ChatImageRefs.toolImageRefs(agyTool(name = "imagegeneration")).size)
        assertEquals(1, ChatImageRefs.toolImageRefs(agyTool(name = "image_gen")).size)
    }

    @Test
    fun toolRowsWithoutImageToolsAreReturnedUntouched() {
        val rows = listOf<ChatItem>(ChatItem.User("u", "x"), ChatItem.Tool("t", "read_file", "{}", "![a](/a.png)", false))
        assertSame(rows, ChatImageRefs.withToolImages(rows))
    }

    @Test
    fun toolImagesAreDeduplicatedAgainstReplyText() {
        val shownInText = ChatImageRefs.withToolImages(
            listOf(ChatItem.User("u", "画"), agyTool(result = "![x](/w/a.png)"), ChatItem.Assistant("a", "已生成 ![x](/w/a.png)", "", false)),
        )
        assertEquals(setOf("ti:t1:0"), ChatImageRefs.hiddenDeliverableKeys(shownInText))

        val onlyText = ChatImageRefs.withToolImages(
            listOf(ChatItem.User("u", "画"), agyTool(result = "![x](/w/a.png)"), ChatItem.Assistant("a", "已生成", "", false)),
        )
        assertTrue(ChatImageRefs.hiddenDeliverableKeys(onlyText).isEmpty())

        val repeated = ChatImageRefs.withToolImages(
            listOf(
                ChatItem.User("u", "画"),
                agyTool("t1", result = "![x](/w/a.png)"),
                agyTool("t2", result = "![x](/w/a.png)"),
                ChatItem.Deliverable("d", "a.png", "/w/a.png"),
                ChatItem.User("u2", "再画"),
                agyTool("t3", result = "![x](/w/a.png)"),
            ),
        )
        assertEquals(setOf("ti:t2:0", "d"), ChatImageRefs.hiddenDeliverableKeys(repeated))
    }

    @Test
    fun previewLimitCoversTwentyMebibytesInclusive() = runBlocking {
        assertEquals(20L * 1024 * 1024, ChatImageFetcher.MAX_BYTES)
        for (size in listOf(9 * 1024 * 1024, 20 * 1024 * 1024)) {
            val data = ByteArray(size) { (it % 251).toByte() }
            val fetched = ChatImageFetcher.fetch(1024 * 1024) { off, len ->
                val start = off.toInt()
                val end = minOf(size, start + len)
                WorkspaceBytesChunk(data.copyOfRange(start, end), end >= size, size.toLong(), "v", off)
            }
            assertEquals(size, fetched.bytes.size)
            assertEquals(data[size - 1], fetched.bytes[size - 1])
            assertEquals(data[12345], fetched.bytes[12345])
        }
    }

    @Test
    fun overTwentyMebibytesIsRejectedAfterTheFirstBlock() {
        var calls = 0
        expectKind(ChatImageErrorKind.TooLarge) {
            ChatImageFetcher.fetch(1024) { off, _ ->
                calls++
                WorkspaceBytesChunk(bytes(1024), false, 20L * 1024 * 1024 + 1, null, off)
            }
        }
        assertEquals(1, calls)
    }

    @Test
    fun unknownTotalStaysWithinTheSmallerMemoryCap() {
        expectKind(ChatImageErrorKind.TooLarge) {
            ChatImageFetcher.fetch(1024 * 1024) { off, len ->
                WorkspaceBytesChunk(ByteArray(len), false, null, null, off)
            }
        }
    }

    @Test
    fun fetchRejectsBlocksThatDoNotMatchTheRequest() {
        expectKind(ChatImageErrorKind.Corrupt) {
            ChatImageFetcher.fetch(10) { _, _ -> WorkspaceBytesChunk(bytes(10), true, 10L, null, 5L) }
        }
        expectKind(ChatImageErrorKind.Corrupt) {
            ChatImageFetcher.fetch(10) { _, _ -> WorkspaceBytesChunk(bytes(10), false, 30L, null, 0L) }
        }
        expectKind(ChatImageErrorKind.Corrupt) {
            ChatImageFetcher.fetch(10) { off, _ -> WorkspaceBytesChunk(bytes(20), true, 20L, null, off) }
        }
        expectKind(ChatImageErrorKind.Corrupt) {
            ChatImageFetcher.fetch(10) { off, _ -> WorkspaceBytesChunk(ByteArray(0), false, 100L, null, off) }
        }
        expectKind(ChatImageErrorKind.Corrupt) {
            ChatImageFetcher.probe { _, _ -> WorkspaceBytesChunk(bytes(5000), true, 5000L, null, 0L) }
        }
    }

    @Test
    fun fetchRejectsChangingTotalAndEmptyLaterBlocks() {
        expectKind(ChatImageErrorKind.Changed) {
            ChatImageFetcher.fetch(10) { off, _ ->
                WorkspaceBytesChunk(bytes(10), false, if (off == 0L) 30L else 31L, null, off)
            }
        }
        expectKind(ChatImageErrorKind.Network) {
            ChatImageFetcher.fetch(10) { off, _ ->
                WorkspaceBytesChunk(if (off == 0L) bytes(10) else ByteArray(0), false, 30L, null, off)
            }
        }
    }
}
