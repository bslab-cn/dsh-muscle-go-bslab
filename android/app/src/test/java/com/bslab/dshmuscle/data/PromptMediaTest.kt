package com.bslab.dshmuscle.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.Instant
import java.time.ZoneOffset

class PromptMediaTest {

    @Test
    fun uniqueVoiceFileNameUsesWavAndChangesPerCall() {
        val now = Instant.parse("2026-12-21T06:00:00Z")
        val a = uniqueVoiceFileName(now = now, zoneId = ZoneOffset.UTC, nonce = "abc12345")
        val b = uniqueVoiceFileName(now = now, zoneId = ZoneOffset.UTC, nonce = "def67890")
        assertEquals("voice_20261221_060000_abc12345.wav", a)
        assertEquals("voice_20261221_060000_def67890.wav", b)
        assertTrue(a.endsWith(".wav"))
        assertTrue(b.endsWith(".wav"))
    }

    @Test
    fun resolveAttachmentFileNameAppendsMimeExtensionWhenMissing() {
        assertEquals("memo.wav", resolveAttachmentFileName("memo", null, "audio/wav"))
        assertEquals("clip.mp4", resolveAttachmentFileName("clip", null, "video/mp4"))
        assertEquals("track.mp3", resolveAttachmentFileName("track", null, "audio/mpeg; charset=binary"))
        assertEquals("voice.m4a", resolveAttachmentFileName("voice", null, "audio/x-m4a"))
        assertEquals("note.ogg", resolveAttachmentFileName("note", null, "audio/ogg"))
        assertEquals("keep.wav", resolveAttachmentFileName("keep.wav", null, "audio/mpeg"))
        assertEquals("attachment.bin", resolveAttachmentFileName(null, null, null))
        assertEquals("attachment.wav", resolveAttachmentFileName(null, null, "audio/wav"))
        assertEquals("a_b.mp4", resolveAttachmentFileName("a/b", null, "video/mp4"))
    }

    @Test
    fun readBytesUpToStopsWithoutReadingUnboundedStream() {
        var bytesRead = 0
        val infiniteStream = object : InputStream() {
            override fun read(): Int {
                bytesRead++
                return 0x2A
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = minOf(len, 16 * 1024)
                for (i in 0 until n) b[off + i] = 0x2A
                bytesRead += n
                return n
            }
        }
        val res = readBytesUpTo(infiniteStream, 1024)
        assertTrue(res.exceeded)
        assertEquals(0, res.bytes.size)
        assertEquals(1025, bytesRead)
    }

    @Test
    fun readBytesLimitedReturnsExactBytesWhenWithinCap() {
        val data = byteArrayOf(1, 2, 3, 4, 5)
        val got = readBytesLimited(ByteArrayInputStream(data), maxBytes = 5)
        assertArrayEquals(data, got)
    }

    @Test(expected = IllegalArgumentException::class)
    fun readBytesLimitedRejectsOversizedStream() {
        val data = ByteArray(1025) { 7 }
        readBytesLimited(ByteArrayInputStream(data), maxBytes = 1024)
    }

    @Test(expected = IllegalStateException::class)
    fun readBytesLimitedRejectsEmptyStream() {
        readBytesLimited(ByteArrayInputStream(ByteArray(0)), maxBytes = 1024)
    }

    @Test
    fun extractFileAttachmentNamesReadsAttachmentNameAndFallback() {
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", "请听这段"))
            .put(JSONObject().put("type", "file").put("attachment", JSONObject().put("name", "voice_1.wav")))
            .put(JSONObject().put("type", "file").put("name", "short.mp4"))
            .put(JSONObject().put("type", "file"))
        assertEquals(
            listOf("voice_1.wav", "short.mp4", "附件"),
            extractFileAttachmentNames(content),
        )
    }

    @Test
    fun chatEngineEchoesPureFileAndMixedMessagesWithoutDuplicates() {
        val engine = ChatEngine()
        engine.addPending("p1", "", 0, files = listOf("voice_1.wav"))
        engine.bindPending("req-1", "p1")

        val echo = JSONObject()
            .put("seq", 1)
            .put("type", "user/message")
            .put(
                "data",
                JSONObject()
                    .put("source", JSONObject().put("kind", "user").put("rpcId", "req-1"))
                    .put(
                        "content",
                        JSONArray().put(
                            JSONObject().put("type", "file").put("attachment", JSONObject().put("name", "voice_1.wav")),
                        ),
                    ),
            )
        engine.event(echo)
        val rows = engine.rows()
        assertEquals(1, rows.size)
        val user = rows[0] as ChatItem.User
        assertEquals("", user.text)
        assertEquals(listOf("voice_1.wav"), user.files)
        assertFalse(user.pending)
    }

