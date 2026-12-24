package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class ChatHtmlPolicyTest {
    private val cspMeta = "<meta http-equiv=\"Content-Security-Policy\""
    private val head = "<!doctype html><meta charset=\"utf-8\">"

    private fun count(haystack: String, needle: String): Int {
        var n = 0
        var i = haystack.indexOf(needle)
        while (i >= 0) {
            n++
            i = haystack.indexOf(needle, i + needle.length)
        }
        return n
    }

    /** Everything that is in front of the policy is ours; page text never is. */
    private fun assertPolicyFirst(out: String, vararg pageMarkers: String) {
        val csp = out.indexOf(cspMeta)
        assertTrue(csp > 0)
        assertEquals(1, count(out, cspMeta))
        for (m in pageMarkers) {
            val at = out.indexOf(m)
            assertTrue("$m must come after the policy", at > csp)
        }
    }

    @Test
    fun policyForbidsEveryRemoteChannel() {
        val csp = ChatHtmlPolicy.CSP
        for (d in listOf("default-src", "connect-src", "frame-src", "child-src", "worker-src", "object-src", "media-src", "form-action", "base-uri")) {
            assertTrue("$d 'none'", "$d 'none'" in csp)
        }
        assertTrue("script-src 'unsafe-inline';" in csp)
        assertTrue("style-src 'unsafe-inline';" in csp)
        assertTrue("img-src data: blob:;" in csp)
        assertFalse("http" in csp)
        assertFalse("*" in csp)
        assertFalse("unsafe-eval" in csp)
        assertFalse("file:" in csp)
    }

    @Test
    fun preludePutsCharsetPolicyViewportAndHardeningInOrder() {
        val prelude = ChatHtmlPolicy.prelude("<p>x</p>")
        val charset = prelude.indexOf("<meta charset=\"utf-8\">")
        val csp = prelude.indexOf(cspMeta)
        val viewport = prelude.indexOf("name=\"viewport\"")
        val script = prelude.indexOf("<script>")
        assertTrue(charset in 0 until csp)
        assertTrue(csp < viewport)
        assertTrue(viewport < script)
        assertTrue("RTCPeerConnection" in prelude && "WebSocket" in prelude && "sendBeacon" in prelude)
    }

    @Test
    fun standardDocumentGetsDoctypeAndPreludeBeforeEverythingElse() {
        val page = "<html lang=\"zh\"><head><title>t</title><script>var a=1</script></head><body>x</body></html>"
        val out = ChatHtmlPolicy.prepare("<!DOCTYPE html>$page")
        assertTrue(out.startsWith(head))
        assertTrue(out.endsWith(page))
        assertEquals(1, count(out.lowercase(), "<!doctype"))
        assertPolicyFirst(out, "<html lang", "<title>", "var a=1")
    }

    @Test
    fun scriptBeforeHeadCannotRunBeforeThePolicy() {
        val out = ChatHtmlPolicy.prepare("<script>window.early=1</script><!doctype html><head></head><body>x</body>")
        assertTrue(out.startsWith(head))
        assertPolicyFirst(out, "window.early=1", "<head>", "<body>")
    }

    @Test
    fun fakeHeadsInCommentsStringsOrAttributesAreNotInsertionPoints() {
        val comment = ChatHtmlPolicy.prepare("<!-- <head> --><script>y()</script>")
        assertTrue(comment.startsWith(head))
        assertPolicyFirst(comment, "<!-- <head>", "y()")
        val string = ChatHtmlPolicy.prepare("<script>var s='<head>';z()</script><html><head></head>")
        assertTrue(string.startsWith(head))
        assertPolicyFirst(string, "var s=", "z()")
        val header = ChatHtmlPolicy.prepare("<header>top</header><script>q()</script>")
        assertTrue(header.startsWith(head))
        assertPolicyFirst(header, "<header>", "q()")
    }

    @Test
    fun anyLeadingDoctypeIsReplacedByTheStandardOne() {
        val out = ChatHtmlPolicy.prepare("\n  <!DOCTYPE HTML PUBLIC \"-//W3C//DTD HTML 4.01//EN\">\n<p>x</p>")
        assertTrue(out.startsWith(head))
        assertFalse("PUBLIC" in out)
        assertTrue(out.endsWith("\n<p>x</p>"))
    }

    @Test
    fun fragmentsAndEmptyBodiesAreWrappedToo() {
        val out = ChatHtmlPolicy.prepare("<div onclick=\"z()\">hi</div>")
        assertTrue(out.startsWith(head))
        assertTrue(out.endsWith("<div onclick=\"z()\">hi</div>"))
        assertPolicyFirst(out, "<div onclick")
    }

    @Test
    fun keepsChineseInlineCssJsAndAnExistingViewport() {
        val page = "<html><head><meta name='viewport' content='width=500'><style>p{color:red}</style></head>" +
            "<body><p>中文内容</p><script>document.title='图表'</script></body></html>"
        val out = ChatHtmlPolicy.prepare(page)
        assertEquals(1, count(out.lowercase(), "viewport"))
        assertTrue("content='width=500'" in out)
        assertTrue("p{color:red}" in out && "中文内容" in out && "document.title='图表'" in out)
        assertPolicyFirst(out, "<html>", "<style>", "中文内容")
    }

    @Test
    fun addsViewportWhenMissingAndStripsBom() {
        val added = ChatHtmlPolicy.prepare("<head></head>")
        assertEquals(1, count(added, "name=\"viewport\""))
        val bom = ChatHtmlPolicy.prepare("\uFEFF<!doctype html><p>x</p>")
        assertTrue(bom.startsWith(head))
        assertFalse(bom.contains('\uFEFF'))
        assertTrue(bom.endsWith("<p>x</p>"))
    }

    @Test
    fun decodesUtf8Utf16AndGbAndRejectsBinaryOrPlainText() {
        assertEquals("<p>中文</p>", ChatHtmlPolicy.decode("<p>中文</p>".toByteArray(Charsets.UTF_8)))
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "<b>好</b>".toByteArray(Charsets.UTF_8)
        assertEquals("<b>好</b>", ChatHtmlPolicy.decode(bom))
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "<i>好</i>".toByteArray(Charsets.UTF_16LE)
        assertEquals("<i>好</i>", ChatHtmlPolicy.decode(utf16))
        val gb = "<p>中文页面</p>".toByteArray(Charset.forName("GB18030"))
        assertEquals("<p>中文页面</p>", ChatHtmlPolicy.decode(gb))
        assertNull(ChatHtmlPolicy.decode(ByteArray(0)))
        assertNull(ChatHtmlPolicy.decode(byteArrayOf(0x3C, 0, 0x41, 0)))
        assertNull(ChatHtmlPolicy.decode("只是一段文字".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun onlyInlineDataIsLoadable() {
        assertTrue(ChatHtmlPolicy.allowsResource("data:image/png;base64,AAAA"))
        assertTrue(ChatHtmlPolicy.allowsResource("blob:null/1234"))
        assertTrue(ChatHtmlPolicy.allowsResource("about:blank"))
        for (u in listOf("https://e.com/a.js", "http://e.com/a.png", "file:///etc/passwd", "content://x/y", "ftp://h/f", "javascript:alert(1)", "", null)) {
            assertFalse("$u", ChatHtmlPolicy.allowsResource(u))
        }
        assertTrue(ChatHtmlPolicy.allowsNavigation("about:blank"))
        for (u in listOf("https://e.com", "file:///a.html", "data:text/html,x", "intent://x", null)) {
            assertFalse("$u", ChatHtmlPolicy.allowsNavigation(u))
        }
    }

    @Test
    fun sizeLimitIsTwoMegabytes() {
        assertEquals(2L * 1024 * 1024, ChatHtmlPolicy.MAX_BYTES)
    }
}
