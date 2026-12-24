package com.bslab.dshmuscle.data

import org.junit.Assert.*
import org.junit.Test

class DocumentPreviewTest {
    @Test fun markdownAlwaysUsesTheActionCard() {
        for (file in listOf("说明.MD", "x/文档.Markdown", "a.md")) {
            assertEquals(FileKind.Markdown, fileKindOf(file))
            assertFalse(opensInTextReader(file, 1024))
            assertTrue(isMarkdownPath(file))
        }
        assertEquals(FileKind.Text, fileKindOf("report.md.txt"))
    }

    @Test fun previewFamiliesAreIndependentOfDirectoryNames() {
        val types = mapOf(
            "file.xlsx" to FileKind.Office, "Doc.PPtX" to FileKind.Office, "a.doc" to FileKind.Office,
            "笔记.txt" to FileKind.Text, "diagram.svg" to FileKind.Image, "1.png" to FileKind.Image,
            "audio.M4A" to FileKind.Audio, "demo.Mp4" to FileKind.Video, "book.PDF" to FileKind.Pdf,
            "other.zip" to FileKind.Other,
        )
        for ((name, kind) in types) assertEquals(name, kind, fileKindOf("work.md/plan.pdf/$name"))
    }

    @Test fun lastPageIsReachableBeyondEighty() {
        assertEquals("81 页", PdfPageSizing.totalLabel(81))
        assertEquals("第 81 / 81 页", PdfPageSizing.pageLabel(80, 81))
        assertEquals(80, PdfPageSizing.keepRange(79, 80, 81).last)
        assertTrue(PdfPageSizing.keepRange(0, 0, 0).isEmpty())
        assertTrue(0 !in PdfPageSizing.keepRange(999, 1001, 5000))
        assertEquals(0..0, PdfPageSizing.keepRange(0, 0, 1))
    }

    @Test fun pageRenderIsBoundedForExtremeAspectRatios() {
        for (size in listOf(1 to Int.MAX_VALUE, Int.MAX_VALUE to 1, 0 to 0, 12 to 34, 1024 to 1420)) {
            val (w,h) = PdfPageSizing.targetSize(size.first, size.second, Int.MAX_VALUE)
            assertTrue(w in 1..PdfPageSizing.MAX_PAGE_EDGE_PX)
            assertTrue(h in 1..PdfPageSizing.MAX_PAGE_EDGE_PX)
            assertTrue(w.toLong() * h <= PdfPageSizing.MAX_PAGE_PIXELS)
        }
        assertEquals(1500 to 1000, PdfPageSizing.targetSize(150, 100, PdfPageSizing.renderWidth(1000)))
    }
}
