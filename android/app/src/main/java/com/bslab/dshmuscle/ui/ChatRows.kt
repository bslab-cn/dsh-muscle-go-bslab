package com.bslab.dshmuscle.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import android.os.SystemClock
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.data.ChatItem
import com.bslab.dshmuscle.data.ChatHtmlRefs
import com.bslab.dshmuscle.data.ChatImageRefs
import com.bslab.dshmuscle.data.HostRequest
import com.bslab.dshmuscle.data.NumberedChoicesParser
import com.bslab.dshmuscle.data.TodoItem
import com.bslab.dshmuscle.data.TurnTelemetry
import com.bslab.dshmuscle.data.formatCompactTokens
import com.bslab.dshmuscle.data.formatDurationMs
import com.bslab.dshmuscle.data.formatSpeed
import com.bslab.dshmuscle.data.isAudioFileName
import com.bslab.dshmuscle.data.isVideoFileName
import com.bslab.dshmuscle.data.stripLeadingRecommendedTag
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale

private val BubbleUser = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)
private val BubbleBot = RoundedCornerShape(6.dp, 20.dp, 20.dp, 20.dp)

@Composable
fun ChatRow(
    item: ChatItem,
    conciseMode: Boolean = false,
    speakingKey: String? = null,
    fullQuoteText: String? = null,
    onCopied: () -> Unit = {},
    onQuote: (String) -> Unit = {},
    onQuoteSelection: (String) -> Unit = {},
    onSelectionHold: (Boolean) -> Unit = {},
    onOpenFile: (String) -> Unit = {},
    onToggleSpeak: (String, String) -> Unit = { _, _ -> },
    onExportCard: (String) -> Unit = {},
    onTranslateReasoning: (suspend (String) -> String?)? = null,
) {
    when (item) {
        is ChatItem.User -> {
            val cleanUser = item.copy(text = com.bslab.dshmuscle.data.DrivingBriefEngine.stripDrivingPromptHint(item.text))
            UserBubble(cleanUser, onCopied, onQuote)
        }
        is ChatItem.Assistant -> {
            val visibleText = com.bslab.dshmuscle.data.DrivingBriefEngine.stripVoiceBriefMarkup(item.text)
            AssistantBubble(
                text = visibleText,
                reasoning = if (conciseMode) "" else item.reasoning,
                streaming = false,
                interrupted = item.interrupted,
                speaking = speakingKey == item.key,
                telemetry = if (conciseMode) null else item.telemetry,
                fullQuoteText = fullQuoteText?.ifBlank { visibleText } ?: visibleText,
                onCopied = onCopied,
                onQuote = onQuote,
                onQuoteSelection = onQuoteSelection,
                onSelectionHold = onSelectionHold,
                onOpenFile = onOpenFile,
                onToggleSpeak = { onToggleSpeak(item.key, visibleText) },
                onExportCard = { onExportCard(visibleText) },
                onTranslateReasoning = onTranslateReasoning,
            )
        }
        is ChatItem.Draft -> AssistantBubble(
            text = com.bslab.dshmuscle.data.DrivingBriefEngine.stripVoiceBriefMarkup(item.text),
            reasoning = if (conciseMode) "" else item.reasoning,
            streaming = true,
            tool = if (conciseMode) null else item.tool,
            streamStartedAtMs = item.startedAtMs,
            streamFirstTokenAtMs = item.firstTokenAtMs,
            streamEstTokens = item.estimatedOutputTokens,
            onCopied = onCopied,
            onQuoteSelection = onQuoteSelection,
            onSelectionHold = onSelectionHold,
            onOpenFile = onOpenFile,
            onTranslateReasoning = onTranslateReasoning,
        )
        is ChatItem.Tool -> ToolCard(item)
        is ChatItem.Outcome -> OutcomeNote(item)
        is ChatItem.Command -> CommandCard(item, onCopied = onCopied, onOpenFile = onOpenFile)
        is ChatItem.Deliverable -> {
            val htmlRef = if (LocalChatHtml.current != null) ChatHtmlRefs.deliverableRef(item) else null
            val imageRef = if (LocalChatImages.current != null) ChatImageRefs.imageDeliverableRef(item) else null
            when {
                htmlRef != null -> ChatHtmlCard(htmlRef.path, htmlRef.label, item.key) { onOpenFile(item.path) }
                imageRef != null -> ChatImageBubble(listOf(imageRef))
                else -> DeliverableCard(item, onOpenFile)
            }
        }
    }
}

