package com.bslab.dshmuscle.data

internal const val ISLAND_OFFSET_MIN_DP = 0
internal const val ISLAND_OFFSET_MAX_DP = 72
internal const val ISLAND_OFFSET_DEFAULT_DP = 4

internal fun clampIslandOffsetDp(value: Int): Int =
    value.coerceIn(ISLAND_OFFSET_MIN_DP, ISLAND_OFFSET_MAX_DP)

internal data class IslandTaskKey(
    val hostId: String,
    val connectionGen: Long,
    val sessionId: String,
) {
    val isValid: Boolean
        get() = hostId.isNotBlank() && connectionGen > 0L && sessionId.isNotBlank()
}

internal data class IslandTaskSnapshot(
    val key: IslandTaskKey,
    val done: Int,
    val total: Int,
)

internal enum class IslandTargetKind {
    APPROVAL,
    PROGRESS,
}

internal data class IslandRenderState(
    val kind: IslandTargetKind,
    val done: Int,
    val total: Int,
    val pending: Int,
    val primaryApprovalToken: ApprovalToken? = null,
    val approvalTokenKeys: Set<String> = emptySet(),
    val taskKey: IslandTaskKey? = null,
)

internal sealed interface IslandClickAction {
    data object None : IslandClickAction
    data class OpenApproval(val token: ApprovalToken) : IslandClickAction
    data class OpenProgress(val hostId: String, val sessionId: String) : IslandClickAction
}

internal data class IslandDismissState(
    val approvalTokenKeys: Set<String> = emptySet(),
    val taskKey: IslandTaskKey? = null,
)

internal data class IslandResolution(
    val render: IslandRenderState?,
    val dismiss: IslandDismissState,
)

/**
 * Pure visibility, priority, dismissal, and click-validation policy for the local overlay capsule.
 * Never exposes session titles, tool names, reasons, usernames, or message bodies.
 */
internal object IslandVisibilityPolicy {

    fun eligibleApprovals(feed: QuickApprovalFeedState): List<QuickApprovalItem> {
        if (!feed.hasActiveConsumer || !feed.linkOnline) return emptyList()
        val hostId = feed.hostId?.takeIf { it.isNotBlank() } ?: return emptyList()
        val gen = feed.connectionGen
        if (gen <= 0L) return emptyList()
        return feed.items.filter { item ->
            item.canActDecision &&
                item.token.isValid &&
                item.token.hostId == hostId &&
                item.token.connectionGen == gen
        }
    }

    fun matchingProgress(
        progress: IslandTaskSnapshot?,
        feed: QuickApprovalFeedState,
    ): IslandTaskSnapshot? {
        if (progress == null || !progress.key.isValid) return null
        if (!feed.hasActiveConsumer || !feed.linkOnline) return null
        val hostId = feed.hostId?.takeIf { it.isNotBlank() } ?: return null
        val gen = feed.connectionGen
        if (gen <= 0L) return null
        if (progress.key.hostId != hostId || progress.key.connectionGen != gen) return null
        val (done, total) = AtomicProgressPolicy.normalizeCounts(progress.done, progress.total)
        return progress.copy(done = done, total = total)
    }

    fun sameTargetIdentity(a: IslandRenderState?, b: IslandRenderState?): Boolean {
        if (a == null || b == null || a.kind != b.kind) return false
        return when (a.kind) {
            IslandTargetKind.APPROVAL ->
                a.primaryApprovalToken != null && a.primaryApprovalToken == b.primaryApprovalToken
            IslandTargetKind.PROGRESS ->
                a.taskKey != null && a.taskKey == b.taskKey
        }
    }

