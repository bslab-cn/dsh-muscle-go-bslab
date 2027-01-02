package com.bslab.dshmuscle.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.Link
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.CommandCenterModel
import com.bslab.dshmuscle.data.CommandCenterSnapshot
import com.bslab.dshmuscle.data.HostRequest
import com.bslab.dshmuscle.data.SessionRow
import com.bslab.dshmuscle.data.Workspace
import uniffi.dsh_ffi.FfiHostSummary

private const val GROUP_PREVIEW = 5
private const val GROUP_PINNED = "__pinned__"
private const val GROUP_OTHERS = "__others"
private const val GROUP_ARCHIVED = "__archived"

/** Everything a conversation row can do, shared by the sidebar and the home page. */
internal class SessionActions(
    val open: (SessionRow) -> Unit,
    val copyId: (SessionRow) -> Unit,
    val rename: (SessionRow) -> Unit,
    val fork: (SessionRow) -> Unit,
    val archive: (SessionRow) -> Unit,
    val unarchive: (SessionRow) -> Unit,
    val pin: (SessionRow, Boolean) -> Unit,
    val manageWorkspace: (Workspace) -> Unit,
)

/** Sessions sorted into the groups the sidebar shows. */
internal class SidebarModel(state: UiState) {
    val ws = state.workspaces
    val live: List<SessionRow> = state.sessions.filter { it.id !in ws.archived }
    val byId: Map<String, SessionRow> = live.associateBy { it.id }
    val pinned: List<SessionRow> = ws.pinned.mapNotNull { byId[it] }
    val pinnedIds: Set<String> = pinned.map { it.id }.toSet()
    val ordered: List<Workspace> = ws.orderedItems
    val pinnedWs: List<String> = ws.pinnedWorkspaces.filter { id -> ordered.any { it.id == id } }
    val bottomWs: List<String> = ws.bottomWorkspaces.filter { id -> id !in pinnedWs && ordered.any { it.id == id } }
    private val grouped = ws.items.flatMap { it.sessionIds }.toSet()
    val others: List<SessionRow> = live.filter { it.id !in grouped && it.id !in pinnedIds }.sortedByDescending { it.updatedAt }
    val archived: List<SessionRow> = state.sessions.filter { it.id in ws.archived }.sortedByDescending { it.updatedAt }
    val flat: List<SessionRow> = live.filter { it.id !in pinnedIds }.sortedByDescending { it.updatedAt }

    fun rowsOf(w: Workspace): List<SessionRow> =
        w.sessionIds.mapNotNull { byId[it] }.filter { it.id !in pinnedIds }.sortedByDescending { it.updatedAt }
}

