package com.bslab.dshmuscle.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/** Exception raised when a workspace download fails integrity or completeness checks. */
class DownloadIntegrityException(
    message: String,
    val retryable: Boolean = false,
) : IOException(message)

/** Active transport route shown in the download progress banner. */
enum class DownloadRoute {
    Probing,
    LanDirectOpening,
    LanHttp,
    LanRpc,
    Relay,
}

/** Structured outcome of parsing `/dsh-host lan-ticket` output. */
sealed interface LanTicketParseResult {
    data class Ok(val ticket: LanTicket) : LanTicketParseResult
    data class Rejected(val reason: String) : LanTicketParseResult
}

/** Parsed LAN direct download ticket returned by `/dsh-host lan-ticket`. */
data class LanTicket(
    val urls: List<String>,
    val expectedSize: Long?,
) {
    companion object {
        fun parse(raw: String): LanTicket? =
            (parseDetailed(raw) as? LanTicketParseResult.Ok)?.ticket

        fun parseDetailed(raw: String?): LanTicketParseResult {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) {
                return LanTicketParseResult.Rejected("电脑未返回局域网票据")
            }
            if (!trimmed.startsWith("{")) {
                val lower = trimmed.lowercase()
                val missingCmd = "unknown" in lower || "not found" in lower || "不存在" in lower || "未找到" in lower
                return LanTicketParseResult.Rejected(
                    if (missingCmd) "未检测到电脑端直连插件" else "直连插件返回异常",
                )
            }
            val json = runCatching { JSONObject(trimmed) }.getOrNull()
                ?: return LanTicketParseResult.Rejected("直连票据格式无效")
            if (!json.optBoolean("ok", false)) {
                val err = json.optString("error").trim()
                    .replace(Regex("\\s+"), " ")
                    .take(24)
                return LanTicketParseResult.Rejected(err.ifEmpty { "电脑拒绝签发直连票据" })
            }
            val urlsArr = json.optJSONArray("urls")
                ?: return LanTicketParseResult.Rejected("电脑未提供局域网地址")
            val urls = (0 until urlsArr.length()).mapNotNull { idx ->
                urlsArr.optString(idx).trim().takeIf { it.startsWith("http://") }
            }
            if (urls.isEmpty()) {
                return LanTicketParseResult.Rejected("电脑未检测到局域网地址")
            }
            val expectedSize = if (json.has("size") && !json.isNull("size")) {
                val rawSize = json.opt("size")
                val parsed = when (rawSize) {
                    is Number -> {
                        val d = rawSize.toDouble()
                        if (!d.isFinite() || d % 1.0 != 0.0 || d < 0.0 || d > Long.MAX_VALUE.toDouble()) {
                            return LanTicketParseResult.Rejected("直连票据文件长度无效")
                        }
                        rawSize.toLong()
                    }
                    is String -> rawSize.trim().toLongOrNull()
                        ?: return LanTicketParseResult.Rejected("直连票据文件长度无效")
                    else -> return LanTicketParseResult.Rejected("直连票据文件长度无效")
                }
                if (parsed < 0L) return LanTicketParseResult.Rejected("直连票据文件长度无效")
                parsed
            } else {
                null
            }
            return LanTicketParseResult.Ok(LanTicket(urls = urls, expectedSize = expectedSize))
        }
    }
}

/** Classifies `/dsh-host lan-ticket` execution failures and formats human-readable route labels. */
object DownloadRouteFormatter {
    fun isDirectTransportRoute(route: String?): Boolean =
        route == "direct_lan" || route == "direct_ipv6" || route == "direct_quic_lan" || route == "direct_quic_ipv6"

    fun classifyTicketError(error: Throwable): String {
        val msg = error.message.orEmpty().lowercase()
        return when {
            ("dsh-host" in msg || "lan-ticket" in msg) &&
                ("unknown" in msg || "not found" in msg || "不存在" in msg || "未找到" in msg) ->
                "未检测到电脑端直连插件"
            "timeout" in msg || "timed out" in msg || "超时" in msg ->
                "局域网取票超时"
            else -> "局域网取票失败"
        }
    }

