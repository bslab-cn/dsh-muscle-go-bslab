package com.bslab.dshmuscle.ui

import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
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

/** One line at the bottom while a file travels from the computer to the phone. */
@Composable
fun DownloadProgressBanner(
    download: FileDownload,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val relay = download.route == DownloadRoute.Relay
    val total = download.total
    Column(
        modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .floating(RoundedCornerShape(20.dp))
            .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(fileIcon(download.name), null, tint = p.accent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(download.name, style = MaterialTheme.typography.titleSmall, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    download.statusText ?: DownloadRouteFormatter.formatStatsLine(
                        route = download.route,
                        fallbackReason = download.fallbackReason,
                        lanDirect = download.lanDirect,
                        reusedBytes = download.reusedBytes,
                        received = download.received,
                        total = download.total,
                        bytesPerSec = download.bytesPerSec,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (relay) p.amber else p.text2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onCancel != null) TextAction("取消", onCancel, color = p.text2)
        }
        val bar = Modifier.fillMaxWidth().padding(end = 8.dp).height(4.dp).clip(CircleShape)
        if (download.statusText == null && total != null && total > 0) {
            val done = (download.received.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            Box(bar.background(p.cardHigh)) { Box(Modifier.fillMaxWidth(done).height(4.dp).background(p.accent)) }
        } else {
            LinearProgressIndicator(color = p.accent, trackColor = p.cardHigh, modifier = bar)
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
    val path = preview.file.absolutePath
    val isSvg = path.lowercase().endsWith(".svg")
    var decodedDrawable by remember(path) { mutableStateOf<android.graphics.drawable.Drawable?>(null) }
    var decodedBitmap by remember(path) { mutableStateOf<Bitmap?>(null) }
    var svgHtml by remember(path) { mutableStateOf<String?>(null) }
    var loading by remember(path) { mutableStateOf(true) }
    var decodeError by remember(path) { mutableStateOf<String?>(null) }
    val zoom = remember(path) { ZoomState() }
    var annotBitmap by remember(path) { mutableStateOf<Bitmap?>(null) }
    val annotHost = LocalDeliverableAnnotHost.current
    val haptics = LocalHaptics.current
    val sizeLabel = remember(path) { formatFileSize(runCatching { preview.file.length() }.getOrNull()) }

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
            annotHost.onToast("图片还没加载完，请稍后再试")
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
                        throw IllegalStateException("这张 SVG 图太大，请用其他应用打开")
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
                              background-color: transparent;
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
                        ?: throw IllegalStateException("这张图片打不开，文件可能不完整")
                    decodedBitmap = bmp
                }
            }.onFailure { err ->
                decodeError = com.bslab.dshmuscle.data.TextLocalization.localizeLocalFailure(err, "这张图片打不开，文件可能不完整")
            }
        }
        loading = false
    }

    LaunchedEffect(decodedDrawable, decodedBitmap) {
        zoom.picture = IntSize(
            decodedDrawable?.intrinsicWidth ?: decodedBitmap?.width ?: 0,
            decodedDrawable?.intrinsicHeight ?: decodedBitmap?.height ?: 0,
        )
    }

    ViewerFrame(
        title = preview.name,
        subtitle = sizeLabel,
        onClose = onClose,
        actions = buildList {
            if (!isSvg) {
                add(ViewerAction(Icons.pen, "圈批", onClick = ::openImageAnnotator))
                add(ViewerAction(Icons.saveImage, "存相册", onClick = onSaveGallery))
            }
            addAll(shareActions(onShareWeChat, onShareQQ, onShare, onOpenExternal))
        },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clipToBounds()
                .let { mod ->
                    if (isSvg) mod else mod.pointerInput(path, decodedBitmap, decodedDrawable) {
                        awaitEachGesture {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val c = ev.changes.firstOrNull() ?: return@awaitEachGesture
                            if (c.type == PointerType.Stylus && c.pressed && ev.type == PointerEventType.Press) {
                                c.consume()
                                openImageAnnotator()
                            }
                        }
                    }
                }
                .zoomGestures(zoom),
            contentAlignment = Alignment.Center,
        ) {
            when {
                loading -> StageMessage("正在打开", busy = true)
                decodeError != null -> StageMessage(decodeError.orEmpty(), failed = true, action = "用其他应用打开", onAction = onOpenExternal)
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
                    modifier = Modifier.fillMaxSize(),
                )
                else -> AndroidView(
                    factory = { ctx -> ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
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
                    modifier = Modifier.fillMaxSize().zoomed(zoom),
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
    val load = rememberPdfLoad(path, "预览打不开，可以用其他应用打开原文件") {
        val render = renderOffice ?: throw PdfPreviewMessage("还没连上电脑，暂时看不了预览")
        val bytes = try {
            render(path)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        if (bytes == null || bytes.isEmpty()) throw PdfPreviewMessage("电脑没能生成预览，可以用其他应用打开原文件")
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
    val haptics = LocalHaptics.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val path = preview.file.absolutePath
    var videoViewRef by remember(path) { mutableStateOf<VideoView?>(null) }
    var mediaPlayerRef by remember(path) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(path) { mutableStateOf(true) }
    var muted by remember(path) { mutableStateOf(false) }
    var positionMs by remember(path) { mutableIntStateOf(0) }
    var durationMs by remember(path) { mutableIntStateOf(0) }
    var seeking by remember(path) { mutableStateOf(false) }
    var errorMsg by remember(path) { mutableStateOf<String?>(null) }
    var frozenAnnot by remember(path) { mutableStateOf<Pair<Long, Bitmap>?>(null) }
    var extractingFrame by remember(path) { mutableStateOf(false) }
    val annotHost = LocalDeliverableAnnotHost.current
    val scope = rememberCoroutineScope()
    val sizeLabel = remember(path) { formatFileSize(runCatching { preview.file.length() }.getOrNull()) }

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
                annotHost.onToast("这一帧没取到，请换个位置再试")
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

    fun togglePlay() {
        val vv = videoViewRef ?: return
        if (vv.isPlaying) {
            vv.pause()
            playing = false
        } else {
            vv.start()
            playing = true
        }
    }

    ViewerFrame(
        title = preview.name,
        subtitle = sizeLabel,
        onClose = onClose,
        actions = buildList {
            add(ViewerAction(Icons.pen, if (extractingFrame) "取图中" else "定格圈批", enabled = !extractingFrame && errorMsg == null, onClick = ::freezeAndAnnotate))
            add(ViewerAction(Icons.saveImage, "存相册", onClick = onSaveGallery))
            addAll(shareActions(onShareWeChat, onShareQQ, onShare, onOpenExternal))
        },
        controls = {
            if (errorMsg == null) {
                val p = LocalPalette.current
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(if (playing) Icons.pause else Icons.play, if (playing) "暂停" else "播放", ::togglePlay, size = 46.dp, iconSize = 24.dp)
                    MediaScrubber(
                        positionMs = positionMs,
                        durationMs = durationMs,
                        enabled = durationMs > 0,
                        onSeeking = { seeking = true; positionMs = it },
                        onSeek = { videoViewRef?.seekTo(positionMs); seeking = false },
                        modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                    )
                    IconBtn(
                        if (muted) Icons.volumeOff else Icons.volumeUp,
                        if (muted) "打开声音" else "静音",
                        {
                            muted = !muted
                            val v = if (muted) 0f else 1f
                            runCatching { mediaPlayerRef?.setVolume(v, v) }
                        },
                        tint = if (muted) p.muted else p.text,
                        size = 46.dp,
                    )
                }
            }
        },
    ) {
        val p = LocalPalette.current
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(path) {
                    awaitEachGesture {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val c = ev.changes.firstOrNull() ?: return@awaitEachGesture
                        if (c.type == PointerType.Stylus && c.pressed && ev.type == PointerEventType.Press) {
                            c.consume()
                            freezeAndAnnotate()
                        }
                    }
                }
                .clickable(remember { MutableInteractionSource() }, null) { haptics?.tick(); togglePlay() },
            contentAlignment = Alignment.Center,
        ) {
            if (errorMsg != null) {
                StageMessage(errorMsg.orEmpty(), failed = true, action = "用其他播放器打开", onAction = onOpenExternal)
            } else {
                key(path) {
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
                                    errorMsg = "这个视频的格式暂时放不了"
                                    playing = false
                                    true
                                }
                                videoViewRef = this
                            }
                        },
                        // The view shrinks itself to the picture; centre it instead of pinning it to a corner.
                        modifier = Modifier.wrapContentSize(Alignment.Center),
                    )
                }
                if (!playing && durationMs > 0) {
                    Box(Modifier.size(72.dp).clip(CircleShape).background(p.ink.copy(alpha = 0.62f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.play, null, tint = p.text, modifier = Modifier.padding(start = 3.dp).size(32.dp))
                    }
                }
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
    val sizeLabel = remember(path) { formatFileSize(runCatching { preview.file.length() }.getOrNull()) }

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
                errorMsg = "这段录音的格式暂时放不了"
                prepared = false
                playing = false
                true
            }
            mp.prepareAsync()
        }.onFailure { err ->
            errorMsg = com.bslab.dshmuscle.data.TextLocalization.localizeLocalFailure(err, "这段录音打不开，文件可能不完整")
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

    fun seekBy(deltaMs: Int) {
        val mp = mediaPlayerRef ?: return
        if (!prepared || durationMs <= 0) return
        val next = (positionMs + deltaMs).coerceIn(0, durationMs)
        runCatching { mp.seekTo(next) }
        positionMs = next
    }

    fun togglePlay() {
        val mp = mediaPlayerRef ?: return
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

    ViewerFrame(
        title = preview.name,
        subtitle = sizeLabel,
        onClose = onClose,
        actions = shareActions(onShareWeChat, onShareQQ, onShare, onOpenExternal),
        controls = {
            if (errorMsg == null) {
                val p = LocalPalette.current
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    MediaScrubber(
                        positionMs = positionMs,
                        durationMs = durationMs,
                        enabled = prepared,
                        onSeeking = { seeking = true; positionMs = it },
                        onSeek = { runCatching { mediaPlayerRef?.seekTo(positionMs) }; seeking = false },
                        modifier = Modifier.widthIn(max = 560.dp).padding(horizontal = 24.dp),
                    )
                    Row(Modifier.padding(top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val speed = speeds[speedIdx]
                        Box(
                            Modifier.size(52.dp).clip(CircleShape).clickable(enabled = prepared) {
                                haptics?.tick()
                                speedIdx = (speedIdx + 1) % speeds.size
                                mediaPlayerRef?.let { applySpeed(it, speeds[speedIdx], shouldKeepPlaying = playing) }
                            }.semanticsLabel("播放速度 $speed 倍，点按切换"),
                            contentAlignment = Alignment.Center,
                        ) { Text(if (speed == 1f) "1x" else "${speed}x", style = MaterialTheme.typography.labelLarge, color = if (speed == 1f) p.text2 else p.accent) }
                        IconBtn(Icons.rewind, "后退 10 秒", { seekBy(-10_000) }, size = 52.dp, iconSize = 24.dp, enabled = prepared)
                        Box(
                            Modifier.size(68.dp).clip(CircleShape).background(p.accent).clickable(enabled = prepared, onClick = ::togglePlay).semanticsLabel(if (playing) "暂停" else "播放"),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (!prepared) CircularProgressIndicator(Modifier.size(24.dp), color = p.onAccent, strokeWidth = 2.5.dp)
                            else Icon(if (playing) Icons.pause else Icons.play, null, tint = p.onAccent, modifier = Modifier.size(30.dp))
                        }
                        IconBtn(Icons.forward, "前进 10 秒", { seekBy(10_000) }, size = 52.dp, iconSize = 24.dp, enabled = prepared)
                        IconBtn(
                            if (muted) Icons.volumeOff else Icons.volumeUp,
                            if (muted) "打开声音" else "静音",
                            {
                                muted = !muted
                                val v = if (muted) 0f else 1f
                                runCatching { mediaPlayerRef?.setVolume(v, v) }
                            },
                            tint = if (muted) p.muted else p.text2,
                            size = 52.dp,
                            enabled = prepared,
                        )
                    }
                }
            }
        },
    ) {
        val p = LocalPalette.current
        if (errorMsg != null) {
            StageMessage(errorMsg.orEmpty(), failed = true, action = "用其他播放器打开", onAction = onOpenExternal)
        } else {
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val width = minOf(maxWidth * 0.72f, maxHeight * 1.5f, 320.dp)
                if (playing) WaterRipple(color = p.accent, width = width)
                Box(Modifier.size(width * 0.30f).clip(CircleShape).background(p.card), contentAlignment = Alignment.Center) {
                    Icon(Icons.music, null, tint = p.accent, modifier = Modifier.size(width * 0.13f))
                }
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
    val load = rememberPdfLoad(file.absolutePath, "这份 PDF 打不开，文件可能不完整") {
        withContext(NonCancellable) { PdfPageSource.open(file, deleteOnRelease = false) }
    }
    PdfPreviewScaffold(
        name = preview.name,
        load = load,
        loadingText = "正在打开",
        onShareWeChat = { haptics?.click(); onShareWeChat() },
        onShareQQ = { haptics?.click(); onShareQQ() },
        onShare = { haptics?.tick(); onShare() },
        onOpenExternal = { haptics?.tick(); onOpenExternal() },
        onClose = { haptics?.tick(); onClose() },
        remotePath = preview.remotePath ?: preview.name,
        deliverableKind = DeliverableKind.Pdf,
    )
}

/** A finished file without a built-in viewer: where should it go? */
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
    val meta = remember(preview.file.absolutePath) {
        listOf(
            preview.name.substringAfterLast('.', "").uppercase(),
            formatFileSize(runCatching { preview.file.length() }.getOrNull()),
        ).filter { it.isNotBlank() }.joinToString(" · ")
    }
    Sheet(onClose) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(Radius.medium).background(p.tint), contentAlignment = Alignment.Center) {
                    Icon(fileIcon(preview.name), null, tint = p.accent, modifier = Modifier.size(26.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(preview.name, style = MaterialTheme.typography.titleMedium, color = p.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = p.muted)
                }
            }
            if (onOpenReader != null) {
                SoftButton("直接看", onOpenReader, Modifier.fillMaxWidth(), tone = Tone.Primary, icon = Icons.book)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionTile(Icons.chat, "发到微信", Modifier.weight(1f), onClick = onShareWeChat)
                ActionTile(Icons.chat, "发到 QQ", Modifier.weight(1f), onClick = onShareQQ)
                ActionTile(Icons.share, "分享", Modifier.weight(1f), onClick = onShare)
                ActionTile(Icons.external, "其他应用", Modifier.weight(1f), onClick = onOpenExternal)
            }
        }
    }
}
