package com.bslab.dshmuscle.data

/**
 * Pure Kotlin state machine and key router for Bluetooth HID remotes (tuned for Xiaomi rc003 BLE
 * remote quirks such as micro-switch bounce and long-press auto-repeat).
 *
 * Keeps zero Android framework / Compose dependencies so all edge cases are covered by JUnit tests.
 */
enum class RemoteKey {
    VOICE,
    OK,
    MENU,
    BACK,
    UP,
    DOWN,
    LEFT,
    RIGHT,
    CHANNEL_UP,
    CHANNEL_DOWN,
}

enum class ApprovalFocusOption {
    DENY,
    ALLOW,
}

data class RemoteContext(
    val canControl: Boolean,
    val isTextInputEditing: Boolean,
    val hasPendingApproval: Boolean,
    val pendingApprovalId: String? = null,
    val choiceCardKey: ChoiceCardKey? = null,
    val choiceDoc: NumberedChoiceDocument? = null,
    val currentSelections: Map<String, List<String>> = emptyMap(),
    val inDrivingMode: Boolean = false,
    val isChatRunning: Boolean = false,
    val hasStagedRemoteDraft: Boolean = false,
    val sidebarSessionCount: Int = 0,
    val sidebarCurrentSessionIndex: Int = 0,
)

data class RemoteFocusState(
    val isRecording: Boolean = false,
    val approvalFocusActive: Boolean = false,
    val approvalApprovalId: String? = null,
    val approvalOption: ApprovalFocusOption = ApprovalFocusOption.ALLOW,
    val choiceFocusActive: Boolean = false,
    val focusedChoiceCardKey: ChoiceCardKey? = null,
    val focusedGroupIndex: Int = 0,
    val focusedOptionIndex: Int = 0,
    val focusedGroupId: String? = null,
    val focusedOptionMarker: String? = null,
    val focusedOptionLabel: String? = null,
    val totalGroups: Int = 0,
    val isMultiGroup: Boolean = false,
    val sidebarFocusActive: Boolean = false,
    val sidebarFocusIndex: Int = 0,
    val stagedDraftActive: Boolean = false,
    val stopArmActive: Boolean = false,
)

sealed interface RemoteAction {
    data object None : RemoteAction
    data object WakeOnlyHint : RemoteAction
    data object StartRecording : RemoteAction
    data object StopAndSendRecording : RemoteAction
    data object StopAndStageRecording : RemoteAction
    data object CancelRecording : RemoteAction
    data object SendStagedDraft : RemoteAction
    data object ClearStagedDraft : RemoteAction
    data object ArmStopRunning : RemoteAction
    data object StopRunningTurn : RemoteAction
    data class ScrollChat(val direction: Int) : RemoteAction // -1 = up, +1 = down
    data class UpdateApprovalFocus(val option: ApprovalFocusOption) : RemoteAction
    data object DismissApprovalFocus : RemoteAction
    data class SubmitApproval(val allow: Boolean) : RemoteAction
    data class SelectChoiceOption(
        val cardKey: ChoiceCardKey,
        val groupIndex: Int,
        val groupId: String,
        val marker: String,
        val label: String,
        val totalGroups: Int,
    ) : RemoteAction
    data class JumpToUnselectedGroup(
        val cardKey: ChoiceCardKey,
        val groupIndex: Int,
        val groupId: String,
        val marker: String,
        val label: String,
        val totalGroups: Int,
        val hint: String,
    ) : RemoteAction
    data class SubmitChoiceCard(
        val cardKey: ChoiceCardKey,
        val payloadText: String,
        val singleOptionSendText: String?,
        val label: String,
    ) : RemoteAction
    data object ExitChoiceFocus : RemoteAction
    data object EnterSidebarFocus : RemoteAction
    data class MoveSidebarCursor(val delta: Int, val newIndex: Int) : RemoteAction
    data class ConfirmSidebarSession(val index: Int) : RemoteAction
    data object ExitSidebarFocus : RemoteAction
    data object JumpToNextActionableSession : RemoteAction
}

data class RemoteKeyResult(
    val consumed: Boolean,
    val action: RemoteAction = RemoteAction.None,
    val focusState: RemoteFocusState,
)

class RemoteControlEngine {
    private var isRecording: Boolean = false
    private var lastRecordStartMs: Long = Long.MIN_VALUE
    private var lastRecordStopMs: Long = Long.MIN_VALUE
    private var lastStopArmMs: Long = Long.MIN_VALUE

    private var lastPendingApprovalKey: String? = null
    private var dismissedApprovalKey: String? = null
    private var approvalOption: ApprovalFocusOption = ApprovalFocusOption.ALLOW

