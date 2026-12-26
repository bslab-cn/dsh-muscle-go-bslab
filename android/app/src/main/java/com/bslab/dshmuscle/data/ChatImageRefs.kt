package com.bslab.dshmuscle.data

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** A workspace image mentioned by an assistant reply or delivered by the agent. */
data class ChatImageRef(val path: String, val label: String = "")

/** A non-image (or unpreviewed) workspace file linked from a reply. */
data class ChatFileLink(val label: String, val path: String)

/** A `[label](target)` / `![label](target)` occurrence inside a single line. */
data class ChatMdLink(
    val bang: Boolean,
    val label: String,
    val target: String,
    val start: Int,
    val end: Int,
)

/**
 * Pure parsing helpers that decide which workspace images a chat reply shows inline.
 * Only well-formed Markdown links outside code are considered; the returned paths are
 * always sent to the connected computer (never read from the phone's own storage).
 * Paths are percent-decoded exactly once; use [openTarget] before handing one to code that decodes again.
 */
object ChatImageRefs {
    const val MAX_REFS = 12
    private const val MAX_PATH = 2048

    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val WIN_DRIVE = Regex("^[A-Za-z]:[/\\\\]")
    private val FILE_URI_WIN_DRIVE = Regex("^/[A-Za-z]:/")
    private val CODE_SPAN = Regex("(`+).+?\\1")
    private val TITLE_BETWEEN = Regex("""^\s+("[^"]*"|'[^']*')\s*$""")
    private val TITLE_SUFFIX = Regex("""\s+("[^"]*"|'[^']*')$""")
    private val PAREN_ESCAPE = Regex("""\\([()])""")
    private val RESIDUE = Regex("""^\s*(?:[-*+•>]\s*|\d{1,3}[.)、]\s*)?[\s、,，;；:：。.]*$""")
    private val GENERIC_LABELS = setOf(
        "查看图片", "查看", "图片", "查看原图", "打开", "打开图片", "预览", "点击查看", "点击查看图片",
        "image", "img", "picture", "photo", "view", "view image", "open",
    )
    private val IMAGE_TOOLS = setOf("agy_image", "image_gen", "imagegeneration")

    /** Safe workspace image path (single percent-decode), or null. */
    fun normalizePath(raw: String): String? = normalize(raw, imageOnly = true)

    /** Same safety rules for any file type (used for file buttons). */
    fun normalizeFilePath(raw: String): String? = normalize(raw, imageOnly = false)

    private fun normalize(raw: String, imageOnly: Boolean): String? {
        var s = raw.trim()
        if (s.length >= 2 && s.startsWith("<") && s.endsWith(">")) s = s.substring(1, s.length - 1).trim()
        if (s.isEmpty() || s.length > MAX_PATH) return null
        if (s.startsWith("file://", ignoreCase = true)) {
            s = s.substring(7)
            if (s.startsWith("localhost/", ignoreCase = true)) s = s.substring(9)
            if (!s.startsWith("/")) return null
            if (FILE_URI_WIN_DRIVE.containsMatchIn(s)) s = s.substring(1)
        } else if (hasScheme(s)) {
            return null
        }
        s = s.substringBefore('#')
        var p = percentDecode(s) ?: return null
        // An encoded external link (https%3A%2F%2F...) must not slip through as a relative path.
        if (hasScheme(p)) return null
        if (p.isBlank() || p.any { it < ' ' || it == '\u007f' }) return null
        while (p.startsWith("./")) p = p.substring(2)
        if (p.isEmpty() || p.startsWith("~") || p.startsWith("//") || p.startsWith("\\\\")) return null
        if (p.split('/', '\\').any { it == ".." }) return null
        if (imageOnly && !isImagePath(p)) return null
        return p
    }

    private fun hasScheme(s: String) = !WIN_DRIVE.containsMatchIn(s) && SCHEME.containsMatchIn(s)

    /** Re-escapes `%` and `#` so a normalized path survives one more decode/anchor strip unchanged. */
    fun openTarget(path: String): String = path.replace("%", "%25").replace("#", "%23")

