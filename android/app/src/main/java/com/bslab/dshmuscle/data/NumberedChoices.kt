package com.bslab.dshmuscle.data

enum class ChoiceSelectionMode {
    SINGLE,
    MULTI,
}

enum class ChoiceGroupKind {
    /** Selectable options (single or multi): pick first, then fill composer or submit. */
    CHOICE,
    /** Open-ended numbered questions: tap to expand composer with an answer template, never auto-send. */
    OPEN_QUESTION,
}

enum class ChoiceMarkerStyle {
    BRACKET,
    PLAIN,
}

enum class ChoiceBracketKind {
    NONE,
    ASCII,
    CJK,
}

enum class ChoiceMarkerKind {
    NUMERIC,
    ALPHA,
}

data class NumberedChoiceOption(
    val marker: String,
    val label: String,
    val recommended: Boolean,
    val sendText: String,
)

data class NumberedChoiceGroup(
    val id: String,
    val title: String,
    val notes: List<String> = emptyList(),
    val options: List<NumberedChoiceOption>,
    val selectionMode: ChoiceSelectionMode = ChoiceSelectionMode.SINGLE,
    val kind: ChoiceGroupKind = ChoiceGroupKind.CHOICE,
)

sealed interface ChoiceDocBlock {
    data class MarkdownBlock(val text: String) : ChoiceDocBlock
    data class GroupBlock(val group: NumberedChoiceGroup) : ChoiceDocBlock
}

data class NumberedChoiceDocument(
    val bodyMarkdown: String,
    val groups: List<NumberedChoiceGroup>,
    val blocks: List<ChoiceDocBlock>,
) {
    val choiceGroups: List<NumberedChoiceGroup>
        get() = groups.filter { it.kind == ChoiceGroupKind.CHOICE }
    val questionGroups: List<NumberedChoiceGroup>
        get() = groups.filter { it.kind == ChoiceGroupKind.OPEN_QUESTION }
    val hasChoices: Boolean get() = choiceGroups.isNotEmpty()
    val hasOpenQuestions: Boolean get() = questionGroups.isNotEmpty()
    val hasInteractiveGroups: Boolean get() = groups.isNotEmpty()
    val isSingleQuickGroup: Boolean
        get() = groups.size == 1 &&
            groups[0].kind == ChoiceGroupKind.CHOICE &&
            groups[0].selectionMode == ChoiceSelectionMode.SINGLE
}

/**
 * Unique identity for a choice card instance so selections, in-flight locks, and failure banners
 * never leak across hosts, sessions, or messages.
 */
data class ChoiceCardKey(
    val hostId: String,
    val sessionId: String,
    val messageKey: String,
    val contentHash: Int,
)

data class NumberedChoiceState(
    val selections: Map<String, List<String>> = emptyMap(),
    val submitting: Boolean = false,
    val lastError: String? = null,
    val submitted: Boolean = false,
) {
    fun isSelected(groupId: String, marker: String): Boolean =
        selections[groupId]?.contains(marker) == true

    fun selectedMarkers(groupId: String): List<String> =
        selections[groupId].orEmpty()

    fun completedGroupCount(groups: List<NumberedChoiceGroup>): Int =
        groups.count { g -> selectedMarkers(g.id).isNotEmpty() }

    fun hasAnySelection(groups: List<NumberedChoiceGroup>): Boolean =
        groups.any { g -> selectedMarkers(g.id).isNotEmpty() }

    fun isReadyToSubmit(groups: List<NumberedChoiceGroup>): Boolean =
        !submitting && !submitted && groups.isNotEmpty() && groups.all { g ->
            selectedMarkers(g.id).isNotEmpty()
        }

    fun toggle(group: NumberedChoiceGroup, marker: String): NumberedChoiceState {
        if (submitting || submitted) return this
        if (group.options.none { it.marker == marker }) return this
        val current = selections[group.id].orEmpty()
        val nextList = when (group.selectionMode) {
            ChoiceSelectionMode.SINGLE -> if (current.contains(marker)) emptyList() else listOf(marker)
            ChoiceSelectionMode.MULTI -> if (current.contains(marker)) current - marker else current + marker
        }
        val nextMap = LinkedHashMap(selections)
        if (nextList.isEmpty()) nextMap.remove(group.id) else nextMap[group.id] = nextList
        return copy(selections = nextMap, lastError = null)
    }

    fun selectSingle(group: NumberedChoiceGroup, marker: String): NumberedChoiceState {
        if (submitting || submitted) return this
        if (group.options.none { it.marker == marker }) return this
        val nextMap = LinkedHashMap(selections)
        nextMap[group.id] = listOf(marker)
        return copy(selections = nextMap, lastError = null)
    }

    fun beginSubmit(groups: List<NumberedChoiceGroup>): NumberedChoiceState? {
        if (!isReadyToSubmit(groups)) return null
        return copy(submitting = true, lastError = null)
    }

    fun beginQuickSubmit(): NumberedChoiceState? {
        if (submitting || submitted) return null
        return copy(submitting = true, lastError = null)
    }

    fun completeSuccess(): NumberedChoiceState =
        NumberedChoiceState(selections = emptyMap(), submitting = false, lastError = null, submitted = true)

    fun completeFailure(message: String = DEFAULT_SUBMIT_ERROR): NumberedChoiceState =
        copy(submitting = false, lastError = message, submitted = false)

    companion object {
        const val DEFAULT_SUBMIT_ERROR = "提交失败，已保留所选内容，可重试"
    }
}

