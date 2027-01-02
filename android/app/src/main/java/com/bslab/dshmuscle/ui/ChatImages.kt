package com.bslab.dshmuscle.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.BoundedLru
import com.bslab.dshmuscle.data.ChatImageDecoding
import com.bslab.dshmuscle.data.ChatImageDisk
import com.bslab.dshmuscle.data.ChatImageErrorKind
import com.bslab.dshmuscle.data.ChatImageException
import com.bslab.dshmuscle.data.ChatImageFetcher
import com.bslab.dshmuscle.data.ChatImageKey
import com.bslab.dshmuscle.data.ChatImageLayout
import com.bslab.dshmuscle.data.ChatImageRef
import com.bslab.dshmuscle.data.NativeChatImageMeta
import com.bslab.dshmuscle.data.SingleFlight
import com.bslab.dshmuscle.data.WorkspaceBytesChunk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

/** A sampled bitmap plus the original pixel size (for the aspect ratio). */
class ChatBitmap(val bitmap: Bitmap, val srcWidth: Int, val srcHeight: Int) {
    val ratio: Float get() = (srcWidth.toFloat() / srcHeight.coerceAtLeast(1)).coerceIn(0.2f, 5f)
}

/** Bytes of workspace images for one computer and one session; reads never touch the phone's files. */
class ChatImageSource(
    val hostId: String,
    val sessionId: String,
    val loader: ChatImageLoader,
    val chunkSize: Int,
    val onOpen: (path: String) -> Unit,
    val downloadNative: (suspend (path: String, tempFile: File) -> NativeChatImageMeta?)? = null,
    val readChunk: suspend (path: String, offset: Long, length: Int) -> WorkspaceBytesChunk,
) {
    fun key(path: String) = ChatImageKey(hostId, sessionId, path)
}

val LocalChatImages = compositionLocalOf<ChatImageSource?> { null }
val LocalChatLinkOnline = compositionLocalOf { true }

/**
 * Decodes chat previews with bounded concurrency, memory and disk. Entries are keyed by
 * computer + session + path and revalidated cheaply, so a newer image at the same path never
 * shows the old picture, while a failed revalidation (offline) falls back to what was cached.
 */
