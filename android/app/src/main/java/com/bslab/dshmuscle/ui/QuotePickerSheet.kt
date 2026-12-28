package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

/**
 * 自由划词 / 按段勾选引用弹窗：
 * - 「自由划选」：原生可拖选只读文本框，长按拖动选词手柄精准选中任意字句直接引用给 AI；
 * - 「点选段落」：自动按段落拆卡，单手点选 1~N 段一键引用。
 */
@Composable
fun QuotePickerSheet(
    rawText: String,
    onConfirmQuote: (String) -> Unit,
    onCopied: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val clipboard = LocalClipboardManager.current
    val cleanText = remember(rawText) { rawText.trim() }
    val paragraphs = remember(cleanText) {
        cleanText.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { cleanText.lines().map { it.trim() }.filter { it.isNotEmpty() } }
    }
    var freeSelectMode by remember(rawText) { mutableStateOf(true) }
    var tfv by remember(rawText) { mutableStateOf(TextFieldValue(cleanText, TextRange.Zero)) }
    val pickedIndices = remember(rawText) { mutableStateListOf<Int>() }

    val selectedFreeText = remember(tfv.selection, cleanText) {
        val start = minOf(tfv.selection.start, tfv.selection.end).coerceIn(0, cleanText.length)
        val end = maxOf(tfv.selection.start, tfv.selection.end).coerceIn(0, cleanText.length)
        if (end > start) cleanText.substring(start, end).trim() else ""
    }

    fun formatAsQuote(snippet: String): String =
        snippet.trim().lines().joinToString("\n") { "> $it" } + "\n\n"

    Sheet(
        onDismiss,
        title = "选一段引用",
        subtitle = if (freeSelectMode) "长按文字，拖动手柄选" else "点一下就选中这一段",
        scroll = false,
        footer = {
            if (freeSelectMode) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftButton(
                        if (selectedFreeText.isNotEmpty()) "复制选中" else "复制全文",
                        {
                            clipboard.setText(AnnotatedString(selectedFreeText.ifEmpty { cleanText }))
                            onCopied(if (selectedFreeText.isNotEmpty()) "已复制选中内容" else "已复制全文")
                            onDismiss()
                        },
                        Modifier.weight(1f),
                    )
                    SoftButton(
                        if (selectedFreeText.isNotEmpty()) "引用 ${selectedFreeText.length} 个字" else "引用开头三行",
                        {
                            onConfirmQuote(formatAsQuote(selectedFreeText.ifEmpty { cleanText.lines().take(3).joinToString("\n") }))
                            onDismiss()
                        },
                        Modifier.weight(1f),
                        tone = Tone.Primary,
                    )
                }
            } else {
                SoftButton(
                    if (pickedIndices.isNotEmpty()) "引用这 ${pickedIndices.size} 段" else "先点选段落",
                    {
                        onConfirmQuote(formatAsQuote(pickedIndices.sorted().mapNotNull { paragraphs.getOrNull(it) }.joinToString("\n\n")))
                        onDismiss()
                    },
                    Modifier.fillMaxWidth(),
                    tone = Tone.Primary,
                    enabled = pickedIndices.isNotEmpty(),
                )
            }
        },
    ) {
        SegmentedBar(
            listOf(true, false),
            freeSelectMode,
            { if (it) "按文字选" else "按段落选" },
            { freeSelectMode = it },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
        )
        if (freeSelectMode) {
            Box(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 140.dp).padding(horizontal = 16.dp).clip(Radius.medium).background(p.cardHigh).verticalScroll(rememberScrollState()).padding(16.dp)) {
                BasicTextField(
                    value = tfv,
                    onValueChange = { next -> tfv = tfv.copy(selection = next.selection) }, // 保持只读，仅更新选中区间
                    readOnly = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = p.text),
                    cursorBrush = SolidColor(p.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(paragraphs) { idx, para ->
                    val checked = idx in pickedIndices
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(Radius.medium)
                            .background(if (checked) p.tint else p.cardHigh)
                            .border(1.5.dp, if (checked) p.accent else Color.Transparent, Radius.medium)
                            .clickable { haptics?.tick(); if (checked) pickedIndices.remove(idx) else pickedIndices.add(idx) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Text(para, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f))
                        if (checked) Icon(Icons.check, "已选", tint = p.accent, modifier = Modifier.padding(start = 10.dp).size(18.dp))
                    }
                }
            }
        }
    }
}
