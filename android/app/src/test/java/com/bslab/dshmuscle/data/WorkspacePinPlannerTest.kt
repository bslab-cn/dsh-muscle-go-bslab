package com.bslab.dshmuscle.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspacePinPlannerTest {

    private fun ws(id: String, title: String = id) = Workspace(
        id = id,
        path = "/work/$id",
        title = title,
        sessionIds = emptyList(),
    )

    private fun applyMoves(start: List<String>, moves: List<WorkspaceMove>): List<String> {
        val list = start.toMutableList()
        for (move in moves) {
            WorkspacePinPlanner.applyInsertBefore(list, move.id, move.beforeId)
        }
        return list
    }

    @Test
    fun pinSingleAndMultiple_newestPinFirst() {
        val order = listOf("a", "b", "c", "d")
        val plan1 = WorkspacePinPlanner.computeOperation(order, emptyList(), emptyList(), "c", "pin")
        assertTrue(plan1.ok)
        assertTrue(plan1.pinned)
        assertFalse(plan1.bottom)
        assertEquals(listOf("c"), plan1.pinnedIds)
        assertEquals(emptyList<String>(), plan1.bottomIds)
        assertEquals(listOf("c", "a", "b", "d"), applyMoves(order, plan1.moves))

        val orderAfter1 = applyMoves(order, plan1.moves)
        val plan2 = WorkspacePinPlanner.computeOperation(orderAfter1, plan1.pinnedIds, plan1.bottomIds, "d", "pin")
        assertTrue(plan2.ok)
        assertEquals(listOf("d", "c"), plan2.pinnedIds)
        assertEquals(listOf("d", "c", "a", "b"), applyMoves(orderAfter1, plan2.moves))
    }

    @Test
    fun moveTop_promotesSecondPinnedToFirst() {
        val order = listOf("p1", "p2", "m1", "m2")
        val plan = WorkspacePinPlanner.computeOperation(order, listOf("p1", "p2"), emptyList(), "p2", "move-top")
        assertTrue(plan.ok)
        assertTrue(plan.pinned)
        assertEquals(listOf("p2", "p1"), plan.pinnedIds)
        assertEquals(listOf("p2", "p1", "m1", "m2"), applyMoves(order, plan.moves))
    }

    @Test
    fun unpin_placesImmediatelyBelowRemainingPins() {
        val order = listOf("p1", "p2", "m1", "m2", "b1")
        val plan = WorkspacePinPlanner.computeOperation(order, listOf("p1", "p2"), listOf("b1"), "p1", "unpin")
        assertTrue(plan.ok)
        assertFalse(plan.pinned)
        assertFalse(plan.bottom)
        assertEquals(listOf("p2"), plan.pinnedIds)
        assertEquals(listOf("b1"), plan.bottomIds)
        assertEquals(listOf("p2", "p1", "m1", "m2", "b1"), applyMoves(order, plan.moves))
        // Reconciling p2 before p1 already places p1 at normal slot 0, so only 1 move is needed.
        assertEquals(1, plan.moves.size)
    }

    @Test
    fun archiveMoveBottomAndCrossSectionSwitch() {
        val order = listOf("p1", "m1", "m2", "b1")

        // Archive normal workspace -> sinks to the very end
        val planArchive = WorkspacePinPlanner.computeOperation(order, listOf("p1"), listOf("b1"), "m1", "archive")
        assertTrue(planArchive.ok)
        assertFalse(planArchive.pinned)
        assertTrue(planArchive.bottom)
        assertEquals(listOf("p1"), planArchive.pinnedIds)
        assertEquals(listOf("b1", "m1"), planArchive.bottomIds)
        assertEquals(listOf("p1", "m2", "b1", "m1"), applyMoves(order, planArchive.moves))

        // Move earlier bottom workspace to very bottom
        val order2 = applyMoves(order, planArchive.moves)
        val planMoveBottom = WorkspacePinPlanner.computeOperation(order2, planArchive.pinnedIds, planArchive.bottomIds, "b1", "move-bottom")
        assertTrue(planMoveBottom.ok)
        assertEquals(listOf("m1", "b1"), planMoveBottom.bottomIds)
        assertEquals(listOf("p1", "m2", "m1", "b1"), applyMoves(order2, planMoveBottom.moves))

        // Switch directly from pinned to bottom
        val order3 = applyMoves(order2, planMoveBottom.moves)
        val planPinToBottom = WorkspacePinPlanner.computeOperation(order3, listOf("p1"), listOf("m1", "b1"), "p1", "archive")
        assertTrue(planPinToBottom.ok)
        assertFalse(planPinToBottom.pinned)
        assertTrue(planPinToBottom.bottom)
        assertEquals(emptyList<String>(), planPinToBottom.pinnedIds)
        assertEquals(listOf("m1", "b1", "p1"), planPinToBottom.bottomIds)
        assertEquals(listOf("m2", "m1", "b1", "p1"), applyMoves(order3, planPinToBottom.moves))

        // Switch directly from bottom to pinned
        val order4 = applyMoves(order3, planPinToBottom.moves)
        val planBottomToPin = WorkspacePinPlanner.computeOperation(order4, emptyList(), listOf("m1", "b1", "p1"), "b1", "pin")
        assertTrue(planBottomToPin.ok)
        assertTrue(planBottomToPin.pinned)
        assertFalse(planBottomToPin.bottom)
        assertEquals(listOf("b1"), planBottomToPin.pinnedIds)
        assertEquals(listOf("m1", "p1"), planBottomToPin.bottomIds)
        assertEquals(listOf("b1", "m2", "m1", "p1"), applyMoves(order4, planBottomToPin.moves))
    }

    @Test
    fun unarchive_restoresImmediatelyAfterPinnedSection() {
        val order = listOf("p1", "p2", "m1", "m2", "b1", "b2")
        val plan = WorkspacePinPlanner.computeOperation(order, listOf("p1", "p2"), listOf("b1", "b2"), "b2", "unarchive")
        assertTrue(plan.ok)
        assertFalse(plan.pinned)
        assertFalse(plan.bottom)
        assertEquals(listOf("p1", "p2"), plan.pinnedIds)
        assertEquals(listOf("b1"), plan.bottomIds)
        assertEquals(listOf("p1", "p2", "b2", "m1", "m2", "b1"), applyMoves(order, plan.moves))
    }

    @Test
    fun computeReconcileMoves_preservesMiddleOrderAfterNewWorkspaceInsertedAtHead() {
        val currentOrder = listOf("newWs", "p1", "p2", "m1", "m2", "b1", "b2")
        val moves = WorkspacePinPlanner.computeReconcileMoves(
            currentOrder = currentOrder,
            pinnedIds = listOf("p1", "p2"),
            bottomIds = listOf("b1", "b2"),
        )
        assertEquals(listOf("p1", "p2", "newWs", "m1", "m2", "b1", "b2"), applyMoves(currentOrder, moves))
        assertEquals(2, moves.size)

        // When already reconciled, zero moves are emitted.
        val reconciled = applyMoves(currentOrder, moves)
        assertTrue(WorkspacePinPlanner.computeReconcileMoves(reconciled, listOf("p1", "p2"), listOf("b1", "b2")).isEmpty())

        // Ordering helper agrees with reconciled output.
        val ordered = WorkspacePinPlanner.orderWorkspaces(
            items = currentOrder.map { ws(it) },
            pinnedIds = listOf("p1", "p2", "missingPin"),
            bottomIds = listOf("b1", "b2", "p1", "missingBottom"),
        )
        assertEquals(listOf("p1", "p2", "newWs", "m1", "m2", "b1", "b2"), ordered.map { it.id })
    }

    @Test
    fun workspaceStateApply_preservesAndCleansPinAndBottomLists() {
        val initial = WorkspaceState(
            items = listOf(ws("a"), ws("b"), ws("c")),
            pinnedWorkspaces = listOf("b"),
            bottomWorkspaces = listOf("c"),
            loaded = false,
        )

        val baselineFrame = JSONObject()
            .put("type", "baseline")
            .put(
                "value",
                JSONObject()
                    .put(
                        "items",
                        JSONArray()
                            .put(JSONObject().put("workspaceId", "a").put("path", "/a").put("title", "A"))
                            .put(JSONObject().put("workspaceId", "b").put("path", "/b").put("title", "B"))
                            .put(JSONObject().put("workspaceId", "c").put("path", "/c").put("title", "C")),
                    )
                    .put("archivedSessionIds", JSONArray().put("s1"))
                    .put("pinnedSessionIds", JSONArray().put("s2")),
            )

        val afterBaseline = initial.apply(baselineFrame)
        assertTrue(afterBaseline.loaded)
        assertEquals(listOf("b"), afterBaseline.pinnedWorkspaces)
        assertEquals(listOf("c"), afterBaseline.bottomWorkspaces)
        assertEquals(listOf("b", "a", "c"), afterBaseline.orderedItems.map { it.id })

        val orderFrame = JSONObject()
            .put("type", "order")
            .put("workspaceIds", JSONArray().put("c").put("a").put("b"))
        val afterOrder = afterBaseline.apply(orderFrame)
        assertEquals(listOf("b"), afterOrder.pinnedWorkspaces)
        assertEquals(listOf("c"), afterOrder.bottomWorkspaces)
        assertEquals(listOf("b", "a", "c"), afterOrder.orderedItems.map { it.id })

        val removeFrame = JSONObject()
            .put("type", "remove")
            .put("workspaceId", "b")
        val afterRemove = afterOrder.apply(removeFrame)
        assertEquals(emptyList<String>(), afterRemove.pinnedWorkspaces)
        assertEquals(listOf("c"), afterRemove.bottomWorkspaces)
        assertEquals(listOf("a", "c"), afterRemove.orderedItems.map { it.id })
    }
}
