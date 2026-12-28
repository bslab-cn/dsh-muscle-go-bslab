package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.DrivingBriefEngine
import com.bslab.dshmuscle.data.Effort
import com.bslab.dshmuscle.data.HostRequest
import com.bslab.dshmuscle.data.ModelCatalog
import com.bslab.dshmuscle.data.ModelChoice
import com.bslab.dshmuscle.data.PermissionPreset
import com.bslab.dshmuscle.data.Preset
import com.bslab.dshmuscle.data.ProviderGroup
import com.bslab.dshmuscle.data.TextLocalization

/** One line of a pick list: the current choice is tinted and ticked, the others are plain. */
@Composable
internal fun PickRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    subtitleColor: Color = LocalPalette.current.text2,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(
        modifier
            .fillMaxWidth()
            .clip(Radius.medium)
            .background(if (selected) p.tint else Color.Transparent)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton) { haptics?.tick(); onClick() }
            .alpha(if (enabled) 1f else 0.5f)
            .heightIn(min = 52.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (selected) p.accent else p.text2, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontSize = 16.fsp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) p.accent else p.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subtitleColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (selected) {
            Spacer(Modifier.width(10.dp))
            Icon(Icons.check, null, tint = p.accent, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun GroupTitle(text: String, modifier: Modifier = Modifier) {
    SectionLabel(text, modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp))
}

@Composable
private fun ProviderPicker(groups: List<ProviderGroup>, group: ProviderGroup, onSelect: (String) -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clip(Radius.small)
                .clickable(role = Role.Button, onClickLabel = "切换通道") { haptics?.tick(); expanded = true }
                .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(group.name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = p.text)
            Icon(Icons.expand, null, tint = p.text2, modifier = Modifier.size(20.dp))
        }
        AppMenu(expanded, { expanded = false }) {
            groups.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.name, color = if (option == group) p.accent else p.text) },
                    onClick = { onSelect(option.id); expanded = false },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EffortOptions(items: List<Effort>, selected: String?, onSelect: (String) -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val active = items.firstOrNull { it.id == selected } ?: items.first()
    Text("思考强度", style = MaterialTheme.typography.bodyMedium, color = p.text2)
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 6.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEach { item ->
            val checked = item == active
            Box(
                Modifier
                    .clip(Radius.small)
                    .background(if (checked) p.accent else p.cardHigh)
                    .selectable(selected = checked, role = Role.RadioButton) { haptics?.tick(); onSelect(item.id) }
                    .widthIn(min = 64.dp)
                    .heightIn(min = 42.dp)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    effortLabel(item.id, item.name),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (checked) p.onAccent else p.text,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** Keep the apply button reachable even when the model has many effort levels. */
@Composable
fun ModelSheet(catalog: ModelCatalog?, current: ModelChoice?, onPick: (ModelChoice) -> Unit, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val groups = catalog?.groups.orEmpty()
    val initialModel = remember(catalog, current) { catalog?.find(current) }
    var selectedGroupId by remember(groups, initialModel) {
        mutableStateOf(initialModel?.provider ?: groups.firstOrNull()?.id.orEmpty())
    }
    var model by remember { mutableStateOf(initialModel) }
    var effort by remember { mutableStateOf(current?.effort) }
    val layout = LocalWindowLayout.current
    val group = groups.firstOrNull { it.id == selectedGroupId } ?: groups.firstOrNull()
    val selected = group?.models?.firstOrNull { it.provider == model?.provider && it.id == model?.id }
    val levels = selected?.efforts.orEmpty()

    Sheet(
        onDismiss,
        title = "选择模型",
        scroll = false,
        footer = if (groups.isEmpty()) null else {
            {
                if (levels.isNotEmpty() && !layout.isCompactHeight) {
                    // Reserve space for the model list and apply button at large font scales.
                    Column(
                        Modifier.padding(bottom = 12.dp)
                            .heightIn(max = (layout.heightDp * 0.28f).dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        EffortOptions(levels, effort) { effort = it }
                    }
                }
                SoftButton(
                    "用这个模型",
                    {
                        selected?.let { onPick(ModelChoice(it.provider, it.id, effort.takeIf { levels.isNotEmpty() })) }
                        onDismiss()
                    },
                    Modifier.fillMaxWidth(),
                    tone = Tone.Primary,
                    enabled = selected != null,
                )
            }
        },
    ) {
        if (group == null) {
            Text("还没有读到可用模型，连上电脑后再试。", style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp))
            return@Sheet
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 420.dp).padding(horizontal = 8.dp)) {
            if (groups.size > 1) {
                item {
                    ProviderPicker(groups, group) { selectedGroupId = it }
                }
            }
            items(group.models, key = { it.provider + "/" + it.id }) { m ->
                PickRow(m.name, m.description, selected == m) {
                    model = m
                    effort = if (m.efforts.any { it.id == effort }) effort else m.defaultEffort ?: m.efforts.firstOrNull()?.id
                }
            }
            if (levels.isNotEmpty() && layout.isCompactHeight) {
                item {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        EffortOptions(levels, effort) { effort = it }
                    }
                }
            }
        }
    }
}

fun effortLabel(id: String, fallback: String = id) = when (id.lowercase()) {
    "off", "none" -> "关闭"
    "minimal" -> "极低"
    "low" -> "低"
    "medium" -> "中"
    "high" -> "高"
    "xhigh" -> "超高"
    "max" -> "最大"
    else -> fallback
}

fun compactModelName(raw: String): String {
    val trimmed = raw.trim()
    val orch = Regex("^Orchestrator\\s*\\(([^)]+)\\)$", RegexOption.IGNORE_CASE).matchEntire(trimmed)
    if (orch != null) return "编排·${orch.groupValues[1].trim()}"
    val stripped = trimmed
        .removePrefix("Gemini ")
        .removePrefix("Claude ")
        .removePrefix("OpenAI ")
        .removePrefix("DeepSeek ")
        .trim()
    return stripped.ifBlank { trimmed }
}

fun modelLabel(catalog: ModelCatalog?, choice: ModelChoice?): String {
    if (choice == null) return "选择模型"
    val fullName = catalog?.find(choice)?.name ?: choice.model
    val name = compactModelName(fullName)
    return choice.effort?.let { "$name · ${effortLabel(it)}" } ?: name
}

@Composable
fun PermissionSheet(
    presets: List<PermissionPreset>,
    current: String?,
    planMode: Boolean = false,
    sandboxMode: String? = null,
    onTogglePlan: () -> Unit = {},
    onPickSandbox: (String) -> Unit = {},
    onPick: (PermissionPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val effectiveCurrent = sandboxMode?.takeIf { it.isNotBlank() } ?: current
    Sheet(onDismiss, title = "电脑能做到哪一步") {
        Column(Modifier.padding(horizontal = 8.dp)) {
            if (presets.isNotEmpty()) {
                presets.forEach { preset ->
                    val (label, desc) = TextLocalization.localizePermissionPreset(preset.value, preset.name, preset.description)
                    PickRow(label, desc, preset.value == effectiveCurrent) {
                        onPick(preset)
                        onDismiss()
                    }
                }
            } else {
                listOf(
                    Triple("read-only", "只读", "只能看文件，不能改"),
                    Triple("workspace-write", "工作区", "只能改当前项目里的文件"),
                    Triple("danger-full-access", "完全访问", "可以读写电脑上任何位置"),
                ).forEach { (value, name, desc) ->
                    PickRow(name, desc, effectiveCurrent == value) {
                        onPickSandbox(value)
                        onDismiss()
                    }
                }
            }
        }
        RowGroup(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp), color = p.cardHigh) {
            row {
                ToggleRow("先规划再动手", planMode, { onTogglePlan(); onDismiss() }, subtitle = "先给出方案，你同意后才改文件")
            }
        }
    }
}

@Composable
fun PresetSheet(presets: List<Preset>, onPick: (String?) -> Unit, onDismiss: () -> Unit) {
    Sheet(onDismiss, title = "用哪种智能体", scroll = false) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).padding(horizontal = 8.dp)) {
            if (presets.isEmpty()) {
                item { PickRow("默认", "使用电脑端的默认设置", true) { onPick(null); onDismiss() } }
            }
            items(presets, key = { it.id }) { preset ->
                PickRow(presetDisplayName(preset), presetDisplayDesc(preset), preset.isDefault) {
                    onPick(preset.id)
                    onDismiss()
                }
            }
        }
    }
}

