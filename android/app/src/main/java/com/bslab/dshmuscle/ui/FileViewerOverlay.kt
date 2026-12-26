package com.bslab.dshmuscle.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.webkit.WebView
import android.widget.ImageView
import android.widget.VideoView
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bslab.dshmuscle.AudioPreview
import com.bslab.dshmuscle.FileActionPreview
import com.bslab.dshmuscle.PdfPreview
import com.bslab.dshmuscle.VideoPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.bslab.dshmuscle.FileDownload
import com.bslab.dshmuscle.ImagePreview
import com.bslab.dshmuscle.data.DeliverableAnnotTarget
import com.bslab.dshmuscle.data.DeliverableKind
import com.bslab.dshmuscle.data.DownloadRoute
import com.bslab.dshmuscle.data.DownloadRouteFormatter
import com.bslab.dshmuscle.data.formatFileSize
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun DownloadProgressBanner(
    download: FileDownload,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val isLan = download.route == DownloadRoute.LanHttp ||
        download.route == DownloadRoute.LanRpc ||
        (download.route == null && download.lanDirect)
    val isRelay = download.route == DownloadRoute.Relay
    val borderColor = when {
        isLan -> p.mint.copy(alpha = 0.55f)
        isRelay -> p.amber.copy(alpha = 0.6f)
        else -> p.accent.copy(alpha = 0.5f)
    }
    val progressColor = when {
        isLan -> p.mint
        isRelay -> p.amber
        else -> p.accent
    }
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(p.cardHigh)
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "拉取 ${download.name}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val stats = download.statusText ?: DownloadRouteFormatter.formatStatsLine(
                    route = download.route,
                    fallbackReason = download.fallbackReason,
                    lanDirect = download.lanDirect,
                    reusedBytes = download.reusedBytes,
                    received = download.received,
                    total = download.total,
                    bytesPerSec = download.bytesPerSec,
                )
                Text(
                    stats,
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        isLan || download.statusText != null -> p.mint
                        isRelay -> p.amber
                        else -> p.accent
                    },
                )
            }
            if (onCancel != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "取消",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.danger,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(p.danger.copy(alpha = 0.14f))
                        .clickable { onCancel() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
        val total = download.total
        if (download.statusText == null && total != null && total > 0) {
            LinearProgressIndicator(
                progress = { (download.received.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                color = progressColor,
                trackColor = p.stroke,
                modifier = Modifier.fillMaxWidth().height(3.dp),
            )
        } else {
            LinearProgressIndicator(
                color = progressColor,
                trackColor = p.stroke,
                modifier = Modifier.fillMaxWidth().height(3.dp),
            )
        }
    }
}

@Composable
fun ImagePreviewOverlay(
    preview: ImagePreview,
    onSaveGallery: () -> Unit,
    onOpenExternal: () -> Unit,
    onShareWeChat: (() -> Unit)? = null,
    onShareQQ: (() -> Unit)? = null,
    onShare: () -> Unit,
    onClose: () -> Unit,
) {
    val p = LocalPalette.current
    val path = preview.file.absolutePath
    val isSvg = path.lowercase().endsWith(".svg")
    var decodedDrawable by remember(path) { mutableStateOf<android.graphics.drawable.Drawable?>(null) }
    var decodedBitmap by remember(path) { mutableStateOf<Bitmap?>(null) }
    var svgHtml by remember(path) { mutableStateOf<String?>(null) }
    var loading by remember(path) { mutableStateOf(true) }
    var decodeError by remember(path) { mutableStateOf<String?>(null) }
    var scale by remember(path) { mutableFloatStateOf(1f) }
    var offset by remember(path) { mutableStateOf(Offset.Zero) }
    var annotBitmap by remember(path) { mutableStateOf<Bitmap?>(null) }
    val annotHost = LocalDeliverableAnnotHost.current
    val haptics = LocalHaptics.current

    fun openImageAnnotator() {
        val readyBmp = decodedBitmap ?: decodedDrawable?.let { d ->
            val w = d.intrinsicWidth.takeIf { it > 0 } ?: 1080
            val h = d.intrinsicHeight.takeIf { it > 0 } ?: 1080
            runCatching {
                val b = Bitmap.createBitmap(w.coerceAtMost(2048), h.coerceAtMost(2048), Bitmap.Config.ARGB_8888)
                val c = android.graphics.Canvas(b)
                d.setBounds(0, 0, b.width, b.height)
                d.draw(c)
                b
            }.getOrNull()
        }
        if (readyBmp != null) {
            haptics?.tick()
            annotBitmap = readyBmp
        } else {
            annotHost.onToast("图片尚未加载完成，请稍后重试")
        }
    }

    LaunchedEffect(path) {
        loading = true
        decodeError = null
        decodedDrawable = null
        decodedBitmap = null
        svgHtml = null
        val lower = path.lowercase()
        val isAnimatedCandidate = lower.endsWith(".gif") || lower.endsWith(".webp")
        val maxEdge = 3072
        withContext(Dispatchers.IO) {
            runCatching {
                if (isSvg) {
                    val maxSvgBytes = 2L * 1024L * 1024L
                    if (preview.file.length() > maxSvgBytes) {
                        throw IllegalStateException("SVG 文件过大，请用外部应用打开")
                    }
                    val raw = preview.file.readText(Charsets.UTF_8)
                    val safeSvg = raw.replace(Regex("(?is)<script\\b[^>]*>.*?</script>"), "")
                    svgHtml = """
                        <!DOCTYPE html>
                        <html>
                        <head>
                          <meta charset="utf-8" />
                          <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes" />
                          <style>
                            html, body {
                              margin: 0;
                              padding: 16px;
                              width: 100%;
                              height: 100%;
                              box-sizing: border-box;
                              display: flex;
                              align-items: center;
                              justify-content: center;
                              background-color: #11151d;
                              background-image:
                                linear-gradient(45deg, rgba(255,255,255,0.06) 25%, transparent 25%),
                                linear-gradient(-45deg, rgba(255,255,255,0.06) 25%, transparent 25%),
                                linear-gradient(45deg, transparent 75%, rgba(255,255,255,0.06) 75%),
                                linear-gradient(-45deg, transparent 75%, rgba(255,255,255,0.06) 75%);
                              background-size: 24px 24px;
                              background-position: 0 0, 0 12px, 12px -12px, -12px 0;
                            }
                            svg {
                              max-width: 92vw;
                              max-height: 82vh;
                              width: auto;
                              height: auto;
                              display: block;
                            }
                          </style>
                        </head>
                        <body>$safeSvg</body>
                        </html>
                    """.trimIndent()
                } else if (Build.VERSION.SDK_INT >= 28) {
                    val src = ImageDecoder.createSource(preview.file)
                    val d = ImageDecoder.decodeDrawable(src) { decoder, info, _ ->
                        val w = info.size.width
                        val h = info.size.height
                        if (!isAnimatedCandidate && (w > maxEdge || h > maxEdge)) {
                            val ratio = maxEdge.toFloat() / maxOf(w, h).toFloat()
                            decoder.setTargetSize(
                                (w * ratio).toInt().coerceAtLeast(1),
                                (h * ratio).toInt().coerceAtLeast(1),
                            )
                        }
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    decodedDrawable = d
                } else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(path, bounds)
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val bmp = BitmapFactory.decodeFile(path, opts)
                        ?: throw IllegalStateException("图片解码失败")
                    decodedBitmap = bmp
                }
            }.onFailure { err ->
                decodeError = com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(err, "图片解码失败")
            }
        }
        loading = false
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xF0080A0F))
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(onClick = onClose, modifier = Modifier.size(38.dp)) { Icon(Icons.close, "关闭", tint = Color.White) }
            Text(
                preview.name,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        PreviewShareBar(
            onShareWeChat = onShareWeChat,
            onShareQQ = onShareQQ,
            onShare = onShare,
            onOpenExternal = onOpenExternal,
            leading = {
                if (!isSvg) PreviewPill("🖊️ 批注", Color(0xFFE53935), ::openImageAnnotator)
                if (!isSvg) PreviewPill("存相册", Color.White.copy(alpha = 0.16f), onSaveGallery)
            },
        )
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .let { mod ->
                    if (!isSvg) {
                        mod.pointerInput(path, decodedBitmap, decodedDrawable) {
                            awaitEachGesture {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val c = ev.changes.firstOrNull() ?: return@awaitEachGesture
                                if (c.type == PointerType.Stylus && c.pressed && ev.type == PointerEventType.Press) {
                                    c.consume()
                                    openImageAnnotator()
                                }
                            }
                        }
                    } else mod
                }
                .pointerInput(path) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1.1f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                            }
                        },
                    )
                }
                .pointerInput(path) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 5f)
                        scale = nextScale
                        offset = if (nextScale <= 1.02f) Offset.Zero else offset + pan
                    }
                }
                .padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            when {
                loading -> CircularProgressIndicator(Modifier.size(32.dp), color = p.accent, strokeWidth = 2.5.dp)
                decodeError != null -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(decodeError.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFF8A80))
                    Text(
                        "使用外部应用打开",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(p.accent.copy(alpha = 0.18f))
                            .clickable(onClick = onOpenExternal)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
                isSvg && svgHtml != null -> AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            settings.javaScriptEnabled = false
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                        }
                    },
                    update = { webView ->
                        val html = svgHtml ?: return@AndroidView
                        if (webView.tag != path) {
                            webView.tag = path
                            webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                        }
                    },
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),
                )
                else -> AndroidView(
                    factory = { ctx ->
                        ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                    },
                    update = { view ->
                        val d = decodedDrawable
                        val bmp = decodedBitmap
                        if (d != null) {
                            view.setImageDrawable(d)
                            if (d is Animatable) d.start()
                        } else if (bmp != null) {
                            view.setImageBitmap(bmp)
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offset.x,
                            translationY = offset.y,
                        ),
                )
            }
        }
    }

    annotBitmap?.let { bmp ->
        DeliverableAnnotateOverlay(
            bitmap = bmp,
            target = DeliverableAnnotTarget(
                kind = DeliverableKind.Image,
                displayName = preview.name,
                remotePath = preview.remotePath ?: preview.name,
            ),
            onClose = { annotBitmap = null },
            onCloseAllToChat = {
                annotBitmap = null
                onClose()
            },
        )
    }
}

