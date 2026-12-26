package com.bslab.dshmuscle.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bslab.dshmuscle.data.ChatHtmlDoc
import com.bslab.dshmuscle.data.ChatHtmlPolicy
import com.bslab.dshmuscle.data.ChatHtmlStore
import com.bslab.dshmuscle.data.ChatImageErrorKind
import com.bslab.dshmuscle.data.ChatImageException
import com.bslab.dshmuscle.data.ChatImageKey
import com.bslab.dshmuscle.data.DeliverableAnnotTarget
import com.bslab.dshmuscle.data.DeliverableKind
import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayInputStream
import kotlin.math.abs

/** Reads generated HTML pages of one computer and one session (read-only, through the host). */
class ChatHtmlSource(val images: ChatImageSource, val store: ChatHtmlStore) {
    fun key(path: String): ChatImageKey = images.key(path)

    suspend fun load(path: String): ChatHtmlDoc =
        store.load(key(path), images.chunkSize) { offset, length -> images.readChunk(path, offset, length) }
}

val LocalChatHtml = compositionLocalOf<ChatHtmlSource?> { null }

/**
 * Keeps a few isolated WebViews alive per page so the interaction state survives recomposition,
 * scrolling away and entering/leaving full screen. Main thread only. The WebView gets script
 * execution and nothing else: no file/content/network access, no bridges, no popups, no storage.
 */
object ChatHtmlWebViews {
    private const val MAX_KEPT = 3

    private class Holder(var webView: WebView?) {
        var fingerprint: String = ""
        var inline: Boolean = true
        var attached: Boolean = false
        var onFailed: (() -> Unit)? = null
    }

    private val pool = LinkedHashMap<String, Holder>(8, 0.75f, true)

    fun obtain(context: Context, key: String, doc: ChatHtmlDoc, inline: Boolean, onFailed: () -> Unit): WebView {
        val existing = pool[key]
        val current = existing?.webView
        val holder: Holder
        val wv: WebView
        if (existing != null && current != null) {
            holder = existing
            wv = current
        } else {
            holder = Holder(null)
            wv = create(context.applicationContext, key, holder)
            holder.webView = wv
            pool[key] = holder
        }
        // Leased until released: a page being shown or about to be mounted is never recycled.
        holder.attached = true
        holder.inline = inline
        holder.onFailed = onFailed
        trim(holder)
        if (holder.fingerprint != doc.fingerprint) {
            holder.fingerprint = doc.fingerprint
            wv.loadDataWithBaseURL(null, doc.html, "text/html", "UTF-8", null)
        }
        return wv
    }

    /** The card leaves the screen: detach but keep the page (and its state) for a later return. */
    fun release(key: String, frame: ViewGroup) {
        val holder = pool[key] ?: return
        val wv = holder.webView ?: return
        if (wv.parent === frame) {
            frame.removeView(wv)
            wv.onPause()
            holder.attached = false
            holder.onFailed = null
        }
    }

    /** Drops every page of one computer+session+path (after denial, corruption or replacement). */
    fun discard(prefix: String) {
        val doomed = pool.keys.filter { it.startsWith(prefix) }
        for (k in doomed) pool.remove(k)?.let { destroy(it) }
    }

    fun clear() {
        val all = pool.values.toList()
        pool.clear()
        all.forEach { destroy(it) }
    }

    private fun trim(keep: Holder) {
        while (pool.size > MAX_KEPT) {
            val victim = pool.entries.firstOrNull {
                it.value !== keep && !it.value.attached && it.value.webView?.parent == null
            } ?: return
            pool.remove(victim.key)
            destroy(victim.value)
        }
    }

    private fun destroy(holder: Holder) {
        val wv = holder.webView ?: return
        holder.webView = null
        holder.onFailed = null
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.stopLoading()
        wv.setOnTouchListener(null)
        wv.destroy()
    }

