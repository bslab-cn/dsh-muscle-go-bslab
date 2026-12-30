package com.bslab.dshmuscle.data

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * A message the person sent while the link was clearly down (offline / connecting / reconnecting).
 * It never reached the computer, so it is safe to send once the link is back.
 *
 * This is deliberately NOT a [FailedSendRecord]: a failed send with an unclear outcome may already
 * have arrived and is never resent automatically.
 */
data class OutboxEntry(
    val id: String,
    val hostId: String,
    val sessionId: String,
    val text: String,
    val images: List<ImageAttachment> = emptyList(),
    val steer: Boolean = false,
    val createdAtMs: Long = 0L,
)

enum class OutboxReject { EMPTY, FULL, TOO_MANY_IMAGES, IMAGES_TOO_LARGE }

data class OutboxEnqueueResult(
    val entries: List<OutboxEntry>,
    val rejected: OutboxReject? = null,
) {
    val accepted: Boolean get() = rejected == null
}

/** Pure queue operations plus JSON encoding. Entries are kept in FIFO order. */
object OfflineOutboxStore {
    const val MAX_ENTRIES = 20
    const val MAX_IMAGES_PER_ENTRY = 20

    /** Sizes count base64 characters, like [FailedSendStore]. */
    const val MAX_IMAGE_CHARS_PER_ENTRY = 15_000_000
    const val MAX_IMAGE_CHARS_TOTAL = 32_000_000

    private fun imageChars(entry: OutboxEntry): Int = entry.images.sumOf { it.base64.length }

    /** Appends [incoming]; a message that does not fit is rejected whole, never silently trimmed. */
    fun enqueue(entries: List<OutboxEntry>, incoming: OutboxEntry): OutboxEnqueueResult {
        if (incoming.text.isBlank() && incoming.images.isEmpty()) return OutboxEnqueueResult(entries, OutboxReject.EMPTY)
        if (entries.size >= MAX_ENTRIES) return OutboxEnqueueResult(entries, OutboxReject.FULL)
        if (incoming.images.size > MAX_IMAGES_PER_ENTRY) return OutboxEnqueueResult(entries, OutboxReject.TOO_MANY_IMAGES)
        val chars = imageChars(incoming)
        if (chars > MAX_IMAGE_CHARS_PER_ENTRY || entries.sumOf(::imageChars) + chars > MAX_IMAGE_CHARS_TOTAL) {
            return OutboxEnqueueResult(entries, OutboxReject.IMAGES_TOO_LARGE)
        }
        return OutboxEnqueueResult(entries + incoming)
    }

    fun forSession(entries: List<OutboxEntry>, hostId: String?, sessionId: String): List<OutboxEntry> =
        entries.filter { it.hostId == hostId.orEmpty() && it.sessionId == sessionId }

    /** Oldest entry of [hostId] (FIFO), or null. */
    fun next(entries: List<OutboxEntry>, hostId: String?): OutboxEntry? =
        entries.firstOrNull { it.hostId == hostId.orEmpty() }

    fun remove(entries: List<OutboxEntry>, id: String): List<OutboxEntry> = entries.filterNot { it.id == id }

    fun preview(entry: OutboxEntry, maxChars: Int = 40): String {
        val first = entry.text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
            ?: return if (entry.images.isNotEmpty()) "（仅图片）" else ""
        return if (first.length > maxChars) first.take(maxChars) + "…" else first
    }

    fun encode(entries: List<OutboxEntry>): String {
        val array = JSONArray()
        entries.forEach { e ->
            array.put(
                JSONObject()
                    .put("id", e.id)
                    .put("hostId", e.hostId)
                    .put("sessionId", e.sessionId)
                    .put("text", e.text)
                    .put("steer", e.steer)
                    .put("createdAtMs", e.createdAtMs)
                    .put(
                        "images",
                        JSONArray().also { arr ->
                            e.images.forEach { img ->
                                arr.put(
                                    JSONObject()
                                        .put("mediaType", img.mediaType)
                                        .put("base64", img.base64)
                                        .put("name", img.name ?: JSONObject.NULL),
                                )
                            }
                        },
                    ),
            )
        }
        return JSONObject().put("version", 1).put("entries", array).toString()
    }

    /** Tolerant decode: damaged items are skipped, the cap and image limits are re-applied. */
    fun decode(raw: String?): List<OutboxEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        val array = runCatching { JSONObject(raw).optJSONArray("entries") }.getOrNull() ?: return emptyList()
        var result = emptyList<OutboxEntry>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
            val sessionId = o.optString("sessionId").takeIf { it.isNotBlank() } ?: continue
            val images = ArrayList<ImageAttachment>()
            val imgs = o.optJSONArray("images")
            if (imgs != null) {
                for (j in 0 until imgs.length()) {
                    val img = imgs.optJSONObject(j) ?: continue
                    val b64 = img.optString("base64")
                    if (b64.isEmpty()) continue
                    images += ImageAttachment(
                        mediaType = img.optString("mediaType", "image/jpeg"),
                        base64 = b64,
                        name = if (img.isNull("name")) null else img.optString("name"),
                    )
                }
            }
            val entry = OutboxEntry(
                id = id,
                hostId = o.optString("hostId"),
                sessionId = sessionId,
                text = o.optString("text"),
                images = images,
                steer = o.optBoolean("steer"),
                createdAtMs = o.optLong("createdAtMs"),
            )
            result = enqueue(result, entry).entries
        }
        return result
    }
}

/** Atomic file persistence for the outbox so a killed app does not lose waiting messages. */
class OfflineOutboxFile(private val file: File) {
    fun load(): List<OutboxEntry> =
        runCatching { if (file.exists()) OfflineOutboxStore.decode(file.readText()) else emptyList() }
            .getOrDefault(emptyList())

    fun save(entries: List<OutboxEntry>) {
        runCatching {
            if (entries.isEmpty()) {
                file.delete()
                return
            }
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(OfflineOutboxStore.encode(entries))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }
}
