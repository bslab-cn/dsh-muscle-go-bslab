package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextReaderTest {
    @Test
    fun markdownOpensInReaderButHtmlCsvAndBinariesDoNot() {
        assertTrue(opensInTextReader("/a/项目状态.md", 1535))
        assertTrue(opensInTextReader("README.MD", 10))
        assertFalse(opensInTextReader("a.html", 10))
        assertFalse(opensInTextReader("a.csv", 10))
        assertFalse(opensInTextReader("a.docx", 10))
        assertFalse(opensInTextReader("/a.b/binary", 10))
        assertFalse(opensInTextReader("big.md", INLINE_TEXT_MAX_BYTES + 1))
    }

    @Test
    fun pagesThroughLocalText() {
        val full = (1..5).joinToString("\n") { "行$it" }
        val first = localTextPage("a.md", full, 20, 3)
        assertEquals("行1\n行2\n行3", first.text)
        assertFalse(first.eof)
        val all = localTextPage("a.md", full, 20, 6)
        assertEquals(full, all.text)
        assertTrue(all.eof)
        assertTrue(localTextPage("a.md", "", 0, 3).eof)
    }
}
