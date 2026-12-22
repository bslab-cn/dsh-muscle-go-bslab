package com.bslab.dshmuscle.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Immutable snapshot captured when the user initiates a Markdown conversation export. */
data class ConversationExportSnapshot(
    val hostId: String,
    val linkEpoch: Long,
    val sessionEpoch: Long,
    val sessionId: String,
    val sessionTitle: String,
    val throughSeq: Long,
    val suggestedFileName: String,
    val startedAtMs: Long = System.currentTimeMillis(),
)

/** Raised when conversation export fails integrity, completeness, empty-data, or IO checks. */
class ConversationExportException(
    message: String,
    val retryable: Boolean = false,
    val isEmpty: Boolean = false,
) : IOException(message)

enum class ExportedRole(val label: String) {
    User("用户"),
    Assistant("助手"),
}

data class ExportedAttachment(
    val typeLabel: String,
    val name: String?,
    val mediaType: String?,
) {
    fun formatBullet(): String = buildString {
        append("- [")
        append(typeLabel)
        append(']')
        if (!name.isNullOrBlank()) {
            append(' ')
            append(name)
        }
        if (!mediaType.isNullOrBlank()) {
            append(" (")
            append(mediaType)
            append(')')
        }
    }
}

data class ExportedMessage(
    val seq: Long,
    val role: ExportedRole,
    val timeMs: Long,
    val text: String,
    val attachments: List<ExportedAttachment> = emptyList(),
    val interrupted: Boolean = false,
)

data class ExportedConversation(
    val markdown: String,
    val messageCount: Int,
    val eventCount: Int,
    val pagesLoaded: Int,
)

data class ConversationExportProgress(
    val pagesLoaded: Int,
    val eventsLoaded: Int,
    val earliestSeq: Long?,
)

/**
 * Pure, testable full-conversation Markdown exporter backed by `session/page`.
 *
 * Guarantees:
 * - Freezes upper bound at [ConversationExportSnapshot.throughSeq] and pages backward
 *   strictly until `hasMore == false`.
 * - Deduplicates by `seq`, sorts strictly ascending, and rejects missing/negative `seq`,
 *   empty pages with `hasMore == true`, non-advancing cursors, `hasMore == true` at `seq == 0`,
 *   and exceeding [DEFAULT_MAX_PAGES].
 * - Retries transient page errors with bounded backoff; never returns partial content as success.
 * - Re-checks [isStillValid] before every page fetch and propagates [CancellationException].
 * - Exports only confirmed user/assistant text (preserving original Markdown and code fences)
 *   and safe attachment names/types without internal reasoning, tool logs, private paths, or raw data.
 */
object ConversationMarkdownExporter {
    const val DEFAULT_PAGE_SIZE = 100
    const val DEFAULT_MAX_PAGES = 500
    const val DEFAULT_MAX_RETRIES_PER_PAGE = 2
    private const val MAX_FILE_BASE_CHARS = 60
    private const val MAX_ATTACHMENT_NAME_CHARS = 120

