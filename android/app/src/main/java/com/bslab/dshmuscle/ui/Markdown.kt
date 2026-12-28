package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.data.ChatFileLink
import com.bslab.dshmuscle.data.ChatHtmlRefs
import com.bslab.dshmuscle.data.ChatImageRefs
import com.bslab.dshmuscle.data.isAudioPath
import com.bslab.dshmuscle.data.isImagePath
import com.bslab.dshmuscle.data.isVideoPath
import kotlinx.coroutines.withTimeoutOrNull

internal enum class TableAlign { Start, Center, End }

internal sealed interface Block {
    data class Prose(val text: String) : Block
    data class Heading(val level: Int, val text: String) : Block

    /** [marker] is null for a plain bullet, otherwise the number or tick drawn in its place. */
    data class Item(val depth: Int, val marker: String?, val text: String) : Block
    data class Quote(val text: String) : Block
    data object Rule : Block
    data class Code(val lang: String, val text: String) : Block
    data class Table(
        val headers: List<String>,
        val aligns: List<TableAlign>,
        val rows: List<List<String>>,
    ) : Block
}

private val TABLE_SEP_REGEX = Regex("""^\s*\|?(?:\s*:?-{1,}:?\s*\|)+\s*:?-{1,}:?\s*\|?\s*$""")
private val TABLE_SINGLE_COL_SEP_REGEX = Regex("""^\s*\|\s*:?-{2,}:?\s*\|\s*$""")

private fun isTableSeparator(line: String): Boolean =
    TABLE_SEP_REGEX.matches(line) || TABLE_SINGLE_COL_SEP_REGEX.matches(line)

private fun splitTableRow(line: String): List<String> {
    val trimmed = line.trim().removePrefix("|").removeSuffix("|")
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    var escaped = false
    for (ch in trimmed) {
        when {
            escaped -> {
                cur.append(ch)
                escaped = false
            }
            ch == '\\' -> escaped = true
            ch == '|' -> {
                out += cur.toString().trim()
                cur.clear()
            }
            else -> cur.append(ch)
        }
    }
    if (escaped) cur.append('\\')
    out += cur.toString().trim()
    return out
}

private fun parseTableAligns(sepLine: String): List<TableAlign> =
    splitTableRow(sepLine).map { cell ->
        val s = cell.trim()
        val left = s.startsWith(":")
        val right = s.endsWith(":")
        when {
            left && right -> TableAlign.Center
            right -> TableAlign.End
            else -> TableAlign.Start
        }
    }

private fun blocks(src: String): List<Block> {
    val out = mutableListOf<Block>()
    val prose = StringBuilder()
    val lines = src.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        if (line.trimStart().startsWith("```")) {
            if (prose.isNotBlank()) out += Block.Prose(prose.toString().trim('\n'))
            prose.clear()
            val lang = line.trim().removePrefix("```").trim()
            val code = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                code.appendLine(lines[i])
                i++
            }
            out += Block.Code(lang, code.toString().trimEnd())
        } else if (line.contains('|') && i + 1 < lines.size && isTableSeparator(lines[i + 1])) {
            if (prose.isNotBlank()) out += Block.Prose(prose.toString().trim('\n'))
            prose.clear()
            val headers = splitTableRow(line)
            val aligns = parseTableAligns(lines[i + 1])
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) {
                rows += splitTableRow(lines[i])
                i++
            }
            out += Block.Table(headers, aligns, rows)
            continue
        } else {
            prose.appendLine(line)
        }
        i++
    }
    if (prose.isNotBlank()) out += Block.Prose(prose.toString().trim('\n'))
    return out
}

private val HEADING_LINE = Regex("""^\s{0,3}(#{1,6})\s+(.+?)\s*#*\s*$""")
private val RULE_LINE = Regex("""^\s{0,3}(?:(?:-\s*){3,}|(?:\*\s*){3,}|(?:_\s*){3,})$""")
private val QUOTE_LINE = Regex("""^\s{0,3}>\s?""")
private val BULLET_LINE = Regex("""^(\s*)[-*+•]\s+(.*)$""")
private val ORDERED_LINE = Regex("""^(\s*)(\d{1,3})(?:[.)]\s+|、\s*)(.*)$""")
private val TICK_PREFIX = Regex("""^\[([ xX])]\s+""")
private val OPTION_PREFIX = Regex("""^\[(\d{1,2}|[A-Za-z])]\s+""")

