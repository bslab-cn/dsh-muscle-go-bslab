package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import org.json.JSONObject

data class WorkspaceEntry(
    val name: String,
    val isDir: Boolean,
    val size: Long?,
) {
    companion object {
        fun parse(o: JSONObject): WorkspaceEntry? {
            val name = o.str("name") ?: return null
            val type = o.optString("type")
            val size = if (o.has("size") && !o.isNull("size")) o.optLong("size") else null
            return WorkspaceEntry(name = name, isDir = type == "directory", size = size)
        }
    }
}

data class WorkspaceListing(
    val path: String,
    val entries: List<WorkspaceEntry>,
    val truncated: Boolean,
) {
    companion object {
        fun parse(o: JSONObject?, fallbackPath: String): WorkspaceListing {
            val raw = o?.optJSONArray("entries").objects().mapNotNull(WorkspaceEntry::parse)
            val sorted = raw.sortedWith(compareByDescending<WorkspaceEntry> { it.isDir }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            return WorkspaceListing(
                path = o.str("path") ?: fallbackPath,
                entries = sorted,
                truncated = o?.optBoolean("truncated") == true,
            )
        }
    }
}

data class WorkspaceFileText(
    val path: String,
    val text: String,
    val offset: Int,
    val lines: Int,
    val eof: Boolean,
    val bytes: Long?,
) {
    companion object {
        fun parse(o: JSONObject?, path: String, fallbackOffset: Int): WorkspaceFileText = WorkspaceFileText(
            path = path,
            text = o?.optString("text").orEmpty(),
            offset = o?.optInt("offset", fallbackOffset) ?: fallbackOffset,
            lines = o?.optInt("lines", 0) ?: 0,
            eof = o?.optBoolean("eof") == true,
            bytes = if (o != null && o.has("bytes") && !o.isNull("bytes")) o.optLong("bytes") else null,
        )
    }
}

data class WorkspaceBytesChunk(
    val bytes: ByteArray,
    val eof: Boolean,
    val totalBytes: Long?,
    val version: String? = null,
    val offset: Long? = null,
) {
    companion object {
        fun parse(o: JSONObject?): WorkspaceBytesChunk = parseWithDecoder(o) { raw ->
            android.util.Base64.decode(raw, android.util.Base64.DEFAULT)
        }

        internal fun parseWithDecoder(
            o: JSONObject?,
            decodeBase64: (String) -> ByteArray,
        ): WorkspaceBytesChunk {
            if (o == null) {
                throw DownloadIntegrityException("电脑未返回文件数据块")
            }
            if (!o.has("data") || o.isNull("data")) {
                throw DownloadIntegrityException("文件数据块缺少 data 字段")
            }
            val decoded = when (val rawData = o.opt("data")) {
                is String -> try {
                    decodeBase64(rawData)
                } catch (e: IllegalArgumentException) {
                    throw DownloadIntegrityException("文件数据块编码无效")
                }
                is org.json.JSONArray -> ByteArray(rawData.length()) { idx ->
                    val v = rawData.opt(idx)
                    if (v !is Number) {
                        throw DownloadIntegrityException("文件字节数组包含非法元素")
                    }
                    val n = v.toInt()
                    if (n !in 0..255 || n.toDouble() != v.toDouble()) {
                        throw DownloadIntegrityException("文件字节数组取值越界")
                    }
                    n.toByte()
                }
                else -> throw DownloadIntegrityException("文件数据块格式不支持")
            }
            val total = parseNonNegativeLong(o, "bytes")
            val offset = parseNonNegativeLong(o, "offset")
            val version = extractOptionalVersion(o)
            return WorkspaceBytesChunk(
                bytes = decoded,
                eof = o.optBoolean("eof") == true,
                totalBytes = total,
                version = version,
                offset = offset,
            )
        }

        private fun parseNonNegativeLong(o: JSONObject, key: String): Long? {
            if (!o.has(key) || o.isNull(key)) return null
            val raw = o.opt(key)
            val parsed = when (raw) {
                is Number -> {
                    val d = raw.toDouble()
                    if (!d.isFinite() || d % 1.0 != 0.0 || d < 0.0 || d > Long.MAX_VALUE.toDouble()) {
                        throw DownloadIntegrityException("文件总大小字段无效")
                    }
                    raw.toLong()
                }
                is String -> raw.trim().toLongOrNull()
                    ?: throw DownloadIntegrityException("文件总大小字段无效")
                else -> throw DownloadIntegrityException("文件总大小字段无效")
            }
            if (parsed < 0L) {
                throw DownloadIntegrityException("文件总大小不能为负数")
            }
            return parsed
        }

        /**
         * Reads optional version/freshness metadata ONLY if the host actually includes it;
         * does not invent or require any new host protocol field.
         */
        private fun extractOptionalVersion(o: JSONObject): String? {
            val candidates = listOf("sha256", "etag", "version", "revision", "mtimeMs", "mtime")
            for (k in candidates) {
                if (o.has(k) && !o.isNull(k)) {
                    val v = o.opt(k)?.toString()?.trim().orEmpty()
                    if (v.isNotEmpty()) return "$k:$v"
                }
            }
            return null
        }
    }
}

fun isImagePath(path: String): Boolean {
    val lower = path.lowercase()
    return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp") || lower.endsWith(".gif")
}

fun isSvgPath(path: String): Boolean = path.lowercase().endsWith(".svg")

fun isVideoPath(path: String): Boolean {
    val lower = path.lowercase()
    return lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".webm") || lower.endsWith(".mkv") || lower.endsWith(".m4v")
}