    private fun blocked() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    @Suppress("DEPRECATION")
    private fun create(context: Context, key: String, holder: Holder): WebView {
        val wv = WebView(context)
        wv.setBackgroundColor(AndroidColor.WHITE)
        wv.overScrollMode = View.OVER_SCROLL_NEVER
        wv.isLongClickable = false
        wv.setOnLongClickListener { true }
        wv.isHapticFeedbackEnabled = false
        val s = wv.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = false
        s.databaseEnabled = false
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.allowFileAccessFromFileURLs = false
        s.allowUniversalAccessFromFileURLs = false
        s.blockNetworkLoads = true
        s.blockNetworkImage = true
        s.javaScriptCanOpenWindowsAutomatically = false
        s.setSupportMultipleWindows(false)
        s.setGeolocationEnabled(false)
        s.setSaveFormData(false)
        s.mediaPlaybackRequiresUserGesture = true
        s.cacheMode = WebSettings.LOAD_NO_CACHE
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.displayZoomControls = false
        s.textZoom = 100
        s.defaultTextEncodingName = "UTF-8"
        wv.setDownloadListener { _, _, _, _, _ -> }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                !ChatHtmlPolicy.allowsNavigation(request?.url?.toString())

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? =
                if (ChatHtmlPolicy.allowsResource(request?.url?.toString())) null else blocked()

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                val failed = holder.onFailed
                if (pool[key] === holder) pool.remove(key)
                destroy(holder)
                failed?.invoke()
                return true
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean = false
            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                result?.cancel()
                return true
            }
            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                result?.cancel()
                return true
            }
            override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?): Boolean {
                result?.cancel()
                return true
            }
            override fun onJsBeforeUnload(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                result?.cancel()
                return true
            }
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                return true
            }
            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.deny()
            }
            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                callback?.invoke(origin, false, false)
            }
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
        }
        var startY = 0f
        wv.setOnTouchListener { v, ev ->
            val parent = v.parent
            if (!holder.inline) {
                parent?.requestDisallowInterceptTouchEvent(true)
            } else {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startY = ev.y
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = ev.y - startY
                        if (abs(dy) > 8f) {
                            // Hand the gesture back to the chat list once the page cannot scroll further.
                            val atEdge = (dy > 0 && !v.canScrollVertically(-1)) || (dy < 0 && !v.canScrollVertically(1))
                            parent?.requestDisallowInterceptTouchEvent(!atEdge)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            false
        }
        return wv
    }
}

private sealed interface HtmlState {
    data object Loading : HtmlState
    class Ready(val doc: ChatHtmlDoc) : HtmlState
    class Failed(val kind: ChatImageErrorKind, val retryable: Boolean) : HtmlState
}

private val HtmlCardShape = RoundedCornerShape(14.dp)
private val InlineHeight = 320.dp