    private var choiceFocusActive: Boolean = false
    private var focusedChoiceCardKey: ChoiceCardKey? = null
    private var dismissedChoiceCardKey: ChoiceCardKey? = null
    private var focusedGroupIndex: Int = 0
    private var focusedOptionIndex: Int = 0
    private val engineSelections = LinkedHashMap<String, List<String>>()

    private var sidebarFocusActive: Boolean = false
    private var focusedSidebarIndex: Int = 0

    private val consumedDownKeyCodes = mutableSetOf<Int>()

    fun syncContext(ctx: RemoteContext): RemoteFocusState {
        reconcileContext(ctx)
        return snapshotFocus(ctx)
    }

    fun markRecordingStarted(nowMs: Long) {
        isRecording = true
        lastRecordStartMs = nowMs
        lastStopArmMs = Long.MIN_VALUE
    }

    fun markRecordingStopped(nowMs: Long) {
        isRecording = false
        lastRecordStopMs = nowMs
    }

    fun resetRecordingState() {
        isRecording = false
        lastRecordStartMs = Long.MIN_VALUE
    }

    fun clearChoiceFocus() {
        choiceFocusActive = false
        focusedGroupIndex = 0
        focusedOptionIndex = 0
        engineSelections.clear()
    }

    fun clearSidebarFocus() {
        sidebarFocusActive = false
        focusedSidebarIndex = 0
    }

    fun clearStopArm() {
        lastStopArmMs = Long.MIN_VALUE
    }

