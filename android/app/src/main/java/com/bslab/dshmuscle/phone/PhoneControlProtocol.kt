package com.bslab.dshmuscle.phone

import org.json.JSONArray
import org.json.JSONObject

/** 电脑端下发的一条指令。 */
data class PhoneCommand(val id: String, val type: String, val payload: JSONObject)

sealed class PollResponse {
    /** 暂无指令。 */
    object Idle : PollResponse()
    data class Command(val command: PhoneCommand) : PollResponse()
    data class Failure(val message: String) : PollResponse()
}

data class PhoneDeviceInfo(
    val model: String,
    val sdk: Int,
    val accessibilityEnabled: Boolean,
    val controlEnabled: Boolean,
    val emergencyStopped: Boolean,
    val currentPackage: String?,
)

/** /phone-bridge 协议的纯 Kotlin 编解码与隐私过滤，可直接单测。 */
object PhoneControlProtocol {
    const val COMMAND_PREFIX = "/phone-bridge "
    const val PASSWORD_PLACEHOLDER = "[PASSWORD]"
    const val DEFAULT_MAX_NODES = 180
    const val HARD_MAX_NODES = 400
    const val DEFAULT_POLL_TIMEOUT_MS = 8000
    const val MAX_RESULT_BYTES = 12_000
    const val MAX_SCREENSHOT_RESULT_BYTES = 260_000
    /** ds-harness-remote 对 commands/execute.line 有 2048 字符硬上限，单条命令严控 <= 1850 字符。 */
    const val MAX_SINGLE_COMMAND_CHARS = 1_850
    const val RESULT_CHUNK_RAW_CHARS = 1_250

    fun buildPoll(device: PhoneDeviceInfo, timeoutMs: Int = DEFAULT_POLL_TIMEOUT_MS): String =
        COMMAND_PREFIX + JSONObject()
            .put("action", "poll")
            .put(
                "device",
                JSONObject()
                    .put("model", device.model)
                    .put("sdk", device.sdk)
                    .put("accessibilityEnabled", device.accessibilityEnabled)
                    .put("controlEnabled", device.controlEnabled)
                    .put("emergencyStopped", device.emergencyStopped)
                    .put("currentPackage", device.currentPackage ?: JSONObject.NULL),
            )
            .put("timeoutMs", timeoutMs)
            .toString()

    fun buildResult(id: String, ok: Boolean, data: JSONObject? = null, error: String? = null): String =
        COMMAND_PREFIX + JSONObject()
            .put("action", "result")
            .put("id", id)
            .put("ok", ok)
            .put("data", data ?: JSONObject.NULL)
            .put("error", error ?: JSONObject.NULL)
            .toString()

    fun buildResultAttachment(id: String): String =
        COMMAND_PREFIX + JSONObject()
            .put("action", "result_attachment")
            .put("id", id)
            .toString()

    /** 返回去前缀的纯安全结果 JSON，供 fileUploads/upload 单次整包直传（绕过 2048 字符分片）。 */
    fun buildRawResultPayload(
        id: String,
        ok: Boolean,
        data: JSONObject? = null,
        error: String? = null,
        maxBytes: Int = MAX_RESULT_BYTES,
    ): String = buildSafeResult(id, ok, data, error, maxBytes).removePrefix(COMMAND_PREFIX)

    /** 清洗孤立 UTF-16 代理对与控制字符，避免第三方 App 文本触发远程 RPC INVALID_MESSAGE。 */
    fun sanitizeUtf16(input: String): String {
        if (input.isEmpty()) return input
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                Character.isHighSurrogate(ch) -> {
                    if (i + 1 < input.length && Character.isLowSurrogate(input[i + 1])) {
                        sb.append(ch).append(input[i + 1])
                        i += 2
                    } else {
                        i++
                    }
                }
                Character.isLowSurrogate(ch) -> i++
                ch < ' ' && ch != '\t' -> {
                    sb.append(' ')
                    i++
                }
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        return sb.toString()
    }

