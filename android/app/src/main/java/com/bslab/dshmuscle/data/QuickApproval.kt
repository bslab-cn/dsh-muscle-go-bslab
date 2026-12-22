package com.bslab.dshmuscle.data

/** Explicit lifecycle phase for quick approval cards; never conflates unconfirmed submits with host confirmation. */
enum class QuickApprovalPhase {
    IDLE,
    SUBMITTING,
    CONFIRMED,
    SUBMITTED_UNCONFIRMED,
    FAILED,
    MODIFY_REJECT_CONFIRMED,
    MODIFY_REJECT_UNCONFIRMED,
    MODIFY_SENDING_PROMPT,
    MODIFY_PROMPT_SUBMITTED,
    MODIFY_PROMPT_FAILED,
    EXPIRED_OR_GONE,
}

/** In-memory snapshot of one pending approval shown in the non-exported quick confirmation card. */
data class QuickApprovalItem(
    val token: ApprovalToken,
    val hostName: String,
    val sessionTitle: String,
    val tool: String,
    val reason: String,
    val phase: QuickApprovalPhase = QuickApprovalPhase.IDLE,
    val statusNote: String? = null,
    val draftInstruction: String = "",
    val userVerifiedNotExecuted: Boolean = false,
    val modifyRequestId: String? = null,
    val promptSent: Boolean = false,
) {
    val canActDecision: Boolean
        get() = phase == QuickApprovalPhase.IDLE || phase == QuickApprovalPhase.FAILED

    val canStartModifyReject: Boolean
        get() = phase == QuickApprovalPhase.IDLE || phase == QuickApprovalPhase.FAILED

    val canSendModifyPrompt: Boolean
        get() = !promptSent &&
            draftInstruction.trim().isNotEmpty() &&
            (phase == QuickApprovalPhase.MODIFY_REJECT_CONFIRMED ||
                (phase == QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED && userVerifiedNotExecuted) ||
                phase == QuickApprovalPhase.MODIFY_PROMPT_FAILED)

    val needsManualVerificationForModify: Boolean
        get() = phase == QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED
}

/** In-process StateFlow payload shared between the active [com.bslab.dshmuscle.AppViewModel] and quick card UI. */
data class QuickApprovalFeedState(
    val hasActiveConsumer: Boolean = false,
    val linkOnline: Boolean = false,
    val hostName: String = "",
    val hostId: String? = null,
    val connectionGen: Long = 0L,
    val items: List<QuickApprovalItem> = emptyList(),
    val lastNotice: String? = null,
)

enum class ModifyGuardResult {
    ALLOWED,
    LOCKED_KEYGUARD,
    OFFLINE,
    WRONG_HOST,
    STALE_CONNECTION,
    SESSION_MISSING,
    EMPTY_TEXT,
    REJECT_NOT_CONFIRMED,
    ALREADY_SENT,
    INVALID_PHASE,
}

data class QuickApprovalSelection(
    val listItems: List<QuickApprovalItem>,
    val activeItem: QuickApprovalItem?,
    val isInvalidTarget: Boolean,
)

/** Pure validation and safe display formatting shared across ViewModel, widget, notifications, and unit tests. */
object QuickApprovalPolicy {
    const val INVALID_TOKEN_KEY = "__invalid_approval_token__"

    private val QUEUE_VISIBLE_PHASES = setOf(
        QuickApprovalPhase.IDLE,
        QuickApprovalPhase.SUBMITTING,
        QuickApprovalPhase.FAILED,
        QuickApprovalPhase.MODIFY_REJECT_CONFIRMED,
        QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED,
        QuickApprovalPhase.MODIFY_SENDING_PROMPT,
        QuickApprovalPhase.MODIFY_PROMPT_FAILED,
    )

    /**
     * Resolves which item(s) the quick approval card may display.
     * - Single-target mode (`targetTokenKey != null`): strictly shows ONLY that exact token.
     *   If missing/expired/stale/invalid, returns `activeItem = null, isInvalidTarget = true`
     *   and NEVER falls back to another pending approval.
     * - Queue mode (`targetTokenKey == null`, widget entry only): lists actionable/in-flight/
     *   pending-modify items. If the user had already selected an item and it disappears, keeps
     *   `activeItem = null, isInvalidTarget = true` instead of silently switching targets.
     */
    fun resolveSelection(
        items: List<QuickApprovalItem>,
        targetTokenKey: String?,
        selectedKey: String?,
    ): QuickApprovalSelection {
        if (targetTokenKey != null) {
            if (targetTokenKey == INVALID_TOKEN_KEY || targetTokenKey.isBlank()) {
                return QuickApprovalSelection(emptyList(), null, isInvalidTarget = true)
            }
            val exact = items.firstOrNull { it.token.stableKey() == targetTokenKey && it.phase != QuickApprovalPhase.EXPIRED_OR_GONE }
                ?: return QuickApprovalSelection(emptyList(), null, isInvalidTarget = true)
            return QuickApprovalSelection(
                listItems = listOf(exact),
                activeItem = exact,
                isInvalidTarget = false,
            )
        }

        val queueItems = items.filter { it.phase in QUEUE_VISIBLE_PHASES }
        if (selectedKey != null) {
            val exact = items.firstOrNull { it.token.stableKey() == selectedKey && it.phase != QuickApprovalPhase.EXPIRED_OR_GONE }
            if (exact == null) {
                return QuickApprovalSelection(
                    listItems = queueItems,
                    activeItem = null,
                    isInvalidTarget = true,
                )
            }
            return QuickApprovalSelection(
                listItems = queueItems,
                activeItem = exact,
                isInvalidTarget = false,
            )
        }

        return QuickApprovalSelection(
            listItems = queueItems,
            activeItem = queueItems.firstOrNull(),
            isInvalidTarget = false,
        )
    }

