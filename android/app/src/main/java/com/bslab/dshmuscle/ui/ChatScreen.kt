package com.bslab.dshmuscle.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.Link
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.AutoResumeItem
import com.bslab.dshmuscle.data.ChatItem
import com.bslab.dshmuscle.data.ChoiceCardKey
import com.bslab.dshmuscle.data.ChoiceCardStore
import com.bslab.dshmuscle.data.HostRequest
import com.bslab.dshmuscle.data.NumberedChoicesParser
import com.bslab.dshmuscle.data.QueuedPromptItem
import com.bslab.dshmuscle.data.extractSessionChanges
import com.bslab.dshmuscle.data.formatChoicePayload
import kotlinx.coroutines.launch

private enum class ChatSheet { None, Model, Permission, Rename, Archive, Question, Changes, Subagents, Artifacts }

private sealed interface DisplayRow {
    val key: String
    data class Single(val item: ChatItem) : DisplayRow {
        override val key: String get() = item.key
    }
    data class ToolGroup(
        val tools: List<ChatItem.Tool>,
        val pendingTool: String? = null,
        val isActiveTail: Boolean = false,
    ) : DisplayRow {
        override val key: String get() = "tg-" + (tools.firstOrNull()?.key ?: pendingTool.orEmpty())
    }
    data class ReasoningGroup(
        val firstKey: String,
        val text: String,
        val live: Boolean,
        val streamStartedAtMs: Long = 0L,
        val streamFirstTokenAtMs: Long? = null,
        val streamEstTokens: Int = 0,
    ) : DisplayRow {
        override val key: String get() = "rg-$firstKey"
    }
}

