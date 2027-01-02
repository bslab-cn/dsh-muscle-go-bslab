package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.BgJob
import com.bslab.dshmuscle.data.GoalInfo
import com.bslab.dshmuscle.data.HostTime
import com.bslab.dshmuscle.data.McpServerItem
import com.bslab.dshmuscle.data.ScheduleItem
import com.bslab.dshmuscle.data.ScheduleRunRecord

private enum class HubTab(val label: String) {
    Schedules("定时任务"),
    Jobs("后台任务"),
    Mcp("外接工具"),
    Videos("审片视频"),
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

    var killingJob by remember { mutableStateOf<BgJob?>(null) }

    LaunchedEffect(tab) {
        if (tab == HubTab.Videos && state.reviewVideos.videos.isEmpty() && !state.reviewVideosBusy) {
            vm.refreshReviewVideos()
        }
    }

    Sheet(
        onDismiss = vm::closeLinkageHub,
        title = "电脑联动",
        headerAction = {
            IconBtn(
                Icons.refresh,
                "刷新",
                {
                    if (tab == HubTab.Videos) vm.refreshReviewVideos() else vm.refreshLinkage()
                },
                tint = p.text2,
                iconSize = 18.dp,
            )
        },
    ) {
        Column(Modifier.padding(horizontal = 16.dp).heightIn(min = 320.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.chat != null) {
                if (goal != null) {
                    GoalStrip(goal, vm::goalAction, onEdit = if (onEditGoal != null) ({ editingGoal = goal }) else null)
                } else if (onCreateGoal != null) {
                    SoftButton("给这个会话定个目标，让它一直做到完成", { showCreateGoal = true }, Modifier.fillMaxWidth(), icon = Icons.flag, height = 48.dp)
                }
            }
            SegmentedBar(
                items = HubTab.entries,
                selected = tab,
                label = {
                    val n = when (it) {
                        HubTab.Schedules -> state.schedules.size
                        HubTab.Jobs -> jobs.size
                        HubTab.Mcp -> state.mcpServers.size
                        HubTab.Videos -> state.reviewVideos.videos.size
                    }
                    if (n > 0) "${it.label} $n" else it.label
                },
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth(),
            )
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (state.linkageBusy || (tab == HubTab.Videos && state.reviewVideosBusy)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = Color.Transparent)
                }
            }
            when (tab) {
                HubTab.Schedules -> if (state.schedules.isEmpty()) Nothing("还没有定时任务。可以直接对电脑说：每天早上九点汇总昨天的邮件。") else {
                    state.schedules.forEach { s ->
                        ScheduleRow(
                            item = s,
                            onRun = { vm.runScheduleNow(s.id) },
                            onEdit = if (onEditSchedule != null) ({ editingSchedule = s }) else null,
                            onHistory = if (onLoadScheduleHistory != null) ({ historySchedule = s }) else null,
                            onDelete = if (onDeleteSchedule != null) ({ deletingSchedule = s }) else null,
                        )
                    }
                }
                HubTab.Jobs -> when {
                    state.chat == null -> Nothing("先打开一个会话，才能看到它的后台任务。")
                    jobs.isEmpty() -> Nothing("这个会话没有后台任务。")
                    else -> jobs.forEach { j -> JobRow(j) { killingJob = j } }
                }
                HubTab.Mcp -> if (state.mcpServers.isEmpty()) Nothing("电脑上还没有外接工具（MCP）。") else {
                    state.mcpServers.forEach { m -> McpRow(m) { vm.restartMcp(m.name) } }
                }
                HubTab.Videos -> HostVideoPickerList(
                    catalog = state.reviewVideos,
                    busy = state.reviewVideosBusy,
                    error = state.reviewVideosError,
                    onRefresh = vm::refreshReviewVideos,
                    onPickVideo = { item ->
                        vm.closeLinkageHub()
                        vm.openReviewVideo(item)
                    },
                )
            }
            if (state.hostCapabilities.hasHostOps) {
                TextAction("电脑更新与重启", { vm.closeLinkageHub(); vm.openHostOps() }, color = p.text2, icon = Icons.computer)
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
            ConfirmDialog("删除这个定时任务？", "「${s.title}」删除后不能恢复。", "删除", danger = true, onConfirm = { onDeleteSchedule(s.id) }) { deletingSchedule = null }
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

    killingJob?.let { j ->
        ConfirmDialog("结束这个后台任务？", j.command, "结束", danger = true, onConfirm = { vm.killBgJob(j.jobId) }) { killingJob = null }
    }
}

@Composable
private fun Nothing(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = LocalPalette.current.muted, modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp))
}

