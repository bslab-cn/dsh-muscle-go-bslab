package com.bslab.dshmuscle.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoReviewModelTest {

    @Test
    fun formatSpeedHandlesIntegersAndDecimals() {
        assertEquals("0.5x", VideoReviewModel.formatSpeed(0.5f))
        assertEquals("0.75x", VideoReviewModel.formatSpeed(0.75f))
        assertEquals("1x", VideoReviewModel.formatSpeed(1.0f))
        assertEquals("1.25x", VideoReviewModel.formatSpeed(1.25f))
        assertEquals("1.5x", VideoReviewModel.formatSpeed(1.5f))
        assertEquals("2x", VideoReviewModel.formatSpeed(2.0f))
        assertEquals("3x", VideoReviewModel.formatSpeed(3.0f))
    }

    @Test
    fun formatTimecodesUnderAndOverOneHour() {
        assertEquals("00:12.4", VideoReviewModel.formatShortTimecode(12_450L))
        assertEquals("01:02:12.4", VideoReviewModel.formatShortTimecode(3_732_450L))
        assertEquals("00:00.0", VideoReviewModel.formatShortTimecode(-500L))

        assertEquals("00:12.450", VideoReviewModel.formatExactTimecode(12_450L))
        assertEquals("01:02:12.450", VideoReviewModel.formatExactTimecode(3_732_450L))
    }

    @Test
    fun sortNotesOrdersByPositionThenCreatedAt() {
        val n1 = VideoReviewNote(id = "a", positionMs = 15_000L, text = "later", createdAtMs = 100L)
        val n2 = VideoReviewNote(id = "b", positionMs = 5_000L, text = "early-2", createdAtMs = 200L)
        val n3 = VideoReviewNote(id = "c", positionMs = 5_000L, text = "early-1", createdAtMs = 100L)

        val sorted = VideoReviewModel.sortNotes(listOf(n1, n2, n3))
        assertEquals(listOf("c", "b", "a"), sorted.map { it.id })
    }

    @Test
    fun buildBatchPromptFormatsTagsAndFrames() {
        val n1 = VideoReviewNote(
            id = "n1",
            positionMs = 12_450L,
            text = "左上角字幕被裁切",
            tag = VideoReviewTag.Typography,
            framePath = "/tmp/f1.jpg",
            createdAtMs = 1L,
        )
        val n2 = VideoReviewNote(
            id = "n2",
            positionMs = 3_000L,
            text = "开头节奏拖沓，剪短 0.5 秒",
            tag = null,
            framePath = null,
            createdAtMs = 2L,
        )

        val prompt = VideoReviewModel.buildBatchPrompt(
            videoName = "promo.mp4",
            remotePath = "/workspace/promo.mp4",
            notes = listOf(n1, n2),
            attachedFrameIndices = mapOf("n1" to 1),
        )

        val expected = """
            [视频审片返修单] 文件: /workspace/promo.mp4 | 共 2 条修改意见 | 附 1 张关键帧截图
            请按以下时间码逐条修改该视频：
            1. [00:03.000] 开头节奏拖沓，剪短 0.5 秒
            2. [00:12.450] 【文字排版】左上角字幕被裁切（附截图 #1）
        """.trimIndent()
        assertEquals(expected, prompt)
    }

    @Test
    fun buildBatchPromptEmptyNotesReturnsEmptyString() {
        assertEquals("", VideoReviewModel.buildBatchPrompt("a.mp4", null, emptyList()))
    }

    @Test
    fun serializeAndParseDraftRoundTripAndToleratesCorruptJson() {
        val original = listOf(
            VideoReviewNote(
                id = "id-2",
                positionMs = 20_000L,
                text = "背景音乐太大",
                tag = VideoReviewTag.Audio,
                framePath = null,
                createdAtMs = 222L,
            ),
            VideoReviewNote(
                id = "id-1",
                positionMs = 4_200L,
                text = "这里穿帮了",
                tag = VideoReviewTag.Visual,
                framePath = "/cache/frame_1.jpg",
                createdAtMs = 111L,
            ),
        )
        val json = VideoReviewModel.serializeDraft(original)
        val parsed = VideoReviewModel.parseDraft(json)
        assertEquals(2, parsed.size)
        assertEquals("id-1", parsed[0].id)
        assertEquals(VideoReviewTag.Visual, parsed[0].tag)
        assertEquals("/cache/frame_1.jpg", parsed[0].framePath)
        assertEquals("id-2", parsed[1].id)
        assertEquals(VideoReviewTag.Audio, parsed[1].tag)
        assertNull(parsed[1].framePath)

        assertTrue(VideoReviewModel.parseDraft(null).isEmpty())
        assertTrue(VideoReviewModel.parseDraft("").isEmpty())
        assertTrue(VideoReviewModel.parseDraft("{bad json").isEmpty())
    }

    @Test
    fun draftKeyIsStableSixteenHexChars() {
        val k1 = VideoReviewModel.draftKey("/workspace/video/demo.mp4")
        val k2 = VideoReviewModel.draftKey("/workspace/video/demo.mp4")
        val k3 = VideoReviewModel.draftKey("/workspace/video/other.mp4")
        assertEquals(16, k1.length)
        assertEquals(k1, k2)
        assertNotEquals(k1, k3)
        assertTrue(k1.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun parseHostVideoCatalogHandlesValidAndMalformedInput() {
        val json = JSONObject().apply {
            put("pluginInstalled", true)
            put(
                "videos",
                JSONArray().put(
                    JSONObject().apply {
                        put("path", "/Users/demo/out/final.mp4")
                        put("fileName", "final.mp4")
                        put("relPath", "out/final.mp4")
                        put("trackName", "宣传片")
                        put("projectName", "宝世工厂")
                        put("source", "workspace")
                        put("sizeBytes", 12_345_678L)
                        put("mtimeMs", 1_700_000_000_000L)
                    },
                ).put(
                    JSONObject().apply {
                        put("fileName", "missing-path.mp4")
                    },
                ),
            )
        }
        val catalog = VideoReviewModel.parseHostVideoCatalog(json)
        assertTrue(catalog.pluginInstalled)
        assertEquals(1, catalog.videos.size)
        val item = catalog.videos[0]
        assertEquals("/Users/demo/out/final.mp4", item.path)
        assertEquals("final.mp4", item.fileName)
        assertEquals("宝世工厂", item.projectName)
        assertEquals(12_345_678L, item.sizeBytes)

        val empty = VideoReviewModel.parseHostVideoCatalog("not-json")
        assertFalse(empty.pluginInstalled)
        assertTrue(empty.videos.isEmpty())
    }
}
