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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.bslab.dshmuscle.data.ApprovalRisk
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

/** One question on the driving screen, whichever way the computer asked it. */
private class DriveQuestion(val id: String, val title: String, val options: List<DriveOption>)

private class DriveOption(val key: String, val label: String, val recommended: Boolean)

/**
 * 全屏盲操「开车语音简报模式」视图：
 * - 上半屏大字展示口语简报，等你决定的事把每个选项完整列出，不截断、不替你选；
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
    muted: Boolean = false,
    onToggleMute: () -> Unit = {},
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

    val wide = LocalWindowLayout.current.let { it.isCompactHeight || it.widthDp > it.heightDp }
    val deciding = pendingApproval != null || pendingQuestion?.questions?.isNotEmpty() == true || choiceDoc?.hasChoices == true

    val statusLabel = when {
        recording && cancelReady -> "松手取消"
        recording -> "正在听"
        transcribing -> "正在识别"
        approveCountdownSec > 0 -> "$approveCountdownSec 秒后批准"
        pendingApproval != null -> "等你批准"
        pendingQuestion != null -> "等你回答"
        briefLoading -> "正在整理要点"
        speaking -> "正在播报"
        running -> "电脑正在处理"
        muted -> "已静音"
        else -> "可以说话了"
    }
    val statusColor = when {
        recording && cancelReady -> p.danger
        approveCountdownSec > 0 || pendingApproval != null || pendingQuestion != null -> p.amber
        speaking || running || recording || transcribing || briefLoading -> p.mint
        else -> p.muted
    }

    val topBar: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (speaking || running || recording || transcribing) WaterRipple(width = 34.dp, color = statusColor)
            else Dot(statusColor, size = 9)
            Text(statusLabel, style = MaterialTheme.typography.titleMedium, color = if (statusColor == p.muted) p.text2 else statusColor, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            SoftButton(
                when {
                    speechRate >= 1.25f -> "快"
                    speechRate >= 1.08f -> "适中"
                    else -> "慢"
                },
                onCycleRate,
                icon = Icons.gauge,
                height = 48.dp,
            )
            SoftButton("退出", onExit, height = 48.dp)
        }
    }

    val body: @Composable ColumnScope.() -> Unit = {
        // 高危审批 2 秒语音防误触倒计时条（点一下立刻取消）
        if (approveCountdownSec > 0) {
            Row(
                Modifier.fillMaxWidth().clip(Radius.medium).background(p.dangerSoft).clickable { haptics?.tick(); onCancelApproveCountdown() }.padding(horizontal = 18.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("听到「同意」，$approveCountdownSec 秒后批准", fontSize = 18.fsp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.weight(1f))
                Text("点这里取消", fontSize = 18.fsp, fontWeight = FontWeight.SemiBold, color = p.danger)
            }
        }
        Text(sessionTitle.ifBlank { "当前会话" }, style = MaterialTheme.typography.bodyMedium, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            when {
                briefText.isNotBlank() -> briefText
                briefLoading -> "正在整理要点…"
                running -> "电脑正在干活，做完会把结论念给你听。"
                else -> "按住下面说话就行，电脑回复后会把要点念给你听。"
            },
            fontSize = 23.fsp,
            lineHeight = 35.fsp,
            fontWeight = FontWeight.Medium,
            color = p.text,
        )
        if (lastHeard.isNotBlank()) {
            Text("刚才你说：$lastHeard", style = MaterialTheme.typography.bodyLarge, color = p.accent, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }

        val approval = pendingApproval
        val ask = pendingQuestion?.takeIf { it.questions.isNotEmpty() }
        when {
            approval != null -> {
                val report = remember(approval.tool, approval.reason) { ApprovalRisk.analyze(approval.tool, approval.reason) }
                Text(
                    riskText(approval.reason, report, p.danger, p.dangerSoft),
                    style = MaterialTheme.typography.bodyLarge,
                    color = p.text,
                    modifier = Modifier.fillMaxWidth().background(p.cardHigh, Radius.medium).padding(horizontal = 16.dp, vertical = 14.dp),
                )
            }
            ask != null -> Decisions(
                key = ask.eventId,
                questions = ask.questions.map { q ->
                    DriveQuestion(q.id, q.question, q.options.map { DriveOption(it.label, questionOptionLabel(it.label), DrivingBriefEngine.isQuestionOptionRecommended(it)) })
                },
                onSubmit = { picks, echo -> onAnswerQuestion(ask.questions.map { q -> Triple(q.id, listOfNotNull(picks[q.id]), null) }, echo) },
                onSkip = onDeclineQuestion,
            )
            choiceDoc != null && choiceDoc.hasChoices -> Decisions(
                key = choiceDoc.hashCode().toString(),
                questions = choiceDoc.choiceGroups.map { g ->
                    DriveQuestion(g.id, g.title, g.options.map { DriveOption(it.marker, stripLeadingRecommendedTag(it.label), it.recommended) })
                },
                onSubmit = { picks, echo -> onPickChoice(formatChoicePayload(choiceDoc.choiceGroups, picks.mapValues { listOf(it.value) }), echo) },
                onSkip = null,
            )
        }
    }

    val approvalButtons: @Composable () -> Unit = {
        pendingApproval?.let { req ->
            val armed = rememberArmed(req.eventId)
            val report = remember(req) { ApprovalRisk.analyze(req.tool, req.reason) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Stays next to the buttons: the dangerous part of a long command may be scrolled out of view.
                report.top?.let { risk ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.warning, null, tint = p.danger, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(9.dp))
                        Text(risk.notice, style = MaterialTheme.typography.titleMedium, color = p.danger)
                    }
                }
                ApprovalButtons(risky = report.risky, busy = false, height = 64.dp, onAnswer = { allow -> if (armed) { if (allow) onApproveNow() else onDenyNow() } })
            }
        }
    }

    val pad: @Composable (Modifier) -> Unit = { m ->
        val tone = when {
            recording && cancelReady -> p.danger
            else -> null
        }
        Box(
            m
                .clip(RoundedCornerShape(28.dp))
                .let { if (tone != null) it.background(tone) else it.drawBehind { drawHeroLight(p.hero) } }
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
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (recording || speaking) WaterRipple(width = 150.dp, color = Color.White.copy(alpha = 0.7f))
                    Icon(if (speaking && !recording) Icons.volumeUp else Icons.mic, null, tint = Color.White, modifier = Modifier.size(46.dp))
                }
                Text(
                    when {
                        recording && cancelReady -> "松手取消"
                        recording -> "松手发送，上滑取消"
                        transcribing -> "正在识别"
                        speaking -> "轻点打断，按住说话"
                        else -> "按住说话"
                    },
                    fontSize = 23.fsp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
                Text(
                    when {
                        pendingApproval != null -> "可以说：同意、拒绝，或者怎么改"
                        pendingQuestion != null || choiceDoc?.hasChoices == true -> "可以说：选 1、按推荐的做，或直接回答"
                        else -> "可以说：继续、重播、听全文、退出开车模式"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }

    val controls: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftButton("重播", onReplay, Modifier.weight(1f), icon = Icons.replay, height = 52.dp)
            SoftButton("全文", onReadFull, Modifier.weight(1f), icon = Icons.volumeUp, height = 52.dp)
            if (speaking) SoftButton("停", onStopSpeak, Modifier.weight(1f), icon = Icons.stop, height = 52.dp)
            else SoftButton(if (muted) "取消静音" else "静音", onToggleMute, Modifier.weight(1f), tone = if (muted) Tone.Wait else Tone.Neutral, icon = if (muted) null else Icons.volumeOff, height = 52.dp)
        }
    }

    Box(Modifier.fillMaxSize().background(p.ink).statusBarsPadding().navigationBarsPadding().padding(horizontal = 18.dp, vertical = 10.dp)) {
        if (wide) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1.25f).fillMaxHeight()) {
                    topBar()
                    Column(Modifier.weight(1f).fadeEdges(bottom = 20.dp).verticalScroll(rememberScrollState()).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = body)
                    approvalButtons()
                }
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    pad(Modifier.fillMaxWidth().weight(1f))
                    controls()
                }
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                topBar()
                Column(
                    Modifier.weight(if (deciding) 2.1f else 1.35f).fadeEdges(bottom = 20.dp).verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = body,
                )
                approvalButtons()
                pad(Modifier.fillMaxWidth().weight(1f))
                controls()
            }
        }
    }
}

/**
 * Every option in full, one per line. A single question answers with one tap; with several, the
 * recommended ones are pre-ticked where they exist and nothing is sent until all are visible and set.
 */
