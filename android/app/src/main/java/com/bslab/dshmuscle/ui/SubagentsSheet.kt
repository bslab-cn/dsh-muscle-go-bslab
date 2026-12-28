package com.bslab.dshmuscle.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.AgentTeamSnapshot
import com.bslab.dshmuscle.data.SubagentEntry
import com.bslab.dshmuscle.data.TextLocalization

/** Helpers the main agent started, and the shared task board of a team. */
@Composable
fun SubagentsSheet(
    subagents: List<SubagentEntry>,
    team: AgentTeamSnapshot?,
    onPromptSubagent: (childId: String, text: String, steer: Boolean) -> Unit,
    onInterruptSubagent: (childId: String) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    var messagingTarget by remember { mutableStateOf<SubagentEntry?>(null) }
    var stopping by remember { mutableStateOf<SubagentEntry?>(null) }
    val nothing = subagents.isEmpty() && (team == null || team.isEmpty)

    Sheet(
        onDismiss,
        title = "子代理与团队",
        headerAction = { IconBtn(Icons.refresh, "刷新", onRefresh, tint = p.text2, iconSize = 18.dp) },
    ) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (nothing) Text("这个会话没有派出子代理。", style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp))
            if (subagents.isNotEmpty()) {
                RowGroup(title = "子代理", color = p.cardHigh) {
                    subagents.forEach { sub ->
                        row {
                            val mode = when (sub.mode) {
                                "continuable" -> "可以继续对话"
                                "one-shot" -> "做完就结束"
                                "external" -> "在外部运行"
                                else -> "子代理"
                            }
                            ListRow(
                                sub.displayName,
                                icon = Icons.robot,
                                subtitle = listOfNotNull(mode, sub.label?.takeIf { it.isNotBlank() && it != sub.displayName }).joinToString(" · "),
                            ) {
                                if (sub.continuable) {
                                    TextAction("说话", { messagingTarget = sub })
                                    TextAction("叫停", { stopping = sub }, color = p.danger)
                                }
                            }
                        }
                    }
                }
            }
            if (team != null && team.teammates.isNotEmpty()) {
                RowGroup(title = "团队成员", color = p.cardHigh) {
                    team.teammates.forEach { m ->
                        row {
                            ListRow(
                                m.name,
                                value = TextLocalization.localizeTeammatePhase(m.phase),
                                valueColor = when (m.phase) {
                                    "active" -> p.mint
                                    "failed" -> p.danger
                                    else -> p.muted
                                },
                                minHeight = 48.dp,
                            )
                        }
                    }
                }
            }
            if (team != null && team.tasks.isNotEmpty()) {
                RowGroup(title = "团队任务", color = p.cardHigh) {
                    team.tasks.forEach { t ->
                        row {
                            ListRow(
                                t.subject,
                                subtitle = t.ownerName?.takeIf { it.isNotBlank() }?.let { "由 $it 负责" },
                                value = when (t.status) {
                                    "completed" -> "已完成"
                                    "in_progress" -> "进行中"
                                    else -> if (t.ready) "可以开始" else "等前面的"
                                },
                                valueColor = when (t.status) {
                                    "completed" -> p.mint
                                    "in_progress" -> p.accent
                                    else -> p.muted
                                },
                                minHeight = 50.dp,
                            )
                        }
                    }
                }
            }
        }
    }

    stopping?.let { sub ->
        ConfirmDialog("叫停「${sub.displayName}」？", "它正在做的事会中断。", "叫停", danger = true, onConfirm = { onInterruptSubagent(sub.id) }) { stopping = null }
    }
    messagingTarget?.let { target ->
        var text by remember(target.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { messagingTarget = null },
            containerColor = p.card,
            shape = Radius.large,
            title = { Text("对「${target.displayName}」说", style = MaterialTheme.typography.titleLarge, color = p.text) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("要它做什么", color = p.muted) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = Radius.small,
                    maxLines = 4,
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        enabled = text.isNotBlank(),
                        onClick = {
                            onPromptSubagent(target.id, text.trim(), true)
                            messagingTarget = null
                        },
                    ) {
                        Text("马上插话", color = if (text.isBlank()) p.muted else p.accent)
                    }
                    TextButton(
                        enabled = text.isNotBlank(),
                        onClick = {
                            onPromptSubagent(target.id, text.trim(), false)
                            messagingTarget = null
                        },
                    ) {
                        Text("排队发送", color = if (text.isBlank()) p.muted else p.accent)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { messagingTarget = null }) {
                    Text("取消", color = p.muted)
                }
            },
        )
    }
}