/**
 * Breaks plain text blocks into headings, list items, quotes and paragraphs. Completed blocks keep
 * their position while a reply is still growing, so only the tail is laid out again.
 */
internal fun splitProse(raw: List<Block>, maxLinesPerChunk: Int = Int.MAX_VALUE): List<Block> {
    val out = ArrayList<Block>(raw.size * 2)
    for (block in raw) {
        if (block !is Block.Prose) {
            out += block
            continue
        }
        val para = StringBuilder()
        var paraLines = 0
        val quote = StringBuilder()
        var item: Block.Item? = null

        fun flush() {
            para.toString().trim('\n').takeIf { it.isNotBlank() }?.let { out += Block.Prose(it) }
            para.clear()
            paraLines = 0
            quote.toString().trim('\n').takeIf { it.isNotBlank() }?.let { out += Block.Quote(it) }
            quote.clear()
            item?.let { out += it }
            item = null
        }

        for (line in block.text.lines()) {
            val heading = HEADING_LINE.matchEntire(line)
            val quoted = QUOTE_LINE.find(line)
            val bullet = BULLET_LINE.matchEntire(line)
            val ordered = if (bullet == null) ORDERED_LINE.matchEntire(line) else null
            val open = item
            when {
                line.isBlank() -> flush()
                heading != null -> {
                    flush()
                    out += Block.Heading(heading.groupValues[1].length, heading.groupValues[2])
                }
                RULE_LINE.matches(line) -> {
                    flush()
                    out += Block.Rule
                }
                quoted != null -> {
                    if (quote.isEmpty()) flush()
                    quote.appendLine(line.substring(quoted.range.last + 1))
                }
                bullet != null -> {
                    flush()
                    var text = bullet.groupValues[2]
                    var marker: String? = null
                    TICK_PREFIX.find(text)?.let {
                        marker = if (it.groupValues[1].isBlank()) "☐" else "☑"
                        text = text.substring(it.range.last + 1)
                    } ?: OPTION_PREFIX.find(text)?.let {
                        marker = it.groupValues[1]
                        text = text.substring(it.range.last + 1)
                    }
                    item = Block.Item(listDepth(bullet.groupValues[1]), marker, text)
                }
                ordered != null -> {
                    flush()
                    item = Block.Item(listDepth(ordered.groupValues[1]), ordered.groupValues[2] + ".", ordered.groupValues[3])
                }
                open != null && line.startsWith("  ") -> item = open.copy(text = open.text + "\n" + line.trim())
                else -> {
                    if (open != null || quote.isNotEmpty() || paraLines >= maxLinesPerChunk) flush()
                    para.appendLine(line)
                    paraLines++
                }
            }
        }
        flush()
    }
    return out
}

private fun listDepth(indent: String): Int = (indent.sumOf { if (it == '\t') 4 else 1 } / 2).coerceIn(0, 4)

/** Splits large prose blocks by blank lines / headings so LazyColumn only measures visible chunks. */
private fun chunkBlocksForLazy(src: String): List<Block> = splitProse(blocks(src), maxLinesPerChunk = 18)

/** Parses a complete reply; exposed for tests. */
internal fun parseMarkdownBlocks(src: String): List<Block> = splitProse(blocks(src))

private fun gapBefore(prev: Block?, block: Block, compact: Boolean): Dp = when {
    prev == null -> 0.dp
    block is Block.Item && prev is Block.Item -> if (compact) 4.dp else 6.dp
    block is Block.Heading -> if (compact) 12.dp else 20.dp
    prev is Block.Heading -> 8.dp
    compact -> 8.dp
    else -> 12.dp
}

/** Files already shown as their own card, so a reply does not list them a second time. */
val LocalDeliveredPaths = compositionLocalOf<Set<String>> { emptySet() }

