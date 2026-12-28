package com.bslab.dshmuscle.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.DownloadPostAction
import com.bslab.dshmuscle.data.DeliverableAnnotTarget
import com.bslab.dshmuscle.data.DeliverableKind
import com.bslab.dshmuscle.data.WorkspaceEntry
import com.bslab.dshmuscle.data.WorkspaceFileText
import com.bslab.dshmuscle.data.WorkspaceListing
import com.bslab.dshmuscle.data.formatFileSize

/**
 * In-session workspace file browser & text/code viewer.
 * Lets the user inspect files in the session's working directory and cite them (@path) into chat.
 */
@Composable
fun WorkspaceFilesSheet(
    listState: LazyListState,
    onShareFile: (String, DownloadPostAction) -> Unit,
    listing: WorkspaceListing,
    busy: Boolean,
    preview: WorkspaceFileText?,
    previewBusy: Boolean,
    onOpenDir: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onDownloadFile: (String, Boolean) -> Unit,
    onLoadMoreLines: () -> Unit,
    onClosePreview: () -> Unit,
    onCite: (String) -> Unit,
    onCopied: () -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val cleanPath = listing.path.trim('/').takeUnless { it == "." }.orEmpty()
    Sheet(
        onDismiss = onDismiss,
        title = if (preview == null) cleanPath.substringAfterLast('/').ifEmpty { "项目文件" } else null,
        scroll = false,
        headerAction = { IconBtn(Icons.refresh, "刷新", { onOpenDir(cleanPath) }, tint = p.text2, iconSize = 18.dp) },
    ) {
        if (preview != null) {
            FilePreviewPane(
                file = preview,
                busy = previewBusy,
                onBack = onClosePreview,
                onLoadMore = onLoadMoreLines,
                onDownload = { onDownloadFile(preview.path, false) },
                onShareWeChat = { onShareFile(preview.path, DownloadPostAction.WeChat) },
                onShareQQ = { onShareFile(preview.path, DownloadPostAction.QQ) },
                onShare = { onShareFile(preview.path, DownloadPostAction.Share) },
                onCite = {
                    onCite("@${preview.path} ")
                    onDismiss()
                },
                onCopied = onCopied,
                modifier = Modifier.fillMaxWidth().fillMaxHeight(),
            )
        } else {
            DirectoryListing(
                listState = listState,
                listing = listing,
                cleanPath = cleanPath,
                busy = busy,
                onOpenDir = onOpenDir,
                onOpenFile = onOpenFile,
                onImportTheme = {
                    onDownloadFile(it, true)
                    onDismiss()
                },
                onCite = {
                    onCite("@$it ")
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth().fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun DirectoryListing(
    listState: LazyListState,
    listing: WorkspaceListing,
    cleanPath: String,
    busy: Boolean,
    onOpenDir: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onImportTheme: (String) -> Unit,
    onCite: (String) -> Unit,
    modifier: Modifier,
) {
    val p = LocalPalette.current
    val segments = if (cleanPath.isEmpty()) emptyList() else cleanPath.split('/')
    Column(modifier) {
        if (segments.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                TextAction("项目文件", { onOpenDir("") }, color = p.text2)
                segments.forEachIndexed { idx, seg ->
                    Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.size(14.dp))
                    TextAction(seg, { onOpenDir(segments.take(idx + 1).joinToString("/")) }, color = if (idx == segments.lastIndex) p.text else p.text2)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = Color.Transparent)
        }
        LazyColumn(state = listState, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            if (segments.isNotEmpty()) {
                item(key = "up") { EntryRow(Icons.up, "上一级", null, p.text2, { onOpenDir(segments.dropLast(1).joinToString("/")) }) {} }
            }
            items(listing.entries, key = { (if (it.isDir) "d:" else "f:") + it.name }) { entry ->
                val childPath = if (cleanPath.isEmpty()) entry.name else "$cleanPath/${entry.name}"
                FileEntry(
                    entry = entry,
                    onOpen = { if (entry.isDir) onOpenDir(childPath) else onOpenFile(childPath) },
                    onImportTheme = if (!entry.isDir && entry.name.lowercase().endsWith(".zip")) ({ onImportTheme(childPath) }) else null,
                    onCite = { onCite(childPath) },
                )
            }
            if (listing.entries.isEmpty() && !busy) item(key = "empty") { Note("这个文件夹是空的") }
            if (listing.truncated) item(key = "trunc") { Note("文件太多，只列出前一部分") }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = LocalPalette.current.muted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp))
}

@Composable
private fun EntryRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    name: String,
    size: String?,
    tint: Color,
    onOpen: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(
        Modifier.fillMaxWidth().clip(Radius.small).clickable { haptics?.tick(); onOpen() }.heightIn(min = 52.dp).padding(start = 12.dp, end = 2.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(23.dp))
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Normal, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (size != null) Text(size, style = MaterialTheme.typography.labelMedium, color = p.muted)
        }
        trailing()
    }
}

@Composable
private fun FileEntry(entry: WorkspaceEntry, onOpen: () -> Unit, onImportTheme: (() -> Unit)?, onCite: () -> Unit) {
    val p = LocalPalette.current
    EntryRow(
        icon = if (entry.isDir) Icons.folder else fileIcon(entry.name),
        name = entry.name,
        size = entry.size?.takeIf { !entry.isDir }?.let { formatFileSize(it) },
        tint = if (entry.isDir) p.accent else p.text2,
        onOpen = onOpen,
    ) {
        if (onImportTheme != null) TextAction("换上主题", onImportTheme)
        TextAction("引用", onCite, color = p.text2)
    }
}

/** Full-screen built-in reader for text/Markdown files (free from ModalBottomSheet scroll conflicts). */
@Composable
fun TextPreviewOverlay(
    file: WorkspaceFileText,
    onLoadMore: () -> Unit,
    onShareWeChat: (() -> Unit)? = null,
    onShareQQ: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onOpenExternal: () -> Unit,
    onCite: (String) -> Unit,
    onCopied: () -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    Box(Modifier.fillMaxSize().background(p.ink).statusBarsPadding().navigationBarsPadding()) {
        FilePreviewPane(
            file = file,
            busy = false,
            onBack = onDismiss,
            onLoadMore = onLoadMore,
            onDownload = onOpenExternal,
            onShareWeChat = onShareWeChat,
            onShareQQ = onShareQQ,
            onShare = onShare,
            onCite = {
                onCite("@${file.path} ")
                onDismiss()
            },
            onCopied = onCopied,
            backLabel = "关闭",
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** The name gets the whole top line; everything you can do with the file sits at the bottom. */
@Composable
private fun FilePreviewPane(
    file: WorkspaceFileText,
    busy: Boolean,
    onBack: () -> Unit,
    onLoadMore: () -> Unit,
    onDownload: () -> Unit,
    onShareWeChat: (() -> Unit)? = null,
    onShareQQ: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onCite: () -> Unit,
    onCopied: () -> Unit,
    backLabel: String = "返回文件夹",
    modifier: Modifier,
) {
    val p = LocalPalette.current
    val clipboard = LocalClipboardManager.current
    val hostView = LocalView.current
    val annotHost = LocalDeliverableAnnotHost.current
    val isMarkdown = remember(file.path) {
        val lower = file.path.lowercase()
        lower.endsWith(".md") || lower.endsWith(".markdown")
    }
    var renderMarkdown by remember(file.path) { mutableStateOf(isMarkdown) }
    var annotBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var sharing by remember { mutableStateOf(false) }

    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 2.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.back, backLabel, onBack, size = 46.dp, iconSize = 23.dp)
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(file.path.substringAfterLast('/'), style = MaterialTheme.typography.titleMedium, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val meta = listOfNotNull(
                    if (file.lines > 0) "${file.lines} 行" else null,
                    formatFileSize(file.bytes).ifEmpty { null },
                ).joinToString(" · ")
                if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.labelMedium, color = p.muted)
            }
            if (isMarkdown) TextAction(if (renderMarkdown) "看源码" else "看排版", { renderMarkdown = !renderMarkdown })
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = Color.Transparent)
        }

        val more: @Composable () -> Unit = {
            if (!file.eof) TextAction(if (busy) "加载中" else "继续加载后面的内容", onLoadMore, Modifier.fillMaxWidth().padding(vertical = 8.dp), enabled = !busy)
        }
        Box(Modifier.weight(1f).fillMaxWidth().fadeEdges(bottom = 16.dp)) {
            if (file.text.isEmpty() && !busy) {
                Text("这是一个空文件", style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(20.dp))
            } else if (renderMarkdown) {
                LazyMarkdown(
                    text = file.text,
                    color = p.text,
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
                    onCopied = onCopied,
                    footer = more,
                )
            } else {
                val rawChunks = remember(file.text) {
                    file.text.lines().chunked(40).map { it.joinToString("\n") }
                }
                val hScroll = rememberScrollState()
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp).clip(Radius.medium).background(p.code),
                    contentPadding = PaddingValues(14.dp),
                ) {
                    itemsIndexed(rawChunks, key = { idx, _ -> idx }) { idx, chunk ->
                        StylusSourceCodeChunk(
                            text = chunk,
                            sourcePath = file.path,
                            lineBase = idx * 40 + 1,
                            hScroll = hScroll,
                        )
                    }
                    item(key = "more") { more() }
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Tool(Icons.pen, "圈批", Modifier.weight(1f)) {
                val bmp = captureViewToBitmap(hostView)
                if (bmp != null) annotBitmap = bmp else annotHost.onToast("当前视图暂无法截屏圈批")
            }
            Tool(Icons.copy, "复制", Modifier.weight(1f)) {
                clipboard.setText(AnnotatedString(file.text))
                onCopied()
            }
            Box(Modifier.weight(1f)) {
                Tool(Icons.share, "发送", Modifier.fillMaxWidth()) { sharing = true }
                AppMenu(sharing, { sharing = false }) {
                    if (onShareWeChat != null) MenuRow(Icons.chat, "发到微信") { sharing = false; onShareWeChat() }
                    if (onShareQQ != null) MenuRow(Icons.chat, "发到 QQ") { sharing = false; onShareQQ() }
                    if (onShare != null) MenuRow(Icons.share, "其他应用") { sharing = false; onShare() }
                }
            }
            Tool(Icons.external, "打开", Modifier.weight(1f), onClick = onDownload)
            Spacer(Modifier.width(8.dp))
            SoftButton("引用到对话", onCite, tone = Tone.Primary, height = 46.dp)
        }
    }

    annotBitmap?.let { bmp ->
        DeliverableAnnotateOverlay(
            bitmap = bmp,
            target = DeliverableAnnotTarget(
                kind = DeliverableKind.fromPath(file.path),
                displayName = file.path.substringAfterLast('/'),
                remotePath = file.path,
            ),
            onClose = { annotBitmap = null },
            onCloseAllToChat = {
                annotBitmap = null
                onBack()
            },
        )
    }
}

@Composable
private fun StylusSourceCodeChunk(
    text: String,
    sourcePath: String,
    lineBase: Int,
    hScroll: androidx.compose.foundation.ScrollState,
) {
    val p = LocalPalette.current
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    var highlightRange by remember { mutableStateOf<IntRange?>(null) }
    Text(
        text = text,
        fontFamily = Mono,
        fontSize = 12.5.fsp,
        lineHeight = 19.fsp,
        color = p.text,
        softWrap = false,
        onTextLayout = { layoutResult = it },
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(hScroll)
            .drawStylusHighlight(layoutResult, highlightRange)
            .stylusTextHighlight(
                textProvider = { text },
                layoutProvider = { layoutResult },
                wholeLinesOnly = true,
                lineNumberBase = lineBase,
                sourcePathForLines = sourcePath,
                onHighlightRangeChanged = { highlightRange = it },
            ),
    )
}
