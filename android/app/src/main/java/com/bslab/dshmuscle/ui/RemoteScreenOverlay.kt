package com.bslab.dshmuscle.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bslab.dshmuscle.data.DeliverableAnnotTarget
import com.bslab.dshmuscle.data.DeliverableAnnotationModel
import com.bslab.dshmuscle.data.DeliverableKind
import com.bslab.dshmuscle.data.FreefallActiveTask
import com.bslab.dshmuscle.data.FreefallScreenClient
import com.bslab.dshmuscle.data.HostDisplayAction
import com.bslab.dshmuscle.data.ImageAttachment
import com.bslab.dshmuscle.data.RemoteActionSerializer
import com.bslab.dshmuscle.data.RemoteDisplay
import com.bslab.dshmuscle.data.RemoteWindow
import com.bslab.dshmuscle.data.TextLocalization
import com.bslab.dshmuscle.data.VoiceRecorder
import com.bslab.dshmuscle.data.clampZoomOffset
import com.bslab.dshmuscle.data.freefallModeLabel
import com.bslab.dshmuscle.data.mapTapToRemotePoint
import com.bslab.dshmuscle.data.matchVoiceDisplayCommand
import com.bslab.dshmuscle.data.zoomAroundFocus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ScreenQuality(
    val label: String,
    val maxEdge: Int,
    val quality: Int,
    val paceMs: Long,
    val idlePaceMs: Long,
) {
    Smooth("流畅", maxEdge = 680, quality = 48, paceMs = 520L, idlePaceMs = 1050L),
    Hd("高清", maxEdge = 1280, quality = 76, paceMs = 380L, idlePaceMs = 780L),
    Ultra("超清", maxEdge = 1920, quality = 86, paceMs = 420L, idlePaceMs = 800L),
}

/** What sits above the bottom edge. Upright the AI box is always there; sideways it opens on demand. */
private enum class ScreenPanel { Ask, Keys }

private enum class ScreenSheet { None, More, Mode, Displays, Windows }

private val ScreenModes = listOf(
    "background" to "在目标应用里操作，电脑的鼠标不动，电脑前的人可以照常用",
    "drive" to "直接用电脑的鼠标和键盘",
    "dry-run" to "只演示会怎么做，不会真的点",
)

private val ScreenKeys = listOf(
    "回车" to "return",
    "Esc" to "escape",
    "退格" to "delete",
    "Tab" to "tab",
    "空格" to "space",
    "复制" to "cmd+c",
    "粘贴" to "cmd+v",
    "撤销" to "cmd+z",
    "关闭窗口" to "cmd+w",
)

