@file:OptIn(ExperimentalMaterial3Api::class)

package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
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
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("选内容引用给 AI", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = p.text)
                    Text(
                        if (freeSelectMode) "长按下方文字拖动选词，精准引用任意片段" else "轻点勾选任意段落，单手快速引用",
                        style = MaterialTheme.typography.labelSmall,
                        color = p.muted,
                    )
                }
                Row(
                    Modifier
                        .clip(CircleShape)
                        .background(p.cardHigh)
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    listOf(true to "自由划选", false to "点选段落").forEach { (isFree, label) ->
                        val active = freeSelectMode == isFree
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) p.ink else p.muted,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) p.accent else androidx.compose.ui.graphics.Color.Transparent)
                                .clickable { haptics?.tick(); freeSelectMode = isFree }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }

            if (freeSelectMode) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 140.dp, max = 380.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.cardHigh)
                        .border(0.75.dp, p.stroke, RoundedCornerShape(12.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                ) {
                    BasicTextField(
                        value = tfv,
                        onValueChange = { next ->
                            // 保持只读，仅更新选中区间
                            tfv = tfv.copy(selection = next.selection)
                        },
                        readOnly = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = p.text),
                        cursorBrush = SolidColor(p.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            val target = selectedFreeText.ifEmpty { cleanText }
                            clipboard.setText(AnnotatedString(target))
                            onCopied(if (selectedFreeText.isNotEmpty()) "已复制选中内容" else "已复制全文")
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(if (selectedFreeText.isNotEmpty()) "复制选中" else "复制全文", color = p.text)
                    }
                    Button(
                        onClick = {
                            haptics?.confirm()
                            val snippet = selectedFreeText.ifEmpty {
                                cleanText.lines().take(3).joinToString("\n")
                            }
                            onConfirmQuote(formatAsQuote(snippet))
                            onDismiss()
                        },
                        modifier = Modifier.weight(1.4f),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
                    ) {
                        Text(
                            if (selectedFreeText.isNotEmpty()) "引用选中（${selectedFreeText.length}字）" else "引用前 3 行",
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(paragraphs) { idx, para ->
                        val checked = idx in pickedIndices
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (checked) p.accent.copy(alpha = 0.14f) else p.cardHigh)
                                .border(
                                    width = if (checked) 1.dp else 0.75.dp,
                                    color = if (checked) p.accent else p.stroke,
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .clickable {
                                    haptics?.tick()
                                    if (checked) pickedIndices.remove(idx) else pickedIndices.add(idx)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                if (checked) "✓" else "${idx + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (checked) p.ink else p.muted,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (checked) p.accent else p.stroke.copy(alpha = 0.5f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                            Text(
                                para,
                                style = MaterialTheme.typography.bodyMedium,
                                color = p.text,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                Button(
                    onClick = {
                        haptics?.confirm()
                        val chosen = pickedIndices.sorted().mapNotNull { paragraphs.getOrNull(it) }
                        val snippet = if (chosen.isNotEmpty()) chosen.joinToString("\n\n") else cleanText.lines().take(3).joinToString("\n")
                        onConfirmQuote(formatAsQuote(snippet))
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
                ) {
                    Text(
                        if (pickedIndices.isNotEmpty()) "引用已选 ${pickedIndices.size} 段" else "请点选段落（默认引前 3 行）",
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}
