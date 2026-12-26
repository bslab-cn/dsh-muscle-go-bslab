package com.bslab.dshmuscle.ui

import com.bslab.dshmuscle.data.ChatImageRefs

internal sealed interface InlineLinkKind {
    data class File(val openTarget: String) : InlineLinkKind
    data class Url(val url: String) : InlineLinkKind
}

internal sealed interface InlineSpanToken {
    data class Plain(val text: String, val bold: Boolean = false) : InlineSpanToken
    data class Code(val text: String, val bold: Boolean = false) : InlineSpanToken
    data class Link(
        val children: List<InlineSpanToken>,
        val link: InlineLinkKind?,
        val bold: Boolean = false,
    ) : InlineSpanToken
}

internal data class ParsedInlineLine(
    val isHeading: Boolean,
    val bulletPrefix: String?,
    val tokens: List<InlineSpanToken>,
)

/**
 * Pure-Kotlin inline Markdown tokenizer supporting nested `[label](target)` links and `` `code` ``
 * inside `**bold**` spans, `<...>` targets containing spaces or parentheses, balanced `(...)` in
 * paths, and lossless `%` preservation via [ChatImageRefs.normalizeFilePath] + [ChatImageRefs.openTarget].
 */
internal object MarkdownInlineParser {
    private val HEADING_REGEX = Regex("^#{1,6}\\s+")
    private val BULLET_REGEX = Regex("^(\\s*)[-*+]\\s+")
    private val TITLE_BETWEEN = Regex("""^\s+("[^"]*"|'[^']*')\s*$""")
    private val TITLE_SUFFIX = Regex("""\s+("[^"]*"|'[^']*')$""")
    private val PAREN_ESCAPE = Regex("""\\([()])""")

    fun parseLines(src: String): List<ParsedInlineLine> =
        src.lines().map { parseLine(it) }

    fun parseLine(raw: String): ParsedInlineLine {
        var line = raw
        val heading = HEADING_REGEX.find(line)
        val isHeading = heading != null
        var bulletPrefix: String? = null
        if (heading != null) {
            line = line.substring(heading.range.last + 1)
        } else {
            BULLET_REGEX.find(line)?.let {
                bulletPrefix = it.groupValues[1] + "•  "
                line = line.substring(it.range.last + 1)
            }
        }
        return ParsedInlineLine(
            isHeading = isHeading,
            bulletPrefix = bulletPrefix,
            tokens = tokenizeSegment(line, bold = false, allowLinks = true),
        )
    }

    private fun tokenizeSegment(
        segment: String,
        bold: Boolean,
        allowLinks: Boolean,
    ): List<InlineSpanToken> {
        if (segment.isEmpty()) return emptyList()
        val out = ArrayList<InlineSpanToken>()
        val plain = StringBuilder()

        fun flushPlain() {
            if (plain.isNotEmpty()) {
                out += InlineSpanToken.Plain(plain.toString(), bold = bold)
                plain.clear()
            }
        }

        var i = 0
        while (i < segment.length) {
            // 1. Backtick code span (`...` or ``...``) — highest precedence, no nested formatting.
            if (segment[i] == '`') {
                val tickEnd = findCodeSpanEnd(segment, i)
                if (tickEnd != null) {
                    flushPlain()
                    out += InlineSpanToken.Code(tickEnd.first, bold = bold)
                    i = tickEnd.second
                    continue
                }
            }

            // 2. Markdown link `[label](target)` or image link `![label](target)`.
            if (allowLinks && (segment[i] == '[' || (segment.startsWith("![", i)))) {
                val bracketStart = if (segment[i] == '!') i + 1 else i
                val parsedLink = tryParseMarkdownLink(segment, bracketStart)
                if (parsedLink != null) {
                    flushPlain()
                    val (labelRaw, targetRaw, nextIdx) = parsedLink
                    val linkKind = classifyTarget(targetRaw)
                    val labelTokens = tokenizeSegment(labelRaw, bold = bold, allowLinks = false)
                        .ifEmpty { listOf(InlineSpanToken.Plain(labelRaw, bold = bold)) }
                    out += InlineSpanToken.Link(
                        children = labelTokens,
                        link = linkKind,
                        bold = bold,
                    )
                    i = nextIdx
                    continue
                }
            }

            // 3. Bold span `**...**` — finds matching closing `**` outside code spans & link targets,
            //    and recursively parses nested links, code spans, and URLs!
            if (segment.startsWith("**", i)) {
                val closeBold = findBoldClose(segment, i + 2, allowLinks = allowLinks)
                if (closeBold > i + 2) {
                    flushPlain()
                    val inner = segment.substring(i + 2, closeBold)
                    out += tokenizeSegment(inner, bold = true, allowLinks = allowLinks)
                    i = closeBold + 2
                    continue
                }
            }

            // 4. Bare HTTP/HTTPS URL.
            if (allowLinks && (segment.startsWith("https://", i) || segment.startsWith("http://", i))) {
                var end = i
                while (end < segment.length &&
                    !segment[end].isWhitespace() &&
                    segment[end] !in charArrayOf(')', ']', '>', '，', '。', '；', '"', '\'')
                ) {
                    end++
                }
                // Do not include a trailing `**` closing bold marker inside a bare URL.
                while (end - i > 8 && segment.substring(i, end).endsWith("**")) {
                    end -= 2
                }
                if (end > i + 7) {
                    flushPlain()
                    val url = segment.substring(i, end)
                    out += InlineSpanToken.Link(
                        children = listOf(InlineSpanToken.Plain(url, bold = bold)),
                        link = InlineLinkKind.Url(url),
                        bold = bold,
                    )
                    i = end
                    continue
                }
            }

            plain.append(segment[i])
            i++
        }
        flushPlain()
        return out
    }

