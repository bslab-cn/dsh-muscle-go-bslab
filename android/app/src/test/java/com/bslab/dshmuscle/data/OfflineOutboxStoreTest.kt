package com.bslab.dshmuscle.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineOutboxStoreTest {
    private fun entry(id: String, host: String = "h1", session: String = "s1", text: String = "hi $id", images: List<ImageAttachment> = emptyList()) =
        OutboxEntry(id, host, session, text, images, steer = false, createdAtMs = 100L)

    @Test
    fun enqueueKeepsFifoOrder() {
        var list = emptyList<OutboxEntry>()
        listOf("a", "b", "c").forEach { list = OfflineOutboxStore.enqueue(list, entry(it)).entries }
        assertEquals(listOf("a", "b", "c"), list.map { it.id })
        assertEquals("a", OfflineOutboxStore.next(list, "h1")?.id)
    }

    @Test
    fun nextOnlyReturnsEntriesOfThatHost() {
        var list = OfflineOutboxStore.enqueue(emptyList(), entry("x", host = "h2")).entries
        list = OfflineOutboxStore.enqueue(list, entry("y", host = "h1")).entries
        assertEquals("y", OfflineOutboxStore.next(list, "h1")?.id)
        assertEquals("x", OfflineOutboxStore.next(list, "h2")?.id)
        assertNull(OfflineOutboxStore.next(list, "h3"))
    }

    @Test
    fun cancelRemovesOnlyThatEntry() {
        var list = emptyList<OutboxEntry>()
        listOf("a", "b", "c").forEach { list = OfflineOutboxStore.enqueue(list, entry(it)).entries }
        list = OfflineOutboxStore.remove(list, "b")
        assertEquals(listOf("a", "c"), list.map { it.id })
        assertEquals(list, OfflineOutboxStore.remove(list, "missing"))
    }

    @Test
    fun capsAtTwentyAndRejectsInsteadOfDroppingOlder() {
        var list = emptyList<OutboxEntry>()
        repeat(OfflineOutboxStore.MAX_ENTRIES) { list = OfflineOutboxStore.enqueue(list, entry("e$it")).entries }
        val over = OfflineOutboxStore.enqueue(list, entry("extra"))
        assertEquals(OutboxReject.FULL, over.rejected)
        assertFalse(over.accepted)
        assertEquals(20, over.entries.size)
        assertEquals("e0", over.entries.first().id)
    }

    @Test
    fun rejectsEmptyAndOversizedImages() {
        assertEquals(OutboxReject.EMPTY, OfflineOutboxStore.enqueue(emptyList(), entry("a", text = "  ")).rejected)
        val img = ImageAttachment("image/jpeg", "A".repeat(10), null)
        val tooMany = entry("b", images = List(OfflineOutboxStore.MAX_IMAGES_PER_ENTRY + 1) { img })
        assertEquals(OutboxReject.TOO_MANY_IMAGES, OfflineOutboxStore.enqueue(emptyList(), tooMany).rejected)
        val big = entry("c", images = listOf(ImageAttachment("image/png", "A".repeat(OfflineOutboxStore.MAX_IMAGE_CHARS_PER_ENTRY + 1), null)))
        assertEquals(OutboxReject.IMAGES_TOO_LARGE, OfflineOutboxStore.enqueue(emptyList(), big).rejected)
        val ok = entry("d", images = List(OfflineOutboxStore.MAX_IMAGES_PER_ENTRY) { img })
        assertTrue(OfflineOutboxStore.enqueue(emptyList(), ok).accepted)
    }

    @Test
    fun rejectsWhenTotalImageCharsBudgetWouldBeExceeded() {
        val chunk = ImageAttachment("image/jpeg", "A".repeat(OfflineOutboxStore.MAX_IMAGE_CHARS_PER_ENTRY), null)
        var list = emptyList<OutboxEntry>()
        val fits = OfflineOutboxStore.MAX_IMAGE_CHARS_TOTAL / OfflineOutboxStore.MAX_IMAGE_CHARS_PER_ENTRY
        repeat(fits) { i ->
            val res = OfflineOutboxStore.enqueue(list, entry("e$i", images = listOf(chunk)))
            assertTrue(res.accepted)
            list = res.entries
        }
        val over = OfflineOutboxStore.enqueue(list, entry("over", images = listOf(chunk)))
        assertEquals(OutboxReject.IMAGES_TOO_LARGE, over.rejected)
        assertFalse(over.accepted)
    }

    @Test
    fun jsonRoundTripPreservesEverything() {
        val img = ImageAttachment("image/png", "QUJD", "p.png")
        val list = listOf(
            entry("a", text = "第一行\n第二行 \"引号\"", images = listOf(img)).copy(steer = true),
            entry("b", images = listOf(ImageAttachment("image/jpeg", "REVG", null))),
        )
        val decoded = OfflineOutboxStore.decode(OfflineOutboxStore.encode(list))
        assertEquals(list, decoded)
    }

    @Test
    fun decodeToleratesGarbageAndDamagedItems() {
        assertTrue(OfflineOutboxStore.decode(null).isEmpty())
        assertTrue(OfflineOutboxStore.decode("not json").isEmpty())
        val raw = """{"entries":[{"id":"","sessionId":"s"},{"id":"ok","hostId":"h","sessionId":"s","text":"t"}]}"""
        assertEquals(listOf("ok"), OfflineOutboxStore.decode(raw).map { it.id })
    }

    @Test
    fun filePersistenceSurvivesReload() {
        val dir = File(System.getProperty("java.io.tmpdir"), "outbox-test-${System.nanoTime()}").also { it.mkdirs() }
        try {
            val file = OfflineOutboxFile(File(dir, "offline_outbox.json"))
            assertTrue(file.load().isEmpty())
            val list = listOf(entry("a"), entry("b"))
            file.save(list)
            assertEquals(list, OfflineOutboxFile(File(dir, "offline_outbox.json")).load())
            file.save(emptyList())
            assertTrue(file.load().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun outboxIsNeverConfusedWithUnknownOutcomeFailures() {
        // A queued entry carries no outcome flag at all; only a FailedSendRecord can be "unknown".
        val queued = entry("a")
        assertTrue(OfflineOutboxStore.enqueue(emptyList(), queued).accepted)
        val failed = FailedSendRecord("h1", "s1", "hi", 2, outcomeUnknown = true)
        // Handing an interrupted entry over keeps the text but lands in FailedSendStore, not the outbox.
        val handed = FailedSendRecord(queued.hostId, queued.sessionId, queued.text, queued.text.length, queued.images, queued.steer, outcomeUnknown = true)
        val records = FailedSendStore.add(emptyMap(), handed)
        assertTrue(FailedSendStore.find(records, "h1", "s1")!!.outcomeUnknown)
        assertFalse(FailedSendRestore.canAutoRestore("", failed))
        val remaining = OfflineOutboxStore.remove(listOf(queued), queued.id)
        assertTrue(remaining.isEmpty())
    }

    @Test
    fun forSessionFiltersByHostAndSession() {
        var list = emptyList<OutboxEntry>()
        list = OfflineOutboxStore.enqueue(list, entry("a", session = "s1")).entries
        list = OfflineOutboxStore.enqueue(list, entry("b", session = "s2")).entries
        list = OfflineOutboxStore.enqueue(list, entry("c", host = "h2", session = "s1")).entries
        assertEquals(listOf("a"), OfflineOutboxStore.forSession(list, "h1", "s1").map { it.id })
    }
}