    fun handleKeyEvent(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        nowMs: Long,
        isRemoteDevice: Boolean,
        ctx: RemoteContext,
        justWokeFromSleep: Boolean = false,
    ): RemoteKeyResult {
        val remoteKey = classifyKeyCode(keyCode) ?: return RemoteKeyResult(
            consumed = false,
            action = RemoteAction.None,
            focusState = snapshotFocus(ctx, nowMs),
        )

        reconcileContext(ctx)

        if (action == ACTION_UP) {
            val wasConsumed = consumedDownKeyCodes.remove(keyCode)
            val consumeDuringRec = isRecording && remoteKey in RECORDING_PRIORITY_KEYS
            return RemoteKeyResult(
                consumed = wasConsumed || consumeDuringRec,
                action = RemoteAction.None,
                focusState = snapshotFocus(ctx, nowMs),
            )
        }

        if (action != ACTION_DOWN) {
            return RemoteKeyResult(
                consumed = false,
                action = RemoteAction.None,
                focusState = snapshotFocus(ctx, nowMs),
            )
        }

        val approvalActive = isApprovalFocusActive(ctx)
        val hasChoices = !approvalActive && ctx.choiceCardKey != null && ctx.choiceDoc?.hasChoices == true
        val choiceDismissed = hasChoices && ctx.choiceCardKey == dismissedChoiceCardKey
        val activeChoiceFocus = hasChoices && choiceFocusActive
        val activeSidebarFocus = sidebarFocusActive && !approvalActive && !ctx.inDrivingMode
        val isMultiGroupChoice = activeChoiceFocus && ctx.choiceDoc.groups.size > 1
        val stagedDraftActive = ctx.hasStagedRemoteDraft &&
            !isRecording &&
            !approvalActive &&
            !activeChoiceFocus &&
            !activeSidebarFocus &&
            !ctx.inDrivingMode

        // 1) Repeats (key held down): never double-toggle recording/choice/approval/back/stop.
        // Only UP/DOWN in scroll mode or sidebar navigation repeat smoothly.
        if (repeatCount > 0) {
            val wasConsumed = keyCode in consumedDownKeyCodes
            if (isRecording && remoteKey in RECORDING_PRIORITY_KEYS) {
                return result(true, RemoteAction.None, ctx, nowMs)
            }
            if (!wasConsumed) {
                return result(false, RemoteAction.None, ctx, nowMs)
            }
            if ((remoteKey == RemoteKey.UP || remoteKey == RemoteKey.DOWN) &&
                ctx.canControl && !isRecording && !isMultiGroupChoice && !justWokeFromSleep
            ) {
                val delta = if (remoteKey == RemoteKey.UP) -1 else 1
                if (activeSidebarFocus) {
                    val count = ctx.sidebarSessionCount
                    if (count > 0) {
                        focusedSidebarIndex = (focusedSidebarIndex + delta).coerceIn(0, count - 1)
                    }
                    return result(
                        consumed = true,
                        action = RemoteAction.MoveSidebarCursor(delta = delta, newIndex = focusedSidebarIndex),
                        ctx = ctx,
                        nowMs = nowMs,
                    )
                }
                return result(
                    consumed = true,
                    action = RemoteAction.ScrollChat(delta),
                    ctx = ctx,
                    nowMs = nowMs,
                )
            }
            return result(true, RemoteAction.None, ctx, nowMs)
        }

        // 2) Active recording ALWAYS owns OK / VOICE / MENU / BACK unconditionally.
        if (isRecording && remoteKey in RECORDING_PRIORITY_KEYS) {
            consumedDownKeyCodes.add(keyCode)
            return when (remoteKey) {
                RemoteKey.BACK -> {
                    isRecording = false
                    lastRecordStopMs = nowMs
                    result(true, RemoteAction.CancelRecording, ctx, nowMs)
                }
                RemoteKey.MENU -> {
                    if (isWithinWindow(nowMs, lastRecordStartMs, STOP_DEBOUNCE_MS)) {
                        result(true, RemoteAction.None, ctx, nowMs)
                    } else {
                        isRecording = false
                        lastRecordStopMs = nowMs
                        result(true, RemoteAction.StopAndStageRecording, ctx, nowMs)
                    }
                }
                else -> {
                    if (isWithinWindow(nowMs, lastRecordStartMs, STOP_DEBOUNCE_MS)) {
                        result(true, RemoteAction.None, ctx, nowMs)
                    } else {
                        isRecording = false
                        lastRecordStopMs = nowMs
                        result(true, RemoteAction.StopAndSendRecording, ctx, nowMs)
                    }
                }
            }
        }
        if (isRecording && (remoteKey == RemoteKey.CHANNEL_UP || remoteKey == RemoteKey.CHANNEL_DOWN)) {
            consumedDownKeyCodes.add(keyCode)
            return result(true, RemoteAction.None, ctx, nowMs)
        }

        // Outside controllable surfaces (Login/Hosts/Settings/Overlays) we stay out of the way.
        if (!ctx.canControl) {
            return result(false, RemoteAction.None, ctx, nowMs)
        }

        // 3) Soft-keyboard / alphabetic keyboard conflict protection.
        if (ctx.isTextInputEditing) {
            val alwaysRemote = remoteKey == RemoteKey.VOICE ||
                remoteKey == RemoteKey.MENU ||
                keyCode == KEYCODE_DPAD_CENTER
            if (!alwaysRemote) {
                if (keyCode == KEYCODE_DEL && !activeChoiceFocus && !approvalActive && !activeSidebarFocus) {
                    return result(false, RemoteAction.None, ctx, nowMs)
                }
                if (keyCode == KEYCODE_BACK && !activeChoiceFocus && !approvalActive && !activeSidebarFocus) {
                    return result(false, RemoteAction.None, ctx, nowMs)
                }
                if (!isRemoteDevice) {
                    return result(false, RemoteAction.None, ctx, nowMs)
                }
            }
        }

        // 3.5) Wake-from-sleep guard: swallow the first remote key press that woke the screen
        // so the user sees DSH Go come alive before accidentally starting a blind recording.
        if (justWokeFromSleep && !isRecording && remoteKey in WAKE_GUARD_KEYS) {
            consumedDownKeyCodes.add(keyCode)
            return result(true, RemoteAction.WakeOnlyHint, ctx, nowMs)
        }

        // 4) Dispatch by key.
        return when (remoteKey) {
            RemoteKey.CHANNEL_UP, RemoteKey.CHANNEL_DOWN -> {
                consumedDownKeyCodes.add(keyCode)
                lastStopArmMs = Long.MIN_VALUE
                sidebarFocusActive = false
                choiceFocusActive = false
                result(true, RemoteAction.JumpToNextActionableSession, ctx, nowMs)
            }

            RemoteKey.VOICE -> {
                consumedDownKeyCodes.add(keyCode)
                lastStopArmMs = Long.MIN_VALUE
                if (isWithinWindow(nowMs, lastRecordStopMs, RESTART_COOLDOWN_MS)) {
                    result(true, RemoteAction.None, ctx, nowMs)
                } else {
                    sidebarFocusActive = false
                    choiceFocusActive = false
                    isRecording = true
                    lastRecordStartMs = nowMs
                    result(true, RemoteAction.StartRecording, ctx, nowMs)
                }
            }

            RemoteKey.MENU -> {
                consumedDownKeyCodes.add(keyCode)
                lastStopArmMs = Long.MIN_VALUE
                if (activeSidebarFocus) {
                    sidebarFocusActive = false
                    result(true, RemoteAction.JumpToNextActionableSession, ctx, nowMs)
                } else if (isWithinWindow(nowMs, lastRecordStopMs, RESTART_COOLDOWN_MS)) {
                    result(true, RemoteAction.None, ctx, nowMs)
                } else {
                    // Unconditionally enter recording (clearing choice focus so HUD is unambiguous).
                    choiceFocusActive = false
                    isRecording = true
                    lastRecordStartMs = nowMs
                    result(true, RemoteAction.StartRecording, ctx, nowMs)
                }
            }

            RemoteKey.BACK -> {
                when {
                    activeSidebarFocus -> {
                        consumedDownKeyCodes.add(keyCode)
                        sidebarFocusActive = false
                        lastStopArmMs = Long.MIN_VALUE
                        result(true, RemoteAction.ExitSidebarFocus, ctx, nowMs)
                    }
                    activeChoiceFocus -> {
                        consumedDownKeyCodes.add(keyCode)
                        choiceFocusActive = false
                        dismissedChoiceCardKey = ctx.choiceCardKey
                        lastStopArmMs = Long.MIN_VALUE
                        result(true, RemoteAction.ExitChoiceFocus, ctx, nowMs)
                    }
                    approvalActive -> {
                        consumedDownKeyCodes.add(keyCode)
                        dismissedApprovalKey = approvalKey(ctx)
                        lastStopArmMs = Long.MIN_VALUE
                        result(true, RemoteAction.DismissApprovalFocus, ctx, nowMs)
                    }
                    stagedDraftActive -> {
                        consumedDownKeyCodes.add(keyCode)
                        lastStopArmMs = Long.MIN_VALUE
                        result(true, RemoteAction.ClearStagedDraft, ctx, nowMs)
                    }
                    ctx.isChatRunning && !ctx.isTextInputEditing -> {
                        consumedDownKeyCodes.add(keyCode)
                        if (isWithinWindow(nowMs, lastStopArmMs, STOP_ARM_WINDOW_MS)) {
                            lastStopArmMs = Long.MIN_VALUE
                            result(true, RemoteAction.StopRunningTurn, ctx, nowMs)
                        } else {
                            lastStopArmMs = nowMs
                            result(true, RemoteAction.ArmStopRunning, ctx, nowMs)
                        }
                    }
                    else -> {
                        // Preserve native Android Back / dismiss overlay behavior.
                        result(false, RemoteAction.None, ctx, nowMs)
                    }
                }
            }

            RemoteKey.LEFT, RemoteKey.RIGHT -> {
                lastStopArmMs = Long.MIN_VALUE
                val delta = if (remoteKey == RemoteKey.LEFT) -1 else 1
                when {
                    activeSidebarFocus -> {
                        if (remoteKey == RemoteKey.RIGHT) {
                            consumedDownKeyCodes.add(keyCode)
                            sidebarFocusActive = false
                            result(true, RemoteAction.ExitSidebarFocus, ctx, nowMs)
                        } else {
                            consumedDownKeyCodes.add(keyCode)
                            result(true, RemoteAction.None, ctx, nowMs)
                        }
                    }
                    approvalActive -> {
                        consumedDownKeyCodes.add(keyCode)
                        approvalOption = if (approvalOption == ApprovalFocusOption.ALLOW) {
                            ApprovalFocusOption.DENY
                        } else {
                            ApprovalFocusOption.ALLOW
                        }
                        result(true, RemoteAction.UpdateApprovalFocus(approvalOption), ctx, nowMs)
                    }
                    remoteKey == RemoteKey.LEFT && !ctx.inDrivingMode && (!hasChoices || choiceDismissed) -> {
                        consumedDownKeyCodes.add(keyCode)
                        choiceFocusActive = false
                        sidebarFocusActive = true
                        val maxIdx = (ctx.sidebarSessionCount - 1).coerceAtLeast(0)
                        focusedSidebarIndex = ctx.sidebarCurrentSessionIndex.coerceIn(0, maxIdx)
                        result(true, RemoteAction.EnterSidebarFocus, ctx, nowMs)
                    }
                    hasChoices -> {
                        consumedDownKeyCodes.add(keyCode)
                        dismissedChoiceCardKey = null
                        val cardKey = ctx.choiceCardKey
                        val doc = ctx.choiceDoc
                        val groups = doc.groups
                        if (!choiceFocusActive) {
                            choiceFocusActive = true
                            focusedGroupIndex = 0
                            focusedOptionIndex = initialOptionIndex(groups[0], mergedSelections(ctx))
                        } else {
                            val group = groups[focusedGroupIndex.coerceIn(0, groups.lastIndex)]
                            val count = group.options.size
                            if (count > 0) {
                                focusedOptionIndex = (focusedOptionIndex + delta + count) % count
                            }
                        }
                        val groupIdx = focusedGroupIndex.coerceIn(0, groups.lastIndex)
                        val group = groups[groupIdx]
                        val opt = group.options.getOrNull(focusedOptionIndex.coerceIn(0, (group.options.size - 1).coerceAtLeast(0)))
                        if (opt != null) {
                            engineSelections[group.id] = listOf(opt.marker)
                            result(
                                consumed = true,
                                action = RemoteAction.SelectChoiceOption(
                                    cardKey = cardKey,
                                    groupIndex = groupIdx,
                                    groupId = group.id,
                                    marker = opt.marker,
                                    label = opt.label,
                                    totalGroups = groups.size,
                                ),
                                ctx = ctx,
                                nowMs = nowMs,
                            )
                        } else {
                            result(true, RemoteAction.None, ctx, nowMs)
                        }
                    }
                    else -> result(false, RemoteAction.None, ctx, nowMs)
                }
            }

            RemoteKey.UP, RemoteKey.DOWN -> {
                lastStopArmMs = Long.MIN_VALUE
                val dir = if (remoteKey == RemoteKey.UP) -1 else 1
                if (activeSidebarFocus) {
                    consumedDownKeyCodes.add(keyCode)
                    val count = ctx.sidebarSessionCount
                    if (count > 0) {
                        focusedSidebarIndex = (focusedSidebarIndex + dir).coerceIn(0, count - 1)
                    }
                    result(
                        consumed = true,
                        action = RemoteAction.MoveSidebarCursor(delta = dir, newIndex = focusedSidebarIndex),
                        ctx = ctx,
                        nowMs = nowMs,
                    )
                } else if (isMultiGroupChoice) {
                    consumedDownKeyCodes.add(keyCode)
                    val cardKey = ctx.choiceCardKey
                    val doc = ctx.choiceDoc
                    val groups = doc.groups
                    val nextGroupIdx = (focusedGroupIndex + dir).coerceIn(0, groups.lastIndex)
                    focusedGroupIndex = nextGroupIdx
                    val targetGroup = groups[nextGroupIdx]
                    val merged = mergedSelections(ctx)
                    val targetOptIdx = initialOptionIndex(targetGroup, merged)
                    focusedOptionIndex = targetOptIdx
                    val targetOpt = targetGroup.options.getOrNull(targetOptIdx)
                    if (targetOpt != null) {
                        val hadSelection = merged[targetGroup.id].orEmpty().isNotEmpty()
                        if (!hadSelection) {
                            engineSelections[targetGroup.id] = listOf(targetOpt.marker)
                        }
                        result(
                            consumed = true,
                            action = RemoteAction.SelectChoiceOption(
                                cardKey = cardKey,
                                groupIndex = nextGroupIdx,
                                groupId = targetGroup.id,
                                marker = targetOpt.marker,
                                label = targetOpt.label,
                                totalGroups = groups.size,
                            ),
                            ctx = ctx,
                            nowMs = nowMs,
                        )
                    } else {
                        result(true, RemoteAction.None, ctx, nowMs)
                    }
                } else {
                    consumedDownKeyCodes.add(keyCode)
                    result(true, RemoteAction.ScrollChat(dir), ctx, nowMs)
                }
            }

            RemoteKey.OK -> {
                consumedDownKeyCodes.add(keyCode)
                lastStopArmMs = Long.MIN_VALUE
                when {
                    activeSidebarFocus -> {
                        sidebarFocusActive = false
                        val idx = focusedSidebarIndex.coerceIn(0, (ctx.sidebarSessionCount - 1).coerceAtLeast(0))
                        result(true, RemoteAction.ConfirmSidebarSession(idx), ctx, nowMs)
                    }
                    approvalActive -> {
                        val allow = approvalOption == ApprovalFocusOption.ALLOW
                        dismissedApprovalKey = approvalKey(ctx)
                        result(true, RemoteAction.SubmitApproval(allow = allow), ctx, nowMs)
                    }
                    activeChoiceFocus -> {
                        val cardKey = ctx.choiceCardKey
                        val doc = ctx.choiceDoc
                        val groups = doc.groups
                        val merged = mergedSelections(ctx)
                        if (doc.isSingleQuickGroup) {
                            val group = groups[0]
                            val optIdx = focusedOptionIndex.coerceIn(0, (group.options.size - 1).coerceAtLeast(0))
                            val opt = group.options.getOrNull(optIdx)
                            if (opt != null) {
                                val payload = formatChoicePayload(groups, mapOf(group.id to listOf(opt.marker)))
                                choiceFocusActive = false
                                result(
                                    consumed = true,
                                    action = RemoteAction.SubmitChoiceCard(
                                        cardKey = cardKey,
                                        payloadText = payload.ifBlank { opt.sendText },
                                        singleOptionSendText = opt.sendText,
                                        label = opt.label,
                                    ),
                                    ctx = ctx,
                                    nowMs = nowMs,
                                )
                            } else {
                                result(true, RemoteAction.None, ctx, nowMs)
                            }
                        } else {
                            // Multi-group choice card: ensure all groups have a selection.
                            val firstUnselected = groups.indexOfFirst { g -> merged[g.id].orEmpty().isEmpty() }
                            if (firstUnselected >= 0) {
                                val targetGroup = groups[firstUnselected]
                                val optIdx = recommendedOrFirstIndex(targetGroup)
                                val opt = targetGroup.options.getOrNull(optIdx)
                                focusedGroupIndex = firstUnselected
                                focusedOptionIndex = optIdx
                                if (opt != null) {
                                    engineSelections[targetGroup.id] = listOf(opt.marker)
                                    result(
                                        consumed = true,
                                        action = RemoteAction.JumpToUnselectedGroup(
                                            cardKey = cardKey,
                                            groupIndex = firstUnselected,
                                            groupId = targetGroup.id,
                                            marker = opt.marker,
                                            label = opt.label,
                                            totalGroups = groups.size,
                                            hint = "已跳至下一题，确认无误再按确定键提交",
                                        ),
                                        ctx = ctx,
                                        nowMs = nowMs,
                                    )
                                } else {
                                    result(true, RemoteAction.None, ctx, nowMs)
                                }
                            } else {
                                val payload = formatChoicePayload(groups, merged)
                                choiceFocusActive = false
                                result(
                                    consumed = true,
                                    action = RemoteAction.SubmitChoiceCard(
                                        cardKey = cardKey,
                                        payloadText = payload,
                                        singleOptionSendText = null,
                                        label = "已选方案",
                                    ),
                                    ctx = ctx,
                                    nowMs = nowMs,
                                )
                            }
                        }
                    }
                    stagedDraftActive -> {
                        result(true, RemoteAction.SendStagedDraft, ctx, nowMs)
                    }
                    else -> {
                        if (isWithinWindow(nowMs, lastRecordStopMs, RESTART_COOLDOWN_MS)) {
                            result(true, RemoteAction.None, ctx, nowMs)
                        } else {
                            isRecording = true
                            lastRecordStartMs = nowMs
                            result(true, RemoteAction.StartRecording, ctx, nowMs)
                        }
                    }
                }
            }
        }
    }