    fun formatStatsLine(
        route: DownloadRoute?,
        fallbackReason: String?,
        lanDirect: Boolean,
        reusedBytes: Long,
        received: Long,
        total: Long?,
        bytesPerSec: Long,
    ): String {
        if (route == DownloadRoute.LanDirectOpening && received <= 0L && reusedBytes <= 0L) {
            return "局域网直连 · 正在打开电脑文件…"
        }
        if (route == DownloadRoute.Probing && received <= 0L && reusedBytes <= 0L) {
            return "正在探测局域网直连…"
        }
        return buildString {
            when (route) {
                DownloadRoute.LanDirectOpening -> append("局域网直连 · ")
                DownloadRoute.LanHttp -> append("局域网直连 · ")
                DownloadRoute.LanRpc -> append("局域网通道 · ")
                DownloadRoute.Relay -> {
                    append("公网中转")
                    val reason = fallbackReason?.trim().orEmpty()
                    if (reason.isNotEmpty()) {
                        append("（")
                        append(reason)
                        append("）")
                    }
                    append(" · ")
                }
                DownloadRoute.Probing -> Unit
                null -> if (lanDirect) append("局域网直连 · ")
            }
            if (reusedBytes > 0L) {
                append("已续传 ")
                append(formatFileSize(reusedBytes))
                append(" · ")
            }
            append(formatFileSize(received))
            if (total != null && total > 0) {
                val pct = ((received * 100L) / total).coerceIn(0, 100)
                append(" / ")
                append(formatFileSize(total))
                append(" · ")
                append(pct)
                append('%')
            }
            if (bytesPerSec > 0L) {
                append(" · ")
                append(formatFileSize(bytesPerSec))
                append("/s")
            }
        }
    }
}

data class LanResponseValidation(
    val accepted: Boolean,
    val expectedLength: Long? = null,
    val reason: String? = null,
)

/** Validates a LAN HTTP response against the originating ticket before streaming bytes to disk. */
object LanDownloadValidator {
    fun validateResponse(
        statusCode: Int,
        ticketSize: Long?,
        contentLengthHeader: Long?,
        contentEncoding: String?,
    ): LanResponseValidation {
        if (statusCode != 200) {
            return LanResponseValidation(false, reason = "非 200 响应（HTTP $statusCode）")
        }
        val enc = contentEncoding?.trim()?.lowercase().orEmpty()
        if (enc.isNotEmpty() && enc != "identity") {
            return LanResponseValidation(false, reason = "不支持压缩传输编码（$enc）")
        }
        if (ticketSize != null && ticketSize < 0L) {
            return LanResponseValidation(false, reason = "票据文件长度非法")
        }
        if (contentLengthHeader != null && contentLengthHeader < 0L) {
            return LanResponseValidation(false, reason = "响应 Content-Length 非法")
        }
        if (ticketSize != null && contentLengthHeader != null && ticketSize != contentLengthHeader) {
            return LanResponseValidation(
                false,
                reason = "局域网响应长度与票据不一致（票据 $ticketSize，响应 $contentLengthHeader）",
            )
        }
        val resolvedLength = ticketSize ?: contentLengthHeader
        if (resolvedLength == null) {
            return LanResponseValidation(
                false,
                reason = "局域网票据与响应均未声明文件长度",
            )
        }
        return LanResponseValidation(accepted = true, expectedLength = resolvedLength)
    }

    fun verifyReceivedLength(received: Long, expectedLength: Long?): Boolean =
        received >= 0L && (expectedLength == null || received == expectedLength)
}

/** Deterministic, collision-safe destination path derivation isolated by host and path/session. */
object WorkspaceDownloadPaths {
    private val SAFE_NAME_REGEX = Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fff]")

    fun sanitizeFileName(rawName: String): String {
        val base = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(SAFE_NAME_REGEX, "_")
        return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") "download.bin" else cleaned
    }

    fun isolationKey(hostId: String?, sessionId: String, cleanPath: String): String {
        val safeHost = hostId.orEmpty()
        val material = if (cleanPath.startsWith("/")) {
            "abs|${safeHost.length}:$safeHost|${cleanPath.length}:$cleanPath"
        } else {
            "rel|${safeHost.length}:$safeHost|${sessionId.length}:$sessionId|${cleanPath.length}:$cleanPath"
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
        val hex = CharArray(16)
        val alphabet = "0123456789abcdef"
        for (i in 0 until 8) {
            val v = digest[i].toInt() and 0xFF
            hex[i * 2] = alphabet[v ushr 4]
            hex[i * 2 + 1] = alphabet[v and 0x0F]
        }
        return String(hex)
    }
}

