package com.bslab.dshmuscle.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.Link
import com.bslab.dshmuscle.R
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.CommandCenterModel
import com.bslab.dshmuscle.data.HostRequest
import com.bslab.dshmuscle.data.SessionRow
import com.bslab.dshmuscle.data.Workspace
import java.util.Calendar

internal fun greeting(hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): String = when (hour) {
    in 5..10 -> "早上好"
    in 11..13 -> "中午好"
    in 14..18 -> "下午好"
    else -> "晚上好"
}

/** The project a first message goes to: the last one used, else the one with the newest conversation. */
internal fun homeWorkspace(ordered: List<Workspace>, lastUsedId: String?, sessions: List<SessionRow>): Workspace? {
    ordered.firstOrNull { it.id == lastUsedId }?.let { return it }
    val newest = sessions.sortedByDescending { it.updatedAt }.firstNotNullOfOrNull { row -> ordered.firstOrNull { row.id in it.sessionIds } }
    return newest ?: ordered.firstOrNull()
}

/** Landing page: what waits for you, what happened lately, and a box to hand out new work right away. */
@Composable
internal fun HomeScreen(
    state: UiState,
    vm: AppViewModel,
    live: List<SessionRow>,
    pinnedIds: Set<String>,
    pending: Map<String, List<HostRequest>>,
    actions: SessionActions,
    sidebarPinned: Boolean,
    besideSidebar: Boolean,
    onOpenDrawer: () -> Unit,
    onNewWithOptions: (Workspace?) -> Unit,
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val haptics = LocalHaptics.current
    val density = LocalDensity.current
    val ws = state.workspaces
    val ordered = ws.orderedItems
    val waiting = rememberCommandCenterSnapshot(state)
    val waitingIds = remember(waiting) {
        (waiting.approvals.map { it.sessionId } + waiting.questions.map { it.sessionId } + waiting.choices.map { it.sessionId }).toSet()
    }
    val running = live.count { it.running }
    val recent = remember(live, waitingIds) {
        live.filter { it.id !in waitingIds }
            .sortedWith(compareByDescending<SessionRow> { it.running }.thenByDescending { it.updatedAt })
            .take(8)
    }
    val wallpaper = LocalBackdropMedia.current != null
    // The status bar runs over the light sidebar and the dark picture at once and can only have one icon
    // colour. Next to a sidebar the picture therefore becomes a card below the status bar.
    val card = besideSidebar && !wallpaper
    val heroHeight: Dp = when {
        layout.isCompactHeight -> if (card) 92.dp else 108.dp
        wallpaper -> 190.dp
        card -> (layout.heightDp * 0.29f).coerceIn(190f, 270f).dp
        else -> (layout.heightDp * 0.335f).coerceIn(236f, 320f).dp
    }
    val list = rememberLazyListState()
    // The bar turns solid once the text at the foot of the picture would slide under it.
    val barPx = with(density) { (heroHeight - if (card) 54.dp else 96.dp).coerceAtLeast(12.dp).toPx() }
    val pastHero by remember(barPx) { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > barPx } }
    LightStatusBarIcons(active = !wallpaper && !pastHero && !card)

    var pickingProject by remember { mutableStateOf(false) }
    var chosenId by remember(state.host?.deviceId) { mutableStateOf<String?>(null) }
    val target = homeWorkspace(ordered, chosenId ?: state.lastWorkspaceId, live)

    val recentRow: @Composable (SessionRow) -> Unit = { row ->
        RecentRow(
            row = row,
            folder = ws.owner(row.id)?.title ?: row.cwd?.substringAfterLast('/'),
            pinned = row.id in pinnedIds,
            unread = CommandCenterModel.isSessionUnread(row, false, false, state.seenSeeded, state.seenSessionAt),
            waiting = pending[row.id]?.size ?: 0,
            owner = ws.owner(row.id),
            actions = actions,
        )
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = list, contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.fillMaxSize().fadeEdges(bottom = 20.dp)) {
                item(key = "hero") {
                    Hero(
                        height = heroHeight,
                        wallpaper = wallpaper,
                        card = card,
                        state = state,
                        running = running,
                        scrollPx = { if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else 0f },
                        onRetry = vm::retryLink,
                    )
                }
                state.linkNote?.let { note ->
                    item(key = "note") {
                        HomeWidth { Text(note, style = MaterialTheme.typography.bodySmall, color = p.amber, modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 10.dp)) }
                    }
                }
                if (waiting.pendingActionCount > 0) {
                    item(key = "waiting") {
                        HomeWidth {
                            WaitingCard(waiting.headline, waiting.waitingTitles.joinToString("、")) {
                                // One place to answer: go straight there. Several: show them side by side.
                                val only = waitingIds.singleOrNull()
                                val row = only?.let { id -> live.firstOrNull { it.id == id } }
                                if (row != null) vm.openChat(row) else vm.openCommandCenter()
                            }
                        }
                    }
                }
                if (state.relaySnapshot.installed && state.relaySnapshot.counts.totalActive > 0) {
                    item(key = "relay-summary") {
                        val rc = state.relaySnapshot.counts
                        val title = if (rc.overdueCount > 0) {
                            "跨会话待办 · ${rc.totalActive} 项（${rc.overdueCount} 项到期）"
                        } else {
                            "跨会话待办 · ${rc.totalActive} 项进行中"
                        }
                        val sub = state.relaySnapshot.tasks
                            .filter { it.bucket != "✅ 已完成" }
                            .take(2)
                            .joinToString(" / ") { it.title }
                        HomeWidth {
                            NoticeBar(
                                title = title,
                                body = sub.ifBlank { null },
                                tone = if (rc.overdueCount > 0) Tone.Wait else Tone.Soft,
                                icon = Icons.todoDone,
                                modifier = Modifier.padding(bottom = 10.dp),
                                onClick = vm::openRelay,
                            ) { TextAction("处理", vm::openRelay) }
                        }
                    }
                }
                state.availableUpdate?.let { release ->
                    item(key = "update") {
                        HomeWidth {
                            NoticeBar(
                                title = "新版本 ${release.tag} 可以更新",
                                tone = Tone.Soft,
                                icon = Icons.download,
                                modifier = Modifier.padding(bottom = 10.dp),
                                onClick = vm::openUpdateDialog,
                            ) { TextAction("看看", vm::openUpdateDialog) }
                        }
                    }
                }
                if (ws.loaded && ordered.isEmpty()) {
                    item(key = "first-project") {
                        HomeWidth {
                            Column(Modifier.padding(horizontal = 6.dp, vertical = 10.dp)) {
                                Text("先选一个项目文件夹", style = MaterialTheme.typography.titleLarge, color = p.text)
                                Text(
                                    "选电脑上的一个文件夹，之后就能让它在里面读写文件、跑命令。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = p.text2,
                                    modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
                                )
                                SoftButton("选择文件夹", { vm.browse() }, tone = Tone.Primary, icon = Icons.folderAdd)
                            }
                        }
                    }
                }
                if (recent.isNotEmpty() && wallpaper) {
                    // Over a wallpaper the list gets a ground of its own; plain pages need none.
                    item(key = "recent-panel") {
                        HomeWidth {
                            Column(Modifier.fillMaxWidth().panel(Radius.large).padding(horizontal = 8.dp, vertical = 8.dp)) {
                                Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    SectionLabel("最近", Modifier.weight(1f))
                                    TextAction("全部会话", onOpenDrawer)
                                }
                                recent.forEach { row -> key(row.id) { recentRow(row) } }
                            }
                        }
                    }
                } else if (recent.isNotEmpty()) {
                    item(key = "recent-title") {
                        HomeWidth {
                            Row(Modifier.fillMaxWidth().padding(start = 6.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                SectionLabel("最近", Modifier.weight(1f))
                                TextAction("全部会话", onOpenDrawer)
                            }
                        }
                    }
                    items(recent, key = { "home-" + it.id }) { row -> HomeWidth { recentRow(row) } }
                } else if (ws.loaded && ordered.isNotEmpty() && waiting.pendingActionCount == 0 && !state.busy) {
                    item(key = "empty") {
                        HomeWidth {
                            Column(Modifier.padding(horizontal = 6.dp, vertical = 14.dp)) {
                                Text("还没有会话", style = MaterialTheme.typography.titleMedium, color = p.text)
                                Text("在下面写一句话，电脑就开始干活。", style = MaterialTheme.typography.bodyMedium, color = p.text2, modifier = Modifier.padding(top = 3.dp))
                            }
                        }
                    }
                }
            }

            // Fixed bar: transparent over the picture, solid once the list has moved past it.
            Row(
                Modifier
                    .fillMaxWidth()
                    .let { if (pastHero && !wallpaper) it.background(p.ink) else it }
                    .statusBarsPadding()
                    .padding(top = if (card) 8.dp else 0.dp)
                    .height(if (layout.isCompactHeight) 46.dp else 52.dp)
                    .padding(horizontal = if (card) 18.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val tint = if (pastHero || wallpaper) p.text else Color(0xFFEAF4FA)
                IconBtn(Icons.menu, if (sidebarPinned) "收起或展开侧栏" else "打开侧栏", onOpenDrawer, tint = tint, size = 46.dp, iconSize = 23.dp)
                Text(
                    if (pastHero) state.host?.name.orEmpty() else "",
                    style = MaterialTheme.typography.titleMedium,
                    color = tint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                if (state.hostCapabilities.hasFreefallScreen) IconBtn(Icons.screen, "电脑副屏", vm::openRemoteScreen, tint = tint, size = 46.dp, iconSize = 23.dp)
            }
        }

        if (!(ws.loaded && ordered.isEmpty())) {
            HomeWidth(horizontal = 0.dp) {
                HomeComposer(state, vm, target, onPickProject = { pickingProject = true })
            }
        }
    }

    if (pickingProject) {
        ProjectSheet(
            workspaces = ordered,
            selectedId = target?.id,
            onPick = { chosenId = it.id; pickingProject = false; haptics?.tick() },
            onAdd = { pickingProject = false; vm.browse() },
            onOptions = { pickingProject = false; onNewWithOptions(target) },
            onDismiss = { pickingProject = false },
        )
    }
}

