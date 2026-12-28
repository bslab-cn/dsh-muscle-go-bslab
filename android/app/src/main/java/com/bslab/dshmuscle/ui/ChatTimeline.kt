package com.bslab.dshmuscle.ui

import com.bslab.dshmuscle.data.ChatImageRef
import com.bslab.dshmuscle.data.ChatImageRefs
import com.bslab.dshmuscle.data.ChatItem

/** One stretch of behind-the-scenes work inside a [DisplayRow.Process]. */
internal sealed interface ProcessPart {
    val key: String

    data class Thought(
        override val key: String,
        val text: String,
        val live: Boolean = false,
        val startedAtMs: Long = 0L,
        val firstTokenAtMs: Long? = null,
        val estTokens: Int = 0,
    ) : ProcessPart

    data class Tools(
        override val key: String,
        val tools: List<ChatItem.Tool>,
        val pendingTool: String? = null,
    ) : ProcessPart
}

internal sealed interface DisplayRow {
    val key: String

    data class Single(val item: ChatItem) : DisplayRow {
        override val key: String get() = item.key
    }

    /** Thinking and tool calls between two messages, folded into one line. */
    data class Process(val firstKey: String, val parts: List<ProcessPart>, val live: Boolean) : DisplayRow {
        override val key: String get() = "ps-$firstKey"
    }

    data class ImageGroup(val firstKey: String, val refs: List<ChatImageRef>) : DisplayRow {
        override val key: String get() = "ig-$firstKey"
    }
}

/**
 * Turns engine rows into what is drawn. Everything the assistant does between two pieces of text
 * becomes a single [DisplayRow.Process]; concise mode leaves those out entirely.
 */
internal fun buildTimeline(
    rows: List<ChatItem>,
    turnRunning: Boolean,
    concise: Boolean = false,
    hiddenDeliverables: Set<String> = emptySet(),
): List<DisplayRow> {
    val out = ArrayList<DisplayRow>()
    val parts = ArrayList<ProcessPart>()
    val images = ArrayList<ChatImageRef>()
    var imagesKey = ""

    fun flushProcess() {
        if (parts.isEmpty()) return
        out += DisplayRow.Process(parts.first().key, parts.toList(), live = false)
        parts.clear()
    }

    fun flushImages() {
        if (images.isEmpty()) return
        images.chunked(ChatImageRefs.MAX_REFS).forEachIndexed { i, chunk ->
            out += DisplayRow.ImageGroup(if (i == 0) imagesKey else "$imagesKey#$i", chunk)
        }
        images.clear()
    }

    fun think(key: String, text: String, draft: ChatItem.Draft? = null, live: Boolean = false) {
        if (concise || text.isBlank()) return
        flushImages()
        parts += ProcessPart.Thought(
            key = key,
            text = text,
            live = live,
            startedAtMs = draft?.startedAtMs ?: 0L,
            firstTokenAtMs = draft?.firstTokenAtMs,
            estTokens = draft?.estimatedOutputTokens ?: 0,
        )
    }

    fun tools(key: String, tool: ChatItem.Tool?, pending: String?) {
        if (concise) return
        flushImages()
        val last = parts.lastOrNull()
        if (last is ProcessPart.Tools) {
            parts[parts.lastIndex] = last.copy(
                tools = if (tool != null) last.tools + tool else last.tools,
                pendingTool = pending,
            )
        } else {
            parts += ProcessPart.Tools(key, listOfNotNull(tool), pending)
        }
    }

    fun single(row: ChatItem) {
        flushImages()
        flushProcess()
        out += DisplayRow.Single(row)
    }

    for (row in rows) {
        when (row) {
            is ChatItem.Deliverable -> {
                if (row.key in hiddenDeliverables) continue
                val ref = ChatImageRefs.imageDeliverableRef(row)
                if (ref != null) {
                    flushProcess()
                    if (images.isEmpty()) imagesKey = row.key
                    images += ref
                } else {
                    single(row)
                }
            }
            is ChatItem.Tool -> tools(row.key, row, null)
            is ChatItem.Assistant -> {
                think(row.key, row.reasoning)
                if (row.text.isNotBlank() || row.interrupted) single(if (row.reasoning.isEmpty()) row else row.copy(reasoning = ""))
            }
            is ChatItem.Draft -> {
                think(row.key, row.reasoning, row, live = row.text.isBlank())
                when {
                    row.text.isNotBlank() -> single(if (row.reasoning.isEmpty()) row else row.copy(reasoning = ""))
                    // Tool-call preparation belongs to the current stretch of work, not to a bubble.
                    row.tool != null -> tools("pending-${row.key}", null, row.tool)
                }
            }
            is ChatItem.Outcome -> if (!concise || row.error) single(row)
            is ChatItem.User, is ChatItem.Command -> single(row)
        }
    }
    flushImages()
    flushProcess()

    val last = out.lastOrNull()
    if (turnRunning && last is DisplayRow.Process) out[out.lastIndex] = last.copy(live = true)
    return out
}

/** Whether the tail of the list already shows that work is going on, so no extra line is needed. */
internal fun timelineShowsActivity(rows: List<DisplayRow>): Boolean = when (val last = rows.lastOrNull()) {
    is DisplayRow.Process -> last.live
    is DisplayRow.Single -> last.item is ChatItem.Draft
    else -> false
}