fun isAudioPath(path: String): Boolean {
    val lower = path.lowercase()
    return lower.endsWith(".m4a") || lower.endsWith(".mp3") || lower.endsWith(".wav") ||
        lower.endsWith(".aac") || lower.endsWith(".ogg") || lower.endsWith(".opus") ||
        lower.endsWith(".flac") || lower.endsWith(".amr") || lower.endsWith(".3gp")
}

fun isPdfPath(path: String): Boolean = path.lowercase().endsWith(".pdf")

private val OfficeExtensionSet = setOf("docx", "doc", "xlsx", "xls", "pptx", "ppt")

fun isOfficePath(path: String): Boolean =
    path.substringAfterLast('/').substringAfterLast('.', "").lowercase() in OfficeExtensionSet

fun isMarkdownPath(path: String): Boolean {
    val lower = path.lowercase()
    return lower.endsWith(".md") || lower.endsWith(".markdown")
}

/** Preview family of a file; every family except [Other] gets WeChat / QQ / system-share actions. */
enum class FileKind { Image, Video, Audio, Pdf, Office, Markdown, Text, Other }

fun fileKindOf(path: String): FileKind = when {
    isImagePath(path) || isSvgPath(path) -> FileKind.Image
    isVideoPath(path) -> FileKind.Video
    isAudioPath(path) -> FileKind.Audio
    isPdfPath(path) -> FileKind.Pdf
    isOfficePath(path) -> FileKind.Office
    isMarkdownPath(path) -> FileKind.Markdown
    isLikelyTextPath(path) -> FileKind.Text
    else -> FileKind.Other
}

fun isLikelyTextPath(path: String): Boolean {
    val lower = path.lowercase()
    val exts = listOf(
        ".txt", ".md", ".markdown", ".json", ".yaml", ".yml", ".toml", ".xml", ".html", ".css", ".js", ".ts", ".tsx", ".jsx",
        ".kt", ".kts", ".java", ".rs", ".py", ".go", ".c", ".cpp", ".h", ".hpp", ".sh", ".zsh", ".bash", ".sql", ".csv",
        ".ini", ".conf", ".env", ".properties", ".gradle", ".dart", ".swift", ".rb", ".php", ".log", ".svg",
    )
    return exts.any { lower.endsWith(it) } || !path.substringAfterLast('/').contains('.')
}

