package com.bslab.dshmuscle.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32

enum class ChatImageErrorKind { Network, Denied, TooLarge, Corrupt, Changed }

class ChatImageException(
    val kind: ChatImageErrorKind,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    val retryable: Boolean get() = kind == ChatImageErrorKind.Network || kind == ChatImageErrorKind.Changed
}

/** Cache identity: the same path on another computer or in another session is a different image. */
data class ChatImageKey(val hostId: String, val sessionId: String, val path: String) {
    val storageKey: String get() = "$hostId\u0000$sessionId\u0000$path"
}

/** Thread-safe LRU bounded by total weight (bytes), not entry count. */
class BoundedLru<K : Any, V : Any>(private val maxWeight: Long, private val weigh: (V) -> Long) {
    private val map = LinkedHashMap<K, V>(16, 0.75f, true)
    private var weight = 0L

    @Synchronized
    fun get(key: K): V? = map[key]

    @Synchronized
    fun put(key: K, value: V) {
        map.remove(key)?.let { weight -= weigh(it) }
        val w = weigh(value)
        if (w > maxWeight) return
        map[key] = value
        weight += w
        val it = map.entries.iterator()
        while (weight > maxWeight && it.hasNext()) {
            val eldest = it.next()
            weight -= weigh(eldest.value)
            it.remove()
        }
    }

    @Synchronized
    fun remove(key: K): V? = map.remove(key)?.also { weight -= weigh(it) }

    @Synchronized
    fun clear() {
        map.clear()
        weight = 0L
    }

    @get:Synchronized
    val size: Int get() = map.size

    @get:Synchronized
    val totalWeight: Long get() = weight
}

data class FetchedImage(val bytes: ByteArray, val fingerprint: String)

data class NativeChatImageMeta(val totalBytes: Long, val mtimeMs: Long)

/** Bounded, integrity-checked reads of a workspace image through a chunked reader. */
object ChatImageFetcher {
    const val MAX_BYTES = 20L * 1024 * 1024

    /** Memory ceiling when the host does not report the file size (buffer has to grow). */
    const val UNKNOWN_TOTAL_MAX_BYTES = 8L * 1024 * 1024
    const val PROBE_BYTES = 4096

    internal const val NATIVE_FP_PREFIX = "mlnk:"
    internal val NATIVE_FALLBACK_CODES = setOf("BLOB_UNSUPPORTED", "PERMISSION_DENIED", "NOT_FOUND", "TIMEOUT")
    private val FILE_URI_WIN_DRIVE = Regex("^/[A-Za-z]:[/\\\\]")
    private val WIN_ABS_DRIVE = Regex("^[A-Za-z]:[/\\\\]")
    private val DENIED_CODE_MARKERS = listOf(
        "DENIED",
        "NOT_FOUND",
        "NOTFOUND",
        "OUTSIDE_ROOT",
        "OUTSIDE-ROOT",
        "FORBIDDEN",
        "SENSITIVE_PATH",
        "INVALID_PATH",
        "NOT_A_FILE",
        "ENOENT",
        "EACCES",
        "EPERM",
    )
    private val DENIED_MESSAGE_MARKERS = listOf(
        "outside-root",
        "outside the workspace",
        "outside allowed_roots",
        "no such file",
        "permission denied",
    )

    sealed interface RevalidateResult {
        data class UseCache(val networkError: ChatImageException? = null) : RevalidateResult
        data class Fresh(val image: FetchedImage) : RevalidateResult
    }

    /**
     * Normalizes an already percent-decoded path (from [ChatImageRefs]) for native `blob.download`.
     * Does NOT decode `%XX` again and does NOT truncate at `#`, preserving literal `%` and `#`.
     */
    fun normalizeNativeAbsolutePath(path: String): String? {
        var s = path.trim()
        if (s.isEmpty()) return null
        if (s.startsWith("file://", ignoreCase = true)) {
            s = s.substring(7)
            if (s.startsWith("localhost/", ignoreCase = true)) s = s.substring(9)
            if (!s.startsWith("/")) return null
            if (FILE_URI_WIN_DRIVE.containsMatchIn(s)) s = s.substring(1)
        }
        val isAbsolute = s.startsWith("/") || WIN_ABS_DRIVE.containsMatchIn(s) || s.startsWith("\\\\")
        return if (isAbsolute) s else null
    }

