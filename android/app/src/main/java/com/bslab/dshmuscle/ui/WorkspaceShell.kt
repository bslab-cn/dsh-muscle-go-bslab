package com.bslab.dshmuscle.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.RemoteUiEvent
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.CommandCenterModel
import com.bslab.dshmuscle.data.HostRequest
import com.bslab.dshmuscle.data.SessionRow
import com.bslab.dshmuscle.data.Workspace
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val DRAWER_PREVIEW = 5
private const val GROUP_OTHERS = "__others"
private const val GROUP_ARCHIVED = "__archived"

/**
 * Unified mobile GUI shell once connected to a computer:
 * a persistent left navigation drawer (host switcher, workspaces, sessions, settings)
 * paired with either the active ChatScreen or the WorkspaceDashboard.
 */
@Composable
fun WorkspaceShell(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val haptics = LocalHaptics.current
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var sidebarExpanded by rememberSaveable { mutableStateOf(true) }
    val remoteHud by vm.remoteHud.collectAsStateWithLifecycle()
    val remoteFocusedSessionId = remoteHud.sidebarSessionId.takeIf { remoteHud.focus.sidebarFocusActive }

    var query by rememberSaveable { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var presetFor by remember { mutableStateOf<Workspace?>(null) }
    var renaming by remember { mutableStateOf<SessionRow?>(null) }
    var archiving by remember { mutableStateOf<SessionRow?>(null) }
    var renamingWs by remember { mutableStateOf<Workspace?>(null) }
    var removingWs by remember { mutableStateOf<Workspace?>(null) }
    var archivingWsSessions by remember { mutableStateOf<Workspace?>(null) }
    var managingWs by remember { mutableStateOf<Workspace?>(null) }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val showAll = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(vm, layout.usePersistentSidebar) {
        vm.remoteUiEvents.collect { ev ->
            when (ev) {
                is RemoteUiEvent.OpenSidebarDrawer -> {
                    if (query.isNotBlank()) query = ""
                    if (layout.usePersistentSidebar) {
                        sidebarExpanded = true
                    } else {
                        scope.launch { drawerState.open() }
                    }
                }
                RemoteUiEvent.CloseSidebarDrawer -> {
                    if (!layout.usePersistentSidebar) {
                        scope.launch { drawerState.close() }
                    }
                }
                else -> Unit
            }
        }
    }

    LaunchedEffect(query) {
        delay(320)
        vm.search(query)
    }

    LaunchedEffect(drawerState.isOpen) {
        if (!layout.usePersistentSidebar && drawerState.isOpen) {
            vm.loadSessions(silent = true)
        }
    }

    LaunchedEffect(layout.usePersistentSidebar, sidebarExpanded) {
        if (layout.usePersistentSidebar && sidebarExpanded) {
            vm.loadSessions(silent = true)
        }
    }

    val ws = state.workspaces
    val live = state.sessions.filter { it.id !in ws.archived }
    val byId = live.associateBy { it.id }
    val pinned = ws.pinned.mapNotNull { byId[it] }
    val pinnedIds = pinned.map { it.id }.toSet()
    val grouped = ws.items.flatMap { it.sessionIds }.toSet()
    val others = live.filter { it.id !in grouped && it.id !in pinnedIds }
    val archived = state.sessions.filter { it.id in ws.archived }
    val pending = state.requests.groupBy { it.sessionId }
    val hits = state.searchHits
    val activeSessionId = state.chat?.sessionId
    val commandCenterCount = rememberCommandCenterSnapshot(state).pendingActionCount

    fun closeDrawer() {
        if (!layout.usePersistentSidebar) {
            scope.launch { drawerState.close() }
        }
    }

    fun toggleOrOpenSidebar() {
        if (layout.usePersistentSidebar) {
            sidebarExpanded = !sidebarExpanded
        } else {
            scope.launch { drawerState.open() }
        }
    }

    BackHandler(enabled = !layout.usePersistentSidebar && drawerState.isOpen) { closeDrawer() }

    fun startNewSession() {
        closeDrawer()
        if (ws.items.isEmpty()) vm.browse() else creating = true
    }

    val clipboard = LocalClipboardManager.current
    val actions = DrawerSessionActions(
        open = {
            haptics?.tick()
            closeDrawer()
            vm.openChat(it)
        },
        copyId = { row ->
            if (row.id.isBlank()) {
                vm.notifyCopied("此会话没有可复制的 ID")
            } else {
                val message = try {
                    clipboard.setText(AnnotatedString(row.id))
                    "已复制 Session ID"
                } catch (_: RuntimeException) {
                    "复制失败，请重试"
                }
                vm.notifyCopied(message)
            }
        },
        rename = { renaming = it },
        fork = {
            haptics?.tick()
            closeDrawer()
            vm.fork(it.id)
        },
        archive = { archiving = it },
        unarchive = { vm.unarchive(it.id) },
        pin = { row, on -> haptics?.tick(); vm.pin(row.id, on) },
        manageWorkspace = { target ->
            haptics?.tick()
            managingWs = target
        },
    )

    val sidebarContent: @Composable () -> Unit = {
        WorkspaceSidebarContent(
            state = state,
            vm = vm,
            live = live,
            pinned = pinned,
            pinnedIds = pinnedIds,
            others = others,
            archived = archived,
            pending = pending,
            hits = hits,
            byId = byId,
            activeSessionId = activeSessionId,
            remoteFocusedSessionId = remoteFocusedSessionId,
            commandCenterCount = commandCenterCount,
            query = query,
            onQueryChange = { query = it },
            expanded = expanded,
            showAll = showAll,
            actions = actions,
            onCloseDrawer = ::closeDrawer,
            onStartNewSession = ::startNewSession,
            onPickPresetFor = { presetFor = it },
            onManageWs = { managingWs = it },
        )
    }

    val mainContent: @Composable () -> Unit = {
        if (state.chat != null) {
            ChatScreen(
                state = state,
                vm = vm,
                onOpenDrawer = ::toggleOrOpenSidebar,
                sidebarPinned = layout.usePersistentSidebar,
            )
        } else {
            WorkspaceDashboard(
                state = state,
                vm = vm,
                liveSessions = live,
                pinnedIds = pinnedIds,
                pending = pending,
                onOpenDrawer = ::toggleOrOpenSidebar,
                onStartNew = ::startNewSession,
                actions = actions,
                sidebarPinned = layout.usePersistentSidebar,
            )
        }
    }

    if (layout.usePersistentSidebar) {
        Row(Modifier.fillMaxSize()) {
            if (sidebarExpanded) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .background(p.ink)
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Start)),
                ) {
                    Box(
                        Modifier
                            .width(layout.sidebarWidthDp.dp)
                            .fillMaxHeight(),
                    ) {
                        sidebarContent()
                    }
                }
                Box(
                    Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(p.stroke),
                )
            }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .windowInsetsPadding(
                        WindowInsets.displayCutout.only(
                            if (sidebarExpanded) WindowInsetsSides.End else WindowInsetsSides.Horizontal,
                        ),
                    ),
            ) {
                mainContent()
            }
        }
    } else {
        val drawerModifier = if (layout.drawerMaxWidthDp != null) {
            Modifier.width(layout.drawerMaxWidthDp.dp)
        } else {
            Modifier.fillMaxWidth(0.86f)
        }
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = true,
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = p.ink,
                    drawerContentColor = p.text,
                    modifier = drawerModifier,
                ) {
                    sidebarContent()
                }
            },
        ) {
            mainContent()
        }
    }

    // Shared dialogs & sheets
    if (state.showCommandCenter) CommandCenterSheet(state, vm)
    state.dir?.let { dir ->
        DirectorySheet(
            level = dir,
            busy = state.dirBusy,
            searchResults = state.dirSearchResults,
            searching = state.dirSearching,
            onSearch = vm::searchFolders,
            onOpen = vm::browse,
            onCreateFolder = vm::createFolder,
            onPick = vm::addWorkspace,
            onDismiss = vm::closeBrowser,
        )
    }
    if (creating) {
        NewSessionSheet(
            workspaces = ws.orderedItems,
            initialWorkspace = state.lastWorkspaceId,
            presets = state.agentPresets,
            defaultFullAccess = state.defaultFullAccess,
            onCreate = { wId, preset, sandboxMode -> creating = false; vm.newSession(wId, preset, sandboxMode) },
            onAddWorkspace = { creating = false; vm.browse() },
            onDismiss = { creating = false },
        )
    }
    presetFor?.let { w ->
        PresetSheet(state.agentPresets, onPick = { vm.newSession(w.id, it) }) { presetFor = null }
    }
    renaming?.let { r -> RenameDialog(r.title, { vm.rename(r.id, it) }) { renaming = null } }
    archiving?.let { r ->
        ConfirmDialog("归档会话", "归档「${r.title}」？", "归档", danger = true, onConfirm = { haptics?.reject(); vm.archive(r.id) }) { archiving = null }
    }
    renamingWs?.let { w -> RenameDialog(w.title, { vm.renameWorkspace(w.id, it) }) { renamingWs = null } }
    removingWs?.let { w ->
        ConfirmDialog("移除工作区", "移除「${w.title}」？（不删本地文件）", "移除", danger = true, onConfirm = { haptics?.reject(); vm.removeWorkspace(w.id) }) { removingWs = null }
    }
    archivingWsSessions?.let { w ->
        ConfirmDialog("归档工作区会话", "归档「${w.title}」下的全部活跃会话？（保留工作区本身）", "归档", danger = true, onConfirm = { haptics?.reject(); vm.archiveAllWorkspaceSessions(w.id) }) { archivingWsSessions = null }
    }
    managingWs?.let { w ->
        val orderedWorkspaces = ws.orderedItems
        val validPinnedWs = ws.pinnedWorkspaces.filter { id -> orderedWorkspaces.any { it.id == id } }
        val validBottomWs = ws.bottomWorkspaces.filter { id -> id !in validPinnedWs && orderedWorkspaces.any { it.id == id } }
        val pinIdx = validPinnedWs.indexOf(w.id)
        val bottomIdx = validBottomWs.indexOf(w.id)
        val liveSessionCount = w.sessionIds.count { it in byId }
        WorkspaceActionSheet(
            workspace = w,
            liveSessionCount = liveSessionCount,
            pinIdx = pinIdx,
            bottomIdx = bottomIdx,
            bottomCount = validBottomWs.size,
            onPinAction = { act ->
                managingWs = null
                if (act == "unpin" || act == "unarchive") haptics?.tick() else haptics?.click()
                vm.workspaceOrderAction(w.id, act)
            },
            onNewSession = {
                managingWs = null
                haptics?.click()
                closeDrawer()
                if (state.agentPresets.size > 1) presetFor = w else vm.newSession(w.id, null)
            },
            onBrowseFiles = {
                managingWs = null
                haptics?.tick()
                closeDrawer()
                vm.openFilesForWorkspace(w.id)
            },
            onCopyPath = {
                managingWs = null
                val message = try {
                    clipboard.setText(AnnotatedString(w.path))
                    "已复制项目路径"
                } catch (_: RuntimeException) {
                    "复制失败，请重试"
                }
                vm.notifyCopied(message)
            },
            onRename = {
                managingWs = null
                renamingWs = w
            },
            onArchiveAllSessions = {
                managingWs = null
                archivingWsSessions = w
            },
            onRemove = {
                managingWs = null
                removingWs = w
            },
            onDismiss = { managingWs = null },
        )
    }
    if (state.chat == null) {
        state.filesListing?.let { listing ->
            val directoryScroll = remember(state.filesScopeSessionId ?: "workspace", listing.path) { LazyListState() }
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
                onCite = { vm.notifyCopied("请先打开或新建会话后再引用文件") },
                onCopied = { vm.notifyCopied("已复制文件内容") },
                onDismiss = vm::closeWorkspaceFiles,
            )
        }
    }
}

