package com.bslab.dshmuscle.ui

import androidx.core.view.WindowCompat
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.SideEffect
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Spacer
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.util.Base64
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bslab.dshmuscle.data.DeliverableAnnotTarget
import com.bslab.dshmuscle.data.DeliverableAnnotTool
import com.bslab.dshmuscle.data.DeliverableAnnotationModel
import com.bslab.dshmuscle.data.DeliverableKind
import com.bslab.dshmuscle.data.DeliverableStroke
import com.bslab.dshmuscle.data.ImageAttachment
import com.bslab.dshmuscle.data.NormPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Handler registered by whichever deliverable annotation overlay is currently active. */
interface DeliverableAnnotVoiceHandler {
    fun onTogglePenEraser()
    fun onVoiceDirectSend(transcript: String)
    fun onVoiceStage(transcript: String)
}

/** Shared host bridge so every deliverable viewer can dispatch annotated images and receive remote voice/stylus events. */
class DeliverableAnnotHostBridge(
    val remoteHud: StateFlow<RemoteHudState> = MutableStateFlow(RemoteHudState()),
    val stylusDoubleTapEvents: SharedFlow<Unit>? = null,
    val onRegisterHandler: (DeliverableAnnotVoiceHandler?) -> Unit = {},
    val onSendAnnotatedDirect: (attachment: ImageAttachment, fullPrompt: String, closePreview: () -> Unit) -> Unit = { _, _, _ -> },
    val onStageAnnotated: (attachment: ImageAttachment, fullPrompt: String, closePreview: () -> Unit) -> Unit = { _, _, _ -> },
    val onStopRemoteRecording: () -> Unit = {},
    val onCancelRemoteRecording: () -> Unit = {},
    val onToast: (String) -> Unit = {},
)

val LocalDeliverableAnnotHost = androidx.compose.runtime.compositionLocalOf { DeliverableAnnotHostBridge() }

private val AnnotPaletteColors = listOf(
    Color(0xFFFF3B30), // Vivid Red (default)
    Color(0xFFFFD60A), // Fluorescent Yellow
    Color(0xFF32D74B), // Bright Mint
)

private const val MAX_EXPORT_EDGE_PX = 2048