/**
 * Pure Kotlin store for choice card states keyed by [ChoiceCardKey].
 * Tracks a monotonic attempt token per card so stale callbacks cannot overwrite newer attempts.
 */
class ChoiceCardStore {
    private val states = LinkedHashMap<ChoiceCardKey, NumberedChoiceState>()
    private val activeAttempts = LinkedHashMap<ChoiceCardKey, Long>()
    private var nextAttemptId = 0L

    fun stateFor(key: ChoiceCardKey): NumberedChoiceState = states[key] ?: NumberedChoiceState()

    fun toggle(key: ChoiceCardKey, group: NumberedChoiceGroup, marker: String): NumberedChoiceState {
        val updated = stateFor(key).toggle(group, marker)
        states[key] = updated
        return updated
    }

    fun selectSingle(key: ChoiceCardKey, group: NumberedChoiceGroup, marker: String): NumberedChoiceState {
        val updated = stateFor(key).selectSingle(group, marker)
        states[key] = updated
        return updated
    }

    fun beginSubmit(key: ChoiceCardKey, groups: List<NumberedChoiceGroup>): Long? {
        val next = stateFor(key).beginSubmit(groups) ?: return null
        val attemptId = ++nextAttemptId
        states[key] = next
        activeAttempts[key] = attemptId
        return attemptId
    }

    fun beginQuickSubmit(key: ChoiceCardKey): Long? {
        val next = stateFor(key).beginQuickSubmit() ?: return null
        val attemptId = ++nextAttemptId
        states[key] = next
        activeAttempts[key] = attemptId
        return attemptId
    }

    fun finishSubmit(
        key: ChoiceCardKey,
        attemptId: Long,
        success: Boolean,
        errorMessage: String = NumberedChoiceState.DEFAULT_SUBMIT_ERROR,
    ): Boolean {
        if (activeAttempts[key] != attemptId) return false
        activeAttempts.remove(key)
        states[key] = if (success) {
            stateFor(key).completeSuccess()
        } else {
            stateFor(key).completeFailure(errorMessage)
        }
        return true
    }

    fun payloadFor(key: ChoiceCardKey, groups: List<NumberedChoiceGroup>): String =
        formatChoicePayload(groups, stateFor(key).selections)
}

/**
 * Formats selected choices in question order (and option order within multi-select groups).
 */
fun formatChoicePayload(
    groups: List<NumberedChoiceGroup>,
    selections: Map<String, List<String>>,
): String {
    val lines = mutableListOf<String>()
    val singleGroup = groups.size == 1
    groups.forEachIndexed { idx, group ->
        val pickedSet = selections[group.id]?.toSet().orEmpty()
        if (pickedSet.isEmpty()) return@forEachIndexed
        val pickedOptions = group.options.filter { it.marker in pickedSet }
        if (pickedOptions.isEmpty()) return@forEachIndexed
        val rendered = pickedOptions.joinToString("；") { opt ->
            "[${opt.marker}] ${opt.label}"
        }
        val heading = group.title.trim()
        lines += when {
            heading.isNotEmpty() -> "$heading：$rendered"
            singleGroup -> rendered
            else -> "第${idx + 1}题：$rendered"
        }
    }
    return lines.joinToString("\n")
}

/**
 * Formats one open-ended numbered question into a composer reply template so tapping a question
 * opens the composer with context instead of sending a bare marker.
 */
fun formatOpenQuestionItemTemplate(option: NumberedChoiceOption): String {
    val marker = option.marker.trim()
    val label = option.label.trim()
    if (label.isEmpty()) return ""
    return "> $marker. $label\n$marker. "
}