@Composable
private fun MarkdownBlock(
    block: Block,
    color: Color,
    compact: Boolean,
    onCopied: () -> Unit,
    onOpenFile: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val p = LocalPalette.current
    val base = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
    when (block) {
        is Block.Prose -> ClickableInlineText(block.text, color, base, onOpenFile, onOpenUrl, Modifier.fillMaxWidth())
        is Block.Heading -> ClickableInlineText(
            text = block.text,
            color = color,
            style = base.copy(
                fontSize = when {
                    compact -> 15.5.fsp
                    block.level <= 1 -> 20.fsp
                    block.level == 2 -> 18.5.fsp
                    else -> 17.fsp
                },
                lineHeight = when {
                    compact -> 22.fsp
                    block.level <= 2 -> 28.fsp
                    else -> 25.fsp
                },
                fontWeight = FontWeight.SemiBold,
            ),
            onOpenFile = onOpenFile,
            onOpenUrl = onOpenUrl,
            modifier = Modifier.fillMaxWidth(),
        )
        is Block.Item -> Row(Modifier.fillMaxWidth().padding(start = (block.depth * 16).dp)) {
            val lineHeight = with(LocalDensity.current) { base.lineHeight.toDp() }
            val marker = block.marker
            if (marker == null) {
                Box(Modifier.width(18.dp).height(lineHeight), contentAlignment = Alignment.CenterStart) {
                    Box(Modifier.padding(start = 3.dp).size(if (block.depth == 0) 5.dp else 4.dp).clip(CircleShape).background(p.muted))
                }
            } else {
                Text(marker, style = base, color = p.text2, maxLines = 1, modifier = Modifier.alignByBaseline().widthIn(min = 22.dp).padding(end = 6.dp))
            }
            ClickableInlineText(block.text, color, base, onOpenFile, onOpenUrl, (if (marker == null) Modifier else Modifier.alignByBaseline()).weight(1f))
        }
        is Block.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().clip(CircleShape).background(p.accent.copy(alpha = 0.35f)))
            ClickableInlineText(block.text, p.text2, base, onOpenFile, onOpenUrl, Modifier.weight(1f).padding(start = 12.dp))
        }
        Block.Rule -> Hairline(Modifier.padding(vertical = 4.dp))
        is Block.Table -> MarkdownTable(
            headers = block.headers,
            aligns = block.aligns,
            rows = block.rows,
            textColor = color,
            onOpenFile = onOpenFile,
            onOpenUrl = onOpenUrl,
        )
        is Block.Code -> CodeBlock(block, onCopied)
    }
}

@Composable
private fun CodeBlock(block: Block.Code, onCopied: () -> Unit) {
    val p = LocalPalette.current
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.code).padding(start = 14.dp, end = 4.dp, bottom = 13.dp)) {
        DisableSelection {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    block.lang.ifEmpty { "代码" },
                    style = MaterialTheme.typography.labelMedium,
                    color = p.muted,
                    modifier = Modifier.weight(1f),
                )
                IconBtn(
                    Icons.copy,
                    "复制代码",
                    {
                        clipboard.setText(AnnotatedString(block.text))
                        onCopied()
                    },
                    tint = p.muted,
                    size = 38.dp,
                    iconSize = 16.dp,
                )
            }
        }
        Box(Modifier.padding(end = 10.dp)) { StylusHighlightableCodeText(text = block.text, lang = block.lang) }
    }
}

/**
 * Lazy-scrolling Markdown renderer for full-document readers (.md files).
 * Avoids measuring hundreds of lines at once and eliminates nested-scroll freezes.
 */
@Composable
fun LazyMarkdown(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    onCopied: () -> Unit = {},
    onOpenFile: (String) -> Unit = {},
    footer: (@Composable () -> Unit)? = null,
) {
    val uriHandler = LocalUriHandler.current
    val openUrl: (String) -> Unit = { url -> runCatching { uriHandler.openUri(url) } }
    val parsed = remember(text) { chunkBlocksForLazy(text) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        itemsIndexed(parsed, key = { idx, _ -> idx }) { idx, block ->
            Box(Modifier.fillMaxWidth().padding(top = gapBefore(parsed.getOrNull(idx - 1), block, compact = false))) {
                MarkdownBlock(block, color, compact = false, onCopied = onCopied, onOpenFile = onOpenFile, onOpenUrl = openUrl)
            }
        }
        if (footer != null) {
            item(key = "footer") { footer() }
        }
    }
}

private val FILE_LINK_REGEX = Regex("""!?\[([^\]]+)]\((?:<([^>]+)>|([^)\s]+))\)""")