@Composable
private fun Decisions(
    key: String,
    questions: List<DriveQuestion>,
    onSubmit: (Map<String, String>, String) -> Unit,
    onSkip: (() -> Unit)?,
) {
    val p = LocalPalette.current
    val armed = rememberArmed(key)
    val single = questions.size == 1
    val picks = remember(key) {
        mutableStateMapOf<String, String>().apply {
            if (!single) questions.forEach { q -> q.options.firstOrNull { it.recommended }?.let { put(q.id, it.key) } }
        }
    }
    questions.forEachIndexed { index, q ->
        if (!single || q.title.isNotBlank()) {
            Text(q.title.ifBlank { "第 ${index + 1} 题" }, fontSize = 18.fsp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.padding(top = if (index > 0) 8.dp else 0.dp))
        }
        q.options.forEachIndexed { i, opt ->
            val marker = opt.key.takeIf { it.length <= 2 } ?: "${i + 1}"
            ChoiceRow(
                marker = marker,
                label = opt.label,
                recommended = opt.recommended,
                highlightRecommended = single,
                selected = !single && picks[q.id] == opt.key,
                modifier = Modifier.padding(vertical = 1.dp),
            ) {
                if (!armed) return@ChoiceRow
                if (single) onSubmit(mapOf(q.id to opt.key), "已选第${marker}项") else picks[q.id] = opt.key
            }
        }
    }
    if (!single) {
        val left = questions.count { picks[it.id] == null }
        SoftButton(
            if (left > 0) "还差 $left 题" else "就这样提交",
            { if (armed) onSubmit(picks.toMap(), "已提交你的选择") },
            Modifier.fillMaxWidth(),
            tone = Tone.Primary,
            enabled = left == 0,
            height = 60.dp,
        )
    }
    if (onSkip != null) TextAction("跳过这个问题", { if (armed) onSkip() }, color = p.text2)
    Spacer(Modifier.height(4.dp).width(1.dp))
}