class ChatImageLoader(
    val diskDir: File,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private class Cached(val image: ChatBitmap, val fingerprint: String)

    // Bumped by clearAll(): requests started before it must not write into the caches afterwards.
    @Volatile private var generation = 0

    private val memory = BoundedLru<String, Cached>(MEMORY_BYTES) { it.image.bitmap.byteCount.toLong() }
    private val disk by lazy { ChatImageDisk(diskDir) }
    private val flights = SingleFlight<String, ChatBitmap>(scope)
    private val permits = Semaphore(MAX_CONCURRENT)

    fun peek(key: ChatImageKey): ChatBitmap? = memory.get(key.storageKey)?.image

    fun clearAll() {
        generation++
        memory.clear()
        scope.launch {
            runCatching { disk.clear() }
            runCatching { com.bslab.dshmuscle.data.ChatHtmlStores.clearAll(com.bslab.dshmuscle.data.ChatHtmlStores.dirNextTo(diskDir)) }
        }
    }

    /**
     * Streams the cached original bytes into [target] when they are the very image the tile shows
     * (same fingerprint as memory). Returns false on a miss; nothing is held in memory.
     */
    fun copyCachedTo(key: ChatImageKey, target: File): Boolean {
        val sk = key.storageKey
        val mem = memory.get(sk) ?: return false
        val fp = disk.copyTo(sk, target) ?: return false
        return fp == mem.fingerprint
    }

    /** Always revalidates (a tiny probe) so a newer image at the same path is never masked. */
    suspend fun load(key: ChatImageKey, source: ChatImageSource): ChatBitmap =
        flights.run(key.storageKey) { permits.withPermit { loadUncached(key, source) } }

    /**
     * Anything but a genuine network failure (denied, replaced, corrupt, too large) evicts the
     * cached copy so the stale picture is neither shown nor opened again; only offline falls back.
     */
    private suspend fun loadUncached(key: ChatImageKey, source: ChatImageSource): ChatBitmap {
        val gen = generation
        try {
            return loadInner(key, source)
        } catch (e: ChatImageException) {
            if (e.kind != ChatImageErrorKind.Network && gen == generation) {
                memory.remove(key.storageKey)
                disk.remove(key.storageKey)
            }
            throw e
        }
    }

    private suspend fun loadInner(key: ChatImageKey, source: ChatImageSource): ChatBitmap {
        val sk = key.storageKey
        val gen = generation
        val read: suspend (Long, Int) -> WorkspaceBytesChunk = { offset, length -> source.readChunk(key.path, offset, length) }
        val mem = memory.get(sk)
        val diskEntry = if (mem == null) disk.get(sk) else null
        val knownFp = mem?.fingerprint ?: diskEntry?.fingerprint
        val nativeDl = source.downloadNative
        val outcome = ChatImageFetcher.revalidateOrFetch(
            knownFp = knownFp,
            chunkSize = source.chunkSize,
            tempDir = diskDir,
            downloadNative = if (nativeDl != null) ({ tempFile -> nativeDl(key.path, tempFile) }) else null,
            readChunk = read,
        )
        val fetched = when (outcome) {
            is ChatImageFetcher.RevalidateResult.UseCache -> {
                if (mem != null) return mem.image
                if (diskEntry != null) {
                    val img = decodeOrNull(diskEntry.bytes)
                    if (img != null) {
                        if (gen == generation) memory.put(sk, Cached(img, diskEntry.fingerprint))
                        return img
                    }
                    disk.remove(sk)
                }
                if (outcome.networkError != null) throw outcome.networkError
                ChatImageFetcher.fetchWithNativeFallback(
                    chunkSize = source.chunkSize,
                    tempDir = diskDir,
                    downloadNative = if (nativeDl != null) ({ tempFile -> nativeDl(key.path, tempFile) }) else null,
                    readChunk = read,
                )
            }
            is ChatImageFetcher.RevalidateResult.Fresh -> outcome.image
        }
        val img = decodeSampled(fetched.bytes)
        if (gen == generation) {
            disk.put(sk, fetched.fingerprint, fetched.bytes)
            memory.put(sk, Cached(img, fetched.fingerprint))
        }
        return img
    }

    private fun decodeOrNull(bytes: ByteArray): ChatBitmap? =
        try {
            decodeSampled(bytes)
        } catch (_: ChatImageException) {
            null
        }

    private fun decodeSampled(bytes: ByteArray): ChatBitmap {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) throw ChatImageException(ChatImageErrorKind.Corrupt, "无法识别的图片格式")
            if (!ChatImageDecoding.withinPixelBudget(w, h)) {
                throw ChatImageException(ChatImageErrorKind.TooLarge, "图片像素过大")
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = ChatImageDecoding.sampleSize(w, h) }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                ?: throw ChatImageException(ChatImageErrorKind.Corrupt, "图片解码失败")
            return ChatBitmap(bmp, w, h)
        } catch (e: OutOfMemoryError) {
            throw ChatImageException(ChatImageErrorKind.TooLarge, "内存不足，无法预览", e)
        }
    }

    private companion object {
        const val MEMORY_BYTES = 32L * 1024 * 1024
        const val MAX_CONCURRENT = 2
    }
}

private sealed interface TileState {
    data object Loading : TileState
    class Ready(val image: ChatBitmap) : TileState
    class Failed(val kind: ChatImageErrorKind, val retryable: Boolean) : TileState
}

private val TileShape = RoundedCornerShape(16.dp)
private val SingleMaxHeight = 320.dp

@Composable
private fun rememberTileState(path: String): Pair<TileState, () -> Unit> {
    val src = LocalChatImages.current
    val online = LocalChatLinkOnline.current
    val key = remember(src, path) { src?.key(path) }
    var attempt by remember(key) { mutableIntStateOf(0) }
    var state by remember(key) {
        mutableStateOf<TileState>(
            key?.let { src?.loader?.peek(it) }?.let { TileState.Ready(it) }
                ?: if (src == null) TileState.Failed(ChatImageErrorKind.Denied, false) else TileState.Loading,
        )
    }
    var wasOffline by remember(key) { mutableStateOf(!online) }
    LaunchedEffect(key, online) {
        if (!online) {
            wasOffline = true
        } else if (wasOffline) {
            wasOffline = false
            val cur = state
            if (cur is TileState.Loading || (cur is TileState.Failed && cur.kind == ChatImageErrorKind.Network)) {
                attempt++
            }
        }
    }
    LaunchedEffect(key, attempt) {
        val s = src ?: return@LaunchedEffect
        val k = key ?: return@LaunchedEffect
        if (state is TileState.Failed) state = TileState.Loading
        try {
            state = TileState.Ready(s.loader.load(k, s))
        } catch (e: ChatImageException) {
            state = if (e.kind == ChatImageErrorKind.Network && state is TileState.Ready) state else TileState.Failed(e.kind, e.retryable)
        }
    }
    return state to { attempt++ }
}