    fun resolve(
        enabled: Boolean,
        allowed: Boolean,
        screenOn: Boolean,
        unlocked: Boolean,
        feed: QuickApprovalFeedState,
        progress: IslandTaskSnapshot?,
        dismiss: IslandDismissState,
        appVisible: Boolean = false,
    ): IslandResolution {
        val eligible = eligibleApprovals(feed)
        val activeApprovalKeys = eligible.map { it.token.stableKey() }.toSet()
        val prunedApprovalKeys = dismiss.approvalTokenKeys.intersect(activeApprovalKeys)
        val activeProgress = matchingProgress(progress, feed)
        val prunedTaskKey = dismiss.taskKey?.takeIf { it == activeProgress?.key }
        val nextDismiss = IslandDismissState(
            approvalTokenKeys = prunedApprovalKeys,
            taskKey = prunedTaskKey,
        )

        if (!enabled || !allowed || !screenOn || !unlocked || appVisible) {
            return IslandResolution(render = null, dismiss = nextDismiss)
        }

        if (eligible.isNotEmpty()) {
            val undismissed = eligible.filter { it.token.stableKey() !in nextDismiss.approvalTokenKeys }
            if (undismissed.isEmpty()) {
                return IslandResolution(render = null, dismiss = nextDismiss)
            }
            val primary = undismissed.first()
            return IslandResolution(
                render = IslandRenderState(
                    kind = IslandTargetKind.APPROVAL,
                    done = activeProgress?.done ?: 0,
                    total = activeProgress?.total ?: 0,
                    pending = eligible.size,
                    primaryApprovalToken = primary.token,
                    approvalTokenKeys = activeApprovalKeys,
                    taskKey = activeProgress?.key,
                ),
                dismiss = nextDismiss,
            )
        }

        if (activeProgress != null) {
            if (nextDismiss.taskKey == activeProgress.key) {
                return IslandResolution(render = null, dismiss = nextDismiss)
            }
            return IslandResolution(
                render = IslandRenderState(
                    kind = IslandTargetKind.PROGRESS,
                    done = activeProgress.done,
                    total = activeProgress.total,
                    pending = 0,
                    primaryApprovalToken = null,
                    approvalTokenKeys = emptySet(),
                    taskKey = activeProgress.key,
                ),
                dismiss = nextDismiss,
            )
        }

        return IslandResolution(render = null, dismiss = nextDismiss)
    }

    fun dismissCurrent(
        rendered: IslandRenderState?,
        current: IslandDismissState,
    ): IslandDismissState {
        if (rendered == null) return current
        return when (rendered.kind) {
            IslandTargetKind.APPROVAL -> current.copy(
                approvalTokenKeys = current.approvalTokenKeys + rendered.approvalTokenKeys,
            )
            IslandTargetKind.PROGRESS -> current.copy(
                taskKey = rendered.taskKey ?: current.taskKey,
            )
        }
    }

    fun dismissGestureTarget(
        pressedSnapshot: IslandRenderState?,
        current: IslandRenderState?,
        dismiss: IslandDismissState,
    ): IslandDismissState {
        if (!sameTargetIdentity(pressedSnapshot, current)) return dismiss
        return dismissCurrent(pressedSnapshot, dismiss)
    }

    fun resolveGestureClickAction(
        pressedSnapshot: IslandRenderState?,
        current: IslandRenderState?,
        enabled: Boolean,
        allowed: Boolean,
        screenOn: Boolean,
        unlocked: Boolean,
        feed: QuickApprovalFeedState,
        progress: IslandTaskSnapshot?,
        appVisible: Boolean = false,
    ): IslandClickAction {
        if (!sameTargetIdentity(pressedSnapshot, current)) {
            return IslandClickAction.None
        }
        return resolveClickAction(
            clicked = pressedSnapshot,
            enabled = enabled,
            allowed = allowed,
            screenOn = screenOn,
            unlocked = unlocked,
            feed = feed,
            progress = progress,
            appVisible = appVisible,
        )
    }

    fun resolveClickAction(
        clicked: IslandRenderState?,
        enabled: Boolean,
        allowed: Boolean,
        screenOn: Boolean,
        unlocked: Boolean,
        feed: QuickApprovalFeedState,
        progress: IslandTaskSnapshot?,
        appVisible: Boolean = false,
    ): IslandClickAction {
        if (clicked == null || !enabled || !allowed || !screenOn || !unlocked || appVisible) {
            return IslandClickAction.None
        }
        return when (clicked.kind) {
            IslandTargetKind.APPROVAL -> {
                val targetToken = clicked.primaryApprovalToken ?: return IslandClickAction.None
                if (!targetToken.isValid) return IslandClickAction.None
                val stillValid = eligibleApprovals(feed).any { it.token == targetToken }
                if (stillValid) IslandClickAction.OpenApproval(targetToken) else IslandClickAction.None
            }
            IslandTargetKind.PROGRESS -> {
                val targetTask = clicked.taskKey ?: return IslandClickAction.None
                if (!targetTask.isValid) return IslandClickAction.None
                val activeProgress = matchingProgress(progress, feed) ?: return IslandClickAction.None
                if (activeProgress.key == targetTask) {
                    IslandClickAction.OpenProgress(
                        hostId = targetTask.hostId,
                        sessionId = targetTask.sessionId,
                    )
                } else {
                    IslandClickAction.None
                }
            }
        }
    }
}
