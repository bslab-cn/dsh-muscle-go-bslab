package com.bslab.dshmuscle.ui

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.ChatHtmlRefs
import com.bslab.dshmuscle.data.ChatImageRefs
import com.bslab.dshmuscle.data.ChatItem
import com.bslab.dshmuscle.data.DrivingBriefEngine
import com.bslab.dshmuscle.data.NumberedChoicesParser
import com.bslab.dshmuscle.data.TodoItem
import com.bslab.dshmuscle.data.ToolSteps
import com.bslab.dshmuscle.data.TurnTelemetry
import com.bslab.dshmuscle.data.formatCompactTokens
import com.bslab.dshmuscle.data.formatDurationMs
import com.bslab.dshmuscle.data.formatSpeed
import com.bslab.dshmuscle.data.isAudioFileName
import com.bslab.dshmuscle.data.isImagePath
import com.bslab.dshmuscle.data.isPdfPath
import com.bslab.dshmuscle.data.isVideoFileName
import com.bslab.dshmuscle.data.stripLeadingRecommendedTag
import kotlinx.coroutines.delay
import java.util.Locale

// Asymmetric corners: always paint with background(shape), never clip(shape) — see BubbleClipHitTestGuardTest.
private val BubbleUser = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)

@Composable
fun ChatRow(
    item: ChatItem,
    conciseMode: Boolean = false,
    speakingKey: String? = null,
    fullQuoteText: String? = null,
    /** The newest reply keeps its actions in view; older ones show them after a tap. */
    latestReply: Boolean = false,
    onCopied: () -> Unit = {},
    onQuote: (String) -> Unit = {},
    onQuoteSelection: (String) -> Unit = {},
    onSelectionHold: (Boolean) -> Unit = {},
    onOpenFile: (String) -> Unit = {},
    onToggleSpeak: (String, String) -> Unit = { _, _ -> },
    onExportCard: (String) -> Unit = {},
) {
    when (item) {
        is ChatItem.User -> UserBubble(item.copy(text = DrivingBriefEngine.stripDrivingPromptHint(item.text)), onCopied, onQuote)
        is ChatItem.Assistant -> {
            val visibleText = DrivingBriefEngine.stripVoiceBriefMarkup(item.text)
            AssistantReply(
                itemKey = item.key,
                text = visibleText,
                streaming = false,
                interrupted = item.interrupted,
                speaking = speakingKey == item.key,
                telemetry = if (conciseMode) null else item.telemetry,
                fullQuoteText = fullQuoteText?.ifBlank { visibleText } ?: visibleText,
                latest = latestReply,
                onCopied = onCopied,
                onQuote = onQuote,
                onQuoteSelection = onQuoteSelection,
                onSelectionHold = onSelectionHold,
                onOpenFile = onOpenFile,
                onToggleSpeak = { onToggleSpeak(item.key, visibleText) },
                onExportCard = { onExportCard(visibleText) },
            )
        }
        is ChatItem.Draft -> AssistantReply(
            itemKey = item.key,
            text = DrivingBriefEngine.stripVoiceBriefMarkup(item.text),
            streaming = true,
            tool = if (conciseMode) null else item.tool,
            streamStartedAtMs = item.startedAtMs,
            streamFirstTokenAtMs = item.firstTokenAtMs,
            streamEstTokens = item.estimatedOutputTokens,
            onCopied = onCopied,
            onQuoteSelection = onQuoteSelection,
            onSelectionHold = onSelectionHold,
            onOpenFile = onOpenFile,
        )
        is ChatItem.Tool -> ProcessRow(
            row = DisplayRow.Process(item.key, listOf(ProcessPart.Tools(item.key, listOf(item))), live = false),
            onCopied = onCopied,
            onQuote = onQuote,
            onQuoteSelection = onQuoteSelection,
            onTranslate = null,
        )
        is ChatItem.Outcome -> OutcomeNote(item)
        is ChatItem.Command -> CommandResult(item, onCopied = onCopied, onOpenFile = onOpenFile)
        is ChatItem.Deliverable -> {
            val htmlRef = if (LocalChatHtml.current != null) ChatHtmlRefs.deliverableRef(item) else null
            val imageRef = if (LocalChatImages.current != null) ChatImageRefs.imageDeliverableRef(item) else null
            when {
                htmlRef != null -> ChatHtmlCard(htmlRef.path, htmlRef.label, item.key) { onOpenFile(item.path) }
                imageRef != null -> ChatImageBubble(listOf(imageRef))
                else -> FileCard(item.title, item.path) { onOpenFile(item.path) }
            }
        }
    }
}

