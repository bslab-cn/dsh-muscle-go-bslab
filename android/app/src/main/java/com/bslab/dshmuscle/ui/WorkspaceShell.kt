package com.bslab.dshmuscle.ui

import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.RemoteUiEvent
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.SessionRow
import com.bslab.dshmuscle.data.Workspace
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Frame of the app once a computer is connected: the sidebar (a drawer on phones, a fixed column on
 * wide screens) next to either the open conversation or the home page.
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
    var createIn by remember { mutableStateOf<String?>(null) }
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

    val model = remember(state.sessions, state.workspaces) { SidebarModel(state) }
    val ws = state.workspaces
    val pending = remember(state.requests) { state.requests.groupBy { it.sessionId } }
    val waiting = rememberCommandCenterSnapshot(state)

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

    fun startNewSession(target: Workspace? = null) {
        closeDrawer()
        createIn = target?.id
        if (ws.items.isEmpty()) vm.browse() else creating = true
    }

    val clipboard = LocalClipboardManager.current
    fun copy(text: String, done: String) {
        val message = try {
            clipboard.setText(AnnotatedString(text))
            done
        } catch (_: RuntimeException) {
            "复制失败，请重试"
        }
        vm.notifyCopied(message)
    }

    val actions = SessionActions(
        open = {
            haptics?.tick()
            closeDrawer()
            vm.openChat(it)
        },
        copyId = { row -> if (row.id.isBlank()) vm.notifyCopied("这个会话还没有编号") else copy(row.id, "已复制会话编号") },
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
        Sidebar(
            state = state,
            vm = vm,
            model = model,
            pending = pending,
            waiting = waiting,
            remoteFocusedId = remoteFocusedSessionId,
            query = query,
            onQuery = { query = it },
            expanded = expanded,
            showAll = showAll,
            actions = actions,
            onClose = ::closeDrawer,
            onNew = { startNewSession() },
            onManage = { managingWs = it },
        )
    }

    val mainContent: @Composable () -> Unit = {
        if (state.chat != null) {
            BackHandler(enabled = !layout.usePersistentSidebar && !drawerState.isOpen) { vm.closeChat() }
            ChatScreen(
                state = state,
                vm = vm,
                onOpenDrawer = ::toggleOrOpenSidebar,
                sidebarPinned = layout.usePersistentSidebar,
            )
        } else {
            HomeScreen(
                state = state,
                vm = vm,
                live = model.live,
                pinnedIds = model.pinnedIds,
                pending = pending,
                actions = actions,
                sidebarPinned = layout.usePersistentSidebar,
                besideSidebar = layout.usePersistentSidebar && sidebarExpanded,
                onOpenDrawer = ::toggleOrOpenSidebar,
                onNewWithOptions = ::startNewSession,
            )
        }
    }

    if (layout.usePersistentSidebar) {
        Row(Modifier.fillMaxSize()) {
            if (sidebarExpanded) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .background(p.drawer)
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Start)),
                ) {
                    Box(Modifier.width(layout.sidebarWidthDp.dp).fillMaxHeight()) { sidebarContent() }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(p.stroke))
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
        // Material3 1.3.0 draws the drawer at offset 0 — wide open — until its anchors exist, and after an
        // activity restart nothing lays it out again. Hide that first frame, then force one more layout.
        var drawerReady by remember(drawerState) { mutableStateOf(false) }
        LaunchedEffect(drawerState) {
            withFrameNanos { }
            drawerReady = true
        }
        val drawerModifier = if (layout.drawerMaxWidthDp != null) {
            Modifier.width((layout.drawerMaxWidthDp - if (drawerReady) 0 else 1).dp)
        } else {
            Modifier.fillMaxWidth(if (drawerReady) 0.86f else 0.855f)
        }
        // The closed drawer stays composed; its endless animations must not keep the page redrawing.
        var drawerOnScreen by remember(drawerState) { mutableStateOf(false) }
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = true,
            scrimColor = scrimColor(),
            drawerContent = {
                ModalDrawerSheet(
                    drawerShape = RoundedCornerShape(topEnd = Radius.l, bottomEnd = Radius.l),
                    drawerContainerColor = p.drawer,
                    drawerContentColor = p.text,
                    drawerTonalElevation = 0.dp,
                    windowInsets = WindowInsets(0),
                    modifier = drawerModifier
                        .alpha(if (drawerReady) 1f else 0f)
                        .onGloballyPositioned { drawerOnScreen = it.positionInWindow().x + it.size.width > 1f },
                ) {
                    CompositionLocalProvider(LocalMotionVisible provides (drawerReady && drawerOnScreen)) { sidebarContent() }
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
            workspaces = model.ordered,
            initialWorkspace = createIn ?: state.lastWorkspaceId,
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
        ConfirmDialog(
            "归档这个会话？",
            "「${r.title}」会从列表里收起，随时可以在「已归档」里恢复。",
            "归档",
            onConfirm = { haptics?.reject(); vm.archive(r.id) },
        ) { archiving = null }
    }
    renamingWs?.let { w -> RenameDialog(w.title, { vm.renameWorkspace(w.id, it) }) { renamingWs = null } }
    removingWs?.let { w ->
        ConfirmDialog(
            "移除「${w.title}」？",
            "只是不再显示这个项目，电脑上的文件和历史会话都还在。",
            "移除",
            danger = true,
            onConfirm = { haptics?.reject(); vm.removeWorkspace(w.id) },
        ) { removingWs = null }
    }
    archivingWsSessions?.let { w ->
        ConfirmDialog(
            "归档全部会话？",
            "「${w.title}」下的会话都会收进「已归档」，项目本身保留。",
            "全部归档",
            danger = true,
            onConfirm = { haptics?.reject(); vm.archiveAllWorkspaceSessions(w.id) },
        ) { archivingWsSessions = null }
    }
    managingWs?.let { w ->
        WorkspaceActionSheet(
            workspace = w,
            liveSessionCount = w.sessionIds.count { it in model.byId },
            pinIdx = model.pinnedWs.indexOf(w.id),
            bottomIdx = model.bottomWs.indexOf(w.id),
            bottomCount = model.bottomWs.size,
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
                closeDrawer()
                vm.openFilesForWorkspace(w.id)
            },
            onCopyPath = {
                managingWs = null
                copy(w.path, "已复制文件夹路径")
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