@Composable
private fun DeliverableCard(item: ChatItem.Deliverable, onOpenFile: (String) -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.card)
            .border(1.dp, p.accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .clickable { onOpenFile(item.path) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.file, null, tint = p.accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(item.title, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text("下载打开", style = MaterialTheme.typography.labelMedium, color = p.accent)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UserBubble(item: ChatItem.User, onCopied: () -> Unit, onQuote: (String) -> Unit) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val clipboard = LocalClipboardManager.current
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Box {
            Column(
                Modifier
                    .widthIn(max = LocalWindowLayout.current.userBubbleMaxWidthDp.dp)
                    .alpha(if (item.pending) 0.6f else 1f)
                    // Avoid `.clip(BubbleUser)` (asymmetric RoundedCornerShape -> Outline.Generic Path
                    // hit-test collapses at y >= 8192px in Compose 1.7 / Skia Path.op).
                    .background(p.userBubble.copy(alpha = glass.userBubbleAlpha), BubbleUser)
                    .let { if (glass.active) it.border(1.dp, glass.glassBorderBrush(p), BubbleUser) else it }
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                        onLongClick = { if (item.text.isNotBlank()) menu = true },
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.End,
            ) {
                if (item.images > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.image, null, tint = p.onUserBubble, modifier = Modifier.size(16.dp))
                        Text("${item.images} 张图片", style = MaterialTheme.typography.labelMedium, color = p.onUserBubble)
                    }
                    if (item.files.isNotEmpty() || item.text.isNotEmpty()) Spacer(Modifier.height(4.dp))
                }
                if (item.files.isNotEmpty()) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        horizontalAlignment = Alignment.End,
                    ) {
                        item.files.forEach { fileName ->
                            val icon = when {
                                isAudioFileName(fileName) -> Icons.mic
                                isVideoFileName(fileName) -> Icons.video
                                else -> Icons.file
                            }
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(p.onUserBubble.copy(alpha = 0.14f))
                                    .padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(icon, null, tint = p.onUserBubble, modifier = Modifier.size(14.dp))
                                Text(
                                    fileName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = p.onUserBubble,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (item.text.isNotEmpty()) Spacer(Modifier.height(4.dp))
                }
                if (item.text.isNotEmpty()) Text(item.text, style = MaterialTheme.typography.bodyLarge, color = p.onUserBubble)
                if (item.pending) Text("发送中…", style = MaterialTheme.typography.labelMedium, color = p.onUserBubble.copy(alpha = 0.7f))
                else if (item.queued) Text("已排队", style = MaterialTheme.typography.labelMedium, color = p.onUserBubble.copy(alpha = 0.75f))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = p.cardHigh) {
                MenuRow(Icons.copy, "复制消息") {
                    menu = false
                    clipboard.setText(AnnotatedString(item.text))
                    onCopied()
                }
                MenuRow(Icons.quote, "引用回复") {
                    menu = false
                    onQuote(formatQuote(item.text))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AssistantBubble(
    text: String,
    reasoning: String,
    streaming: Boolean,
    interrupted: Boolean = false,
    tool: String? = null,
    speaking: Boolean = false,
    telemetry: TurnTelemetry? = null,
    streamStartedAtMs: Long = 0L,
    streamFirstTokenAtMs: Long? = null,
    streamEstTokens: Int = 0,
    fullQuoteText: String = text,
    onCopied: () -> Unit = {},
    onQuote: (String) -> Unit = {},
    onQuoteSelection: (String) -> Unit = {},
    onSelectionHold: (Boolean) -> Unit = {},
    onOpenFile: (String) -> Unit = {},
    onToggleSpeak: () -> Unit = {},
    onExportCard: () -> Unit = {},
    onTranslateReasoning: (suspend (String) -> String?)? = null,
) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val haptics = LocalHaptics.current
    val clipboard = LocalClipboardManager.current
    // 选字期间固定流式正文快照，避免文本增长/重排让选区错位；结束后恢复最新文本。
    val latestText by rememberUpdatedState(text)
    val latestFullQuote by rememberUpdatedState(fullQuoteText)
    val latestOnQuote by rememberUpdatedState(onQuote)
    var frozenText by remember { mutableStateOf<String?>(null) }
    var bubbleSelectionHold by remember { mutableStateOf(false) }
    var reasoningHold by remember { mutableStateOf(false) }
    val anyHoldNow by rememberUpdatedState(bubbleSelectionHold || reasoningHold)
    var childHandledAtMs by remember { mutableLongStateOf(0L) }
    val shownText = if (streaming) frozenText ?: text else text
    // Pure reasoning block (streaming or completed): render directly as a clean single scrolling box without double borders.
    if (text.isBlank() && reasoning.isNotBlank() && !interrupted) {
        ReasoningBox(
            text = reasoning,
            live = streaming,
            streamStartedAtMs = streamStartedAtMs,
            streamFirstTokenAtMs = streamFirstTokenAtMs,
            streamEstTokens = streamEstTokens,
            onCopied = onCopied,
            onQuote = if (!streaming) { raw -> onQuote(fullQuoteText.ifBlank { raw }) } else null,
            onQuoteSelection = onQuoteSelection,
            onHoldChange = onSelectionHold,
            onTranslateReasoning = onTranslateReasoning,
        )
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            // Avoid `.clip(BubbleBot)` (asymmetric RoundedCornerShape): Compose 1.7 converts
            // non-simple RoundRects into `Outline.Generic(Path)`, whose `isInPath` hit-test
            // intersects a 0.01px probe rect via Skia `Path.op` and fails at y >= 8192px,
            // silently dropping all link/pill/selection touches in tall replies.
            .background(p.card.copy(alpha = glass.aiBubbleAlpha), BubbleBot)
            .let {
                if (streaming) it.border(1.dp, p.accent.copy(alpha = 0.35f), BubbleBot)
                else it.border(1.dp, glass.glassBorderBrush(p), BubbleBot)
            }
            .let { if (!streaming) it.animateContentSize() else it }
            .let { mod ->
                if (!streaming && fullQuoteText.isNotBlank()) {
                    mod.pointerInput(fullQuoteText) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Main)
                            val timeout = viewConfiguration.longPressTimeoutMillis + 60L
                            val slop = viewConfiguration.touchSlop
                            val ended = withTimeoutOrNull(timeout) {
                                var done = false
                                while (!done) {
                                    val c = awaitPointerEvent(PointerEventPass.Main).changes.firstOrNull { it.id == down.id }
                                    when {
                                        c == null -> done = true
                                        !c.pressed -> done = true
                                        c.isConsumed -> done = true
                                        (c.position - down.position).getDistance() > slop -> done = true
                                    }
                                }
                                true
                            }
                            if (ended == null && !anyHoldNow && childHandledAtMs < down.uptimeMillis) {
                                haptics?.click()
                                latestOnQuote(latestFullQuote)
                            }
                        }
                    }
                } else {
                    mod
                }
            }
            .padding(11.dp),
    ) {
        if (reasoning.isNotBlank()) {
            ReasoningBox(
                text = reasoning,
                live = streaming && text.isEmpty(),
                streamStartedAtMs = streamStartedAtMs,
                streamFirstTokenAtMs = streamFirstTokenAtMs,
                streamEstTokens = streamEstTokens,
                onCopied = onCopied,
                onQuote = if (!streaming) { raw ->
                    childHandledAtMs = SystemClock.uptimeMillis()
                    onQuote(fullQuoteText.ifBlank { raw })
                } else null,
                onQuoteSelection = onQuoteSelection,
                onHoldChange = { holding ->
                    reasoningHold = holding
                    onSelectionHold(holding || bubbleSelectionHold)
                },
                onTranslateReasoning = onTranslateReasoning,
            )
            if (text.isNotEmpty()) Spacer(Modifier.height(10.dp))
        }
        if (shownText.isNotEmpty()) {
            Markdown(
                shownText,
                p.text,
                onCopied = onCopied,
                onOpenFile = onOpenFile,
                imagePreviews = !streaming,
                attachmentSourceText = if (!streaming && fullQuoteText.isNotBlank()) fullQuoteText else shownText,
                selectionWrapper = { content ->
                    ReplySelectionHost(
                        onCopied = onCopied,
                        onQuoteSelection = onQuoteSelection,
                        onHoldChange = { holding ->
                            bubbleSelectionHold = holding
                            frozenText = if (holding && streaming) latestText else null
                            onSelectionHold(holding || reasoningHold)
                        },
                        onUnhandledLongPress = if (!streaming && fullQuoteText.isNotBlank()) {
                            {
                                childHandledAtMs = SystemClock.uptimeMillis()
                                onQuote(fullQuoteText)
                            }
                        } else null,
                        content = content,
                    )
                },
            )
        }
        if (streaming && frozenText != null) {
            Text(
                "选字中，结束选字后显示最新内容",
                style = MaterialTheme.typography.labelMedium,
                color = p.muted,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else if (streaming) {
            LiveStreamFooter(
                statusText = when {
                    tool != null -> preparingToolLabel(tool)
                    text.isEmpty() && reasoning.isNotEmpty() -> "思考中"
                    text.isEmpty() -> "等待模型"
                    else -> "输出中"
                },
                startedAtMs = streamStartedAtMs,
                firstTokenAtMs = streamFirstTokenAtMs,
                estimatedTokens = streamEstTokens,
                topPadding = if (text.isEmpty() && reasoning.isEmpty()) 0.dp else 8.dp,
            )
        }
        if (interrupted) Text("（已中断）", style = MaterialTheme.typography.labelMedium, color = p.amber, modifier = Modifier.padding(top = 6.dp))
        if (!streaming && text.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            haptics?.tick()
                            clipboard.setText(AnnotatedString(text))
                            onCopied()
                        }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.copy, "复制", tint = p.muted, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("复制", style = MaterialTheme.typography.labelMedium, color = p.muted)
                }
                Row(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onQuote(fullQuoteText.ifBlank { text }) }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.quote, "引用", tint = p.muted, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("选段引用", style = MaterialTheme.typography.labelMedium, color = p.muted)
                }
                Row(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            haptics?.tick()
                            onToggleSpeak()
                        }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.mic, "朗读", tint = if (speaking) p.accent else p.muted, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (speaking) "停止" else "朗读", style = MaterialTheme.typography.labelMedium, color = if (speaking) p.accent else p.muted)
                }
                Row(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            haptics?.tick()
                            onExportCard()
                        }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.image, "长图", tint = p.muted, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("长图", style = MaterialTheme.typography.labelMedium, color = p.muted)
                }
            }
        }
        if (!streaming && telemetry != null && telemetry.hasMetrics) {
            Spacer(Modifier.height(6.dp))
            TurnTelemetryPill(telemetry)
        }
    }
}

@Composable
private fun LiveStreamFooter(
    statusText: String,
    startedAtMs: Long,
    firstTokenAtMs: Long?,
    estimatedTokens: Int,
    topPadding: androidx.compose.ui.unit.Dp,
) {
    val p = LocalPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = topPadding),
    ) {
        Cursor()
        Spacer(Modifier.width(8.dp))
        Text(
            statusText,
            style = MaterialTheme.typography.labelMedium,
            color = p.muted,
        )
        Spacer(Modifier.weight(1f))
        LiveStreamRateText(
            startedAtMs = startedAtMs,
            firstTokenAtMs = firstTokenAtMs,
            estimatedTokens = estimatedTokens,
        )
    }
}

