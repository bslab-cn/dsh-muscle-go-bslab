package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.FileDownload
import com.bslab.dshmuscle.PocketFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class NativeBlobDownloadResult(
    val totalBytes: Long,
    val sha256: String,
    val route: String,
)

/**
 * Executes workspace file downloads with native Muscle Link binary streaming (when active),
 * LAN-HTTP-first streaming (`Proxy.NO_PROXY`), automatic `/dsh-host` capability re-probing,
 * resilient chunked fallback with resume verification, atomic commit, and bounded cache pruning.
 */
class WorkspaceDownloadCoordinator(
    private val resumeStore: WorkspaceResumeStore,
    private val transientErrorCodes: Set<String>,
    private val hasHostOps: () -> Boolean,
    private val fetchCommands: suspend (sessionId: String) -> List<SlashCommand>,
    private val onHostOpsDiscovered: (sessionId: String, commands: List<SlashCommand>) -> Unit,
    private val executeCommand: suspend (sessionId: String, line: String) -> String?,
    private val readWorkspaceBytes: suspend (sessionId: String, path: String, offset: Long, length: Int) -> WorkspaceBytesChunk,
    private val findCoveringSession: (path: String, excludeSid: String) -> String?,
    private val isLanRpcActive: () -> Boolean,
    private val commitAtomically: (tempFile: File, destFile: File) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val isNativeDirectActive: () -> Boolean = { false },
    private val nativeBinaryDownloader: (suspend (cleanPath: String, tmpFile: File, resumeOffset: Long, onProgress: (Long, Long) -> Unit) -> NativeBlobDownloadResult?)? = null,
) {
    sealed interface LanDirectAttempt {
        data object Succeeded : LanDirectAttempt
        data class Fallback(val reason: String) : LanDirectAttempt
    }

    private sealed interface NativeDownloadOutcome {
        data object Succeeded : NativeDownloadOutcome
        data class Fallback(val reason: String? = null) : NativeDownloadOutcome
    }

    suspend fun downloadToDestination(
        hostId: String?,
        sessionId: String,
        cleanPath: String,
        fileName: String,
        tmpFile: File,
        destFile: File,
        cacheBaseDir: File,
        startedAtMs: Long,
        isCurrent: () -> Boolean,
        onProgress: (FileDownload) -> Unit,
    ) {
        val nativeDl = nativeBinaryDownloader
        var nativeFallbackReason: String? = null
        if (nativeDl != null && !cleanPath.endsWith("/")) {
            when (val nativeOutcome = tryNativeBinaryDownload(
                nativeDl = nativeDl,
                cleanPath = cleanPath,
                fileName = fileName,
                tmpFile = tmpFile,
                startedAtMs = startedAtMs,
                isCurrent = isCurrent,
                onProgress = onProgress,
            )) {
                NativeDownloadOutcome.Succeeded -> {
                    if (!commitAtomically(tmpFile, destFile)) {
                        throw CancellationException("Download superseded or host changed before commit")
                    }
                    pruneDownloadCache(cacheBaseDir, keep = destFile, nowMs = clock())
                    return
                }
                is NativeDownloadOutcome.Fallback -> {
                    nativeFallbackReason = nativeOutcome.reason
                }
            }
        }

        val lanAttempt = tryLanDirectDownload(
            sid = sessionId,
            cleanPath = cleanPath,
            tmp = tmpFile,
            fileName = fileName,
            startedAt = startedAtMs,
            onProgress = onProgress,
        )
        if (lanAttempt is LanDirectAttempt.Fallback) {
            val combinedReason = listOfNotNull(nativeFallbackReason, lanAttempt.reason)
                .filter { it.isNotBlank() }
                .joinToString("，")
            downloadViaChunks(
                hostId = hostId,
                currentSid = sessionId,
                cleanPath = cleanPath,
                fileName = fileName,
                tmpFile = tmpFile,
                destFile = destFile,
                startedAt = startedAtMs,
                fallbackReason = combinedReason,
                isCurrent = isCurrent,
                onProgress = onProgress,
            )
        } else {
            if (!commitAtomically(tmpFile, destFile)) {
                throw CancellationException("Download superseded or host changed before commit")
            }
        }
        pruneDownloadCache(cacheBaseDir, keep = destFile, nowMs = clock())
    }

    private suspend fun tryNativeBinaryDownload(
        nativeDl: suspend (cleanPath: String, tmpFile: File, resumeOffset: Long, onProgress: (Long, Long) -> Unit) -> NativeBlobDownloadResult?,
        cleanPath: String,
        fileName: String,
        tmpFile: File,
        startedAtMs: Long,
        isCurrent: () -> Boolean,
        onProgress: (FileDownload) -> Unit,
    ): NativeDownloadOutcome {
        val sidecarFile = File("${tmpFile.absolutePath}.mlnk-meta")
        val initialDirect = isNativeDirectActive()
        var attempt = 0
        val maxRetries = 3
        var activeRoute = "relay_mlnk"
        var forceFresh = false
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) {
                throw CancellationException("Download superseded or host changed")
            }
            val resumeOffset = if (attempt > 0 && !forceFresh && tmpFile.exists() && tmpFile.length() > 0L) {
                tmpFile.length()
            } else {
                0L
            }
            forceFresh = false
            val lastUiMs = AtomicLong(0L)
            try {
                val res = nativeDl(cleanPath, tmpFile, resumeOffset) { received, total ->
                    val now = clock()
                    val prev = lastUiMs.get()
                    if (now - prev >= 60L || (total > 0L && received >= total)) {
                        lastUiMs.set(now)
                        val elapsed = (now - startedAtMs).coerceAtLeast(1L)
                        val netBytes = (received - resumeOffset).coerceAtLeast(0L)
                        val bps = (netBytes * 1000L) / elapsed
                        val isDirect = initialDirect || activeRoute == "direct_lan" || activeRoute == "direct_ipv6" || activeRoute == "direct_quic_lan" || activeRoute == "direct_quic_ipv6"
                        onProgress(
                            FileDownload(
                                name = fileName,
                                received = received,
                                total = total.takeIf { it >= 0L },
                                bytesPerSec = bps,
                                lanDirect = isDirect,
                                reusedBytes = resumeOffset,
                                route = if (isDirect) DownloadRoute.LanHttp else DownloadRoute.Relay,
                            ),
                        )
                    }
                } ?: run {
                    sidecarFile.delete()
                    return NativeDownloadOutcome.Fallback()
                }
                activeRoute = res.route
                sidecarFile.delete()
                val isDirect = DownloadRouteFormatter.isDirectTransportRoute(res.route)
                val elapsed = (clock() - startedAtMs).coerceAtLeast(1L)
                val netBytes = (res.totalBytes - resumeOffset).coerceAtLeast(0L)
                onProgress(
                    FileDownload(
                        name = fileName,
                        received = res.totalBytes,
                        total = res.totalBytes,
                        bytesPerSec = (netBytes * 1000L) / elapsed,
                        lanDirect = isDirect,
                        reusedBytes = resumeOffset,
                        route = if (isDirect) DownloadRoute.LanHttp else DownloadRoute.Relay,
                    ),
                )
                return NativeDownloadOutcome.Succeeded
            } catch (ce: CancellationException) {
                if (tmpFile.exists()) runCatching { tmpFile.delete() }
                if (sidecarFile.exists()) runCatching { sidecarFile.delete() }
                throw ce
            } catch (pf: PocketFailure) {
                if (pf.code == "CANCELLED") {
                    if (tmpFile.exists()) tmpFile.delete()
                    if (sidecarFile.exists()) sidecarFile.delete()
                    throw CancellationException("下载已取消")
                }
                if (pf.code in NATIVE_FALLBACK_CODES) {
                    if (tmpFile.exists()) tmpFile.delete()
                    if (sidecarFile.exists()) sidecarFile.delete()
                    val reason = when (pf.code) {
                        "PERMISSION_DENIED" -> "原生通道无权限或打开超时"
                        "TIMEOUT" -> "原生通道打开超时"
                        "NOT_FOUND" -> "原生通道未找到文件"
                        else -> null
                    }
                    return NativeDownloadOutcome.Fallback(reason)
                }
                val mustResetFromZero = pf.code in NATIVE_RESET_FROM_ZERO_CODES
                if (mustResetFromZero && attempt < maxRetries) {
                    if (tmpFile.exists()) tmpFile.delete()
                    if (sidecarFile.exists()) sidecarFile.delete()
                    forceFresh = true
                    attempt++
                    kotlinx.coroutines.delay(200L * attempt)
                    continue
                }
                val retryable = pf.code in transientErrorCodes || pf.code == "DISCONNECTED" || pf.code == "IO_ERROR"
                if (!retryable || attempt >= maxRetries) throw pf
                attempt++
                kotlinx.coroutines.delay(200L * attempt)
            }
        }
    }

    suspend fun tryLanDirectDownload(
        sid: String,
        cleanPath: String,
        tmp: File,
        fileName: String,
        startedAt: Long,
        onProgress: (FileDownload) -> Unit,
    ): LanDirectAttempt {
        if (!hasHostOps()) {
            val refreshedCommands = try {
                withTimeoutOrNull(1_500L) { fetchCommands(sid) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (refreshedCommands != null && refreshedCommands.any {
                it.name.trim().removePrefix("/").lowercase() in HOST_OPS_COMMANDS
            }) {
                onHostOpsDiscovered(sid, refreshedCommands)
            } else {
                return LanDirectAttempt.Fallback("未检测到电脑端直连插件")
            }
        }
        if (cleanPath.endsWith("/")) return LanDirectAttempt.Fallback("目录不支持直传")
        val rawText = try {
            withTimeoutOrNull(2_200L) {
                executeCommand(sid, "/dsh-host lan-ticket $cleanPath")
            } ?: return LanDirectAttempt.Fallback("局域网取票超时")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return LanDirectAttempt.Fallback(DownloadRouteFormatter.classifyTicketError(t))
        }
        val ticket = when (val parsed = LanTicket.parseDetailed(rawText)) {
            is LanTicketParseResult.Ok -> parsed.ticket
            is LanTicketParseResult.Rejected -> return LanDirectAttempt.Fallback(parsed.reason)
        }

        var lastFailureReason = "局域网端口不通"
        for (urlStr in ticket.urls) {
            currentCoroutineContext().ensureActive()
            val ok = try {
                val conn = (URL(urlStr).openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
                    connectTimeout = 1_200
                    readTimeout = 15_000
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    setRequestProperty("Accept-Encoding", "identity")
                }
                try {
                    val statusCode = conn.responseCode
                    val contentLength = parseContentLengthHeader(conn)
                    val validation = LanDownloadValidator.validateResponse(
                        statusCode = statusCode,
                        ticketSize = ticket.expectedSize,
                        contentLengthHeader = contentLength,
                        contentEncoding = conn.contentEncoding,
                    )
                    if (!validation.accepted || validation.expectedLength == null) {
                        lastFailureReason = "局域网校验未通过"
                        false
                    } else {
                        val expectedLen = validation.expectedLength
                        var received = 0L
                        var lastUiMs = 0L
                        var exceeded = false
                        conn.inputStream.use { input ->
                            FileOutputStream(tmp).use { fos ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    if (n == 0) continue
                                    if (n.toLong() > expectedLen - received) {
                                        exceeded = true
                                        break
                                    }
                                    fos.write(buf, 0, n)
                                    received += n
                                    val now = clock()
                                    if (now - lastUiMs >= 100L || received >= expectedLen) {
                                        lastUiMs = now
                                        val elapsed = (now - startedAt).coerceAtLeast(1L)
                                        val bps = (received * 1000L) / elapsed
                                        onProgress(
                                            FileDownload(
                                                name = fileName,
                                                received = received,
                                                total = expectedLen,
                                                bytesPerSec = bps,
                                                lanDirect = true,
                                                route = DownloadRoute.LanHttp,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                        val valid = !exceeded && LanDownloadValidator.verifyReceivedLength(received, expectedLen) &&
                            tmp.exists() && tmp.length() == received
                        if (!valid) lastFailureReason = "局域网传输不完整"
                        valid
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (ce: CancellationException) {
                if (tmp.exists()) tmp.delete()
                throw ce
            } catch (_: Throwable) {
                lastFailureReason = "局域网端口不通"
                false
            }
            if (ok) return LanDirectAttempt.Succeeded
            if (tmp.exists()) tmp.delete()
        }
        return LanDirectAttempt.Fallback(lastFailureReason)
    }

    private suspend fun downloadViaChunks(
        hostId: String?,
        currentSid: String,
        cleanPath: String,
        fileName: String,
        tmpFile: File,
        destFile: File,
        startedAt: Long,
        fallbackReason: String,
        isCurrent: () -> Boolean,
        onProgress: (FileDownload) -> Unit,
    ) {
        val initialViaLanRpc = isLanRpcActive()
        onProgress(
            FileDownload(
                name = fileName,
                received = 0L,
                total = null,
                bytesPerSec = 0L,
                lanDirect = initialViaLanRpc,
                route = if (initialViaLanRpc) DownloadRoute.LanRpc else DownloadRoute.Relay,
                fallbackReason = if (initialViaLanRpc) null else fallbackReason,
            ),
        )
        val chunkSize = WorkspaceDownloadEngine.DEFAULT_CHUNK_SIZE
        var activeSid = currentSid
        val firstChunk = try {
            readWorkspaceBytes(activeSid, cleanPath, 0L, chunkSize)
        } catch (e: PocketFailure) {
            if (WorkspacePathMatcher.isWorkspacePathDeniedCode(e.code)) {
                val altSid = findCoveringSession(cleanPath, currentSid)
                if (altSid != null) {
                    activeSid = altSid
                    readWorkspaceBytes(activeSid, cleanPath, 0L, chunkSize)
                } else if (!WorkspacePathMatcher.isOutsideRootDenial(e.message)) {
                    throw e
                } else {
                    val parentDir = WorkspacePathMatcher.parentDirectory(cleanPath)
                    val detail = if (parentDir.isNotBlank()) {
                        "该文件不在当前会话的工作区内，请先将「$parentDir」添加为工作区（或升级电脑端远程插件并开启完全访问）后再打开"
                    } else {
                        "该文件不在当前会话的工作区内，请先将目标目录添加为工作区后再打开"
                    }
                    throw PocketFailure(e.code, detail)
                }
            } else {
                throw e
            }
        }

        val reusedTotal = AtomicLong(0L)
        val resumeSession: WorkspaceResumeSession? = resumeStore.openSession(
            WorkspaceResumeKeyInput(
                hostId = hostId,
                activeSessionId = activeSid,
                path = cleanPath,
                fileVersion = firstChunk.version,
                totalBytes = firstChunk.totalBytes,
                chunkSize = chunkSize,
                firstChunkBytes = firstChunk.bytes,
            ),
        )
        try {
            var lastUiMs = 0L
            val updateProgress: (Long, Long?) -> Unit = { got, totalBytes ->
                val now = clock()
                if (now - lastUiMs >= 60L || (totalBytes != null && got >= totalBytes)) {
                    lastUiMs = now
                    val elapsedMs = (now - startedAt).coerceAtLeast(1L)
                    val reused = reusedTotal.get()
                    val netBytes = (got - reused).coerceAtLeast(0L)
                    val bps = (netBytes * 1000L) / elapsedMs
                    val viaLanRpc = isLanRpcActive()
                    onProgress(
                        FileDownload(
                            name = fileName,
                            received = got,
                            total = totalBytes,
                            bytesPerSec = bps,
                            lanDirect = viaLanRpc,
                            reusedBytes = reused,
                            route = if (viaLanRpc) DownloadRoute.LanRpc else DownloadRoute.Relay,
                            fallbackReason = if (viaLanRpc) null else fallbackReason,
                        ),
                    )
                }
            }

            try {
                WorkspaceDownloadEngine.downloadToFile(
                    firstChunk = firstChunk,
                    tempFile = tmpFile,
                    chunkSize = chunkSize,
                    maxConcurrency = WorkspaceDownloadEngine.MAX_CONCURRENCY,
                    maxRetriesPerOffset = WorkspaceDownloadEngine.MAX_RETRIES_PER_OFFSET,
                    resumeSession = resumeSession,
                    onReusedProgress = { delta -> reusedTotal.addAndGet(delta) },
                    readChunk = { offset, length ->
                        if (!isCurrent()) {
                            throw CancellationException("Download superseded or host changed")
                        }
                        try {
                            readWorkspaceBytes(activeSid, cleanPath, offset, length)
                        } catch (pf: PocketFailure) {
                            val retryable = pf.code in transientErrorCodes
                            throw DownloadIntegrityException(pf.message ?: pf.code, retryable = retryable)
                        }
                    },
                    onProgress = updateProgress,
                )
            } catch (di: DownloadIntegrityException) {
                if (!di.retryable && di.message?.contains("SHA-256") == true) {
                    resumeSession?.deleteCache()
                }
                throw di
            }

            if (resumeSession != null && resumeSession.hasReusedBytes()) {
                val freshFirst = try {
                    readWorkspaceBytes(activeSid, cleanPath, 0L, firstChunk.bytes.size)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (pf: PocketFailure) {
                    throw DownloadIntegrityException(pf.message ?: pf.code, retryable = false)
                }
                try {
                    resumeSession.verifyFreshFirstChunk(freshFirst)
                } catch (mismatch: DownloadIntegrityException) {
                    resumeSession.deleteCache()
                    throw mismatch
                }
            }

            if (!commitAtomically(tmpFile, destFile)) {
                throw CancellationException("Download superseded or host changed before commit")
            }
            resumeSession?.deleteCache()
        } finally {
            resumeSession?.close()
        }
    }

    companion object {
        private val HOST_OPS_COMMANDS = setOf("dsh-host", "screen-off", "screen-on")
        private val NATIVE_FALLBACK_CODES = setOf("BLOB_UNSUPPORTED", "PERMISSION_DENIED", "NOT_FOUND", "TIMEOUT")
        private val NATIVE_RESET_FROM_ZERO_CODES = setOf(
            "OFFSET_OUT_OF_RANGE",
            "RESUME_OFFSET_INVALID",
            "OFFSET_MISMATCH",
            "BLOB_MODIFIED",
            "LENGTH_MISMATCH",
            "CHECKSUM_MISMATCH",
        )
        private const val STALE_PART_TTL_MS = 60L * 60_000L
        private const val MAX_CACHED_EXTRA_FILES = 11
        private const val MAX_CACHE_BYTES = 150L * 1024 * 1024

        fun parseContentLengthHeader(conn: HttpURLConnection): Long? {
            val raw = conn.getHeaderField("Content-Length")?.trim()
            if (!raw.isNullOrEmpty()) {
                return raw.toLongOrNull() ?: -1L
            }
            return conn.contentLengthLong.takeIf { it >= 0L }
        }

        fun pruneDownloadCache(dir: File, keep: File, nowMs: Long = System.currentTimeMillis()) {
            runCatching {
                val keepPath = keep.canonicalPath
                val staleCutoffMs = nowMs - STALE_PART_TTL_MS
                val allFiles = mutableListOf<File>()
                dir.walkBottomUp().forEach { f ->
                    if (f.isFile) {
                        if (f.name.endsWith(".part")) {
                            if (f.lastModified() < staleCutoffMs) runCatching { f.delete() }
                        } else if (f.canonicalPath != keepPath) {
                            allFiles.add(f)
                        }
                    } else if (f.isDirectory && f != dir && f.listFiles().isNullOrEmpty()) {
                        runCatching { f.delete() }
                    }
                }
                var totalBytes = keep.length()
                allFiles.sortedByDescending { it.lastModified() }.forEachIndexed { index, f ->
                    totalBytes += f.length()
                    if (index >= MAX_CACHED_EXTRA_FILES || totalBytes > MAX_CACHE_BYTES) {
                        runCatching { f.delete() }
                        val parent = f.parentFile
                        if (parent != null && parent != dir && parent.listFiles().isNullOrEmpty()) {
                            runCatching { parent.delete() }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Cross-platform workspace path helpers supporting POSIX (`/a/b`), Windows drive (`C:\a\b`,
 * `C:/a/b`, `/C:/a/b`), and UNC (`\\server\share\a`) paths without relying on the Android JVM's
 * local OS path conventions.
 */
object WorkspacePathMatcher {
    private val FILE_URI_WIN_DRIVE = Regex("^/[A-Za-z]:[/\\\\]")
    private val WIN_DRIVE_PATH = Regex("^[A-Za-z]:[/\\\\].*")
    private val WIN_DRIVE_EXACT = Regex("^[A-Za-z]:$")

    fun isWorkspacePathDeniedCode(code: String): Boolean =
        code == "WORKSPACE_PATH_DENIED" || code.endsWith("_WORKSPACE_PATH_DENIED")

    fun isOutsideRootDenial(message: String?): Boolean {
        val lower = message.orEmpty().lowercase(Locale.ROOT)
        if ("symlink" in lower || "symbolic link" in lower) return false
        if ("protected" in lower) return false
        if ("not a regular file" in lower || "not a directory" in lower) return false
        return true
    }

    fun normalizeDownloadPath(rawPath: String, decode: (String) -> String): String {
        var s = rawPath.trim()
        if (s.startsWith("file://", ignoreCase = true)) {
            s = s.substring(7)
            if (s.startsWith("localhost/", ignoreCase = true)) {
                s = s.substring(9)
            }
        }
        s = s.substringBefore('#')
        s = decode(s)
        if (FILE_URI_WIN_DRIVE.containsMatchIn(s)) {
            s = s.substring(1)
        }
        return s
    }

    fun parentDirectory(path: String): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return ""
        val lastSep = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
        if (lastSep < 0) return ""
        if (lastSep == 0) return "/"
        if (lastSep == 2 && trimmed[1] == ':' && trimmed[0].isLetter()) {
            return trimmed.substring(0, 3)
        }
        return trimmed.substring(0, lastSep)
    }

    fun pathContains(baseDir: String, targetPath: String): Boolean {
        val base = canonicalKey(baseDir) ?: return false
        val target = canonicalKey(targetPath) ?: return false
        if (base.kind != target.kind) return false
        if (base.normalized == target.normalized) return true
        if (base.normalized == "/") return target.normalized.startsWith("/")
        return target.normalized.startsWith("${base.normalized}/")
    }

    fun normalizedBaseLength(baseDir: String): Int =
        canonicalKey(baseDir)?.normalized?.length ?: 0

    private enum class PathKind { Unix, WindowsDrive, Unc }

    private data class CanonicalPath(val kind: PathKind, val normalized: String)

    private fun canonicalKey(raw: String): CanonicalPath? {
        var p = raw.trim()
        if (p.isEmpty()) return null
        if (FILE_URI_WIN_DRIVE.containsMatchIn(p)) {
            p = p.substring(1)
        }
        val slash = p.replace('\\', '/')
        val kind = when {
            slash.startsWith("//") && slash.length > 2 -> PathKind.Unc
            WIN_DRIVE_PATH.matches(slash) || WIN_DRIVE_EXACT.matches(slash) -> PathKind.WindowsDrive
            slash.startsWith("/") -> PathKind.Unix
            else -> return null
        }
        val collapsed = when (kind) {
            PathKind.Unc -> "//" + slash.drop(2).replace(Regex("/+"), "/").trimEnd('/')
            PathKind.WindowsDrive -> {
                val clean = slash.replace(Regex("/+"), "/").trimEnd('/')
                clean.lowercase(Locale.ROOT)
            }
            PathKind.Unix -> {
                val clean = slash.replace(Regex("/+"), "/").trimEnd('/')
                if (clean.isEmpty()) "/" else clean
            }
        }
        val body = when (kind) {
            PathKind.Unc -> collapsed.drop(2)
            PathKind.WindowsDrive -> collapsed.drop(2).trimStart('/')
            PathKind.Unix -> collapsed.trimStart('/')
        }
        if (body.split('/').any { it == ".." }) return null
        val normalized = if (kind == PathKind.Unc) collapsed.lowercase(Locale.ROOT) else collapsed
        return CanonicalPath(kind, normalized)
    }
}
