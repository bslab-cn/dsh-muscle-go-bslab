package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextReaderTest {
    @Test
    fun plainTextOpensInReaderButMarkdownHtmlCsvAndBinariesDoNot() {
        assertTrue(opensInTextReader("/a/notes.txt", 1535))
        assertTrue(opensInTextReader("config.json", 10))
        assertFalse(opensInTextReader("/a/项目状态.md", 1535))
        assertFalse(opensInTextReader("README.MD", 10))
        assertFalse(opensInTextReader("guide.markdown", 10))
        assertFalse(opensInTextReader("a.html", 10))
        assertFalse(opensInTextReader("a.csv", 10))
        assertFalse(opensInTextReader("a.docx", 10))
        assertFalse(opensInTextReader("/a.b/binary", 10))
        assertFalse(opensInTextReader("big.txt", INLINE_TEXT_MAX_BYTES + 1))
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

    @Test
    fun audioPathsRecognizedForBuiltInPlayer() {
        assertTrue(isAudioPath("/Users/leidai/voice/录音.m4a"))
        assertTrue(isAudioPath("CLIP.M4A"))
        assertTrue(isAudioPath("bgm.mp3"))
        assertTrue(isAudioPath("clip.wav"))
        assertTrue(isAudioPath("voice.aac"))
        assertTrue(isAudioPath("note.ogg"))
        assertTrue(isAudioPath("note.opus"))
        assertTrue(isAudioPath("lossless.flac"))
        assertFalse(isAudioPath("video.mp4"))
        assertFalse(isAudioPath("notes.md"))
        assertEquals("audio/mp4", guessMimeType("录音.m4a"))
        assertTrue(isPdfPath("/docs/方案.PDF"))
        assertFalse(isPdfPath("/docs/方案.pptx"))
        assertEquals("application/msword", guessMimeType("合同.doc"))
        assertEquals("application/vnd.ms-excel", guessMimeType("报价.xls"))
        assertEquals("application/vnd.ms-powerpoint", guessMimeType("汇报.ppt"))
        assertEquals("application/vnd.openxmlformats-officedocument.presentationml.presentation", guessMimeType("汇报.pptx"))
    }
}