/** Formats every open-ended question in a group into a multi-line composer template. */
fun formatOpenQuestionGroupTemplate(group: NumberedChoiceGroup): String =
    group.options
        .mapNotNull { formatOpenQuestionItemTemplate(it).takeIf(String::isNotEmpty) }
        .joinToString("\n\n")

private val LEADING_RECOMMENDED_TAG_REGEX = Regex("""^\s*[\(（\[【]\s*推荐\s*[\)）\]】]\s*""")

/**
 * Strips only a leading `(推荐)` / `（推荐）` / `【推荐】` tag for visual rendering alongside a
 * dedicated "推荐" badge so the tag is never shown twice.
 */
fun stripLeadingRecommendedTag(label: String): String =
    label.replaceFirst(LEADING_RECOMMENDED_TAG_REGEX, "").trim().ifBlank { label }

object NumberedChoicesParser {
    private val FENCE_OPEN_REGEX = Regex("""^\s{0,3}(`{3,}|~{3,})""")
    private val ATX_HEADING_REGEX = Regex("""^\s{0,3}#{1,6}\s+(.+?)\s*#*\s*$""")
    private val HORIZONTAL_RULE_REGEX = Regex("""^\s{0,3}(?:-\s*){3,}$|^\s{0,3}(?:\*\s*){3,}$|^\s{0,3}(?:_\s*){3,}$""")
    private val BLOCKQUOTE_REGEX = Regex("""^\s{0,3}>""")
    private val UNORDERED_BULLET_REGEX = Regex("""^\s*[-*+]\s+""")

    private val BRACKET_OPTION_REGEX = Regex(
        """^\s*(?:[-*+]\s+)?(?:\*\*)?([\[【])(\d{1,3}|[A-Za-z])([\]】])(?:\*\*)?(.*)$""",
    )
    private val PLAIN_OPTION_REGEX = Regex(
        """^\s*(?:\*\*)?(\d{1,3}|[A-Za-z])(?:\*\*)?\s*[.、\)）]\s+(?:\*\*)?(.+?)\s*$""",
    )
    private val LINK_REF_DEF_REGEX = Regex("""^:\s*(?:https?://|mailto:|/|#|<)""", RegexOption.IGNORE_CASE)
    private val URL_LIKE_IN_PARENS_REGEX = Regex("""^\([^)]*(?:://|mailto:|www\.|/|#|\.[A-Za-z]{2,5}(?:\)|$))""", RegexOption.IGNORE_CASE)
    private val LEADING_OPTION_SEP_REGEX = Regex("""^\s*(?:[:：、.]\s*|[—–]\s+)""")
    private val RECOMMENDED_REGEX = Regex("""(?:^|[\s(（\[【])推荐(?:$|[\s)）\]】、,，:：—\-])""")
    private val BOLD_ONLY_TITLE_REGEX = Regex("""^\s*\*\*(.+?)\*\*\s*[:：]?\s*$""")