    /** Classifies RPC read failures into permanent [ChatImageErrorKind.Denied] vs retryable [ChatImageErrorKind.Network]. */
    fun classifyRpcFailure(code: String, message: String?): ChatImageErrorKind {
        val upperCode = code.trim().uppercase()
        if (DENIED_CODE_MARKERS.any { it in upperCode }) {
            return ChatImageErrorKind.Denied
        }
        if (upperCode.isEmpty() || upperCode == "RPC_ERROR") {
            val lowerMsg = message.orEmpty().lowercase()
            if (DENIED_MESSAGE_MARKERS.any { it in lowerMsg }) {
                return ChatImageErrorKind.Denied
            }
        }
        return ChatImageErrorKind.Network
    }

    /**
     * Revalidates a cached entry (if [knownFp] is non-null) and fetches fresh bytes when needed:
     * - Probe `Network` error keeps the existing cache.
     * - Probe `Denied` error when [downloadNative] is present falls through to native fetch
     *   instead of immediately evicting cross-workspace cached files.
     * - Fetch `Network` error when [knownFp] is non-null keeps the existing cache.
     * - Fetch `Denied` / `Corrupt` / `TooLarge` always throws so the caller evicts stale cache.
     */
    suspend fun revalidateOrFetch(
        knownFp: String?,
        chunkSize: Int,
        tempDir: File,
        maxBytes: Long = MAX_BYTES,
        downloadNative: (suspend (tempFile: File) -> NativeChatImageMeta?)? = null,
        readChunk: suspend (offset: Long, length: Int) -> WorkspaceBytesChunk,
    ): RevalidateResult {
        if (knownFp != null) {
            var probeDeniedFallback = false
            val live = try {
                probe(readChunk)
            } catch (e: ChatImageException) {
                when {
                    e.kind == ChatImageErrorKind.Network -> return RevalidateResult.UseCache(networkError = e)
                    e.kind == ChatImageErrorKind.Denied && downloadNative != null -> {
                        probeDeniedFallback = true
                        null
                    }
                    else -> throw e
                }
            }
            if (!probeDeniedFallback && live != null && fingerprintsMatch(knownFp, live)) {
                return RevalidateResult.UseCache()
            }
        }
        val fetched = try {
            fetchWithNativeFallback(
                chunkSize = chunkSize,
                tempDir = tempDir,
                maxBytes = maxBytes,
                downloadNative = downloadNative,
                readChunk = readChunk,
            )
        } catch (e: ChatImageException) {
            if (e.kind == ChatImageErrorKind.Network && knownFp != null) {
                return RevalidateResult.UseCache(networkError = e)
            }
            throw e
        }
        return RevalidateResult.Fresh(fetched)
    }

    private fun totalOf(chunk: WorkspaceBytesChunk): Long =
        chunk.totalBytes ?: if (chunk.eof) (chunk.offset ?: 0L) + chunk.bytes.size else -1L

    fun fingerprint(version: String?, total: Long, head: ByteArray): String {
        val crc = CRC32()
        crc.update(head, 0, minOf(head.size, PROBE_BYTES))
        return "${version.orEmpty()}|$total|${crc.value}"
    }

    fun nativeFingerprint(mtimeMs: Long, total: Long, head: ByteArray): String =
        fingerprint("$NATIVE_FP_PREFIX$mtimeMs", total, head)

    /**
     * Compares a cached fingerprint against a live probe fingerprint.
     * Entries fetched via native `blob.download` carry an `mlnk:<mtimeMs>` version tag that may
     * differ from RPC `workspace/readBytes`'s optional version string; for those entries match on
     * total byte length and head CRC32 so re-entering a session does not force a re-download.
     */
    fun fingerprintsMatch(knownFp: String, liveFp: String): Boolean {
        if (knownFp == liveFp) return true
        if (knownFp.startsWith(NATIVE_FP_PREFIX) || liveFp.startsWith(NATIVE_FP_PREFIX)) {
            val a = knownFp.split('|')
            val b = liveFp.split('|')
            if (a.size == 3 && b.size == 3) {
                return a[1] == b[1] && a[2] == b[2]
            }
        }
        return false
    }

