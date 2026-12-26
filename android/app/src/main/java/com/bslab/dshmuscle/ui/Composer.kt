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
import android.util.Base64
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.runtime.mutableIntStateOf
import com.bslab.dshmuscle.data.VoiceRecorder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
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
import com.bslab.dshmuscle.data.FailedSendRecord
import com.bslab.dshmuscle.data.FailedSendRestore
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

@Stable
data class ComposerProps(
    val sessionId: String,
    val initialDraft: String,
    val pendingInsert: String?,
    val pendingImage: ImageAttachment? = null,
    val running: Boolean,
    val enabled: Boolean,
    /** Link is down but plain text / pictures may wait in the offline outbox. */
    val offlineQueueEnabled: Boolean = false,
    val commands: List<SlashCommand>,
    val fileRefs: List<FileRefCandidate> = emptyList(),
    val stagedFiles: List<StagedFile> = emptyList(),
    val uploadingFile: Boolean = false,
    val collapsed: Boolean = false,
    val transcribingVoice: Boolean = false,
    val showHostControls: Boolean = false,
    val ghostSuggestion: GhostSuggestionItem? = null,
    val ghostRegenerating: Boolean = false,
    val failedSend: FailedSendRecord? = null,
)

@Stable
data class ComposerActions(
    val onDraftChange: (String) -> Unit,
    val onConsumeInsert: () -> Unit,
    val onConsumeImage: () -> Unit = {},
    val onQueryFileRefs: (String) -> Unit = {},
    val onClearFileRefs: () -> Unit = {},
    val onAttachFile: (Uri) -> Unit = {},
    val onRemoveStagedFile: (String) -> Unit = {},
    val onExpand: () -> Unit = {},
    val onVoiceRecorded: (ByteArray) -> Unit = {},
    val onAttachVoice: (ByteArray, String, (Boolean) -> Unit) -> Unit = { _, _, cb -> cb(false) },
    val onHostDisplayAction: (HostDisplayAction) -> Unit = {},
    val onOpenHostOps: () -> Unit = {},
    val onRegenGhost: (String) -> Unit = {},
    val onDismissGhost: (String) -> Unit = {},
    val onConsumeFailedSend: (FailedSendRecord) -> Unit = {},
    val onInputFocusChanged: (Boolean) -> Unit = {},
    /** Returns whether the message was accepted, so the composer only clears then. */
    val onSubmit: (String, List<ImageAttachment>, Boolean, Int) -> Boolean,
    val onStop: () -> Unit,
    val onError: (String) -> Unit,
)

/**
 * Isolates live [TextFieldValue] state from the 1,300-line [Composer] tree so typing a character
 * only recomposes the tiny [ComposerTextInput] leaf. Outer UI observes only coarse derived flags
 * (`hasNonBlankText`, `slashQuery`, `activeAt`) that almost never change during normal typing.
 */
@Stable
private class ComposerDraftHolder(initial: String) {
    var value by mutableStateOf(
        TextFieldValue(
            text = initial,
            selection = TextRange(initial.length),
        ),
    )

    val hasNonBlankText by derivedStateOf { value.text.isNotBlank() }

    val slashQuery by derivedStateOf {
        val t = value.text
        if (t.startsWith("/") && !t.contains(' ')) t.drop(1) else null
    }

    val activeAt by derivedStateOf { extractAtToken(value.text) }

    val onValueChange: (TextFieldValue) -> Unit = { next ->
        value = next
    }

    fun replaceTextAndMoveCursor(next: String, cursor: Int = next.length) {
        val safeCursor = cursor.coerceIn(0, next.length)
        value = TextFieldValue(text = next, selection = TextRange(safeCursor))
    }
}

private const val DRAFT_SAVE_DEBOUNCE_MS = 450L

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
private const val RESTORE_PREVIEW_EDGE = 320

/** Small sampled preview of a recovered picture; the full bitmap is never decoded. */
private fun decodeRestoredPreview(att: ImageAttachment): ImageBitmap? = runCatching {
    val raw = Base64.decode(att.base64, Base64.DEFAULT)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
    val edge = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (edge / (sample * 2) >= RESTORE_PREVIEW_EDGE) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)?.asImageBitmap()
}.getOrNull()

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