/** Full answer form for `ask_user_question`: choices plus free text for every question. */
@Composable
fun QuestionSheet(
    req: HostRequest.Ask,
    onSubmit: (List<Triple<String, List<String>, String?>>) -> Unit,
    onDecline: () -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val picked = remember { mutableStateMapOf<String, List<String>>() }
    val custom = remember { mutableStateMapOf<String, String>() }
    val ready = req.questions.all { q -> picked[q.id].orEmpty().isNotEmpty() || !custom[q.id].isNullOrBlank() }
    Sheet(
        onDismiss,
        title = "电脑在问你",
        subtitle = "可以选，也可以自己写",
        footer = {
            SoftButton(
                "提交回答",
                {
                    onSubmit(req.questions.map { q -> Triple(q.id, picked[q.id].orEmpty(), custom[q.id]?.takeIf { it.isNotBlank() }) })
                    onDismiss()
                },
                Modifier.fillMaxWidth(),
                tone = Tone.Primary,
                enabled = ready,
            )
            TextAction("跳过，不回答", { onDecline(); onDismiss() }, Modifier.fillMaxWidth().padding(top = 4.dp), color = p.text2)
        },
    ) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            req.questions.forEachIndexed { index, q ->
                if (index > 0) Spacer(Modifier.height(10.dp))
                q.header?.takeIf { it.isNotBlank() }?.let { SectionLabel(it) }
                Text(q.question, style = MaterialTheme.typography.titleMedium, color = p.text)
                q.detail?.takeIf { it.isNotBlank() }?.let { Markdown(it, p.text2, compact = true) }
                q.options.forEachIndexed { i, o ->
                    val sel = picked[q.id].orEmpty().contains(o.label)
                    ChoiceRow(
                        marker = "${i + 1}",
                        label = questionOptionLabel(o.label),
                        description = o.description,
                        recommended = DrivingBriefEngine.isQuestionOptionRecommended(o),
                        selected = sel,
                        multi = q.multi,
                        highlightRecommended = false,
                        color = p.cardHigh,
                    ) {
                        val cur = picked[q.id].orEmpty()
                        picked[q.id] = when {
                            q.multi && sel -> cur - o.label
                            q.multi -> cur + o.label
                            sel -> emptyList()
                            else -> listOf(o.label)
                        }
                    }
                }
                Field(custom[q.id].orEmpty(), { custom[q.id] = it }, "自己写（可不填）", Modifier.fillMaxWidth(), KeyboardType.Text)
            }
        }
    }
}

