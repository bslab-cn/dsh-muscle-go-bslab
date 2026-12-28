package com.bslab.dshmuscle.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.DirEntry
import com.bslab.dshmuscle.data.DirLevel
import com.bslab.dshmuscle.data.Preset
import com.bslab.dshmuscle.data.Workspace

/** Shortens a host path for display: the home folder becomes "~". */
fun shortPath(path: String, home: String? = null): String {
    val h = home?.takeIf { it.isNotEmpty() } ?: Regex("^(/Users/[^/]+|/home/[^/]+)").find(path)?.value
    return if (h != null && path.startsWith(h)) "~" + path.removePrefix(h) else path
}

/** Project, agent and permission for a new conversation. One scrolling page with a fixed start button. */
@Composable
fun NewSessionSheet(
    workspaces: List<Workspace>,
    initialWorkspace: String?,
    presets: List<Preset>,
    defaultFullAccess: Boolean = false,
    onCreate: (workspaceId: String, preset: String?, sandboxMode: String) -> Unit,
    onAddWorkspace: () -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val initial = remember { workspaces.firstOrNull { it.id == initialWorkspace } ?: workspaces.firstOrNull() }
    var ws by remember { mutableStateOf(initial?.id) }
    var preset by remember { mutableStateOf(presets.firstOrNull { it.isDefault }?.id) }
    var sandboxMode by remember(defaultFullAccess) {
        mutableStateOf(if (defaultFullAccess) "danger-full-access" else "workspace-write")
    }
    var picking by remember { mutableStateOf(false) }
    val sandboxOptions = remember {
        listOf(
            Triple("read-only", "只读", "只能看文件，不能改"),
            Triple("workspace-write", "工作区", "只能改这个项目里的文件"),
            Triple("danger-full-access", "完全访问", "可以读写电脑上任何位置"),
        )
    }
    val selected = workspaces.firstOrNull { it.id == ws }

    Sheet(
        onDismiss,
        title = "新会话",
        footer = {
            SoftButton(
                "开始",
                {
                    ws?.let { onCreate(it, preset, sandboxMode) }
                    onDismiss()
                },
                Modifier.fillMaxWidth(),
                tone = Tone.Primary,
                enabled = ws != null,
            )
        },
    ) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            RowGroup(title = "项目", color = p.cardHigh) {
                row {
                    ListRow(
                        selected?.title ?: "选择项目",
                        icon = Icons.folder,
                        subtitle = selected?.let { shortPath(it.path) },
                        subtitleLines = 1,
                        value = "更换",
                        valueColor = p.accent,
                        onClick = { picking = true },
                    )
                }
            }
            if (presets.size > 1) {
                RowGroup(
                    title = "智能体",
                    color = p.cardHigh,
                    footer = presets.firstOrNull { it.id == preset }?.let(::presetDisplayDesc),
                ) {
                    row {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            presets.forEach { pr ->
                                SoftButton(
                                    presetDisplayName(pr),
                                    { preset = pr.id },
                                    tone = if (preset == pr.id) Tone.Primary else Tone.Neutral,
                                    height = 40.dp,
                                )
                            }
                        }
                    }
                }
            }
            Column {
                SectionLabel("权限", Modifier.padding(start = 6.dp, bottom = 8.dp))
                SegmentedBar(
                    items = sandboxOptions,
                    selected = sandboxOptions.first { it.first == sandboxMode },
                    label = { it.second },
                    onSelect = { sandboxMode = it.first },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    sandboxOptions.first { it.first == sandboxMode }.third,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (sandboxMode == "danger-full-access") p.amber else p.muted,
                    modifier = Modifier.padding(start = 6.dp, top = 8.dp),
                )
            }
        }
    }
    if (picking) {
        ProjectSheet(
            workspaces = workspaces,
            selectedId = ws,
            onPick = { ws = it.id; picking = false },
            onAdd = { picking = false; onDismiss(); onAddWorkspace() },
            onOptions = null,
            onDismiss = { picking = false },
        )
    }
}

/** Browses and searches folders on the computer and registers one as a workspace. */
@Composable
fun DirectorySheet(
    level: DirLevel,
    busy: Boolean,
    searchResults: List<DirEntry>,
    searching: Boolean,
    onSearch: (String) -> Unit,
    onOpen: (String?) -> Unit,
    onCreateFolder: (String) -> Unit,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    var showHidden by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val entries = level.entries.filter { showHidden || !it.hidden }
    val inSearch = query.isNotBlank()

    fun open(path: String?) {
        query = ""
        onSearch("")
        onOpen(path)
    }

    Sheet(
        onDismiss,
        title = "选一个电脑文件夹",
        scroll = false,
        footer = {
            SoftButton(
                if (level.path.isEmpty()) "先进入一个文件夹" else "用「${level.name}」",
                { onPick(level.path) },
                Modifier.fillMaxWidth(),
                tone = Tone.Primary,
                enabled = !busy && level.path.isNotEmpty(),
            )
        },
    ) {
        QuietField(
            query,
            {
                query = it
                onSearch(it)
            },
            "搜索电脑上的文件夹",
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextAction("主目录", { open(null) }, color = p.text2)
            level.crumbs.forEachIndexed { i, c ->
                Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.size(14.dp))
                val here = !inSearch && i == level.crumbs.lastIndex
                TextAction(c.name.ifEmpty { "/" }, { open(c.path) }, color = if (here) p.text else p.text2)
            }
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (busy || searching) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = p.card)
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 120.dp, max = 420.dp).padding(horizontal = 8.dp)) {
            if (inSearch) {
                items(searchResults, key = { "s-" + it.path }) { e ->
                    FolderRow(Icons.folder, e.name, shortPath(e.path), { open(e.path) }) { TextAction("就用它", { onPick(e.path) }) }
                }
                if (searchResults.isEmpty() && !searching) {
                    item { Hint("没有找到，可以先进入上一级文件夹再搜") }
                }
            } else {
                level.parent?.let { up -> item(key = "up") { FolderRow(Icons.up, "上一级", null, { open(up.path) }) {} } }
                items(entries, key = { it.path }) { e ->
                    FolderRow(Icons.folder, e.name, null, { onOpen(e.path) }) { Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.padding(end = 8.dp).size(17.dp)) }
                }
                if (entries.isEmpty() && !busy && level.path.isNotEmpty()) item { Hint("里面没有子文件夹") }
                if (level.truncated) item { Hint("文件夹太多，只列出前一部分，可以用上面的搜索") }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextAction(if (showHidden) "不看隐藏文件夹" else "显示隐藏文件夹", { showHidden = !showHidden }, color = p.text2)
            if (level.canCreate) TextAction("新建文件夹", { naming = true }, enabled = !busy)
        }
    }
    if (naming) {
        RenameDialog("", onCreateFolder, heading = "新建文件夹", label = "文件夹名称", action = "新建") { naming = false }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = LocalPalette.current.muted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp))
}

@Composable
private fun FolderRow(icon: ImageVector, name: String, path: String?, onOpen: () -> Unit, trailing: @Composable () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clip(Radius.small).clickable(onClick = onOpen).heightIn(min = 46.dp).padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = p.accent, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Normal, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (path != null) Text(path, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}