    suspend fun fetchWithNativeFallback(
        chunkSize: Int,
        tempDir: File,
        maxBytes: Long = MAX_BYTES,
        downloadNative: (suspend (tempFile: File) -> NativeChatImageMeta?)? = null,
        readChunk: suspend (offset: Long, length: Int) -> WorkspaceBytesChunk,
    ): FetchedImage {
        if (downloadNative != null) {
            tempDir.mkdirs()
            val tempFile = File.createTempFile("chat-img-", ".part", tempDir)
            try {
                val meta = try {
                    downloadNative(tempFile)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: ChatImageException) {
                    throw e
                } catch (e: com.bslab.dshmuscle.PocketFailure) {
                    if (e.code.uppercase() in NATIVE_FALLBACK_CODES) {
                        null
                    } else {
                        throw ChatImageException(ChatImageErrorKind.Network, e.message ?: e.code, e)
                    }
                } catch (e: Throwable) {
                    throw ChatImageException(ChatImageErrorKind.Network, e.message ?: "读取失败", e)
                }
                if (meta != null) {
                    val actualSize = tempFile.length()
                    if (meta.totalBytes > maxBytes || actualSize > maxBytes) {
                        throw ChatImageException(ChatImageErrorKind.TooLarge, "图片超过预览上限")
                    }
                    if (actualSize <= 0L) {
                        throw ChatImageException(ChatImageErrorKind.Corrupt, "图片文件为空")
                    }
                    val bytes = try {
                        tempFile.readBytes()
                    } catch (e: OutOfMemoryError) {
                        throw ChatImageException(ChatImageErrorKind.TooLarge, "内存不足，无法预览", e)
                    }
                    if (bytes.isEmpty()) {
                        throw ChatImageException(ChatImageErrorKind.Corrupt, "图片文件为空")
                    }
                    return FetchedImage(bytes, nativeFingerprint(meta.mtimeMs, bytes.size.toLong(), bytes))
                }
            } finally {
                runCatching { tempFile.delete() }
                runCatching { File("${tempFile.absolutePath}.mlnk-meta").delete() }
            }
        }
        return fetch(chunkSize, maxBytes = maxBytes, readChunk = readChunk)
    }

    /** Rejects blocks that do not answer the request that was made. */
    private fun check(chunk: WorkspaceBytesChunk, offset: Long, length: Int, declared: Long?) {
        if (chunk.offset != null && chunk.offset != offset) {
            throw ChatImageException(ChatImageErrorKind.Corrupt, "数据块位置与请求不符")
        }
        if (chunk.bytes.size > length) {
            throw ChatImageException(ChatImageErrorKind.Corrupt, "数据块超过请求长度")
        }
        if (declared != null && chunk.totalBytes != null && chunk.totalBytes != declared) {
            throw ChatImageException(ChatImageErrorKind.Changed, "图片大小在读取过程中变化")
        }
    }

    /** Cheap freshness check: size, version metadata and a checksum of the first bytes. */
    suspend fun probe(readChunk: suspend (offset: Long, length: Int) -> WorkspaceBytesChunk): String {
        val c = readChunk(0L, PROBE_BYTES)
        check(c, 0L, PROBE_BYTES, null)
        return fingerprint(c.version, totalOf(c), c.bytes)
    }