sealed interface RemoteComposerCommand {
    data object SendDraft : RemoteComposerCommand
    data object ClearDraft : RemoteComposerCommand
    data class AppendAndSendDraft(val text: String) : RemoteComposerCommand
}

@Composable
fun Composer(
    props: ComposerProps,
    actions: ComposerActions,
    remoteCommands: SharedFlow<RemoteComposerCommand>? = null,
) {
    val sessionId = props.sessionId
    val running = props.running
    val enabled = props.enabled
    val collapsed = props.collapsed
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    var pendingFocus by remember { mutableStateOf(false) }
    val draft = remember(sessionId) { ComposerDraftHolder(props.initialDraft) }
    val currentActions by rememberUpdatedState(actions)
    val glassBorderBrush = remember(glass, p) { glass.glassBorderBrush(p) }
    LaunchedEffect(draft, sessionId) {
        snapshotFlow { draft.value.text }
            .distinctUntilChanged()
            .drop(1)
            .collectLatest { latest ->
                delay(DRAFT_SAVE_DEBOUNCE_MS)
                currentActions.onDraftChange(latest)
            }
    }
    fun replaceTextAndMoveCursor(next: String, cursor: Int = next.length) {
        draft.replaceTextAndMoveCursor(next, cursor)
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
    var restoringFailedSend by remember(sessionId) { mutableStateOf(false) }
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
            currentActions.onDraftChange(draft.value.text)
            sessionGeneration++
            voiceGeneration++
            voiceRecorder.cancel()
        }
    }

    fun submit(sendText: String, imgs: List<ImageAttachment>, steer: Boolean, cursor: Int): Boolean =
        currentActions.onSubmit(sendText, imgs, steer, cursor)
    // Never overwrites newer input: text typed since is kept and the original follows it. Pictures are
    // decoded as small samples first; the message is only handed back (and the record consumed) once
    // everything is in place, and sending is blocked meanwhile so no half set of attachments goes out.
    fun restoreFailedSend(record: FailedSendRecord) {
        if (restoringFailedSend) return
        fun applyText() {
            val merged = FailedSendRestore.merge(draft.value.text, record)
            replaceTextAndMoveCursor(merged.text, merged.cursor)
            currentActions.onDraftChange(merged.text)
            if (record.steer && running) steerMode = true
            currentActions.onConsumeFailedSend(record)
            if (collapsed) {
                pendingFocus = true
                currentActions.onExpand()
            }
        }
        if (record.images.isEmpty()) {
            applyText()
            return
        }
        val capturedSid = currentSessionId
        val capturedSessionGen = sessionGeneration
        restoringFailedSend = true
        encodingImagesCount++
        scope.launch {
            try {
                val decoded = withContext(Dispatchers.Default) {
                    record.images.map { att -> att to decodeRestoredPreview(att) }
                }
                if (capturedSid != currentSessionId || capturedSessionGen != sessionGeneration) return@launch
                // A picture without a preview still goes back as an attachment; none is silently lost.
                images += decoded.map { (att, bmp) -> PickedImage(att, bmp ?: ImageBitmap(1, 1)) }
                val unseen = decoded.count { it.second == null }
                if (unseen > 0) currentActions.onError("有 $unseen 张图片无法预览，已原样放回待发送附件")
                applyText()
            } finally {
                if (capturedSid == currentSessionId && capturedSessionGen == sessionGeneration) {
                    encodingImagesCount = (encodingImagesCount - 1).coerceAtLeast(0)
                    restoringFailedSend = false
                }
            }
        }
    }
    LaunchedEffect(props.failedSend?.revision, props.failedSend?.sessionId, sessionId) {
        val record = props.failedSend ?: return@LaunchedEffect
        if (record.sessionId != sessionId) return@LaunchedEffect
        if (FailedSendRestore.canAutoRestore(draft.value.text, record)) restoreFailedSend(record)
    }

    LaunchedEffect(collapsed, pendingFocus) {
        if (!collapsed && pendingFocus) {
            pendingFocus = false
            runCatching { focusRequester.requestFocus() }
        }
    }

    LaunchedEffect(props.pendingImage) {
        val incoming = props.pendingImage ?: return@LaunchedEffect
        val capturedSid = currentSessionId
        val capturedSessionGen = sessionGeneration
        val decoded = withContext(Dispatchers.Default) {
            decodeRestoredPreview(incoming)
        }
        if (capturedSid != currentSessionId || capturedSessionGen != sessionGeneration) return@LaunchedEffect
        images += PickedImage(incoming, decoded ?: ImageBitmap(1, 1))
        currentActions.onConsumeImage()
        if (collapsed) {
            pendingFocus = true
            currentActions.onExpand()
        }
    }

    LaunchedEffect(remoteCommands, sessionId) {
        val commands = remoteCommands ?: return@LaunchedEffect
        commands.collect { cmd ->
            when (cmd) {
                RemoteComposerCommand.ClearDraft -> {
                    replaceTextAndMoveCursor("")
                    currentActions.onDraftChange("")
                    currentActions.onClearFileRefs()
                }
                RemoteComposerCommand.SendDraft -> {
                    if (props.uploadingFile) {
                        haptics?.reject()
                        currentActions.onError("附件仍在上传，请等待完成后再发送")
                        return@collect
                    }
                    if (encodingImagesCount > 0) {
                        haptics?.reject()
                        currentActions.onError("图片仍在处理中，请稍候再发送")
                        return@collect
                    }
                    val cur = draft.value
                    val accepted = submit(cur.text, images.map { it.attachment }, steerMode, cur.selection.end)
                    if (!accepted) {
                        haptics?.reject()
                        return@collect
                    }
                    haptics?.confirm()
                    replaceTextAndMoveCursor("")
                    currentActions.onDraftChange("")
                    steerMode = false
                    currentActions.onClearFileRefs()
                    images.clear()
                }
                is RemoteComposerCommand.AppendAndSendDraft -> {
                    val cur = draft.value.text
                    val insert = cmd.text
                    val sep = when {
                        cur.isEmpty() || cur.endsWith('\n') -> ""
                        insert.startsWith("> ") -> "\n"
                        cur.endsWith(' ') -> ""
                        else -> " "
                    }
                    val combined = cur + sep + insert
                    if (props.uploadingFile || encodingImagesCount > 0) {
                        replaceTextAndMoveCursor(combined)
                        currentActions.onDraftChange(combined)
                        haptics?.reject()
                        currentActions.onError("附件仍在处理中，合并文本已保留在输入框")
                        return@collect
                    }
                    val accepted = submit(combined, images.map { it.attachment }, steerMode, combined.length)
                    if (!accepted) {
                        replaceTextAndMoveCursor(combined)
                        currentActions.onDraftChange(combined)
                        haptics?.reject()
                        return@collect
                    }
                    haptics?.confirm()
                    replaceTextAndMoveCursor("")
                    currentActions.onDraftChange("")
                    steerMode = false
                    currentActions.onClearFileRefs()
                    images.clear()
                }
            }
        }
    }

    LaunchedEffect(props.pendingInsert) {
        val insert = props.pendingInsert
        if (!insert.isNullOrEmpty()) {
            val cur = draft.value.text
            val separator = when {
                cur.isEmpty() || cur.endsWith('\n') -> ""
                insert.startsWith("> ") -> "\n"
                cur.endsWith(' ') -> ""
                else -> " "
            }
            val next = cur + separator + insert
            replaceTextAndMoveCursor(next)
            currentActions.onDraftChange(next)
            currentActions.onConsumeInsert()
            if (collapsed) {
                pendingFocus = true
                currentActions.onExpand()
            }
        }
    }

    val activeAt = draft.activeAt
    LaunchedEffect(activeAt) {
        if (activeAt != null) currentActions.onQueryFileRefs(activeAt) else currentActions.onClearFileRefs()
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
                    if (picked.size < imageUris.size) currentActions.onError("有图片读取失败")
                    images += picked
                } finally {
                    if (capturedSid == currentSessionId && capturedSessionGen == sessionGeneration) {
                        encodingImagesCount = (encodingImagesCount - 1).coerceAtLeast(0)
                    }
                }
            }
        }
        if (attachmentUris.isNotEmpty()) {
            attachmentUris.forEach { currentActions.onAttachFile(it) }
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
                        if (picked != null) images += picked else currentActions.onError("拍照图片读取失败")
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
                currentActions.onAttachFile(uri)
            } else {
                currentActions.onError("未获取到录像文件")
            }
        }
    }

    fun startCameraCapture() {
        runCatching {
            val dir = File(context.cacheDir, "camera").apply { mkdirs() }
            cleanupStaleCameraFiles(dir)
            val photoFile = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photoFile)
            pendingPhotoPath = photoFile.absolutePath
            cameraLauncher.launch(uri)
        }.onFailure {
            pendingPhotoPath = null
            currentActions.onError("无法打开系统相机")
        }
    }

    fun startVideoCapture() {
        runCatching {
            val intent = Intent(MediaStore.ACTION_VIDEO_CAPTURE).apply {
                // Keep recorded clips within the 50 MB upload budget when supported by the camera app.
                putExtra(MediaStore.EXTRA_SIZE_LIMIT, 45L * 1024L * 1024L)
            }
            pickerOwner = sessionId
            videoCaptureLauncher.launch(intent)
        }.onFailure {
            currentActions.onError("无法打开系统录像")
        }
    }

    // 声明 CAMERA 权限后，系统相机/录像 Intent 在未授权时会失败，因此仅在点击时申请。
    var pendingCameraAction by rememberSaveable(sessionId) { mutableStateOf<String?>(null) }
    val cameraPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingCameraAction
        pendingCameraAction = null
        if (granted) {
            when (action) {
                "photo" -> startCameraCapture()
                "video" -> startVideoCapture()
            }
        } else if (action != null) {
            currentActions.onError("未授予相机权限，无法拍照或录像，可改从相册选择")
        }
    }
    fun withCameraPermission(action: String, start: () -> Unit) {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            currentActions.onError("这台设备没有可用相机，可改从相册选择")
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            start()
        } else {
            pendingCameraAction = action
            runCatching { cameraPermLauncher.launch(Manifest.permission.CAMERA) }.onFailure {
                pendingCameraAction = null
                currentActions.onError("无法申请相机权限")
            }
        }
    }
    fun launchCameraCapture() = withCameraPermission("photo") { startCameraCapture() }
    fun launchVideoCapture() = withCameraPermission("video") { startVideoCapture() }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (!consumePicker() || uris.isEmpty()) return@rememberLauncherForActivityResult
        uris.forEach { currentActions.onAttachFile(it) }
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
                if (pendingVoice == null && !voiceRecorder.didAutoStopDeliver()) currentActions.onError("录音时间太短")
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
            currentActions.onError(com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(e, "启动录音失败"))
        }
    }
    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!consumePicker()) return@rememberLauncherForActivityResult
        if (granted) beginVoiceRecord() else currentActions.onError("需要麦克风权限才能语音输入")
    }

    val slashQuery = draft.slashQuery
    val suggestions = remember(slashQuery, props.commands) {
        if (slashQuery == null) emptyList()
        else props.commands.filter { it.name.startsWith(slashQuery, ignoreCase = true) }.take(8)
    }

    Column(Modifier.navigationBarsPadding()) {
        // Slim single-box collapsed mode when the user is scrolling/reading chat & thinking text.
        if (collapsed) {
            CollapsedComposerBar(
                draft = draft,
                running = running,
                enabled = enabled,
                offlineQueueEnabled = props.offlineQueueEnabled,
                attachCount = images.size + props.stagedFiles.size,
                glassBorderBrush = glassBorderBrush,
                onExpand = {
                    pendingFocus = true
                    currentActions.onExpand()
                },
                onStop = {
                    haptics?.reject()
                    currentActions.onStop()
                },
            )
            return@Column
        }

        AnimatedVisibility(suggestions.isNotEmpty(), enter = fadeIn(), exit = fadeOut()) {
            SlashSuggestionsList(
                suggestions = suggestions,
                onPick = { c ->
                    haptics?.tick()
                    replaceTextAndMoveCursor("/" + c.name + if (c.takesInput) " " else "")
                },
            )
        }

        AnimatedVisibility(activeAt != null && props.fileRefs.isNotEmpty(), enter = fadeIn(), exit = fadeOut()) {
            FileRefSuggestionsList(
                fileRefs = props.fileRefs,
                onPick = { ref ->
                    val next = replaceAtToken(draft.value.text, ref.mention + " ")
                    replaceTextAndMoveCursor(next)
                    currentActions.onClearFileRefs()
                },
            )
        }

        AnimatedVisibility(showAttachMenu, enter = fadeIn(), exit = fadeOut()) {
            ComposerAttachMenu(
                enabled = enabled,
                showHostControls = props.showHostControls,
                onTakePhoto = {
                    haptics?.tick()
                    showAttachMenu = false
                    launchCameraCapture()
                },
                onRecordVideo = {
                    haptics?.tick()
                    showAttachMenu = false
                    launchVideoCapture()
                },
                onPickMedia = {
                    haptics?.tick()
                    showAttachMenu = false
                    pickerOwner = sessionId
                    mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                },
                onPickFile = {
                    haptics?.tick()
                    showAttachMenu = false
                    pickerOwner = sessionId
                    filePicker.launch(arrayOf("*/*"))
                },
                onHostDisplayAction = { action ->
                    haptics?.click()
                    showAttachMenu = false
                    currentActions.onHostDisplayAction(action)
                },
                onOpenHostOps = {
                    haptics?.tick()
                    showAttachMenu = false
                    currentActions.onOpenHostOps()
                },
            )
        }

        props.failedSend?.takeIf { it.sessionId == sessionId }?.let { record ->
            ComposerFailedSendBanner(
                record = record,
                restoring = restoringFailedSend,
                onRestore = {
                    haptics?.tick()
                    restoreFailedSend(record)
                },
                onDiscard = {
                    haptics?.tick()
                    currentActions.onConsumeFailedSend(record)
                },
            )
        }

        val voiceBusy = recordingVoice || finishingVoice || pendingVoice != null || props.transcribingVoice
        val showGhostCapsule = enabled && !voiceBusy && !props.uploadingFile &&
            encodingImagesCount == 0 && images.isEmpty() && props.stagedFiles.isEmpty() &&
            !running &&
            !showAttachMenu &&
            suggestions.isEmpty() &&
            (activeAt == null || props.fileRefs.isEmpty()) &&
            !draft.hasNonBlankText &&
            props.ghostSuggestion != null

        AnimatedVisibility(showGhostCapsule, enter = fadeIn(), exit = fadeOut()) {
            val item = props.ghostSuggestion ?: return@AnimatedVisibility
            ComposerGhostSuggestionBanner(
                item = item,
                regenerating = props.ghostRegenerating,
                onFill = {
                    haptics?.tick()
                    replaceTextAndMoveCursor(item.text)
                    pendingFocus = true
                },
                onSendDirect = {
                    haptics?.confirm()
                    submit(item.text, emptyList(), false, -1)
                },
                onRegen = {
                    haptics?.tick()
                    currentActions.onRegenGhost(item.text)
                },
                onDismiss = {
                    haptics?.tick()
                    currentActions.onDismissGhost(item.key)
                },
            )
        }

        val composerShape = RoundedCornerShape(22.dp)
        Column(
            Modifier
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .clip(composerShape)
                .background(p.card.copy(alpha = if (glass.active) glass.barAlpha else 1f))
                .let {
                    if (running) it.border(1.dp, p.mint.copy(alpha = 0.4f), composerShape)
                    else it.border(1.dp, glassBorderBrush, composerShape)
                },
        ) {
            ComposerAttachmentStrips(
                images = images,
                onRemoveImage = { idx -> if (idx in images.indices) images.removeAt(idx) },
                stagedFiles = props.stagedFiles,
                uploadingFile = props.uploadingFile,
                onRemoveStagedFile = { id -> currentActions.onRemoveStagedFile(id) },
            )
            if (recordingVoice || pendingVoice != null || props.transcribingVoice) {
                ComposerVoiceBar(
                    recordingVoice = recordingVoice,
                    recordSeconds = recordSeconds,
                    pendingVoice = pendingVoice,
                    stagingVoice = stagingVoice,
                    transcribingVoice = props.transcribingVoice,
                    enabled = enabled,
                    onCancelRecord = {
                        voiceGeneration++
                        voiceRecorder.cancel()
                        recordingVoice = false
                        pendingVoice = null
                    },
                    onFinishRecord = ::stopVoiceIntoChoice,
                    onDiscardPending = {
                        voiceGeneration++
                        pendingVoice = null
                    },
                    onTranscribePending = { chosen ->
                        voiceGeneration++
                        pendingVoice = null
                        currentActions.onVoiceRecorded(chosen.wav)
                    },
                    onAttachPending = { chosen ->
                        val reqSessionGen = sessionGeneration
                        stagingVoice = true
                        currentActions.onAttachVoice(chosen.wav, chosen.fileName) { ok ->
                            if (reqSessionGen == sessionGeneration &&
                                chosen.sessionId == currentSessionId &&
                                chosen.generation == voiceGeneration
                            ) {
                                stagingVoice = false
                                if (ok) pendingVoice = null
                            }
                        }
                    },
                )
            }
            Row(
                Modifier.padding(start = 6.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                IconButton(
                    onClick = { haptics?.tick(); showAttachMenu = !showAttachMenu },
                    enabled = enabled,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        if (showAttachMenu) Icons.close else Icons.add,
                        "添加附件",
                        tint = if (showAttachMenu) p.accent else if (enabled) p.muted else p.stroke,
                        modifier = Modifier.size(22.dp),
                    )
                }
                val placeholder = when {
                    !enabled && props.offlineQueueEnabled -> "已断开，发送将暂存"
                    !enabled -> "已断开"
                    running && steerMode -> "插话（立即生效）…"
                    running -> "排队发送…"
                    else -> "发消息…"
                }
                ComposerTextInput(
                    draft = draft,
                    placeholder = placeholder,
                    focusRequester = focusRequester,
                    onFocusChanged = actions.onInputFocusChanged,
                    modifier = Modifier.weight(1f),
                )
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
                if (!running) {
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
                        enabled = enabled && !finishingVoice && !props.transcribingVoice && !stagingVoice && (recordingVoice || pendingVoice == null),
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            if (recordingVoice) Icons.stop else Icons.mic,
                            "语音输入",
                            tint = if (recordingVoice) p.danger else if (enabled && !props.transcribingVoice && !stagingVoice && pendingVoice == null) p.muted else p.stroke,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                AnimatedVisibility(running, enter = fadeIn(), exit = fadeOut()) {
                    IconButton(
                        onClick = { haptics?.reject(); currentActions.onStop() },
                        colors = IconButtonDefaults.iconButtonColors(containerColor = p.danger.copy(alpha = 0.16f), contentColor = p.danger),
                        modifier = Modifier.padding(end = 4.dp).size(40.dp),
                    ) { Icon(Icons.stop, "中断", modifier = Modifier.size(18.dp)) }
                }
                val canSend = canSendPrompt(
                    enabled = (enabled || props.offlineQueueEnabled) && !voiceBusy,
                    uploadingFile = props.uploadingFile,
                    encodingImages = encodingImagesCount > 0,
                    text = if (draft.hasNonBlankText) "x" else "",
                    imageCount = images.size,
                    stagedFileCount = props.stagedFiles.size,
                )
                IconButton(
                    onClick = {
                        if (props.uploadingFile) {
                            haptics?.reject()
                            currentActions.onError("附件仍在上传，请等待完成后再发送")
                            return@IconButton
                        }
                        if (encodingImagesCount > 0) {
                            haptics?.reject()
                            currentActions.onError("图片仍在处理中，请稍候再发送")
                            return@IconButton
                        }
                        val total = images.sumOf { it.attachment.base64.length }
                        if (total > MAX_TOTAL_BYTES * 4 / 3) {
                            haptics?.reject()
                            currentActions.onError("图片太大，请减少张数")
                            return@IconButton
                        }
                        haptics?.click()
                        val cur = draft.value
                        val accepted = submit(cur.text, images.map { it.attachment }, steerMode, cur.selection.end)
                        if (!accepted) {
                            haptics?.reject()
                            return@IconButton
                        }
                        replaceTextAndMoveCursor("")
                        currentActions.onDraftChange("")
                        steerMode = false
                        currentActions.onClearFileRefs()
                        images.clear()
                    },
                    enabled = canSend,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = p.accent,
                        contentColor = p.ink,
                        disabledContainerColor = p.cardHigh,
                        disabledContentColor = p.muted,
                    ),
                    modifier = Modifier.size(40.dp),
                ) { Icon(Icons.send, "发送", modifier = Modifier.size(18.dp)) }
            }
        }
    }
}