/** Renders an anti-aliased high-resolution annotated JPEG capped at [MAX_EXPORT_EDGE_PX]. */
fun renderDeliverableAnnotatedJpeg(source: Bitmap, strokes: List<DeliverableStroke>): ByteArray {
    val srcW = source.width.coerceAtLeast(1)
    val srcH = source.height.coerceAtLeast(1)
    val scale = if (max(srcW, srcH) > MAX_EXPORT_EDGE_PX) {
        MAX_EXPORT_EDGE_PX.toFloat() / max(srcW, srcH).toFloat()
    } else {
        1f
    }
    val outW = (srcW * scale).roundToInt().coerceAtLeast(1)
    val outH = (srcH * scale).roundToInt().coerceAtLeast(1)
    val canvasBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    try {
        val canvas = android.graphics.Canvas(canvasBmp)
        canvas.drawBitmap(source, null, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        val w = outW.toFloat()
        val h = outH.toFloat()
        val baseStroke = (min(w, h) * 0.0085f).coerceIn(4f, 13f)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = baseStroke
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = android.graphics.Color.parseColor("#FFE53935")
        }
        val badgeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = android.graphics.Color.WHITE
            strokeWidth = (baseStroke * 0.45f).coerceIn(2f, 5f)
        }
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val badgeRadius = (min(w, h) * 0.030f).coerceIn(18f, 38f)
        badgeTextPaint.textSize = badgeRadius * 1.18f

        fun drawBadge(cx: Float, cy: Float, number: Int) {
            val safeX = cx.coerceIn(badgeRadius + 2f, (w - badgeRadius - 2f).coerceAtLeast(badgeRadius + 2f))
            val safeY = cy.coerceIn(badgeRadius + 2f, (h - badgeRadius - 2f).coerceAtLeast(badgeRadius + 2f))
            canvas.drawCircle(safeX, safeY, badgeRadius, badgeFillPaint)
            canvas.drawCircle(safeX, safeY, badgeRadius, badgeRingPaint)
            val fm = badgeTextPaint.fontMetrics
            val baseline = safeY - (fm.ascent + fm.descent) / 2f
            canvas.drawText(number.toString(), safeX, baseline, badgeTextPaint)
        }

        val ordered = DeliverableAnnotationModel.renumberStrokes(strokes)
        for (s in ordered) {
            if (s.points.size < 2) continue
            strokePaint.color = s.colorArgb
            when (s.tool) {
                DeliverableAnnotTool.NumberedCircle -> {
                    val a = s.points.first()
                    val b = s.points.last()
                    val left = min(a.x, b.x) * w
                    val top = min(a.y, b.y) * h
                    val right = max(left + 14f, max(a.x, b.x) * w)
                    val bottom = max(top + 14f, max(a.y, b.y) * h)
                    val oval = RectF(left, top, right, bottom)
                    fillPaint.color = (s.colorArgb and 0x00FFFFFF) or (0x20 shl 24)
                    strokePaint.strokeWidth = baseStroke
                    canvas.drawOval(oval, fillPaint)
                    canvas.drawOval(oval, strokePaint)
                    s.badgeNumber?.let { drawBadge(left, top, it) }
                }
                DeliverableAnnotTool.NumberedArrow -> {
                    val ax = s.points.first().x * w
                    val ay = s.points.first().y * h
                    val bx = s.points.last().x * w
                    val by = s.points.last().y * h
                    strokePaint.strokeWidth = baseStroke
                    canvas.drawLine(ax, ay, bx, by, strokePaint)
                    val angle = atan2((by - ay).toDouble(), (bx - ax).toDouble())
                    val headLen = (baseStroke * 4.2f).coerceIn(20f, 50f)
                    val spread = Math.toRadians(28.0)
                    canvas.drawLine(bx, by, (bx - headLen * cos(angle - spread)).toFloat(), (by - headLen * sin(angle - spread)).toFloat(), strokePaint)
                    canvas.drawLine(bx, by, (bx - headLen * cos(angle + spread)).toFloat(), (by - headLen * sin(angle + spread)).toFloat(), strokePaint)
                    s.badgeNumber?.let { drawBadge(ax, ay, it) }
                }
                DeliverableAnnotTool.FreehandPen -> {
                    for (i in 0 until s.points.lastIndex) {
                        val p0 = s.points[i]
                        val p1 = s.points[i + 1]
                        val avgPressure = (p0.pressure + p1.pressure) / 2f
                        strokePaint.strokeWidth = DeliverableAnnotationModel.mapPressureToStrokeWidth(baseStroke, avgPressure)
                        canvas.drawLine(p0.x * w, p0.y * h, p1.x * w, p1.y * h, strokePaint)
                    }
                }
                DeliverableAnnotTool.Eraser -> Unit
            }
        }
        val out = ByteArrayOutputStream()
        canvasBmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
        return out.toByteArray()
    } finally {
        canvasBmp.recycle()
    }
}

/** Captures a live Android [View] (such as WebView or text reader container) to a software [Bitmap]. */
fun captureViewToBitmap(view: View, maxEdge: Int = MAX_EXPORT_EDGE_PX): Bitmap? {
    val vw = view.width
    val vh = view.height
    if (vw <= 0 || vh <= 0) return null
    val scale = if (max(vw, vh) > maxEdge) maxEdge.toFloat() / max(vw, vh).toFloat() else 1f
    val outW = (vw * scale).roundToInt().coerceAtLeast(1)
    val outH = (vh * scale).roundToInt().coerceAtLeast(1)
    return runCatching {
        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.scale(scale, scale)
        view.draw(canvas)
        bmp
    }.getOrNull()
}

