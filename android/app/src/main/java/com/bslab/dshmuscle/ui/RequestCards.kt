package com.bslab.dshmuscle.ui

import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.ApprovalCopy
import com.bslab.dshmuscle.data.ApprovalFocusOption
import com.bslab.dshmuscle.data.ApprovalRisk
import com.bslab.dshmuscle.data.DrivingBriefEngine
import com.bslab.dshmuscle.data.HostRequest
import com.bslab.dshmuscle.data.Question
import com.bslab.dshmuscle.data.RiskReport
import kotlinx.coroutines.delay

/** A panel that just appeared under a finger must not take that tap as an answer. */
private const val ARM_DELAY_MS = 550L

@Composable
internal fun rememberArmed(key: Any?): Boolean {
    var armed by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) {
        delay(ARM_DELAY_MS)
        armed = true
    }
    return armed
}

/** Docked at the bottom edge while the computer waits for the person. */
@Composable
internal fun DockPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val shape = RoundedCornerShape(topStart = Radius.l, topEnd = Radius.l)
    Column(
        modifier
            .fillMaxWidth()
            .let { if (p.isDark || glass.active) it else it.shadow(18.dp, shape, clip = false, ambientColor = ShadowTint, spotColor = ShadowTint) }
            .background(p.card.copy(alpha = if (glass.active) maxOf(glass.barAlpha, 0.92f) else 1f), shape)
            .let { if (p.isDark || glass.active) it.border(1.dp, p.stroke, shape) else it }
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 12.dp),
        content = content,
    )
}

internal val ShadowTint = Color(0xFF0E2137)

@Composable
private fun PanelTitle(title: String, place: String?, onLater: (() -> Unit)?) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = p.text)
            if (!place.isNullOrBlank()) {
                Text(place, style = MaterialTheme.typography.bodySmall, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onLater != null) TextAction("稍后", onLater, color = p.text2)
    }
}

/** Command or explanation with the destructive parts in red. */
internal fun riskText(text: String, report: RiskReport, color: Color, background: Color): AnnotatedString =
    if (report.spans.isEmpty()) AnnotatedString(text) else buildAnnotatedString {
        append(text)
        report.spans.forEach { s ->
            if (s.start < s.end && s.end <= text.length) {
                addStyle(SpanStyle(color = color, background = background, fontWeight = FontWeight.Medium), s.start, s.end)
            }
        }
    }

/**
 * Everything the request says, never shortened: it scrolls when long, says so, and repeats the first
 * dangerous command below the box when that command may be out of view.
 *
 * Whether it overflows is decided while measuring, so the first frame already has the final content
 * and height; the scroll state only knows after that frame.
 */