@Composable
fun RenameDialog(
    initial: String,
    onConfirm: (String) -> Unit,
    heading: String = "重命名",
    label: String = "名称",
    action: String = "保存",
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.card,
        shape = Radius.large,
        title = { Text(heading, style = MaterialTheme.typography.titleLarge, color = p.text) },
        text = { Field(text, { text = it }, label, Modifier.fillMaxWidth(), KeyboardType.Text) },
        confirmButton = {
            TextButton(onClick = { onConfirm(text); onDismiss() }, enabled = text.isNotBlank()) {
                Text(action, style = MaterialTheme.typography.labelLarge, color = if (text.isNotBlank()) p.accent else p.muted)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", style = MaterialTheme.typography.labelLarge, color = p.text2) } },
    )
}

@Composable
fun ConfirmDialog(title: String, body: String, action: String, danger: Boolean = false, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.card,
        shape = Radius.large,
        title = { Text(title, style = MaterialTheme.typography.titleLarge, color = p.text) },
        text = { Text(body, style = MaterialTheme.typography.bodyMedium, color = p.text2) },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() }) {
                Text(action, style = MaterialTheme.typography.labelLarge, color = if (danger) p.danger else p.accent)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", style = MaterialTheme.typography.labelLarge, color = p.text2) } },
    )
}