data class WorkspaceDownloadResult(
    val totalBytes: Long,
    val version: String?,
)

/**
 * Reliable, bounded-concurrency workspace file downloader.
 * - For known total length: uses at most [maxConcurrency] worker coroutines pulling ranges on
 *   demand (O(1) coroutines and O(1) memory), verifies every byte range is filled, retries only
 *   the unfinished offset on transient errors or empty chunks, and strictly rejects short reads
 *   that hit premature EOF, oversized chunks, size changes, or version changes.
 * - For unknown total length: streams sequentially and requires an explicit EOF before completing.
 * - Supports legitimate 0-byte files.
 * - Never masks or swallows [CancellationException].
 */
object WorkspaceDownloadEngine {
    const val DEFAULT_CHUNK_SIZE = 768 * 1024
    const val MAX_CONCURRENCY = 4
    const val MAX_RETRIES_PER_OFFSET = 3

    suspend fun downloadToFile(
        firstChunk: WorkspaceBytesChunk,
        tempFile: File,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        maxConcurrency: Int = MAX_CONCURRENCY,
        maxRetriesPerOffset: Int = MAX_RETRIES_PER_OFFSET,
        retryDelayMs: (Int) -> Long = { attempt -> 150L * attempt },
        resumeSession: WorkspaceResumeSession? = null,
        onReusedProgress: (reusedDelta: Long) -> Unit = {},
        readChunk: suspend (offset: Long, length: Int) -> WorkspaceBytesChunk,
        onProgress: (receivedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> },
    ): WorkspaceDownloadResult {
        val safeChunkSize = chunkSize.coerceAtLeast(1)
        val safeRetries = maxRetriesPerOffset.coerceAtLeast(0)
        val total = firstChunk.totalBytes

        if (total != null && total < 0L) {
            throw DownloadIntegrityException("文件总大小不能为负数")
        }
        if (firstChunk.offset != null && firstChunk.offset != 0L) {
            throw DownloadIntegrityException("首块偏移不一致（预期 0，收到 ${firstChunk.offset}）")
        }
        if (firstChunk.bytes.size > safeChunkSize) {
            throw DownloadIntegrityException("首块数据长度超出请求上限")
        }
        if (total != null && firstChunk.bytes.size.toLong() > total) {
            throw DownloadIntegrityException("首块数据长度超出文件总大小")
        }

        // Handle legitimate 0-byte files and invalid empty first chunks.
        if (total == 0L) {
            if (firstChunk.bytes.isNotEmpty()) {
                throw DownloadIntegrityException("零长度文件返回了非空数据")
            }
            FileOutputStream(tempFile).use { /* truncate to 0 bytes */ }
            verifyLocalFileLength(tempFile, 0L)
            onProgress(0L, 0L)
            return WorkspaceDownloadResult(totalBytes = 0L, version = firstChunk.version)
        }

        if (total != null) {
            if (firstChunk.bytes.isEmpty()) {
                throw DownloadIntegrityException("首块为空但文件总长度为 $total 字节")
            }
            if (firstChunk.eof && firstChunk.bytes.size.toLong() < total) {
                throw DownloadIntegrityException("文件提前结束（仅收到 ${firstChunk.bytes.size}/$total 字节）")
            }
            return downloadKnownLength(
                firstChunk = firstChunk,
                totalBytes = total,
                tempFile = tempFile,
                chunkSize = safeChunkSize,
                maxConcurrency = maxConcurrency.coerceIn(1, MAX_CONCURRENCY),
                maxRetriesPerOffset = safeRetries,
                retryDelayMs = retryDelayMs,
                resumeSession = resumeSession,
                onReusedProgress = onReusedProgress,
                readChunk = readChunk,
                onProgress = onProgress,
            )
        }

        return downloadUnknownLength(
            firstChunk = firstChunk,
            tempFile = tempFile,
            chunkSize = safeChunkSize,
            maxRetriesPerOffset = safeRetries,
            retryDelayMs = retryDelayMs,
            readChunk = readChunk,
            onProgress = onProgress,
        )
    }