    private fun reconcileContext(ctx: RemoteContext) {
        val appKey = approvalKey(ctx)
        if (!ctx.hasPendingApproval) {
            lastPendingApprovalKey = null
            dismissedApprovalKey = null
            approvalOption = ApprovalFocusOption.ALLOW
        } else if (appKey != lastPendingApprovalKey) {
            lastPendingApprovalKey = appKey
            approvalOption = ApprovalFocusOption.ALLOW
            if (appKey != dismissedApprovalKey) {
                dismissedApprovalKey = null
            }
        }

        if (ctx.choiceCardKey != focusedChoiceCardKey) {
            choiceFocusActive = false
            focusedChoiceCardKey = ctx.choiceCardKey
            dismissedChoiceCardKey = null
            focusedGroupIndex = 0
            focusedOptionIndex = 0
            engineSelections.clear()
        }

        if (choiceFocusActive && (ctx.choiceDoc == null || !ctx.choiceDoc.hasChoices || isApprovalFocusActive(ctx))) {
            choiceFocusActive = false
        }

        if (!ctx.isChatRunning) {
            lastStopArmMs = Long.MIN_VALUE
        }

        if (sidebarFocusActive) {
            if (!ctx.canControl || ctx.inDrivingMode || isApprovalFocusActive(ctx)) {
                sidebarFocusActive = false
            } else {
                val maxIdx = (ctx.sidebarSessionCount - 1).coerceAtLeast(0)
                focusedSidebarIndex = focusedSidebarIndex.coerceIn(0, maxIdx)
            }
        }
    }