    private val MULTI_SELECT_NEGATION_REGEX = Regex("""(?:不可多选|不能多选|不支持多选|仅单选|只能单选|单选(?!或))""")
    private val MULTI_SELECT_REGEX = Regex(
        """(?:可多选|允许多选|多选|选多项|可复选|复选|多项选择|可同时选|选多个|multi[\s-]?select|select\s+(?:all|multiple)|choose\s+(?:all|multiple))""",
        RegexOption.IGNORE_CASE,
    )
    private val HEADER_PROMPT_CUE_REGEX = Regex(
        """(?:请选择|请选|请拍板|拍板|选哪|选一个|选一项|选多个|选多项|可多选|允许多选|回复编号|怎么推进|按哪种|选哪种|选哪个|等你定[:：]|等你答[:：]|确认|告诉我|回答|补充|核对|几个问题|以下问题|待确认|待回答|choose|select|pick|which\s+(?:one|option))""",
        RegexOption.IGNORE_CASE,
    )
    private val PLAIN_CHOICE_CUE_REGEX = Regex(
        """(?:请选择|请选|请拍板|拍板|选哪|选一个|选一项|选多个|选多项|可多选|允许多选|回复编号|怎么推进|按哪种|选哪种|选哪个|等你定[:：]|方案选|二选一|三选一|以下方案|如下方案|可选方案|choose\s+(?:one|from|between|all|multiple)|select\s+(?:one|from|all|multiple)|pick\s+(?:one|from)|which\s+(?:one|option))""",
        RegexOption.IGNORE_CASE,
    )
    private val EXPLICIT_CHOICE_IMPERATIVE_REGEX = Regex(
        """(?:请选择|请选|请拍板|选哪|选一个|选一项|选多个|选多项|可多选|允许多选|回复编号|按哪种|选哪种|选哪个|等你定[:：]|choose\s+(?:one|all|multiple)|select\s+(?:one|all|multiple))""",
        RegexOption.IGNORE_CASE,
    )
    private val EXPLANATION_HEADER_REGEX = Regex(
        """(?:原因|根因|如下原因|造成的|导致的|问题如下|现状如下|改动如下|步骤如下|总结如下|说明如下|注意事项|已完成|做了以下|包含以下|主要区别|差异如下|特点如下|优缺点|核心亮点|改进点)""",
    )
    private val FAQ_OR_RHETORICAL_HEADER_REGEX = Regex(
        """(?:常见问题|核心疑问|典型问题|疑问如下|FAQ)""",
        RegexOption.IGNORE_CASE,
    )
    private val OPEN_QUESTION_CUE_REGEX = Regex(
        """(?:怎么推进|确认|告诉我|回答|补充|核对|了解|问一下|几个问题|两个问题|三个问题|以下问题|待确认|待回答|等你定[:：]|等你答[:：]|还需要|先说一下|帮我|麻烦|请问|你打算|你想|你希望|please\s+tell|let\s+me\s+know|confirm|questions?)""",
        RegexOption.IGNORE_CASE,
    )
    private val OPEN_QUESTION_INFO_ONLY_REGEX = Regex(
        """(?:告诉我|麻烦告知|补充一下|补充以下|提供以下|回答以下|回答下面|确认以下|先确认(?:几个|以下|两|三|这)|几个问题|两个问题|三个问题|以下问题|待确认问题|待回答|please\s+tell|let\s+me\s+know)""",
        RegexOption.IGNORE_CASE,
    )
    private val USER_DIRECTED_REGEX = Regex(
        """(?:你|您|陛下|手头|打算|需要|有没有|是否|想要|偏好|预算|希望|准备|目前|现有|计划|放哪|哪边|哪个)""",
    )
    private val STRONG_MSG_CHOICE_CUE_REGEX = Regex(
        """(?:请选择|请拍板|拍板|选哪|选一个|选一项|回复编号|可多选|怎么推进)""",
    )

    private data class Candidate(
        val lineIdx: Int,
        val style: ChoiceMarkerStyle,
        val bracketKind: ChoiceBracketKind,
        val markerKind: ChoiceMarkerKind,
        val marker: String,
        val orderValue: Int,
        val option: NumberedChoiceOption,
    )

    private data class RawBlock(
        val candidates: List<Candidate>,
    ) {
        val firstLine: Int get() = candidates.first().lineIdx
        val lastLine: Int get() = candidates.last().lineIdx
        val style: ChoiceMarkerStyle get() = candidates.first().style
    }

    private data class AttachedHeader(
        val title: String,
        val notes: List<String>,
        val consumedLines: Set<Int>,
    )