@Composable
private fun LiveStreamRateText(
    startedAtMs: Long,
    firstTokenAtMs: Long?,
    estimatedTokens: Int,
    trailingSpacer: Boolean = false,
) {
    val p = LocalPalette.current
    val liveLabel = rememberLiveStreamLabel(
        active = true,
        startedAtMs = startedAtMs,
        firstTokenAtMs = firstTokenAtMs,
        estimatedTokens = estimatedTokens,
    )
    if (!liveLabel.isNullOrBlank()) {
        Text(
            liveLabel,
            fontFamily = Mono,
            fontSize = 11.sp,
            color = p.muted,
            maxLines = 1,
            softWrap = false,
        )
        if (trailingSpacer) Spacer(Modifier.width(4.dp))
    }
}

@Composable
private fun rememberLiveStreamLabel(
    active: Boolean,
    startedAtMs: Long,
    firstTokenAtMs: Long?,
    estimatedTokens: Int,
): String? {
    if (!active || startedAtMs <= 0L) return null
    var nowMs by remember(startedAtMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(active, startedAtMs) {
        while (active) {
            nowMs = System.currentTimeMillis()
            delay(250L)
        }
    }
    val elapsedMs = (nowMs - startedAtMs).coerceAtLeast(0L)
    val genElapsedMs = firstTokenAtMs?.let { (nowMs - it).coerceAtLeast(0L) } ?: 0L
    val elapsedStr = String.format(Locale.US, "%.1fs", elapsedMs / 1000.0)
    return if (firstTokenAtMs != null && estimatedTokens >= 4 && genElapsedMs >= 400L) {
        val tps = (estimatedTokens * 1000.0 / genElapsedMs).coerceAtMost(9999.0)
        "~${formatSpeed(tps)} · $elapsedStr"
    } else {
        elapsedStr
    }
}

@Composable
private fun TurnTelemetryPill(t: TurnTelemetry) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    var expanded by rememberSaveable(t.turn ?: -1, t.totalTokens, t.genDurationMs, t.totalDurationMs) {
        mutableStateOf(false)
    }
    val cacheColor = t.cacheHitPercent?.let { pct ->
        when {
            pct >= 80 -> p.mint
            pct >= 40 -> p.amber
            else -> p.muted
        }
    } ?: p.muted

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(p.cardHigh.copy(alpha = 0.62f))
            .border(1.dp, p.stroke.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
            .animateContentSize(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable {
                    haptics?.tick()
                    expanded = !expanded
                }
                .padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                var hasPrev = false
                fun sep() = hasPrev
                t.tokensPerSec?.let { tps ->
                    Text(
                        "⚡ ${formatSpeed(tps)}",
                        fontFamily = Mono,
                        fontSize = 11.sp,
                        color = p.accent,
                        maxLines = 1,
                        softWrap = false,
                    )
                    hasPrev = true
                }
                t.cacheHitPercent?.let { pct ->
                    if (sep()) Text("·", fontFamily = Mono, fontSize = 11.sp, color = p.muted.copy(alpha = 0.6f))
                    Text(
                        "🎯 缓存 $pct%",
                        fontFamily = Mono,
                        fontSize = 11.sp,
                        color = cacheColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                    hasPrev = true
                }
                if (t.totalTokens > 0L) {
                    if (sep()) Text("·", fontFamily = Mono, fontSize = 11.sp, color = p.muted.copy(alpha = 0.6f))
                    Text(
                        "${formatCompactTokens(t.totalTokens)} tok",
                        fontFamily = Mono,
                        fontSize = 11.sp,
                        color = p.muted,
                        maxLines = 1,
                        softWrap = false,
                    )
                    hasPrev = true
                }
                if (t.displayDurationMs > 0L) {
                    if (sep()) Text("·", fontFamily = Mono, fontSize = 11.sp, color = p.muted.copy(alpha = 0.6f))
                    Text(
                        formatDurationMs(t.displayDurationMs),
                        fontFamily = Mono,
                        fontSize = 11.sp,
                        color = p.muted,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                if (expanded) Icons.collapse else Icons.expand,
                contentDescription = if (expanded) "收起明细" else "展开明细",
                tint = p.muted,
                modifier = Modifier.size(14.dp),
            )
        }
        if (expanded) {
            HorizontalDivider(color = p.stroke.copy(alpha = 0.55f))
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 9.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                t.model?.takeIf { it.isNotBlank() }?.let { model ->
                    TelemetryKvRow("模型", model, p.text)
                }
                if (t.totalInputTokens > 0L) {
                    val parts = mutableListOf<String>()
                    parts += "新输入 ${formatCompactTokens(t.uncachedInputTokens)}"
                    if (t.cacheReadTokens > 0L || t.cacheWriteTokens > 0L) {
                        val hitSuffix = t.cacheHitPercent?.let { " ($it%)" }.orEmpty()
                        parts += "缓存命中 ${formatCompactTokens(t.cacheReadTokens)}$hitSuffix"
                    }
                    if (t.cacheWriteTokens > 0L) {
                        parts += "缓存写入 ${formatCompactTokens(t.cacheWriteTokens)}"
                    }
                    TelemetryKvRow("输入明细", parts.joinToString(" · "), p.text)
                }
                if (t.outputTokens > 0L) {
                    val outText = if (t.reasoningTokens > 0L) {
                        "${formatCompactTokens(t.outputTokens)}（含思考 ${formatCompactTokens(t.reasoningTokens)}）"
                    } else {
                        formatCompactTokens(t.outputTokens)
                    }
                    TelemetryKvRow("输出明细", outText, p.text)
                }
                t.tokensPerSec?.let { tps ->
                    TelemetryKvRow("生成速度", formatSpeed(tps), p.accent)
                }
                t.ttftMs?.let { ttft ->
                    TelemetryKvRow("首字延迟", formatDurationMs(ttft), p.text)
                }
                if (t.genDurationMs > 0L) {
                    TelemetryKvRow("模型生成", formatDurationMs(t.genDurationMs), p.text)
                }
                if (t.totalDurationMs > 0L) {
                    val waitMs = t.totalDurationMs - t.genDurationMs
                    val totalText = if (t.genDurationMs > 0L && waitMs >= 1_000L) {
                        "${formatDurationMs(t.totalDurationMs)}（含工具/等待 ${formatDurationMs(waitMs)}）"
                    } else {
                        formatDurationMs(t.totalDurationMs)
                    }
                    TelemetryKvRow(
                        "整轮总计",
                        totalText,
                        if (t.genDurationMs > 0L && waitMs >= 1_000L) p.amber else p.text,
                    )
                }
                if (t.steps > 0 || t.toolCalls > 0) {
                    val stepText = buildString {
                        if (t.steps > 0) append("${t.steps} 步")
                        if (t.toolCalls > 0) {
                            if (isNotEmpty()) append(" / ")
                            append("${t.toolCalls} 次工具")
                        }
                    }
                    TelemetryKvRow("执行步数", stepText, p.muted)
                }
            }
        }
    }
}

@Composable
private fun TelemetryKvRow(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = p.muted,
            modifier = Modifier.width(62.dp),
        )
        Text(
            value,
            fontFamily = Mono,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = valueColor,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun formatQuote(raw: String): String {
    val snippet = raw.trim().lines().take(3).joinToString("\n") { "> $it" }
    return "$snippet\n\n"
}

@Composable
private fun Cursor() {
    val p = LocalPalette.current
    val t = rememberInfiniteTransition(label = "cursor")
    val a by t.animateFloat(0.2f, 1f, infiniteRepeatable(tween(520), RepeatMode.Reverse), label = "a")
    Box(Modifier.size(width = 8.dp, height = 14.dp).alpha(a).clip(RoundedCornerShape(2.dp)).background(p.accent))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReasoningBox(
    text: String,
    live: Boolean,
    keyHint: String = "",
    streamStartedAtMs: Long = 0L,
    streamFirstTokenAtMs: Long? = null,
    streamEstTokens: Int = 0,
    onCopied: () -> Unit = {},
    onQuote: ((String) -> Unit)? = null,
    onQuoteSelection: ((String) -> Unit)? = null,
    onHoldChange: (Boolean) -> Unit = {},
    onTranslateReasoning: (suspend (String) -> String?)? = null,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val scope = rememberCoroutineScope()
    var open by rememberSaveable(keyHint.ifEmpty { text.take(32) }) { mutableStateOf(false) }
    var translated by remember(text) { mutableStateOf<String?>(null) }
    var showTranslated by remember(text) { mutableStateOf(false) }
    var translating by remember(text) { mutableStateOf(false) }
    var translateError by remember(text) { mutableStateOf<String?>(null) }
    val shownReasoningText = if (showTranslated && !translated.isNullOrBlank()) translated.orEmpty() else text
    val showBody = live || open
    val scroll = rememberScrollState()
    LaunchedEffect(text.length, live, showBody) {
        if (live && showBody) {
            scroll.scrollTo(scroll.maxValue)
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.cardHigh)
            .border(1.dp, if (live) p.amber.copy(alpha = 0.45f) else p.stroke, RoundedCornerShape(12.dp))
            .animateContentSize()
            .padding(horizontal = 11.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = { haptics?.tick(); open = !open },
                    onLongClick = if (onQuote != null && text.isNotBlank()) {
                        {
                            haptics?.click()
                            onQuote(shownReasoningText)
                        }
                    } else null,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (live) {
                CircularProgressIndicator(Modifier.size(13.dp), color = p.amber, strokeWidth = 1.8.dp)
            } else {
                Icon(Icons.thought, null, tint = p.amber, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.width(7.dp))
            Text(
                if (live) "正在思考…" else "思考过程",
                style = MaterialTheme.typography.labelMedium,
                color = p.text,
            )
            if (!showBody) {
                val preview = text.trim().lineSequence().firstOrNull()?.take(48).orEmpty()
                if (preview.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        preview,
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (live) {
                LiveStreamRateText(
                    startedAtMs = streamStartedAtMs,
                    firstTokenAtMs = streamFirstTokenAtMs,
                    estimatedTokens = streamEstTokens,
                    trailingSpacer = true,
                )
            }
            if (!live && onTranslateReasoning != null && text.isNotBlank()) {
                if (translating) {
                    CircularProgressIndicator(Modifier.size(12.dp), color = p.accent, strokeWidth = 1.6.dp)
                } else {
                    Text(
                        if (showTranslated && translated != null) "原文" else "译",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (showTranslated && translated != null) p.accent else p.muted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(p.card)
                            .clickable {
                                if (showTranslated && translated != null) {
                                    showTranslated = false
                                } else if (translated != null) {
                                    open = true
                                    showTranslated = true
                                } else {
                                    open = true
                                    translating = true
                                    translateError = null
                                    scope.launch {
                                        val res = runCatching { onTranslateReasoning(text) }.getOrNull()
                                        if (!res.isNullOrBlank()) {
                                            translated = res
                                            showTranslated = true
                                        } else {
                                            translateError = "翻译失败"
                                        }
                                        translating = false
                                    }
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.width(4.dp))
            }
            Icon(if (showBody) Icons.collapse else Icons.expand, null, tint = p.muted, modifier = Modifier.size(18.dp))
        }
        if (showBody) {
            Spacer(Modifier.height(6.dp))
            translateError?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = p.danger)
                Spacer(Modifier.height(4.dp))
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (open) 340.dp else 156.dp)
                    .verticalScroll(scroll),
            ) {
                if (onQuoteSelection != null) {
                    ReplySelectionHost(
                        onCopied = onCopied,
                        onQuoteSelection = onQuoteSelection,
                        onHoldChange = onHoldChange,
                        onUnhandledLongPress = if (!live && onQuote != null && shownReasoningText.isNotBlank()) {
                            { onQuote(shownReasoningText) }
                        } else null,
                    ) {
                        Text(
                            shownReasoningText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = p.muted,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    Text(
                        shownReasoningText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.muted,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private data class ResolvedTool(
    val displayName: String,
    val rawTool: String,
    val summary: String,
    val innerArgs: String,
    val isAgy: Boolean,
    val category: String = displayName,
    val failed: Boolean = false,
)

private fun String.toolKey() = substringAfterLast("__").substringAfterLast('/').trim().lowercase()

private fun preparingToolLabel(name: String) = when (name.toolKey()) {
    "omni_tool" -> "正在同步操作记录"
    "agy_tool", "" -> "准备下一步…"
    else -> "准备${friendlyToolLabel(name)}…"
}

private fun resolveToolStep(step: ChatItem.Tool): ResolvedTool {
    val name = step.name
    val arguments = step.arguments
    val root = runCatching { JSONObject(arguments) }.getOrNull()
    var realTool = name
    var inputObj: JSONObject? = root
    var isAgy = name.equals("agy_tool", ignoreCase = true)
    val isOmni = name.toolKey() == "omni_tool"

    if ((isOmni || isAgy) && root != null) {
        val innerTool = (root.opt("tool") as? String).orEmpty().trim()
        if (innerTool.isNotEmpty()) realTool = innerTool
        val rawInput = root.opt("input")
        inputObj = when (rawInput) {
            is JSONObject -> rawInput
            is String -> runCatching { JSONObject(rawInput) }.getOrNull()
            else -> null
        } ?: root
        // A recorded step can itself be a call through an MCP bridge.
        if (realTool.toolKey() in setOf("call_mcp_tool", "callmcptool", "mcptoolcall", "dynamictoolcall")) {
            val mcpTool = inputObj.optString("ToolName").ifBlank { inputObj.optString("tool_name") }
                .ifBlank { inputObj.optString("toolName") }.ifBlank { inputObj.optString("tool") }
            if (mcpTool.isNotBlank()) realTool = mcpTool
            val inner = inputObj.opt("Arguments") ?: inputObj.opt("arguments") ?: inputObj.opt("args")
            if (inner is JSONObject) inputObj = inner
            else if (inner is String) runCatching { JSONObject(inner) }.getOrNull()?.let { inputObj = it }
        }
    } else if (name.equals("run_code", ignoreCase = true) && root != null) {
        val code = root.optString("code")
        if (code.contains("tools['agy_tool']")) {
            isAgy = true
            val m = Regex("""replay recorded agy tool step \d+ \(([^)]+)\)""").find(code)
            if (m != null) realTool = m.groupValues[1].trim()
        }
    }

    val innerArgsStr = inputObj?.toString() ?: arguments
    if (isOmni) {
        val input = inputObj ?: JSONObject()
        val key = realTool.toolKey()
        val browser = realTool.contains("browseros", ignoreCase = true)
        val command = key in setOf("commandexecution", "exec_command", "run_command", "execute_command", "bash", "shell", "sh", "pwsh")
        val label = when {
            browser -> browserAction(key, input.optString("kind"))
            command -> commandAction(input.optString("command").ifBlank { input.optString("cmd") })
            else -> friendlyToolLabel(realTool)
        }
        val category = when {
            browser -> "网页操作"
            command -> "本机命令"
            else -> label
        }
        // Omni may return a successful replay containing an error from the original tool.
        val failed = step.failed || step.result?.startsWith("[工具返回异常 · ") == true ||
            (key == "commandexecution" && input.optInt("exitCode", 0) != 0)
        return ResolvedTool(label, realTool, recordedTarget(input), innerArgsStr, false, category, failed)
    }
    return ResolvedTool(friendlyToolLabel(realTool), realTool, extractToolSummary(inputObj, root, arguments),
        innerArgsStr, isAgy, failed = step.failed)
}

private fun browserAction(tool: String, kind: String) = when (if (tool == "act") kind.lowercase() else tool) {
    "snapshot" -> "读取网页"
    "screenshot" -> "网页截图"
    "run" -> "运行网页脚本"
    "navigate", "open", "new_page" -> "打开网页"
    "click", "dblclick" -> "点击网页"
    "hover" -> "悬停查看"
    "type", "fill" -> "填写网页"
    "scroll" -> "滚动网页"
    "upload" -> "上传文件"
    "download" -> "下载文件"
    "tabs", "list_pages" -> "查看标签页"
    else -> "操作网页"
}

// Describe the program without putting shell arguments, prompts or URLs on the card.
private val shellPrefix = Regex("""^(?:\S*/)?(?:bash|zsh|sh)\s+-[a-z]*c\s+['"]?""")
private val mediaProgram = Regex("""(?:^|[;\n]|&&|\|\|)\s*['"]?(?:[^\s;&|]*/)?(ffmpeg|ffprobe)['"]?(?=\s|$)""")

private fun commandAction(raw: String): String {
    val command = raw.take(2048).trimStart().replaceFirst(shellPrefix, "")
    return when (mediaProgram.find(command)?.groupValues?.get(1)) {
        "ffprobe" -> "查看媒体信息"
        "ffmpeg" -> if ("-frames:v " in command) "提取视频帧" else "处理音视频"
        else -> when (command.substringBefore(' ').substringAfterLast('/').trim('\'', '"')) {
            "ls", "tree" -> "查看目录"
            "cat", "head", "tail" -> "读取文件"
            "find", "fd" -> "查找文件"
            "grep", "rg" -> "搜索内容"
            "shasum", "sha256sum", "md5", "cmp" -> "校验文件"
            "python", "python3", "node" -> "运行脚本"
            "git" -> "版本管理"
            else -> "执行命令"
        }
    }
}

private fun recordedTarget(input: JSONObject): String {
    val paths = input.optJSONArray("paths")
    val changes = input.optJSONArray("changes")
    val first = paths?.optString(0)?.takeIf { it.isNotBlank() }
        ?: changes?.optJSONObject(0)?.optString("path")?.takeIf { it.isNotBlank() }
        ?: listOf("file_path", "path", "file", "TargetFile", "AbsolutePath")
            .firstNotNullOfOrNull { (input.opt(it) as? String)?.takeIf(String::isNotBlank) }
        ?: return ""
    val count = paths?.length() ?: changes?.length() ?: 1
    if ("://" in first || '\n' in first) return ""
    val file = first.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').take(60)
    return if (count > 1) "$file 等 $count 个文件" else file
}

private fun friendlyToolLabel(tool: String): String {
    val clean = tool.toolKey()
    return when (clean) {
        "omni_tool", "", "tool" -> "其他操作"
        "mcptoolcall", "dynamictoolcall", "call_mcp_tool" -> "调用外部工具"
        "filechange" -> "修改文件"
        "view_image", "viewimage" -> "查看图片"
        "imagegeneration", "image_gen", "agy_image" -> "生成图片"
        "read_file", "read", "view_file", "open_file" -> "读文件"
        "edit_file", "edit", "replace_file_content", "multi_replace_file_content", "apply_patch" -> "改文件"
        "write_file", "write", "write_to_file", "create_file" -> "写文件"
        "delete_file", "remove_file" -> "删文件"
        "commandexecution", "exec_command", "run_command", "execute_command", "bash", "sh", "shell", "pwsh" -> "执行命令"
        "grep_search", "grep", "search_file_content", "ops_grep" -> "搜索代码"
        "find_by_name", "glob", "search_files" -> "查找文件"
        "list_dir", "ls", "list_directory" -> "列目录"
        "search_web", "web_search", "websearch" -> "联网搜索"
        "web_fetch", "webfetch" -> "读取网页"
        "update_steps", "todo_write", "todowrite", "update_plan" -> "更新进度"
        "invoke_subagent" -> "子代理"
        "agy_tool" -> "AGY 工具"
        else -> clean.replace('_', ' ').take(22)
    }
}

private fun shortPath(raw: String): String {
    val cleaned = raw.trim().trimEnd('/')
    if (!cleaned.contains('/')) return cleaned
    val parts = cleaned.split('/').filter { it.isNotEmpty() }
    return if (parts.size <= 2) parts.joinToString("/") else parts.takeLast(2).joinToString("/")
}

private fun extractToolSummary(input: JSONObject?, root: JSONObject?, fallbackRaw: String): String {
    val sources = listOfNotNull(input, root)
    val textKeys = listOf(
        "toolSummary", "toolAction", "Description", "description",
        "CommandLine", "command", "cmd",
        "Query", "query", "pattern", "Pattern",
        "url", "Url", "Instruction", "instruction", "prompt", "Prompt",
    )
    for (src in sources) {
        for (k in textKeys) {
            val v = src.optString(k).trim()
            if (v.isNotEmpty()) return v.lineSequence().first().take(72)
        }
    }
    val pathKeys = listOf("Path", "TargetFile", "file_path", "path", "AbsolutePath", "DirectoryPath", "SearchPath")
    for (src in sources) {
        for (k in pathKeys) {
            val v = src.optString(k).trim()
            if (v.isNotEmpty()) return shortPath(v).take(72)
        }
    }
    if (root == null) return fallbackRaw.lineSequence().firstOrNull()?.take(60).orEmpty()
    return ""
}

/**
 * Groups consecutive tool calls into one unified scrolling activity box
 * (matching the thinking box rhythm: thinking -> tools box -> thinking -> tools box -> reply).
 */
@Composable
fun ToolGroupCard(
    tools: List<ChatItem.Tool>,
    pendingTool: String? = null,
    isActiveTail: Boolean = false,
) {
    if (tools.isEmpty() && pendingTool == null) return
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val groupKey = tools.firstOrNull()?.key ?: "pending-${pendingTool.orEmpty()}"
    var open by rememberSaveable(groupKey) { mutableStateOf<Boolean?>(null) }
    var expandedStepKey by remember(groupKey) { mutableStateOf<String?>(null) }

    val resolved = remember(tools) { tools.map { it to resolveToolStep(it) } }
    val hasOmni = tools.any { it.name.toolKey() == "omni_tool" } || pendingTool?.toolKey() == "omni_tool"
    val hasAgy = resolved.any { it.second.isAgy } || pendingTool.equals("agy_tool", ignoreCase = true)
    val failedCount = resolved.count { it.second.failed }
    val doneCount = resolved.count { (step, info) -> step.done || info.failed }
    val totalCount = tools.size + if (pendingTool != null) 1 else 0
    // The conversation can still be active after the last tool result has arrived.
    val running = doneCount < totalCount
    val tint = when {
        failedCount > 0 -> p.danger
        running -> p.amber
        else -> p.mint
    }
    val title = when {
        running && failedCount > 0 -> "处理中 · $doneCount/$totalCount 步 · $failedCount 步失败"
        running && hasOmni -> "处理中 · $doneCount/$totalCount 步"
        running && hasAgy -> "AGY 工具运行中（$doneCount/$totalCount）"
        running -> "工具运行中（$doneCount/$totalCount）"
        failedCount > 0 -> "共 $totalCount 步 · $failedCount 步失败"
        isActiveTail -> "$totalCount 步已完成 · 等待后续"
        hasOmni -> "已完成 $totalCount 步"
        tools.size == 1 -> resolved[0].second.displayName
        hasAgy -> "AGY 工具 · ${tools.size} 步"
        else -> "工具执行 · ${tools.size} 步"
    }
    val showBody = open ?: (running && !hasOmni)
    val overview = remember(resolved, pendingTool) {
        val current = resolved.lastOrNull { (step, info) -> !step.done && !info.failed }?.second
        when {
            current != null -> current.displayName
            pendingTool != null -> preparingToolLabel(pendingTool)
            resolved.size == 1 -> resolved.single().second.let { info ->
                listOf(info.displayName, info.summary).filter { it.isNotBlank() }.joinToString(" · ")
            }
            else -> {
                val counts = resolved.groupingBy { it.second.category }.eachCount()
                counts.entries.sortedByDescending { it.value }.take(3)
                    .joinToString(" · ") { (name, count) -> "$name $count 次" } +
                    if (counts.size > 3) " 等" else ""
            }
        }
    }
    val bodyScroll = rememberScrollState()
    LaunchedEffect(tools.size, tools.lastOrNull()?.done, pendingTool, showBody) {
        if (running && showBody && open == null && expandedStepKey == null) {
            bodyScroll.scrollTo(bodyScroll.maxValue)
        }
    }

    val glass = LocalGlassStyle.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.cardHigh.copy(alpha = if (glass.active) glass.cardAlpha else 1f))
            .let {
                if (running) it.border(1.dp, p.amber.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                else it.border(1.dp, glass.glassBorderBrush(p), RoundedCornerShape(12.dp))
            }
            .animateContentSize()
            .padding(horizontal = 11.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { haptics?.tick(); open = !showBody },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (running && failedCount == 0) {
                CircularProgressIndicator(Modifier.size(13.dp), color = tint, strokeWidth = 1.8.dp)
            } else {
                Icon(if (failedCount > 0) Icons.warning else Icons.tool, null, tint = tint, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.width(7.dp))
            if (hasOmni) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.labelMedium, color = if (failedCount > 0) p.danger else p.text)
                    if (!showBody && overview.isNotBlank()) {
                        Text(overview, style = MaterialTheme.typography.labelMedium, color = p.muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else {
                Text(title, style = MaterialTheme.typography.labelMedium, color = p.text)
                val lastSummary = resolved.lastOrNull()?.second?.let { info ->
                    info.summary.ifBlank { info.displayName }
                }.orEmpty()
                if (!showBody && lastSummary.isNotBlank() && lastSummary != title) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        lastSummary,
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
            Icon(if (showBody) Icons.collapse else Icons.expand, null, tint = p.muted, modifier = Modifier.size(18.dp))
        }

        if (showBody) {
            Spacer(Modifier.height(6.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (open == true) 360.dp else 176.dp)
                    .verticalScroll(bodyScroll),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                resolved.forEachIndexed { index, (step, info) ->
                    val stepTint = when {
                        info.failed -> p.danger
                        step.done -> p.mint
                        else -> p.amber
                    }
                    val stepOpen = expandedStepKey == step.key
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (stepOpen) p.card else p.card.copy(alpha = 0.45f))
                            .clickable { haptics?.tick(); expandedStepKey = if (stepOpen) null else step.key }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (step.done || info.failed) {
                                Dot(stepTint, size = 6)
                            } else {
                                CircularProgressIndicator(Modifier.size(11.dp), color = stepTint, strokeWidth = 1.6.dp)
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (hasOmni) "${index + 1}. ${info.displayName}" else info.displayName,
                                style = MaterialTheme.typography.labelMedium,
                                color = p.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (info.summary.isNotBlank()) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    info.summary,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = p.muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (info.failed) {
                                Spacer(Modifier.width(6.dp))
                                Text("失败", style = MaterialTheme.typography.labelMedium, color = p.danger)
                            }
                        }
                        AnimatedVisibility(stepOpen) {
                            Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                val diffLines = remember(info.rawTool, info.innerArgs, step.result) { extractDiffLines(info.rawTool, info.innerArgs, step.result) }
                                if (diffLines.isNotEmpty()) {
                                    DiffBox(diffLines)
                                } else {
                                    CodeBox("参数", prettyJson(info.innerArgs))
                                    step.result?.takeIf { it.isNotBlank() }?.let { CodeBox(if (info.failed) "错误" else "结果", it.take(6000)) }
                                }
                            }
                        }
                    }
                }
                if (pendingTool != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(p.card.copy(alpha = 0.45f))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(11.dp), color = p.amber, strokeWidth = 1.6.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            preparingToolLabel(pendingTool),
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolCard(item: ChatItem.Tool) = ToolGroupCard(listOf(item))

@Composable
private fun DiffBox(lines: List<String>) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.code).padding(10.dp)) {
        Text("改动对比", style = MaterialTheme.typography.labelMedium, color = p.muted)
        Spacer(Modifier.height(4.dp))
        Box(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                lines.forEach { line ->
                    val bg = when {
                        line.startsWith("+") && !line.startsWith("+++") -> p.mint.copy(alpha = 0.16f)
                        line.startsWith("-") && !line.startsWith("---") -> p.danger.copy(alpha = 0.16f)
                        line.startsWith("@@") -> p.accent.copy(alpha = 0.14f)
                        else -> androidx.compose.ui.graphics.Color.Transparent
                    }
                    val fg = when {
                        line.startsWith("+") && !line.startsWith("+++") -> p.mint
                        line.startsWith("-") && !line.startsWith("---") -> p.danger
                        line.startsWith("@@") -> p.accent
                        else -> p.text
                    }
                    Text(
                        line,
                        fontFamily = Mono,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = fg,
                        softWrap = false,
                        modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

private fun extractDiffLines(toolName: String, argsRaw: String, resultRaw: String?): List<String> {
    val lower = toolName.lowercase()
    if (!resultRaw.isNullOrBlank() && (resultRaw.contains("\n@@ ") || resultRaw.startsWith("@@ ") || resultRaw.contains("\n--- "))) {
        return resultRaw.lines().take(200)
    }
    if (lower.contains("edit") || lower.contains("patch") || lower.contains("replace")) {
        val o = runCatching { JSONObject(argsRaw) }.getOrNull() ?: return emptyList()
        val oldText = o.optString("Target").ifEmpty { o.optString("old_string").ifEmpty { o.optString("old_str") } }
        val newText = o.optString("Replacement").ifEmpty { o.optString("new_string").ifEmpty { o.optString("new_str") } }
        if (oldText.isNotEmpty() || newText.isNotEmpty()) {
            val out = mutableListOf<String>()
            val path = o.optString("Path").ifEmpty { o.optString("file_path").ifEmpty { o.optString("path") } }
            if (path.isNotBlank()) out += "@@ ${path.substringAfterLast('/')} @@"
            oldText.lines().take(60).forEach { out += "- $it" }
            newText.lines().take(60).forEach { out += "+ $it" }
            return out
        }
    }
    return emptyList()
}

@Composable
private fun CodeBox(label: String, text: String) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.code).padding(10.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = p.muted)
        Spacer(Modifier.height(4.dp))
        Box(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
            Text(
                text,
                fontFamily = Mono,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = p.text,
                softWrap = false,
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            )
        }
    }
}

private fun prettyJson(raw: String): String = runCatching { JSONObject(raw).toString(2) }.getOrDefault(raw)

@Composable
private fun OutcomeNote(item: ChatItem.Outcome) {
    val p = LocalPalette.current
    val color = if (item.error) p.danger else p.amber
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            item.text,
            style = MaterialTheme.typography.labelMedium,
            color = color,
            modifier = Modifier.clip(CircleShape).background(color.copy(alpha = 0.12f)).padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun CommandCard(
    item: ChatItem.Command,
    onCopied: () -> Unit,
    onOpenFile: (String) -> Unit,
) {
    val p = LocalPalette.current
    val clipboard = LocalClipboardManager.current
    val statusColor = when {
        item.running -> p.accent
        item.failed -> p.danger
        else -> p.mint
    }
    val statusText = when {
        item.running -> "执行中…"
        item.failed -> "执行失败"
        else -> "已完成"
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.card)
            .border(1.dp, statusColor.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.terminal, null, tint = statusColor, modifier = Modifier.size(16.dp))
            Text(
                item.commandLine,
                style = MaterialTheme.typography.labelLarge.copy(fontFamily = Mono),
                color = p.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (item.running) {
                CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.8.dp, color = statusColor)
            }
            Text(
                statusText,
                style = MaterialTheme.typography.labelSmall,
                color = statusColor,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(statusColor.copy(alpha = 0.14f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
            if (!item.output.isNullOrBlank()) {
                Icon(
                    Icons.copy,
                    contentDescription = "复制指令结果",
                    tint = p.muted,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable {
                            clipboard.setText(AnnotatedString(item.output))
                            onCopied()
                        },
                )
            }
        }
        when {
            !item.output.isNullOrBlank() -> {
                val lines = remember(item.output) { item.output.lines() }
                val collapsible = lines.size > 8 || item.output.length > 420
                var expanded by remember(item.key) { mutableStateOf(false) }
                val shownText = if (collapsible && !expanded) {
                    lines.take(8).joinToString("\n").take(420) + "\n…"
                } else {
                    item.output
                }
                Markdown(
                    text = shownText,
                    color = if (item.failed) p.danger else p.text,
                    onCopied = onCopied,
                    onOpenFile = onOpenFile,
                )
                if (collapsible) {
                    Text(
                        if (expanded) "收起" else "展开全部（共 ${lines.size} 行）",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(p.accent.copy(alpha = 0.12f))
                            .clickable { expanded = !expanded }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
            item.running -> Text(
                "正在执行斜杠指令，等待电脑返回结果…",
                style = MaterialTheme.typography.bodySmall,
                color = p.muted,
            )
            item.failed -> Text(
                "命令执行失败，未返回详细原因",
                style = MaterialTheme.typography.bodySmall,
                color = p.danger,
            )
            else -> Text(
                "指令已执行完成",
                style = MaterialTheme.typography.bodySmall,
                color = p.muted,
            )
        }
    }
}

@Composable
fun Thinking() {
    val p = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 4.dp)) {
        Dot(p.mint, pulse = true)
        Text("电脑正在处理…", style = MaterialTheme.typography.labelMedium, color = p.muted)
    }
}

/** Approval pinned above the composer: the agent is blocked until answered. */
@Composable
fun ApprovalCard(
    req: HostRequest.Approval,
    busy: Boolean = false,
    remoteFocusedOption: com.bslab.dshmuscle.data.ApprovalFocusOption? = null,
    onAnswer: (Boolean, Boolean) -> Unit,
) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val denyFocused = remoteFocusedOption == com.bslab.dshmuscle.data.ApprovalFocusOption.DENY
    val allowFocused = remoteFocusedOption == com.bslab.dshmuscle.data.ApprovalFocusOption.ALLOW
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(p.card.copy(alpha = glass.cardAlpha))
            .border(
                width = if (remoteFocusedOption != null) 1.8.dp else 1.dp,
                color = if (remoteFocusedOption != null) p.accent.copy(alpha = 0.8f) else p.amber.copy(alpha = 0.6f),
                shape = RoundedCornerShape(16.dp),
            )
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.shield, null, tint = p.amber, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (busy) "提交审批中…" else "需要批准", style = MaterialTheme.typography.titleMedium, color = p.text)
            Spacer(Modifier.width(6.dp))
            Text(req.tool, style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono), color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.heightIn(max = 130.dp).verticalScroll(rememberScrollState())) {
            Text(req.reason, style = MaterialTheme.typography.bodyMedium, color = p.text)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = { onAnswer(false, false) },
                enabled = !busy,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (denyFocused) p.danger.copy(alpha = 0.22f) else androidx.compose.ui.graphics.Color.Transparent,
                    contentColor = p.danger,
                ),
                border = androidx.compose.foundation.BorderStroke(
                    width = if (denyFocused) 2.5.dp else 1.dp,
                    color = if (denyFocused) p.danger else p.danger.copy(alpha = 0.55f),
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.weight(0.85f).height(40.dp),
            ) { Text(if (denyFocused) "▶ 拒绝" else "拒绝", maxLines = 1) }
            Button(
                onClick = { onAnswer(true, false) },
                enabled = !busy,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = p.mint, contentColor = p.ink),
                border = if (allowFocused) androidx.compose.foundation.BorderStroke(2.5.dp, p.text) else null,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.weight(1f).height(40.dp),
            ) { Text(if (allowFocused) "▶ 允许本次" else "允许本次", maxLines = 1) }
            OutlinedButton(
                onClick = { onAnswer(true, true) },
                enabled = !busy,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = p.accent),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.weight(1.1f).height(40.dp),
            ) { Text("始终允许", maxLines = 1) }
        }
    }
}

/** Inline clickable choice card for ask_user_question requests: tap to answer directly without extra popups. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun InlineQuestionCard(
    req: HostRequest.Ask,
    onSubmit: (List<Triple<String, List<String>, String?>>) -> Unit,
    onOpenFull: () -> Unit,
    onDecline: () -> Unit,
    onQuoteSelection: (String) -> Unit = {},
    onOpenFullQuote: ((String) -> Unit)? = null,
    onCopied: () -> Unit = {},
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val clipboard = LocalClipboardManager.current
    val singleQuick = req.questions.size == 1 && !req.questions[0].multi
    val picked = remember(req.eventId) { androidx.compose.runtime.mutableStateMapOf<String, List<String>>() }
    val fullAskText = remember(req) {
        req.questions.joinToString("\n\n") { q ->
            buildList {
                q.question.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                q.options.forEachIndexed { idx, opt ->
                    val desc = opt.description?.trim().takeIf { !it.isNullOrEmpty() }
                    add(if (desc != null) "${idx + 1}. ${opt.label}（$desc）" else "${idx + 1}. ${opt.label}")
                }
            }.joinToString("\n")
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(p.card)
            .border(1.dp, p.accent.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(p.accent, pulse = true, size = 7)
            Spacer(Modifier.width(7.dp))
            Text(
                req.questions.firstOrNull()?.header ?: "请选择",
                style = MaterialTheme.typography.titleMedium,
                color = p.accent,
                modifier = Modifier.weight(1f),
            )
            Text(
                "自定义",
                style = MaterialTheme.typography.labelMedium,
                color = p.muted,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onOpenFull).padding(horizontal = 6.dp, vertical = 3.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                "跳过",
                style = MaterialTheme.typography.labelMedium,
                color = p.muted,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onDecline).padding(horizontal = 6.dp, vertical = 3.dp),
            )
        }
        Column(
            Modifier.heightIn(max = 230.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            req.questions.forEach { q ->
                var qMenuExpanded by remember(req.eventId, q.id) { mutableStateOf(false) }
                Box(Modifier.fillMaxWidth()) {
                    Text(
                        q.question,
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.text,
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                                onLongClick = {
                                    haptics?.click()
                                    qMenuExpanded = true
                                },
                            ),
                    )
                    DropdownMenu(
                        expanded = qMenuExpanded,
                        onDismissRequest = { qMenuExpanded = false },
                        containerColor = p.cardHigh,
                    ) {
                        MenuRow(Icons.quote, "引用此题") {
                            qMenuExpanded = false
                            val quote = formatQuestionGroupQuote(
                                groupTitle = q.question,
                                notes = emptyList(),
                                options = q.options.mapIndexed { i, opt -> "${i + 1}" to opt.label },
                            )
                            if (quote.isNotEmpty()) onQuoteSelection(quote)
                        }
                        if (onOpenFullQuote != null && fullAskText.isNotBlank()) {
                            MenuRow(Icons.quote, "选段引用整卡") {
                                qMenuExpanded = false
                                onOpenFullQuote(fullAskText)
                            }
                        }
                        MenuRow(Icons.copy, "复制此题") {
                            qMenuExpanded = false
                            val plain = buildList {
                                if (q.question.isNotBlank()) add(q.question.trim())
                                q.options.forEachIndexed { i, opt ->
                                    val desc = opt.description?.trim().takeIf { !it.isNullOrEmpty() }
                                    add(if (desc != null) "[${i + 1}] ${opt.label}（$desc）" else "[${i + 1}] ${opt.label}")
                                }
                            }.joinToString("\n")
                            clipboard.setText(AnnotatedString(plain))
                            onCopied()
                        }
                    }
                }
                q.options.forEachIndexed { idx, opt ->
                    val sel = picked[q.id].orEmpty().contains(opt.label)
                    var optMenuExpanded by remember(req.eventId, q.id, idx) { mutableStateOf(false) }
                    val marker = "${idx + 1}"
                    val copyLabel = opt.description?.trim().takeIf { !it.isNullOrEmpty() }?.let { "${opt.label}（$it）" } ?: opt.label
                    Box(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (sel) p.accent.copy(alpha = 0.16f) else p.cardHigh)
                                .border(1.dp, if (sel) p.accent else p.stroke, RoundedCornerShape(12.dp))
                                .combinedClickable(
                                    onClick = {
                                        if (singleQuick) {
                                            onSubmit(listOf(Triple(q.id, listOf(opt.label), null)))
                                        } else {
                                            val cur = picked[q.id].orEmpty()
                                            picked[q.id] = when {
                                                q.multi && sel -> cur - opt.label
                                                q.multi -> cur + opt.label
                                                else -> listOf(opt.label)
                                            }
                                        }
                                    },
                                    onLongClick = {
                                        haptics?.click()
                                        optMenuExpanded = true
                                    },
                                )
                                .padding(horizontal = 11.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                marker,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (sel) p.ink else p.accent,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (sel) p.accent else p.accent.copy(alpha = 0.14f))
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(opt.label, style = MaterialTheme.typography.bodyMedium, color = if (sel) p.accent else p.text)
                                opt.description?.takeIf { it.isNotBlank() }?.let {
                                    Text(it, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        DropdownMenu(
                            expanded = optMenuExpanded,
                            onDismissRequest = { optMenuExpanded = false },
                            containerColor = p.cardHigh,
                        ) {
                            MenuRow(Icons.quote, "引用此项") {
                                optMenuExpanded = false
                                val quote = formatChoiceItemQuote(q.question, marker, opt.label)
                                if (quote.isNotEmpty()) onQuoteSelection(quote)
                            }
                            if (onOpenFullQuote != null && fullAskText.isNotBlank()) {
                                MenuRow(Icons.quote, "选段引用整卡") {
                                    optMenuExpanded = false
                                    onOpenFullQuote(fullAskText)
                                }
                            }
                            MenuRow(Icons.copy, "复制此项") {
                                optMenuExpanded = false
                                clipboard.setText(AnnotatedString("[$marker] $copyLabel"))
                                onCopied()
                            }
                        }
                    }
                }
            }
        }
        if (!singleQuick) {
            val ready = req.questions.all { q -> picked[q.id].orEmpty().isNotEmpty() }
            Button(
                onClick = { onSubmit(req.questions.map { q -> Triple(q.id, picked[q.id].orEmpty(), null) }) },
                enabled = ready,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
                modifier = Modifier.fillMaxWidth().height(40.dp),
            ) { Text("提交选择") }
        }
    }
}

data class QuickChoice(val index: String, val label: String, val recommended: Boolean, val sendText: String)

data class ParsedChoices(val strippedText: String, val choices: List<QuickChoice>)

/**
 * Delegates to [NumberedChoicesParser] for single-question quick choice cards while keeping
 * existing callers source-compatible. Multi-group and multi-select replies are rendered via
 * [NumberedChoiceCard] instead of flattening into single-tap buttons.
 */
fun splitNumberedChoices(text: String): ParsedChoices {
    if (text.isBlank()) return ParsedChoices(text, emptyList())
    val doc = NumberedChoicesParser.parse(text)
    if (!doc.isSingleQuickGroup) return ParsedChoices(text, emptyList())
    val quick = doc.groups[0].options.map { opt ->
        QuickChoice(
            index = opt.marker,
            label = opt.label,
            recommended = opt.recommended,
            sendText = opt.sendText,
        )
    }
    return ParsedChoices(doc.bodyMarkdown, quick)
}

fun extractNumberedChoices(text: String): List<QuickChoice> = splitNumberedChoices(text).choices

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QuickChoiceCards(
    choices: List<QuickChoice>,
    enabled: Boolean = true,
    busy: Boolean = false,
    remoteFocusedMarker: String? = null,
    onPick: (QuickChoice) -> Unit,
    onQuoteSelection: (String) -> Unit = {},
    onQuoteFullReply: (() -> Unit)? = null,
    onCopied: () -> Unit = {},
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val clipboard = LocalClipboardManager.current
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        choices.forEach { c ->
            var menuExpanded by remember { mutableStateOf(false) }
            val cleanLabel = stripLeadingRecommendedTag(c.label)
            val remoteFocused = remoteFocusedMarker != null && remoteFocusedMarker == c.index
            Box(Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            when {
                                remoteFocused -> p.accent.copy(alpha = 0.24f)
                                c.recommended -> p.accent.copy(alpha = 0.12f)
                                else -> p.cardHigh
                            },
                        )
                        .border(
                            width = if (remoteFocused) 2.5.dp else 1.dp,
                            color = when {
                                remoteFocused -> p.accent
                                c.recommended -> p.accent.copy(alpha = 0.55f)
                                else -> p.stroke
                            },
                            shape = RoundedCornerShape(12.dp),
                        )
                        .combinedClickable(
                            onClick = { if (enabled && !busy) onPick(c) },
                            onLongClick = {
                                haptics?.click()
                                menuExpanded = true
                            },
                        )
                        .padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        c.index,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (c.recommended || remoteFocused) p.ink else p.accent,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (c.recommended || remoteFocused) p.accent else p.accent.copy(alpha = 0.14f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                    Text(
                        c.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (enabled) p.text else p.muted,
                        modifier = Modifier.weight(1f),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = p.cardHigh,
                ) {
                    MenuRow(Icons.quote, "引用此项") {
                        menuExpanded = false
                        val quote = formatChoiceItemQuote("", c.index, cleanLabel)
                        if (quote.isNotEmpty()) onQuoteSelection(quote)
                    }
                    if (onQuoteFullReply != null) {
                        MenuRow(Icons.quote, "选段引用全文") {
                            menuExpanded = false
                            onQuoteFullReply()
                        }
                    }
                    MenuRow(Icons.copy, "复制此项") {
                        menuExpanded = false
                        clipboard.setText(AnnotatedString("[${c.index}] $cleanLabel"))
                        onCopied()
                    }
                }
            }
        }
    }
}

@Composable
fun TodoPanel(todos: List<TodoItem>) {
    val p = LocalPalette.current
    var open by rememberSaveable { mutableStateOf(false) }
    val done = todos.count { it.status == "completed" }
    val active = todos.firstOrNull { it.status == "in_progress" }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(p.card.copy(alpha = 0.85f))
            .border(1.dp, p.stroke, RoundedCornerShape(14.dp))
            .clickable { open = !open }
            .animateContentSize()
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("待办 $done/${todos.size}", style = MaterialTheme.typography.labelMedium, color = p.accent)
            Spacer(Modifier.width(10.dp))
            Text(active?.content ?: if (done == todos.size) "全部完成" else "", style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.collapse else Icons.expand, null, tint = p.muted, modifier = Modifier.size(18.dp))
        }
        if (open) {
            Spacer(Modifier.height(6.dp))
            todos.forEach { t ->
                Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    val (icon, tint) = when (t.status) {
                        "completed" -> Icons.todoDone to p.mint
                        "in_progress" -> Icons.todoActive to p.amber
                        else -> Icons.todoOpen to p.muted
                    }
                    Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(t.content, style = MaterialTheme.typography.bodyMedium, color = if (t.status == "completed") p.muted else p.text)
                }
            }
        }
    }
}
