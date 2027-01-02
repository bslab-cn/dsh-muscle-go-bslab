package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.ApprovalCopy
import com.bslab.dshmuscle.data.ApprovalRisk
import com.bslab.dshmuscle.data.CommandCenterModel
import com.bslab.dshmuscle.data.CommandCenterSnapshot

@Composable
fun rememberCommandCenterSnapshot(state: UiState): CommandCenterSnapshot {
    val chat = state.chat
    return remember(state.requests, state.sessions, state.latestReplies, chat?.sessionId, chat?.title, chat?.running) {
        CommandCenterModel.build(
            requests = state.requests,
            sessions = state.sessions,
            latestReplies = state.latestReplies,
            currentSessionId = chat?.sessionId,
            currentTitle = chat?.title,
            currentRunning = chat?.running == true,
        )
    }
}

/** Everything that waits for the person, across all conversations, answerable on the spot. */
@Composable
fun CommandCenterSheet(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val haptics = LocalHaptics.current
    val snapshot = rememberCommandCenterSnapshot(state)
    val armed = rememberArmed(Unit)
    Sheet(onDismiss = vm::closeCommandCenter, title = snapshot.headline.ifEmpty { "没有等你处理的事" }, subtitle = state.host?.name) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            snapshot.approvals.forEach { item ->
                val report = remember(item.tool, item.reason) { ApprovalRisk.analyze(item.tool, item.reason) }
                Block {
                    Origin(item.threadTitle) { vm.jumpToThreadFromCommandCenter(item.sessionId) }
                    Text(ApprovalCopy.headline(item.tool), style = MaterialTheme.typography.titleMedium, color = p.text)
                    Spacer(Modifier.height(10.dp))
                    ApprovalDetail(item.tool, item.reason, report, (layout.heightDp * 0.34f).dp)
                    Spacer(Modifier.height(12.dp))
                    ApprovalButtons(
                        risky = report.risky,
                        busy = item.request.eventId in state.inFlightApprovalIds,
                        height = 46.dp,
                        onAnswer = { allow ->
                            if (armed) {
                                if (allow) haptics?.confirm() else haptics?.reject()
                                vm.answerApproval(item.request, allow = allow, expectedToken = state.approvalTokens[item.request.eventId])
                            }
                        },
                    )
                }
            }
            snapshot.questions.forEach { item ->
                Block(onClick = { vm.jumpToThreadFromCommandCenter(item.sessionId) }) {
                    Origin(item.threadTitle, action = "去回答") { vm.jumpToThreadFromCommandCenter(item.sessionId) }
                    Text(item.question, style = MaterialTheme.typography.titleMedium, color = p.text)
                    if (item.questionCount > 1) Text("共 ${item.questionCount} 题", style = MaterialTheme.typography.bodySmall, color = p.text2)
                }
            }
            snapshot.choices.forEach { item ->
                Block(onClick = { vm.jumpToThreadFromCommandCenter(item.sessionId) }) {
                    Origin(item.threadTitle, action = "去选") { vm.jumpToThreadFromCommandCenter(item.sessionId) }
                    if (item.question.isNotBlank()) {
                        Text(item.question, style = MaterialTheme.typography.titleMedium, color = p.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.dp))
                    }
                    item.options.forEach {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (item.optionCount > item.options.size) {
                        Text("共 ${item.optionCount} 项", style = MaterialTheme.typography.bodySmall, color = p.muted)
                    }
                }
            }
            if (snapshot.running.isNotEmpty()) {
                RowGroup(title = "正在运行", color = p.cardHigh) {
                    snapshot.running.forEach { item ->
                        row {
                            Row(
                                Modifier.fillMaxWidth().clickable { vm.jumpToThreadFromCommandCenter(item.sessionId) }.heightIn(min = 50.dp).padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WaterRipple(width = 28.dp)
                                Spacer(Modifier.width(12.dp))
                                Text(item.threadTitle, style = MaterialTheme.typography.titleSmall, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.size(17.dp))
                            }
                        }
                    }
                }
            } else if (snapshot.pendingActionCount == 0 && state.relaySnapshot.counts.overdueCount == 0) {
                Text(
                    "也没有正在运行的会话。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.muted,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                )
            }
            if (state.relaySnapshot.counts.overdueCount > 0) {
                Block(onClick = { vm.closeCommandCenter(); vm.openRelay() }) {
                    Origin("跨会话待办", action = "去处理") { vm.closeCommandCenter(); vm.openRelay() }
                    Text(
                        "有 ${state.relaySnapshot.counts.overdueCount} 项跨会话待办已到复查日期",
                        style = MaterialTheme.typography.titleMedium,
                        color = p.amber,
                    )
                }
            }
        }
    }
}

@Composable
private fun Block(onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(if (p.isDark) p.ink else p.ink)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 14.dp),
        content = content,
    )
}

/** Which conversation this comes from; tapping goes there. */
@Composable
private fun Origin(title: String, action: String = "打开会话", onOpen: () -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodySmall, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        TextAction(action, onOpen)
    }
}
