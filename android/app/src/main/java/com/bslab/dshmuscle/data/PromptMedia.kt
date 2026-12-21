package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

const val MAX_ATTACHMENT_BYTES: Int = 50 * 1024 * 1024
const val IMAGE_COMPRESS_THRESHOLD_BYTES: Int = 1_450_000

private val VOICE_TIMESTAMP_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)

private val VALID_EXT_REGEX = Regex("^[A-Za-z0-9]{1,10}$")

private val MIME_TO_EXTENSION: Map<String, String> = mapOf(
    "audio/wav" to "wav",
    "audio/x-wav" to "wav",
    "audio/wave" to "wav",
    "audio/vnd.wave" to "wav",
    "audio/mpeg" to "mp3",
    "audio/mp3" to "mp3",
    "audio/mp4" to "m4a",
    "audio/m4a" to "m4a",
    "audio/x-m4a" to "m4a",
    "audio/aac" to "aac",
    "audio/ogg" to "ogg",
    "application/ogg" to "ogg",
    "audio/opus" to "opus",
    "audio/flac" to "flac",
    "audio/x-flac" to "flac",
    "audio/webm" to "webm",
    "audio/amr" to "amr",
    "audio/3gpp" to "3gp",
    "audio/3gpp2" to "3g2",
    "audio/x-ms-wma" to "wma",
    "audio/aiff" to "aiff",
    "audio/x-aiff" to "aiff",
    "video/mp4" to "mp4",
    "video/quicktime" to "mov",
    "video/webm" to "webm",
    "video/x-matroska" to "mkv",
    "video/3gpp" to "3gp",
    "video/3gpp2" to "3g2",
    "video/x-msvideo" to "avi",
    "video/x-m4v" to "m4v",
    "image/jpeg" to "jpg",
    "image/jpg" to "jpg",
    "image/png" to "png",
    "image/webp" to "webp",
    "image/gif" to "gif",
    "image/heic" to "heic",
    "image/heif" to "heif",
    "application/pdf" to "pdf",
    "text/plain" to "txt",
    "application/json" to "json",
    "application/zip" to "zip",
)

private val AUDIO_EXTENSIONS = setOf(
    ".wav", ".mp3", ".m4a", ".aac", ".ogg", ".opus", ".flac", ".amr", ".3gp", ".3g2", ".wma", ".aiff",
)

private val VIDEO_EXTENSIONS = setOf(
    ".mp4", ".mov", ".webm", ".mkv", ".m4v", ".3gp", ".3g2", ".avi",
)

data class LimitedReadResult(val bytes: ByteArray, val exceeded: Boolean)

fun uniqueVoiceFileName(
    now: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    nonce: String = UUID.randomUUID().toString().replace("-", "").take(8),
): String {
    val ts = VOICE_TIMESTAMP_FORMAT.withZone(zoneId).format(now)
    val cleanNonce = nonce.filter { it.isLetterOrDigit() }.lowercase(Locale.US).ifEmpty { "0" }
    return "voice_${ts}_${cleanNonce}.wav"
}

fun estimatePcm16WavSeconds(byteCount: Int, sampleRate: Int = 16_000, channels: Int = 1): Int {
    val bytesPerSecond = sampleRate * channels * 2
    if (byteCount <= 44 || bytesPerSecond <= 0) return 0
    return ((byteCount - 44L) / bytesPerSecond).toInt().coerceAtLeast(1)
}

fun extensionForMime(mime: String?): String? {
    val normalized = mime?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
    if (normalized.isEmpty()) return null
    return MIME_TO_EXTENSION[normalized]
}

fun hasValidExtension(name: String): Boolean {
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot >= name.length - 1) return false
    return VALID_EXT_REGEX.matches(name.substring(dot + 1))
}

fun ensureFileExtension(name: String, mime: String?): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) {
        val ext = extensionForMime(mime)
        return if (ext != null) "attachment.$ext" else "attachment.bin"
    }
    if (hasValidExtension(trimmed)) return trimmed
    val ext = extensionForMime(mime) ?: return trimmed
    val base = trimmed.trimEnd('.').ifEmpty { "attachment" }
    return "$base.$ext"
}

