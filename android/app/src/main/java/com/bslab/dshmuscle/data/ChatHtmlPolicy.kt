package com.bslab.dshmuscle.data

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Isolation rules for generated HTML shown inside a chat card: size limit, decoding, and the
 * strict Content-Security-Policy plus hardening script injected before the page's own content.
 * Pages may run inline scripts and styles and use embedded images, nothing else.
 */
object ChatHtmlPolicy {
    const val MAX_BYTES = 2L * 1024 * 1024

    const val CSP = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
        "img-src data: blob:; font-src data:; media-src 'none'; connect-src 'none'; frame-src 'none'; " +
        "child-src 'none'; worker-src 'none'; object-src 'none'; form-action 'none'; base-uri 'none'; " +
        "manifest-src 'none'"

    /** Removes extra network/window channels a page script could otherwise reach. */
    const val HARDEN_SCRIPT = "(function(){var w=window;function k(n){try{Object.defineProperty(w,n," +
        "{value:undefined,configurable:false,writable:false})}catch(e){}}" +
        "['RTCPeerConnection','webkitRTCPeerConnection','RTCDataChannel','WebSocket','EventSource'," +
        "'Worker','SharedWorker','WebTransport'].forEach(k);" +
        "try{w.open=function(){return null}}catch(e){}" +
        "try{navigator.sendBeacon=function(){return false}}catch(e){}})();"

    private const val VIEWPORT_META = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"

    /** A doctype right at the start of the page (only whitespace before it) is replaced by ours. */
    private val LEADING_DOCTYPE = Regex("""^\s*<!doctype[^>]*>""", RegexOption.IGNORE_CASE)
    private val VIEWPORT = Regex("""<meta[^>]+name\s*=\s*["']?viewport""", RegexOption.IGNORE_CASE)

    /** The head prelude, in the order that matters: charset, CSP, viewport, hardening. */
    fun prelude(html: String): String = buildString {
        append("<meta charset=\"utf-8\">")
        append("<meta http-equiv=\"Content-Security-Policy\" content=\"").append(CSP).append("\">")
        if (!VIEWPORT.containsMatchIn(html)) append(VIEWPORT_META)
        append("<script>").append(HARDEN_SCRIPT).append("</script>")
    }

    const val DOCTYPE = "<!doctype html>"

    /**
     * The document always starts with the standard doctype followed directly by the isolation
     * prelude; the page's own text (minus a leading doctype) follows. Nothing from the page is ever
     * searched or placed before the policy, so early scripts, fake heads or comments cannot run first.
     */
    fun prepare(html: String): String {
        val src = html.removePrefix("\uFEFF")
        val rest = LEADING_DOCTYPE.find(src)?.let { src.substring(it.range.last + 1) } ?: src
        return DOCTYPE + prelude(rest) + rest
    }

    private val GB18030: Charset? = runCatching { Charset.forName("GB18030") }.getOrNull()

    private fun tryDecode(cs: Charset, bytes: ByteArray, offset: Int): String? =
        try {
            cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        }

    /** Strict text decode (UTF-8 with BOM/UTF-16 BOM, else UTF-8 then GB18030); null for binary or non-markup. */
    fun decode(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        val text = when {
            bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
                tryDecode(Charsets.UTF_8, bytes, 3)
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                tryDecode(Charsets.UTF_16LE, bytes, 2)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                tryDecode(Charsets.UTF_16BE, bytes, 2)
            bytes.any { it == 0.toByte() } -> null
            else -> tryDecode(Charsets.UTF_8, bytes, 0) ?: GB18030?.let { tryDecode(it, bytes, 0) }
        } ?: return null
        return text.takeIf { it.contains('<') }
    }

    /** Subresource requests the card may load: only data/blob URLs created by the page itself. */
    fun allowsResource(url: String?): Boolean {
        val u = url?.trim()?.lowercase() ?: return false
        return u.startsWith("data:") || u.startsWith("blob:") || u == "about:blank"
    }

    /** Navigations the card may follow: none (the page is a single inline document). */
    fun allowsNavigation(url: String?): Boolean = url?.trim()?.lowercase() == "about:blank"
}