    /** 安全构造结果回执：清洗非法字符并在超过上限时自动压缩控件树，防止 commands/execute 拒单。 */
    fun buildSafeResult(
        id: String,
        ok: Boolean,
        data: JSONObject? = null,
        error: String? = null,
        maxBytes: Int = MAX_RESULT_BYTES,
    ): String {
        val cleanErr = error?.let { sanitizeUtf16(it).take(300) }
        val hasShot = data != null && (
            !data.optString("screenshotBase64").isNullOrEmpty() ||
                !data.optJSONObject("observation")?.optString("screenshotBase64").isNullOrEmpty()
            )
        val effectiveMaxBytes = if (hasShot && maxBytes == MAX_RESULT_BYTES) MAX_SCREENSHOT_RESULT_BYTES else maxBytes
        val raw = sanitizeUtf16(buildResult(id, ok, data, cleanErr))
        if (raw.toByteArray(Charsets.UTF_8).size <= effectiveMaxBytes || data == null) return raw

        val trimmed = JSONObject(data.toString())
        val obs = trimmed.optJSONObject("observation")
        val targetHolder = obs ?: trimmed
        val nodes = targetHolder.optJSONArray("nodes")
        if (nodes != null && nodes.length() > 0) {
            var keep = minOf(nodes.length(), if (hasShot) 60 else 100)
            while (keep >= 0) {
                val arr = JSONArray()
                for (i in 0 until keep) {
                    val n = nodes.optJSONObject(i) ?: continue
                    val compact = JSONObject().put("id", n.optString("id"))
                    val t = sanitizeUtf16(n.optString("text")).take(72)
                    val d = sanitizeUtf16(n.optString("contentDescription")).take(48)
                    val vid = n.optString("viewId").substringAfterLast('/')
                    if (t.isNotEmpty()) compact.put("t", t)
                    if (d.isNotEmpty()) compact.put("d", d)
                    if (vid.isNotEmpty()) compact.put("vid", vid)
                    val flags = buildString {
                        if (n.optBoolean("clickable")) append('c')
                        if (n.optBoolean("editable")) append('e')
                        if (n.optBoolean("scrollable")) append('s')
                        if (n.optBoolean("checkable")) append('k')
                    }
                    if (flags.isNotEmpty()) compact.put("f", flags)
                    if (n.optBoolean("checked") || n.optBoolean("selected")) compact.put("checked", true)
                    n.optString("role").takeIf { it.isNotBlank() }?.let { compact.put("role", it) }
                    n.optJSONArray("bounds")?.let { compact.put("b", it) }
                    arr.put(compact)
                }
                targetHolder.put("nodes", arr)
                targetHolder.put("truncated", keep < nodes.length() || targetHolder.optBoolean("truncated", false))
                val candidate = sanitizeUtf16(buildResult(id, ok, trimmed, cleanErr))
                if (candidate.toByteArray(Charsets.UTF_8).size <= effectiveMaxBytes) return candidate
                if (keep == 0) break
                keep = (keep * 3) / 4
                if (keep == arr.length()) keep--
            }
        }
        // Final minimal fallback without observation
        val minimal = JSONObject()
        for (k in listOf("action", "done", "package", "closedPackage", "skipped", "stopped", "error", "screenshotBase64", "screenshotMime")) {
            if (trimmed.has(k)) minimal.put(k, trimmed.opt(k))
        }
        val minWithShot = sanitizeUtf16(buildResult(id, ok, minimal, cleanErr))
        if (minWithShot.toByteArray(Charsets.UTF_8).size <= effectiveMaxBytes) return minWithShot
        minimal.remove("screenshotBase64")
        minimal.remove("screenshotMime")
        return sanitizeUtf16(buildResult(id, ok, minimal, cleanErr))
    }

