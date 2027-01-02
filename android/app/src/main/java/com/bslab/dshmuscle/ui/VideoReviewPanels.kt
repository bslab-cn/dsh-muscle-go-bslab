package com.bslab.dshmuscle.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.bslab.dshmuscle.data.HostVideoCatalog
import com.bslab.dshmuscle.data.HostVideoItem
import com.bslab.dshmuscle.data.VideoReviewModel
import com.bslab.dshmuscle.data.VideoReviewNote
import com.bslab.dshmuscle.data.VideoReviewTag
import com.bslab.dshmuscle.data.VoiceRecorder
import com.bslab.dshmuscle.data.formatFileSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bottom sheet for adding or editing a single timestamped video review note. */
@Composable
fun VideoReviewNoteComposerSheet(
    initialPositionMs: Long,
    durationMs: Long,
    editingNote: VideoReviewNote? = null,
    previewBitmap: Bitmap? = null,
    loadingFrame: Boolean = false,
    onRequestFramePreview: ((Long) -> Unit)? = null,
    onTranscribeVoice: (suspend (ByteArray) -> String)? = null,
    onDismiss: () -> Unit,
    onSave: (positionMs: Long, text: String, tag: VideoReviewTag?, includeFrame: Boolean) -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var positionMs by remember(editingNote?.id, initialPositionMs) {
        mutableStateOf((editingNote?.positionMs ?: initialPositionMs).coerceAtLeast(0L))
    }
    var text by remember(editingNote?.id) { mutableStateOf(editingNote?.text.orEmpty()) }
    var selectedTag by remember(editingNote?.id) { mutableStateOf(editingNote?.tag) }
    var includeFrame by remember(editingNote?.id) {
        mutableStateOf(if (editingNote != null) !editingNote.framePath.isNullOrBlank() else true)
    }

    val recorder = remember { VoiceRecorder() }
    var recording by remember { mutableStateOf(false) }
    var recordingSec by remember { mutableIntStateOf(0) }
    var transcribing by remember { mutableStateOf(false) }
    var voiceError by remember { mutableStateOf<String?>(null) }

    fun finishVoiceAndTranscribe() {
        if (!recording) return
        recording = false
        transcribing = true
        voiceError = null
        scope.launch {
            val wav = withContext(Dispatchers.IO) { recorder.stopAndBuildWav() }
            if (wav == null) {
                transcribing = false
                voiceError = "说话时间太短，请再试一次"
                return@launch
            }
            if (recorder.lastRecordingWasAllZeroSilence) {
                transcribing = false
                voiceError = "没有收到声音，请检查麦克风权限"
                return@launch
            }
            val transcript = runCatching {
                onTranscribeVoice?.invoke(wav).orEmpty().trim()
            }.getOrElse {
                voiceError = it.message ?: "语音转写失败"
                ""
            }
            transcribing = false
            if (transcript.isNotBlank()) {
                text = if (text.isBlank()) transcript else "${text.trimEnd()} $transcript"
                haptics?.tick()
            } else if (voiceError == null) {
                voiceError = "没有识别出文字"
            }
        }
    }

    fun startVoice() {
        if (recording || transcribing) return
        voiceError = null
        val ok = runCatching {
            recorder.start(onAutoStop = { wav ->
                scope.launch {
                    recording = false
                    transcribing = true
                    val transcript = runCatching {
                        onTranscribeVoice?.invoke(wav).orEmpty().trim()
                    }.getOrDefault("")
                    transcribing = false
                    if (transcript.isNotBlank()) {
                        text = if (text.isBlank()) transcript else "${text.trimEnd()} $transcript"
                    }
                }
            })
        }.isSuccess
        if (ok) {
            recording = true
            recordingSec = 0
            haptics?.tick()
        } else {
            voiceError = "麦克风启动失败"
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoice() else voiceError = "需要麦克风权限才能语音打点"
    }

    LaunchedEffect(recording) {
        while (recording) {
            recordingSec = recorder.elapsedSeconds()
            delay(300)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { recorder.cancel() }
        }
    }

    fun nudgeTime(deltaMs: Long) {
        val maxMs = if (durationMs > 0L) durationMs else Long.MAX_VALUE
        val next = (positionMs + deltaMs).coerceIn(0L, maxMs)
        if (next != positionMs) {
            positionMs = next
            haptics?.tick()
            if (includeFrame) onRequestFramePreview?.invoke(next)
        }
    }

    val canSave = text.trim().isNotEmpty() && !recording && !transcribing
    val savedBitmap = remember(editingNote?.framePath) {
        val fp = editingNote?.framePath ?: return@remember null
        runCatching { if (File(fp).isFile) BitmapFactory.decodeFile(fp) else null }.getOrNull()
    }
    val shownBitmap = previewBitmap ?: savedBitmap

    Sheet(
        onDismiss = {
            runCatching { recorder.cancel() }
            onDismiss()
        },
        title = if (editingNote == null) "记审片意见" else "编辑审片意见",
        footer = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SoftButton(
                    "取消",
                    onClick = {
                        runCatching { recorder.cancel() }
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                    tone = Tone.Neutral,
                )
                SoftButton(
                    if (editingNote == null) "保存并继续看片" else "保存修改",
                    onClick = {
                        onSave(positionMs, text.trim(), selectedTag, includeFrame)
                    },
                    modifier = Modifier.weight(1.7f),
                    tone = Tone.Primary,
                    enabled = canSave,
                )
            }
        },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Timecode pill with -1s / +1s fine nudges
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SoftButton(
                    "-1s",
                    onClick = { nudgeTime(-1_000L) },
                    tone = Tone.Neutral,
                    height = 38.dp,
                )
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .clip(Radius.small)
                        .background(p.tint),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        VideoReviewModel.formatExactTimecode(positionMs),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = p.accent,
                    )
                }
                SoftButton(
                    "+1s",
                    onClick = { nudgeTime(1_000L) },
                    tone = Tone.Neutral,
                    height = 38.dp,
                )
            }

            // Optional issue category chips
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VideoReviewTag.entries.forEach { tag ->
                    val active = selectedTag == tag
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) p.accent else p.cardHigh)
                            .clickable {
                                haptics?.tick()
                                selectedTag = if (active) null else tag
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(
                            tag.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) p.onAccent else p.text2,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Note text input
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 96.dp)
                    .clip(Radius.medium)
                    .background(p.cardHigh)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (text.isEmpty()) {
                    Text(
                        "写下这里需要修改的地方…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.muted,
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = p.text),
                    cursorBrush = SolidColor(p.accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
                )
            }

            // Voice-to-text button (only shown when host supports transcription)
            if (onTranscribeVoice != null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SoftButton(
                        text = when {
                            transcribing -> "正在转写…"
                            recording -> "录音 ${recordingSec}s · 再点结束转写"
                            else -> "语音转文字"
                        },
                        onClick = {
                            if (recording) {
                                finishVoiceAndTranscribe()
                            } else {
                                val granted = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (granted) startVoice() else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        tone = if (recording) Tone.Danger else Tone.Soft,
                        icon = if (recording) Icons.stop else Icons.mic,
                        busy = transcribing,
                        height = 44.dp,
                    )
                    if (!voiceError.isNullOrBlank()) {
                        Text(
                            voiceError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = p.danger,
                        )
                    }
                }
            }

            // Attach current frame checkbox + thumbnail
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(Radius.medium)
                    .background(p.cardHigh)
                    .clickable {
                        val next = !includeFrame
                        includeFrame = next
                        haptics?.tick()
                        if (next && shownBitmap == null) onRequestFramePreview?.invoke(positionMs)
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = includeFrame,
                    onCheckedChange = { next ->
                        includeFrame = next
                        haptics?.tick()
                        if (next && shownBitmap == null) onRequestFramePreview?.invoke(positionMs)
                    },
                    colors = CheckboxDefaults.colors(checkedColor = p.accent, uncheckedColor = p.muted),
                )
                Column(Modifier.weight(1f)) {
                    Text("顺手附带当前画面截图", style = MaterialTheme.typography.bodyMedium, color = p.text)
                    Text("发给 AI 时一并带上这一帧，定位更准", style = MaterialTheme.typography.bodySmall, color = p.muted)
                }
                if (includeFrame) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .size(width = 72.dp, height = 46.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(p.card)
                            .border(1.dp, p.stroke, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            loadingFrame -> CircularProgressIndicator(Modifier.size(18.dp), color = p.accent, strokeWidth = 2.dp)
                            shownBitmap != null -> Image(
                                bitmap = shownBitmap.asImageBitmap(),
                                contentDescription = "当前帧截图",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            else -> Icon(Icons.image, null, tint = p.muted, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Bottom sheet displaying all saved review notes with jump, edit, delete, clear, and batch send actions. */
@Composable
fun VideoReviewListSheet(
    notes: List<VideoReviewNote>,
    canSend: Boolean,
    canStage: Boolean,
    onDismiss: () -> Unit,
    onJumpTo: (Long) -> Unit,
    onEdit: (VideoReviewNote) -> Unit,
    onDelete: (VideoReviewNote) -> Unit,
    onClearAll: () -> Unit,
    onStageBatch: () -> Unit,
    onSendBatch: () -> Unit,
) {
    val p = LocalPalette.current
    val sorted = remember(notes) { VideoReviewModel.sortNotes(notes) }

    Sheet(
        onDismiss = onDismiss,
        title = "审片意见清单",
        subtitle = if (sorted.isEmpty()) "还没记下任何意见" else "共 ${sorted.size} 条，点任意一条跳回对应画面",
        headerAction = if (sorted.isNotEmpty()) {
            { TextAction("清空", onClearAll, color = p.danger, icon = Icons.delete) }
        } else null,
        footer = if (sorted.isNotEmpty()) {
            {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftButton(
                        "放到输入框",
                        onClick = onStageBatch,
                        modifier = Modifier.weight(1f),
                        tone = Tone.Neutral,
                        enabled = canStage,
                    )
                    SoftButton(
                        "一口气发给 AI (${sorted.size} 条)",
                        onClick = onSendBatch,
                        modifier = Modifier.weight(1.6f),
                        tone = Tone.Primary,
                        icon = Icons.send,
                        enabled = canSend,
                    )
                }
            }
        } else null,
    ) {
        if (sorted.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.list, null, tint = p.muted, modifier = Modifier.size(32.dp))
                Text("看片时随时点「记意见」", style = MaterialTheme.typography.titleSmall, color = p.text2)
                Text("记完可以一键整理成返修单发给 AI 批量修改", style = MaterialTheme.typography.bodySmall, color = p.muted)
            }
        } else {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                sorted.forEach { note ->
                    val hasFrame = !note.framePath.isNullOrBlank() && runCatching { File(note.framePath).isFile }.getOrDefault(false)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(Radius.medium)
                            .background(p.cardHigh)
                            .clickable { onJumpTo(note.positionMs) }
                            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(p.tint)
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        VideoReviewModel.formatShortTimecode(note.positionMs),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = p.accent,
                                    )
                                }
                                note.tag?.let { Tag(it.label, tone = Tone.Neutral) }
                                if (hasFrame) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Icon(Icons.image, null, tint = p.muted, modifier = Modifier.size(13.dp))
                                        Text("附图", style = MaterialTheme.typography.labelSmall, color = p.muted)
                                    }
                                }
                            }
                            Text(
                                note.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = p.text,
                            )
                        }
                        IconBtn(Icons.edit, "编辑", { onEdit(note) }, tint = p.text2, size = 38.dp, iconSize = 18.dp)
                        IconBtn(Icons.delete, "删除", { onDelete(note) }, tint = p.danger, size = 38.dp, iconSize = 18.dp)
                    }
                }
            }
        }
    }
}

