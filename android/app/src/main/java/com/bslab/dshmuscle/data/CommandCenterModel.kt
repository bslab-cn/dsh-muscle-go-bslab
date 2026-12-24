package com.bslab.dshmuscle.data

/** One pending permission request, shown with in-place allow / deny. */
data class CommandCenterApproval(
    val request: HostRequest.Approval,
    val sessionId: String,
    val threadTitle: String,
    val tool: String,
    val reason: String,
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
) {
    /** Badge number: things that wait for the person (approvals + choices). */
    val pendingActionCount: Int get() = approvals.size + choices.size
    val isEmpty: Boolean get() = approvals.isEmpty() && choices.isEmpty() && running.isEmpty()
}

object CommandCenterModel {
    private const val MAX_OPTION_PREVIEW = 4
    private const val MAX_QUESTION_CHARS = 80
    private const val MAX_OPTION_CHARS = 40

    /**
     * Folds the three kinds of cards together, in priority order: approvals, then choices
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
        val approvalSessions = approvals.map { it.sessionId }.toSet()

        fun updatedOf(id: String) = byId[id]?.updatedAt ?: 0L

        val choices = latestReplies.entries
            .asSequence()
            .filter { (id, _) -> !isRunning(id) && id !in approvalSessions }
            .mapNotNull { (id, text) -> choiceOf(id, titleOf(id), text) }
            .sortedWith(compareByDescending<CommandCenterChoice> { if (it.sessionId == currentSessionId) Long.MAX_VALUE else updatedOf(it.sessionId) }
                .thenBy { it.sessionId })
            .toList()
        val choiceSessions = choices.map { it.sessionId }.toSet()

        val runningIds = LinkedHashSet<String>()
        sessions.filter { it.running }.sortedByDescending { it.updatedAt }.forEach { runningIds += it.id }
        if (currentRunning && currentSessionId != null) runningIds += currentSessionId
        val running = runningIds
            .filter { it !in approvalSessions && it !in choiceSessions }
            .map { id ->
                CommandCenterRunning(id, titleOf(id), "运行中")
            }
        return CommandCenterSnapshot(approvals, choices, running)
    }

    private fun choiceOf(sessionId: String, title: String, text: String): CommandCenterChoice? {
        if (text.isBlank()) return null
        val group = NumberedChoicesParser.parse(text).groups.firstOrNull() ?: return null
        if (group.options.size < 2) return null
        val question = group.title.trim().ifEmpty {
            text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        }.let { if (it.length > MAX_QUESTION_CHARS) it.take(MAX_QUESTION_CHARS) + "…" else it }
        val options = group.options.take(MAX_OPTION_PREVIEW).map {
            val label = if (it.label.length > MAX_OPTION_CHARS) it.label.take(MAX_OPTION_CHARS) + "…" else it.label
            "[${it.marker}] $label"
        }
        return CommandCenterChoice(sessionId, title, question, options, group.options.size)
    }
}