// ---- Files -----------------------------------------------------------------------------------

internal fun fileIcon(name: String): ImageVector {
    val lower = name.lowercase()
    return when {
        isImagePath(lower) -> Icons.image
        isVideoFileName(lower) -> Icons.video
        isAudioFileName(lower) -> Icons.music
        lower.endsWith(".xlsx") || lower.endsWith(".xls") || lower.endsWith(".csv") || lower.endsWith(".numbers") -> Icons.fileSheet
        lower.endsWith(".pptx") || lower.endsWith(".ppt") || lower.endsWith(".key") -> Icons.fileSlides
        lower.endsWith(".apk") || lower.endsWith(".dmg") || lower.endsWith(".exe") -> Icons.box
        lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z") || lower.endsWith(".gz") || lower.endsWith(".tar") -> Icons.fileZip
        CODE_SUFFIXES.any { lower.endsWith(it) } -> Icons.fileCode
        else -> Icons.file
    }
}

private val CODE_SUFFIXES = listOf(
    ".kt", ".java", ".py", ".js", ".ts", ".tsx", ".jsx", ".json", ".html", ".css", ".xml", ".yml", ".yaml", ".sh", ".rs", ".go", ".c", ".cpp", ".h", ".swift", ".sql", ".toml",
)

private fun fileKindLabel(name: String): String {
    val lower = name.lowercase()
    return when {
        lower.endsWith(".apk") -> "安装包"
        isPdfPath(lower) -> "PDF"
        lower.endsWith(".xlsx") || lower.endsWith(".xls") || lower.endsWith(".csv") -> "表格"
        lower.endsWith(".docx") || lower.endsWith(".doc") -> "文档"
        lower.endsWith(".pptx") || lower.endsWith(".ppt") -> "演示稿"
        lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".txt") -> "文本"
        lower.endsWith(".zip") -> "压缩包"
        isVideoFileName(lower) -> "视频"
        isAudioFileName(lower) -> "音频"
        isImagePath(lower) -> "图片"
        CODE_SUFFIXES.any { lower.endsWith(it) } -> "代码"
        else -> "文件"
    }
}