/** Host video catalog picker designed for the Linkage Hub sheet. */
@Composable
fun HostVideoPickerList(
    catalog: HostVideoCatalog,
    busy: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onPickVideo: (HostVideoItem) -> Unit,
) {
    val p = LocalPalette.current
    val dateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.CHINA) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                if (catalog.videos.isEmpty()) "电脑视频列表" else "电脑视频（${catalog.videos.size}）",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = p.text2,
            )
            TextAction(
                text = if (busy) "刷新中…" else "刷新",
                onClick = onRefresh,
                enabled = !busy,
                icon = Icons.refresh,
            )
        }

        if (!error.isNullOrBlank()) {
            NoticeBar(error, tone = Tone.Danger, icon = Icons.warning)
        }

        when {
            busy && catalog.videos.isEmpty() -> {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(Radius.medium)
                        .background(p.cardHigh)
                        .padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = p.accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("正在扫描电脑里的视频…", style = MaterialTheme.typography.bodySmall, color = p.muted)
                }
            }
            catalog.videos.isEmpty() -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(Radius.medium)
                        .background(p.cardHigh)
                        .padding(horizontal = 16.dp, vertical = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.videoLibrary, null, tint = p.muted, modifier = Modifier.size(26.dp))
                    Text(
                        if (catalog.pluginInstalled) "暂未发现可审片的视频" else "电脑端暂未开启视频目录扫描",
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.text2,
                    )
                    Text(
                        "工作区或审片目录下的 mp4 / mov 等视频会自动列在这里",
                        style = MaterialTheme.typography.bodySmall,
                        color = p.muted,
                    )
                }
            }
            else -> {
                RowGroup {
                    catalog.videos.forEach { item ->
                        row {
                            val metaParts = buildList {
                                if (item.projectName.isNotBlank()) add(item.projectName)
                                else if (item.trackName.isNotBlank()) add(item.trackName)
                                if (item.source.isNotBlank()) add(item.source)
                                if (item.sizeBytes > 0L) add(formatFileSize(item.sizeBytes))
                                if (item.mtimeMs > 0L) add(dateFmt.format(Date(item.mtimeMs)))
                            }
                            ListRow(
                                title = item.fileName,
                                subtitle = metaParts.joinToString(" · ").ifBlank { item.relPath.ifBlank { item.path } },
                                icon = Icons.video,
                                chevron = true,
                                subtitleLines = 2,
                                onClick = { onPickVideo(item) },
                            )
                        }
                    }
                }
            }
        }
    }
}