@Composable
private fun HomeWidth(horizontal: Dp = 14.dp, content: @Composable () -> Unit) {
    CenteredMaxWidth(LocalWindowLayout.current.contentMaxWidthDp) {
        Box(Modifier.fillMaxWidth().padding(horizontal = horizontal)) { content() }
    }
}

@Composable
private fun WaitingCard(title: String, body: String, onOpen: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(p.amberSoft)
            .clickable { haptics?.tick(); onOpen() }
            .padding(start = 18.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = p.amber)
            Text(body, style = MaterialTheme.typography.bodySmall, color = p.text2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        Text("去看看", style = MaterialTheme.typography.labelLarge, color = p.amber)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentRow(
    row: SessionRow,
    folder: String?,
    pinned: Boolean,
    unread: Boolean,
    waiting: Int,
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
                .clip(Radius.medium)
                .combinedClickable(
                    onClick = { actions.open(row) },
                    onLongClick = { haptics?.click(); menu = true },
                )
                .heightIn(min = 56.dp)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        row.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontSize = 16.fsp,
                        fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                        color = p.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (pinned) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.pin, "已置顶", tint = p.muted, modifier = Modifier.size(13.dp))
                    }
                }
                if (!folder.isNullOrBlank()) {
                    Text(folder, style = MaterialTheme.typography.labelMedium, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(12.dp))
            SessionStatus(row, waiting, unread)
        }
        SessionMenu(menu, row, pinned, archived = false, owner, actions) { menu = false }
    }
}