const val INLINE_TEXT_MAX_BYTES = 2L * 1024 * 1024
const val INLINE_TEXT_PAGE_LINES = 400

/** Downloaded files that open in the built-in reader. Markdown, HTML, CSV and SVG stay out of auto-open. */
fun opensInTextReader(path: String, bytes: Long): Boolean {
    val name = path.substringAfterLast('/').lowercase()
    if (bytes > INLINE_TEXT_MAX_BYTES || !name.contains('.')) return false
    if (name.endsWith(".html") || name.endsWith(".csv") || name.endsWith(".svg") ||
        name.endsWith(".md") || name.endsWith(".markdown")
    ) return false
    return isLikelyTextPath(name)
}

/** First [lineLimit] lines of an already downloaded text file. */
fun localTextPage(path: String, fullText: String, bytes: Long, lineLimit: Int): WorkspaceFileText {
    val all = if (fullText.isEmpty()) emptyList() else fullText.removePrefix("\uFEFF").lines()
    val shown = all.take(lineLimit)
    return WorkspaceFileText(
        path = path,
        text = shown.joinToString("\n"),
        offset = 1,
        lines = shown.size,
        eof = shown.size >= all.size,
        bytes = bytes,
    )
}

fun guessMimeType(name: String): String {
    val lower = name.lowercase()
    return when {
        lower.endsWith(".apk") -> "application/vnd.android.package-archive"
        lower.endsWith(".pdf") -> "application/pdf"
        lower.endsWith(".mp4") -> "video/mp4"
        lower.endsWith(".webm") -> "video/webm"
        lower.endsWith(".mov") -> "video/quicktime"
        lower.endsWith(".mkv") -> "video/x-matroska"
        lower.endsWith(".mp3") -> "audio/mpeg"
        lower.endsWith(".wav") -> "audio/wav"
        lower.endsWith(".m4a") -> "audio/mp4"
        lower.endsWith(".aac") -> "audio/aac"
        lower.endsWith(".ogg") -> "audio/ogg"
        lower.endsWith(".opus") -> "audio/opus"
        lower.endsWith(".flac") -> "audio/flac"
        lower.endsWith(".amr") -> "audio/amr"
        lower.endsWith(".3gp") -> "audio/3gpp"
        lower.endsWith(".png") -> "image/png"
        lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
        lower.endsWith(".webp") -> "image/webp"
        lower.endsWith(".gif") -> "image/gif"
        lower.endsWith(".svg") -> "image/svg+xml"
        lower.endsWith(".zip") -> "application/zip"
        lower.endsWith(".doc") -> "application/msword"
        lower.endsWith(".docx") -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        lower.endsWith(".xls") -> "application/vnd.ms-excel"
        lower.endsWith(".xlsx") -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        lower.endsWith(".ppt") -> "application/vnd.ms-powerpoint"
        lower.endsWith(".pptx") -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".log") -> "text/plain"
        else -> "*/*"
    }
}

data class HistoryPage(
    val events: List<JSONObject>,
    val hasMore: Boolean,
    val completeResponse: Boolean = true,
) {
    companion object {
        fun parse(o: JSONObject?): HistoryPage {
            val records = o?.optJSONArray("records")
            val events = records.objects().mapNotNull { it.optJSONObject("event") }
            return HistoryPage(
                events = events,
                hasMore = o?.optBoolean("hasMore") == true,
                completeResponse = o?.opt("hasMore") is Boolean && records?.length() == events.size,
            )
        }
    }
}

fun formatFileSize(bytes: Long?): String {
    if (bytes == null || bytes < 0) return ""
    return when {
        bytes < 1024 -> "${bytes} B"
        bytes < 1024 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
        else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }
}