@Composable
internal fun Sidebar(
    state: UiState,
    vm: AppViewModel,
    model: SidebarModel,
    pending: Map<String, List<HostRequest>>,
    waiting: CommandCenterSnapshot,
    remoteFocusedId: String?,
    query: String,
    onQuery: (String) -> Unit,
    expanded: MutableMap<String, Boolean>,
    showAll: MutableMap<String, Boolean>,
    actions: SessionActions,
    onClose: () -> Unit,
    onNew: () -> Unit,
    onManage: (Workspace) -> Unit,
) {
    val p = LocalPalette.current
    val ws = state.workspaces
    val activeId = state.chat?.sessionId
    val byWorkspace = state.sessionViewMode == "workspace"
    val list = rememberLazyListState()
    var switching by remember { mutableStateOf(false) }
    var clearingPins by remember { mutableStateOf(false) }

    @Composable
    fun row(row: SessionRow, archived: Boolean = false, folder: String? = null, snippet: String? = null) = SidebarRow(
        row = row,
        active = row.id == activeId,
        remoteFocused = row.id == remoteFocusedId,
        unread = !archived && CommandCenterModel.isSessionUnread(row, row.id == activeId, false, state.seenSeeded, state.seenSessionAt),
        waiting = if (archived) 0 else pending[row.id]?.size ?: 0,
        pinned = row.id in model.pinnedIds,
        archived = archived,
        folder = folder,
        snippet = snippet,
        owner = ws.owner(row.id),
        actions = actions,
    )

    /** Same keys, in the same order, as the items below; lets the remote bring its target into view. */
    fun keys(): List<String> = buildList {
        fun group(id: String, rows: List<SessionRow>, open: Boolean, always: Boolean = false) {
            if (rows.isEmpty() && !always) return
            add("h-$id")
            if (!open) return
            val shown = if (showAll[id] == true) rows else rows.take(GROUP_PREVIEW)
            if (rows.isEmpty()) add("e-$id")
            shown.forEach { add("$id-${it.id}") }
            if (rows.size > shown.size) add("m-$id")
        }
        if (model.pinned.isNotEmpty()) {
            add("h-$GROUP_PINNED")
            if (expanded[GROUP_PINNED] != false) model.pinned.forEach { add("$GROUP_PINNED-${it.id}") }
        }
        if (!byWorkspace) {
            if (model.pinned.isNotEmpty() && model.flat.isNotEmpty()) add("h-all")
            model.flat.forEach { add("all-${it.id}") }
        } else {
            if (model.ordered.isEmpty() && ws.loaded) add("intro")
            model.ordered.forEach { group(it.id, model.rowsOf(it), expanded[it.id] != false, always = true) }
            group(GROUP_OTHERS, model.others, expanded[GROUP_OTHERS] ?: model.ordered.isEmpty())
        }
    }

    LaunchedEffect(remoteFocusedId, byWorkspace, model.ordered.size, model.live.size) {
        val target = remoteFocusedId ?: return@LaunchedEffect
        if (query.isNotBlank()) return@LaunchedEffect
        val owner = ws.owner(target)
        when {
            target in model.pinnedIds -> expanded[GROUP_PINNED] = true
            !byWorkspace -> Unit
            owner != null -> {
                expanded[owner.id] = true
                if (model.rowsOf(owner).size > GROUP_PREVIEW) showAll[owner.id] = true
            }
            else -> {
                expanded[GROUP_OTHERS] = true
                if (model.others.size > GROUP_PREVIEW) showAll[GROUP_OTHERS] = true
            }
        }
        val idx = keys().indexOfFirst { it.endsWith("-$target") }
        if (idx >= 0) list.animateScrollToItem((idx - 1).coerceAtLeast(0))
    }

    // A group that appears above the first row (the first pin) must not end up out of sight.
    var atTop by remember { mutableStateOf(true) }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress }.collect { moving ->
            if (!moving) atTop = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < 8
        }
    }
    val firstKey = keys().firstOrNull()
    LaunchedEffect(firstKey) { if (atTop) list.scrollToItem(0) }

    Column(Modifier.fillMaxHeight().statusBarsPadding().navigationBarsPadding()) {
        SidebarHeader(
            state,
            model.live.size,
            onSwitch = { switching = true },
            onRetry = vm::retryLink,
            onHome = if (state.chat == null) null else ({ onClose(); vm.closeChat() }),
        )
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 14.dp, top = 10.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuietField(query, onQuery, "搜索会话", Modifier.weight(1f))
            SoftButton("新会话", onNew, tone = Tone.Primary, icon = Icons.add, height = 46.dp)
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            TextTabs(
                items = listOf("workspace" to "按项目", "all" to "全部"),
                selected = if (byWorkspace) "workspace" else "all",
                onSelect = vm::setSessionViewMode,
                modifier = Modifier.weight(1f),
            )
            IconBtn(Icons.folderAdd, "添加项目文件夹", { onClose(); vm.browse() }, tint = p.text2, size = 40.dp, iconSize = 19.dp)
            IconBtn(Icons.refresh, "刷新会话", { vm.loadSessions() }, tint = p.text2, size = 40.dp, iconSize = 17.dp)
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = Color.Transparent)
        }

        LazyColumn(state = list, contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 12.dp), modifier = Modifier.weight(1f)) {
            if (query.isNotBlank()) {
                val hits = state.searchHits
                val found = model.live.filter { (hits != null && it.id in hits) || it.title.contains(query, ignoreCase = true) }
                if (found.isEmpty() && !state.busy) {
                    item(key = "none") { Text("没有找到，换个词试试", style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp)) }
                }
                items(found, key = { "q-" + it.id }) { row(it, folder = ws.owner(it.id)?.title, snippet = hits?.get(it.id)) }
                return@LazyColumn
            }

            if (model.pinned.isNotEmpty()) {
                val open = expanded[GROUP_PINNED] != false
                item(key = "h-$GROUP_PINNED") {
                    GroupHeader("置顶", open, count = model.pinned.size, onToggle = { expanded[GROUP_PINNED] = !open }) {
                        TextAction("清空", { clearingPins = true }, color = p.text2)
                    }
                }
                if (open) items(model.pinned, key = { "$GROUP_PINNED-${it.id}" }) { row(it) }
            }

            if (!byWorkspace) {
                if (model.pinned.isNotEmpty() && model.flat.isNotEmpty()) {
                    item(key = "h-all") { GroupHeader("最近", open = true, count = null, onToggle = null) {} }
                }
                items(model.flat, key = { "all-${it.id}" }) { row(it, folder = ws.owner(it.id)?.title) }
                if (model.live.isEmpty() && !state.busy) {
                    item(key = "all-empty") { Text("还没有会话", style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp)) }
                }
            } else {
                if (model.ordered.isEmpty() && ws.loaded) {
                    item(key = "intro") {
                        SoftButton("添加第一个项目文件夹", { onClose(); vm.browse() }, Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 12.dp), icon = Icons.folderAdd)
                    }
                }
                model.ordered.forEach { w ->
                    val rows = model.rowsOf(w)
                    val open = expanded[w.id] != false
                    item(key = "h-" + w.id) {
                        GroupHeader(
                            title = w.title,
                            open = open,
                            count = rows.size,
                            pinned = w.id in model.pinnedWs,
                            sunk = w.id in model.bottomWs,
                            running = !open && rows.any { it.running },
                            waiting = if (open) 0 else rows.sumOf { pending[it.id]?.size ?: 0 },
                            onToggle = { expanded[w.id] = !open },
                            onLongPress = { onManage(w) },
                        ) { IconBtn(Icons.moreH, "管理项目「${w.title}」", { onManage(w) }, tint = p.muted, size = 38.dp, iconSize = 18.dp) }
                    }
                    if (open) group(w.id, rows, showAll, "还没有会话") { row(it) }
                }
                if (model.others.isNotEmpty()) {
                    val open = expanded[GROUP_OTHERS] ?: model.ordered.isEmpty()
                    item(key = "h-$GROUP_OTHERS") {
                        GroupHeader("其他会话", open, count = model.others.size, onToggle = { expanded[GROUP_OTHERS] = !open }) {}
                    }
                    if (open) group(GROUP_OTHERS, model.others, showAll, "") { row(it) }
                }
            }

            if (model.archived.isNotEmpty()) {
                val open = expanded[GROUP_ARCHIVED] == true
                item(key = "h-$GROUP_ARCHIVED") {
                    GroupHeader("已归档", open, count = model.archived.size, onToggle = { expanded[GROUP_ARCHIVED] = !open }) {}
                }
                if (open) group(GROUP_ARCHIVED, model.archived, showAll, "") { row(it, archived = true, folder = ws.owner(it.id)?.title) }
            }
        }

        if (waiting.pendingActionCount > 0) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(p.amberSoft)
                    .clickable { onClose(); vm.openCommandCenter() }
                    .heightIn(min = 46.dp)
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(waiting.headline, style = MaterialTheme.typography.labelLarge, color = p.amber, modifier = Modifier.weight(1f))
                Icon(Icons.chevron, null, tint = p.amber, modifier = Modifier.size(17.dp))
            }
        } else {
            Hairline()
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
            val relayActive = state.relaySnapshot.counts.totalActive
            val relayOverdue = state.relaySnapshot.counts.overdueCount
            FootItem(
                Icons.todoDone,
                when {
                    relayOverdue > 0 -> "待办 $relayOverdue!"
                    relayActive > 0 -> "待办 $relayActive"
                    else -> "待办"
                },
                urgent = relayOverdue > 0,
            ) { onClose(); vm.openRelay() }
            FootItem(Icons.gauge, state.quotaRemainPercent?.let { "额度 $it%" } ?: "额度", urgent = (state.quotaRemainPercent ?: 100) <= 15) { onClose(); vm.openQuotas() }
            FootItem(Icons.bolt, "联动") { onClose(); vm.openLinkageHub() }
            FootItem(Icons.screen, "副屏") { onClose(); vm.openRemoteScreen() }
            FootItem(Icons.settings, "设置", dot = state.availableUpdate != null) { onClose(); vm.openSettings() }
        }
    }

    if (switching) {
        HostSheet(
            state = state,
            onPick = { h -> switching = false; onClose(); vm.openHostFromNotification(h.deviceId) },
            onManageAll = { switching = false; onClose(); vm.leaveHost() },
            onDismiss = { switching = false },
        )
    }
    if (clearingPins) {
        ConfirmDialog("清空置顶？", "${model.pinned.size} 个置顶会话会回到各自的项目里，会话本身不受影响。", "清空", onConfirm = { vm.clearAutoPins() }) { clearingPins = false }
    }
}

