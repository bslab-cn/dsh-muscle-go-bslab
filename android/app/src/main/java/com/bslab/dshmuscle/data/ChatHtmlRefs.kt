package com.bslab.dshmuscle.data

/** A generated local HTML page that a chat turn wants to show inline. */
data class ChatHtmlRef(val path: String, val label: String = "")

/**
 * Pure helpers that decide which workspace HTML pages the conversation renders as interactive
 * cards: Markdown links, standalone local paths, `<agent-embed>` cards, delivered files and
 * successful `dsh_push_preview` tool results. Code blocks, table rows, user messages, failed
 * tools and remote links never contribute. Paths always go to the connected computer.
 */
object ChatHtmlRefs {
    const val MAX_CARDS_PER_TURN = 6

    private const val PREVIEW_TOOL = "dsh_push_preview"
    private const val PREVIEW_HEAD = "已生成本地预览文件"

    private val EMBED = Regex(
        """<agent-embed\s+src\s*=\s*(?:"([^"]*)"|'([^']*)')\s*(?:/>|>\s*</agent-embed\s*>)""",
        RegexOption.IGNORE_CASE,
    )
    private val PARTIAL_EMBED = Regex("""^\s*<agent-embed(?:\s[^>]*)?$""", RegexOption.IGNORE_CASE)
    private val BULLET = Regex("""^\s*(?:[-*+•]\s+|\d{1,3}[.)]\s+)?""")

    // A label is "路径：" / "path:"; the colon of a `file://` URI is not one.
    private val PATH_LABEL = Regex("""^(?:路径|文件路径|文件|path|file)\s*[:：](?!//)\s*""", RegexOption.IGNORE_CASE)
    private val TITLE_LABEL = Regex("""^(?:标题|title)\s*[:：]\s*""", RegexOption.IGNORE_CASE)
    private val LINK_LABEL = Regex("""^(?:链接|link)\s*[:：]\s*""", RegexOption.IGNORE_CASE)
    private val WIN_DRIVE = Regex("""^[A-Za-z]:[/\\]""")
    private val RESIDUE = Regex(
        """^\s*(?:[-*+•>]\s*|\d{1,3}[.)、]\s*)?(?:(?:路径|链接|文件路径|文件|预览|网页|打开|查看)\s*[:：])?[\s、,，;；:：。.]*$""",
    )

    fun isHtmlPath(path: String): Boolean {
        val l = path.lowercase()
        return l.endsWith(".html") || l.endsWith(".htm")
    }

    private fun isLocalTarget(t: String) =
        t.startsWith("/") || t.startsWith("file://", ignoreCase = true) || WIN_DRIVE.containsMatchIn(t)

    /**
     * Safe local `.html`/`.htm` path (single percent-decode) or null. Without [allowRelative] only
     * explicit local addresses (`/abs`, `file://`, `C:\`) qualify; with it a safe relative path such
     * as `./out/页面.htm` does too. Remote or dangerous schemes and `..` are always rejected.
     */
    fun normalizePath(raw: String, allowRelative: Boolean = false): String? {
        val t = raw.trim().removeSurrounding("<", ">").trim()
        if (t.isEmpty()) return null
        if (!allowRelative && !isLocalTarget(t)) return null
        val p = ChatImageRefs.normalizeFilePath(t) ?: return null
        return if (isHtmlPath(p)) p else null
    }

    private fun mayContain(text: String) =
        text.contains(".htm", ignoreCase = true)

    private val codeSpan = Regex("(`+).+?\\1")
    private fun inInlineCode(line: String, index: Int) = codeSpan.findAll(line).any { index in it.range }

    private fun embedSrc(m: MatchResult): String = m.groupValues[1].ifEmpty { m.groupValues[2] }

    private fun standalonePath(line: String): String? {
        var s = line.trim()
        if (s.isEmpty() || s.startsWith("`") || s.startsWith("<")) return null
        s = BULLET.replace(s, "")
        s = PATH_LABEL.replace(s, "").trim()
        if (s.isEmpty() || "](" in s || '|' in s || '`' in s) return null
        s = s.trimEnd('。', '，', '；', '.', ',', ';')
        if (!isLocalTarget(s)) return null
        return normalizePath(s)
    }

