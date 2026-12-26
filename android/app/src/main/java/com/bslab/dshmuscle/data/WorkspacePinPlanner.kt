package com.bslab.dshmuscle.data

/** A single host-level workspace reorder step (`workspace/insertBefore`). */
data class WorkspaceMove(val id: String, val beforeId: String?)

/** Plan produced by [WorkspacePinPlanner.computeOperation]. */
data class WorkspacePinPlan(
    val ok: Boolean,
    val pinnedIds: List<String>,
    val bottomIds: List<String>,
    val pinned: Boolean,
    val bottom: Boolean,
    val moves: List<WorkspaceMove>,
    val error: String? = null,
)

/**
 * Pure three-section workspace ordering planner aligned with desktop `dsh-finder-reveal`:
 * 1) top pinned section (`pinnedIds` order)
 * 2) middle normal section (relative order from `items`)
 * 3) bottom archived/sunk section (`bottomIds` order)
 */
object WorkspacePinPlanner {

    fun orderWorkspaces(
        items: List<Workspace>,
        pinnedIds: List<String>,
        bottomIds: List<String>,
    ): List<Workspace> {
        if (items.isEmpty()) return emptyList()
        val byId = LinkedHashMap<String, Workspace>(items.size)
        for (item in items) {
            byId.putIfAbsent(item.id, item)
        }
        val pinnedList = ArrayList<Workspace>()
        val pinnedSet = HashSet<String>()
        for (id in pinnedIds) {
            val ws = byId[id] ?: continue
            if (pinnedSet.add(id)) pinnedList.add(ws)
        }
        val bottomList = ArrayList<Workspace>()
        val bottomSet = HashSet<String>()
        for (id in bottomIds) {
            if (id in pinnedSet) continue
            val ws = byId[id] ?: continue
            if (bottomSet.add(id)) bottomList.add(ws)
        }
        val middleList = items.filter { it.id !in pinnedSet && it.id !in bottomSet }
        return pinnedList + middleList + bottomList
    }

    /**
     * Computes a minimal sequence of `insertBefore(id, beforeId)` moves so that
     * `pinnedIds` sit at the front and `bottomIds` sit at the back without
     * disturbing the relative order of middle (normal) workspaces.
     */
    fun computeReconcileMoves(
        currentOrder: List<String>,
        pinnedIds: List<String>,
        bottomIds: List<String>,
    ): List<WorkspaceMove> {
        val order = currentOrder.distinct().toMutableList()
        if (order.isEmpty()) return emptyList()
        val present = order.toSet()

        val validPinned = pinnedIds.distinct().filter { it in present }
        val pinnedSet = validPinned.toSet()
        val validBottom = bottomIds.distinct().filter { it in present && it !in pinnedSet }

        val moves = mutableListOf<WorkspaceMove>()

        // 1) Bring pinned items to the front in exact `validPinned` order.
        for (i in validPinned.indices) {
            val id = validPinned[i]
            val currentAtSlot = order.getOrNull(i)
            if (currentAtSlot != id) {
                moves.add(WorkspaceMove(id, currentAtSlot))
                applyInsertBefore(order, id, currentAtSlot)
            }
        }

        // 2) Push bottom items to the back in exact `validBottom` order (right-to-left).
        for (i in validBottom.lastIndex downTo 0) {
            val id = validBottom[i]
            val anchorId = if (i == validBottom.lastIndex) null else validBottom[i + 1]
            val alreadyInPlace = if (anchorId == null) {
                order.lastOrNull() == id
            } else {
                val idx = order.indexOf(id)
                val anchorIdx = order.indexOf(anchorId)
                idx >= 0 && idx + 1 == anchorIdx
            }
            if (!alreadyInPlace) {
                moves.add(WorkspaceMove(id, anchorId))
                applyInsertBefore(order, id, anchorId)
            }
        }

        return moves
    }

