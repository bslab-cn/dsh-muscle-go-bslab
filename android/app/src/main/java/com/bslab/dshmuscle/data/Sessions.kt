package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import org.json.JSONObject

data class SessionRow(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val running: Boolean,
    val cwd: String?,
    val preset: String?,
)

object Sessions {
    fun parse(value: Any?): List<SessionRow> =
        (value as? JSONObject)?.optJSONArray("items").objects()
            // Subagent children and untouched drafts only clutter a phone list.
            .filter { it.str("parentSessionId") == null && !it.optBoolean("blank") }
            .map(::row)
            .sortedByDescending { it.updatedAt }

    fun row(o: JSONObject): SessionRow {
        val values = o.optJSONObject("projections")?.optJSONObject("values")
        return SessionRow(
            id = o.optString("sessionId"),
            title = values.str("title") ?: "未命名会话",
            updatedAt = o.optLong("updatedAt"),
            running = o.optBoolean("running"),
            cwd = o.str("cwd"),
            preset = values.str("agentPreset"),
        )
    }
}
