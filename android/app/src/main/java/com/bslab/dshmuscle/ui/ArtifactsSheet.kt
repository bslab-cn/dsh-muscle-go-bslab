@file:OptIn(ExperimentalMaterial3Api::class)

package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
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

    val availableCats = remember(artifacts) {
        val present = artifacts.map { it.category }.toSet()
        listOf(ArtifactCategory.All) + ArtifactCategory.entries.filter { it != ArtifactCategory.All && it in present }
    }
    val filtered = remember(artifacts, selected) {
        if (selected == ArtifactCategory.All) artifacts else artifacts.filter { it.category == selected }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = LocalWindowLayout.current.sheetMaxWidthDp?.dp ?: BottomSheetDefaults.SheetMaxWidth,
        containerColor = p.card,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text("本会话产出物", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = p.text)
                    Text("共 ${artifacts.size} 个文件 · 按最新排序", style = MaterialTheme.typography.labelSmall, color = p.muted)
                }
            }

            if (availableCats.size > 2) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    availableCats.forEach { cat ->
                        val active = cat == selected
                        val count = if (cat == ArtifactCategory.All) artifacts.size else artifacts.count { it.category == cat }
                        Text(
                            "${cat.label} $count",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) p.ink else p.muted,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) p.accent else p.cardHigh)
                                .clickable { haptics?.tick(); selected = cat }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            if (filtered.isEmpty()) {
                Box(
                    Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("当前会话还没有生成可打开的文件或成品", style = MaterialTheme.typography.bodyMedium, color = p.muted)
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 460.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(filtered, key = { it.path }) { item ->
                        val icon = when (item.category) {
                            ArtifactCategory.Image -> Icons.image
                            ArtifactCategory.Video -> Icons.video
                            else -> Icons.file
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(p.cardHigh)
                                .border(0.75.dp, p.stroke, RoundedCornerShape(12.dp))
                                .clickable {
                                    haptics?.click()
                                    onDismiss()
                                    onOpenArtifact(item.path)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(icon, null, tint = p.accent, modifier = Modifier.size(20.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    item.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = p.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    item.path.substringAfterLast('/').let { base ->
                                        val parent = item.path.substringBeforeLast('/').substringAfterLast('/')
                                        if (parent.isNotBlank() && parent != base) "$parent/$base" else base
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = p.muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                item.actionLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = p.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(p.accent.copy(alpha = 0.14f))
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}
