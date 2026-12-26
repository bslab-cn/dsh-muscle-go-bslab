package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartKeepAwakePolicyTest {

    @Test
    fun staysOffWhenCompletelyIdleWithoutRecentEvents() {
        val policy = SmartKeepAwakePolicy()
        val snap = policy.evaluate(
            nowMs = 1_000L,
            isRecording = false,
            isTranscribing = false,
            isChatRunning = false,
        )
        assertFalse(snap.keepScreenOn)
        assertEquals(0L, snap.remainingMs)
    }

    @Test
    fun keepsScreenOnDuringRecordingTranscribingAndChatRunning() {
        val policy = SmartKeepAwakePolicy()
        assertTrue(policy.evaluate(1_000L, isRecording = true, isTranscribing = false, isChatRunning = false).keepScreenOn)
        assertTrue(policy.evaluate(1_000L, isRecording = false, isTranscribing = true, isChatRunning = false).keepScreenOn)
        assertTrue(policy.evaluate(1_000L, isRecording = false, isTranscribing = false, isChatRunning = true).keepScreenOn)
    }

    @Test
    fun aiFinishGrants45SecondsThenAutoReleases() {
        val policy = SmartKeepAwakePolicy()
        policy.onChatRunningChanged(true, 10_000L)
        assertTrue(policy.evaluate(15_000L, isRecording = false, isTranscribing = false, isChatRunning = true).keepScreenOn)

        // Transition true -> false at t = 20_000ms
        policy.onChatRunningChanged(false, 20_000L)

        // 44_999ms later -> still kept awake with 1ms left
        val almostDone = policy.evaluate(64_999L, isRecording = false, isTranscribing = false, isChatRunning = false)
        assertTrue(almostDone.keepScreenOn)
        assertEquals(1L, almostDone.remainingMs)

        // Exactly 45_000ms later -> released for clean full-black sleep
        val expired = policy.evaluate(65_000L, isRecording = false, isTranscribing = false, isChatRunning = false)
        assertFalse(expired.keepScreenOn)
        assertEquals(0L, expired.remainingMs)
    }

    @Test
    fun screenWakeAndRemoteKeyExtend45SecondGraceWindow() {
        val policy = SmartKeepAwakePolicy()
        policy.onScreenOn(1_000L)
        assertTrue(policy.evaluate(12_000L, false, false, false).keepScreenOn)
        assertEquals(34_000L, policy.evaluate(12_000L, false, false, false).remainingMs)

        // Remote key pressed at t = 30_000ms refreshes the full 45s window to t = 75_000ms
        policy.onRemoteKey(30_000L)
        val afterKey = policy.evaluate(60_000L, false, false, false)
        assertTrue(afterKey.keepScreenOn)
        assertEquals(15_000L, afterKey.remainingMs)

        val afterExpire = policy.evaluate(75_000L, false, false, false)
        assertFalse(afterExpire.keepScreenOn)
    }

    @Test
    fun screenOffImmediatelyReleasesKeepAwakeEvenIfBusy() {
        val policy = SmartKeepAwakePolicy()
        policy.onScreenOn(1_000L)
        policy.onChatRunningChanged(true, 1_000L)
        assertTrue(policy.evaluate(2_000L, isRecording = true, isTranscribing = true, isChatRunning = true).keepScreenOn)

        // Power button -> SCREEN_OFF clears timer and immediately drops keep-awake
        policy.onScreenOff()
        val offSnap = policy.evaluate(2_001L, isRecording = true, isTranscribing = true, isChatRunning = true)
        assertFalse(offSnap.keepScreenOn)
        assertEquals(0L, offSnap.remainingMs)

        // Remote key events arriving while screenOff do not re-arm keep-awake
        policy.onRemoteKey(3_000L)
        assertFalse(policy.evaluate(3_100L, false, false, false).keepScreenOn)

        // Subsequent SCREEN_ON re-arms cleanly for 45s
        policy.onScreenOn(10_000L)
        assertTrue(policy.evaluate(10_500L, false, false, false).keepScreenOn)
        assertFalse(policy.evaluate(55_000L, false, false, false).keepScreenOn)
    }
}