@Composable
private fun CollapsedComposerBar(
    draft: ComposerDraftHolder,
    running: Boolean,
    enabled: Boolean,
    offlineQueueEnabled: Boolean,
    attachCount: Int,
    glassBorderBrush: androidx.compose.ui.graphics.Brush,
    onExpand: () -> Unit,
    onStop: () -> Unit,
) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val collapsedShape = RoundedCornerShape(20.dp)
    val collapsedText = draft.value.text
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clip(collapsedShape)
            .background(p.card.copy(alpha = if (glass.active) glass.barAlpha else 1f))
            .let {
                if (running) it.border(1.dp, p.mint.copy(alpha = 0.45f), collapsedShape)
                else it.border(1.dp, glassBorderBrush, collapsedShape)
            }
            .clickable(onClick = onExpand)
            .padding(start = 14.dp, end = if (running) 8.dp else 14.dp, top = 8.dp, bottom = 8.dp)
            .heightIn(min = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (running) {
            Dot(p.mint, pulse = true, size = 7)
        }
        Text(
            collapsedText.ifBlank {
                when {
                    !enabled && offlineQueueEnabled -> "已断开 · 点此暂存消息…"
                    !enabled -> "已断开"
                    running -> "运行中 · 点此输入或插话…"
                    attachCount > 0 -> "已选 $attachCount 个附件 · 点此输入…"
                    else -> "点此输入…"
                }
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (collapsedText.isBlank()) p.muted else p.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (attachCount > 0 && collapsedText.isNotBlank()) {
            Text(
                "附件 $attachCount",
                style = MaterialTheme.typography.labelSmall,
                color = p.accent,
                maxLines = 1,
                softWrap = false,
            )
        }
        if (running) {
            Text(
                "中断",
                style = MaterialTheme.typography.labelMedium,
                color = p.danger,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(p.danger.copy(alpha = 0.14f))
                    .clickable(onClick = onStop)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun SlashSuggestionsList(
    suggestions: List<SlashCommand>,
    onPick: (SlashCommand) -> Unit,
) {
    val p = LocalPalette.current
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
                    .clickable { onPick(c) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("/" + c.name, style = MaterialTheme.typography.titleMedium.copy(fontFamily = Mono), color = p.accent)
                val desc = com.bslab.dshmuscle.data.TextLocalization.localizeSlashCommandDescription(c.name, c.description)
                desc?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 2) }
            }
        }
    }
}

@Composable
private fun FileRefSuggestionsList(
    fileRefs: List<FileRefCandidate>,
    onPick: (FileRefCandidate) -> Unit,
) {
    val p = LocalPalette.current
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
                    .clickable { onPick(ref) }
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

@Composable
private fun ComposerAttachMenu(
    enabled: Boolean,
    showHostControls: Boolean,
    onTakePhoto: () -> Unit,
    onRecordVideo: () -> Unit,
    onPickMedia: () -> Unit,
    onPickFile: () -> Unit,
    onHostDisplayAction: (HostDisplayAction) -> Unit,
    onOpenHostOps: () -> Unit,
) {
    val p = LocalPalette.current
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
                onLongClick = onRecordVideo,
                onClick = onTakePhoto,
            )
            AttachMenuTile(
                icon = Icons.video,
                label = "录像",
                enabled = enabled,
                modifier = Modifier.weight(1f),
                onClick = onRecordVideo,
            )
            AttachMenuTile(
                icon = Icons.photo,
                label = "相册",
                enabled = enabled,
                modifier = Modifier.weight(1f),
                onClick = onPickMedia,
            )
            AttachMenuTile(
                icon = Icons.file,
                label = "文件",
                enabled = enabled,
                modifier = Modifier.weight(1f),
                onClick = onPickFile,
            )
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
                ) { onHostDisplayAction(HostDisplayAction.Sleep) }
                AttachMenuTile(
                    icon = Icons.screenOn,
                    label = "亮屏",
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                ) { onHostDisplayAction(HostDisplayAction.Wake) }
                AttachMenuTile(
                    icon = Icons.lock,
                    label = "锁屏",
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                ) { onHostDisplayAction(HostDisplayAction.Lock) }
                AttachMenuTile(
                    icon = Icons.computer,
                    label = "维护",
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenHostOps,
                )
            }
        }
    }
}