    private fun isApprovalFocusActive(ctx: RemoteContext): Boolean {
        if (!ctx.hasPendingApproval || !ctx.canControl) return false
        return approvalKey(ctx) != dismissedApprovalKey
    }

    private fun approvalKey(ctx: RemoteContext): String? =
        if (ctx.hasPendingApproval) ctx.pendingApprovalId ?: ANONYMOUS_APPROVAL_ID else null

    private fun mergedSelections(ctx: RemoteContext): Map<String, List<String>> {
        val merged = LinkedHashMap<String, List<String>>()
        merged.putAll(ctx.currentSelections)
        merged.putAll(engineSelections)
        return merged
    }

    private fun initialOptionIndex(
        group: NumberedChoiceGroup,
        selections: Map<String, List<String>>,
    ): Int {
        val existing = selections[group.id]?.firstOrNull()
        if (existing != null) {
            val idx = group.options.indexOfFirst { it.marker == existing }
            if (idx >= 0) return idx
        }
        return recommendedOrFirstIndex(group)
    }

    private fun recommendedOrFirstIndex(group: NumberedChoiceGroup): Int {
        val recIdx = group.options.indexOfFirst { it.recommended }
        return if (recIdx >= 0) recIdx else 0
    }

    private fun snapshotFocus(ctx: RemoteContext, nowMs: Long = Long.MIN_VALUE): RemoteFocusState {
        val approvalActive = isApprovalFocusActive(ctx)
        val doc = ctx.choiceDoc
        val hasChoices = !approvalActive && ctx.choiceCardKey != null && doc?.hasChoices == true
        val activeChoice = hasChoices && choiceFocusActive
        val activeSidebar = sidebarFocusActive && !approvalActive && !ctx.inDrivingMode
        val groups = if (activeChoice) doc.groups else emptyList()
        val gIdx = if (groups.isNotEmpty()) focusedGroupIndex.coerceIn(0, groups.lastIndex) else 0
        val group = groups.getOrNull(gIdx)
        val oIdx = if (group != null && group.options.isNotEmpty()) {
            focusedOptionIndex.coerceIn(0, group.options.lastIndex)
        } else {
            0
        }
        val opt = group?.options?.getOrNull(oIdx)
        val stagedActive = ctx.hasStagedRemoteDraft &&
            !isRecording &&
            !approvalActive &&
            !activeChoice &&
            !activeSidebar &&
            !ctx.inDrivingMode
        val stopArmed = ctx.isChatRunning &&
            nowMs != Long.MIN_VALUE &&
            isWithinWindow(nowMs, lastStopArmMs, STOP_ARM_WINDOW_MS)
        val sidebarIdx = if (ctx.sidebarSessionCount > 0) {
            focusedSidebarIndex.coerceIn(0, ctx.sidebarSessionCount - 1)
        } else {
            0
        }
        return RemoteFocusState(
            isRecording = isRecording,
            approvalFocusActive = approvalActive,
            approvalApprovalId = if (approvalActive) ctx.pendingApprovalId else null,
            approvalOption = approvalOption,
            choiceFocusActive = activeChoice,
            focusedChoiceCardKey = if (activeChoice) ctx.choiceCardKey else null,
            focusedGroupIndex = gIdx,
            focusedOptionIndex = oIdx,
            focusedGroupId = group?.id,
            focusedOptionMarker = opt?.marker,
            focusedOptionLabel = opt?.label,
            totalGroups = groups.size,
            isMultiGroup = groups.size > 1,
            sidebarFocusActive = activeSidebar,
            sidebarFocusIndex = sidebarIdx,
            stagedDraftActive = stagedActive,
            stopArmActive = stopArmed,
        )
    }

