package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import org.json.JSONArray
import org.json.JSONObject

/** A registered folder on the computer; sessions created with its id are grouped under it. */
data class Workspace(val id: String, val path: String, val title: String, val sessionIds: List<String>) {
    companion object {
        fun parse(o: JSONObject?): Workspace? {
            val id = o.str("workspaceId") ?: return null
            val path = o.str("path").orEmpty()
            return Workspace(id, path, o.str("title") ?: path.substringAfterLast('/'), o?.optJSONArray("sessionIds").strings())
        }
    }
}

/** The `workspace/follow` view: registry order, archive set and pin set. */
data class WorkspaceState(
    val items: List<Workspace> = emptyList(),
    val archived: Set<String> = emptySet(),
    val pinned: List<String> = emptyList(),
    val loaded: Boolean = false,
    val pinnedWorkspaces: List<String> = emptyList(),
    val bottomWorkspaces: List<String> = emptyList(),
) {
    val orderedItems: List<Workspace>
        get() = WorkspacePinPlanner.orderWorkspaces(items, pinnedWorkspaces, bottomWorkspaces)

    fun owner(sessionId: String): Workspace? = items.firstOrNull { sessionId in it.sessionIds }

    /** Applies one stream frame; a baseline replaces everything before it. */
    fun apply(frame: JSONObject): WorkspaceState = when (frame.optString("type")) {
        "baseline", "replace" -> frame.optJSONObject("value").let { v ->
            copy(
                items = v?.optJSONArray("items").objects().mapNotNull(Workspace::parse),
                archived = v?.optJSONArray("archivedSessionIds").strings().toSet(),
                pinned = v?.optJSONArray("pinnedSessionIds").strings(),
                loaded = true,
            )
        }
        "upsert" -> Workspace.parse(frame.optJSONObject("workspace"))?.let { w ->
            // A new workspace joins at the front of the registry order.
            if (items.any { it.id == w.id }) copy(items = items.map { if (it.id == w.id) w else it }) else copy(items = listOf(w) + items)
        } ?: this
        "remove" -> {
            val removedId = frame.optString("workspaceId")
            copy(
                items = items.filterNot { it.id == removedId },
                pinnedWorkspaces = pinnedWorkspaces.filterNot { it == removedId },
                bottomWorkspaces = bottomWorkspaces.filterNot { it == removedId },
            )
        }
        "order" -> {
            val order = frame.optJSONArray("workspaceIds").strings()
            copy(items = items.sortedBy { order.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } })
        }
        "archived" -> copy(archived = frame.optJSONArray("archivedSessionIds").strings().toSet())
        "pinned" -> copy(pinned = frame.optJSONArray("pinnedSessionIds").strings())
        else -> this
    }
}

data class DirEntry(val name: String, val path: String, val hidden: Boolean)

/** One `directoryPicker/list` level on the computer. */
data class DirLevel(
    val path: String,
    val home: String,
    val crumbs: List<DirEntry>,
    val entries: List<DirEntry>,
    val truncated: Boolean,
    val canCreate: Boolean,
) {
    val name: String get() = crumbs.lastOrNull()?.name ?: path
    val parent: DirEntry? get() = crumbs.getOrNull(crumbs.size - 2)

    companion object {
        fun parse(o: JSONObject?): DirLevel {
            fun entry(e: JSONObject) = DirEntry(e.str("name").orEmpty(), e.str("path").orEmpty(), e.optBoolean("hidden"))
            val path = o.str("path").orEmpty()
            val crumbs = o?.optJSONArray("crumbs").objects().map(::entry)
            return DirLevel(
                path = path,
                home = o.str("home").orEmpty(),
                crumbs = crumbs.ifEmpty { if (path.isEmpty()) emptyList() else listOf(DirEntry(path, path, false)) },
                entries = o?.optJSONArray("entries").objects().map(::entry),
                truncated = o?.optBoolean("truncated") == true,
                canCreate = o?.optBoolean("canCreateDirectory") == true,
            )
        }
    }
}

fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotEmpty() } }