@Composable
private fun SidebarHeader(state: UiState, sessions: Int, onSwitch: () -> Unit, onRetry: () -> Unit, onHome: (() -> Unit)?) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val (label, color) = when (state.link) {
        Link.Online -> "已连接 · $sessions 个会话" to p.mint
        Link.Connecting -> "正在连接" to p.amber
        Link.Reconnecting -> "正在重连" to p.amber
        Link.Offline -> "已断开，点这里重连" to p.danger
    }
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        Row(
            Modifier.clip(Radius.small).clickable { haptics?.tick(); onSwitch() }.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                state.host?.name ?: "我的电脑",
                style = MaterialTheme.typography.headlineSmall,
                color = p.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(6.dp))
            Icon(Icons.expand, "切换电脑", tint = p.muted, modifier = Modifier.size(19.dp))
        }
        Row(
            Modifier.clip(Radius.small).clickable { haptics?.tick(); onRetry() }.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Dot(color, pulse = state.link == Link.Connecting || state.link == Link.Reconnecting, size = 7)
            Spacer(Modifier.width(7.dp))
            Text(label, style = MaterialTheme.typography.bodySmall, color = if (state.link == Link.Offline) p.danger else p.text2)
        }
    }
    if (onHome != null) IconBtn(Icons.home, "回首页", onHome, tint = p.text2, size = 44.dp, iconSize = 21.dp)
    }
}