// ---- Header picture --------------------------------------------------------------------------

@Composable
private fun Hero(
    height: Dp,
    wallpaper: Boolean,
    card: Boolean,
    state: UiState,
    running: Int,
    scrollPx: () -> Float,
    onRetry: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val host = state.host?.name ?: "电脑"
    val onPicture = !wallpaper
    val main = if (onPicture) Color(0xFFEAF4FA) else p.text
    val soft = if (onPicture) Color(0xFFEAF4FA).copy(alpha = 0.78f) else p.text2
    val (text, dot) = when (state.link) {
        Link.Online -> (if (running > 0) "${host}正在处理 $running 件事" else "${host}已连接") to if (onPicture) Color(0xFF62D2C6) else p.mint
        Link.Connecting -> "正在连接$host" to Color(0xFFF0BA70)
        Link.Reconnecting -> "正在重连$host" to Color(0xFFF0BA70)
        Link.Offline -> "${host}已断开，点这里重连" to Color(0xFFFF929A)
    }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .let { if (card) it.statusBarsPadding().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 14.dp).clip(Radius.large) else it }
            .height(height)
            .let { if (onPicture) it.drawBehind { drawHeroLight(p.hero) } else it },
    ) {
        val compact = LocalWindowLayout.current.isCompactHeight
        if (onPicture && !compact) {
            val tail = minOf(maxWidth * 0.58f, height * 0.80f, 270.dp)
            WhaleTail(
                working = running > 0 && state.link == Link.Online,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = if (maxWidth > 600.dp) (-56).dp else (-14).dp, y = height * 0.16f)
                    .size(tail, tail * (700f / 724f))
                    .graphicsLayer {
                        val s = scrollPx()
                        translationY = s * 0.28f
                        alpha = (1f - s / size.height).coerceIn(0f, 1f)
                    },
            )
        }
        CenteredMaxWidth(LocalWindowLayout.current.contentMaxWidthDp, Modifier.align(Alignment.BottomCenter)) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = if (card) (if (compact) 12.dp else 24.dp) else if (onPicture) (if (compact) 30.dp else 44.dp) else 14.dp)) {
                if (!compact) Text(greeting(), style = MaterialTheme.typography.headlineMedium, color = main)
                Row(
                    Modifier.clip(Radius.small).clickable { haptics?.tick(); onRetry() }.padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Dot(dot, pulse = state.link == Link.Connecting || state.link == Link.Reconnecting, size = 7)
                    Spacer(Modifier.width(7.dp))
                    Text(text, style = MaterialTheme.typography.bodySmall, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (onPicture && !card) {
            // The page slides over the picture with rounded shoulders.
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(if (compact) 20.dp else 26.dp)
                    .background(p.ink, RoundedCornerShape(topStart = Radius.l, topEnd = Radius.l)),
            )
        }
    }
}

