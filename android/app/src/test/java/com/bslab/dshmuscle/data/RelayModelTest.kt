package com.bslab.dshmuscle.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayModelTest {
    @Test
    fun parseSnapshot_handlesMultiHostAndCounts() {
        val raw = JSONObject().apply {
            put("ok", true)
            put("installed", true)
            put("liveServer", true)
            put("hostName", "Home-PC")
            put("hosts", JSONArray(listOf("Home-PC", "Office-PC")))
            put("kdocsEnabled", true)
            put("kdocsUrl", "https://example.com/sheet")
            put("counts", JSONObject().apply {
                put("totalActive", 2)
                put("totalAll", 2)
                put("overdueCount", 1)
                put("today", "2027-01-05")
                put("byBucket", JSONObject().apply {
                    put("⚡ 立刻可做", 1)
                    put("📦 等待外部", 1)
                })
            })
            put("wip", JSONObject().apply {
                put("focusProjectCount", 1)
                put("limit", 3)
                put("overLimit", false)
            })
            put("tasks", JSONArray().apply {
                put(JSONObject().apply {
                    put("id", "rel_1")
                    put("title", "Finish enclosure")
                    put("bucket", "⚡ 立刻可做")
                    put("project", "HardwareLab")
                    put("context", "🛠️ 书房动手")
                    put("dueDate", "2027-01-04")
                    put("nextAction", "Print fit-test gauge")
                    put("anchorPath", "/dev/hardware-lab/GUIDE.md")
                    put("sourceHost", "Home-PC")
                })
                put(JSONObject().apply {
                    put("id", "rel_2")
                    put("title", "Review API PR")
                    put("bucket", "📦 等待外部")
                    put("project", "WorkApi")
                    put("dueDate", "2027-01-09")
                    put("sourceHost", "Office-PC")
                })
            })
        }

        val snap = RelayModel.parseSnapshot(raw)
        assertTrue(snap.installed)
        assertEquals("Home-PC", snap.hostName)
        assertEquals(listOf("Home-PC", "Office-PC"), snap.hosts)
        assertEquals(2, snap.tasks.size)
        assertEquals(1, snap.counts.overdueCount)
        assertTrue(RelayModel.isOverdue(snap.tasks[0], "2027-01-05"))
        assertFalse(RelayModel.isOverdue(snap.tasks[1], "2027-01-05"))
    }

    @Test
    fun matchWorkspace_prefersAnchorPrefixThenProjectName() {
        val ws1 = Workspace(id = "w1", title = "web", path = "/dev/web", sessionIds = emptyList())
        val ws2 = Workspace(id = "w2", title = "hardware-lab", path = "/dev/hardware-lab", sessionIds = emptyList())
        val task = RelayTask(
            id = "rel_1",
            title = "Test",
            bucket = "⚡ 立刻可做",
            project = "Unrelated",
            context = "💻 电脑前",
            priority = "P1 高",
            dueDate = "",
            nextAction = "Check guide",
            anchorPath = "/dev/hardware-lab/docs/NEXT.md",
            sourceHost = "Home-PC",
            sessionId = "",
        )
        val matched = RelayModel.matchWorkspace(task, listOf(ws1, ws2))
        assertNotNull(matched)
        assertEquals("w2", matched?.id)
        assertTrue(RelayModel.buildResumePrompt(task).contains("/dev/hardware-lab/docs/NEXT.md"))
    }
}