    private val FORBIDDEN_FILE_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F\u007F]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val CLEAN_MIME_REGEX = Regex("""^[a-z0-9][a-z0-9.+-]*/[a-z0-9][a-z0-9.+-]*$""", RegexOption.IGNORE_CASE)
    private val WINDOWS_RESERVED_NAMES = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    )
    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "svg", "heic", "heif")
    private val AUDIO_EXTENSIONS = setOf("wav", "mp3", "m4a", "aac", "ogg", "opus", "flac", "amr", "3gp")
    private val VIDEO_EXTENSIONS = setOf("mp4", "mov", "webm", "mkv", "m4v", "avi")

    suspend fun export(
        sessionId: String,
        sessionTitle: String,
        throughSeq: Long,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        maxPages: Int = DEFAULT_MAX_PAGES,
        maxRetriesPerPage: Int = DEFAULT_MAX_RETRIES_PER_PAGE,
        retryDelayMs: (Int) -> Long = { attempt -> 400L * attempt },
        exportedAtMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        isStillValid: () -> Boolean = { true },
        fetchPage: suspend (throughSeq: Long, beforeSeq: Long, maxMessages: Int) -> HistoryPage,
        onProgress: (ConversationExportProgress) -> Unit = {},
    ): ExportedConversation {
        val loaded = loadAllEvents(
            sessionId = sessionId,
            throughSeq = throughSeq,
            pageSize = pageSize,
            maxPages = maxPages,
            maxRetriesPerPage = maxRetriesPerPage,
            retryDelayMs = retryDelayMs,
            isStillValid = isStillValid,
            fetchPage = fetchPage,
            onProgress = onProgress,
        )
        val messages = extractMessages(loaded.events)
        if (messages.isEmpty()) {
            throw ConversationExportException("当前会话暂无可导出的已确认对话文字", isEmpty = true)
        }
        val markdown = renderMarkdown(
            title = sessionTitle,
            messages = messages,
            exportedAtMs = exportedAtMs,
            timeZone = timeZone,
        )
        return ExportedConversation(
            markdown = markdown,
            messageCount = messages.size,
            eventCount = loaded.events.size,
            pagesLoaded = loaded.pagesLoaded,
        )
    }

    data class LoadedHistory(
        val events: List<JSONObject>,
        val pagesLoaded: Int,
    )

    suspend fun loadAllEvents(
        sessionId: String,
        throughSeq: Long,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        maxPages: Int = DEFAULT_MAX_PAGES,
        maxRetriesPerPage: Int = DEFAULT_MAX_RETRIES_PER_PAGE,
        retryDelayMs: (Int) -> Long = { attempt -> 400L * attempt },
        isStillValid: () -> Boolean = { true },
        fetchPage: suspend (throughSeq: Long, beforeSeq: Long, maxMessages: Int) -> HistoryPage,
        onProgress: (ConversationExportProgress) -> Unit = {},
    ): LoadedHistory {
        if (sessionId.isBlank()) {
            throw ConversationExportException("会话标识无效，无法导出")
        }
        if (throughSeq < 0L) {
            throw ConversationExportException("当前会话暂无已确认的对话内容可导出", isEmpty = true)
        }
        if (throughSeq == Long.MAX_VALUE) {
            throw ConversationExportException("会话序号越界，无法导出")
        }

        val safePageSize = pageSize.coerceIn(1, 500)
        val safeMaxPages = maxPages.coerceAtLeast(1)
        val safeRetries = maxRetriesPerPage.coerceAtLeast(0)

        var beforeSeq = throughSeq + 1L
        val eventsBySeq = LinkedHashMap<Long, JSONObject>()
        var pagesLoaded = 0

        while (true) {
            currentCoroutineContext().ensureActive()
            if (!isStillValid()) {
                throw CancellationException("主机或会话已切换，已取消导出")
            }
            if (pagesLoaded >= safeMaxPages) {
                throw ConversationExportException("会话历史页数超出安全上限（$safeMaxPages 页），已中止导出以免内容不全")
            }

            val page = fetchPageWithRetry(
                throughSeq = throughSeq,
                beforeSeq = beforeSeq,
                maxMessages = safePageSize,
                maxRetries = safeRetries,
                retryDelayMs = retryDelayMs,
                isStillValid = isStillValid,
                fetchPage = fetchPage,
            )
            if (!page.completeResponse) {
                throw ConversationExportException("电脑返回的历史记录不完整，已停止导出")
            }
            pagesLoaded++

            if (page.events.isEmpty()) {
                if (page.hasMore) {
                    throw ConversationExportException("历史分页异常：返回空页但仍提示有更多消息（游标 $beforeSeq），已中止导出")
                }
                break
            }

            var pageMinAdvancedSeq = Long.MAX_VALUE
            for (ev in page.events) {
                if (!ev.has("seq") || ev.isNull("seq")) {
                    throw ConversationExportException("历史记录缺少有效序号，无法校验顺序与完整性")
                }
                val rawSeq = ev.opt("seq")
                val seq = parseValidSeq(rawSeq)
                    ?: throw ConversationExportException("历史记录序号格式无效，无法校验顺序与完整性")
                if (seq > throughSeq) {
                    // Host returned records newer than our frozen snapshot ceiling; exclude them.
                    continue
                }
                if (seq < beforeSeq) {
                    if (seq < pageMinAdvancedSeq) pageMinAdvancedSeq = seq
                    eventsBySeq.putIfAbsent(seq, ev)
                }
            }

            if (pageMinAdvancedSeq == Long.MAX_VALUE) {
                throw ConversationExportException("历史分页无进展（游标停在 $beforeSeq），已中止导出以防漏页或重复")
            }

            beforeSeq = pageMinAdvancedSeq
            onProgress(
                ConversationExportProgress(
                    pagesLoaded = pagesLoaded,
                    eventsLoaded = eventsBySeq.size,
                    earliestSeq = beforeSeq,
                ),
            )

            if (!page.hasMore) {
                break
            }
            if (beforeSeq <= 0L) {
                throw ConversationExportException("历史分页异常：已到序号 0 仍提示有更多消息，已中止导出")
            }
        }

        val ordered = eventsBySeq.entries
            .sortedBy { it.key }
            .map { it.value }
        return LoadedHistory(events = ordered, pagesLoaded = pagesLoaded)
    }

    private suspend fun fetchPageWithRetry(
        throughSeq: Long,
        beforeSeq: Long,
        maxMessages: Int,
        maxRetries: Int,
        retryDelayMs: (Int) -> Long,
        isStillValid: () -> Boolean,
        fetchPage: suspend (throughSeq: Long, beforeSeq: Long, maxMessages: Int) -> HistoryPage,
    ): HistoryPage {
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!isStillValid()) {
                throw CancellationException("主机或会话已切换，已取消导出")
            }
            try {
                return fetchPage(throughSeq, beforeSeq, maxMessages)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (!isRetryableError(e) || attempt >= maxRetries) {
                    throw ConversationExportException(
                        message = e.message?.takeIf { it.isNotBlank() }?.let { "拉取完整历史失败：$it" }
                            ?: "拉取完整历史失败，请检查网络后重试",
                        retryable = false,
                    )
                }
                attempt++
                val delayMs = retryDelayMs(attempt).coerceAtLeast(0L)
                if (delayMs > 0L) delay(delayMs)
            }
        }
    }

    fun extractMessages(events: List<JSONObject>): List<ExportedMessage> {
        val out = mutableListOf<ExportedMessage>()
        val seenSeqs = HashSet<Long>()
        for (ev in events) {
            val seq = parseValidSeq(if (ev.has("seq") && !ev.isNull("seq")) ev.opt("seq") else null)
            if (seq != null && !seenSeqs.add(seq)) continue
            val timeMs = ev.optLong("time", 0L).coerceAtLeast(0L)
            val data = ev.optJSONObject("data") ?: continue
            when (ev.optString("type")) {
                "user/message" -> {
                    if (data.optJSONObject("source")?.optString("kind") != "user") continue
                    val content = data.optJSONArray("content")
                    val text = extractTextContent(content)
                    val attachments = extractAttachments(content)
                    if (text.isBlank() && attachments.isEmpty()) continue
                    out += ExportedMessage(
                        seq = seq ?: -1L,
                        role = ExportedRole.User,
                        timeMs = timeMs,
                        text = text,
                        attachments = attachments,
                    )
                }
                "assistant/message" -> {
                    val msg = data.optJSONObject("message") ?: continue
                    val content = msg.optJSONArray("content")
                    // Only export confirmed visible text; strictly omit reasoning, tool calls/results, and telemetry.
                    val text = extractTextContent(content).trim()
                    if (text.isEmpty()) continue
                    out += ExportedMessage(
                        seq = seq ?: -1L,
                        role = ExportedRole.Assistant,
                        timeMs = timeMs,
                        text = text,
                        interrupted = data.optBoolean("interrupted"),
                    )
                }
                else -> Unit
            }
        }
        return out
    }

    fun renderMarkdown(
        title: String,
        messages: List<ExportedMessage>,
        exportedAtMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val cleanTitle = cleanHeaderTitle(title)
        val dtFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
            this.timeZone = timeZone
        }
        val sb = StringBuilder(messages.size * 256)
        sb.append("# ").append(cleanTitle).append("\n\n")
        sb.append("- 导出时间：").append(dtFormat.format(Date(exportedAtMs))).append('\n')
        sb.append("- 消息数：").append(messages.size).append('\n')

        for (m in messages) {
            sb.append("\n---\n\n")
            sb.append("## ").append(m.role.label)
            if (m.timeMs > 0L) {
                sb.append("（").append(dtFormat.format(Date(m.timeMs))).append("）")
            }
            sb.append("\n\n")
            if (m.text.isNotEmpty()) {
                sb.append(m.text)
                if (!m.text.endsWith('\n')) sb.append('\n')
            }
            if (m.attachments.isNotEmpty()) {
                if (m.text.isNotEmpty()) sb.append('\n')
                sb.append("附件：\n")
                for (att in m.attachments) {
                    sb.append(att.formatBullet()).append('\n')
                }
            }
            if (m.interrupted) {
                if (m.text.isNotEmpty() || m.attachments.isNotEmpty()) sb.append('\n')
                sb.append("*（回复已中断）*\n")
            }
        }
        return sb.toString()
    }

    fun sanitizeFileName(rawTitle: String): String {
        var cleaned = rawTitle
            .replace(FORBIDDEN_FILE_CHARS, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .trim('.', ' ')
        if (cleaned.endsWith(".md", ignoreCase = true)) {
            cleaned = cleaned.dropLast(3).trim('.', ' ')
        }
        cleaned = truncateByCodePoints(cleaned, MAX_FILE_BASE_CHARS).trim('.', ' ')
        if (cleaned.isEmpty()) {
            cleaned = "对话记录"
        }
        val stemBeforeDot = cleaned.substringBefore('.').uppercase(Locale.US)
        if (stemBeforeDot in WINDOWS_RESERVED_NAMES) {
            cleaned = "_$cleaned"
        }
        return "$cleaned.md"
    }

    private fun cleanHeaderTitle(rawTitle: String): String =
        rawTitle.replace('\r', ' ').replace('\n', ' ').trim().ifBlank { "对话记录" }

    private fun extractTextContent(content: JSONArray?): String {
        if (content == null) return ""
        val sb = StringBuilder()
        for (i in 0 until content.length()) {
            val part = content.optJSONObject(i) ?: continue
            if (part.optString("type") == "text") {
                val t = part.optString("text")
                if (t.isNotEmpty()) sb.append(t)
            }
        }
        return sb.toString()
    }

    private fun extractAttachments(content: JSONArray?): List<ExportedAttachment> {
        if (content == null) return emptyList()
        val out = mutableListOf<ExportedAttachment>()
        for (i in 0 until content.length()) {
            val part = content.optJSONObject(i) ?: continue
            val rawType = part.optString("type").lowercase(Locale.US)
            if (rawType == "text" || rawType == "reasoning" || rawType == "tool-call" || rawType == "tool-result" || rawType == "tool_use") {
                continue
            }
            val rawMime = (part.optString("mediaType").takeIf { it.isNotBlank() && !part.isNull("mediaType") }
                ?: part.optString("mimeType").takeIf { it.isNotBlank() && !part.isNull("mimeType") }
                ?: part.optString("mime").takeIf { it.isNotBlank() && !part.isNull("mime") })
                ?.trim()
                ?.takeIf { CLEAN_MIME_REGEX.matches(it) }
                ?.lowercase(Locale.US)

            // Read display name strictly from explicit name/title fields; never copy path/url/data/base64/receiptId.
            val rawName = sequenceOf("name", "fileName", "filename", "title")
                .mapNotNull { key ->
                    if (!part.has(key) || part.isNull(key)) null
                    else part.optString(key).takeIf { it.isNotBlank() }
                }
                .firstOrNull()
            val safeName = sanitizeAttachmentName(rawName)
            val ext = safeName?.substringAfterLast('.', missingDelimiterValue = "")?.lowercase(Locale.US).orEmpty()

            val typeLabel = when {
                rawType == "image" || rawMime?.startsWith("image/") == true || ext in IMAGE_EXTENSIONS -> "图片"
                rawType == "audio" || rawMime?.startsWith("audio/") == true || ext in AUDIO_EXTENSIONS -> "音频"
                rawType == "video" || rawMime?.startsWith("video/") == true || ext in VIDEO_EXTENSIONS -> "视频"
                rawType in setOf("file", "document", "attachment") -> "文件"
                else -> continue
            }
            out += ExportedAttachment(
                typeLabel = typeLabel,
                name = safeName,
                mediaType = rawMime,
            )
        }
        return out
    }

    private fun sanitizeAttachmentName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.startsWith("data:", ignoreCase = true)) return null
        val withoutScheme = trimmed
            .replace(Regex("""^(file|content|https?)://""", RegexOption.IGNORE_CASE), "")
            .substringBefore('?')
            .substringBefore('#')
        val base = withoutScheme
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("""[\u0000-\u001F\u007F]"""), "")
            .trim()
        if (base.isBlank() || base == "." || base == "..") return null
        // Guard against accidental raw base64/blob strings stuffed into name.
        if (base.length > 160 && base.none { it.isWhitespace() }) return null
        return truncateByCodePoints(base, MAX_ATTACHMENT_NAME_CHARS).trim().takeIf { it.isNotEmpty() }
    }

    private fun parseValidSeq(raw: Any?): Long? = when (raw) {
        is Byte -> raw.toLong().takeIf { it >= 0L }
        is Short -> raw.toLong().takeIf { it >= 0L }
        is Int -> raw.toLong().takeIf { it >= 0L }
        is Long -> raw.takeIf { it >= 0L }
        is Number -> {
            val d = raw.toDouble()
            if (!d.isFinite() || d % 1.0 != 0.0 || d < 0.0 || d > Long.MAX_VALUE.toDouble()) null
            else raw.toLong()
        }
        else -> null
    }

    private fun truncateByCodePoints(input: String, maxCodePoints: Int): String {
        if (maxCodePoints <= 0) return ""
        val count = input.codePointCount(0, input.length)
        if (count <= maxCodePoints) return input
        val endIdx = input.offsetByCodePoints(0, maxCodePoints)
        return input.substring(0, endIdx)
    }

    private fun isRetryableError(t: Throwable): Boolean = when (t) {
        is CancellationException -> false
        is ConversationExportException -> t.retryable
        is IllegalArgumentException, is SecurityException -> false
        is IOException -> true
        else -> {
            val msg = t.message.orEmpty().lowercase(Locale.US)
            "timeout" in msg || "timed out" in msg || "reset" in msg ||
                "disconnected" in msg || "eof" in msg || "broken pipe" in msg ||
                "network" in msg || "closed" in msg
        }
    }
}
