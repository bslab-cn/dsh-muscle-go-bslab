package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.FileChangeKind
import com.bslab.dshmuscle.data.SessionChangesSummary
import com.bslab.dshmuscle.data.SessionFileChange

/** What this conversation changed on the computer; tap a file to see its old and new lines. */
@Composable
fun ChangesSummarySheet(
    summary: SessionChangesSummary,
    onOpenFile: (String) -> Unit,
    onCite: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    Sheet(
        onDismiss,
        title = "这个会话改了什么",
        subtitle = if (summary.isEmpty) null else listOfNotNull(
            "${summary.files.size} 个文件",
            summary.deliverables.size.takeIf { it > 0 }?.let { "$it 份交付物" },
        ).joinToString(" · "),
    ) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (summary.isEmpty) Text("还没有改动任何文件。", style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp))
            summary.deliverables.forEach { d -> FileCard(d.title, d.path) { onDismiss(); onOpenFile(d.path) } }
            if (summary.files.isNotEmpty()) {
                if (summary.deliverables.isNotEmpty()) SectionLabel("改动的文件", Modifier.padding(start = 6.dp, top = 8.dp))
                summary.files.forEach { change ->
                    FileChangeCard(change, onOpenFile = { onDismiss(); onOpenFile(change.path) }, onCite = { onDismiss(); onCite("@${change.path} ") })
                }
            }
        }
    }
}

@Composable
private fun FileChangeCard(change: SessionFileChange, onOpenFile: () -> Unit, onCite: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    var expanded by remember(change.path) { mutableStateOf(false) }
    val color = when {
        change.failed || change.kind == FileChangeKind.Deleted -> p.danger
        change.kind == FileChangeKind.Created -> p.mint
        else -> p.text2
    }
    val what = buildString {
        append(if (change.failed) "没改成" else change.kind.label)
        if (change.editCount > 1) append(" ${change.editCount} 次")
        if (change.dirPath.isNotBlank()) append(" · ").append(change.dirPath)
    }
    Column(Modifier.fillMaxWidth().clip(Radius.medium).background(p.cardHigh)) {
        Row(
            Modifier.fillMaxWidth().clickable { haptics?.tick(); expanded = !expanded }.heightIn(min = 56.dp).padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(fileIcon(change.fileName), null, tint = p.accent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(change.fileName, style = MaterialTheme.typography.titleSmall, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(what, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            Icon(if (expanded) Icons.collapse else Icons.expand, if (expanded) "收起改动" else "看改动", tint = p.muted, modifier = Modifier.size(17.dp))
        }
        if (expanded) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(Radius.small).background(p.code).horizontalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (change.hunks.isEmpty() && change.patchPreview.isNullOrBlank()) {
                    Text("这次改动没有附带对比内容，可以打开全文看。", style = MaterialTheme.typography.bodySmall, color = p.muted)
                } else {
                    change.hunks.take(6).forEachIndexed { idx, hunk ->
                        if (idx > 0) Hairline()
                        if (hunk.oldText.isNotEmpty()) {
                            StylusDiffLinesBlock(
                                lines = hunk.oldText.lines().take(24).map { "- $it" },
                                color = p.danger,
                                bgColor = p.danger.copy(alpha = 0.10f),
                                sourceLabel = "${change.fileName} (旧代码)",
                            )
                        }
                        if (hunk.newText.isNotEmpty()) {
                            StylusDiffLinesBlock(
                                lines = hunk.newText.lines().take(24).map { "+ $it" },
                                color = p.mint,
                                bgColor = p.mint.copy(alpha = 0.10f),
                                sourceLabel = "${change.fileName} (新代码)",
                            )
                        }
                    }
                    change.patchPreview?.let { patch ->
                        patch.lines().take(40).forEach { line ->
                            val c = when {
                                line.startsWith("+") && !line.startsWith("+++") -> p.mint
                                line.startsWith("-") && !line.startsWith("---") -> p.danger
                                line.startsWith("@@") -> p.accent
                                else -> p.muted
                            }
                            Text(line, fontFamily = Mono, fontSize = 12.fsp, lineHeight = 18.fsp, color = c, softWrap = false)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), horizontalArrangement = Arrangement.End) {
                TextAction("引用到对话", onCite, color = p.text2)
                TextAction("打开全文", onOpenFile)
            }
        }
    }
}

@Composable
private fun StylusDiffLinesBlock(
    lines: List<String>,
    color: Color,
    bgColor: Color,
    sourceLabel: String,
) {
    val joined = remember(lines) { lines.joinToString("\n") }
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    var highlightRange by remember { mutableStateOf<IntRange?>(null) }
    Text(
        text = joined,
        fontFamily = Mono,
        fontSize = 12.fsp,
        lineHeight = 18.fsp,
        color = color,
        softWrap = false,
        onTextLayout = { layoutResult = it },
        modifier = Modifier
            .background(bgColor)
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .drawStylusHighlight(layoutResult, highlightRange)
            .stylusTextHighlight(
                textProvider = { joined },
                layoutProvider = { layoutResult },
                sourceLabel = sourceLabel,
                wholeLinesOnly = true,
                onHighlightRangeChanged = { highlightRange = it },
            ),
    )
}
