package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.data.ChatHtmlRefs
import com.bslab.dshmuscle.data.ChatImageRefs
import com.bslab.dshmuscle.data.isImagePath

private enum class TableAlign { Start, Center, End }

private sealed interface Block {
    data class Prose(val text: String) : Block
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

/** Splits prose blocks on blank lines or ATX headings so completed prefixes keep stable identity. */
private fun splitProseParagraphs(raw: List<Block>, maxLinesPerChunk: Int = Int.MAX_VALUE): List<Block> {
    val out = ArrayList<Block>(raw.size * 2)
    for (block in raw) {
        if (block !is Block.Prose) {
            out += block
            continue
        }
        val buf = StringBuilder()
        var lineCount = 0
        for (line in block.text.lines()) {
            val isHeading = HEADING_REGEX.containsMatchIn(line)
            if (buf.isNotEmpty() && (line.isBlank() || (isHeading && lineCount >= 1) || lineCount >= maxLinesPerChunk)) {
                val piece = buf.toString().trim('\n')
                if (piece.isNotBlank()) out += Block.Prose(piece)
                buf.clear()
                lineCount = 0
            }
            if (line.isNotBlank() || buf.isNotEmpty()) {
                buf.appendLine(line)
                lineCount++
            }
        }
        val tail = buf.toString().trim('\n')
        if (tail.isNotBlank()) out += Block.Prose(tail)
    }
    return out
}

/** Splits large prose blocks by blank lines / headings so LazyColumn only measures visible chunks. */
private fun chunkBlocksForLazy(src: String): List<Block> =
    splitProseParagraphs(blocks(src), maxLinesPerChunk = 18)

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
    val p = LocalPalette.current
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    val openUrl: (String) -> Unit = { url -> runCatching { uriHandler.openUri(url) } }
    val parsed = remember(text) { chunkBlocksForLazy(text) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(parsed, key = { idx, _ -> idx }) { _, block ->
            when (block) {
                is Block.Prose -> {
                    val styled = remember(block.text, color, p.code, p.accent) {
                        inline(block.text, color, p.code, p.accent, onOpenFile, openUrl)
                    }
                    Text(
                        styled,
                        style = MaterialTheme.typography.bodyLarge,
                        color = color,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                is Block.Table -> MarkdownTable(
                    headers = block.headers,
                    aligns = block.aligns,
                    rows = block.rows,
                    textColor = color,
                    onOpenFile = onOpenFile,
                    onOpenUrl = openUrl,
                )
                is Block.Code -> Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.code).padding(12.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            block.lang.ifEmpty { "代码" },
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    clipboard.setText(AnnotatedString(block.text))
                                    onCopied()
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.copy, "复制代码", tint = p.muted, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("复制", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        }
                    }
                    Text(
                        block.text,
                        fontFamily = Mono,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = p.text,
                        softWrap = false,
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    )
                }
            }
        }
        if (footer != null) {
            item(key = "footer") { footer() }
        }
    }
}

private val FILE_LINK_REGEX = Regex("""!?\[([^\]]+)]\((?:<([^>]+)>|([^)\s]+))\)""")
private val HEADING_REGEX = Regex("^#{1,6}\\s+")
private val BULLET_REGEX = Regex("^(\\s*)[-*+]\\s+")