    fun computeOperation(
        currentOrder: List<String>,
        pinnedIds: List<String>,
        bottomIds: List<String>,
        targetId: String,
        action: String,
    ): WorkspacePinPlan {
        val order = currentOrder.distinct()
        val present = order.toSet()
        val validPinned = pinnedIds.distinct().filter { it in present }
        val pinnedSet = validPinned.toSet()
        val validBottom = bottomIds.distinct().filter { it in present && it !in pinnedSet }
        val isPinned = targetId in pinnedSet
        val isBottom = targetId in validBottom

        if (targetId !in present) {
            return WorkspacePinPlan(
                ok = false,
                pinnedIds = validPinned,
                bottomIds = validBottom,
                pinned = isPinned,
                bottom = isBottom,
                moves = emptyList(),
                error = "找不到目标工作区",
            )
        }

        val effectiveAction = when (action) {
            "toggle" -> if (isPinned) "unpin" else "pin"
            "toggle-archive" -> if (isBottom) "unarchive" else "archive"
            else -> action
        }

        return when (effectiveAction) {
            "pin", "move-top" -> {
                val nextPinned = listOf(targetId) + validPinned.filterNot { it == targetId }
                val nextBottom = validBottom.filterNot { it == targetId }
                val moves = computeReconcileMoves(order, nextPinned, nextBottom)
                WorkspacePinPlan(
                    ok = true,
                    pinnedIds = nextPinned,
                    bottomIds = nextBottom,
                    pinned = true,
                    bottom = false,
                    moves = moves,
                )
            }
            "archive", "move-bottom" -> {
                val nextPinned = validPinned.filterNot { it == targetId }
                val nextBottom = validBottom.filterNot { it == targetId } + targetId
                val moves = computeReconcileMoves(order, nextPinned, nextBottom)
                WorkspacePinPlan(
                    ok = true,
                    pinnedIds = nextPinned,
                    bottomIds = nextBottom,
                    pinned = false,
                    bottom = true,
                    moves = moves,
                )
            }
            "unpin", "unarchive" -> {
                val nextPinned = validPinned.filterNot { it == targetId }
                val nextBottom = validBottom.filterNot { it == targetId }
                val nextPinnedSet = nextPinned.toSet()
                val nextBottomSet = nextBottom.toSet()

                val moves = computeReconcileMoves(order, nextPinned, nextBottom).toMutableList()
                val simOrder = order.toMutableList()
                for (move in moves) {
                    applyInsertBefore(simOrder, move.id, move.beforeId)
                }

                // Place target immediately below pinned section (first normal item, else first bottom item, else end).
                val anchorId = simOrder.firstOrNull { it != targetId && it !in nextPinnedSet && it !in nextBottomSet }
                    ?: simOrder.firstOrNull { it != targetId && it in nextBottomSet }

                val alreadyInPlace = if (anchorId == null) {
                    simOrder.lastOrNull() == targetId
                } else {
                    val idx = simOrder.indexOf(targetId)
                    val anchorIdx = simOrder.indexOf(anchorId)
                    idx >= 0 && idx + 1 == anchorIdx
                }
                if (!alreadyInPlace) {
                    moves.add(WorkspaceMove(targetId, anchorId))
                }

                WorkspacePinPlan(
                    ok = true,
                    pinnedIds = nextPinned,
                    bottomIds = nextBottom,
                    pinned = false,
                    bottom = false,
                    moves = moves,
                )
            }
            else -> WorkspacePinPlan(
                ok = false,
                pinnedIds = validPinned,
                bottomIds = validBottom,
                pinned = isPinned,
                bottom = isBottom,
                moves = emptyList(),
                error = "不支持的工作区排序操作：$action",
            )
        }
    }

    internal fun applyInsertBefore(order: MutableList<String>, id: String, beforeId: String?) {
        val from = order.indexOf(id)
        if (from < 0) return
        order.removeAt(from)
        if (beforeId == null) {
            order.add(id)
        } else {
            val to = order.indexOf(beforeId)
            if (to < 0) order.add(id) else order.add(to, id)
        }
    }
}
