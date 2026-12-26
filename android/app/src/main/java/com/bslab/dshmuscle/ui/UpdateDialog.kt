package com.bslab.dshmuscle.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.AppReleaseInfo
import com.bslab.dshmuscle.data.AppUpdater
import com.bslab.dshmuscle.data.formatFileSize

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppUpdateDialog(
    state: UiState,
    onCheck: () -> Unit,
    onUpdate: (AppReleaseInfo) -> Unit,
    onIgnore: () -> Unit,
    onSaveRepo: (String) -> Boolean,
    onClearIgnored: () -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val currentVersion = remember(context) { AppUpdater.currentVersionName(context) }
    val release = state.availableUpdate
    var repoDraft by remember(state.updateRepo) { mutableStateOf(state.updateRepo) }
    var showRepoEditor by remember(release == null) { mutableStateOf(release == null) }

    val openBrowser: (String) -> Unit = { url ->
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.card,
        shape = RoundedCornerShape(20.dp),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (release != null) "发现新版本 ${release.tag}" else "检查应用更新",
                    color = p.text,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Version summary bar
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.cardHigh)
                        .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "当前 v$currentVersion",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono),
                        color = p.muted,
                    )
                    if (release != null) {
                        Text("→", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        Text(
                            release.tag,
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono, fontWeight = FontWeight.SemiBold),
                            color = p.accent,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (state.updateChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = p.accent,
                        )
                    }
                }

                if (release != null) {
                    // Metadata pills (APK size + SHA-256)
                    val metaItems = buildList {
                        release.apkSizeBytes?.let { add("安装包 ${formatFileSize(it)}") }
                        if (release.sha256Url != null) add("SHA-256 校验")
                        else if (release.apkUrl != null) add("未附带校验文件")
                    }
                    if (metaItems.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            metaItems.forEach { label ->
                                val isSafe = label.startsWith("SHA-256")
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSafe) p.mint else p.muted,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background((if (isSafe) p.mint else p.cardHigh).copy(alpha = if (isSafe) 0.14f else 1f))
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }

                    // Release notes
                    if (release.body.isNotBlank()) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(p.ink.copy(alpha = 0.55f))
                                .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp),
                        ) {
                            Text(
                                release.body,
                                style = MaterialTheme.typography.bodySmall,
                                color = p.text,
                            )
                        }
                    }
                }

                // Status feedback (checking / up to date / error)
                if (release == null && !state.updateStatusText.isNullOrBlank()) {
                    Text(
                        state.updateStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = p.text,
                    )
                } else if (release != null && state.updateChecking) {
                    Text("正在重新查询最新版本…", style = MaterialTheme.typography.labelSmall, color = p.muted)
                }

                // Ignored version quick restore
                state.ignoredUpdateVersion?.let { ignored ->
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("已忽略 v$ignored", style = MaterialTheme.typography.labelSmall, color = p.muted)
                        Text(
                            "恢复提醒",
                            style = MaterialTheme.typography.labelSmall,
                            color = p.accent,
                            modifier = Modifier.clickable(onClick = onClearIgnored),
                        )
                    }
                }

                // GitHub repo editor (expanded by default when no update available; collapsible otherwise)
                if (release != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            if (showRepoEditor) "收起更新源设置" else "更换更新源仓库",
                            style = MaterialTheme.typography.labelSmall,
                            color = p.muted,
                            modifier = Modifier.clickable { showRepoEditor = !showRepoEditor },
                        )
                        Text(
                            "浏览器打开 Release ↗",
                            style = MaterialTheme.typography.labelSmall,
                            color = p.accent,
                            modifier = Modifier.clickable { openBrowser(release.htmlUrl) },
                        )
                    }
                }
                if (showRepoEditor) {
                    Field(
                        value = repoDraft,
                        onChange = { repoDraft = it.trim() },
                        label = "GitHub 仓库（owner/repo）",
                        modifier = Modifier.fillMaxWidth(),
                        type = KeyboardType.Uri,
                    )
                    if (release != null) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                enabled = !state.updateChecking && repoDraft.contains("/"),
                                onClick = {
                                    if (onSaveRepo(repoDraft)) {
                                        onCheck()
                                    }
                                },
                            ) {
                                Text(if (state.updateChecking) "查询中…" else "保存并重新检查", color = p.accent)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (release != null) {
                if (release.apkUrl != null) {
                    Button(
                        onClick = { onUpdate(release) },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
                    ) {
                        Text("立即更新")
                    }
                } else {
                    Button(
                        onClick = { openBrowser(release.htmlUrl) },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
                    ) {
                        Text("前往下载")
                    }
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    state.updateStatusUrl?.let { url ->
                        TextButton(onClick = { openBrowser(url) }) {
                            Text("打开发布页", color = p.muted)
                        }
                    }
                    TextButton(
                        enabled = !state.updateChecking && repoDraft.contains("/"),
                        onClick = {
                            if (onSaveRepo(repoDraft)) {
                                onCheck()
                            }
                        },
                    ) {
                        Text(if (state.updateChecking) "查询中…" else "立即检查", color = p.accent)
                    }
                }
            }
        },
        dismissButton = {
            if (release != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onIgnore) {
                        Text("忽略此版本", color = p.muted)
                    }
                    Spacer(Modifier.width(2.dp))
                    TextButton(onClick = onDismiss) {
                        Text("稍后", color = p.muted)
                    }
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text("关闭", color = p.muted)
                }
            }
        },
    )
}
