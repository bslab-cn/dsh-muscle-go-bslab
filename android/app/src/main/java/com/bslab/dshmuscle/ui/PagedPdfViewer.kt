package com.bslab.dshmuscle.ui

import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.widthIn
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import com.bslab.dshmuscle.data.DeliverableAnnotTarget
import com.bslab.dshmuscle.data.DeliverableKind
import com.bslab.dshmuscle.data.PdfPageSizing
import com.bslab.dshmuscle.data.TextLocalization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import android.graphics.Color as AndroidColor

/** User-facing failure text that must be shown as is (not run through throwable localisation). */
internal class PdfPreviewMessage(message: String) : Exception(message)

internal class RenderedPdfPage(val bitmap: Bitmap)

/**
 * One opened PDF. Every renderer call (open page, render, close page, close renderer) runs on a background
 * thread and is serialised by [lock], so [release] can never race a page that is still being drawn.
 * Bitmaps handed out are never recycled here: the UI may still be drawing them, so the GC frees them
 * once the viewer drops its references.
 */
internal class PdfPageSource private constructor(
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    val pageCount: Int,
    private val deleteOnRelease: File?,
) {
    private val lock = Mutex()
    private var closed = false

    /** Renders [index] at about [targetWidthPx] wide (size-capped); null when already released or out of range. */
    suspend fun render(index: Int, targetWidthPx: Int): RenderedPdfPage? = lock.withLock {
        withContext(Dispatchers.IO) { renderLocked(index, targetWidthPx) }
    }

    private fun renderLocked(index: Int, targetWidthPx: Int): RenderedPdfPage? {
        if (closed || index !in 0 until pageCount) return null
        val page = renderer.openPage(index)
        try {
            val (w, h) = PdfPageSizing.targetSize(page.width, page.height, targetWidthPx)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                bmp.eraseColor(AndroidColor.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            } catch (t: Throwable) {
                bmp.recycle()
                throw t
            }
            return RenderedPdfPage(bmp)
        } finally {
            page.close()
        }
    }

    /** Closes the renderer after any render in flight; deletes only the temporary copy this source owns. */
    fun release() {
        releaseScope.launch {
            lock.withLock {
                if (!closed) {
                    closed = true
                    runCatching { renderer.close() }
                    runCatching { pfd.close() }
                    deleteOnRelease?.let { runCatching { it.delete() } }
                }
            }
        }
    }

    companion object {
        private val releaseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /**
         * Opens [file]. When [deleteOnRelease] the file is a private temporary copy and is removed on
         * release (or immediately if opening fails); user files are never deleted.
         */
        suspend fun open(file: File, deleteOnRelease: Boolean): PdfPageSource =
            withContext(Dispatchers.IO + NonCancellable) {
                var pfd: ParcelFileDescriptor? = null
                try {
                    pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    val renderer = PdfRenderer(pfd)
                    PdfPageSource(pfd, renderer, renderer.pageCount, if (deleteOnRelease) file else null)
                } catch (t: Throwable) {
                    runCatching { pfd?.close() }
                    if (deleteOnRelease) runCatching { file.delete() }
                    throw t
                }
            }
    }
}

internal sealed interface PdfLoadState {
    object Loading : PdfLoadState
    class Ready(val source: PdfPageSource) : PdfLoadState
    class Failed(val message: String) : PdfLoadState
}

/** Opens a [PdfPageSource] in the background and releases it when [key] changes or the composable leaves. */
@Composable
internal fun rememberPdfLoad(
    key: Any,
    failureFallback: String,
    open: suspend () -> PdfPageSource,
): PdfLoadState {
    var state by remember(key) { mutableStateOf<PdfLoadState>(PdfLoadState.Loading) }

    DisposableEffect(key) {
        onDispose { (state as? PdfLoadState.Ready)?.source?.release() }
    }
    LaunchedEffect(key) {
        try {
            val src = open()
            if (isActive) state = PdfLoadState.Ready(src) else src.release()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            state = PdfLoadState.Failed(
                if (t is PdfPreviewMessage) t.message ?: failureFallback
                else TextLocalization.localizeLocalFailure(t, failureFallback),
            )
        }
    }
    return state
}