@Composable
private fun ComposerFailedSendBanner(
    record: FailedSendRecord,
    restoring: Boolean,
    onRestore: () -> Unit,
    onDiscard: () -> Unit,
) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(p.danger.copy(alpha = 0.12f))
            .border(1.dp, p.danger.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                FailedSendRestore.notice(record),
                style = MaterialTheme.typography.bodySmall,
                color = p.text,
            )
            val preview = FailedSendRestore.preview(record)
            if (preview.isNotEmpty()) {
                Text(
                    "原文：$preview",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            if (restoring) "找回中…" else "找回",
            style = MaterialTheme.typography.labelMedium,
            color = if (restoring) p.muted else p.accent,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .clip(CircleShape)
                .background(p.accent.copy(alpha = 0.16f))
                .clickable(enabled = !restoring, onClick = onRestore)
                .padding(horizontal = 9.dp, vertical = 4.dp),
        )
        Text(
            "丢弃",
            style = MaterialTheme.typography.labelMedium,
            color = p.muted,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .clip(CircleShape)
                .clickable(enabled = !restoring, onClick = onDiscard)
                .padding(horizontal = 6.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun ComposerGhostSuggestionBanner(
    item: GhostSuggestionItem,
    regenerating: Boolean,
    onFill: () -> Unit,
    onSendDirect: () -> Unit,
    onRegen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(p.card.copy(alpha = if (glass.active) glass.barAlpha else 0.96f))
            .border(1.dp, p.accent.copy(alpha = 0.36f), RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onFill, onLongClick = onSendDirect)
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
        IconButton(onClick = onSendDirect, modifier = Modifier.size(28.dp)) {
            Icon(Icons.send, "直接发送建议", tint = p.accent, modifier = Modifier.size(15.dp))
        }
        IconButton(onClick = onRegen, enabled = !regenerating, modifier = Modifier.size(28.dp)) {
            if (regenerating) {
                CircularProgressIndicator(Modifier.size(13.dp), color = p.accent, strokeWidth = 1.6.dp)
            } else {
                Icon(Icons.refresh, "换一条建议", tint = p.muted, modifier = Modifier.size(15.dp))
            }
        }
        IconButton(onClick = onDismiss, modifier = Modifier.size(26.dp)) {
            Icon(Icons.close, "关闭建议", tint = p.muted, modifier = Modifier.size(14.dp))
        }
    }
}

@Composable
private fun ComposerAttachmentStrips(
    images: List<PickedImage>,
    onRemoveImage: (Int) -> Unit,
    stagedFiles: List<StagedFile>,
    uploadingFile: Boolean,
    onRemoveStagedFile: (String) -> Unit,
) {
    val p = LocalPalette.current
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
                            .clickable { onRemoveImage(i) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.close, "移除", tint = p.text, modifier = Modifier.size(14.dp)) }
                }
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
}

