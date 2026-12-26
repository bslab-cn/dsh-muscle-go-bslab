package com.bslab.dshmuscle.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bslab.dshmuscle.data.VoiceRecorder
import java.io.ByteArrayOutputStream
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.max
import kotlin.math.sin
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.DeliverableAnnotationModel
import com.bslab.dshmuscle.data.FreefallActiveTask
import com.bslab.dshmuscle.data.FreefallScreenClient
import com.bslab.dshmuscle.data.HostDisplayAction
import com.bslab.dshmuscle.data.ImageAttachment
import com.bslab.dshmuscle.data.RemoteActionSerializer
import com.bslab.dshmuscle.data.RemoteDisplay
import com.bslab.dshmuscle.data.RemoteWindow
import com.bslab.dshmuscle.data.clampZoomOffset
import com.bslab.dshmuscle.data.freefallModeLabel
import com.bslab.dshmuscle.data.mapTapToRemotePoint
import com.bslab.dshmuscle.data.matchVoiceDisplayCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ScreenBg = Color(0xFF0A0D12)
private val BarBg = Color(0xFF141923)
private val PillBg = Color(0xFF1E2533)
private val PadBg = Color(0xFF121720)
private val BorderCol = Color(0xFF2B3447)

private enum class ScreenQuality(
    val label: String,
    val maxEdge: Int,
    val quality: Int,
    val paceMs: Long,
    val idlePaceMs: Long,
) {
    Smooth("流畅", maxEdge = 680, quality = 48, paceMs = 520L, idlePaceMs = 1050L),
    Hd("高清", maxEdge = 1280, quality = 76, paceMs = 380L, idlePaceMs = 780L),
    Ultra("超清", maxEdge = 1920, quality = 86, paceMs = 420L, idlePaceMs = 800L);

    fun next(): ScreenQuality = when (this) {
        Smooth -> Hd
        Hd -> Ultra
        Ultra -> Smooth
    }
}

private enum class AnnotTool(val label: String) {
    Oval("红圈"),
    Arrow("箭头"),
    Freehand("涂鸦"),
    Eraser("橡皮擦"),
}

private data class AnnotStroke(
    val tool: AnnotTool,
    val colorArgb: Int,
    /** Normalized [0f..1f] coordinates relative to the captured bitmap width/height. */
    val points: List<Offset>,
)

private val AnnotColors = listOf(
    Color(0xFFFF3B30), // Vivid Red
    Color(0xFFFFD60A), // Fluorescent Yellow
    Color(0xFF32D74B), // Bright Mint Green
)

