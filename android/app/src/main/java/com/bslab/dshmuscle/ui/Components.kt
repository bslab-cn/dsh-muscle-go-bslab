package com.bslab.dshmuscle.ui

import androidx.compose.ui.graphics.graphicsLayer
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.view.Surface
import android.view.TextureView
import android.widget.ImageView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.bslab.dshmuscle.Link

private val LocalHasBackdrop = staticCompositionLocalOf { false }

/** Ink background with soft light pools, or an imported ThemePack's live MP4/image backdrop + touch ripples. */
@Composable
fun Backdrop(content: @Composable BoxScope.() -> Unit) {
    if (LocalHasBackdrop.current) {
        Box(Modifier.fillMaxSize()) {
            content()
        }
        return
    }
    val p = LocalPalette.current
    val media = LocalBackdropMedia.current
    val glass = LocalGlassStyle.current
    Box(
        Modifier
            .fillMaxSize()
            .background(p.ink)
            .touchRippleOverlay(
                enabled = glass.rippleEnabled,
                accent = p.accent,
                dark = glass.dark,
            ),
    ) {
        if (media != null && media.file.exists()) {
            if (media.isVideo) {
                androidx.compose.runtime.key(media.file.absolutePath) {
                    VideoBackdrop(
                        file = media.file,
                        modifier = Modifier.fillMaxSize().alpha(media.opacity),
                    )
                }
            } else {
                val path = media.file.absolutePath
                val decodedMedia by androidx.compose.runtime.produceState<Any?>(initialValue = null, key1 = path) {
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        decodeBackdropMedia(media.file)
                    }
                }
                DisposableEffect(decodedMedia) {
                    onDispose {
                        (decodedMedia as? Animatable)?.stop()
                    }
                }
                AndroidView(
                    factory = { ctx ->
                        ImageView(ctx).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                        }
                    },
                    update = { view ->
                        when (val img = decodedMedia) {
                            is Drawable -> {
                                if (view.drawable !== img) view.setImageDrawable(img)
                                if (img is Animatable && !img.isRunning) img.start()
                            }
                            is Bitmap -> {
                                if (view.tag !== img) {
                                    view.setImageBitmap(img)
                                    view.tag = img
                                }
                            }
                            else -> Unit
                        }
                    },
                    modifier = Modifier.fillMaxSize().alpha(media.opacity),
                )
            }
        } else if (p.glowA.alpha > 0f || p.glowB.alpha > 0f) {
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(
                    Brush.radialGradient(listOf(p.glowA, Color.Transparent), center = Offset(size.width * 0.15f, 0f), radius = size.width * 0.9f),
                    radius = size.width * 0.9f,
                    center = Offset(size.width * 0.15f, 0f),
                )
                drawCircle(
                    Brush.radialGradient(listOf(p.glowB, Color.Transparent), center = Offset(size.width, size.height * 0.35f), radius = size.width * 0.7f),
                    radius = size.width * 0.7f,
                    center = Offset(size.width, size.height * 0.35f),
                )
            }
        }
        CompositionLocalProvider(LocalHasBackdrop provides true) {
            content()
        }
    }
}

@Composable
private fun VideoBackdrop(file: File, modifier: Modifier = Modifier) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val playerHolder = remember(file.absolutePath) { arrayOfNulls<MediaPlayer>(1) }
    val surfaceHolder = remember(file.absolutePath) { arrayOfNulls<Surface>(1) }
    val videoSize = remember(file.absolutePath) { intArrayOf(0, 0) }
    val preparedFlag = remember(file.absolutePath) { booleanArrayOf(false) }

    fun applyCenterCrop(view: TextureView) {
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        val mw = videoSize[0].toFloat()
        val mh = videoSize[1].toFloat()
        if (vw <= 0f || vh <= 0f || mw <= 0f || mh <= 0f) return
        val scaleX: Float
        val scaleY: Float
        val viewRatio = vw / vh
        val videoRatio = mw / mh
        if (videoRatio > viewRatio) {
            scaleX = videoRatio / viewRatio
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = viewRatio / videoRatio
        }
        val matrix = Matrix()
        matrix.setScale(scaleX, scaleY, vw / 2f, vh / 2f)
        view.setTransform(matrix)
    }

    fun releasePlayer() {
        preparedFlag[0] = false
        runCatching { playerHolder[0]?.stop() }
        runCatching { playerHolder[0]?.release() }
        playerHolder[0] = null
        runCatching { surfaceHolder[0]?.release() }
        surfaceHolder[0] = null
    }

    DisposableEffect(lifecycleOwner, file.absolutePath) {
        val observer = LifecycleEventObserver { _, event ->
            val mp = playerHolder[0] ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_PAUSE -> runCatching { if (mp.isPlaying) mp.pause() }
                Lifecycle.Event.ON_RESUME -> runCatching {
                    if (preparedFlag[0] && !mp.isPlaying) mp.start()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            releasePlayer()
        }
    }

    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                val textureView = this
                isOpaque = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        releasePlayer()
                        val surface = Surface(st)
                        surfaceHolder[0] = surface
                        runCatching {
                            val mp = MediaPlayer().apply {
                                runCatching {
                                    setAudioAttributes(
                                        AudioAttributes.Builder()
                                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                            .build(),
                                    )
                                }
                                setSurface(surface)
                                setDataSource(file.absolutePath)
                                setVolume(0f, 0f)
                                isLooping = true
                                setOnVideoSizeChangedListener { _, vw, vh ->
                                    videoSize[0] = vw
                                    videoSize[1] = vh
                                    applyCenterCrop(textureView)
                                }
                                setOnPreparedListener { ready ->
                                    preparedFlag[0] = true
                                    runCatching {
                                        ready.trackInfo.forEachIndexed { index, info ->
                                            if (info.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                                                ready.deselectTrack(index)
                                            }
                                        }
                                    }
                                    videoSize[0] = ready.videoWidth
                                    videoSize[1] = ready.videoHeight
                                    applyCenterCrop(textureView)
                                    if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                        ready.start()
                                    }
                                }
                                prepareAsync()
                            }
                            playerHolder[0] = mp
                        }
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                        applyCenterCrop(textureView)
                    }

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        releasePlayer()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
        modifier = modifier,
    )
}

