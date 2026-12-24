package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.data.Json.num
import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

object Json {
    fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /** `optString` turns JSON null into "null"; this does not. */
    fun JSONObject?.str(key: String): String? =
        if (this == null || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    fun JSONObject?.num(key: String): Long? =
        if (this == null || !has(key) || isNull(key)) null else optLong(key)
}

data class Effort(val id: String, val name: String)

data class ModelInfo(
    val provider: String,
    val id: String,
    val name: String,
    val description: String?,
    val efforts: List<Effort>,
    val defaultEffort: String?,
)

data class ProviderGroup(val id: String, val name: String, val models: List<ModelInfo>)

data class ModelChoice(val provider: String, val model: String, val effort: String?) {
    companion object {
        fun parse(o: JSONObject?): ModelChoice? {
            val provider = o.str("provider") ?: return null
            val model = o.str("model") ?: return null
            return ModelChoice(provider, model, o.str("reasoningEffort"))
        }
    }
}

data class ModelCatalog(val groups: List<ProviderGroup>, val default: ModelChoice?) {
    fun find(choice: ModelChoice?): ModelInfo? =
        choice?.let { c -> groups.firstNotNullOfOrNull { g -> g.models.firstOrNull { it.provider == c.provider && it.id == c.model } } }

    companion object {
        fun parse(value: Any?): ModelCatalog {
            val map = value as? JSONObject ?: JSONObject()
            val groups = map.optJSONArray("groups").objects().map { g ->
                val pid = g.str("id").orEmpty()
                ProviderGroup(
                    pid,
                    g.str("name") ?: pid,
                    g.optJSONArray("models").objects().map { m ->
                        val reasoning = m.optJSONObject("reasoning")
                        ModelInfo(
                            provider = pid,
                            id = m.str("id").orEmpty(),
                            name = m.str("name") ?: m.str("id").orEmpty(),
                            description = m.str("description"),
                            efforts = reasoning?.optJSONArray("efforts").objects().map { e ->
                                Effort(e.str("id").orEmpty(), e.str("name") ?: e.str("id").orEmpty())
                            },
                            defaultEffort = reasoning.str("defaultEffort"),
                        )
                    },
                )
            }.filter { it.models.isNotEmpty() }
            return ModelCatalog(groups, ModelChoice.parse(map.optJSONObject("default")))
        }
    }
}

data class TodoItem(val content: String, val status: String)

data class ContextUsage(val used: Long, val window: Long) {
    val fraction: Float get() = if (window <= 0) 0f else (used.toFloat() / window).coerceIn(0f, 1f)
}

data class QueuedPromptItem(
    val id: String,
    val text: String,
    val target: String, // "next-turn" or "next-step"
)

data class AutoResumeItem(
    val sessionId: String,
    val status: String, // awaiting-decision, queued, resuming, resumed, failed
    val title: String?,
    val error: String?,
)

data class AutoResumeView(
    val previousRun: String,
    val selectionLimit: Int,
    val items: List<AutoResumeItem>,
) {
    val pending: List<AutoResumeItem> get() = items.filter { it.status == "awaiting-decision" }

    companion object {
        fun parse(o: JSONObject?): AutoResumeView? {
            if (o == null) return null
            val items = o.optJSONArray("items").objects().mapNotNull { m ->
                val sid = m.str("sessionId") ?: return@mapNotNull null
                AutoResumeItem(
                    sessionId = sid,
                    status = m.str("status") ?: "unknown",
                    title = m.str("title"),
                    error = m.str("error"),
                )
            }
            return AutoResumeView(
                previousRun = o.str("previousRun") ?: "settled",
                selectionLimit = o.optInt("selectionLimit", 5),
                items = items,
            )
        }
    }
}

data class SubagentEntry(
    val id: String,
    val mode: String, // "continuable", "one-shot", "external", "unknown"
    val label: String?,
    val name: String?,
) {
    val displayName: String get() = name?.takeIf { it.isNotBlank() } ?: label?.takeIf { it.isNotBlank() } ?: id.take(10)
    val continuable: Boolean get() = mode == "continuable" || mode == "unknown"
}

data class TeamMemberInfo(
    val id: String,
    val name: String,
    val lead: Boolean,
    val phase: String, // provisioning, active, failed
    val error: String?,
)

data class TeamTaskInfo(
    val id: String,
    val subject: String,
    val status: String, // pending, in_progress, completed
    val ownerName: String?,
    val ready: Boolean,
)

data class AgentTeamSnapshot(
    val enabled: Boolean?,
    val members: List<TeamMemberInfo> = emptyList(),
    val tasks: List<TeamTaskInfo> = emptyList(),
    val failure: String? = null,
) {
    val teammates: List<TeamMemberInfo> get() = members.filterNot { it.lead }
    val isEmpty: Boolean get() = teammates.isEmpty() && tasks.isEmpty()

    companion object {
        fun parse(o: JSONObject?): AgentTeamSnapshot? {
            if (o == null) return null
            val members = o.optJSONArray("members").objects().mapNotNull { m ->
                val id = m.str("id") ?: return@mapNotNull null
                TeamMemberInfo(
                    id = id,
                    name = m.str("name") ?: id,
                    lead = m.str("role") == "lead",
                    phase = m.str("phase") ?: "active",
                    error = m.str("error"),
                )
            }
            val tasks = o.optJSONArray("tasks").objects().mapNotNull { t ->
                val id = t.str("id") ?: return@mapNotNull null
                val status = t.str("status") ?: "pending"
                if (status == "deleted") return@mapNotNull null
                TeamTaskInfo(
                    id = id,
                    subject = t.str("subject") ?: id,
                    status = status,
                    ownerName = t.str("ownerName"),
                    ready = t.optBoolean("ready"),
                )
            }
            return AgentTeamSnapshot(
                enabled = if (o.has("enabled") && !o.isNull("enabled")) o.optBoolean("enabled") else null,
                members = members,
                tasks = tasks,
                failure = o.str("failure"),
            )
        }
    }
}

data class Projections(
    val title: String? = null,
    val nextModel: ModelChoice? = null,
    val permission: String? = null,
    val planMode: Boolean = false,
    val sandboxMode: String? = null,
    val agentPreset: String? = null,
    val context: ContextUsage? = null,
    val todos: List<TodoItem> = emptyList(),
    val queued: List<QueuedPromptItem> = emptyList(),
    val subagents: List<SubagentEntry> = emptyList(),
    val agentTeam: AgentTeamSnapshot? = null,
    val outputTokens: Long = 0,
    val uncachedInputTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val cacheWriteTokens: Long = 0,
    val inputTokens: Long = uncachedInputTokens + cacheReadTokens + cacheWriteTokens,
) {
    val effectivePermission: String?
        get() = sandboxMode?.takeIf { it.isNotBlank() } ?: permission?.takeIf { it.isNotBlank() }

    val cacheHitPercent: Int?
        get() = if (inputTokens > 0 && (cacheReadTokens > 0 || cacheWriteTokens > 0)) {
            ((cacheReadTokens * 100.0) / inputTokens).roundToInt().coerceIn(0, 100)
        } else {
            null
        }

    companion object {
        fun parse(o: JSONObject?): Projections {
            val v = o?.optJSONObject("values") ?: o ?: return Projections()
            val sel = v.optJSONObject("modelSelection")
            val pressure = v.optJSONObject("contextPressure")
            val tokens = v.optJSONObject("tokenUsage")
            val used = pressure.num("projectedTokens") ?: pressure.num("pressureTokens")
            val window = pressure.num("contextWindow")
            val inbox = v.optJSONObject("inbox")
            val planActive = v.optJSONObject("plan")?.optBoolean("active") == true
            val sandbox = v.str("sandbox") ?: v.optJSONObject("sandbox").str("mode")
            val queuedItems = listOf("next-step", "next-turn").flatMap { k ->
                inbox?.optJSONArray(k).objects().mapNotNull { m ->
                    val text = Text.of(m.optJSONArray("content")).trim()
                    if (text.isBlank()) return@mapNotNull null
                    val id = m.str("id") ?: m.str("itemId") ?: ""
                    QueuedPromptItem(id = id, text = text, target = k)
                }
            }
            val subagents = v.optJSONArray("subagentCatalog").objects().mapNotNull { s ->
                val id = s.str("id") ?: return@mapNotNull null
                SubagentEntry(
                    id = id,
                    mode = s.str("mode") ?: "unknown",
                    label = s.str("label"),
                    name = s.str("name"),
                )
            }
            val team = AgentTeamSnapshot.parse(v.optJSONObject("agentTeam"))
            val uncached = tokens.num("uncachedInputTokens")?.takeIf { it >= 0L }
                ?: tokens.num("inputTokens")?.takeIf { it >= 0L }
                ?: 0L
            val cacheRead = tokens.num("cacheReadTokens")?.takeIf { it >= 0L } ?: 0L
            val cacheWrite = tokens.num("cacheWriteTokens")?.takeIf { it >= 0L } ?: 0L
            val output = tokens.num("outputTokens")?.takeIf { it >= 0L } ?: 0L
            return Projections(
                title = v.str("title"),
                nextModel = ModelChoice.parse(sel?.optJSONObject("next")) ?: ModelChoice.parse(sel?.optJSONObject("lastUsed")),
                permission = v.optJSONObject("permissions").str("currentValue"),
                planMode = planActive,
                sandboxMode = sandbox,
                agentPreset = v.str("agentPreset"),
                context = if (used != null && window != null && window > 0) ContextUsage(used, window) else null,
                todos = v.optJSONArray("todos").objects().map { TodoItem(it.str("content").orEmpty(), it.str("status") ?: "pending") },
                queued = queuedItems,
                subagents = subagents,
                agentTeam = team,
                outputTokens = output,
                uncachedInputTokens = uncached,
                cacheReadTokens = cacheRead,
                cacheWriteTokens = cacheWrite,
                inputTokens = uncached + cacheRead + cacheWrite,
            )
        }
    }
}

data class Preset(val id: String, val name: String, val description: String?, val isDefault: Boolean)

data class SlashCommand(val name: String, val description: String?, val takesInput: Boolean)

data class PermissionPreset(val value: String, val name: String, val description: String?)

data class QuestionOption(val label: String, val description: String?)

data class Question(
    val id: String,
    val question: String,
    val header: String?,
    val detail: String?,
    val options: List<QuestionOption>,
    val multi: Boolean,
)

sealed interface HostRequest {
    val eventId: String
    val sessionId: String