@Composable
private fun RowScope.FootItem(icon: ImageVector, label: String, urgent: Boolean = false, dot: Boolean = false, onClick: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Column(
        Modifier
            .weight(1f)
            .clip(Radius.medium)
            .clickable { haptics?.tick(); onClick() }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            Icon(icon, null, tint = p.text2, modifier = Modifier.size(22.dp))
            if (dot) Box(Modifier.align(Alignment.TopEnd)) { Dot(p.accent, size = 7) }
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (urgent) p.danger else p.text2, maxLines = 1)
    }
}

private fun LazyListScope.group(
    id: String,
    rows: List<SessionRow>,
    showAll: MutableMap<String, Boolean>,
    emptyText: String,
    itemUi: @Composable (SessionRow) -> Unit,
) {
    if (rows.isEmpty()) {
        if (emptyText.isNotEmpty()) {
            item(key = "e-$id") {
                Text(emptyText, style = MaterialTheme.typography.bodySmall, color = LocalPalette.current.muted, modifier = Modifier.padding(start = 10.dp, bottom = 6.dp))
            }
        }
        return
    }
    val visible = if (showAll[id] == true) rows else rows.take(GROUP_PREVIEW)
    items(visible, key = { "$id-${it.id}" }) { itemUi(it) }
    val hidden = rows.size - visible.size
    if (hidden > 0) {
        item(key = "m-$id") { TextAction("还有 $hidden 个", { showAll[id] = true }) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupHeader(
    title: String,
    open: Boolean,
    count: Int?,
    onToggle: (() -> Unit)?,
    pinned: Boolean = false,
    sunk: Boolean = false,
    running: Boolean = false,
    waiting: Int = 0,
    onLongPress: (() -> Unit)? = null,
    trailing: @Composable () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .clip(Radius.small)
                .let {
                    if (onToggle != null) it.combinedClickable(
                        onClick = { haptics?.tick(); onToggle() },
                        onLongClick = onLongPress?.let { l -> { haptics?.click(); l() } },
                    ) else it
                }
                .heightIn(min = 38.dp)
                .padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = if (sunk) p.muted else p.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (pinned) {
                Spacer(Modifier.width(5.dp))
                Icon(Icons.pin, "已置顶", tint = p.muted, modifier = Modifier.size(12.dp))
            }
            if (!open) {
                Spacer(Modifier.width(6.dp))
                if (count != null) Text("$count", style = MaterialTheme.typography.labelMedium, color = p.muted)
                Icon(Icons.chevron, "展开", tint = p.muted, modifier = Modifier.size(15.dp))
            }
            if (running) {
                Spacer(Modifier.width(6.dp))
                Dot(p.mint, size = 6)
            }
            if (waiting > 0) {
                Spacer(Modifier.width(6.dp))
                Tag("$waiting 项等你", Tone.Wait)
            }
        }
        trailing()
    }
}

/** Right-hand state of a conversation: only one thing, the most important. */
@Composable
internal fun SessionStatus(row: SessionRow, waiting: Int, unread: Boolean) {
    val p = LocalPalette.current
    val style = MaterialTheme.typography.labelMedium
    when {
        waiting > 0 -> Text("等你处理", style = style, fontWeight = FontWeight.Medium, color = p.amber, maxLines = 1, softWrap = false)
        row.running -> Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(p.mint, pulse = true, size = 6)
            Spacer(Modifier.width(6.dp))
            Text("运行中", style = style, color = p.mint, maxLines = 1, softWrap = false)
        }
        unread -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("新回复", style = style, fontWeight = FontWeight.Medium, color = p.accent, maxLines = 1, softWrap = false)
        }
        else -> Text(relativeTime(row.updatedAt), style = style, color = p.muted, maxLines = 1, softWrap = false)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SidebarRow(
    row: SessionRow,
    active: Boolean,
    remoteFocused: Boolean,
    unread: Boolean,
    waiting: Int,
    pinned: Boolean,
    archived: Boolean,
    folder: String?,
    snippet: String?,
    owner: Workspace?,
    actions: SessionActions,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    var menu by remember(row.id) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(Radius.small)
                .background(if (active || remoteFocused) p.tint else Color.Transparent)
                .let { if (remoteFocused) it.border(2.dp, p.accent, Radius.small) else it }
                .combinedClickable(onClick = { actions.open(row) }, onLongClick = { haptics?.click(); menu = true })
                .heightIn(min = 44.dp)
                .padding(start = 10.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    row.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontSize = 16.fsp,
                    fontWeight = if (active || unread || remoteFocused) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active || remoteFocused) p.accent else if (archived) p.text2 else p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val second = snippet?.replace('\n', ' ')?.takeIf { it.isNotBlank() } ?: folder
                if (!second.isNullOrBlank()) {
                    Text(second, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(10.dp))
            SessionStatus(row, waiting, unread)
        }
        SessionMenu(menu, row, pinned, archived, owner, actions) { menu = false }
    }
}