/** Landing stage when no session is currently open: quick dashboard instead of an empty screen. */
@Composable
private fun WorkspaceSidebarContent(
    state: UiState,
    vm: AppViewModel,
    live: List<SessionRow>,
    pinned: List<SessionRow>,
    pinnedIds: Set<String>,
    others: List<SessionRow>,
    archived: List<SessionRow>,
    pending: Map<String, List<HostRequest>>,
    hits: Map<String, String>?,
    byId: Map<String, SessionRow>,
    activeSessionId: String?,
    remoteFocusedSessionId: String?,
    commandCenterCount: Int,
    query: String,
    onQueryChange: (String) -> Unit,
    expanded: MutableMap<String, Boolean>,
    showAll: MutableMap<String, Boolean>,
    actions: DrawerSessionActions,
    onCloseDrawer: () -> Unit,
    onStartNewSession: () -> Unit,
    onPickPresetFor: (Workspace) -> Unit,
    onManageWs: (Workspace) -> Unit,
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val haptics = LocalHaptics.current
    val ws = state.workspaces
    val sidePad = if (layout.usePersistentSidebar) 14.dp else 12.dp
    val sidebarListState = rememberLazyListState()

    LaunchedEffect(remoteFocusedSessionId, query, state.sessionViewMode, ws.items, ws.pinnedWorkspaces, ws.bottomWorkspaces, pinnedIds, live) {
        val targetId = remoteFocusedSessionId ?: return@LaunchedEffect
        if (query.isNotBlank()) return@LaunchedEffect
        if (state.sessionViewMode != "workspace") {
            if (targetId in pinnedIds) expanded["__pinned__"] = true
            val pinnedSorted = pinned.sortedByDescending { it.updatedAt }
            val flat = live.filter { it.id !in pinnedIds }.sortedByDescending { it.updatedAt }
            val keys = buildList<String> {
                if (pinnedSorted.isNotEmpty()) {
                    add("all-pinned-h")
                    if (expanded["__pinned__"] ?: true) {
                        pinnedSorted.forEach { add("ap-${it.id}") }
                    }
                }
                if (pinnedSorted.isNotEmpty() && flat.isNotEmpty()) add("all-active-h")
                flat.forEach { add("a-${it.id}") }
            }
            val targetKey = if (targetId in pinnedIds) "ap-$targetId" else "a-$targetId"
            val idx = keys.indexOf(targetKey)
            if (idx >= 0) sidebarListState.animateScrollToItem(idx)
        } else {
            val ownerWs = ws.owner(targetId)
            when {
                targetId in pinnedIds -> expanded["__pinned__"] = true
                ownerWs != null -> {
                    expanded[ownerWs.id] = true
                    val rows = ownerWs.sessionIds.mapNotNull { byId[it] }.filter { it.id !in pinnedIds }
                    if (rows.size > DRAWER_PREVIEW) showAll[ownerWs.id] = true
                }
                else -> {
                    expanded[GROUP_OTHERS] = true
                    if (others.size > DRAWER_PREVIEW) showAll[GROUP_OTHERS] = true
                }
            }
            val keys = buildList<String> {
                if (ws.items.isEmpty() && ws.loaded) add("intro")
                if (pinned.isNotEmpty()) {
                    add("pinned-h")
                    if (expanded["__pinned__"] ?: true) {
                        pinned.forEach { add("p-${it.id}") }
                    }
                }
                val orderedWs = ws.orderedItems
                val validPinned = ws.pinnedWorkspaces.filter { id -> orderedWs.any { it.id == id } }
                val validBottom = ws.bottomWorkspaces.filter { id -> id !in validPinned && orderedWs.any { it.id == id } }
                val hasMiddle = orderedWs.size > validPinned.size + validBottom.size
                orderedWs.forEachIndexed { idx, w ->
                    val pinIdx = validPinned.indexOf(w.id)
                    val isWsPinned = pinIdx >= 0
                    val bottomIdx = validBottom.indexOf(w.id)
                    val isWsBottom = !isWsPinned && bottomIdx >= 0
                    if (isWsBottom && bottomIdx == 0 && idx > 0 && hasMiddle) {
                        add("ws-bottom-div")
                    }
                    add("w-${w.id}")
                    if (expanded[w.id] ?: true) {
                        val rows = w.sessionIds.mapNotNull { byId[it] }.filter { it.id !in pinnedIds }.sortedByDescending { it.updatedAt }
                        val visible = if (showAll[w.id] == true) rows else rows.take(DRAWER_PREVIEW)
                        visible.forEach { add("${w.id}-${it.id}") }
                        if (rows.size > visible.size) add("m-${w.id}")
                        if (rows.isEmpty()) add("e-${w.id}")
                    }
                    if (isWsPinned && pinIdx == validPinned.lastIndex && orderedWs.size > validPinned.size) {
                        add("ws-pin-div")
                    }
                }
                if (others.isNotEmpty()) {
                    add(GROUP_OTHERS)
                    if (expanded[GROUP_OTHERS] ?: ws.items.isEmpty()) {
                        val rows = others.sortedByDescending { it.updatedAt }
                        val visible = if (showAll[GROUP_OTHERS] == true) rows else rows.take(DRAWER_PREVIEW)
                        visible.forEach { add("$GROUP_OTHERS-${it.id}") }
                        if (rows.size > visible.size) add("m-$GROUP_OTHERS")
                    }
                }
            }
            val targetKey = when {
                targetId in pinnedIds -> "p-$targetId"
                ownerWs != null -> "${ownerWs.id}-$targetId"
                else -> "$GROUP_OTHERS-$targetId"
            }
            val idx = keys.indexOf(targetKey)
            if (idx >= 0) sidebarListState.animateScrollToItem(idx)
        }
    }
    Column(
        Modifier
            .fillMaxHeight()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Drawer header: compact computer header
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = sidePad + 2.dp, end = sidePad, top = if (layout.usePersistentSidebar) 10.dp else 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.computer, null, tint = p.accent, modifier = Modifier.size(18.dp)) }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    state.host?.name ?: "我的电脑",
                    style = MaterialTheme.typography.titleMedium,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${ws.items.size} 工作区 · ${live.size} 会话",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.muted,
                    maxLines = 1,
                )
            }
            LinkPill(state.link, vm::retryLink)
        }

        // Quick action buttons
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = sidePad, vertical = if (layout.usePersistentSidebar) 5.dp else 3.dp),
            horizontalArrangement = Arrangement.spacedBy(if (layout.usePersistentSidebar) 8.dp else 6.dp),
        ) {
            Button(
                onClick = { haptics?.click(); onStartNewSession() },
                modifier = Modifier.weight(1f).height(34.dp),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
            ) {
                Icon(Icons.add, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("新会话", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = { onCloseDrawer(); vm.browse() },
                modifier = Modifier.weight(1f).height(34.dp),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            ) {
                Icon(Icons.folderAdd, null, tint = p.text, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(3.dp))
                Text("工作区", style = MaterialTheme.typography.labelMedium, color = p.text, maxLines = 1)
            }
            IconButton(
                onClick = { onCloseDrawer(); vm.openRemoteScreen() },
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.accent.copy(alpha = 0.14f)),
            ) { Icon(Icons.screen, "电脑副屏", tint = p.accent, modifier = Modifier.size(17.dp)) }
            IconButton(
                onClick = { vm.loadSessions() },
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.card),
            ) { Icon(Icons.refresh, "刷新", tint = p.muted, modifier = Modifier.size(16.dp)) }
        }

        // Search box inside drawer
        DrawerSearchBox(query, onQueryChange)

        // Compact view mode toggle: By Workspace vs All Sessions
        SegmentedBar(
            items = listOf("workspace" to "按工作区", "all" to "全部会话"),
            selected = if (state.sessionViewMode == "workspace") "workspace" to "按工作区" else "all" to "全部会话",
            label = { it.second },
            onSelect = { (mode, _) -> vm.setSessionViewMode(mode) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        )

        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = p.ink)
        else HorizontalDivider(color = p.stroke)

        // Workspaces & sessions tree
        LazyColumn(
            state = sidebarListState,
            contentPadding = PaddingValues(horizontal = sidePad, vertical = if (layout.usePersistentSidebar) 10.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(if (layout.usePersistentSidebar) 3.dp else 0.dp),
            modifier = Modifier.weight(1f),
        ) {
            if (query.isNotBlank()) {
                val found = live.filter { (hits != null && it.id in hits) || it.title.contains(query, ignoreCase = true) }
                if (found.isEmpty() && !state.busy) {
                    item { EmptyHint("没有找到", "换个关键词试试", Modifier.fillMaxWidth()) }
                }
                items(found, key = { "q-" + it.id }) { row ->
                    val owner = ws.owner(row.id)
                    DrawerSessionRow(
                        row = row,
                        active = row.id == activeSessionId,
                        remoteFocused = row.id == remoteFocusedSessionId,
                        unread = CommandCenterModel.isSessionUnread(row, row.id == activeSessionId, false, state.seenSeeded, state.seenSessionAt),
                        snippet = hits?.get(row.id),
                        folder = owner?.title,
                        waiting = pending[row.id]?.size ?: 0,
                        pinned = row.id in pinnedIds,
                        archived = false,
                        ownerWorkspace = owner,
                        actions = actions,
                    )
                }
                return@LazyColumn
            }

            if (state.sessionViewMode != "workspace") {
                if (pinned.isNotEmpty()) {
                    val pinnedOpen = expanded["__pinned__"] ?: true
                    item(key = "all-pinned-h") {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 6.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${if (pinnedOpen) "▾" else "▸"} 置顶 (${pinned.size})",
                                style = MaterialTheme.typography.labelMedium,
                                color = p.muted,
                                modifier = Modifier.weight(1f).clickable { haptics?.tick(); expanded["__pinned__"] = !pinnedOpen },
                            )
                            Text(
                                "清空",
                                style = MaterialTheme.typography.labelSmall,
                                color = p.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { haptics?.click(); vm.clearAutoPins() }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (pinnedOpen) {
                        items(pinned.sortedByDescending { it.updatedAt }, key = { "ap-" + it.id }) { row ->
                            val owner = ws.owner(row.id)
                            DrawerSessionRow(
                                row = row,
                                active = row.id == activeSessionId,
                                remoteFocused = row.id == remoteFocusedSessionId,
                                unread = CommandCenterModel.isSessionUnread(row, row.id == activeSessionId, false, state.seenSeeded, state.seenSessionAt),
                                snippet = null,
                                folder = owner?.title,
                                waiting = pending[row.id]?.size ?: 0,
                                pinned = true,
                                archived = false,
                                ownerWorkspace = owner,
                                actions = actions,
                            )
                        }
                    }
                }
                val flat = live.filter { it.id !in pinnedIds }.sortedByDescending { it.updatedAt }
                if (flat.isEmpty() && pinned.isEmpty() && !state.busy) {
                    item(key = "all-empty") { EmptyHint("暂无会话", "点上方「新会话」开始", Modifier.fillMaxWidth()) }
                } else {
                    if (pinned.isNotEmpty() && flat.isNotEmpty()) {
                        item(key = "all-active-h") {
                            Text("全部活跃会话 (${flat.size})", style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.padding(start = 6.dp, top = 8.dp, bottom = 4.dp))
                        }
                    }
                    items(flat, key = { "a-" + it.id }) { row ->
                        val owner = ws.owner(row.id)
                        DrawerSessionRow(
                            row = row,
                            active = row.id == activeSessionId,
                            remoteFocused = row.id == remoteFocusedSessionId,
                            unread = CommandCenterModel.isSessionUnread(row, row.id == activeSessionId, false, state.seenSeeded, state.seenSessionAt),
                            snippet = null,
                            folder = owner?.title,
                            waiting = pending[row.id]?.size ?: 0,
                            pinned = false,
                            archived = false,
                            ownerWorkspace = owner,
                            actions = actions,
                        )
                    }
                }
                if (archived.isNotEmpty()) {
                    val open = expanded[GROUP_ARCHIVED] ?: false
                    item(key = "all-" + GROUP_ARCHIVED) {
                        DrawerWorkspaceHeader(
                            title = "已归档",
                            subtitle = "${archived.size} 个",
                            icon = Icons.archive,
                            open = open,
                            running = false,
                            waiting = 0,
                            onToggle = { haptics?.tick(); expanded[GROUP_ARCHIVED] = !open },
                            onAdd = null,
                        )
                    }
                    if (open) drawerGroup("all-" + GROUP_ARCHIVED, archived.sortedByDescending { it.updatedAt }, showAll, "") { row ->
                        val owner = ws.owner(row.id)
                        DrawerSessionRow(row, row.id == activeSessionId, false, false, null, owner?.title, 0, false, true, actions, ownerWorkspace = owner)
                    }
                }
                return@LazyColumn
            }

            if (ws.items.isEmpty() && ws.loaded) {
                item(key = "intro") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.card)
                            .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
                            .clickable { onCloseDrawer(); vm.browse() }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.folderAdd, null, tint = p.accent, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("添加第一个工作区", style = MaterialTheme.typography.bodyMedium, color = p.text)
                    }
                }
            }

            if (pinned.isNotEmpty()) {
                val pinnedOpen = expanded["__pinned__"] ?: true
                item(key = "pinned-h") {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${if (pinnedOpen) "▾" else "▸"} 置顶 (${pinned.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                            modifier = Modifier.weight(1f).clickable { haptics?.tick(); expanded["__pinned__"] = !pinnedOpen },
                        )
                        Text(
                            "清空",
                            style = MaterialTheme.typography.labelSmall,
                            color = p.accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { haptics?.click(); vm.clearAutoPins() }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                if (pinnedOpen) {
                    items(pinned, key = { "p-" + it.id }) { row ->
                        val owner = ws.owner(row.id)
                        DrawerSessionRow(row, row.id == activeSessionId, row.id == remoteFocusedSessionId, CommandCenterModel.isSessionUnread(row, row.id == activeSessionId, false, state.seenSeeded, state.seenSessionAt), null, owner?.title, pending[row.id]?.size ?: 0, true, false, actions, ownerWorkspace = owner)
                    }
                }
            }

            val orderedWorkspaces = ws.orderedItems
            val validPinnedWs = ws.pinnedWorkspaces.filter { id -> orderedWorkspaces.any { it.id == id } }
            val validBottomWs = ws.bottomWorkspaces.filter { id -> id !in validPinnedWs && orderedWorkspaces.any { it.id == id } }
            val hasMiddleWs = orderedWorkspaces.size > validPinnedWs.size + validBottomWs.size
            orderedWorkspaces.forEachIndexed { idx, w ->
                val pinIdx = validPinnedWs.indexOf(w.id)
                val isWsPinned = pinIdx >= 0
                val bottomIdx = validBottomWs.indexOf(w.id)
                val isWsBottom = !isWsPinned && bottomIdx >= 0
                val rows = w.sessionIds.mapNotNull { byId[it] }.filter { it.id !in pinnedIds }.sortedByDescending { it.updatedAt }
                val open = expanded[w.id] ?: true
                if (isWsBottom && bottomIdx == 0 && idx > 0 && hasMiddleWs) {
                    item(key = "ws-bottom-div") {
                        HorizontalDivider(
                            color = p.stroke.copy(alpha = 0.55f),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                item(key = "w-" + w.id) {
                    DrawerWorkspaceHeader(
                        title = w.title,
                        subtitle = "${rows.size} · ${compactPath(w.path)}",
                        icon = Icons.folder,
                        open = open,
                        running = rows.any { it.running },
                        waiting = rows.sumOf { pending[it.id]?.size ?: 0 },
                        pinned = isWsPinned,
                        bottom = isWsBottom,
                        onTogglePin = { haptics?.click(); vm.togglePinWorkspace(w.id) },
                        onToggle = { haptics?.tick(); expanded[w.id] = !open },
                        onAdd = {
                            haptics?.click()
                            onCloseDrawer()
                            if (state.agentPresets.size > 1) onPickPresetFor(w) else vm.newSession(w.id, null)
                        },
                        onMore = { onManageWs(w) },
                    )
                }
                if (open) drawerGroup(w.id, rows, showAll, "暂无会话，点右边 + 新建") { row ->
                    DrawerSessionRow(row, row.id == activeSessionId, row.id == remoteFocusedSessionId, CommandCenterModel.isSessionUnread(row, row.id == activeSessionId, false, state.seenSeeded, state.seenSessionAt), null, null, pending[row.id]?.size ?: 0, false, false, actions, ownerWorkspace = w)
                }
                if (isWsPinned && idx == validPinnedWs.lastIndex && orderedWorkspaces.size > validPinnedWs.size) {
                    item(key = "ws-pin-div") {
                        HorizontalDivider(
                            color = p.stroke.copy(alpha = 0.55f),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (others.isNotEmpty()) {
                val open = expanded[GROUP_OTHERS] ?: ws.items.isEmpty()
                item(key = GROUP_OTHERS) {
                    DrawerWorkspaceHeader(
                        title = "其他会话",
                        subtitle = "${others.size} 个",
                        icon = Icons.home,
                        open = open,
                        running = others.any { it.running },
                        waiting = others.sumOf { pending[it.id]?.size ?: 0 },
                        onToggle = { haptics?.tick(); expanded[GROUP_OTHERS] = !open },
                        onAdd = null,
                    )
                }
                if (open) drawerGroup(GROUP_OTHERS, others.sortedByDescending { it.updatedAt }, showAll, "") { row ->
                    DrawerSessionRow(row, row.id == activeSessionId, row.id == remoteFocusedSessionId, CommandCenterModel.isSessionUnread(row, row.id == activeSessionId, false, state.seenSeeded, state.seenSessionAt), null, null, pending[row.id]?.size ?: 0, false, false, actions)
                }
            }

            if (archived.isNotEmpty()) {
                val open = expanded[GROUP_ARCHIVED] ?: false
                item(key = GROUP_ARCHIVED) {
                    DrawerWorkspaceHeader(
                        title = "已归档",
                        subtitle = "${archived.size} 个",
                        icon = Icons.archive,
                        open = open,
                        running = false,
                        waiting = 0,
                        onToggle = { haptics?.tick(); expanded[GROUP_ARCHIVED] = !open },
                        onAdd = null,
                    )
                }
                if (open) drawerGroup(GROUP_ARCHIVED, archived.sortedByDescending { it.updatedAt }, showAll, "") { row ->
                    val owner = ws.owner(row.id)
                    DrawerSessionRow(row, row.id == activeSessionId, false, false, null, owner?.title, 0, false, true, actions, ownerWorkspace = owner)
                }
            }
        }

        // Persistent bottom bar: quota + linkage + switch host + settings
        HorizontalDivider(color = p.stroke)
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CommandCenterButton(commandCenterCount) { onCloseDrawer(); vm.openCommandCenter() }
            Spacer(Modifier.width(8.dp))
            Text("线程总控台", style = MaterialTheme.typography.labelSmall, color = p.muted)
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            val qPct = state.quotaRemainPercent
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.card)
                    .clickable { onCloseDrawer(); vm.openQuotas() }
                    .padding(horizontal = 6.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.model, null, tint = p.accent, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(3.dp))
                Text(qPct?.let { "${it}%" } ?: "额度", style = MaterialTheme.typography.labelMedium, color = p.text, maxLines = 1)
            }
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.card)
                    .clickable { onCloseDrawer(); vm.openLinkageHub() }
                    .padding(horizontal = 6.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.bolt, null, tint = p.accent, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(3.dp))
                Text("联动", style = MaterialTheme.typography.labelMedium, color = p.text, maxLines = 1)
            }
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.card)
                    .clickable { onCloseDrawer(); vm.leaveHost() }
                    .padding(horizontal = 6.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.swap, null, tint = p.muted, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(3.dp))
                Text("电脑", style = MaterialTheme.typography.labelMedium, color = p.text, maxLines = 1)
            }
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.card)
                    .clickable { onCloseDrawer(); vm.openSettings() }
                    .padding(horizontal = 6.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.settings, null, tint = p.muted, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(3.dp))
                Text("设置", style = MaterialTheme.typography.labelMedium, color = p.text, maxLines = 1)
                if (state.availableUpdate != null) {
                    Spacer(Modifier.width(3.dp))
                    Dot(p.accent, size = 6)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkspaceDashboard(
    state: UiState,
    vm: AppViewModel,
    liveSessions: List<SessionRow>,
    pinnedIds: Set<String>,
    pending: Map<String, List<HostRequest>>,
    onOpenDrawer: () -> Unit,
    onStartNew: () -> Unit,
    actions: DrawerSessionActions,
    sidebarPinned: Boolean = false,
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val haptics = LocalHaptics.current
    val ws = state.workspaces
    val recent = liveSessions.sortedByDescending { it.updatedAt }.take(8)
    val waitingSessions = liveSessions.filter { (pending[it.id]?.size ?: 0) > 0 }

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarIcon(Icons.menu, if (sidebarPinned) "收起或展开侧栏" else "打开侧栏", onOpenDrawer)
            Column(Modifier.weight(1f)) {
                Text(state.host?.name ?: "工作台", style = MaterialTheme.typography.titleLarge, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${ws.items.size} 个工作区 · ${liveSessions.size} 个会话", style = MaterialTheme.typography.labelMedium, color = p.muted)
            }
            LinkPill(state.link, vm::retryLink)
            BarIcon(Icons.bolt, "电脑联动") { vm.openLinkageHub() }
            Box {
                BarIcon(Icons.settings, "设置") { vm.openSettings() }
                if (state.availableUpdate != null) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 10.dp, end = 10.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(p.accent),
                    )
                }
            }
        }
        state.linkNote?.let {
            Text(it, color = p.amber, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp))
        }

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .constrainMaxWidth(layout.contentMaxWidthDp)
                .fillMaxWidth(),
        ) {
            // Pending approvals banner
            if (waitingSessions.isNotEmpty()) {
                item(key = "waiting") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.card)
                            .border(1.dp, p.amber.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.shield, null, tint = p.amber, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("待确认 (${waitingSessions.size})", style = MaterialTheme.typography.labelMedium, color = p.amber)
                        }
                        waitingSessions.forEach { row ->
                            var menu by remember(row.id) { mutableStateOf(false) }
                            val owner = ws.owner(row.id)
                            val rowPinned = row.id in pinnedIds
                            Box(Modifier.fillMaxWidth()) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(p.cardHigh)
                                        .combinedClickable(
                                            onClick = { vm.openChat(row) },
                                            onLongClick = { haptics?.tick(); menu = true },
                                        )
                                        .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(row.title, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("处理", style = MaterialTheme.typography.labelMedium, color = p.amber)
                                    IconButton(onClick = { haptics?.tick(); menu = true }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.more, "会话操作", tint = p.muted, modifier = Modifier.size(16.dp))
                                    }
                                }
                                SessionMenu(menu, { menu = false }, { actions.copyId(row) }) {
                                    MenuRow(Icons.pin, if (rowPinned) "取消置顶" else "置顶") { menu = false; actions.pin(row, !rowPinned) }
                                    MenuRow(Icons.edit, "重命名") { menu = false; actions.rename(row) }
                                    MenuRow(Icons.fork, "分叉") { menu = false; actions.fork(row) }
                                    MenuRow(Icons.archive, "归档") { menu = false; actions.archive(row) }
                                    if (owner != null) {
                                        HorizontalDivider(color = p.stroke.copy(alpha = 0.6f))
                                        MenuRow(Icons.folderOpen, "管理工作区「${owner.title}」…") { menu = false; actions.manageWorkspace(owner) }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Compact quick action bar
            item(key = "quick") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { haptics?.click(); onStartNew() },
                        modifier = Modifier.weight(1f).height(40.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
                    ) {
                        Icon(Icons.add, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("新会话", style = MaterialTheme.typography.bodyMedium)
                    }
                    OutlinedButton(
                        onClick = { vm.browse() },
                        modifier = Modifier.weight(1f).height(40.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    ) {
                        Icon(Icons.folderAdd, null, tint = p.text, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("工作区", color = p.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            // Recent sessions
            if (recent.isNotEmpty()) {
                item(key = "recent-title") {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp, start = 2.dp)) {
                        Text("最近", style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.weight(1f))
                        Text("全部", style = MaterialTheme.typography.labelMedium, color = p.accent, modifier = Modifier.clickable { onOpenDrawer() })
                    }
                }
                items(recent, key = { "dash-" + it.id }) { row ->
                    var menu by remember(row.id) { mutableStateOf(false) }
                    val glass = LocalGlassStyle.current
                    val interactionSource = remember { MutableInteractionSource() }
                    val owner = ws.owner(row.id)
                    val folder = owner?.title ?: row.cwd?.substringAfterLast('/')
                    val rowPinned = row.id in pinnedIds
                    val unread = CommandCenterModel.isSessionUnread(row, false, false, state.seenSeeded, state.seenSessionAt)
                    val cardShape = RoundedCornerShape(12.dp)
                    Box(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .liquidPress(interactionSource)
                                .clip(cardShape)
                                .background(p.card.copy(alpha = if (unread) (glass.cardAlpha + 0.08f).coerceAtMost(1f) else glass.cardAlpha))
                                .let {
                                    if (unread) it.border(1.dp, p.accent.copy(alpha = 0.55f), cardShape)
                                    else it.border(1.dp, glass.glassBorderBrush(p), cardShape)
                                }
                                .combinedClickable(
                                    interactionSource = interactionSource,
                                    indication = LocalIndication.current,
                                    onClick = { haptics?.tick(); vm.openChat(row) },
                                    onLongClick = { haptics?.tick(); menu = true },
                                )
                                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (row.running) {
                                Dot(p.mint, pulse = true, size = 7)
                                Spacer(Modifier.width(8.dp))
                            } else if (unread) {
                                Dot(p.accent, size = 7)
                                Spacer(Modifier.width(8.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        row.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal,
                                        color = p.text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (unread) {
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            "新",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = p.ink,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(p.accent)
                                                .padding(horizontal = 5.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                                if (!folder.isNullOrBlank()) {
                                    Text(folder, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(relativeTime(row.updatedAt), style = MaterialTheme.typography.labelMedium, color = if (unread) p.accent else p.muted)
                            IconButton(onClick = { haptics?.tick(); menu = true }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.more, "会话操作", tint = p.muted, modifier = Modifier.size(16.dp))
                            }
                        }
                        SessionMenu(menu, { menu = false }, { actions.copyId(row) }) {
                            MenuRow(Icons.pin, if (rowPinned) "取消置顶" else "置顶") { menu = false; actions.pin(row, !rowPinned) }
                            MenuRow(Icons.edit, "重命名") { menu = false; actions.rename(row) }
                            MenuRow(Icons.fork, "分叉") { menu = false; actions.fork(row) }
                            MenuRow(Icons.archive, "归档") { menu = false; actions.archive(row) }
                            if (owner != null) {
                                HorizontalDivider(color = p.stroke.copy(alpha = 0.6f))
                                MenuRow(Icons.folderOpen, "管理工作区「${owner.title}」…") { menu = false; actions.manageWorkspace(owner) }
                            }
                        }
                    }
                }
            } else if (!state.busy) {
                item(key = "empty") {
                    EmptyHint("暂无会话", "", Modifier.fillMaxWidth())
                }
            }
        }
        }
    }
}

private class DrawerSessionActions(
    val open: (SessionRow) -> Unit,
    val copyId: (SessionRow) -> Unit,
    val rename: (SessionRow) -> Unit,
    val fork: (SessionRow) -> Unit,
    val archive: (SessionRow) -> Unit,
    val unarchive: (SessionRow) -> Unit,
    val pin: (SessionRow, Boolean) -> Unit,
    val manageWorkspace: (Workspace) -> Unit,
)

private fun LazyListScope.drawerGroup(
    id: String,
    rows: List<SessionRow>,
    showAll: MutableMap<String, Boolean>,
    emptyText: String,
    itemUi: @Composable (SessionRow) -> Unit,
) {
    if (rows.isEmpty()) {
        if (emptyText.isNotEmpty()) {
            item(key = "e-$id") {
                Text(emptyText, style = MaterialTheme.typography.labelMedium, color = LocalPalette.current.muted, modifier = Modifier.padding(start = 28.dp, top = 2.dp, bottom = 8.dp))
            }
        }
        return
    }
    val all = showAll[id] == true
    val visible = if (all) rows else rows.take(DRAWER_PREVIEW)
    items(visible, key = { "$id-${it.id}" }) { row -> itemUi(row) }
    val hidden = rows.size - visible.size
    if (hidden > 0) {
        item(key = "m-$id") {
            Text(
                "展开其余 $hidden 个会话",
                style = MaterialTheme.typography.labelMedium,
                color = LocalPalette.current.accent,
                modifier = Modifier.padding(start = 28.dp, top = 2.dp, bottom = 8.dp).clickable { showAll[id] = true },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerWorkspaceHeader(
    title: String,
    subtitle: String,
    icon: ImageVector,
    open: Boolean,
    running: Boolean,
    waiting: Int,
    onToggle: () -> Unit,
    onAdd: (() -> Unit)?,
    pinned: Boolean = false,
    bottom: Boolean = false,
    onTogglePin: (() -> Unit)? = null,
    onMore: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = onToggle,
                onLongClick = {
                    if (onMore != null) {
                        haptics?.tick()
                        onMore()
                    }
                },
            )
            .padding(start = 6.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (open) Icons.expand else Icons.chevron, null, tint = p.muted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Icon(icon, null, tint = if (bottom) p.muted else p.accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (pinned) FontWeight.SemiBold else MaterialTheme.typography.bodyMedium.fontWeight,
                    color = if (bottom) p.text.copy(alpha = 0.72f) else p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (pinned) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "置顶",
                        style = MaterialTheme.typography.labelSmall,
                        color = p.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(p.accent.copy(alpha = 0.14f))
                            .padding(horizontal = 4.dp, vertical = 0.5.dp),
                    )
                } else if (bottom) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.down, "已置底", tint = p.muted, modifier = Modifier.size(12.dp))
                    Text(
                        "置底",
                        style = MaterialTheme.typography.labelSmall,
                        color = p.muted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(p.cardHigh)
                            .padding(horizontal = 4.dp, vertical = 0.5.dp),
                    )
                }
                if (running) {
                    Spacer(Modifier.width(6.dp))
                    Dot(p.mint, pulse = true, size = 6)
                }
                if (waiting > 0) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "$waiting",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.amber,
                        modifier = Modifier.clip(CircleShape).background(p.amber.copy(alpha = 0.16f)).padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            Text(subtitle, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onTogglePin != null) {
            Box(
                Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (pinned) p.accent.copy(alpha = 0.18f) else Color.Transparent)
                    .clickable(onClick = onTogglePin),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.pin,
                    if (pinned) "取消置顶" else "置顶项目",
                    tint = if (pinned) p.accent else p.muted.copy(alpha = 0.55f),
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        if (onAdd != null) {
            IconButton(onClick = onAdd, modifier = Modifier.size(32.dp)) {
                Icon(Icons.add, "在此工作区新建会话", tint = p.accent, modifier = Modifier.size(18.dp))
            }
        }
        if (onMore != null) {
            IconButton(onClick = { haptics?.tick(); onMore() }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.more, "管理工作区", tint = p.muted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkspaceActionSheet(
    workspace: Workspace,
    liveSessionCount: Int,
    pinIdx: Int,
    bottomIdx: Int,
    bottomCount: Int,
    onPinAction: (String) -> Unit,
    onNewSession: () -> Unit,
    onBrowseFiles: () -> Unit,
    onCopyPath: () -> Unit,
    onRename: () -> Unit,
    onArchiveAllSessions: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isPinned = pinIdx >= 0
    val isBottom = !isPinned && bottomIdx >= 0
    val statusLabel = when {
        isPinned -> "已置顶 · 第 ${pinIdx + 1} 位"
        isBottom -> "已置底"
        else -> "常规区"
    }
    val statusTint = when {
        isPinned -> p.accent
        isBottom -> p.muted
        else -> p.text.copy(alpha = 0.72f)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = layout.sheetMaxWidthDp?.dp ?: BottomSheetDefaults.SheetMaxWidth,
        containerColor = p.card,
        contentColor = p.text,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Top summary card
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(p.cardHigh)
                    .border(1.dp, p.stroke, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isBottom) p.card else p.accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.folder, null, tint = if (isBottom) p.muted else p.accent, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            workspace.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = p.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = statusTint,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (isPinned) p.accent.copy(alpha = 0.16f) else p.card)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        workspace.path,
                        style = MaterialTheme.typography.labelSmall,
                        color = p.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "$liveSessionCount 个活跃会话",
                        style = MaterialTheme.typography.labelSmall,
                        color = p.muted,
                    )
                }
            }

            // Section 1: Pin / Sink quick cards + fine-grained order buttons
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("排序位置", style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.padding(start = 2.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WorkspaceQuickActionCard(
                        icon = Icons.pin,
                        label = if (isPinned) "取消置顶" else "置顶项目",
                        highlighted = isPinned,
                        modifier = Modifier.weight(1f),
                        onClick = { onPinAction(if (isPinned) "unpin" else "pin") },
                    )
                    WorkspaceQuickActionCard(
                        icon = if (isBottom) Icons.up else Icons.down,
                        label = if (isBottom) "取消置底" else "置底项目",
                        highlighted = isBottom,
                        modifier = Modifier.weight(1f),
                        onClick = { onPinAction(if (isBottom) "unarchive" else "archive") },
                    )
                }
                if ((isPinned && pinIdx > 0) || (isBottom && bottomIdx < bottomCount - 1)) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.cardHigh)
                            .border(1.dp, p.stroke, RoundedCornerShape(12.dp)),
                    ) {
                        if (isPinned && pinIdx > 0) {
                            WorkspaceSheetRow(Icons.up, "移到最顶", null) { onPinAction("move-top") }
                        }
                        if (isBottom && bottomIdx < bottomCount - 1) {
                            WorkspaceSheetRow(Icons.down, "移到最底", null) { onPinAction("move-bottom") }
                        }
                    }
                }
            }

            // Section 2: Common project actions
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("项目操作", style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.padding(start = 2.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.cardHigh)
                        .border(1.dp, p.stroke, RoundedCornerShape(12.dp)),
                ) {
                    WorkspaceSheetRow(Icons.add, "在此工作区新建会话", null, onClick = onNewSession)
                    HorizontalDivider(color = p.stroke.copy(alpha = 0.6f), modifier = Modifier.padding(horizontal = 12.dp))
                    WorkspaceSheetRow(Icons.folderOpen, "浏览该项目文件", null, onClick = onBrowseFiles)
                    HorizontalDivider(color = p.stroke.copy(alpha = 0.6f), modifier = Modifier.padding(horizontal = 12.dp))
                    WorkspaceSheetRow(Icons.copy, "复制项目路径", null, onClick = onCopyPath)
                    HorizontalDivider(color = p.stroke.copy(alpha = 0.6f), modifier = Modifier.padding(horizontal = 12.dp))
                    WorkspaceSheetRow(Icons.edit, "重命名工作区", null, onClick = onRename)
                }
            }

            // Section 3: Cleanup & danger actions
            HorizontalDivider(color = p.stroke)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(p.cardHigh)
                    .border(1.dp, p.stroke, RoundedCornerShape(12.dp)),
            ) {
                WorkspaceSheetRow(Icons.archive, "归档该项目全部活跃会话", null, onClick = onArchiveAllSessions)
                HorizontalDivider(color = p.stroke.copy(alpha = 0.6f), modifier = Modifier.padding(horizontal = 12.dp))
                WorkspaceSheetRow(
                    icon = Icons.delete,
                    title = "移除工作区",
                    subtitle = "仅从列表移除，不删电脑本地文件与历史会话",
                    tint = p.danger,
                    onClick = onRemove,
                )
            }
        }
    }
}

@Composable
private fun WorkspaceQuickActionCard(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .clip(shape)
            .background(if (highlighted) p.accent.copy(alpha = 0.16f) else p.cardHigh)
            .border(1.dp, if (highlighted) p.accent.copy(alpha = 0.55f) else p.stroke, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = if (highlighted) p.accent else p.text, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal,
            color = if (highlighted) p.accent else p.text,
            maxLines = 1,
        )
    }
}

@Composable
private fun WorkspaceSheetRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    tint: Color = LocalPalette.current.text,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (tint == p.text) p.accent else tint, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = tint)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = p.muted)
            }
        }
    }
}