/** Light falling into deep water, slightly right of centre where the tail rises. */
internal fun DrawScope.drawHeroLight(stops: List<Color>) {
    drawRect(stops.last())
    val rx = size.width * 1.2f
    val ry = size.height * 0.92f
    val centre = Offset(size.width * 0.64f, size.height * 0.5f)
    scale(scaleX = rx / ry, scaleY = 1f, pivot = centre) {
        drawRect(
            brush = Brush.radialGradient(
                0f to stops[0],
                0.34f to stops[1],
                0.68f to stops[2],
                1f to stops[3],
                center = centre,
                radius = ry,
            ),
            topLeft = Offset(centre.x - size.width, 0f),
            size = Size(size.width * 2f, size.height),
        )
    }
}

/** The mark of the app. Rings spread on the water only while the computer is working. */
@Composable
internal fun WhaleTail(working: Boolean, modifier: Modifier = Modifier) {
    val still = rememberReducedMotion()
    val rings = if (working && !still && LocalMotionVisible.current) {
        val t = rememberInfiniteTransition(label = "tail")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(3600, easing = LinearEasing), RepeatMode.Restart), label = "rings")
    } else null
    Image(
        painter = painterResource(R.drawable.whale_tail),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier.drawWithContent {
            drawContent()
            val phase = rings?.value
            if (phase != null) {
                val centre = Offset(size.width * 0.5f, size.height * 0.822f)
                for (i in 0 until 2) {
                    val f = (phase + i * 0.5f) % 1f
                    val w = size.width * (0.17f + 0.30f * f)
                    val h = w * 0.25f
                    val fade = (1f - f) * (if (f < 0.15f) f / 0.15f else 1f)
                    drawOval(
                        color = Color.White.copy(alpha = 0.42f * fade),
                        topLeft = Offset(centre.x - w, centre.y - h),
                        size = Size(w * 2f, h * 2f),
                        style = Stroke(1.6.dp.toPx()),
                    )
                }
            }
        },
    )
}

