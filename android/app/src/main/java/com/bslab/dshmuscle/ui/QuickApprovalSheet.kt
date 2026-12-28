package com.bslab.dshmuscle.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.R
import com.bslab.dshmuscle.data.ApprovalCopy
import com.bslab.dshmuscle.data.ApprovalRisk
import com.bslab.dshmuscle.data.ApprovalToken
import com.bslab.dshmuscle.data.QuickApprovalFeedState
import com.bslab.dshmuscle.data.QuickApprovalItem
import com.bslab.dshmuscle.data.QuickApprovalPhase
import com.bslab.dshmuscle.data.QuickApprovalPolicy

/**
 * Approval panel shown over other apps by the non-exported [com.bslab.dshmuscle.NotificationConfirmActivity].
 * Same wording, order and full text as in a chat. A check mark appears ONLY when the computer has
 * explicitly confirmed the receipt; there is no "always allow" here.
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
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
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
    val item = selection.activeItem
    LaunchedEffect(item?.token?.stableKey(), startInModifyMode, initialTokenKey) {
        val key = item?.token?.stableKey()
        if (initialTokenKey == null && selectedKey == null && key != null) selectedKey = key
        if (initialTokenKey != null && key != null && startInModifyMode && modifyExpandedForKey == null) {
            modifyExpandedForKey = key
        }
    }
    LightStatusBarIcons(active = true)

    Box(
        Modifier
            .fillMaxSize()
            .background(scrimColor())
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss)
            .statusBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        DockPanel(Modifier.widthIn(max = 600.dp).heightIn(max = (layout.heightDp * 0.92f).dp).pointerInput(Unit) {}) {
            when {
                // Fail-closed: no detail and no decision while the phone is locked.
                !unlocked -> {
                    SheetHead("解锁后才能看", "锁屏时不显示电脑要做什么，也不能批准。", Icons.lock, onDismiss)
                    TwoButtons("关闭", onDismiss, "去解锁", onRequestUnlock)
                }
                !feed.hasActiveConsumer || !feed.linkOnline || selection.isInvalidTarget || item == null -> {
                    val (title, body) = when {
                        !feed.hasActiveConsumer -> "先打开应用" to "应用没有在运行，这里没法核对，也没法提交。"
                        !feed.linkOnline -> "和电脑断开了" to "打开应用重新连上后，再看这一项还要不要批。"
                        selection.isInvalidTarget -> "这一项已经失效" to "可能已经处理、撤回，或者连接换过了。为免批错，这里不会自动跳到别的待办。"
                        else -> "没有要批准的事" to "电脑现在没有在等你。"
                    }
                    SheetHead(title, body, Icons.info, onDismiss)
                    TwoButtons("关闭", onDismiss, "打开应用", { onOpenApp(null, feed.hostId) })
                }
                else -> ActiveApproval(
                    item = item,
                    feed = feed,
                    // A finished or expired choice must never pass a tap on to the next request.
                    queue = if (initialTokenKey == null && selection.listItems.any { it.token != item.token }) selection.listItems else emptyList(),
                    animate = !reducedMotion,
                    modifying = modifyExpandedForKey == item.token.stableKey(),
                    onSelect = { selectedKey = it },
                    onModifying = { open -> modifyExpandedForKey = if (open) item.token.stableKey() else null },
                    onApproveOnce = onApproveOnce,
                    onDeny = onDeny,
                    onRejectForModify = onRejectForModify,
                    onUpdateDraft = onUpdateDraft,
                    onSetVerifiedNotExecuted = onSetVerifiedNotExecuted,
                    onSendModifyPrompt = onSendModifyPrompt,
                    onRefresh = onRefresh,
                    onOpenApp = { onOpenApp(item.token.sessionId, item.token.hostId) },
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun SheetHead(title: String, body: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = p.accent, modifier = Modifier.size(23.dp))
        Spacer(Modifier.width(12.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = p.text, modifier = Modifier.weight(1f))
        IconBtn(Icons.close, "关闭", onDismiss, tint = p.text2, size = 40.dp, iconSize = 19.dp)
    }
    Text(body, style = MaterialTheme.typography.bodyMedium, color = p.text2, modifier = Modifier.padding(top = 6.dp, bottom = 18.dp))
}

@Composable
private fun TwoButtons(quiet: String, onQuiet: () -> Unit, main: String, onMain: () -> Unit, mainEnabled: Boolean = true, mainTone: Tone = Tone.Primary) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SoftButton(quiet, onQuiet, Modifier.weight(1f))
        SoftButton(main, onMain, Modifier.weight(1f), tone = mainTone, enabled = mainEnabled)
    }
}

private fun phaseLabel(phase: QuickApprovalPhase): String? = when (phase) {
    QuickApprovalPhase.IDLE -> null
    QuickApprovalPhase.SUBMITTING -> "正在提交"
    QuickApprovalPhase.CONFIRMED -> "电脑已确认"
    QuickApprovalPhase.SUBMITTED_UNCONFIRMED -> "已提交，电脑还没确认"
    QuickApprovalPhase.FAILED -> "没处理成功"
    QuickApprovalPhase.MODIFY_REJECT_CONFIRMED -> "原来的操作已拒绝"
    QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED -> "拒绝已提交，电脑还没确认"
    QuickApprovalPhase.MODIFY_SENDING_PROMPT -> "正在发新要求"
    QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED -> "新要求已提交"
    QuickApprovalPhase.MODIFY_PROMPT_FAILED -> "新要求没发出去"
    QuickApprovalPhase.EXPIRED_OR_GONE -> "已失效"
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ActiveApproval(
    item: QuickApprovalItem,
    feed: QuickApprovalFeedState,
    queue: List<QuickApprovalItem>,
    animate: Boolean,
    modifying: Boolean,
    onSelect: (String) -> Unit,
    onModifying: (Boolean) -> Unit,
    onApproveOnce: (ApprovalToken) -> Unit,
    onDeny: (ApprovalToken) -> Unit,
    onRejectForModify: (ApprovalToken, String) -> Unit,
    onUpdateDraft: (ApprovalToken, String) -> Unit,
    onSetVerifiedNotExecuted: (ApprovalToken, Boolean) -> Unit,
    onSendModifyPrompt: (ApprovalToken, String) -> Unit,
    onRefresh: () -> Unit,
    onOpenApp: () -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val phase = item.phase
    val key = item.token.stableKey()
    val report = remember(item.tool, item.reason) { ApprovalRisk.analyze(item.tool, item.reason) }
    val armed = rememberArmed(key)
    val confirmed = phase == QuickApprovalPhase.CONFIRMED
    val waiting = phase == QuickApprovalPhase.IDLE || phase == QuickApprovalPhase.SUBMITTING ||
        phase == QuickApprovalPhase.SUBMITTED_UNCONFIRMED || phase == QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED ||
        phase == QuickApprovalPhase.MODIFY_SENDING_PROMPT
    val stateColor = when (phase) {
        QuickApprovalPhase.CONFIRMED -> p.mint
        QuickApprovalPhase.MODIFY_REJECT_CONFIRMED, QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED -> p.accent
        QuickApprovalPhase.FAILED, QuickApprovalPhase.MODIFY_PROMPT_FAILED, QuickApprovalPhase.EXPIRED_OR_GONE -> p.danger
        else -> p.amber
    }
    val modifyPanel = modifying || phase == QuickApprovalPhase.MODIFY_REJECT_CONFIRMED ||
        phase == QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED || phase == QuickApprovalPhase.MODIFY_SENDING_PROMPT ||
        phase == QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED || phase == QuickApprovalPhase.MODIFY_PROMPT_FAILED
    BackHandler(enabled = modifyPanel && item.canStartModifyReject) { onModifying(false) }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        WhaleStatusBadge(ringColor = stateColor, animate = animate && (waiting || confirmed), showConfirmedCheck = confirmed)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (phase == QuickApprovalPhase.IDLE || phase == QuickApprovalPhase.SUBMITTING) ApprovalCopy.headline(item.tool) else phaseLabel(phase).orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                color = if (confirmed) p.mint else p.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOf(item.hostName.ifBlank { feed.hostName }, item.sessionTitle).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "当前会话" },
                style = MaterialTheme.typography.bodySmall,
                color = p.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconBtn(Icons.refresh, "刷新", onRefresh, tint = p.text2, size = 40.dp, iconSize = 18.dp)
        IconBtn(Icons.close, "关闭", onDismiss, tint = p.text2, size = 40.dp, iconSize = 19.dp)
    }

    Column(
        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (queue.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                queue.forEachIndexed { idx, entry ->
                    val entryKey = entry.token.stableKey()
                    val on = entryKey == key
                    Text(
                        "${idx + 1}. ${entry.sessionTitle.ifBlank { "待批" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (on) p.accent else p.text2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 180.dp).clip(CircleShape).background(if (on) p.tint else p.cardHigh).clickable { onSelect(entryKey) }.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
        if (!feed.lastNotice.isNullOrBlank()) NoticeBar(feed.lastNotice, tone = Tone.Wait, lines = 6)
        ApprovalDetail(item.tool, item.reason, report, (layout.heightDp * if (layout.isCompactHeight || modifyPanel) 0.24f else 0.36f).dp)
        if (!item.statusNote.isNullOrBlank()) {
            NoticeBar(
                item.statusNote,
                tone = when (phase) {
                    QuickApprovalPhase.CONFIRMED -> Tone.Soft
                    QuickApprovalPhase.FAILED, QuickApprovalPhase.MODIFY_PROMPT_FAILED, QuickApprovalPhase.EXPIRED_OR_GONE -> Tone.Danger
                    else -> Tone.Wait
                },
                lines = 6,
            )
        }
        AnimatedVisibility(visible = modifyPanel) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("先拒绝这一步，等电脑确认后，再把新要求发过去。", style = MaterialTheme.typography.bodySmall, color = p.text2)
                ModifyField(
                    value = item.draftInstruction,
                    onChange = { onUpdateDraft(item.token, it) },
                    enabled = phase != QuickApprovalPhase.SUBMITTING && phase != QuickApprovalPhase.MODIFY_SENDING_PROMPT && phase != QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED,
                )
                if (phase == QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED) {
                    Row(
                        Modifier.fillMaxWidth().clip(Radius.medium).background(p.amberSoft).clickable { onSetVerifiedNotExecuted(item.token, !item.userVerifiedNotExecuted) }.padding(end = 14.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = item.userVerifiedNotExecuted,
                            onCheckedChange = { onSetVerifiedNotExecuted(item.token, it) },
                            colors = CheckboxDefaults.colors(checkedColor = p.amber, uncheckedColor = p.amber, checkmarkColor = p.amberSoft),
                        )
                        Text("我看过了，原来的操作没有执行（勾上才能发新要求）", style = MaterialTheme.typography.bodySmall, color = p.text)
                    }
                }
            }
        }
    }
    Spacer(Modifier.padding(top = 14.dp))

    when {
        modifyPanel && item.canStartModifyReject ->
            TwoButtons("返回", { onModifying(false) }, "先拒绝这一步", { if (armed) onRejectForModify(item.token, item.draftInstruction) }, item.draftInstruction.isNotBlank(), Tone.Danger)
        modifyPanel && (phase == QuickApprovalPhase.SUBMITTING || phase == QuickApprovalPhase.MODIFY_SENDING_PROMPT) ->
            SoftButton(if (phase == QuickApprovalPhase.SUBMITTING) "正在拒绝" else "正在发送", {}, Modifier.fillMaxWidth(), busy = true)
        modifyPanel && phase != QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED ->
            SoftButton(
                if (phase == QuickApprovalPhase.MODIFY_PROMPT_FAILED) "再发一次" else "发送新要求",
                { onSendModifyPrompt(item.token, item.draftInstruction) },
                Modifier.fillMaxWidth(),
                tone = Tone.Primary,
                enabled = item.canSendModifyPrompt,
            )
        phase == QuickApprovalPhase.IDLE || phase == QuickApprovalPhase.FAILED || phase == QuickApprovalPhase.SUBMITTING ->
            ApprovalButtons(
                risky = report.risky,
                busy = phase == QuickApprovalPhase.SUBMITTING,
                onAnswer = { allow -> if (armed) (if (allow) onApproveOnce(item.token) else onDeny(item.token)) },
            )
        else -> SoftButton("好", onDismiss, Modifier.fillMaxWidth())
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        if (!modifyPanel && item.canStartModifyReject) TextAction("拒绝并换个要求", { onModifying(true) }, icon = Icons.edit) else Spacer(Modifier.width(1.dp))
        TextAction("打开应用看", onOpenApp, color = p.text2)
    }
}

@Composable
private fun ModifyField(value: String, onChange: (String) -> Unit, enabled: Boolean) {
    val p = LocalPalette.current
    val style = MaterialTheme.typography.bodyLarge.copy(color = if (enabled) p.text else p.text2, lineHeight = 23.fsp)
    Box(Modifier.fillMaxWidth().heightIn(min = 76.dp).clip(Radius.medium).background(p.cardHigh).padding(horizontal = 16.dp, vertical = 13.dp)) {
        if (value.isEmpty()) Text("新的要求，例如：先只检查差异，不要改文件", style = style, color = p.muted)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            enabled = enabled,
            maxLines = 5,
            textStyle = style,
            cursorBrush = SolidColor(p.accent),
            modifier = Modifier.fillMaxWidth(),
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

    val p = LocalPalette.current
    Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        if (rippleAlpha > 0.01f) {
            Box(Modifier.size(42.dp).scale(rippleScale).alpha(rippleAlpha).clip(CircleShape).border(1.5.dp, ringColor, CircleShape))
        }
        Box(Modifier.size(42.dp).clip(CircleShape).drawBehind { drawHeroLight(p.hero) }, contentAlignment = Alignment.Center) {
            if (showConfirmedCheck && checkScale.value > 0.05f) {
                Icon(Icons.check, "电脑已确认", tint = Color(0xFF62D2C6), modifier = Modifier.size(23.dp).scale(checkScale.value))
            } else {
                Image(
                    painter = painterResource(id = R.drawable.whale_tail),
                    contentDescription = null,
                    modifier = Modifier.size(30.dp).graphicsLayer { translationY = floatY }.rotate(tilt),
                )
            }
        }
    }
}
