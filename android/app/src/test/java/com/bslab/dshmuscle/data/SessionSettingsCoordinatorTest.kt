package com.bslab.dshmuscle.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionSettingsCoordinatorTest {
    @Test
    fun explicitWorkspaceWriteIsNeverSkippedOnNewSession() = runBlocking {
        val commands = mutableListOf<String>()
        var refreshed = 0
        val coord = SessionSettingsCoordinator(
            executeCommand = { _, line -> commands += line; "ok" },
            selectModelRpc = { _, _ -> },
            refreshProjections = { refreshed++ },
        )

        assertEquals("workspace-write", coord.resolveInitialPermission("workspace-write", defaultFullAccess = true))
        assertEquals("danger-full-access", coord.resolveInitialPermission(null, defaultFullAccess = true))
        assertNull(coord.resolveInitialPermission(null, defaultFullAccess = false))

        assertTrue(coord.applyInitialPermission("s1", "workspace-write", defaultFullAccess = true))
        assertFalse(coord.applyInitialPermission("s1", null, defaultFullAccess = false))
        assertEquals(listOf("/permission workspace-write"), commands)
        assertEquals(0, refreshed)
    }

    @Test
    fun permissionPlanAndModelMutationsUseRealCommandsAndRefresh() = runBlocking {
        val commands = mutableListOf<String>()
        val selected = mutableListOf<ModelChoice>()
        var refreshed = 0
        val coord = SessionSettingsCoordinator(
            executeCommand = { _, line -> commands += line; "ok" },
            selectModelRpc = { _, c -> selected += c },
            refreshProjections = { refreshed++ },
        )

        assertEquals("权限模式：完全访问", coord.applyPermissionMode("s1", "danger-full-access"))
        assertEquals("已开启 Plan 先规划模式", coord.togglePlanMode("s1", currentlyActive = false))
        assertEquals("已退出 Plan 模式", coord.togglePlanMode("s1", currentlyActive = true))
        assertEquals("已切换到 gemini-4-carbon", coord.selectModel("s1", ModelChoice("antigravity", "gemini-4-carbon", "high"), null))

        assertEquals(
            listOf("/permission danger-full-access", "/plan", "/plan off"),
            commands,
        )
        assertEquals(1, selected.size)
        assertEquals(4, refreshed)
    }
}