    /** Ordered, de-duplicated HTML pages mentioned in one finished assistant reply. */
    fun extract(text: String): List<ChatHtmlRef> {
        if (!mayContain(text)) return emptyList()
        val seen = LinkedHashMap<String, String>()
        fun add(path: String, label: String) {
            val old = seen[path]
            if (old == null) {
                if (seen.size < MAX_CARDS_PER_TURN) seen[path] = label
            } else if (old.isEmpty() && label.isNotEmpty()) {
                seen[path] = label
            }
        }
        val fence = ChatImageRefs.Fence()
        for (line in text.lines()) {
            if (fence.skip(line) || ChatImageRefs.isTableRow(line)) continue
            for (m in EMBED.findAll(line)) {
                if (inInlineCode(line, m.range.first)) continue
                normalizePath(embedSrc(m))?.let { add(it, "") }
            }
            for (link in ChatImageRefs.linksOutsideCode(line)) {
                val path = normalizePath(link.target, allowRelative = true) ?: continue
                add(path, ChatImageRefs.cleanLabel(link.label, path))
            }
            standalonePath(line)?.let { add(it, "") }
        }
        return seen.map { ChatHtmlRef(it.key, it.value) }
    }

    /**
     * Removes `<agent-embed>` tags that point at a local HTML page (the card shows instead), also a
     * half-streamed tag on the last line. Settled replies may still contain embeds beyond the
     * automatic card limit. Keep those accessible as local file links.
     */
    fun stripEmbeds(text: String, linkRemaining: Boolean = false): String {
        if (!text.contains("<agent-embed", ignoreCase = true)) return text
        val lines = text.lines()
        val out = ArrayList<String>(lines.size)
        val fence = ChatImageRefs.Fence()
        var changed = false
        for ((i, line) in lines.withIndex()) {
            if (fence.skip(line)) {
                out += line
                continue
            }
            var cur = line
            if (EMBED.containsMatchIn(line)) {
                cur = EMBED.replace(line) { m ->
                    val path = normalizePath(embedSrc(m))
                    when {
                        path == null || inInlineCode(line, m.range.first) -> m.value
                        !linkRemaining -> ""
                        else -> {
                            val target = ChatImageRefs.openTarget(path).replace("(", "%28").replace(")", "%29")
                            val url = if (target.startsWith('/')) target else "file:///$target"
                            "[查看网页]($url)"
                        }
                    }
                }
            }
            if (i == lines.lastIndex && PARTIAL_EMBED.matches(cur)) cur = ""
            if (cur != line) {
                changed = true
                if (cur.isBlank()) continue
            }
            out += cur
        }
        return if (changed) out.joinToString("\n") else text
    }

    private fun isPreviewTool(name: String): Boolean {
        val k = name.substringAfterLast("__").substringAfterLast('/').trim().lowercase()
        return k == PREVIEW_TOOL || k.endsWith("_$PREVIEW_TOOL") || k.endsWith("-$PREVIEW_TOOL") ||
            k.endsWith(".$PREVIEW_TOOL") || k.endsWith(":$PREVIEW_TOOL")
    }

    /**
     * The page a finished, successful `dsh_push_preview` call reports. Failures, other tools and
     * results that do not start with the generated-file notice are ignored.
     */
    fun fromPreviewTool(name: String, result: String?, failed: Boolean): ChatHtmlRef? {
        if (failed || result == null || !isPreviewTool(name)) return null
        val head = result.trimStart()
        if (head.startsWith("[工具返回异常") || !head.startsWith(PREVIEW_HEAD)) return null
        var title = ""
        var embed: String? = null
        var link: String? = null
        var path: String? = null
        for (raw in result.lineSequence().take(60)) {
            if (embed == null) {
                val m = EMBED.find(raw)
                if (m != null) embed = normalizePath(embedSrc(m))
            }
            val t = BULLET.replace(raw, "").trim()
            val titleMatch = TITLE_LABEL.find(t)
            if (titleMatch != null && title.isEmpty()) {
                title = t.substring(titleMatch.range.last + 1).trim()
            }
            val linkMatch = LINK_LABEL.find(t)
            if (linkMatch != null && link == null) {
                link = ChatImageRefs.scanLinks(t.substring(linkMatch.range.last + 1))
                    .firstNotNullOfOrNull { normalizePath(it.target) }
            }
            val pathMatch = PATH_LABEL.find(t)
            if (pathMatch != null && path == null) {
                path = normalizePath(t.substring(pathMatch.range.last + 1))
            }
        }
        val p = embed ?: link ?: path ?: return null
        return ChatHtmlRef(p, ChatImageRefs.cleanLabel(title, p))
    }