    suspend fun fetch(
        chunkSize: Int,
        maxBytes: Long = MAX_BYTES,
        readChunk: suspend (offset: Long, length: Int) -> WorkspaceBytesChunk,
    ): FetchedImage {
        require(chunkSize > 0) { "chunkSize must be positive" }
        val first = readChunk(0L, chunkSize)
        check(first, 0L, chunkSize, null)
        if (first.bytes.isEmpty()) throw ChatImageException(ChatImageErrorKind.Corrupt, "图片文件为空")
        val declared = first.totalBytes
        if (declared != null && declared > maxBytes) {
            throw ChatImageException(ChatImageErrorKind.TooLarge, "图片超过预览上限")
        }
        val tooLarge = ChatImageException(ChatImageErrorKind.TooLarge, "图片超过预览上限")
        // Known size: one exact allocation filled block by block. Unknown size: bounded growth.
        val exact: ByteArray? = try {
            declared?.let { ByteArray(it.toInt()) }
        } catch (e: OutOfMemoryError) {
            throw ChatImageException(ChatImageErrorKind.TooLarge, "内存不足，无法预览", e)
        }
        val unknownCap = minOf(maxBytes, UNKNOWN_TOTAL_MAX_BYTES)
        val growable = if (exact == null) ByteArrayOutputStream(minOf(first.bytes.size.toLong() * 2, unknownCap, 1L shl 20).toInt().coerceAtLeast(32)) else null
        var offset = 0L
        fun append(chunk: WorkspaceBytesChunk) {
            val n = chunk.bytes.size
            if (exact != null) {
                if (offset + n > exact.size) throw ChatImageException(ChatImageErrorKind.Corrupt, "图片大小与电脑报告不一致")
                System.arraycopy(chunk.bytes, 0, exact, offset.toInt(), n)
            } else {
                if (offset + n > unknownCap) throw tooLarge
                growable!!.write(chunk.bytes)
            }
            offset += n
        }
        append(first)
        var eof = first.eof
        while (!(eof || (declared != null && offset >= declared))) {
            val remaining = if (declared != null) declared - offset else unknownCap + 1 - offset
            val len = minOf(chunkSize.toLong(), remaining).toInt().coerceAtLeast(1)
            val chunk = readChunk(offset, len)
            check(chunk, offset, len, declared)
            if (first.version != null && chunk.version != null && chunk.version != first.version) {
                throw ChatImageException(ChatImageErrorKind.Changed, "图片在读取过程中被更新")
            }
            if (chunk.bytes.isEmpty()) {
                throw ChatImageException(ChatImageErrorKind.Network, "图片数据不完整")
            }
            append(chunk)
            eof = chunk.eof
        }
        if (declared != null && offset != declared) {
            throw ChatImageException(ChatImageErrorKind.Corrupt, "图片大小与电脑报告不一致")
        }
        if (offset == 0L) throw ChatImageException(ChatImageErrorKind.Corrupt, "图片文件为空")
        val all = exact ?: growable!!.toByteArray()
        return FetchedImage(all, fingerprint(first.version, totalOf(first), all))
    }
}

object ChatImageDecoding {
    const val MAX_DIMENSION = 1600
    const val MAX_PIXELS = 64L * 1024 * 1024

    /** Power-of-two subsampling so the longest edge ends up at most [maxDim] (never below 1). */
    fun sampleSize(width: Int, height: Int, maxDim: Int = MAX_DIMENSION): Int {
        if (width <= 0 || height <= 0 || maxDim <= 0) return 1
        val longest = maxOf(width, height)
        var s = 1
        while (longest / s > maxDim && s < (1 shl 16)) s *= 2
        return s
    }

    fun withinPixelBudget(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && width.toLong() * height.toLong() <= MAX_PIXELS
}

/** Disk cache of raw image bytes with a freshness fingerprint; LRU-pruned by size and count. */
class ChatImageDisk(
    private val dir: File,
    private val maxBytes: Long = 64L * 1024 * 1024,
    private val maxFiles: Int = 120,
) {
    class Entry(val fingerprint: String, val bytes: ByteArray)

    private fun nameFor(storageKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(storageKey.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) } + ".img"
    }

    private fun fileFor(storageKey: String) = File(dir, nameFor(storageKey))

    @Synchronized
    fun get(storageKey: String): Entry? {
        val f = fileFor(storageKey)
        if (!f.isFile) return null
        return try {
            val entry = DataInputStream(BufferedInputStream(f.inputStream(), 8192)).use { din ->
                val h = readHeader(din, f.length()) ?: return@use null
                // Exact-size allocation from the file length: no growth, no second copy.
                val bytes = ByteArray(h.length.toInt())
                din.readFully(bytes)
                Entry(h.fingerprint, bytes)
            }
            if (entry == null) f.delete() else f.setLastModified(System.currentTimeMillis())
            entry
        } catch (_: IOException) {
            f.delete()
            null
        }
    }

    private class Header(val fingerprint: String, val length: Long)