@Composable
internal fun SessionMenu(
    expanded: Boolean,
    row: SessionRow,
    pinned: Boolean,
    archived: Boolean,
    owner: Workspace?,
    actions: SessionActions,
    onDismiss: () -> Unit,
) {
    AppMenu(expanded, onDismiss) {
        if (archived) {
            MenuRow(Icons.unarchive, "恢复会话") { onDismiss(); actions.unarchive(row) }
        } else {
            MenuRow(Icons.pin, if (pinned) "取消置顶" else "置顶") { onDismiss(); actions.pin(row, !pinned) }
            MenuRow(Icons.edit, "重命名") { onDismiss(); actions.rename(row) }
            MenuRow(Icons.fork, "分叉一份") { onDismiss(); actions.fork(row) }
            MenuRow(Icons.archive, "归档") { onDismiss(); actions.archive(row) }
        }
        MenuRow(Icons.copy, "复制会话编号") { onDismiss(); actions.copyId(row) }
        if (owner != null) {
            Hairline(Modifier.padding(vertical = 4.dp))
            MenuRow(Icons.folderOpen, "管理项目「${owner.title.take(12)}」") { onDismiss(); actions.manageWorkspace(owner) }
        }
    }
}

/** Switch computers without leaving the current page first. */
@Composable
private fun HostSheet(state: UiState, onPick: (FfiHostSummary) -> Unit, onManageAll: () -> Unit, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    Sheet(onDismiss, title = "切换电脑") {
        Column(Modifier.padding(horizontal = 8.dp)) {
            state.hosts.sortedByDescending { it.online }.forEach { h ->
                val current = h.deviceId == state.host?.deviceId
                val d = h.attentionDigest
                val waiting = if (current) state.requests.size else (d?.pendingApprovals?.toInt() ?: 0) + (d?.pendingQuestions?.toInt() ?: 0)
                val running = if (current) state.sessions.count { it.running } else d?.runningSessions?.toInt() ?: 0
                PickRow(
                    title = h.name,
                    subtitle = when {
                        !h.online -> "不在线"
                        waiting > 0 -> "$waiting 项等你处理"
                        running > 0 -> "正在处理 $running 件事"
                        else -> "在线"
                    },
                    selected = current,
                    enabled = h.online || current,
                    icon = Icons.computer,
                    subtitleColor = if (h.online && waiting > 0) p.amber else p.text2,
                ) { if (current) onDismiss() else onPick(h) }
            }
        }
        Hairline(Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
        TextAction("查看全部电脑", onManageAll, Modifier.padding(start = 12.dp), color = p.text2, icon = Icons.devices)
    }
}

/** One project: where it sits in the list, common actions, and cleaning up. */
@Composable
internal fun WorkspaceActionSheet(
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
    val isPinned = pinIdx >= 0
    val isBottom = !isPinned && bottomIdx >= 0
    Sheet(onDismiss, title = workspace.title, subtitle = "${shortPath(workspace.path)} · $liveSessionCount 个会话") {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionTile(Icons.add, "新会话", Modifier.weight(1f), onClick = onNewSession)
                ActionTile(Icons.folderOpen, "看文件", Modifier.weight(1f), onClick = onBrowseFiles)
                ActionTile(Icons.pin, if (isPinned) "取消置顶" else "置顶", Modifier.weight(1f), color = if (isPinned) p.tint else p.cardHigh) {
                    onPinAction(if (isPinned) "unpin" else "pin")
                }
                ActionTile(if (isBottom) Icons.up else Icons.down, if (isBottom) "取消置底" else "置底", Modifier.weight(1f), color = if (isBottom) p.tint else p.cardHigh) {
                    onPinAction(if (isBottom) "unarchive" else "archive")
                }
            }
            RowGroup(color = p.cardHigh, inset = 52.dp) {
                if (isPinned && pinIdx > 0) row { ListRow("移到最顶", icon = Icons.up, value = "现在第 ${pinIdx + 1} 位", minHeight = 50.dp, onClick = { onPinAction("move-top") }) }
                if (isBottom && bottomIdx < bottomCount - 1) row { ListRow("移到最底", icon = Icons.down, minHeight = 50.dp, onClick = { onPinAction("move-bottom") }) }
                row { ListRow("重命名", icon = Icons.edit, minHeight = 50.dp, onClick = onRename) }
                row { ListRow("复制文件夹路径", icon = Icons.copy, minHeight = 50.dp, onClick = onCopyPath) }
            }
            RowGroup(color = p.cardHigh, inset = 52.dp, footer = "移除只是不再显示这个项目，电脑上的文件和历史会话都还在。") {
                row { ListRow("归档全部会话", icon = Icons.archive, minHeight = 50.dp, enabled = liveSessionCount > 0, onClick = onArchiveAllSessions) }
                row { ListRow("移除项目", icon = Icons.remove, minHeight = 50.dp, titleColor = p.danger, iconTint = p.danger, onClick = onRemove) }
            }
        }
    }
}
