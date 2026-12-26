package com.bslab.dshmuscle.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneVoiceOverlayLogicTest {
    @Test fun formatterBlankReturnsEmpty() {
        assertEquals("", PhoneVoiceCommandFormatter.formatForAi("   ", "com.tencent.mm"))
    }

    @Test fun formatterTrimsAndAppendsForegroundPackage() {
        val s = PhoneVoiceCommandFormatter.formatForAi("  打开相机 ", "com.tencent.mm")
        assertEquals(
            "[手机语音控机] 请用最简步骤直接通过 phone MCP（phone_act 默认已附带操作后界面树，无需额外 phone_observe）操作我的手机完成：打开相机（当前前台应用：com.tencent.mm）",
            s,
        )
    }

    @Test fun formatterSkipsOwnOrBlankPackage() {
        val base = "[手机语音控机] 请用最简步骤直接通过 phone MCP（phone_act 默认已附带操作后界面树，无需额外 phone_observe）操作我的手机完成：返回桌面"
        assertEquals(base, PhoneVoiceCommandFormatter.formatForAi("返回桌面", "com.bslab.dshmuscle"))
        assertEquals(base, PhoneVoiceCommandFormatter.formatForAi("返回桌面", null))
        assertEquals(base, PhoneVoiceCommandFormatter.formatForAi("返回桌面", "  "))
    }

    @Test fun cancelThreshold() {
        assertTrue(OverlayGestureState.shouldCancelVoice(-200f, 100f))
        assertFalse(OverlayGestureState.shouldCancelVoice(-100f, 100f))
        assertFalse(OverlayGestureState.shouldCancelVoice(150f, 100f))
        assertFalse(OverlayGestureState.shouldCancelVoice(0f, 100f))
    }

    @Test fun slopDetection() {
        assertFalse(OverlayGestureState.movedBeyondSlop(5f, -5f, 8f))
        assertTrue(OverlayGestureState.movedBeyondSlop(9f, 0f, 8f))
        assertTrue(OverlayGestureState.movedBeyondSlop(0f, -9f, 8f))
    }

    @Test fun holdStartRules() {
        assertTrue(OverlayGestureState.shouldStartRecording(180, dragging = false, alreadyRecording = false))
        assertFalse(OverlayGestureState.shouldStartRecording(179, dragging = false, alreadyRecording = false))
        assertFalse(OverlayGestureState.shouldStartRecording(500, dragging = true, alreadyRecording = false))
        assertFalse(OverlayGestureState.shouldStartRecording(500, dragging = false, alreadyRecording = true))
    }

    @Test fun classifyRelease() {
        assertEquals(OverlayGesture.TAP, OverlayGestureState.classifyRelease(false, 0f, 100f, false))
        assertEquals(OverlayGesture.DRAG, OverlayGestureState.classifyRelease(false, 0f, 100f, true))
        assertEquals(OverlayGesture.HOLD_RECORD, OverlayGestureState.classifyRelease(true, -20f, 100f, false))
        assertEquals(OverlayGesture.CANCEL, OverlayGestureState.classifyRelease(true, -300f, 100f, false))
    }

    @Test fun snapEdge() {
        assertEquals(16, OverlayGestureState.snapEdgeX(100, 1080, 150, 16))
        assertEquals(1080 - 150 - 16, OverlayGestureState.snapEdgeX(900, 1080, 150, 16))
        assertEquals(16, OverlayGestureState.snapEdgeX(539, 1080, 150, 16))
        assertEquals(1080 - 150 - 16, OverlayGestureState.snapEdgeX(540, 1080, 150, 16))
        assertEquals(16, OverlayGestureState.snapEdgeX(900, 100, 150, 16))
    }

    @Test fun clampY() {
        assertEquals(16, OverlayGestureState.clampY(-50, 2000, 150, 16))
        assertEquals(2000 - 150 - 16, OverlayGestureState.clampY(5000, 2000, 150, 16))
        assertEquals(700, OverlayGestureState.clampY(700, 2000, 150, 16))
    }

    @Test fun pillIdleCollapsedUnlessRunning() {
        val idle = OverlayGestureState.pillFor(PhoneControlStatus.STANDBY, VoiceOrbPhase.IDLE, "")
        assertFalse(idle.expanded)
        assertFalse(idle.showEmergencyStop)
        val off = OverlayGestureState.pillFor(PhoneControlStatus.STOPPED, VoiceOrbPhase.IDLE, "点击中…")
        assertFalse(off.expanded)
    }

    @Test fun pillRunningShowsActionAndStop() {
        val p = OverlayGestureState.pillFor(PhoneControlStatus.RUNNING, VoiceOrbPhase.IDLE, "点击中…")
        assertTrue(p.expanded)
        assertTrue(p.showEmergencyStop)
        assertEquals("AI 控机 · 点击中…", p.text)
        assertEquals("AI 控机 · 执行中…", OverlayGestureState.pillFor(PhoneControlStatus.RUNNING, VoiceOrbPhase.IDLE, " ").text)
    }

    @Test fun pillVoicePhases() {
        val s = PhoneControlStatus.STANDBY
        assertEquals("松开发送 · 上滑取消", OverlayGestureState.pillFor(s, VoiceOrbPhase.RECORDING, "").text)
        assertEquals("松开取消", OverlayGestureState.pillFor(s, VoiceOrbPhase.CANCEL_READY, "").text)
        assertEquals("识别中…", OverlayGestureState.pillFor(s, VoiceOrbPhase.TRANSCRIBING, "").text)
        assertEquals("已派发：开灯", OverlayGestureState.pillFor(s, VoiceOrbPhase.DISPATCHED, "", "已派发：开灯").text)
        assertEquals("已派发", OverlayGestureState.pillFor(s, VoiceOrbPhase.DISPATCHED, "").text)
        val resPill = OverlayGestureState.pillFor(s, VoiceOrbPhase.RESULT, "", "第一条短信：10086话费提醒")
        assertTrue(resPill.expanded)
        assertFalse(resPill.showEmergencyStop)
        assertEquals("第一条短信：10086话费提醒", resPill.text)
        assertEquals("未识别到清晰语音", OverlayGestureState.pillFor(s, VoiceOrbPhase.ERROR, "", "未识别到清晰语音").text)
        assertTrue(OverlayGestureState.pillFor(s, VoiceOrbPhase.RECORDING, "").expanded)
        assertFalse(OverlayGestureState.pillFor(s, VoiceOrbPhase.RECORDING, "").showEmergencyStop)
        assertTrue(OverlayGestureState.pillFor(PhoneControlStatus.RUNNING, VoiceOrbPhase.ERROR, "").showEmergencyStop)
    }
}