    private fun readHeader(din: DataInputStream, fileLength: Long): Header? {
        val n = din.readInt()
        if (n <= 0 || n > 1024 || 4L + n >= fileLength) return null
        val fp = ByteArray(n)
        din.readFully(fp)
        val length = fileLength - 4L - n
        if (length <= 0 || length > minOf(maxBytes, ChatImageFetcher.MAX_BYTES)) return null
        return Header(String(fp, Charsets.UTF_8), length)
    }

    /** Streams the cached original bytes into [target] (no in-memory copy); returns the fingerprint. */
    @Synchronized
    fun copyTo(storageKey: String, target: File): String? {
        val f = fileFor(storageKey)
        if (!f.isFile) return null
        return try {
            DataInputStream(BufferedInputStream(f.inputStream(), 64 * 1024)).use { din ->
                val h = readHeader(din, f.length()) ?: return@use null
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var left = h.length
                    while (left > 0) {
                        val n = din.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) throw java.io.EOFException()
                        out.write(buf, 0, n)
                        left -= n
                    }
                }
                h.fingerprint
            }
        } catch (_: IOException) {
            null
        }
    }

    @Synchronized
    fun fingerprintOf(storageKey: String): String? {
        val f = fileFor(storageKey)
        if (!f.isFile) return null
        return try {
            DataInputStream(BufferedInputStream(f.inputStream(), 1024)).use { readHeader(it, f.length())?.fingerprint }
        } catch (_: IOException) {
            null
        }
    }

    @Synchronized
    fun put(storageKey: String, fingerprint: String, bytes: ByteArray) {
        if (bytes.size.toLong() > maxBytes) return
        val target = fileFor(storageKey)
        val tmp = File(dir, target.name + ".tmp")
        try {
            dir.mkdirs()
            val fp = fingerprint.toByteArray(Charsets.UTF_8)
            DataOutputStream(tmp.outputStream().buffered()).use { dos ->
                dos.writeInt(fp.size)
                dos.write(fp)
                dos.write(bytes)
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            prune()
        } catch (_: IOException) {
            tmp.delete()
        }
    }

    @Synchronized
    fun remove(storageKey: String) {
        fileFor(storageKey).delete()
    }

    @Synchronized
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    @Synchronized
    fun prune() {
        val files = dir.listFiles() ?: return
        val staleCutoff = System.currentTimeMillis() - 60L * 60_000L
        files.filter { it.name.endsWith(".tmp") && it.lastModified() < staleCutoff }.forEach { it.delete() }
        val images = files.filter { it.isFile && it.name.endsWith(".img") }.sortedByDescending { it.lastModified() }
        var total = 0L
        images.forEachIndexed { index, f ->
            total += f.length()
            if (index >= maxFiles || total > maxBytes) {
                total -= f.length()
                f.delete()
            }
        }
    }
}

/**
 * Shares one running job per key between concurrent callers. The job is cancelled when its last
 * waiter goes away, so scrolling a preview out of view stops its download.
 */
class SingleFlight<K : Any, V>(private val scope: CoroutineScope) {
    private class Flight<V> {
        lateinit var deferred: Deferred<V>
        var waiters = 0
    }

    private val lock = Any()
    private val flights = HashMap<K, Flight<V>>()

    val activeCount: Int get() = synchronized(lock) { flights.size }

    suspend fun run(key: K, block: suspend () -> V): V {
        val flight = synchronized(lock) {
            val existing = flights[key]
            if (existing != null) {
                existing.waiters++
                existing
            } else {
                val f = Flight<V>()
                f.waiters = 1
                f.deferred = scope.async(start = CoroutineStart.LAZY) {
                    try {
                        block()
                    } finally {
                        synchronized(lock) { if (flights[key] === f) flights.remove(key) }
                    }
                }
                flights[key] = f
                f
            }
        }
        flight.deferred.start()
        try {
            return flight.deferred.await()
        } finally {
            val cancel = synchronized(lock) {
                flight.waiters--
                val last = flight.waiters == 0 && !flight.deferred.isCompleted
                if (last && flights[key] === flight) flights.remove(key)
                last
            }
            if (cancel) flight.deferred.cancel()
        }
    }
}