fun replaceOrAppendExtension(name: String, ext: String): String {
    val cleanExt = ext.trimStart('.').lowercase(Locale.US)
    val base = if (hasValidExtension(name)) {
        name.substringBeforeLast('.')
    } else {
        name.trimEnd('.').ifEmpty { "attachment" }
    }
    return "$base.$cleanExt"
}

fun resolveAttachmentFileName(
    displayName: String?,
    lastPathSegment: String?,
    mime: String?,
    fallbackBase: String = "attachment",
): String {
    val raw = displayName?.trim()?.takeIf { it.isNotEmpty() }
        ?: lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
        ?: fallbackBase
    val sanitized = raw
        .replace('/', '_')
        .replace('\\', '_')
        .replace('\r', '_')
        .replace('\n', '_')
        .replace('\u0000', '_')
        .trim()
    val effective = if (sanitized.isEmpty() || sanitized == "." || sanitized == "..") fallbackBase else sanitized
    if (effective == fallbackBase && extensionForMime(mime) == null && !hasValidExtension(effective)) {
        return "$fallbackBase.bin"
    }
    return ensureFileExtension(effective, mime)
}

/**
 * Reads up to [maxBytes] from [input] without buffering unbounded content in memory.
 * When the stream contains more than [maxBytes], stops immediately and sets `exceeded = true`.
 */
fun readBytesUpTo(input: InputStream, maxBytes: Int): LimitedReadResult {
    require(maxBytes >= 0) { "maxBytes must be non-negative" }
    val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024).coerceAtLeast(16))
    val buf = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val allowed = (maxBytes - total) + 1
        val toRead = minOf(buf.size, allowed)
        val n = input.read(buf, 0, toRead)
        if (n < 0) break
        if (n == 0) continue
        total += n
        if (total > maxBytes) {
            return LimitedReadResult(ByteArray(0), exceeded = true)
        }
        out.write(buf, 0, n)
    }
    return LimitedReadResult(out.toByteArray(), exceeded = false)
}

fun readBytesLimited(input: InputStream, maxBytes: Int = MAX_ATTACHMENT_BYTES): ByteArray {
    val res = readBytesUpTo(input, maxBytes)
    if (res.exceeded) {
        val mb = maxBytes / (1024 * 1024)
        throw IllegalArgumentException("单次发送附件上限 $mb MB，已停止读取")
    }
    if (res.bytes.isEmpty()) {
        throw IllegalStateException("所选文件内容为空")
    }
    return res.bytes
}

fun isAudioFileName(name: String): Boolean {
    val lower = name.lowercase(Locale.US)
    return AUDIO_EXTENSIONS.any { lower.endsWith(it) }
}

fun isVideoFileName(name: String): Boolean {
    val lower = name.lowercase(Locale.US)
    return VIDEO_EXTENSIONS.any { lower.endsWith(it) }
}

fun extractFileAttachmentNames(content: JSONArray?): List<String> =
    content.objects()
        .filter { it.optString("type") == "file" }
        .map { item ->
            val att = item.optJSONObject("attachment")
            att.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                ?: item.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                ?: "附件"
        }

fun fileAttachmentsMatch(localFiles: List<String>, remoteFiles: List<String>): Boolean {
    if (localFiles == remoteFiles) return true
    if (localFiles.isNotEmpty() && localFiles.size == remoteFiles.size) {
        return remoteFiles.all { it == "附件" }
    }
    return false
}

fun canSendPrompt(
    enabled: Boolean,
    uploadingFile: Boolean,
    encodingImages: Boolean,
    text: String,
    imageCount: Int,
    stagedFileCount: Int,
): Boolean =
    enabled && !uploadingFile && !encodingImages && (text.isNotBlank() || imageCount > 0 || stagedFileCount > 0)
