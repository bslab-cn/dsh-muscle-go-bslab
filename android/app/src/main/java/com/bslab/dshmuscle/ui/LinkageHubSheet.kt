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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.BgJob
import com.bslab.dshmuscle.data.GoalInfo
import com.bslab.dshmuscle.data.McpServerItem
import com.bslab.dshmuscle.data.ScheduleItem
import com.bslab.dshmuscle.data.ScheduleRunRecord

private enum class HubTab(val label: String) {
    Schedules("定时任务"),
    Jobs("后台作业"),
    Mcp("MCP"),
}

/**
 * DSH desktop linkage hub: live control over schedules, background jobs, and MCP servers.
 */
@Composable
fun LinkageHubSheet(
    state: UiState,
    vm: AppViewModel,
    onCreateGoal: ((objective: String, maxRounds: Int?) -> Unit)? = null,
    onEditGoal: ((goalId: String, revision: Int, objective: String, maxRounds: Int?) -> Unit)? = null,
    onEditSchedule: ((id: String, title: String, enabled: Boolean) -> Unit)? = null,
    onDeleteSchedule: ((id: String) -> Unit)? = null,
    onLoadScheduleHistory: (suspend (id: String) -> List<ScheduleRunRecord>)? = null,
) {
    val p = LocalPalette.current
    var tab by remember { mutableStateOf(HubTab.Schedules) }
    val jobs = state.chat?.jobs.orEmpty()
    val goal = state.chat?.goal

    var showCreateGoal by remember { mutableStateOf(false) }
    var editingGoal by remember { mutableStateOf<GoalInfo?>(null) }
    var editingSchedule by remember { mutableStateOf<ScheduleItem?>(null) }
    var deletingSchedule by remember { mutableStateOf<ScheduleItem?>(null) }
    var historySchedule by remember { mutableStateOf<ScheduleItem?>(null) }

    ModalBottomSheet(
        onDismissRequest = vm::closeLinkageHub,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = LocalWindowLayout.current.sheetMaxWidthDp?.dp ?: BottomSheetDefaults.SheetMaxWidth,
        containerColor = p.card,
        contentColor = p.text,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.78f)
                .navigationBarsPadding(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.bolt, null, tint = p.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("电脑联动", style = MaterialTheme.typography.titleMedium, color = p.text, modifier = Modifier.weight(1f))
                if (state.hostCapabilities.hasHostOps) {
                    ActionPill("电脑维护", p.accent) {
                        vm.closeLinkageHub()
                        vm.openHostOps()
                    }
                    Spacer(Modifier.width(4.dp))
                }
                if (state.chat != null && onCreateGoal != null) {
                    ActionPill("+ 新建目标", p.mint) { showCreateGoal = true }
                    Spacer(Modifier.width(4.dp))
                }
                IconButton(onClick = { vm.refreshLinkage() }) {
                    Icon(Icons.refresh, "刷新", tint = p.muted, modifier = Modifier.size(18.dp))
                }
            }

            if (goal != null) {
                GoalStrip(
                    goal = goal,
                    onAction = vm::goalAction,
                    onEdit = if (onEditGoal != null) { { editingGoal = goal } } else null,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                )
            }

            SegmentedBar(
                items = HubTab.entries,
                selected = tab,
                label = {
                    when (it) {
                        HubTab.Schedules -> "${it.label} (${state.schedules.size})"
                        HubTab.Jobs -> "${it.label} (${jobs.size})"
                        HubTab.Mcp -> "${it.label} (${state.mcpServers.size})"
                    }
                },
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            )

            if (state.linkageBusy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = p.card)
            else HorizontalDivider(color = p.stroke)

            LazyColumn(
                Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (tab) {
                    HubTab.Schedules -> {
                        if (state.schedules.isEmpty()) {
                            item { EmptyHint("暂无定时任务", "", Modifier.fillMaxWidth()) }
                        } else {
                            items(state.schedules, key = { it.id }) { s ->
                                ScheduleRow(
                                    item = s,
                                    onRun = { vm.runScheduleNow(s.id) },
                                    onEdit = if (onEditSchedule != null) { { editingSchedule = s } } else null,
                                    onHistory = if (onLoadScheduleHistory != null) { { historySchedule = s } } else null,
                                    onDelete = if (onDeleteSchedule != null) { { deletingSchedule = s } } else null,
                                )
                            }
                        }
                    }
                    HubTab.Jobs -> {
                        if (state.chat == null) {
                            item { EmptyHint("先打开一个会话", "", Modifier.fillMaxWidth()) }
                        } else if (jobs.isEmpty()) {
                            item { EmptyHint("暂无后台作业", "", Modifier.fillMaxWidth()) }
                        } else {
                            items(jobs, key = { it.jobId }) { j ->
                                JobRow(j) { vm.killBgJob(j.jobId) }
                            }
                        }
                    }
                    HubTab.Mcp -> {
                        if (state.mcpServers.isEmpty()) {
                            item { EmptyHint("暂无 MCP 服务", "", Modifier.fillMaxWidth()) }
                        } else {
                            items(state.mcpServers, key = { it.name }) { m ->
                                McpRow(m) { vm.restartMcp(m.name) }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateGoal && onCreateGoal != null) {
        GoalEditDialog(
            title = "新建目标",
            initialObjective = "",
            initialMaxRounds = "",
            onDismiss = { showCreateGoal = false },
            onConfirm = { objective, maxRounds ->
                showCreateGoal = false
                onCreateGoal(objective, maxRounds)
            },
        )
    }

    editingGoal?.let { g ->
        if (onEditGoal != null) {
            GoalEditDialog(
                title = "编辑目标",
                initialObjective = g.objective,
                initialMaxRounds = if (g.maxRounds > 0) g.maxRounds.toString() else "",
                onDismiss = { editingGoal = null },
                onConfirm = { objective, maxRounds ->
                    editingGoal = null
                    onEditGoal(g.id, g.revision, objective, maxRounds)
                },
            )
        }
    }

    editingSchedule?.let { s ->
        if (onEditSchedule != null) {
            ScheduleEditDialog(
                item = s,
                onDismiss = { editingSchedule = null },
                onConfirm = { title, enabled ->
                    editingSchedule = null
                    onEditSchedule(s.id, title, enabled)
                },
            )
        }
    }

    deletingSchedule?.let { s ->
        if (onDeleteSchedule != null) {
            AlertDialog(
                onDismissRequest = { deletingSchedule = null },
                containerColor = p.cardHigh,
                title = { Text("删除定时任务", color = p.text) },
                text = { Text("确定删除「${s.title}」吗？此操作无法撤销。", color = p.muted) },
                confirmButton = {
                    TextButton(onClick = {
                        deletingSchedule = null
                        onDeleteSchedule(s.id)
                    }) { Text("删除", color = p.danger) }
                },
                dismissButton = {
                    TextButton(onClick = { deletingSchedule = null }) { Text("取消", color = p.muted) }
                },
            )
        }
    }

    historySchedule?.let { s ->
        if (onLoadScheduleHistory != null) {
            ScheduleHistoryDialog(
                item = s,
                onLoad = { onLoadScheduleHistory(s.id) },
                onDismiss = { historySchedule = null },
            )
        }
    }
}

@Composable
fun GoalStrip(
    goal: GoalInfo,
    onAction: (String) -> Unit,
    modifier: Modifier = Modifier,
    onEdit: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    val accent = when (goal.phase) {
        "active" -> p.mint
        "paused", "blocked" -> p.amber
        else -> p.accent
    }
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(p.cardHigh)
            .border(1.dp, accent.copy(alpha = 0.45f), shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.flag, null, tint = accent, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                goal.objective.ifBlank { "会话目标" },
                style = MaterialTheme.typography.bodyMedium,
                color = p.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val roundText = if (goal.maxRounds > 0) "${goal.roundsStarted}/${goal.maxRounds}" else "${goal.roundsStarted}"
            Text("${goal.phaseLabel} · $roundText", style = MaterialTheme.typography.labelMedium, color = accent)
        }
        goal.blockedMessage?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, color = p.amber, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (goal.phase != "complete" || onEdit != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (goal.phase != "complete") {
                    if (goal.phase == "active" && goal.activation == "armed") {
                        ActionPill("暂停", p.amber) { onAction("pause") }
                    } else {
                        ActionPill("继续", p.mint) { onAction("resume") }
                    }
                    ActionPill("完成", p.accent) { onAction("complete") }
                }
                if (onEdit != null) {
                    ActionPill("编辑", p.muted, onEdit)
                }
            }
        }
    }
}

@Composable
private fun ScheduleRow(
    item: ScheduleItem,
    onRun: () -> Unit,
    onEdit: (() -> Unit)? = null,
    onHistory: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.cardHigh.copy(alpha = 0.65f))
            .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(if (item.active) p.mint else p.muted, size = 7)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull(item.kind.ifEmpty { null }, item.nextRunAt?.take(16)?.replace('T', ' ')).joinToString(" · ")
                if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1)
            }
            Spacer(Modifier.width(8.dp))
            ActionPill("立即跑", p.accent, onRun)
        }
        if (onEdit != null || onHistory != null || onDelete != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onEdit != null) ActionPill("编辑", p.muted, onEdit)
                if (onHistory != null) ActionPill("历史", p.accent, onHistory)
                if (onDelete != null) ActionPill("删除", p.danger, onDelete)
            }
        }
    }
}

