package com.bslab.dshmuscle.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TailFollowTest {
    @Test
    fun readingEarlierTextStopsFollowing() {
        val follow = TailFollow()
        follow.onUserDrag(deltaY = 6f, canGoBack = true)
        assertFalse(follow.following)
        follow.onSettled(toEnd = null, snapPx = 100)
        assertFalse("still far from the end", follow.following)
        follow.onSettled(toEnd = 900, snapPx = 100)
        assertFalse(follow.following)
    }

    @Test
    fun comingBackToTheEndResumes() {
        val follow = TailFollow(initial = false)
        follow.onSettled(toEnd = 40, snapPx = 100)
        assertTrue(follow.following)
    }

    @Test
    fun draggingTowardsTheEndOrOnShortListsKeepsFollowing() {
        val follow = TailFollow()
        follow.onUserDrag(deltaY = -20f, canGoBack = true)
        assertTrue(follow.following)
        follow.onUserDrag(deltaY = 20f, canGoBack = false)
        assertTrue(follow.following)
        follow.onUserDrag(deltaY = 1f, canGoBack = true)
        follow.resume()
        assertTrue(follow.following)
    }
}
