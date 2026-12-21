package com.bslab.dshmuscle.data

import android.util.Base64
import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import org.json.JSONObject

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

/** Maps a viewport tap inside a ContentScale.Fit box to macOS global logical coordinates. */
fun mapTapToRemotePoint(
    tapX: Float,
    tapY: Float,
    boxW: Float,
    boxH: Float,
    screenW: Int,
    screenH: Int,
    originX: Int,
    originY: Int,
): Pair<Int, Int>? {
    if (boxW <= 0f || boxH <= 0f || screenW <= 0 || screenH <= 0) return null
    val imgAspect = screenW.toFloat() / screenH.toFloat()
    val boxAspect = boxW / boxH
    val renderW: Float
    val renderH: Float
    val padX: Float
    val padY: Float
    if (boxAspect > imgAspect) {
        renderH = boxH
        renderW = renderH * imgAspect
        padX = (boxW - renderW) / 2f
        padY = 0f
    } else {
        renderW = boxW
        renderH = renderW / imgAspect
        padX = 0f
        padY = (boxH - renderH) / 2f
    }
    if (tapX < padX || tapX > padX + renderW || tapY < padY || tapY > padY + renderH) return null
    val relX = ((tapX - padX) / renderW).coerceIn(0f, 1f)
    val relY = ((tapY - padY) / renderH).coerceIn(0f, 1f)
    return Pair(originX + (relX * screenW).toInt(), originY + (relY * screenH).toInt())
}
