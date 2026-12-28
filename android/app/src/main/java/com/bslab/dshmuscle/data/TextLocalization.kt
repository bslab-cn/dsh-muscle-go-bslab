package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.PocketFailure
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 统一把后端 RPC / Rust 桥接 / 系统异常与英文状态文案翻译成自然、直白的中文。
 * 保证手机端界面不直接把生硬的英文报错原样甩给用户。
 */
object TextLocalization {

    private val CJK_REGEX = Regex("[\\u4e00-\\u9fff]")
    private val EXCEPTION_PREFIX_REGEX = Regex(
        "^(?:java\\.[\\w.]+|javax\\.[\\w.]+|android\\.[\\w.]+|kotlin\\.[\\w.]+|okhttp3\\.[\\w.]+)?(?:Exception|Error|Throwable)?\\s*:\\s*",
        RegexOption.IGNORE_CASE,
    )

    fun localizeThrowable(e: Throwable, fallback: String = "操作失败，请稍后重试"): String {
        return when (e) {
            is PocketFailure -> localizeError(e.message, e.code, fallback)
            is UnknownHostException -> "无法解析服务器地址，请检查网络或代理设置"
            is ConnectException -> "连接服务器被拒绝，请确认服务已启动且地址正确"
            is SocketTimeoutException -> "连接超时，请检查网络后重试"
            is SSLException -> "安全连接（TLS/证书）握手失败，请检查网络环境"
            is EOFException -> "连接被意外中断，请稍后重试"
            is SocketException -> "网络连接中断，请检查网络后重试"
            else -> localizeError(e.message, null, fallback)
        }
    }

    /** For failures of the phone itself: a system message in English says nothing to the person, [fallback] does. */
    fun localizeLocalFailure(e: Throwable, fallback: String): String =
        localizeThrowable(e, fallback).takeIf { CJK_REGEX.containsMatchIn(it) } ?: fallback

    fun localizeError(
        raw: String?,
        code: String? = null,
        fallback: String = "操作失败，请稍后重试",
        retryAfterMs: Long? = null,
    ): String {
        val cleaned = cleanWrapper(raw.orEmpty())
        val codeMapped = mapErrorCode(code.orEmpty(), cleaned, retryAfterMs)
        if (codeMapped != null) return codeMapped
        if (cleaned.isBlank()) return fallback
        return translateEnglishMessage(cleaned, retryAfterMs) ?: cleaned
    }

    internal fun formatRetryAfterZh(retryAfterMs: Long): String {
        val ms = retryAfterMs.coerceAtLeast(1L)
        return when {
            ms < 60_000L -> "${((ms + 999L) / 1_000L).coerceAtLeast(1L)} 秒"
            ms < 3_600_000L -> "${(ms + 59_999L) / 60_000L} 分钟"
            else -> {
                val hours = ms / 3_600_000L
                val minutes = (ms % 3_600_000L) / 60_000L
                if (minutes == 0L) "$hours 小时" else "$hours 小时 $minutes 分"
            }
        }
    }

    private fun formatRateLimitMessage(retryAfterMs: Long?): String = when {
        retryAfterMs != null && retryAfterMs >= 5 * 60_000L ->
            "当前模型窗口配额已达上限，约 ${formatRetryAfterZh(retryAfterMs)} 后恢复，可先切换其他模型"
        retryAfterMs != null && retryAfterMs > 0L ->
            "请求频率触发限流，请约 ${formatRetryAfterZh(retryAfterMs)} 后再试"
        else -> "请求频率触发限流，请稍后再试"
    }

    fun localizeDisconnectReason(reason: String?): String {
        val cleaned = cleanWrapper(reason.orEmpty())
        if (cleaned.isBlank()) return "连接已断开"
        val lower = cleaned.lowercase()
        if ("surrogate" in lower || "invalid remote message json" in lower) {
            return "消息数据包含异常字符，解析中断"
        }
        return translateEnglishMessage(cleaned) ?: cleaned
    }

