package com.bslab.dshmuscle.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplySelectionTextTest {
    @Test
    fun quotePrefixesEveryLineAndEndsWithBlankLine() {
        assertEquals("> 第一行\n> 第二行\n\n", formatSelectionQuote("第一行\n第二行"))
    }

    @Test
    fun quoteKeepsInnerBlankLinesAsBareMarker() {
        assertEquals("> a\n>\n> b\n\n", formatSelectionQuote("a\n\nb"))
    }

    @Test
    fun quoteTrimsEdgeBlankLinesAndNormalizesCrLf() {
        assertEquals("> a\n> b\n\n", formatSelectionQuote("\n\na\r\nb\r\n\n"))
    }

    @Test
    fun quoteOfBlankSelectionIsEmpty() {
        assertEquals("", formatSelectionQuote("  \n \n"))
        assertEquals("", formatSelectionQuote(""))
    }

    @Test
    fun menuGoesAboveSelectionWhenThereIsRoom() {
        assertEquals(200f, replyMenuTop(300f, 340f, 80f, 20f, 30f, 50f, 1800f), 0.001f)
    }

    @Test
    fun menuGoesBelowSelectionAndClearsHandlesWhenNoRoomAbove() {
        assertEquals(140f + 30f, replyMenuTop(60f, 140f, 80f, 20f, 30f, 50f, 1800f), 0.001f)
    }

    @Test
    fun menuStaysVisibleWhenSelectionStartsOffscreenAndFillsScreen() {
        val top = replyMenuTop(-900f, 3000f, 80f, 20f, 30f, 50f, 1800f)
        assertTrue(top >= 50f)
        assertTrue(top + 80f <= 1800f)
    }

    @Test
    fun menuStaysVisibleWhenSelectionStartsAboveAndEndsBelowViewport() {
        val top = replyMenuTop(-100f, 2500f, 80f, 20f, 30f, 50f, 1800f)
        assertTrue(top >= 50f)
        assertTrue(top + 80f <= 1800f)
    }

    private fun pin(rows: List<String>, prev: String?) =
        pinHeldRow(rows, "draft:1", "draft:1", prev, { it }, { it.startsWith("msg") })

    @Test
    fun pinKeepsRowsWhenDraftStillLive() {
        val rows = listOf("u1", "draft:1")
        assertEquals(rows, pin(rows, "u1"))
    }

    @Test
    fun pinReplacesFinalMessageThatTookDraftsPlace() {
        assertEquals(listOf("u1", "draft:1"), pin(listOf("u1", "msg9"), "u1"))
    }

    @Test
    fun pinInsertsAtOriginalPositionWhenNoReplacementRow() {
        assertEquals(listOf("u1", "draft:1", "tools"), pin(listOf("u1", "tools"), "u1"))
        assertEquals(listOf("draft:1", "u1"), pin(listOf("u1"), null))
    }

    @Test
    fun pinAppendsWhenPreviousRowIsGone() {
        assertEquals(listOf("a", "draft:1"), pin(listOf("a"), "missing"))
    }

    @Test
    fun linkGuardBlocksLongPressAndActiveSelectionOnly() {
        val g = ReplyLinkGuard()
        g.onDown(selectionActive = false)
        assertFalse(g.blocked())
        g.onLongPress()
        assertTrue(g.blocked())
        g.onDown(selectionActive = true)
        assertTrue(g.blocked())
        g.onDown(selectionActive = false)
        assertFalse(g.blocked())
    }
}