/** A file the computer produced: what it is, where it sits, one way to open it. */
@Composable
internal fun FileCard(title: String, path: String, onOpen: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val folder = path.trimEnd('/').substringBeforeLast('/', "").substringAfterLast('/')
    Row(
        Modifier
            .fillMaxWidth()
            .panel(Radius.medium)
            .border(1.dp, p.stroke, Radius.medium)
            .clickable { haptics?.tick(); onOpen() }
            .padding(start = 14.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(fileIcon(title.ifBlank { path }), null, tint = p.accent, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(fileKindLabel(title.ifBlank { path }), folder).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = p.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextAction("打开", onOpen)
    }
}

// ---- Messages --------------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UserBubble(item: ChatItem.User, onCopied: () -> Unit, onQuote: (String) -> Unit) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHaptics.current
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Box {
            Column(
                Modifier
                    .widthIn(max = LocalWindowLayout.current.userBubbleMaxWidthDp.dp)
                    .alpha(if (item.pending) 0.6f else 1f)
                    .background(p.userBubble.copy(alpha = p.userBubble.alpha * glass.userBubbleAlpha), BubbleUser)
                    .let { if (glass.active) it.border(1.dp, glass.glassBorderBrush(p), BubbleUser) else it }
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                        onLongClick = { if (item.text.isNotBlank()) { haptics?.click(); menu = true } },
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (item.images > 0) BubbleAttachment(Icons.image, "${item.images} 张图片")
                item.files.forEach { BubbleAttachment(fileIcon(it), it) }
                if (item.text.isNotEmpty()) Text(item.text, style = MaterialTheme.typography.bodyLarge, lineHeight = 25.fsp, color = p.onUserBubble)
            }
            AppMenu(menu, { menu = false }) {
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
        if (item.pending || item.queued) {
            Text(
                if (item.pending) "发送中…" else "已排队，等电脑忙完这一步",
                style = MaterialTheme.typography.labelMedium,
                color = p.muted,
                modifier = Modifier.padding(top = 4.dp, end = 4.dp),
            )
        }
    }
}

@Composable
private fun BubbleAttachment(icon: ImageVector, name: String) {
    val p = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = p.onUserBubble.copy(alpha = 0.72f), modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(7.dp))
        Text(name, style = MaterialTheme.typography.bodyMedium, color = p.onUserBubble, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Assistant text straight on the page, without a box. Only over a wallpaper theme does it keep a
 * translucent veil so the text stays legible.
 */
@Composable
private fun AssistantReply(
    itemKey: String,
    text: String,
    streaming: Boolean,
    interrupted: Boolean = false,
    tool: String? = null,
    speaking: Boolean = false,
    telemetry: TurnTelemetry? = null,
    streamStartedAtMs: Long = 0L,
    streamFirstTokenAtMs: Long? = null,
    streamEstTokens: Int = 0,
    fullQuoteText: String = text,
    latest: Boolean = false,
    onCopied: () -> Unit = {},
    onQuote: (String) -> Unit = {},
    onQuoteSelection: (String) -> Unit = {},
    onSelectionHold: (Boolean) -> Unit = {},
    onOpenFile: (String) -> Unit = {},
    onToggleSpeak: () -> Unit = {},
    onExportCard: () -> Unit = {},
) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val haptics = LocalHaptics.current
    // 选字期间固定流式正文快照，避免文本增长/重排让选区错位；结束后恢复最新文本。
    val latestText by rememberUpdatedState(text)
    val latestFullQuote by rememberUpdatedState(fullQuoteText)
    val latestOnQuote by rememberUpdatedState(onQuote)
    var frozenText by remember { mutableStateOf<String?>(null) }
    var selectionHold by remember { mutableStateOf(false) }
    val holdNow by rememberUpdatedState(selectionHold)
    var childHandledAtMs by remember { mutableLongStateOf(0L) }
    var holdEndedAtMs by remember { mutableLongStateOf(0L) }
    var revealed by rememberSaveable(itemKey) { mutableStateOf(false) }
    val shownText = if (streaming) frozenText ?: text else text

    Column(
        Modifier
            .fillMaxWidth()
            .let {
                if (glass.active) {
                    it
                        .background(p.card.copy(alpha = glass.aiBubbleAlpha), Radius.medium)
                        .border(1.dp, glass.glassBorderBrush(p), Radius.medium)
                } else it
            }
            .let { mod ->
                if (!streaming && fullQuoteText.isNotBlank()) {
                    mod.pointerInput(fullQuoteText) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Main)
                            val timeout = viewConfiguration.longPressTimeoutMillis + 60L
                            val slop = viewConfiguration.touchSlop
                            var tapped = false
                            val ended = withTimeoutOrNull(timeout) {
                                var done = false
                                while (!done) {
                                    val c = awaitPointerEvent(PointerEventPass.Main).changes.firstOrNull { it.id == down.id }
                                    when {
                                        c == null || c.isConsumed -> done = true
                                        (c.position - down.position).getDistance() > slop -> done = true
                                        !c.pressed -> { tapped = true; done = true }
                                    }
                                }
                                true
                            }
                            val now = SystemClock.uptimeMillis()
                            if (ended == null && !holdNow && childHandledAtMs < down.uptimeMillis) {
                                haptics?.click()
                                latestOnQuote(latestFullQuote)
                            } else if (tapped && !holdNow && now - holdEndedAtMs > 350L) {
                                revealed = !revealed
                            }
                        }
                    }
                } else mod
            }
            .let { if (glass.active) it.padding(horizontal = 14.dp, vertical = 12.dp) else it },
    ) {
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
                            if (selectionHold && !holding) holdEndedAtMs = SystemClock.uptimeMillis()
                            selectionHold = holding
                            frozenText = if (holding && streaming) latestText else null
                            onSelectionHold(holding)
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
        if (interrupted) {
            Text("已中断", style = MaterialTheme.typography.bodySmall, color = p.amber, modifier = Modifier.padding(top = if (text.isBlank()) 0.dp else 6.dp))
        }
        if (streaming) {
            if (frozenText != null) {
                Text("选字中，结束选字后显示最新内容", style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.padding(top = 8.dp))
            } else {
                LiveFooter(
                    statusText = if (tool != null) ToolSteps.preparingLabel(tool) else "正在写",
                    startedAtMs = streamStartedAtMs,
                    firstTokenAtMs = streamFirstTokenAtMs,
                    estimatedTokens = streamEstTokens,
                )
            }
        } else if (text.isNotBlank()) {
            AnimatedVisibility(latest || revealed || speaking) {
                ReplyActions(
                    itemKey = itemKey,
                    text = text,
                    speaking = speaking,
                    telemetry = telemetry?.takeIf { it.hasMetrics },
                    onCopied = onCopied,
                    onQuote = { onQuote(fullQuoteText.ifBlank { text }) },
                    onToggleSpeak = onToggleSpeak,
                    onExportCard = onExportCard,
                )
            }
        }
    }
}