/**
 * Lazy page list: shows the real page count and renders only pages near the visible range, one at a time,
 * so any page (including page 81+) is reachable without allocating every page up front.
 */
@Composable
internal fun PagedPdfViewer(
    source: PdfPageSource,
    modifier: Modifier = Modifier,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    onStylusAnnotatePage: ((Int, Bitmap?) -> Unit)? = null,
) {
    val pages = remember(source) { mutableStateMapOf<Int, Bitmap>() }
    val ratios = remember(source) { mutableStateMapOf<Int, Float>() }
    val failures = remember(source) { mutableStateMapOf<Int, String>() }

    LaunchedEffect(source, listState) {
        snapshotFlow {
            val info = listState.layoutInfo.visibleItemsInfo
            if (info.isEmpty()) null else info.first().index to info.last().index
        }.collect { range ->
            if (range != null) {
                val keep = PdfPageSizing.keepRange(range.first, range.second, source.pageCount)
                // Drop references only; bitmaps are never recycled while they might still be drawn.
                pages.keys.filter { it !in keep }.forEach { pages.remove(it) }
            }
        }
    }

    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.roundToPx() - 20.dp.roundToPx() }.coerceAtLeast(1)
        val renderWidth = PdfPageSizing.renderWidth(widthPx)
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(source.pageCount, key = { it }) { index ->
                PdfPageItem(
                    source = source,
                    index = index,
                    renderWidth = renderWidth,
                    pages = pages,
                    ratios = ratios,
                    failures = failures,
                    onStylusAnnotate = onStylusAnnotatePage?.let { cb -> { cb(index, pages[index]) } },
                )
            }
        }
    }
}

@Composable
private fun PdfPageItem(
    source: PdfPageSource,
    index: Int,
    renderWidth: Int,
    pages: MutableMap<Int, Bitmap>,
    ratios: MutableMap<Int, Float>,
    failures: MutableMap<Int, String>,
    onStylusAnnotate: (() -> Unit)? = null,
) {
    val bmp = pages[index]
    val failure = failures[index]
    val imgBmp = remember(bmp) { bmp?.asImageBitmap() }
    LaunchedEffect(source, index, renderWidth) {
        if (pages[index] != null) return@LaunchedEffect
        failures.remove(index)
        try {
            val page = source.render(index, renderWidth) ?: return@LaunchedEffect
            ratios[index] = page.bitmap.width.toFloat() / page.bitmap.height.toFloat()
            pages[index] = page.bitmap
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            failures[index] = TextLocalization.localizeLocalFailure(t, "第 ${index + 1} 页显示不出来")
        }
    }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio((ratios[index] ?: PdfPageSizing.DEFAULT_PAGE_RATIO).coerceIn(0.05f, 20f))
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White)
                .let { mod ->
                    if (onStylusAnnotate != null) {
                        mod.pointerInput(source, index) {
                            awaitEachGesture {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val c = ev.changes.firstOrNull() ?: return@awaitEachGesture
                                if (c.type == PointerType.Stylus && c.pressed && ev.type == PointerEventType.Press) {
                                    c.consume()
                                    onStylusAnnotate()
                                }
                            }
                        }
                    } else mod
                },
            contentAlignment = Alignment.Center,
        ) {
            when {
                imgBmp != null -> Image(
                    bitmap = imgBmp,
                    contentDescription = "第 ${index + 1} 页",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                failure != null -> Text(
                    failure,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFB00020),
                    modifier = Modifier.padding(12.dp),
                )
                else -> CircularProgressIndicator(Modifier.size(22.dp), color = Color.Gray, strokeWidth = 2.dp)
            }
        }
        Text(
            PdfPageSizing.pageLabel(index, source.pageCount),
            style = MaterialTheme.typography.labelMedium,
            color = LocalPalette.current.muted,
        )
    }
}