@Composable
private fun HtmlWebViewHost(
    storageKey: String,
    doc: ChatHtmlDoc,
    inline: Boolean,
    onFrameReady: (FrameLayout) -> Unit = {},
    onFailed: () -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val failed by rememberUpdatedState(onFailed)
    val frameCb by rememberUpdatedState(onFrameReady)
    AndroidView(
        modifier = modifier,
        factory = { c -> FrameLayout(c).also { frameCb(it) } },
        update = { frame ->
            frameCb(frame)
            val wv = ChatHtmlWebViews.obtain(context, storageKey, doc, inline) { failed() }
            if (wv.parent !== frame) {
                (wv.parent as? ViewGroup)?.removeView(wv)
                frame.addView(
                    wv,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
                wv.onResume()
            }
        },
        onRelease = { frame -> ChatHtmlWebViews.release(storageKey, frame) },
    )
}

@Composable
private fun HtmlPill(text: String, accent: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (accent) p.accent.copy(alpha = if (enabled) 1f else 0.4f) else p.cardHigh)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = if (accent) p.ink else p.text,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun failureText(kind: ChatImageErrorKind) = when (kind) {
    ChatImageErrorKind.TooLarge -> "网页超过 2MB，无法在对话里显示"
    ChatImageErrorKind.Denied -> "无权限读取这个网页"
    ChatImageErrorKind.Corrupt -> "网页内容无法显示"
    ChatImageErrorKind.Changed -> "网页刚被更新，请重试"
    ChatImageErrorKind.Network -> "网页加载失败"
}

/**
 * Interactive card for a generated HTML page: inline preview, full screen, retry and download.
 * [rowKey] separates WebView instances of the same page shown in different chat rows. Every new
 * mount first verifies the page against the computer; nothing cached runs before that.
 */
@Composable
fun ChatHtmlCard(path: String, label: String, rowKey: String, onDownload: () -> Unit) {
    val p = LocalPalette.current
    val src = LocalChatHtml.current
    val key = remember(src, path) { src?.key(path) }
    val pageKey = remember(src, key) { if (src != null && key != null) src.store.storageKey(key) else "" }
    val storageKey = pageKey + "\u0001" + rowKey
    var attempt by remember(key) { mutableIntStateOf(0) }
    var state by remember(key) {
        mutableStateOf<HtmlState>(if (src == null) HtmlState.Failed(ChatImageErrorKind.Denied, false) else HtmlState.Loading)
    }
    var fullscreen by rememberSaveable(path) { mutableStateOf(false) }
    var webViewFrame by remember { mutableStateOf<FrameLayout?>(null) }
    var fullscreenFrame by remember { mutableStateOf<FrameLayout?>(null) }
    var annotBitmap by remember { mutableStateOf<Bitmap?>(null) }
    val annotHost = LocalDeliverableAnnotHost.current
    fun captureAndAnnotate(targetFrame: FrameLayout?) {
        val frame = targetFrame ?: return
        val bmp = captureViewToBitmap(frame)
        if (bmp != null) {
            annotBitmap = bmp
        } else {
            annotHost.onToast("网页尚未渲染完成，请稍后再试")
        }
    }
    LaunchedEffect(key, attempt) {
        val s = src ?: return@LaunchedEffect
        if (state is HtmlState.Failed) state = HtmlState.Loading
        try {
            state = HtmlState.Ready(s.load(path))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ChatImageException) {
            if (e.kind != ChatImageErrorKind.Network) ChatHtmlWebViews.discard(pageKey + "\u0001")
            state = if (e.kind == ChatImageErrorKind.Network && state is HtmlState.Ready) state else HtmlState.Failed(e.kind, e.retryable)
        } catch (e: Exception) {
            if (state !is HtmlState.Ready) state = HtmlState.Failed(ChatImageErrorKind.Network, true)
        }
    }
    val title = label.ifBlank { path.substringAfterLast('/').substringAfterLast('\\') }
    val current = state
    val ready = current as? HtmlState.Ready
    val onPageFailed: () -> Unit = {
        fullscreen = false
        state = HtmlState.Failed(ChatImageErrorKind.Network, true)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(HtmlCardShape)
            .background(p.card)
            .border(1.dp, p.accent.copy(alpha = 0.45f), HtmlCardShape),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.file, null, tint = p.accent, modifier = Modifier.size(16.dp))
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = p.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            HtmlPill("笔批", accent = false, enabled = ready != null) { captureAndAnnotate(webViewFrame) }
            HtmlPill("下载", accent = false, onClick = onDownload)
            HtmlPill("全屏", accent = true, enabled = ready != null) { fullscreen = true }
        }
        Box(
            Modifier.fillMaxWidth().height(InlineHeight).background(if (ready != null) Color.White else p.cardHigh),
            contentAlignment = Alignment.Center,
        ) {
            when {
                ready != null && fullscreen -> Text("已在全屏查看", style = MaterialTheme.typography.labelMedium, color = p.muted)
                ready != null -> HtmlWebViewHost(
                    storageKey = storageKey,
                    doc = ready.doc,
                    inline = true,
                    onFrameReady = { webViewFrame = it },
                    onFailed = onPageFailed,
                    modifier = Modifier.fillMaxSize(),
                )
                current is HtmlState.Failed -> Column(
                    Modifier.padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(failureText(current.kind), style = MaterialTheme.typography.bodyMedium, color = p.muted, textAlign = TextAlign.Center)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (current.retryable) HtmlPill("重试", accent = true) { attempt++ }
                        HtmlPill("下载打开", accent = false, onClick = onDownload)
                    }
                }
                else -> CircularProgressIndicator(Modifier.size(22.dp), color = p.accent, strokeWidth = 2.dp)
            }
        }
    }
    if (fullscreen && ready != null) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = false),
        ) {
            Column(Modifier.fillMaxSize().background(p.ink).systemBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HtmlPill("返回", accent = true) { fullscreen = false }
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        color = p.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    HtmlPill("笔批", accent = false) { captureAndAnnotate(fullscreenFrame) }
                    HtmlPill("下载", accent = false, onClick = onDownload)
                }
                Box(Modifier.weight(1f).fillMaxWidth().background(Color.White)) {
                    HtmlWebViewHost(
                        storageKey = storageKey,
                        doc = ready.doc,
                        inline = false,
                        onFrameReady = { fullscreenFrame = it },
                        onFailed = onPageFailed,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
    annotBitmap?.let { bmp ->
        DeliverableAnnotateOverlay(
            bitmap = bmp,
            target = DeliverableAnnotTarget(
                kind = DeliverableKind.WebPage,
                displayName = title,
                remotePath = path,
            ),
            onClose = { annotBitmap = null },
            onCloseAllToChat = {
                annotBitmap = null
                fullscreen = false
            },
        )
    }
}