    /**
     * 生成一条或多条严格 <= 2048 字符的回执命令：
     * - 小结果直接返回单条 /phone-bridge {"action":"result",...}；
     * - 大控件树或带屏幕截图的结果自动拆分为若干 /phone-bridge {"action":"result_chunk",...}，
     *   每条命令长度严格低于 ds-harness-remote 的 2048 字符硬上限，电脑端无损重组！
     */
    fun buildChunkedSafeResults(
        id: String,
        ok: Boolean,
        data: JSONObject? = null,
        error: String? = null,
        maxBytes: Int = MAX_RESULT_BYTES,
        maxSingleChars: Int = MAX_SINGLE_COMMAND_CHARS,
    ): List<String> {
        val fullCmd = buildSafeResult(id, ok, data, error, maxBytes)
        if (fullCmd.length <= maxSingleChars) return listOf(fullCmd)

        val payloadJson = fullCmd.removePrefix(COMMAND_PREFIX)
        val rawParts = ArrayList<String>()
        var offset = 0
        while (offset < payloadJson.length) {
            var end = minOf(offset + RESULT_CHUNK_RAW_CHARS, payloadJson.length)
            // 避免把 UTF-16 合法代理对从中间劈开
            if (end < payloadJson.length && Character.isHighSurrogate(payloadJson[end - 1])) {
                end--
            }
            // JSONObject.quote 会转义引号/反斜杠导致膨胀，动态收缩确保最终整行严格 <= maxSingleChars
            var slice = payloadJson.substring(offset, end)
            while (slice.length > 64) {
                val testLine = COMMAND_PREFIX + JSONObject()
                    .put("action", "result_chunk")
                    .put("id", id)
                    .put("seq", 999)
                    .put("total", 999)
                    .put("part", slice)
                    .toString()
                if (testLine.length <= maxSingleChars) break
                val shrink = (slice.length * 3) / 4
                var cut = shrink.coerceAtLeast(64)
                if (cut < slice.length && Character.isHighSurrogate(slice[cut - 1])) cut--
                slice = slice.substring(0, cut)
            }
            rawParts.add(slice)
            offset += slice.length
        }
        val total = rawParts.size
        return rawParts.mapIndexed { seq, part ->
            COMMAND_PREFIX + JSONObject()
                .put("action", "result_chunk")
                .put("id", id)
                .put("seq", seq)
                .put("total", total)
                .put("part", part)
                .toString()
        }
    }

    fun buildCancelTask(reason: String = "overlay_stop"): String =
        COMMAND_PREFIX + JSONObject().put("action", "cancel_task").put("reason", reason).toString()

    fun buildEmergencyStop(reason: String = "user"): String =
        COMMAND_PREFIX + JSONObject().put("action", "emergency_stop").put("reason", reason).toString()

    fun buildVoiceTask(
        text: String,
        currentPackage: String? = null,
        autoResume: Boolean = true,
        requestId: String? = null,
    ): String =
        COMMAND_PREFIX + JSONObject()
            .put("action", "voice_task")
            .put("text", text)
            .put("currentPackage", currentPackage ?: JSONObject.NULL)
            .put("autoResume", autoResume)
            .apply { if (!requestId.isNullOrBlank()) put("requestId", requestId) }
            .toString()

    fun parseVoiceTaskResponse(raw: String?): Result<String> {
        if (raw.isNullOrBlank()) return Result.failure(IllegalStateException("电脑端未返回响应"))
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return Result.failure(IllegalStateException("电脑端返回格式异常"))
        val obj = try {
            JSONObject(raw.substring(start, end + 1))
        } catch (_: Exception) {
            return Result.failure(IllegalStateException("电脑端返回无法解析"))
        }
        if (obj.optBoolean("ok", false)) {
            val route = obj.optJSONObject("route")
            val model = route?.optString("model").orEmpty()
            return Result.success(model)
        }
        val err = obj.optString("error").ifBlank { "极速控机启动失败" }
        val friendly = when {
            err.contains("unknown action", ignoreCase = true) -> "请先重启电脑端 DSH 生效"
            err.contains("emergency stop", ignoreCase = true) -> "此前已急停，请再说一次自动恢复"
            err.contains("llm", ignoreCase = true) -> "电脑端模型服务未就绪"
            else -> err
        }
        return Result.failure(IllegalStateException(friendly))
    }

