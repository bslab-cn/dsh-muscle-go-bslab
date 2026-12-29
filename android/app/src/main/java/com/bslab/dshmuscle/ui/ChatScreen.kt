package com.bslab.dshmuscle.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.Link
import com.bslab.dshmuscle.RemoteUiEvent
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.ApprovalCopy
import com.bslab.dshmuscle.data.AutoResumeItem
import com.bslab.dshmuscle.data.ChatImageRefs
import com.bslab.dshmuscle.data.ChatItem
import com.bslab.dshmuscle.data.ChoiceCardKey
import com.bslab.dshmuscle.data.ChoiceCardStore
import com.bslab.dshmuscle.data.DrivingBriefEngine
import com.bslab.dshmuscle.data.FailedSendStore
import com.bslab.dshmuscle.data.HostRequest
import com.bslab.dshmuscle.data.NumberedChoicesParser
import com.bslab.dshmuscle.data.OfflineOutboxStore
import com.bslab.dshmuscle.data.OutboxEntry
import com.bslab.dshmuscle.data.QueuedPromptItem
import com.bslab.dshmuscle.data.SessionChangesSummary
import com.bslab.dshmuscle.data.TextLocalization
import com.bslab.dshmuscle.data.TransportRoute
import com.bslab.dshmuscle.data.TransportRouteResolver
import com.bslab.dshmuscle.data.extractSessionChanges
import com.bslab.dshmuscle.data.formatChoicePayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private enum class ChatSheet { None, More, Model, Permission, Rename, Archive, Question, Changes, Subagents, Artifacts }

private const val LOAD_MORE_KEY = "load-more"