@Composable
private fun ReplyActions(
    itemKey: String,
    text: String,
    speaking: Boolean,
    telemetry: TurnTelemetry?,
    onCopied: () -> Unit,
    onQuote: () -> Unit,
    onToggleSpeak: () -> Unit,
    onExportCard: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val clipboard = LocalClipboardManager.current
    var details by rememberSaveable("$itemKey-details") { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            // The icon sits in the middle of a 42dp target; pull the row left so glyphs align with the text.
            Row(Modifier.offset(x = (-11).dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Icons.copy, "复制", { clipboard.setText(AnnotatedString(text)); onCopied() }, tint = p.muted, size = 42.dp, iconSize = 19.dp)
                IconBtn(Icons.quote, "选段引用", onQuote, tint = p.muted, size = 42.dp, iconSize = 19.dp)
                IconBtn(
                    if (speaking) Icons.stop else Icons.volumeUp,
                    if (speaking) "停止朗读" else "朗读",
                    onToggleSpeak,
                    tint = if (speaking) p.accent else p.muted,
                    size = 42.dp,
                    iconSize = 20.dp,
                )
                IconBtn(Icons.image, "生成长图", onExportCard, tint = p.muted, size = 42.dp, iconSize = 19.dp)
            }
            Spacer(Modifier.weight(1f))
            if (telemetry != null) {
                Row(
                    Modifier
                        .clip(Radius.small)
                        .clickable { haptics?.tick(); details = !details }
                        .heightIn(min = 38.dp)
                        .padding(start = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val label = if (telemetry.displayDurationMs > 0L) secondsLabel(telemetry.displayDurationMs)
                    else "${formatCompactTokens(telemetry.totalTokens)} 词元"
                    Text(label, style = MaterialTheme.typography.labelMedium, color = p.muted)
                    Spacer(Modifier.width(3.dp))
                    Icon(
                        if (details) Icons.expand else Icons.chevron,
                        if (details) "收起用时明细" else "查看用时明细",
                        tint = p.muted,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
        if (telemetry != null) AnimatedVisibility(details) { TelemetryDetails(telemetry) }
    }
}

private fun secondsLabel(ms: Long): String = when {
    ms < 60_000L -> String.format(Locale.US, "%.1f 秒", ms / 1000.0)
    ms < 3_600_000L -> "${ms / 60_000L} 分 ${(ms % 60_000L) / 1000L} 秒"
    else -> "${ms / 3_600_000L} 小时 ${(ms % 3_600_000L) / 60_000L} 分"
}

/** Speed, cache and token figures of one turn; kept out of sight until asked for. */
@Composable
private fun TelemetryDetails(t: TurnTelemetry) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp).clip(Radius.medium).background(p.cardHigh).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        t.model?.takeIf { it.isNotBlank() }?.let { FactRow("模型", it) }
        t.tokensPerSec?.let { FactRow("生成速度", formatSpeed(it)) }
        t.cacheHitPercent?.let { FactRow("缓存命中", "$it%") }
        if (t.totalInputTokens > 0L) {
            val parts = mutableListOf("新输入 ${formatCompactTokens(t.uncachedInputTokens)}")
            if (t.cacheReadTokens > 0L) parts += "命中 ${formatCompactTokens(t.cacheReadTokens)}"
            if (t.cacheWriteTokens > 0L) parts += "写入 ${formatCompactTokens(t.cacheWriteTokens)}"
            FactRow("输入", parts.joinToString(" · "))
        }
        if (t.outputTokens > 0L) {
            val thinking = if (t.reasoningTokens > 0L) "（含思考 ${formatCompactTokens(t.reasoningTokens)}）" else ""
            FactRow("输出", formatCompactTokens(t.outputTokens) + thinking)
        }
        t.ttftMs?.let { FactRow("首字等待", formatDurationMs(it)) }
        if (t.genDurationMs > 0L) FactRow("模型生成", formatDurationMs(t.genDurationMs))
        if (t.totalDurationMs > 0L) {
            val waitMs = t.totalDurationMs - t.genDurationMs
            val wait = if (t.genDurationMs > 0L && waitMs >= 1_000L) "（含工具与等待 ${formatDurationMs(waitMs)}）" else ""
            FactRow("整轮用时", formatDurationMs(t.totalDurationMs) + wait)
        }
        if (t.steps > 0 || t.toolCalls > 0) {
            FactRow("步数", listOfNotNull(t.steps.takeIf { it > 0 }?.let { "$it 步" }, t.toolCalls.takeIf { it > 0 }?.let { "$it 次工具" }).joinToString(" / "))
        }
    }
}

@Composable
internal fun FactRow(label: String, value: String, valueColor: Color = LocalPalette.current.text) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = p.muted, modifier = Modifier.alignByBaseline().width(76.dp))
        Text(value, style = MaterialTheme.typography.bodySmall, color = valueColor, modifier = Modifier.alignByBaseline().weight(1f))
    }
}

