@file:OptIn(ExperimentalFoundationApi::class)

package com.bslab.dshmuscle.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.util.Base64
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import com.bslab.dshmuscle.data.VoiceRecorder
import kotlinx.coroutines.delay
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.AttachmentBitmap
import com.bslab.dshmuscle.data.FileRefCandidate
import com.bslab.dshmuscle.data.GhostSuggestionItem
import com.bslab.dshmuscle.data.HostDisplayAction
import com.bslab.dshmuscle.data.ImageAttachment
import com.bslab.dshmuscle.data.SlashCommand
import com.bslab.dshmuscle.data.StagedFile
import com.bslab.dshmuscle.data.canSendPrompt
import com.bslab.dshmuscle.data.estimatePcm16WavSeconds
import com.bslab.dshmuscle.data.formatFileSize
import com.bslab.dshmuscle.data.isAudioFileName
import com.bslab.dshmuscle.data.isVideoFileName
import com.bslab.dshmuscle.data.uniqueVoiceFileName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

class PickedImage(val attachment: ImageAttachment, val preview: ImageBitmap)

private class PendingVoice(
    val wav: ByteArray,
    val fileName: String,
    val durationSeconds: Int,
    val sessionId: String,
    val generation: Int,
)

/** Requests over 2 MiB need the chunked transfer protocol, so images are shrunk to fit one call. */
private const val MAX_EDGE = 1600
private const val MAX_TOTAL_BYTES = 1_500_000

private fun encode(context: Context, uri: Uri): PickedImage? = runCatching {
    val bitmap = AttachmentBitmap.decode(context.contentResolver, uri, MAX_EDGE)
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
    val bytes = out.toByteArray()
    // Build a small thumbnail for composer preview and immediately release the large bitmap.
    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
    val thumb = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    val previewBmp = if (thumb != null) {
        bitmap.recycle()
        thumb.asImageBitmap()
    } else {
        bitmap.asImageBitmap()
    }
    PickedImage(
        ImageAttachment("image/jpeg", Base64.encodeToString(bytes, Base64.NO_WRAP), null),
        previewBmp,
    )
}.getOrNull()

