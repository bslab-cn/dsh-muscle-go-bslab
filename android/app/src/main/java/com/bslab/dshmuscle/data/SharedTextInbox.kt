package com.bslab.dshmuscle.data

/**
 * Text shared into the app from outside. It waits here until the person is inside a chat and is
 * handed over exactly once as an editable draft snippet; it is never sent automatically.
 * Nothing is cut: long text and every separate share are kept whole, in order.
 */
class PendingSharedText {
    private var text: String? = null

    /**
     * Returns true when there is now something waiting. Every call adds its own paragraph, even when
     * it equals an earlier one: a deliberate second share must not vanish. A rotation or re-created
     * activity is filtered earlier by [SharedIntentToken].
     */
    fun offer(raw: String?): Boolean {
        val clean = normalize(raw) ?: return text != null
        val current = text
        text = if (current == null) clean else current + "\n\n" + clean
        return true
    }

    fun hasPending(): Boolean = text != null

    /** Hands the waiting text over once. */
    fun take(): String? {
        val value = text
        text = null
        return value
    }

    fun clear() {
        text = null
    }

    companion object {
        /** Only blank edges are removed; inner line breaks and paragraphs stay as shared. */
        fun normalize(raw: String?): String? {
            val clean = raw?.trim().orEmpty()
            return clean.ifEmpty { null }
        }
    }
}

object SharedIntentToken {
    /** Identifies one share so an activity re-creation does not deliver the same intent twice. */
    fun of(action: String?, text: String?, streams: List<String>): String =
        "${action.orEmpty()}|${text?.length ?: -1}|${text?.hashCode() ?: 0}|${streams.joinToString(",")}"
}
