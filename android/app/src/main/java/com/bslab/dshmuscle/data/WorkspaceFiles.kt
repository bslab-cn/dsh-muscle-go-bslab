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
) {
    companion object {
        fun parse(o: JSONObject?): WorkspaceBytesChunk {
            val rawData = o?.opt("data")
            val decoded = when (rawData) {
                is String -> android.util.Base64.decode(rawData, android.util.Base64.DEFAULT)
                is org.json.JSONArray -> ByteArray(rawData.length()) { rawData.optInt(it).toByte() }
                else -> ByteArray(0)
            }
            val total = if (o != null && o.has("bytes") && !o.isNull("bytes")) o.optLong("bytes") else null
            return WorkspaceBytesChunk(
                bytes = decoded,
                eof = o?.optBoolean("eof") == true,
                totalBytes = total,
            )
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

fun isLikelyTextPath(path: String): Boolean {
    val lower = path.lowercase()
    val exts = listOf(
        ".txt", ".md", ".markdown", ".json", ".yaml", ".yml", ".toml", ".xml", ".html", ".css", ".js", ".ts", ".tsx", ".jsx",
        ".kt", ".kts", ".java", ".rs", ".py", ".go", ".c", ".cpp", ".h", ".hpp", ".sh", ".zsh", ".bash", ".sql", ".csv",
        ".ini", ".conf", ".env", ".properties", ".gradle", ".dart", ".swift", ".rb", ".php", ".log", ".svg",
    )
    return exts.any { lower.endsWith(it) } || !path.substringAfterLast('/').contains('.')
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
        lower.endsWith(".docx") -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        lower.endsWith(".xlsx") -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        lower.endsWith(".pptx") -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".log") -> "text/plain"
        else -> "*/*"
    }
}

data class HistoryPage(
    val events: List<JSONObject>,
    val hasMore: Boolean,
) {
    companion object {
        fun parse(o: JSONObject?): HistoryPage {
            val events = o?.optJSONArray("records").objects().mapNotNull { it.optJSONObject("event") }
            return HistoryPage(events = events, hasMore = o?.optBoolean("hasMore") == true)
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
