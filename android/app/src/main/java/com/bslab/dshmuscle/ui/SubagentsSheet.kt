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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.AgentTeamSnapshot
import com.bslab.dshmuscle.data.SubagentEntry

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
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text("子智能体与团队协作", style = MaterialTheme.typography.titleMedium, color = p.text)
                    Text(
                        "${subagents.size} 个子智能体" +
                            if (team != null && !team.isEmpty) " · ${team.teammates.size} 名成员 · ${team.tasks.size} 项共享任务" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                    )
                }
                Text(
                    "刷新",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.accent,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(p.accent.copy(alpha = 0.14f))
                        .clickable(onClick = onRefresh)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }

            if (subagents.isEmpty() && (team == null || team.isEmpty)) {
                Box(
                    Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("当前会话尚未启动子智能体或 Swarm 团队", style = MaterialTheme.typography.bodyMedium, color = p.muted)
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (subagents.isNotEmpty()) {
                        Text("子智能体（Subagents）", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        subagents.forEach { sub ->
                            val modeLabel = when (sub.mode) {
                                "continuable" -> "可持续对话"
                                "one-shot" -> "一次性"
                                "external" -> "外部执行"
                                else -> "子代理"
                            }
                            val modeColor = if (sub.continuable) p.accent else p.muted
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(p.cardHigh)
                                    .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
                                    .padding(11.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        modeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = modeColor,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(modeColor.copy(alpha = 0.14f))
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                    Text(
                                        sub.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = p.text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (!sub.label.isNullOrBlank() && sub.label != sub.displayName) {
                                    Text(sub.label, style = MaterialTheme.typography.labelSmall, color = p.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                if (sub.continuable) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            "发消息 / 插话",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = p.accent,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(p.accent.copy(alpha = 0.14f))
                                                .clickable { messagingTarget = sub }
                                                .padding(horizontal = 10.dp, vertical = 5.dp),
                                        )
                                        Text(
                                            "叫停",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = p.danger,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(p.danger.copy(alpha = 0.12f))
                                                .clickable { onInterruptSubagent(sub.id) }
                                                .padding(horizontal = 10.dp, vertical = 5.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (team != null && team.teammates.isNotEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        Text("Swarm 团队成员", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        team.teammates.forEach { m ->
                            val phaseColor = when (m.phase) {
                                "active" -> p.mint
                                "failed" -> p.danger
                                else -> p.amber
                            }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(p.cardHigh)
                                    .padding(horizontal = 11.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Dot(phaseColor, size = 7)
                                Text(m.name, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f))
                                Text(com.bslab.dshmuscle.data.TextLocalization.localizeTeammatePhase(m.phase), style = MaterialTheme.typography.labelSmall, color = phaseColor)
                            }
                        }
                    }

                    if (team != null && team.tasks.isNotEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        Text("团队共享任务板", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        team.tasks.forEach { t ->
                            val (statusLabel, statusColor) = when (t.status) {
                                "completed" -> "已完成" to p.mint
                                "in_progress" -> "进行中" to p.accent
                                else -> (if (t.ready) "就绪" else "等待") to p.muted
                            }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(p.cardHigh)
                                    .padding(horizontal = 11.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    statusLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = statusColor,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(statusColor.copy(alpha = 0.14f))
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(t.subject, style = MaterialTheme.typography.bodySmall, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (!t.ownerName.isNullOrBlank()) {
                                        Text("负责：${t.ownerName}", style = MaterialTheme.typography.labelSmall, color = p.muted)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    messagingTarget?.let { target ->
        var text by remember(target.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { messagingTarget = null },
            containerColor = p.card,
            title = { Text("给「${target.displayName}」发指令", color = p.text) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("输入要发给该子代理的消息") },
                    modifier = Modifier.fillMaxWidth(),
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
                        Text("立即插话", color = p.amber)
                    }
                    TextButton(
                        enabled = text.isNotBlank(),
                        onClick = {
                            onPromptSubagent(target.id, text.trim(), false)
                            messagingTarget = null
                        },
                    ) {
                        Text("排队发送", color = p.accent)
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
