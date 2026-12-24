package com.bslab.dshmuscle.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

private class FakeHtmlHost(var data: ByteArray, var version: String? = "v1") {
    @Volatile var calls = 0
    var delayMs = 0L
    var failure: ChatImageException? = null
    val read: suspend (Long, Int) -> WorkspaceBytesChunk = { off, len ->
        calls++
        if (delayMs > 0) delay(delayMs)
        failure?.let { throw it }
        val start = minOf(off.toInt(), data.size)
        val end = minOf(data.size, start + len)
        WorkspaceBytesChunk(
            bytes = data.copyOfRange(start, end),
            eof = end >= data.size,
            totalBytes = data.size.toLong(),
            version = version,
            offset = off,
        )
    }
}

class ChatHtmlStoreTest {
    private lateinit var dir: File
    private lateinit var scope: CoroutineScope
    private val keyA = ChatImageKey("host1", "sess1", "/w/a.html")

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("chat-html-test").toFile()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
    }

    private fun store(): ChatHtmlStore = ChatHtmlStore(dir, scope)

    private fun page(text: String) = "<!doctype html><html><head><title>t</title></head><body>$text</body></html>".toByteArray()

    private fun expectKind(kind: ChatImageErrorKind, block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("expected $kind")
        } catch (e: ChatImageException) {
            assertEquals(kind, e.kind)
        }
    }

    @Test
    fun loadsWithIsolationPreludeAndKeepsTheVerifiedDocument() = runBlocking {
        val host = FakeHtmlHost(page("one"))
        val s = store()
        val doc = s.load(keyA, 4096, host.read)
        assertTrue(doc.html.startsWith("<!doctype html><meta charset=\"utf-8\">"))
        assertTrue(doc.html.contains("<body>one</body>"))
        assertTrue(doc.html.indexOf("Content-Security-Policy") < doc.html.indexOf("<title>"))
        assertEquals(1, host.calls)
        assertSame(doc, s.peek(keyA))
    }

    @Test
    fun everyNewMountVerifiesWithOneSmallProbe() = runBlocking {
        val host = FakeHtmlHost(page("one"))
        val s = store()
        val doc = s.load(keyA, 4096, host.read)
        assertSame(doc, s.load(keyA, 4096, host.read))
        assertEquals(2, host.calls)
        assertSame(doc, s.load(keyA, 4096, host.read))
        assertEquals(3, host.calls)
    }

    @Test
    fun rewrittenPageNeverShowsOldContentEvenImmediately() = runBlocking {
        val host = FakeHtmlHost(page("one"))
        val s = store()
        s.load(keyA, 4096, host.read)
        host.data = page("two")
        val doc = s.load(keyA, 4096, host.read)
        assertTrue(doc.html.contains("<body>two</body>"))
        assertFalse(doc.html.contains("<body>one</body>"))
        assertSame(doc, s.peek(keyA))
    }

    @Test
    fun versionChangeAlsoForcesAReload() = runBlocking {
        val host = FakeHtmlHost(page("one"), version = "v1")
        val s = store()
        val first = s.load(keyA, 4096, host.read)
        host.version = "v2"
        val second = s.load(keyA, 4096, host.read)
        assertNotEquals(first.fingerprint, second.fingerprint)
    }

    @Test
    fun largePagesAreRejectedAndNotCached() {
        val host = FakeHtmlHost(ByteArray(3 * 1024 * 1024) { 'a'.code.toByte() })
        val s = store()
        expectKind(ChatImageErrorKind.TooLarge) { s.load(keyA, 65_536, host.read) }
        assertNull(s.peek(keyA))
        assertEquals(1, host.calls)
    }

    @Test
    fun nonHtmlContentIsCorrupt() {
        val s = store()
        expectKind(ChatImageErrorKind.Corrupt) { s.load(keyA, 4096, FakeHtmlHost(byteArrayOf(1, 0, 2, 0, 3)).read) }
        expectKind(ChatImageErrorKind.Corrupt) { s.load(keyA, 4096, FakeHtmlHost("只有文字".toByteArray()).read) }
        expectKind(ChatImageErrorKind.Corrupt) { s.load(keyA, 4096, FakeHtmlHost(ByteArray(0)).read) }
        assertNull(s.peek(keyA))
    }

    @Test
    fun pageTurnedCorruptIsEvictedFromMemoryAndDisk() = runBlocking {
        val host = FakeHtmlHost(page("one"))
        val s = store()
        s.load(keyA, 4096, host.read)
        host.data = byteArrayOf(1, 0, 2, 0, 3)
        try {
            s.load(keyA, 4096, host.read)
            fail("expected corrupt")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Corrupt, e.kind)
        }
        assertNull(s.peek(keyA))
        host.failure = ChatImageException(ChatImageErrorKind.Network, "offline")
        try {
            store().load(keyA, 4096, host.read)
            fail("evicted page must not be served")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Network, e.kind)
        }
    }

    @Test
    fun hostSessionAndPathAreIsolated() = runBlocking {
        val host = FakeHtmlHost(page("one"))
        val s = store()
        s.load(keyA, 4096, host.read)
        assertNotNull(s.peek(keyA))
        assertNull(s.peek(ChatImageKey("host2", "sess1", "/w/a.html")))
        assertNull(s.peek(ChatImageKey("host1", "sess2", "/w/a.html")))
        assertNull(s.peek(ChatImageKey("host1", "sess1", "/w/b.html")))
        assertNotEquals(keyA.storageKey, s.storageKey(keyA))
        val other = FakeHtmlHost(page("other"))
        val doc = s.load(ChatImageKey("host1", "sess2", "/w/a.html"), 4096, other.read)
        assertTrue(doc.html.contains("<body>other</body>"))
        assertEquals(1, other.calls)
    }

    @Test
    fun offlineFallsBackToTheCachedCopyButOtherErrorsEvictIt() = runBlocking {
        val host = FakeHtmlHost(page("one"))
        val s = store()
        val doc = s.load(keyA, 4096, host.read)
        host.failure = ChatImageException(ChatImageErrorKind.Network, "offline")
        assertSame(doc, s.load(keyA, 4096, host.read))

        host.failure = ChatImageException(ChatImageErrorKind.Denied, "denied")
        try {
            s.load(keyA, 4096, host.read)
            fail("expected denial")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Denied, e.kind)
        }
        assertNull(s.peek(keyA))
        host.failure = ChatImageException(ChatImageErrorKind.Network, "offline")
        try {
            s.load(keyA, 4096, host.read)
            fail("evicted copy must not be served")
        } catch (e: ChatImageException) {
            assertEquals(ChatImageErrorKind.Network, e.kind)
        }
    }

    @Test
    fun historyIsAvailableFromDiskAfterRestartWhenOffline() = runBlocking {
        val host = FakeHtmlHost(page("history"))
        store().load(keyA, 4096, host.read)
        val offline = FakeHtmlHost(page("history"))
        offline.failure = ChatImageException(ChatImageErrorKind.Network, "offline")
        val doc = store().load(keyA, 4096, offline.read)
        assertTrue(doc.html.contains("<body>history</body>"))
    }

    @Test
    fun restartedStoreStillDetectsRewrittenPage() = runBlocking {
        val host = FakeHtmlHost(page("old"))
        store().load(keyA, 4096, host.read)
        host.data = page("new")
        val doc = store().load(keyA, 4096, host.read)
        assertTrue(doc.html.contains("<body>new</body>"))
    }

    @Test
    fun concurrentMountsOfOnePageShareOneRequest() = runBlocking {
        val host = FakeHtmlHost(page("shared"))
        host.delayMs = 400
        val s = store()
        val docs = (1..8).map { async(Dispatchers.Default) { s.load(keyA, 4096, host.read) } }.awaitAll()
        assertEquals(1, docs.map { System.identityHashCode(it) }.toSet().size)
        assertEquals(1, host.calls)
    }

    @Test
    fun clearAllDropsMemoryAndForcesAFreshRead() = runBlocking {
        val host = FakeHtmlHost(page("one"))
        val s = store()
        s.load(keyA, 4096, host.read)
        s.clearAll()
        assertNull(s.peek(keyA))
        s.load(keyA, 4096, host.read)
        assertTrue(host.calls >= 2)
    }

    @Test
    fun pagesLoadedInChunksReassembleExactly() = runBlocking {
        val body = "x".repeat(20_000)
        val host = FakeHtmlHost(page(body))
        val doc = store().load(keyA, 4096, host.read)
        assertTrue(doc.html.contains("<body>$body</body>"))
        assertTrue(host.calls >= 5)
    }

    @Test
    fun cacheFolderSitsNextToTheImageCache() {
        val images = File("/data/cache/chat-images")
        assertEquals(File("/data/cache/chat-html"), ChatHtmlStores.dirNextTo(images))
    }
}