    data class Approval(
        override val eventId: String,
        override val sessionId: String,
        val tool: String,
        val reason: String,
    ) : HostRequest

    data class Ask(
        override val eventId: String,
        override val sessionId: String,
        val questions: List<Question>,
    ) : HostRequest

    companion object {
        fun parse(frame: JSONObject): HostRequest? {
            val eventId = frame.str("eventId") ?: return null
            val agent = frame.str("agentId").orEmpty()
            val req = frame.optJSONObject("request") ?: JSONObject()
            return when (frame.str("event")) {
                "approval/request" -> {
                    val display = req.optJSONObject("displayReason")
                    Approval(
                        eventId, agent, req.str("toolName") ?: "tool",
                        display.str("zh") ?: display.str("zh-CN") ?: display.str("en") ?: req.str("reason")
                            ?: "允许执行 ${req.str("toolName") ?: "该操作"}？",
                    )
                }
                "user-questions/request" -> Ask(
                    eventId, agent,
                    req.optJSONArray("questions").objects().map { q ->
                        Question(
                            id = q.str("id").orEmpty(),
                            question = q.str("question").orEmpty(),
                            header = q.str("header"),
                            detail = q.str("detail"),
                            options = q.optJSONArray("options").objects().map { QuestionOption(it.str("label").orEmpty(), it.str("description")) },
                            multi = q.optBoolean("multiSelect"),
                        )
                    },
                )
                else -> null
            }
        }
    }
}

object Text {
    fun of(content: JSONArray?, type: String = "text"): String =
        content.objects().filter { it.optString("type") == type }.joinToString("") { it.optString("text") }
}

data class ScheduleRunRecord(
    val id: String,
    val scheduleId: String,
    val status: String,
    val startedAt: String?,
    val finishedAt: String?,
    val summary: String?,
    val error: String?,
) {
    val ok: Boolean get() = status.lowercase() in setOf("ok", "success", "succeeded", "completed", "done")

    companion object {
        fun parse(o: JSONObject?): ScheduleRunRecord? {
            if (o == null) return null
            val id = o.str("id") ?: o.str("runId") ?: o.str("startedAt") ?: return null
            return ScheduleRunRecord(
                id = id,
                scheduleId = o.str("scheduleId").orEmpty(),
                status = o.str("status") ?: o.str("outcome") ?: "unknown",
                startedAt = o.str("startedAt") ?: o.str("triggeredAt") ?: o.str("createdAt"),
                finishedAt = o.str("finishedAt") ?: o.str("completedAt"),
                summary = o.str("summary") ?: o.str("message"),
                error = o.str("error"),
            )
        }

        fun parseList(raw: Any?): List<ScheduleRunRecord> {
            val arr = when (raw) {
                is JSONArray -> raw
                is JSONObject -> raw.optJSONArray("items") ?: raw.optJSONArray("history") ?: raw.optJSONArray("runs")
                else -> null
            }
            return arr.objects().mapNotNull(::parse)
        }
    }
}