    private fun result(
        consumed: Boolean,
        action: RemoteAction,
        ctx: RemoteContext,
        nowMs: Long,
    ) = RemoteKeyResult(
        consumed = consumed,
        action = action,
        focusState = snapshotFocus(ctx, nowMs),
    )

    private fun isWithinWindow(nowMs: Long, sinceMs: Long, windowMs: Long): Boolean {
        if (sinceMs == Long.MIN_VALUE) return false
        val elapsed = nowMs - sinceMs
        return elapsed in 0L until windowMs
    }

    companion object {
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1

        const val KEYCODE_BACK = 4
        const val KEYCODE_DPAD_UP = 19
        const val KEYCODE_DPAD_DOWN = 20
        const val KEYCODE_DPAD_LEFT = 21
        const val KEYCODE_DPAD_RIGHT = 22
        const val KEYCODE_DPAD_CENTER = 23
        const val KEYCODE_ENTER = 66
        const val KEYCODE_DEL = 67
        const val KEYCODE_HEADSETHOOK = 79
        const val KEYCODE_MENU = 82
        const val KEYCODE_SEARCH = 84
        const val KEYCODE_PAGE_UP = 92
        const val KEYCODE_PAGE_DOWN = 93
        const val KEYCODE_ESCAPE = 111
        const val KEYCODE_MEDIA_RECORD = 130
        const val KEYCODE_NUMPAD_ENTER = 160
        const val KEYCODE_CHANNEL_UP = 166
        const val KEYCODE_CHANNEL_DOWN = 167
        const val KEYCODE_GUIDE = 172
        const val KEYCODE_BOOKMARK = 174
        const val KEYCODE_ASSIST = 219
        const val KEYCODE_VOICE_ASSIST = 231

        const val KEYBOARD_TYPE_ALPHABETIC = 2

        const val STOP_DEBOUNCE_MS = 350L
        const val RESTART_COOLDOWN_MS = 250L
        const val WAKE_GUARD_MS = 500L
        const val STOP_ARM_WINDOW_MS = 1_800L

        private const val ANONYMOUS_APPROVAL_ID = "__anonymous_approval__"

        private val RECORDING_PRIORITY_KEYS = setOf(
            RemoteKey.OK,
            RemoteKey.VOICE,
            RemoteKey.MENU,
            RemoteKey.BACK,
        )

        private val WAKE_GUARD_KEYS = setOf(
            RemoteKey.OK,
            RemoteKey.VOICE,
            RemoteKey.MENU,
            RemoteKey.UP,
            RemoteKey.DOWN,
            RemoteKey.LEFT,
            RemoteKey.RIGHT,
            RemoteKey.CHANNEL_UP,
            RemoteKey.CHANNEL_DOWN,
        )

        /** Names that can only be a remote; brand names alone also match earbuds and keyboards. */
        private val REMOTE_ONLY_KEYWORDS = listOf("remote", "遥控", "xmrm", "mi rc", "mitv")
        private val REMOTE_NAME_KEYWORDS = listOf(
            "小米",
            "xiaomi",
            "remote",
            "遥控",
            "xmrm",
            "mi rc",
            "mitv",
        )

        fun classifyKeyCode(keyCode: Int): RemoteKey? = when (keyCode) {
            KEYCODE_VOICE_ASSIST,
            KEYCODE_SEARCH,
            KEYCODE_ASSIST,
            KEYCODE_MEDIA_RECORD,
            KEYCODE_HEADSETHOOK,
            -> RemoteKey.VOICE

            KEYCODE_DPAD_CENTER,
            KEYCODE_ENTER,
            KEYCODE_NUMPAD_ENTER,
            -> RemoteKey.OK

            KEYCODE_MENU,
            KEYCODE_BOOKMARK,
            KEYCODE_GUIDE,
            -> RemoteKey.MENU

            KEYCODE_BACK,
            KEYCODE_ESCAPE,
            KEYCODE_DEL,
            -> RemoteKey.BACK

            KEYCODE_DPAD_UP -> RemoteKey.UP
            KEYCODE_DPAD_DOWN -> RemoteKey.DOWN
            KEYCODE_DPAD_LEFT -> RemoteKey.LEFT
            KEYCODE_DPAD_RIGHT -> RemoteKey.RIGHT
            KEYCODE_CHANNEL_UP, KEYCODE_PAGE_UP -> RemoteKey.CHANNEL_UP
            KEYCODE_CHANNEL_DOWN, KEYCODE_PAGE_DOWN -> RemoteKey.CHANNEL_DOWN
            else -> null
        }

        /**
         * Whether a connected input device is a real remote. Stricter than [isRemoteDevice], which
         * only classifies the source of a key event: headsets and mice also show up as devices.
         */
        fun isConnectedRemote(
            isVirtual: Boolean,
            isExternal: Boolean,
            keyboardType: Int,
            deviceName: String?,
            hasDpad: Boolean,
        ): Boolean {
            if (isVirtual || !isExternal) return false
            val name = deviceName?.trim().orEmpty()
            if (REMOTE_ONLY_KEYWORDS.any { name.contains(it, ignoreCase = true) }) return true
            if (!hasDpad) return false
            if (name.contains("keyboard", ignoreCase = true) || name.contains("键盘")) return false
            if (REMOTE_NAME_KEYWORDS.any { name.contains(it, ignoreCase = true) }) return true
            return keyboardType >= 0 && keyboardType != KEYBOARD_TYPE_ALPHABETIC
        }

        fun isRemoteDevice(keyboardType: Int, deviceName: String?): Boolean {
            val name = deviceName?.trim().orEmpty()
            if (name.isNotEmpty() && REMOTE_NAME_KEYWORDS.any { name.contains(it, ignoreCase = true) }) {
                return true
            }
            if (name.equals("Virtual", ignoreCase = true)) return false
            return keyboardType >= 0 && keyboardType != KEYBOARD_TYPE_ALPHABETIC
        }
    }
}