/** Vertical rhythm: a new question opens a wide gap, work and its result sit close together. */
private fun gapAbove(prev: DisplayRow?, row: DisplayRow): Dp {
    fun isUser(r: DisplayRow?) = r is DisplayRow.Single && r.item is ChatItem.User
    return when {
        prev == null -> 0.dp
        isUser(row) -> if (isUser(prev)) 10.dp else 26.dp
        isUser(prev) -> 16.dp
        prev is DisplayRow.Process -> 6.dp
        row is DisplayRow.Process -> 12.dp
        else -> 12.dp
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    state: UiState,
    vm: AppViewModel,
    onOpenDrawer: () -> Unit,
    sidebarPinned: Boolean = false,
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val haptics = LocalHaptics.current
    val chat = state.chat ?: return
    val proj = chat.projections
    TurnDoneBuzz(vm)
    val waiting = rememberCommandCenterSnapshot(state)
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf(ChatSheet.None) }
    val exportStatus by vm.conversationExportStatus.collectAsStateWithLifecycle()
    var pendingExportSnapshot by remember { mutableStateOf<com.bslab.dshmuscle.data.ConversationExportSnapshot?>(null) }
    val exportMarkdownLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        val snapshot = pendingExportSnapshot
        pendingExportSnapshot = null
        if (uri == null || snapshot == null) {
            if (snapshot != null) vm.onConversationExportCancelled()
            return@rememberLauncherForActivityResult
        }
        vm.exportConversationMarkdown(snapshot, uri)
    }
    val requests = state.requests.filter { it.sessionId == chat.sessionId }
    val approval = requests.filterIsInstance<HostRequest.Approval>().firstOrNull()
    val question = requests.filterIsInstance<HostRequest.Ask>().firstOrNull()
    val model = proj.nextModel ?: state.catalog?.default
    LaunchedEffect(question) { if (question == null && sheet == ChatSheet.Question) sheet = ChatSheet.None }
    val density = LocalDensity.current
    val list = rememberSaveable(chat.sessionId, saver = LazyListState.Saver) { LazyListState() }
    val follow = rememberSaveable(chat.sessionId, saver = TailFollow.Saver) { TailFollow() }
    val snapPx = with(density) { 72.dp.roundToPx() }
    val currentHostId = state.host?.deviceId.orEmpty()
    var holdKey by remember(currentHostId, chat.sessionId) { mutableStateOf<String?>(null) }
    var heldRow by remember(currentHostId, chat.sessionId) { mutableStateOf<DisplayRow.Single?>(null) }
    var heldPrevKey by remember(currentHostId, chat.sessionId) { mutableStateOf<String?>(null) }
    val selectionHold = holdKey != null
    val selectionHoldNow by rememberUpdatedState(selectionHold)

    val imeInsets = WindowInsets.ime
    val imeVisible by remember(density, imeInsets) { derivedStateOf { imeInsets.getBottom(density) > 0 } }
    val imeVisibleNow by rememberUpdatedState(imeVisible)
    val focusManager = LocalFocusManager.current
    BackHandler(enabled = selectionHold) { focusManager.clearFocus() }
    var composerCollapsed by remember(chat.sessionId) { mutableStateOf(false) }

    // Scrolling back pauses following; settling at the end resumes it and brings the input box back.
    LaunchedEffect(list, follow) {
        snapshotFlow { list.isScrollInProgress }.drop(1).filter { !it }.collect {
            follow.onSettled(list.distanceToEnd(), snapPx)
            if (follow.following) composerCollapsed = false
        }
    }
    // Every layout pass — new text, a choice card, a picture that finished loading, the keyboard —
    // ends at the newest line while following. 选字期间不跟；释放时也不强制跳底。
    LaunchedEffect(list, follow) {
        snapshotFlow { list.layoutInfo }.collect {
            if (follow.following && !selectionHoldNow && !list.isScrollInProgress && list.distanceToEnd() != 0) list.jumpToEnd()
        }
    }

    val collapsePx = with(density) { 56.dp.toPx() }
    val scrollWatch = remember(chat.sessionId, focusManager) {
        object : NestedScrollConnection {
            private var travelled = 0f
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (selectionHoldNow || source != NestedScrollSource.UserInput || available.y == 0f) return Offset.Zero
                if ((available.y > 0f) != (travelled > 0f)) travelled = 0f
                travelled += available.y
                follow.onUserDrag(available.y, list.canScrollBackward)
                if (abs(travelled) > collapsePx) {
                    if (imeVisibleNow) focusManager.clearFocus()
                    // Only reading back makes room; moving towards the end never hides the input box.
                    if (travelled > 0f && !follow.following) composerCollapsed = true
                }
                return Offset.Zero
            }
        }
    }
    // Settled rows only: streaming tokens change the tail draft, never the heavy image analysis.
    val tailDraft = chat.rows.lastOrNull() as? ChatItem.Draft
    val settledRows = if (tailDraft != null) chat.rows.dropLast(1) else chat.rows
    val preparedRows = remember(settledRows) { ChatImageRefs.withToolImages(settledRows) }
    val hiddenDeliverables = remember(preparedRows) { ChatImageRefs.hiddenDeliverableKeys(preparedRows) }
    val displayRows = remember(preparedRows, tailDraft, chat.running, state.conciseMode, hiddenDeliverables) {
        buildTimeline(if (tailDraft != null) preparedRows + tailDraft else preparedRows, chat.running, state.conciseMode, hiddenDeliverables)
    }
    val deliveredPaths = remember(preparedRows) { preparedRows.filterIsInstance<ChatItem.Deliverable>().mapTo(HashSet<String>()) { it.path } }
    val shownRows = remember(displayRows, heldRow, heldPrevKey) {
        val held = heldRow
        if (held == null) {
            displayRows
        } else {
            pinHeldRow(
                rows = displayRows,
                held = held,
                heldKey = held.key,
                prevKey = heldPrevKey,
                keyOf = { it.key },
                isReplacement = { it is DisplayRow.Single && it.item is ChatItem.Assistant },
            )
        }
    }
    val changesSummary by produceState(
        initialValue = SessionChangesSummary(emptyList(), emptyList()),
        key1 = settledRows,
        key2 = chat.running,
    ) {
        if (chat.running) delay(180)
        value = withContext(Dispatchers.Default) { extractSessionChanges(settledRows) }
    }
    val sessionArtifacts by produceState(
        initialValue = emptyList<SessionArtifact>(),
        key1 = settledRows,
        key2 = chat.running,
    ) {
        if (chat.running) delay(180)
        value = withContext(Dispatchers.Default) { extractSessionArtifacts(settledRows) }
    }
    var editingQueued by remember { mutableStateOf<QueuedPromptItem?>(null) }
    var quoteTargetText by remember { mutableStateOf<String?>(null) }
    val pendingAutoResume = state.autoResume?.pending.orEmpty()
    val choiceStore = remember { ChoiceCardStore() }
    val imageSource = remember(vm, currentHostId, chat.sessionId) { vm.chatImageSource(currentHostId, chat.sessionId) }
    var choiceStoreRev by remember { mutableIntStateOf(0) }
    val remoteHud by vm.remoteHud.collectAsStateWithLifecycle()
    val lastAssistantChoiceInfo = remember(settledRows, chat.running, question, currentHostId, chat.sessionId) {
        if (chat.running || question != null) {
            null
        } else {
            val lastRow = settledRows.lastOrNull() as? ChatItem.Assistant
            lastRow?.let { row ->
                val visibleText = DrivingBriefEngine.stripVoiceBriefMarkup(row.text)
                val doc = NumberedChoicesParser.parse(visibleText)
                if (doc.hasChoices) {
                    val key = ChoiceCardKey(
                        hostId = currentHostId,
                        sessionId = chat.sessionId,
                        messageKey = row.key,
                        contentHash = visibleText.hashCode(),
                    )
                    key to doc
                } else {
                    null
                }
            }
        }
    }
    val activeRemoteChoiceInfo = remember(lastAssistantChoiceInfo, choiceStoreRev) {
        lastAssistantChoiceInfo?.takeIf { (cardKey, _) ->
            val st = choiceStore.stateFor(cardKey)
            !st.submitted && !st.submitting
        }
    }
    LaunchedEffect(
        imeVisible,
        sheet,
        quoteTargetText,
        editingQueued,
        state.filesListing,
        activeRemoteChoiceInfo,
        choiceStoreRev,
        requests,
    ) {
        val selections = activeRemoteChoiceInfo?.let { (cardKey, _) ->
            choiceStore.stateFor(cardKey).selections
        }.orEmpty()
        vm.updateRemoteChatContext(
            imeVisible = imeVisible,
            overlayOpen = sheet != ChatSheet.None || quoteTargetText != null || editingQueued != null || state.filesListing != null,
            choiceCardKey = activeRemoteChoiceInfo?.first,
            choiceDoc = activeRemoteChoiceInfo?.second,
            currentSelections = selections,
        )
    }
    DisposableEffect(Unit) {
        onDispose { vm.clearRemoteChatContext() }
    }
    val latestActiveChoiceInfo by rememberUpdatedState(activeRemoteChoiceInfo)
    val remoteComposerCommands = remember(chat.sessionId) { MutableSharedFlow<RemoteComposerCommand>(extraBufferCapacity = 8) }
    LaunchedEffect(vm, currentHostId, chat.sessionId) {
        vm.remoteUiEvents.collect { ev ->
            when (ev) {
                is RemoteUiEvent.ScrollChat -> {
                    val vp = list.layoutInfo.viewportSize.height
                    val distance = (if (vp > 0) vp else 720) * 0.65f * ev.direction
                    if (ev.direction < 0) follow.onUserDrag(1f, list.canScrollBackward)
                    list.animateScrollBy(distance)
                }
                RemoteUiEvent.ExpandComposerForDraft -> {
                    composerCollapsed = false
                }
                RemoteUiEvent.SendStagedDraft -> {
                    composerCollapsed = false
                    remoteComposerCommands.tryEmit(RemoteComposerCommand.SendDraft)
                }
                RemoteUiEvent.ClearStagedDraft -> {
                    remoteComposerCommands.tryEmit(RemoteComposerCommand.ClearDraft)
                }
                is RemoteUiEvent.AppendAndSendDraft -> {
                    composerCollapsed = false
                    remoteComposerCommands.tryEmit(RemoteComposerCommand.AppendAndSendDraft(ev.text))
                }
                is RemoteUiEvent.SelectChoiceOption -> {
                    val info = latestActiveChoiceInfo ?: return@collect
                    if (info.first != ev.cardKey) return@collect
                    val group = info.second.groups.firstOrNull { it.id == ev.groupId } ?: return@collect
                    choiceStore.selectSingle(ev.cardKey, group, ev.marker)
                    choiceStoreRev++
                    if (ev.scrollToCard) list.glideToEnd()
                }
                is RemoteUiEvent.SubmitChoiceCard -> {
                    val info = latestActiveChoiceInfo ?: return@collect
                    if (info.first != ev.cardKey) return@collect
                    val doc = info.second
                    if (doc.isSingleQuickGroup) {
                        val sendText = ev.singleOptionSendText ?: ev.payloadText
                        val attempt = choiceStore.beginQuickSubmit(ev.cardKey) ?: return@collect
                        choiceStoreRev++
                        haptics?.confirm()
                        composerCollapsed = false
                        vm.sendChoiceText(currentHostId, chat.sessionId, sendText) { ok ->
                            if (choiceStore.finishSubmit(ev.cardKey, attempt, ok)) {
                                choiceStoreRev++
                            }
                        }
                    } else {
                        // Ensure payload selections are synced into choiceStore before beginSubmit.
                        val currentState = choiceStore.stateFor(ev.cardKey)
                        val attempt = choiceStore.beginSubmit(ev.cardKey, doc.groups)
                        if (attempt == null) {
                            if (!currentState.submitting && !currentState.submitted) {
                                vm.showError("请先选齐所有题组后再提交")
                            }
                            return@collect
                        }
                        choiceStoreRev++
                        haptics?.confirm()
                        composerCollapsed = false
                        vm.sendChoiceText(currentHostId, chat.sessionId, ev.payloadText) { ok ->
                            if (choiceStore.finishSubmit(ev.cardKey, attempt, ok)) {
                                choiceStoreRev++
                            }
                        }
                    }
                }
                else -> Unit
            }
        }
    }

    val clipboard = LocalClipboardManager.current
    fun copyCurrentSessionId() {
        if (chat.sessionId.isBlank()) {
            vm.notifyCopied("这个会话还没有编号")
        } else {
            val message = try {
                clipboard.setText(AnnotatedString(chat.sessionId))
                haptics?.tick()
                "已复制会话编号"
            } catch (_: RuntimeException) {
                "复制失败，请重试"
            }
            vm.notifyCopied(message)
        }
    }

    fun quoteIntoComposer(quoted: String) {
        if (quoted.isEmpty()) return
        composerCollapsed = false
        vm.insertIntoComposer(quoted)
    }

    fun exportMarkdown() {
        if (exportStatus != null) return
        val snapshot = vm.prepareConversationMarkdownExport() ?: return
        pendingExportSnapshot = snapshot
        runCatching { exportMarkdownLauncher.launch(snapshot.suggestedFileName) }.onFailure {
            pendingExportSnapshot = null
            vm.showError("无法打开系统保存位置选择器")
        }
    }

    // Older messages are inserted above; remember what was on screen so the view does not jump.
    var anchor by remember(chat.sessionId) { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    LaunchedEffect(shownRows.size) {
        if (anchor.isEmpty()) return@LaunchedEffect
        val offset = if (chat.hasMore) 1 else 0
        anchor.firstNotNullOfOrNull { (k, off) ->
            shownRows.indexOfFirst { it.key == k }.takeIf { it >= 0 }?.let { it to off }
        }?.let { (index, off) -> list.scrollToItem(index + offset, -off) }
        anchor = emptyList()
    }

    val place = listOf(state.host?.name.orEmpty(), chat.title).filter { it.isNotBlank() }.joinToString(" · ")
    var postponed by rememberSaveable(chat.sessionId) { mutableStateOf<String?>(null) }
    val request: HostRequest? = approval ?: question
    // Never slide an approval under fingers that are typing; a slim bar announces it instead.
    val showRequest = request != null && postponed != request.eventId && !imeVisible
    val latestReplyKey = remember(shownRows, chat.running) {
        if (chat.running) null
        else shownRows.lastOrNull { it is DisplayRow.Single && it.item is ChatItem.Assistant }?.key
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        ChatTopBar(
            state = state,
            title = chat.title,
            sidebarPinned = sidebarPinned,
            badge = waiting.badgeText,
            onMenu = onOpenDrawer,
            onRetry = vm::retryLink,
            onCopyId = ::copyCurrentSessionId,
            onOpenWaiting = { if (request != null && !showRequest) { focusManager.clearFocus(); postponed = null } else vm.openCommandCenter() },
            onScreen = vm::openRemoteScreen,
            onMore = { sheet = ChatSheet.More },
        )

        RemoteControlHud(
            hud = remoteHud,
            onStopAndSend = { vm.stopRemoteRecordingAndSend() },
            onCancelRecording = { vm.cancelRemoteRecording() },
            onSendStagedDraft = { vm.requestSendStagedDraft() },
            onClearStagedDraft = { vm.requestClearStagedDraft() },
        )
        CenteredMaxWidth(layout.chatMaxWidthDp) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                exportStatus?.let { statusText ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(Radius.medium).background(p.cardHigh).padding(start = 14.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(15.dp), color = p.accent, strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(statusText, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        TextAction("取消", { vm.cancelConversationExport() }, color = p.text2)
                    }
                }
                if (!imeVisible && !layout.isCompactHeight) {
                    if (proj.todos.isNotEmpty()) TodoPanel(proj.todos)
                    if (pendingAutoResume.isNotEmpty()) {
                        AutoResumeBanner(
                            items = pendingAutoResume,
                            onResumeAll = { vm.resumeAutoSessions(pendingAutoResume.map { it.sessionId }) },
                            onResumeOne = { id -> vm.resumeAutoSessions(listOf(id)) },
                            onDismissAll = { vm.dismissAutoResume(pendingAutoResume.map { it.sessionId }) },
                        )
                    }
                    chat.goal?.let { g -> GoalStrip(goal = g, onAction = vm::goalAction) }
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.constrainMaxWidth(layout.chatMaxWidthDp).fillMaxWidth().fillMaxHeight()) {
                if (chat.loading) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center).size(26.dp), color = p.accent, strokeWidth = 2.dp)
                } else if (chat.rows.isEmpty() && !chat.loadError.isNullOrBlank()) {
                    Column(
                        Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            chat.loadError,
                            style = MaterialTheme.typography.bodyMedium,
                            color = p.text2,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                        SoftButton(
                            "重新载入",
                            { vm.retryCurrentChatFollow() },
                            height = 44.dp,
                        )
                    }
                } else if (chat.rows.isEmpty()) {
                    EmptyChat(Modifier.align(Alignment.Center)) { prompt ->
                        composerCollapsed = false
                        vm.insertIntoComposer(prompt)
                    }
                } else {
                    CompositionLocalProvider(
                        LocalChatImages provides imageSource,
                        LocalDeliveredPaths provides deliveredPaths,
                    ) {
                        LazyColumn(
                            state = list,
                            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 16.dp),
                            modifier = Modifier.fillMaxSize().fadeEdges(bottom = 14.dp).nestedScroll(scrollWatch)
                                .pointerInput(selectionHold, focusManager) {
                                    if (!selectionHold) return@pointerInput
                                    // 仅响应没有被子控件消费的短按，保留列表滚动和选区手柄拖动。
                                    awaitEachGesture {
                                        val down = awaitFirstDown()
                                        val up = waitForUpOrCancellation()
                                        if (up != null && up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                                            focusManager.clearFocus()
                                        }
                                    }
                                },
                        ) {
                            if (chat.hasMore) {
                                item(key = LOAD_MORE_KEY, contentType = LOAD_MORE_KEY) {
                                    Box(Modifier.fillMaxWidth().padding(bottom = 14.dp), contentAlignment = Alignment.Center) {
                                        if (chat.loadingMore) {
                                            Box(Modifier.height(38.dp), contentAlignment = Alignment.Center) {
                                                CircularProgressIndicator(Modifier.size(17.dp), color = p.accent, strokeWidth = 2.dp)
                                            }
                                        } else {
                                            TextAction("看更早的消息", {
                                                anchor = list.layoutInfo.visibleItemsInfo
                                                    .filter { it.key != LOAD_MORE_KEY }
                                                    .map { it.key.toString() to it.offset }
                                                vm.loadEarlier()
                                            }, icon = Icons.history)
                                        }
                                    }
                                }
                            }
                            itemsIndexed(shownRows, key = { _, row -> row.key }, contentType = { _, row -> row::class }) { index, entry ->
                                Box(Modifier.fillMaxWidth().padding(top = gapAbove(shownRows.getOrNull(index - 1), entry))) {
                                    when (entry) {
                                        is DisplayRow.Process -> ProcessRow(
                                            row = entry,
                                            onCopied = { vm.notifyCopied() },
                                            onQuote = { raw -> quoteTargetText = raw },
                                            onQuoteSelection = { selected -> quoteIntoComposer(formatSelectionQuote(selected)) },
                                            onTranslate = vm::translateReasoning,
                                            onToggle = { open ->
                                                if (open) follow.pause() else scope.launch {
                                                    withFrameNanos { }
                                                    follow.onSettled(list.distanceToEnd(), snapPx)
                                                }
                                            },
                                        )
                                        is DisplayRow.ImageGroup -> ChatImageBubble(refs = entry.refs)
                                        is DisplayRow.Single -> {
                                            val fullAssistantVisibleText = (entry.item as? ChatItem.Assistant)?.let {
                                                DrivingBriefEngine.stripVoiceBriefMarkup(it.text)
                                            }
                                            val choiceDoc = if (
                                                entry.item is ChatItem.Assistant &&
                                                lastAssistantChoiceInfo?.first?.messageKey == entry.item.key
                                            ) {
                                                lastAssistantChoiceInfo.second
                                            } else {
                                                null
                                            }
                                            val renderItem = if (choiceDoc != null && entry.item is ChatItem.Assistant) {
                                                entry.item.copy(text = choiceDoc.bodyMarkdown)
                                            } else {
                                                entry.item
                                            }
                                            val skipEmptyChoiceBubble = choiceDoc != null &&
                                                renderItem is ChatItem.Assistant &&
                                                renderItem.text.isBlank() &&
                                                !renderItem.interrupted
                                            if (!skipEmptyChoiceBubble) key(currentHostId, chat.sessionId) {
                                                ChatRow(
                                                    item = renderItem,
                                                    conciseMode = state.conciseMode,
                                                    speakingKey = state.speakingKey,
                                                    fullQuoteText = fullAssistantVisibleText,
                                                    latestReply = entry.key == latestReplyKey && choiceDoc == null,
                                                    onCopied = { vm.notifyCopied() },
                                                    onQuote = { raw ->
                                                        if (renderItem is ChatItem.Assistant) {
                                                            quoteTargetText = fullAssistantVisibleText?.ifBlank { raw } ?: raw
                                                        } else {
                                                            quoteIntoComposer(raw)
                                                        }
                                                    },
                                                    onQuoteSelection = { selected -> quoteIntoComposer(formatSelectionQuote(selected)) },
                                                    onSelectionHold = { holding ->
                                                        if (holding) {
                                                            holdKey = entry.key
                                                            if (renderItem is ChatItem.Draft) {
                                                                heldRow = entry
                                                                heldPrevKey = shownRows.getOrNull(shownRows.indexOfFirst { it.key == entry.key } - 1)?.key
                                                            } else {
                                                                heldRow = null
                                                            }
                                                        } else if (holdKey == entry.key) {
                                                            holdKey = null
                                                            heldRow = null
                                                        }
                                                    },
                                                    onOpenFile = { path -> vm.downloadAndOpen(path) },
                                                    onToggleSpeak = vm::toggleSpeak,
                                                    onExportCard = { body -> vm.exportReplyCard(body, p.isDark) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            lastAssistantChoiceInfo?.let { (cardKey, doc) ->
                                val fullChoiceReplyText = (settledRows.lastOrNull() as? ChatItem.Assistant)?.let {
                                    DrivingBriefEngine.stripVoiceBriefMarkup(it.text)
                                }
                                val quoteFullReplyAction: (() -> Unit)? = fullChoiceReplyText
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { full -> { quoteTargetText = full } }
                                val remoteOnCard = remoteHud.connected && remoteHud.focus.choiceFocusActive && remoteHud.focus.focusedChoiceCardKey == cardKey
                                if (doc.isSingleQuickGroup) {
                                    val quickChoices = doc.groups[0].options.map { opt ->
                                        QuickChoice(opt.marker, opt.label, opt.recommended, opt.sendText)
                                    }
                                    item(key = "quick-choices-${cardKey.messageKey}") {
                                        val cardState = remember(cardKey, choiceStoreRev) { choiceStore.stateFor(cardKey) }
                                        Box(Modifier.padding(top = 14.dp)) {
                                            QuickChoiceCards(
                                                choices = quickChoices,
                                                enabled = state.link == Link.Online,
                                                busy = cardState.submitting || cardState.submitted,
                                                remoteFocusedMarker = if (remoteOnCard) remoteHud.focus.focusedOptionMarker else null,
                                                onPick = { c ->
                                                    val attempt = choiceStore.beginQuickSubmit(cardKey) ?: return@QuickChoiceCards
                                                    choiceStoreRev++
                                                    haptics?.click()
                                                    composerCollapsed = false
                                                    vm.sendChoiceText(currentHostId, chat.sessionId, c.sendText) { ok ->
                                                        if (choiceStore.finishSubmit(cardKey, attempt, ok)) {
                                                            choiceStoreRev++
                                                        }
                                                    }
                                                },
                                                onQuoteSelection = ::quoteIntoComposer,
                                                onQuoteFullReply = quoteFullReplyAction,
                                                onCopied = { vm.notifyCopied() },
                                            )
                                        }
                                    }
                                } else {
                                    item(key = "multi-choices-${cardKey.messageKey}") {
                                        val cardState = remember(cardKey, choiceStoreRev) { choiceStore.stateFor(cardKey) }
                                        Box(Modifier.padding(top = 14.dp)) {
                                            NumberedChoiceCard(
                                                groups = doc.groups,
                                                state = cardState,
                                                online = state.link == Link.Online,
                                                remoteFocusedGroupId = if (remoteOnCard) remoteHud.focus.focusedGroupId else null,
                                                remoteFocusedMarker = if (remoteOnCard) remoteHud.focus.focusedOptionMarker else null,
                                                onToggle = { group, marker ->
                                                    choiceStore.toggle(cardKey, group, marker)
                                                    choiceStoreRev++
                                                },
                                                onFillComposer = {
                                                    val payload = formatChoicePayload(doc.groups, choiceStore.stateFor(cardKey).selections)
                                                    if (payload.isNotBlank()) quoteIntoComposer(payload)
                                                },
                                                onSubmit = {
                                                    val latest = choiceStore.stateFor(cardKey)
                                                    val payload = formatChoicePayload(doc.groups, latest.selections)
                                                    if (payload.isBlank()) return@NumberedChoiceCard
                                                    val attempt = choiceStore.beginSubmit(cardKey, doc.groups) ?: return@NumberedChoiceCard
                                                    choiceStoreRev++
                                                    composerCollapsed = false
                                                    vm.sendChoiceText(currentHostId, chat.sessionId, payload) { ok ->
                                                        if (choiceStore.finishSubmit(cardKey, attempt, ok)) {
                                                            choiceStoreRev++
                                                        }
                                                    }
                                                },
                                                onQuoteSelection = ::quoteIntoComposer,
                                                onQuoteFullReply = quoteFullReplyAction,
                                                onCopied = { vm.notifyCopied() },
                                            )
                                        }
                                    }
                                }
                            }
                            if (chat.running && !timelineShowsActivity(displayRows)) {
                                item(key = "thinking") { Box(Modifier.padding(top = 16.dp)) { Thinking() } }
                            }
                        }
                    }
                }

                val awayFromEnd by remember(list) {
                    derivedStateOf { list.canScrollForward && (list.distanceToEnd()?.let { it > snapPx } ?: true) }
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = awayFromEnd && !chat.loading && chat.rows.isNotEmpty(),
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 12.dp),
                ) {
                    Box(
                        Modifier.size(44.dp).floating(CircleShape).clickable {
                            haptics?.tick()
                            follow.resume()
                            composerCollapsed = false
                            scope.launch { list.glideToEnd() }
                        },
                        contentAlignment = Alignment.Center,
                    ) { androidx.compose.material3.Icon(Icons.down, "回到底部", tint = p.accent, modifier = Modifier.size(21.dp)) }
                }
            }
        }

        CenteredMaxWidth(layout.chatMaxWidthDp) {
            Column(Modifier.fillMaxWidth()) {
                if (request != null && !showRequest) {
                    NoticeBar(
                        title = if (approval != null) ApprovalCopy.headline(approval.tool) else "电脑在问你",
                        body = if (approval != null) approval.reason.replace('\n', ' ') else question?.questions?.firstOrNull()?.question,
                        tone = Tone.Wait,
                        modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp),
                        onClick = { focusManager.clearFocus(); postponed = null },
                    ) { TextAction("查看", { focusManager.clearFocus(); postponed = null }, color = p.amber) }
                }
                if (proj.queued.isNotEmpty()) {
                    QueuedPromptsPanel(
                        items = proj.queued,
                        onSteer = vm::steerQueued,
                        onEdit = { editingQueued = it },
                        onRemove = vm::removeQueued,
                    )
                }
                OutboxBar(
                    entries = OfflineOutboxStore.forSession(state.outbox, state.host?.deviceId, chat.sessionId),
                    onCancel = vm::cancelOutboxEntry,
                )
                StylusQuoteBasketBar(
                    items = state.stylusQuotes,
                    onUndo = { vm.undoStylusQuote() },
                    onRemove = vm::removeStylusQuote,
                    onClear = vm::clearStylusQuotes,
                    onStageToComposer = {
                        composerCollapsed = false
                        vm.stageStylusQuotesToComposer()
                    },
                )
                if (showRequest) {
                    if (approval != null) {
                        val token = state.approvalTokens[approval.eventId]
                        key(token?.stableKey() ?: approval.eventId) {
                            ApprovalPanel(
                                req = approval,
                                place = place,
                                busy = approval.eventId in state.inFlightApprovalIds,
                                waitingMore = requests.size - 1,
                                remoteFocusedOption = if (
                                    remoteHud.connected &&
                                    remoteHud.focus.approvalFocusActive &&
                                    remoteHud.focus.approvalApprovalId == approval.eventId
                                ) {
                                    remoteHud.focus.approvalOption
                                } else {
                                    null
                                },
                                onLater = { postponed = approval.eventId },
                            ) { allow, always ->
                                if (allow) haptics?.confirm() else haptics?.reject()
                                vm.answerApproval(approval, allow, always, expectedToken = token)
                            }
                        }
                    } else if (question != null) {
                        key(question.eventId) {
                            QuestionPanel(
                                req = question,
                                place = place,
                                online = state.link == Link.Online,
                                onSubmit = { a -> vm.answerQuestion(question, a) },
                                onWriteOwn = { sheet = ChatSheet.Question },
                                onDecline = { vm.declineQuestion(question) },
                                onLater = { postponed = question.eventId },
                                onQuoteSelection = ::quoteIntoComposer,
                                onOpenFullQuote = { raw -> quoteTargetText = raw },
                                onCopied = { vm.notifyCopied() },
                                onOpenFile = { path -> vm.downloadAndOpen(path) },
                            )
                        }
                    }
                }

                val initialDraft = remember(chat.sessionId) { vm.getDraft(chat.sessionId) }
                val composerActions = remember(vm, chat.sessionId) {
                    ComposerActions(
                        onDraftChange = { t -> vm.saveDraft(chat.sessionId, t) },
                        onConsumeInsert = vm::consumeInsert,
                        onConsumeImage = vm::consumeCapturedImage,
                        onQueryFileRefs = vm::queryFileReferences,
                        onClearFileRefs = vm::clearFileReferences,
                        onAttachFile = vm::stageAttachmentFile,
                        onRemoveStagedFile = vm::removeStagedFile,
                        onExpand = { composerCollapsed = false },
                        onVoiceRecorded = vm::transcribeVoice,
                        onAttachVoice = vm::stageVoiceWav,
                        onHostDisplayAction = vm::triggerHostDisplay,
                        onOpenHostOps = vm::openHostOps,
                        onRegenGhost = { text -> vm.regenGhostSuggestion(chat.sessionId, text) },
                        onDismissGhost = vm::dismissGhostSuggestion,
                        onConsumeFailedSend = vm::consumeFailedSend,
                        onInputFocusChanged = vm::setComposerInputFocused,
                        onSubmit = { text, images, steer, cursor ->
                            vm.send(text, images, steer, cursor).also { sent -> if (sent) follow.resume() }
                        },
                        onStop = vm::stop,
                        onError = { msg -> vm.showError(msg) },
                    )
                }
                Composer(
                    props = ComposerProps(
                        sessionId = chat.sessionId,
                        initialDraft = initialDraft,
                        pendingInsert = state.pendingInsert,
                        pendingImage = state.pendingCapturedImage,
                        running = chat.running,
                        enabled = state.link == Link.Online,
                        offlineQueueEnabled = state.link != Link.Online && state.host != null,
                        commands = chat.commands,
                        fileRefs = chat.fileRefs,
                        stagedFiles = state.stagedFiles,
                        uploadingFile = state.uploadingFile,
                        collapsed = composerCollapsed,
                        transcribingVoice = state.transcribingVoice,
                        showHostControls = state.hostCapabilities.hasHostOps,
                        ghostSuggestion = state.activeGhostSuggestion(chat.sessionId),
                        ghostRegenerating = state.ghostRegenerating,
                        failedSend = state.failedSends[FailedSendStore.key(state.host?.deviceId, chat.sessionId)],
                        hidden = showRequest,
                        images = remember(chat.sessionId) { vm.composerImages(chat.sessionId) },
                    ),
                    actions = composerActions,
                    remoteCommands = remoteComposerCommands,
                    model = modelLabel(state.catalog, model).let { name ->
                        ComposerPick(name, "模型：$name，点按更换") { sheet = ChatSheet.Model }
                    },
                    access = permissionChipLabel(state)?.let { name ->
                        ComposerAccess(name, "权限：$name，点按更改", warn = proj.effectivePermission == "danger-full-access") {
                            sheet = ChatSheet.Permission
                        }
                    },
                    quota = { QuotaRing(state.quotaRemainPercent, { vm.openQuotas() }) },
                    status = buildList {
                        if (proj.planMode) add(ComposerStatus("先规划", "先规划已开，点按关闭", p.accent, close = true) { vm.togglePlanMode() })
                        if (chat.sessionId in state.autoApproveSessions) {
                            add(ComposerStatus("自动允许", "本会话自动允许已开，点按关闭", p.amber, close = true) { vm.disableAutoApprove(chat.sessionId) })
                        }
                        contextWarningPercent(proj.context?.fraction)?.let { used ->
                            add(
                                ComposerStatus("上下文 $used%", "上下文已用 $used%，点按看用量", if (used > 92) p.danger else p.amber, close = false) {
                                    vm.openQuotas()
                                },
                            )
                        }
                    },
                )
            }
        }
    }

    state.filesListing?.let { listing ->
        // The sheet is a separate window. Keep its scroll state, but don't cover a full-screen preview.
        val directoryScroll = remember(state.filesScopeSessionId ?: chat.sessionId, listing.path) { LazyListState() }
        if (state.imagePreview != null || state.videoPreview != null || state.audioPreview != null ||
            state.pdfPreview != null || state.officePreview != null || state.fileActionPreview != null ||
            state.textPreview != null || state.download != null
        ) return@let
        WorkspaceFilesSheet(
            listing = listing,
            listState = directoryScroll,
            onShareFile = { path, destination -> vm.downloadAndOpen(path, postAction = destination) },
            busy = state.filesBusy,
            preview = state.filePreview,
            previewBusy = state.filePreviewBusy,
            onOpenDir = vm::openWorkspaceFiles,
            onOpenFile = vm::openWorkspaceFile,
            onDownloadFile = { path, asTheme -> vm.downloadAndOpen(path, asTheme, external = true) },
            onLoadMoreLines = vm::loadMoreFileLines,
            onClosePreview = vm::closeFilePreview,
            onCite = vm::insertIntoComposer,
            onCopied = { vm.notifyCopied("已复制文件内容") },
            onDismiss = vm::closeWorkspaceFiles,
        )
    }

    when (sheet) {
        ChatSheet.More -> ChatMoreSheet(
            changes = changesSummary.totalCount,
            artifacts = sessionArtifacts.size,
            agents = proj.subagents.size + (proj.agentTeam?.teammates?.size ?: 0),
            exporting = exportStatus != null,
            onDismiss = { sheet = ChatSheet.None },
            onFiles = { sheet = ChatSheet.None; vm.openWorkspaceFiles() },
            onDriving = { sheet = ChatSheet.None; vm.enterDrivingMode() },
            onTerminal = { sheet = ChatSheet.None; vm.openTerminal() },
            onLinkage = { sheet = ChatSheet.None; vm.openLinkageHub() },
            onChanges = { sheet = ChatSheet.Changes },
            onArtifacts = { sheet = ChatSheet.Artifacts },
            onAgents = { sheet = ChatSheet.Subagents },
            onCompact = { sheet = ChatSheet.None; vm.compact() },
            onExport = { sheet = ChatSheet.None; exportMarkdown() },
            onCopyId = { sheet = ChatSheet.None; copyCurrentSessionId() },
            onDiagnostics = { sheet = ChatSheet.None; vm.openDiagnostics() },
            onRename = { sheet = ChatSheet.Rename },
            onFork = { sheet = ChatSheet.None; vm.fork(chat.sessionId) },
            onArchive = { sheet = ChatSheet.Archive },
        )
        ChatSheet.Model -> ModelSheet(state.catalog, model, vm::selectModel) { sheet = ChatSheet.None }
        ChatSheet.Permission -> PermissionSheet(
            presets = state.permissionPresets,
            current = proj.permission,
            planMode = proj.planMode,
            sandboxMode = proj.sandboxMode,
            onTogglePlan = vm::togglePlanMode,
            onPickSandbox = vm::setSandboxMode,
            onPick = vm::setPermission,
            onDismiss = { sheet = ChatSheet.None },
        )
        ChatSheet.Artifacts -> ArtifactsSheet(
            artifacts = sessionArtifacts,
            onOpenArtifact = { path -> vm.downloadAndOpen(path) },
            onDismiss = { sheet = ChatSheet.None },
        )
        ChatSheet.Changes -> ChangesSummarySheet(
            summary = changesSummary,
            onOpenFile = { path -> vm.downloadAndOpen(path) },
            onCite = { text -> vm.insertIntoComposer(text) },
            onDismiss = { sheet = ChatSheet.None },
        )
        ChatSheet.Subagents -> SubagentsSheet(
            subagents = proj.subagents,
            team = proj.agentTeam,
            onPromptSubagent = vm::promptSubagent,
            onInterruptSubagent = vm::interruptSubagent,
            onRefresh = vm::refreshCurrentProjections,
            onDismiss = { sheet = ChatSheet.None },
        )
        ChatSheet.Rename -> RenameDialog(chat.title, { vm.rename(chat.sessionId, it) }) { sheet = ChatSheet.None }
        ChatSheet.Archive -> ConfirmDialog("归档这个会话？", "「${chat.title}」会从列表里收起，随时可以在侧栏「已归档」里恢复。", "归档", onConfirm = { vm.archive(chat.sessionId) }) { sheet = ChatSheet.None }
        ChatSheet.Question -> question?.let {
            QuestionSheet(it, { a -> vm.answerQuestion(it, a) }, { vm.declineQuestion(it) }) { sheet = ChatSheet.None }
        }
        ChatSheet.None -> Unit
    }

    quoteTargetText?.let { raw ->
        QuotePickerSheet(
            rawText = raw,
            onConfirmQuote = { q ->
                composerCollapsed = false
                vm.insertIntoComposer(q)
            },
            onCopied = { msg -> vm.notifyCopied(msg) },
            onDismiss = { quoteTargetText = null },
        )
    }

    editingQueued?.let { item ->
        var text by remember(item.id) { mutableStateOf(item.text) }
        AlertDialog(
            onDismissRequest = { editingQueued = null },
            containerColor = p.card,
            shape = Radius.large,
            title = { Text("编辑排队消息", style = MaterialTheme.typography.titleLarge, color = p.text) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 5,
                    shape = Radius.small,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = text.isNotBlank(),
                    onClick = {
                        vm.editQueued(item.id, text)
                        editingQueued = null
                    },
                ) {
                    Text("保存", color = p.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingQueued = null }) {
                    Text("取消", color = p.muted)
                }
            },
        )
    }
}

