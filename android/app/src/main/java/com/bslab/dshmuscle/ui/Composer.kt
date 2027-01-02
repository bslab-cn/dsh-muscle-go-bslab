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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.bslab.dshmuscle.data.AttachmentBitmap
import com.bslab.dshmuscle.data.FailedSendRecord
import com.bslab.dshmuscle.data.FailedSendRestore
import com.bslab.dshmuscle.data.FileRefCandidate
import com.bslab.dshmuscle.data.GhostSuggestionItem
import com.bslab.dshmuscle.data.HostDisplayAction
import com.bslab.dshmuscle.data.ImageAttachment
import com.bslab.dshmuscle.data.SlashCommand
import com.bslab.dshmuscle.data.StagedFile
import com.bslab.dshmuscle.data.VoiceRecorder
import com.bslab.dshmuscle.data.canSendPrompt
import com.bslab.dshmuscle.data.estimatePcm16WavSeconds
import com.bslab.dshmuscle.data.formatFileSize
import com.bslab.dshmuscle.data.isAudioFileName
import com.bslab.dshmuscle.data.isVideoFileName
import com.bslab.dshmuscle.data.uniqueVoiceFileName
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PickedImage(val attachment: ImageAttachment, val preview: ImageBitmap)

@Stable
data class ComposerProps(
    val sessionId: String,
    val initialDraft: String,
    val pendingInsert: String?,
    val pendingImage: ImageAttachment? = null,
    val pendingImages: List<ImageAttachment> = emptyList(),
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
    /** Another panel (approval, question) owns the bottom edge; state is kept, nothing is drawn. */
    val hidden: Boolean = false,
    /** Home page: no conversation exists yet, so only what fits into a first message is offered. */
    val firstMessage: Boolean = false,
    val busy: Boolean = false,
    val placeholder: String? = null,
    /** Picked pictures; owned outside the composition so settings, rotation or panels never drop them. */
    val images: SnapshotStateList<PickedImage>? = null,
)

