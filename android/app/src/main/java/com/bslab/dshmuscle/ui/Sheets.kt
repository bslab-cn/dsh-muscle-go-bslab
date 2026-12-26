@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.bslab.dshmuscle.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.ModelCatalog
import com.bslab.dshmuscle.data.ModelChoice
import com.bslab.dshmuscle.data.PermissionPreset
import com.bslab.dshmuscle.data.Preset
import com.bslab.dshmuscle.data.HostRequest

@Composable
internal fun Sheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = LocalWindowLayout.current.sheetMaxWidthDp?.dp ?: BottomSheetDefaults.SheetMaxWidth,
        containerColor = p.card,
        contentColor = p.text,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) { content() }
    }
}

@Composable
internal fun SheetTitle(title: String, subtitle: String? = null) {
    val p = LocalPalette.current
    Column(Modifier.padding(horizontal = 18.dp, vertical = 2.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = p.text)
        if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.labelMedium, color = p.muted)
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
internal fun OptionRow(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val interactionSource = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.dp)
            .liquidPress(interactionSource)
            .clip(shape)
            .background(if (selected) p.accent.copy(alpha = 0.14f) else p.cardHigh.copy(alpha = 0.45f))
            .border(1.dp, if (selected) p.accent.copy(alpha = 0.65f) else p.stroke, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
            ) { haptics?.tick(); onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = if (selected) p.accent else p.text)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1)
        }
        if (selected) Icon(Icons.check, null, tint = p.accent)
    }
}