/** Short permission name for the composer row. */
private fun permissionChipLabel(state: UiState): String? {
    val effective = state.chat?.projections?.effectivePermission ?: return null
    return when (effective) {
        "read-only" -> "只读"
        "danger-full-access" -> "完全访问"
        "workspace-write" -> "工作区"
        else -> state.permissionPresets.firstOrNull { it.value == effective }
            ?.let { TextLocalization.localizePermissionPreset(it.value, it.name, it.description).first }
            ?: effective
    }.takeIf { it.isNotBlank() }
}

/** Three fixed entries; the waiting badge only exists while something waits. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatTopBar(
    state: UiState,
    title: String,
    sidebarPinned: Boolean,
    badge: String,
    onMenu: () -> Unit,
    onRetry: () -> Unit,
    onCopyId: () -> Unit,
    onOpenWaiting: () -> Unit,
    onScreen: () -> Unit,
    onMore: () -> Unit,
) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val haptics = LocalHaptics.current
    val compact = LocalWindowLayout.current.isCompactHeight
    val host = state.host?.name ?: "电脑"
    val (subtitle, dot) = when (TransportRouteResolver.resolve(state.link, state.negotiatedTransport)) {
        TransportRoute.QuicIpv6Direct -> "$host · QUIC IPv6 穿墙直连" to p.mint
        TransportRoute.QuicLanDirect -> "$host · QUIC 局域网直连" to p.mint
        TransportRoute.LanDirect -> "$host · 局域网直连" to p.mint
        TransportRoute.Ipv6Direct -> "$host · IPv6 直连" to p.mint
        TransportRoute.P2pDirect -> "$host · 点对点直连" to p.mint
        TransportRoute.MlnkRelay -> "$host · 纯二进制云中转" to p.accent
        TransportRoute.CloudRelay -> host to p.amber
        TransportRoute.Connecting -> "正在连接 $host" to p.amber
        TransportRoute.Reconnecting -> "正在重连 $host" to p.amber
        TransportRoute.Offline -> "已断开，点这里重连" to p.danger
    }
    Row(
        Modifier
            .fillMaxWidth()
            .let { if (glass.active) it.background(p.ink.copy(alpha = glass.barAlpha)) else it }
            .statusBarsPadding()
            .heightIn(min = if (compact) 46.dp else 58.dp)
            .padding(horizontal = 8.dp, vertical = if (compact) 0.dp else 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBtn(Icons.menu, if (sidebarPinned) "收起或展开侧栏" else "打开侧栏", onMenu, size = 46.dp, iconSize = 23.dp)
        Column(
            Modifier
                .weight(1f)
                .clip(Radius.small)
                .combinedClickable(onClick = onRetry, onLongClick = { haptics?.click(); onCopyId() })
                .padding(start = 4.dp, end = 6.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontSize = 17.fsp, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!compact || state.link != Link.Online) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(dot, pulse = state.link == Link.Connecting || state.link == Link.Reconnecting, size = 7)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.link == Link.Offline) p.danger else p.text2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (badge.isNotEmpty()) {
            Text(
                badge,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                color = p.amber,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(p.amberSoft)
                    .clickable { haptics?.tick(); onOpenWaiting() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Spacer(Modifier.width(2.dp))
        }
        if (state.hostCapabilities.hasFreefallScreen) IconBtn(Icons.screen, "电脑副屏", onScreen, size = 46.dp, iconSize = 23.dp)
        IconBtn(Icons.more, "更多", onMore, size = 42.dp, iconSize = 21.dp)
    }
}

/** Everything about this conversation that is not needed all the time, sorted by how often it is used. */
@Composable
private fun ChatMoreSheet(
    changes: Int,
    artifacts: Int,
    agents: Int,
    exporting: Boolean,
    onDismiss: () -> Unit,
    onFiles: () -> Unit,
    onDriving: () -> Unit,
    onTerminal: () -> Unit,
    onLinkage: () -> Unit,
    onChanges: () -> Unit,
    onArtifacts: () -> Unit,
    onAgents: () -> Unit,
    onCompact: () -> Unit,
    onExport: () -> Unit,
    onCopyId: () -> Unit,
    onDiagnostics: () -> Unit,
    onRename: () -> Unit,
    onFork: () -> Unit,
    onArchive: () -> Unit,
) {
    val p = LocalPalette.current
    fun count(n: Int) = if (n > 0) n.toString() else null
    Sheet(onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionTile(Icons.folderOpen, "文件", Modifier.weight(1f), onClick = onFiles)
                ActionTile(Icons.driving, "开车模式", Modifier.weight(1f), onClick = onDriving)
                ActionTile(Icons.terminal, "终端", Modifier.weight(1f), onClick = onTerminal)
                ActionTile(Icons.bolt, "联动", Modifier.weight(1f), onClick = onLinkage)
            }
            RowGroup(color = p.cardHigh, inset = 52.dp) {
                row { ListRow("改动总览", icon = Icons.compare, value = count(changes), minHeight = 50.dp, onClick = onChanges) }
                row { ListRow("产出文件", icon = Icons.archive, value = count(artifacts), minHeight = 50.dp, onClick = onArtifacts) }
                row { ListRow("子代理与团队", icon = Icons.users, value = count(agents), minHeight = 50.dp, onClick = onAgents) }
            }
            RowGroup(color = p.cardHigh, inset = 52.dp) {
                row { ListRow("压缩上下文", icon = Icons.compress, minHeight = 50.dp, onClick = onCompact) }
                row { ListRow("导出为 Markdown", icon = Icons.download, value = if (exporting) "导出中" else null, minHeight = 50.dp, enabled = !exporting, onClick = onExport) }
                row { ListRow("连接诊断", icon = Icons.gauge, minHeight = 50.dp, onClick = onDiagnostics) }
                row { ListRow("复制会话编号", icon = Icons.copy, minHeight = 50.dp, onClick = onCopyId) }
            }
            RowGroup(color = p.cardHigh, inset = 52.dp) {
                row { ListRow("重命名", icon = Icons.edit, minHeight = 50.dp, onClick = onRename) }
                row { ListRow("从这里分叉", icon = Icons.fork, minHeight = 50.dp, onClick = onFork) }
                row { ListRow("归档", icon = Icons.archive, minHeight = 50.dp, onClick = onArchive) }
            }
        }
    }
}