/** The standing goal of a conversation: what it is, how far along, and one obvious action. */
@Composable
fun GoalStrip(
    goal: GoalInfo,
    onAction: (String) -> Unit,
    modifier: Modifier = Modifier,
    onEdit: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val running = goal.phase == "active" && goal.activation == "armed"
    var finishing by remember(goal.id) { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().panel(Radius.medium, p.cardHigh).padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.flag, null, tint = if (goal.phase == "blocked") p.amber else p.accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(goal.objective.ifBlank { "会话目标" }, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val rounds = if (goal.maxRounds > 0) "第 ${goal.roundsStarted}/${goal.maxRounds} 轮" else "第 ${goal.roundsStarted} 轮"
            Text(
                goal.blockedMessage?.takeIf { goal.phase == "blocked" } ?: "${goal.phaseLabel} · $rounds",
                style = MaterialTheme.typography.labelMedium,
                color = if (goal.phase == "blocked") p.amber else p.text2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onEdit != null) IconBtn(Icons.edit, "编辑目标", onEdit, tint = p.text2, size = 38.dp, iconSize = 16.dp)
        if (goal.phase != "complete") {
            IconBtn(Icons.check, "标为完成", { finishing = true }, tint = p.text2, size = 38.dp, iconSize = 18.dp)
            TextAction(if (running) "暂停" else "继续", { onAction(if (running) "pause" else "resume") })
        }
    }
    if (finishing) {
        ConfirmDialog("把目标标为完成？", "电脑不会再自动接着做「${goal.objective.take(40)}」。", "完成", onConfirm = { onAction("complete") }) { finishing = false }
    }
}

@Composable
private fun Item(title: String, meta: String, dot: Color, pulse: Boolean = false, mono: Boolean = false, metaColor: Color = LocalPalette.current.text2, actions: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().clip(Radius.medium).background(p.cardHigh).padding(start = 14.dp, end = 6.dp, top = 11.dp, bottom = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(dot, pulse = pulse, size = 7)
            Spacer(Modifier.width(9.dp))
            Text(
                title,
                style = if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono) else MaterialTheme.typography.titleSmall,
                color = p.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(meta, style = MaterialTheme.typography.bodySmall, color = metaColor, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            actions()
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
    var menu by remember(item.id) { mutableStateOf(false) }
    val meta = if (item.active) {
        listOfNotNull(
            HostTime.scheduleKindLabel(item.kind).ifEmpty { null },
            item.nextRunAt?.let { "下次 ${HostTime.friendlyOrRaw(it)}" },
        ).joinToString(" · ").ifEmpty { "已启用" }
    } else "已停用"
    Item(item.title, meta, if (item.active) p.mint else p.muted) {
        TextAction("现在跑", onRun)
        Box {
            IconBtn(Icons.moreH, "更多操作", { menu = true }, tint = p.text2, size = 38.dp, iconSize = 18.dp)
            AppMenu(menu, { menu = false }) {
                if (onHistory != null) MenuRow(Icons.history, "跑过的记录") { menu = false; onHistory() }
                if (onEdit != null) MenuRow(Icons.edit, "编辑") { menu = false; onEdit() }
                if (onDelete != null) MenuRow(Icons.delete, "删除", danger = true) { menu = false; onDelete() }
            }
        }
    }
}

@Composable
private fun JobRow(job: BgJob, onKill: () -> Unit) {
    val p = LocalPalette.current
    val meta = if (job.running) "运行中" else "已结束" + (job.exitCode?.takeIf { it != 0 }?.let { "，返回 $it" } ?: "")
    Item(job.command, meta, if (job.running) p.mint else p.muted, pulse = job.running, mono = true) {
        if (job.running) TextAction("结束", onKill, color = p.danger) else Spacer(Modifier.height(38.dp))
    }
}

@Composable
private fun McpRow(mcp: McpServerItem, onRestart: () -> Unit) {
    val p = LocalPalette.current
    val failed = mcp.state == "failed" || mcp.state == "error"
    val meta = listOfNotNull(mcp.stateLabel, mcp.toolCount?.let { "$it 个工具" }, mcp.lastError?.take(80)).joinToString(" · ")
    Item(mcp.name, meta, if (mcp.connected) p.mint else if (failed) p.danger else p.amber, metaColor = if (failed) p.danger else p.text2) {
        TextAction("重启", onRestart)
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
        containerColor = p.card,
        shape = Radius.large,
        title = { Text(title, style = MaterialTheme.typography.titleLarge, color = p.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = objective,
                    onValueChange = { objective = it },
                    label = { Text("目标内容") },
                    singleLine = false,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    shape = Radius.small,
                )
                OutlinedTextField(
                    value = maxRoundsText,
                    onValueChange = { s -> maxRoundsText = s.filter { it.isDigit() } },
                    label = { Text("最多跑几轮（不填就不限）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = Radius.small,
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
        containerColor = p.card,
        shape = Radius.large,
        title = { Text("编辑定时任务", style = MaterialTheme.typography.titleLarge, color = p.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("任务名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = Radius.small,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("启用该任务", style = MaterialTheme.typography.bodyMedium, color = p.text)
                    AppSwitch(enabled, { enabled = it })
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
        containerColor = p.card,
        shape = Radius.large,
        title = { Text("「${item.title}」跑过的记录", style = MaterialTheme.typography.titleLarge, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent, trackColor = p.card)
                error != null -> Text(error.orEmpty(), color = p.danger, style = MaterialTheme.typography.bodyMedium)
                records.isEmpty() -> Text("还没有跑过", color = p.muted, style = MaterialTheme.typography.bodyMedium)
                else -> LazyColumn(
                    Modifier.fillMaxWidth().fillMaxHeight(0.45f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(records, key = { it.id }) { r ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(Radius.small)
                                .background(p.cardHigh)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Dot(if (r.ok) p.mint else p.danger, size = 6)
                                Spacer(Modifier.width(6.dp))
                                Text(r.status, style = MaterialTheme.typography.labelMedium, color = if (r.ok) p.mint else p.danger)
                                Spacer(Modifier.weight(1f))
                                r.startedAt?.let {
                                    Text(HostTime.friendlyOrRaw(it), style = MaterialTheme.typography.labelMedium, color = p.muted)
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

