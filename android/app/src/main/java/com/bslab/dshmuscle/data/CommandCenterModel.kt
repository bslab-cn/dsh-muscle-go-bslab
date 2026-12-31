package com.bslab.dshmuscle.data

/** One pending permission request, shown with in-place allow / deny. */
data class CommandCenterApproval(
    val request: HostRequest.Approval,
    val sessionId: String,
    val threadTitle: String,
    val tool: String,
    val reason: String,
)

/** One question the computer asked and is still waiting on. */
data class CommandCenterQuestion(
    val request: HostRequest.Ask,
    val sessionId: String,
    val threadTitle: String,
    val question: String,
    val questionCount: Int,
)

/** A thread whose latest finished reply is waiting for a numbered choice. */
data class CommandCenterChoice(
    val sessionId: String,
    val threadTitle: String,
    val question: String,
    val options: List<String>,
    val optionCount: Int,
)

/** A thread that is still working. */
data class CommandCenterRunning(
    val sessionId: String,
    val threadTitle: String,
    val status: String,
)

data class CommandCenterSnapshot(
    val approvals: List<CommandCenterApproval> = emptyList(),
    val choices: List<CommandCenterChoice> = emptyList(),
    val running: List<CommandCenterRunning> = emptyList(),
    val questions: List<CommandCenterQuestion> = emptyList(),
) {
    /** Badge number: things that wait for the person (approvals + questions + choices). */
    val pendingActionCount: Int get() = approvals.size + questions.size + choices.size
    val isEmpty: Boolean get() = pendingActionCount == 0 && running.isEmpty()

    /** Short badge text that says what kind of answer is expected; empty when nothing waits. */
    val badgeText: String
        get() = when {
            pendingActionCount == 0 -> ""
            questions.isEmpty() && choices.isEmpty() -> "$pendingActionCount 项待批"
            approvals.isEmpty() -> "$pendingActionCount 项待答"
            else -> "$pendingActionCount 项待办"
        }

    /** Full sentence for banners. */
    val headline: String
        get() = when {
            pendingActionCount == 0 -> ""
            questions.isEmpty() && choices.isEmpty() -> "$pendingActionCount 项等你批准"
            approvals.isEmpty() -> "$pendingActionCount 项等你回答"
            else -> "$pendingActionCount 项等你处理"
        }

    /** Titles of the waiting threads in priority order, without duplicates. */
    val waitingTitles: List<String>
        get() = (approvals.map { it.threadTitle } + questions.map { it.threadTitle } + choices.map { it.threadTitle }).distinct()
}

object CommandCenterModel {
    private const val MAX_OPTION_PREVIEW = 4
    private const val MAX_QUESTION_CHARS = 80
    private const val MAX_OPTION_CHARS = 40

    /**
     * Folds the cards together, in priority order: approvals, questions, then choices
     * (newest thread first), then running threads (newest first).
     *
     * @param latestReplies finished latest assistant reply text per session id; callers only
     *   keep an entry while that reply is still the last thing said in the thread.
     * @param currentSessionId/currentTitle/currentRunning describe the open chat, whose row in
     *   the session list may lag behind.
     */
    fun build(
        requests: List<HostRequest>,
        sessions: List<SessionRow>,
        latestReplies: Map<String, String>,
        currentSessionId: String? = null,
        currentTitle: String? = null,
        currentRunning: Boolean = false,
    ): CommandCenterSnapshot {
        val byId = sessions.associateBy { it.id }
        fun titleOf(id: String): String =
            byId[id]?.title?.takeIf { it.isNotBlank() }
                ?: currentTitle?.takeIf { id == currentSessionId && it.isNotBlank() }
                ?: "会话 ${id.take(6)}"

        fun isRunning(id: String): Boolean =
            byId[id]?.running == true || (id == currentSessionId && currentRunning)

        val approvals = requests.filterIsInstance<HostRequest.Approval>().map {
            CommandCenterApproval(
                request = it,
                sessionId = it.sessionId,
                threadTitle = titleOf(it.sessionId),
                tool = it.tool,
                reason = it.reason,
            )
        }
        val questions = requests.filterIsInstance<HostRequest.Ask>().filter { it.questions.isNotEmpty() }.map {
            CommandCenterQuestion(
                request = it,
                sessionId = it.sessionId,
                threadTitle = titleOf(it.sessionId),
                question = clip(it.questions.first().question.trim(), MAX_QUESTION_CHARS),
                questionCount = it.questions.size,
            )
        }
        val requestSessions = (approvals.map { it.sessionId } + questions.map { it.sessionId }).toSet()

        fun updatedOf(id: String) = byId[id]?.updatedAt ?: 0L

        val choices = latestReplies.entries
            .asSequence()
            .filter { (id, _) -> !isRunning(id) && id !in requestSessions }
            .mapNotNull { (id, text) -> choiceOf(id, titleOf(id), text) }
            .sortedWith(compareByDescending<CommandCenterChoice> { if (it.sessionId == currentSessionId) Long.MAX_VALUE else updatedOf(it.sessionId) }
                .thenBy { it.sessionId })
            .toList()
        val choiceSessions = choices.map { it.sessionId }.toSet()

        val runningIds = LinkedHashSet<String>()
        sessions.filter { it.running }.sortedByDescending { it.updatedAt }.forEach { runningIds += it.id }
        if (currentRunning && currentSessionId != null) runningIds += currentSessionId
        val running = runningIds
            .filter { it !in requestSessions && it !in choiceSessions }
            .map { id ->
                CommandCenterRunning(id, titleOf(id), "运行中")
            }
        return CommandCenterSnapshot(approvals, choices, running, questions)
    }

