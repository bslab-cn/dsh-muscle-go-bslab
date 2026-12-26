@file:OptIn(ExperimentalLayoutApi::class)

package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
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

/** Pick the folder and agent preset for a new session. */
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
    var ws by remember { mutableStateOf(workspaces.firstOrNull { it.id == initialWorkspace }?.id ?: workspaces.firstOrNull()?.id) }
    var preset by remember { mutableStateOf(presets.firstOrNull { it.isDefault }?.id) }
    var sandboxMode by remember(defaultFullAccess) {
        mutableStateOf(if (defaultFullAccess) "danger-full-access" else "workspace-write")
    }
    val sandboxOptions = remember {
        listOf(
            Triple("workspace-write", "工作区可写", "仅限当前工作区读写，跨文件夹访问会受限"),
            Triple("danger-full-access", "完全访问", "不限于当前工作区，支持跨文件夹检索与读写"),
            Triple("read-only", "只读沙箱", "仅允许读取文件，禁止修改"),
        )
    }
    var wsQuery by remember { mutableStateOf("") }
    val filteredWs = remember(workspaces, wsQuery) {
        if (wsQuery.isBlank()) workspaces
        else workspaces.filter { it.title.contains(wsQuery, ignoreCase = true) || it.path.contains(wsQuery, ignoreCase = true) }
    }
    Sheet(onDismiss) {
        SheetTitle("新建会话")
        if (workspaces.size > 4) {
            CompactSearchField(wsQuery, { wsQuery = it }, "搜索已有工作区…")
            Spacer(Modifier.height(6.dp))
        }
        Label("工作区")
        LazyColumn(Modifier.heightIn(max = 210.dp)) {
            items(filteredWs, key = { it.id }) { w ->
                OptionRow(w.title, shortPath(w.path), w.id == ws) { ws = w.id }
            }
            item {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 3.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onDismiss(); onAddWorkspace() }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.folderAdd, null, tint = p.accent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("添加工作区…", style = MaterialTheme.typography.titleMedium, color = p.accent)
                }
            }
        }
        if (presets.size > 1) {
            Spacer(Modifier.height(8.dp))
            Label("智能体预设")
            FlowRow(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                presets.forEach { pr -> Chip(presetDisplayName(pr), preset == pr.id, { preset = pr.id }) }
            }
            val selectedDesc = presets.firstOrNull { it.id == preset }?.let(::presetDisplayDesc)
            if (!selectedDesc.isNullOrBlank()) {
                Text(
                    selectedDesc,
                    style = MaterialTheme.typography.labelMedium,
                    color = p.muted,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Label("权限模式")
        FlowRow(
            Modifier.padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            sandboxOptions.forEach { (mode, label, _) ->
                Chip(label, sandboxMode == mode, { sandboxMode = mode })
            }
        }
        val selectedSandboxDesc = sandboxOptions.firstOrNull { it.first == sandboxMode }?.third
        if (!selectedSandboxDesc.isNullOrBlank()) {
            Text(
                selectedSandboxDesc,
                style = MaterialTheme.typography.labelMedium,
                color = p.muted,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        PrimaryButton("开始会话", enabled = ws != null) {
            ws?.let { onCreate(it, preset, sandboxMode) }
            onDismiss()
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = LocalPalette.current.muted, modifier = Modifier.padding(start = 24.dp, top = 4.dp, bottom = 4.dp))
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

    Sheet(onDismiss) {
        SheetTitle("选择文件夹")
        CompactSearchField(
            value = query,
            onChange = {
                query = it
                onSearch(it)
            },
            placeholder = "搜索电脑上的文件夹…",
        )
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Chip("主目录", false, { query = ""; onSearch(""); onOpen(null) })
            level.crumbs.forEachIndexed { i, c ->
                if (i > 0) Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.size(15.dp))
                Chip(c.name.ifEmpty { "/" }, !inSearch && i == level.crumbs.lastIndex, { query = ""; onSearch(""); onOpen(c.path) })
            }
        }
        Spacer(Modifier.height(6.dp))
        if (busy || searching) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = p.card)
        else Spacer(Modifier.height(2.dp))

        LazyColumn(Modifier.heightIn(min = 180.dp, max = 380.dp)) {
            if (inSearch) {
                items(searchResults, key = { "s-" + it.path }) { e ->
                    SearchFolderRow(
                        name = e.name,
                        path = shortPath(e.path),
                        onOpen = {
                            query = ""
                            onSearch("")
                            onOpen(e.path)
                        },
                        onPick = { onPick(e.path) },
                    )
                }
                if (searchResults.isEmpty() && !searching) {
                    item { EmptyHint("未找到匹配文件夹", "可先点上方路径进入父目录再搜") }
                }
            } else {
                level.parent?.let { up -> item(key = "up") { FolderRow(Icons.up, "上一级", null) { onOpen(up.path) } } }
                items(entries, key = { it.path }) { e -> FolderRow(Icons.folder, e.name, Icons.chevron) { onOpen(e.path) } }
                if (entries.isEmpty() && !busy && level.path.isNotEmpty()) {
                    item { EmptyHint("无子文件夹", "") }
                }
                if (level.truncated) {
                    item { Text("仅展示前一部分，可用上方搜索快速定位", style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.padding(16.dp)) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { showHidden = !showHidden }) { Text(if (showHidden) "隐藏 . 文件夹" else "显示隐藏文件夹", color = p.muted) }
            Box(Modifier.weight(1f))
            if (level.canCreate) TextButton(onClick = { naming = true }, enabled = !busy) { Text("新建文件夹", color = p.accent) }
        }
        PrimaryButton(if (level.path.isEmpty()) "选择文件夹" else "使用「${level.name}」", enabled = !busy && level.path.isNotEmpty()) {
            onPick(level.path)
        }
    }
    if (naming) {
        RenameDialog("", onCreateFolder, heading = "新建文件夹", label = "文件夹名称", action = "新建") { naming = false }
    }
}

@Composable
private fun CompactSearchField(value: String, onChange: (String) -> Unit, placeholder: String) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(p.cardHigh)
            .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.search, null, tint = p.muted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = p.muted)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = p.text),
                cursorBrush = SolidColor(p.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Icon(Icons.close, "清空", tint = p.muted, modifier = Modifier.size(16.dp).clickable { onChange("") })
        }
    }
}

@Composable
private fun SearchFolderRow(name: String, path: String, onOpen: () -> Unit, onPick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.folder, null, tint = p.accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(path, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Text(
            "使用",
            style = MaterialTheme.typography.labelMedium,
            color = p.accent,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(p.accent.copy(alpha = 0.14f))
                .clickable(onClick = onPick)
                .padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun FolderRow(icon: ImageVector, name: String, trailing: ImageVector?, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(p.accent.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = p.accent, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text(name, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        trailing?.let { Icon(it, null, tint = p.muted, modifier = Modifier.size(17.dp)) }
    }
}