    private suspend fun downloadKnownLength(
        firstChunk: WorkspaceBytesChunk,
        totalBytes: Long,
        tempFile: File,
        chunkSize: Int,
        maxConcurrency: Int,
        maxRetriesPerOffset: Int,
        retryDelayMs: (Int) -> Long,
        resumeSession: WorkspaceResumeSession?,
        onReusedProgress: (reusedDelta: Long) -> Unit,
        readChunk: suspend (offset: Long, length: Int) -> WorkspaceBytesChunk,
        onProgress: (receivedBytes: Long, totalBytes: Long?) -> Unit,
    ): WorkspaceDownloadResult {
        val firstLen = firstChunk.bytes.size.toLong()
        val expectedVersion = firstChunk.version
        val received = AtomicLong(firstLen)
        onProgress(firstLen, totalBytes)

        if (firstLen == totalBytes) {
            FileOutputStream(tempFile).use { it.write(firstChunk.bytes) }
            verifyLocalFileLength(tempFile, totalBytes)
            return WorkspaceDownloadResult(totalBytes = totalBytes, version = expectedVersion)
        }

        val step = chunkSize.toLong()
        val remaining = totalBytes - firstLen
        val totalChunks = ((remaining - 1L) / step) + 1L
        val nextChunkIdx = AtomicLong(0L)
        val completedChunks = AtomicLong(0L)
        val completedBytes = AtomicLong(0L)
        val workerCount = minOf(maxConcurrency.toLong(), totalChunks).toInt()
        val writeLock = Any()

        RandomAccessFile(tempFile, "rw").use { raf ->
            raf.setLength(0L)
            raf.seek(0L)
            raf.write(firstChunk.bytes)

            coroutineScope {
                val workers = List(workerCount) {
                    async(Dispatchers.IO) {
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val idx = nextChunkIdx.getAndIncrement()
                            if (idx >= totalChunks) break

                            // Overflow-safe range computation.
                            val offsetFromFirst = if (idx > (Long.MAX_VALUE / step)) {
                                throw DownloadIntegrityException("文件偏移计算溢出")
                            } else {
                                idx * step
                            }
                            if (offsetFromFirst > Long.MAX_VALUE - firstLen) {
                                throw DownloadIntegrityException("文件偏移计算溢出")
                            }
                            val rangeStart = firstLen + offsetFromFirst
                            val remainingFromStart = totalBytes - rangeStart
                            val rangeLen = minOf(step, remainingFromStart)

                            // Reuse a verified cached full segment before hitting the network.
                            val cached = resumeSession?.loadSegment(rangeStart, rangeLen.toInt())
                            if (cached != null) {
                                synchronized(writeLock) {
                                    raf.seek(rangeStart)
                                    raf.write(cached)
                                }
                                onReusedProgress(rangeLen)
                                val totalGot = received.addAndGet(rangeLen)
                                onProgress(totalGot, totalBytes)
                                completedBytes.addAndGet(rangeLen)
                                completedChunks.incrementAndGet()
                                continue
                            }

                            val segmentBuffer = if (resumeSession != null) ByteArray(rangeLen.toInt()) else null
                            var written = 0L
                            var retries = 0
                            while (written < rangeLen) {
                                currentCoroutineContext().ensureActive()
                                val reqOffset = rangeStart + written
                                val reqLen = minOf(step, rangeLen - written).toInt()
                                val chunk = try {
                                    readChunk(reqOffset, reqLen)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (di: DownloadIntegrityException) {
                                    if (!di.retryable) throw di
                                    retries++
                                    if (retries > maxRetriesPerOffset) throw di
                                    delay(retryDelayMs(retries))
                                    continue
                                } catch (e: Throwable) {
                                    if (!isRetryableError(e)) throw e
                                    retries++
                                    if (retries > maxRetriesPerOffset) throw e
                                    delay(retryDelayMs(retries))
                                    continue
                                }

                                if (chunk.offset != null && chunk.offset != reqOffset) {
                                    throw DownloadIntegrityException("数据块偏移不一致（预期 $reqOffset，收到 ${chunk.offset}）")
                                }
                                if (chunk.totalBytes == null || chunk.totalBytes != totalBytes) {
                                    throw DownloadIntegrityException("源文件大小丢失或变化（预期 $totalBytes，收到 ${chunk.totalBytes}）")
                                }
                                if (chunk.version != expectedVersion) {
                                    throw DownloadIntegrityException("源文件版本信息变化或丢失")
                                }

                                if (chunk.bytes.isEmpty()) {
                                    if (chunk.eof) {
                                        throw DownloadIntegrityException("文件提前结束（偏移 $reqOffset 处收到空 EOF）")
                                    }
                                    retries++
                                    if (retries > maxRetriesPerOffset) {
                                        throw DownloadIntegrityException("下载中断：偏移 $reqOffset 连续返回空数据块")
                                    }
                                    delay(retryDelayMs(retries))
                                    continue
                                }

                                val n = chunk.bytes.size.toLong()
                                if (n > (rangeLen - written)) {
                                    throw DownloadIntegrityException("返回数据块长度越界（请求 ${rangeLen - written}，收到 $n）")
                                }
                                if (chunk.eof && reqOffset + n < totalBytes) {
                                    throw DownloadIntegrityException("文件提前结束（在 ${reqOffset + n}/$totalBytes 字节处收到 EOF）")
                                }

                                synchronized(writeLock) {
                                    raf.seek(reqOffset)
                                    raf.write(chunk.bytes)
                                }
                                if (segmentBuffer != null) {
                                    chunk.bytes.copyInto(segmentBuffer, destinationOffset = written.toInt())
                                }
                                written += n
                                retries = 0
                                val totalGot = received.addAndGet(n)
                                onProgress(totalGot, totalBytes)
                            }
                            if (written != rangeLen) {
                                throw DownloadIntegrityException("区间 [$rangeStart, ${rangeStart + rangeLen}) 未完整写入")
                            }
                            if (resumeSession != null && segmentBuffer != null) {
                                resumeSession.saveSegment(rangeStart, segmentBuffer)
                            }
                            completedBytes.addAndGet(written)
                            completedChunks.incrementAndGet()
                        }
                    }
                }
                workers.awaitAll()
            }
        }

        if (completedChunks.get() != totalChunks ||
            completedBytes.get() != remaining ||
            received.get() != totalBytes
        ) {
            throw DownloadIntegrityException("文件分块校验未通过（已收 ${received.get()}/$totalBytes 字节）")
        }
        verifyLocalFileLength(tempFile, totalBytes)
        val explicitSha = resumeSession?.explicitSha256
        if (explicitSha != null) {
            verifyFileSha256(tempFile, explicitSha)
        }
        return WorkspaceDownloadResult(
            totalBytes = totalBytes,
            version = expectedVersion,
        )
    }

