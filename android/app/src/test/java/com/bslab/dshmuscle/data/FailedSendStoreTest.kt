package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FailedSendStoreTest {
    private fun record(
        host: String = "host-a",
        session: String = "s1",
        text: String = "hello",
        cursor: Int = text.length,
        revision: Long = 1L,
        unknown: Boolean = false,
        images: List<ImageAttachment> = emptyList(),
    ) = FailedSendRecord(
        hostId = host,
        sessionId = session,
        text = text,
        cursor = cursor,
        images = images,
        outcomeUnknown = unknown,
        revision = revision,
    )

    @Test
    fun failuresAreKeptPerComputerAndSession() {
        var map = emptyMap<String, FailedSendRecord>()
        map = FailedSendStore.add(map, record(host = "host-a", session = "s1", text = "A1", revision = 1))
        map = FailedSendStore.add(map, record(host = "host-a", session = "s2", text = "A2", revision = 2))
        map = FailedSendStore.add(map, record(host = "host-b", session = "s1", text = "B1", revision = 3))

        assertEquals("A1", FailedSendStore.find(map, "host-a", "s1")?.text)
        assertEquals("A2", FailedSendStore.find(map, "host-a", "s2")?.text)
        assertEquals("B1", FailedSendStore.find(map, "host-b", "s1")?.text)
        assertNull(FailedSendStore.find(map, "host-c", "s1"))
    }

    @Test
    fun secondFailureOfSameSessionKeepsTheEarlierText() {
        var map = FailedSendStore.add(emptyMap(), record(text = "first", revision = 1))
        map = FailedSendStore.add(map, record(text = "second", revision = 2))

        val merged = FailedSendStore.find(map, "host-a", "s1")!!
        assertEquals("first\n\nsecond", merged.text)
        assertEquals(merged.text.length, merged.cursor)
        assertEquals(2L, merged.revision)
    }

    @Test
    fun unknownOutcomeStaysMarkedAfterMerge() {
        var map = FailedSendStore.add(emptyMap(), record(text = "first", unknown = true, revision = 1))
        map = FailedSendStore.add(map, record(text = "second", unknown = false, revision = 2))
        assertTrue(FailedSendStore.find(map, "host-a", "s1")!!.outcomeUnknown)
    }

    @Test
    fun identicalRetryDoesNotDuplicateText() {
        var map = FailedSendStore.add(emptyMap(), record(text = "same", cursor = 2, revision = 1))
        map = FailedSendStore.add(map, record(text = "same", cursor = 3, revision = 2))
        val merged = FailedSendStore.find(map, "host-a", "s1")!!
        assertEquals("same", merged.text)
        assertEquals(3, merged.cursor)
    }

    @Test
    fun emptyFailureIsNotRecorded() {
        val map = emptyMap<String, FailedSendRecord>()
        assertSame(map, FailedSendStore.add(map, record(text = "   ")))
    }

    @Test
    fun imageOnlyFailureIsRecorded() {
        val img = ImageAttachment("image/jpeg", "AAAA", null)
        val map = FailedSendStore.add(emptyMap(), record(text = "", images = listOf(img)))
        assertEquals(listOf(img), FailedSendStore.find(map, "host-a", "s1")!!.images)
    }

    @Test
    fun removeOnlyDropsTheRevisionThatWasRecovered() {
        val first = record(text = "first", revision = 1)
        var map = FailedSendStore.add(emptyMap(), first)
        // A newer failure arrived while the old one was being recovered.
        map = FailedSendStore.add(map, record(text = "second", revision = 2))

        val afterStaleRemove = FailedSendStore.remove(map, first)
        assertNotNull(FailedSendStore.find(afterStaleRemove, "host-a", "s1"))

        val latest = FailedSendStore.find(map, "host-a", "s1")!!
        assertNull(FailedSendStore.find(FailedSendStore.remove(map, latest), "host-a", "s1"))
    }

    @Test
    fun storeIsBoundedAndDropsTheOldestSession() {
        var map = emptyMap<String, FailedSendRecord>()
        for (i in 0 until FailedSendStore.MAX_RECORDS + 3) {
            map = FailedSendStore.add(map, record(session = "s$i", text = "m$i", revision = i.toLong()))
        }
        assertEquals(FailedSendStore.MAX_RECORDS, map.size)
        assertNull(FailedSendStore.find(map, "host-a", "s0"))
        assertNotNull(FailedSendStore.find(map, "host-a", "s${FailedSendStore.MAX_RECORDS + 2}"))
    }

    @Test
    fun plainFailureRefillsAnEmptyComposerWithOriginalCursor() {
        val rec = record(text = "hello world", cursor = 5)
        assertTrue(FailedSendRestore.canAutoRestore("", rec))
        assertTrue(FailedSendRestore.canAutoRestore("  \n", rec))
        val draft = FailedSendRestore.merge("", rec)
        assertEquals("hello world", draft.text)
        assertEquals(5, draft.cursor)
    }

    @Test
    fun cursorIsClampedWhenRecordIsInconsistent() {
        val draft = FailedSendRestore.merge("", record(text = "abc", cursor = 99))
        assertEquals(3, draft.cursor)
    }

    @Test
    fun newInputIsNeverOverwrittenByAutoRestore() {
        val rec = record(text = "original")
        assertFalse(FailedSendRestore.canAutoRestore("typing something new", rec))
        val draft = FailedSendRestore.merge("typing something new", rec)
        assertEquals("typing something new\n\noriginal", draft.text)
        assertEquals(draft.text.length, draft.cursor)
    }

    @Test
    fun manualRecoveryAppendsAfterNewlineEndedInput() {
        val rec = record(text = "original")
        assertEquals("new\n\noriginal", FailedSendRestore.merge("new\n", rec).text)
        assertEquals("new\n\noriginal", FailedSendRestore.merge("new\n\n", rec).text)
    }

    @Test
    fun unclearOutcomeIsNeverAutoRestoredAndAsksToVerifyFirst() {
        val rec = record(text = "maybe sent", unknown = true)
        assertFalse(FailedSendRestore.canAutoRestore("", rec))
        assertTrue(FailedSendRestore.notice(rec).contains("核对"))
        assertTrue(FailedSendRestore.notice(rec).contains("不会自动重发"))
    }

    @Test
    fun unclearOutcomeNoticeSaysVerifyBeforeRecoveringToAvoidDuplicates() {
        val notice = FailedSendRestore.notice(record(text = "x", unknown = true))
        assertTrue(notice.contains("发送结果不明，请先核对再找回，避免重复发送"))
        assertFalse(FailedSendRestore.notice(record(text = "x")).contains("发送结果不明"))
    }

    @Test
    fun previewShowsOneLineOfTheOriginalWithoutChangingIt() {
        val long = "第一行" + "字".repeat(100)
        val rec = record(text = long + "\n第二行")
        val preview = FailedSendRestore.preview(rec)
        assertTrue(preview.startsWith("第一行"))
        assertTrue(preview.endsWith("…"))
        assertFalse(preview.contains("\n"))
        assertEquals(long + "\n第二行", rec.text)
        assertEquals("短消息", FailedSendRestore.preview(record(text = "  短消息  ")))
        assertEquals("（仅图片）", FailedSendRestore.preview(record(text = "", images = listOf(ImageAttachment("image/jpeg", "AAAA", null)))))
    }

    @Test
    fun longTextIsNeverCutByTheStore() {
        val text = "长".repeat(50_000) + "END"
        val map = FailedSendStore.add(emptyMap(), record(text = text))
        assertEquals(text, FailedSendStore.find(map, "host-a", "s1")!!.text)
    }

    @Test
    fun tooManyPicturesAreLimitedAndTheLossIsReported() {
        val images = (0 until FailedSendStore.MAX_IMAGES_PER_RECORD + 2).map { ImageAttachment("image/jpeg", "AAAA$it", null) }
        val map = FailedSendStore.add(emptyMap(), record(text = "keep me", images = images))
        val stored = FailedSendStore.find(map, "host-a", "s1")!!
        assertEquals(FailedSendStore.MAX_IMAGES_PER_RECORD, stored.images.size)
        assertEquals(2, stored.droppedImageCount)
        assertEquals("keep me", stored.text)
        assertTrue(FailedSendRestore.notice(stored).contains("2 张图片"))
    }

    @Test
    fun oversizedPictureIsDroppedButTextStays() {
        val big = ImageAttachment("image/jpeg", "A".repeat(FailedSendStore.MAX_IMAGE_CHARS_PER_RECORD + 1), null)
        val map = FailedSendStore.add(emptyMap(), record(text = "words", images = listOf(big)))
        val stored = FailedSendStore.find(map, "host-a", "s1")!!
        assertTrue(stored.images.isEmpty())
        assertEquals(1, stored.droppedImageCount)
        assertEquals("words", stored.text)
    }

    @Test
    fun totalPictureMemoryIsBoundedAcrossSessionsOldestLosesPicturesFirst() {
        val chunk = "A".repeat(FailedSendStore.MAX_IMAGE_CHARS_PER_RECORD)
        var map = emptyMap<String, FailedSendRecord>()
        val sessions = FailedSendStore.MAX_IMAGE_CHARS_TOTAL / FailedSendStore.MAX_IMAGE_CHARS_PER_RECORD + 2
        for (i in 0 until sessions) {
            map = FailedSendStore.add(
                map,
                record(session = "s$i", text = "m$i", revision = i.toLong(), images = listOf(ImageAttachment("image/jpeg", chunk, null))),
            )
        }
        val total = map.values.sumOf { r -> r.images.sumOf { it.base64.length } }
        assertTrue(total <= FailedSendStore.MAX_IMAGE_CHARS_TOTAL)
        val oldest = FailedSendStore.find(map, "host-a", "s0")!!
        assertTrue(oldest.images.isEmpty())
        assertEquals(1, oldest.droppedImageCount)
        assertEquals("m0", oldest.text)
        assertEquals(1, FailedSendStore.find(map, "host-a", "s${sessions - 1}")!!.images.size)
    }

    @Test
    fun sameSessionOfAnotherComputerDoesNotShadowTheFirstOne() {
        var map = FailedSendStore.add(emptyMap(), record(host = "host-a", session = "s1", text = "A"))
        map = FailedSendStore.add(map, record(host = "host-b", session = "s1", text = "B", revision = 2))
        assertEquals("A", FailedSendStore.find(map, "host-a", "s1")?.text)
    }

    @Test
    fun noticeMentionsFilesThatMustBeAddedAgain() {
        val rec = record(text = "x").copy(droppedFileNames = listOf("a.pdf"))
        assertTrue(FailedSendRestore.notice(rec).contains("附件"))
    }

    @Test
    fun onlyExplicitRejectionsCountAsNotDelivered() {
        assertFalse(SendFailureClassifier.isOutcomeUnknown("INVALID_MESSAGE"))
        assertFalse(SendFailureClassifier.isOutcomeUnknown("permission_denied"))
        assertTrue(SendFailureClassifier.isOutcomeUnknown("TIMEOUT"))
        assertTrue(SendFailureClassifier.isOutcomeUnknown("NETWORK_ERROR"))
        assertTrue(SendFailureClassifier.isOutcomeUnknown("DISCONNECTED"))
        assertTrue(SendFailureClassifier.isOutcomeUnknown(null))
    }
}