@Stable
data class ComposerActions(
    val onDraftChange: (String) -> Unit,
    val onConsumeInsert: () -> Unit,
    val onConsumeImage: () -> Unit = {},
    val onConsumeImages: () -> Unit = {},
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

/**
 * 11 MB raw bytes (~14.67 MB base64), staying below the 16 MiB single-packet limit on LAN direct
 * (`lan-core.mjs`) and `muscle-link` IPC; cloud relay (`relay.rs`) chunks payloads over 2 MiB.
 */
private const val MAX_EDGE = 1600
private const val MAX_TOTAL_BYTES = 11_000_000
private const val MAX_IMAGES_PER_MESSAGE = 20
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
    /** Left part of the tool row: the model, or on the home page the project. */
    model: ComposerPick? = null,
    access: ComposerAccess? = null,
    /** Stays next to the voice button, whole, whatever else has to shrink. */
    quota: (@Composable () -> Unit)? = null,
    status: List<ComposerStatus> = emptyList(),
) {
    val sessionId = props.sessionId
    val running = props.running
    val enabled = props.enabled
    val collapsed = props.collapsed
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    var pendingFocus by remember { mutableStateOf(false) }
    val draft = remember(sessionId) { ComposerDraftHolder(props.initialDraft) }
    val currentActions by rememberUpdatedState(actions)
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
    val images = props.images ?: remember(sessionId) { mutableStateListOf<PickedImage>() }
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
            runCatching {
                focusRequester.requestFocus()
                keyboardController?.show()
            }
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

    LaunchedEffect(props.pendingImages) {
        val incoming = props.pendingImages
        if (incoming.isEmpty()) return@LaunchedEffect
        val capturedSid = currentSessionId
        val capturedSessionGen = sessionGeneration
        val decodedPairs = withContext(Dispatchers.Default) {
            incoming.map { img -> img to (decodeRestoredPreview(img) ?: ImageBitmap(1, 1)) }
        }
        if (capturedSid != currentSessionId || capturedSessionGen != sessionGeneration) return@LaunchedEffect
        val room = (MAX_IMAGES_PER_MESSAGE - images.size).coerceAtLeast(0)
        decodedPairs.take(room).forEach { (img, bmp) ->
            images += PickedImage(img, bmp)
        }
        currentActions.onConsumeImages()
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
                insert.startsWith("> ") -> "\n\n"
                cur.endsWith(' ') -> ""
                else -> " "
            }
            val next = cur + separator + insert
            replaceTextAndMoveCursor(next)
            currentActions.onDraftChange(next)
            currentActions.onConsumeInsert()
            pendingFocus = true
            if (collapsed) {
                currentActions.onExpand()
            }
        }
    }

    val activeAt = draft.activeAt
    LaunchedEffect(activeAt) {
        if (activeAt != null) currentActions.onQueryFileRefs(activeAt) else currentActions.onClearFileRefs()
    }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGES_PER_MESSAGE)) { uris ->
        if (!consumePicker() || uris.isEmpty()) return@rememberLauncherForActivityResult
        val (attachmentUris, imageUris) = uris.partition { uri ->
            val type = context.contentResolver.getType(uri).orEmpty()
            val hint = uri.lastPathSegment.orEmpty()
            type.startsWith("video/", ignoreCase = true) ||
                type.startsWith("audio/", ignoreCase = true) ||
                (type.isBlank() && (isVideoFileName(hint) || isAudioFileName(hint)))
        }
        if (imageUris.isNotEmpty()) {
            val remaining = (MAX_IMAGES_PER_MESSAGE - images.size).coerceAtLeast(0)
            var warnedLimit = false
            if (imageUris.size > remaining) {
                warnedLimit = true
                currentActions.onError("一条消息最多添加 $MAX_IMAGES_PER_MESSAGE 张图片")
            }
            val urisToEncode = imageUris.take(remaining)
            if (urisToEncode.isNotEmpty()) {
                val capturedSid = currentSessionId
                val capturedSessionGen = sessionGeneration
                encodingImagesCount++
                scope.launch {
                    try {
                        val picked = withContext(Dispatchers.IO) { urisToEncode.mapNotNull { encode(context, it) } }
                        if (capturedSid != currentSessionId || capturedSessionGen != sessionGeneration) return@launch
                        if (picked.size < urisToEncode.size) currentActions.onError("有图片读取失败")
                        val fit = (MAX_IMAGES_PER_MESSAGE - images.size).coerceAtLeast(0)
                        if (picked.size > fit && !warnedLimit) {
                            currentActions.onError("一条消息最多添加 $MAX_IMAGES_PER_MESSAGE 张图片")
                        }
                        images += picked.take(fit)
                    } finally {
                        if (capturedSid == currentSessionId && capturedSessionGen == sessionGeneration) {
                            encodingImagesCount = (encodingImagesCount - 1).coerceAtLeast(0)
                        }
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
                val remaining = (MAX_IMAGES_PER_MESSAGE - images.size).coerceAtLeast(0)
                if (remaining == 0) {
                    runCatching { photoFile.delete() }
                    currentActions.onError("一条消息最多添加 $MAX_IMAGES_PER_MESSAGE 张图片")
                    return@rememberLauncherForActivityResult
                }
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
                        when {
                            picked == null -> currentActions.onError("拍照图片读取失败")
                            images.size >= MAX_IMAGES_PER_MESSAGE -> currentActions.onError("一条消息最多添加 $MAX_IMAGES_PER_MESSAGE 张图片")
                            else -> images += picked
                        }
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
    val voiceBusy = recordingVoice || finishingVoice || pendingVoice != null || props.transcribingVoice

    fun toggleRecording() {
        if (recordingVoice) {
            stopVoiceIntoChoice()
            return
        }
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) beginVoiceRecord() else {
            pickerOwner = sessionId
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun trySend() {
        if (props.uploadingFile) {
            haptics?.reject()
            currentActions.onError("附件仍在上传，请等待完成后再发送")
            return
        }
        if (encodingImagesCount > 0) {
            haptics?.reject()
            currentActions.onError("图片仍在处理中，请稍候再发送")
            return
        }
        if (images.size > MAX_IMAGES_PER_MESSAGE) {
            haptics?.reject()
            currentActions.onError("一条消息最多发送 $MAX_IMAGES_PER_MESSAGE 张图片")
            return
        }
        val total = images.sumOf { it.attachment.base64.length }
        if (total > MAX_TOTAL_BYTES * 4 / 3) {
            haptics?.reject()
            currentActions.onError("图片太大，请减少张数")
            return
        }
        val cur = draft.value
        val accepted = submit(cur.text, images.map { it.attachment }, steerMode, cur.selection.end)
        if (!accepted) {
            // On the home page the message leaves only once its conversation exists, so nothing is cleared yet.
            if (!props.firstMessage) haptics?.reject()
            return
        }
        haptics?.click()
        replaceTextAndMoveCursor("")
        currentActions.onDraftChange("")
        steerMode = false
        currentActions.onClearFileRefs()
        images.clear()
    }

    val canSend = !props.busy && canSendPrompt(
        enabled = (enabled || props.offlineQueueEnabled) && !voiceBusy,
        uploadingFile = props.uploadingFile,
        encodingImages = encodingImagesCount > 0,
        text = if (draft.hasNonBlankText) "x" else "",
        imageCount = images.size,
        stagedFileCount = props.stagedFiles.size,
    )
    val hasContent = draft.hasNonBlankText || images.isNotEmpty() || props.stagedFiles.isNotEmpty()

    // Hidden means a request panel is docked instead, and that panel already keeps clear of the gesture bar.
    val away = props.hidden && !voiceBusy
    Column(if (away) Modifier else Modifier.navigationBarsPadding()) {
        if (away) return@Column
        // Slim bar while reading earlier messages.
        if (collapsed && !voiceBusy) {
            CollapsedComposerBar(
                status = status,
                draft = draft,
                running = running,
                enabled = enabled,
                offlineQueueEnabled = props.offlineQueueEnabled,
                attachCount = images.size + props.stagedFiles.size,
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
                picturesOnly = props.firstMessage,
                showHostControls = props.showHostControls && !props.firstMessage,
                onTakePhoto = {
                    showAttachMenu = false
                    launchCameraCapture()
                },
                onRecordVideo = {
                    showAttachMenu = false
                    launchVideoCapture()
                },
                onPickMedia = {
                    showAttachMenu = false
                    pickerOwner = sessionId
                    mediaPicker.launch(
                        PickVisualMediaRequest(
                            if (props.firstMessage) ActivityResultContracts.PickVisualMedia.ImageOnly
                            else ActivityResultContracts.PickVisualMedia.ImageAndVideo,
                        ),
                    )
                },
                onPickFile = {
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
                    showAttachMenu = false
                    currentActions.onOpenHostOps()
                },
            )
        }

        props.failedSend?.takeIf { it.sessionId == sessionId }?.let { record ->
            NoticeBar(
                title = FailedSendRestore.notice(record),
                body = FailedSendRestore.preview(record).takeIf { it.isNotEmpty() },
                tone = Tone.Danger,
                modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp),
            ) {
                TextAction(if (restoringFailedSend) "找回中" else "找回", { restoreFailedSend(record) }, enabled = !restoringFailedSend)
                TextAction("丢弃", { currentActions.onConsumeFailedSend(record) }, color = p.text2, enabled = !restoringFailedSend)
            }
        }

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
                onRegen = { currentActions.onRegenGhost(item.text) },
                onDismiss = { currentActions.onDismissGhost(item.key) },
            )
        }

        val placeholder = props.placeholder?.takeIf { enabled } ?: when {
            !enabled && props.offlineQueueEnabled -> "已断开，发送会先暂存"
            !enabled -> "电脑未连接"
            running && steerMode -> "插话，马上生效"
            running -> "接着说，会排队发送"
            else -> "发消息"
        }
        val oneLine = LocalWindowLayout.current.isCompactHeight
        val attachButton: @Composable () -> Unit = {
            IconBtn(
                if (showAttachMenu) Icons.close else Icons.add,
                if (showAttachMenu) "收起附件" else "添加附件",
                { showAttachMenu = !showAttachMenu },
                tint = if (showAttachMenu) p.accent else p.text2,
                enabled = enabled,
                size = 40.dp,
                iconSize = 23.dp,
            )
        }
        val input: @Composable (Modifier) -> Unit = { m ->
            ComposerTextInput(
                draft = draft,
                placeholder = placeholder,
                focusRequester = focusRequester,
                onFocusChanged = actions.onInputFocusChanged,
                maxLines = if (oneLine) 3 else 7,
                modifier = m,
            )
        }
        val buttons: @Composable RowScope.() -> Unit = {
            quota?.invoke()
            if (running && hasContent) {
                SteerToggle(steerMode) { steerMode = !steerMode }
                Spacer(Modifier.width(2.dp))
            }
            if (!(running && hasContent)) {
                IconBtn(
                    if (recordingVoice) Icons.stop else Icons.mic,
                    if (recordingVoice) "结束录音" else "语音输入",
                    ::toggleRecording,
                    tint = if (recordingVoice) p.danger else p.text2,
                    enabled = enabled && !props.busy && !finishingVoice && !props.transcribingVoice && !stagingVoice && (recordingVoice || pendingVoice == null),
                    size = 40.dp,
                    iconSize = 21.dp,
                )
                Spacer(Modifier.width(2.dp))
            }
            if (running) {
                StopButton(filled = !hasContent) { currentActions.onStop() }
                if (hasContent) Spacer(Modifier.width(4.dp))
            }
            if (!running || hasContent) SendButton(enabled = canSend, busy = props.busy, onClick = ::trySend)
        }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp)
                .floating(Radius.large),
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
                    allowAttach = !props.firstMessage,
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
            if (oneLine) {
                // Phone held sideways: one row, the rest of the height belongs to the conversation.
                ComposerStatusLine(status, Modifier.padding(top = 2.dp))
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val choiceRoom = maxWidth * 0.36f
                    Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        attachButton()
                        input(Modifier.weight(1f).padding(horizontal = 4.dp))
                        ComposerChoices(model, access, Modifier.widthIn(max = choiceRoom))
                        buttons()
                    }
                }
            } else {
                input(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 10.dp))
                ComposerStatusLine(status)
                Row(Modifier.padding(start = 3.dp, end = 6.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    attachButton()
                    ComposerChoices(model, access, Modifier.weight(1f))
                    buttons()
                }
            }
        }
    }
}

