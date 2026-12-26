package com.bslab.dshmuscle.data

/**
 * Single source of truth for session-level settings mutations (initial permission on new
 * sessions, runtime permission switching, Plan mode toggle, and model selection).
 * Guarantees every caller uses DSH's real `/permission` and `/plan` commands consistently.
 */
class SessionSettingsCoordinator(
    private val executeCommand: suspend (sessionId: String, line: String) -> String?,
    private val selectModelRpc: suspend (sessionId: String, choice: ModelChoice) -> Unit,
    private val refreshProjections: suspend (sessionId: String) -> Unit,
) {
    fun resolveInitialPermission(explicitMode: String?, defaultFullAccess: Boolean): String? {
        val explicit = explicitMode?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit != null) return explicit
        return if (defaultFullAccess) "danger-full-access" else null
    }

    fun formatPermissionLabel(mode: String, presets: List<PermissionPreset> = emptyList()): String =
        when (mode) {
            "read-only" -> "只读沙箱"
            "workspace-write" -> "工作区可写"
            "danger-full-access" -> "完全访问"
            else -> presets.firstOrNull { it.value == mode }?.let {
                TextLocalization.localizePermissionPreset(it.value, it.name, it.description).first
            } ?: mode
        }

    suspend fun applyInitialPermission(
        sessionId: String,
        explicitMode: String?,
        defaultFullAccess: Boolean,
    ): Boolean {
        val target = resolveInitialPermission(explicitMode, defaultFullAccess) ?: return false
        runCatching { executeCommand(sessionId, "/permission $target") }
        return true
    }

    suspend fun selectModel(sessionId: String, choice: ModelChoice, catalog: ModelCatalog?): String {
        selectModelRpc(sessionId, choice)
        refreshProjections(sessionId)
        val display = catalog?.find(choice)?.name ?: choice.model
        return "已切换到 $display"
    }

    suspend fun applyPermissionPreset(sessionId: String, preset: PermissionPreset): String {
        executeCommand(sessionId, "/permission ${preset.value}")
        refreshProjections(sessionId)
        val (label, _) = TextLocalization.localizePermissionPreset(preset.value, preset.name, preset.description)
        return "权限模式：$label"
    }

    suspend fun applyPermissionMode(sessionId: String, mode: String): String {
        executeCommand(sessionId, "/permission $mode")
        refreshProjections(sessionId)
        return "权限模式：${formatPermissionLabel(mode)}"
    }

    suspend fun togglePlanMode(sessionId: String, currentlyActive: Boolean): String {
        val next = !currentlyActive
        executeCommand(sessionId, if (next) "/plan" else "/plan off")
        refreshProjections(sessionId)
        return if (next) "已开启 Plan 先规划模式" else "已退出 Plan 模式"
    }
}