/**
 * Renders Office documents (.docx/.doc/.xlsx/.xls/.pptx/.ppt) by requesting a PDF from the host
 * (`officeToPdf/render`) and showing it page by page on demand with the shared [PagedPdfViewer].
 * The converted PDF is only a private temporary copy (deleted on close); sharing always uses the original file.
 */
@Composable
fun OfficePdfPreviewOverlay(
    name: String,
    path: String,
    onRenderOfficePdf: (suspend (String) -> ByteArray?)? = null,
    onShareWeChat: (() -> Unit)? = null,
    onShareQQ: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onOpenExternal: (() -> Unit)? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val renderOffice by rememberUpdatedState(onRenderOfficePdf)
    val load = rememberPdfLoad(path, "PDF 渲染失败") {
        val render = renderOffice ?: throw PdfPreviewMessage("未连接文档预览服务")
        val bytes = try {
            render(path)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        if (bytes == null || bytes.isEmpty()) throw PdfPreviewMessage("无法生成 PDF 预览")
        // Keep ownership through the IO-to-main handoff, even if the preview is dismissed mid-open.
        withContext(NonCancellable) {
            val file = withContext(Dispatchers.IO) {
                val f = File.createTempFile("dsh_office_", ".pdf", context.cacheDir)
                try {
                    f.writeBytes(bytes)
                } catch (t: Throwable) {
                    runCatching { f.delete() }
                    throw t
                }
                f
            }
            PdfPageSource.open(file, deleteOnRelease = true)
        }
    }
    PdfPreviewScaffold(
        name = name,
        load = load,
        loadingText = "正在生成预览…",
        onShareWeChat = onShareWeChat,
        onShareQQ = onShareQQ,
        onShare = onShare,
        onOpenExternal = onOpenExternal,
        onClose = onClose,
        remotePath = path,
        deliverableKind = DeliverableKind.fromPath(path),
    )
}

@Composable
fun VideoPreviewOverlay(
    preview: VideoPreview,
    onSaveGallery: () -> Unit,
    onOpenExternal: () -> Unit,
    onShareWeChat: (() -> Unit)? = null,
    onShareQQ: (() -> Unit)? = null,
    onShare: () -> Unit = {},
    onClose: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var videoViewRef by remember(preview.file.absolutePath) { mutableStateOf<VideoView?>(null) }
    var mediaPlayerRef by remember(preview.file.absolutePath) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(preview.file.absolutePath) { mutableStateOf(true) }
    var muted by remember(preview.file.absolutePath) { mutableStateOf(false) }
    var positionMs by remember(preview.file.absolutePath) { mutableIntStateOf(0) }
    var durationMs by remember(preview.file.absolutePath) { mutableIntStateOf(0) }
    var seeking by remember(preview.file.absolutePath) { mutableStateOf(false) }
    var errorMsg by remember(preview.file.absolutePath) { mutableStateOf<String?>(null) }
    var frozenAnnot by remember(preview.file.absolutePath) { mutableStateOf<Pair<Long, Bitmap>?>(null) }
    var extractingFrame by remember(preview.file.absolutePath) { mutableStateOf(false) }
    val annotHost = LocalDeliverableAnnotHost.current
    val scope = rememberCoroutineScope()

    fun freezeAndAnnotate() {
        if (extractingFrame) return
        val vv = videoViewRef
        if (vv != null && vv.isPlaying) {
            runCatching { vv.pause() }
            playing = false
        }
        val captureMs = (vv?.currentPosition ?: positionMs).coerceAtLeast(0).toLong()
        positionMs = captureMs.toInt()
        extractingFrame = true
        haptics?.tick()
        scope.launch {
            val bmp = extractVideoFrameBitmap(preview.file, captureMs)
            extractingFrame = false
            if (bmp != null) {
                frozenAnnot = captureMs to bmp
            } else {
                annotHost.onToast("提取视频帧失败，请稍后重试")
            }
        }
    }

    LaunchedEffect(playing, seeking) {
        while (playing && !seeking) {
            val vv = videoViewRef
            if (vv != null && vv.isPlaying) {
                positionMs = vv.currentPosition.coerceAtLeast(0)
                if (durationMs <= 0 && vv.duration > 0) durationMs = vv.duration
            }
            delay(200)
        }
    }

    DisposableEffect(lifecycleOwner, preview.file.absolutePath) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                val vv = videoViewRef
                if (vv != null && vv.isPlaying) {
                    runCatching { vv.pause() }
                    playing = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { videoViewRef?.stopPlayback() }
            mediaPlayerRef = null
            videoViewRef = null
        }
    }

    fun fmtMs(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val m = totalSec / 60
        val s = totalSec % 60
        return "%d:%02d".format(m, s)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xF506080C))
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { haptics?.tick(); onClose() }) {
                Icon(Icons.close, "关闭", tint = Color.White)
            }
            Text(
                preview.name,
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        PreviewShareBar(
            onShareWeChat = onShareWeChat?.let { f -> { haptics?.click(); f() } },
            onShareQQ = onShareQQ?.let { f -> { haptics?.click(); f() } },
            onShare = { haptics?.tick(); onShare() },
            onOpenExternal = { haptics?.tick(); onOpenExternal() },
            leading = {
                PreviewPill(
                    if (extractingFrame) "抽帧中…" else "🖊️ 定格批注",
                    Color(0xFFE53935),
                    ::freezeAndAnnotate,
                )
                PreviewPill("存相册", p.accent.copy(alpha = 0.16f), { haptics?.confirm(); onSaveGallery() }, p.accent)
            },
        )

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(preview.file.absolutePath) {
                    awaitEachGesture {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val c = ev.changes.firstOrNull() ?: return@awaitEachGesture
                        if (c.type == PointerType.Stylus && c.pressed && ev.type == PointerEventType.Press) {
                            c.consume()
                            freezeAndAnnotate()
                        }
                    }
                }
                .clickable {
                    val vv = videoViewRef ?: return@clickable
                    haptics?.tick()
                    if (vv.isPlaying) {
                        vv.pause()
                        playing = false
                    } else {
                        vv.start()
                        playing = true
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (errorMsg != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(errorMsg.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFF8A80))
                    Text(
                        "使用外部播放器打开",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(p.accent.copy(alpha = 0.18f))
                            .clickable { onOpenExternal() }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            } else {
                key(preview.file.absolutePath) {
                    AndroidView(
                        factory = { ctx ->
                            VideoView(ctx).apply {
                                setVideoURI(Uri.fromFile(preview.file))
                                setOnPreparedListener { mp ->
                                    mediaPlayerRef = mp
                                    mp.isLooping = true
                                    val vol = if (muted) 0f else 1f
                                    mp.setVolume(vol, vol)
                                    durationMs = mp.duration.coerceAtLeast(1)
                                    start()
                                    playing = true
                                }
                                setOnErrorListener { _, _, _ ->
                                    errorMsg = "内置播放器暂不支持此视频编码"
                                    playing = false
                                    true
                                }
                                videoViewRef = this
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (!playing && durationMs > 0) {
                    Text(
                        "已暂停 · 轻点画面继续播放",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xB3000000))
                            .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .background(Color(0xCC0D1119))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val safeDuration = durationMs.coerceAtLeast(1)
            Slider(
                value = positionMs.coerceIn(0, safeDuration).toFloat(),
                onValueChange = {
                    seeking = true
                    positionMs = it.toInt()
                },
                onValueChangeFinished = {
                    videoViewRef?.seekTo(positionMs)
                    seeking = false
                },
                valueRange = 0f..safeDuration.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = p.accent,
                    activeTrackColor = p.accent,
                    inactiveTrackColor = Color.White.copy(alpha = 0.22f),
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (playing) "暂停" else "播放",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(p.accent.copy(alpha = 0.25f))
                            .clickable {
                                val vv = videoViewRef ?: return@clickable
                                haptics?.click()
                                if (vv.isPlaying) {
                                    vv.pause()
                                    playing = false
                                } else {
                                    vv.start()
                                    playing = true
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    Text(
                        if (muted) "已静音" else "声音开",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (muted) Color.White.copy(alpha = 0.6f) else p.mint,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.10f))
                            .clickable {
                                haptics?.tick()
                                muted = !muted
                                val v = if (muted) 0f else 1f
                                runCatching { mediaPlayerRef?.setVolume(v, v) }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
                Text(
                    "${fmtMs(positionMs)} / ${fmtMs(durationMs)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.75f),
                )
            }
        }
    }

    frozenAnnot?.let { (captureMs, bmp) ->
        DeliverableAnnotateOverlay(
            bitmap = bmp,
            target = DeliverableAnnotTarget(
                kind = DeliverableKind.VideoFrame,
                displayName = preview.name,
                remotePath = preview.remotePath ?: preview.name,
                videoPositionMs = captureMs,
            ),
            onClose = { frozenAnnot = null },
            onCloseAllToChat = {
                frozenAnnot = null
                onClose()
            },
        )
    }
}

@Composable
fun AudioPreviewOverlay(
    preview: AudioPreview,
    onOpenExternal: () -> Unit,
    onShareWeChat: (() -> Unit)? = null,
    onShareQQ: (() -> Unit)? = null,
    onShare: () -> Unit = {},
    onClose: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val path = preview.file.absolutePath

    var mediaPlayerRef by remember(path) { mutableStateOf<MediaPlayer?>(null) }
    var prepared by remember(path) { mutableStateOf(false) }
    var playing by remember(path) { mutableStateOf(false) }
    var muted by remember(path) { mutableStateOf(false) }
    var speedIdx by remember(path) { mutableIntStateOf(1) } // 1.0x
    val speeds = remember { listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f) }
    var positionMs by remember(path) { mutableIntStateOf(0) }
    var durationMs by remember(path) { mutableIntStateOf(0) }
    var seeking by remember(path) { mutableStateOf(false) }
    var errorMsg by remember(path) { mutableStateOf<String?>(null) }

    val extLabel = remember(preview.name) {
        preview.name.substringAfterLast('.', "").uppercase().ifBlank { "AUDIO" }
    }
    val sizeLabel = remember(path) {
        formatFileSize(runCatching { preview.file.length() }.getOrNull())
    }

    fun applySpeed(mp: MediaPlayer, speed: Float, shouldKeepPlaying: Boolean) {
        runCatching {
            mp.playbackParams = mp.playbackParams.setSpeed(speed)
            if (!shouldKeepPlaying && mp.isPlaying) {
                mp.pause()
            }
        }
    }

    DisposableEffect(lifecycleOwner, path) {
        val mp = MediaPlayer()
        mediaPlayerRef = mp
        prepared = false
        playing = false
        positionMs = 0
        durationMs = 0
        errorMsg = null

        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                runCatching {
                    if (mp.isPlaying) {
                        mp.pause()
                        playing = false
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        runCatching {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            mp.setDataSource(context, Uri.fromFile(preview.file))
            mp.setOnPreparedListener { player ->
                prepared = true
                durationMs = player.duration.coerceAtLeast(1)
                val vol = if (muted) 0f else 1f
                player.setVolume(vol, vol)
                applySpeed(player, speeds[speedIdx], shouldKeepPlaying = true)
                player.start()
                playing = true
            }
            mp.setOnCompletionListener {
                playing = false
                if (durationMs > 0) positionMs = durationMs
            }
            mp.setOnErrorListener { _, _, _ ->
                errorMsg = "内置播放器暂不支持此音频编码"
                prepared = false
                playing = false
                true
            }
            mp.prepareAsync()
        }.onFailure { err ->
            errorMsg = com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(err, "音频加载失败")
            prepared = false
            playing = false
        }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
            if (mediaPlayerRef === mp) mediaPlayerRef = null
        }
    }

    LaunchedEffect(playing, seeking, prepared) {
        while (prepared && playing && !seeking) {
            val mp = mediaPlayerRef
            if (mp != null) {
                runCatching {
                    if (mp.isPlaying) {
                        positionMs = mp.currentPosition.coerceAtLeast(0)
                        if (durationMs <= 0 && mp.duration > 0) durationMs = mp.duration
                    }
                }
            }
            delay(200)
        }
    }

    fun fmtAudioMs(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    fun seekBy(deltaMs: Int) {
        val mp = mediaPlayerRef ?: return
        if (!prepared || durationMs <= 0) return
        val next = (positionMs + deltaMs).coerceIn(0, durationMs)
        runCatching { mp.seekTo(next) }
        positionMs = next
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xF506080C))
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { haptics?.tick(); onClose() }) {
                Icon(Icons.close, "关闭", tint = Color.White)
            }
            Text(
                preview.name,
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        PreviewShareBar(
            onShareWeChat = onShareWeChat?.let { f -> { haptics?.click(); f() } },
            onShareQQ = onShareQQ?.let { f -> { haptics?.click(); f() } },
            onShare = { haptics?.tick(); onShare() },
            onOpenExternal = { haptics?.tick(); onOpenExternal() },
        )

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (errorMsg != null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(errorMsg.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFF8A80))
                    Text(
                        "使用外部播放器打开",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(p.accent.copy(alpha = 0.18f))
                            .clickable { onOpenExternal() }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF101520))
                        .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(22.dp))
                        .padding(horizontal = 20.dp, vertical = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        Modifier
                            .size(84.dp)
                            .clip(CircleShape)
                            .background(p.accent.copy(alpha = if (playing) 0.24f else 0.14f))
                            .border(1.5.dp, p.accent.copy(alpha = 0.65f), CircleShape)
                            .clickable(enabled = prepared) {
                                val mp = mediaPlayerRef ?: return@clickable
                                haptics?.click()
                                runCatching {
                                    if (mp.isPlaying) {
                                        mp.pause()
                                        playing = false
                                    } else {
                                        if (durationMs > 0 && positionMs >= durationMs - 200) {
                                            mp.seekTo(0)
                                            positionMs = 0
                                        }
                                        applySpeed(mp, speeds[speedIdx], shouldKeepPlaying = true)
                                        mp.start()
                                        playing = true
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!prepared) {
                            CircularProgressIndicator(Modifier.size(28.dp), color = p.accent, strokeWidth = 2.5.dp)
                        } else {
                            Icon(
                                if (playing) Icons.pause else Icons.play,
                                contentDescription = if (playing) "暂停" else "播放",
                                tint = Color.White,
                                modifier = Modifier.size(38.dp),
                            )
                        }
                    }

                    Text(
                        preview.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Text(
                        buildString {
                            append(extLabel)
                            if (sizeLabel.isNotEmpty()) {
                                append(" · ")
                                append(sizeLabel)
                            }
                            append(" · ")
                            append(
                                when {
                                    !prepared -> "正在加载…"
                                    playing -> "播放中"
                                    durationMs > 0 && positionMs >= durationMs - 200 -> "已播完"
                                    else -> "已暂停"
                                },
                            )
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.65f),
                    )
                }
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .background(Color(0xCC0D1119))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val safeDuration = durationMs.coerceAtLeast(1)
            Slider(
                value = positionMs.coerceIn(0, safeDuration).toFloat(),
                onValueChange = {
                    if (prepared) {
                        seeking = true
                        positionMs = it.toInt()
                    }
                },
                onValueChangeFinished = {
                    if (prepared) {
                        runCatching { mediaPlayerRef?.seekTo(positionMs) }
                    }
                    seeking = false
                },
                enabled = prepared && errorMsg == null,
                valueRange = 0f..safeDuration.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = p.accent,
                    activeTrackColor = p.accent,
                    inactiveTrackColor = Color.White.copy(alpha = 0.22f),
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "-10s",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.10f))
                            .clickable(enabled = prepared) { haptics?.tick(); seekBy(-10_000) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    Text(
                        if (playing) "暂停" else "播放",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(p.accent.copy(alpha = 0.25f))
                            .clickable(enabled = prepared) {
                                val mp = mediaPlayerRef ?: return@clickable
                                haptics?.click()
                                runCatching {
                                    if (mp.isPlaying) {
                                        mp.pause()
                                        playing = false
                                    } else {
                                        if (durationMs > 0 && positionMs >= durationMs - 200) {
                                            mp.seekTo(0)
                                            positionMs = 0
                                        }
                                        applySpeed(mp, speeds[speedIdx], shouldKeepPlaying = true)
                                        mp.start()
                                        playing = true
                                    }
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    Text(
                        "+10s",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.10f))
                            .clickable(enabled = prepared) { haptics?.tick(); seekBy(10_000) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    val speedText = if (speeds[speedIdx] == 1.0f) "1.0x" else "${speeds[speedIdx]}x"
                    Text(
                        speedText,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (speeds[speedIdx] == 1.0f) Color.White.copy(alpha = 0.8f) else p.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.10f))
                            .clickable(enabled = prepared) {
                                haptics?.tick()
                                speedIdx = (speedIdx + 1) % speeds.size
                                val mp = mediaPlayerRef ?: return@clickable
                                applySpeed(mp, speeds[speedIdx], shouldKeepPlaying = playing)
                            }
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                    )
                    Text(
                        if (muted) "静音" else "声音",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (muted) Color.White.copy(alpha = 0.6f) else p.mint,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.10f))
                            .clickable(enabled = prepared) {
                                haptics?.tick()
                                muted = !muted
                                val v = if (muted) 0f else 1f
                                runCatching { mediaPlayerRef?.setVolume(v, v) }
                            }
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                    )
                }
                Text(
                    "${fmtAudioMs(positionMs)} / ${fmtAudioMs(durationMs)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.75f),
                )
            }
        }
    }
}

@Composable
fun LocalPdfPreviewOverlay(
    preview: PdfPreview,
    onShareWeChat: () -> Unit,
    onShareQQ: () -> Unit,
    onShare: () -> Unit,
    onOpenExternal: () -> Unit,
    onClose: () -> Unit,
) {
    val haptics = LocalHaptics.current
    val file = preview.file
    // The PDF is the user's own (cached) file: it is only read, never deleted.
    val load = rememberPdfLoad(file.absolutePath, "PDF 渲染失败") {
        withContext(NonCancellable) { PdfPageSource.open(file, deleteOnRelease = false) }
    }
    PdfPreviewScaffold(
        name = preview.name,
        load = load,
        loadingText = "正在渲染 PDF…",
        onShareWeChat = { haptics?.click(); onShareWeChat() },
        onShareQQ = { haptics?.click(); onShareQQ() },
        onShare = { haptics?.tick(); onShare() },
        onOpenExternal = { haptics?.tick(); onOpenExternal() },
        onClose = { haptics?.tick(); onClose() },
        remotePath = preview.remotePath ?: preview.name,
        deliverableKind = DeliverableKind.Pdf,
    )
}

@Composable
fun FileActionOverlay(
    preview: FileActionPreview,
    onShareWeChat: () -> Unit,
    onShareQQ: () -> Unit,
    onShare: () -> Unit,
    onOpenExternal: () -> Unit,
    onOpenReader: (() -> Unit)? = null,
    onClose: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val extLabel = remember(preview.name) {
        preview.name.substringAfterLast('.', "").uppercase().ifBlank { "FILE" }
    }
    val sizeLabel = remember(preview.file.absolutePath) {
        formatFileSize(runCatching { preview.file.length() }.getOrNull())
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xD806080C))
            .clickable { onClose() }
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF101520))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(22.dp))
                .clickable(enabled = false) {}
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "$extLabel 文件已就绪",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.accent,
                )
                IconButton(onClick = { haptics?.tick(); onClose() }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.close, "关闭", tint = Color.White.copy(alpha = 0.75f))
                }
            }

            Box(
                Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(p.accent.copy(alpha = 0.16f))
                    .border(1.dp, p.accent.copy(alpha = 0.45f), RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.file, null, tint = p.accent, modifier = Modifier.size(32.dp))
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    preview.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (sizeLabel.isNotEmpty()) {
                    Text(
                        sizeLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.6f),
                    )
                }
            }

            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (onOpenReader != null) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.accent.copy(alpha = 0.22f))
                            .border(1.dp, p.accent.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                            .clickable {
                                haptics?.click()
                                onOpenReader()
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("内置阅读", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF07C160))
                            .clickable {
                                haptics?.click()
                                onShareWeChat()
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("微信转发", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    }
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF12B7F5))
                            .clickable {
                                haptics?.click()
                                onShareQQ()
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("QQ 转发", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    }
                }

                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.12f))
                        .clickable {
                            haptics?.tick()
                            onShare()
                        }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("分享到其他应用", style = MaterialTheme.typography.labelLarge, color = Color.White)
                }

                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                        .clickable {
                            haptics?.tick()
                            onOpenExternal()
                        }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("用其他应用打开（WPS 等）", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.9f))
                }
            }
        }
    }
}