    fun parse(text: String): NumberedChoiceDocument {
        if (text.isBlank()) return NumberedChoiceDocument(text, emptyList(), emptyList())
        val lines = text.lines()
        val inFence = computeFenceMask(lines)
        val candidatesByLine = arrayOfNulls<Candidate>(lines.size)

        for (i in lines.indices) {
            if (inFence[i]) continue
            val raw = lines[i]
            if (raw.isBlank() || BLOCKQUOTE_REGEX.containsMatchIn(raw)) continue
            candidatesByLine[i] = parseBracketCandidate(i, raw) ?: parsePlainCandidate(i, raw)
        }

        val rawBlocks = collectOptionBlocks(lines, inFence, candidatesByLine)
        if (rawBlocks.isEmpty()) {
            return NumberedChoiceDocument(
                bodyMarkdown = text,
                groups = emptyList(),
                blocks = listOf(ChoiceDocBlock.MarkdownBlock(text)),
            )
        }

        val hasStrongMsgCue = lines.indices
            .asSequence()
            .filter { !inFence[it] }
            .any { STRONG_MSG_CHOICE_CUE_REGEX.containsMatchIn(lines[it]) }

        val accepted = mutableListOf<Triple<RawBlock, AttachedHeader, ChoiceGroupKind>>()
        var prevBlockEnd = -1
        for (blockIdx in rawBlocks.indices) {
            val block = rawBlocks[blockIdx]
            val header = attachHeader(lines, inFence, block.firstLine, prevBlockEnd)
            val resolvedKind: ChoiceGroupKind? = when (block.style) {
                ChoiceMarkerStyle.BRACKET -> if (!isTaskCheckboxBlock(block)) ChoiceGroupKind.CHOICE else null
                ChoiceMarkerStyle.PLAIN -> classifyPlainBlock(
                    lines = lines,
                    inFence = inFence,
                    block = block,
                    header = header,
                    isLastBlock = blockIdx == rawBlocks.lastIndex,
                    hasStrongMsgCue = hasStrongMsgCue,
                )
            }
            if (resolvedKind != null) {
                accepted += Triple(block, header, resolvedKind)
                prevBlockEnd = block.lastLine
            }
        }

        if (accepted.isEmpty()) {
            return NumberedChoiceDocument(
                bodyMarkdown = text,
                groups = emptyList(),
                blocks = listOf(ChoiceDocBlock.MarkdownBlock(text)),
            )
        }

        val groups = accepted.mapIndexed { idx, (block, header, kind) ->
            val mode = if (kind == ChoiceGroupKind.CHOICE) {
                detectSelectionMode(header.title, header.notes)
            } else {
                ChoiceSelectionMode.SINGLE
            }
            NumberedChoiceGroup(
                id = "g$idx",
                title = header.title,
                notes = header.notes,
                options = block.candidates.map { it.option },
                selectionMode = mode,
                kind = kind,
            )
        }

        val isSingleQuick = groups.size == 1 &&
            groups[0].kind == ChoiceGroupKind.CHOICE &&
            groups[0].selectionMode == ChoiceSelectionMode.SINGLE
        val dropLines = HashSet<Int>()
        val groupStarts = LinkedHashMap<Int, NumberedChoiceGroup>()
        val groupEnds = LinkedHashMap<Int, Int>()

        accepted.forEachIndexed { idx, (block, header, _) ->
            block.candidates.forEach { dropLines += it.lineIdx }
            if (!isSingleQuick) {
                dropLines += header.consumedLines
            }
            val startLine = if (!isSingleQuick && header.consumedLines.isNotEmpty()) {
                minOf(header.consumedLines.minOrNull() ?: block.firstLine, block.firstLine)
            } else {
                block.firstLine
            }
            groupStarts[startLine] = groups[idx]
            groupEnds[startLine] = block.lastLine
        }

        val blocks = mutableListOf<ChoiceDocBlock>()
        val mdBuf = mutableListOf<String>()
        val keptAll = mutableListOf<String>()

        fun flushMd() {
            val cleaned = cleanMarkdownChunk(mdBuf)
            mdBuf.clear()
            if (cleaned.isNotEmpty()) {
                blocks += ChoiceDocBlock.MarkdownBlock(cleaned)
            }
        }

        var lineIdx = 0
        while (lineIdx < lines.size) {
            val g = groupStarts[lineIdx]
            if (g != null) {
                flushMd()
                blocks += ChoiceDocBlock.GroupBlock(g)
                val endIdx = groupEnds[lineIdx] ?: lineIdx
                lineIdx = endIdx + 1
                continue
            }
            if (lineIdx !in dropLines) {
                mdBuf += lines[lineIdx]
                keptAll += lines[lineIdx]
            }
            lineIdx++
        }
        flushMd()

        val bodyMarkdown = cleanMarkdownChunk(keptAll)
        return NumberedChoiceDocument(
            bodyMarkdown = bodyMarkdown,
            groups = groups,
            blocks = blocks,
        )
    }

    private fun computeFenceMask(lines: List<String>): BooleanArray {
        val mask = BooleanArray(lines.size)
        var openChar: Char? = null
        var openLen = 0
        for (i in lines.indices) {
            val m = FENCE_OPEN_REGEX.find(lines[i])
            if (openChar == null) {
                if (m != null) {
                    val fence = m.groupValues[1]
                    openChar = fence[0]
                    openLen = fence.length
                    mask[i] = true
                }
            } else {
                mask[i] = true
                if (m != null) {
                    val fence = m.groupValues[1]
                    val rest = lines[i].substring(m.range.last + 1)
                    if (fence[0] == openChar && fence.length >= openLen && rest.isBlank()) {
                        openChar = null
                        openLen = 0
                    }
                }
            }
        }
        return mask
    }

