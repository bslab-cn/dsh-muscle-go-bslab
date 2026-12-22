package com.bslab.dshmuscle.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.pdf.PdfRenderer
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.webkit.WebView
import android.widget.ImageView
import android.widget.VideoView
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bslab.dshmuscle.VideoPreview
import kotlinx.coroutines.delay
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import com.bslab.dshmuscle.data.formatFileSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun DownloadProgressBanner(
    download: FileDownload,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(p.cardHigh)
            .border(1.dp, p.accent.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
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
                val stats = download.statusText ?: buildString {
                    if (download.lanDirect) append("⚡ 局域网直连 · ")
                    if (download.reusedBytes > 0L) {
                        append("已续传 ")
                        append(formatFileSize(download.reusedBytes))
                        append(" · ")
                    }
                    append(formatFileSize(download.received))
                    if (download.total != null && download.total > 0) {
                        val pct = ((download.received * 100L) / download.total).coerceIn(0, 100)
                        append(" / ")
                        append(formatFileSize(download.total))
                        append(" · ")
                        append(pct)
                        append('%')
                    }
                    if (download.bytesPerSec > 0L) {
                        append(" · ")
                        append(formatFileSize(download.bytesPerSec))
                        append("/s")
                    }
                }
                Text(
                    stats,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (download.lanDirect || download.statusText != null) p.mint else p.accent,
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
                color = p.accent,
                trackColor = p.stroke,
                modifier = Modifier.fillMaxWidth().height(3.dp),
            )
        } else {
            LinearProgressIndicator(
                color = p.accent,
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
            if (!isSvg) {
                Text(
                    "存相册",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.16f))
                        .clickable(onClick = onSaveGallery)
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                )
            }
            Text(
                "分享",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.14f))
                    .clickable(onClick = onShare)
                    .padding(horizontal = 9.dp, vertical = 6.dp),
            )
            Text(
                "打开",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.14f))
                    .clickable(onClick = onOpenExternal)
                    .padding(horizontal = 9.dp, vertical = 6.dp),
            )
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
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
}

private val OfficeExtensions = setOf("docx", "doc", "xlsx", "xls", "pptx", "ppt")

fun isOfficeDocumentPath(path: String): Boolean =
    path.substringAfterLast('.', "").lowercase() in OfficeExtensions

/**
 * Renders Office documents (.docx/.doc/.xlsx/.xls/.pptx/.ppt) by requesting a PDF from the host
 * (`officeToPdf/render`) and drawing each page with Android's native [PdfRenderer].
 */
@Composable
fun OfficePdfPreviewOverlay(
    name: String,
    path: String,
    onRenderOfficePdf: (suspend (String) -> ByteArray?)? = null,
    onOpenExternal: (() -> Unit)? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var loading by remember(path) { mutableStateOf(true) }
    var error by remember(path) { mutableStateOf<String?>(null) }
    var pages by remember(path) { mutableStateOf<List<Bitmap>>(emptyList()) }
    var tempFile by remember(path) { mutableStateOf<File?>(null) }
    var rendererHolder by remember(path) { mutableStateOf<Pair<ParcelFileDescriptor, PdfRenderer>?>(null) }

    LaunchedEffect(path, onRenderOfficePdf) {
        loading = true
        error = null
        pages = emptyList()
        if (onRenderOfficePdf == null) {
            error = "未连接文档预览服务"
            loading = false
            return@LaunchedEffect
        }
        val bytes = runCatching { onRenderOfficePdf(path) }.getOrNull()
        if (bytes == null || bytes.isEmpty()) {
            error = "无法生成 PDF 预览"
            loading = false
            return@LaunchedEffect
        }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val file = File.createTempFile("dsh_office_", ".pdf", context.cacheDir)
                file.writeBytes(bytes)
                val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(pfd)
                val rendered = mutableListOf<Bitmap>()
                for (i in 0 until renderer.pageCount) {
                    val page = renderer.openPage(i)
                    try {
                        val scale = 2
                        val bmp = Bitmap.createBitmap(
                            (page.width * scale).coerceAtLeast(1),
                            (page.height * scale).coerceAtLeast(1),
                            Bitmap.Config.ARGB_8888,
                        )
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        rendered += bmp
                    } finally {
                        page.close()
                    }
                }
                Triple(file, pfd to renderer, rendered)
            }
        }
        result.onSuccess { (file, pair, bitmaps) ->
            tempFile = file
            rendererHolder = pair
            pages = bitmaps
        }.onFailure {
            error = com.bslab.dshmuscle.data.TextLocalization.localizeThrowable(it, "PDF 渲染失败")
        }
        loading = false
    }

    DisposableEffect(path) {
        onDispose {
            runCatching { rendererHolder?.second?.close() }
            runCatching { rendererHolder?.first?.close() }
            runCatching { tempFile?.delete() }
            pages.forEach { if (!it.isRecycled) it.recycle() }
            rendererHolder = null
            tempFile = null
        }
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
            IconButton(onClick = onClose, modifier = Modifier.size(38.dp)) {
                Icon(Icons.close, "关闭", tint = Color.White)
            }
            Text(
                name,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (pages.isNotEmpty()) {
                Text("${pages.size} 页", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.7f))
            }
            if (onOpenExternal != null) {
                Text(
                    "打开",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.14f))
                        .clickable(onClick = onOpenExternal)
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                loading -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                    Text("正在生成预览…", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.75f))
                }
                error != null -> Text(error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFF8A80))
                pages.isEmpty() -> Text("文档为空", style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f))
                else -> LazyColumn(
                    Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(pages) { index, bmp ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "第 ${index + 1} 页",
                                contentScale = ContentScale.FillWidth,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color.White),
                            )
                            Text("第 ${index + 1} / ${pages.size} 页", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.55f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun VideoPreviewOverlay(
    preview: VideoPreview,
    onSaveGallery: () -> Unit,
    onOpenExternal: () -> Unit,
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
            Text(
                "存相册",
                style = MaterialTheme.typography.labelMedium,
                color = p.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.accent.copy(alpha = 0.16f))
                    .clickable { haptics?.confirm(); onSaveGallery() }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "分享",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable { haptics?.tick(); onShare() }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "外部打开",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.8f),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.10f))
                    .clickable { haptics?.tick(); onOpenExternal() }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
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
}
