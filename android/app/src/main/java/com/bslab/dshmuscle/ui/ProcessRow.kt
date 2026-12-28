package com.bslab.dshmuscle.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.ChatItem
import com.bslab.dshmuscle.data.ToolStep
import com.bslab.dshmuscle.data.ToolSteps
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Everything the assistant did between two messages, as one quiet line. Tap to see the thinking and
 * each step. While it is still happening the line says what is going on right now.
 */
@Composable
internal fun ProcessRow(
    row: DisplayRow.Process,
    onCopied: () -> Unit,
    onQuote: (String) -> Unit,
    onQuoteSelection: (String) -> Unit,
    onTranslate: (suspend (String) -> String?)?,
    onToggle: (Boolean) -> Unit = {},
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val steps = remember(row.parts) {
        row.parts.filterIsInstance<ProcessPart.Tools>().flatMap { it.tools }.map { it to ToolSteps.resolve(it) }
    }
    val byKey = remember(steps) { steps.associate { (tool, step) -> tool.key to step } }
    val hasThoughts = row.parts.any { it is ProcessPart.Thought }
    val failed = steps.count { it.second.failed }
    val lastPart = row.parts.lastOrNull()
    val pending = (lastPart as? ProcessPart.Tools)?.pendingTool
    val liveThought = (lastPart as? ProcessPart.Thought)?.takeIf { row.live && it.live }
    val current = if (row.live) steps.lastOrNull { (_, s) -> !s.done && !s.failed }?.second else null
    var open by rememberSaveable(row.key) { mutableStateOf(false) }

    val line = when {
        !row.live -> ToolSteps.summarize(steps.map { it.second }, hasThoughts)
        current != null -> ToolSteps.runningLine(current)
        pending != null -> ToolSteps.preparingLabel(pending)
        liveThought != null -> "正在思考"
        else -> "正在继续"
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .clip(Radius.small)
                .clickable { haptics?.tick(); open = !open; onToggle(open) }
                .heightIn(min = 38.dp)
                .padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WorkGlyph(
                busy = row.live,
                mark = when {
                    failed > 0 -> Icons.warning
                    steps.isEmpty() -> Icons.thought
                    else -> Icons.check
                },
                tint = when {
                    failed > 0 -> p.danger
                    steps.isEmpty() -> p.muted
                    else -> p.mint
                },
            )
            Spacer(Modifier.width(WorkGlyphGap))
            Text(
                line,
                style = MaterialTheme.typography.bodyMedium,
                color = p.text2,
                maxLines = if (row.live) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (failed > 0) {
                Text(" · $failed 步失败", style = MaterialTheme.typography.bodyMedium, color = p.danger, maxLines = 1, softWrap = false)
            }
            if (row.live && steps.size > 1) {
                Text(" · 第 ${steps.size} 步", style = MaterialTheme.typography.bodyMedium, color = p.muted, maxLines = 1, softWrap = false)
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                if (open) Icons.expand else Icons.chevron,
                if (open) "收起过程" else "展开过程",
                tint = p.muted,
                modifier = Modifier.size(15.dp),
            )
        }

        if (liveThought != null && !open) LiveThought(liveThought)

        if (open) {
            Column(
                Modifier.fillMaxWidth().padding(start = WorkGlyphWidth + WorkGlyphGap, top = 4.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (part in row.parts) {
                    when (part) {
                        is ProcessPart.Thought -> ThoughtBlock(part, onCopied, onQuote, onQuoteSelection, onTranslate)
                        is ProcessPart.Tools -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            part.tools.forEach { tool -> byKey[tool.key]?.let { StepRow(tool, it) } }
                            part.pendingTool?.let { PendingStep(it) }
                        }
                    }
                }
            }
        }
    }
}