    private fun parseBracketCandidate(lineIdx: Int, raw: String): Candidate? {
        val m = BRACKET_OPTION_REGEX.find(raw) ?: return null
        val openBracket = m.groupValues[1]
        val marker = m.groupValues[2]
        val closeBracket = m.groupValues[3]
        if ((openBracket == "[" && closeBracket != "]") || (openBracket == "【" && closeBracket != "】")) {
            return null
        }
        val afterBracket = m.groupValues[4]
        // Reject Markdown inline links `[1](url)` and reference links `[1][ref]` and link defs `[1]: url`.
        if (afterBracket.startsWith("[")) return null
        if (URL_LIKE_IN_PARENS_REGEX.containsMatchIn(afterBracket)) return null
        if (afterBracket.startsWith("(") && !LEADING_RECOMMENDED_TAG_REGEX.containsMatchIn(afterBracket)) return null
        if (LINK_REF_DEF_REGEX.containsMatchIn(afterBracket)) return null

        val stripped = afterBracket.replaceFirst(LEADING_OPTION_SEP_REGEX, "")
        val label = cleanChoiceLabel(stripped)
        if (label.isBlank()) return null

        // Unbulleted bare alpha bracket like `[A]foo` without space is usually not an option.
        val hasBullet = UNORDERED_BULLET_REGEX.containsMatchIn(raw)
        if (!hasBullet && marker.length == 1 && marker[0].isLetter() && afterBracket.isNotEmpty() && !afterBracket[0].isWhitespace() && afterBracket[0] !in "：:、.") {
            return null
        }

        val kind = if (marker[0].isDigit()) ChoiceMarkerKind.NUMERIC else ChoiceMarkerKind.ALPHA
        val order = markerOrder(marker, kind)
        val bracketKind = if (openBracket == "【") ChoiceBracketKind.CJK else ChoiceBracketKind.ASCII
        val recommended = isRecommended(label)
        return Candidate(
            lineIdx = lineIdx,
            style = ChoiceMarkerStyle.BRACKET,
            bracketKind = bracketKind,
            markerKind = kind,
            marker = marker,
            orderValue = order,
            option = NumberedChoiceOption(
                marker = marker,
                label = label,
                recommended = recommended,
                sendText = "[$marker] $label",
            ),
        )
    }

    private fun parsePlainCandidate(lineIdx: Int, raw: String): Candidate? {
        val m = PLAIN_OPTION_REGEX.find(raw) ?: return null
        val marker = m.groupValues[1]
        val label = cleanChoiceLabel(m.groupValues[2])
        if (label.isBlank()) return null
        val kind = if (marker[0].isDigit()) ChoiceMarkerKind.NUMERIC else ChoiceMarkerKind.ALPHA
        val order = markerOrder(marker, kind)
        val recommended = isRecommended(label)
        return Candidate(
            lineIdx = lineIdx,
            style = ChoiceMarkerStyle.PLAIN,
            bracketKind = ChoiceBracketKind.NONE,
            markerKind = kind,
            marker = marker,
            orderValue = order,
            option = NumberedChoiceOption(
                marker = marker,
                label = label,
                recommended = recommended,
                sendText = "[$marker] $label",
            ),
        )
    }

    private fun collectOptionBlocks(
        lines: List<String>,
        inFence: BooleanArray,
        candidatesByLine: Array<Candidate?>,
    ): List<RawBlock> {
        val blocks = mutableListOf<RawBlock>()
        var current = mutableListOf<Candidate>()

        fun flush() {
            if (current.size >= 2) {
                blocks += RawBlock(current.toList())
            }
            current = mutableListOf()
        }

        for (i in lines.indices) {
            val cand = candidatesByLine[i]
            if (cand != null) {
                val prev = current.lastOrNull()
                if (prev == null) {
                    current += cand
                } else {
                    val compatible = prev.style == cand.style &&
                        prev.bracketKind == cand.bracketKind &&
                        prev.markerKind == cand.markerKind &&
                        cand.orderValue > prev.orderValue
                    if (compatible) {
                        current += cand
                    } else {
                        flush()
                        current += cand
                    }
                }
                continue
            }
            if (inFence[i]) {
                flush()
                continue
            }
            // Allow blank lines between consecutive options in the same loose list.
            if (lines[i].isBlank()) continue
            flush()
        }
        flush()
        return blocks
    }

