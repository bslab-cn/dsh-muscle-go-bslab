package com.bslab.dshmuscle.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.ChatItem
import com.bslab.dshmuscle.data.isImagePath
import com.bslab.dshmuscle.data.isVideoPath

enum class ArtifactCategory(val label: String) {
    All("全部"),
    Apk("安装包"),
    Video("视频"),
    Image("图片"),
    Doc("文档"),
    Other("其他"),
}

data class SessionArtifact(
    val title: String,
    val path: String,
    val category: ArtifactCategory,
    val actionLabel: String,
)

private val ARTIFACT_LINK_REGEX = Regex("""!?\[([^\]]+)]\((?:<([^>]+)>|([^)\s]+))\)""")

fun extractSessionArtifacts(rows: List<ChatItem>): List<SessionArtifact> {
    val byPath = LinkedHashMap<String, SessionArtifact>()

    fun add(rawPath: String, rawTitle: String?) {
        val clean = rawPath.trim()
            .removePrefix("file://")
            .substringBefore('#')
        if (!clean.startsWith("/") || clean.length <= 1) return
        val name = rawTitle?.trim()?.takeIf { it.isNotBlank() } ?: clean.substringAfterLast('/')
        val lower = clean.lowercase()
        val (cat, action) = when {
            lower.endsWith(".apk") -> ArtifactCategory.Apk to "下载安装"
            isVideoPath(lower) -> ArtifactCategory.Video to "播放"
            isImagePath(lower) -> ArtifactCategory.Image to "查看"
            lower.endsWith(".pdf") || lower.endsWith(".docx") || lower.endsWith(".doc") ||
                lower.endsWith(".xlsx") || lower.endsWith(".xls") || lower.endsWith(".pptx") ||
                lower.endsWith(".ppt") || lower.endsWith(".md") || lower.endsWith(".html") ||
                lower.endsWith(".txt") -> ArtifactCategory.Doc to "打开"
            else -> ArtifactCategory.Other to "打开"
        }
        // Keep the latest occurrence at the top by removing and re-inserting
        byPath.remove(clean)
        byPath[clean] = SessionArtifact(name, clean, cat, action)
    }

    for (item in rows) {
        when (item) {
            is ChatItem.Deliverable -> add(item.path, item.title)
            is ChatItem.Assistant -> {
                for (m in ARTIFACT_LINK_REGEX.findAll(item.text)) {
                    val label = m.groupValues[1]
                    val target = m.groupValues[2].ifEmpty { m.groupValues[3] }
                    if (target.startsWith("file://") || target.startsWith("/")) {
                        add(target, label)
                    }
                }
            }
            else -> Unit
        }
    }
    return byPath.values.toList().reversed()
}

@Composable
fun ArtifactsSheet(
    artifacts: List<SessionArtifact>,
    onOpenArtifact: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    var selected by remember { mutableStateOf(ArtifactCategory.All) }
    val cats = remember(artifacts) {
        val present = artifacts.map { it.category }.toSet()
        listOf(ArtifactCategory.All) + ArtifactCategory.entries.filter { it != ArtifactCategory.All && it in present }
    }
    val shown = remember(artifacts, selected) {
        if (selected == ArtifactCategory.All) artifacts else artifacts.filter { it.category == selected }
    }
    Sheet(onDismiss, title = "这个会话做出的文件", scroll = false) {
        if (cats.size > 2) {
            TextTabs(
                items = cats.map { cat -> cat to "${cat.label} ${if (cat == ArtifactCategory.All) artifacts.size else artifacts.count { it.category == cat }}" },
                selected = selected,
                onSelect = { selected = it },
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            )
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).padding(horizontal = 8.dp)) {
            if (shown.isEmpty()) {
                item { Text("还没有做出可以打开的文件。", style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)) }
            }
            items(shown, key = { it.path }) { item ->
                fun open() {
                    onDismiss()
                    onOpenArtifact(item.path)
                }
                Row(
                    Modifier.fillMaxWidth().clip(Radius.small).clickable { haptics?.tick(); open() }.heightIn(min = 56.dp).padding(start = 12.dp, end = 2.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(fileIcon(item.path), null, tint = p.accent, modifier = Modifier.size(23.dp))
                    Spacer(Modifier.width(13.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.titleSmall, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val file = item.path.substringAfterLast('/')
                        val folder = item.path.substringBeforeLast('/').substringAfterLast('/')
                        // A link may carry a friendlier title; the real file name must stay visible then.
                        val where = listOf(folder, file.takeIf { it != item.title }.orEmpty()).filter { it.isNotBlank() }.joinToString("/")
                        if (where.isNotBlank()) Text(where, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextAction(item.actionLabel, ::open)
                }
            }
        }
    }
}