@Composable
fun Card(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val haptics = LocalHaptics.current
    val shape = RoundedCornerShape(20.dp)
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier
            .let { if (onClick != null) it.liquidPress(interactionSource) else it }
            .clip(shape)
            .background(p.card.copy(alpha = glass.cardAlpha))
            .border(1.dp, glass.glassBorderBrush(p), shape)
            .let {
                if (onClick != null) {
                    it.clickable(
                        interactionSource = interactionSource,
                        indication = LocalIndication.current,
                    ) { haptics?.tick(); onClick() }
                } else it
            }
            .padding(16.dp),
        content = content,
    )
}

@Composable
fun TopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = { haptics?.tick(); onBack() }) { Icon(Icons.back, "返回", tint = p.text) }
        } else {
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1)
        }
        actions()
    }
}

@Composable
fun BarIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    val haptics = LocalHaptics.current
    IconButton(onClick = { haptics?.tick(); onClick() }) { Icon(icon, label, tint = LocalPalette.current.text) }
}

@Composable
fun Dot(color: Color, pulse: Boolean = false, size: Int = 8) {
    // The value is only read while drawing, so a pulse never recomposes anything.
    val alpha = if (pulse && LocalMotionVisible.current) {
        val t = rememberInfiniteTransition(label = "dot")
        t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a")
    } else null
    Box(Modifier.size(size.dp).graphicsLayer { this.alpha = alpha?.value ?: 1f }.clip(CircleShape).background(color))
}

/** Small pill showing whether the encrypted tunnel is live. */
@Composable
fun LinkPill(link: Link, onClick: () -> Unit) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val haptics = LocalHaptics.current
    val interactionSource = remember { MutableInteractionSource() }
    val (color, label) = when (link) {
        Link.Online -> p.mint to "已加密"
        Link.Connecting -> p.amber to "连接中"
        Link.Reconnecting -> p.amber to "重连中"
        Link.Offline -> p.danger to "已断开"
    }
    Row(
        Modifier
            .liquidPress(interactionSource)
            .clip(CircleShape)
            .background(color.copy(alpha = if (glass.active) 0.18f else 0.14f))
            .border(1.dp, glass.glassBorderBrush(p), CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
            ) { haptics?.tick(); onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Dot(color, pulse = link == Link.Connecting || link == Link.Reconnecting, size = 7)
        Text(label, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val glass = LocalGlassStyle.current
    val haptics = LocalHaptics.current
    val interactionSource = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .liquidPress(interactionSource)
            .clip(shape)
            .background(
                if (selected) p.accent.copy(alpha = 0.22f)
                else p.cardHigh.copy(alpha = if (glass.active) glass.cardAlpha else 1f),
            )
            .let {
                if (selected) it.border(1.dp, p.accent, shape)
                else it.border(1.dp, glass.glassBorderBrush(p), shape)
            }
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
            ) { haptics?.tick(); onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = if (selected) p.accent else p.text, maxLines = 1)
    }
}

@Composable
fun EmptyHint(title: String, body: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Column(modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = p.text)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = p.muted)
    }
}

fun relativeTime(epochMs: Long): String {
    if (epochMs <= 0) return ""
    val d = (System.currentTimeMillis() - epochMs) / 1000
    return when {
        d < 60 -> "刚刚"
        d < 3600 -> "${d / 60} 分钟前"
        d < 86_400 -> "${d / 3600} 小时前"
        d < 86_400 * 7 -> "${d / 86_400} 天前"
        else -> java.text.SimpleDateFormat("M月d日", java.util.Locale.CHINA).format(java.util.Date(epochMs))
    }
}

private const val MAX_BACKDROP_EDGE = 1440

/** Decodes theme backdrop images/animations off the main thread with bounded dimensions to avoid OOM/jank. */
private fun decodeBackdropMedia(file: File): Any? = runCatching {
    if (Build.VERSION.SDK_INT >= 28) {
        val src = ImageDecoder.createSource(file)
        ImageDecoder.decodeDrawable(src) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val longest = maxOf(w, h)
            if (longest > MAX_BACKDROP_EDGE && w > 0 && h > 0) {
                val scale = MAX_BACKDROP_EDGE.toFloat() / longest.toFloat()
                decoder.setTargetSize(
                    (w * scale).toInt().coerceAtLeast(1),
                    (h * scale).toInt().coerceAtLeast(1),
                )
            }
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / (sample * 2) >= MAX_BACKDROP_EDGE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }
}.getOrNull()
