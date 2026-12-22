package com.bslab.dshmuscle.data

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Inputs identifying a resumable workspace transfer.
 * No raw field is ever written to cache directory names or metadata files; only SHA-256 digests are stored.
 */
data class WorkspaceResumeKeyInput(
    val hostId: String?,
    val activeSessionId: String?,
    val path: String,
    val fileVersion: String?,
    val totalBytes: Long?,
    val chunkSize: Int,
    val firstChunkBytes: ByteArray,
)

/** Active per-transfer handle bound to one validated resume cache directory. */
class WorkspaceResumeSession internal constructor(
    private val store: WorkspaceResumeStore,
    private val canonicalRoot: String,
    val key: String,
    val dir: File,
    val explicitSha256: String?,
    val expectedVersion: String,
    val expectedTotalBytes: Long,
    val expectedFirstChunk: ByteArray,
) : AutoCloseable {
    private val reused = AtomicLong(0L)
    private val closed = AtomicBoolean(false)
    // Lock order is always ioLock -> rootState; rootState never acquires ioLock.
    private val ioLock = Any()

    fun reusedBytes(): Long = reused.get()

    fun hasReusedBytes(): Boolean = reused.get() > 0L

    /** Loads and verifies a cached full segment; deletes the segment and returns null if missing or corrupt. */
    fun loadSegment(offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0) return null
        return synchronized(ioLock) {
            if (closed.get()) return@synchronized null
            runCatching {
                if (!store.isRootUsable() || !dir.isDirectory || !dir.canRead()) return@runCatching null
                val dataFile = File(dir, segmentDataName(offset, length))
                val metaFile = File(dir, segmentMetaName(offset, length))
                if (!dataFile.isFile || !metaFile.isFile) return@runCatching null
                if (dataFile.length() != length.toLong()) {
                    deletePair(dataFile, metaFile)
                    return@runCatching null
                }
                val lines = metaFile.readLines(Charsets.UTF_8)
                if (lines.size < 3) {
                    deletePair(dataFile, metaFile)
                    return@runCatching null
                }
                val metaOffset = lines[0].trim().toLongOrNull()
                val metaLength = lines[1].trim().toIntOrNull()
                val metaHash = lines[2].trim().lowercase()
                if (metaOffset != offset || metaLength != length || !WorkspaceResumeStore.isSha256Hex(metaHash)) {
                    deletePair(dataFile, metaFile)
                    return@runCatching null
                }
                val bytes = dataFile.readBytes()
                if (bytes.size != length) {
                    deletePair(dataFile, metaFile)
                    return@runCatching null
                }
                val actualHash = WorkspaceResumeStore.sha256Hex(bytes)
                if (actualHash != metaHash) {
                    deletePair(dataFile, metaFile)
                    return@runCatching null
                }
                reused.addAndGet(length.toLong())
                bytes
            }.getOrNull()
        }
    }

    /** Atomically persists a validated complete segment; cache write failures never abort the download. */
    fun saveSegment(offset: Long, bytes: ByteArray) {
        if (offset < 0L || bytes.isEmpty()) return
        synchronized(ioLock) {
            if (closed.get()) return
            runCatching {
                if (!store.isRootUsable()) return@runCatching
                if (!dir.exists() && !dir.mkdirs()) return@runCatching
                if (!store.isUsableDirectory(dir)) return@runCatching

                val hash = WorkspaceResumeStore.sha256Hex(bytes)
                val dataFile = File(dir, segmentDataName(offset, bytes.size))
                val metaFile = File(dir, segmentMetaName(offset, bytes.size))
                val metaBytes = "$offset\n${bytes.size}\n$hash\n".toByteArray(Charsets.UTF_8)
                val oldBytes = (if (dataFile.isFile) dataFile.length() else 0L) +
                    (if (metaFile.isFile) metaFile.length() else 0L)
                val newBytes = bytes.size.toLong() + metaBytes.size.toLong()
                val reserved = store.tryReserveSegmentWrite(
                    canonicalRoot = canonicalRoot,
                    key = key,
                    oldSegmentBytes = oldBytes,
                    newSegmentBytes = newBytes,
                    expectedTotalBytes = expectedTotalBytes,
                ) ?: return@runCatching

                val dataTmp = File(dir, "${dataFile.name}.${System.nanoTime()}.tmp")
                val metaTmp = File(dir, "${metaFile.name}.${System.nanoTime()}.tmp")
                var dataCommitted = false
                var metaCommitted = false
                try {
                    FileOutputStream(dataTmp).use { it.write(bytes) }
                    FileOutputStream(metaTmp).use { it.write(metaBytes) }
                    WorkspaceDownloadEngine.commitTempFileAtomically(dataTmp, dataFile)
                    dataCommitted = true
                    WorkspaceDownloadEngine.commitTempFileAtomically(metaTmp, metaFile)
                    metaCommitted = true
                    touchDir()
                } finally {
                    if (dataTmp.exists()) runCatching { dataTmp.delete() }
                    if (metaTmp.exists()) runCatching { metaTmp.delete() }
                    if (dataCommitted && !metaCommitted) {
                        runCatching { dataFile.delete() }
                    }
                    val finalBytes = (if (dataFile.isFile) dataFile.length() else 0L) +
                        (if (metaFile.isFile) metaFile.length() else 0L)
                    store.finalizeSegmentWrite(
                        canonicalRoot = canonicalRoot,
                        key = key,
                        reservedDelta = reserved,
                        actualDelta = finalBytes - oldBytes,
                    )
                }
            }
        }
    }

    /** Verifies a freshly fetched first chunk against the resume baseline before committing. */
    fun verifyFreshFirstChunk(fresh: WorkspaceBytesChunk) {
        if (fresh.offset != null && fresh.offset != 0L) {
            throw DownloadIntegrityException("续传复核失败：首块偏移异常")
        }
        if (fresh.totalBytes == null || fresh.totalBytes != expectedTotalBytes) {
            throw DownloadIntegrityException("续传复核失败：电脑端文件大小已变化")
        }
        if (fresh.eof && fresh.bytes.size.toLong() < expectedTotalBytes) {
            throw DownloadIntegrityException("续传复核失败：首块未完整却标记结束")
        }
        if (fresh.version != expectedVersion) {
            throw DownloadIntegrityException("续传复核失败：电脑端文件版本已变化")
        }
        if (!fresh.bytes.contentEquals(expectedFirstChunk)) {
            throw DownloadIntegrityException("续传复核失败：电脑端文件内容已变化")
        }
    }

    /** Removes only this transfer's resume cache directory (e.g. after commit or confirmed version mismatch). */
    fun deleteCache() {
        synchronized(ioLock) {
            if (closed.get()) return
            runCatching {
                if (dir.exists()) dir.deleteRecursively()
                store.reconcileEntryBytes(canonicalRoot, key, dir)
            }
        }
    }

    override fun close() {
        synchronized(ioLock) {
            if (closed.compareAndSet(false, true)) {
                store.releaseKey(canonicalRoot, key, dir)
            }
        }
    }

    private fun touchDir() {
        runCatching { dir.setLastModified(System.currentTimeMillis()) }
    }

    private fun deletePair(a: File, b: File) {
        var freed = 0L
        if (a.isFile) {
            val len = a.length()
            if (runCatching { a.delete() }.getOrDefault(false)) freed += len
        }
        if (b.isFile) {
            val len = b.length()
            if (runCatching { b.delete() }.getOrDefault(false)) freed += len
        }
        if (freed > 0L) {
            store.releaseCachedBytes(canonicalRoot, key, freed)
        }
    }

    private fun segmentDataName(offset: Long, length: Int): String = "seg-$offset-$length.bin"
    private fun segmentMetaName(offset: Long, length: Int): String = "seg-$offset-$length.meta"
}