    private fun attachHeader(
        lines: List<String>,
        inFence: BooleanArray,
        firstOptLine: Int,
        prevBlockEnd: Int,
    ): AttachedHeader {
        val lowerBound = (prevBlockEnd + 1).coerceAtLeast(0)
        // Find trailing non-blank paragraphs backwards up to hard boundaries (fence, rule, quote, bullet).
        val paragraphs = mutableListOf<List<Int>>()
        var cur = mutableListOf<Int>()

        for (i in (firstOptLine - 1) downTo lowerBound) {
            if (inFence[i]) break
            val raw = lines[i]
            if (HORIZONTAL_RULE_REGEX.containsMatchIn(raw) || BLOCKQUOTE_REGEX.containsMatchIn(raw)) break
            if (raw.isBlank()) {
                if (cur.isNotEmpty()) {
                    paragraphs += cur.reversed()
                    cur = mutableListOf()
                    if (paragraphs.size >= 2) break
                }
                continue
            }
            if (UNORDERED_BULLET_REGEX.containsMatchIn(raw) || PLAIN_OPTION_REGEX.containsMatchIn(raw)) break
            if (ATX_HEADING_REGEX.containsMatchIn(raw)) {
                cur += i
                paragraphs += cur.reversed()
                cur = mutableListOf()
                break
            }
            cur += i
        }
        if (cur.isNotEmpty()) {
            paragraphs += cur.reversed()
        }
        if (paragraphs.isEmpty()) return AttachedHeader("", emptyList(), emptySet())

        val nearest = paragraphs[0]
        val nearestFirst = lines[nearest.first()]

        // Case 1: Nearest paragraph starts with an ATX heading (e.g. `### 三、施工模型\n说明行`).
        ATX_HEADING_REGEX.find(nearestFirst)?.let { hm ->
            val title = cleanHeadingText(hm.groupValues[1])
            val noteLines = nearest.drop(1)
            val noteTexts = noteLines.map { lines[it].trim() }.filter { it.isNotEmpty() }
            if (noteTexts.size <= 3 && noteTexts.sumOf { it.length } <= 160) {
                val consumed = buildSet {
                    add(nearest.first())
                    addAll(noteLines)
                }
                return AttachedHeader(title, noteTexts, consumed)
            }
            return AttachedHeader(title, emptyList(), setOf(nearest.first()))
        }

        // Case 2: Nearest paragraph is a short note directly preceded by an ATX heading paragraph.
        if (paragraphs.size >= 2) {
            val prevPara = paragraphs[1]
            val prevFirst = lines[prevPara.first()]
            val headingMatch = if (prevPara.size == 1) ATX_HEADING_REGEX.find(prevFirst) else null
            if (headingMatch != null) {
                val title = cleanHeadingText(headingMatch.groupValues[1])
                val noteTexts = nearest.map { lines[it].trim() }.filter { it.isNotEmpty() }
                if (noteTexts.size <= 2 && noteTexts.sumOf { it.length } <= 160) {
                    val consumed = buildSet {
                        add(prevPara.first())
                        addAll(nearest)
                    }
                    return AttachedHeader(title, noteTexts, consumed)
                }
                return AttachedHeader(title, emptyList(), emptySet())
            }
        }

        // Case 3: Bold title or question/prompt line immediately above the options.
        val firstTrimmed = nearestFirst.trim()
        val isBoldTitle = BOLD_ONLY_TITLE_REGEX.containsMatchIn(nearestFirst) && firstTrimmed.length <= 80
        val isPromptOrQuestion = firstTrimmed.length <= 100 && (
            firstTrimmed.endsWith("？") ||
                firstTrimmed.endsWith("?") ||
                firstTrimmed.endsWith("：") ||
                firstTrimmed.endsWith(":") ||
                HEADER_PROMPT_CUE_REGEX.containsMatchIn(firstTrimmed)
            )
        val noteTexts = nearest.drop(1).map { lines[it].trim() }.filter { it.isNotEmpty() }
        if ((isBoldTitle || isPromptOrQuestion) && noteTexts.size <= 2 && noteTexts.sumOf { it.length } <= 160) {
            val title = cleanHeadingText(firstTrimmed)
            val consumed = nearest.toSet()
            return AttachedHeader(title, noteTexts, consumed)
        }

        return AttachedHeader("", emptyList(), emptySet())
    }

