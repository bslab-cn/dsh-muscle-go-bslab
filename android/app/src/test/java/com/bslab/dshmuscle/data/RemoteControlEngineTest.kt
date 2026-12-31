package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteControlEngineTest {

    private val singleCardKey = ChoiceCardKey(
        hostId = "host-1",
        sessionId = "sess-1",
        messageKey = "m1",
        contentHash = 101,
    )

    private val multiCardKey = ChoiceCardKey(
        hostId = "host-1",
        sessionId = "sess-1",
        messageKey = "m2",
        contentHash = 202,
    )

    private val singleChoiceDoc: NumberedChoiceDocument = NumberedChoicesParser.parse(
        """
        请选一个方案：
        [1] 先查日志再改代码
        [2] （推荐）直接修复并补单测
        [3] 暂时不动
        """.trimIndent(),
    )

    private val multiChoiceDoc: NumberedChoiceDocument = NumberedChoicesParser.parse(
        """
        ### 一、方案选择
        [1] 保守修补
        [2] （推荐）完整重构

        ### 二、施工模型
        [A] 轻量快速档
        [B] （推荐）主力中档
        """.trimIndent(),
    )

    private fun baseCtx(
        canControl: Boolean = true,
        isTextInputEditing: Boolean = false,
        hasPendingApproval: Boolean = false,
        pendingApprovalId: String? = null,
        choiceCardKey: ChoiceCardKey? = null,
        choiceDoc: NumberedChoiceDocument? = null,
        currentSelections: Map<String, List<String>> = emptyMap(),
        isChatRunning: Boolean = false,
        hasStagedRemoteDraft: Boolean = false,
        sidebarSessionCount: Int = 0,
        sidebarCurrentSessionIndex: Int = 0,
        inDrivingMode: Boolean = false,
    ) = RemoteContext(
        canControl = canControl,
        isTextInputEditing = isTextInputEditing,
        hasPendingApproval = hasPendingApproval,
        pendingApprovalId = pendingApprovalId,
        choiceCardKey = choiceCardKey,
        choiceDoc = choiceDoc,
        currentSelections = currentSelections,
        inDrivingMode = inDrivingMode,
        isChatRunning = isChatRunning,
        hasStagedRemoteDraft = hasStagedRemoteDraft,
        sidebarSessionCount = sidebarSessionCount,
        sidebarCurrentSessionIndex = sidebarCurrentSessionIndex,
    )

    @Test
    fun okToggleRecordingRespectsDebounceAndLongPressRepeat() {
        val engine = RemoteControlEngine()
        val ctx = baseCtx()

        // Press OK at t=1000ms -> StartRecording
        val start = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_000L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(start.consumed)
        assertEquals(RemoteAction.StartRecording, start.action)
        assertTrue(start.focusState.isRecording)

        // Repeat count > 0 while held for 1s -> consumed, no double toggle
        val repeat = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 1,
            nowMs = 1_800L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(repeat.consumed)
        assertEquals(RemoteAction.None, repeat.action)
        assertTrue(repeat.focusState.isRecording)

        // Release initial press -> consumed, no toggle
        val up = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_UP,
            repeatCount = 0,
            nowMs = 1_850L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(up.consumed)
        assertEquals(RemoteAction.None, up.action)
        assertTrue(up.focusState.isRecording)

        // Micro-switch bounce within 350ms (t=1200ms) -> ignored & consumed
        val bounce = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_200L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(bounce.consumed)
        assertEquals(RemoteAction.None, bounce.action)
        assertTrue(bounce.focusState.isRecording)

        // Press again after 400ms (t=1400ms) -> StopAndSendRecording
        val stop = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_400L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(stop.consumed)
        assertEquals(RemoteAction.StopAndSendRecording, stop.action)
        assertFalse(stop.focusState.isRecording)

        // Release stop press -> consumed
        val stopUp = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_UP,
            repeatCount = 0,
            nowMs = 1_450L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(stopUp.consumed)
        assertEquals(RemoteAction.None, stopUp.action)

        // Cooldown bounce within 250ms of stop (t=1550ms) -> ignored & consumed
        val restartBounce = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_550L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(restartBounce.consumed)
        assertEquals(RemoteAction.None, restartBounce.action)
        assertFalse(restartBounce.focusState.isRecording)

        // After cooldown (t=1700ms) -> can start again cleanly
        val restart = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_700L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(restart.consumed)
        assertEquals(RemoteAction.StartRecording, restart.action)
        assertTrue(restart.focusState.isRecording)
    }

    @Test
    fun backCancelsRecordingAndConsumesMatchingUpButDoesNotSwallowNormalBack() {
        val engine = RemoteControlEngine()
        val ctx = baseCtx()

        // Non-recording, non-choice-focus BACK -> NOT intercepted (let Android handle Back)
        val normalDown = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 100L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertFalse(normalDown.consumed)
        val normalUp = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_UP,
            repeatCount = 0,
            nowMs = 130L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertFalse(normalUp.consumed)

        // Start recording via VOICE key
        val start = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_VOICE_ASSIST,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 500L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(start.consumed)
        assertEquals(RemoteAction.StartRecording, start.action)

        // BACK cancels recording immediately (no debounce wait)
        val cancelDown = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 600L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(cancelDown.consumed)
        assertEquals(RemoteAction.CancelRecording, cancelDown.action)
        assertFalse(cancelDown.focusState.isRecording)

        // Matching ACTION_UP of that same BACK MUST be consumed so page doesn't exit
        val cancelUp = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_UP,
            repeatCount = 0,
            nowMs = 650L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(cancelUp.consumed)
        assertEquals(RemoteAction.None, cancelUp.action)

        // Next BACK press (now idle) is NOT consumed
        val nextBack = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 900L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertFalse(nextBack.consumed)
    }

    @Test
    fun upAndDownScrollChatSmoothlyIncludingKeyRepeats() {
        val engine = RemoteControlEngine()
        val ctx = baseCtx()

        val up = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_UP,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 100L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(up.consumed)
        assertEquals(RemoteAction.ScrollChat(-1), up.action)

        val upRepeat = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_UP,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 2,
            nowMs = 260L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(upRepeat.consumed)
        assertEquals(RemoteAction.ScrollChat(-1), upRepeat.action)

        val down = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_DOWN,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 500L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(down.consumed)
        assertEquals(RemoteAction.ScrollChat(1), down.action)
    }

    @Test
    fun singleGroupChoiceNavigationAndSubmit() {
        assertTrue(singleChoiceDoc.isSingleQuickGroup)
        val engine = RemoteControlEngine()
        val ctx = baseCtx(choiceCardKey = singleCardKey, choiceDoc = singleChoiceDoc)

        // RIGHT activates choice focus and preselects recommended option [2]
        val activate = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_RIGHT,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 100L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(activate.consumed)
        assertTrue(activate.focusState.choiceFocusActive)
        val sel1 = activate.action as RemoteAction.SelectChoiceOption
        assertEquals("2", sel1.marker)

        // RIGHT cycles to [3]
        val next = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_RIGHT,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 200L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertEquals("3", (next.action as RemoteAction.SelectChoiceOption).marker)

        // RIGHT wraps around to [1]
        val wrap = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_RIGHT,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 300L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertEquals("1", (wrap.action as RemoteAction.SelectChoiceOption).marker)

        // UP/DOWN still scroll chat for single-group quick card
        val scroll = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_UP,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 350L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertEquals(RemoteAction.ScrollChat(-1), scroll.action)

        // OK submits [1] with readable option text (never bare marker)
        val submit = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 400L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(submit.consumed)
        val submitAction = submit.action as RemoteAction.SubmitChoiceCard
        assertEquals("[1] 先查日志再改代码", submitAction.singleOptionSendText)
        assertFalse(submit.focusState.choiceFocusActive)
    }

    @Test
    fun multiGroupChoiceNavigationJumpExitAndMenuVoiceOverride() {
        assertEquals(2, multiChoiceDoc.groups.size)
        val engine = RemoteControlEngine()
        val ctx = baseCtx(choiceCardKey = multiCardKey, choiceDoc = multiChoiceDoc)

        // Activate group 0 via LEFT -> preselects recommended [2]
        val activate = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_LEFT,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 100L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        val firstSel = activate.action as RemoteAction.SelectChoiceOption
        assertEquals(0, firstSel.groupIndex)
        assertEquals("2", firstSel.marker)

        // Pressing OK while group 1 is still unselected jumps to group 1 & preselects recommended [B]
        val jump = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 200L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        val jumpAction = jump.action as RemoteAction.JumpToUnselectedGroup
        assertEquals(1, jumpAction.groupIndex)
        assertEquals("B", jumpAction.marker)
        assertTrue(jumpAction.hint.contains("下一题"))

        // UP returns to group 0, LEFT changes [2] -> [1]
        val upGroup = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_UP,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 300L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertEquals(0, (upGroup.action as RemoteAction.SelectChoiceOption).groupIndex)
        val switchOpt = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_LEFT,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 400L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertEquals("1", (switchOpt.action as RemoteAction.SelectChoiceOption).marker)

        // MENU during choice focus unconditionally starts voice recording
        val menuVoice = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_MENU,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 500L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(menuVoice.consumed)
        assertEquals(RemoteAction.StartRecording, menuVoice.action)
        assertTrue(menuVoice.focusState.isRecording)
        assertFalse(menuVoice.focusState.choiceFocusActive)

        // Cancel recording so we can test BACK exiting choice focus
        engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 600L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_UP,
            repeatCount = 0,
            nowMs = 620L,
            isRemoteDevice = true,
            ctx = ctx,
        )

        // Re-enter choice focus and submit when both groups selected
        engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_RIGHT,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_000L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        val submitAll = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_100L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        val payload = (submitAll.action as RemoteAction.SubmitChoiceCard).payloadText
        assertTrue(payload.contains("[1]") && payload.contains("[B]"))

        // Re-enter choice focus then BACK exits choice focus cleanly & consumes UP
        engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_RIGHT,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_300L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        val exitDown = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_400L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(exitDown.consumed)
        assertEquals(RemoteAction.ExitChoiceFocus, exitDown.action)
        assertFalse(exitDown.focusState.choiceFocusActive)
        val exitUp = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_UP,
            repeatCount = 0,
            nowMs = 1_440L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(exitUp.consumed)
    }

    @Test
    fun pendingApprovalTakesPrioritySupportsToggleSubmitAndTemporaryDismiss() {
        val engine = RemoteControlEngine()
        val ctx = baseCtx(
            hasPendingApproval = true,
            pendingApprovalId = "evt-42",
            choiceCardKey = singleCardKey,
            choiceDoc = singleChoiceDoc,
        )

        val focus = engine.syncContext(ctx)
        assertTrue(focus.approvalFocusActive)
        assertEquals(ApprovalFocusOption.ALLOW, focus.approvalOption)

        // LEFT toggles ALLOW -> DENY
        val toDeny = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_LEFT,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 100L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertEquals(RemoteAction.UpdateApprovalFocus(ApprovalFocusOption.DENY), toDeny.action)

        // RIGHT toggles DENY -> ALLOW
        val toAllow = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_RIGHT,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 200L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertEquals(RemoteAction.UpdateApprovalFocus(ApprovalFocusOption.ALLOW), toAllow.action)

        // BACK temporarily dismisses approval focus so OK returns to voice recording
        val dismiss = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 300L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertEquals(RemoteAction.DismissApprovalFocus, dismiss.action)
        assertFalse(dismiss.focusState.approvalFocusActive)

        val voiceOk = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 400L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertEquals(RemoteAction.StartRecording, voiceOk.action)

        // A NEW approval (evt-43) re-arms approval focus automatically after recording ends
        engine.markRecordingStopped(500L)
        val newCtx = ctx.copy(pendingApprovalId = "evt-43")
        val newFocus = engine.syncContext(newCtx)
        assertTrue(newFocus.approvalFocusActive)
        assertEquals(ApprovalFocusOption.ALLOW, newFocus.approvalOption)

        val submit = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 900L,
            isRemoteDevice = true,
            ctx = newCtx,
        )
        assertEquals(RemoteAction.SubmitApproval(allow = true), submit.action)
    }

    @Test
    fun textInputEditingProtectsNormalKeyboardKeysWhileAllowingDedicatedRemoteKeys() {
        val engine = RemoteControlEngine()
        val editingCtx = baseCtx(isTextInputEditing = true)

        // Alphabetic keyboard Enter / Del / Arrows must NOT be intercepted
        val kbEnter = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_ENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 100L,
            isRemoteDevice = false,
            ctx = editingCtx,
        )
        assertFalse(kbEnter.consumed)

        val kbDel = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DEL,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 120L,
            isRemoteDevice = false,
            ctx = editingCtx,
        )
        assertFalse(kbDel.consumed)

        val remoteDel = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DEL,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 140L,
            isRemoteDevice = true,
            ctx = editingCtx,
        )
        assertFalse(remoteDel.consumed)

        val kbUp = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_UP,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 160L,
            isRemoteDevice = false,
            ctx = editingCtx,
        )
        assertFalse(kbUp.consumed)

        // Remote non-alphabetic device arrows & dedicated DPAD_CENTER still work
        val remoteUp = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_UP,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 200L,
            isRemoteDevice = true,
            ctx = editingCtx,
        )
        assertTrue(remoteUp.consumed)
        assertEquals(RemoteAction.ScrollChat(-1), remoteUp.action)

        val dpadCenter = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 300L,
            isRemoteDevice = false,
            ctx = editingCtx,
        )
        assertTrue(dpadCenter.consumed)
        assertEquals(RemoteAction.StartRecording, dpadCenter.action)

        // Device detection helper checks
        assertTrue(RemoteControlEngine.isRemoteDevice(0, "Xiaomi RC"))
        assertTrue(RemoteControlEngine.isRemoteDevice(2, "XMRM-003"))
        assertTrue(RemoteControlEngine.isRemoteDevice(2, "小米蓝牙遥控器"))
        assertFalse(RemoteControlEngine.isRemoteDevice(2, "Logitech K380"))
        assertFalse(RemoteControlEngine.isRemoteDevice(-1, null))
        assertFalse(RemoteControlEngine.isRemoteDevice(0, "Virtual"))
    }

    @Test
    fun wakeFromSleepSwallowsFirstOkAndVoiceAndConsumesMatchingUpThenAllowsRecording() {
        val engine = RemoteControlEngine()
        val ctx = baseCtx()

        // First OK press while justWokeFromSleep = true -> WakeOnlyHint, NOT recording
        val wakeOk = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_000L,
            isRemoteDevice = true,
            ctx = ctx,
            justWokeFromSleep = true,
        )
        assertTrue(wakeOk.consumed)
        assertEquals(RemoteAction.WakeOnlyHint, wakeOk.action)
        assertFalse(wakeOk.focusState.isRecording)

        // Matching ACTION_UP is consumed cleanly
        val wakeOkUp = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_UP,
            repeatCount = 0,
            nowMs = 1_080L,
            isRemoteDevice = true,
            ctx = ctx,
            justWokeFromSleep = true,
        )
        assertTrue(wakeOkUp.consumed)
        assertEquals(RemoteAction.None, wakeOkUp.action)
        assertFalse(wakeOkUp.focusState.isRecording)

        // VOICE press while still in wake guard window -> WakeOnlyHint, NOT recording
        val wakeVoice = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_VOICE_ASSIST,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_200L,
            isRemoteDevice = true,
            ctx = ctx,
            justWokeFromSleep = true,
        )
        assertTrue(wakeVoice.consumed)
        assertEquals(RemoteAction.WakeOnlyHint, wakeVoice.action)
        assertFalse(wakeVoice.focusState.isRecording)

        val wakeVoiceUp = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_VOICE_ASSIST,
            action = RemoteControlEngine.ACTION_UP,
            repeatCount = 0,
            nowMs = 1_240L,
            isRemoteDevice = true,
            ctx = ctx,
            justWokeFromSleep = true,
        )
        assertTrue(wakeVoiceUp.consumed)
        assertEquals(RemoteAction.None, wakeVoiceUp.action)

        // UP repeat while still in wake guard window -> WakeOnlyHint on down, None on repeat (no scroll)
        val wakeUpDown = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_UP,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_300L,
            isRemoteDevice = true,
            ctx = ctx,
            justWokeFromSleep = true,
        )
        assertTrue(wakeUpDown.consumed)
        assertEquals(RemoteAction.WakeOnlyHint, wakeUpDown.action)
        val wakeUpRepeat = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_UP,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 1,
            nowMs = 1_400L,
            isRemoteDevice = true,
            ctx = ctx,
            justWokeFromSleep = true,
        )
        assertTrue(wakeUpRepeat.consumed)
        assertEquals(RemoteAction.None, wakeUpRepeat.action)
        engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_UP,
            action = RemoteControlEngine.ACTION_UP,
            repeatCount = 0,
            nowMs = 1_450L,
            isRemoteDevice = true,
            ctx = ctx,
            justWokeFromSleep = true,
        )

        // After 500ms wake window (justWokeFromSleep = false) -> OK starts recording immediately
        val start = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_000L + RemoteControlEngine.WAKE_GUARD_MS,
            isRemoteDevice = true,
            ctx = ctx,
            justWokeFromSleep = false,
        )
        assertTrue(start.consumed)
        assertEquals(RemoteAction.StartRecording, start.action)
        assertTrue(start.focusState.isRecording)
    }

    @Test
    fun alwaysOnScreenStartsRecordingOnFirstOkPress() {
        val engine = RemoteControlEngine()
        val ctx = baseCtx()

        val firstOk = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 5_000L,
            isRemoteDevice = true,
            ctx = ctx,
            justWokeFromSleep = false,
        )
        assertTrue(firstOk.consumed)
        assertEquals(RemoteAction.StartRecording, firstOk.action)
        assertTrue(firstOk.focusState.isRecording)
    }

    @Test
    fun menuStopsRecordingToStageDraftThenSupportsSendClearAndAppend() {
        val engine = RemoteControlEngine()
        val ctx = baseCtx()

        // Start recording at t=1000ms
        val start = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_MENU,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_000L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertEquals(RemoteAction.StartRecording, start.action)

        // Bounce MENU within 350ms -> consumed & ignored
        val bounce = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_MENU,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_200L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(bounce.consumed)
        assertEquals(RemoteAction.None, bounce.action)
        assertTrue(bounce.focusState.isRecording)

        // MENU after 350ms -> StopAndStageRecording
        val stage = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_MENU,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_450L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(stage.consumed)
        assertEquals(RemoteAction.StopAndStageRecording, stage.action)
        assertFalse(stage.focusState.isRecording)

        // Once draft is staged: OK -> SendStagedDraft
        val stagedCtx = baseCtx(hasStagedRemoteDraft = true)
        assertTrue(engine.syncContext(stagedCtx).stagedDraftActive)
        val sendStaged = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_CENTER,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 2_000L,
            isRemoteDevice = true,
            ctx = stagedCtx,
        )
        assertTrue(sendStaged.consumed)
        assertEquals(RemoteAction.SendStagedDraft, sendStaged.action)

        // BACK -> ClearStagedDraft and consumes matching ACTION_UP
        val clearDown = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 2_200L,
            isRemoteDevice = true,
            ctx = stagedCtx,
        )
        assertTrue(clearDown.consumed)
        assertEquals(RemoteAction.ClearStagedDraft, clearDown.action)
        val clearUp = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_UP,
            repeatCount = 0,
            nowMs = 2_240L,
            isRemoteDevice = true,
            ctx = stagedCtx,
        )
        assertTrue(clearUp.consumed)

        // MENU while draft is staged -> StartRecording (to append more voice)
        val appendStart = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_MENU,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 2_500L,
            isRemoteDevice = true,
            ctx = stagedCtx,
        )
        assertTrue(appendStart.consumed)
        assertEquals(RemoteAction.StartRecording, appendStart.action)
        assertTrue(appendStart.focusState.isRecording)
    }

    @Test
    fun doubleBackStopsRunningTurnWithin1800msAndExpiresAfterWindow() {
        val engine = RemoteControlEngine()
        val runningCtx = baseCtx(isChatRunning = true)

        // First BACK arms stop and consumes ACTION_UP
        val armDown = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_000L,
            isRemoteDevice = true,
            ctx = runningCtx,
        )
        assertTrue(armDown.consumed)
        assertEquals(RemoteAction.ArmStopRunning, armDown.action)
        assertTrue(armDown.focusState.stopArmActive)
        val armUp = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_UP,
            repeatCount = 0,
            nowMs = 1_040L,
            isRemoteDevice = true,
            ctx = runningCtx,
        )
        assertTrue(armUp.consumed)

        // After 1800ms window -> re-arms instead of stopping
        val reArm = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 2_900L,
            isRemoteDevice = true,
            ctx = runningCtx,
        )
        assertTrue(reArm.consumed)
        assertEquals(RemoteAction.ArmStopRunning, reArm.action)
        assertTrue(reArm.focusState.stopArmActive)

        // Second BACK within 1800ms (t=3_500ms) -> StopRunningTurn
        val stopNow = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 3_500L,
            isRemoteDevice = true,
            ctx = runningCtx,
        )
        assertTrue(stopNow.consumed)
        assertEquals(RemoteAction.StopRunningTurn, stopNow.action)
        assertFalse(stopNow.focusState.stopArmActive)

        // When AI is NOT running, BACK is preserved for native navigation
        val idleBack = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_BACK,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 4_000L,
            isRemoteDevice = true,
            ctx = baseCtx(isChatRunning = false),
        )
        assertFalse(idleBack.consumed)
    }

    @Test
    fun sidebarSessionNavigationJumpAndExitWorkCleanly() {
        val engine = RemoteControlEngine()
        val ctx = baseCtx(sidebarSessionCount = 4, sidebarCurrentSessionIndex = 1)

        // LEFT without choice card enters sidebar focus at current session index (1)
        val enter = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_DPAD_LEFT,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 1_000L,
            isRemoteDevice = true,
            ctx = ctx,
        )
        assertTrue(enter.consumed)
        assertEquals(RemoteAction.EnterSidebarFocus, enter.action)
        assertTrue(enter.focusState.sidebarFocusActive)
        assertEquals(1, enter.focusState.sidebarFocusIndex)

        // DOWN moves 1 -> 2, repeat DOWN moves 2 -> 3, another DOWN clamps at 3
        val down1 = engine.handleKeyEvent(RemoteControlEngine.KEYCODE_DPAD_DOWN, RemoteControlEngine.ACTION_DOWN, 0, 1_100L, true, ctx)
        assertEquals(RemoteAction.MoveSidebarCursor(1, 2), down1.action)
        val downRepeat = engine.handleKeyEvent(RemoteControlEngine.KEYCODE_DPAD_DOWN, RemoteControlEngine.ACTION_DOWN, 1, 1_250L, true, ctx)
        assertEquals(RemoteAction.MoveSidebarCursor(1, 3), downRepeat.action)
        val downClamp = engine.handleKeyEvent(RemoteControlEngine.KEYCODE_DPAD_DOWN, RemoteControlEngine.ACTION_DOWN, 0, 1_350L, true, ctx)
        assertEquals(RemoteAction.MoveSidebarCursor(1, 3), downClamp.action)

        // UP moves 3 -> 2
        val up1 = engine.handleKeyEvent(RemoteControlEngine.KEYCODE_DPAD_UP, RemoteControlEngine.ACTION_DOWN, 0, 1_450L, true, ctx)
        assertEquals(RemoteAction.MoveSidebarCursor(-1, 2), up1.action)

        // OK confirms session index 2 and exits sidebar focus
        val confirm = engine.handleKeyEvent(RemoteControlEngine.KEYCODE_DPAD_CENTER, RemoteControlEngine.ACTION_DOWN, 0, 1_550L, true, ctx)
        assertEquals(RemoteAction.ConfirmSidebarSession(2), confirm.action)
        assertFalse(confirm.focusState.sidebarFocusActive)

        // Re-enter sidebar and press MENU -> JumpToNextActionableSession (zero latency, exits sidebar)
        engine.handleKeyEvent(RemoteControlEngine.KEYCODE_DPAD_LEFT, RemoteControlEngine.ACTION_DOWN, 0, 1_700L, true, ctx)
        val jump = engine.handleKeyEvent(RemoteControlEngine.KEYCODE_MENU, RemoteControlEngine.ACTION_DOWN, 0, 1_760L, true, ctx)
        assertTrue(jump.consumed)
        assertEquals(RemoteAction.JumpToNextActionableSession, jump.action)
        assertFalse(jump.focusState.sidebarFocusActive)
        assertFalse(jump.focusState.isRecording)

        // Re-enter sidebar and press RIGHT -> ExitSidebarFocus
        engine.handleKeyEvent(RemoteControlEngine.KEYCODE_DPAD_LEFT, RemoteControlEngine.ACTION_DOWN, 0, 2_000L, true, ctx)
        val exitRight = engine.handleKeyEvent(RemoteControlEngine.KEYCODE_DPAD_RIGHT, RemoteControlEngine.ACTION_DOWN, 0, 2_100L, true, ctx)
        assertTrue(exitRight.consumed)
        assertEquals(RemoteAction.ExitSidebarFocus, exitRight.action)
        assertFalse(exitRight.focusState.sidebarFocusActive)

        // Re-enter sidebar and press BACK -> ExitSidebarFocus (consumes ACTION_UP)
        engine.handleKeyEvent(RemoteControlEngine.KEYCODE_DPAD_LEFT, RemoteControlEngine.ACTION_DOWN, 0, 2_200L, true, ctx)
        val exitBack = engine.handleKeyEvent(RemoteControlEngine.KEYCODE_BACK, RemoteControlEngine.ACTION_DOWN, 0, 2_300L, true, ctx)
        assertEquals(RemoteAction.ExitSidebarFocus, exitBack.action)
        val exitBackUp = engine.handleKeyEvent(RemoteControlEngine.KEYCODE_BACK, RemoteControlEngine.ACTION_UP, 0, 2_340L, true, ctx)
        assertTrue(exitBackUp.consumed)

        // CHANNEL_UP/DOWN & PAGE_UP/DOWN always trigger JumpToNextActionableSession
        assertEquals(
            RemoteAction.JumpToNextActionableSession,
            engine.handleKeyEvent(RemoteControlEngine.KEYCODE_CHANNEL_UP, RemoteControlEngine.ACTION_DOWN, 0, 2_500L, true, ctx).action,
        )
        assertEquals(
            RemoteAction.JumpToNextActionableSession,
            engine.handleKeyEvent(RemoteControlEngine.KEYCODE_PAGE_DOWN, RemoteControlEngine.ACTION_DOWN, 0, 2_600L, true, ctx).action,
        )
    }

    @Test
    fun leftEntersSidebarAfterDismissingChoiceCardAndChannelKeysRespectWakeGuard() {
        val engine = RemoteControlEngine()
        val ctx = baseCtx(
            choiceCardKey = singleCardKey,
            choiceDoc = singleChoiceDoc,
            sidebarSessionCount = 3,
            sidebarCurrentSessionIndex = 0,
        )

        // Wake guard swallows CHANNEL_UP
        val wakeCh = engine.handleKeyEvent(
            keyCode = RemoteControlEngine.KEYCODE_CHANNEL_UP,
            action = RemoteControlEngine.ACTION_DOWN,
            repeatCount = 0,
            nowMs = 100L,
            isRemoteDevice = true,
            ctx = ctx,
            justWokeFromSleep = true,
        )
        assertEquals(RemoteAction.WakeOnlyHint, wakeCh.action)

        // Normal RIGHT activates choice focus; BACK dismisses it
        engine.handleKeyEvent(RemoteControlEngine.KEYCODE_DPAD_RIGHT, RemoteControlEngine.ACTION_DOWN, 0, 700L, true, ctx)
        engine.handleKeyEvent(RemoteControlEngine.KEYCODE_BACK, RemoteControlEngine.ACTION_DOWN, 0, 800L, true, ctx)

        // Now LEFT enters sidebar session switcher instead of forcing choice card back
        val leftToSidebar = engine.handleKeyEvent(RemoteControlEngine.KEYCODE_DPAD_LEFT, RemoteControlEngine.ACTION_DOWN, 0, 900L, true, ctx)
        assertEquals(RemoteAction.EnterSidebarFocus, leftToSidebar.action)
        assertTrue(leftToSidebar.focusState.sidebarFocusActive)
    }

    @Test
    fun findNextActionableSessionPrioritizesPendingThenUnreadAndRotatesCyclically() {
        val s1 = SessionRow("s1", "当前会话", updatedAt = 500L, running = false, cwd = null, preset = null)
        val s2 = SessionRow("s2", "未读回复", updatedAt = 400L, running = false, cwd = null, preset = null)
        val s3 = SessionRow("s3", "带选卡会话", updatedAt = 300L, running = false, cwd = null, preset = null)
        val s4 = SessionRow("s4", "待审批会话", updatedAt = 200L, running = false, cwd = null, preset = null)
        val s5 = SessionRow("s5", "已归档审批", updatedAt = 100L, running = false, cwd = null, preset = null)
        val sessions = listOf(s1, s2, s3, s4, s5)
        val approval = HostRequest.Approval("e1", "s4", "shell", "需要执行命令")
        val choiceReply = "请拍板：\n[1] 方案A\n[2] 方案B"

        // From s1: Priority 1 skips unread s2 and picks s3 (choice card) first
        val first = CommandCenterModel.findNextActionableSession(
            sessions = sessions,
            archivedIds = setOf("s5"),
            requests = listOf(approval),
            latestReplies = mapOf("s3" to choiceReply),
            currentSessionId = "s1",
            seenSeeded = true,
            seenSessionAt = mapOf("s1" to 500L, "s2" to 100L, "s3" to 300L, "s4" to 200L),
        )
        assertEquals("s3", first?.row?.id)
        assertEquals(CommandCenterModel.ActionableReason.PENDING_ACTION, first?.reason)

        // From s3: rotates to s4 (approval)
        val second = CommandCenterModel.findNextActionableSession(
            sessions = sessions,
            archivedIds = setOf("s5"),
            requests = listOf(approval),
            latestReplies = mapOf("s3" to choiceReply),
            currentSessionId = "s3",
            seenSeeded = true,
            seenSessionAt = mapOf("s1" to 500L, "s2" to 100L, "s3" to 300L, "s4" to 200L),
        )
        assertEquals("s4", second?.row?.id)
        assertEquals(CommandCenterModel.ActionableReason.PENDING_ACTION, second?.reason)

        // With no pending requests/choices: falls back to Priority 2 unread (s2)
        val unreadOnly = CommandCenterModel.findNextActionableSession(
            sessions = sessions,
            archivedIds = setOf("s5"),
            requests = emptyList(),
            latestReplies = emptyMap(),
            currentSessionId = "s1",
            seenSeeded = true,
            seenSessionAt = mapOf("s1" to 500L, "s2" to 100L, "s3" to 300L, "s4" to 200L),
        )
        assertEquals("s2", unreadOnly?.row?.id)
        assertEquals(CommandCenterModel.ActionableReason.UNREAD_REPLY, unreadOnly?.reason)

        // When everything is read and idle: returns null
        val none = CommandCenterModel.findNextActionableSession(
            sessions = sessions,
            archivedIds = setOf("s5"),
            requests = emptyList(),
            latestReplies = emptyMap(),
            currentSessionId = "s1",
            seenSeeded = true,
            seenSessionAt = mapOf("s1" to 500L, "s2" to 400L, "s3" to 300L, "s4" to 200L),
        )
        assertEquals(null, none)

        // orderedSidebarSessions keeps pinned first and excludes archived
        val wsState = WorkspaceState(
            items = listOf(Workspace("w1", "工作区一", "/tmp/w1", listOf("s3", "s1"))),
            archived = setOf("s5"),
            pinned = listOf("s4"),
            loaded = true,
        )
        val allOrder = CommandCenterModel.orderedSidebarSessions(sessions, wsState, "all").map { it.id }
        assertEquals(listOf("s4", "s1", "s2", "s3"), allOrder)
        val wsOrder = CommandCenterModel.orderedSidebarSessions(sessions, wsState, "workspace").map { it.id }
        assertEquals(listOf("s4", "s1", "s3", "s2"), wsOrder)
    }

    @Test
    fun onlyRealRemotesCountAsConnected() {
        fun check(name: String, keyboardType: Int, dpad: Boolean, external: Boolean = true, virtual: Boolean = false) =
            RemoteControlEngine.isConnectedRemote(virtual, external, keyboardType, name, dpad)

        assertTrue(check("Xiaomi Bluetooth Remote", 1, dpad = true))
        assertTrue(check("小米遥控器", 2, dpad = false))
        assertTrue(check("RC003", 1, dpad = true))
        assertFalse("earbuds only send media keys", check("Xiaomi Buds 4", 1, dpad = false))
        assertFalse("mouse", check("BT Mouse", 0, dpad = false))
        assertFalse("keyboard", check("Xiaomi Keyboard", 2, dpad = true))
        assertFalse("full keyboard", check("K380", 2, dpad = true))
        assertFalse("built-in keys", check("gpio-keys", 1, dpad = true, external = false))
        assertFalse("virtual", check("Virtual", 2, dpad = true, virtual = true))
    }
}