/**
 * Disk-backed, pure-Kotlin resume cache store isolated under `<cacheDir>/workspace-resume-v1/`.
 * - Uses full 256-bit SHA-256 keys (no raw host/session/path/version stored on disk).
 * - Accepts only strong versions (`version:...`, `revision:...`, strong `etag:...`, valid 64-hex `sha256:...`).
 * - Enforces exclusive per-(canonicalRoot, key) ownership across all store instances.
 * - Eliminates expired entries before creating/reusing a directory and tracks cached bytes without
 *   scanning the whole root directory on every chunk.
 * - Tolerates cache IO/quota/space errors without breaking downloads or existing files.
 */
class WorkspaceResumeStore @JvmOverloads constructor(
    val rootDir: File,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val minFreeSpaceBytes: Long = DEFAULT_MIN_FREE_SPACE_BYTES,
) {
    private class RootState(
        val activeKeys: MutableSet<String> = HashSet(),
        val entryBytes: MutableMap<String, Long> = HashMap(),
        val reservedBytes: MutableMap<String, Long> = HashMap(),
        var totalBytes: Long = 0L,
    )

    fun openSession(input: WorkspaceResumeKeyInput, nowMs: Long = System.currentTimeMillis()): WorkspaceResumeSession? {
        val total = input.totalBytes ?: return null
        val host = input.hostId?.trim().orEmpty()
        val sid = input.activeSessionId?.trim().orEmpty()
        val version = input.fileVersion?.trim().orEmpty()
        if (host.isEmpty() || sid.isEmpty() || input.path.isBlank()) return null
        if (input.chunkSize <= 0 || input.firstChunkBytes.isEmpty()) return null
        if (total <= input.firstChunkBytes.size.toLong()) return null
        if (!isStrongFileVersion(version)) return null
        if (maxTotalBytes <= 0L || maxEntries <= 0 || maxAgeMs < 0L) return null

        val canonicalRootFile = runCatching { rootDir.canonicalFile }.getOrElse { return null }
        val canonicalRoot = canonicalRootFile.path
        val key = computeIsolationKey(input)
        val state = rootStateFor(canonicalRoot)

        return synchronized(state) {
            runCatching {
                if (!ensureUsableRootLocked()) return@runCatching null
                if (state.activeKeys.contains(key)) return@runCatching null

                val requiredFree = safeAdd(total, minFreeSpaceBytes)
                if (rootDir.usableSpace < requiredFree) return@runCatching null

                val dir = File(rootDir, key)
                if (dir.exists() && !dir.isDirectory) return@runCatching null
                if (!isChildOfRoot(canonicalRootFile, dir)) return@runCatching null

                // Remove expired entries (including any expired entry for this same key)
                // before marking the key active or touching its directory timestamp.
                val activeBytes = pruneLocked(
                    state = state,
                    nowMs = nowMs,
                    reserveNewEntryForKey = key,
                )

                if (state.activeKeys.size >= maxEntries) return@runCatching null
                if (activeBytes >= maxTotalBytes) return@runCatching null
                if (state.totalBytes >= maxTotalBytes) return@runCatching null
                val candidateSurvived = state.entryBytes.containsKey(key)
                if (!candidateSurvived && state.entryBytes.size >= maxEntries) return@runCatching null

                if (!dir.exists() && !dir.mkdirs()) return@runCatching null
                if (!isUsableDirectory(dir)) return@runCatching null
                if (!isChildOfRoot(canonicalRootFile, dir)) return@runCatching null
                dir.setLastModified(nowMs)

                val session = WorkspaceResumeSession(
                    store = this,
                    canonicalRoot = canonicalRoot,
                    key = key,
                    dir = dir,
                    explicitSha256 = extractExplicitSha256(version),
                    expectedVersion = version,
                    expectedTotalBytes = total,
                    expectedFirstChunk = input.firstChunkBytes.copyOf(),
                )
                state.activeKeys.add(key)
                session
            }.getOrNull()
        }
    }

    /** Removes expired or over-quota resume directories while strictly skipping active keys. */
    fun prune(nowMs: Long = System.currentTimeMillis()) {
        val canonicalRootFile = runCatching { rootDir.canonicalFile }.getOrNull() ?: return
        val state = rootStateFor(canonicalRootFile.path)
        synchronized(state) {
            runCatching {
                if (!rootDir.isDirectory || !rootDir.canRead()) return@runCatching
                pruneLocked(state = state, nowMs = nowMs, reserveNewEntryForKey = null)
            }
        }
    }

    internal fun isRootUsable(): Boolean = isUsableDirectory(rootDir)

    internal fun isUsableDirectory(dir: File): Boolean =
        dir.isDirectory && dir.canRead() && dir.canWrite()

    internal fun tryReserveSegmentWrite(
        canonicalRoot: String,
        key: String,
        oldSegmentBytes: Long,
        newSegmentBytes: Long,
        expectedTotalBytes: Long,
    ): Long? {
        if (maxTotalBytes <= 0L || maxEntries <= 0) return null
        val state = rootStateFor(canonicalRoot)
        synchronized(state) {
            if (!state.activeKeys.contains(key)) return null
            val positiveDelta = maxOf(0L, newSegmentBytes - oldSegmentBytes)
            if (state.totalBytes > maxTotalBytes) return null
            if (positiveDelta > maxTotalBytes - state.totalBytes) return null
            val requiredFree = safeAdd(safeAdd(expectedTotalBytes, newSegmentBytes), minFreeSpaceBytes)
            if (rootDir.usableSpace < requiredFree) return null
            val prevReserved = state.reservedBytes[key] ?: 0L
            state.reservedBytes[key] = prevReserved + positiveDelta
            state.totalBytes += positiveDelta
            return positiveDelta
        }
    }

    internal fun finalizeSegmentWrite(
        canonicalRoot: String,
        key: String,
        reservedDelta: Long,
        actualDelta: Long,
    ) {
        if (reservedDelta == 0L && actualDelta == 0L) return
        val state = rootStateFor(canonicalRoot)
        synchronized(state) {
            if (reservedDelta > 0L) {
                val prevReserved = state.reservedBytes[key] ?: 0L
                val nextReserved = maxOf(0L, prevReserved - reservedDelta)
                if (nextReserved == 0L) {
                    state.reservedBytes.remove(key)
                } else {
                    state.reservedBytes[key] = nextReserved
                }
                state.totalBytes = maxOf(0L, state.totalBytes - (prevReserved - nextReserved))
            }
            if (actualDelta != 0L) {
                val prevEntry = state.entryBytes[key] ?: 0L
                val nextEntry = maxOf(0L, prevEntry + actualDelta)
                if (nextEntry == 0L) {
                    state.entryBytes.remove(key)
                } else {
                    state.entryBytes[key] = nextEntry
                }
                state.totalBytes = maxOf(0L, state.totalBytes + (nextEntry - prevEntry))
            }
        }
    }

    internal fun releaseCachedBytes(canonicalRoot: String, key: String, bytesFreed: Long) {
        if (bytesFreed <= 0L) return
        val state = rootStateFor(canonicalRoot)
        synchronized(state) {
            val prevEntry = state.entryBytes[key] ?: 0L
            val nextEntry = maxOf(0L, prevEntry - bytesFreed)
            val applied = prevEntry - nextEntry
            if (nextEntry == 0L) {
                state.entryBytes.remove(key)
            } else {
                state.entryBytes[key] = nextEntry
            }
            state.totalBytes = maxOf(0L, state.totalBytes - applied)
        }
    }

    internal fun reconcileEntryBytes(canonicalRoot: String, key: String, dir: File) {
        val state = rootStateFor(canonicalRoot)
        synchronized(state) {
            val prevEntry = state.entryBytes.remove(key) ?: 0L
            val currentEntry = if (dir.isDirectory) dirSizeBytes(dir) else 0L
            if (currentEntry > 0L) {
                state.entryBytes[key] = currentEntry
            }
            state.totalBytes = maxOf(0L, state.totalBytes - prevEntry + currentEntry)
        }
    }

    internal fun releaseKey(canonicalRoot: String, key: String, dir: File) {
        val state = rootStateFor(canonicalRoot)
        synchronized(state) {
            state.activeKeys.remove(key)
            val prevReserved = state.reservedBytes.remove(key) ?: 0L
            val prevEntry = state.entryBytes.remove(key) ?: 0L
            val currentEntry = if (dir.isDirectory) dirSizeBytes(dir) else 0L
            if (currentEntry > 0L) {
                state.entryBytes[key] = currentEntry
            }
            state.totalBytes = maxOf(0L, state.totalBytes - prevReserved - prevEntry + currentEntry)
        }
    }

    private fun ensureUsableRootLocked(): Boolean {
        if (rootDir.exists()) {
            return isUsableDirectory(rootDir)
        }
        return rootDir.mkdirs() && isUsableDirectory(rootDir)
    }

    private fun isChildOfRoot(canonicalRootFile: File, dir: File): Boolean {
        val parent = runCatching { dir.canonicalFile.parentFile }.getOrNull() ?: return false
        return parent == canonicalRootFile
    }

    private fun pruneLocked(
        state: RootState,
        nowMs: Long,
        reserveNewEntryForKey: String?,
    ): Long {
        val entries = rootDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        val newEntryBytes = HashMap<String, Long>(entries.size)
        var activeBytes = 0L
        var undeletedExpiredBytes = 0L
        val inactiveSurvivors = mutableListOf<Triple<String, File, Long>>()

        for (dir in entries) {
            val key = dir.name
            if (state.activeKeys.contains(key)) {
                val size = dirSizeBytes(dir)
                newEntryBytes[key] = size
                activeBytes += size
                continue
            }
            val ageMs = nowMs - dir.lastModified()
            if (ageMs > maxAgeMs) {
                runCatching { dir.deleteRecursively() }
                if (dir.exists()) {
                    val remaining = dirSizeBytes(dir)
                    newEntryBytes[key] = remaining
                    undeletedExpiredBytes += remaining
                }
            } else {
                inactiveSurvivors += Triple(key, dir, dirSizeBytes(dir))
            }
        }

        val reservedTotal = state.reservedBytes.values.sum()
        val evictForNewEntry = reserveNewEntryForKey != null &&
            state.activeKeys.size < maxEntries &&
            activeBytes + reservedTotal < maxTotalBytes

        var totalBytes = activeBytes + undeletedExpiredBytes + reservedTotal
        var keptEntries = state.activeKeys.size

        val candidate = if (evictForNewEntry) {
            inactiveSurvivors.firstOrNull { it.first == reserveNewEntryForKey }
        } else {
            null
        }
        val others = if (candidate != null) {
            inactiveSurvivors.filter { it.first != reserveNewEntryForKey }
        } else {
            inactiveSurvivors
        }

        var candidateKept = false
        if (candidate != null) {
            val (candKey, candDir, candSize) = candidate
            if (keptEntries < maxEntries && totalBytes <= maxTotalBytes && candSize <= maxTotalBytes - totalBytes) {
                keptEntries += 1
                totalBytes += candSize
                newEntryBytes[candKey] = candSize
                candidateKept = true
            } else {
                runCatching { candDir.deleteRecursively() }
                if (candDir.exists()) {
                    val remaining = dirSizeBytes(candDir)
                    newEntryBytes[candKey] = remaining
                    totalBytes += remaining
                }
            }
        }

        val maxTotalEntriesForOthers = if (evictForNewEntry && !candidateKept) {
            maxEntries - 1
        } else {
            maxEntries
        }

        val orderedOthers = others.sortedByDescending { it.second.lastModified() }
        for ((k, dir, size) in orderedOthers) {
            if (keptEntries < maxTotalEntriesForOthers &&
                totalBytes <= maxTotalBytes &&
                size <= maxTotalBytes - totalBytes
            ) {
                keptEntries += 1
                totalBytes += size
                newEntryBytes[k] = size
            } else {
                runCatching { dir.deleteRecursively() }
                if (dir.exists()) {
                    val remaining = dirSizeBytes(dir)
                    newEntryBytes[k] = remaining
                    totalBytes += remaining
                }
            }
        }

        state.entryBytes.clear()
        state.entryBytes.putAll(newEntryBytes)
        state.totalBytes = newEntryBytes.values.sum() + reservedTotal
        return activeBytes + reservedTotal
    }

    private fun dirSizeBytes(dir: File): Long {
        var total = 0L
        dir.listFiles()?.forEach { f ->
            if (f.isFile) {
                total += f.length()
            } else if (f.isDirectory) {
                total += dirSizeBytes(f)
            }
        }
        return total
    }

    companion object {
        const val DIR_NAME = "workspace-resume-v1"
        const val DEFAULT_MAX_TOTAL_BYTES = 256L * 1024 * 1024
        const val DEFAULT_MAX_AGE_MS = 24L * 60 * 60 * 1000
        const val DEFAULT_MAX_ENTRIES = 32
        const val DEFAULT_MIN_FREE_SPACE_BYTES = 64L * 1024 * 1024
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
        private val rootStates = ConcurrentHashMap<String, RootState>()

        private fun rootStateFor(canonicalRoot: String): RootState =
            rootStates.computeIfAbsent(canonicalRoot) { RootState() }

        private fun safeAdd(a: Long, b: Long): Long {
            if (a <= 0L) return maxOf(0L, b)
            if (b <= 0L) return a
            return if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
        }

        private fun isStrongEtagValue(value: String): Boolean {
            if (value.isEmpty()) return false
            if (value.startsWith("W/", ignoreCase = true)) return false
            if (value.startsWith('"')) {
                if (value.length < 3 || !value.endsWith('"')) return false
                return value.substring(1, value.length - 1).isNotBlank()
            }
            return true
        }

        fun isStrongFileVersion(rawVersion: String?): Boolean {
            val trimmed = rawVersion?.trim().orEmpty()
            if (trimmed.isEmpty()) return false
            if (trimmed.startsWith("W/", ignoreCase = true)) return false
            val colon = trimmed.indexOf(':')
            if (colon <= 0) return false
            val prefix = trimmed.substring(0, colon).trim().lowercase()
            val value = trimmed.substring(colon + 1).trim()
            if (value.isEmpty()) return false
            if (value.startsWith("W/", ignoreCase = true)) return false
            return when (prefix) {
                "version", "revision" -> true
                "etag" -> isStrongEtagValue(value)
                "sha256" -> isSha256Hex(value.lowercase())
                "mtime", "mtimems", "mtime_ms" -> false
                else -> false
            }
        }

        fun extractExplicitSha256(rawVersion: String?): String? {
            val trimmed = rawVersion?.trim().orEmpty()
            if (!trimmed.startsWith("sha256:", ignoreCase = true)) return null
            val candidate = trimmed.substringAfter(':').trim().lowercase()
            return candidate.takeIf { isSha256Hex(it) }
        }

        fun computeIsolationKey(input: WorkspaceResumeKeyInput): String {
            val host = input.hostId.orEmpty()
            val sid = input.activeSessionId.orEmpty()
            val path = input.path
            val version = input.fileVersion.orEmpty()
            val firstHash = sha256Hex(input.firstChunkBytes)
            val material = buildString {
                append("h:").append(host.length).append(':').append(host)
                append("|s:").append(sid.length).append(':').append(sid)
                append("|p:").append(path.length).append(':').append(path)
                append("|v:").append(version.length).append(':').append(version)
                append("|t:").append(input.totalBytes ?: -1L)
                append("|c:").append(input.chunkSize)
                append("|fl:").append(input.firstChunkBytes.size)
                append("|fh:").append(firstHash)
            }
            return sha256Hex(material.toByteArray(Charsets.UTF_8))
        }

        internal fun isSha256Hex(s: String): Boolean = SHA256_REGEX.matches(s)

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val hex = "0123456789abcdef"
            val out = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                out[i * 2] = hex[v ushr 4]
                out[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(out)
        }
    }
}