// ---- First message ---------------------------------------------------------------------------

@Composable
private fun HomeComposer(state: UiState, vm: AppViewModel, target: Workspace?, onPickProject: () -> Unit) {
    val key = vm.homeDraftKey()
    val initial = remember(key) { vm.homeDraft(key) }
    val latestTarget by androidx.compose.runtime.rememberUpdatedState(target)
    val actions = remember(vm, key) {
        ComposerActions(
            onDraftChange = { vm.saveHomeDraft(key, it) },
            onConsumeInsert = vm::consumeInsert,
            onVoiceRecorded = vm::transcribeForHome,
            onSubmit = { text, images, _, _ -> vm.startConversation(latestTarget?.id, text, images) },
            onStop = {},
            onError = { vm.showError(it) },
        )
    }
    Composer(
        props = ComposerProps(
            sessionId = key,
            initialDraft = initial,
            pendingInsert = state.pendingInsert,
            running = false,
            enabled = state.link == Link.Online,
            commands = emptyList(),
            transcribingVoice = state.transcribingVoice,
            firstMessage = true,
            busy = state.startingConversation,
            placeholder = "想让电脑做什么？",
            images = remember(key) { vm.composerImages(key) },
        ),
        actions = actions,
        model = ComposerPick(target?.title ?: "选择项目", "项目：${target?.title ?: "未选择"}，点按更换", onPickProject),
        access = if (state.defaultFullAccess) ComposerAccess("完全访问", "权限：完全访问", warn = true, onPickProject) else null,
    )
}

/** Where the first message goes. */
@Composable
internal fun ProjectSheet(
    workspaces: List<Workspace>,
    selectedId: String?,
    onPick: (Workspace) -> Unit,
    onAdd: () -> Unit,
    onOptions: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    var query by remember { mutableStateOf("") }
    val shown = remember(workspaces, query) {
        if (query.isBlank()) workspaces else workspaces.filter { it.title.contains(query, true) || it.path.contains(query, true) }
    }
    Sheet(onDismiss, title = "在哪个项目里做", scroll = false) {
        if (workspaces.size > 7) {
            QuietField(query, { query = it }, "搜索项目", Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 6.dp))
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(horizontal = 8.dp)) {
            items(shown, key = { it.id }) { w ->
                PickRow(w.title, shortPath(w.path), w.id == selectedId) { onPick(w) }
            }
            if (shown.isEmpty()) {
                item { Text("没有匹配的项目", style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(16.dp)) }
            }
        }
        Hairline(Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextAction("添加文件夹", onAdd, icon = Icons.folderAdd)
            if (onOptions != null) TextAction("更多选项", onOptions, icon = Icons.settings, color = p.text2)
        }
    }
}