@Composable
private fun ChatImagePlaceholder(
    state: TileState,
    onRetry: () -> Unit,
    compact: Boolean,
    modifier: Modifier,
) {
    val p = LocalPalette.current
    Box(modifier, contentAlignment = Alignment.Center) {
        when (state) {
            is TileState.Failed -> Column(
                Modifier.padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Icon(Icons.image, null, tint = p.muted, modifier = Modifier.size(if (compact) 18.dp else 22.dp))
                Text(
                    when (state.kind) {
                        ChatImageErrorKind.TooLarge -> "图片较大，点击查看"
                        ChatImageErrorKind.Denied -> "无法预览，点击查看"
                        ChatImageErrorKind.Corrupt -> "无法解码，点击查看"
                        ChatImageErrorKind.Changed -> "图片已更新"
                        ChatImageErrorKind.Network -> "加载失败"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = p.muted,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.retryable) {
                    Text(
                        "重试",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onRetry)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            else -> CircularProgressIndicator(Modifier.size(20.dp), color = p.accent, strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun ChatImageSingle(ref: ChatImageRef) {
    val p = LocalPalette.current
    val open = LocalChatImages.current?.onOpen
    val (state, retry) = rememberTileState(ref.path)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state is TileState.Ready) {
            val ratio = state.image.ratio
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val w = minOf(maxWidth, SingleMaxHeight * ratio)
                val bitmap = remember(state.image) { state.image.bitmap.asImageBitmap() }
                Image(
                    bitmap = bitmap,
                    contentDescription = ref.label.ifBlank { ref.path.substringAfterLast('/') },
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .width(w)
                        .aspectRatio(ratio)
                        .clip(TileShape)
                        .clickable { open?.invoke(ref.path) },
                )
            }
        } else {
            ChatImagePlaceholder(
                state = state,
                onRetry = retry,
                compact = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .clip(TileShape)
                    .background(p.cardHigh)
                    .clickable { open?.invoke(ref.path) },
            )
        }
        if (ref.label.isNotBlank()) {
            Text(ref.label, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ChatImageTile(ref: ChatImageRef, modifier: Modifier) {
    val p = LocalPalette.current
    val open = LocalChatImages.current?.onOpen
    val (state, retry) = rememberTileState(ref.path)
    Box(modifier.clip(TileShape).background(p.cardHigh).clickable { open?.invoke(ref.path) }) {
        if (state is TileState.Ready) {
            val bitmap = remember(state.image) { state.image.bitmap.asImageBitmap() }
            Image(
                bitmap = bitmap,
                contentDescription = ref.label.ifBlank { ref.path.substringAfterLast('/') },
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            ChatImagePlaceholder(state, retry, compact = true, modifier = Modifier.fillMaxSize())
        }
    }
}

/** One image shown whole at its own aspect ratio, several images in an ordered grid. */
@Composable
fun ChatImageGrid(refs: List<ChatImageRef>, modifier: Modifier = Modifier) {
    if (refs.isEmpty()) return
    if (refs.size == 1) {
        Box(modifier) { ChatImageSingle(refs[0]) }
        return
    }
    val cols = ChatImageLayout.columns(refs.size)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (rowRefs in ChatImageLayout.rows(refs)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (ref in rowRefs) {
                    androidx.compose.runtime.key(ref.path) {
                        ChatImageTile(ref, Modifier.weight(1f).aspectRatio(1f))
                    }
                }
                repeat(cols - rowRefs.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Pictures the agent delivered as files. They sit straight on the page; only a wallpaper gets a veil behind them. */
@Composable
fun ChatImageBubble(refs: List<ChatImageRef>) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    Column(
        Modifier
            .fillMaxWidth()
            // Painted, not clipped: tall groups never hit Compose 1.7's y >= 8192px `Outline.Generic` touch dead zone.
            .let { if (glass.active) it.background(p.card.copy(alpha = glass.aiBubbleAlpha), Radius.medium).padding(8.dp) else it },
    ) {
        ChatImageGrid(refs)
    }
}
