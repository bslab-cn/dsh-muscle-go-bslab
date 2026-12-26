@file:OptIn(ExperimentalMaterial3Api::class)

package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.data.FileChangeKind
import com.bslab.dshmuscle.data.SessionChangesSummary
import com.bslab.dshmuscle.data.SessionFileChange

@Composable
fun ChangesSummarySheet(
    summary: SessionChangesSummary,
    onOpenFile: (String) -> Unit,
    onCite: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = LocalWindowLayout.current.sheetMaxWidthDp?.dp ?: BottomSheetDefaults.SheetMaxWidth,
        containerColor = p.card,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text("本会话改动总览", style = MaterialTheme.typography.titleMedium, color = p.text)
                    Text(
                        "已改动 ${summary.files.size} 个文件" +
                            if (summary.deliverables.isNotEmpty()) " · ${summary.deliverables.size} 份交付物" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                    )
                }
            }

            if (summary.isEmpty) {
                Box(
                    Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("当前会话尚未产生文件改动", style = MaterialTheme.typography.bodyMedium, color = p.muted)
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (summary.deliverables.isNotEmpty()) {
                        Text("交付物", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        summary.deliverables.forEach { d ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(p.card)
                                    .border(1.dp, p.accent.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                                    .clickable {
                                        onDismiss()
                                        onOpenFile(d.path)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.file, null, tint = p.accent, modifier = Modifier.size(18.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(d.title, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(d.path, style = MaterialTheme.typography.labelSmall, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text("打开", style = MaterialTheme.typography.labelMedium, color = p.accent)
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                    }

                    if (summary.files.isNotEmpty()) {
                        Text("改动文件（点击展开红绿 Diff）", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        summary.files.forEach { change ->
                            FileChangeCard(
                                change = change,
                                onOpenFile = {
                                    onDismiss()
                                    onOpenFile(change.path)
                                },
                                onCite = {
                                    onDismiss()
                                    onCite("@${change.path} ")
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FileChangeCard(
    change: SessionFileChange,
    onOpenFile: () -> Unit,
    onCite: () -> Unit,
) {
    val p = LocalPalette.current
    var expanded by remember(change.path) { mutableStateOf(false) }
    val badgeColor = when (change.kind) {
        FileChangeKind.Created -> p.mint
        FileChangeKind.Modified -> p.accent
        FileChangeKind.Patched -> p.amber
        FileChangeKind.Deleted -> p.danger
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.card)
            .border(1.dp, if (change.failed) p.danger.copy(alpha = 0.5f) else p.stroke, RoundedCornerShape(12.dp)),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (change.editCount > 1) "${change.kind.label}×${change.editCount}" else change.kind.label,
                style = MaterialTheme.typography.labelSmall,
                color = badgeColor,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(badgeColor.copy(alpha = 0.14f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    change.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (change.dirPath.isNotBlank()) {
                    Text(
                        change.dirPath,
                        style = MaterialTheme.typography.labelSmall,
                        color = p.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                "全文",
                style = MaterialTheme.typography.labelMedium,
                color = p.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.accent.copy(alpha = 0.12f))
                    .clickable(onClick = onOpenFile)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Text(
                "@引用",
                style = MaterialTheme.typography.labelMedium,
                color = p.muted,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.cardHigh)
                    .clickable(onClick = onCite)
                    .padding(horizontal = 7.dp, vertical = 4.dp),
            )
        }

        if (expanded) {
            HorizontalDivider(color = p.stroke)
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(p.ink.copy(alpha = 0.55f))
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (change.hunks.isEmpty() && change.patchPreview.isNullOrBlank()) {
                    Text("（无内联差异文本，可点右上角「全文」查看最新文件）", style = MaterialTheme.typography.labelSmall, color = p.muted)
                } else {
                    change.hunks.take(6).forEachIndexed { idx, hunk ->
                        if (idx > 0) HorizontalDivider(color = p.stroke.copy(alpha = 0.5f))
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
                            Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = c)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StylusDiffLinesBlock(
    lines: List<String>,
    color: androidx.compose.ui.graphics.Color,
    bgColor: androidx.compose.ui.graphics.Color,
    sourceLabel: String,
) {
    val joined = remember(lines) { lines.joinToString("\n") }
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    var highlightRange by remember { mutableStateOf<IntRange?>(null) }
    Text(
        text = joined,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = 16.sp,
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