/** Card that floats above the page: soft shadow in the light, a hairline in the dark. */
@Composable
internal fun Modifier.floating(shape: Shape): Modifier {
    val p = LocalPalette.current
    return when {
        LocalGlassStyle.current.active -> panel(shape, bar = true)
        p.isDark -> this.clip(shape).background(p.card).border(1.dp, p.stroke, shape)
        else -> this
            .shadow(9.dp, shape, clip = false, ambientColor = ShadowTint.copy(alpha = 0.55f), spotColor = ShadowTint.copy(alpha = 0.55f))
            .clip(shape)
            .background(p.card)
    }
}

@Composable
private fun SendButton(enabled: Boolean, busy: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .liquidPress(source, Motion.PRESS_SCALE)
            .size(42.dp)
            .clip(CircleShape)
            .background(if (enabled || busy) p.accent else p.tint)
            .clickable(source, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "发送" },
        contentAlignment = Alignment.Center,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = p.onAccent, strokeWidth = 2.dp)
        else Icon(Icons.send, null, tint = if (enabled) p.onAccent else p.accent.copy(alpha = 0.7f), modifier = Modifier.size(21.dp))
    }
}

/** Takes the place of the send button, so it ignores the second half of a double tap on send. */
@Composable
private fun StopButton(filled: Boolean, onStop: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val armed = rememberArmed(Unit)
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .liquidPress(source, Motion.PRESS_SCALE)
            .size(42.dp)
            .clip(CircleShape)
            .background(if (filled) p.accent else p.cardHigh)
            .clickable(source, LocalIndication.current, role = Role.Button) { if (armed) { haptics?.reject(); onStop() } }
            .semantics { contentDescription = "中断" },
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.stop, null, tint = if (filled) p.onAccent else p.danger, modifier = Modifier.size(23.dp)) }
}