/** Enough Markdown for agent replies: fenced code, headings, lists, quotes, tables, **bold**, `code`, tappable file links. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Markdown(
    text: String,
    color: Color,
    onCopied: () -> Unit = {},
    onOpenFile: (String) -> Unit = {},
    imagePreviews: Boolean = false,
    attachmentSourceText: String = text,
    /** Smaller text for secondary places such as command results and question details. */
    compact: Boolean = false,
    selectionWrapper: @Composable (@Composable () -> Unit) -> Unit = { it() },
) {
    val uriHandler = LocalUriHandler.current
    val openUrl: (String) -> Unit = { url -> runCatching { uriHandler.openUri(url) } }
    val imageSource = LocalChatImages.current
    val previewsOn = imagePreviews && imageSource != null
    val imageRefs = remember(text, previewsOn) { if (previewsOn) ChatImageRefs.extract(text) else emptyList() }
    val shownImages = remember(imageRefs) { imageRefs.mapTo(HashSet()) { it.path } }
    val htmlCards = LocalChatHtml.current != null
    val shownText = remember(text, htmlCards, imagePreviews) {
        if (htmlCards) ChatHtmlRefs.stripEmbeds(text, linkRemaining = imagePreviews) else text
    }
    val body = remember(shownText, shownImages) { if (shownImages.isEmpty()) shownText else ChatImageRefs.removePreviewedLinks(shownText, shownImages) }
    val parsed = remember(body) { parseMarkdownBlocks(body) }
    val delivered = LocalDeliveredPaths.current
    val fileLinks = remember(shownText, attachmentSourceText, shownImages, delivered) {
        mergeAndSortFileLinks(shownText, attachmentSourceText, shownImages).filter { it.path !in delivered }
    }
    Column(verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp)) {
        if (parsed.isNotEmpty()) selectionWrapper {
            // 正文内联链接：在选区宿主内读取守卫，长按选字或已有选区时不触发打开；普通短按照常打开。
            val linkGuard = LocalReplyLinkGuard.current
            val inlineOpenUrl: (String) -> Unit = { url -> if (linkGuard?.blocked() != true) openUrl(url) }
            val inlineOpenFile: (String) -> Unit = { path -> if (linkGuard?.blocked() != true) onOpenFile(path) }
            Column(Modifier.fillMaxWidth()) {
                parsed.forEachIndexed { idx, block ->
                    Box(Modifier.fillMaxWidth().padding(top = gapBefore(parsed.getOrNull(idx - 1), block, compact))) {
                        MarkdownBlock(block, color, compact, onCopied, inlineOpenFile, inlineOpenUrl)
                    }
                }
            }
        }

        if (imageRefs.isNotEmpty()) ChatImageGrid(imageRefs)

        if (fileLinks.isNotEmpty()) FileLinkChips(fileLinks, onOpenFile)
    }
}

private const val MAX_FILE_CHIPS = 6