    private fun classifyPlainBlock(
        lines: List<String>,
        inFence: BooleanArray,
        block: RawBlock,
        header: AttachedHeader,
        isLastBlock: Boolean,
        hasStrongMsgCue: Boolean,
    ): ChoiceGroupKind? {
        val localText = buildString {
            append(header.title)
            if (header.notes.isNotEmpty()) {
                append('\n')
                append(header.notes.joinToString("\n"))
            }
        }
        val questionItemCount = block.candidates.count { isQuestionItem(it.option.label) }
        val isMajorityQuestions = questionItemCount > 0 && questionItemCount * 2 >= block.candidates.size
        val hasExplicitChoiceImperative = localText.isNotBlank() && EXPLICIT_CHOICE_IMPERATIVE_REGEX.containsMatchIn(localText)

        if (isMajorityQuestions) {
            // Plain numbered items ending with '?' are open-ended questions, never one-tap choices.
            if (localText.isNotBlank() && FAQ_OR_RHETORICAL_HEADER_REGEX.containsMatchIn(localText)) {
                return null
            }
            val hasOpenCue = localText.isNotBlank() && OPEN_QUESTION_CUE_REGEX.containsMatchIn(localText)
            val allQuestions = questionItemCount == block.candidates.size
            val trailingProse = hasSubstantialTrailingProse(lines, inFence, block.lastLine)
            val userDirected = USER_DIRECTED_REGEX.containsMatchIn(localText) ||
                block.candidates.any { USER_DIRECTED_REGEX.containsMatchIn(it.option.label) }
            val eligibleEndingQuestions = isLastBlock && !trailingProse && allQuestions && userDirected
            return if (hasOpenCue || eligibleEndingQuestions) ChoiceGroupKind.OPEN_QUESTION else null
        }

        if (localText.isNotBlank() && !hasExplicitChoiceImperative && OPEN_QUESTION_INFO_ONLY_REGEX.containsMatchIn(localText)) {
            return ChoiceGroupKind.OPEN_QUESTION
        }

        if (localText.isNotBlank() && !hasExplicitChoiceImperative && EXPLANATION_HEADER_REGEX.containsMatchIn(localText)) {
            return null
        }

        val hasLocalChoiceCue = localText.isNotBlank() && PLAIN_CHOICE_CUE_REGEX.containsMatchIn(localText)
        val startsAtBeginning = block.candidates.first().orderValue == 1 ||
            block.candidates.first().marker.equals("A", ignoreCase = true)
        val eligibleUnheadedFallback = header.title.isBlank() && isLastBlock && hasStrongMsgCue && startsAtBeginning
        return if (hasLocalChoiceCue || eligibleUnheadedFallback) ChoiceGroupKind.CHOICE else null
    }

    private fun isQuestionItem(label: String): Boolean {
        val trimmed = label.trim().trimEnd('"', '\'', '”', '’', '」', '』', ')', '）', ']', '】')
        return trimmed.endsWith("？") || trimmed.endsWith("?")
    }

    private fun hasSubstantialTrailingProse(
        lines: List<String>,
        inFence: BooleanArray,
        lastLine: Int,
    ): Boolean {
        var nonBlankCount = 0
        for (i in (lastLine + 1) until lines.size) {
            if (inFence[i]) return true
            val raw = lines[i]
            if (raw.isBlank() || HORIZONTAL_RULE_REGEX.containsMatchIn(raw)) continue
            if (ATX_HEADING_REGEX.containsMatchIn(raw)) return true
            nonBlankCount++
            if (nonBlankCount >= 2) return true
        }
        return false
    }

    private fun isTaskCheckboxBlock(block: RawBlock): Boolean {
        val markers = block.candidates.map { it.marker.lowercase() }.toSet()
        return markers.isNotEmpty() && markers.all { it == "x" }
    }

    private fun detectSelectionMode(title: String, notes: List<String>): ChoiceSelectionMode {
        val combined = buildString {
            append(title)
            if (notes.isNotEmpty()) {
                append('\n')
                append(notes.joinToString("\n"))
            }
        }
        if (combined.isBlank()) return ChoiceSelectionMode.SINGLE
        if (MULTI_SELECT_NEGATION_REGEX.containsMatchIn(combined)) return ChoiceSelectionMode.SINGLE
        return if (MULTI_SELECT_REGEX.containsMatchIn(combined)) {
            ChoiceSelectionMode.MULTI
        } else {
            ChoiceSelectionMode.SINGLE
        }
    }

    private fun markerOrder(marker: String, kind: ChoiceMarkerKind): Int = when (kind) {
        ChoiceMarkerKind.NUMERIC -> marker.toIntOrNull() ?: 0
        ChoiceMarkerKind.ALPHA -> marker[0].lowercaseChar() - 'a' + 1
    }

    private fun isRecommended(label: String): Boolean {
        val cleaned = label.replace("不推荐", "")
        return RECOMMENDED_REGEX.containsMatchIn(cleaned)
    }

    private fun cleanChoiceLabel(raw: String): String = raw
        .replace("**", "")
        .replace("`", "")
        .trim()
        .trimEnd('。', '；', ';')

    private fun cleanHeadingText(raw: String): String = raw
        .replace("**", "")
        .replace("`", "")
        .trim()
        .trimEnd(':', '：')

    private fun cleanMarkdownChunk(lines: List<String>): String {
        val trimmed = lines
            .dropWhile { it.isBlank() }
            .dropLastWhile { it.isBlank() || HORIZONTAL_RULE_REGEX.containsMatchIn(it) }
        if (trimmed.isEmpty()) return ""
        val out = mutableListOf<String>()
        var blankRun = 0
        for (line in trimmed) {
            if (line.isBlank()) {
                blankRun++
                if (blankRun <= 1) out += ""
            } else {
                blankRun = 0
                out += line
            }
        }
        return out.joinToString("\n").trimEnd()
    }
}