/** Extracts the closest crisp video frame at [positionMs] (falls back to sync frame). */
suspend fun extractVideoFrameBitmap(file: File, positionMs: Long): Bitmap? = withContext(Dispatchers.IO) {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(file.absolutePath)
        val us = (positionMs.coerceAtLeast(0L)) * 1_000L
        retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
            ?: retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

internal fun fitRectInBox(boxW: Float, boxH: Float, imgW: Int, imgH: Int): RectF? {
    if (boxW <= 1f || boxH <= 1f || imgW <= 0 || imgH <= 0) return null
    val scale = min(boxW / imgW.toFloat(), boxH / imgH.toFloat())
    val drawnW = imgW * scale
    val drawnH = imgH * scale
    val left = (boxW - drawnW) / 2f
    val top = (boxH - drawnH) / 2f
    return RectF(left, top, left + drawnW, top + drawnH)
}

internal fun DrawScope.drawDeliverableStrokes(
    strokes: List<DeliverableStroke>,
    activeStroke: DeliverableStroke?,
    rect: RectF,
) {
    val baseW = (min(rect.width(), rect.height()) * 0.0095f).coerceIn(4f, 10f)
    val badgeRadius = (min(rect.width(), rect.height()) * 0.032f).coerceIn(14f, 28f)
    val combined = activeStroke?.let {
        DeliverableAnnotationModel.renumberStrokes(strokes + it)
    } ?: DeliverableAnnotationModel.renumberStrokes(strokes)

    val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = android.graphics.Color.parseColor("#FFE53935")
    }
    val badgeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = android.graphics.Color.WHITE
        strokeWidth = 2.5f
    }
    val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = badgeRadius * 1.18f
    }

    fun drawBadge(cx: Float, cy: Float, number: Int) {
        val nc = drawContext.canvas.nativeCanvas
        val safeX = cx.coerceIn(rect.left + badgeRadius, (rect.right - badgeRadius).coerceAtLeast(rect.left + badgeRadius))
        val safeY = cy.coerceIn(rect.top + badgeRadius, (rect.bottom - badgeRadius).coerceAtLeast(rect.top + badgeRadius))
        nc.drawCircle(safeX, safeY, badgeRadius, badgeFillPaint)
        nc.drawCircle(safeX, safeY, badgeRadius, badgeRingPaint)
        val fm = badgeTextPaint.fontMetrics
        nc.drawText(number.toString(), safeX, safeY - (fm.ascent + fm.descent) / 2f, badgeTextPaint)
    }

    for (s in combined) {
        if (s.points.size < 2) continue
        val color = Color(s.colorArgb)
        when (s.tool) {
            DeliverableAnnotTool.NumberedCircle -> {
                val a = s.points.first()
                val b = s.points.last()
                val left = rect.left + min(a.x, b.x) * rect.width()
                val top = rect.top + min(a.y, b.y) * rect.height()
                val w = max(12f, kotlin.math.abs(b.x - a.x) * rect.width())
                val h = max(12f, kotlin.math.abs(b.y - a.y) * rect.height())
                drawOval(color = color.copy(alpha = 0.14f), topLeft = Offset(left, top), size = Size(w, h))
                drawOval(color = color, topLeft = Offset(left, top), size = Size(w, h), style = Stroke(width = baseW, cap = StrokeCap.Round))
                s.badgeNumber?.let { drawBadge(left, top, it) }
            }
            DeliverableAnnotTool.NumberedArrow -> {
                val ax = rect.left + s.points.first().x * rect.width()
                val ay = rect.top + s.points.first().y * rect.height()
                val bx = rect.left + s.points.last().x * rect.width()
                val by = rect.top + s.points.last().y * rect.height()
                drawLine(color, Offset(ax, ay), Offset(bx, by), strokeWidth = baseW, cap = StrokeCap.Round)
                val angle = atan2((by - ay).toDouble(), (bx - ax).toDouble())
                val headLen = (baseW * 4.2f).coerceIn(18f, 40f)
                val spread = Math.toRadians(28.0)
                drawLine(color, Offset(bx, by), Offset((bx - headLen * cos(angle - spread)).toFloat(), (by - headLen * sin(angle - spread)).toFloat()), strokeWidth = baseW, cap = StrokeCap.Round)
                drawLine(color, Offset(bx, by), Offset((bx - headLen * cos(angle + spread)).toFloat(), (by - headLen * sin(angle + spread)).toFloat()), strokeWidth = baseW, cap = StrokeCap.Round)
                s.badgeNumber?.let { drawBadge(ax, ay, it) }
            }
            DeliverableAnnotTool.FreehandPen -> {
                for (i in 0 until s.points.lastIndex) {
                    val p0 = s.points[i]
                    val p1 = s.points[i + 1]
                    val avgPressure = (p0.pressure + p1.pressure) / 2f
                    val sw = DeliverableAnnotationModel.mapPressureToStrokeWidth(baseW, avgPressure)
                    drawLine(
                        color = color,
                        start = Offset(rect.left + p0.x * rect.width(), rect.top + p0.y * rect.height()),
                        end = Offset(rect.left + p1.x * rect.width(), rect.top + p1.y * rect.height()),
                        strokeWidth = sw,
                        cap = StrokeCap.Round,
                    )
                }
            }
            DeliverableAnnotTool.Eraser -> Unit
        }
    }
}