/** Files mentioned in a reply, as quiet one-tap chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FileLinkChips(links: List<ChatFileLink>, onOpenFile: (String) -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    var all by remember(links.size) { mutableStateOf(false) }
    val shown = if (all || links.size <= MAX_FILE_CHIPS + 1) links else links.take(MAX_FILE_CHIPS)
    DisableSelection {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            shown.forEach { link ->
                val lower = link.path.lowercase()
                Row(
                    Modifier
                        .heightIn(min = 38.dp)
                        .clip(Radius.small)
                        .background(p.cardHigh)
                        .clickable { haptics?.tick(); onOpenFile(ChatImageRefs.openTarget(link.path)) }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (isVideoPath(lower) || isAudioPath(lower)) Icons.play else fileIcon(link.path),
                        when {
                            lower.endsWith(".apk") -> "下载安装"
                            isVideoPath(lower) || isAudioPath(lower) -> "播放"
                            isImagePath(lower) -> "查看图片"
                            else -> "打开文件"
                        },
                        tint = p.accent,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        link.label,
                        style = MaterialTheme.typography.bodySmall,
                        color = p.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 250.dp),
                    )
                }
            }
            if (shown.size < links.size) TextAction("还有 ${links.size - shown.size} 个文件", { all = true })
        }
    }
}

private fun visualCellWidth(raw: String): Float {
    val plain = FILE_LINK_REGEX.replace(raw, "$1")
        .replace("**", "")
        .replace("`", "")
        .trim()
    var units = 0f
    for (ch in plain) {
        units += if (ch.code > 0x2E7F) 1.85f else 1.0f
    }
    return units
}

private fun computeTableColumnWidths(headers: List<String>, rows: List<List<String>>, cols: Int): List<Dp> {
    return List(cols) { c ->
        var maxUnits = visualCellWidth(headers.getOrElse(c) { "" }) * 1.08f
        for (row in rows) {
            val w = visualCellWidth(row.getOrElse(c) { "" })
            if (w > maxUnits) maxUnits = w
        }
        (maxUnits * 7.6f + 22f).coerceIn(66f, 224f).dp
    }
}

private val NUMERIC_CELL = Regex("""^[¥$€£+\-−]?\s*\d[\d,. ]*\s*(?:%|元|万|亿|k|m|kb|mb|gb|ms|s|x|倍)?$""", RegexOption.IGNORE_CASE)
private val TOTAL_CELL = Regex("""^(?:\*\*)?\s*(?:合计|总计|小计|总额|total|sum).*$""", RegexOption.IGNORE_CASE)

/**
 * Tables that fit are drawn as plain ruled rows. Wider ones default to one block per row so nothing
 * has to be dragged sideways on a phone, with a switch to the scrolling grid.
 */
