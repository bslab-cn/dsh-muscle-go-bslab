package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import org.json.JSONObject

enum class FileChangeKind(val label: String) {
    Created("新建"),
    Modified("修改"),
    Patched("补丁"),
    Deleted("删除"),
}

data class DiffHunk(
    val oldText: String,
    val newText: String,
)

data class SessionFileChange(
    val path: String,
    val kind: FileChangeKind,
    val editCount: Int,
    val hunks: List<DiffHunk>,
    val patchPreview: String? = null,
    val failed: Boolean = false,
) {
    val fileName: String get() = path.substringAfterLast('/').ifBlank { path }
    val dirPath: String get() = path.substringBeforeLast('/', "")
}

data class SessionChangesSummary(
    val files: List<SessionFileChange>,
    val deliverables: List<ChatItem.Deliverable>,
) {
    val totalCount: Int get() = files.size + deliverables.size
    val isEmpty: Boolean get() = files.isEmpty() && deliverables.isEmpty()
}

private val FILE_EDIT_TOOLS = setOf(
    "edit_file", "write_file", "replace_file_content", "multi_replace_file_content",
    "write_to_file", "create_file", "apply_patch", "patch_file", "str_replace",
    "edit", "write", "delete_file", "remove_file",
)

private val FILE_EDIT_NAME_HINTS = listOf(
    "edit", "write", "patch", "create", "replace", "delete", "remove",
)

private fun mayEditFileByName(name: String): Boolean {
    if (name == "agy_tool" || name.endsWith("omni_tool")) return true
    val lower = name.lowercase()
    return FILE_EDIT_NAME_HINTS.any { lower.contains(it) }
}

/**
 * Aggregates all workspace file edits and deliverables produced during the
 * current session so users can review every touched file and its red/green diff
 * in one place.
 */
fun extractSessionChanges(rows: List<ChatItem>): SessionChangesSummary {
    val byPath = linkedMapOf<String, MutableChange>()
    val deliverables = mutableListOf<ChatItem.Deliverable>()

    for (row in rows) {
        when (row) {
            is ChatItem.Deliverable -> {
                if (deliverables.none { it.path == row.path }) deliverables += row
            }
            is ChatItem.Tool -> {
                if (!mayEditFileByName(row.name)) continue
                val (toolName, args) = unwrapToolPayload(row.name, row.arguments)
                val lower = toolName.lowercase()
                if (lower !in FILE_EDIT_TOOLS && !lower.contains("edit") && !lower.contains("write") && !lower.contains("patch")) {
                    continue
                }
                if (lower.contains("read") || lower.contains("list") || lower.contains("search")) continue

                val path = args.str("Path")
                    ?: args.str("TargetFile")
                    ?: args.str("path")
                    ?: args.str("file_path")
                    ?: args.str("filePath")
                    ?: args.str("file")
                    ?: continue

                val kind = when {
                    lower.contains("delete") || lower.contains("remove") -> FileChangeKind.Deleted
                    lower.contains("patch") -> FileChangeKind.Patched
                    lower.contains("write") || lower.contains("create") -> {
                        if (byPath.containsKey(path)) FileChangeKind.Modified else FileChangeKind.Created
                    }
                    else -> FileChangeKind.Modified
                }

                val entry = byPath.getOrPut(path) { MutableChange(path, kind) }
                entry.editCount += 1
                if (kind == FileChangeKind.Deleted) entry.kind = FileChangeKind.Deleted
                if (row.failed) entry.failed = true

                // Extract single Target/Replacement or old_string/new_string
                val oldSingle = args.str("Target")
                    ?: args.str("TargetContent")
                    ?: args.str("old_string")
                    ?: args.str("old_str")
                    ?: args.str("oldText")
                val newSingle = args.str("Replacement")
                    ?: args.str("ReplacementContent")
                    ?: args.str("new_string")
                    ?: args.str("new_str")
                    ?: args.str("newText")
                if (oldSingle != null || newSingle != null) {
                    entry.hunks += DiffHunk(oldSingle.orEmpty(), newSingle.orEmpty())
                }

                // Extract Edits[] or ReplacementChunks[]
                val edits = args.optJSONArray("Edits") ?: args.optJSONArray("ReplacementChunks") ?: args.optJSONArray("edits")
                edits.objects().forEach { e ->
                    val o = e.str("Target") ?: e.str("TargetContent") ?: e.str("old_string") ?: ""
                    val n = e.str("Replacement") ?: e.str("ReplacementContent") ?: e.str("new_string") ?: ""
                    if (o.isNotEmpty() || n.isNotEmpty()) entry.hunks += DiffHunk(o, n)
                }

                // New file content or patch text
                val content = args.str("Content") ?: args.str("CodeContent") ?: args.str("content")
                if (content != null && entry.hunks.isEmpty()) {
                    entry.hunks += DiffHunk("", content.take(3000))
                }
                val patch = args.str("patch") ?: args.str("diff")
                if (patch != null) {
                    entry.patchPreview = patch.take(4000)
                }
            }
            else -> Unit
        }
    }

    return SessionChangesSummary(
        files = byPath.values.map {
            SessionFileChange(
                path = it.path,
                kind = it.kind,
                editCount = it.editCount,
                hunks = it.hunks.toList(),
                patchPreview = it.patchPreview,
                failed = it.failed,
            )
        },
        deliverables = deliverables,
    )
}

private class MutableChange(
    val path: String,
    var kind: FileChangeKind,
    var editCount: Int = 0,
    val hunks: MutableList<DiffHunk> = mutableListOf(),
    var patchPreview: String? = null,
    var failed: Boolean = false,
)

private fun unwrapToolPayload(rawName: String, rawArgs: String): Pair<String, JSONObject> {
    val parsed = runCatching { JSONObject(rawArgs) }.getOrNull() ?: JSONObject()
    if (rawName == "agy_tool" || rawName.endsWith("omni_tool")) {
        val innerName = parsed.str("tool") ?: parsed.str("name") ?: rawName
        val innerArgs = parsed.optJSONObject("input")
            ?: parsed.optJSONObject("args")
            ?: parsed.optJSONObject("arguments")
            ?: parsed.str("input")?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: parsed.str("args")?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: parsed
        return innerName to innerArgs
    }
    return rawName to parsed
}
