package com.bslab.dshmuscle.data

/** One snippet highlighted by stylus drag across chat text, code blocks, or file previews. */
data class StylusQuoteItem(
    val id: Long,
    val text: String,
    val sourceLabel: String? = null,
)

/**
 * Pure Kotlin basket and formatting helpers for stylus multi-segment highlighter quotes.
 * Keeps zero Android / Compose dependencies so all edge cases are covered by JUnit tests.
 */
object StylusQuoteBasket {
    const val MAX_ITEMS = 12

    private val CIRCLED_NUMS = arrayOf(
        "①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨", "⑩", "⑪", "⑫",
    )

    fun circledIndex(indexZeroBased: Int): String =
        CIRCLED_NUMS.getOrNull(indexZeroBased) ?: "${indexZeroBased + 1}."

    fun addQuote(
        list: List<StylusQuoteItem>,
        rawText: String,
        sourceLabel: String? = null,
        nextId: Long? = null,
    ): List<StylusQuoteItem> {
        val cleaned = rawText.trim('\r', '\n', ' ', '\t')
        if (cleaned.isEmpty()) return list
        val cleanSource = sourceLabel?.trim()?.takeIf { it.isNotEmpty() }
        val last = list.lastOrNull()
        if (last != null && last.text == cleaned && last.sourceLabel == cleanSource) {
            return list
        }
        val id = nextId ?: ((list.maxOfOrNull { it.id } ?: 0L) + 1L)
        val appended = list + StylusQuoteItem(id = id, text = cleaned, sourceLabel = cleanSource)
        return if (appended.size > MAX_ITEMS) appended.takeLast(MAX_ITEMS) else appended
    }

    fun undoLast(list: List<StylusQuoteItem>): List<StylusQuoteItem> =
        if (list.isEmpty()) list else list.dropLast(1)

    fun removeById(list: List<StylusQuoteItem>, id: Long): List<StylusQuoteItem> =
        list.filterNot { it.id == id }

    fun clear(): List<StylusQuoteItem> = emptyList()

    fun summarySnippet(item: StylusQuoteItem, maxChars: Int = 28): String {
        val singleLine = item.text.replace(Regex("\\s+"), " ").trim()
        return if (singleLine.length <= maxChars) singleLine else singleLine.take(maxChars) + "…"
    }

    /**
     * Formats queued stylus quotes together with a spoken or typed user instruction so the LLM
     * immediately maps "第一处 / 第二处" to the exact highlighted snippets and source lines.
     */
    fun formatWithInstruction(items: List<StylusQuoteItem>, userInstruction: String): String {
        val instruction = userInstruction.trim()
        if (items.isEmpty()) return instruction
        val sb = StringBuilder()
        if (items.size == 1) {
            val item = items[0]
            if (!item.sourceLabel.isNullOrBlank()) {
                sb.append("（来源：").append(item.sourceLabel).appendLine("）")
            }
            item.text.lines().forEach { line ->
                sb.append("> ").appendLine(line)
            }
        } else {
            items.forEachIndexed { idx, item ->
                if (idx > 0) sb.appendLine()
                sb.append(circledIndex(idx))
                if (!item.sourceLabel.isNullOrBlank()) {
                    sb.append(" [").append(item.sourceLabel).append(']')
                }
                sb.appendLine()
                item.text.lines().forEach { line ->
                    sb.append("> ").appendLine(line)
                }
            }
        }
        if (instruction.isNotEmpty()) {
            sb.appendLine()
            sb.append(instruction)
        }
        return sb.toString().trimEnd()
    }

