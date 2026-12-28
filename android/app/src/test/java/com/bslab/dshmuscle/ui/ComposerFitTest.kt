package com.bslab.dshmuscle.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerFitTest {
    // model with arrow 120, without 102, permission word 66, icon 38
    private fun fit(room: Int) = fitChoices(room, 120, 102, 66, 38)

    @Test
    fun everythingFits() {
        assertEquals(ChoiceFit(accessAsIcon = false, chevron = true, modelWidth = 120), fit(186))
    }

    @Test
    fun permissionWordsGoFirst() {
        assertEquals(ChoiceFit(accessAsIcon = true, chevron = true, modelWidth = 120), fit(185))
        assertEquals(ChoiceFit(accessAsIcon = true, chevron = true, modelWidth = 120), fit(158))
    }

    @Test
    fun thenTheArrow() {
        assertEquals(ChoiceFit(accessAsIcon = true, chevron = false, modelWidth = 102), fit(157))
        assertEquals(ChoiceFit(accessAsIcon = true, chevron = false, modelWidth = 102), fit(140))
    }

    @Test
    fun theNameIsCutLast() {
        assertEquals(ChoiceFit(accessAsIcon = true, chevron = false, modelWidth = 101), fit(139))
        assertEquals(ChoiceFit(accessAsIcon = true, chevron = false, modelWidth = 0), fit(20))
    }

    @Test
    fun withoutPermissionOnlyTheModelShrinks() {
        assertEquals(ChoiceFit(accessAsIcon = false, chevron = true, modelWidth = 120), fitChoices(120, 120, 102, 0, 0))
        assertEquals(ChoiceFit(accessAsIcon = false, chevron = false, modelWidth = 102), fitChoices(110, 120, 102, 0, 0))
    }

    @Test
    fun aWordShorterThanTheIconStays() {
        assertEquals(ChoiceFit(accessAsIcon = false, chevron = false, modelWidth = 102), fitChoices(136, 120, 102, 34, 38))
    }

    @Test
    fun ringShowsTheRemainingQuota() {
        val ring = quotaRing(59)
        assertEquals("59", ring.text)
        assertEquals(0.59f, ring.fraction, 0.0001f)
        assertEquals(QuotaLevel.Normal, ring.level)
        assertEquals("当前模型额度剩余 59%，点按看用量", ring.spoken)
    }

    @Test
    fun ringColoursFollowTheQuotaPanel() {
        assertEquals(QuotaLevel.Critical, quotaRing(0).level)
        assertEquals(QuotaLevel.Critical, quotaRing(15).level)
        assertEquals(QuotaLevel.Low, quotaRing(16).level)
        assertEquals(QuotaLevel.Low, quotaRing(35).level)
        assertEquals(QuotaLevel.Normal, quotaRing(36).level)
    }

    @Test
    fun ringWithoutAReadingSaysSoAndStaysInRange() {
        val unknown = quotaRing(null)
        assertNull(unknown.text)
        assertTrue(unknown.spoken.contains("读不到"))
        assertEquals("100", quotaRing(140).text)
        assertEquals("0", quotaRing(-3).text)
    }

    @Test
    fun contextIsOnlyMentionedFromEightyPercent() {
        assertNull(contextWarningPercent(null))
        assertNull(contextWarningPercent(0.799f))
        assertEquals(80, contextWarningPercent(0.8f))
        assertEquals(85, contextWarningPercent(0.85f))
    }
}
