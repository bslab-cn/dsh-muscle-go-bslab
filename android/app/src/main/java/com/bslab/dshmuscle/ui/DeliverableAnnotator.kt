package com.bslab.dshmuscle.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.util.Base64
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bslab.dshmuscle.data.DeliverableAnnotTarget
import com.bslab.dshmuscle.data.DeliverableAnnotTool
import com.bslab.dshmuscle.data.DeliverableAnnotationModel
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
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = false),
    ) {
        DeliverableAnnotateContent(
            bitmap = bitmap,
            target = target,
            onClose = onClose,
            onCloseAllToChat = onCloseAllToChat,
        )
    }
}

@Composable
fun DeliverableAnnotateContent(
    bitmap: Bitmap,
    target: DeliverableAnnotTarget,
    onClose: () -> Unit,
    onCloseAllToChat: () -> Unit = onClose,
) {
    val p = LocalPalette.current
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
                host.onToast("合成标注图片失败")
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
                append(" · 第${target.pageNumber}")
                if (target.pageCount != null && target.pageCount > 0) append("/${target.pageCount}")
                append("页")
            }
            if (target.videoPositionMs != null) {
                append(" · ")
                append(DeliverableAnnotationModel.formatVideoTimecode(target.videoPositionMs))
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xF507090E))
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // Top header bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF141822))
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(onClick = { haptics?.tick(); onClose() }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.close, "关闭批注", tint = Color.White)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    target.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    contextLabel + (DeliverableAnnotationModel.formatBadgeRange(strokes)?.let { " · 标号 $it" } ?: ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFFFD60A),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            AnnotToolPill("撤销", false) {
                haptics?.tick()
                strokes = DeliverableAnnotationModel.undoLast(strokes)
            }
            AnnotToolPill("清空", false) {
                haptics?.tick()
                strokes = emptyList()
            }
        }

        // Tool bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF1A1520))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DeliverableAnnotTool.entries.forEach { t ->
                val active = tool == t
                AnnotToolPill(
                    label = t.label,
                    active = active,
                    activeColor = if (t == DeliverableAnnotTool.Eraser) Color(0xFFFF6B6B) else Color(0xFFE53935),
                ) {
                    haptics?.tick()
                    tool = t
                    if (t != DeliverableAnnotTool.Eraser) lastDrawingTool = t
                }
            }
            AnnotPaletteColors.forEach { col ->
                val selected = color == col && tool != DeliverableAnnotTool.Eraser
                Box(
                    Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(col)
                        .border(if (selected) 2.5.dp else 1.dp, if (selected) Color.White else Color.White.copy(alpha = 0.25f), CircleShape)
                        .clickable {
                            haptics?.tick()
                            color = col
                            if (tool == DeliverableAnnotTool.Eraser) tool = lastDrawingTool
                        },
                )
            }
        }

        // Floating remote voice capsule when user holds/presses left-hand Xiaomi remote OK key
        if (hud.recording || hud.transcribing || !hud.hint.isNullOrBlank()) {
            RemoteControlHud(
                hud = hud,
                onStopAndSend = host.onStopRemoteRecording,
                onCancelRecording = host.onCancelRemoteRecording,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }

        // Drawing canvas
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(8.dp)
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
                    "圈画自动编号 ①②③ · 左手按遥控确定键可直接口播发回源",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp)
                        .clip(CircleShape)
                        .background(Color(0xBB000000))
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
        }

        // Bottom prompt & dispatch bar
        Column(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF141822))
                .border(1.dp, Color(0xFF283142))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(
                    "按红圈序号修改源文件",
                    "核对红圈处数据",
                    "优化红圈这里排版",
                    "解释并修复红圈问题",
                ).forEach { preset ->
                    AnnotToolPill(preset, active = false) { prompt = preset }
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
                        .background(Color(0xFF1E2533))
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                ) {
                    if (prompt.isEmpty()) {
                        Text(
                            "输入修改指令（或按左手遥控口播直发）",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.42f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                        cursorBrush = SolidColor(p.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                AnnotToolPill("填入聊天", active = true, activeColor = p.accent.copy(alpha = 0.85f)) {
                    exportAndDispatch(directSend = false)
                }
                AnnotToolPill(if (exporting) "合成中…" else "直接发AI", active = true, activeColor = Color(0xFFE53935)) {
                    exportAndDispatch(directSend = true)
                }
            }
        }
    }
}

@Composable
private fun AnnotToolPill(
    label: String,
    active: Boolean,
    activeColor: Color = Color(0xFFE53935),
    onClick: () -> Unit,
) {
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = Color.White.copy(alpha = if (active) 1f else 0.82f),
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) activeColor else Color(0xFF1E2533))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}