internal fun DrawScope.drawStylusReticle(pos: Offset, isEraser: Boolean = false, accentColor: Color = Color(0xFFFFD60A)) {
    val ringColor = if (isEraser) Color(0xFFFF8A80) else accentColor
    drawCircle(color = Color.White.copy(alpha = 0.72f), radius = 14.dp.toPx(), center = pos, style = Stroke(width = 2.dp.toPx()))
    drawCircle(color = ringColor, radius = 11.dp.toPx(), center = pos, style = Stroke(width = 1.6.dp.toPx()))
    drawCircle(color = ringColor, radius = 2.4.dp.toPx(), center = pos)
}

/**
 * Full-screen unified red-pen numbered annotation overlay for ANY deliverable snapshot:
 * Word/Excel/PPT page, PDF page, image, video frozen frame, HTML WebView snapshot, or text view snapshot.
 * Automatically integrates with left-hand Xiaomi remote voice & Pencil 3 Pro double-tap.
 */
@Composable
fun DeliverableAnnotateOverlay(
    bitmap: Bitmap,
    target: DeliverableAnnotTarget,
    onClose: () -> Unit,
    onCloseAllToChat: () -> Unit = onClose,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = false, decorFitsSystemWindows = false),
    ) {
        LightBarsInDialog()
        DeliverableAnnotateContent(
            bitmap = bitmap,
            target = target,
            onClose = onClose,
            onCloseAllToChat = onCloseAllToChat,
        )
    }
}

/** A dialog has its own window; tell it that its bars sit on a dark ground. */
@Composable
private fun LightBarsInDialog() {
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        // The dialog rounds its width down and can end a pixel short of the screen edge; what is behind it must be black.
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(1f)
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }
}