/** What happens to text sent while the computer is busy: wait in line, or cut in right away. */
@Composable
private fun SteerToggle(steer: Boolean, onToggle: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Text(
        if (steer) "插话" else "排队",
        style = MaterialTheme.typography.labelLarge,
        color = if (steer) p.accent else p.text2,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(Radius.small)
            .background(if (steer) p.tint else p.cardHigh)
            .clickable { haptics?.tick(); onToggle() }
            .wrapContentHeight()
            .padding(horizontal = 9.dp),
    )
}

@Composable
private fun CollapsedComposerBar(
    status: List<ComposerStatus>,
    draft: ComposerDraftHolder,
    running: Boolean,
    enabled: Boolean,
    offlineQueueEnabled: Boolean,
    attachCount: Int,
    onExpand: () -> Unit,
    onStop: () -> Unit,
) {
    val p = LocalPalette.current
    val collapsedText = draft.value.text
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp)
            .floating(RoundedCornerShape(24.dp)),
    ) {
    ComposerStatusLine(status, Modifier.padding(top = 2.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onExpand)
            .padding(start = 18.dp, end = if (running) 5.dp else 18.dp)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (running) {
            WaterRipple(width = 30.dp)
            Spacer(Modifier.width(10.dp))
        }
        Text(
            collapsedText.replace('\n', ' ').ifBlank {
                when {
                    !enabled && offlineQueueEnabled -> "已断开，点这里写好先存着"
                    !enabled -> "电脑未连接"
                    running -> "电脑正在处理，点这里补充"
                    attachCount > 0 -> "已选 $attachCount 个附件"
                    else -> "发消息"
                }
            },
            style = MaterialTheme.typography.bodyMedium,
            fontSize = 15.5.fsp,
            color = if (collapsedText.isBlank()) p.muted else p.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (attachCount > 0 && collapsedText.isNotBlank()) {
            Text("$attachCount 个附件", style = MaterialTheme.typography.labelMedium, color = p.accent, maxLines = 1, softWrap = false)
        }
        if (running) IconBtn(Icons.stop, "中断", onStop, tint = p.danger, size = 40.dp, iconSize = 23.dp)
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
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 8.dp)
            .heightIn(max = 280.dp)
            .floating(RoundedCornerShape(20.dp)),
        contentPadding = PaddingValues(vertical = 6.dp),
    ) {
        items(suggestions, key = { it.name }) { c ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable { onPick(c) }
                    .padding(horizontal = 18.dp, vertical = 9.dp),
            ) {
                Text("/" + c.name, style = MaterialTheme.typography.titleSmall.copy(fontFamily = Mono), color = p.accent)
                val desc = com.bslab.dshmuscle.data.TextLocalization.localizeSlashCommandDescription(c.name, c.description)
                desc?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = p.text2, maxLines = 2) }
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
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 8.dp)
            .heightIn(max = 240.dp)
            .floating(RoundedCornerShape(20.dp)),
        contentPadding = PaddingValues(vertical = 6.dp),
    ) {
        items(fileRefs, key = { it.path }) { ref ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp)
                    .clickable { onPick(ref) }
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (ref.isDir) Icons.folder else fileIcon(ref.path), null, tint = if (ref.isDir) p.accent else p.text2, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(ref.path, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ComposerAttachMenu(
    enabled: Boolean,
    picturesOnly: Boolean,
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
            .padding(horizontal = 12.dp)
            .padding(bottom = 8.dp)
            .floating(RoundedCornerShape(20.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionTile(Icons.camera, "拍照", Modifier.weight(1f), enabled = enabled, onLongClick = if (picturesOnly) null else onRecordVideo, onClick = onTakePhoto)
            ActionTile(Icons.photo, "相册", Modifier.weight(1f), enabled = enabled, onClick = onPickMedia)
            if (!picturesOnly) {
                ActionTile(Icons.video, "录像", Modifier.weight(1f), enabled = enabled, onClick = onRecordVideo)
                ActionTile(Icons.file, "文件", Modifier.weight(1f), enabled = enabled, onClick = onPickFile)
            }
        }
        if (showHostControls) {
            Text("控制电脑屏幕", style = MaterialTheme.typography.labelMedium, color = p.muted, modifier = Modifier.padding(start = 4.dp, top = 2.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionTile(Icons.screenOff, "息屏", Modifier.weight(1f), enabled = enabled) { onHostDisplayAction(HostDisplayAction.Sleep) }
                ActionTile(Icons.screenOn, "亮屏", Modifier.weight(1f), enabled = enabled) { onHostDisplayAction(HostDisplayAction.Wake) }
                ActionTile(Icons.lock, "锁屏", Modifier.weight(1f), enabled = enabled) { onHostDisplayAction(HostDisplayAction.Lock) }
                ActionTile(Icons.computer, "维护", Modifier.weight(1f), enabled = enabled, onClick = onOpenHostOps)
            }
        }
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
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 8.dp)
            .panel(Radius.medium, p.tint)
            .combinedClickable(onClick = onFill, onLongClick = onSendDirect)
            .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.model, null, tint = p.accent, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(9.dp))
        Text(
            item.text,
            style = MaterialTheme.typography.bodyMedium,
            color = p.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconBtn(Icons.send, "直接发送建议", onSendDirect, tint = p.accent, size = 36.dp, iconSize = 18.dp)
        if (regenerating) {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(15.dp), color = p.accent, strokeWidth = 1.8.dp)
            }
        } else {
            IconBtn(Icons.refresh, "换一条建议", onRegen, tint = p.text2, size = 36.dp, iconSize = 16.dp)
        }
        IconBtn(Icons.close, "关闭建议", onDismiss, tint = p.text2, size = 36.dp, iconSize = 16.dp)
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
            Modifier.horizontalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            images.forEachIndexed { i, img ->
                Box {
                    Image(img.preview, "已选图片 ${i + 1}", contentScale = ContentScale.Crop, modifier = Modifier.size(72.dp).clip(Radius.small))
                    Box(
                        Modifier.align(Alignment.TopEnd).size(32.dp).clip(CircleShape).clickable { onRemoveImage(i) }.padding(5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(22.dp).clip(CircleShape).background(Color(0xA6091420)), contentAlignment = Alignment.Center) {
                            Icon(Icons.close, "移除", tint = Color.White, modifier = Modifier.size(13.dp))
                        }
                    }
                }
            }
        }
    }
    if (stagedFiles.isNotEmpty() || uploadingFile) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (uploadingFile) {
                CircularProgressIndicator(Modifier.size(15.dp), color = p.accent, strokeWidth = 1.8.dp)
                Text("上传中", style = MaterialTheme.typography.bodySmall, color = p.text2)
            }
            stagedFiles.forEach { f ->
                Row(
                    Modifier.heightIn(min = 38.dp).clip(Radius.small).background(p.cardHigh).padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(fileIcon(f.name), null, tint = p.accent, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(7.dp))
                    Text(f.name, style = MaterialTheme.typography.bodySmall, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(formatFileSize(f.bytes), style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1)
                    IconBtn(Icons.close, "移除", { onRemoveStagedFile(f.receiptId) }, tint = p.muted, size = 36.dp, iconSize = 14.dp)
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
    allowAttach: Boolean,
    enabled: Boolean,
    onCancelRecord: () -> Unit,
    onFinishRecord: () -> Unit,
    onDiscardPending: () -> Unit,
    onTranscribePending: (PendingVoice) -> Unit,
    onAttachPending: (PendingVoice) -> Unit,
) {
    val p = LocalPalette.current
    fun clock(total: Int) = "%02d:%02d".format(total / 60, total % 60)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 12.dp)
            .heightIn(min = 46.dp)
            .clip(Radius.small)
            .background(if (recordingVoice) p.dangerSoft else p.cardHigh)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (recordingVoice) {
            Dot(p.danger, pulse = true, size = 8)
            Spacer(Modifier.width(10.dp))
            Text("录音 ${clock(recordSeconds)}", style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, modifier = Modifier.weight(1f))
            TextAction("取消", onCancelRecord, color = p.text2)
            TextAction("完成", onFinishRecord)
        } else if (pendingVoice != null) {
            Text(
                if (stagingVoice) "正在存 ${clock(pendingVoice.durationSeconds)}" else "已录 ${clock(pendingVoice.durationSeconds)}",
                style = MaterialTheme.typography.bodyMedium,
                color = p.text,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            TextAction("丢弃", onDiscardPending, color = p.text2, enabled = !stagingVoice)
            if (allowAttach) TextAction("发原声", { onAttachPending(pendingVoice) }, color = p.text2, enabled = enabled && !stagingVoice)
            TextAction("转文字", { onTranscribePending(pendingVoice) }, enabled = enabled && !stagingVoice && !transcribingVoice)
        } else {
            WaterRipple(width = 30.dp)
            Spacer(Modifier.width(10.dp))
            Text("电脑正在把语音转成文字", style = MaterialTheme.typography.bodyMedium, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun ComposerTextInput(
    draft: ComposerDraftHolder,
    placeholder: String,
    focusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit = {},
    maxLines: Int = 7,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val baseStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.fsp)
    val textStyle = remember(baseStyle, p.text) { baseStyle.copy(color = p.text) }
    val cursorBrush = remember(p.accent) { SolidColor(p.accent) }
    val current = draft.value
    BasicTextField(
        value = current,
        onValueChange = draft.onValueChange,
        textStyle = textStyle,
        cursorBrush = cursorBrush,
        maxLines = maxLines,
        modifier = modifier
            .focusRequester(focusRequester)
            .onFocusChanged { onFocusChanged(it.isFocused) },
        decorationBox = { innerTextField ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (current.text.isEmpty()) {
                    Text(placeholder, color = p.muted, style = baseStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                innerTextField()
            }
        },
    )
}

/** A choice shown inside the composer: plain text, optionally opening a picker. */
@Composable
internal fun ComposerChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = LocalPalette.current.text,
    strong: Boolean = false,
    chevron: Boolean = false,
    close: Boolean = false,
    label: String? = null,
    maxTextWidth: Dp = 168.dp,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(
        modifier
            .heightIn(min = 38.dp)
            .clip(Radius.small)
            .clickable(role = Role.Button) { haptics?.tick(); onClick() }
            .let { m -> if (label != null) m.semantics { contentDescription = label } else m }
            .padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            fontSize = 13.5.fsp,
            fontWeight = if (strong) FontWeight.Medium else FontWeight.Normal,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = maxTextWidth),
        )
        if (chevron || close) {
            Spacer(Modifier.width(3.dp))
            Icon(if (close) Icons.close else Icons.expand, null, tint = p.muted, modifier = Modifier.size(if (close) 13.dp else 15.dp))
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
