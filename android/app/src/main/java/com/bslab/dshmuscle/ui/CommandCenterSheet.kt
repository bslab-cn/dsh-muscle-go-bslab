package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.CommandCenterApproval
import com.bslab.dshmuscle.data.CommandCenterChoice
import com.bslab.dshmuscle.data.CommandCenterModel
import com.bslab.dshmuscle.data.CommandCenterRunning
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

/** Entry button: compact "待拍板" chip with a number badge when something waits for the person. */
@Composable
fun CommandCenterButton(count: Int, onClick: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val hot = count > 0
    Row(
        Modifier
            .clip(CircleShape)
            .background(if (hot) p.danger.copy(alpha = 0.14f) else p.cardHigh.copy(alpha = 0.5f))
            .clickable { haptics?.tick(); onClick() }
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "待拍板",
            style = MaterialTheme.typography.labelMedium,
            color = if (hot) p.danger else p.muted,
            maxLines = 1,
            softWrap = false,
        )
        if (hot) {
            Text(
                if (count > 99) "99+" else count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = p.ink,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(p.danger)
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
    }
}

@Composable
fun CommandCenterSheet(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val snapshot = rememberCommandCenterSnapshot(state)
    Sheet(onDismiss = vm::closeCommandCenter) {
        SheetTitle(
            "待我拍板",
            if (snapshot.pendingActionCount > 0) "${snapshot.pendingActionCount} 件事等你处理" else "所有线程总览",
        )
        Column(
            Modifier
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (snapshot.isEmpty) {
                Text(
                    "暂时没有需要你拍板的事，也没有线程在运行。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.muted,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 4.dp),
                )
            }
            if (snapshot.approvals.isNotEmpty()) {
                SectionLabel("待审批（${snapshot.approvals.size}）")
                snapshot.approvals.forEach { item ->
                    ApprovalCard(
                        item = item,
                        busy = item.request.eventId in state.inFlightApprovalIds,
                        onAllow = { vm.answerApproval(item.request, allow = true) },
                        onDeny = { vm.answerApproval(item.request, allow = false) },
                        onJump = { vm.jumpToThreadFromCommandCenter(item.sessionId) },
                    )
                }
            }
            if (snapshot.choices.isNotEmpty()) {
                SectionLabel("待拍板（${snapshot.choices.size}）")
                snapshot.choices.forEach { item ->
                    ChoiceCard(item) { vm.jumpToThreadFromCommandCenter(item.sessionId) }
                }
            }
            if (snapshot.running.isNotEmpty()) {
                SectionLabel("运行中（${snapshot.running.size}）")
                snapshot.running.forEach { item ->
                    RunningCard(item) { vm.jumpToThreadFromCommandCenter(item.sessionId) }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    val p = LocalPalette.current
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = p.muted,
        modifier = Modifier.padding(start = 4.dp, top = 6.dp),
    )
}

@Composable
private fun CardFrame(accent: androidx.compose.ui.graphics.Color, onClick: (() -> Unit)?, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(p.cardHigh.copy(alpha = if (glass.active) 0.4f else 0.55f))
            .border(1.dp, accent.copy(alpha = 0.45f), shape)
            .let { if (onClick != null) it.clickable { onClick() } else it }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
}

@Composable
private fun ApprovalCard(
    item: CommandCenterApproval,
    busy: Boolean,
    onAllow: () -> Unit,
    onDeny: () -> Unit,
    onJump: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    CardFrame(p.amber, onClick = onJump) {
        Text(item.threadTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("工具：${item.tool}", style = MaterialTheme.typography.labelMedium, color = p.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(item.reason, style = MaterialTheme.typography.bodySmall, color = p.muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (busy) "提交中…" else "允许",
                style = MaterialTheme.typography.labelLarge,
                color = p.ink,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (busy) p.muted else p.accent)
                    .clickable(enabled = !busy) { haptics?.click(); onAllow() }
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )
            Text(
                "拒绝",
                style = MaterialTheme.typography.labelLarge,
                color = p.danger,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(p.danger.copy(alpha = 0.14f))
                    .clickable(enabled = !busy) { haptics?.reject(); onDeny() }
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun ChoiceCard(item: CommandCenterChoice, onJump: () -> Unit) {
    val p = LocalPalette.current
    CardFrame(p.accent, onClick = onJump) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.threadTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("去选择", style = MaterialTheme.typography.labelMedium, color = p.accent)
            Icon(Icons.chevron, null, tint = p.accent, modifier = Modifier.size(16.dp))
        }
        if (item.question.isNotBlank()) {
            Text(item.question, style = MaterialTheme.typography.bodySmall, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        item.options.forEach {
            Text(it, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (item.optionCount > item.options.size) {
            Text("…共 ${item.optionCount} 项", style = MaterialTheme.typography.labelSmall, color = p.muted)
        }
    }
}

@Composable
private fun RunningCard(item: CommandCenterRunning, onJump: () -> Unit) {
    val p = LocalPalette.current
    CardFrame(p.stroke, onClick = onJump) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(p.mint, pulse = true, size = 7)
            Column(Modifier.weight(1f)) {
                Text(item.threadTitle, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(item.status, style = MaterialTheme.typography.labelMedium, color = p.muted)
            }
            Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.size(16.dp))
        }
    }
}