/** A small window on the thinking that is being written; reading back pauses the auto-scroll. */
@Composable
private fun LiveThought(part: ProcessPart.Thought) {
    val p = LocalPalette.current
    val scroll = rememberScrollState()
    FollowTail(scroll)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, top = 2.dp, bottom = 4.dp)
            .heightIn(max = 126.dp)
            .let { if (scroll.canScrollBackward) it.fadeEdges(top = 22.dp) else it }
            .verticalScroll(scroll),
    ) {
        Text(part.text, style = MaterialTheme.typography.bodySmall, color = p.muted)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThoughtBlock(
    part: ProcessPart.Thought,
    onCopied: () -> Unit,
    onQuote: (String) -> Unit,
    onQuoteSelection: (String) -> Unit,
    onTranslate: (suspend (String) -> String?)?,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val scope = rememberCoroutineScope()
    val text = part.text
    var expanded by rememberSaveable(part.key) { mutableStateOf(false) }
    var overflowing by remember(text) { mutableStateOf(false) }
    var translated by remember(text) { mutableStateOf<String?>(null) }
    var showTranslated by remember(text) { mutableStateOf(false) }
    var translating by remember(text) { mutableStateOf(false) }
    var failed by remember(text) { mutableStateOf(false) }
    val shown = translated?.takeIf { showTranslated } ?: text

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = { haptics?.tick(); expanded = !expanded },
                    onLongClick = { haptics?.click(); onQuote(shown) },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("思考", style = MaterialTheme.typography.bodySmall, color = p.text2, modifier = Modifier.weight(1f))
            if (onTranslate != null && !part.live) {
                if (translating) {
                    CircularProgressIndicator(Modifier.padding(end = 10.dp).size(13.dp), color = p.accent, strokeWidth = 1.6.dp)
                } else {
                    Text(
                        if (failed) "翻译失败，重试" else if (showTranslated) "看原文" else "翻译",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (failed) p.danger else p.accent,
                        modifier = Modifier
                            .clip(Radius.small)
                            .clickable {
                                haptics?.tick()
                                when {
                                    showTranslated -> showTranslated = false
                                    translated != null -> showTranslated = true
                                    else -> {
                                        translating = true
                                        failed = false
                                        scope.launch {
                                            val res = runCatching { onTranslate(text) }.getOrNull()
                                            if (res.isNullOrBlank()) failed = true else {
                                                translated = res
                                                showTranslated = true
                                            }
                                            translating = false
                                        }
                                    }
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
            }
        }
        ReplySelectionHost(
            onCopied = onCopied,
            onQuoteSelection = onQuoteSelection,
            onUnhandledLongPress = if (shown.isNotBlank()) ({ onQuote(shown) }) else null,
        ) {
            Text(
                shown,
                style = MaterialTheme.typography.bodySmall,
                color = p.muted,
                maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_THOUGHT_LINES,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) overflowing = it.hasVisualOverflow },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (overflowing || expanded) {
            Text(
                if (expanded) "收起" else "展开全文",
                style = MaterialTheme.typography.bodySmall,
                color = p.accent,
                modifier = Modifier
                    .clip(Radius.small)
                    .clickable { haptics?.tick(); expanded = !expanded }
                    .padding(vertical = 5.dp, horizontal = 2.dp),
            )
        }
    }
}

private const val COLLAPSED_THOUGHT_LINES = 5

@Composable
private fun StepRow(tool: ChatItem.Tool, step: ToolStep) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    var open by rememberSaveable(tool.key) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(Radius.small)
                .clickable { haptics?.tick(); open = !open }
                .heightIn(min = 34.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (step.done || step.failed) {
                Dot(if (step.failed) p.danger else p.mint, size = 6)
            } else {
                CircularProgressIndicator(Modifier.size(11.dp), color = p.mint, strokeWidth = 1.6.dp)
            }
            Spacer(Modifier.width(9.dp))
            Text(
                step.displayName,
                style = MaterialTheme.typography.bodySmall,
                color = p.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (step.summary.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    step.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = p.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1.6f, fill = false),
                )
            }
            if (step.failed) {
                Spacer(Modifier.width(8.dp))
                Text("失败", style = MaterialTheme.typography.bodySmall, color = p.danger, maxLines = 1, softWrap = false)
            }
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val diff = remember(step.rawTool, step.innerArgs, tool.result) { extractDiffLines(step.rawTool, step.innerArgs, tool.result) }
                if (diff.isNotEmpty()) {
                    DiffBox(diff)
                } else {
                    CodeBox("内容", remember(step.innerArgs) { prettyJson(step.innerArgs) })
                    tool.result?.takeIf { it.isNotBlank() }?.let { CodeBox(if (step.failed) "错误" else "结果", it.take(6000)) }
                }
            }
        }
    }
}