/** Live view of the computer's screen: look, tap, type, or hand the job to the AI (Freefall). */
@Composable
fun RemoteScreenOverlay(
    sessionId: String,
    client: FreefallScreenClient,
    showDisplayControls: Boolean = false,
    onHostDisplayAction: (HostDisplayAction) -> Unit = {},
    onAskAiWithScreen: (ImageAttachment) -> Unit,
    onTranscribeVoice: (suspend (ByteArray) -> String)? = null,
    stylusDoubleTapEvents: SharedFlow<Unit>? = null,
    onToast: (String) -> Unit,
    onClose: () -> Unit,
) {
    val layout = LocalWindowLayout.current
    // The computer's screen is wide: whenever the window is too, tools move aside and leave it the height.
    val side = layout.widthDp > layout.heightDp
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    val voiceRecorder = remember { VoiceRecorder() }
    var voiceRecording by remember { mutableStateOf(false) }
    var voiceTranscribing by remember { mutableStateOf(false) }
    var voiceSec by remember { mutableIntStateOf(0) }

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
    // Judged by the shorter side, so turning a phone neither resets the choice nor starts using more data.
    var screenQuality by remember {
        mutableStateOf(if (minOf(layout.widthDp, layout.heightDp) >= 600) ScreenQuality.Ultra else ScreenQuality.Smooth)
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
    var panel by remember { mutableStateOf<ScreenPanel?>(null) }
    var sheet by remember { mutableStateOf(ScreenSheet.None) }
    var windowsList by remember { mutableStateOf<List<RemoteWindow>?>(null) }
    var askText by remember { mutableStateOf("") }
    var typeText by remember { mutableStateOf("") }
    var tapRipple by remember { mutableStateOf<Pair<Offset, Boolean>?>(null) }

    var zoomScale by remember { mutableFloatStateOf(1f) }
    var zoomOffset by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    // Circle something on a frozen picture and ask about it; the picture resumes afterwards.
    var annotBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var pausedBeforeAnnotate by remember { mutableStateOf(false) }

    // Stylus real-cursor hover & right-click toggle state
    var stylusHoverPos by remember { mutableStateOf<Offset?>(null) }
    var lastHoverMacPoint by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var lastHoverSentAtMs by remember { mutableLongStateOf(0L) }
    var nextStylusClickRight by remember { mutableStateOf(false) }

    // While annotating the double tap goes to the annotation page (pen / eraser) instead.
    LaunchedEffect(stylusDoubleTapEvents) {
        stylusDoubleTapEvents?.collect {
            haptics?.tick()
            nextStylusClickRight = !nextStylusClickRight
            onToast(if (nextStylusClickRight) "笔尖下一次点按是右键" else "已恢复左键")
        }
    }

    fun openAnnotator() {
        val bytes = lastFrameBytes
        if (bytes == null || bytes.isEmpty()) {
            onToast("还没有画面，请稍等")
            return
        }
        scope.launch {
            val bmp = withContext(Dispatchers.Default) { runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() }
            if (bmp == null) {
                onToast("这一屏没取到，请再试一次")
                return@launch
            }
            pausedBeforeAnnotate = paused
            paused = true
            annotBitmap = bmp
        }
    }

    fun closeAnnotator() {
        annotBitmap = null
        paused = pausedBeforeAnnotate
    }

    fun askWithScreenshot() {
        val bytes = lastFrameBytes
        if (bytes == null || bytes.isEmpty()) {
            onToast("还没有画面，请稍等")
        } else {
            onAskAiWithScreen(ImageAttachment("image/jpeg", Base64.encodeToString(bytes, Base64.NO_WRAP), "mac-screen.jpg"))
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
                error = TextLocalization.localizeThrowable(e, "连不上电脑的画面")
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
                error = TextLocalization.localizeThrowable(e, "画面断了")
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
            onError = { onToast(TextLocalization.localizeThrowable(it, "操作失败")) },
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

    fun resetZoom() {
        zoomScale = 1f
        zoomOffset = Offset.Zero
    }

    fun showDisplay(next: RemoteDisplay) {
        selectedDisplayId = next.displayId
        lastHash = null
        resetZoom()
    }

    fun changeMode(next: String) {
        if (next == currentMode) return
        postAction("已改为${freefallModeLabel(next)}") {
            client.setMode(sessionId, next)
            currentMode = next
        }
    }

    fun loadWindows() {
        windowsList = null
        sheet = ScreenSheet.Windows
        scope.launch {
            runCatching { client.listWindows(sessionId) }
                .onSuccess { windowsList = it }
                .onFailure {
                    sheet = ScreenSheet.None
                    onToast(TextLocalization.localizeThrowable(it, "没读到电脑上的窗口"))
                }
        }
    }

    fun runTask(text: String) {
        val task = text.trim()
        if (task.isEmpty()) return
        val note = if (currentMode == "dry-run") "已交给电脑，演练模式不会真的操作" else "已交给电脑"
        postAction(note) {
            client.runTask(sessionId, task, currentMode)
            refreshStatus()
        }
    }

    fun stopTasks() {
        actionSerializer.clearPending()
        postAction("已让它停下") {
            client.stop(sessionId)
            refreshStatus()
        }
    }

    // Speak a command: display words act at once, everything else goes to the AI.
    val dispatchVoiceWav: (ByteArray) -> Unit = dispatch@{ wav ->
        val transcriber = onTranscribeVoice ?: return@dispatch
        voiceTranscribing = true
        scope.launch {
            runCatching { transcriber(wav) }
                .onSuccess { rawText ->
                    val cmd = rawText.trim()
                    voiceTranscribing = false
                    if (cmd.isEmpty()) {
                        haptics?.reject()
                        onToast("没听清，请再说一次")
                        return@onSuccess
                    }
                    haptics?.confirm()
                    val displayAction = if (showDisplayControls) matchVoiceDisplayCommand(cmd) else null
                    if (displayAction != null) {
                        onHostDisplayAction(displayAction)
                    } else {
                        postAction(if (currentMode == "dry-run") "已交给电脑（演练，不会真的操作）：$cmd" else "已交给电脑：$cmd") {
                            client.runTask(sessionId, cmd, currentMode)
                            refreshStatus()
                        }
                    }
                }
                .onFailure { err ->
                    voiceTranscribing = false
                    haptics?.reject()
                    onToast(TextLocalization.localizeThrowable(err, "没听清，请再说一次"))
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
            onToast(TextLocalization.localizeThrowable(err, "麦克风打不开"))
        }
    }
    val audioPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoiceCapture() else onToast("允许使用麦克风后才能说话操作电脑")
    }

    fun toggleVoice() {
        if (voiceTranscribing) return
        if (voiceRecording) {
            haptics?.click()
            voiceRecording = false
            scope.launch {
                val wav = withContext(Dispatchers.IO) { voiceRecorder.stopAndBuildWav() }
                if (wav == null) onToast("说得太短了，请再说一次") else dispatchVoiceWav(wav)
            }
        } else {
            focusManager.clearFocus()
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (granted) startVoiceCapture() else audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun cancelVoice() {
        haptics?.reject()
        voiceRecorder.cancel()
        voiceRecording = false
    }

    BackHandler(enabled = panel != null || touchpadMode) {
        if (panel != null) panel = null else touchpadMode = false
    }

    val voiceBusy = voiceRecording || voiceTranscribing
    val shownPanel = when {
        voiceBusy -> ScreenPanel.Ask
        panel != null -> panel
        side -> null
        else -> ScreenPanel.Ask
    }
    val currentDisplay = displays.firstOrNull { it.displayId == selectedDisplayId }

    Stage {
        val p = LocalPalette.current
        val tools: @Composable (Modifier) -> Unit = { each ->
            val tight = side && layout.isCompactHeight
            if (side) {
                ScreenTool(Icons.wand, "让 AI 做", each, tight, active = panel == ScreenPanel.Ask) { panel = if (panel == ScreenPanel.Ask) null else ScreenPanel.Ask }
            }
            ScreenTool(Icons.pen, "圈给 AI", each, tight) { openAnnotator() }
            ScreenTool(Icons.touchpad, "触控板", each, tight, active = touchpadMode) {
                touchpadMode = !touchpadMode
                if (touchpadMode) resetZoom()
            }
            ScreenTool(Icons.keyboard, "键盘", each, tight, active = panel == ScreenPanel.Keys) { panel = if (panel == ScreenPanel.Keys) null else ScreenPanel.Keys }
            ScreenTool(Icons.scrollUp, "上滚", each, tight) {
                val (sx, sy) = scrollTargetPoint()
                postAction { client.scroll(sessionId, sx, sy, 4) }
            }
            ScreenTool(Icons.scrollDown, "下滚", each, tight) {
                val (sx, sy) = scrollTargetPoint()
                postAction { client.scroll(sessionId, sx, sy, -4) }
            }
            ScreenTool(Icons.moreH, "更多", each, tight) { sheet = ScreenSheet.More }
        }

        StageLayout(
            side = side,
            modifier = Modifier.safeDrawingPadding(),
            top = {
                Column {
                    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = if (side) 0.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconBtn(Icons.back, "返回", onClose, size = 48.dp)
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(Radius.small)
                                .clickable(enabled = displays.size > 1) { haptics?.tick(); sheet = ScreenSheet.Displays }
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(currentDisplay?.label ?: "电脑屏幕", style = MaterialTheme.typography.titleMedium, color = p.text, maxLines = 1)
                                if (displays.size > 1) {
                                    Spacer(Modifier.width(3.dp))
                                    Icon(Icons.expand, "换一块屏幕", tint = p.muted, modifier = Modifier.size(17.dp))
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val broken = error != null && !paused
                                Dot(if (broken) p.danger else if (paused || sleeping || frameBitmap == null) p.muted else p.mint, size = 6)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    when {
                                        paused -> "已暂停"
                                        broken -> "画面断了，正在重试"
                                        sleeping -> "电脑屏幕休眠了"
                                        idleZeroBw -> "画面没有变化 · ${screenQuality.label}"
                                        latencyMs > 0 -> "${screenQuality.label} · $latencyMs 毫秒"
                                        else -> "正在连接"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = p.muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (activeTasks.isEmpty() && currentMode == "drive") {
                            IconBtn(Icons.halt, "让 AI 立刻停手", ::stopTasks, tint = p.danger, size = 46.dp)
                        }
                        IconBtn(if (paused) Icons.play else Icons.pause, if (paused) "继续看" else "暂停画面", { paused = !paused }, size = 46.dp)
                    }
                    activeTasks.firstOrNull()?.let { task ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 6.dp).clip(Radius.medium).background(p.card).padding(start = 12.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WaterRipple(width = 30.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(task.text.ifBlank { "AI 正在操作电脑" }, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            TextAction("停下", ::stopTasks, color = p.danger, icon = Icons.halt)
                        }
                    }
                }
            },
            rail = {
                if (side) {
                    Column(
                        Modifier.width(76.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 5.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                    ) { tools(Modifier.fillMaxWidth()) }
                }
            },
            bottom = {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (!side) Row(Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) { tools(Modifier.weight(1f)) }
                    when (shownPanel) {
                        ScreenPanel.Ask -> AskPanel(
                            text = askText,
                            onText = { askText = it },
                            mode = currentMode,
                            recording = voiceRecording,
                            transcribing = voiceTranscribing,
                            seconds = voiceSec,
                            canSpeak = onTranscribeVoice != null,
                            onMode = { sheet = ScreenSheet.Mode },
                            onVoice = ::toggleVoice,
                            onCancelVoice = ::cancelVoice,
                            onSend = {
                                runTask(askText)
                                askText = ""
                                focusManager.clearFocus()
                                if (side) panel = null
                            },
                        )
                        ScreenPanel.Keys -> KeysPanel(
                            text = typeText,
                            onText = { typeText = it },
                            onKey = { label, combo -> postAction("已按$label") { client.key(sessionId, combo) } },
                            onType = { submit ->
                                val t = typeText
                                typeText = ""
                                postAction(if (submit) "已输入并回车" else "已输入") { client.typeText(sessionId, t, submit = submit) }
                            },
                        )
                        null -> Unit
                    }
                }
            },
        ) {
            val picture: @Composable (Modifier) -> Unit = { mod ->
                Box(
                    mod
                        .clipToBounds()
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
                        .pointerInput(actionSerializer, screenW, screenH, originX, originY, doubleTapMode, zoomScale, zoomOffset, boxSize) {
                            run {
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
                                                            postAction("右键") {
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
                        .pointerInput(actionSerializer, touchpadMode, screenW, screenH, originX, originY, doubleTapMode) {
                            if (!touchpadMode) {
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
                                        postAction("右键") {
                                            client.tap(sessionId, mapped.first, mapped.second, doubleTap = false, rightClick = true)
                                        }
                                    },
                                )
                            }
                        }
                        .pointerInput(touchpadMode) {
                            if (!touchpadMode) {
                                detectTransformGestures { focus, pan, zoom, _ ->
                                    val next = (zoomScale * zoom).coerceIn(1f, 4f)
                                    val w = boxSize.width.toFloat()
                                    val h = boxSize.height.toFloat()
                                    val (x, y) = zoomAroundFocus(zoomOffset.x, zoomOffset.y, zoomScale, next, focus.x, focus.y, w, h, pan.x, pan.y)
                                    val (cx, cy) = clampZoomOffset(x, y, w, h, next, screenW, screenH)
                                    zoomScale = next
                                    zoomOffset = Offset(cx, cy)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = frameBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = "电脑屏幕",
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
                    } else if (error != null) {
                        StageMessage(error.orEmpty(), failed = true, action = "再试一次") {
                            error = null
                            lastHash = null
                            scope.launch { refreshStatus() }
                        }
                    } else if (sleeping) {
                        StageMessage("电脑屏幕休眠了", action = if (showDisplayControls) "叫醒屏幕" else null) { onHostDisplayAction(HostDisplayAction.Wake) }
                    } else {
                        StageMessage("正在连接电脑屏幕", busy = true)
                    }

                    // Where the finger or pen just clicked, and where the pen is hovering.
                    Canvas(Modifier.fillMaxSize()) {
                        tapRipple?.let { (pos, isRight) ->
                            drawCircle(color = (if (isRight) p.amber else p.accent).copy(alpha = 0.55f), radius = 9.dp.toPx(), center = pos)
                        }
                        stylusHoverPos?.let { hp -> drawStylusReticle(pos = hp, isEraser = false, accentColor = if (nextStylusClickRight) p.amber else p.accent) }
                    }
                    if (nextStylusClickRight) {
                        Text(
                            "下一次点按是右键，双击笔杆取消",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.amber,
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp).clip(CircleShape).background(p.amberSoft).padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                    if (zoomScale > 1.05f) {
                        SoftButton("还原大小", ::resetZoom, Modifier.align(Alignment.TopEnd).padding(10.dp), icon = Icons.fit, height = 38.dp)
                    }
                }
            }
            val trackpad: @Composable (Modifier) -> Unit = { mod ->
                Trackpad(
                    key = actionSerializer,
                    modifier = mod,
                    onMove = { dx, dy -> actionSerializer.addMoveDelta(dx * 2.2f, dy * 2.2f) },
                    onClick = { postAction { client.clickCurrent(sessionId, rightClick = false, doubleTap = false) } },
                    onDoubleClick = { postAction { client.clickCurrent(sessionId, rightClick = false, doubleTap = true) } },
                    onRightClick = { postAction("右键") { client.clickCurrent(sessionId, rightClick = true, doubleTap = false) } },
                )
            }
            if (!touchpadMode) {
                picture(Modifier.fillMaxSize())
                if (!side && frameBitmap != null && zoomScale <= 1.05f) {
                    Text(
                        "点画面就是点电脑，长按是右键，双指可以放大",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
                    )
                }
            } else if (side) {
                // A phone held sideways has room beside a 16:10 picture; use it instead of covering the picture.
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val spare = maxWidth - maxHeight * (screenW.toFloat() / screenH.coerceAtLeast(1))
                    val padWidth = if (spare > 220.dp) minOf(spare, 340.dp) else 240.dp
                    Row(Modifier.fillMaxSize()) {
                        picture(Modifier.weight(1f).fillMaxHeight())
                        trackpad(Modifier.width(padWidth).fillMaxHeight().padding(start = 8.dp, bottom = 6.dp))
                    }
                }
            } else {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val pictureHeight = minOf(maxWidth * (screenH.toFloat() / screenW.coerceAtLeast(1)), maxHeight * 0.56f)
                    Column(Modifier.fillMaxSize()) {
                        picture(Modifier.fillMaxWidth().height(pictureHeight))
                        trackpad(Modifier.weight(1f).fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp))
                    }
                }
            }
        }

        when (sheet) {
            ScreenSheet.More -> ScreenMoreSheet(
                quality = screenQuality,
                onQuality = {
                    screenQuality = it
                    lastHash = null
                    isSharp = false
                },
                display = currentDisplay,
                displayCount = displays.size,
                doubleTapMode = doubleTapMode,
                onDoubleTapMode = { doubleTapMode = it },
                showDisplayControls = showDisplayControls,
                onDisplays = { sheet = ScreenSheet.Displays },
                onWindows = ::loadWindows,
                onScreenshot = { sheet = ScreenSheet.None; askWithScreenshot() },
                onDisplayAction = onHostDisplayAction,
                onDismiss = { sheet = ScreenSheet.None },
            )
            ScreenSheet.Mode -> Sheet({ sheet = ScreenSheet.None }, title = "AI 怎么操作电脑", subtitle = "只影响 AI 动手的时候；你自己点画面随时有效") {
                Column(Modifier.padding(horizontal = 8.dp)) {
                    ScreenModes.forEach { (mode, note) ->
                        val open = mode in availableModes
                        PickRow(
                            title = freefallModeLabel(mode),
                            subtitle = when {
                                open -> note
                                mode == "drive" && !driveConsent -> "$note，要先在电脑端 Freefall 的设置里打开 Allow Drive"
                                else -> "$note，电脑上还没开放"
                            },
                            selected = mode == currentMode,
                            enabled = open,
                        ) {
                            changeMode(mode)
                            sheet = ScreenSheet.None
                        }
                    }
                }
            }
            ScreenSheet.Displays -> Sheet({ sheet = ScreenSheet.None }, title = "看哪块屏幕") {
                Column(Modifier.padding(horizontal = 8.dp)) {
                    displays.forEach { d ->
                        PickRow(d.label, "${d.width} × ${d.height}", selected = d.displayId == selectedDisplayId, icon = Icons.screen) {
                            showDisplay(d)
                            sheet = ScreenSheet.None
                        }
                    }
                }
            }
            ScreenSheet.Windows -> Sheet({ sheet = ScreenSheet.None }, title = "切到哪个窗口") {
                Column(Modifier.padding(horizontal = 8.dp)) {
                    val wins = windowsList
                    when {
                        wins == null -> Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            WaterRipple(width = 34.dp)
                            Spacer(Modifier.width(12.dp))
                            Text("正在读取电脑上的窗口", style = MaterialTheme.typography.bodyMedium, color = p.text2)
                        }
                        wins.isEmpty() -> Text("电脑上没有打开的窗口", style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(16.dp))
                        else -> wins.forEach { w ->
                            PickRow(w.appName.ifBlank { w.title }, w.title.takeIf { it.isNotBlank() && it != w.appName }, selected = false, icon = Icons.window) {
                                sheet = ScreenSheet.None
                                postAction("已切到 ${w.appName.ifBlank { w.title }}") {
                                    client.focusWindow(sessionId, w.pid, w.appName)
                                    lastHash = null
                                }
                            }
                        }
                    }
                }
            }
            ScreenSheet.None -> Unit
        }
    }

    annotBitmap?.let { bmp ->
        DeliverableAnnotateOverlay(
            bitmap = bmp,
            target = DeliverableAnnotTarget(kind = DeliverableKind.Screen, displayName = currentDisplay?.label ?: "电脑屏幕"),
            onClose = ::closeAnnotator,
            onCloseAllToChat = {
                closeAnnotator()
                onClose()
            },
        )
    }
}

@Composable
private fun ScreenTool(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier,
    tight: Boolean,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    Tool(
        icon,
        label,
        modifier.semantics { selected = active },
        tint = if (active) p.accent else p.text2,
        iconTint = if (active) p.accent else p.text,
        background = if (active) p.tint else Color.Transparent,
        padding = if (tight) 4.dp else 7.dp,
        onClick = onClick,
    )
}

/** The same box as in a chat, but what goes in here is done on the computer. */
@Composable
private fun AskPanel(
    text: String,
    onText: (String) -> Unit,
    mode: String,
    recording: Boolean,
    transcribing: Boolean,
    seconds: Int,
    canSpeak: Boolean,
    onMode: () -> Unit,
    onVoice: () -> Unit,
    onCancelVoice: () -> Unit,
    onSend: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val ready = text.isNotBlank() && !recording && !transcribing
    PanelBox {
        val style = MaterialTheme.typography.bodyLarge.copy(color = p.text, lineHeight = 23.fsp)
        Row(Modifier.fillMaxWidth().heightIn(min = 34.dp).padding(end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                recording -> {
                    Dot(p.danger, pulse = true, size = 9)
                    Spacer(Modifier.width(11.dp))
                    Text("正在听 $seconds 秒，说完点对勾", style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                transcribing -> {
                    WaterRipple(width = 30.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("正在听懂你说的话", style = style, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                else -> Box(Modifier.weight(1f)) {
                    if (text.isEmpty()) Text("想让电脑做什么？", style = style, color = p.muted, maxLines = 1)
                    BasicTextField(
                        value = text,
                        onValueChange = onText,
                        maxLines = 3,
                        textStyle = style,
                        cursorBrush = SolidColor(p.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (recording) {
                TextAction("取消", onCancelVoice, color = p.text2)
            } else {
                ComposerChip(
                    if (mode == "background") "AI 后台操作" else "AI ${freefallModeLabel(mode)}",
                    onMode,
                    color = when (mode) {
                        "drive" -> p.amber
                        "dry-run" -> p.text2
                        else -> p.text
                    },
                    chevron = true,
                    label = "AI 操作方式：${freefallModeLabel(mode)}，点按更改",
                )
            }
            Spacer(Modifier.weight(1f))
            if (canSpeak && !recording && !transcribing) IconBtn(Icons.mic, "说话", onVoice, tint = p.text2, size = 42.dp)
            val live = ready || recording
            Box(
                Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(if (live) p.accent else p.tint)
                    .clickable(enabled = live, role = Role.Button) { if (recording) onVoice() else { haptics?.click(); onSend() } }
                    .semanticsLabel(if (recording) "说完了" else "交给电脑做"),
                contentAlignment = Alignment.Center,
            ) { Icon(if (recording) Icons.check else Icons.send, null, tint = if (live) p.onAccent else p.accent, modifier = Modifier.size(21.dp)) }
        }
    }
}

/** Types into whatever has the focus on the computer. */
@Composable
private fun KeysPanel(text: String, onText: (String) -> Unit, onKey: (label: String, combo: String) -> Unit, onType: (submit: Boolean) -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(
        Modifier.widthIn(max = 640.dp).fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ScreenKeys.forEach { (label, combo) ->
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = p.text,
                maxLines = 1,
                modifier = Modifier.clip(Radius.small).background(p.card).clickable { haptics?.tick(); onKey(label, combo) }.padding(horizontal = 15.dp, vertical = 9.dp),
            )
        }
    }
    PanelBox {
        val style = MaterialTheme.typography.bodyLarge.copy(color = p.text, lineHeight = 23.fsp)
        Box(Modifier.fillMaxWidth().heightIn(min = 34.dp).padding(end = 10.dp), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) Text("打到电脑上的字", style = style, color = p.muted, maxLines = 1)
            BasicTextField(
                value = text,
                onValueChange = onText,
                maxLines = 3,
                textStyle = style,
                cursorBrush = SolidColor(p.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                keyboardActions = KeyboardActions.Default,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextAction("只输入", { onType(false) }, color = p.text2, enabled = text.isNotEmpty())
            Spacer(Modifier.weight(1f))
            SoftButton("输入并回车", { onType(true) }, tone = Tone.Primary, enabled = text.isNotEmpty(), height = 42.dp)
        }
    }
}

@Composable
private fun PanelBox(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
            .floating(RoundedCornerShape(24.dp))
            .padding(start = 16.dp, end = 6.dp, top = 9.dp, bottom = 6.dp),
        content = content,
    )
}

/** Slide to move the pointer; tap, double-tap and hold work like a laptop's. */
@Composable
private fun Trackpad(
    key: Any,
    modifier: Modifier,
    onMove: (Float, Float) -> Unit,
    onClick: () -> Unit,
    onDoubleClick: () -> Unit,
    onRightClick: () -> Unit,
) {
    val p = LocalPalette.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .heightIn(min = 96.dp)
                .clip(Radius.large)
                .background(p.card)
                .pointerInput(key) { detectTapGestures(onTap = { onClick() }, onDoubleTap = { onDoubleClick() }, onLongPress = { onRightClick() }) }
                .pointerInput(key) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        onMove(drag.x, drag.y)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.touchpad, null, tint = p.muted, modifier = Modifier.size(24.dp))
                Text("滑动移鼠标，长按是右键", style = MaterialTheme.typography.bodySmall, color = p.muted)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftButton("左键", onClick, Modifier.weight(1f), height = 46.dp)
            SoftButton("双击", onDoubleClick, Modifier.weight(1f), height = 46.dp)
            SoftButton("右键", onRightClick, Modifier.weight(1f), height = 46.dp)
        }
    }
}

@Composable
private fun ScreenMoreSheet(
    quality: ScreenQuality,
    onQuality: (ScreenQuality) -> Unit,
    display: RemoteDisplay?,
    displayCount: Int,
    doubleTapMode: Boolean,
    onDoubleTapMode: (Boolean) -> Unit,
    showDisplayControls: Boolean,
    onDisplays: () -> Unit,
    onWindows: () -> Unit,
    onScreenshot: () -> Unit,
    onDisplayAction: (HostDisplayAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    Sheet(onDismiss, title = "电脑屏幕") {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column {
                SectionLabel("画面清晰度", Modifier.padding(start = 6.dp, bottom = 8.dp))
                SegmentedBar(ScreenQuality.entries.toList(), quality, { it.label }, onQuality, Modifier.fillMaxWidth())
            }
            RowGroup(color = p.cardHigh, inset = 52.dp) {
                row { ListRow("截下这一屏问 AI", icon = Icons.camera, chevron = true, onClick = onScreenshot) }
                row { ListRow("切换电脑窗口", icon = Icons.window, chevron = true, onClick = onWindows) }
                if (displayCount > 1) row { ListRow("换一块屏幕", icon = Icons.screen, value = display?.label, chevron = true, onClick = onDisplays) }
                row { ToggleRow("点一下当作双击", doubleTapMode, onDoubleTapMode, icon = Icons.mouse) }
            }
            if (showDisplayControls) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionTile(Icons.screenOff, "息屏", Modifier.weight(1f)) { onDisplayAction(HostDisplayAction.Sleep) }
                    ActionTile(Icons.screenOn, "亮屏", Modifier.weight(1f)) { onDisplayAction(HostDisplayAction.Wake) }
                    ActionTile(Icons.lock, "锁屏", Modifier.weight(1f)) { onDisplayAction(HostDisplayAction.Lock) }
                }
            }
        }
    }
}
