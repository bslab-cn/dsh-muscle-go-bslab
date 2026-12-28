package com.bslab.dshmuscle.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.ChoiceSelectionMode
import com.bslab.dshmuscle.data.NumberedChoiceGroup
import com.bslab.dshmuscle.data.NumberedChoiceOption
import com.bslab.dshmuscle.data.NumberedChoiceState
import com.bslab.dshmuscle.data.stripLeadingRecommendedTag

private fun displayOptionLabel(option: NumberedChoiceOption): String =
    if (option.recommended) stripLeadingRecommendedTag(option.label) else option.label

/** Several questions answered together: pick in each, then send once. */
@Composable
fun NumberedChoiceCard(
    groups: List<NumberedChoiceGroup>,
    state: NumberedChoiceState,
    online: Boolean = true,
    remoteFocusedGroupId: String? = null,
    remoteFocusedMarker: String? = null,
    onToggle: (NumberedChoiceGroup, String) -> Unit,
    onFillComposer: () -> Unit,
    onSubmit: () -> Unit,
    onQuoteSelection: (String) -> Unit = {},
    onQuoteFullReply: (() -> Unit)? = null,
    onCopied: () -> Unit = {},
) {
    if (groups.isEmpty()) return
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val ready = state.isReadyToSubmit(groups)
    val canFill = state.hasAnySelection(groups) && !state.submitting && !state.submitted
    val missing = groups.size - state.completedGroupCount(groups)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        groups.forEachIndexed { idx, group ->
            ChoiceGroupSection(
                heading = group.title.ifBlank { "第 ${idx + 1} 题" },
                showGroupPrefix = groups.size > 1 || group.title.isNotBlank(),
                group = group,
                selectedMarkers = state.selectedMarkers(group.id),
                remoteFocusedMarker = if (remoteFocusedGroupId == group.id) remoteFocusedMarker else null,
                interactive = !state.submitting && !state.submitted,
                onToggleOption = { marker -> onToggle(group, marker) },
                onQuoteSelection = onQuoteSelection,
                onQuoteFullReply = onQuoteFullReply,
                onCopied = onCopied,
            )
        }

        state.lastError?.takeIf { it.isNotBlank() }?.let { NoticeBar(it, tone = Tone.Danger, icon = Icons.warning) }

        if (state.submitted) {
            Row(Modifier.fillMaxWidth().heightIn(min = 38.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.check, null, tint = p.mint, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("已提交", style = MaterialTheme.typography.bodyMedium, color = p.mint)
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SoftButton("放进输入框再改", onFillComposer, Modifier.weight(1f), enabled = canFill, height = 48.dp)
                SoftButton(
                    when {
                        !online -> "电脑未连接"
                        missing > 0 && groups.size > 1 -> "还差 $missing 题"
                        else -> "提交"
                    },
                    { haptics?.confirm(); onSubmit() },
                    Modifier.weight(1f),
                    tone = Tone.Primary,
                    enabled = ready && online,
                    busy = state.submitting,
                    height = 48.dp,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChoiceGroupSection(
    heading: String,
    showGroupPrefix: Boolean,
    group: NumberedChoiceGroup,
    selectedMarkers: List<String>,
    remoteFocusedMarker: String? = null,
    interactive: Boolean,
    onToggleOption: (String) -> Unit,
    onQuoteSelection: (String) -> Unit,
    onQuoteFullReply: (() -> Unit)?,
    onCopied: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val clipboard = LocalClipboardManager.current
    val isMulti = group.selectionMode == ChoiceSelectionMode.MULTI
    var groupMenu by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                    onLongClick = { haptics?.click(); groupMenu = true },
                ),
            ) {
                Text(heading, style = MaterialTheme.typography.titleMedium, color = p.text)
                if (isMulti) Text("可以选多个", style = MaterialTheme.typography.bodySmall, color = p.muted)
                group.notes.forEach { note -> Text(note, style = MaterialTheme.typography.bodyMedium, color = p.text2) }
            }
            AppMenu(groupMenu, { groupMenu = false }) {
                MenuRow(Icons.quote, "引用此题") {
                    groupMenu = false
                    formatQuestionGroupQuote(
                        groupTitle = heading,
                        notes = group.notes,
                        options = group.options.map { it.marker to displayOptionLabel(it) },
                    ).takeIf { it.isNotEmpty() }?.let(onQuoteSelection)
                }
                if (onQuoteFullReply != null) MenuRow(Icons.quote, "选段引用全文") { groupMenu = false; onQuoteFullReply() }
                MenuRow(Icons.copy, "复制此题") {
                    groupMenu = false
                    val plain = buildList {
                        add(heading)
                        group.notes.forEach { n -> if (n.isNotBlank()) add(n.trim()) }
                        group.options.forEach { opt -> add("[${opt.marker}] ${displayOptionLabel(opt)}") }
                    }.joinToString("\n")
                    clipboard.setText(AnnotatedString(plain))
                    onCopied()
                }
            }
        }

        group.options.forEach { option ->
            val label = displayOptionLabel(option)
            ChoiceRow(
                marker = option.marker,
                label = label,
                recommended = option.recommended && !label.contains("推荐"),
                selected = option.marker in selectedMarkers,
                focused = remoteFocusedMarker != null && remoteFocusedMarker == option.marker,
                multi = isMulti,
                highlightRecommended = false,
                menu = { open, close ->
                    AppMenu(open, close) {
                        MenuRow(Icons.quote, "引用此项") {
                            close()
                            formatChoiceItemQuote(
                                groupTitle = if (showGroupPrefix) heading else "",
                                marker = option.marker,
                                label = label,
                            ).takeIf { it.isNotEmpty() }?.let(onQuoteSelection)
                        }
                        if (onQuoteFullReply != null) MenuRow(Icons.quote, "选段引用全文") { close(); onQuoteFullReply() }
                        MenuRow(Icons.copy, "复制此项") {
                            close()
                            clipboard.setText(AnnotatedString("[${option.marker}] $label"))
                            onCopied()
                        }
                    }
                },
            ) { if (interactive) onToggleOption(option.marker) }
        }
        Spacer(Modifier.height(0.dp))
    }
}