@Composable
private fun MarkdownTable(
    headers: List<String>,
    aligns: List<TableAlign>,
    rows: List<List<String>>,
    textColor: Color,
    onOpenFile: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val p = LocalPalette.current
    val cols = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
    val factor = LocalFontFactor.current
    val widths = remember(headers, rows, cols) { computeTableColumnWidths(headers, rows, cols) }
    val textAligns = remember(headers, aligns, rows, cols) {
        List(cols) { c ->
            val cells = rows.mapNotNull { it.getOrNull(c)?.trim()?.trim('*')?.takeIf(String::isNotEmpty) }
            when (aligns.getOrNull(c)) {
                TableAlign.Center -> TextAlign.Center
                TableAlign.End -> TextAlign.End
                else -> if (c > 0 && cells.isNotEmpty() && cells.all { NUMERIC_CELL.matches(it) }) TextAlign.End else TextAlign.Start
            }
        }
    }

    @Composable
    fun grid(modifier: Modifier, cell: @Composable RowScope.(Int, @Composable (Modifier) -> Unit) -> Unit) {
        Column(modifier) {
            if (headers.any { it.isNotBlank() }) {
                Row(Modifier.padding(bottom = 6.dp)) {
                    for (c in 0 until cols) cell(c) { m ->
                        ClickableInlineText(
                            headers.getOrElse(c) { "" }, p.muted, MaterialTheme.typography.labelMedium, onOpenFile, onOpenUrl, m,
                            textAlign = textAligns[c],
                        )
                    }
                }
            }
            rows.forEach { row ->
                val total = TOTAL_CELL.matches(row.getOrElse(0) { "" }.trim())
                Box(Modifier.fillMaxWidth().height(1.dp).background(p.stroke))
                Row(Modifier.padding(vertical = 9.dp)) {
                    for (c in 0 until cols) cell(c) { m ->
                        ClickableInlineText(
                            row.getOrElse(c) { "" },
                            if (c == 0 && cols == 2 && !total) p.text2 else textColor,
                            MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (total) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            onOpenFile, onOpenUrl, m,
                            textAlign = textAligns[c],
                        )
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(p.stroke))
        }
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = maxWidth
        val total = widths.fold(0f) { acc, d -> acc + d.value * factor }
        if (total <= room.value + 8f) {
            grid(Modifier.fillMaxWidth()) { c, content ->
                content(Modifier.alignByBaseline().width(room * (widths[c].value * factor / total)).padding(end = if (c < cols - 1) 10.dp else 0.dp))
            }
            return@BoxWithConstraints
        }
        var cardMode by remember(headers, rows.size) { mutableStateOf(true) }
        Column(Modifier.fillMaxWidth()) {
            if (cardMode) {
                rows.forEachIndexed { index, row ->
                    if (index > 0) Hairline()
                    Column(Modifier.fillMaxWidth().padding(vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        val first = row.getOrElse(0) { "" }
                        if (first.isNotBlank()) {
                            ClickableInlineText(
                                first, textColor, MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                onOpenFile, onOpenUrl, Modifier.fillMaxWidth(),
                            )
                        }
                        for (c in 1 until cols) {
                            val value = row.getOrElse(c) { "" }
                            if (value.isBlank()) continue
                            Row(Modifier.fillMaxWidth()) {
                                Text(
                                    headers.getOrElse(c) { "" }.trim(),
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 21.5.fsp,
                                    color = p.muted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.alignByBaseline().width(78.dp).padding(end = 8.dp),
                                )
                                ClickableInlineText(value, textColor, MaterialTheme.typography.bodyMedium, onOpenFile, onOpenUrl, Modifier.alignByBaseline().weight(1f))
                            }
                        }
                    }
                }
            } else {
                grid(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) { c, content ->
                    content(Modifier.alignByBaseline().width((widths[c].value * factor).dp).padding(end = 12.dp))
                }
            }
            DisableSelection {
                TextAction(
                    if (cardMode) "看完整表格" else "逐行看",
                    { cardMode = !cardMode },
                    Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

internal const val INLINE_FILE_TAG = "DSH_FILE_LINK"
internal const val INLINE_URL_TAG = "DSH_URL_LINK"

internal fun mergeAndSortFileLinks(
    primaryText: String,
    fullSourceText: String = primaryText,
    excludeImages: Set<String> = emptySet(),
): List<ChatFileLink> {
    val primary = ChatImageRefs.fileLinks(primaryText, excludeImages)
    val merged = if (fullSourceText.length > primaryText.length && fullSourceText != primaryText) {
        val seen = primary.mapTo(HashSet()) { it.path }
        val extras = ChatImageRefs.fileLinks(fullSourceText, excludeImages).filter { it.path !in seen }
        if (extras.isEmpty()) primary else primary + extras
    } else {
        primary
    }
    return merged.sortedBy { fileLinkSortRank(it.path) }
}

internal fun fileLinkSortRank(path: String): Int {
    val lower = path.lowercase()
    return when {
        lower.endsWith(".apk") -> 0
        isVideoPath(lower) -> 1
        isAudioPath(lower) -> 2
        else -> 3
    }
}

/**
 * Renders inline Markdown with layout-coordinate tap hit-testing instead of Compose 1.7's
 * `LinkAnnotation.Clickable` (`TextLinkScope`), which shifts `Outline.Generic` clip bounds off
 * the link box when long filenames wrap across multiple lines or land on soft line breaks, while
 * keeping `SelectionContainer` native long-press text selection intact.
 */
@Composable
private fun ClickableInlineText(
    text: String,
    color: Color,
    style: TextStyle,
    onOpenFile: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null,
) {
    val p = LocalPalette.current
    val linkGuard = LocalReplyLinkGuard.current
    val latestGuard by rememberUpdatedState(linkGuard)
    val latestOpenFile by rememberUpdatedState(onOpenFile)
    val latestOpenUrl by rememberUpdatedState(onOpenUrl)
    val factor = LocalFontFactor.current
    val built = remember(text, p, factor, style.fontSize) {
        buildInlineAnnotatedString(text, p.cardHigh, p.accent, codeColor = p.text, codeSize = (style.fontSize.value * 0.9f).sp, headingSize = (style.fontSize.value * 1.06f).sp)
    }
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    var highlightRange by remember { mutableStateOf<IntRange?>(null) }
    val tapModifier = if (built.hasLinks) {
        Modifier.pointerInput(built.annotated) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                if (down.isConsumed) return@awaitEachGesture
                val layoutAtDown = layoutResult ?: return@awaitEachGesture
                val slop = viewConfiguration.touchSlop
                val hitPadding = (slop * 0.6f).coerceIn(6f, 18f)
                val hitAtDown = hitTestInlineLink(built.annotated, layoutAtDown, down.position, hitPadding)
                    ?: return@awaitEachGesture
                // Do NOT consume `down`: allows LazyColumn scrolling and SelectionContainer long-press selection.
                val timeout = viewConfiguration.longPressTimeoutMillis
                var upChange: PointerInputChange? = null
                val releasedInTime = withTimeoutOrNull(timeout) {
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Main)
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                        if (c.isConsumed) return@withTimeoutOrNull false
                        if ((c.position - down.position).getDistance() > slop) return@withTimeoutOrNull false
                        if (!c.pressed) {
                            upChange = c
                            return@withTimeoutOrNull true
                        }
                    }
                }
                val up = upChange
                if (releasedInTime == true && up != null && !up.isConsumed && latestGuard?.blocked() != true) {
                    val currentLayout = layoutResult ?: layoutAtDown
                    val hitAtUp = hitTestInlineLink(built.annotated, currentLayout, up.position, hitPadding)
                    if (hitAtUp == hitAtDown) {
                        up.consume()
                        when (hitAtUp) {
                            is InlineLinkKind.File -> latestOpenFile(hitAtUp.openTarget)
                            is InlineLinkKind.Url -> latestOpenUrl(hitAtUp.url)
                        }
                    }
                }
            }
        }
    } else {
        Modifier
    }

    val plainText = remember(built.annotated) { built.annotated.text }
    val stylusModifier = Modifier
        .drawStylusHighlight(layoutResult, highlightRange)
        .stylusTextHighlight(
            textProvider = { plainText },
            layoutProvider = { layoutResult },
            sourceLabel = "AI 回复",
            wholeLinesOnly = false,
            onHighlightRangeChanged = { highlightRange = it },
        )

    Text(
        text = built.annotated,
        style = style,
        color = color,
        textAlign = textAlign,
        onTextLayout = { layoutResult = it },
        modifier = modifier.then(stylusModifier).then(tapModifier),
    )
}

@Composable
private fun StylusHighlightableCodeText(
    text: String,
    lang: String,
) {
    val p = LocalPalette.current
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    var highlightRange by remember { mutableStateOf<IntRange?>(null) }
    val sourceLabel = remember(lang) { if (lang.isNotBlank()) "代码块 ($lang)" else "代码块" }
    Text(
        text = text,
        fontFamily = Mono,
        fontSize = 13.fsp,
        lineHeight = 20.fsp,
        color = p.text,
        softWrap = false,
        onTextLayout = { layoutResult = it },
        modifier = Modifier
            .horizontalScroll(rememberScrollState())
            .drawStylusHighlight(layoutResult, highlightRange)
            .stylusTextHighlight(
                textProvider = { text },
                layoutProvider = { layoutResult },
                sourceLabel = sourceLabel,
                wholeLinesOnly = true,
                sourcePathForLines = sourceLabel,
                onHighlightRangeChanged = { highlightRange = it },
            ),
    )
}

internal data class BuiltInlineText(
    val annotated: AnnotatedString,
    val hasLinks: Boolean,
)

internal fun buildInlineAnnotatedString(
    src: String,
    codeBg: Color,
    accent: Color,
    codeColor: Color = accent,
    codeSize: TextUnit = 14.sp,
    headingSize: TextUnit = 17.sp,
): BuiltInlineText {
    val parsedLines = MarkdownInlineParser.parseLines(src)
    var sawLink = false

    fun AnnotatedString.Builder.appendTokens(tokens: List<InlineSpanToken>, insideLink: Boolean) {
        for (token in tokens) {
            when (token) {
                is InlineSpanToken.Plain -> {
                    if (token.bold && !insideLink) {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                            append(token.text)
                        }
                    } else {
                        append(token.text)
                    }
                }
                is InlineSpanToken.Code -> {
                    val codeStyle = SpanStyle(
                        fontFamily = Mono,
                        background = codeBg,
                        color = if (insideLink) accent else codeColor,
                        fontSize = codeSize,
                        fontWeight = if (token.bold) FontWeight.SemiBold else null,
                        textDecoration = if (insideLink) TextDecoration.Underline else null,
                    )
                    withStyle(codeStyle) {
                        append(token.text)
                    }
                }
                is InlineSpanToken.Link -> {
                    val weight = if (token.bold) FontWeight.SemiBold else FontWeight.Medium
                    when (val kind = token.link) {
                        is InlineLinkKind.File -> {
                            sawLink = true
                            pushStringAnnotation(tag = INLINE_FILE_TAG, annotation = kind.openTarget)
                            withStyle(SpanStyle(color = accent, fontWeight = weight, textDecoration = TextDecoration.Underline)) {
                                appendTokens(token.children, insideLink = true)
                            }
                            pop()
                        }
                        is InlineLinkKind.Url -> {
                            sawLink = true
                            pushStringAnnotation(tag = INLINE_URL_TAG, annotation = kind.url)
                            withStyle(SpanStyle(color = accent, fontWeight = weight, textDecoration = TextDecoration.Underline)) {
                                appendTokens(token.children, insideLink = true)
                            }
                            pop()
                        }
                        null -> {
                            withStyle(SpanStyle(color = accent, fontWeight = weight)) {
                                appendTokens(token.children, insideLink = true)
                            }
                        }
                    }
                }
            }
        }
    }

    val annotated = buildAnnotatedString {
        parsedLines.forEachIndexed { index, line ->
            if (index > 0) append('\n')
            if (line.bulletPrefix != null) append(line.bulletPrefix)
            val headingStyle = if (line.isHeading) SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = headingSize) else null
            if (headingStyle != null) pushStyle(headingStyle)
            appendTokens(line.tokens, insideLink = false)
            if (headingStyle != null) pop()
        }
    }
    return BuiltInlineText(annotated, sawLink)
}

internal fun findInlineLinkAtOffset(text: AnnotatedString, charOffset: Int): InlineLinkKind? {
    if (charOffset !in 0 until text.length) return null
    text.getStringAnnotations(tag = INLINE_FILE_TAG, start = charOffset, end = charOffset + 1)
        .firstOrNull { charOffset >= it.start && charOffset < it.end }
        ?.let { return InlineLinkKind.File(it.item) }
    text.getStringAnnotations(tag = INLINE_URL_TAG, start = charOffset, end = charOffset + 1)
        .firstOrNull { charOffset >= it.start && charOffset < it.end }
        ?.let { return InlineLinkKind.Url(it.item) }
    return null
}

private fun hitTestInlineLink(
    text: AnnotatedString,
    layout: TextLayoutResult,
    pos: Offset,
    slopPx: Float,
): InlineLinkKind? {
    if (text.isEmpty() || layout.lineCount <= 0) return null
    if (pos.y < layout.getLineTop(0) - slopPx || pos.y > layout.getLineBottom(layout.lineCount - 1) + slopPx) {
        return null
    }
    val line = layout.getLineForVerticalPosition(pos.y)
    if (line !in 0 until layout.lineCount) return null
    if (pos.y < layout.getLineTop(line) - slopPx || pos.y > layout.getLineBottom(line) + slopPx) {
        return null
    }
    val lineLeft = minOf(layout.getLineLeft(line), layout.getLineRight(line))
    val lineRight = maxOf(layout.getLineLeft(line), layout.getLineRight(line))
    if (pos.x < lineLeft - slopPx || pos.x > lineRight + slopPx) {
        return null
    }
    val lineStart = layout.getLineStart(line)
    val lineEnd = layout.getLineEnd(line, visibleEnd = true)
    if (lineEnd <= lineStart) return null
    val rawOffset = layout.getOffsetForPosition(pos)
    // Clamp into [lineStart, lineEnd - 1] so tapping the trailing edge of a wrapped link's first line
    // (where getOffsetForPosition returns lineEnd, i.e. the start of the next line) stays on that line.
    val charIdx = rawOffset.coerceIn(lineStart, (lineEnd - 1).coerceAtLeast(lineStart))
    if (charIdx !in 0 until text.length) return null

    val box = layout.getBoundingBox(charIdx)
    val boxLeft = minOf(box.left, box.right)
    val boxRight = maxOf(box.left, box.right)
    if (boxRight > boxLeft && (pos.x < boxLeft - slopPx * 1.5f || pos.x > boxRight + slopPx * 1.5f)) {
        val prev = charIdx - 1
        if (prev >= lineStart && prev in 0 until text.length) {
            val pBox = layout.getBoundingBox(prev)
            val pLeft = minOf(pBox.left, pBox.right)
            val pRight = maxOf(pBox.left, pBox.right)
            if (pos.x >= pLeft - slopPx * 1.5f && pos.x <= pRight + slopPx * 1.5f) {
                return findInlineLinkAtOffset(text, prev)
            }
        }
        return null
    }
    return findInlineLinkAtOffset(text, charIdx)
}