    private suspend fun downloadUnknownLength(
        firstChunk: WorkspaceBytesChunk,
        tempFile: File,
        chunkSize: Int,
        maxRetriesPerOffset: Int,
        retryDelayMs: (Int) -> Long,
        readChunk: suspend (offset: Long, length: Int) -> WorkspaceBytesChunk,
        onProgress: (receivedBytes: Long, totalBytes: Long?) -> Unit,
    ): WorkspaceDownloadResult {
        val expectedVersion = firstChunk.version
        var offset = 0L

        FileOutputStream(tempFile).use { fos ->
            if (firstChunk.bytes.isNotEmpty()) {
                fos.write(firstChunk.bytes)
                offset += firstChunk.bytes.size.toLong()
                onProgress(offset, null)
            }
            if (firstChunk.eof) {
                return@use
            }

            var retries = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val chunk = try {
                    readChunk(offset, chunkSize)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (di: DownloadIntegrityException) {
                    if (!di.retryable) throw di
                    retries++
                    if (retries > maxRetriesPerOffset) throw di
                    delay(retryDelayMs(retries))
                    continue
                } catch (e: Throwable) {
                    if (!isRetryableError(e)) throw e
                    retries++
                    if (retries > maxRetriesPerOffset) throw e
                    delay(retryDelayMs(retries))
                    continue
                }

                if (chunk.offset != null && chunk.offset != offset) {
                    throw DownloadIntegrityException("数据块偏移不一致（预期 $offset，收到 ${chunk.offset}）")
                }
                if (chunk.totalBytes != null) {
                    throw DownloadIntegrityException("文件总大小在下载期间发生变化（未知 -> ${chunk.totalBytes}）")
                }
                if (chunk.version != expectedVersion) {
                    throw DownloadIntegrityException("源文件版本信息变化或丢失")
                }
                if (chunk.bytes.size > chunkSize) {
                    throw DownloadIntegrityException("返回数据块长度超出请求上限（请求 $chunkSize，收到 ${chunk.bytes.size}）")
                }

                if (chunk.bytes.isEmpty()) {
                    if (chunk.eof) {
                        break
                    }
                    retries++
                    if (retries > maxRetriesPerOffset) {
                        throw DownloadIntegrityException("下载中断：连续收到空数据块且未收到结束标记")
                    }
                    delay(retryDelayMs(retries))
                    continue
                }

                if (offset > Long.MAX_VALUE - chunk.bytes.size.toLong()) {
                    throw DownloadIntegrityException("文件长度溢出")
                }
                fos.write(chunk.bytes)
                offset += chunk.bytes.size.toLong()
                retries = 0
                onProgress(offset, null)
                if (chunk.eof) {
                    break
                }
            }
        }

        verifyLocalFileLength(tempFile, offset)
        return WorkspaceDownloadResult(totalBytes = offset, version = expectedVersion)
    }