@Composable
private fun SessionMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onCopyId: () -> Unit,
    otherItems: @Composable () -> Unit = {},
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, containerColor = LocalPalette.current.cardHigh) {
        MenuRow(Icons.copy, "复制 Session ID") {
            onDismiss()
            onCopyId()
        }
        otherItems()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerSessionRow(
    row: SessionRow,
    active: Boolean,
    remoteFocused: Boolean,
    unread: Boolean,
    snippet: String?,
    folder: String?,
    waiting: Int,
    pinned: Boolean,
    archived: Boolean,
    actions: DrawerSessionActions,
    ownerWorkspace: Workspace? = null,
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val glass = LocalGlassStyle.current
    val interactionSource = remember { MutableInteractionSource() }
    var menu by remember(row.id) { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    val bg = when {
        remoteFocused -> p.accent.copy(alpha = 0.28f)
        active -> p.accent.copy(alpha = if (glass.active) 0.20f else 0.16f)
        unread -> p.cardHigh.copy(alpha = if (glass.active) (glass.cardAlpha + 0.08f).coerceAtMost(1f) else 0.9f)
        else -> p.card.copy(alpha = if (glass.active) glass.cardAlpha else 0.55f)
    }
    Box(Modifier.fillMaxWidth().padding(start = if (layout.usePersistentSidebar) 6.dp else 10.dp, top = 1.dp, bottom = 2.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .liquidPress(interactionSource)
                .clip(shape)
                .background(bg)
                .let {
                    when {
                        remoteFocused -> it.border(2.2.dp, p.accent, shape)
                        waiting > 0 -> it.border(1.dp, p.amber.copy(alpha = 0.65f), shape)
                        active -> it.border(1.dp, p.accent.copy(alpha = 0.55f), shape)
                        unread -> it.border(1.dp, p.accent.copy(alpha = 0.48f), shape)
                        else -> it.border(1.dp, glass.glassBorderBrush(p), shape)
                    }
                }
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = { actions.open(row) },
                    onLongClick = { menu = true },
                )
                .padding(
                    horizontal = if (layout.usePersistentSidebar) 12.dp else 10.dp,
                    vertical = if (layout.usePersistentSidebar) 8.dp else 7.dp,
                ),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (remoteFocused) {
                    Text("▸ ", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = p.accent)
                }
                if (pinned) {
                    Icon(Icons.pin, null, tint = p.accent, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(5.dp))
                }
                if (row.running) {
                    Dot(p.mint, pulse = true, size = 7)
                    Spacer(Modifier.width(6.dp))
                } else if (unread) {
                    Dot(p.accent, size = 7)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    row.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (unread || remoteFocused) FontWeight.Bold else FontWeight.Normal,
                    color = if (active || remoteFocused) p.accent else p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (remoteFocused) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "遥控",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = p.ink,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.accent)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                if (unread) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "新",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = p.ink,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.accent)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                if (waiting > 0) {
                    Spacer(Modifier.width(6.dp))
                    Text("待确认", style = MaterialTheme.typography.labelMedium, color = p.amber)
                }
            }
            if (!snippet.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(snippet.replace('\n', ' '), style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val meta = listOfNotNull(relativeTime(row.updatedAt).ifEmpty { null }, folder).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(meta, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        SessionMenu(menu, { menu = false }, { actions.copyId(row) }) {
            if (archived) {
                MenuRow(Icons.unarchive, "恢复会话") { menu = false; actions.unarchive(row) }
            } else {
                MenuRow(Icons.pin, if (pinned) "取消置顶" else "置顶") { menu = false; actions.pin(row, !pinned) }
                MenuRow(Icons.edit, "重命名") { menu = false; actions.rename(row) }
                MenuRow(Icons.fork, "分叉") { menu = false; actions.fork(row) }
                MenuRow(Icons.archive, "归档") { menu = false; actions.archive(row) }
            }
            if (ownerWorkspace != null) {
                HorizontalDivider(color = p.stroke.copy(alpha = 0.6f))
                MenuRow(Icons.folderOpen, "管理工作区「${ownerWorkspace.title}」…") {
                    menu = false
                    actions.manageWorkspace(ownerWorkspace)
                }
            }
        }
    }
}

@Composable
private fun DrawerSearchBox(value: String, onChange: (String) -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(p.card)
            .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.search, null, tint = p.muted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text("搜索会话…", style = MaterialTheme.typography.bodyMedium, color = p.muted)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = p.text),
                cursorBrush = SolidColor(p.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {}),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Icon(Icons.close, "清空", tint = p.muted, modifier = Modifier.size(16.dp).clickable { onChange("") })
        }
    }
}

private fun compactPath(path: String): String {
    val parts = path.trimEnd('/').split('/').filter { it.isNotEmpty() }
    return if (parts.size <= 2) path else "…/" + parts.takeLast(2).joinToString("/")
}