@Composable
private fun LiveFooter(statusText: String, startedAtMs: Long, firstTokenAtMs: Long?, estimatedTokens: Int) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 26.dp), verticalAlignment = Alignment.CenterVertically) {
        WaterRipple(width = 36.dp)
        Spacer(Modifier.width(10.dp))
        Text(statusText, style = MaterialTheme.typography.bodyMedium, color = p.text2)
        Spacer(Modifier.weight(1f))
        rememberLiveStreamLabel(startedAtMs, firstTokenAtMs, estimatedTokens)?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun rememberLiveStreamLabel(startedAtMs: Long, firstTokenAtMs: Long?, estimatedTokens: Int): String? {
    if (startedAtMs <= 0L) return null
    var nowMs by remember(startedAtMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAtMs) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(500L)
        }
    }
    val elapsedMs = (nowMs - startedAtMs).coerceAtLeast(0L)
    val generating = firstTokenAtMs?.let { (nowMs - it).coerceAtLeast(0L) } ?: 0L
    val elapsed = if (elapsedMs < 60_000L) "${elapsedMs / 1000} 秒" else "${elapsedMs / 60_000L} 分 ${(elapsedMs % 60_000L) / 1000} 秒"
    return if (firstTokenAtMs != null && estimatedTokens >= 4 && generating >= 400L) {
        "${formatSpeed((estimatedTokens * 1000.0 / generating).coerceAtMost(9999.0))} · $elapsed"
    } else elapsed
}

private fun formatQuote(raw: String): String = raw.trim().lines().take(3).joinToString("\n") { "> $it" } + "\n\n"

/** Shown when a turn is running but nothing has been written yet. */
@Composable
fun Thinking() {
    val p = LocalPalette.current
    Row(Modifier.heightIn(min = 34.dp), verticalAlignment = Alignment.CenterVertically) {
        WaterRipple(width = 40.dp)
        Spacer(Modifier.width(12.dp))
        Text("电脑正在处理", style = MaterialTheme.typography.bodyMedium, color = p.text2)
    }
}