    fun canProceedModifyReject(
        item: QuickApprovalItem,
        isLocked: Boolean,
        linkOnline: Boolean,
        currentHostId: String?,
        currentGen: Long,
        currentPendingToken: ApprovalToken?,
    ): ModifyGuardResult {
        if (isLocked) return ModifyGuardResult.LOCKED_KEYGUARD
        if (!linkOnline) return ModifyGuardResult.OFFLINE
        if (currentHostId != item.token.hostId) return ModifyGuardResult.WRONG_HOST
        if (currentGen != item.token.connectionGen) return ModifyGuardResult.STALE_CONNECTION
        if (currentPendingToken != item.token) return ModifyGuardResult.STALE_CONNECTION
        if (!item.canStartModifyReject) return ModifyGuardResult.INVALID_PHASE
        return ModifyGuardResult.ALLOWED
    }

    fun canSendModifyPrompt(
        item: QuickApprovalItem,
        text: String,
        isLocked: Boolean,
        linkOnline: Boolean,
        currentHostId: String?,
        currentGen: Long,
        sessionExists: Boolean,
    ): ModifyGuardResult {
        if (isLocked) return ModifyGuardResult.LOCKED_KEYGUARD
        if (!linkOnline) return ModifyGuardResult.OFFLINE
        if (currentHostId != item.token.hostId) return ModifyGuardResult.WRONG_HOST
        if (currentGen != item.token.connectionGen) return ModifyGuardResult.STALE_CONNECTION
        if (!sessionExists) return ModifyGuardResult.SESSION_MISSING
        if (item.promptSent) return ModifyGuardResult.ALREADY_SENT
        if (text.trim().isEmpty()) return ModifyGuardResult.EMPTY_TEXT
        return when (item.phase) {
            QuickApprovalPhase.MODIFY_REJECT_CONFIRMED,
            QuickApprovalPhase.MODIFY_PROMPT_FAILED -> ModifyGuardResult.ALLOWED
            QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED ->
                if (item.userVerifiedNotExecuted) ModifyGuardResult.ALLOWED
                else ModifyGuardResult.REJECT_NOT_CONFIRMED
            else -> ModifyGuardResult.INVALID_PHASE
        }
    }

    fun isSafeProgressCountValid(done: Int, total: Int): Boolean =
        total > 0 && done in 0..total

    /** Count-only progress notification title (no session title, tool name, or content). */
    fun formatProgressTitle(done: Int, total: Int): String =
        if (isSafeProgressCountValid(done, total)) "任务执行中 · $done/$total" else "任务执行中"

    /** Ultra-short chip label for Android 16 promoted ongoing / status bar capsules. */
    fun formatProgressShortChip(done: Int, total: Int): String =
        if (isSafeProgressCountValid(done, total)) "$done/$total" else "运行中"

    /** Count-only progress notification body (no details or snippets). */
    fun formatProgressBody(done: Int, total: Int): String =
        if (isSafeProgressCountValid(done, total)) {
            "已完成 $done/$total 项，解锁后打开应用查看详情"
        } else {
            "正在后台处理任务，解锁后打开应用查看详情"
        }

    /** Deduplicated widget summary line without repeating approval or running counts. */
    fun buildWidgetStatusText(
        online: Boolean,
        runningCount: Int,
        pendingApprovals: Int,
    ): String {
        val safeRun = runningCount.coerceAtLeast(0)
        val safePending = pendingApprovals.coerceAtLeast(0)
        return when {
            !online -> "待连接"
            safePending > 0 && safeRun > 0 -> "待审批 $safePending · 运行 $safeRun"
            safePending > 0 -> "待审批 $safePending"
            safeRun > 0 -> "运行中 $safeRun"
            else -> "在线待命"
        }
    }
}

/** Processes quick-approval actions directly against the active [com.bslab.dshmuscle.AppViewModel]. */
interface QuickApprovalHandler {
    fun approveOnce(token: ApprovalToken): ApprovalDecisionResult
    fun deny(token: ApprovalToken): ApprovalDecisionResult
    fun rejectForModify(token: ApprovalToken, draft: String): ApprovalDecisionResult
    fun updateModifyDraft(token: ApprovalToken, draft: String)
    fun setModifyVerifiedNotExecuted(token: ApprovalToken, verified: Boolean)
    fun sendModifiedPrompt(token: ApprovalToken, draft: String): ModifyGuardResult
    fun refresh()
}