@Composable
internal fun ApprovalDetail(tool: String, reason: String, report: RiskReport, maxHeight: Dp, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val scroll = rememberScrollState()
    val body = remember(reason, report, p) { riskText(reason, report, p.danger, p.dangerSoft) }
    val top = report.top
    val snippet = top?.let { kind -> report.spans.firstOrNull { it.kind == kind }?.let { reason.substring(it.start, it.end) } }
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            Box(Modifier.background(p.cardHigh, Radius.medium).verticalScroll(scroll)) {
                SelectionContainer {
                    Text(
                        if (reason.isBlank()) AnnotatedString("电脑没有附上说明（工具：$tool）") else body,
                        style = MaterialTheme.typography.bodyMedium,
                        lineHeight = 23.fsp,
                        color = if (reason.isBlank()) p.text2 else p.text,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                    )
                }
            }
            // Only placed when the text does not fit, and gone once the end has been reached.
            Box(
                Modifier
                    .background(Brush.verticalGradient(0f to p.cardHigh.copy(alpha = 0f), 0.42f to p.cardHigh, 1f to p.cardHigh), Radius.medium)
                    .padding(top = 30.dp, bottom = 7.dp),
                contentAlignment = Alignment.Center,
            ) { Text("下面还有，往上滑看全", style = MaterialTheme.typography.labelMedium, color = p.text2) }
            // Both forms of the warning; the measurement picks one.
            for (withSnippet in listOf(false, true)) {
                if (top == null) {
                    Box(Modifier)
                } else {
                    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.Top) {
                        Icon(Icons.warning, null, tint = p.danger, modifier = Modifier.padding(top = 1.dp).size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(top.notice, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = p.danger)
                            if (withSnippet && !snippet.isNullOrBlank()) {
                                Text(snippet, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono), color = p.danger, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
    ) { (box, more, warning, warningWithSnippet), constraints ->
        val width = constraints.maxWidth
        val limit = maxHeight.roundToPx()
        val overflows = box.maxIntrinsicHeight(width) > limit
        val wide = Constraints(minWidth = width, maxWidth = width)
        val text = box.measure(wide.copy(maxHeight = limit))
        // canScrollForward is meaningless before the first layout, so it only ever hides the hint.
        val hint = if (overflows) more.measure(wide) else null
        val note = (if (overflows) warningWithSnippet else warning).measure(wide)
        layout(width, text.height + note.height) {
            text.place(0, 0)
            hint?.placeWithLayer(0, text.height - hint.height) { alpha = if (scroll.canScrollForward) 1f else 0f }
            note.place(0, text.height)
        }
    }
}

/** Reject on the left, allow on the right, in every place an approval can be answered. */
@Composable
internal fun ApprovalButtons(
    risky: Boolean,
    busy: Boolean,
    onAnswer: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    focused: ApprovalFocusOption? = null,
    height: Dp = 50.dp,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SoftButton(
            ApprovalCopy.DENY,
            { onAnswer(false) },
            Modifier.weight(1f),
            enabled = !busy,
            focused = focused == ApprovalFocusOption.DENY,
            height = height,
        )
        SoftButton(
            if (busy) "提交中" else ApprovalCopy.allowLabel(risky),
            { onAnswer(true) },
            Modifier.weight(1f),
            tone = if (risky) Tone.Danger else Tone.Primary,
            busy = busy,
            focused = focused == ApprovalFocusOption.ALLOW,
            height = height,
        )
    }
}

/** The agent is blocked until this is answered. */
@Composable
fun ApprovalPanel(
    req: HostRequest.Approval,
    place: String,
    busy: Boolean = false,
    waitingMore: Int = 0,
    remoteFocusedOption: ApprovalFocusOption? = null,
    onLater: () -> Unit,
    onAnswer: (allow: Boolean, always: Boolean) -> Unit,
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val compact = layout.isCompactHeight
    val report = remember(req.tool, req.reason) { ApprovalRisk.analyze(req.tool, req.reason) }
    val armed = rememberArmed(req.eventId)
    var confirmAlways by remember(req.eventId) { mutableStateOf(false) }
    DockPanel {
        PanelTitle(ApprovalCopy.headline(req.tool), if (waitingMore > 0) "$place · 后面还有 $waitingMore 项" else place, onLater)
        Spacer(Modifier.height(if (compact) 8.dp else 14.dp))
        ApprovalDetail(req.tool, req.reason, report, (layout.heightDp * if (compact) 0.26f else 0.36f).dp)
        Spacer(Modifier.height(if (compact) 10.dp else 16.dp))
        ApprovalButtons(
            risky = report.risky,
            busy = busy,
            focused = remoteFocusedOption,
            onAnswer = { allow -> if (armed) onAnswer(allow, false) },
        )
        TextAction(
            ApprovalCopy.ALLOW_SESSION,
            { if (armed) confirmAlways = true },
            Modifier.fillMaxWidth().padding(top = 4.dp),
            color = p.text2,
            enabled = !busy,
        )
    }
    if (confirmAlways) {
        ConfirmDialog(
            title = "本会话以后都允许？",
            body = "这个会话之后要运行的命令和修改文件都会直接放行，不再问你，包括删除文件。\n\n随时可以点输入框里的「自动允许」取消。",
            action = "都允许",
            danger = report.risky,
            onConfirm = { onAnswer(true, true) },
        ) { confirmAlways = false }
    }
}

private val RECOMMENDED_SUFFIX = Regex("""\s*[（(【\[]\s*(?:推荐|Recommended)\s*[)）】\]]\s*""", RegexOption.IGNORE_CASE)

/** Label without a "(推荐)" tag; the tag is drawn separately. */
internal fun questionOptionLabel(raw: String): String = raw.replace(RECOMMENDED_SUFFIX, "").trim().ifBlank { raw }

private fun questionPlainText(q: Question, brackets: Boolean): String = buildList {
    q.question.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
    q.detail?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
    q.options.forEachIndexed { idx, opt ->
        val desc = opt.description?.trim().takeIf { !it.isNullOrEmpty() }
        val mark = if (brackets) "[${idx + 1}]" else "${idx + 1}."
        add(if (desc != null) "$mark ${opt.label}（$desc）" else "$mark ${opt.label}")
    }
}.joinToString("\n")

/** `ask_user_question`: shows the explanation as well as the choices, and answers with one tap when possible. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QuestionPanel(
    req: HostRequest.Ask,
    place: String,
    online: Boolean = true,
    onSubmit: (List<Triple<String, List<String>, String?>>) -> Unit,
    onWriteOwn: () -> Unit,
    onDecline: () -> Unit,
    onLater: () -> Unit,
    onQuoteSelection: (String) -> Unit = {},
    onOpenFullQuote: ((String) -> Unit)? = null,
    onCopied: () -> Unit = {},
    onOpenFile: (String) -> Unit = {},
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val haptics = LocalHaptics.current
    val clipboard = LocalClipboardManager.current
    val single = req.questions.size == 1
    val quick = single && !req.questions[0].multi
    val picked = remember(req.eventId) { mutableStateMapOf<String, List<String>>() }
    val armed = rememberArmed(req.eventId)
    val fullText = remember(req) { req.questions.joinToString("\n\n") { questionPlainText(it, brackets = false) } }
    val scroll = rememberScrollState()

    DockPanel {
        PanelTitle(
            title = if (single) req.questions[0].header?.takeIf { it.isNotBlank() } ?: "电脑在问你" else "电脑有 ${req.questions.size} 个问题",
            place = place,
            onLater = onLater,
        )
        Spacer(Modifier.height(8.dp))
        Column(
            Modifier.heightIn(max = (layout.heightDp * if (layout.isCompactHeight) 0.34f else 0.5f).dp).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            req.questions.forEachIndexed { index, q ->
                if (index > 0) Spacer(Modifier.height(8.dp))
                var menu by remember(req.eventId, q.id) { mutableStateOf(false) }
                Box(Modifier.fillMaxWidth()) {
                    Text(
                        if (single) q.question else "${index + 1}. ${q.question}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        color = p.text,
                        modifier = Modifier.fillMaxWidth().combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                            onLongClick = { haptics?.click(); menu = true },
                        ),
                    )
                    AppMenu(menu, { menu = false }) {
                        MenuRow(Icons.quote, "引用此题") {
                            menu = false
                            formatQuestionGroupQuote(
                                groupTitle = q.question,
                                notes = emptyList(),
                                options = q.options.mapIndexed { i, opt -> "${i + 1}" to opt.label },
                            ).takeIf { it.isNotEmpty() }?.let(onQuoteSelection)
                        }
                        if (onOpenFullQuote != null) MenuRow(Icons.quote, "选段引用整卡") { menu = false; onOpenFullQuote(fullText) }
                        MenuRow(Icons.copy, "复制此题") {
                            menu = false
                            clipboard.setText(AnnotatedString(questionPlainText(q, brackets = true)))
                            onCopied()
                        }
                    }
                }
                q.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                    Box(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                        Markdown(detail, p.text2, onCopied = onCopied, onOpenFile = onOpenFile, compact = true)
                    }
                }
                if (q.multi) Text("可以选多个", style = MaterialTheme.typography.bodySmall, color = p.muted)
                q.options.forEachIndexed { idx, opt ->
                    val sel = picked[q.id].orEmpty().contains(opt.label)
                    val marker = "${idx + 1}"
                    ChoiceRow(
                        marker = marker,
                        label = questionOptionLabel(opt.label),
                        description = opt.description,
                        recommended = DrivingBriefEngine.isQuestionOptionRecommended(opt),
                        selected = sel,
                        enabled = online,
                        multi = q.multi,
                        highlightRecommended = quick,
                        color = p.cardHigh,
                        menu = { open, close ->
                            AppMenu(open, close) {
                                MenuRow(Icons.quote, "引用此项") {
                                    close()
                                    formatChoiceItemQuote(q.question, marker, opt.label).takeIf { it.isNotEmpty() }?.let(onQuoteSelection)
                                }
                                if (onOpenFullQuote != null) MenuRow(Icons.quote, "选段引用整卡") { close(); onOpenFullQuote(fullText) }
                                MenuRow(Icons.copy, "复制此项") {
                                    close()
                                    val desc = opt.description?.trim().takeIf { !it.isNullOrEmpty() }
                                    clipboard.setText(AnnotatedString("[$marker] " + if (desc != null) "${opt.label}（$desc）" else opt.label))
                                    onCopied()
                                }
                            }
                        },
                    ) {
                        if (!armed) return@ChoiceRow
                        if (quick) {
                            onSubmit(listOf(Triple(q.id, listOf(opt.label), null)))
                        } else {
                            val cur = picked[q.id].orEmpty()
                            picked[q.id] = when {
                                q.multi && sel -> cur - opt.label
                                q.multi -> cur + opt.label
                                else -> listOf(opt.label)
                            }
                        }
                    }
                }
            }
        }
        if (!quick) {
            val answered = req.questions.count { picked[it.id].orEmpty().isNotEmpty() }
            val ready = answered == req.questions.size
            Spacer(Modifier.height(12.dp))
            SoftButton(
                if (ready || single) "提交回答" else "还差 ${req.questions.size - answered} 题",
                { if (armed) onSubmit(req.questions.map { q -> Triple(q.id, picked[q.id].orEmpty(), null) }) },
                Modifier.fillMaxWidth(),
                tone = Tone.Primary,
                enabled = ready && online,
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextAction("自己写回答", { if (armed) onWriteOwn() }, icon = Icons.edit)
            TextAction("跳过这个问题", { if (armed) onDecline() }, color = p.text2)
        }
    }
}
