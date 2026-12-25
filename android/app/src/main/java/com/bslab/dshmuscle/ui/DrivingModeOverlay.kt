package com.bslab.dshmuscle.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.bslab.dshmuscle.data.DrivingBriefEngine
import com.bslab.dshmuscle.data.HostRequest
import com.bslab.dshmuscle.data.NumberedChoiceDocument
import com.bslab.dshmuscle.data.VoiceRecorder
import com.bslab.dshmuscle.data.formatChoicePayload
import com.bslab.dshmuscle.data.stripLeadingRecommendedTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * 全屏盲操「开车语音简报模式」视图：
 * - 上半屏大字展示 60–120 字口语简报（以及待审批/编号选项快捷大色块）；
 * - 下半屏超大按住说话区：播报中轻点即打断，按住说话松手自动转写并直接审批/选号/续聊；
 * - 进入期间保持屏幕常亮，退出后无缝回到完整聊天页，长文原文完整保留。
 */
@Composable
fun DrivingModeOverlay(
    sessionTitle: String,
    running: Boolean,
    speaking: Boolean,
    briefLoading: Boolean,
    transcribing: Boolean,
    briefText: String,
    lastHeard: String,
    speechRate: Float,
    pendingApproval: HostRequest.Approval?,
    pendingQuestion: HostRequest.Ask? = null,
    choiceDoc: NumberedChoiceDocument?,
    approveCountdownSec: Int,
    onExit: () -> Unit,
    onCycleRate: () -> Unit,
    onReplay: () -> Unit,
    onReadFull: () -> Unit,
    onStopSpeak: () -> Unit,
    onCancelApproveCountdown: () -> Unit,
    onApproveNow: () -> Unit,
    onDenyNow: () -> Unit,
    onAnswerQuestion: (List<Triple<String, List<String>, String?>>, String) -> Unit = { _, _ -> },
    onDeclineQuestion: () -> Unit = {},
    onPickChoice: (payloadText: String, echo: String) -> Unit,
    onVoiceRecorded: (ByteArray) -> Unit,
    onError: (String) -> Unit,
) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val haptics = LocalHaptics.current
    val scope = rememberCoroutineScope()
    val recorder = remember { VoiceRecorder() }
    var recording by remember { mutableStateOf(false) }
    var cancelReady by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val cancelThresholdPx = with(density) { 72.dp.toPx() }

    val latestSpeaking by rememberUpdatedState(speaking)
    val latestOnStopSpeak by rememberUpdatedState(onStopSpeak)
    val latestOnVoiceRecorded by rememberUpdatedState(onVoiceRecorded)
    val latestOnError by rememberUpdatedState(onError)

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) latestOnError("请授予麦克风权限才能在开车模式下语音回复")
    }

    // 开车期间保持常亮，退出自动恢复
    DisposableEffect(context) {
        val window = context.findActivity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            runCatching { recorder.cancel() }
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    BackHandler { onExit() }

    val statusLabel = when {
        recording && cancelReady -> "松手取消录音"
        recording -> "正在听你说话…"
        transcribing -> "正在识别并执行…"
        approveCountdownSec > 0 -> "${approveCountdownSec} 秒后自动批准"
        pendingApproval != null -> "待你口头审批"
        pendingQuestion != null -> "待你语音回答提问"
        briefLoading -> "正在提炼口播简报…"
        speaking -> "语音播报中（点下方可打断）"
        running -> "电脑正在处理中…"
        else -> "开车模式就绪 · 按住下方说话"
    }
    val statusColor = when {
        recording && cancelReady -> p.danger
        recording -> p.accent
        approveCountdownSec > 0 -> p.amber
        pendingApproval != null -> p.amber
        pendingQuestion != null -> p.amber
        speaking -> p.mint
        running || briefLoading || transcribing -> p.accent
        else -> p.muted
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.ink)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 顶栏：模式状态 + 语速 + 退出
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(statusColor.copy(alpha = 0.16f))
                    .border(1.dp, statusColor.copy(alpha = 0.35f), CircleShape)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Icon(Icons.driving, null, tint = statusColor, modifier = Modifier.size(18.dp))
                Text(
                    statusLabel,
                    color = statusColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(p.cardHigh)
                    .border(1.dp, p.stroke, CircleShape)
                    .clickable { haptics?.tick(); onCycleRate() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                val rateLabel = when {
                    speechRate >= 1.25f -> "1.3x"
                    speechRate >= 1.08f -> "1.15x"
                    else -> "1.0x"
                }
                Text(rateLabel, color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(p.cardHigh)
                    .border(1.dp, p.stroke, CircleShape)
                    .clickable { haptics?.tick(); onExit() }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text("退出", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        // 高危审批 2 秒语音防误触倒计时条（点一下立刻取消）
        if (approveCountdownSec > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(p.danger.copy(alpha = 0.22f))
                    .border(1.5.dp, p.danger, RoundedCornerShape(16.dp))
                    .clickable { haptics?.tick(); onCancelApproveCountdown() }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "听到「同意」，${approveCountdownSec} 秒后批准本次操作",
                    color = p.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "点此取消",
                    color = p.danger,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // 上半区：大字号车内口播简报卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1.05f)
                .clip(RoundedCornerShape(22.dp))
                .background(p.cardHigh)
                .border(1.dp, p.stroke, RoundedCornerShape(22.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    sessionTitle.ifBlank { "当前会话" },
                    color = p.muted,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (briefLoading && briefText.isBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp, color = p.accent)
                        Text("正在提炼口语简报…", color = p.text, fontSize = 20.sp, lineHeight = 30.sp)
                    }
                } else {
                    Text(
                        text = briefText.ifBlank {
                            if (running) "电脑正在干活，完成后会自动把简明结论念给你听。"
                            else "按住下方大按钮直接说话；助手回复后会自动提炼成几句口语简报念给你听。"
                        },
                        color = p.text,
                        fontSize = 21.sp,
                        lineHeight = 32.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            if (lastHeard.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "刚才你说：$lastHeard",
                    color = p.accent,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 上下文大色块快捷操作（待审批 / 待回答提问 / 编号选项）
        if (pendingApproval != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(58.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.danger.copy(alpha = 0.2f))
                        .border(1.5.dp, p.danger.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
                        .clickable { haptics?.tick(); onDenyNow() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("拒绝", color = p.danger, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    modifier = Modifier
                        .weight(1.3f)
                        .height(58.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.mint.copy(alpha = 0.22f))
                        .border(1.5.dp, p.mint.copy(alpha = 0.8f), RoundedCornerShape(16.dp))
                        .clickable { haptics?.tick(); onApproveNow() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("同意执行", color = p.mint, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else if (pendingQuestion != null && pendingQuestion.questions.isNotEmpty()) {
            val questions = pendingQuestion.questions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .height(52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.danger.copy(alpha = 0.18f))
                        .border(1.5.dp, p.danger.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                        .clickable { haptics?.tick(); onDeclineQuestion() }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (questions.size == 1) "跳过" else "跳过提问", color = p.danger, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                if (questions.size == 1) {
                    val q = questions[0]
                    q.options.take(4).forEachIndexed { idx, opt ->
                        val rec = DrivingBriefEngine.isQuestionOptionRecommended(opt)
                        val bg = if (rec) p.accent.copy(alpha = 0.22f) else p.cardHigh
                        val bd = if (rec) p.accent else p.stroke
                        val lbl = stripLeadingRecommendedTag(opt.label).take(14)
                        Box(
                            modifier = Modifier
                                .height(52.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(bg)
                                .border(1.4.dp, bd, RoundedCornerShape(14.dp))
                                .clickable {
                                    haptics?.tick()
                                    onAnswerQuestion(
                                        listOf(Triple(q.id, listOf(opt.label), null)),
                                        "已选第${idx + 1}项并提交",
                                    )
                                }
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "[${idx + 1}] $lbl" + if (rec) " · 推荐" else "",
                                color = p.text,
                                fontSize = 16.sp,
                                fontWeight = if (rec) FontWeight.Bold else FontWeight.SemiBold,
                            )
                        }
                    }
                } else {
                    val defaultAnswers = questions.mapNotNull { q ->
                        val rec = DrivingBriefEngine.pickRecommendedQuestionOption(q) ?: return@mapNotNull null
                        Triple(q.id, listOf(rec.label), null)
                    }
                    if (defaultAnswers.size == questions.size) {
                        Box(
                            modifier = Modifier
                                .height(52.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(p.accent.copy(alpha = 0.22f))
                                .border(1.5.dp, p.accent, RoundedCornerShape(14.dp))
                                .clickable {
                                    haptics?.tick()
                                    onAnswerQuestion(defaultAnswers, "已按推荐选项提交")
                                }
                                .padding(horizontal = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("按首项/推荐一键提交", color = p.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else if (choiceDoc != null && choiceDoc.hasChoices) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (choiceDoc.groups.size == 1) {
                    val g = choiceDoc.groups[0]
                    g.options.take(4).forEach { opt ->
                        val bg = if (opt.recommended) p.accent.copy(alpha = 0.22f) else p.cardHigh
                        val bd = if (opt.recommended) p.accent else p.stroke
                        val lbl = stripLeadingRecommendedTag(opt.label).take(12)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(bg)
                                .border(1.2.dp, bd, RoundedCornerShape(14.dp))
                                .clickable {
                                    haptics?.tick()
                                    val payload = formatChoicePayload(listOf(g), mapOf(g.id to listOf(opt.marker)))
                                    onPickChoice(payload, "已选第${opt.marker}项")
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            Text(
                                "[${opt.marker}] $lbl" + if (opt.recommended) " · 推荐" else "",
                                color = p.text,
                                fontSize = 15.sp,
                                fontWeight = if (opt.recommended) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                } else {
                    val selections = LinkedHashMap<String, List<String>>()
                    choiceDoc.groups.forEach { g ->
                        val rec = g.options.firstOrNull { it.recommended } ?: g.options.firstOrNull()
                        if (rec != null) selections[g.id] = listOf(rec.marker)
                    }
                    if (selections.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(p.accent.copy(alpha = 0.22f))
                                .border(1.5.dp, p.accent, RoundedCornerShape(14.dp))
                                .clickable {
                                    haptics?.tick()
                                    val payload = formatChoicePayload(choiceDoc.groups, selections)
                                    onPickChoice(payload, "已按推荐方案提交")
                                }
                                .padding(horizontal = 18.dp, vertical = 12.dp),
                        ) {
                            Text("一键按推荐方案提交（或直接说「按推荐的做」）", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // 下半区：超大盲操按住说话区（占约 42% 屏幕高度）
        val padColor = when {
            recording && cancelReady -> p.danger
            recording -> p.accent
            transcribing -> p.accent.copy(alpha = 0.55f)
            speaking -> p.mint.copy(alpha = 0.25f)
            else -> p.accent.copy(alpha = 0.18f)
        }
        val padBorder = when {
            recording && cancelReady -> p.danger
            recording -> p.accent
            speaking -> p.mint
            else -> p.accent.copy(alpha = 0.6f)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.95f)
                .clip(RoundedCornerShape(28.dp))
                .background(padColor)
                .border(2.dp, padBorder, RoundedCornerShape(28.dp))
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (latestSpeaking) {
                            latestOnStopSpeak()
                        }
                        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                        if (!hasMic) {
                            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            waitForUpOrCancellation()
                            return@awaitEachGesture
                        }
                        val started = runCatching {
                            recorder.start { autoWav ->
                                scope.launch {
                                    recording = false
                                    cancelReady = false
                                    if (recorder.lastRecordingWasAllZeroSilence) {
                                        latestOnError("未录到声音，请检查麦克风或蓝牙通话状态")
                                    } else {
                                        latestOnVoiceRecorded(autoWav)
                                    }
                                }
                            }
                        }.isSuccess
                        if (!started) {
                            latestOnError("无法启动麦克风")
                            waitForUpOrCancellation()
                            return@awaitEachGesture
                        }
                        recording = true
                        cancelReady = false
                        haptics?.tick()
                        val startY = down.position.y
                        var cancelled = false
                        while (true) {
                            val ev = awaitPointerEvent()
                            val change = ev.changes.firstOrNull { it.id == down.id } ?: ev.changes.firstOrNull()
                            if (change == null) {
                                cancelled = true
                                break
                            }
                            val dy = change.position.y - startY
                            val wantCancel = dy < -cancelThresholdPx
                            if (wantCancel != cancelReady) cancelReady = wantCancel
                            if (!change.pressed) {
                                cancelled = cancelReady
                                break
                            }
                        }
                        recording = false
                        cancelReady = false
                        if (!cancelled && recorder.didAutoStopDeliver()) {
                            return@awaitEachGesture
                        }
                        if (cancelled) {
                            scope.launch { withContext(Dispatchers.IO) { runCatching { recorder.cancel() } } }
                        } else {
                            scope.launch {
                                val wav = withContext(Dispatchers.IO) { runCatching { recorder.stopAndBuildWav() }.getOrNull() }
                                if (wav == null) {
                                    // 短按仅用于打断播报，不弹报错
                                    if (!latestSpeaking) latestOnError("按住说话，松手直接发送")
                                } else if (recorder.lastRecordingWasAllZeroSilence) {
                                    latestOnError("未录到声音，请检查麦克风或蓝牙通话状态")
                                } else {
                                    latestOnVoiceRecorded(wav)
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(horizontal = 24.dp),
            ) {
                Icon(
                    imageVector = Icons.mic,
                    contentDescription = "按住说话",
                    tint = if (recording) Color.White else p.text,
                    modifier = Modifier.size(48.dp),
                )
                Text(
                    text = when {
                        recording && cancelReady -> "松开手指 · 取消发送"
                        recording -> "松开发送 · 上滑取消"
                        transcribing -> "识别中，即将自动执行…"
                        pendingApproval != null -> "按住说「同意 / 拒绝 / 怎么改」"
                        pendingQuestion != null -> "按住说「选 1」或直接说出你的回答"
                        choiceDoc?.hasChoices == true -> "按住说「选 1 / 按推荐的做」"
                        speaking -> "轻点打断播报 · 按住直接说话"
                        else -> "按住直接说话 · 松手免点发送"
                    },
                    color = if (recording) Color.White else p.text,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = if (recording) "支持说：同意、继续、选 1、重播、听全文、退出开车模式"
                    else "无需盯着屏幕 · 说完自动转写并执行",
                    color = if (recording) Color.White.copy(alpha = 0.85f) else p.muted,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }

        // 底栏：重播 / 听全文 / 停播
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DrivingBottomPill(Icons.replay, "重播简报", Modifier.weight(1f)) {
                haptics?.tick()
                onReplay()
            }
            DrivingBottomPill(Icons.volumeUp, "读全文", Modifier.weight(1f)) {
                haptics?.tick()
                onReadFull()
            }
            DrivingBottomPill(Icons.volumeOff, if (speaking) "停播" else "静音", Modifier.weight(1f)) {
                haptics?.tick()
                onStopSpeak()
            }
        }
    }
}

@Composable
private fun DrivingBottomPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    Row(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(p.cardHigh)
            .border(1.dp, p.stroke, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = p.text, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}
