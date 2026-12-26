package com.bslab.dshmuscle.data

import android.util.Base64
import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.ArrayDeque
import kotlin.math.abs

data class RemoteDisplay(
    val index: Int,
    val displayId: Int,
    val width: Int,
    val height: Int,
    val x: Int,
    val y: Int,
    val isMain: Boolean,
) {
    val label: String get() = if (isMain) "主屏" else "副屏 #$index"
    val detailLabel: String get() = if (isMain) "主屏 (${width}×${height})" else "副屏 #$index (${width}×${height})"
}

data class RemoteWindow(
    val pid: Int,
    val appName: String,
    val title: String,
)

data class FreefallActiveTask(
    val status: String,
    val text: String,
)

data class FreefallStatus(
    val displays: List<RemoteDisplay>,
    val defaultDisplayId: Int?,
    val sleeping: Boolean,
    val availableModes: List<String>,
    val currentMode: String,
    val driveConsent: Boolean,
    val clientConnected: Boolean,
    val activeTasks: List<FreefallActiveTask>,
)

data class FreefallFrame(
    val sleeping: Boolean,
    val unchanged: Boolean,
    val sharp: Boolean,
    val jpegBytes: ByteArray?,
    val frameHash: String?,
    val width: Int?,
    val height: Int?,
    val originX: Int?,
    val originY: Int?,
)

/** Calls the Mac-side `/freefall-screen` plugin command over the existing DSH encrypted tunnel. */
class FreefallScreenClient(private val api: HostApi) {

    private suspend fun call(sessionId: String, payload: JSONObject): JSONObject {
        val raw = api.execute(sessionId, "/freefall-screen $payload")?.trim().orEmpty()
        if (raw.isEmpty()) {
            throw IllegalStateException("电脑端未响应 /freefall-screen，请确认电脑端 DSH 与副屏插件已启动")
        }
        val obj = runCatching { JSONObject(raw) }.getOrElse {
            throw IllegalStateException("副屏返回格式异常：${raw.take(80)}")
        }
        if (!obj.optBoolean("ok", false)) {
            val err = obj.str("error") ?: "副屏操作失败"
            throw IllegalStateException(formatFreefallError(err))
        }
        return obj
    }

