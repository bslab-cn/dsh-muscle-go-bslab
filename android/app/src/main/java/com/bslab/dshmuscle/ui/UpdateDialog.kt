package com.bslab.dshmuscle.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.AppReleaseInfo
import com.bslab.dshmuscle.data.AppUpdater
import com.bslab.dshmuscle.data.formatFileSize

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
    var showRepoEditor by remember(release == null) { mutableStateOf(false) }

    val openBrowser: (String) -> Unit = { url ->
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    val canCheck = !state.updateChecking && repoDraft.contains("/")
    Sheet(
        onDismiss,
        title = if (release != null) "可以更新到 ${release.tag}" else "检查更新",
        subtitle = "现在用的是 $currentVersion",
        footer = {
            if (release != null) {
                SoftButton(
                    if (release.apkUrl != null) "更新" else "去下载",
                    { if (release.apkUrl != null) onUpdate(release) else openBrowser(release.htmlUrl) },
                    Modifier.fillMaxWidth(),
                    tone = Tone.Primary,
                    icon = Icons.download,
                )
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextAction("跳过这个版本", onIgnore, color = p.text2)
                    TextAction("以后再说", onDismiss, color = p.text2)
                }
            } else {
                SoftButton(
                    if (state.updateChecking) "正在检查" else "检查一下",
                    { if (onSaveRepo(repoDraft)) onCheck() },
                    Modifier.fillMaxWidth(),
                    tone = Tone.Primary,
                    enabled = canCheck || state.updateChecking,
                    busy = state.updateChecking,
                )
            }
        },
    ) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (release != null) {
                if (release.body.isNotBlank()) Markdown(release.body, p.text, onOpenFile = {}, compact = true)
                val meta = listOfNotNull(
                    release.apkSizeBytes?.let { "安装包 ${formatFileSize(it)}" },
                    if (release.sha256Url != null) "下载后会校验完整性" else if (release.apkUrl != null) "发布页没有附校验文件" else null,
                ).joinToString(" · ")
                if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall, color = p.muted)
            } else if (!state.updateStatusText.isNullOrBlank()) {
                Text(state.updateStatusText, style = MaterialTheme.typography.bodyLarge, color = p.text)
            }
            state.ignoredUpdateVersion?.let { ignored ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("已跳过 $ignored", style = MaterialTheme.typography.bodyMedium, color = p.text2, modifier = Modifier.weight(1f))
                    TextAction("恢复提醒", onClearIgnored)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextAction(if (showRepoEditor) "收起更新来源" else "更新来源", { showRepoEditor = !showRepoEditor }, Modifier.offset(x = (-10).dp), color = p.text2)
                (release?.htmlUrl ?: state.updateStatusUrl)?.let { url -> TextAction("打开发布页", { openBrowser(url) }, Modifier.offset(x = 10.dp), icon = Icons.external, color = p.text2) }
            }
            if (showRepoEditor) {
                Field(repoDraft, { repoDraft = it.trim() }, "GitHub 仓库，例如 owner/repo", Modifier.fillMaxWidth(), KeyboardType.Uri)
                if (release != null) SoftButton(if (state.updateChecking) "正在检查" else "保存并重新检查", { if (onSaveRepo(repoDraft)) onCheck() }, Modifier.fillMaxWidth(), enabled = canCheck, height = 46.dp)
            }
        }
    }
}