@Composable
private fun OutcomeNote(item: ChatItem.Outcome) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Radius.small)
            .background(if (item.error) p.dangerSoft else p.amberSoft)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(if (item.error) Icons.warning else Icons.info, null, tint = if (item.error) p.danger else p.amber, modifier = Modifier.padding(top = 1.dp).size(17.dp))
        Spacer(Modifier.width(9.dp))
        Text(item.text, style = MaterialTheme.typography.bodyMedium, color = if (item.error) p.danger else p.amber, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun CommandResult(item: ChatItem.Command, onCopied: () -> Unit, onOpenFile: (String) -> Unit) {
    val p = LocalPalette.current
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 34.dp), verticalAlignment = Alignment.CenterVertically) {
            WorkGlyph(busy = item.running, mark = if (item.failed) Icons.warning else Icons.check, tint = if (item.failed) p.danger else p.mint)
            Spacer(Modifier.width(WorkGlyphGap))
            Text(
                item.commandLine,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono),
                color = p.text2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!item.output.isNullOrBlank()) {
                IconBtn(Icons.copy, "复制命令结果", { clipboard.setText(AnnotatedString(item.output)); onCopied() }, tint = p.muted, size = 36.dp, iconSize = 16.dp)
            }
        }
        val output = item.output
        if (!output.isNullOrBlank()) {
            val lines = remember(output) { output.lines() }
            val collapsible = lines.size > 8 || output.length > 420
            var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
            Column(
                Modifier.fillMaxWidth().padding(top = 4.dp).clip(Radius.medium).background(p.cardHigh).padding(horizontal = 14.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Markdown(
                    text = if (collapsible && !expanded) lines.take(8).joinToString("\n").take(420) + "\n…" else output,
                    color = if (item.failed) p.danger else p.text,
                    onCopied = onCopied,
                    onOpenFile = onOpenFile,
                    compact = true,
                )
                if (collapsible) {
                    TextAction(if (expanded) "收起" else "展开全部（共 ${lines.size} 行）", { expanded = !expanded }, Modifier.offset(x = (-10).dp))
                }
            }
        } else if (!item.running) {
            Text(
                if (item.failed) "没有执行成功，电脑没有给出原因" else "已执行",
                style = MaterialTheme.typography.bodySmall,
                color = if (item.failed) p.danger else p.muted,
                modifier = Modifier.padding(start = WorkGlyphWidth + WorkGlyphGap),
            )
        }
    }
}

// ---- Numbered choices ------------------------------------------------------------------------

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

