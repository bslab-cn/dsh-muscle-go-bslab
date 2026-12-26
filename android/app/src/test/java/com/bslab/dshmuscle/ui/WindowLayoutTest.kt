package com.bslab.dshmuscle.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowLayoutTest {

    @Test
    fun phoneCompactSpecsRemainUnchanged() {
        listOf(390 to 844, 412 to 915).forEach { (w, h) ->
            val spec = computeWindowLayout(w, h)
            assertEquals(WindowWidthTier.Compact, spec.tier)
            assertEquals(w, spec.widthDp)
            assertEquals(h, spec.heightDp)
            assertFalse(spec.isTablet)
            assertFalse(spec.usePersistentSidebar)
            assertEquals(0, spec.sidebarWidthDp)
            assertNull(spec.drawerMaxWidthDp)
            assertNull(spec.contentMaxWidthDp)
            assertNull(spec.chatMaxWidthDp)
            assertEquals(320, spec.userBubbleMaxWidthDp)
            assertNull(spec.sheetMaxWidthDp)
            assertFalse(spec.isCompactHeight)
        }
    }

    @Test
    fun oppoPadMiniPortraitUsesMediumTier() {
        val spec = computeWindowLayout(640, 960)
        assertEquals(WindowWidthTier.Medium, spec.tier)
        assertEquals(640, spec.widthDp)
        assertEquals(960, spec.heightDp)
        assertTrue(spec.isTablet)
        assertFalse(spec.usePersistentSidebar)
        assertEquals(0, spec.sidebarWidthDp)
        assertEquals(340, spec.drawerMaxWidthDp)
        assertEquals(580, spec.contentMaxWidthDp)
        assertEquals(620, spec.chatMaxWidthDp)
        assertEquals(440, spec.userBubbleMaxWidthDp)
        assertEquals(560, spec.sheetMaxWidthDp)
        assertFalse(spec.isCompactHeight)
    }

    @Test
    fun oppoPadMiniLandscapeUsesExpandedTierWithPersistentSidebar() {
        val spec = computeWindowLayout(960, 640)
        assertEquals(WindowWidthTier.Expanded, spec.tier)
        assertEquals(960, spec.widthDp)
        assertEquals(640, spec.heightDp)
        assertTrue(spec.isTablet)
        assertTrue(spec.usePersistentSidebar)
        assertEquals(336, spec.sidebarWidthDp)
        assertEquals(340, spec.drawerMaxWidthDp)
        assertEquals(680, spec.contentMaxWidthDp)
        assertEquals(760, spec.chatMaxWidthDp)
        assertEquals(480, spec.userBubbleMaxWidthDp)
        assertEquals(600, spec.sheetMaxWidthDp)
        assertFalse(spec.isCompactHeight)
    }

    @Test
    fun smallFloatingWindowStaysCompact() {
        val spec = computeWindowLayout(420, 680)
        assertEquals(WindowWidthTier.Compact, spec.tier)
        assertFalse(spec.isTablet)
        assertFalse(spec.usePersistentSidebar)
        assertNull(spec.contentMaxWidthDp)
        assertNull(spec.chatMaxWidthDp)
        assertNull(spec.sheetMaxWidthDp)
        assertEquals(320, spec.userBubbleMaxWidthDp)
        assertFalse(spec.isCompactHeight)
    }

    @Test
    fun widthTierBoundariesAreExact() {
        assertEquals(WindowWidthTier.Compact, computeWindowLayout(599, 800).tier)
        assertEquals(WindowWidthTier.Medium, computeWindowLayout(600, 800).tier)
        assertEquals(WindowWidthTier.Medium, computeWindowLayout(839, 800).tier)
        assertEquals(WindowWidthTier.Expanded, computeWindowLayout(840, 800).tier)
    }

    @Test
    fun compactHeightThresholdsMatchTier() {
        assertTrue(computeWindowLayout(390, 499).isCompactHeight)
        assertFalse(computeWindowLayout(390, 500).isCompactHeight)
        assertTrue(computeWindowLayout(640, 539).isCompactHeight)
        assertFalse(computeWindowLayout(640, 540).isCompactHeight)
        assertTrue(computeWindowLayout(960, 539).isCompactHeight)
        assertFalse(computeWindowLayout(960, 540).isCompactHeight)
    }
}
