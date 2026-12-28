package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliverableAnnotationModelTest {

    @Test
    fun addEraseAndRenumberKeepsBadgesContinuous() {
        var strokes = emptyList<DeliverableStroke>()
        strokes = DeliverableAnnotationModel.addStroke(
            strokes,
            DeliverableAnnotTool.NumberedCircle,
            0xFFFF0000.toInt(),
            listOf(NormPoint(0.1f, 0.1f), NormPoint(0.25f, 0.25f)),
            nextId = 1L,
        )
        strokes = DeliverableAnnotationModel.addStroke(
            strokes,
            DeliverableAnnotTool.FreehandPen,
            0xFFFF0000.toInt(),
            listOf(NormPoint(0.8f, 0.8f, 0.2f), NormPoint(0.9f, 0.9f, 0.8f)),
            nextId = 2L,
        )
        strokes = DeliverableAnnotationModel.addStroke(
            strokes,
            DeliverableAnnotTool.NumberedArrow,
            0xFFFF0000.toInt(),
            listOf(NormPoint(0.4f, 0.4f), NormPoint(0.6f, 0.5f)),
            nextId = 3L,
        )
        strokes = DeliverableAnnotationModel.addStroke(
            strokes,
            DeliverableAnnotTool.NumberedCircle,
            0xFFFF0000.toInt(),
            listOf(NormPoint(0.7f, 0.1f), NormPoint(0.85f, 0.25f)),
            nextId = 4L,
        )

        assertEquals(listOf(1, null, 2, 3), strokes.map { it.badgeNumber })
        assertEquals("①~③", DeliverableAnnotationModel.formatBadgeRange(strokes))

        // Erase the middle arrow (badge 2) -> circle #3 must smoothly renumber to 2!
        val afterErase = DeliverableAnnotationModel.eraseAt(strokes, NormPoint(0.5f, 0.45f))
        assertEquals(3, afterErase.size)
        assertEquals(listOf(1, null, 2), afterErase.map { it.badgeNumber })
        assertEquals("①~②", DeliverableAnnotationModel.formatBadgeRange(afterErase))

        // Undo removes last circle -> remaining numbered badge is ①
        val afterUndo = DeliverableAnnotationModel.undoLast(afterErase)
        assertEquals("①", DeliverableAnnotationModel.formatBadgeRange(afterUndo))
    }

    @Test
    fun formatVideoTimecodeAndHeadersMatchContract() {
        assertEquals("00:00.000", DeliverableAnnotationModel.formatVideoTimecode(-500L))
        assertEquals("00:14.320", DeliverableAnnotationModel.formatVideoTimecode(14_320L))
        assertEquals("02:05.007", DeliverableAnnotationModel.formatVideoTimecode(125_007L))
        assertEquals("01:00:01.250", DeliverableAnnotationModel.formatVideoTimecode(3_601_250L))

        val oneCircle = DeliverableAnnotationModel.addStroke(
            emptyList(),
            DeliverableAnnotTool.NumberedCircle,
            0xFFFF0000.toInt(),
            listOf(NormPoint(0.1f, 0.1f), NormPoint(0.3f, 0.3f)),
            nextId = 1L,
        )
        val twoCircles = DeliverableAnnotationModel.addStroke(
            oneCircle,
            DeliverableAnnotTool.NumberedCircle,
            0xFFFF0000.toInt(),
            listOf(NormPoint(0.5f, 0.5f), NormPoint(0.7f, 0.7f)),
            nextId = 2L,
        )

        val excelHeader = DeliverableAnnotationModel.buildSourceHeader(
            DeliverableAnnotTarget(DeliverableKind.Excel, "2026财务模型.xlsx", "/Users/demo/2026财务模型.xlsx", pageNumber = 3, pageCount = 12),
            twoCircles,
        )
        assertEquals(
            "[文档笔批回源] 原始文件: /Users/demo/2026财务模型.xlsx (Excel) | 批注页码: 第 3 / 12 页 | 标注序号: ①~②",
            excelHeader,
        )

        val pdfHeader = DeliverableAnnotationModel.buildSourceHeader(
            DeliverableAnnotTarget(DeliverableKind.Pdf, "标书.pdf", "/Users/demo/标书.pdf", pageNumber = 5, pageCount = 20),
            oneCircle,
        )
        assertEquals(
            "[PDF笔批回源] 原始文件: /Users/demo/标书.pdf | 批注页码: 第 5 / 20 页 | 标注序号: ①",
            pdfHeader,
        )

        val videoHeader = DeliverableAnnotationModel.buildSourceHeader(
            DeliverableAnnotTarget(DeliverableKind.VideoFrame, "样片.mp4", "/Users/demo/样片.mp4", videoPositionMs = 14_320L),
            oneCircle,
        )
        assertEquals(
            "[视频定格审片回源] 原始文件: /Users/demo/样片.mp4 | 精确时间码: 00:14.320 | 标注序号: ①",
            videoHeader,
        )

        val webHeader = DeliverableAnnotationModel.buildSourceHeader(
            DeliverableAnnotTarget(DeliverableKind.WebPage, "选集.html", "/Users/demo/选集.html"),
            oneCircle,
        )
        assertEquals(
            "[网页/代码笔批回源] 原始文件: /Users/demo/选集.html | 标注序号: ①",
            webHeader,
        )

        val emptyPrompt = DeliverableAnnotationModel.buildPrompt(
            DeliverableAnnotTarget(DeliverableKind.Image, "主图.png", "/Users/demo/主图.png"),
            oneCircle,
            "   ",
        )
        assertTrue(emptyPrompt.contains("[图片笔批回源] 原始文件: /Users/demo/主图.png | 标注序号: ①"))
        assertTrue(emptyPrompt.endsWith(DeliverableAnnotationModel.DEFAULT_EMPTY_INSTRUCTION))
    }

    @Test
    fun togglePenEraserPressureHoverAndRemoteRouting() {
        val (toEraser, savedDraw) = DeliverableAnnotationModel.togglePenAndEraser(
            DeliverableAnnotTool.NumberedArrow,
            DeliverableAnnotTool.NumberedCircle,
        )
        assertEquals(DeliverableAnnotTool.Eraser, toEraser)
        assertEquals(DeliverableAnnotTool.NumberedArrow, savedDraw)

        val (backToArrow, _) = DeliverableAnnotationModel.togglePenAndEraser(toEraser, savedDraw)
        assertEquals(DeliverableAnnotTool.NumberedArrow, backToArrow)

        assertTrue(DeliverableAnnotationModel.canRouteRemoteVoiceToAnnotation(true))
        assertFalse(DeliverableAnnotationModel.canRouteRemoteVoiceToAnnotation(false))
        assertNull(DeliverableAnnotationModel.formatBadgeRange(emptyList()))

        val lightStroke = DeliverableAnnotationModel.mapPressureToStrokeWidth(10f, 0.1f)
        val heavyStroke = DeliverableAnnotationModel.mapPressureToStrokeWidth(10f, 1.0f)
        assertTrue(heavyStroke > lightStroke * 2f)

        assertTrue(DeliverableAnnotationModel.shouldSyncStylusHover(null, null, 100, 100, 0L, 1000L))
        assertFalse(DeliverableAnnotationModel.shouldSyncStylusHover(100, 100, 101, 101, 1000L, 1100L))
        assertFalse(DeliverableAnnotationModel.shouldSyncStylusHover(100, 100, 110, 110, 1000L, 1020L))
        assertTrue(DeliverableAnnotationModel.shouldSyncStylusHover(100, 100, 110, 110, 1000L, 1050L))
    }

    @Test
    fun deliverableKindFromPathClassifiesAllFormats() {
        assertEquals(DeliverableKind.Word, DeliverableKind.fromPath("a/b/方案.docx"))
        assertEquals(DeliverableKind.Excel, DeliverableKind.fromPath("a/b/财务.xlsx"))
        assertEquals(DeliverableKind.PowerPoint, DeliverableKind.fromPath("a/b/汇报.pptx"))
        assertEquals(DeliverableKind.Pdf, DeliverableKind.fromPath("a/b/合同.pdf"))
        assertEquals(DeliverableKind.Image, DeliverableKind.fromPath("a/b/主图.png"))
        assertEquals(DeliverableKind.VideoFrame, DeliverableKind.fromPath("a/b/样片.mp4"))
        assertEquals(DeliverableKind.WebPage, DeliverableKind.fromPath("a/b/选集.html"))
        assertEquals(DeliverableKind.TextCode, DeliverableKind.fromPath("a/b/AppViewModel.kt"))
    }

    @Test
    fun `screen pictures name the screen instead of a source file`() {
        val target = DeliverableAnnotTarget(DeliverableKind.Screen, "主屏")
        val strokes = DeliverableAnnotationModel.addStroke(
            emptyList(),
            DeliverableAnnotTool.NumberedCircle,
            0xFFFF3B30.toInt(),
            listOf(NormPoint(0.1f, 0.1f), NormPoint(0.4f, 0.4f)),
            nextId = 1L,
        )
        val asked = DeliverableAnnotationModel.buildPrompt(target, strokes, "这个报错怎么解决")
        assertEquals("[电脑画面圈批] 屏幕: 主屏 | 标注序号: ①\n这个报错怎么解决", asked)
        val silent = DeliverableAnnotationModel.buildPrompt(target, emptyList(), "  ")
        assertEquals("[电脑画面圈批] 屏幕: 主屏\n${DeliverableAnnotationModel.DEFAULT_SCREEN_INSTRUCTION}", silent)
    }
}
