package com.bslab.dshmuscle.ui

import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/** Markdown 读取：长按/有选区时链接单击应被忽略。 */
internal val LocalReplyLinkGuard = staticCompositionLocalOf<ReplyLinkGuard?> { null }

private class ReplySelectionState {
    var reportedHold = false
    var visible by mutableStateOf(false)
    var rect by mutableStateOf(Rect.Zero)
    var rev by mutableIntStateOf(0)
    var canSelectAll by mutableStateOf(false)
    /** 选区容器是否持有焦点：仅用于配合菜单可见性判断是否存在真实原生文本选区。 */
    var focused by mutableStateOf(false)
    val hasActiveSelection: Boolean get() = visible && focused
    var pressHold by mutableStateOf(false)
    var windowOffset = Offset.Zero
    var originWindow = Offset.Zero
    var originAtShow = Offset.Zero
    var onCopy: (() -> Unit)? = null
    var onSelectAll: (() -> Unit)? = null
    var quoteSink: ((String) -> Unit)? = null

    fun show(r: Rect, copy: (() -> Unit)?, selectAll: (() -> Unit)?) {
        if (copy == null) {
            hide()
            return
        }
        rect = r
        onCopy = copy
        onSelectAll = selectAll
        canSelectAll = selectAll != null
        originAtShow = originWindow
        rev++
        visible = true
    }

    fun hide() {
        visible = false
        onCopy = null
        onSelectAll = null
    }
}

private class ReplyTextToolbar(private val state: ReplySelectionState) : TextToolbar {
    override val status: TextToolbarStatus
        get() = if (state.visible) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        state.show(rect, onCopyRequested, onSelectAllRequested)
    }

    override fun hide() {
        state.hide()
    }
}

/** 仅作用于选区内：「引用」时拦截原生复制回调写入的所选文字，不触碰系统剪贴板；其余写入原样转发，读取一律返回空。 */
private class SelectionClipboard(
    private val real: ClipboardManager,
    private val state: ReplySelectionState,
) : ClipboardManager by real {
    override fun setText(annotatedString: AnnotatedString) {
        val sink = state.quoteSink
        if (sink != null) {
            state.quoteSink = null
            sink(annotatedString.text)
        } else {
            real.setText(annotatedString)
        }
    }

    override fun getText(): AnnotatedString? = null
}

/**
 * 包住一条 AI 回复的 Markdown 正文：原生长按选字 + 两个手柄，选区旁浮出「复制 / 引用 / 全选」。
 * [onHoldChange]：长按中或选区持有焦点时为 true；调用方据此固定显示、抑制自动跟随滚动。
 * 复制 / 引用 / 关闭 / 在正文内单击 / 焦点移走都会释放。
 */
@Composable
internal fun ReplySelectionHost(
    onCopied: () -> Unit,
    onQuoteSelection: (String) -> Unit,
    onHoldChange: (Boolean) -> Unit = {},
    onUnhandledLongPress: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val p = LocalPalette.current
    val focusManager = LocalFocusManager.current
    val realClipboard = LocalClipboardManager.current
    val haptics = LocalHaptics.current
    val state = remember { ReplySelectionState() }
    val guard = remember { ReplyLinkGuard() }
    val clipboard = remember(realClipboard) { SelectionClipboard(realClipboard, state) }
    val toolbar = remember(state) { ReplyTextToolbar(state) }
    val selectionColors = remember(p.accent) {
        TextSelectionColors(handleColor = p.accent, backgroundColor = p.accent.copy(alpha = 0.32f))
    }
    val copiedCb by rememberUpdatedState(onCopied)
    val quoteCb by rememberUpdatedState(onQuoteSelection)
    val holdCb by rememberUpdatedState(onHoldChange)
    val unhandledCb by rememberUpdatedState(onUnhandledLongPress)
    val report: (Boolean) -> Unit = remember(state) {
        { h ->
            if (h != state.reportedHold) {
                state.reportedHold = h
                holdCb(h)
            }
        }
    }

    val holding = state.pressHold || state.hasActiveSelection
    LaunchedEffect(holding) { report(holding) }
    DisposableEffect(state) {
        onDispose {
            state.hide()
            state.quoteSink = null
            report(false)
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned {
                val w = it.positionInWindow()
                val r = it.positionInRoot()
                state.originWindow = w
                state.windowOffset = Offset(w.x - r.x, w.y - r.y)
            }
            .onFocusChanged {
                state.focused = it.hasFocus
                if (!it.hasFocus) state.hide()
            }
            .pointerInput(state, guard, focusManager) {
                // 在 Initial 捕获按下，在 Final 观察子控件消费与抬手，避免早于 SelectionContainer 的 showMenu()。
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (down.type == PointerType.Stylus || down.type == PointerType.Eraser) {
                        return@awaitEachGesture
                    }
                    val selectedAtDown = state.hasActiveSelection
                    guard.onDown(selectedAtDown)
                    val timeout = viewConfiguration.longPressTimeoutMillis
                    val slop = viewConfiguration.touchSlop
                    var heldMs = 0L
                    var moved = false
                    var downConsumedByChild = down.isConsumed
                    var downFinalChecked = false
                    val ended = withTimeoutOrNull(timeout) {
                        var done = false
                        while (!done) {
                            val c = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id }
                            val isFirstDownFinal = !downFinalChecked
                            if (isFirstDownFinal) {
                                downFinalChecked = true
                                if (c?.isConsumed == true) downConsumedByChild = true
                            }
                            when {
                                c == null -> { moved = true; done = true }
                                !c.pressed -> { heldMs = c.uptimeMillis - down.uptimeMillis; done = true }
                                !isFirstDownFinal && c.isConsumed -> { moved = true; done = true }
                                (c.position - down.position).getDistance() > slop -> { moved = true; done = true }
                            }
                        }
                        true
                    }
                    if (ended == null) {
                        guard.onLongPress()
                        state.pressHold = true
                        report(true)
                        haptics?.click()
                        var unhandledFired = false
                        try {
                            var pressed = true
                            if (!downConsumedByChild && !selectedAtDown && unhandledCb != null) {
                                val settled = withTimeoutOrNull(60L) {
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Final)
                                        if (!ev.changes.any { it.pressed }) {
                                            pressed = false
                                            return@withTimeoutOrNull true
                                        }
                                        val c = ev.changes.firstOrNull { it.id == down.id }
                                        if (c != null && (c.position - down.position).getDistance() > slop) {
                                            return@withTimeoutOrNull true
                                        }
                                    }
                                }
                                if (settled == null && pressed && !state.focused && !state.visible) {
                                    unhandledFired = true
                                    unhandledCb?.invoke()
                                }
                            }
                            while (pressed) {
                                pressed = awaitPointerEvent(PointerEventPass.Final).changes.any { it.pressed }
                            }
                        } finally {
                            state.pressHold = false
                        }
                        val activeNow = state.hasActiveSelection
                        report(activeNow)
                        if (!activeNow && !unhandledFired && !selectedAtDown && !downConsumedByChild) {
                            unhandledCb?.invoke()
                        }
                    } else if (!moved) {
                        if (heldMs >= timeout) {
                            guard.onLongPress()
                            if (!state.hasActiveSelection && !selectedAtDown && !downConsumedByChild) {
                                unhandledCb?.invoke()
                            }
                        } else if (selectedAtDown) {
                            focusManager.clearFocus() // 单击正文：原生取消选区，同时释放持有
                        }
                    }
                }
            },
    ) {
        CompositionLocalProvider(
            LocalClipboardManager provides clipboard,
            LocalTextToolbar provides toolbar,
            LocalTextSelectionColors provides selectionColors,
            LocalReplyLinkGuard provides guard,
        ) {
            SelectionContainer { content() }
        }
        if (state.visible) {
            ReplySelectionMenu(
                state = state,
                onCopy = {
                    val cb = state.onCopy
                    if (cb != null) {
                        try {
                            cb()
                            copiedCb()
                        } finally {
                            focusManager.clearFocus()
                        }
                    }
                },
                onQuote = {
                    val cb = state.onCopy
                    if (cb != null) {
                        state.quoteSink = { quoteCb(it) }
                        try {
                            cb()
                        } finally {
                            state.quoteSink = null
                            focusManager.clearFocus()
                        }
                    }
                },
                onSelectAll = { state.onSelectAll?.invoke() },
                onClose = { focusManager.clearFocus() },
            )
        }
    }
}