    private fun findCodeSpanEnd(s: String, start: Int): Pair<String, Int>? {
        var ticks = 0
        var j = start
        while (j < s.length && s[j] == '`') {
            ticks++
            j++
        }
        val contentStart = j
        while (j < s.length) {
            if (s[j] == '`') {
                var run = 0
                val closeStart = j
                while (j < s.length && s[j] == '`') {
                    run++
                    j++
                }
                if (run == ticks) {
                    val raw = s.substring(contentStart, closeStart)
                    return raw to j
                }
            } else {
                j++
            }
        }
        return null
    }

    private fun findBoldClose(s: String, from: Int, allowLinks: Boolean): Int {
        var j = from
        while (j < s.length - 1) {
            if (s[j] == '`') {
                val codeEnd = findCodeSpanEnd(s, j)
                if (codeEnd != null) {
                    j = codeEnd.second
                    continue
                }
            }
            if (allowLinks && (s[j] == '[' || s.startsWith("![", j))) {
                val bStart = if (s[j] == '!') j + 1 else j
                val link = tryParseMarkdownLink(s, bStart)
                if (link != null) {
                    j = link.third
                    continue
                }
            }
            if (s[j] == '*' && s[j + 1] == '*') {
                return j
            }
            j++
        }
        return -1
    }

    private fun tryParseMarkdownLink(s: String, openBracket: Int): Triple<String, String, Int>? {
        if (openBracket >= s.length || s[openBracket] != '[') return null
        val closeBracket = findLabelEnd(s, openBracket)
        if (closeBracket <= openBracket || closeBracket + 1 >= s.length || s[closeBracket + 1] != '(') {
            return null
        }
        val parsedTarget = parseLinkTarget(s, closeBracket + 2) ?: return null
        val label = s.substring(openBracket + 1, closeBracket)
        return Triple(label, parsedTarget.first, parsedTarget.second)
    }

    private fun findLabelEnd(line: String, open: Int): Int {
        var depth = 0
        var j = open
        while (j < line.length) {
            when (line[j]) {
                '\\' -> j++
                '`' -> {
                    val codeEnd = findCodeSpanEnd(line, j)
                    if (codeEnd != null) {
                        j = codeEnd.second
                        continue
                    }
                }
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return j
                }
            }
            j++
        }
        return -1
    }

    private fun parseLinkTarget(line: String, from: Int): Pair<String, Int>? {
        var j = from
        while (j < line.length && line[j] == ' ') j++
        if (j >= line.length) return null
        if (line[j] == '<') {
            val gt = line.indexOf('>', j + 1)
            if (gt < 0) return null
            val close = line.indexOf(')', gt + 1)
            if (close < 0) return null
            val between = line.substring(gt + 1, close)
            if (between.isNotBlank() && !TITLE_BETWEEN.matches(between)) return null
            return line.substring(j + 1, gt).trim() to (close + 1)
        }
        var depth = 1
        var k = j
        while (k < line.length) {
            val ch = line[k]
            if (ch == '\\' && k + 1 < line.length) {
                k += 2
                continue
            }
            if (ch == '(') {
                depth++
            } else if (ch == ')') {
                depth--
                if (depth == 0) break
            }
            k++
        }
        if (depth != 0 || k >= line.length) return null
        var raw = line.substring(j, k).trim()
        raw = TITLE_SUFFIX.replace(raw, "")
        raw = PAREN_ESCAPE.replace(raw, "$1")
        return raw.trim() to (k + 1)
    }

    internal fun classifyTarget(rawTarget: String): InlineLinkKind? {
        val trimmed = rawTarget.trim().removePrefix("<").removeSuffix(">").trim()
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith("file://", ignoreCase = true) || trimmed.startsWith("/") -> {
                val normalized = ChatImageRefs.normalizeFilePath(trimmed)
                val safeTarget = if (normalized != null) {
                    ChatImageRefs.openTarget(normalized)
                } else {
                    trimmed.removePrefix("file://").substringBefore('#')
                }
                if (safeTarget.isNotBlank()) InlineLinkKind.File(safeTarget) else null
            }
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> {
                InlineLinkKind.Url(trimmed)
            }
            else -> null
        }
    }
}