@Composable
internal fun PdfPreviewScaffold(
    name: String,
    load: PdfLoadState,
    loadingText: String,
    onShareWeChat: (() -> Unit)?,
    onShareQQ: (() -> Unit)?,
    onShare: (() -> Unit)?,
    onOpenExternal: (() -> Unit)?,
    onClose: () -> Unit,
    remotePath: String? = null,
    deliverableKind: DeliverableKind? = null,
) {
    val haptics = LocalHaptics.current
    val annotHost = LocalDeliverableAnnotHost.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var annotState by remember { mutableStateOf<Pair<Int, Bitmap>?>(null) }

    fun openPageAnnotation(pageIndex: Int, fallbackBitmap: Bitmap? = null) {
        val src = (load as? PdfLoadState.Ready)?.source ?: return
        if (pageIndex !in 0 until src.pageCount) return
        haptics?.tick()
        scope.launch {
            val highRes = runCatching { src.render(pageIndex, 1800)?.bitmap }.getOrNull()
            val bmp = highRes ?: fallbackBitmap
            if (bmp != null) {
                annotState = pageIndex to bmp
            } else {
                annotHost.onToast("这一页还没加载完，请稍后再试")
            }
        }
    }

    fun centerVisiblePageIndex(): Int {
        val info = listState.layoutInfo.visibleItemsInfo
        if (info.isEmpty()) return 0
        val viewportCenter = (listState.layoutInfo.viewportStartOffset + listState.layoutInfo.viewportEndOffset) / 2
        val best = info.minByOrNull { kotlin.math.abs((it.offset + it.size / 2) - viewportCenter) }
        return best?.index ?: info.first().index
    }

    val pages = (load as? PdfLoadState.Ready)?.source?.pageCount ?: 0
    val current by remember(load) { derivedStateOf { centerVisiblePageIndex() + 1 } }
    ViewerFrame(
        title = name,
        subtitle = when {
            pages <= 0 -> null
            pages == 1 -> "共 1 页"
            else -> "第 ${current.coerceIn(1, pages)} 页，共 $pages 页"
        },
        onClose = onClose,
        actions = buildList {
            if (pages > 0) add(ViewerAction(Icons.pen, "圈批本页") { openPageAnnotation(centerVisiblePageIndex()) })
            addAll(shareActions(onShareWeChat, onShareQQ, onShare, onOpenExternal))
        },
    ) {
        when (load) {
            PdfLoadState.Loading -> StageMessage(loadingText, busy = true)
            is PdfLoadState.Failed -> StageMessage(load.message, failed = true, action = if (onOpenExternal != null) "用其他应用打开" else null, onAction = { onOpenExternal?.invoke() })
            is PdfLoadState.Ready ->
                if (pages <= 0) {
                    StageMessage("这份文档没有内容")
                } else {
                    PagedPdfViewer(
                        source = load.source,
                        modifier = Modifier.widthIn(max = 900.dp).fillMaxSize(),
                        listState = listState,
                        onStylusAnnotatePage = { idx, bmp -> openPageAnnotation(idx, bmp) },
                    )
                }
        }
    }

    val currentAnnot = annotState
    if (currentAnnot != null && load is PdfLoadState.Ready) {
        val kind = deliverableKind ?: DeliverableKind.fromPath(remotePath ?: name)
        DeliverableAnnotateOverlay(
            bitmap = currentAnnot.second,
            target = DeliverableAnnotTarget(
                kind = kind,
                displayName = name,
                remotePath = remotePath ?: name,
                pageNumber = currentAnnot.first + 1,
                pageCount = load.source.pageCount,
            ),
            onClose = { annotState = null },
            onCloseAllToChat = {
                annotState = null
                onClose()
            },
        )
    }
}
