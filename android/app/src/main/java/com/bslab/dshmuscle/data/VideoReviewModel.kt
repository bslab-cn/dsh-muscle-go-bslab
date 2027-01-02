package com.bslab.dshmuscle.data

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Lightweight issue categories for video review notes. */
enum class VideoReviewTag(val id: String, val label: String) {
    Visual("visual", "画面穿帮"),
    Typography("typography", "文字排版"),
    Pacing("pacing", "动作节奏"),
    Audio("audio", "声音配乐"),
    Other("other", "其他");

    companion object {
        fun fromId(id: String?): VideoReviewTag? =
            if (id.isNullOrBlank()) null else entries.firstOrNull { it.id == id }
    }
}

/** A single timestamped review note attached to a video. */
data class VideoReviewNote(
    val id: String,
    val positionMs: Long,
    val text: String,
    val tag: VideoReviewTag? = null,
    val framePath: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
)

/** One video discovered on the host machine via `videoReview/videos`. */
data class HostVideoItem(
    val path: String,
    val fileName: String,
    val relPath: String,
    val trackName: String,
    val projectName: String,
    val source: String,
    val sizeBytes: Long,
    val mtimeMs: Long,
)

/** Response payload for the host video catalog. */
data class HostVideoCatalog(
    val pluginInstalled: Boolean = false,
    val videos: List<HostVideoItem> = emptyList(),
)

/** Pure Kotlin helpers for video speed control, review notes, drafts, and host video catalog parsing. */
object VideoReviewModel {
    val PLAYBACK_SPEEDS: List<Float> = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)
    val LONG_PRESS_SPEEDS: List<Float> = listOf(2.0f, 3.0f)

    fun formatSpeed(speed: Float): String {
        val safe = if (speed.isFinite() && speed > 0f) speed else 1.0f
        val rounded = (safe * 100f).toInt()
        return when {
            rounded % 100 == 0 -> "${rounded / 100}x"
            rounded % 10 == 0 -> "%.1fx".format(safe)
            else -> "%.2fx".format(safe)
        }
    }

    /** Formats millisecond position as `MM:SS.d` (or `HH:MM:SS.d` when >= 1 hour). */
    fun formatShortTimecode(positionMs: Long): String {
        val safeMs = positionMs.coerceAtLeast(0L)
        val hours = safeMs / 3_600_000L
        val minutes = (safeMs % 3_600_000L) / 60_000L
        val seconds = (safeMs % 60_000L) / 1_000L
        val tenths = (safeMs % 1_000L) / 100L
        return if (hours > 0L) {
            "%02d:%02d:%02d.%d".format(hours, minutes, seconds, tenths)
        } else {
            "%02d:%02d.%d".format(minutes, seconds, tenths)
        }
    }

    fun formatExactTimecode(positionMs: Long): String =
        DeliverableAnnotationModel.formatVideoTimecode(positionMs)

    fun sortNotes(notes: List<VideoReviewNote>): List<VideoReviewNote> =
        notes.sortedWith(compareBy<VideoReviewNote> { it.positionMs.coerceAtLeast(0L) }.thenBy { it.createdAtMs })

    fun buildBatchPrompt(
        videoName: String,
        remotePath: String?,
        notes: List<VideoReviewNote>,
        attachedFrameIndices: Map<String, Int> = emptyMap(),
    ): String {
        val sorted = sortNotes(notes)
        if (sorted.isEmpty()) return ""
        val targetPath = remotePath?.takeIf { it.isNotBlank() } ?: videoName
        val headerParts = mutableListOf(
            "文件: $targetPath",
            "共 ${sorted.size} 条修改意见",
        )
        if (attachedFrameIndices.isNotEmpty()) {
            headerParts += "附 ${attachedFrameIndices.size} 张关键帧截图"
        }
        val sb = StringBuilder()
        sb.append("[视频审片返修单] ").append(headerParts.joinToString(" | ")).append('\n')
        sb.append("请按以下时间码逐条修改该视频：\n")
        sorted.forEachIndexed { idx, note ->
            val tc = formatExactTimecode(note.positionMs)
            val tagPart = note.tag?.let { "【${it.label}】" }.orEmpty()
            val frameIdx = attachedFrameIndices[note.id]
            val framePart = if (frameIdx != null && frameIdx > 0) "（附截图 #$frameIdx）" else ""
            sb.append(idx + 1).append(". [").append(tc).append("] ")
                .append(tagPart).append(note.text.trim()).append(framePart)
            if (idx < sorted.lastIndex) sb.append('\n')
        }
        return sb.toString()
    }

    fun serializeDraft(notes: List<VideoReviewNote>): String {
        val arr = JSONArray()
        for (note in sortNotes(notes)) {
            val obj = JSONObject().apply {
                put("id", note.id)
                put("positionMs", note.positionMs.coerceAtLeast(0L))
                put("text", note.text)
                if (note.tag != null) put("tag", note.tag.id)
                if (!note.framePath.isNullOrBlank()) put("framePath", note.framePath)
                put("createdAtMs", note.createdAtMs)
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    fun parseDraft(raw: String?): List<VideoReviewNote> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = ArrayList<VideoReviewNote>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val text = obj.optString("text").trim()
                if (text.isEmpty()) continue
                val pos = obj.optLong("positionMs", 0L).coerceAtLeast(0L)
                val tag = VideoReviewTag.fromId(obj.optString("tag").takeIf { it.isNotBlank() })
                val framePath = obj.optString("framePath").takeIf { it.isNotBlank() }
                val createdAtMs = obj.optLong("createdAtMs", 0L)
                out.add(
                    VideoReviewNote(
                        id = id,
                        positionMs = pos,
                        text = text,
                        tag = tag,
                        framePath = framePath,
                        createdAtMs = createdAtMs,
                    ),
                )
            }
            sortNotes(out)
        }.getOrDefault(emptyList())
    }

    fun draftKey(videoKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(videoKey.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(16)
        for (i in 0 until 8) {
            hex.append("%02x".format(digest[i].toInt() and 0xFF))
        }
        return hex.toString()
    }

    fun parseHostVideoCatalog(raw: Any?): HostVideoCatalog {
        val root = when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull()
            else -> null
        } ?: return HostVideoCatalog()

        val pluginInstalled = root.optBoolean("pluginInstalled", false)
        val arr = root.optJSONArray("videos") ?: return HostVideoCatalog(pluginInstalled = pluginInstalled)
        val list = ArrayList<HostVideoItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val path = obj.optString("path").takeIf { it.isNotBlank() } ?: continue
            val fileName = obj.optString("fileName").ifBlank { path.substringAfterLast('/') }
            list.add(
                HostVideoItem(
                    path = path,
                    fileName = fileName,
                    relPath = obj.optString("relPath", ""),
                    trackName = obj.optString("trackName", ""),
                    projectName = obj.optString("projectName", ""),
                    source = obj.optString("source", ""),
                    sizeBytes = obj.optLong("sizeBytes", 0L).coerceAtLeast(0L),
                    mtimeMs = obj.optLong("mtimeMs", 0L).coerceAtLeast(0L),
                ),
            )
        }
        return HostVideoCatalog(pluginInstalled = pluginInstalled, videos = list)
    }
}