    /** Decodes `%XX` escapes as UTF-8. A `%` not followed by two hex digits stays literal. */
    internal fun percentDecode(s: String): String? {
        if ('%' !in s) return s
        val out = java.io.ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hi = Character.digit(s[i + 1], 16)
                val lo = Character.digit(s[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write(hi * 16 + lo)
                    i += 3
                    continue
                }
            }
            val cp = s.codePointAt(i)
            out.write(String(Character.toChars(cp)).toByteArray(Charsets.UTF_8))
            i += Character.charCount(cp)
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(out.toByteArray()))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    /** Scans one line for Markdown links, supporting `<...>` targets and balanced `(...)` in paths. */
    fun scanLinks(line: String): List<ChatMdLink> {
        val out = ArrayList<ChatMdLink>()
        var i = 0
        while (i < line.length) {
            if (line[i] != '[') {
                i++
                continue
            }
            val closeLabel = findLabelEnd(line, i)
            if (closeLabel < 0 || closeLabel + 1 >= line.length || line[closeLabel + 1] != '(') {
                i++
                continue
            }
            val parsed = parseTarget(line, closeLabel + 2)
            if (parsed == null) {
                i++
                continue
            }
            val bang = i > 0 && line[i - 1] == '!'
            out += ChatMdLink(bang, line.substring(i + 1, closeLabel), parsed.first, if (bang) i - 1 else i, parsed.second)
            i = parsed.second
        }
        return out
    }

