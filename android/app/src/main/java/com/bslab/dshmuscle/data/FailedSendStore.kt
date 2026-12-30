package com.bslab.dshmuscle.data

/**
 * A message the phone could not hand to the computer. It is kept per computer and per session,
 * only in memory, so the original text can be recovered without ever being resent automatically.
 */
data class FailedSendRecord(
    val hostId: String,
    val sessionId: String,
    val text: String,
    val cursor: Int,
    val images: List<ImageAttachment> = emptyList(),
    val steer: Boolean = false,
    /** True when the request may already have reached the computer (timeout, dropped link...). */
    val outcomeUnknown: Boolean = false,
    /** Staged files are bound to the old session upload and are never moved across sessions. */
    val droppedFileNames: List<String> = emptyList(),
    /** Pictures that were not kept because of the count or memory limits; the text is never cut. */
    val droppedImageCount: Int = 0,
    val revision: Long = 0L,
) {
    val hasContent: Boolean get() = text.isNotBlank() || images.isNotEmpty() || droppedImageCount > 0
}

data class RestoredDraft(val text: String, val cursor: Int)

object FailedSendStore {
    const val MAX_RECORDS = 24

    /** Image limits only; the original text is always kept whole. Sizes count base64 characters. */
    const val MAX_IMAGES_PER_RECORD = 20
    const val MAX_IMAGE_CHARS_PER_RECORD = 15_000_000
    const val MAX_IMAGE_CHARS_TOTAL = 32_000_000

    private fun imageChars(record: FailedSendRecord): Int = record.images.sumOf { it.base64.length }

    private fun limitImages(record: FailedSendRecord): FailedSendRecord {
        var kept = 0
        var chars = 0
        val keep = ArrayList<ImageAttachment>()
        for (image in record.images) {
            val size = image.base64.length
            if (kept < MAX_IMAGES_PER_RECORD && chars + size <= MAX_IMAGE_CHARS_PER_RECORD) {
                keep += image
                kept += 1
                chars += size
            }
        }
        val dropped = record.images.size - keep.size
        if (dropped == 0) return record
        return record.copy(images = keep, droppedImageCount = record.droppedImageCount + dropped)
    }

    fun key(hostId: String?, sessionId: String): String = "${hostId.orEmpty()}|$sessionId"

    fun find(records: Map<String, FailedSendRecord>, hostId: String?, sessionId: String): FailedSendRecord? =
        records[key(hostId, sessionId)]

    /** Adds [incoming]; an older unrecovered failure of the same session is merged, never dropped. */
    fun add(records: Map<String, FailedSendRecord>, incoming: FailedSendRecord): Map<String, FailedSendRecord> {
        if (!incoming.hasContent) return records
        val k = key(incoming.hostId, incoming.sessionId)
        val merged = limitImages(records[k]?.let { merge(it, incoming) } ?: incoming)
        val next = LinkedHashMap<String, FailedSendRecord>(records)
        next.remove(k)
        next[k] = merged
        while (next.size > MAX_RECORDS) next.remove(next.keys.first())
        // Over the total picture budget: the oldest records lose their pictures first, text stays.
        var total = next.values.sumOf { imageChars(it) }
        if (total > MAX_IMAGE_CHARS_TOTAL) {
            for (key in next.keys.toList()) {
                if (total <= MAX_IMAGE_CHARS_TOTAL) break
                if (key == k) continue
                val record = next[key] ?: continue
                if (record.images.isEmpty()) continue
                total -= imageChars(record)
                next[key] = record.copy(
                    images = emptyList(),
                    droppedImageCount = record.droppedImageCount + record.images.size,
                )
            }
        }
        return next
    }

    /** Removes [record] only when it is still the latest revision, so a newer failure survives. */
    fun remove(records: Map<String, FailedSendRecord>, record: FailedSendRecord): Map<String, FailedSendRecord> {
        val k = key(record.hostId, record.sessionId)
        val current = records[k] ?: return records
        if (current.revision != record.revision) return records
        return records - k
    }

    private fun merge(older: FailedSendRecord, newer: FailedSendRecord): FailedSendRecord {
        val text = when {
            older.text == newer.text -> newer.text
            older.text.isBlank() -> newer.text
            newer.text.isBlank() -> older.text
            else -> older.text.trimEnd() + "\n\n" + newer.text
        }
        val cursor = if (text == newer.text) newer.cursor.coerceIn(0, text.length) else text.length
        return newer.copy(
            text = text,
            cursor = cursor,
            images = older.images + newer.images,
            outcomeUnknown = older.outcomeUnknown || newer.outcomeUnknown,
            droppedFileNames = (older.droppedFileNames + newer.droppedFileNames).distinct(),
            droppedImageCount = older.droppedImageCount + newer.droppedImageCount,
        )
    }
}

object FailedSendRestore {
    /** Only a plainly rejected send may refill an empty composer by itself. */
    fun canAutoRestore(currentText: String, record: FailedSendRecord): Boolean =
        currentText.isBlank() && !record.outcomeUnknown

    /** Never overwrites what the person typed since: existing text stays, the original goes after it. */
    fun merge(currentText: String, record: FailedSendRecord): RestoredDraft {
        if (currentText.isBlank()) {
            return RestoredDraft(record.text, record.cursor.coerceIn(0, record.text.length))
        }
        if (record.text.isEmpty()) return RestoredDraft(currentText, currentText.length)
        val separator = when {
            currentText.endsWith("\n\n") -> ""
            currentText.endsWith("\n") -> "\n"
            else -> "\n\n"
        }
        val text = currentText + separator + record.text
        return RestoredDraft(text, text.length)
    }

    fun notice(record: FailedSendRecord): String {
        val base = if (record.outcomeUnknown) {
            "发送结果不明，请先核对再找回，避免重复发送。不会自动重发。"
        } else {
            "上一条消息没有发出，原文已保留。点“找回”放回输入框，不会自动重发。"
        }
        val files = if (record.droppedFileNames.isEmpty()) "" else " 附件需要重新添加。"
        val images = if (record.droppedImageCount > 0) {
            " 有 ${record.droppedImageCount} 张图片因数量或内存限制没有保留，需要重新添加。"
        } else {
            ""
        }
        return base + files + images
    }

    /** One-line view of the original for the banner only; the stored text is never shortened. */
    fun preview(record: FailedSendRecord, maxChars: Int = 60): String {
        val lines = record.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) {
            return if (record.images.isNotEmpty() || record.droppedImageCount > 0) "（仅图片）" else ""
        }
        val first = lines.first().let { if (it.length > maxChars) it.take(maxChars) + "…" else it }
        return if (lines.size > 1 && !first.endsWith("…")) "$first …" else first
    }
}

object SendFailureClassifier {
    /** Rejections the computer or the app answered before any delivery; everything else is unclear. */
    private val DEFINITE_REJECTIONS = setOf(
        "INVALID_MESSAGE",
        "PERMISSION_DENIED",
        "AUTH_INVALID",
        "NOT_AUTHENTICATED",
        "INVALID_SERVER_URL",
    )

    fun isOutcomeUnknown(code: String?): Boolean =
        code == null || code.trim().uppercase() !in DEFINITE_REJECTIONS
}