/** Full-screen live Mac remote screen viewer & dual-mode touch/trackpad controller (Freefall). */
@Composable
fun RemoteScreenOverlay(
    sessionId: String,
    client: FreefallScreenClient,
    showDisplayControls: Boolean = false,
    onHostDisplayAction: (HostDisplayAction) -> Unit = {},
    onAskAiWithScreen: (ImageAttachment) -> Unit,
    onSendAnnotatedScreen: (ImageAttachment, String) -> Unit = { img, _ -> onAskAiWithScreen(img) },
    onTranscribeVoice: (suspend (ByteArray) -> String)? = null,
    stylusDoubleTapEvents: SharedFlow<Unit>? = null,
    onToast: (String) -> Unit,
    onClose: () -> Unit,
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val voiceRecorder = remember { VoiceRecorder() }
    var voiceRecording by remember { mutableStateOf(false) }
    var voiceTranscribing by remember { mutableStateOf(false) }
    var voiceSec by remember { mutableIntStateOf(0) }
    var lastVoiceCmd by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { voiceRecorder.cancel() }
    }

    LaunchedEffect(voiceRecording) {
        if (!voiceRecording) {
            voiceSec = 0
            return@LaunchedEffect
        }
        while (voiceRecording) {
            voiceSec = voiceRecorder.elapsedSeconds()
            delay(250)
        }
    }

    var displays by remember { mutableStateOf<List<RemoteDisplay>>(emptyList()) }
    var selectedDisplayId by remember { mutableStateOf<Int?>(null) }
    var availableModes by remember { mutableStateOf(listOf("dry-run")) }
    var currentMode by remember { mutableStateOf("dry-run") }
    var driveConsent by remember { mutableStateOf(false) }
    var activeTasks by remember { mutableStateOf<List<FreefallActiveTask>>(emptyList()) }

    var paused by remember { mutableStateOf(false) }
    var screenQuality by remember(layout.isTablet) {
        mutableStateOf(if (layout.isTablet) ScreenQuality.Ultra else ScreenQuality.Smooth)
    }
    var sleeping by remember { mutableStateOf(false) }
    var idleZeroBw by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var latencyMs by remember { mutableLongStateOf(0L) }

    var frameBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var lastFrameBytes by remember { mutableStateOf<ByteArray?>(null) }
    var lastHash by remember { mutableStateOf<String?>(null) }
    var isSharp by remember { mutableStateOf(false) }
    var screenW by remember { mutableIntStateOf(1280) }
    var screenH by remember { mutableIntStateOf(720) }
    var originX by remember { mutableIntStateOf(0) }
    var originY by remember { mutableIntStateOf(0) }

    var touchpadMode by remember { mutableStateOf(false) }
    var doubleTapMode by remember { mutableStateOf(false) }
    var showKeysBar by remember { mutableStateOf(false) }
    var showTypeDialog by remember { mutableStateOf(false) }
    var showTaskDialog by remember { mutableStateOf(false) }
    var windowsList by remember { mutableStateOf<List<RemoteWindow>?>(null) }
    var tapRipple by remember { mutableStateOf<Pair<Offset, Boolean>?>(null) }

    var zoomScale by remember { mutableFloatStateOf(1f) }
    var zoomOffset by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    // Circle-to-ask visual annotation state
    var annotateMode by remember { mutableStateOf(false) }
    var pausedBeforeAnnotate by remember { mutableStateOf(false) }
    var annotTool by remember { mutableStateOf(AnnotTool.Oval) }
    var lastAnnotDrawingTool by remember { mutableStateOf(AnnotTool.Oval) }
    var annotColor by remember { mutableStateOf(AnnotColors.first()) }
    var annotStrokes by remember { mutableStateOf<List<AnnotStroke>>(emptyList()) }
    var activeStroke by remember { mutableStateOf<AnnotStroke?>(null) }
    var annotPrompt by remember { mutableStateOf("") }
    var exportingAnnot by remember { mutableStateOf(false) }

    // Stylus real-cursor hover & right-click toggle state
    var stylusHoverPos by remember { mutableStateOf<Offset?>(null) }
    var lastHoverMacPoint by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var lastHoverSentAtMs by remember { mutableLongStateOf(0L) }
    var nextStylusClickRight by remember { mutableStateOf(false) }

    LaunchedEffect(stylusDoubleTapEvents) {
        stylusDoubleTapEvents?.collect {
            haptics?.tick()
            if (annotateMode) {
                if (annotTool == AnnotTool.Eraser) {
                    annotTool = lastAnnotDrawingTool
                    onToast("已切回${annotTool.label}")
                } else {
                    lastAnnotDrawingTool = annotTool
                    annotTool = AnnotTool.Eraser
                    onToast("已切到橡皮擦")
                }
            } else {
                nextStylusClickRight = !nextStylusClickRight
                onToast(if (nextStylusClickRight) "下一次笔尖点击触发 Mac 右键" else "已恢复左键点击")
            }
        }
    }

    fun enterAnnotateMode() {
        val bytes = lastFrameBytes
        if (bytes == null || bytes.isEmpty() || frameBitmap == null) {
            onToast("暂无画面可标注，请稍候")
            return
        }
        pausedBeforeAnnotate = paused
        paused = true
        touchpadMode = false
        showKeysBar = false
        zoomScale = 1f
        zoomOffset = Offset.Zero
        annotStrokes = emptyList()
        activeStroke = null
        annotPrompt = ""
        annotateMode = true
    }

    fun exitAnnotateMode() {
        annotateMode = false
        annotStrokes = emptyList()
        activeStroke = null
        paused = pausedBeforeAnnotate
    }

    fun exportAndDispatchAnnotated(directSend: Boolean) {
        val bytes = lastFrameBytes
        if (bytes == null || bytes.isEmpty()) {
            onToast("暂无可导出的画面")
            return
        }
        if (exportingAnnot) return
        exportingAnnot = true
        val strokesSnapshot = annotStrokes
        val promptSnapshot = annotPrompt
        scope.launch {
            val attachment = withContext(Dispatchers.Default) {
                runCatching {
                    val outBytes = if (strokesSnapshot.isEmpty()) bytes else renderAnnotatedJpeg(bytes, strokesSnapshot)
                    val b64 = Base64.encodeToString(outBytes, Base64.NO_WRAP)
                    ImageAttachment("image/jpeg", b64, if (strokesSnapshot.isEmpty()) "mac-screen.jpg" else "mac-screen-annotated.jpg")
                }.getOrNull()
            }
            exportingAnnot = false
            if (attachment == null) {
                onToast("合成标注图片失败")
            } else {
                annotateMode = false
                if (directSend) {
                    onSendAnnotatedScreen(attachment, promptSnapshot)
                } else {
                    onAskAiWithScreen(attachment)
                }
            }
        }
    }

    // Strictly ordered FIFO input queue (coalesces touchpad deltas & flushes before clicks/keys)
    val actionSerializer = remember(sessionId, client, scope) {
        RemoteActionSerializer(
            scope = scope,
            onMoveFlush = { dx, dy ->
                client.move(sessionId, dx, dy, originX, originY, screenW, screenH)
            },
        )
    }
    DisposableEffect(actionSerializer) {
        onDispose { actionSerializer.clearPending() }
    }

    // Re-clamp zoom pan offset if remote screen resolution changes while zoomed in
    LaunchedEffect(screenW, screenH) {
        if (boxSize.width > 0 && boxSize.height > 0) {
            val (cx, cy) = clampZoomOffset(
                offsetX = zoomOffset.x,
                offsetY = zoomOffset.y,
                boxW = boxSize.width.toFloat(),
                boxH = boxSize.height.toFloat(),
                zoomScale = zoomScale,
                screenW = screenW,
                screenH = screenH,
            )
            zoomOffset = Offset(cx, cy)
        }
    }

    suspend fun refreshStatus() {
        runCatching { client.status(sessionId) }
            .onSuccess { st ->
                displays = st.displays
                availableModes = st.availableModes
                currentMode = st.currentMode
                driveConsent = st.driveConsent
                activeTasks = st.activeTasks
                sleeping = st.sleeping
                if (selectedDisplayId == null || st.displays.none { it.displayId == selectedDisplayId }) {
                    selectedDisplayId = st.defaultDisplayId ?: st.displays.firstOrNull()?.displayId
                }
                error = null
            }
            .onFailure { e ->
                error = com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(e, "连接电脑副屏失败")
            }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var inBackground by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> inBackground = true
                Lifecycle.Event.ON_RESUME -> inBackground = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Continuous adaptive frame streaming loop (auto-pauses when app goes to background)
    LaunchedEffect(sessionId, selectedDisplayId, paused, inBackground, screenQuality) {
        if (displays.isEmpty() && !inBackground) refreshStatus()
        var tick = 0
        while (isActive && !paused && !inBackground) {
            val start = System.currentTimeMillis()
            val maxEdge = screenQuality.maxEdge
            val quality = screenQuality.quality
            var paceMs = screenQuality.paceMs
            runCatching {
                client.frame(
                    sessionId = sessionId,
                    displayId = selectedDisplayId,
                    maxEdge = maxEdge,
                    quality = quality,
                    lastHash = lastHash,
                    wasSharp = isSharp,
                )
            }.onSuccess { f ->
                val elapsed = System.currentTimeMillis() - start
                latencyMs = elapsed
                error = null
                if (f.sleeping) {
                    sleeping = true
                    idleZeroBw = true
                    paceMs = 1200L
                } else if (f.unchanged) {
                    sleeping = false
                    idleZeroBw = true
                    isSharp = f.sharp
                    paceMs = screenQuality.idlePaceMs
                } else {
                    sleeping = false
                    idleZeroBw = false
                    val bytes = f.jpegBytes
                    if (bytes != null && bytes.isNotEmpty()) {
                        val bmp = withContext(Dispatchers.Default) {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                        }
                        if (bmp != null) {
                            frameBitmap = bmp
                            lastFrameBytes = bytes
                            lastHash = f.frameHash
                            isSharp = f.sharp
                            f.width?.let { screenW = it }
                            f.height?.let { screenH = it }
                            f.originX?.let { originX = it }
                            f.originY?.let { originY = it }
                        }
                    }
                }
            }.onFailure { e ->
                error = com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(e, "画面中断")
                paceMs = 900L
            }
            tick++
            val statusEvery = if (activeTasks.isNotEmpty()) 5 else 20
            if (tick % statusEvery == 0) refreshStatus()
            val wait = (paceMs - (System.currentTimeMillis() - start)).coerceAtLeast(80L)
            delay(wait)
        }
    }

    fun postAction(toast: String? = null, block: suspend () -> Unit) {
        actionSerializer.enqueue(
            onSuccess = { if (!toast.isNullOrBlank()) onToast(toast) },
            onError = { onToast(com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(it, "操作失败")) },
            block = block,
        )
    }

    fun scrollTargetPoint(): Pair<Int, Int> {
        val mapped = mapTapToRemotePoint(
            tapX = boxSize.width / 2f,
            tapY = boxSize.height / 2f,
            boxW = boxSize.width.toFloat(),
            boxH = boxSize.height.toFloat(),
            screenW = screenW,
            screenH = screenH,
            originX = originX,
            originY = originY,
            zoomScale = zoomScale,
            offsetX = zoomOffset.x,
            offsetY = zoomOffset.y,
        )
        return mapped ?: Pair(originX + screenW / 2, originY + screenH / 2)
    }

    fun cycleDisplay() {
        if (displays.size <= 1) {
            onToast(displays.firstOrNull()?.detailLabel ?: "当前仅检测到 1 块屏幕")
            return
        }
        val idx = displays.indexOfFirst { it.displayId == selectedDisplayId }.coerceAtLeast(0)
        val next = displays[(idx + 1) % displays.size]
        selectedDisplayId = next.displayId
        lastHash = null
        zoomScale = 1f
        zoomOffset = Offset.Zero
        onToast("已切换至 ${next.detailLabel}")
    }

    fun cycleMode() {
        val ordered = listOf("dry-run", "background", "drive").filter { it in availableModes }
        if (ordered.size <= 1) {
            val hint = if (!driveConsent) "电脑端未开启 Allow Drive，当前仅开放演练" else "当前仅开放单一模式"
            onToast(hint)
            return
        }
        val idx = ordered.indexOf(currentMode).coerceAtLeast(0)
        val next = ordered[(idx + 1) % ordered.size]
        postAction("已切换至${freefallModeLabel(next)}模式") {
            client.setMode(sessionId, next)
            currentMode = next
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(ScreenBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // Compact top control bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(BarBg)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                Icon(Icons.back, "返回聊天", tint = Color.White, modifier = Modifier.size(20.dp))
            }
            val currentDisplay = displays.firstOrNull { it.displayId == selectedDisplayId }
            ScreenPill(
                text = currentDisplay?.label ?: "副屏",
                color = Color.White,
                bg = PillBg,
                onClick = ::cycleDisplay,
            )
            val modeColor = when (currentMode) {
                "drive" -> p.mint
                "background" -> p.accent
                else -> p.amber
            }
            ScreenPill(
                text = freefallModeLabel(currentMode),
                color = modeColor,
                bg = modeColor.copy(alpha = 0.16f),
                onClick = ::cycleMode,
            )
            ScreenPill(
                text = screenQuality.label,
                color = when (screenQuality) {
                    ScreenQuality.Ultra -> p.mint
                    ScreenQuality.Hd -> p.accent
                    ScreenQuality.Smooth -> Color.White.copy(alpha = 0.8f)
                },
                bg = PillBg,
                onClick = {
                    screenQuality = screenQuality.next()
                    lastHash = null
                    isSharp = false
                },
            )
            Spacer(Modifier.weight(1f))
            val statusText = when {
                paused -> "已暂停"
                sleeping -> "休眠"
                idleZeroBw -> "静止"
                latencyMs > 0 -> "${latencyMs}ms"
                else -> "连接中"
            }
            Text(statusText, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.6f))
            IconButton(onClick = { paused = !paused }, modifier = Modifier.size(34.dp)) {
                Icon(if (paused) Icons.play else Icons.pause, "暂停/继续", tint = Color.White, modifier = Modifier.size(18.dp))
            }
            if (activeTasks.isNotEmpty() || currentMode == "drive") {
                ScreenPill(
                    text = "急停",
                    color = Color.White,
                    bg = p.danger.copy(alpha = 0.85f),
                    onClick = {
                        actionSerializer.clearPending()
                        postAction("已发送急停") { client.stop(sessionId); refreshStatus() }
                    },
                )
            }
        }

        // Active Freefall AI task banner
        activeTasks.firstOrNull()?.let { task ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(p.accent.copy(alpha = 0.18f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(Modifier.size(12.dp), color = p.accent, strokeWidth = 1.8.dp)
                Text(
                    "Freefall 执行中：${task.text}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Voice command status banner (recording / transcribing)
        if (voiceRecording || voiceTranscribing) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (voiceRecording) Color(0xFFD32F2F) else p.accent.copy(alpha = 0.28f))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (voiceTranscribing) {
                    CircularProgressIndicator(Modifier.size(13.dp), color = Color.White, strokeWidth = 1.8.dp)
                } else {
                    Dot(Color.White, pulse = true, size = 8)
                }
                Text(
                    if (voiceRecording) "正在录音 ${voiceSec}s · 说完再点「语音控电脑」直接执行" else "正在识别语音并下发 Freefall…",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (voiceRecording) {
                    ScreenPill("取消", Color.White, Color(0x55000000)) {
                        haptics?.reject()
                        voiceRecorder.cancel()
                        voiceRecording = false
                        onToast("已取消语音指令")
                    }
                }
            }
        }

        // Annotation toolbar when circle-to-ask mode is active
        AnimatedVisibility(annotateMode) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1F1620))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("画圈标注", style = MaterialTheme.typography.labelMedium, color = Color(0xFFFF6B6B))
                AnnotTool.entries.forEach { tool ->
                    val selected = annotTool == tool
                    ScreenPill(
                        text = tool.label,
                        color = if (selected) Color.White else Color.White.copy(alpha = 0.72f),
                        bg = if (selected) Color(0xFFE53935) else PillBg,
                        onClick = {
                            annotTool = tool
                            if (tool != AnnotTool.Eraser) lastAnnotDrawingTool = tool
                        },
                    )
                }
                AnnotColors.forEach { col ->
                    val selected = annotColor == col
                    Box(
                        Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(col)
                            .border(if (selected) 2.5.dp else 1.dp, if (selected) Color.White else BorderCol, CircleShape)
                            .clickable { annotColor = col },
                    )
                }
                ScreenPill("撤销", Color.White, PillBg) {
                    if (annotStrokes.isNotEmpty()) annotStrokes = annotStrokes.dropLast(1)
                }
                ScreenPill("清空", Color.White.copy(alpha = 0.8f), PillBg) {
                    annotStrokes = emptyList()
                }
                ScreenPill("退出", Color.White.copy(alpha = 0.85f), PillBg) {
                    exitAnnotateMode()
                }
            }
        }

        // Main screen canvas
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { newSize ->
                    boxSize = newSize
                    val (cx, cy) = clampZoomOffset(
                        offsetX = zoomOffset.x,
                        offsetY = zoomOffset.y,
                        boxW = newSize.width.toFloat(),
                        boxH = newSize.height.toFloat(),
                        zoomScale = zoomScale,
                        screenW = screenW,
                        screenH = screenH,
                    )
                    zoomOffset = Offset(cx, cy)
                }
                .pointerInput(annotateMode, annotTool, annotColor, frameBitmap, boxSize) {
                    if (annotateMode) {
                        detectDragGestures(
                            onDragStart = { pos ->
                                val bmp = frameBitmap ?: return@detectDragGestures
                                val rect = computeFittedRect(boxSize.width.toFloat(), boxSize.height.toFloat(), bmp.width, bmp.height)
                                    ?: return@detectDragGestures
                                val norm = toNormalizedPoint(pos, rect)
                                activeStroke = AnnotStroke(annotTool, annotColor.toArgb(), listOf(norm, norm))
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val bmp = frameBitmap ?: return@detectDragGestures
                                val rect = computeFittedRect(boxSize.width.toFloat(), boxSize.height.toFloat(), bmp.width, bmp.height)
                                    ?: return@detectDragGestures
                                val cur = activeStroke ?: return@detectDragGestures
                                val norm = toNormalizedPoint(change.position, rect)
                                activeStroke = when (cur.tool) {
                                    AnnotTool.Oval, AnnotTool.Arrow -> cur.copy(points = listOf(cur.points.first(), norm))
                                    AnnotTool.Freehand -> cur.copy(points = cur.points + norm)
                                    AnnotTool.Eraser -> null
                                }
                                if (annotTool == AnnotTool.Eraser) {
                                    annotStrokes = annotStrokes.filterNot { s ->
                                        s.points.any { pt -> kotlin.math.hypot(pt.x - norm.x, pt.y - norm.y) <= 0.055f }
                                    }
                                }
                            },
                            onDragEnd = {
                                activeStroke?.let { s ->
                                    if (s.tool != AnnotTool.Eraser) annotStrokes = annotStrokes + s
                                }
                                activeStroke = null
                            },
                            onDragCancel = { activeStroke = null },
                        )
                    }
                }
                .pointerInput(actionSerializer, annotateMode, screenW, screenH, originX, originY, doubleTapMode, zoomScale, zoomOffset, boxSize) {
                    if (!annotateMode) {
                        awaitPointerEventScope {
                            var stylusDownPos: Offset? = null
                            var stylusSecondary = false
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val c = ev.changes.firstOrNull { it.type == PointerType.Stylus || it.type == PointerType.Eraser }
                                    ?: continue
                                when (ev.type) {
                                    PointerEventType.Exit -> {
                                        stylusHoverPos = null
                                        stylusDownPos = null
                                    }
                                    PointerEventType.Move -> {
                                        if (!c.pressed) {
                                            stylusHoverPos = c.position
                                            val mapped = mapTapToRemotePoint(
                                                tapX = c.position.x,
                                                tapY = c.position.y,
                                                boxW = boxSize.width.toFloat(),
                                                boxH = boxSize.height.toFloat(),
                                                screenW = screenW,
                                                screenH = screenH,
                                                originX = originX,
                                                originY = originY,
                                                zoomScale = zoomScale,
                                                offsetX = zoomOffset.x,
                                                offsetY = zoomOffset.y,
                                            )
                                            if (mapped != null) {
                                                val nowMs = System.currentTimeMillis()
                                                val prev = lastHoverMacPoint
                                                if (DeliverableAnnotationModel.shouldSyncStylusHover(
                                                        lastX = prev?.first,
                                                        lastY = prev?.second,
                                                        nextX = mapped.first,
                                                        nextY = mapped.second,
                                                        lastSentAtMs = lastHoverSentAtMs,
                                                        nowMs = nowMs,
                                                    )
                                                ) {
                                                    if (prev != null) {
                                                        actionSerializer.addMoveDelta(
                                                            (mapped.first - prev.first).toFloat(),
                                                            (mapped.second - prev.second).toFloat(),
                                                        )
                                                    } else {
                                                        // First hover sample: anchor point cleanly so subsequent deltas are exact.
                                                        postAction {
                                                            client.move(sessionId, 0, 0, originX, originY, screenW, screenH)
                                                        }
                                                    }
                                                    lastHoverMacPoint = mapped
                                                    lastHoverSentAtMs = nowMs
                                                }
                                            }
                                        }
                                    }
                                    PointerEventType.Press -> {
                                        stylusHoverPos = c.position
                                        stylusDownPos = c.position
                                        stylusSecondary = ev.buttons.isSecondaryPressed || nextStylusClickRight
                                        c.consume()
                                    }
                                    PointerEventType.Release -> {
                                        val downAt = stylusDownPos
                                        stylusDownPos = null
                                        if (downAt != null && (c.position - downAt).getDistance() <= 14.dp.toPx()) {
                                            val mapped = mapTapToRemotePoint(
                                                tapX = c.position.x,
                                                tapY = c.position.y,
                                                boxW = boxSize.width.toFloat(),
                                                boxH = boxSize.height.toFloat(),
                                                screenW = screenW,
                                                screenH = screenH,
                                                originX = originX,
                                                originY = originY,
                                                zoomScale = zoomScale,
                                                offsetX = zoomOffset.x,
                                                offsetY = zoomOffset.y,
                                            )
                                            if (mapped != null) {
                                                val doRightClick = stylusSecondary
                                                if (doRightClick && nextStylusClickRight) {
                                                    nextStylusClickRight = false
                                                }
                                                lastHoverMacPoint = mapped
                                                tapRipple = c.position to doRightClick
                                                haptics?.tick()
                                                scope.launch {
                                                    delay(360)
                                                    tapRipple = null
                                                }
                                                if (doRightClick) {
                                                    postAction("笔尖右键点击") {
                                                        client.tap(sessionId, mapped.first, mapped.second, doubleTap = false, rightClick = true)
                                                    }
                                                } else {
                                                    postAction {
                                                        client.tap(sessionId, mapped.first, mapped.second, doubleTap = doubleTapMode, rightClick = false)
                                                    }
                                                }
                                            }
                                            c.consume()
                                        }
                                    }
                                    else -> Unit
                                }
                            }
                        }
                    }
                }
                .pointerInput(actionSerializer, annotateMode, touchpadMode, screenW, screenH, originX, originY, doubleTapMode) {
                    if (!annotateMode && !touchpadMode) {
                        detectTapGestures(
                            onTap = { pos ->
                                val mapped = mapTapToRemotePoint(
                                    tapX = pos.x,
                                    tapY = pos.y,
                                    boxW = boxSize.width.toFloat(),
                                    boxH = boxSize.height.toFloat(),
                                    screenW = screenW,
                                    screenH = screenH,
                                    originX = originX,
                                    originY = originY,
                                    zoomScale = zoomScale,
                                    offsetX = zoomOffset.x,
                                    offsetY = zoomOffset.y,
                                ) ?: return@detectTapGestures
                                tapRipple = pos to false
                                scope.launch {
                                    delay(360)
                                    tapRipple = null
                                }
                                postAction {
                                    client.tap(sessionId, mapped.first, mapped.second, doubleTap = doubleTapMode, rightClick = false)
                                }
                            },
                            onLongPress = { pos ->
                                val mapped = mapTapToRemotePoint(
                                    tapX = pos.x,
                                    tapY = pos.y,
                                    boxW = boxSize.width.toFloat(),
                                    boxH = boxSize.height.toFloat(),
                                    screenW = screenW,
                                    screenH = screenH,
                                    originX = originX,
                                    originY = originY,
                                    zoomScale = zoomScale,
                                    offsetX = zoomOffset.x,
                                    offsetY = zoomOffset.y,
                                ) ?: return@detectTapGestures
                                tapRipple = pos to true
                                scope.launch {
                                    delay(360)
                                    tapRipple = null
                                }
                                postAction("右键点击") {
                                    client.tap(sessionId, mapped.first, mapped.second, doubleTap = false, rightClick = true)
                                }
                            },
                        )
                    }
                }
                .pointerInput(annotateMode, touchpadMode) {
                    if (!annotateMode && !touchpadMode) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val next = (zoomScale * zoom).coerceIn(1f, 4f)
                            val rawOffset = zoomOffset + pan
                            val (clampedX, clampedY) = clampZoomOffset(
                                offsetX = rawOffset.x,
                                offsetY = rawOffset.y,
                                boxW = boxSize.width.toFloat(),
                                boxH = boxSize.height.toFloat(),
                                zoomScale = next,
                                screenW = screenW,
                                screenH = screenH,
                            )
                            zoomScale = next
                            zoomOffset = Offset(clampedX, clampedY)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val bmp = frameBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = "电脑副屏",
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.High,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = zoomScale,
                            scaleY = zoomScale,
                            translationX = zoomOffset.x,
                            translationY = zoomOffset.y,
                        ),
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (error == null) CircularProgressIndicator(Modifier.size(26.dp), color = p.accent, strokeWidth = 2.dp)
                    Text(
                        error ?: if (sleeping) "电脑屏幕处于休眠状态" else "正在连接电脑副屏…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (error != null) p.danger else Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                    if (error != null) {
                        ScreenPill("重试", p.accent, PillBg) {
                            error = null
                            lastHash = null
                            scope.launch { refreshStatus() }
                        }
                    }
                }
            }

            // Visual tap ripple feedback
            tapRipple?.let { (pos, isRight) ->
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(
                        color = if (isRight) p.amber.copy(alpha = 0.55f) else p.accent.copy(alpha = 0.55f),
                        radius = 22f,
                        center = pos,
                    )
                }
            }

            // Stylus real-cursor hover reticle (hidden for finger touch and when pen leaves screen)
            if (!annotateMode) {
                stylusHoverPos?.let { hp ->
                    Canvas(Modifier.fillMaxSize()) {
                        drawStylusReticle(
                            pos = hp,
                            isEraser = false,
                            accentColor = if (nextStylusClickRight) p.amber else p.accent,
                        )
                    }
                }
                if (nextStylusClickRight) {
                    Text(
                        "右键待触发 · 笔尖轻点或双击取消",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF1A1606),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp)
                            .clip(CircleShape)
                            .background(p.amber)
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }

            // Live circle / arrow / freehand annotation overlay
            if (annotateMode && bmp != null) {
                val allStrokes = activeStroke?.let { annotStrokes + it } ?: annotStrokes
                Canvas(Modifier.fillMaxSize()) {
                    val rect = computeFittedRect(size.width, size.height, bmp.width, bmp.height) ?: return@Canvas
                    val strokeW = (min(rect.width(), rect.height()) * 0.011f).coerceIn(5f, 12f)
                    for (s in allStrokes) {
                        if (s.points.size < 2) continue
                        val color = Color(s.colorArgb)
                        val pts = s.points.map { Offset(rect.left + it.x * rect.width(), rect.top + it.y * rect.height()) }
                        when (s.tool) {
                            AnnotTool.Oval -> {
                                val a = pts.first()
                                val b = pts.last()
                                val left = min(a.x, b.x)
                                val top = min(a.y, b.y)
                                val w = max(12f, kotlin.math.abs(b.x - a.x))
                                val h = max(12f, kotlin.math.abs(b.y - a.y))
                                drawOval(
                                    color = color.copy(alpha = 0.12f),
                                    topLeft = Offset(left, top),
                                    size = Size(w, h),
                                )
                                drawOval(
                                    color = color,
                                    topLeft = Offset(left, top),
                                    size = Size(w, h),
                                    style = Stroke(width = strokeW, cap = StrokeCap.Round),
                                )
                            }
                            AnnotTool.Arrow -> {
                                val a = pts.first()
                                val b = pts.last()
                                drawLine(color, a, b, strokeWidth = strokeW, cap = StrokeCap.Round)
                                val angle = atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
                                val headLen = (strokeW * 4.2f).coerceIn(20f, 44f)
                                val spread = Math.toRadians(28.0)
                                val p1 = Offset(
                                    (b.x - headLen * cos(angle - spread)).toFloat(),
                                    (b.y - headLen * sin(angle - spread)).toFloat(),
                                )
                                val p2 = Offset(
                                    (b.x - headLen * cos(angle + spread)).toFloat(),
                                    (b.y - headLen * sin(angle + spread)).toFloat(),
                                )
                                drawLine(color, b, p1, strokeWidth = strokeW, cap = StrokeCap.Round)
                                drawLine(color, b, p2, strokeWidth = strokeW, cap = StrokeCap.Round)
                            }
                            AnnotTool.Freehand -> {
                                val path = Path().apply {
                                    moveTo(pts.first().x, pts.first().y)
                                    for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
                                }
                                drawPath(
                                    path = path,
                                    color = color,
                                    style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round),
                                )
                            }
                            AnnotTool.Eraser -> Unit
                        }
                    }
                }
                if (allStrokes.isEmpty()) {
                    Text(
                        "直接在画面上拖动画红圈或箭头",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 12.dp)
                            .clip(CircleShape)
                            .background(Color(0xBB000000))
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }

            if (zoomScale > 1.05f) {
                ScreenPill(
                    text = "重置缩放",
                    color = Color.White,
                    bg = Color(0xAA000000),
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                    onClick = { zoomScale = 1f; zoomOffset = Offset.Zero },
                )
            }
        }

        // Collapsible trackpad area (super accurate cursor control on bar phones)
        AnimatedVisibility(touchpadMode) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(PadBg)
                    .border(1.dp, BorderCol)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(132.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF19202D))
                        .border(1.dp, BorderCol, RoundedCornerShape(14.dp))
                        .pointerInput(actionSerializer) {
                            detectTapGestures(
                                onTap = { postAction { client.clickCurrent(sessionId, rightClick = false, doubleTap = false) } },
                                onDoubleTap = { postAction { client.clickCurrent(sessionId, rightClick = false, doubleTap = true) } },
                                onLongPress = { postAction("右键") { client.clickCurrent(sessionId, rightClick = true, doubleTap = false) } },
                            )
                        }
                        .pointerInput(actionSerializer) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                actionSerializer.addMoveDelta(dragAmount.x * 2.2f, dragAmount.y * 2.2f)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "单指滑动移动鼠标 · 轻点左键 · 长按右键",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.35f),
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScreenActionBtn("左键", Modifier.weight(1f)) {
                        postAction { client.clickCurrent(sessionId, rightClick = false, doubleTap = false) }
                    }
                    ScreenActionBtn("双击", Modifier.weight(1f)) {
                        postAction { client.clickCurrent(sessionId, rightClick = false, doubleTap = true) }
                    }
                    ScreenActionBtn("右键", Modifier.weight(1f)) {
                        postAction("右键") { client.clickCurrent(sessionId, rightClick = true, doubleTap = false) }
                    }
                }
            }
        }

        // Collapsible shortcut keys strip
        AnimatedVisibility(showKeysBar) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(BarBg)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(
                    "回车" to "return",
                    "Esc" to "escape",
                    "退格" to "delete",
                    "Tab" to "tab",
                    "复制" to "cmd+c",
                    "粘贴" to "cmd+v",
                    "撤销" to "cmd+z",
                    "关闭窗" to "cmd+w",
                    "空格" to "space",
                ).forEach { (label, combo) ->
                    ScreenPill(label, Color.White, PillBg) {
                        postAction("已发送 $label") { client.key(sessionId, combo) }
                    }
                }
            }
        }

        // Bottom action area: either Circle-to-Ask composer or normal remote control strip
        if (annotateMode) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(BarBg)
                    .border(1.dp, BorderCol)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(
                        "修一下红圈这里",
                        "解释红圈里的报错",
                        "优化红圈这里的排版",
                        "帮我处理红圈位置",
                    ).forEach { preset ->
                        ScreenPill(preset, Color.White.copy(alpha = 0.9f), PillBg) {
                            annotPrompt = preset
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(PillBg)
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                    ) {
                        if (annotPrompt.isEmpty()) {
                            Text(
                                "告诉 AI 红圈里要改什么（可留空直接发）",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.4f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = annotPrompt,
                            onValueChange = { annotPrompt = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                            cursorBrush = SolidColor(p.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    ScreenPill(
                        text = "填入聊天",
                        color = p.accent,
                        bg = p.accent.copy(alpha = 0.16f),
                        onClick = { exportAndDispatchAnnotated(directSend = false) },
                    )
                    ScreenPill(
                        text = if (exportingAnnot) "合成中…" else "直接发AI",
                        color = Color.White,
                        bg = Color(0xFFE53935),
                        onClick = { exportAndDispatchAnnotated(directSend = true) },
                    )
                }
            }
        } else {
            // Bottom primary action strip
            val dispatchVoiceWav: (ByteArray) -> Unit = { wav ->
                val transcriber = onTranscribeVoice
                if (transcriber == null) {
                    onToast("当前版本未连接语音转写服务")
                } else {
                    voiceTranscribing = true
                    scope.launch {
                        runCatching { transcriber(wav) }
                            .onSuccess { rawText ->
                                val cmd = rawText.trim()
                                voiceTranscribing = false
                                if (cmd.isEmpty()) {
                                    haptics?.reject()
                                    onToast("未识别到语音内容，请再试一次")
                                } else {
                                    val displayAction = if (showDisplayControls) matchVoiceDisplayCommand(cmd) else null
                                    if (displayAction != null) {
                                        lastVoiceCmd = cmd
                                        haptics?.confirm()
                                        onHostDisplayAction(displayAction)
                                    } else {
                                        lastVoiceCmd = cmd
                                        haptics?.confirm()
                                        val voiceToast = if (currentMode == "dry-run") {
                                            "已语音下发（演练模式，真操控需在电脑开启实操）：$cmd"
                                        } else {
                                            "已语音下发：$cmd"
                                        }
                                        postAction(voiceToast) {
                                            client.runTask(sessionId, cmd, currentMode)
                                            refreshStatus()
                                        }
                                    }
                                }
                            }
                            .onFailure { err ->
                                voiceTranscribing = false
                                haptics?.reject()
                                onToast(com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(err, "语音识别失败"))
                            }
                    }
                }
            }
            val startVoiceCapture: () -> Unit = {
                runCatching {
                    voiceRecorder.start { autoWav ->
                        voiceRecording = false
                        dispatchVoiceWav(autoWav)
                    }
                    voiceRecording = true
                    haptics?.click()
                }.onFailure { err ->
                    voiceRecording = false
                    haptics?.reject()
                    onToast(com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(err, "无法启动麦克风"))
                }
            }
            val audioPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (granted) startVoiceCapture() else onToast("需要麦克风权限才能语音操控电脑")
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(BarBg)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onTranscribeVoice != null) {
                    ScreenPill(
                        text = when {
                            voiceRecording -> "停止并执行 ${voiceSec}s"
                            voiceTranscribing -> "识别中…"
                            else -> "语音控电脑"
                        },
                        color = Color.White,
                        bg = when {
                            voiceRecording -> Color(0xFFE53935)
                            voiceTranscribing -> p.accent.copy(alpha = 0.55f)
                            else -> p.mint.copy(alpha = 0.85f)
                        },
                        onClick = {
                            if (voiceTranscribing) return@ScreenPill
                            if (voiceRecording) {
                                haptics?.click()
                                voiceRecording = false
                                scope.launch {
                                    val wav = withContext(Dispatchers.IO) { voiceRecorder.stopAndBuildWav() }
                                    if (wav == null) {
                                        onToast("说话时间太短，请重试")
                                    } else {
                                        dispatchVoiceWav(wav)
                                    }
                                }
                            } else {
                                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                if (granted) startVoiceCapture() else audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                    )
                }
                if (showDisplayControls) {
                    ScreenPill(
                        text = "息屏",
                        color = Color.White.copy(alpha = 0.92f),
                        bg = PillBg,
                        onClick = { haptics?.click(); onHostDisplayAction(HostDisplayAction.Sleep) },
                    )
                    ScreenPill(
                        text = "亮屏",
                        color = p.mint,
                        bg = p.mint.copy(alpha = 0.16f),
                        onClick = { haptics?.click(); onHostDisplayAction(HostDisplayAction.Wake) },
                    )
                    ScreenPill(
                        text = "锁屏",
                        color = p.amber,
                        bg = p.amber.copy(alpha = 0.16f),
                        onClick = { haptics?.click(); onHostDisplayAction(HostDisplayAction.Lock) },
                    )
                }
                ScreenPill(
                    text = if (touchpadMode) "触控板" else "直触",
                    color = if (touchpadMode) p.mint else p.accent,
                    bg = (if (touchpadMode) p.mint else p.accent).copy(alpha = 0.16f),
                    onClick = { touchpadMode = !touchpadMode },
                )
                if (!touchpadMode) {
                    ScreenPill(
                        text = if (doubleTapMode) "双击:开" else "单击",
                        color = if (doubleTapMode) p.amber else Color.White.copy(alpha = 0.8f),
                        bg = PillBg,
                        onClick = { doubleTapMode = !doubleTapMode },
                    )
                }
                ScreenPill("滚↑", Color.White, PillBg) {
                    val (sx, sy) = scrollTargetPoint()
                    postAction { client.scroll(sessionId, sx, sy, 4) }
                }
                ScreenPill("滚↓", Color.White, PillBg) {
                    val (sx, sy) = scrollTargetPoint()
                    postAction { client.scroll(sessionId, sx, sy, -4) }
                }
                ScreenPill("输入", Color.White, PillBg) { showTypeDialog = true }
                ScreenPill(
                    text = "快捷键",
                    color = if (showKeysBar) p.accent else Color.White,
                    bg = PillBg,
                    onClick = { showKeysBar = !showKeysBar },
                )
                ScreenPill("窗口", Color.White, PillBg) {
                    scope.launch {
                        runCatching { client.listWindows(sessionId) }
                            .onSuccess { windowsList = it }
                            .onFailure { onToast(com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(it, "读取窗口失败")) }
                    }
                }
                ScreenPill("画圈问AI", Color.White, Color(0xFFE53935)) {
                    enterAnnotateMode()
                }
                ScreenPill("截屏问AI", p.accent, p.accent.copy(alpha = 0.18f)) {
                    val bytes = lastFrameBytes
                    if (bytes == null || bytes.isEmpty()) {
                        onToast("暂无画面可截取")
                    } else {
                        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        onAskAiWithScreen(ImageAttachment("image/jpeg", b64, "mac-screen.jpg"))
                    }
                }
                ScreenPill("AI操控", p.mint, p.mint.copy(alpha = 0.18f)) { showTaskDialog = true }
            }
        }
    }

    // Type text to Mac dialog
    if (showTypeDialog) {
        var input by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showTypeDialog = false },
            containerColor = BarBg,
            title = { Text("输入文字到电脑", color = Color.White, style = MaterialTheme.typography.titleMedium) },
            text = {
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White),
                    cursorBrush = SolidColor(p.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(PillBg)
                        .padding(12.dp),
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        val t = input
                        showTypeDialog = false
                        if (t.isNotEmpty()) postAction("已输入到电脑") { client.typeText(sessionId, t, submit = false) }
                    }) { Text("仅输入", color = p.accent) }
                    TextButton(onClick = {
                        val t = input
                        showTypeDialog = false
                        if (t.isNotEmpty()) postAction("已输入并回车") { client.typeText(sessionId, t, submit = true) }
                    }) { Text("输入并回车", color = p.mint) }
                }
            },
            dismissButton = { TextButton(onClick = { showTypeDialog = false }) { Text("取消", color = Color.White.copy(alpha = 0.6f)) } },
        )
    }

    // Freefall AI task dialog
    if (showTaskDialog) {
        var taskText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showTaskDialog = false },
            containerColor = BarBg,
            title = { Text("下达 Freefall 操控指令", color = Color.White, style = MaterialTheme.typography.titleMedium) },
            text = {
                BasicTextField(
                    value = taskText,
                    onValueChange = { taskText = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White),
                    cursorBrush = SolidColor(p.mint),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(PillBg)
                        .padding(12.dp),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val t = taskText.trim()
                    showTaskDialog = false
                    if (t.isNotEmpty()) {
                        postAction("已下发给 Freefall") {
                            client.runTask(sessionId, t, currentMode)
                            refreshStatus()
                        }
                    }
                }) { Text("执行", color = p.mint) }
            },
            dismissButton = { TextButton(onClick = { showTaskDialog = false }) { Text("取消", color = Color.White.copy(alpha = 0.6f)) } },
        )
    }

    // Mac window switcher dialog
    windowsList?.let { wins ->
        AlertDialog(
            onDismissRequest = { windowsList = null },
            containerColor = BarBg,
            title = { Text("切换电脑窗口", color = Color.White, style = MaterialTheme.typography.titleMedium) },
            text = {
                if (wins.isEmpty()) {
                    Text("未检测到可见窗口", color = Color.White.copy(alpha = 0.6f))
                } else {
                    LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(wins, key = { "${it.pid}-${it.title}" }) { w ->
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(PillBg)
                                    .clickable {
                                        windowsList = null
                                        postAction("已切到 ${w.appName}") {
                                            client.focusWindow(sessionId, w.pid, w.appName)
                                            lastHash = null
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Text(w.appName, style = MaterialTheme.typography.bodyMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (w.title.isNotBlank() && w.title != w.appName) {
                                    Text(w.title, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { windowsList = null }) { Text("关闭", color = p.accent) } },
        )
    }
}

@Composable
private fun ScreenPill(
    text: String,
    color: Color,
    bg: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = color,
        maxLines = 1,
        softWrap = false,
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
private fun ScreenActionBtn(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(PillBg)
            .border(1.dp, BorderCol, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = Color.White)
    }
}

private fun computeFittedRect(boxW: Float, boxH: Float, imgW: Int, imgH: Int): RectF? {
    if (boxW <= 1f || boxH <= 1f || imgW <= 0 || imgH <= 0) return null
    val scale = min(boxW / imgW.toFloat(), boxH / imgH.toFloat())
    val drawnW = imgW * scale
    val drawnH = imgH * scale
    val left = (boxW - drawnW) / 2f
    val top = (boxH - drawnH) / 2f
    return RectF(left, top, left + drawnW, top + drawnH)
}

private fun toNormalizedPoint(pos: Offset, rect: RectF): Offset {
    val nx = ((pos.x - rect.left) / rect.width().coerceAtLeast(1f)).coerceIn(0f, 1f)
    val ny = ((pos.y - rect.top) / rect.height().coerceAtLeast(1f)).coerceIn(0f, 1f)
    return Offset(nx, ny)
}

private fun renderAnnotatedJpeg(sourceBytes: ByteArray, strokes: List<AnnotStroke>): ByteArray {
    val decoded = BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size)
        ?: return sourceBytes
    val canvasBmp = decoded.copy(Bitmap.Config.ARGB_8888, true)
    decoded.recycle()
    try {
        val w = canvasBmp.width.toFloat()
        val h = canvasBmp.height.toFloat()
        val canvas = android.graphics.Canvas(canvasBmp)
        val strokeW = (min(w, h) * 0.0095f).coerceIn(5f, 16f)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        for (s in strokes) {
            if (s.points.size < 2) continue
            strokePaint.color = s.colorArgb
            when (s.tool) {
                AnnotTool.Oval -> {
                    val a = s.points.first()
                    val b = s.points.last()
                    val left = min(a.x, b.x) * w
                    val top = min(a.y, b.y) * h
                    val right = max(a.x, b.x) * w
                    val bottom = max(a.y, b.y) * h
                    val oval = RectF(left, top, max(left + 12f, right), max(top + 12f, bottom))
                    fillPaint.color = (s.colorArgb and 0x00FFFFFF) or (0x20 shl 24)
                    canvas.drawOval(oval, fillPaint)
                    canvas.drawOval(oval, strokePaint)
                }
                AnnotTool.Arrow -> {
                    val ax = s.points.first().x * w
                    val ay = s.points.first().y * h
                    val bx = s.points.last().x * w
                    val by = s.points.last().y * h
                    canvas.drawLine(ax, ay, bx, by, strokePaint)
                    val angle = atan2((by - ay).toDouble(), (bx - ax).toDouble())
                    val headLen = (strokeW * 4.2f).coerceIn(22f, 52f)
                    val spread = Math.toRadians(28.0)
                    val x1 = (bx - headLen * cos(angle - spread)).toFloat()
                    val y1 = (by - headLen * sin(angle - spread)).toFloat()
                    val x2 = (bx - headLen * cos(angle + spread)).toFloat()
                    val y2 = (by - headLen * sin(angle + spread)).toFloat()
                    canvas.drawLine(bx, by, x1, y1, strokePaint)
                    canvas.drawLine(bx, by, x2, y2, strokePaint)
                }
                AnnotTool.Freehand -> {
                    val path = AndroidPath().apply {
                        moveTo(s.points.first().x * w, s.points.first().y * h)
                        for (i in 1 until s.points.size) {
                            lineTo(s.points[i].x * w, s.points[i].y * h)
                        }
                    }
                    canvas.drawPath(path, strokePaint)
                }
                AnnotTool.Eraser -> Unit
            }
        }
        val out = ByteArrayOutputStream()
        canvasBmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
        return out.toByteArray()
    } finally {
        canvasBmp.recycle()
    }
}