@Composable
private fun GoalEditDialog(
    title: String,
    initialObjective: String,
    initialMaxRounds: String,
    onDismiss: () -> Unit,
    onConfirm: (objective: String, maxRounds: Int?) -> Unit,
) {
    val p = LocalPalette.current
    var objective by remember { mutableStateOf(initialObjective) }
    var maxRoundsText by remember { mutableStateOf(initialMaxRounds) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.cardHigh,
        title = { Text(title, color = p.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = objective,
                    onValueChange = { objective = it },
                    label = { Text("目标内容") },
                    singleLine = false,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = maxRoundsText,
                    onValueChange = { s -> maxRoundsText = s.filter { it.isDigit() } },
                    label = { Text("最大轮次（留空不限）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = objective.isNotBlank(),
                onClick = { onConfirm(objective.trim(), maxRoundsText.toIntOrNull()) },
            ) { Text("保存", color = if (objective.isNotBlank()) p.accent else p.muted) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = p.muted) }
        },
    )
}

@Composable
private fun ScheduleEditDialog(
    item: ScheduleItem,
    onDismiss: () -> Unit,
    onConfirm: (title: String, enabled: Boolean) -> Unit,
) {
    val p = LocalPalette.current
    var title by remember(item.id) { mutableStateOf(item.title) }
    var enabled by remember(item.id) { mutableStateOf(item.active) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.cardHigh,
        title = { Text("编辑定时任务", color = p.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("任务名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("启用该任务", style = MaterialTheme.typography.bodyMedium, color = p.text)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank(),
                onClick = { onConfirm(title.trim(), enabled) },
            ) { Text("保存", color = if (title.isNotBlank()) p.accent else p.muted) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = p.muted) }
        },
    )
}

@Composable
private fun ScheduleHistoryDialog(
    item: ScheduleItem,
    onLoad: suspend () -> List<ScheduleRunRecord>,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    var loading by remember(item.id) { mutableStateOf(true) }
    var error by remember(item.id) { mutableStateOf<String?>(null) }
    var records by remember(item.id) { mutableStateOf<List<ScheduleRunRecord>>(emptyList()) }
    LaunchedEffect(item.id) {
        loading = true
        error = null
        runCatching { onLoad() }
            .onSuccess { records = it }
            .onFailure { error = com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(it, "加载失败") }
        loading = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.cardHigh,
        title = { Text("执行历史 · ${item.title}", color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent, trackColor = p.card)
                error != null -> Text(error.orEmpty(), color = p.danger, style = MaterialTheme.typography.bodyMedium)
                records.isEmpty() -> Text("暂无执行记录", color = p.muted, style = MaterialTheme.typography.bodyMedium)
                else -> LazyColumn(
                    Modifier.fillMaxWidth().fillMaxHeight(0.45f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(records, key = { it.id }) { r ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(p.card)
                                .border(1.dp, p.stroke, RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Dot(if (r.ok) p.mint else p.danger, size = 6)
                                Spacer(Modifier.width(6.dp))
                                Text(r.status, style = MaterialTheme.typography.labelMedium, color = if (r.ok) p.mint else p.danger)
                                Spacer(Modifier.weight(1f))
                                r.startedAt?.let {
                                    Text(it.take(16).replace('T', ' '), style = MaterialTheme.typography.labelMedium, color = p.muted)
                                }
                            }
                            (r.summary ?: r.error)?.takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭", color = p.accent) }
        },
    )
}

@Composable
private fun JobRow(job: BgJob, onKill: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.cardHigh.copy(alpha = 0.65f))
            .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(if (job.running) p.mint else p.muted, pulse = job.running, size = 7)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(job.command, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono), color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val st = if (job.running) "运行中" else "已结束" + (job.exitCode?.let { " ($it)" } ?: "")
            Text(st, style = MaterialTheme.typography.labelMedium, color = p.muted)
        }
        if (job.running) {
            Spacer(Modifier.width(8.dp))
            ActionPill("终止", p.danger, onKill)
        }
    }
}

@Composable
private fun McpRow(mcp: McpServerItem, onRestart: () -> Unit) {
    val p = LocalPalette.current
    val tint = when {
        mcp.connected -> p.mint
        mcp.state == "failed" || mcp.state == "error" -> p.danger
        else -> p.amber
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.cardHigh.copy(alpha = 0.65f))
            .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(tint, size = 7)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(mcp.name, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = listOfNotNull(
                mcp.stateLabel,
                mcp.toolCount?.let { "$it 工具" },
                mcp.lastError?.take(48),
            ).joinToString(" · ")
            Text(meta, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        ActionPill("重启", p.accent, onRestart)
    }
}

@Composable
internal fun ActionPill(label: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = color,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.14f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}