    private fun verifyLocalFileLength(file: File, expectedLength: Long) {
        if (!file.exists()) {
            throw DownloadIntegrityException("临时下载文件缺失")
        }
        val actual = file.length()
        if (actual != expectedLength) {
            throw DownloadIntegrityException("写入文件长度不一致（预期 $expectedLength，实际 $actual）")
        }
    }

    /** Streaming SHA-256 verification using a bounded 64 KiB buffer. */
    fun verifyFileSha256(file: File, expectedSha256Hex: String) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) digest.update(buf, 0, n)
            }
        }
        val hex = "0123456789abcdef"
        val raw = digest.digest()
        val out = CharArray(raw.size * 2)
        for (i in raw.indices) {
            val v = raw[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        val actual = String(out)
        if (!actual.equals(expectedSha256Hex, ignoreCase = true)) {
            throw DownloadIntegrityException("文件整件 SHA-256 校验不一致")
        }
    }

    /**
     * Atomically replaces [destFile] with [tempFile] in the same directory.
     * Strictly requires [StandardCopyOption.ATOMIC_MOVE]; never downgrades to non-atomic replacement.
     */
    fun commitTempFileAtomically(tempFile: File, destFile: File) {
        if (!tempFile.exists()) {
            throw DownloadIntegrityException("待提交临时文件不存在")
        }
        val parent = destFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("无法创建下载目标目录")
        }
        try {
            Files.move(
                tempFile.toPath(),
                destFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (e: AtomicMoveNotSupportedException) {
            throw DownloadIntegrityException("当前文件系统不支持原子替换，已保留原文件", retryable = false)
        }
    }

    private fun isRetryableError(t: Throwable): Boolean = when (t) {
        is CancellationException -> false
        is IllegalArgumentException -> false
        is SecurityException -> false
        is IOException -> true
        else -> {
            val msg = t.message.orEmpty().lowercase()
            "timeout" in msg || "timed out" in msg || "reset" in msg ||
                "disconnected" in msg || "eof" in msg || "broken pipe" in msg ||
                "network" in msg || "closed" in msg
        }
    }
}
