package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedTextInboxTest {
    @Test
    fun sharedTextWaitsUntilTakenAndIsDeliveredOnce() {
        val inbox = PendingSharedText()
        assertTrue(inbox.offer("  分享的文字  "))
        assertTrue(inbox.hasPending())
        assertEquals("分享的文字", inbox.take())
        assertNull(inbox.take())
        assertFalse(inbox.hasPending())
    }

    @Test
    fun blankOrMissingTextIsIgnored() {
        val inbox = PendingSharedText()
        assertFalse(inbox.offer(null))
        assertFalse(inbox.offer("   \n"))
        assertNull(inbox.take())
    }

    @Test
    fun severalSharesBeforeEnteringAChatAreAllKept() {
        val inbox = PendingSharedText()
        inbox.offer("one")
        inbox.offer("two")
        assertEquals("one\n\ntwo", inbox.take())
    }

    @Test
    fun deliberateRepeatShareIsKeptNotDropped() {
        val inbox = PendingSharedText()
        inbox.offer("same")
        inbox.offer("same")
        assertEquals("same\n\nsame", inbox.take())
    }

    @Test
    fun newShareContainingAnEarlierParagraphIsNotLost() {
        val inbox = PendingSharedText()
        inbox.offer("intro")
        inbox.offer("intro\n\nplus more")
        assertEquals("intro\n\nintro\n\nplus more", inbox.take())
    }

    @Test
    fun multiParagraphTextKeepsItsLineBreaks() {
        val inbox = PendingSharedText()
        val shared = "line1\nline2\n\n  indented para\r\nlast"
        inbox.offer("\n" + shared + "\n")
        assertEquals(shared, inbox.take())
    }

    @Test
    fun clearDropsWaitingTextForLogout() {
        val inbox = PendingSharedText()
        inbox.offer("secret")
        inbox.clear()
        assertNull(inbox.take())
    }

    @Test
    fun textHandedBackAfterASessionSwitchIsDeliveredAgainOnce() {
        val inbox = PendingSharedText()
        inbox.offer("shared")
        val handedToComposer = inbox.take()!!
        // The chat changed before the composer inserted it: it goes back to waiting.
        inbox.offer(handedToComposer)
        assertEquals("shared", inbox.take())
        assertNull(inbox.take())
    }

    @Test
    fun hugeShareIsNeverCut() {
        val inbox = PendingSharedText()
        val huge = "x".repeat(20_000 + 500) + "END"
        inbox.offer(huge)
        assertEquals(huge, inbox.take())
    }

    @Test
    fun severalHugeSharesAreAllKeptInFull() {
        val inbox = PendingSharedText()
        val a = "a".repeat(15_000)
        val b = "b".repeat(15_000) + "TAIL"
        inbox.offer(a)
        inbox.offer(b)
        assertEquals(a + "\n\n" + b, inbox.take())
    }

    @Test
    fun sameShareHasSameTokenAndDifferentOnesDiffer() {
        val a = SharedIntentToken.of("android.intent.action.SEND", "hello", listOf("content://x/1"))
        val b = SharedIntentToken.of("android.intent.action.SEND", "hello", listOf("content://x/1"))
        val c = SharedIntentToken.of("android.intent.action.SEND", "hello!", listOf("content://x/1"))
        val d = SharedIntentToken.of("android.intent.action.SEND_MULTIPLE", "hello", listOf("content://x/1"))
        assertEquals(a, b)
        assertNotEquals(a, c)
        assertNotEquals(a, d)
    }
}