/** Enough Markdown for agent replies: fenced code, headings, lists, **bold**, `code`, tappable file links. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Markdown(
    text: String,
    color: Color,
    onCopied: () -> Unit = {},
    onOpenFile: (String) -> Unit = {},
    imagePreviews: Boolean = false,
    selectionWrapper: @Composable (@Composable () -> Unit) -> Unit = { it() },
) {
    val p = LocalPalette.current
    val clipboard = LocalClipboardManager.current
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
    val parsed = remember(body) { splitProseParagraphs(blocks(body)) }
    val fileLinks = remember(shownText, shownImages) {
        ChatImageRefs.fileLinks(shownText, shownImages)
            .sortedByDescending { it.path.lowercase().endsWith(".apk") }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (parsed.isNotEmpty()) selectionWrapper {
            // 正文内联链接：在选区宿主内读取守卫，长按选字或已有选区时不触发打开；普通短按照常打开。
            val linkGuard = LocalReplyLinkGuard.current
            val inlineOpenUrl: (String) -> Unit = { url -> if (linkGuard?.blocked() != true) openUrl(url) }
            val inlineOpenFile: (String) -> Unit = { path -> if (linkGuard?.blocked() != true) onOpenFile(path) }
            val latestOpenFile by rememberUpdatedState(inlineOpenFile)
            val latestOpenUrl by rememberUpdatedState(inlineOpenUrl)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (block in parsed) when (block) {
                    is Block.Prose -> {
                        val styled = remember(block.text, color, p.code, p.accent) {
                            inline(
                                block.text,
                                color,
                                p.code,
                                p.accent,
                                { path -> latestOpenFile(path) },
                                { url -> latestOpenUrl(url) },
                            )
                        }
                        Text(
                            styled,
                            style = MaterialTheme.typography.bodyLarge,
                            color = color,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    is Block.Table -> MarkdownTable(
                        headers = block.headers,
                        aligns = block.aligns,
                        rows = block.rows,
                        textColor = color,
                        onOpenFile = inlineOpenFile,
                        onOpenUrl = inlineOpenUrl,
                    )
                    is Block.Code -> Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.code).padding(12.dp),
                    ) {
                        DisableSelection {
                            Row(
                                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    block.lang.ifEmpty { "代码" },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = p.muted,
                                    modifier = Modifier.weight(1f),
                                )
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            clipboard.setText(AnnotatedString(block.text))
                                            onCopied()
                                        }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.copy, "复制代码", tint = p.muted, modifier = Modifier.size(13.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("复制", style = MaterialTheme.typography.labelMedium, color = p.muted)
                                }
                            }
                        }
                        Text(
                            block.text,
                            fontFamily = Mono,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = p.text,
                            softWrap = false,
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                        )
                    }
                }
            }
        }

        if (imageRefs.isNotEmpty()) ChatImageGrid(imageRefs)

        if (fileLinks.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                fileLinks.forEach { link ->
                    val lower = link.path.lowercase()
                    val isVideo = lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".webm") || lower.endsWith(".mkv") || lower.endsWith(".m4v")
                    val isAudio = com.bslab.dshmuscle.data.isAudioPath(lower)
                    val actionText = when {
                        isImagePath(lower) -> "查看"
                        lower.endsWith(".apk") -> "下载安装"
                        isVideo || isAudio -> "播放"
                        else -> "打开"
                    }
                    val icon = when {
                        isImagePath(lower) -> Icons.image
                        isVideo -> Icons.video
                        else -> Icons.file
                    }
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(p.cardHigh)
                            .border(1.dp, p.accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .clickable { onOpenFile(ChatImageRefs.openTarget(link.path)) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(icon, null, tint = p.accent, modifier = Modifier.size(15.dp))
                        Text(link.label, style = MaterialTheme.typography.labelMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(actionText, style = MaterialTheme.typography.labelMedium, color = p.accent)
                    }
                }
            }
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

@Composable
private fun RememberedInlineText(
    text: String,
    color: Color,
    style: androidx.compose.ui.text.TextStyle,
    onOpenFile: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null,
) {
    val p = LocalPalette.current
    val latestOpenFile by rememberUpdatedState(onOpenFile)
    val latestOpenUrl by rememberUpdatedState(onOpenUrl)
    val styled = remember(text, color, p.code, p.accent) {
        inline(
            text,
            color,
            p.code,
            p.accent,
            { path -> latestOpenFile(path) },
            { url -> latestOpenUrl(url) },
        )
    }
    Text(
        styled,
        style = style,
        color = color,
        textAlign = textAlign,
        modifier = modifier,
    )
}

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
    // 竖屏手机默认采用「逐行卡片」布局，彻底免去左右拉扯；支持一键切回网格对比。
    var cardMode by remember(headers, rows.size) { mutableStateOf(true) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DisableSelection {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "共 ${rows.size} 项",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.muted,
                )
                Text(
                    if (cardMode) "切为表格" else "切为卡片",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(p.accent.copy(alpha = 0.12f))
                        .clickable { cardMode = !cardMode }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }

        if (cardMode) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEach { row ->
                    val firstCell = row.getOrElse(0) { "" }
                    val firstHeader = headers.getOrElse(0) { "" }.trim()
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.cardHigh.copy(alpha = 0.72f))
                            .border(0.75.dp, p.stroke, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // 首列作为卡片醒目标题
                        if (firstCell.isNotBlank()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                if (firstHeader.isNotBlank() && cols > 1) {
                                    Text(
                                        firstHeader,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = p.muted,
                                    )
                                }
                                RememberedInlineText(
                                    text = firstCell,
                                    color = textColor,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    onOpenFile = onOpenFile,
                                    onOpenUrl = onOpenUrl,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        if (cols > 1) {
                            HorizontalDivider(thickness = 0.5.dp, color = p.stroke.copy(alpha = 0.75f))
                            for (c in 1 until cols) {
                                val cellText = row.getOrElse(c) { "" }
                                if (cellText.isBlank()) continue
                                val label = headers.getOrElse(c) { "" }.trim()
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    if (label.isNotBlank()) {
                                        Text(
                                            label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = p.muted,
                                        )
                                    }
                                    RememberedInlineText(
                                        text = cellText,
                                        color = textColor,
                                        style = MaterialTheme.typography.bodyMedium,
                                        onOpenFile = onOpenFile,
                                        onOpenUrl = onOpenUrl,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val colWidths = remember(headers, rows, cols) { computeTableColumnWidths(headers, rows, cols) }
            val scrollState = rememberScrollState()
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, p.stroke, RoundedCornerShape(10.dp))
                    .horizontalScroll(scrollState),
            ) {
                Row(Modifier.background(p.cardHigh).height(IntrinsicSize.Min)) {
                    for (c in 0 until cols) {
                        if (c > 0) VerticalDivider(thickness = 0.5.dp, color = p.stroke, modifier = Modifier.fillMaxHeight())
                        val align = when (aligns.getOrNull(c)) {
                            TableAlign.Center -> TextAlign.Center
                            TableAlign.End -> TextAlign.End
                            else -> TextAlign.Start
                        }
                        RememberedInlineText(
                            text = headers.getOrElse(c) { "" },
                            color = textColor,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            textAlign = align,
                            onOpenFile = onOpenFile,
                            onOpenUrl = onOpenUrl,
                            modifier = Modifier
                                .width(colWidths[c])
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
                rows.forEachIndexed { rIdx, row ->
                    HorizontalDivider(thickness = 0.5.dp, color = p.stroke)
                    Row(
                        Modifier
                            .background(if (rIdx % 2 == 1) p.cardHigh.copy(alpha = 0.42f) else Color.Transparent)
                            .height(IntrinsicSize.Min),
                    ) {
                        for (c in 0 until cols) {
                            if (c > 0) VerticalDivider(thickness = 0.5.dp, color = p.stroke.copy(alpha = 0.7f), modifier = Modifier.fillMaxHeight())
                            val align = when (aligns.getOrNull(c)) {
                                TableAlign.Center -> TextAlign.Center
                                TableAlign.End -> TextAlign.End
                                else -> TextAlign.Start
                            }
                            RememberedInlineText(
                                text = row.getOrElse(c) { "" },
                                color = textColor,
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = align,
                                onOpenFile = onOpenFile,
                                onOpenUrl = onOpenUrl,
                                modifier = Modifier
                                    .width(colWidths[c])
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }
            if (scrollState.maxValue > 0 && scrollState.value < scrollState.maxValue) {
                Text(
                    "← 左右滑动查看完整表格 →",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.muted.copy(alpha = 0.75f),
                    modifier = Modifier.align(Alignment.End).padding(end = 4.dp),
                )
            }
        }
    }
}

private fun inline(
    src: String,
    color: Color,
    codeBg: Color,
    accent: Color,
    onOpenFile: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
): AnnotatedString = buildAnnotatedString {
    src.lines().forEachIndexed { index, raw ->
        if (index > 0) append('\n')
        var line = raw
        val heading = HEADING_REGEX.find(line)
        val isHeading = heading != null
        if (heading != null) {
            line = line.substring(heading.range.last + 1)
        } else {
            BULLET_REGEX.find(line)?.let {
                append(it.groupValues[1] + "•  ")
                line = line.substring(it.range.last + 1)
            }
        }
        val headingStyle = if (isHeading) SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp) else null
        if (headingStyle != null) pushStyle(headingStyle)
        var i = 0
        while (i < line.length) {
            when {
                line.startsWith("![", i) -> {
                    // Skip leading '!' for markdown image links so it renders cleanly as a tappable link.
                    i++
                }
                line.startsWith("**", i) && line.indexOf("**", i + 2) > 0 -> {
                    val end = line.indexOf("**", i + 2)
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(line.substring(i + 2, end)) }
                    i = end + 2
                }
                line[i] == '`' && line.indexOf('`', i + 1) > 0 -> {
                    val end = line.indexOf('`', i + 1)
                    withStyle(SpanStyle(fontFamily = Mono, background = codeBg, color = accent, fontSize = 14.sp)) {
                        append(line.substring(i + 1, end))
                    }
                    i = end + 1
                }
                line[i] == '[' -> {
                    val closeBracket = line.indexOf(']', i + 1)
                    val openParen = if (closeBracket > i && closeBracket + 1 < line.length && line[closeBracket + 1] == '(') closeBracket + 1 else -1
                    val closeParen = if (openParen > 0) line.indexOf(')', openParen + 1) else -1
                    if (closeParen > openParen) {
                        val label = line.substring(i + 1, closeBracket)
                        val target = line.substring(openParen + 1, closeParen).trim().removePrefix("<").removeSuffix(">")
                        if (target.startsWith("file://") || target.startsWith("/")) {
                            withLink(
                                LinkAnnotation.Clickable(
                                    tag = target,
                                    styles = TextLinkStyles(SpanStyle(color = accent, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)),
                                    linkInteractionListener = { onOpenFile(target) },
                                ),
                            ) {
                                append(label)
                            }
                        } else if (target.startsWith("http://") || target.startsWith("https://")) {
                            withLink(
                                LinkAnnotation.Clickable(
                                    tag = target,
                                    styles = TextLinkStyles(SpanStyle(color = accent, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)),
                                    linkInteractionListener = { onOpenUrl(target) },
                                ),
                            ) {
                                append(label)
                            }
                        } else {
                            withStyle(SpanStyle(color = accent, fontWeight = FontWeight.Medium)) {
                                append(label)
                            }
                        }
                        i = closeParen + 1
                    } else {
                        append(line[i])
                        i++
                    }
                }
                line.startsWith("https://", i) || line.startsWith("http://", i) -> {
                    var end = i
                    while (end < line.length && !line[end].isWhitespace() && line[end] !in charArrayOf(')', ']', '>', '，', '。', '；')) {
                        end++
                    }
                    val url = line.substring(i, end)
                    withLink(
                        LinkAnnotation.Clickable(
                            tag = url,
                            styles = TextLinkStyles(SpanStyle(color = accent, textDecoration = TextDecoration.Underline)),
                            linkInteractionListener = { onOpenUrl(url) },
                        ),
                    ) {
                        append(url)
                    }
                    i = end
                }
                else -> {
                    append(line[i])
                    i++
                }
            }
        }
        if (headingStyle != null) pop()
    }
}
