package com.bslab.dshmuscle.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    val glass = LocalGlassStyle.current
    val haptics = LocalHaptics.current
    val ready = state.isReadyToSubmit(groups)
    val canFill = state.hasAnySelection(groups) && !state.submitting && !state.submitted
    val doneCount = state.completedGroupCount(groups)

    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(p.card.copy(alpha = if (glass.active) glass.cardAlpha else 1f))
            .border(
                width = 1.dp,
                color = if (ready) p.accent.copy(alpha = 0.55f) else p.stroke,
                shape = RoundedCornerShape(16.dp),
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        groups.forEachIndexed { idx, group ->
            if (idx > 0) {
                HorizontalDivider(color = p.stroke.copy(alpha = 0.65f))
            }
            ChoiceGroupSection(
                index = idx,
                showModeBadge = groups.size > 1 || group.selectionMode == ChoiceSelectionMode.MULTI,
                showGroupPrefix = groups.size > 1 || group.title.isNotBlank(),
                group = group,
                selectedMarkers = state.selectedMarkers(group.id),
                remoteFocusedMarker = if (remoteFocusedGroupId == group.id) remoteFocusedMarker else null,
                interactive = !state.submitting && !state.submitted,
                onToggleOption = { marker ->
                    haptics?.tick()
                    onToggle(group, marker)
                },
                onQuoteSelection = onQuoteSelection,
                onQuoteFullReply = onQuoteFullReply,
                onCopied = onCopied,
            )
        }

        state.lastError?.takeIf { it.isNotBlank() }?.let { err ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.danger.copy(alpha = 0.12f))
                    .border(1.dp, p.danger.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.warning, null, tint = p.danger, modifier = Modifier.size(15.dp))
                Text(err, style = MaterialTheme.typography.labelMedium, color = p.danger, modifier = Modifier.weight(1f))
            }
        }

        if (groups.size > 1 && !state.submitted) {
            Text(
                if (doneCount == groups.size) "已选齐 $doneCount/${groups.size} 题，可确认提交" else "已选 $doneCount/${groups.size} 题（选齐后可确认提交）",
                style = MaterialTheme.typography.labelMedium,
                color = if (doneCount == groups.size) p.mint else p.muted,
            )
        }

        if (state.submitted) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.mint.copy(alpha = 0.12f))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.check, null, tint = p.mint, modifier = Modifier.size(15.dp))
                Text("已提交选择", style = MaterialTheme.typography.labelMedium, color = p.mint)
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        haptics?.tick()
                        onFillComposer()
                    },
                    enabled = canFill,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = p.accent),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.weight(1f).height(40.dp),
                ) {
                    Text("填入输入框", maxLines = 1)
                }
                Button(
                    onClick = {
                        haptics?.confirm()
                        onSubmit()
                    },
                    enabled = ready && online,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.weight(1f).height(40.dp),
                ) {
                    if (state.submitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            color = p.ink,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("提交中…", maxLines = 1)
                    } else {
                        Text(if (online) "确认提交" else "已断开", maxLines = 1)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChoiceGroupSection(
    index: Int,
    showModeBadge: Boolean,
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
    val heading = group.title.ifBlank { "第 ${index + 1} 题" }
    val isMulti = group.selectionMode == ChoiceSelectionMode.MULTI
    val hasSelection = selectedMarkers.isNotEmpty()
    var groupMenuExpanded by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                        onLongClick = {
                            haptics?.click()
                            groupMenuExpanded = true
                        },
                    ),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        heading,
                        style = MaterialTheme.typography.titleMedium,
                        color = p.text,
                        modifier = Modifier.weight(1f),
                    )
                    if (showModeBadge) {
                        Text(
                            if (isMulti) "多选" else "单选",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isMulti) p.accent else p.muted,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (isMulti) p.accent.copy(alpha = 0.14f) else p.cardHigh)
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        when {
                            isMulti && hasSelection -> "已选 ${selectedMarkers.size} 项"
                            hasSelection -> "已选"
                            else -> "待选"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (hasSelection) p.mint else p.amber,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background((if (hasSelection) p.mint else p.amber).copy(alpha = 0.14f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }

                group.notes.forEach { note ->
                    Text(
                        note,
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.muted,
                    )
                }
            }

            DropdownMenu(
                expanded = groupMenuExpanded,
                onDismissRequest = { groupMenuExpanded = false },
                containerColor = p.cardHigh,
            ) {
                MenuRow(Icons.quote, "引用此题") {
                    groupMenuExpanded = false
                    val quote = formatQuestionGroupQuote(
                        groupTitle = heading,
                        notes = group.notes,
                        options = group.options.map { it.marker to displayOptionLabel(it) },
                    )
                    if (quote.isNotEmpty()) onQuoteSelection(quote)
                }
                if (onQuoteFullReply != null) {
                    MenuRow(Icons.quote, "选段引用全文") {
                        groupMenuExpanded = false
                        onQuoteFullReply()
                    }
                }
                MenuRow(Icons.copy, "复制此题") {
                    groupMenuExpanded = false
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
            ChoiceOptionRow(
                option = option,
                selected = option.marker in selectedMarkers,
                remoteFocused = remoteFocusedMarker != null && remoteFocusedMarker == option.marker,
                multi = isMulti,
                interactive = interactive,
                groupHeading = heading,
                showGroupPrefix = showGroupPrefix,
                onClick = { onToggleOption(option.marker) },
                onQuoteSelection = onQuoteSelection,
                onQuoteFullReply = onQuoteFullReply,
                onCopied = onCopied,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChoiceOptionRow(
    option: NumberedChoiceOption,
    selected: Boolean,
    remoteFocused: Boolean = false,
    multi: Boolean,
    interactive: Boolean,
    groupHeading: String,
    showGroupPrefix: Boolean,
    onClick: () -> Unit,
    onQuoteSelection: (String) -> Unit,
    onQuoteFullReply: (() -> Unit)?,
    onCopied: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val clipboard = LocalClipboardManager.current
    var optionMenuExpanded by remember { mutableStateOf(false) }
    val bgColor = when {
        remoteFocused -> p.accent.copy(alpha = 0.25f)
        selected -> p.accent.copy(alpha = 0.16f)
        else -> p.cardHigh
    }
    val borderColor = when {
        remoteFocused -> p.accent
        selected -> p.accent
        option.recommended -> p.accent.copy(alpha = 0.42f)
        else -> p.stroke
    }
    val borderWidth = when {
        remoteFocused -> 2.5.dp
        selected -> 1.5.dp
        else -> 1.dp
    }
    val displayLabel = displayOptionLabel(option)
    val showRecPill = option.recommended && !displayLabel.contains("推荐")

    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(bgColor)
                .border(borderWidth, borderColor, RoundedCornerShape(12.dp))
                .combinedClickable(
                    onClick = { if (interactive) onClick() },
                    onLongClick = {
                        haptics?.click()
                        optionMenuExpanded = true
                    },
                )
                .padding(horizontal = 11.dp, vertical = 9.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (multi) {
                Box(
                    Modifier
                        .padding(top = 1.dp)
                        .size(20.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) p.accent else p.card)
                        .border(
                            width = if (selected) 0.dp else 1.dp,
                            color = if (selected) p.accent else p.muted.copy(alpha = 0.55f),
                            shape = RoundedCornerShape(6.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Icon(Icons.check, contentDescription = "已选", tint = p.ink, modifier = Modifier.size(14.dp))
                    }
                }
            }
            Text(
                option.marker,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) p.ink else p.accent,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (selected) p.accent else p.accent.copy(alpha = 0.14f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
            Text(
                displayLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = p.text,
                modifier = Modifier.weight(1f),
            )
            if (showRecPill) {
                Text(
                    "推荐",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.accent,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(p.accent.copy(alpha = 0.14f))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
            if (selected && !multi) {
                Icon(
                    Icons.check,
                    contentDescription = "已选",
                    tint = p.accent,
                    modifier = Modifier.padding(top = 2.dp).size(17.dp),
                )
            }
        }

        DropdownMenu(
            expanded = optionMenuExpanded,
            onDismissRequest = { optionMenuExpanded = false },
            containerColor = p.cardHigh,
        ) {
            MenuRow(Icons.quote, "引用此项") {
                optionMenuExpanded = false
                val quote = formatChoiceItemQuote(
                    groupTitle = if (showGroupPrefix) groupHeading else "",
                    marker = option.marker,
                    label = displayLabel,
                )
                if (quote.isNotEmpty()) onQuoteSelection(quote)
            }
            if (onQuoteFullReply != null) {
                MenuRow(Icons.quote, "选段引用全文") {
                    optionMenuExpanded = false
                    onQuoteFullReply()
                }
            }
            MenuRow(Icons.copy, "复制此项") {
                optionMenuExpanded = false
                clipboard.setText(AnnotatedString("[${option.marker}] $displayLabel"))
                onCopied()
            }
        }
    }
}