/** Provider-tabbed model picker with segmented reasoning effort bar. */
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

    Sheet(onDismiss) {
        SheetTitle("模型")
        if (groups.isEmpty()) {
            EmptyHint("无可用模型", "")
            return@Sheet
        }

        // Provider tabs
        if (groups.size > 1) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                groups.forEach { g ->
                    val active = g.id == selectedGroupId
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) p.accent.copy(alpha = 0.18f) else p.cardHigh)
                            .border(1.dp, if (active) p.accent else p.stroke, RoundedCornerShape(10.dp))
                            .clickable { selectedGroupId = g.id }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(g.name, style = MaterialTheme.typography.labelMedium, color = if (active) p.accent else p.muted)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        val activeModels = groups.firstOrNull { it.id == selectedGroupId }?.models ?: groups.first().models
        LazyColumn(Modifier.heightIn(max = 320.dp)) {
            items(activeModels, key = { it.provider + "/" + it.id }) { m ->
                OptionRow(m.name, m.description, model?.id == m.id && model?.provider == m.provider) {
                    model = m
                    effort = if (m.efforts.any { it.id == effort }) effort else m.defaultEffort ?: m.efforts.firstOrNull()?.id
                }
            }
        }

        model?.takeIf { it.efforts.isNotEmpty() }?.let { m ->
            Spacer(Modifier.height(10.dp))
            Text("思考强度", style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.padding(horizontal = 18.dp))
            Spacer(Modifier.height(6.dp))
            SegmentedBar(
                items = m.efforts,
                selected = m.efforts.firstOrNull { it.id == effort } ?: m.efforts.first(),
                label = { effortLabel(it.id, it.name) },
                onSelect = { effort = it.id },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        PrimaryButton("应用", enabled = model != null) {
            model?.let { onPick(ModelChoice(it.provider, it.id, effort.takeIf { _ -> it.efforts.isNotEmpty() })) }
            onDismiss()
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
    Sheet(onDismiss) {
        SheetTitle("权限、Plan 与沙箱模式")
        // Plan mode quick switch
        OptionRow(
            title = if (planMode) "Plan 先规划模式：已开启" else "Plan 先规划模式：已关闭",
            subtitle = "开启后 AI 先出方案再动手改文件（/plan）",
            selected = planMode,
        ) {
            onTogglePlan()
            onDismiss()
        }
        HorizontalDivider(color = p.stroke, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
        val effectiveCurrent = sandboxMode?.takeIf { it.isNotBlank() } ?: current
        Text(
            "权限与沙箱级别",
            style = MaterialTheme.typography.labelMedium,
            color = p.muted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        if (presets.isNotEmpty()) {
            presets.forEach { preset ->
                val (label, desc) = com.bslab.dshmuscle.data.TextLocalization.localizePermissionPreset(
                    preset.value, preset.name, preset.description,
                )
                OptionRow(label, desc, preset.value == effectiveCurrent) {
                    onPick(preset)
                    onDismiss()
                }
            }
        } else {
            listOf(
                Triple("read-only", "只读沙箱", "仅允许查看文件，禁止写入或改动"),
                Triple("workspace-write", "工作区可写", "仅允许修改当前工作区内的文件"),
                Triple("danger-full-access", "完全访问", "解除沙箱限制，可访问本机任意路径"),
            ).forEach { (value, name, desc) ->
                OptionRow(name, desc, effectiveCurrent == value) {
                    onPickSandbox(value)
                    onDismiss()
                }
            }
        }
    }
}

@Composable
fun PresetSheet(presets: List<Preset>, onPick: (String?) -> Unit, onDismiss: () -> Unit) {
    Sheet(onDismiss) {
        SheetTitle("新建会话", "选择智能体预设")
        if (presets.isEmpty()) {
            OptionRow("默认", "使用电脑端默认预设", true) { onPick(null); onDismiss() }
        }
        LazyColumn(Modifier.heightIn(max = 480.dp)) {
            items(presets, key = { it.id }) { preset ->
                OptionRow(presetDisplayName(preset), presetDisplayDesc(preset), preset.isDefault) {
                    onPick(preset.id)
                    onDismiss()
                }
            }
        }
    }
}

/** Answers an `ask_user_question` request: options per question plus free text. */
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
    Sheet(onDismiss) {
        SheetTitle("电脑在问你", "回答后电脑会继续工作")
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            req.questions.forEach { q ->
                q.header?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = p.accent) }
                Text(q.question, style = MaterialTheme.typography.titleMedium, color = p.text)
                q.detail?.let {
                    Spacer(Modifier.height(6.dp))
                    Markdown(it, p.muted)
                }
                Spacer(Modifier.height(10.dp))
                q.options.forEach { o ->
                    val sel = picked[q.id].orEmpty().contains(o.label)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (sel) p.accent.copy(alpha = 0.14f) else p.cardHigh)
                            .border(1.dp, if (sel) p.accent else p.stroke, RoundedCornerShape(14.dp))
                            .clickable {
                                val cur = picked[q.id].orEmpty()
                                picked[q.id] = when {
                                    q.multi && sel -> cur - o.label
                                    q.multi -> cur + o.label
                                    else -> listOf(o.label)
                                }
                            }
                            .padding(14.dp),
                    ) {
                        Text(o.label, style = MaterialTheme.typography.titleMedium, color = if (sel) p.accent else p.text)
                        o.description?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = p.muted) }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Field(custom[q.id].orEmpty(), { custom[q.id] = it }, "其他回答（可选）", Modifier.fillMaxWidth(), KeyboardType.Text)
                Spacer(Modifier.height(18.dp))
            }
        }
        val ready = req.questions.all { q -> picked[q.id].orEmpty().isNotEmpty() || !custom[q.id].isNullOrBlank() }
        PrimaryButton("提交回答", enabled = ready) {
            onSubmit(req.questions.map { q -> Triple(q.id, picked[q.id].orEmpty(), custom[q.id]?.takeIf { it.isNotBlank() }) })
            onDismiss()
        }
        TextButton(onClick = { onDecline(); onDismiss() }, modifier = Modifier.fillMaxWidth()) { Text("不回答", color = p.muted) }
    }
}

@Composable
fun PrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val interactionSource = remember { MutableInteractionSource() }
    Button(
        onClick = { haptics?.click(); onClick() },
        enabled = enabled,
        interactionSource = interactionSource,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink, disabledContainerColor = p.cardHigh, disabledContentColor = p.muted),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .height(52.dp)
            .liquidPress(interactionSource),
    ) { Text(text, fontWeight = FontWeight.SemiBold) }
}

@Composable
fun RenameDialog(
    initial: String,
    onConfirm: (String) -> Unit,
    heading: String = "重命名会话",
    label: String = "标题",
    action: String = "保存",
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.card,
        title = { Text(heading, color = p.text) },
        text = { Field(text, { text = it }, label, Modifier.fillMaxWidth(), KeyboardType.Text) },
        confirmButton = {
            TextButton(onClick = { onConfirm(text); onDismiss() }, enabled = text.isNotBlank()) { Text(action, color = p.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = p.muted) } },
    )
}

@Composable
fun ConfirmDialog(title: String, body: String, action: String, danger: Boolean = false, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.card,
        title = { Text(title, color = p.text) },
        text = { Text(body, color = p.muted) },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text(action, color = if (danger) p.danger else p.accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = p.muted) } },
    )
}
