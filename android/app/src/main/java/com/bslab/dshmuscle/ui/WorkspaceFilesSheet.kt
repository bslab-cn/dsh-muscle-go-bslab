@file:OptIn(ExperimentalMaterial3Api::class)

package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import com.bslab.dshmuscle.DownloadPostAction
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import android.graphics.Bitmap
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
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
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = LocalWindowLayout.current.sheetMaxWidthDp?.dp ?: BottomSheetDefaults.SheetMaxWidth,
        containerColor = p.card,
        contentColor = p.text,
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
            )
        } else {
            DirectoryListingPane(
                listState = listState,
                listing = listing,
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
            )
        }
    }
}

@Composable
private fun DirectoryListingPane(
    listState: LazyListState,
    listing: WorkspaceListing,
    busy: Boolean,
    onOpenDir: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onImportTheme: (String) -> Unit,
    onCite: (String) -> Unit,
) {
    val p = LocalPalette.current
    val cleanPath = listing.path.trim('/').takeUnless { it == "." }.orEmpty()
    val segments = if (cleanPath.isEmpty()) emptyList() else cleanPath.split('/')
    val parent = if (segments.size <= 1) "" else segments.dropLast(1).joinToString("/")

    Column(
        Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.82f)
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (cleanPath.isNotEmpty()) {
                IconButton(onClick = { onOpenDir(parent) }) {
                    Icon(Icons.up, "上级目录", tint = p.text)
                }
            }
            Column(Modifier.weight(1f)) {
                Text("工作区文件", style = MaterialTheme.typography.titleMedium, color = p.text)
                Text(
                    if (cleanPath.isEmpty()) "根目录" else cleanPath,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono),
                    color = p.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { onOpenDir(cleanPath) }) {
                Icon(Icons.refresh, "刷新", tint = p.muted)
            }
        }

        // Breadcrumbs
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BreadcrumbPill("根目录", active = segments.isEmpty()) { onOpenDir("") }
            segments.forEachIndexed { idx, seg ->
                Text("/", color = p.muted, style = MaterialTheme.typography.labelMedium)
                val target = segments.take(idx + 1).joinToString("/")
                BreadcrumbPill(seg, active = idx == segments.lastIndex) { onOpenDir(target) }
            }
        }

        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = p.card)
        else HorizontalDivider(color = p.stroke)

        if (listing.entries.isEmpty() && !busy) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                EmptyHint("空目录", "这个文件夹里目前没有文件")
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(listing.entries, key = { (if (it.isDir) "d:" else "f:") + it.name }) { entry ->
                    val childPath = if (cleanPath.isEmpty()) entry.name else "$cleanPath/${entry.name}"
                    WorkspaceEntryRow(
                        entry = entry,
                        onOpen = { if (entry.isDir) onOpenDir(childPath) else onOpenFile(childPath) },
                        onImportTheme = if (!entry.isDir && entry.name.lowercase().endsWith(".zip")) {
                            { onImportTheme(childPath) }
                        } else null,
                        onCite = { onCite(childPath) },
                    )
                }
                if (listing.truncated) {
                    item(key = "trunc") {
                        Text(
                            "文件较多，仅展示前一部分",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BreadcrumbPill(label: String, active: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = if (active) p.accent else p.muted,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) p.accent.copy(alpha = 0.14f) else p.cardHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun WorkspaceEntryRow(
    entry: WorkspaceEntry,
    onOpen: () -> Unit,
    onImportTheme: (() -> Unit)? = null,
    onCite: () -> Unit,
) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.cardHigh.copy(alpha = 0.65f))
            .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (entry.isDir) Icons.folder else Icons.file,
            null,
            tint = if (entry.isDir) p.accent else p.muted,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!entry.isDir && entry.size != null) {
                Text(formatFileSize(entry.size), style = MaterialTheme.typography.labelMedium, color = p.muted)
            }
        }
        if (onImportTheme != null) {
            Text(
                "载入主题",
                style = MaterialTheme.typography.labelMedium,
                color = p.mint,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.mint.copy(alpha = 0.14f))
                    .clickable(onClick = onImportTheme)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            "@引用",
            style = MaterialTheme.typography.labelMedium,
            color = p.accent,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(p.accent.copy(alpha = 0.12f))
                .clickable(onClick = onCite)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        if (entry.isDir) {
            Spacer(Modifier.width(4.dp))
            Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.size(18.dp))
        }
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
    Box(
        Modifier
            .fillMaxSize()
            .background(p.card)
            .statusBarsPadding(),
    ) {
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
            downloadLabel = "用其他应用打开",
            fullScreen = true,
        )
    }
}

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
    backLabel: String = "返回目录",
    downloadLabel: String = "下载打开",
    fullScreen: Boolean = false,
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

    Column(
        Modifier
            .fillMaxWidth()
            .let { if (fullScreen) it.fillMaxSize() else it.fillMaxHeight(0.86f) }
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Icons.back, backLabel, tint = p.text) }
            Column(Modifier.weight(1f)) {
                Text(file.path.substringAfterLast('/'), style = MaterialTheme.typography.titleMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val meta = listOfNotNull(
                    if (file.lines > 0) "${file.lines} 行" else null,
                    formatFileSize(file.bytes).ifEmpty { null },
                ).joinToString(" · ")
                if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.labelMedium, color = p.muted)
            }
            if (isMarkdown) {
                Text(
                    if (renderMarkdown) "源码" else "排版",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(p.accent.copy(alpha = 0.14f))
                        .clickable { renderMarkdown = !renderMarkdown }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                )
            }
            Text(
                "🖊️圈批",
                style = MaterialTheme.typography.labelMedium,
                color = androidx.compose.ui.graphics.Color.White,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(androidx.compose.ui.graphics.Color(0xFFE53935))
                    .clickable {
                        val bmp = captureViewToBitmap(hostView)
                        if (bmp != null) {
                            annotBitmap = bmp
                        } else {
                            annotHost.onToast("当前视图暂无法截屏圈批")
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            )
            IconButton(onClick = onDownload) { Icon(Icons.down, downloadLabel, tint = p.text) }
            IconButton(onClick = {
                clipboard.setText(AnnotatedString(file.text))
                onCopied()
            }) { Icon(Icons.copy, "复制内容", tint = p.text) }
            Button(
                onClick = onCite,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
            ) { Text("@引用", style = MaterialTheme.typography.labelMedium) }
        }

        if (onShareWeChat != null || onShareQQ != null || onShare != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onShareWeChat != null) {
                    Text(
                        "微信转发",
                        style = MaterialTheme.typography.labelMedium,
                        color = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(androidx.compose.ui.graphics.Color(0xFF07C160))
                            .clickable(onClick = onShareWeChat)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
                if (onShareQQ != null) {
                    Text(
                        "QQ 转发",
                        style = MaterialTheme.typography.labelMedium,
                        color = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(androidx.compose.ui.graphics.Color(0xFF12B7F5))
                            .clickable(onClick = onShareQQ)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
                if (onShare != null) {
                    Text(
                        "更多分享",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.text,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(p.cardHigh)
                            .border(1.dp, p.stroke, RoundedCornerShape(8.dp))
                            .clickable(onClick = onShare)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }

        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = p.card)
        else HorizontalDivider(color = p.stroke)

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(12.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (renderMarkdown) p.card else p.code),
        ) {
            if (file.text.isEmpty() && !busy) {
                Text(
                    "（空文件）",
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.muted,
                    modifier = Modifier.padding(12.dp),
                )
            } else if (renderMarkdown) {
                LazyMarkdown(
                    text = file.text,
                    color = p.text,
                    contentPadding = PaddingValues(12.dp),
                    onCopied = onCopied,
                )
            } else {
                val rawChunks = remember(file.text) {
                    file.text.lines().chunked(40).map { it.joinToString("\n") }
                }
                val hScroll = rememberScrollState()
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                ) {
                    itemsIndexed(rawChunks, key = { idx, _ -> idx }) { idx, chunk ->
                        StylusSourceCodeChunk(
                            text = chunk,
                            sourcePath = file.path,
                            lineBase = idx * 40 + 1,
                            hScroll = hScroll,
                        )
                    }
                }
            }
        }

        if (!file.eof) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                OutlinedButton(
                    onClick = onLoadMore,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) { Text(if (busy) "加载中…" else "加载后续内容", color = p.accent) }
            }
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
        fontSize = 12.sp,
        lineHeight = 18.sp,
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