@Composable
fun DeliverableAnnotateContent(
    bitmap: Bitmap,
    target: DeliverableAnnotTarget,
    onClose: () -> Unit,
    onCloseAllToChat: () -> Unit = onClose,
) {
    val haptics = LocalHaptics.current
    val host = LocalDeliverableAnnotHost.current
    val scope = rememberCoroutineScope()
    val hud by host.remoteHud.collectAsState()

    val imgBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    var tool by remember { mutableStateOf(DeliverableAnnotTool.NumberedCircle) }
    var lastDrawingTool by remember { mutableStateOf(DeliverableAnnotTool.NumberedCircle) }
    var color by remember { mutableStateOf(AnnotPaletteColors.first()) }
    var strokes by remember { mutableStateOf<List<DeliverableStroke>>(emptyList()) }
    var activeStroke by remember { mutableStateOf<DeliverableStroke?>(null) }
    var nextStrokeId by remember { mutableLongStateOf(1L) }
    var hoverPos by remember { mutableStateOf<Offset?>(null) }
    var prompt by remember { mutableStateOf("") }
    var exporting by remember { mutableStateOf(false) }

    val latestStrokes by rememberUpdatedState(strokes)
    val latestPrompt by rememberUpdatedState(prompt)
    val latestTarget by rememberUpdatedState(target)
    val latestBitmap by rememberUpdatedState(bitmap)
    val latestTool by rememberUpdatedState(tool)
    val latestLastDrawingTool by rememberUpdatedState(lastDrawingTool)

    fun togglePenEraser() {
        val (nextTool, nextLast) = DeliverableAnnotationModel.togglePenAndEraser(latestTool, latestLastDrawingTool)
        tool = nextTool
        lastDrawingTool = nextLast
        haptics?.tick()
        host.onToast(if (nextTool == DeliverableAnnotTool.Eraser) "已切到橡皮擦" else "已切回${nextTool.label}")
    }

    fun exportAndDispatch(directSend: Boolean, overridePrompt: String? = null) {
        if (exporting) return
        exporting = true
        val bmpSnap = latestBitmap
        val strokesSnap = latestStrokes
        val targetSnap = latestTarget
        val instruction = overridePrompt ?: latestPrompt
        scope.launch {
            val att = withContext(Dispatchers.Default) {
                runCatching {
                    val jpeg = renderDeliverableAnnotatedJpeg(bmpSnap, strokesSnap)
                    val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                    val safeFileName = "${targetSnap.displayName.substringBeforeLast('.')}-annotated.jpg"
                    ImageAttachment("image/jpeg", b64, safeFileName)
                }.getOrNull()
            }
            exporting = false
            if (att == null) {
                host.onToast("圈批图没做成，请再试一次")
                return@launch
            }
            val fullPrompt = DeliverableAnnotationModel.buildPrompt(targetSnap, strokesSnap, instruction)
            if (directSend) {
                host.onSendAnnotatedDirect(att, fullPrompt, onCloseAllToChat)
            } else {
                host.onStageAnnotated(att, fullPrompt, onCloseAllToChat)
            }
        }
    }

    val handler = remember {
        object : DeliverableAnnotVoiceHandler {
            override fun onTogglePenEraser() = togglePenEraser()
            override fun onVoiceDirectSend(transcript: String) = exportAndDispatch(directSend = true, overridePrompt = transcript)
            override fun onVoiceStage(transcript: String) = exportAndDispatch(directSend = false, overridePrompt = transcript)
        }
    }

    DisposableEffect(host, handler) {
        host.onRegisterHandler(handler)
        onDispose { host.onRegisterHandler(null) }
    }

    val contextLabel = remember(target) {
        buildString {
            append(target.kind.label)
            if (target.pageNumber != null && target.pageNumber > 0) {
                append(" · 第 ${target.pageNumber}")
                if (target.pageCount != null && target.pageCount > 0) append(" / ${target.pageCount}")
                append(" 页")
            }
            if (target.videoPositionMs != null) {
                append(" · ")
                append(DeliverableAnnotationModel.formatVideoTimecode(target.videoPositionMs))
            }
        }
    }

    val side = LocalWindowLayout.current.isCompactHeight
    val badges = DeliverableAnnotationModel.formatBadgeRange(strokes)
    val tools: @Composable (Modifier) -> Unit = { each ->
        DeliverableAnnotTool.entries.forEach { t ->
            AnnotTool(t, tool == t, each) {
                tool = t
                if (t != DeliverableAnnotTool.Eraser) lastDrawingTool = t
            }
        }
    }
    val colors: @Composable () -> Unit = {
        AnnotPaletteColors.forEachIndexed { index, col ->
            AnnotColorDot(col, listOf("红色", "黄色", "绿色")[index], color == col && tool != DeliverableAnnotTool.Eraser) {
                color = col
                if (tool == DeliverableAnnotTool.Eraser) tool = lastDrawingTool
            }
        }
    }
    Stage {
        StageLayout(
            side = side,
            modifier = Modifier.safeDrawingPadding(),
            top = {
                Column {
                    ViewerTitle(
                        title = target.displayName,
                        subtitle = listOfNotNull(contextLabel, badges?.let { "已标 $it" }).joinToString(" · "),
                        onClose = onClose,
                    ) {
                        val p = LocalPalette.current
                        IconBtn(Icons.undo, "撤销上一笔", { strokes = DeliverableAnnotationModel.undoLast(strokes) }, tint = p.text, enabled = strokes.isNotEmpty())
                        IconBtn(Icons.delete, "清空圈批", { strokes = emptyList() }, tint = p.text, enabled = strokes.isNotEmpty())
                    }
                    // Recording started with the remote control shows up here as well.
                    if (hud.recording || hud.transcribing || !hud.hint.isNullOrBlank()) {
                        RemoteControlHud(
                            hud = hud,
                            onStopAndSend = host.onStopRemoteRecording,
                            onCancelRecording = host.onCancelRemoteRecording,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        )
                    }
                }
            },
            rail = {
                if (side) {
                    Column(
                        Modifier.width(76.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                    ) {
                        tools(Modifier.fillMaxWidth().padding(horizontal = 6.dp))
                        colors()
                    }
                }
            },
            bottom = {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (!side) {
                        Row(
                            Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            tools(Modifier.weight(1f))
                            Spacer(Modifier.width(8.dp))
                            colors()
                        }
                    }
                    AnnotComposer(
                        prompt = prompt,
                        onPrompt = { prompt = it },
                        showIdeas = !side,
                        busy = exporting,
                        onStage = { exportAndDispatch(directSend = false) },
                        onSend = { exportAndDispatch(directSend = true) },
                        ideas = if (target.kind == DeliverableKind.Screen) ScreenIdeas else AnnotIdeas,
                        hint = if (target.kind == DeliverableKind.Screen) "想问什么？不写也能发" else "想怎么改？不写也能发",
                    )
                }
            },
        ) {
            val p = LocalPalette.current
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .pointerInput(bitmap, tool, color) {
                        awaitEachGesture {
                            val firstEvent = awaitPointerEvent(PointerEventPass.Main)
                            val change = firstEvent.changes.firstOrNull() ?: return@awaitEachGesture
                            val isStylus = change.type == PointerType.Stylus
                            val isEraserPointer = change.type == PointerType.Eraser
                            if (firstEvent.type == PointerEventType.Move && !change.pressed) {
                                if (isStylus || isEraserPointer) hoverPos = change.position
                                return@awaitEachGesture
                            }
                            if (firstEvent.type == PointerEventType.Exit) {
                                hoverPos = null
                                return@awaitEachGesture
                            }
                            if (!change.pressed) return@awaitEachGesture
                            hoverPos = if (isStylus || isEraserPointer) change.position else null
                            val rect = fitRectInBox(size.width.toFloat(), size.height.toFloat(), bitmap.width, bitmap.height)
                                ?: return@awaitEachGesture
                            val effectiveTool = if (isEraserPointer) DeliverableAnnotTool.Eraser else tool

                            fun toNorm(pos: Offset, pressure: Float): NormPoint = NormPoint(
                                x = ((pos.x - rect.left) / rect.width().coerceAtLeast(1f)).coerceIn(0f, 1f),
                                y = ((pos.y - rect.top) / rect.height().coerceAtLeast(1f)).coerceIn(0f, 1f),
                                pressure = pressure.coerceIn(0.1f, 1.0f),
                            )

                            change.consume()
                            val startNorm = toNorm(change.position, change.pressure)
                            if (effectiveTool == DeliverableAnnotTool.Eraser) {
                                val erased = DeliverableAnnotationModel.eraseAt(latestStrokes, startNorm)
                                if (erased !== latestStrokes) {
                                    strokes = erased
                                    haptics?.tick()
                                }
                                while (true) {
                                    val ev = awaitPointerEvent(PointerEventPass.Main)
                                    val c = ev.changes.firstOrNull { it.id == change.id } ?: break
                                    c.consume()
                                    hoverPos = if (c.type == PointerType.Stylus || c.type == PointerType.Eraser) c.position else null
                                    if (!c.pressed) break
                                    val nextErased = DeliverableAnnotationModel.eraseAt(latestStrokes, toNorm(c.position, c.pressure))
                                    if (nextErased !== latestStrokes) {
                                        strokes = nextErased
                                        haptics?.tick()
                                    }
                                }
                            } else {
                                val id = nextStrokeId++
                                activeStroke = DeliverableStroke(id, effectiveTool, color.toArgb(), listOf(startNorm, startNorm))
                                while (true) {
                                    val ev = awaitPointerEvent(PointerEventPass.Main)
                                    val c = ev.changes.firstOrNull { it.id == change.id } ?: break
                                    c.consume()
                                    hoverPos = if (c.type == PointerType.Stylus || c.type == PointerType.Eraser) c.position else null
                                    val norm = toNorm(c.position, c.pressure)
                                    val cur = activeStroke
                                    if (cur != null) {
                                        activeStroke = when (cur.tool) {
                                            DeliverableAnnotTool.NumberedCircle,
                                            DeliverableAnnotTool.NumberedArrow -> cur.copy(points = listOf(cur.points.first(), norm))
                                            DeliverableAnnotTool.FreehandPen -> cur.copy(points = cur.points + norm)
                                            DeliverableAnnotTool.Eraser -> null
                                        }
                                    }
                                    if (!c.pressed) break
                                }
                                activeStroke?.let { finished ->
                                    strokes = DeliverableAnnotationModel.addStroke(
                                        latestStrokes,
                                        finished.tool,
                                        finished.colorArgb,
                                        finished.points,
                                        nextId = finished.id,
                                    )
                                    haptics?.tick()
                                }
                                activeStroke = null
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = imgBitmap,
                    contentDescription = target.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                Canvas(Modifier.fillMaxSize()) {
                    val rect = fitRectInBox(size.width, size.height, bitmap.width, bitmap.height) ?: return@Canvas
                    drawDeliverableStrokes(strokes, activeStroke, rect)
                    hoverPos?.let { hp ->
                        drawStylusReticle(hp, isEraser = tool == DeliverableAnnotTool.Eraser)
                    }
                }
                if (strokes.isEmpty() && activeStroke == null) {
                    Text(
                        "在图上拖动画圈，会自动编号",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.text,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 12.dp)
                            .clip(CircleShape)
                            .background(p.ink.copy(alpha = 0.78f))
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AnnotTool(tool: DeliverableAnnotTool, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    val (icon, label) = when (tool) {
        DeliverableAnnotTool.NumberedCircle -> Icons.shapeCircle to "画圈"
        DeliverableAnnotTool.NumberedArrow -> Icons.shapeArrow to "箭头"
        DeliverableAnnotTool.FreehandPen -> Icons.pen to "画笔"
        DeliverableAnnotTool.Eraser -> Icons.eraser to "橡皮"
    }
    Tool(
        icon,
        label,
        modifier.semantics { selected = active },
        tint = if (active) p.accent else p.text2,
        iconTint = if (active) p.accent else p.text,
        background = if (active) p.tint else Color.Transparent,
        onClick = onClick,
    )
}

@Composable
internal fun AnnotColorDot(color: Color, label: String, active: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Box(
        Modifier.size(38.dp).clip(CircleShape).clickable { haptics?.tick(); onClick() }.semantics { contentDescription = label; selected = active },
        contentAlignment = Alignment.Center,
    ) {
        if (active) Box(Modifier.size(30.dp).border(2.dp, p.text, CircleShape))
        Box(Modifier.size(20.dp).clip(CircleShape).background(color))
    }
}

private val ScreenIdeas = listOf("修一下圈出的地方", "解释圈出的报错", "优化圈出的排版", "帮我处理圈出的位置")
private val AnnotIdeas = listOf("按编号改源文件", "核对圈出的数据", "优化圈出的排版", "解释并修好圈出的问题")

/** Same shape as the chat input: what to do with the marked picture, then send it or keep it for later. */
@Composable
internal fun AnnotComposer(
    prompt: String,
    onPrompt: (String) -> Unit,
    showIdeas: Boolean,
    busy: Boolean,
    onStage: () -> Unit,
    onSend: () -> Unit,
    ideas: List<String>,
    hint: String,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showIdeas && prompt.isEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ideas.forEach { idea ->
                    Text(
                        idea,
                        style = MaterialTheme.typography.bodySmall,
                        color = p.text2,
                        maxLines = 1,
                        modifier = Modifier.clip(CircleShape).background(p.card).clickable { haptics?.tick(); onPrompt(idea) }.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
        Column(Modifier.fillMaxWidth().floating(RoundedCornerShape(24.dp)).padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 6.dp)) {
            val style = MaterialTheme.typography.bodyLarge.copy(color = p.text, lineHeight = 23.fsp)
            Box(Modifier.fillMaxWidth().padding(end = 10.dp)) {
                if (prompt.isEmpty()) Text(hint, style = style, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(
                    value = prompt,
                    onValueChange = onPrompt,
                    maxLines = 3,
                    textStyle = style,
                    cursorBrush = SolidColor(p.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextAction("先放进输入框", onStage, Modifier.offset(x = (-10).dp), color = p.text2, enabled = !busy)
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier.size(42.dp).clip(CircleShape).background(p.accent).clickable(enabled = !busy, role = Role.Button) { haptics?.click(); onSend() }.semanticsLabel("直接发给 AI"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = p.onAccent, strokeWidth = 2.dp)
                    else Icon(Icons.send, null, tint = p.onAccent, modifier = Modifier.size(21.dp))
                }
            }
        }
    }
}