/** One selectable answer. The number is a plain figure; the recommended one is tinted. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChoiceRow(
    marker: String,
    label: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    recommended: Boolean = false,
    selected: Boolean = false,
    focused: Boolean = false,
    enabled: Boolean = true,
    multi: Boolean = false,
    /** One tap answers, so the recommendation may stand out; where choices are collected first a tint would read as "already selected". */
    highlightRecommended: Boolean = true,
    color: Color = LocalPalette.current.card,
    menu: @Composable (Boolean, () -> Unit) -> Unit = { _, _ -> },
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    var menuOpen by remember { mutableStateOf(false) }
    val on = selected || focused
    Box(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .panel(Radius.medium, if (on || (recommended && highlightRecommended)) p.tint else color)
                .let { if (on) it.border(if (focused) 2.5.dp else 1.5.dp, p.accent, Radius.medium) else it }
                .combinedClickable(
                    onClick = { if (enabled) { haptics?.tick(); onClick() } },
                    onLongClick = { haptics?.click(); menuOpen = true },
                )
                .padding(start = 14.dp, end = 12.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (multi) {
                Box(
                    Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) p.accent else Color.Transparent)
                        .border(1.5.dp, if (selected) p.accent else p.muted, RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.Center,
                ) { if (selected) Icon(Icons.check, "已选", tint = p.onAccent, modifier = Modifier.size(14.dp)) }
                Spacer(Modifier.width(11.dp))
            }
            Text(
                marker,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (recommended || on) p.accent else p.muted,
                modifier = Modifier.widthIn(min = 22.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyMedium, fontSize = 15.5.fsp, color = if (enabled) p.text else p.muted)
                if (!description.isNullOrBlank()) {
                    Text(description, style = MaterialTheme.typography.bodySmall, color = p.text2)
                }
            }
            if (recommended) {
                Spacer(Modifier.width(8.dp))
                Text("推荐", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium, color = p.accent, maxLines = 1, softWrap = false)
            }
            if (selected && !multi) {
                Spacer(Modifier.width(8.dp))
                Icon(Icons.check, "已选", tint = p.accent, modifier = Modifier.size(18.dp))
            }
        }
        menu(menuOpen) { menuOpen = false }
    }
}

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
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.forEach { c ->
            val cleanLabel = stripLeadingRecommendedTag(c.label)
            ChoiceRow(
                marker = c.index,
                label = if (c.recommended) cleanLabel else c.label,
                recommended = c.recommended,
                focused = remoteFocusedMarker != null && remoteFocusedMarker == c.index,
                enabled = enabled && !busy,
                menu = { open, close ->
                    AppMenu(open, close) {
                        MenuRow(Icons.quote, "引用此项") {
                            close()
                            formatChoiceItemQuote("", c.index, cleanLabel).takeIf { it.isNotEmpty() }?.let(onQuoteSelection)
                        }
                        if (onQuoteFullReply != null) MenuRow(Icons.quote, "选段引用全文") { close(); onQuoteFullReply() }
                        MenuRow(Icons.copy, "复制此项") {
                            close()
                            clipboard.setText(AnnotatedString("[${c.index}] $cleanLabel"))
                            onCopied()
                        }
                    }
                },
            ) { onPick(c) }
        }
    }
}

// ---- Progress list ---------------------------------------------------------------------------

internal data class TodoProgressSummary(
    val done: Int,
    val total: Int,
    val allDone: Boolean,
    val fraction: Float,
    val headline: String,
)

internal fun summarizeTodoProgress(todos: List<TodoItem>): TodoProgressSummary {
    val done = todos.count { it.status == "completed" }
    val total = todos.size
    val allDone = total > 0 && done == total
    val active = todos.firstOrNull { it.status == "in_progress" }
    val fraction = if (total == 0) 0f else done / total.toFloat()
    val headline = active?.content ?: if (allDone) "全部完成" else "进度"
    return TodoProgressSummary(
        done = done,
        total = total,
        allDone = allDone,
        fraction = fraction,
        headline = headline,
    )
}

@Composable
fun TodoPanel(todos: List<TodoItem>, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    var open by rememberSaveable { mutableStateOf(false) }
    val summary = summarizeTodoProgress(todos)
    Column(modifier.fillMaxWidth().clip(Radius.medium).background(p.cardHigh)) {
        Row(
            Modifier.fillMaxWidth().clickable { haptics?.tick(); open = !open }.heightIn(min = 44.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (summary.allDone) {
                Icon(Icons.todoDone, null, tint = p.mint, modifier = Modifier.size(18.dp))
            } else {
                ProgressRing(summary.fraction)
            }
            Spacer(Modifier.width(10.dp))
            Text(
                summary.headline,
                style = MaterialTheme.typography.bodyMedium,
                color = p.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text("${summary.done}/${summary.total}", style = MaterialTheme.typography.bodySmall, color = p.muted)
            Spacer(Modifier.width(6.dp))
            Icon(if (open) Icons.collapse else Icons.expand, null, tint = p.muted, modifier = Modifier.size(17.dp))
        }
        if (open) {
            Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                todos.forEach { t ->
                    Row(verticalAlignment = Alignment.Top) {
                        val (icon, tint) = when (t.status) {
                            "completed" -> Icons.todoDone to p.mint
                            "in_progress" -> Icons.todoActive to p.accent
                            else -> Icons.todoOpen to p.muted
                        }
                        Icon(icon, null, tint = tint, modifier = Modifier.padding(top = 1.dp).size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(t.content, style = MaterialTheme.typography.bodyMedium, color = if (t.status == "completed") p.muted else p.text)
                    }
                }
            }
        }
    }
}
