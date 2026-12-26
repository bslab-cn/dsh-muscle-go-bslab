package com.bslab.dshmuscle.data

import org.json.JSONArray
import org.json.JSONObject

const val SUGGEST_GHOST_NAMESPACE = "suggest-ghost"

/** 32-bit FNV-1a hash matching `dsh-suggest-ghost`'s `hashText32`. */
fun ghostSuggestionHash32(text: String): Long {
    var hash = 2166136261L
    for (i in text.indices) {
        hash = hash xor text[i].code.toLong()
        hash = (hash * 16777619L) and 0xFFFFFFFFL
    }
    return hash and 0xFFFFFFFFL
}

data class GhostSuggestionItem(
    val sessionId: String,
    val text: String,
    val turn: Int? = null,
    val baseSeq: Int? = null,
    val pushRev: Int? = null,
    val isFinal: Boolean = true,
) {
    val key: String
        get() = "$sessionId:${pushRev ?: -1}:${turn ?: -1}:${baseSeq ?: -1}:${ghostSuggestionHash32(text)}"
}

data class GhostNamespaceSnapshot(
    val available: Boolean = false,
    val revision: Int? = null,
    val llmEnabled: Boolean = true,
    val suggestion: GhostSuggestionItem? = null,
)

private val newlineRe = Regex("""[\r\n]+""")

/** Parses the JSON payload stored in `suggest-ghost._push`. */
fun parseGhostSuggestionPush(rawPush: Any?): GhostSuggestionItem? {
    val map: JSONObject = when (rawPush) {
        is JSONObject -> rawPush
        is String -> {
            val trimmed = rawPush.trim()
            if (trimmed.isEmpty() || trimmed == "null") return null
            runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        }
        else -> return null
    }

    val sessionId = map.optString("suggestionSessionId").trim()
    val sug = map.optJSONObject("suggestion") ?: return null
    if (sessionId.isEmpty()) return null

    val rawText = sug.optString("text")
    val text = rawText.replace(newlineRe, " ").trim()
    if (text.isEmpty()) return null

    val isFinal = !sug.has("final") || sug.optBoolean("final", true)
    val pushRev = if (map.has("rev") && !map.isNull("rev")) map.optInt("rev") else null
    val turn = if (sug.has("turn") && !sug.isNull("turn")) sug.optInt("turn") else null
    val baseSeq = if (sug.has("baseSeq") && !sug.isNull("baseSeq")) sug.optInt("baseSeq") else null

    return GhostSuggestionItem(
        sessionId = sessionId,
        text = text,
        turn = turn,
        baseSeq = baseSeq,
        pushRev = pushRev,
        isFinal = isFinal,
    )
}

/**
 * Extracts `suggest-ghost` namespace info from `settings/describe` response.
 * Supports both `{ namespaces: { "suggest-ghost": { revision, value } } }` and
 * `{ namespaces: [ { namespace, revision, value } ] }` shapes.
 */
fun parseGhostNamespaceFromDescribe(raw: Any?): GhostNamespaceSnapshot {
    val root = raw as? JSONObject ?: return GhostNamespaceSnapshot()
    val nsObj = root.optJSONObject("namespaces")
    val view: JSONObject? = when {
        nsObj != null -> nsObj.optJSONObject(SUGGEST_GHOST_NAMESPACE)
        root.optJSONArray("namespaces") != null -> {
            val arr = root.optJSONArray("namespaces") ?: JSONArray()
            var found: JSONObject? = null
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                if (item.optString("namespace") == SUGGEST_GHOST_NAMESPACE || item.optString("id") == SUGGEST_GHOST_NAMESPACE) {
                    found = item
                    break
                }
            }
            found
        }
        else -> null
    }

    if (view == null) return GhostNamespaceSnapshot(available = false)
    val value = view.optJSONObject("value") ?: JSONObject()
    val llmEnabled = !value.has("llmEnabled") || value.optBoolean("llmEnabled", true)
    val revision = if (view.has("revision") && !view.isNull("revision")) view.optInt("revision") else null
    val suggestion = if (llmEnabled) parseGhostSuggestionPush(value.opt("_push")) else null
    return GhostNamespaceSnapshot(
        available = true,
        revision = revision,
        llmEnabled = llmEnabled,
        suggestion = suggestion,
    )
}