    /** HTML page of an agent-delivered file (absolute or safe relative path), else null. */
    fun deliverableRef(item: ChatItem.Deliverable): ChatHtmlRef? {
        val path = normalizePath(item.path, allowRelative = true) ?: return null
        return ChatHtmlRef(path, ChatImageRefs.cleanLabel(item.title, path))
    }

    private fun removeRanges(line: String, ranges: List<IntRange>): String = buildString {
        var cursor = 0
        for (r in ranges.sortedBy { it.first }) {
            if (cursor < r.first) append(line, cursor, r.first)
            cursor = maxOf(cursor, r.last + 1)
        }
        append(line, cursor, line.length)
    }

    /**
     * Display copy of a reply whose pages [shown] already have a card: lines that only repeat such
     * a page (standalone link, path, tag) disappear; mixed sentences, code, tables and other links
     * stay. Returns null when nothing is left of a plain reply.
     */
    private fun cleanRow(row: ChatItem.Assistant, shown: Set<String>): ChatItem.Assistant? {
        val out = ArrayList<String>()
        val fence = ChatImageRefs.Fence()
        var changed = false
        for (line in row.text.lines()) {
            if (fence.skip(line) || ChatImageRefs.isTableRow(line)) {
                out += line
                continue
            }
            val embedCut = ArrayList<IntRange>()
            for (m in EMBED.findAll(line)) {
                if (inInlineCode(line, m.range.first)) continue
                val p = normalizePath(embedSrc(m))
                if (p != null && p in shown) embedCut += m.range
            }
            val linkCut = ArrayList<IntRange>()
            for (l in ChatImageRefs.linksOutsideCode(line)) {
                val p = normalizePath(l.target, allowRelative = true)
                if (p != null && p in shown) linkCut += (l.start until l.end)
            }
            if (embedCut.isEmpty() && linkCut.isEmpty()) {
                val sp = standalonePath(line)
                if (sp != null && sp in shown) changed = true else out += line
                continue
            }
            changed = true
            if (RESIDUE.matches(removeRanges(line, embedCut + linkCut))) continue
            out += if (embedCut.isEmpty()) line else removeRanges(line, embedCut)
        }
        if (!changed) return row
        val text = out.joinToString("\n").trim('\n')
        if (text.isBlank() && row.reasoning.isBlank() && !row.interrupted) return null
        return row.copy(text = text)
    }

    /**
     * Inserts a synthetic [ChatItem.Deliverable] card after each assistant reply or successful
     * preview tool that mentions a page, once per page and turn (a turn ends at a user message).
     * Real deliverables of an already shown page are dropped, and assistant text no longer repeats
     * links, paths or tags of pages that have a card. The input rows are never modified.
     */
    fun withHtmlPreviews(rows: List<ChatItem>): List<ChatItem> {
        val relevant = rows.any {
            when (it) {
                is ChatItem.Deliverable -> true
                is ChatItem.Assistant -> mayContain(it.text)
                is ChatItem.Tool -> isPreviewTool(it.name)
                else -> false
            }
        }
        if (!relevant) return rows
        val out = ArrayList<ChatItem>(rows.size + 4)
        var seen = HashSet<String>()
        var cards = 0
        fun synthetic(key: String, ref: ChatHtmlRef): ChatItem? {
            if (cards >= MAX_CARDS_PER_TURN || !seen.add(ref.path)) return null
            cards++
            return ChatItem.Deliverable(key, ref.label, ChatImageRefs.openTarget(ref.path))
        }
        for (row in rows) {
            when (row) {
                is ChatItem.User -> {
                    seen = HashSet()
                    cards = 0
                    out += row
                }
                is ChatItem.Deliverable -> {
                    val ref = deliverableRef(row)
                    if (ref == null) {
                        out += row
                    } else if (seen.add(ref.path)) {
                        cards++
                        out += row
                    }
                }
                is ChatItem.Assistant -> {
                    val refs = extract(row.text)
                    if (refs.isEmpty()) {
                        out += row
                    } else {
                        val newCards = refs.mapIndexedNotNull { i, ref -> synthetic("hp:${row.key}:$i", ref) }
                        val shown = refs.map { it.path }.filterTo(HashSet()) { it in seen }
                        val display = if (shown.isEmpty()) row else cleanRow(row, shown)
                        if (display != null) out += display
                        out += newCards
                    }
                }
                is ChatItem.Tool -> {
                    out += row
                    fromPreviewTool(row.name, row.result, row.failed)?.let { ref ->
                        synthetic("hp:${row.key}", ref)?.let { out += it }
                    }
                }
                else -> out += row
            }
        }
        return out
    }
}