private val STARTERS = listOf(
    "看看这个项目" to "先帮我看看当前工作区有哪些文件和近期改动",
    "梳理待办" to "帮我梳理一下当前项目接下来最值得优先做的 3 件事",
    "总结进展" to "总结一下这个项目最近的提交记录和当前进展",
    "写个小脚本" to "帮我写一个小脚本解决下面这个重复操作：",
)

@Composable
private fun EmptyChat(modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    val p = LocalPalette.current
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (!LocalWindowLayout.current.isCompactHeight) {
            Text("想让电脑做什么？", style = MaterialTheme.typography.headlineSmall, color = p.text)
            Spacer(Modifier.height(18.dp))
        }
        STARTERS.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { (label, prompt) -> SoftButton(label, { onPick(prompt) }, Modifier.weight(1f), height = 48.dp) }
            }
        }
    }
}

@Composable
private fun AutoResumeBanner(
    items: List<AutoResumeItem>,
    onResumeAll: () -> Unit,
    onResumeOne: (String) -> Unit,
    onDismissAll: () -> Unit,
) {
    val p = LocalPalette.current
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(Radius.medium).background(p.cardHigh)) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 48.dp).padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "电脑重启过，${items.size} 个会话可以接着跑",
                style = MaterialTheme.typography.bodyMedium,
                color = p.text,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            TextAction("忽略", onDismissAll, color = p.text2)
            TextAction("全部继续", onResumeAll)
        }
        if (expanded) {
            items.forEach { item ->
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.title?.takeIf { it.isNotBlank() } ?: item.sessionId.take(10),
                        style = MaterialTheme.typography.bodySmall,
                        color = p.text2,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextAction("继续", { onResumeOne(item.sessionId) })
                }
            }
        }
    }
}

