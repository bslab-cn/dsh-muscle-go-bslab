package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.PocketRepository
import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ImageAttachment(val mediaType: String, val base64: String, val name: String?)

/** Typed wrappers over the DSH host endpoints DSH Pocket uses. */
class HostApi(private val repo: PocketRepository) {
    private fun obj(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (k, v) -> if (v != null) put(k, v) } }
    private fun req(vararg pairs: Pair<String, Any?>) = obj("request" to obj(*pairs))

    suspend fun listSessions(): Any? = repo.call("session/list", obj("_request" to JSONObject()))

    /** Forces the probe over the encrypted relay WebSocket so LAN HTTP cannot mask a dead stream tunnel. */
    suspend fun probeRelayLiveness(sessionId: String?): Any? =
        if (sessionId != null) {
            repo.call("commands/list", obj("agentId" to sessionId), allowLanDirect = false)
        } else {
            repo.call("session/list", obj("_request" to JSONObject()), allowLanDirect = false)
        }

    /** The computer refuses a session without a workspace (or explicit cwd) over remote access. */
    suspend fun createSession(workspaceId: String, agentPreset: String?): String =
        (repo.call("session/create", req("workspaceId" to workspaceId, "agentPreset" to agentPreset)) as? JSONObject).str("sessionId").orEmpty()

    suspend fun createWorkspace(path: String): Workspace? =
        Workspace.parse((repo.call("workspace/create", req("path" to path)) as? JSONObject)?.optJSONObject("workspace"))

    suspend fun renameWorkspace(id: String, title: String) = repo.call("workspace/rename", req("workspaceId" to id, "title" to title))

    /** Drops the registration only; the folder and its sessions stay on the computer. */
    suspend fun deleteWorkspace(id: String) = repo.call("workspace/delete", req("workspaceId" to id))

    /** Moves [workspaceId] immediately before [beforeWorkspaceId], or to the end when null. */
    suspend fun insertWorkspaceBefore(workspaceId: String, beforeWorkspaceId: String? = null): List<String> =
        (repo.call("workspace/insertBefore", req("workspaceId" to workspaceId, "beforeWorkspaceId" to beforeWorkspaceId)) as? JSONObject)
            ?.optJSONArray("workspaceIds").strings()

    /** Reads pinned/bottom workspace state straight from LAN direct bypass without needing a sessionId. */
    suspend fun workspacePinsStateDirect(): JSONObject? =
        (repo.call("workspacePins/state", JSONObject()) as? JSONObject)?.takeIf { it.optBoolean("ok") }

    /** Updates pinned/bottom workspace state straight through LAN direct bypass. */
    suspend fun workspacePinsActDirect(action: String, workspaceId: String): JSONObject? =
        (repo.call("workspacePins/act", req("action" to action, "workspaceId" to workspaceId)) as? JSONObject)
            ?.takeIf { it.optBoolean("ok") }

    /** Archives all active sessions inside [workspaceId] while keeping the workspace registration. */
    suspend fun archiveAllWorkspaceSessions(workspaceId: String): Pair<List<String>, List<String>> {
        val raw = repo.call("workspace/archiveAllSessions", req("workspaceId" to workspaceId)) as? JSONObject
        return raw?.optJSONArray("newlyArchivedSessionIds").strings() to raw?.optJSONArray("archivedSessionIds").strings()
    }

    suspend fun pinSession(id: String, pin: Boolean): List<String> =
        (repo.call(if (pin) "workspace/pinSession" else "workspace/unpinSession", req("sessionId" to id)) as? JSONObject)
            ?.optJSONArray("pinnedSessionIds").strings()

    suspend fun unarchiveSession(id: String): List<String> =
        (repo.call("workspace/unarchiveSession", req("sessionId" to id)) as? JSONObject)?.optJSONArray("archivedSessionIds").strings()

    suspend fun listDirectory(path: String?): DirLevel = DirLevel.parse(repo.call("directoryPicker/list", obj("path" to path)) as? JSONObject)

    suspend fun createDirectory(parent: String, name: String): String =
        repo.call("directoryPicker/createDirectory", obj("path" to parent, "name" to name)) as? String
            ?: throw IllegalStateException("电脑没有返回新文件夹的路径")

    suspend fun renameSession(id: String, title: String) = repo.call("session/rename", req("sessionId" to id, "title" to title))

    suspend fun forkSession(id: String): String =
        (repo.call("session/fork", req("sessionId" to id)) as? JSONObject).str("sessionId").orEmpty()

    suspend fun archiveSession(id: String): List<String> =
        (repo.call("workspace/archiveSession", req("sessionId" to id, "stopActivity" to true)) as? JSONObject)
            ?.optJSONArray("archivedSessionIds").strings()

    suspend fun search(query: String): List<Pair<String, String>> =
        (repo.call("session/search", req("query" to query)) as? JSONObject)
            ?.optJSONArray("items").objects().map { it.str("sessionId").orEmpty() to it.str("snippet").orEmpty() }

    suspend fun projections(id: String): Projections =
        Projections.parse(repo.call("session/projections", req("sessionId" to id)) as? JSONObject)

    suspend fun models(): ModelCatalog = ModelCatalog.parse(
        runCatching { repo.call("models/catalog", JSONObject()) }
            .getOrElse { repo.call("session/modelCatalog", JSONObject()) },
    )

    suspend fun selectModel(id: String, choice: ModelChoice) = repo.call(
        "session/selectModel",
        req("sessionId" to id, "provider" to choice.provider, "model" to choice.model, "reasoningEffort" to choice.effort),
    )

    suspend fun permissionPresets(): List<PermissionPreset> =
        (repo.call("permissionPresets/catalog", JSONObject()) as? JSONObject)?.optJSONArray("options").objects()
            .map { PermissionPreset(it.str("value").orEmpty(), it.str("name") ?: it.str("value").orEmpty(), it.str("description")) }

    suspend fun agentPresets(): List<Preset> =
        (repo.call("agentPresets/list", JSONObject()) as? JSONObject)?.optJSONArray("presets").objects()
            .filter { it.str("broken") == null }
            .map { Preset(it.str("id").orEmpty(), it.str("name") ?: it.str("id").orEmpty(), it.str("description"), it.optBoolean("isDefault")) }

    suspend fun selectAgentPreset(id: String, preset: String) =
        repo.call("agentPresets/select", obj("agentId" to id, "agentPreset" to preset))

    suspend fun commands(id: String): List<SlashCommand> =
        (repo.call("commands/list", obj("agentId" to id)) as? JSONArray).objects().mapNotNull {
            val name = it.str("name") ?: return@mapNotNull null
            SlashCommand(name, it.str("description"), it.optJSONObject("input") != null)
        }

    /** Returns the command's text output, or null on a silent success. */
    suspend fun execute(
        id: String,
        line: String,
        fileReceiptIds: List<String> = emptyList(),
    ): String? {
        val attachments = JSONArray().apply {
            fileReceiptIds.forEach { put(obj("type" to "file", "receiptId" to it)) }
        }
        val value = repo.call(
            "commands/execute",
            obj("agentId" to id, "line" to line, "submittedAttachments" to attachments),
        ) as? JSONObject
        val result = value?.optJSONObject("result")
        val text = result.str("text") ?: result.str("message") ?: value.str("text")
        if (result?.optString("kind") == "error") throw IllegalStateException(text ?: "命令执行失败")
        return text
    }

    suspend fun prompt(
        id: String,
        text: String,
        images: List<ImageAttachment>,
        fileReceiptIds: List<String> = emptyList(),
        steer: Boolean,
        requestId: String = UUID.randomUUID().toString(),
    ): String {
        val content = JSONArray()
        if (text.isNotBlank()) content.put(obj("type" to "text", "text" to text))
        images.forEach { content.put(obj("type" to "image", "mediaType" to it.mediaType, "data" to it.base64, "name" to it.name)) }
        fileReceiptIds.forEach { content.put(obj("type" to "file", "receiptId" to it)) }
        repo.call(
            "session/prompt",
            req("requestId" to requestId, "sessionId" to id, "mode" to if (steer) "steer" else "queue", "content" to content,
                "clientTimeZone" to java.util.TimeZone.getDefault().id),
        )
        return requestId
    }

    suspend fun uploadPromptFile(sessionId: String, name: String, base64Data: String, sizeBytes: Long): StagedFile {
        val raw = repo.call(
            "fileUploads/upload",
            obj("agentId" to sessionId, "request" to obj("name" to name, "data" to base64Data)),
        ) as? JSONObject
        val receipt = raw?.optJSONObject("receipt") ?: raw
        val id = receipt.str("receiptId") ?: receipt.str("id") ?: throw IllegalStateException("文件上传未返回凭据")
        return StagedFile(receiptId = id, name = receipt.str("name") ?: name, bytes = sizeBytes)
    }

    suspend fun cancel(id: String) = repo.call("session/cancel", req("sessionId" to id))

    /** Edits, removes, or steers a still-queued prompt (`session/updateQueue`). */
    suspend fun updateQueue(
        sessionId: String,
        itemId: String,
        editText: String? = null,
        remove: Boolean = false,
        steer: Boolean = false,
    ) {
        val action = when {
            remove -> obj("kind" to "remove")
            steer -> obj("kind" to "steer")
            else -> obj(
                "kind" to "edit",
                "content" to JSONArray().put(obj("type" to "text", "text" to (editText ?: ""))),
            )
        }
        repo.call("session/updateQueue", req("sessionId" to sessionId, "itemId" to itemId, "action" to action))
    }

    /** Submits host restart auto-resume decisions (`sessionAutoResume/decide`). */
    suspend fun decideAutoResume(resume: List<String> = emptyList(), dismiss: List<String> = emptyList()) {
        repo.call(
            "sessionAutoResume/decide",
            obj("resume" to JSONArray(resume), "dismiss" to JSONArray(dismiss)),
        )
    }

    /** Sends a follow-up / steer message to a continuable subagent (`subagents/prompt`). */
    suspend fun promptSubagent(
        parentSessionId: String,
        childSessionId: String,
        text: String,
        steer: Boolean = false,
    ): String {
        val requestId = UUID.randomUUID().toString()
        val content = JSONArray().put(obj("type" to "text", "text" to text))
        repo.call(
            "subagents/prompt",
            req(
                "requestId" to requestId,
                "parentSessionId" to parentSessionId,
                "childSessionId" to childSessionId,
                "mode" to "continuable",
                "delivery" to if (steer) "steer" else "queue",
                "content" to content,
                "clientTimeZone" to java.util.TimeZone.getDefault().id,
            ),
        )
        return requestId
    }

    /** Interrupts a running subagent (`subagents/interruptByParent` with fallback to `subagents/interruptByUser`). */
    suspend fun interruptSubagent(parentSessionId: String, childSessionId: String) {
        runCatching {
            repo.call(
                "subagents/interruptByParent",
                obj("childSessionId" to childSessionId, "parentSessionId" to parentSessionId, "mode" to "continuable"),
            )
        }.onFailure {
            repo.call("subagents/interruptByUser", obj("childSessionId" to childSessionId))
        }
    }

    /** Transcribes a canonical 16 kHz mono PCM16 WAV via DSH native `speech/transcribe`. */
    suspend fun transcribeSpeech(wavBase64: String): String {
        val raw = repo.call(
            "speech/transcribe",
            req("audioBase64" to wavBase64),
        ) as? JSONObject
        return raw.str("text")?.trim().orEmpty()
    }

    suspend fun historyPage(sessionId: String, throughSeq: Long, beforeSeq: Long, maxMessages: Int = 20): HistoryPage =
        callHistoryPageWithFallback(repo::call, sessionId, throughSeq, beforeSeq, maxMessages)

    suspend fun listWorkspaceFiles(
        sessionId: String,
        path: String = "",
        rootDir: String? = null,
    ): WorkspaceListing {
        val raw = callWorkspaceFilesWithLocationFallback(
            call = repo::call,
            endpoint = "workspaceFiles/list",
            sessionId = sessionId,
            path = path,
            rootDir = rootDir,
        ) as? JSONObject
        return WorkspaceListing.parse(raw, fallbackPath = path)
    }

    suspend fun readWorkspaceFile(
        sessionId: String,
        path: String,
        offset: Int = 1,
        limit: Int = 400,
        rootDir: String? = null,
    ): WorkspaceFileText {
        val raw = callWorkspaceFilesWithLocationFallback(
            call = repo::call,
            endpoint = "workspaceFiles/read",
            sessionId = sessionId,
            path = path,
            rootDir = rootDir,
            extra = mapOf("range" to obj("offset" to offset, "limit" to limit)),
        ) as? JSONObject
        return WorkspaceFileText.parse(raw, path = path, fallbackOffset = offset)
    }

    suspend fun readWorkspaceBytes(
        sessionId: String,
        path: String,
        offset: Long,
        length: Int,
        rootDir: String? = null,
    ): WorkspaceBytesChunk {
        val raw = callWorkspaceFilesWithLocationFallback(
            call = repo::call,
            endpoint = "workspaceFiles/readBytes",
            sessionId = sessionId,
            path = path,
            rootDir = rootDir,
            extra = mapOf("options" to obj("range" to obj("offset" to offset, "length" to length))),
        ) as? JSONObject
        return WorkspaceBytesChunk.parse(raw)
    }

    // ---- DSH Desktop Linkage (@file, goals, schedules, jobs, MCP, devices) ---

    suspend fun fileReferences(sessionId: String, query: String): List<FileRefCandidate> =
        FileRefCandidate.parseList(repo.call("fileReferences/list", obj("agentId" to sessionId, "query" to query)))

    suspend fun goal(sessionId: String): GoalInfo? =
        GoalInfo.parse(repo.call("goals/get", obj("agentId" to sessionId)))

    suspend fun goalAction(sessionId: String, goalId: String, revision: Int, verb: String): GoalInfo? =
        GoalInfo.parse(
            repo.call(
                "goals/$verb",
                obj("agentId" to sessionId, "ref" to obj("id" to goalId, "revision" to revision)),
            ),
        )

    suspend fun createGoal(
        sessionId: String,
        objective: String,
        maxRounds: Int? = null,
    ): GoalInfo? =
        GoalInfo.parse(
            repo.call(
                "goals/create",
                obj(
                    "agentId" to sessionId,
                    "objective" to objective,
                    "maxRounds" to maxRounds?.takeIf { it > 0 },
                ),
            ),
        )

    suspend fun editGoal(
        sessionId: String,
        goalId: String,
        revision: Int,
        objective: String,
        maxRounds: Int? = null,
    ): GoalInfo? =
        GoalInfo.parse(
            repo.call(
                "goals/edit",
                obj(
                    "agentId" to sessionId,
                    "ref" to obj("id" to goalId, "revision" to revision),
                    "objective" to objective,
                    "maxRounds" to maxRounds?.takeIf { it > 0 },
                ),
            ),
        )

    suspend fun schedules(): List<ScheduleItem> =
        ScheduleItem.parseList(repo.call("schedule/catalog", JSONObject()))

    suspend fun runSchedule(id: String) =
        repo.call("schedule/run", req("id" to id))

    suspend fun editSchedule(
        id: String,
        title: String? = null,
        prompt: String? = null,
        enabled: Boolean? = null,
    ) = repo.call(
        "schedule/edit",
        req(
            "id" to id,
            "title" to title,
            "prompt" to prompt,
            "enabled" to enabled,
        ),
    )

    suspend fun deleteSchedule(id: String) =
        repo.call("schedule/delete", req("id" to id))

    suspend fun scheduleHistory(id: String): List<ScheduleRunRecord> =
        ScheduleRunRecord.parseList(repo.call("schedule/history", req("id" to id)))

    suspend fun translateReasoning(text: String, targetLang: String = "zh-CN"): String {
        val raw = repo.call(
            "cotTranslation/translate",
            obj("text" to text, "targetLang" to targetLang),
        )
        return when (raw) {
            is String -> raw
            is JSONObject -> raw.str("translation") ?: raw.str("translatedText") ?: raw.str("text").orEmpty()
            else -> ""
        }
    }

    suspend fun renderOfficeToPdf(sessionId: String, path: String): ByteArray? {
        val raw = runCatching {
            repo.call(
                "officeKit/render",
                obj(
                    "workspaceFileScopeId" to sessionId,
                    "path" to path,
                    "priority" to "foreground",
                ),
            )
        }.getOrElse {
            repo.call(
                "officeToPdf/render",
                obj("agentId" to sessionId, "workspaceFileScopeId" to sessionId, "path" to path),
            )
        }
        return decodePdfBytes(raw)
    }

    private fun decodePdfBytes(raw: Any?): ByteArray? {
        val field: Any? = when (raw) {
            is String -> raw
            is JSONObject -> raw.opt("data")?.takeUnless { it === JSONObject.NULL }
                ?: raw.opt("pdfBase64")?.takeUnless { it === JSONObject.NULL }
                ?: raw.opt("base64")?.takeUnless { it === JSONObject.NULL }
            else -> null
        }
        return when (field) {
            is String -> runCatching {
                val clean = field.substringAfter("base64,", field).trim()
                if (clean.isEmpty()) null else android.util.Base64.decode(clean, android.util.Base64.DEFAULT)
            }.getOrNull()?.takeIf { it.isNotEmpty() }
            is org.json.JSONArray -> runCatching {
                if (field.length() == 0) return null
                ByteArray(field.length()) { idx -> field.getInt(idx).toByte() }
            }.getOrNull()
            else -> null
        }
    }

    suspend fun killJob(sessionId: String, jobId: String) =
        repo.call("job/kill", req("sessionId" to sessionId, "jobId" to jobId))

    suspend fun restartMcp(name: String) =
        repo.call("mcpManager/restart", obj("name" to name))

    suspend fun devices(): List<LinkedDevice> =
        LinkedDevice.parseList(repo.call("deviceHub/list", JSONObject()))

    suspend fun logoutDevice(deviceId: String) =
        repo.call("deviceHub/requestLogout", obj("deviceId" to deviceId))

    // ---- Quotas (appAuth/*) -------------------------------------------------

    suspend fun subscriptionQuotas(): List<SubscriptionQuota> {
        val raw = repo.call("appAuth/list", JSONObject())
        val items = when (raw) {
            is JSONArray -> raw.objects()
            is JSONObject -> (raw.optJSONArray("subscriptions") ?: raw.optJSONArray("items")).objects()
            else -> emptyList()
        }
        val signedIn = items.mapNotNull { o ->
            val p = o.str("provider") ?: o.str("id") ?: return@mapNotNull null
            val ok = o.optBoolean("signedIn", true) || o.str("status") == "signed_in"
            if (ok) p else null
        }.ifEmpty { listOf("anthropic", "openai", "google") }

        val out = mutableListOf<SubscriptionQuota>()
        for (provider in signedIn.distinct()) {
            runCatching { repo.call("appAuth/usage", obj("provider" to provider)) }
                .getOrNull()
                ?.let { SubscriptionQuota.parse(provider, it) }
                ?.let { out += it }
        }
        return out
    }

    // ---- Token Ledger & Video Review (host-bridge local RPCs) ---------------

    suspend fun tokenLedgerSummary(
        view: String = "month",
        month: String? = null,
        refresh: Boolean = false,
    ): TokenLedgerResponse {
        val args = obj(
            "view" to view,
            "month" to month,
            "refresh" to if (refresh) true else null,
        )
        return TokenLedgerModel.parse(repo.call("tokenLedger/summary", args))
    }

    suspend fun listReviewVideos(
        workspacePath: String? = null,
        track: String? = null,
        limit: Int = 80,
    ): HostVideoCatalog {
        val args = obj(
            "workspacePath" to workspacePath,
            "track" to track,
            "limit" to limit,
        )
        return VideoReviewModel.parseHostVideoCatalog(repo.call("videoReview/videos", args))
    }

    // ---- Cross-Session Task Hub (dsh-relay via relay/*) ---------------------

    suspend fun relayTasks(includeDone: Boolean = false): RelaySnapshot =
        RelayModel.parseSnapshot(repo.call("relay/tasks", obj("includeDone" to includeDone)))

    suspend fun relayAddTask(
        title: String,
        project: String = "其他项目",
        bucket: String = "⚡ 立刻可做",
        context: String = "💻 电脑前",
        dueDate: String = "",
        nextAction: String = "",
        anchorPath: String = "",
    ): JSONObject? =
        repo.call(
            "relay/add",
            obj(
                "title" to title,
                "project" to project,
                "bucket" to bucket,
                "context" to context,
                "dueDate" to dueDate.ifBlank { null },
                "nextAction" to nextAction.ifBlank { null },
                "anchorPath" to anchorPath.ifBlank { null },
            ),
        ) as? JSONObject

    suspend fun relayUpdateTask(id: String, bucket: String): JSONObject? =
        repo.call("relay/update", obj("id" to id, "bucket" to bucket)) as? JSONObject

    suspend fun relayDoneTask(id: String): JSONObject? =
        repo.call("relay/done", obj("id" to id)) as? JSONObject

    suspend fun relayPostponeTask(id: String, days: Int = 2): JSONObject? =
        repo.call("relay/postpone", obj("id" to id, "days" to days)) as? JSONObject

    suspend fun relayResume(idOrProject: String): JSONObject? =
        repo.call("relay/resume", obj("idOrProject" to idOrProject)) as? JSONObject

    suspend fun relaySweep(days: Int = 10): RelaySweepReport =
        RelayModel.parseSweep(repo.call("relay/sweep", obj("days" to days)))

    suspend fun relaySyncKdocs(direction: String = "both"): JSONObject? =
        repo.call("relay/syncKdocs", obj("direction" to direction)) as? JSONObject

    suspend fun relayInitKdocs(): JSONObject? =
        repo.call("relay/kdocsInit", JSONObject()) as? JSONObject

    suspend fun relaySyncHa(): JSONObject? =
        repo.call("relay/syncHa", JSONObject()) as? JSONObject

    suspend fun relaySetupStatus(probeCli: Boolean = true): RelaySetupStatus =
        RelayModel.parseSetup(repo.call("relay/setupStatus", obj("probeCli" to probeCli)))

    suspend fun relaySaveConfig(
        hostName: String? = null,
        workspaceRootsText: String? = null,
        kdocsFileId: String? = null,
        kdocsUrl: String? = null,
    ): JSONObject? {
        val kdocsObj = if (kdocsFileId != null || kdocsUrl != null) {
            obj("fileId" to kdocsFileId, "url" to kdocsUrl, "sheetId" to 2)
        } else null
        return repo.call(
            "relay/setupConfig",
            obj(
                "hostName" to hostName,
                "workspaceRootsText" to workspaceRootsText,
                "kdocs" to kdocsObj,
            ),
        ) as? JSONObject
    }

    // ---- Remote Terminal (terminal/*) ---------------------------------------

    suspend fun listTerminals(sessionId: String): List<TerminalSession> =
        TerminalSession.parseList(repo.call("terminal/list", obj("sessionId" to sessionId)))

    suspend fun createTerminal(sessionId: String, id: String, cols: Int = 80, rows: Int = 24): TerminalSession {
        val raw = repo.call(
            "terminal/create",
            obj("agentId" to sessionId, "request" to obj("id" to id, "cols" to cols, "rows" to rows)),
        ) as? JSONObject
        return TerminalSession.parse(raw) ?: TerminalSession(id, "终端", "shell", false)
    }

    suspend fun writeTerminal(sessionId: String, terminalId: String, attachmentId: String, data: String) {
        repo.call(
            "terminal/write",
            obj("agentId" to sessionId, "id" to terminalId, "attachmentId" to attachmentId, "data" to data),
        )
    }

    suspend fun closeTerminal(sessionId: String, terminalId: String) {
        repo.call("terminal/close", obj("agentId" to sessionId, "id" to terminalId))
    }

    // ---- Host Settings (settings/* for dsh-suggest-ghost etc.) --------------

    suspend fun describeSettings(): Any? = repo.call("settings/describe", JSONObject())

    suspend fun mutateSettingsSet(
        namespace: String,
        path: List<String>,
        value: Any?,
        expectedRevision: Int? = null,
    ): JSONObject? {
        val op = obj(
            "op" to "set",
            "path" to JSONArray(path),
            "value" to value,
        )
        val args = obj(
            "namespace" to namespace,
            "ops" to JSONArray().put(op),
            "expectedRevision" to expectedRevision,
        )
        return repo.call("settings/mutate", args) as? JSONObject
    }

    suspend fun respond(clientId: String, eventId: String, outcome: JSONObject): Any {
        val raw = repo.call("\$events/result", obj("clientId" to clientId, "eventId" to eventId, "outcome" to outcome))
        return normalizeEventsResultReceipt(raw)
    }

    fun approve(allow: Boolean) = if (allow) obj("kind" to "result", "value" to "allowed-once") else obj("kind" to "result", "value" to "rejected")

    fun answers(answers: List<Triple<String, List<String>, String?>>) = obj(
        "kind" to "result",
        "value" to obj("answers" to JSONArray().apply {
            answers.forEach { (id, selected, custom) -> put(obj("id" to id, "selected" to JSONArray(selected), "custom" to custom)) }
        }),
    )

    fun declineQuestion() = obj("kind" to "rejected", "error" to obj("name" to "UserQuestionError", "message" to "declined"))

    companion object {
        /**
         * Rust `unwrap_gateway()` only returns normally when the DSH gateway envelope has
         * `ok: true` (any `ok: false` or malformed envelope throws). For `$events/result`,
         * DSH returns `{ ok: true, value: undefined }`, which unwraps to `null`.
         * Restore `{ ok: true }` so downstream receipt parsing reflects the gateway's explicit confirmation,
         * while passing any non-null payload through unchanged for strict inspection.
         */
        internal fun normalizeEventsResultReceipt(raw: Any?): Any =
            if (raw == null || raw === JSONObject.NULL) JSONObject().put("ok", true) else raw

        internal fun isMethodNotFoundError(err: Throwable): Boolean {
            val code = (err as? com.bslab.dshmuscle.PocketFailure)?.code?.lowercase().orEmpty()
            val msg = err.message?.lowercase().orEmpty()
            return code == "method_not_found" ||
                code == "not_found" ||
                code == "unknown_method" ||
                code == "unknown_endpoint" ||
                code == "unsupported_method" ||
                "method not found" in msg ||
                "unknown method" in msg ||
                "unknown endpoint" in msg ||
                "not found" in msg
        }

        internal fun isLegacyWorkspacePathRequiredError(err: Throwable): Boolean {
            val msg = err.message?.lowercase().orEmpty()
            return ("missing \"path\"" in msg || "missing 'path'" in msg || "missing path" in msg) ||
                ("unexpected \"location\"" in msg || "unexpected 'location'" in msg || "unexpected location" in msg)
        }

        internal fun isAbsoluteWorkspacePath(path: String): Boolean {
            if (path.isEmpty()) return false
            if (path.startsWith("/") || path.startsWith("\\\\")) return true
            return path.length >= 3 && path[0].isLetter() && path[1] == ':' && (path[2] == '\\' || path[2] == '/')
        }

        internal fun resolveWorkspaceLocationPath(path: String, rootDir: String?): String {
            val trimmed = path.trim()
            if (isAbsoluteWorkspacePath(trimmed)) return trimmed
            val root = rootDir?.trim().orEmpty()
            if (root.isEmpty()) return if (trimmed.isEmpty()) "." else trimmed
            val isPosix = root.startsWith("/")
            val sep = if (isPosix) "/" else "\\"
            val cleanRoot = if (root.length > 1) root.trimEnd('/', '\\') else root
            if (trimmed.isEmpty() || trimmed == ".") return cleanRoot
            val rel = trimmed.removePrefix("./").removePrefix(".\\")
            if (rel.isEmpty() || rel == ".") return cleanRoot
            val normalizedRel = if (isPosix) rel.replace('\\', '/') else rel.replace('/', '\\')
            return "$cleanRoot$sep${normalizedRel.trimStart('/', '\\')}"
        }

        internal suspend fun callWorkspaceFilesWithLocationFallback(
            call: suspend (String, JSONObject) -> Any?,
            endpoint: String,
            sessionId: String,
            path: String,
            rootDir: String? = null,
            extra: Map<String, Any?> = emptyMap(),
        ): Any? {
            val locationPath = resolveWorkspaceLocationPath(path, rootDir)
            val modernPayload = JSONObject()
                .put("workspaceFileScopeId", sessionId)
                .put("location", JSONObject().put("path", locationPath))
            extra.forEach { (k, v) -> if (v != null) modernPayload.put(k, v) }
            return try {
                call(endpoint, modernPayload)
            } catch (err: Throwable) {
                if (isLegacyWorkspacePathRequiredError(err)) {
                    val legacyPath = if (path.isBlank()) "." else path
                    val legacyPayload = JSONObject()
                        .put("workspaceFileScopeId", sessionId)
                        .put("path", legacyPath)
                    extra.forEach { (k, v) -> if (v != null) legacyPayload.put(k, v) }
                    call(endpoint, legacyPayload)
                } else {
                    throw err
                }
            }
        }

        internal suspend fun callHistoryPageWithFallback(
            call: suspend (String, JSONObject) -> Any?,
            sessionId: String,
            throughSeq: Long,
            beforeSeq: Long,
            maxMessages: Int,
        ): HistoryPage {
            val payload = JSONObject().put(
                "request",
                JSONObject()
                    .put("address", JSONObject().put("kind", "session").put("sessionId", sessionId))
                    .put("throughSeq", throughSeq)
                    .put("beforeSeq", beforeSeq)
                    .put("maxMessages", maxMessages),
            )
            val raw = try {
                call("session/events", payload)
            } catch (err: Throwable) {
                if (isMethodNotFoundError(err)) {
                    call("session/page", payload)
                } else {
                    throw err
                }
            } as? JSONObject
            return HistoryPage.parse(raw)
        }
    }
}