    private fun clip(text: String, max: Int): String = if (text.length > max) text.take(max) + "…" else text

    private fun choiceOf(sessionId: String, title: String, text: String): CommandCenterChoice? {
        if (text.isBlank()) return null
        val group = NumberedChoicesParser.parse(text).groups.firstOrNull() ?: return null
        if (group.options.size < 2) return null
        val question = group.title.trim().ifEmpty {
            text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        }.let { clip(it, MAX_QUESTION_CHARS) }
        val options = group.options.take(MAX_OPTION_PREVIEW).map {
            if (group.kind == ChoiceGroupKind.OPEN_QUESTION) {
                "${it.marker}. ${clip(it.label, MAX_OPTION_CHARS)}"
            } else {
                "[${it.marker}] ${clip(it.label, MAX_OPTION_CHARS)}"
            }
        }
        return CommandCenterChoice(sessionId, title, question, options, group.options.size)
    }

    fun isSessionUnread(
        row: SessionRow,
        active: Boolean,
        archived: Boolean,
        seenSeeded: Boolean,
        seenSessionAt: Map<String, Long>,
    ): Boolean {
        if (!seenSeeded || active || archived || row.updatedAt <= 0L) return false
        val seenAt = seenSessionAt[row.id]
        return seenAt == null || row.updatedAt > seenAt
    }

    fun orderedSidebarSessions(
        sessions: List<SessionRow>,
        workspaces: WorkspaceState,
        sessionViewMode: String,
    ): List<SessionRow> {
        val live = sessions.filter { it.id !in workspaces.archived }
        val byId = live.associateBy { it.id }
        val pinned = workspaces.pinned.mapNotNull { byId[it] }.sortedByDescending { it.updatedAt }
        val pinnedIds = pinned.map { it.id }.toSet()
        if (sessionViewMode != "workspace") {
            val flat = live.filter { it.id !in pinnedIds }.sortedByDescending { it.updatedAt }
            return pinned + flat
        }
        val out = mutableListOf<SessionRow>()
        out += pinned
        val grouped = workspaces.items.flatMap { it.sessionIds }.toSet()
        workspaces.items.forEach { w ->
            out += w.sessionIds.mapNotNull { byId[it] }.filter { it.id !in pinnedIds }.sortedByDescending { it.updatedAt }
        }
        out += live.filter { it.id !in grouped && it.id !in pinnedIds }.sortedByDescending { it.updatedAt }
        return out
    }

    enum class ActionableReason {
        PENDING_ACTION,
        UNREAD_REPLY,
    }

    data class ActionableSessionTarget(
        val row: SessionRow,
        val reason: ActionableReason,
    )

    /**
     * Picks the next non-current active session to jump to via remote control.
     * Priority 1: pending request (approval/question) or latest finished reply with numbered choice card.
     * Priority 2: unread reply.
     * Rotates cyclically after [currentSessionId] in the given list order.
     */
    fun findNextActionableSession(
        sessions: List<SessionRow>,
        archivedIds: Set<String>,
        requests: List<HostRequest>,
        latestReplies: Map<String, String>,
        currentSessionId: String?,
        seenSeeded: Boolean,
        seenSessionAt: Map<String, Long>,
    ): ActionableSessionTarget? {
        val live = sessions.filter { it.id !in archivedIds }
        if (live.isEmpty()) return null
        val curIdx = if (currentSessionId != null) live.indexOfFirst { it.id == currentSessionId } else -1
        val cyclic = if (curIdx >= 0) {
            live.drop(curIdx + 1) + live.take(curIdx)
        } else {
            live.filter { it.id != currentSessionId }
        }
        if (cyclic.isEmpty()) return null

        val requestSessionIds = requests.map { it.sessionId }.toSet()
        val choiceSessionIds = build(
            requests = requests,
            sessions = live,
            latestReplies = latestReplies,
            currentSessionId = currentSessionId,
        ).choices.map { it.sessionId }.toSet()

        val priorityOne = cyclic.firstOrNull { row ->
            row.id in requestSessionIds || row.id in choiceSessionIds
        }
        if (priorityOne != null) {
            return ActionableSessionTarget(priorityOne, ActionableReason.PENDING_ACTION)
        }
        val priorityTwo = cyclic.firstOrNull { row ->
            isSessionUnread(
                row = row,
                active = false,
                archived = false,
                seenSeeded = seenSeeded,
                seenSessionAt = seenSessionAt,
            )
        }
        return priorityTwo?.let { ActionableSessionTarget(it, ActionableReason.UNREAD_REPLY) }
    }
}
