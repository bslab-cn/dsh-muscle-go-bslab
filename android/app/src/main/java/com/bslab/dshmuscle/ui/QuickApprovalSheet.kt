package com.bslab.dshmuscle.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons as MatIcons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.R
import com.bslab.dshmuscle.data.ApprovalToken
import com.bslab.dshmuscle.data.QuickApprovalFeedState
import com.bslab.dshmuscle.data.QuickApprovalItem
import com.bslab.dshmuscle.data.QuickApprovalPhase
import com.bslab.dshmuscle.data.QuickApprovalPolicy

/**
 * Lightweight floating rounded card rendered inside the non-exported [com.bslab.dshmuscle.NotificationConfirmActivity].
 * Uses the existing whale mark with calm float/ripple/amber waiting motion and shows a check mark
 * ONLY when the host explicitly confirms the approval receipt.
 */
@Composable
fun QuickApprovalSheet(
    feed: QuickApprovalFeedState,
    initialTokenKey: String?,
    startInModifyMode: Boolean,
    unlocked: Boolean,
    reducedMotion: Boolean,
    onRequestUnlock: () -> Unit,
    onApproveOnce: (ApprovalToken) -> Unit,
    onDeny: (ApprovalToken) -> Unit,
    onRejectForModify: (ApprovalToken, String) -> Unit,
    onUpdateDraft: (ApprovalToken, String) -> Unit,
    onSetVerifiedNotExecuted: (ApprovalToken, Boolean) -> Unit,
    onSendModifyPrompt: (ApprovalToken, String) -> Unit,
    onRefresh: () -> Unit,
    onOpenApp: (String?, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val bgScrim = Color(0x99080B12)
    val cardBg = Color(0xFF151B26)
    val surfaceHigh = Color(0xFF1E2636)
    val stroke = Color(0x24FFFFFF)
    val textPrimary = Color(0xFFEDF1F8)
    val textMuted = Color(0xFF94A0B8)
    val accent = Color(0xFF8EA2FF)
    val mint = Color(0xFF56D9AE)
    val amber = Color(0xFFF5C06B)
    val danger = Color(0xFFFF7A85)

    var selectedKey by rememberSaveable(initialTokenKey) { mutableStateOf(initialTokenKey) }
    var modifyExpandedForKey by rememberSaveable(initialTokenKey, startInModifyMode) {
        mutableStateOf(if (startInModifyMode) initialTokenKey else null)
    }

    val selection = remember(feed.items, initialTokenKey, selectedKey) {
        QuickApprovalPolicy.resolveSelection(
            items = feed.items,
            targetTokenKey = initialTokenKey,
            selectedKey = selectedKey,
        )
    }
    val activeItem = selection.activeItem
    val visibleQueue = selection.listItems
    LaunchedEffect(activeItem?.token?.stableKey(), startInModifyMode, initialTokenKey) {
        val key = activeItem?.token?.stableKey()
        if (initialTokenKey == null && selectedKey == null && key != null) selectedKey = key
        if (initialTokenKey != null && key != null && startInModifyMode && modifyExpandedForKey == null) {
            modifyExpandedForKey = key
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgScrim)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 14.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(cardBg)
                .border(1.dp, stroke, RoundedCornerShape(24.dp))
                .clickable(enabled = false) {}
                .heightIn(max = 620.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!unlocked) {
                // Fail-closed: hide every approval detail and disable actions while locked.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(MatIcons.Rounded.Lock, null, tint = amber, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "请解锁后查看审批详情",
                        color = textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(34.dp)) {
                        Icon(MatIcons.Rounded.Close, "关闭", tint = textMuted)
                    }
                }
                Text(
                    "已锁定隐藏操作内容与审批按钮，验证身份后才会展示当前待办。",
                    color = textMuted,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).height(44.dp),
                    ) { Text("关闭", color = textMuted) }
                    Button(
                        onClick = onRequestUnlock,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = amber, contentColor = Color(0xFF151923)),
                        modifier = Modifier.weight(1f).height(44.dp),
                    ) { Text("解锁验证") }
                }
                return@Column
            }

            // Header with whale badge + status pill + refresh/close.
            val phase = activeItem?.phase
            val isWaiting = phase == QuickApprovalPhase.IDLE ||
                phase == QuickApprovalPhase.SUBMITTING ||
                phase == QuickApprovalPhase.SUBMITTED_UNCONFIRMED ||
                phase == QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED ||
                phase == QuickApprovalPhase.MODIFY_SENDING_PROMPT
            val isExplicitlyConfirmed = phase == QuickApprovalPhase.CONFIRMED
            val pillColor = when (phase) {
                QuickApprovalPhase.CONFIRMED -> mint
                QuickApprovalPhase.MODIFY_REJECT_CONFIRMED,
                QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED -> accent
                QuickApprovalPhase.FAILED,
                QuickApprovalPhase.MODIFY_PROMPT_FAILED,
                QuickApprovalPhase.EXPIRED_OR_GONE -> danger
                else -> amber
            }
            val pillLabel = when {
                !feed.hasActiveConsumer -> "未连接到主界面"
                !feed.linkOnline -> "当前离线"
                activeItem == null -> "暂无待处理"
                phase == QuickApprovalPhase.SUBMITTING -> "提交中…"
                phase == QuickApprovalPhase.CONFIRMED -> "电脑已确认"
                phase == QuickApprovalPhase.SUBMITTED_UNCONFIRMED -> "已提交待核实"
                phase == QuickApprovalPhase.FAILED -> "处理失败"
                phase == QuickApprovalPhase.MODIFY_REJECT_CONFIRMED -> "原操作已拒绝"
                phase == QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED -> "拒绝待核实"
                phase == QuickApprovalPhase.MODIFY_SENDING_PROMPT -> "正在提交新要求…"
                phase == QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED -> "新要求已提交"
                phase == QuickApprovalPhase.MODIFY_PROMPT_FAILED -> "发送失败可重试"
                phase == QuickApprovalPhase.EXPIRED_OR_GONE -> "已失效"
                else -> "待确认"
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WhaleStatusBadge(
                    ringColor = pillColor,
                    animate = !reducedMotion && (isWaiting || isExplicitlyConfirmed),
                    showConfirmedCheck = isExplicitlyConfirmed,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "快捷审批",
                        color = textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        pillLabel,
                        color = pillColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                IconButton(onClick = onRefresh, modifier = Modifier.size(36.dp)) {
                    Icon(MatIcons.Rounded.Refresh, "刷新状态", tint = textMuted)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(MatIcons.Rounded.Close, "关闭", tint = textMuted)
                }
            }

            // A completed or expired selection must never redirect a tap to the next request.
            if (initialTokenKey == null && visibleQueue.any { it.token != activeItem?.token }) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    visibleQueue.forEachIndexed { idx, entry ->
                        val key = entry.token.stableKey()
                        val selected = key == activeItem?.token?.stableKey()
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (selected) accent.copy(alpha = 0.22f) else surfaceHigh)
                                .border(1.dp, if (selected) accent else stroke, CircleShape)
                                .clickable { selectedKey = key }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                "${idx + 1}. ${entry.tool.ifBlank { "待办" }}",
                                color = if (selected) accent else textMuted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (!feed.lastNotice.isNullOrBlank()) {
                Text(
                    feed.lastNotice,
                    color = amber,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(amber.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }

            if (!feed.hasActiveConsumer || !feed.linkOnline || selection.isInvalidTarget || activeItem == null) {
                val emptyText = when {
                    !feed.hasActiveConsumer -> "应用主界面未运行，无法直接核验或提交审批。请打开应用重新连接并核对。"
                    !feed.linkOnline -> "当前与电脑连接已断开，请打开应用重连后再核对操作状态。"
                    selection.isInvalidTarget -> "该审批已失效、已撤回或连接已更新。为避免误操作，这里不会切换到其他待办。"
                    else -> "当前暂无待处理审批，请返回应用查看最新会话状态。"
                }
                Text(
                    emptyText,
                    color = textMuted,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(surfaceHigh)
                        .padding(14.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).height(44.dp),
                    ) { Text("关闭", color = textPrimary) }
                    Button(
                        onClick = { onOpenApp(null, feed.hostId) },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF0D1017)),
                        modifier = Modifier.weight(1f).height(44.dp),
                    ) { Text("打开应用核对") }
                }
                return@Column
            }

            // Real host, session, tool, and reason details (never stored in intents or notifications).
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(surfaceHigh)
                    .border(1.dp, stroke, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MetaRow("电脑", activeItem.hostName.ifBlank { feed.hostName.ifBlank { "已连接主机" } }, textMuted, textPrimary)
                MetaRow("会话", activeItem.sessionTitle.ifBlank { "当前会话" }, textMuted, textPrimary)
                MetaRow("操作", activeItem.tool.ifBlank { "tool" }, textMuted, accent, mono = true)
                Spacer(Modifier.height(2.dp))
                Box(modifier = Modifier.heightIn(max = 140.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        activeItem.reason.ifBlank { "请求执行敏感操作，请确认是否放行。" },
                        color = textPrimary,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                }
            }

            if (!activeItem.statusNote.isNullOrBlank()) {
                val noteColor = when (activeItem.phase) {
                    QuickApprovalPhase.CONFIRMED -> mint
                    QuickApprovalPhase.FAILED,
                    QuickApprovalPhase.MODIFY_PROMPT_FAILED,
                    QuickApprovalPhase.EXPIRED_OR_GONE -> danger
                    else -> amber
                }
                Text(
                    activeItem.statusNote,
                    color = noteColor,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(noteColor.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }

            val itemKey = activeItem.token.stableKey()
            val showModifyPanel = modifyExpandedForKey == itemKey ||
                activeItem.phase == QuickApprovalPhase.MODIFY_REJECT_CONFIRMED ||
                activeItem.phase == QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED ||
                activeItem.phase == QuickApprovalPhase.MODIFY_SENDING_PROMPT ||
                activeItem.phase == QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED ||
                activeItem.phase == QuickApprovalPhase.MODIFY_PROMPT_FAILED

            // Primary action row: Allow Once / Deny / Modify (NO Always Allow).
            if (activeItem.phase != QuickApprovalPhase.CONFIRMED &&
                activeItem.phase != QuickApprovalPhase.SUBMITTED_UNCONFIRMED &&
                activeItem.phase != QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED &&
                activeItem.phase != QuickApprovalPhase.EXPIRED_OR_GONE
            ) {
                if (!showModifyPanel) {
                    val busy = activeItem.phase == QuickApprovalPhase.SUBMITTING
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onDeny(activeItem.token) },
                            enabled = !busy && activeItem.canActDecision,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = danger),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier.weight(0.95f).height(46.dp),
                        ) { Text("拒绝", maxLines = 1) }
                        Button(
                            onClick = { onApproveOnce(activeItem.token) },
                            enabled = !busy && activeItem.canActDecision,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = mint, contentColor = Color(0xFF0D1017)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier.weight(1.2f).height(46.dp),
                        ) {
                            if (busy) {
                                CircularProgressIndicator(Modifier.size(16.dp), color = Color(0xFF0D1017), strokeWidth = 2.dp)
                            } else {
                                Text("同意一次", maxLines = 1, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        OutlinedButton(
                            onClick = { modifyExpandedForKey = itemKey },
                            enabled = !busy && activeItem.canStartModifyReject,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = accent),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier.weight(0.95f).height(46.dp),
                        ) { Text("修改", maxLines = 1) }
                    }
                }
            }

            AnimatedVisibility(visible = showModifyPanel) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(surfaceHigh.copy(alpha = 0.72f))
                        .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "两步修改：先拒绝原操作，确认后再手动发送新要求",
                        color = amber,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    val inputEditable = activeItem.phase != QuickApprovalPhase.SUBMITTING &&
                        activeItem.phase != QuickApprovalPhase.MODIFY_SENDING_PROMPT &&
                        activeItem.phase != QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED
                    OutlinedTextField(
                        value = activeItem.draftInstruction,
                        onValueChange = { next -> onUpdateDraft(activeItem.token, next) },
                        enabled = inputEditable,
                        label = { Text("输入新的执行要求") },
                        placeholder = { Text("例如：先只检查差异，不要直接修改文件") },
                        minLines = 2,
                        maxLines = 5,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = textPrimary,
                            unfocusedTextColor = textPrimary,
                            disabledTextColor = textMuted,
                            focusedContainerColor = Color(0xFF0E131D),
                            unfocusedContainerColor = Color(0xFF0E131D),
                            disabledContainerColor = surfaceHigh,
                            cursorColor = accent,
                            focusedBorderColor = accent,
                            unfocusedBorderColor = stroke,
                            disabledBorderColor = stroke,
                            focusedLabelColor = accent,
                            unfocusedLabelColor = textMuted,
                            focusedPlaceholderColor = textMuted,
                            unfocusedPlaceholderColor = textMuted,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (activeItem.phase == QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(amber.copy(alpha = 0.12f))
                                .clickable {
                                    onSetVerifiedNotExecuted(activeItem.token, !activeItem.userVerifiedNotExecuted)
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = activeItem.userVerifiedNotExecuted,
                                onCheckedChange = { checked ->
                                    onSetVerifiedNotExecuted(activeItem.token, checked)
                                },
                                colors = CheckboxDefaults.colors(checkedColor = amber),
                            )
                            Text(
                                "已核实原操作未执行（仅勾选后可手动发送新要求）",
                                color = textPrimary,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (activeItem.canStartModifyReject) {
                            TextButton(
                                onClick = { modifyExpandedForKey = null },
                                modifier = Modifier.height(44.dp),
                            ) { Text("取消", color = textMuted) }
                            Button(
                                onClick = { onRejectForModify(activeItem.token, activeItem.draftInstruction) },
                                enabled = activeItem.draftInstruction.trim().isNotEmpty(),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = danger, contentColor = Color(0xFF0D1017)),
                                modifier = Modifier.weight(1f).height(44.dp),
                            ) { Text("先拒绝原操作", maxLines = 1, fontWeight = FontWeight.SemiBold) }
                        } else if (activeItem.phase == QuickApprovalPhase.SUBMITTING) {
                            Box(
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CircularProgressIndicator(Modifier.size(16.dp), color = amber, strokeWidth = 2.dp)
                                    Text("正在提交拒绝…", color = amber, fontSize = 13.sp)
                                }
                            }
                        } else if (activeItem.phase == QuickApprovalPhase.MODIFY_SENDING_PROMPT) {
                            Box(
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CircularProgressIndicator(Modifier.size(16.dp), color = accent, strokeWidth = 2.dp)
                                    Text("正在提交新要求…", color = accent, fontSize = 13.sp)
                                }
                            }
                        } else if (activeItem.phase == QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED) {
                            Text(
                                "新要求已提交（电脑尚未确认执行）",
                                color = accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            )
                        } else {
                            Button(
                                onClick = { onSendModifyPrompt(activeItem.token, activeItem.draftInstruction) },
                                enabled = activeItem.canSendModifyPrompt,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF0D1017)),
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                            ) {
                                Text(
                                    if (activeItem.phase == QuickApprovalPhase.MODIFY_PROMPT_FAILED) "重试发送新要求" else "发送新要求",
                                    maxLines = 1,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { onOpenApp(activeItem.token.sessionId, activeItem.token.hostId) },
                ) { Text("打开应用核对", color = textMuted, fontSize = 12.sp) }
                TextButton(onClick = onDismiss) {
                    Text("收起", color = accent, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun MetaRow(
    label: String,
    value: String,
    labelColor: Color,
    valueColor: Color,
    mono: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, color = labelColor, fontSize = 12.sp, modifier = Modifier.width(34.dp))
        Text(
            value,
            color = valueColor,
            fontSize = 12.sp,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun WhaleStatusBadge(
    ringColor: Color,
    animate: Boolean,
    showConfirmedCheck: Boolean,
) {
    val settleRippleScale = remember { Animatable(1f) }
    val settleRippleAlpha = remember { Animatable(0f) }
    val checkScale = remember { Animatable(if (showConfirmedCheck) 1f else 0f) }

    LaunchedEffect(showConfirmedCheck, animate) {
        if (showConfirmedCheck) {
            if (!animate) {
                settleRippleAlpha.snapTo(0f)
                settleRippleScale.snapTo(1f)
                checkScale.snapTo(1f)
            } else {
                settleRippleScale.snapTo(1.25f)
                settleRippleAlpha.snapTo(0.4f)
                settleRippleScale.animateTo(0.95f, tween(220, easing = FastOutSlowInEasing))
                settleRippleAlpha.animateTo(0f, tween(160, easing = LinearEasing))
                checkScale.snapTo(0.4f)
                checkScale.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
            }
        } else {
            checkScale.snapTo(0f)
        }
    }

    val floatY: Float
    val tilt: Float
    val rippleScale: Float
    val rippleAlpha: Float
    if (animate && !showConfirmedCheck) {
        val transition = rememberInfiniteTransition(label = "whale")
        floatY = transition.animateFloat(
            initialValue = 1.5f,
            targetValue = -2.5f,
            animationSpec = infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "float",
        ).value
        tilt = transition.animateFloat(
            initialValue = -3f,
            targetValue = 3f,
            animationSpec = infiniteRepeatable(tween(1900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "tilt",
        ).value
        rippleScale = transition.animateFloat(
            initialValue = 0.85f,
            targetValue = 1.45f,
            animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart),
            label = "rScale",
        ).value
        rippleAlpha = transition.animateFloat(
            initialValue = 0.45f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart),
            label = "rAlpha",
        ).value
    } else {
        floatY = 0f
        tilt = 0f
        rippleScale = settleRippleScale.value
        rippleAlpha = settleRippleAlpha.value
    }

    Box(
        modifier = Modifier.size(46.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (rippleAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .scale(rippleScale)
                    .alpha(rippleAlpha)
                    .clip(CircleShape)
                    .border(1.5.dp, ringColor, CircleShape),
            )
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(ringColor.copy(alpha = 0.16f))
                .border(1.dp, ringColor.copy(alpha = 0.55f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (showConfirmedCheck && checkScale.value > 0.05f) {
                Icon(
                    imageVector = MatIcons.Rounded.Check,
                    contentDescription = "电脑已确认",
                    tint = ringColor,
                    modifier = Modifier.size(22.dp).scale(checkScale.value),
                )
            } else {
                Image(
                    painter = painterResource(id = R.drawable.ic_launcher_whale_fg),
                    contentDescription = "鲸尾状态",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .graphicsLayer { translationY = floatY }
                        .rotate(tilt),
                )
            }
        }
    }
}