private fun groupRows(rows: List<ChatItem>, turnRunning: Boolean, conciseMode: Boolean = false): List<DisplayRow> {
    if (conciseMode) {
        val out = mutableListOf<DisplayRow>()
        for (row in rows) {
            when (row) {
                is ChatItem.User -> out += DisplayRow.Single(row)
                is ChatItem.Deliverable -> out += DisplayRow.Single(row)
                is ChatItem.Outcome -> if (row.error) out += DisplayRow.Single(row)
                is ChatItem.Assistant -> if (row.text.isNotBlank() || row.interrupted) out += DisplayRow.Single(row)
                is ChatItem.Draft -> if (row.text.isNotBlank()) out += DisplayRow.Single(row)
                is ChatItem.Tool -> Unit
            }
        }
        return out
    }
    val out = mutableListOf<DisplayRow>()
    val toolBuf = mutableListOf<ChatItem.Tool>()
    var pendingTool: String? = null
    var reasonKey: String? = null
    val reasonBuf = mutableListOf<String>()
    var reasonLive = false
    var reasonStartedAtMs = 0L
    var reasonFirstTokenAtMs: Long? = null
    var reasonEstTokens = 0

    fun flushTools() {
        if (toolBuf.isNotEmpty() || pendingTool != null) {
            out += DisplayRow.ToolGroup(toolBuf.toList(), pendingTool = pendingTool)
            toolBuf.clear()
            pendingTool = null
        }
    }

    fun flushReason() {
        if (reasonBuf.isNotEmpty()) {
            out += DisplayRow.ReasoningGroup(
                firstKey = reasonKey ?: "r",
                text = reasonBuf.joinToString("\n\n"),
                live = reasonLive,
                streamStartedAtMs = reasonStartedAtMs,
                streamFirstTokenAtMs = reasonFirstTokenAtMs,
                streamEstTokens = reasonEstTokens,
            )
            reasonKey = null
            reasonBuf.clear()
            reasonLive = false
            reasonStartedAtMs = 0L
            reasonFirstTokenAtMs = null
            reasonEstTokens = 0
        }
    }

    for (row in rows) {
        when {
            row is ChatItem.Tool -> {
                flushReason()
                toolBuf += row
            }
            row is ChatItem.Draft && row.text.isBlank() && row.reasoning.isBlank() -> {
                // Tool-call preparation or empty stream gap: absorb into current tool box instead of spawning a separate bubble.
                if (row.tool != null) {
                    flushReason()
                    pendingTool = row.tool
                } else if (toolBuf.isNotEmpty()) {
                    // Keep the active tool box continuous across brief inter-step gaps.
                } else {
                    flushReason()
                    out += DisplayRow.Single(row)
                }
            }
            row is ChatItem.Assistant && row.text.isBlank() && row.reasoning.isNotBlank() && !row.interrupted -> {
                flushTools()
                if (reasonKey == null) reasonKey = row.key
                reasonBuf += row.reasoning
            }
            row is ChatItem.Draft && row.text.isBlank() && row.reasoning.isNotBlank() -> {
                flushTools()
                if (reasonKey == null) reasonKey = row.key
                reasonBuf += row.reasoning
                reasonLive = true
                reasonStartedAtMs = row.startedAtMs
                reasonFirstTokenAtMs = row.firstTokenAtMs
                reasonEstTokens = row.estimatedOutputTokens
            }
            else -> {
                flushTools()
                flushReason()
                out += DisplayRow.Single(row)
            }
        }
    }
    flushTools()
    flushReason()

    if (turnRunning && out.isNotEmpty()) {
        val last = out.last()
        if (last is DisplayRow.ToolGroup) {
            out[out.lastIndex] = last.copy(isActiveTail = true)
        }
    }
    return out
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(state: UiState, vm: AppViewModel, onOpenDrawer: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val chat = state.chat ?: return
    val proj = chat.projections
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf(ChatSheet.None) }
    var menu by remember { mutableStateOf(false) }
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

    val list = rememberLazyListState()
    val atBottom by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 2 } ?: true } }
    val lastText = (chat.rows.lastOrNull() as? ChatItem.Draft)?.let { it.text.length + it.reasoning.length } ?: 0
    LaunchedEffect(chat.rows.size, lastText, chat.running) {
        val count = list.layoutInfo.totalItemsCount
        if (count > 0 && atBottom) list.scrollToItem(count - 1, 100_000)
    }
    LaunchedEffect(chat.sessionId, chat.loading) {
        if (!chat.loading) {
            val count = list.layoutInfo.totalItemsCount
            if (count > 0) list.scrollToItem(count - 1, 100_000)
        }
    }

    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val focusManager = LocalFocusManager.current
    var composerCollapsed by remember(chat.sessionId) { mutableStateOf(false) }
    val scrollCollapse = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && abs(available.y) > 12f) {
                    if (!composerCollapsed) composerCollapsed = true
                    focusManager.clearFocus()
                }
                return Offset.Zero
            }
        }
    }
    val linkColor = when (state.link) {
        Link.Online -> p.mint
        Link.Connecting, Link.Reconnecting -> p.amber
        Link.Offline -> p.danger
    }
    val displayRows = remember(chat.rows, chat.running, state.conciseMode) {
        groupRows(chat.rows, chat.running, state.conciseMode)
    }
    val changesSummary = remember(chat.rows) { extractSessionChanges(chat.rows) }
    val sessionArtifacts = remember(chat.rows) { extractSessionArtifacts(chat.rows) }
    var editingQueued by remember { mutableStateOf<QueuedPromptItem?>(null) }
    var quoteTargetText by remember { mutableStateOf<String?>(null) }
    val pendingAutoResume = state.autoResume?.pending.orEmpty()
    val currentHostId = state.host?.deviceId.orEmpty()
    val choiceStore = remember { ChoiceCardStore() }
    var choiceStoreRev by remember { mutableIntStateOf(0) }
    val lastAssistantChoiceInfo = remember(chat.rows, chat.running, question, currentHostId, chat.sessionId) {
        if (chat.running || question != null) {
            null
        } else {
            val lastRow = chat.rows.lastOrNull() as? ChatItem.Assistant
            lastRow?.let { row ->
                val doc = NumberedChoicesParser.parse(row.text)
                if (doc.hasChoices) {
                    val key = ChoiceCardKey(
                        hostId = currentHostId,
                        sessionId = chat.sessionId,
                        messageKey = row.key,
                        contentHash = row.text.hashCode(),
                    )
                    key to doc
                } else {
                    null
                }
            }
        }
    }

    val glass = LocalGlassStyle.current
    val clipboard = LocalClipboardManager.current
    fun copyCurrentSessionId() {
        if (chat.sessionId.isBlank()) {
            vm.notifyCopied("此会话没有可复制的 ID")
        } else {
            val message = try {
                clipboard.setText(AnnotatedString(chat.sessionId))
                haptics?.tick()
                "已复制 Session ID"
            } catch (_: RuntimeException) {
                "复制失败，请重试"
            }
            vm.notifyCopied(message)
        }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        // Ultra-compact single-row top bar: maximizes vertical space on bar phones.
        Row(
            Modifier
                .fillMaxWidth()
                .let { if (glass.active) it.background(p.ink.copy(alpha = glass.barAlpha)) else it }
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { haptics?.tick(); onOpenDrawer() }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.menu, "打开侧栏", tint = p.text, modifier = Modifier.size(21.dp))
            }
            Column(
                Modifier
                    .weight(1f)
                    .combinedClickable(
                        onClick = { vm.retryLink() },
                        onLongClick = { copyCurrentSessionId() },
                    ),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Dot(linkColor, pulse = state.link == Link.Connecting || state.link == Link.Reconnecting, size = 7)
                    Text(chat.title, style = MaterialTheme.typography.titleMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val wsName = state.workspaces.owner(chat.sessionId)?.title
                if (!wsName.isNullOrBlank()) {
                    Text(wsName, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (state.hostCapabilities.hasFreefallScreen) {
                IconButton(onClick = { vm.openRemoteScreen() }, modifier = Modifier.size(38.dp)) {
                    Icon(Icons.screen, "电脑副屏", tint = p.accent, modifier = Modifier.size(20.dp))
                }
            }
            IconButton(onClick = { vm.openWorkspaceFiles() }, modifier = Modifier.size(38.dp)) {
                Icon(Icons.folderOpen, "工作区文件", tint = p.text, modifier = Modifier.size(20.dp))
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(38.dp)) {
                    Icon(Icons.more, "更多", tint = p.text, modifier = Modifier.size(20.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = p.cardHigh) {
                    MenuRow(Icons.copy, "复制 Session ID") { menu = false; copyCurrentSessionId() }
                    MenuRow(Icons.file, "本会话产出物（${sessionArtifacts.size}）") { menu = false; sheet = ChatSheet.Artifacts }
                    MenuRow(Icons.edit, "本会话改动总览（${changesSummary.files.size}）") { menu = false; sheet = ChatSheet.Changes }
                    MenuRow(Icons.bolt, "子智能体 / 团队协作（${proj.subagents.size}）") { menu = false; sheet = ChatSheet.Subagents }
                    MenuRow(Icons.model, "模型额度与用量") { menu = false; vm.openQuotas() }
                    MenuRow(Icons.terminal, "远程终端") { menu = false; vm.openTerminal() }
                    MenuRow(Icons.bolt, "电脑联动（任务 / MCP）") { menu = false; vm.openLinkageHub() }
                    MenuRow(Icons.folderOpen, "浏览工作区文件") { menu = false; vm.openWorkspaceFiles() }
                    MenuRow(Icons.shield, "权限 / Plan / 沙箱模式") { menu = false; sheet = ChatSheet.Permission }
                    MenuRow(Icons.compress, "压缩上下文") { menu = false; vm.compact() }
                    MenuRow(Icons.file, if (exportStatus != null) "正在导出 Markdown…" else "导出对话为 Markdown") {
                        menu = false
                        if (exportStatus != null) return@MenuRow
                        val snapshot = vm.prepareConversationMarkdownExport() ?: return@MenuRow
                        pendingExportSnapshot = snapshot
                        runCatching {
                            exportMarkdownLauncher.launch(snapshot.suggestedFileName)
                        }.onFailure {
                            pendingExportSnapshot = null
                            vm.showError("无法打开系统保存位置选择器")
                        }
                    }
                    MenuRow(Icons.bolt, "连接与保活诊断") { menu = false; vm.openDiagnostics() }
                    MenuRow(Icons.edit, "重命名") { menu = false; sheet = ChatSheet.Rename }
                    MenuRow(Icons.fork, "从这里分叉") { menu = false; vm.fork(chat.sessionId) }
                    MenuRow(Icons.archive, "归档会话") { menu = false; sheet = ChatSheet.Archive }
                }
            }
        }

        // Auto-hide secondary control strip while the keyboard is open so the chat area stays roomy.
        exportStatus?.let { statusText ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 3.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(p.accent.copy(alpha = 0.12f))
                    .border(1.dp, p.accent.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), color = p.accent, strokeWidth = 2.dp)
                Text(
                    statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "取消",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.muted,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clickable { vm.cancelConversationExport() }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        if (!imeVisible) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Pill(Icons.model, modelLabel(state.catalog, model)) { sheet = ChatSheet.Model }
                // Plan mode one-tap toggle pill
                Text(
                    if (proj.planMode) "Plan · 开" else "Plan",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (proj.planMode) p.accent else p.muted,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (proj.planMode) p.accent.copy(alpha = 0.18f) else p.cardHigh)
                        .border(
                            width = if (proj.planMode) 1.dp else 0.dp,
                            color = if (proj.planMode) p.accent.copy(alpha = 0.55f) else androidx.compose.ui.graphics.Color.Transparent,
                            shape = CircleShape,
                        )
                        .clickable { vm.togglePlanMode() }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
                if (!changesSummary.isEmpty) {
                    Text(
                        "改动 ${changesSummary.totalCount}",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.mint,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.mint.copy(alpha = 0.14f))
                            .clickable { sheet = ChatSheet.Changes }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
                val agentCount = proj.subagents.size + (proj.agentTeam?.teammates?.size ?: 0)
                if (agentCount > 0 || (proj.agentTeam != null && !proj.agentTeam.isEmpty)) {
                    Text(
                        if (agentCount > 0) "子代理 $agentCount" else "团队协作",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.accent.copy(alpha = 0.15f))
                            .clickable { sheet = ChatSheet.Subagents }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
                proj.permission?.let { v ->
                    val sandboxLabel = when (proj.sandboxMode) {
                        "read-only" -> "只读"
                        "workspace-write" -> "工作区"
                        "danger-full-access" -> "完全"
                        else -> null
                    }
                    val permText = state.permissionPresets.firstOrNull { it.value == v }?.name ?: v
                    Pill(Icons.shield, if (sandboxLabel != null) "$permText · $sandboxLabel" else permText) { sheet = ChatSheet.Permission }
                }
                proj.context?.let { ctx ->
                    val pct = (ctx.fraction * 100).toInt()
                    val ctxColor = if (ctx.fraction > 0.8f) p.amber else p.muted
                    Text(
                        "上下文 $pct%",
                        style = MaterialTheme.typography.labelMedium,
                        color = ctxColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.cardHigh)
                            .clickable { vm.openQuotas() }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
                val quotaRemain = state.quotaRemainPercent
                val quotaColor = when {
                    quotaRemain == null -> p.accent
                    quotaRemain <= 15 -> p.danger
                    quotaRemain <= 35 -> p.amber
                    else -> p.mint
                }
                Text(
                    quotaRemain?.let { "额度 $it%" } ?: "剩余额度",
                    style = MaterialTheme.typography.labelMedium,
                    color = quotaColor,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(quotaColor.copy(alpha = 0.14f))
                        .clickable { vm.openQuotas() }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
                if (chat.sessionId in state.autoApproveSessions) {
                    Text(
                        "自动允许 ×",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.amber,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.amber.copy(alpha = 0.15f))
                            .clickable { vm.disableAutoApprove(chat.sessionId) }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
            proj.context?.let { c ->
                LinearProgressIndicator(
                    progress = { c.fraction },
                    color = if (c.fraction > 0.8f) p.amber else p.accent,
                    trackColor = p.stroke,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).height(2.dp),
                )
            }
            if (proj.todos.isNotEmpty()) TodoPanel(proj.todos)
            if (pendingAutoResume.isNotEmpty()) {
                AutoResumeBanner(
                    items = pendingAutoResume,
                    onResumeAll = { vm.resumeAutoSessions(pendingAutoResume.map { it.sessionId }) },
                    onResumeOne = { id -> vm.resumeAutoSessions(listOf(id)) },
                    onDismissAll = { vm.dismissAutoResume(pendingAutoResume.map { it.sessionId }) },
                )
            }
            chat.goal?.let { g ->
                GoalStrip(goal = g, onAction = vm::goalAction, modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp))
            }
        }

        Box(Modifier.weight(1f)) {
            if (chat.loading) {
                CircularProgressIndicator(Modifier.align(Alignment.Center).size(26.dp), color = p.accent, strokeWidth = 2.dp)
            } else if (chat.rows.isEmpty()) {
                EmptyHint("新对话", "", Modifier.align(Alignment.Center))
            }
            LazyColumn(
                state = list,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.fillMaxSize().nestedScroll(scrollCollapse),
            ) {
                if (chat.hasMore) {
                    item(key = "load-more") {
                        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                            Row(
                                Modifier
                                    .clip(CircleShape)
                                    .background(p.cardHigh)
                                    .border(1.dp, p.stroke, CircleShape)
                                    .clickable(enabled = !chat.loadingMore) { vm.loadEarlier() }
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (chat.loadingMore) {
                                    CircularProgressIndicator(Modifier.size(13.dp), color = p.accent, strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.history, null, tint = p.accent, modifier = Modifier.size(15.dp))
                                }
                                Text(
                                    if (chat.loadingMore) "加载中…" else "加载更早消息",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = p.accent,
                                )
                            }
                        }
                    }
                }
                items(displayRows, key = { it.key }) { entry ->
                    when (entry) {
                        is DisplayRow.ToolGroup -> ToolGroupCard(
                            tools = entry.tools,
                            pendingTool = entry.pendingTool,
                            isActiveTail = entry.isActiveTail,
                        )
                        is DisplayRow.ReasoningGroup -> ReasoningBox(
                            text = entry.text,
                            live = entry.live,
                            keyHint = entry.firstKey,
                            streamStartedAtMs = entry.streamStartedAtMs,
                            streamFirstTokenAtMs = entry.streamFirstTokenAtMs,
                            streamEstTokens = entry.streamEstTokens,
                            onTranslateReasoning = vm::translateReasoning,
                        )
                        is DisplayRow.Single -> {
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
                                renderItem.reasoning.isBlank() &&
                                !renderItem.interrupted
                            if (!skipEmptyChoiceBubble) {
                                ChatRow(
                                    item = renderItem,
                                    conciseMode = state.conciseMode,
                                    speakingKey = state.speakingKey,
                                    onCopied = { vm.notifyCopied() },
                                    onQuote = { raw ->
                                        if (renderItem is ChatItem.Assistant) {
                                            quoteTargetText = raw
                                        } else {
                                            vm.insertIntoComposer(raw)
                                        }
                                    },
                                    onOpenFile = { path -> vm.downloadAndOpen(path) },
                                    onToggleSpeak = vm::toggleSpeak,
                                    onExportCard = { body -> vm.exportReplyCard(body, (p.ink.red + p.ink.green + p.ink.blue) < 1.5f) },
                                    onTranslateReasoning = vm::translateReasoning,
                                )
                            }
                        }
                    }
                }
                lastAssistantChoiceInfo?.let { (cardKey, doc) ->
                    if (doc.isSingleQuickGroup) {
                        val quickChoices = doc.groups[0].options.map { opt ->
                            QuickChoice(opt.marker, opt.label, opt.recommended, opt.sendText)
                        }
                        item(key = "quick-choices-${cardKey.messageKey}") {
                            val cardState = remember(cardKey, choiceStoreRev) { choiceStore.stateFor(cardKey) }
                            QuickChoiceCards(
                                choices = quickChoices,
                                enabled = state.link == Link.Online,
                                busy = cardState.submitting || cardState.submitted,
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
                            )
                        }
                    } else {
                        item(key = "multi-choices-${cardKey.messageKey}") {
                            val cardState = remember(cardKey, choiceStoreRev) { choiceStore.stateFor(cardKey) }
                            NumberedChoiceCard(
                                groups = doc.groups,
                                state = cardState,
                                online = state.link == Link.Online,
                                onToggle = { group, marker ->
                                    choiceStore.toggle(cardKey, group, marker)
                                    choiceStoreRev++
                                },
                                onFillComposer = {
                                    val payload = formatChoicePayload(doc.groups, choiceStore.stateFor(cardKey).selections)
                                    if (payload.isNotBlank()) {
                                        composerCollapsed = false
                                        vm.insertIntoComposer(payload)
                                    }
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
                            )
                        }
                    }
                }
                val lastDisplay = displayRows.lastOrNull()
                val alreadyActive = if (state.conciseMode) {
                    lastDisplay is DisplayRow.Single && lastDisplay.item is ChatItem.Draft
                } else {
                    (lastDisplay is DisplayRow.ToolGroup && lastDisplay.isActiveTail) ||
                        (lastDisplay is DisplayRow.ReasoningGroup && lastDisplay.live) ||
                        chat.rows.lastOrNull() is ChatItem.Draft
                }
                if (chat.running && !alreadyActive) item(key = "thinking") { Thinking() }
            }

            // Floating scroll-to-bottom button when scrolled up reading history
            androidx.compose.animation.AnimatedVisibility(
                visible = !atBottom && chat.rows.isNotEmpty(),
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            ) {
                IconButton(
                    onClick = {
                        scope.launch {
                            val total = list.layoutInfo.totalItemsCount
                            if (total > 0) list.animateScrollToItem(total - 1)
                        }
                    },
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(p.cardHigh)
                        .border(1.dp, p.accent.copy(alpha = 0.45f), CircleShape),
                ) {
                    Icon(Icons.down, "回到底部", tint = p.accent, modifier = Modifier.size(20.dp))
                }
            }
        }

        approval?.let { req ->
            val token = state.approvalTokens[req.eventId]
            androidx.compose.runtime.key(token?.stableKey() ?: req.eventId) {
                ApprovalCard(req, busy = req.eventId in state.inFlightApprovalIds) { allow, always ->
                    if (allow) haptics?.confirm() else haptics?.reject()
                    vm.answerApproval(req, allow, always, expectedToken = token)
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        question?.let { q ->
            InlineQuestionCard(
                req = q,
                onSubmit = { a -> vm.answerQuestion(q, a) },
                onOpenFull = { sheet = ChatSheet.Question },
                onDecline = { vm.declineQuestion(q) },
            )
            Spacer(Modifier.height(6.dp))
        }

        if (proj.queued.isNotEmpty()) {
            QueuedPromptsPanel(
                items = proj.queued,
                onSteer = vm::steerQueued,
                onEdit = { editingQueued = it },
                onRemove = vm::removeQueued,
            )
            Spacer(Modifier.height(4.dp))
        }

        Composer(
            sessionId = chat.sessionId,
            initialDraft = vm.getDraft(chat.sessionId),
            onDraftChange = { vm.saveDraft(chat.sessionId, it) },
            pendingInsert = state.pendingInsert,
            onConsumeInsert = vm::consumeInsert,
            pendingImage = state.pendingCapturedImage,
            onConsumeImage = vm::consumeCapturedImage,
            running = chat.running,
            enabled = state.link == Link.Online,
            commands = chat.commands,
            fileRefs = chat.fileRefs,
            onQueryFileRefs = vm::queryFileReferences,
            onClearFileRefs = vm::clearFileReferences,
            stagedFiles = state.stagedFiles,
            uploadingFile = state.uploadingFile,
            onAttachFile = vm::stageAttachmentFile,
            onRemoveStagedFile = vm::removeStagedFile,
            collapsed = composerCollapsed,
            onExpand = { composerCollapsed = false },
            transcribingVoice = state.transcribingVoice,
            onVoiceRecorded = vm::transcribeVoice,
            onAttachVoice = vm::stageVoiceWav,
            showHostControls = state.hostCapabilities.hasHostOps,
            onHostDisplayAction = vm::triggerHostDisplay,
            onOpenHostOps = vm::openHostOps,
            ghostSuggestion = state.activeGhostSuggestion(chat.sessionId),
            ghostRegenerating = state.ghostRegenerating,
            onRegenGhost = {
                state.activeGhostSuggestion(chat.sessionId)?.let { item ->
                    vm.regenGhostSuggestion(chat.sessionId, item.text)
                }
            },
            onDismissGhost = vm::dismissGhostSuggestion,
            onSend = vm::send,
            onStop = vm::stop,
            onError = { vm.showError(it) },
        )
    }

    state.filesListing?.let { listing ->
        WorkspaceFilesSheet(
            listing = listing,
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
        ChatSheet.Archive -> ConfirmDialog("归档会话", "归档「${chat.title}」？", "归档", danger = true, onConfirm = { vm.archive(chat.sessionId) }) { sheet = ChatSheet.None }
        ChatSheet.Question -> question?.let {
            QuestionSheet(it, { a -> vm.answerQuestion(it, a) }, { vm.declineQuestion(it) }) { sheet = ChatSheet.None }
        }
        ChatSheet.None -> Unit
    }

    state.textPreview?.let { preview ->
        TextPreviewSheet(
            file = preview.page,
            onLoadMore = vm::loadMoreTextPreview,
            onOpenExternal = { vm.openLocalFile(preview.file) },
            onCite = vm::insertIntoComposer,
            onCopied = { vm.notifyCopied("已复制文件内容") },
            onDismiss = vm::closeTextPreview,
        )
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
            title = { Text("编辑排队消息", color = p.text) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 5,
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

@Composable
private fun AutoResumeBanner(
    items: List<AutoResumeItem>,
    onResumeAll: () -> Unit,
    onResumeOne: (String) -> Unit,
    onDismissAll: () -> Unit,
) {
    val p = LocalPalette.current
    var expanded by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(p.amber.copy(alpha = 0.12f))
            .border(1.dp, p.amber.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "电脑重启恢复 · ${items.size} 个会话待续跑",
                style = MaterialTheme.typography.labelMedium,
                color = p.text,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "全部续跑",
                style = MaterialTheme.typography.labelMedium,
                color = p.accent,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(p.accent.copy(alpha = 0.16f))
                    .clickable(onClick = onResumeAll)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
            Text(
                "忽略",
                style = MaterialTheme.typography.labelMedium,
                color = p.muted,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onDismissAll)
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            )
        }
        if (expanded) {
            items.forEach { item ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        item.title?.takeIf { it.isNotBlank() } ?: item.sessionId.take(10),
                        style = MaterialTheme.typography.labelSmall,
                        color = p.muted,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "续跑",
                        style = MaterialTheme.typography.labelSmall,
                        color = p.accent,
                        modifier = Modifier.clickable { onResumeOne(item.sessionId) }.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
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
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(p.card)
            .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "待执行队列（${items.size}）",
            style = MaterialTheme.typography.labelSmall,
            color = p.muted,
        )
        items.forEach { item ->
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val isSteer = item.target == "next-step"
                Text(
                    if (isSteer) "插话" else "排队",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSteer) p.amber else p.accent,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background((if (isSteer) p.amber else p.accent).copy(alpha = 0.14f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Text(
                    item.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (item.id.isNotBlank()) {
                    if (!isSteer) {
                        Text(
                            "插话",
                            style = MaterialTheme.typography.labelSmall,
                            color = p.amber,
                            modifier = Modifier.clickable { onSteer(item.id) }.padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        "编辑",
                        style = MaterialTheme.typography.labelSmall,
                        color = p.accent,
                        modifier = Modifier.clickable { onEdit(item) }.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                    Text(
                        "删除",
                        style = MaterialTheme.typography.labelSmall,
                        color = p.danger,
                        modifier = Modifier.clickable { onRemove(item.id) }.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Pill(icon: ImageVector, text: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.clip(CircleShape).background(p.cardHigh).clickable(onClick = onClick).padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = p.accent, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = p.text, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun MenuRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    DropdownMenuItem(
        text = { Text(text, color = p.text) },
        leadingIcon = { Icon(icon, null, tint = p.muted) },
        onClick = onClick,
    )
}
