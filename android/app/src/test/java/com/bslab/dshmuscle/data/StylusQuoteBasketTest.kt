package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StylusQuoteBasketTest {

    @Test
    fun addQuoteTrimsIgnoresBlankAndDeduplicatesAdjacent() {
        var list = emptyList<StylusQuoteItem>()
        list = StylusQuoteBasket.addQuote(list, "   \n\t  ", "AI 回复")
        assertTrue(list.isEmpty())

        list = StylusQuoteBasket.addQuote(list, "  第一段重点  ", "AI 回复", nextId = 1L)
        assertEquals(1, list.size)
        assertEquals("第一段重点", list[0].text)

        // Exact adjacent duplicate ignored
        list = StylusQuoteBasket.addQuote(list, "第一段重点", "AI 回复", nextId = 2L)
        assertEquals(1, list.size)

        // Different source label is kept
        list = StylusQuoteBasket.addQuote(list, "第一段重点", "AppViewModel.kt:12", nextId = 3L)
        assertEquals(2, list.size)

        // Different text then repeating earlier non-adjacent text is allowed
        list = StylusQuoteBasket.addQuote(list, "第二段重点", "AI 回复", nextId = 4L)
        list = StylusQuoteBasket.addQuote(list, "第一段重点", "AI 回复", nextId = 5L)
        assertEquals(4, list.size)
    }

    @Test
    fun addQuoteCapsAtMaxItemsKeepingNewest() {
        var list = emptyList<StylusQuoteItem>()
        for (i in 1..15) {
            list = StylusQuoteBasket.addQuote(list, "重点 $i", "AI 回复", nextId = i.toLong())
        }
        assertEquals(StylusQuoteBasket.MAX_ITEMS, list.size)
        assertEquals("重点 4", list.first().text)
        assertEquals("重点 15", list.last().text)
    }

    @Test
    fun undoRemoveAndClearWorkCleanly() {
        var list = emptyList<StylusQuoteItem>()
        list = StylusQuoteBasket.addQuote(list, "A", nextId = 1L)
        list = StylusQuoteBasket.addQuote(list, "B", nextId = 2L)
        list = StylusQuoteBasket.addQuote(list, "C", nextId = 3L)

        list = StylusQuoteBasket.undoLast(list)
        assertEquals(listOf("A", "B"), list.map { it.text })

        list = StylusQuoteBasket.removeById(list, 1L)
        assertEquals(listOf("B"), list.map { it.text })

        list = StylusQuoteBasket.clear()
        assertTrue(list.isEmpty())
        assertTrue(StylusQuoteBasket.undoLast(list).isEmpty())
    }

    @Test
    fun formatSingleAndMultiQuotesWithSourceLabels() {
        assertEquals("改成更简洁的表达", StylusQuoteBasket.formatWithInstruction(emptyList(), "  改成更简洁的表达  "))

        val single = listOf(StylusQuoteItem(1L, "val foo = 1", "AppViewModel.kt:42"))
        val singleOut = StylusQuoteBasket.formatWithInstruction(single, "把这个变量改名")
        assertTrue(singleOut.contains("（来源：AppViewModel.kt:42）"))
        assertTrue(singleOut.contains("> val foo = 1"))
        assertTrue(singleOut.endsWith("把这个变量改名"))

        val multi = listOf(
            StylusQuoteItem(1L, "第一处原文", "AI 回复"),
            StylusQuoteItem(2L, "lineA\nlineB", "Main.kt:10-11"),
        )
        val multiOut = StylusQuoteBasket.formatWithInstruction(multi, "第一处删掉，第二处合并")
        assertTrue(multiOut.contains("① [AI 回复]\n> 第一处原文"))
        assertTrue(multiOut.contains("② [Main.kt:10-11]\n> lineA\n> lineB"))
        assertTrue(multiOut.endsWith("第一处删掉，第二处合并"))
    }

    @Test
    fun naturalBoundsAndWholeLineExtractionDoNotSplitIdentifiers() {
        val code = "val userSessionId = 42\nval nextToken = 99\nval done = true"
        // Drag inside "userSessionId"
        val range = StylusQuoteBasket.expandOffsetRangeToNaturalBounds(code, 6, 10)
        assertEquals("userSessionId", code.substring(range.first, range.last + 1))

        val (snippet, lines) = StylusQuoteBasket.extractWholeLines(code, 25, 45, lineNumberBase = 100)
        assertEquals("val nextToken = 99\nval done = true", snippet)
        assertEquals(101..102, lines)
        assertEquals("AppViewModel.kt:101-102", StylusQuoteBasket.formatSourceLineLabel("/a/b/AppViewModel.kt", lines))
    }

    @Test
    fun stylusEventHelperRecognizesOppoAndStandardKeys() {
        assertTrue(StylusEventHelper.isStylusDoubleTapKey(StylusEventHelper.KEYCODE_STYLUS_BUTTON_PRIMARY))
        assertTrue(StylusEventHelper.isStylusDoubleTapKey(StylusEventHelper.KEYCODE_STYLUS_BUTTON_SECONDARY))
        assertTrue(StylusEventHelper.isStylusDoubleTapKey(StylusEventHelper.KEYCODE_F19))
        assertTrue(StylusEventHelper.isStylusDoubleTapKey(StylusEventHelper.KEYCODE_F20))
        assertFalse(StylusEventHelper.isStylusDoubleTapKey(66)) // ENTER
        assertTrue(StylusEventHelper.isStylusButtonPressed(StylusEventHelper.MOTION_BUTTON_STYLUS_PRIMARY))
        assertFalse(StylusEventHelper.isStylusButtonPressed(0))
    }
}