    fun localizeCommandOutput(raw: String?, commandLine: String = ""): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        // 已经包含中文时直接保留
        if (CJK_REGEX.containsMatchIn(text)) return text
        val lower = text.lowercase()
        return when {
            "compaction started" in lower || "compacting" in lower -> "已开始压缩上下文"
            "compaction complete" in lower || "compacted" in lower -> "上下文压缩完成"
            "nothing to compact" in lower -> "当前上下文较短，暂无需压缩"
            "compaction is unavailable" in lower -> translateEnglishMessage(text) ?: text
            "cleared" in lower && "context" in lower -> "已清空当前上下文"
            "plan mode enabled" in lower || "entered plan mode" in lower -> "已开启 Plan 先规划模式"
            "plan mode disabled" in lower || "exited plan mode" in lower -> "已退出 Plan 模式"
            "switched to" in lower || "model set to" in lower -> "已切换模型"
            "no active turn" in lower -> "当前没有正在执行的回复"
            else -> translateEnglishMessage(text) ?: text
        }
    }

    fun localizePermissionPreset(value: String, name: String, description: String?): Pair<String, String?> {
        val key = value.lowercase().trim()
        val mapped = when (key) {
            "default", "ask", "prompt" -> "每次询问（默认）" to "写文件、跑命令等敏感操作前都会先征求你的批准"
            "accept-edits", "acceptedits", "auto-edit", "autoedit", "edit" -> "自动改文件" to "编辑工作区文件自动放行，执行终端命令仍会询问"
            "plan" -> "只读规划" to "仅允许查看与分析，不修改文件也不执行改动命令"
            "read-only", "readonly" -> "只读" to "只能看文件，不能改"
            "workspace-write" -> "工作区" to "只能改当前项目里的文件"
            "danger-full-access", "full-access" -> "完全访问" to "可以读写电脑上任何位置"
            "auto", "auto-approve", "autoapprove", "full-auto", "fullauto" -> "自动放行" to "常规工作区读写与命令自动执行，高危动作仍受限"
            "bypass", "bypass-permissions", "bypasspermissions", "danger", "yolo", "unrestricted" ->
                "完全放行（高风险）" to "跳过绝大多数权限确认，仅建议在受控环境使用"
            "dont-ask", "dontask" -> "静默拒绝未授权" to "不弹窗打扰，仅执行已明确授权的操作"
            else -> null
        }
        if (mapped != null) return mapped
        val localizedName = if (CJK_REGEX.containsMatchIn(name)) name else when (name.lowercase().trim()) {
            "default" -> "默认模式"
            "plan" -> "只读规划"
            "auto" -> "自动放行"
            "bypass" -> "完全放行"
            else -> name
        }
        val localizedDesc = description?.takeIf { it.isNotBlank() }?.let { d ->
            if (CJK_REGEX.containsMatchIn(d)) d else translateEnglishMessage(d) ?: d
        }
        return localizedName to localizedDesc
    }

    fun localizeSlashCommandDescription(name: String, rawDesc: String?): String? {
        val desc = rawDesc?.trim()
        if (!desc.isNullOrBlank() && CJK_REGEX.containsMatchIn(desc)) return desc
        val key = name.removePrefix("/").lowercase().trim()
        return when (key) {
            "compact" -> "压缩当前会话上下文，释放额度与窗口"
            "clear", "reset" -> "清空当前对话上下文"
            "plan" -> "切换先规划模式（只分析不直接改动）"
            "model" -> "查看或切换当前对话使用的模型"
            "status" -> "查看当前会话与引擎运行状态"
            "help" -> "查看可用斜杠命令说明"
            "cost", "usage" -> "查看本次会话的令牌消耗与费用"
            "fork" -> "从当前进度分叉出一个新会话"
            "rename" -> "重命名当前会话标题"
            "sandbox" -> "查看或切换文件沙箱权限策略"
            "permissions", "permission" -> "查看或切换操作审批权限模式"
            "skills", "skill" -> "查看已加载的专项技能"
            "mcp" -> "查看已连接的 MCP 工具服务状态"
            "resume" -> "恢复之前的会话进度"
            "stop", "cancel", "abort" -> "中止当前正在进行的回复"
            "memory" -> "查看或更新长期记忆设置"
            "review" -> "对当前代码改动执行审查"
            "diff" -> "查看当前工作区代码差异"
            "init" -> "初始化项目说明与协作配置"
            else -> desc?.let { translateEnglishMessage(it) ?: it }
        }
    }

    fun localizeTeammatePhase(phase: String): String = when (phase.lowercase().trim()) {
        "active" -> "运行中"
        "working", "running", "busy" -> "执行中"
        "waiting" -> "待命中"
        "idle", "ready" -> "空闲"
        "stopped", "paused" -> "已停止"
        "completed", "done" -> "已完成"
        "failed", "error" -> "已失败"
        "killed", "terminated" -> "已终止"
        "starting", "spawning" -> "启动中"
        "provisioning", "pending", "creating" -> "准备中"
        else -> phase
    }

    fun localizeEffort(effort: String): String = when (effort.lowercase().trim()) {
        "none", "off" -> "关闭"
        "minimal", "min" -> "极简"
        "low" -> "低"
        "medium", "med" -> "中"
        "high" -> "高"
        "xhigh", "very_high", "max" -> "极高"
        "auto" -> "自动"
        else -> effort
    }

    private fun cleanWrapper(raw: String): String {
        var s = raw.trim()
        if ("]: " in s && (s.startsWith("RPC") || s.startsWith("rpc") || s.contains("调用失败"))) {
            s = s.substringAfter("]: ").trim()
        }
        s = s.replace(EXCEPTION_PREFIX_REGEX, "").trim()
        return s
    }

    private fun mapErrorCode(code: String, cleaned: String, retryAfterMs: Long? = null): String? = when (code) {
        "AUTH_INVALID", "TOKEN_EXPIRED", "NOT_AUTHENTICATED", "UNAUTHORIZED" -> "登录已失效，请重新登录"
        "NETWORK_ERROR" -> "网络连不上服务器，请检查网络或切换节点"
        "TIMEOUT", "DEADLINE_EXCEEDED" -> "连接超时，请稍后重试"
        "HOST_OFFLINE" -> "电脑当前不在线，请确认电脑端 DSH 已开启"
        "HOST_FINGERPRINT_MISMATCH" -> "电脑身份指纹发生变化，已阻止连接以保护安全"
        "METHOD_NOT_ALLOWED" -> "电脑端远程插件不支持这个操作，请升级插件"
        "WORKSPACE_PATH_DENIED" -> localizeWorkspacePathDenied(cleaned)
        "INVALID_MESSAGE" -> {
            val inner = translateEnglishMessage(cleaned) ?: cleaned
            if (inner.isBlank()) "电脑拒绝了这个请求" else "电脑拒绝了这个请求：$inner"
        }
        "RATE_LIMIT", "RATE_LIMITED", "TOO_MANY_REQUESTS" -> formatRateLimitMessage(retryAfterMs)
        "QUOTA_EXCEEDED", "INSUFFICIENT_QUOTA" -> "当前模型额度已用尽，请切换其他模型或稍后再试"
        "COMPACTION_UNAVAILABLE" -> "当前无法压缩上下文：已有压缩任务在进行中，或助手尚未空闲"
        "SESSION_NOT_FOUND" -> "找不到这个会话，可能已被删除，请刷新列表"
        "SESSION_BUSY" -> "当前会话正在忙，请等本轮完成后再操作"
        "workspace/name-conflict" -> "已经有同名的工作区了，换个名字"
        "workspace/invalid-path" -> "这个路径不能用作工作区（不存在或不是文件夹）"
        "workspace/not-found" -> "这个工作区已经不在了，请刷新列表"
        "workspace/sessions-active" -> "该工作区内有正在运行的会话，请先等待完成或停止后再归档"
        "workspace/move-invalid" -> "工作区位置调整无效，请刷新列表后重试"
        "directory-picker/unreadable" -> "读取不了这个文件夹"
        "directory-picker/unavailable" -> "电脑端不支持在手机上浏览文件夹"
        "directory-picker/exists" -> "这里已经有同名文件夹了"
        "directory-picker/create-failed" -> "新建文件夹失败"
        "workspace-file/not-text" -> "这是二进制文件，暂不支持直接预览"
        "workspace-file/too-large" -> "文件过大，超过单次预览限制"
        "workspace-file/not-found" -> "找不到这个文件，可能已被移动或删除"
        else -> when {
            code.endsWith("_WORKSPACE_PATH_DENIED") -> localizeWorkspacePathDenied(cleaned)
            else -> null
        }
    }

    private fun localizeWorkspacePathDenied(cleaned: String): String {
        if (cleaned.isNotBlank() && CJK_REGEX.containsMatchIn(cleaned)) return cleaned
        val lower = cleaned.lowercase()
        return when {
            "symlink" in lower || "symbolic link" in lower ->
                "该路径包含软链接（符号链接），电脑端安全策略禁止远程读取"
            "protected" in lower ->
                "该路径属于电脑受保护目录（如 .dsh 或系统目录），禁止远程读取"
            "not a regular file" in lower ->
                "该路径不是普通文件，无法直接读取"
            else -> "这个文件夹不在电脑允许远程访问的范围内"
        }
    }

    private fun translateEnglishMessage(text: String, retryAfterMs: Long? = null): String? {
        if (CJK_REGEX.containsMatchIn(text)) return null
        val lower = text.lowercase()
        return when {
            // Compaction / 上下文压缩
            "compaction is unavailable" in lower && ("active compaction" in lower || "not idle" in lower) ->
                "当前无法压缩上下文：已有压缩任务在进行中，或助手尚未空闲，请稍后再试"
            "active compaction" in lower ->
                "已有上下文压缩正在进行中，请稍候"
            "nothing to compact" in lower || "too short to compact" in lower ->
                "当前对话较短，暂无需压缩上下文"
            "compaction failed" in lower ->
                "上下文压缩失败，请稍后重试"
            "agent is not idle" in lower || "not idle" in lower ->
                "助手当前正在忙，请等待本轮回复完成后再试"

            // 会话 / 轮次 / 模型 / 额度
            "session not found" in lower || "unknown session" in lower ->
                "找不到对应会话，可能已被关闭或移除"
            "turn already active" in lower || "already running" in lower ->
                "当前已有任务正在执行，请稍候"
            "no active turn" in lower ->
                "当前没有正在进行的回复"
            "context length" in lower || "context window" in lower || "maximum context" in lower || "too many tokens" in lower ->
                "上下文已超出模型长度上限，建议压缩上下文或新开会话"
            "rate limit" in lower || "too many requests" in lower || "429" in lower ->
                formatRateLimitMessage(retryAfterMs)
            "quota" in lower && ("exceed" in lower || "exhaust" in lower || "insufficient" in lower || "limit" in lower) ->
                "当前模型额度已用尽，请切换其他模型或稍后再试"
            "overloaded" in lower || "capacity" in lower || "temporarily unavailable" in lower || "503" in lower ->
                "模型服务当前繁忙，请稍后重试"
            "model not found" in lower || "unknown model" in lower ->
                "所选模型当前不可用，请换一个模型"
            "invalid api key" in lower || "authentication failed" in lower || "unauthorized" in lower || "401" in lower ->
                "身份认证失败或登录已过期，请检查登录状态"
            "forbidden" in lower || "403" in lower ->
                "没有访问权限，请求已被拒绝"
            "bad gateway" in lower || "502" in lower ->
                "中继网关暂时异常（502），请稍后重试"
            "gateway timeout" in lower || "504" in lower ->
                "中继网关响应超时（504），请稍后重试"
            "internal server error" in lower || "500" in lower ->
                "服务端内部异常（500），请稍后重试"

            // 网络 / 连接 / 流
            "connection refused" in lower || "failed to connect" in lower ->
                "无法连接到服务器，请确认网络与服务端运行正常"
            "connection reset" in lower || "broken pipe" in lower || "connection closed" in lower ->
                "网络连接已重置，正在等待恢复"
            "unable to resolve host" in lower || "unknown host" in lower || "dns" in lower ->
                "无法解析服务器域名，请检查网络或代理"
            "timed out" in lower || "timeout" in lower ->
                "请求超时，请检查网络后重试"
            "ssl" in lower || "tls" in lower || "certificate" in lower || "handshake" in lower ->
                "安全连接校验失败，请检查网络或证书配置"
            "host offline" in lower || "peer offline" in lower || "host disconnected" in lower ->
                "电脑端已离线，请确认电脑未休眠且 DSH 正在运行"
            "not connected" in lower || "disconnected" in lower ->
                "尚未连接到电脑端，请先等待重连"
            "stream closed" in lower || "channel closed" in lower ->
                "实时数据流已关闭，将自动重新同步"
            "websocket" in lower ->
                "实时长连接异常，请稍候自动重连"

            // 权限 / 文件 / 路径 / 命令
            "permission denied" in lower || "access denied" in lower || "operation not permitted" in lower ->
                "没有权限执行该操作"
            "no such file" in lower || "file not found" in lower || "enoent" in lower ->
                "找不到目标文件或目录"
            "already exists" in lower || "eexist" in lower ->
                "目标文件或名称已存在"
            "is a directory" in lower || "eisdir" in lower ->
                "目标是文件夹，无法按普通文件打开"
            "not a directory" in lower || "enotdir" in lower ->
                "目标路径不是文件夹"
            "outside workspace" in lower || "path denied" in lower ->
                "目标路径超出工作区允许范围"
            "too large" in lower || "payload too large" in lower || "413" in lower ->
                "文件或内容过大，超出传输限制"
            "unknown command" in lower || "command not found" in lower ->
                "不支持该命令或电脑端未注册此命令"
            "invalid argument" in lower || "invalid param" in lower || "bad request" in lower || "400" in lower ->
                "请求参数无效，请检查后重试"
            "not supported" in lower || "unsupported" in lower || "not implemented" in lower ->
                "电脑端暂不支持此功能，请更新电脑端 DSH"
            "aborted" in lower || "cancelled" in lower || "canceled" in lower ->
                "操作已取消"
            "not found" in lower || "404" in lower ->
                "未找到请求的资源"
            else -> null
        }
    }
}