@Composable
private fun QueuedPromptsPanel(
    items: List<QueuedPromptItem>,
    onSteer: (String) -> Unit,
    onEdit: (QueuedPromptItem) -> Unit,
    onRemove: (String) -> Unit,
) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp).panel(Radius.medium, p.cardHigh)
            .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 2.dp),
    ) {
        Text("排队中，电脑忙完就处理", style = MaterialTheme.typography.labelMedium, color = p.text2)
        items.forEach { item ->
            val isSteer = item.target == "next-step"
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                if (isSteer) {
                    Tag("插话", Tone.Soft)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    item.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (item.id.isNotBlank()) {
                    if (!isSteer) IconBtn(Icons.enter, "改为插话，马上生效", { onSteer(item.id) }, tint = p.text2, size = 38.dp, iconSize = 17.dp)
                    IconBtn(Icons.edit, "编辑", { onEdit(item) }, tint = p.text2, size = 38.dp, iconSize = 16.dp)
                    IconBtn(Icons.close, "取消这条", { onRemove(item.id) }, tint = p.text2, size = 38.dp, iconSize = 17.dp)
                }
            }
        }
    }
}

/** Messages held back while offline; each can still be withdrawn. */
@Composable
private fun OutboxBar(entries: List<OutboxEntry>, onCancel: (String) -> Unit) {
    if (entries.isEmpty()) return
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp).clip(Radius.medium).background(p.amberSoft)
            .padding(start = 14.dp, end = 4.dp, top = 9.dp, bottom = 3.dp),
    ) {
        Text("已暂存 ${entries.size} 条，连上电脑后自动发送", style = MaterialTheme.typography.bodySmall, color = p.amber)
        entries.forEach { entry ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    OfflineOutboxStore.preview(entry),
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextAction("撤回", { onCancel(entry.id) })
            }
        }
    }
}