    private fun findLabelEnd(line: String, open: Int): Int {
        var depth = 0
        var j = open
        while (j < line.length) {
            when (line[j]) {
                '\\' -> j++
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

    private fun parseTarget(line: String, from: Int): Pair<String, Int>? {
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
            return line.substring(j + 1, gt) to close + 1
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
        return raw to k + 1
    }

    internal fun linksOutsideCode(line: String): List<ChatMdLink> {
        if ('[' !in line) return emptyList()
        val links = scanLinks(line)
        if (links.isEmpty() || '`' !in line) return links
        val spans = CODE_SPAN.findAll(line).map { it.range }.toList()
        return links.filter { l -> spans.none { l.start in it } }
    }

    /** Tracks ``` / ~~~ fences; [skip] is true for delimiter lines and lines inside a fence. */
    internal class Fence {
        private var marker: String? = null

        fun skip(line: String): Boolean {
            val t = line.trimStart()
            val m = marker
            if (m == null) {
                if (t.startsWith("```") || t.startsWith("~~~")) {
                    marker = t.substring(0, 3)
                    return true
                }
                return false
            }
            if (t.startsWith(m)) marker = null
            return true
        }
    }

    internal fun isTableRow(line: String) = line.trimStart().startsWith("|")

    fun cleanLabel(label: String, path: String): String {
        val t = label.trim().replace(Regex("\\s+"), " ").take(80)
        if (t.isEmpty()) return ""
        val name = path.substringAfterLast('/').substringAfterLast('\\')
        if (t.equals(name, ignoreCase = true) || t.equals(name.substringBeforeLast('.'), ignoreCase = true)) return ""
        if (t.lowercase().trimEnd('.', '。', ':', '：') in GENERIC_LABELS) return ""
        return t
    }

    /**
     * Ordered, de-duplicated image references of a finished reply. Fenced code, inline code,
     * table rows, other schemes and unsafe paths never contribute.
     */
    fun extract(text: String): List<ChatImageRef> {
        if ("](" !in text) return emptyList()
        val seen = LinkedHashMap<String, String>()
        val fence = Fence()
        for (line in text.lines()) {
            if (fence.skip(line) || isTableRow(line)) continue
            for (link in linksOutsideCode(line)) {
                val path = normalizePath(link.target) ?: continue
                val label = cleanLabel(link.label, path)
                val existing = seen[path]
                if (existing == null) {
                    if (seen.size >= MAX_REFS) continue
                    seen[path] = label
                } else if (existing.isEmpty() && label.isNotEmpty()) {
                    seen[path] = label
                }
            }
        }
        return seen.map { ChatImageRef(it.key, it.value) }
    }

    /**
     * Local file links (`/abs`, `file://`) that deserve a button: balanced-parenthesis aware,
     * code skipped, images already previewed ([exclude]) left out.
     */
    fun fileLinks(text: String, exclude: Set<String> = emptySet()): List<ChatFileLink> {
        if ("](" !in text) return emptyList()
        val seen = LinkedHashMap<String, String>()
        val fence = Fence()
        for (line in text.lines()) {
            if (fence.skip(line)) continue
            for (link in linksOutsideCode(line)) {
                val t = link.target.trim()
                if (!t.startsWith("/") && !t.startsWith("file://", ignoreCase = true)) continue
                val path = normalizeFilePath(t) ?: continue
                if (path in exclude || path in seen) continue
                seen[path] = link.label.trim().ifBlank { path.substringAfterLast('/') }
            }
        }
        return seen.map { ChatFileLink(it.value, it.key) }
    }

    /**
     * Drops links to images that are shown as previews. A line made only of such links vanishes;
     * in mixed lines only `![...]()` image embeds are removed so explanatory text and plain
     * links stay intact.
     */
    fun removePreviewedLinks(text: String, shown: Set<String>): String {
        if (shown.isEmpty() || "](" !in text) return text
        val out = ArrayList<String>()
        val fence = Fence()
        for (line in text.lines()) {
            if (fence.skip(line) || isTableRow(line)) {
                out += line
                continue
            }
            val hits = linksOutsideCode(line).filter { l ->
                val p = normalizePath(l.target)
                p != null && p in shown
            }
            if (hits.isEmpty()) {
                out += line
                continue
            }
            if (RESIDUE.matches(removeRanges(line, hits))) continue
            val bangs = hits.filter { it.bang }
            out += if (bangs.isEmpty()) line else removeRanges(line, bangs)
        }
        return out.joinToString("\n")
    }

    private fun removeRanges(line: String, links: List<ChatMdLink>): String {
        val sb = StringBuilder(line)
        for (l in links.sortedByDescending { it.start }) sb.delete(l.start, l.end)
        return sb.toString()
    }

    /** Image path of an agent-delivered file, or null for other file types / unsafe paths. */
    fun imageDeliverableRef(item: ChatItem.Deliverable): ChatImageRef? {
        val path = normalizePath(item.path) ?: return null
        return ChatImageRef(path, cleanLabel(item.title, path))
    }

    private fun isImageTool(name: String) =
        name.substringAfterLast("__").substringAfterLast('/').trim().lowercase() in IMAGE_TOOLS

    /**
     * Images a finished, successful image-generation tool reports as leading `![name](file://…)`
     * lines of its result. Other tools, failures and later lines are never read.
     */
    fun toolImageRefs(tool: ChatItem.Tool): List<ChatImageRef> {
        val result = tool.result ?: return emptyList()
        if (tool.failed || !isImageTool(tool.name) || result.startsWith("[工具返回异常")) return emptyList()
        val refs = LinkedHashMap<String, String>()
        for (line in result.lineSequence().take(MAX_REFS * 2)) {
            if (line.isBlank()) {
                if (refs.isEmpty()) continue else break
            }
            val links = scanLinks(line).filter { it.bang }
            if (links.isEmpty() || !RESIDUE.matches(removeRanges(line, links))) break
            for (l in links) {
                val p = normalizePath(l.target) ?: continue
                if (refs.size < MAX_REFS && p !in refs) refs[p] = cleanLabel(l.label, p)
            }
        }
        return refs.map { ChatImageRef(it.key, it.value) }
    }

    /**
     * Inserts a synthetic [ChatItem.Deliverable] after each image tool that reported pictures, so
     * the regular delivery grouping, hiding and rendering apply. Cheap no-op without such tools.
     */
    fun withToolImages(rows: List<ChatItem>): List<ChatItem> {
        if (rows.none { it is ChatItem.Tool && it.done && isImageTool(it.name) }) return rows
        val out = ArrayList<ChatItem>(rows.size + 4)
        for (row in rows) {
            out += row
            if (row is ChatItem.Tool) {
                toolImageRefs(row).forEachIndexed { i, ref ->
                    out += ChatItem.Deliverable("ti:${row.key}:$i", ref.label, openTarget(ref.path))
                }
            }
        }
        return out
    }

    /**
     * Keys of delivered image rows that must not render: the same image is already embedded in a
     * reply of the same turn, or an identical delivery appeared earlier in that turn.
     */
    fun hiddenDeliverableKeys(rows: List<ChatItem>): Set<String> {
        if (rows.none { it is ChatItem.Deliverable }) return emptySet()
        val hidden = HashSet<String>()
        var segment = ArrayList<ChatItem>()
        fun flush() {
            if (segment.isEmpty()) return
            val inText = HashSet<String>()
            for (row in segment) {
                if (row is ChatItem.Assistant) extract(row.text).forEach { inText += it.path }
            }
            val seen = HashSet<String>()
            for (row in segment) {
                if (row !is ChatItem.Deliverable) continue
                val path = normalizePath(row.path) ?: continue
                if (path in inText || !seen.add(path)) hidden += row.key
            }
            segment = ArrayList()
        }
        for (row in rows) {
            if (row is ChatItem.User) flush() else segment += row
        }
        flush()
        return hidden
    }
}

/** Grid shape for a set of previews. */
object ChatImageLayout {
    fun columns(count: Int): Int = when {
        count <= 1 -> 1
        count == 2 || count == 4 -> 2
        else -> 3
    }

    fun <T> rows(items: List<T>): List<List<T>> = if (items.isEmpty()) emptyList() else items.chunked(columns(items.size))
}