    /**
     * Expands a raw character offset span to natural word/token or line boundaries so stylus drags
     * never split an ASCII identifier, number, surrogate pair, or cut mid-clause unnecessarily.
     */
    fun expandOffsetRangeToNaturalBounds(text: String, rawStart: Int, rawEnd: Int): IntRange {
        if (text.isEmpty()) return 0 until 0
        val lo = minOf(rawStart, rawEnd).coerceIn(0, text.length - 1)
        val hi = maxOf(rawStart, rawEnd).coerceIn(lo, text.length - 1)
        var start = lo
        var endInclusive = hi

        // Avoid splitting UTF-16 surrogate pairs.
        if (start > 0 && text[start].isLowSurrogate() && text[start - 1].isHighSurrogate()) {
            start--
        }
        if (endInclusive < text.lastIndex && text[endInclusive].isHighSurrogate() && text[endInclusive + 1].isLowSurrogate()) {
            endInclusive++
        }

        // Multi-line drag: snap cleanly to full lines.
        val spansMultipleLines = text.substring(start, endInclusive + 1).contains('\n')
        if (spansMultipleLines) {
            while (start > 0 && text[start - 1] != '\n') start--
            while (endInclusive < text.lastIndex && text[endInclusive + 1] != '\n') endInclusive++
            return start..endInclusive
        }

        // Single-line drag: expand ASCII identifier/number edges and keep CJK clauses intact.
        while (start > 0 && isTokenChar(text[start - 1]) && isTokenChar(text[start])) {
            start--
        }
        while (endInclusive < text.lastIndex && isTokenChar(text[endInclusive]) && isTokenChar(text[endInclusive + 1])) {
            endInclusive++
        }
        return start..endInclusive
    }

    /**
     * Extracts whole lines overlapping [rawStart, rawEnd] along with their 1-based line range.
     * Ideal for code blocks and source file previews (`path:start-end`).
     */
    fun extractWholeLines(
        text: String,
        rawStart: Int,
        rawEnd: Int,
        lineNumberBase: Int = 1,
    ): Pair<String, IntRange> {
        if (text.isEmpty()) return "" to (lineNumberBase..lineNumberBase)
        val lo = minOf(rawStart, rawEnd).coerceIn(0, text.length - 1)
        val hi = maxOf(rawStart, rawEnd).coerceIn(lo, text.length - 1)
        var start = lo
        var end = hi
        while (start > 0 && text[start - 1] != '\n') start--
        while (end < text.lastIndex && text[end + 1] != '\n') end++
        val startLine = lineNumberBase + text.substring(0, start).count { it == '\n' }
        val snippet = text.substring(start, end + 1)
        val lineCount = snippet.count { it == '\n' } + 1
        return snippet to (startLine until startLine + lineCount)
    }

    fun formatSourceLineLabel(path: String, lineRange: IntRange): String {
        val fileName = path.substringAfterLast('/').substringAfterLast('\\').ifBlank { path }
        return if (lineRange.first == lineRange.last) {
            "$fileName:${lineRange.first}"
        } else {
            "$fileName:${lineRange.first}-${lineRange.last}"
        }
    }

    private fun isTokenChar(ch: Char): Boolean =
        ch.isLetterOrDigit() || ch == '_' || ch == '$'
}

/** Unified stylus hardware key & button detection tuned for OPPO Pencil 3 Pro and Android styli. */
object StylusEventHelper {
    const val KEYCODE_STYLUS_BUTTON_PRIMARY = 308
    const val KEYCODE_STYLUS_BUTTON_SECONDARY = 309
    const val KEYCODE_STYLUS_BUTTON_TERTIARY = 310
    const val KEYCODE_STYLUS_BUTTON_TAIL = 311
    const val KEYCODE_F19 = 332
    const val KEYCODE_F20 = 333

    const val MOTION_BUTTON_STYLUS_PRIMARY = 32   // MotionEvent.BUTTON_STYLUS_PRIMARY
    const val MOTION_BUTTON_STYLUS_SECONDARY = 64 // MotionEvent.BUTTON_STYLUS_SECONDARY

    private val DOUBLE_TAP_KEYCODES = setOf(
        KEYCODE_STYLUS_BUTTON_PRIMARY,
        KEYCODE_STYLUS_BUTTON_SECONDARY,
        KEYCODE_STYLUS_BUTTON_TERTIARY,
        KEYCODE_STYLUS_BUTTON_TAIL,
        KEYCODE_F19,
        KEYCODE_F20,
    )

    fun isStylusDoubleTapKey(keyCode: Int): Boolean = keyCode in DOUBLE_TAP_KEYCODES

    fun isStylusButtonPressed(buttonState: Int): Boolean =
        (buttonState and MOTION_BUTTON_STYLUS_PRIMARY) != 0 ||
            (buttonState and MOTION_BUTTON_STYLUS_SECONDARY) != 0
}