    /** 将异常中可能夹带的原始桥接 JSON 错误转为可读中文，避免悬浮球吐出 ok false 原始文本。 */
    fun friendlyErrorFromThrowable(e: Throwable, fallback: String = "派发失败"): String {
        val msg = e.message.orEmpty()
        if (msg.contains('{') && msg.contains("\"ok\"")) {
            parseVoiceTaskResponse(msg).exceptionOrNull()?.message?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return msg.ifBlank { fallback }
    }

    /** 宿主输出可能夹带说明文字，取第一个 `{` 到最后一个 `}`。 */
    fun parsePollResponse(raw: String?): PollResponse {
        if (raw.isNullOrBlank()) return PollResponse.Idle
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return PollResponse.Failure("响应不是 JSON")
        val obj = try {
            JSONObject(raw.substring(start, end + 1))
        } catch (e: Exception) {
            return PollResponse.Failure("响应 JSON 无法解析")
        }
        if (!obj.optBoolean("ok", false)) {
            return PollResponse.Failure(obj.optString("error").ifBlank { "电脑端返回失败" })
        }
        val cmd = obj.optJSONObject("command") ?: return PollResponse.Idle
        val id = cmd.optString("id")
        val type = cmd.optString("type")
        if (id.isBlank() || type.isBlank()) return PollResponse.Failure("指令缺少 id 或 type")
        return PollResponse.Command(PhoneCommand(id, type, cmd.optJSONObject("payload") ?: JSONObject()))
    }

    // ---- 隐私过滤 ----

    /** 密码节点一律替换占位符，原文不外传。 */
    fun safeText(isPassword: Boolean, text: CharSequence?): String? =
        if (isPassword) PASSWORD_PLACEHOLDER else text?.toString()?.takeIf { it.isNotEmpty() }

    /** 压缩体积：无文字、无描述、不可交互的空容器不回传（密码节点始终保留占位）。 */
    fun shouldKeepNode(
        text: CharSequence?,
        contentDescription: CharSequence?,
        clickable: Boolean,
        editable: Boolean,
        scrollable: Boolean,
        isPassword: Boolean,
        checkable: Boolean = false,
    ): Boolean {
        if (isPassword) return true
        return !text.isNullOrEmpty() || !contentDescription.isNullOrEmpty() || clickable || editable || scrollable || checkable
    }

    fun clampMaxNodes(requested: Int?): Int =
        (requested ?: DEFAULT_MAX_NODES).coerceIn(1, HARD_MAX_NODES)

    fun shortClassName(className: CharSequence?): String =
        className?.toString()?.substringAfterLast('.').orEmpty()

    /** 将可点击列表卡片内的多个可见子文本去重并拼接为简洁摘要，供 AI 一眼识别列表条目。 */
    fun aggregateCardLabels(parts: List<String>, maxLen: Int = 96): String {
        if (parts.isEmpty() || maxLen <= 0) return ""
        val seen = LinkedHashSet<String>()
        for (raw in parts) {
            val clean = sanitizeUtf16(raw).replace(Regex("\\s+"), " ").trim()
            if (clean.isNotEmpty()) seen.add(clean)
        }
        if (seen.isEmpty()) return ""
        val sb = StringBuilder()
        for (item in seen) {
            val sep = if (sb.isEmpty()) "" else " | "
            if (sb.length + sep.length >= maxLen) break
            sb.append(sep)
            val remaining = maxLen - sb.length
            if (item.length <= remaining) {
                sb.append(item)
            } else {
                sb.append(item.take(remaining))
                break
            }
        }
        return sb.toString()
    }

    private val MEANINGFUL_VIEW_ID_TOKENS = listOf(
        "back", "close", "skip", "cancel", "search", "send", "done", "ok", "confirm",
        "more", "menu", "add", "new", "main", "clone", "tab", "home", "clear", "delete",
    )

    fun isMeaningfulViewId(viewId: String?): Boolean {
        if (viewId.isNullOrBlank()) return false
        val tail = viewId.substringAfterLast('/').lowercase()
        return MEANINGFUL_VIEW_ID_TOKENS.any { tail.contains(it) }
    }

    private val SEARCH_VIEW_ID_TOKENS = listOf("search", "query", "keyword", "et_input")
    private val SEARCH_TEXT_TOKENS = listOf("搜索", "搜一搜", "查找", "扫一扫", "拍照", "相机")
    private val MAINSTREAM_SEARCH_BAR_PACKAGES = setOf(
        "com.jingdong.app.mall",
        "com.taobao.taobao",
        "com.xunmeng.pinduoduo",
        "com.sankuai.meituan",
        "com.sankuai.meituan.takeoutnew",
        "com.ss.android.ugc.aweme",
        "com.xingin.xhs",
        "tv.danmaku.bili",
        "com.sina.weibo",
        "com.autonavi.minimap",
        "com.baidu.BaiduMap",
        "com.hexin.plat.android",
        "com.eastmoney.android.berlin",
    )

    private val FORM_CONTROL_CLASS_TOKENS = listOf(
        "CheckBox", "RadioButton", "Switch", "ToggleButton", "EditText", "Spinner", "CompoundButton",
    )
    private val FORM_OPTION_EXACT_LABELS = setOf(
        "是", "否", "无", "有", "男", "女", "正常", "异常", "跳过", "暂不填写",
        "无过敏", "无过敏史", "已确诊", "复诊", "首诊", "2型糖尿病", "1型糖尿病",
        "高血压", "高血脂", "同意", "不同意", "下一步", "提交问诊", "免费开方",
    )

    fun inferSemanticRole(
        packageName: String?,
        className: CharSequence?,
        text: CharSequence?,
        contentDescription: CharSequence?,
        viewId: String?,
        clickable: Boolean,
        editable: Boolean,
        checkable: Boolean,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        screenW: Int,
        screenH: Int,
        subtreeHint: String = "",
    ): String? {
        if (screenW <= 0 || screenH <= 0) return null
        val w = right - left
        val h = bottom - top
        val ownText = text?.toString()?.trim().orEmpty()
        val ownDesc = contentDescription?.toString()?.trim().orEmpty()

        // 顶部伪搜索栏识别
        if ((editable || clickable) &&
            top >= 0 && bottom <= (screenH * 22) / 100 && top <= (screenH * 16) / 100 &&
            w >= (screenW * 42) / 100 && h in ((screenH * 22) / 1000)..((screenH * 88) / 1000)
        ) {
            val vidLower = viewId?.lowercase().orEmpty()
            val idHit = SEARCH_VIEW_ID_TOKENS.any { vidLower.contains(it) }
            val combined = "$ownText $ownDesc $subtreeHint"
            val textHit = SEARCH_TEXT_TOKENS.any { combined.contains(it) }
            val pkgHit = !packageName.isNullOrBlank() &&
                packageName in MAINSTREAM_SEARCH_BAR_PACKAGES &&
                left <= (screenW * 35) / 100 &&
                right >= (screenW * 65) / 100 &&
                h <= (screenH * 85) / 1000
            if (idHit || textHit || pkgHit) return "搜索框"
        }

        // 无文字左上角返回/关闭图标识别
        if (clickable && !editable && ownText.isEmpty() && ownDesc.isEmpty() &&
            right <= (screenW * 20) / 100 && top <= (screenH * 14) / 100 &&
            w in 16..((screenW * 16) / 100) && h in 16..((screenH * 10) / 100)
        ) {
            return "左上角返回"
        }

        return null
    }

    fun looksLikeFormOptionOrControl(
        className: CharSequence?,
        text: CharSequence?,
        contentDescription: CharSequence?,
        checkable: Boolean,
    ): Boolean {
        if (checkable) return true
        val cls = className?.toString().orEmpty()
        if (cls.isNotEmpty() && FORM_CONTROL_CLASS_TOKENS.any { cls.contains(it, ignoreCase = true) }) {
            return true
        }
        for (raw in listOf(text, contentDescription)) {
            val clean = raw?.toString()?.replace(Regex("\\s+"), "").orEmpty()
            if (clean.isEmpty()) continue
            if (clean in FORM_OPTION_EXACT_LABELS) return true
            if (clean.startsWith("我已阅读") || clean.startsWith("已阅读并同意")) return true
        }
        return false
    }

    fun buildNode(
        index: Int,
        className: CharSequence?,
        text: CharSequence?,
        contentDescription: CharSequence?,
        viewId: String?,
        clickable: Boolean,
        editable: Boolean,
        scrollable: Boolean,
        enabled: Boolean,
        isPassword: Boolean,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        checkable: Boolean = false,
        checked: Boolean = false,
        selected: Boolean = false,
        role: String? = null,
    ): JSONObject = JSONObject()
        .put("id", "n$index")
        .put("className", shortClassName(className))
        .put("text", safeText(isPassword, text) ?: "")
        .put("contentDescription", if (isPassword) "" else contentDescription?.toString().orEmpty())
        .put("viewId", viewId.orEmpty())
        .put("clickable", clickable)
        .put("editable", editable)
        .put("scrollable", scrollable)
        .put("enabled", enabled)
        .put("bounds", JSONArray().put(left).put(top).put(right).put(bottom))
        .apply {
            if (checkable) put("checkable", true)
            if (checked || selected) put("checked", true)
            if (!role.isNullOrBlank()) put("role", role)
        }
}