    suspend fun status(sessionId: String): FreefallStatus {
        val obj = call(sessionId, JSONObject().put("action", "status"))
        val displays = obj.optJSONArray("displays").objects().map { d ->
            RemoteDisplay(
                index = d.optInt("index", 1),
                displayId = d.optInt("displayId", 0),
                width = d.optInt("width", 1280),
                height = d.optInt("height", 720),
                x = d.optInt("x", 0),
                y = d.optInt("y", 0),
                isMain = d.optBoolean("isMain", false),
            )
        }
        val modesArr = obj.optJSONArray("availableModes")
        val modes = buildList {
            if (modesArr != null) {
                for (i in 0 until modesArr.length()) {
                    modesArr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }
        val tasks = obj.optJSONArray("activeTasks").objects().map { t ->
            FreefallActiveTask(
                status = t.optString("status", "running"),
                text = t.optString("text", ""),
            )
        }
        val defaultId = if (obj.has("defaultDisplayId") && !obj.isNull("defaultDisplayId")) obj.optInt("defaultDisplayId") else null
        return FreefallStatus(
            displays = displays,
            defaultDisplayId = defaultId,
            sleeping = obj.optBoolean("sleeping", false) || displays.isEmpty(),
            availableModes = modes.ifEmpty { listOf("dry-run") },
            currentMode = obj.optString("currentMode", "dry-run").ifBlank { "dry-run" },
            driveConsent = obj.optBoolean("driveConsent", false),
            clientConnected = obj.optBoolean("clientConnected", false),
            activeTasks = tasks,
        )
    }

    suspend fun frame(
        sessionId: String,
        displayId: Int?,
        maxEdge: Int,
        quality: Int,
        lastHash: String?,
        wasSharp: Boolean,
    ): FreefallFrame {
        val req = JSONObject()
            .put("action", "frame")
            .put("maxEdge", maxEdge)
            .put("quality", quality)
            .put("wasSharp", wasSharp)
            .put("sharpenOnIdle", true)
        if (displayId != null) req.put("displayId", displayId)
        if (!lastHash.isNullOrBlank()) req.put("lastHash", lastHash)
        val obj = call(sessionId, req)
        val b64 = obj.str("jpegBase64")
        val bytes = b64?.takeIf { it.isNotEmpty() }?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
        return FreefallFrame(
            sleeping = obj.optBoolean("sleeping", false),
            unchanged = obj.optBoolean("unchanged", false),
            sharp = obj.optBoolean("sharp", false),
            jpegBytes = bytes,
            frameHash = obj.str("frameHash"),
            width = if (obj.has("width")) obj.optInt("width") else null,
            height = if (obj.has("height")) obj.optInt("height") else null,
            originX = if (obj.has("originX")) obj.optInt("originX") else null,
            originY = if (obj.has("originY")) obj.optInt("originY") else null,
        )
    }

    suspend fun tap(sessionId: String, x: Int, y: Int, doubleTap: Boolean = false, rightClick: Boolean = false) {
        call(
            sessionId,
            JSONObject()
                .put("action", "tap")
                .put("x", x)
                .put("y", y)
                .put("doubleTap", doubleTap)
                .put("rightClick", rightClick)
                .put("restoreCursor", true),
        )
    }

    suspend fun scroll(sessionId: String, x: Int, y: Int, dy: Int) {
        call(
            sessionId,
            JSONObject()
                .put("action", "scroll")
                .put("x", x)
                .put("y", y)
                .put("dx", 0)
                .put("dy", dy)
                .put("restoreCursor", true),
        )
    }

    suspend fun move(sessionId: String, dx: Int, dy: Int, originX: Int, originY: Int, width: Int, height: Int) {
        call(
            sessionId,
            JSONObject()
                .put("action", "move")
                .put("dx", dx)
                .put("dy", dy)
                .put(
                    "bounds",
                    JSONObject()
                        .put("x", originX)
                        .put("y", originY)
                        .put("w", width)
                        .put("h", height),
                ),
        )
    }

    suspend fun clickCurrent(sessionId: String, rightClick: Boolean = false, doubleTap: Boolean = false) {
        call(
            sessionId,
            JSONObject()
                .put("action", "click_current")
                .put("rightClick", rightClick)
                .put("doubleTap", doubleTap),
        )
    }

    suspend fun key(sessionId: String, combo: String) {
        call(sessionId, JSONObject().put("action", "key").put("key", combo))
    }

    suspend fun typeText(sessionId: String, text: String, submit: Boolean = false) {
        call(sessionId, JSONObject().put("action", "type").put("text", text).put("submit", submit))
    }

    suspend fun listWindows(sessionId: String): List<RemoteWindow> {
        val obj = call(sessionId, JSONObject().put("action", "list_windows"))
        return obj.optJSONArray("windows").objects().map { w ->
            RemoteWindow(
                pid = w.optInt("pid", 0),
                appName = w.optString("appName", ""),
                title = w.optString("title", ""),
            )
        }.filter { it.appName.isNotBlank() || it.title.isNotBlank() }
    }

    suspend fun focusWindow(sessionId: String, pid: Int, appName: String) {
        call(sessionId, JSONObject().put("action", "focus_window").put("pid", pid).put("appName", appName))
    }

    suspend fun setMode(sessionId: String, mode: String) {
        call(sessionId, JSONObject().put("action", "set_mode").put("mode", mode))
    }

    suspend fun runTask(sessionId: String, text: String, mode: String) {
        call(sessionId, JSONObject().put("action", "run_task").put("text", text).put("mode", mode))
    }

    suspend fun stop(sessionId: String) {
        call(sessionId, JSONObject().put("action", "stop"))
    }
}

fun formatFreefallError(raw: String): String {
    val msg = raw.trim()
    val lower = msg.lowercase()
    return when {
        "mode unavailable on this client" in lower -> "电脑端 Freefall 当前未开放该模式，请先打开 FreefallApp 并开启 Allow Drive"
        "drive requires explicit app consent" in lower -> "请先在电脑端 Freefall 设置中打开「Allow Drive」实操授权"
        msg.isEmpty() -> "副屏操作失败"
        else -> msg
    }
}

fun freefallModeLabel(mode: String): String = when (mode) {
    "drive" -> "实操"
    "background" -> "后台"
    "dry-run" -> "演练"
    else -> mode
}

data class FittedBounds(
    val padX: Float,
    val padY: Float,
    val renderW: Float,
    val renderH: Float,
)

/** Computes the drawn rectangle of a remote screen frame inside a ContentScale.Fit viewport. */
fun computeFittedBounds(boxW: Float, boxH: Float, screenW: Int, screenH: Int): FittedBounds? {
    if (!boxW.isFinite() || !boxH.isFinite() || boxW <= 0f || boxH <= 0f || screenW <= 0 || screenH <= 0) {
        return null
    }
    val imgAspect = screenW.toFloat() / screenH.toFloat()
    val boxAspect = boxW / boxH
    return if (boxAspect > imgAspect) {
        val renderH = boxH
        val renderW = renderH * imgAspect
        FittedBounds(padX = (boxW - renderW) / 2f, padY = 0f, renderW = renderW, renderH = renderH)
    } else {
        val renderW = boxW
        val renderH = renderW / imgAspect
        FittedBounds(padX = 0f, padY = (boxH - renderH) / 2f, renderW = renderW, renderH = renderH)
    }
}

/**
 * Inverts a center-pivot graphicsLayer transform:
 *   x = cx + (x0 - cx) * zoomScale + offsetX
 *   y = cy + (y0 - cy) * zoomScale + offsetY
 */
fun invertZoomedViewportPoint(
    tapX: Float,
    tapY: Float,
    boxW: Float,
    boxH: Float,
    zoomScale: Float,
    offsetX: Float,
    offsetY: Float,
): Pair<Float, Float>? {
    if (!tapX.isFinite() || !tapY.isFinite() ||
        !boxW.isFinite() || !boxH.isFinite() || boxW <= 0f || boxH <= 0f ||
        !zoomScale.isFinite() || zoomScale <= 0f ||
        !offsetX.isFinite() || !offsetY.isFinite()
    ) {
        return null
    }
    val cx = boxW / 2f
    val cy = boxH / 2f
    val ux = cx + (tapX - cx - offsetX) / zoomScale
    val uy = cy + (tapY - cy - offsetY) / zoomScale
    if (!ux.isFinite() || !uy.isFinite()) return null
    return ux to uy
}

/** Maps a viewport tap inside a (possibly zoomed/panned) ContentScale.Fit box to macOS global logical coordinates. */
fun mapTapToRemotePoint(
    tapX: Float,
    tapY: Float,
    boxW: Float,
    boxH: Float,
    screenW: Int,
    screenH: Int,
    originX: Int,
    originY: Int,
    zoomScale: Float = 1f,
    offsetX: Float = 0f,
    offsetY: Float = 0f,
): Pair<Int, Int>? {
    val unzoomed = invertZoomedViewportPoint(tapX, tapY, boxW, boxH, zoomScale, offsetX, offsetY) ?: return null
    val bounds = computeFittedBounds(boxW, boxH, screenW, screenH) ?: return null
    val (ux, uy) = unzoomed
    if (ux < bounds.padX || ux > bounds.padX + bounds.renderW || uy < bounds.padY || uy > bounds.padY + bounds.renderH) {
        return null
    }
    val relX = ((ux - bounds.padX) / bounds.renderW).coerceIn(0f, 1f)
    val relY = ((uy - bounds.padY) / bounds.renderH).coerceIn(0f, 1f)
    val px = (relX * screenW).toInt().coerceIn(0, screenW - 1)
    val py = (relY * screenH).toInt().coerceIn(0, screenH - 1)
    return Pair(originX + px, originY + py)
}

/** Clamps zoom translation so edges are reachable when zoomed in while never dragging the screen out of view. */
fun clampZoomOffset(
    offsetX: Float,
    offsetY: Float,
    boxW: Float,
    boxH: Float,
    zoomScale: Float,
    screenW: Int = 0,
    screenH: Int = 0,
): Pair<Float, Float> {
    if (!boxW.isFinite() || !boxH.isFinite() || boxW <= 0f || boxH <= 0f ||
        !zoomScale.isFinite() || zoomScale <= 1.01f ||
        !offsetX.isFinite() || !offsetY.isFinite()
    ) {
        return 0f to 0f
    }
    val fitted = if (screenW > 0 && screenH > 0) computeFittedBounds(boxW, boxH, screenW, screenH) else null
    val renderW = fitted?.renderW ?: boxW
    val renderH = fitted?.renderH ?: boxH
    val maxPanX = ((renderW * zoomScale - boxW) / 2f).coerceAtLeast(0f)
    val maxPanY = ((renderH * zoomScale - boxH) / 2f).coerceAtLeast(0f)
    return offsetX.coerceIn(-maxPanX, maxPanX) to offsetY.coerceIn(-maxPanY, maxPanY)
}

/**
 * Serializes all remote screen input commands on a single FIFO coroutine worker.
 * Coalesced touchpad deltas are flushed at [moveFlushIntervalMs] during pure drag,
 * and flushed immediately before any queued action so cursor movement never races clicks.
 */
class RemoteActionSerializer(
    private val scope: CoroutineScope,
    private val moveFlushIntervalMs: Long = 40L,
    private val onMoveFlush: suspend (dx: Int, dy: Int) -> Unit,
) {
    private data class QueuedAction(
        val onSuccess: (() -> Unit)?,
        val onError: ((Throwable) -> Unit)?,
        val block: suspend () -> Unit,
    )

    private val lock = Any()
    private val queue = ArrayDeque<QueuedAction>()
    private var pendingDx = 0f
    private var pendingDy = 0f
    private var lastMoveFlushAtMs = 0L
    private var worker: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    fun addMoveDelta(dx: Float, dy: Float) {
        if (!dx.isFinite() || !dy.isFinite()) return
        synchronized(lock) {
            pendingDx += dx
            pendingDy += dy
            ensureWorkerLocked()
            wake.trySend(Unit)
        }
    }

    fun enqueue(
        onSuccess: (() -> Unit)? = null,
        onError: ((Throwable) -> Unit)? = null,
        block: suspend () -> Unit,
    ) {
        synchronized(lock) {
            queue.addLast(QueuedAction(onSuccess, onError, block))
            ensureWorkerLocked()
            wake.trySend(Unit)
        }
    }

    fun clearPending() {
        synchronized(lock) {
            queue.clear()
            pendingDx = 0f
            pendingDy = 0f
            wake.trySend(Unit)
        }
    }

    private fun ensureWorkerLocked() {
        if (worker?.isActive == true) return
        worker = scope.launch {
            while (true) {
                var action: QueuedAction? = null
                var moveToFlush: Pair<Int, Int>? = null
                var waitMs = 0L

                synchronized(lock) {
                    val hasMove = abs(pendingDx) >= 1f || abs(pendingDy) >= 1f
                    if (queue.isNotEmpty()) {
                        if (hasMove) {
                            moveToFlush = takeWholeMoveLocked()
                        } else {
                            action = queue.removeFirst()
                        }
                    } else if (hasMove) {
                        val elapsed = currentTimeMs() - lastMoveFlushAtMs
                        if (lastMoveFlushAtMs == 0L || elapsed >= moveFlushIntervalMs) {
                            moveToFlush = takeWholeMoveLocked()
                        } else {
                            waitMs = (moveFlushIntervalMs - elapsed).coerceAtLeast(1L)
                            wake.tryReceive()
                        }
                    } else {
                        worker = null
                        return@launch
                    }
                }

                if (moveToFlush != null) {
                    val (mx, my) = moveToFlush
                    try {
                        onMoveFlush(mx, my)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Best-effort move delivery; keep processing subsequent input in order.
                    }
                } else if (action != null) {
                    val item = action
                    try {
                        item.block()
                        item.onSuccess?.invoke()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        item.onError?.invoke(t)
                    }
                } else if (waitMs > 0L) {
                    withTimeoutOrNull(waitMs) {
                        wake.receive()
                    }
                }
            }
        }
    }

    private fun takeWholeMoveLocked(): Pair<Int, Int>? {
        val ix = pendingDx.toInt()
        val iy = pendingDy.toInt()
        if (ix == 0 && iy == 0) return null
        pendingDx -= ix
        pendingDy -= iy
        lastMoveFlushAtMs = currentTimeMs()
        return ix to iy
    }

    private fun currentTimeMs(): Long = System.nanoTime() / 1_000_000L
}