private class MenuPositionProvider(
    private val state: ReplySelectionState,
    private val gap: Float,
    private val handle: Float,
    private val margin: Int,
    private val safeTop: Float,
    private val bottomInset: Float,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        // 选区矩形是 showMenu 时刻的根坐标：补偿 window 与 root 的差，再补偿此后列表滚动造成的锚点位移。
        val dx = anchorBounds.left - state.originAtShow.x + state.windowOffset.x
        val dy = anchorBounds.top - state.originAtShow.y + state.windowOffset.y
        val r = state.rect
        val cx = (r.left + r.right) / 2f + dx
        val maxX = (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin)
        val x = (cx - popupContentSize.width / 2f).toInt().coerceIn(margin, maxX)
        val y = replyMenuTop(
            selTop = r.top + dy,
            selBottom = r.bottom + dy,
            menuHeight = popupContentSize.height.toFloat(),
            gap = gap,
            handleAllowance = handle,
            safeTop = safeTop,
            safeBottom = windowSize.height - bottomInset,
        )
        return IntOffset(x, y.toInt())
    }
}

@Composable
private fun ReplySelectionMenu(
    state: ReplySelectionState,
    onCopy: () -> Unit,
    onQuote: () -> Unit,
    onSelectAll: () -> Unit,
    onClose: () -> Unit,
) {
    val p = LocalPalette.current
    val density = LocalDensity.current
    val safeTop = WindowInsets.statusBars.getTop(density) + with(density) { 6.dp.toPx() }
    val bottomInset = WindowInsets.navigationBars.getBottom(density) + with(density) { 8.dp.toPx() }
    val provider = remember(state.rev, safeTop, bottomInset) {
        with(density) {
            MenuPositionProvider(
                state = state,
                gap = 8.dp.toPx(),
                handle = 30.dp.toPx(),
                margin = 8.dp.roundToPx(),
                safeTop = safeTop,
                bottomInset = bottomInset,
            )
        }
    }
    val shape = RoundedCornerShape(14.dp)
    Popup(
        popupPositionProvider = provider,
        properties = PopupProperties(focusable = false, clippingEnabled = false),
    ) {
        Row(
            Modifier
                .shadow(8.dp, shape, ambientColor = ShadowTint, spotColor = ShadowTint)
                .clip(shape)
                .background(if (p.isDark) p.cardHigh else p.card)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MenuItem("复制", p.text, onCopy)
            MenuItem("引用", p.text, onQuote)
            if (state.canSelectAll) MenuItem("全选", p.text, onSelectAll)
            IconBtn(Icons.close, "取消选择", onClose, tint = p.muted, size = 40.dp, iconSize = 15.dp)
        }
    }
}

@Composable
private fun MenuItem(label: String, color: Color, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = color,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 11.dp),
    )
}
