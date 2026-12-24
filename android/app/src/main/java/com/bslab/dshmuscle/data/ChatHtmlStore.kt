package com.bslab.dshmuscle.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

/** A validated page ready to load inline: [html] already carries the isolation prelude. */
class ChatHtmlDoc(val html: String, val fingerprint: String)

/**
 * Bounded cache of generated HTML pages read from the connected computer. Entries are keyed by
 * computer + session + path (in a namespace of their own, never shared with images), revalidated
 * with the same cheap probe as images so a rewritten page never shows its old content, and kept
 * on disk for history. Only a genuine network failure falls back to the cached copy.
 */
class ChatHtmlStore(
    diskDir: File,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    memoryBytes: Long = MEMORY_BYTES,
) {
    @Volatile private var generation = 0

    private val memory = BoundedLru<String, ChatHtmlDoc>(memoryBytes) { it.html.length * 2L }
    private val disk by lazy { ChatImageDisk(diskDir, maxBytes = DISK_BYTES, maxFiles = DISK_FILES) }
    private val flights = SingleFlight<String, ChatHtmlDoc>(scope)
    private val permits = Semaphore(MAX_CONCURRENT)

    fun storageKey(key: ChatImageKey): String = "html\u0000" + key.storageKey

    fun peek(key: ChatImageKey): ChatHtmlDoc? = memory.get(storageKey(key))

    fun clearAll() {
        generation++
        memory.clear()
        scope.launch { runCatching { disk.clear() } }
    }

    suspend fun load(
        key: ChatImageKey,
        chunkSize: Int,
        readChunk: suspend (offset: Long, length: Int) -> WorkspaceBytesChunk,
    ): ChatHtmlDoc {
        val sk = storageKey(key)
        return flights.run(sk) { permits.withPermit { loadUncached(sk, chunkSize, readChunk) } }
    }

    private suspend fun loadUncached(
        sk: String,
        chunkSize: Int,
        read: suspend (Long, Int) -> WorkspaceBytesChunk,
    ): ChatHtmlDoc {
        val gen = generation
        try {
            val doc = loadInner(sk, chunkSize, read, gen)
            return doc
        } catch (e: ChatImageException) {
            if (e.kind != ChatImageErrorKind.Network && gen == generation) {
                memory.remove(sk)
                disk.remove(sk)
            }
            throw e
        }
    }

    private fun fromBytes(bytes: ByteArray, fingerprint: String): ChatHtmlDoc? {
        val text = ChatHtmlPolicy.decode(bytes) ?: return null
        return ChatHtmlDoc(ChatHtmlPolicy.prepare(text), fingerprint)
    }

    private suspend fun loadInner(
        sk: String,
        chunkSize: Int,
        read: suspend (Long, Int) -> WorkspaceBytesChunk,
        gen: Int,
    ): ChatHtmlDoc {
        val mem = memory.get(sk)
        val diskEntry = if (mem == null) disk.get(sk) else null
        val knownFp = mem?.fingerprint ?: diskEntry?.fingerprint
        if (knownFp != null) {
            val live = try {
                ChatImageFetcher.probe(read)
            } catch (e: ChatImageException) {
                if (e.kind == ChatImageErrorKind.Network) {
                    if (mem != null) return mem
                    if (diskEntry != null) {
                        val doc = fromBytes(diskEntry.bytes, diskEntry.fingerprint)
                        if (doc != null) {
                            if (gen == generation) memory.put(sk, doc)
                            return doc
                        }
                    }
                }
                throw e
            }
            if (live == knownFp) {
                if (mem != null) return mem
                if (diskEntry != null) {
                    val doc = fromBytes(diskEntry.bytes, diskEntry.fingerprint)
                    if (doc != null) {
                        if (gen == generation) memory.put(sk, doc)
                        return doc
                    }
                    disk.remove(sk)
                }
            }
        }
        val fetched = ChatImageFetcher.fetch(chunkSize, ChatHtmlPolicy.MAX_BYTES, read)
        val doc = fromBytes(fetched.bytes, fetched.fingerprint)
            ?: throw ChatImageException(ChatImageErrorKind.Corrupt, "不是有效的网页文件")
        if (gen == generation) {
            disk.put(sk, fetched.fingerprint, fetched.bytes)
            memory.put(sk, doc)
        }
        return doc
    }

    companion object {
        const val MEMORY_BYTES = 8L * 1024 * 1024
        const val DISK_BYTES = 24L * 1024 * 1024
        const val DISK_FILES = 40
        const val MAX_CONCURRENT = 2
    }
}

/** Process-wide store, so cards survive recomposition and scrolling without re-downloading. */
object ChatHtmlStores {
    @Volatile private var instance: ChatHtmlStore? = null

    /** Sibling of the image cache folder, so wiping image caches also wipes this one. */
    fun dirNextTo(imageDiskDir: File): File =
        imageDiskDir.parentFile?.let { File(it, "chat-html") } ?: File(imageDiskDir.path + "-html")

    fun get(dir: File): ChatHtmlStore =
        instance ?: synchronized(this) { instance ?: ChatHtmlStore(dir).also { instance = it } }

    fun clearAll(dir: File) {
        val s = instance
        if (s != null) s.clearAll() else runCatching { dir.listFiles()?.forEach { it.delete() } }
    }
}