@Composable
private fun PendingStep(tool: String) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 34.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(11.dp), color = p.mint, strokeWidth = 1.6.dp)
        Spacer(Modifier.width(9.dp))
        Text(ToolSteps.preparingLabel(tool), style = MaterialTheme.typography.bodySmall, color = p.muted, maxLines = 1)
    }
}

@Composable
private fun DiffBox(lines: List<String>) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().clip(Radius.small).background(p.code).padding(12.dp)) {
        Text("改动对比", style = MaterialTheme.typography.labelMedium, color = p.muted)
        Spacer(Modifier.height(6.dp))
        Box(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                lines.forEach { line ->
                    val added = line.startsWith("+") && !line.startsWith("+++")
                    val removed = line.startsWith("-") && !line.startsWith("---")
                    val head = line.startsWith("@@")
                    Text(
                        line,
                        fontFamily = Mono,
                        fontSize = 12.fsp,
                        lineHeight = 18.fsp,
                        color = when {
                            added -> p.mint
                            removed -> p.danger
                            head -> p.accent
                            else -> p.text
                        },
                        softWrap = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                when {
                                    added -> p.mint.copy(alpha = 0.12f)
                                    removed -> p.danger.copy(alpha = 0.12f)
                                    head -> p.accent.copy(alpha = 0.10f)
                                    else -> Color.Transparent
                                },
                            )
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

private fun extractDiffLines(toolName: String, argsRaw: String, resultRaw: String?): List<String> {
    val lower = toolName.lowercase()
    if (!resultRaw.isNullOrBlank() && (resultRaw.contains("\n@@ ") || resultRaw.startsWith("@@ ") || resultRaw.contains("\n--- "))) {
        return resultRaw.lines().take(200)
    }
    if (lower.contains("edit") || lower.contains("patch") || lower.contains("replace")) {
        val o = runCatching { JSONObject(argsRaw) }.getOrNull() ?: return emptyList()
        val oldText = o.optString("Target").ifEmpty { o.optString("old_string").ifEmpty { o.optString("old_str") } }
        val newText = o.optString("Replacement").ifEmpty { o.optString("new_string").ifEmpty { o.optString("new_str") } }
        if (oldText.isNotEmpty() || newText.isNotEmpty()) {
            val out = mutableListOf<String>()
            val path = o.optString("Path").ifEmpty { o.optString("file_path").ifEmpty { o.optString("path") } }
            if (path.isNotBlank()) out += "@@ ${path.substringAfterLast('/')} @@"
            oldText.lines().take(60).forEach { out += "- $it" }
            newText.lines().take(60).forEach { out += "+ $it" }
            return out
        }
    }
    return emptyList()
}

/** Monospace block with its own copy button. */
@Composable
internal fun CodeBox(label: String, text: String) {
    val p = LocalPalette.current
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxWidth().clip(Radius.small).background(p.code).padding(start = 12.dp, end = 4.dp, bottom = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.weight(1f))
            IconBtn(Icons.copy, "复制$label", { clipboard.setText(AnnotatedString(text)) }, tint = p.muted, size = 34.dp, iconSize = 15.dp)
        }
        Box(Modifier.padding(end = 8.dp).heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
            Text(
                text,
                fontFamily = Mono,
                fontSize = 12.fsp,
                lineHeight = 18.fsp,
                color = p.text,
                softWrap = false,
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            )
        }
    }
}

private fun prettyJson(raw: String): String = runCatching { JSONObject(raw).toString(2) }.getOrDefault(raw)