    @Test
    fun receiptFreeEchoMatchesOnlyOneTurnAndKeepsLaterResends() {
        val engine = ChatEngine()
        fun queue(key: String, name: String) {
            engine.addPending(key, "看和听", 1, files = listOf(name, "clip.mp4"))
            engine.bindPending("req-$key", key)
            engine.confirmSent("req-$key", key, queued = true)
        }
        fun echo(seq: Int, name: String) {
            fun file(n: String) = JSONObject().put("type", "file").put("attachment", JSONObject().put("name", n))
            val blocks = JSONArray().put(JSONObject().put("type", "text").put("text", "看和听"))
                .put(JSONObject().put("type", "image")).put(file(name)).put(file("clip.mp4"))
            engine.event(JSONObject().put("seq", seq).put("type", "user/message").put("data",
                JSONObject().put("source", JSONObject().put("kind", "user")).put("content", blocks)))
        }
        queue("p1", "a.wav")
        queue("p2", "b.wav")
        echo(1, "b.wav")
        assertEquals(listOf("p1"), engine.rows().filterIsInstance<ChatItem.User>().filter { it.queued }.map { it.key })
        echo(2, "a.wav")
        queue("p3", "a.wav")
        assertEquals(3, engine.rows().size)
        echo(3, "a.wav")
        assertEquals(3, engine.rows().size)
        assertTrue(engine.rows().filterIsInstance<ChatItem.User>().all { !it.queued && !it.pending && it.images == 1 && it.files.size == 2 })
    }

    @Test
    fun chatEngineReloadsPureFileFromSnapshotAndPrependPage() {
        val engine = ChatEngine()
        val older = JSONObject()
            .put("seq", 1)
            .put("type", "user/message")
            .put(
                "data",
                JSONObject()
                    .put("source", JSONObject().put("kind", "user"))
                    .put(
                        "content",
                        JSONArray().put(
                            JSONObject().put("type", "file").put("attachment", JSONObject().put("name", "old.mp4")),
                        ),
                    ),
            )
        val snap = JSONObject()
            .put("hasMore", true)
            .put(
                "records",
                JSONArray().put(
                    JSONObject().put(
                        "event",
                        JSONObject()
                            .put("seq", 2)
                            .put("type", "user/message")
                            .put(
                                "data",
                                JSONObject()
                                    .put("source", JSONObject().put("kind", "user"))
                                    .put(
                                        "content",
                                        JSONArray()
                                            .put(JSONObject().put("type", "text").put("text", "混发说明"))
                                            .put(JSONObject().put("type", "file").put("attachment", JSONObject().put("name", "voice.wav"))),
                                    ),
                            ),
                    ),
                ),
            )
        engine.snapshot(snap)
        engine.prependPage(listOf(older), more = false)
        val rows = engine.rows()
        assertEquals(2, rows.size)
        assertEquals(listOf("old.mp4"), (rows[0] as ChatItem.User).files)
        assertEquals("混发说明", (rows[1] as ChatItem.User).text)
        assertEquals(listOf("voice.wav"), (rows[1] as ChatItem.User).files)
    }

    @Test
    fun canSendPromptBlocksWhileUploadingOrEncoding() {
        assertFalse(canSendPrompt(enabled = true, uploadingFile = true, encodingImages = false, text = "hi", imageCount = 0, stagedFileCount = 1))
        assertFalse(canSendPrompt(enabled = true, uploadingFile = false, encodingImages = true, text = "hi", imageCount = 1, stagedFileCount = 0))
        assertFalse(canSendPrompt(enabled = false, uploadingFile = false, encodingImages = false, text = "hi", imageCount = 0, stagedFileCount = 0))
        assertFalse(canSendPrompt(enabled = true, uploadingFile = false, encodingImages = false, text = "   ", imageCount = 0, stagedFileCount = 0))
        assertTrue(canSendPrompt(enabled = true, uploadingFile = false, encodingImages = false, text = "", imageCount = 0, stagedFileCount = 1))
        assertTrue(canSendPrompt(enabled = true, uploadingFile = false, encodingImages = false, text = "", imageCount = 1, stagedFileCount = 0))
        assertTrue(canSendPrompt(enabled = true, uploadingFile = false, encodingImages = false, text = "你好", imageCount = 0, stagedFileCount = 0))
    }

    @Test
    fun estimatePcm16WavSecondsCalculatesDuration() {
        assertEquals(0, estimatePcm16WavSeconds(44))
        assertEquals(1, estimatePcm16WavSeconds(44 + 32_000))
        assertEquals(3, estimatePcm16WavSeconds(44 + 96_000))
    }
}