@Composable
private fun ComposerVoiceBar(
    recordingVoice: Boolean,
    recordSeconds: Int,
    pendingVoice: PendingVoice?,
    stagingVoice: Boolean,
    transcribingVoice: Boolean,
    enabled: Boolean,
    onCancelRecord: () -> Unit,
    onFinishRecord: () -> Unit,
    onDiscardPending: () -> Unit,
    onTranscribePending: (PendingVoice) -> Unit,
    onAttachPending: (PendingVoice) -> Unit,
) {
    val p = LocalPalette.current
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
                    .clickable(onClick = onCancelRecord)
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
                    .clickable(onClick = onFinishRecord)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            )
        } else if (pendingVoice != null) {
            Icon(Icons.mic, null, tint = p.accent, modifier = Modifier.size(15.dp))
            val m = pendingVoice.durationSeconds / 60
            val s = pendingVoice.durationSeconds % 60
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
                    .clickable(enabled = !stagingVoice, onClick = onDiscardPending)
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
                        onTranscribePending(pendingVoice)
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
                        onAttachPending(pendingVoice)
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

@Composable
private fun ComposerTextInput(
    draft: ComposerDraftHolder,
    placeholder: String,
    focusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val baseStyle = MaterialTheme.typography.bodyLarge
    val textStyle = remember(baseStyle, p.text) { baseStyle.copy(color = p.text) }
    val cursorBrush = remember(p.accent) { SolidColor(p.accent) }
    val current = draft.value
    BasicTextField(
        value = current,
        onValueChange = draft.onValueChange,
        textStyle = textStyle,
        cursorBrush = cursorBrush,
        maxLines = 6,
        modifier = modifier
            .focusRequester(focusRequester)
            .onFocusChanged { onFocusChanged(it.isFocused) },
        decorationBox = { innerTextField ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (current.text.isEmpty()) {
                    Text(
                        placeholder,
                        color = p.muted,
                        style = baseStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                innerTextField()
            }
        },
    )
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