@Composable
fun Composer(
    sessionId: String,
    initialDraft: String,
    onDraftChange: (String) -> Unit,
    pendingInsert: String?,
    onConsumeInsert: () -> Unit,
    pendingImage: ImageAttachment? = null,
    onConsumeImage: () -> Unit = {},
    running: Boolean,
    enabled: Boolean,
    commands: List<SlashCommand>,
    fileRefs: List<FileRefCandidate> = emptyList(),
    onQueryFileRefs: (String) -> Unit = {},
    onClearFileRefs: () -> Unit = {},
    stagedFiles: List<StagedFile> = emptyList(),
    uploadingFile: Boolean = false,
    onAttachFile: (Uri) -> Unit = {},
    onRemoveStagedFile: (String) -> Unit = {},
    collapsed: Boolean = false,
    onExpand: () -> Unit = {},
    transcribingVoice: Boolean = false,
    onVoiceRecorded: (ByteArray) -> Unit = {},
    onAttachVoice: (ByteArray, String, (Boolean) -> Unit) -> Unit = { _, _, cb -> cb(false) },
    showHostControls: Boolean = false,
    onHostDisplayAction: (HostDisplayAction) -> Unit = {},
    onOpenHostOps: () -> Unit = {},
    ghostSuggestion: GhostSuggestionItem? = null,
    ghostRegenerating: Boolean = false,
    onRegenGhost: () -> Unit = {},
    onDismissGhost: (String) -> Unit = {},
    onSend: (String, List<ImageAttachment>, Boolean) -> Unit,
    onStop: () -> Unit,
    onError: (String) -> Unit,
) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    var pendingFocus by remember { mutableStateOf(false) }
    var textValue by rememberSaveable(sessionId, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(
            TextFieldValue(
                text = initialDraft,
                selection = TextRange(initialDraft.length),
            ),
        )
    }
    val text = textValue.text
    fun updateTextValue(next: TextFieldValue) {
        val textChanged = next.text != textValue.text
        textValue = next
        if (textChanged) onDraftChange(next.text)
    }
    fun replaceTextAndMoveCursor(next: String, cursor: Int = next.length) {
        val safeCursor = cursor.coerceIn(0, next.length)
        updateTextValue(TextFieldValue(text = next, selection = TextRange(safeCursor)))
    }
    // Default is queue (排队) while running; user explicitly toggles steer (插话) when needed.
    var steerMode by remember(sessionId) { mutableStateOf(false) }
    var showAttachMenu by remember(sessionId) { mutableStateOf(false) }
    LaunchedEffect(running) { if (!running) steerMode = false }
    LaunchedEffect(collapsed) { if (collapsed) showAttachMenu = false }
    val images = remember(sessionId) { mutableStateListOf<PickedImage>() }
    val currentSessionId by rememberUpdatedState(sessionId)
    var sessionGeneration by remember { mutableIntStateOf(0) }
    var voiceGeneration by remember { mutableIntStateOf(0) }
    var encodingImagesCount by remember(sessionId) { mutableIntStateOf(0) }
    var recordingVoice by remember(sessionId) { mutableStateOf(false) }
    var recordSeconds by remember(sessionId) { mutableIntStateOf(0) }
    var pendingVoice by remember(sessionId) { mutableStateOf<PendingVoice?>(null) }
    var stagingVoice by remember(sessionId) { mutableStateOf(false) }
    var finishingVoice by remember(sessionId) { mutableStateOf(false) }
    val voiceRecorder = remember(sessionId) { VoiceRecorder() }
    // Activity results are delivered to the newest callback. Remember which
    // chat opened the external picker, not the chat visible when it returns.
    var pickerOwner by rememberSaveable(sessionId) { mutableStateOf<String?>(null) }
    fun consumePicker(): Boolean {
        val owned = pickerOwner == currentSessionId
        pickerOwner = null
        return owned
    }
    DisposableEffect(sessionId) {
        onDispose {
            sessionGeneration++
            voiceGeneration++
            voiceRecorder.cancel()
        }
    }

    LaunchedEffect(collapsed, pendingFocus) {
        if (!collapsed && pendingFocus) {
            pendingFocus = false
            runCatching { focusRequester.requestFocus() }
        }
    }

    LaunchedEffect(pendingImage) {
        if (pendingImage != null) {
            val decoded = withContext(Dispatchers.Default) {
                runCatching {
                    val raw = Base64.decode(pendingImage.base64, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(raw, 0, raw.size)?.asImageBitmap()
                }.getOrNull()
            }
            if (decoded != null) {
                images += PickedImage(pendingImage, decoded)
            }
            onConsumeImage()
            if (collapsed) {
                pendingFocus = true
                onExpand()
            }
        }
    }

    LaunchedEffect(pendingInsert) {
        if (!pendingInsert.isNullOrEmpty()) {
            val next = if (text.isEmpty()) pendingInsert else text + (if (text.endsWith("\n") || text.endsWith(" ")) "" else " ") + pendingInsert
            replaceTextAndMoveCursor(next)
            onConsumeInsert()
            if (collapsed) {
                pendingFocus = true
                onExpand()
            }
        }
    }

    val activeAt = remember(text) { extractAtToken(text) }
    LaunchedEffect(activeAt) {
        if (activeAt != null) onQueryFileRefs(activeAt) else onClearFileRefs()
    }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
        if (!consumePicker() || uris.isEmpty()) return@rememberLauncherForActivityResult
        val (attachmentUris, imageUris) = uris.partition { uri ->
            val type = context.contentResolver.getType(uri).orEmpty()
            val hint = uri.lastPathSegment.orEmpty()
            type.startsWith("video/", ignoreCase = true) ||
                type.startsWith("audio/", ignoreCase = true) ||
                (type.isBlank() && (isVideoFileName(hint) || isAudioFileName(hint)))
        }
        if (imageUris.isNotEmpty()) {
            val capturedSid = currentSessionId
            val capturedSessionGen = sessionGeneration
            encodingImagesCount++
            scope.launch {
                try {
                    val picked = withContext(Dispatchers.IO) { imageUris.mapNotNull { encode(context, it) } }
                    if (capturedSid != currentSessionId || capturedSessionGen != sessionGeneration) return@launch
                    if (picked.size < imageUris.size) onError("有图片读取失败")
                    images += picked
                } finally {
                    if (capturedSid == currentSessionId && capturedSessionGen == sessionGeneration) {
                        encodingImagesCount = (encodingImagesCount - 1).coerceAtLeast(0)
                    }
                }
            }
        }
        if (attachmentUris.isNotEmpty()) {
            attachmentUris.forEach { onAttachFile(it) }
        }
    }

    var pendingPhotoPath by rememberSaveable(sessionId) { mutableStateOf<String?>(null) }

    fun cleanupStaleCameraFiles(dir: File) {
        val cutoff = System.currentTimeMillis() - 30L * 60_000L
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < cutoff) runCatching { f.delete() }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val path = pendingPhotoPath
        pendingPhotoPath = null
        if (path != null) {
            val photoFile = File(path)
            if (saved && photoFile.exists() && photoFile.length() > 0L) {
                val capturedSid = currentSessionId
                val capturedSessionGen = sessionGeneration
                encodingImagesCount++
                scope.launch {
                    try {
                        val picked = withContext(Dispatchers.IO) {
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photoFile)
                            encode(context, uri).also { runCatching { photoFile.delete() } }
                        }
                        if (capturedSid != currentSessionId || capturedSessionGen != sessionGeneration) return@launch
                        if (picked != null) images += picked else onError("拍照图片读取失败")
                    } finally {
                        if (capturedSid == currentSessionId && capturedSessionGen == sessionGeneration) {
                            encodingImagesCount = (encodingImagesCount - 1).coerceAtLeast(0)
                        }
                    }
                }
            } else {
                runCatching { photoFile.delete() }
            }
        }
    }

    // Use standard ACTION_VIDEO_CAPTURE without EXTRA_OUTPUT so OEM cameras (Xiaomi/Huawei/OPPO/vivo/Samsung)
    // record normally and return the MediaStore content URI in res.data?.data.
    val videoCaptureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (consumePicker() && res.resultCode == Activity.RESULT_OK) {
            val uri = res.data?.data
            if (uri != null) {
                onAttachFile(uri)
            } else {
                onError("未获取到录像文件")
            }
        }
    }

    fun launchCameraCapture() {
        runCatching {
            val dir = File(context.cacheDir, "camera").apply { mkdirs() }
            cleanupStaleCameraFiles(dir)
            val photoFile = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photoFile)
            pendingPhotoPath = photoFile.absolutePath
            cameraLauncher.launch(uri)
        }.onFailure {
            pendingPhotoPath = null
            onError("无法打开系统相机")
        }
    }

    fun launchVideoCapture() {
        runCatching {
            val intent = Intent(MediaStore.ACTION_VIDEO_CAPTURE).apply {
                // Keep recorded clips within the 50 MB upload budget when supported by the camera app.
                putExtra(MediaStore.EXTRA_SIZE_LIMIT, 45L * 1024L * 1024L)
            }
            pickerOwner = sessionId
            videoCaptureLauncher.launch(intent)
        }.onFailure {
            onError("无法打开系统录像")
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (!consumePicker() || uris.isEmpty()) return@rememberLauncherForActivityResult
        uris.forEach { onAttachFile(it) }
    }

    LaunchedEffect(recordingVoice, sessionId) {
        if (recordingVoice) {
            recordSeconds = 0
            while (recordingVoice) {
                delay(500)
                recordSeconds = voiceRecorder.elapsedSeconds()
            }
        }
    }
    fun storePendingVoice(wav: ByteArray, capturedSid: String, capturedSessionGen: Int, capturedVoiceGen: Int) {
        if (capturedSid != currentSessionId ||
            capturedSessionGen != sessionGeneration ||
            capturedVoiceGen != voiceGeneration
        ) return
        pendingVoice = PendingVoice(
            wav = wav,
            fileName = uniqueVoiceFileName(),
            durationSeconds = estimatePcm16WavSeconds(wav.size),
            sessionId = capturedSid,
            generation = capturedVoiceGen,
        )
    }
    fun stopVoiceIntoChoice() {
        if (finishingVoice) return
        finishingVoice = true
        val capturedSid = currentSessionId
        val capturedSessionGen = sessionGeneration
        val capturedVoiceGen = voiceGeneration
        recordingVoice = false
        scope.launch {
            val wav = withContext(Dispatchers.IO) { voiceRecorder.stopAndBuildWav() }
            finishingVoice = false
            if (capturedSid != currentSessionId ||
                capturedSessionGen != sessionGeneration ||
                capturedVoiceGen != voiceGeneration
            ) return@launch
            if (wav == null) {
                if (pendingVoice == null && !voiceRecorder.didAutoStopDeliver()) onError("录音时间太短")
            } else {
                storePendingVoice(wav, capturedSid, capturedSessionGen, capturedVoiceGen)
            }
        }
    }
    fun beginVoiceRecord() {
        pendingVoice = null
        stagingVoice = false
        val capturedSid = currentSessionId
        val capturedSessionGen = sessionGeneration
        val capturedVoiceGen = ++voiceGeneration
        runCatching {
            voiceRecorder.start(onAutoStop = { wav ->
                scope.launch {
                    if (capturedSid != currentSessionId ||
                        capturedSessionGen != sessionGeneration ||
                        capturedVoiceGen != voiceGeneration
                    ) return@launch
                    recordingVoice = false
                    storePendingVoice(wav, capturedSid, capturedSessionGen, capturedVoiceGen)
                }
            })
            recordingVoice = true
        }.onFailure { e ->
            recordingVoice = false
            onError(com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(e, "启动录音失败"))
        }
    }
    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!consumePicker()) return@rememberLauncherForActivityResult
        if (granted) beginVoiceRecord() else onError("需要麦克风权限才能语音输入")
    }
    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
            if (!spoken.isNullOrEmpty()) {
                replaceTextAndMoveCursor(if (text.isEmpty()) spoken else "$text $spoken")
            }
        }
    }

    val suggestions = remember(text, commands) {
        if (!text.startsWith("/") || text.contains(' ')) emptyList()
        else commands.filter { it.name.startsWith(text.drop(1), ignoreCase = true) }.take(8)
    }

    Column(Modifier.navigationBarsPadding()) {
        // Slim single-box collapsed mode when the user is scrolling/reading chat & thinking text.
        if (collapsed) {
            val collapsedShape = RoundedCornerShape(18.dp)
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .clip(collapsedShape)
                    .background(p.card.copy(alpha = if (glass.active) glass.barAlpha else 1f))
                    .let {
                        if (running) it.border(1.dp, p.mint.copy(alpha = 0.45f), collapsedShape)
                        else it.border(1.dp, glass.glassBorderBrush(p), collapsedShape)
                    }
                    .clickable {
                        pendingFocus = true
                        onExpand()
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text.ifBlank {
                        when {
                            !enabled -> "已断开"
                            running -> "点此输入…"
                            else -> "点此输入…"
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (text.isBlank()) p.muted else p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            return@Column
        }

        AnimatedVisibility(suggestions.isNotEmpty(), enter = fadeIn(), exit = fadeOut()) {
            LazyColumn(
                Modifier
                    .padding(horizontal = 12.dp)
                    .heightIn(max = 260.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(p.card)
                    .border(1.dp, p.stroke, RoundedCornerShape(18.dp)),
            ) {
                items(suggestions, key = { it.name }) { c ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { haptics?.tick(); replaceTextAndMoveCursor("/" + c.name + if (c.takesInput) " " else "") }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text("/" + c.name, style = MaterialTheme.typography.titleMedium.copy(fontFamily = Mono), color = p.accent)
                        val desc = com.bslab.dshmuscle.data.TextLocalization.localizeSlashCommandDescription(c.name, c.description)
                        desc?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 2) }
                    }
                }
            }
        }

        AnimatedVisibility(activeAt != null && fileRefs.isNotEmpty(), enter = fadeIn(), exit = fadeOut()) {
            LazyColumn(
                Modifier
                    .padding(horizontal = 10.dp)
                    .heightIn(max = 220.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(p.card)
                    .border(1.dp, p.stroke, RoundedCornerShape(14.dp)),
            ) {
                items(fileRefs, key = { it.path }) { ref ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                val next = replaceAtToken(text, ref.mention + " ")
                                replaceTextAndMoveCursor(next)
                                onClearFileRefs()
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(if (ref.isDir) Icons.folder else Icons.file, null, tint = if (ref.isDir) p.accent else p.muted, modifier = Modifier.size(16.dp))
                        Text(ref.path, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono), color = p.text, maxLines = 1)
                    }
                }
            }
        }

        AnimatedVisibility(showAttachMenu, enter = fadeIn(), exit = fadeOut()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(p.card)
                    .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AttachMenuTile(
                        icon = Icons.camera,
                        label = "拍照",
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                        onLongClick = {
                            haptics?.click()
                            showAttachMenu = false
                            launchVideoCapture()
                        },
                    ) {
                        haptics?.tick()
                        showAttachMenu = false
                        launchCameraCapture()
                    }
                    AttachMenuTile(
                        icon = Icons.video,
                        label = "录像",
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                    ) {
                        haptics?.tick()
                        showAttachMenu = false
                        launchVideoCapture()
                    }
                    AttachMenuTile(
                        icon = Icons.photo,
                        label = "相册",
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                    ) {
                        haptics?.tick()
                        showAttachMenu = false
                        pickerOwner = sessionId
                        mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    }
                    AttachMenuTile(
                        icon = Icons.file,
                        label = "文件",
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                    ) {
                        haptics?.tick()
                        showAttachMenu = false
                        pickerOwner = sessionId
                        filePicker.launch(arrayOf("*/*"))
                    }
                }
                if (showHostControls) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AttachMenuTile(
                            icon = Icons.screenOff,
                            label = "息屏",
                            enabled = enabled,
                            modifier = Modifier.weight(1f),
                        ) {
                            haptics?.click()
                            showAttachMenu = false
                            onHostDisplayAction(HostDisplayAction.Sleep)
                        }
                        AttachMenuTile(
                            icon = Icons.screenOn,
                            label = "亮屏",
                            enabled = enabled,
                            modifier = Modifier.weight(1f),
                        ) {
                            haptics?.click()
                            showAttachMenu = false
                            onHostDisplayAction(HostDisplayAction.Wake)
                        }
                        AttachMenuTile(
                            icon = Icons.lock,
                            label = "锁屏",
                            enabled = enabled,
                            modifier = Modifier.weight(1f),
                        ) {
                            haptics?.click()
                            showAttachMenu = false
                            onHostDisplayAction(HostDisplayAction.Lock)
                        }
                        AttachMenuTile(
                            icon = Icons.computer,
                            label = "维护",
                            enabled = enabled,
                            modifier = Modifier.weight(1f),
                        ) {
                            haptics?.tick()
                            showAttachMenu = false
                            onOpenHostOps()
                        }
                    }
                }
            }
        }

        val voiceBusy = recordingVoice || finishingVoice || pendingVoice != null || transcribingVoice
        val showGhostCapsule = enabled && !voiceBusy && !uploadingFile &&
            encodingImagesCount == 0 && images.isEmpty() && stagedFiles.isEmpty() &&
            !running &&
            !showAttachMenu &&
            suggestions.isEmpty() &&
            (activeAt == null || fileRefs.isEmpty()) &&
            text.isBlank() &&
            ghostSuggestion != null

        AnimatedVisibility(showGhostCapsule, enter = fadeIn(), exit = fadeOut()) {
            val item = ghostSuggestion ?: return@AnimatedVisibility
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(p.card.copy(alpha = if (glass.active) glass.barAlpha else 0.96f))
                    .border(1.dp, p.accent.copy(alpha = 0.36f), RoundedCornerShape(16.dp))
                    .combinedClickable(
                        onClick = {
                            haptics?.tick()
                            replaceTextAndMoveCursor(item.text)
                            pendingFocus = true
                        },
                        onLongClick = {
                            haptics?.confirm()
                            onSend(item.text, emptyList(), false)
                        },
                    )
                    .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.model, null, tint = p.accent, modifier = Modifier.size(15.dp))
                Text(
                    item.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = p.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        haptics?.confirm()
                        onSend(item.text, emptyList(), false)
                    },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(Icons.send, "直接发送建议", tint = p.accent, modifier = Modifier.size(15.dp))
                }
                IconButton(
                    onClick = {
                        haptics?.tick()
                        onRegenGhost()
                    },
                    enabled = !ghostRegenerating,
                    modifier = Modifier.size(28.dp),
                ) {
                    if (ghostRegenerating) {
                        CircularProgressIndicator(Modifier.size(13.dp), color = p.accent, strokeWidth = 1.6.dp)
                    } else {
                        Icon(Icons.refresh, "换一条建议", tint = p.muted, modifier = Modifier.size(15.dp))
                    }
                }
                IconButton(
                    onClick = {
                        haptics?.tick()
                        onDismissGhost(item.key)
                    },
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(Icons.close, "关闭建议", tint = p.muted, modifier = Modifier.size(14.dp))
                }
            }
        }

        val composerShape = RoundedCornerShape(22.dp)
        Column(
            Modifier
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .clip(composerShape)
                .background(p.card.copy(alpha = if (glass.active) glass.barAlpha else 1f))
                .let {
                    if (running) it.border(1.dp, p.mint.copy(alpha = 0.4f), composerShape)
                    else it.border(1.dp, glass.glassBorderBrush(p), composerShape)
                },
        ) {
            if (images.isNotEmpty()) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    images.forEachIndexed { i, img ->
                        Box {
                            Image(img.preview, null, contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)))
                            Box(
                                Modifier.align(Alignment.TopEnd).padding(3.dp).size(20.dp).clip(CircleShape).background(p.ink.copy(alpha = 0.7f))
                                    .clickable { images.removeAt(i) },
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.close, "移除", tint = p.text, modifier = Modifier.size(14.dp)) }
                        }
                    }
                }
            }
            if (recordingVoice || pendingVoice != null || transcribingVoice) {
                val pv = pendingVoice
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (recordingVoice) p.danger.copy(alpha = 0.14f) else p.accent.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (recordingVoice) {
                        Dot(p.danger, pulse = true, size = 8)
                        val m = recordSeconds / 60
                        val s = recordSeconds % 60
                        Text(
                            "录音中 %02d:%02d".format(m, s),
                            style = MaterialTheme.typography.labelMedium,
                            color = p.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "取消",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clickable {
                                    voiceGeneration++
                                    voiceRecorder.cancel()
                                    recordingVoice = false
                                    pendingVoice = null
                                }
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                        Text(
                            "完成",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.accent,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(p.accent.copy(alpha = 0.18f))
                                .clickable { stopVoiceIntoChoice() }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    } else if (pv != null) {
                        Icon(Icons.mic, null, tint = p.accent, modifier = Modifier.size(15.dp))
                        val m = pv.durationSeconds / 60
                        val s = pv.durationSeconds % 60
                        Text(
                            if (stagingVoice) "暂存中 %02d:%02d".format(m, s) else "已录 %02d:%02d".format(m, s),
                            style = MaterialTheme.typography.labelMedium,
                            color = p.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "丢弃",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (stagingVoice) p.muted.copy(alpha = 0.5f) else p.muted,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clickable(enabled = !stagingVoice) {
                                    voiceGeneration++
                                    pendingVoice = null
                                }
                                .padding(horizontal = 5.dp, vertical = 3.dp),
                        )
                        Text(
                            "转文字",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (enabled && !stagingVoice && !transcribingVoice) p.text else p.muted.copy(alpha = 0.5f),
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(p.cardHigh)
                                .border(1.dp, p.stroke, CircleShape)
                                .clickable(enabled = enabled && !stagingVoice && !transcribingVoice) {
                                    val chosen = pv
                                    voiceGeneration++
                                    pendingVoice = null
                                    onVoiceRecorded(chosen.wav)
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                        Text(
                            if (stagingVoice) "暂存中…" else "原声附件",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (enabled && !stagingVoice) p.ink else p.muted,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (enabled && !stagingVoice) p.accent else p.cardHigh)
                                .clickable(enabled = enabled && !stagingVoice) {
                                    val chosen = pv
                                    val reqSessionGen = sessionGeneration
                                    stagingVoice = true
                                    onAttachVoice(chosen.wav, chosen.fileName) { ok ->
                                        if (reqSessionGen == sessionGeneration &&
                                            chosen.sessionId == currentSessionId &&
                                            chosen.generation == voiceGeneration
                                        ) {
                                            stagingVoice = false
                                            if (ok) pendingVoice = null
                                        }
                                    }
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    } else {
                        Dot(p.accent, pulse = true, size = 8)
                        Text(
                            "正在通过电脑端转写语音…",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            if (stagedFiles.isNotEmpty() || uploadingFile) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (uploadingFile) {
                        Text("上传中…", style = MaterialTheme.typography.labelMedium, color = p.accent)
                    }
                    stagedFiles.forEach { f ->
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(p.cardHigh)
                                .border(1.dp, p.stroke, RoundedCornerShape(10.dp))
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Icons.file, null, tint = p.accent, modifier = Modifier.size(14.dp))
                            Text("${f.name} (${formatFileSize(f.bytes)})", style = MaterialTheme.typography.labelMedium, color = p.text, maxLines = 1)
                            Icon(Icons.close, "移除", tint = p.muted, modifier = Modifier.size(14.dp).clickable { onRemoveStagedFile(f.receiptId) })
                        }
                    }
                }
            }
            Row(Modifier.padding(start = 4.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.Bottom) {
                IconButton(
                    onClick = { haptics?.tick(); showAttachMenu = !showAttachMenu },
                    enabled = enabled,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        if (showAttachMenu) Icons.close else Icons.add,
                        "添加附件",
                        tint = if (showAttachMenu) p.accent else if (enabled) p.muted else p.stroke,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Box(Modifier.weight(1f).heightIn(min = 38.dp).padding(start = 4.dp, top = 8.dp, bottom = 8.dp)) {
                    if (text.isEmpty()) {
                        Text(
                            when {
                                !enabled -> "已断开"
                                running && steerMode -> "插话（立即生效）…"
                                running -> "排队发送…"
                                else -> "发消息…"
                            },
                            color = p.muted,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    BasicTextField(
                        value = textValue,
                        onValueChange = ::updateTextValue,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = p.text),
                        cursorBrush = SolidColor(p.accent),
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    )
                }
                Spacer(Modifier.size(2.dp))
                if (running) {
                    val modeColor = if (steerMode) p.amber else p.muted
                    Text(
                        if (steerMode) "插话" else "排队",
                        style = MaterialTheme.typography.labelMedium,
                        color = modeColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .padding(end = 4.dp, bottom = 7.dp)
                            .clip(CircleShape)
                            .background(if (steerMode) p.amber.copy(alpha = 0.16f) else p.cardHigh)
                            .border(1.dp, if (steerMode) p.amber.copy(alpha = 0.6f) else p.stroke, CircleShape)
                            .clickable { steerMode = !steerMode }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                if (text.isBlank() && !running) {
                    IconButton(
                        onClick = {
                            haptics?.click()
                            if (recordingVoice) {
                                stopVoiceIntoChoice()
                            } else {
                                val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                    PackageManager.PERMISSION_GRANTED
                                if (hasPerm) beginVoiceRecord() else {
                                    pickerOwner = sessionId
                                    micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        },
                        enabled = enabled && !finishingVoice && !transcribingVoice && !stagingVoice && (recordingVoice || pendingVoice == null),
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            if (recordingVoice) Icons.stop else Icons.mic,
                            "语音输入",
                            tint = if (recordingVoice) p.danger else if (enabled && !transcribingVoice && !stagingVoice && pendingVoice == null) p.muted else p.stroke,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                AnimatedVisibility(running, enter = fadeIn(), exit = fadeOut()) {
                    IconButton(
                        onClick = { haptics?.reject(); onStop() },
                        colors = IconButtonDefaults.iconButtonColors(containerColor = p.danger.copy(alpha = 0.16f), contentColor = p.danger),
                        modifier = Modifier.padding(end = 4.dp),
                    ) { Icon(Icons.stop, "中断") }
                }
                val canSend = canSendPrompt(
                    enabled = enabled && !voiceBusy,
                    uploadingFile = uploadingFile,
                    encodingImages = encodingImagesCount > 0,
                    text = text,
                    imageCount = images.size,
                    stagedFileCount = stagedFiles.size,
                )
                IconButton(
                    onClick = {
                        if (uploadingFile) {
                            haptics?.reject()
                            onError("附件仍在上传，请等待完成后再发送")
                            return@IconButton
                        }
                        if (encodingImagesCount > 0) {
                            haptics?.reject()
                            onError("图片仍在处理中，请稍候再发送")
                            return@IconButton
                        }
                        val total = images.sumOf { it.attachment.base64.length }
                        if (total > MAX_TOTAL_BYTES * 4 / 3) {
                            haptics?.reject()
                            onError("图片太大，请减少张数")
                            return@IconButton
                        }
                        haptics?.click()
                        onSend(textValue.text, images.map { it.attachment }, steerMode)
                        replaceTextAndMoveCursor("")
                        steerMode = false
                        onClearFileRefs()
                        images.clear()
                    },
                    enabled = canSend,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = p.accent,
                        contentColor = p.ink,
                        disabledContainerColor = p.cardHigh,
                        disabledContentColor = p.muted,
                    ),
                ) { Icon(Icons.send, "发送") }
            }
        }
    }
}

@Composable
private fun AttachMenuTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    compactVertical: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    val baseModifier = modifier
        .clip(RoundedCornerShape(12.dp))
        .background(p.cardHigh)
        .let {
            if (onLongClick != null) {
                it.combinedClickable(enabled = enabled, onClick = onClick, onLongClick = onLongClick)
            } else {
                it.clickable(enabled = enabled, onClick = onClick)
            }
        }
    if (compactVertical) {
        Column(
            baseModifier.padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(icon, label, tint = if (enabled) p.accent else p.stroke, modifier = Modifier.size(19.dp))
            Spacer(Modifier.size(3.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = if (enabled) p.text else p.muted, maxLines = 1)
        }
    } else {
        Row(
            baseModifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(icon, label, tint = if (enabled) p.accent else p.stroke, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = if (enabled) p.text else p.muted, maxLines = 1)
        }
    }
}

private fun extractAtToken(text: String): String? {
    val lastAt = text.lastIndexOf('@')
    if (lastAt < 0) return null
    if (lastAt > 0 && !text[lastAt - 1].isWhitespace()) return null
    val token = text.substring(lastAt + 1)
    if (token.any { it.isWhitespace() }) return null
    return token
}

private fun replaceAtToken(text: String, replacement: String): String {
    val lastAt = text.lastIndexOf('@')
    return if (lastAt >= 0) text.substring(0, lastAt) + replacement else text + replacement
}
