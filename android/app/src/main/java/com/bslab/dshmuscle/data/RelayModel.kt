package com.bslab.dshmuscle.data

import org.json.JSONArray
import org.json.JSONObject

data class RelayTask(
    val id: String,
    val title: String,
    val bucket: String,
    val project: String,
    val context: String,
    val priority: String,
    val dueDate: String,
    val nextAction: String,
    val anchorPath: String,
    val sourceHost: String,
    val sessionId: String,
)

data class RelayCounts(
    val totalActive: Int = 0,
    val totalAll: Int = 0,
    val overdueCount: Int = 0,
    val today: String = "",
    val byBucket: Map<String, Int> = emptyMap(),
)

data class RelayWip(
    val focusProjectCount: Int = 0,
    val focusProjects: List<String> = emptyList(),
    val limit: Int = 3,
    val overLimit: Boolean = false,
)

data class RelaySnapshot(
    val installed: Boolean = false,
    val liveServer: Boolean = false,
    val hostName: String = "",
    val hosts: List<String> = emptyList(),
    val tasks: List<RelayTask> = emptyList(),
    val counts: RelayCounts = RelayCounts(),
    val wip: RelayWip = RelayWip(),
    val kdocsEnabled: Boolean = false,
    val kdocsUrl: String = "",
    val haEnabled: Boolean = false,
)

data class RelayDirtyRepo(
    val project: String,
    val dir: String,
    val changedCount: Int,
    val sampleFiles: List<String>,
    val lastTouchedIso: String,
)

data class RelayActiveSession(
    val workspaceSlug: String,
    val workspaceLabel: String,
    val recentSessions: Int,
    val lastActiveIso: String,
)

data class RelaySweepReport(
    val today: String = "",
    val workspaceRootsUsed: List<String> = emptyList(),
    val usedAutoInferredRoots: Boolean = false,
    val dueOrOverdue: List<RelayTask> = emptyList(),
    val untrackedDirtyRepos: List<RelayDirtyRepo> = emptyList(),
    val activeSessions: List<RelayActiveSession> = emptyList(),
)

data class RelaySetupStatus(
    val installed: Boolean = false,
    val liveServer: Boolean = false,
    val hostName: String = "",
    val workspaceRoots: List<String> = emptyList(),
    val suggestedRoots: List<String> = emptyList(),
    val dbsheetInstalled: Boolean = false,
    val dbsheetAuthenticated: Boolean = false,
    val kdocsEnabled: Boolean = false,
    val kdocsFileId: String = "",
    val kdocsUrl: String = "",
    val haEnabled: Boolean = false,
    val haMode: String = "none",
)

object RelayModel {
    val ACTIVE_BUCKETS = listOf(
        "⚡ 立刻可做",
        "🔥 本周主推",
        "📦 等待外部",
        "🤖 待AI收尾",
        "🧊 灵感冰柜",
    )

    val ALL_BUCKETS = ACTIVE_BUCKETS + "✅ 已完成"

    val CONTEXTS = listOf(
        "💻 电脑前",
        "🛠️ 书房动手",
        "📦 收快递",
        "📱 随时手机",
        "🤖 AI远程",
    )

    private fun JSONObject?.optStr(key: String, fallback: String = ""): String {
        if (this == null || isNull(key)) return fallback
        return optString(key, fallback).trim()
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val out = ArrayList<String>(length())
        for (i in 0 until length()) {
            val s = optString(i, "").trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    fun parseTask(obj: JSONObject?): RelayTask? {
        if (obj == null) return null
        val id = obj.optStr("id")
        val title = obj.optStr("title")
        if (id.isEmpty() || title.isEmpty()) return null
        return RelayTask(
            id = id,
            title = title,
            bucket = obj.optStr("bucket", "⚡ 立刻可做"),
            project = obj.optStr("project", "其他项目"),
            context = obj.optStr("context", "💻 电脑前"),
            priority = obj.optStr("priority", "P2 常规"),
            dueDate = obj.optStr("dueDate"),
            nextAction = obj.optStr("nextAction", title),
            anchorPath = obj.optStr("anchorPath"),
            sourceHost = obj.optStr("sourceHost"),
            sessionId = obj.optStr("sessionId"),
        )
    }

    fun parseTaskList(arr: JSONArray?): List<RelayTask> {
        if (arr == null) return emptyList()
        val out = ArrayList<RelayTask>(arr.length())
        for (i in 0 until arr.length()) {
            parseTask(arr.optJSONObject(i))?.let(out::add)
        }
        return out
    }

    fun parseSnapshot(raw: Any?): RelaySnapshot {
        val obj = raw as? JSONObject ?: return RelaySnapshot()
        val countsObj = obj.optJSONObject("counts")
        val byBucketObj = countsObj?.optJSONObject("byBucket")
        val byBucket = buildMap {
            if (byBucketObj != null) {
                val keys = byBucketObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    put(k, byBucketObj.optInt(k, 0))
                }
            }
        }
        val wipObj = obj.optJSONObject("wip")
        return RelaySnapshot(
            installed = obj.optBoolean("installed", obj.optBoolean("ok", false)),
            liveServer = obj.optBoolean("liveServer", true),
            hostName = obj.optStr("hostName"),
            hosts = obj.optJSONArray("hosts").toStringList(),
            tasks = parseTaskList(obj.optJSONArray("tasks")),
            counts = RelayCounts(
                totalActive = countsObj?.optInt("totalActive", 0) ?: 0,
                totalAll = countsObj?.optInt("totalAll", 0) ?: 0,
                overdueCount = countsObj?.optInt("overdueCount", 0) ?: 0,
                today = countsObj.optStr("today"),
                byBucket = byBucket,
            ),
            wip = RelayWip(
                focusProjectCount = wipObj?.optInt("focusProjectCount", 0) ?: 0,
                focusProjects = wipObj?.optJSONArray("focusProjects").toStringList(),
                limit = wipObj?.optInt("limit", 3) ?: 3,
                overLimit = wipObj?.optBoolean("overLimit", false) ?: false,
            ),
            kdocsEnabled = obj.optBoolean("kdocsEnabled", false),
            kdocsUrl = obj.optStr("kdocsUrl"),
            haEnabled = obj.optBoolean("haEnabled", false),
        )
    }

    fun parseSweep(raw: Any?): RelaySweepReport {
        val obj = raw as? JSONObject ?: return RelaySweepReport()
        val dirtyArr = obj.optJSONArray("untrackedDirtyRepos")
        val dirty = buildList {
            if (dirtyArr != null) {
                for (i in 0 until dirtyArr.length()) {
                    val d = dirtyArr.optJSONObject(i) ?: continue
                    add(
                        RelayDirtyRepo(
                            project = d.optStr("project"),
                            dir = d.optStr("dir"),
                            changedCount = d.optInt("changedCount", 0),
                            sampleFiles = d.optJSONArray("sampleFiles").toStringList(),
                            lastTouchedIso = d.optStr("lastTouchedIso"),
                        ),
                    )
                }
            }
        }
        val sessArr = obj.optJSONArray("activeSessions")
        val sessions = buildList {
            if (sessArr != null) {
                for (i in 0 until sessArr.length()) {
                    val s = sessArr.optJSONObject(i) ?: continue
                    add(
                        RelayActiveSession(
                            workspaceSlug = s.optStr("workspaceSlug"),
                            workspaceLabel = s.optStr("workspaceLabel"),
                            recentSessions = s.optInt("recentSessions", 0),
                            lastActiveIso = s.optStr("lastActiveIso"),
                        ),
                    )
                }
            }
        }
        return RelaySweepReport(
            today = obj.optStr("today"),
            workspaceRootsUsed = obj.optJSONArray("workspaceRootsUsed").toStringList(),
            usedAutoInferredRoots = obj.optBoolean("usedAutoInferredRoots", false),
            dueOrOverdue = parseTaskList(obj.optJSONArray("dueOrOverdue")),
            untrackedDirtyRepos = dirty,
            activeSessions = sessions,
        )
    }

    fun parseSetup(raw: Any?): RelaySetupStatus {
        val obj = raw as? JSONObject ?: return RelaySetupStatus()
        val cli = obj.optJSONObject("dbsheetCli")
        val kd = obj.optJSONObject("kdocs")
        val ha = obj.optJSONObject("homeAssistant")
        return RelaySetupStatus(
            installed = obj.optBoolean("installed", obj.optBoolean("ok", false)),
            liveServer = obj.optBoolean("liveServer", true),
            hostName = obj.optStr("hostName"),
            workspaceRoots = obj.optJSONArray("workspaceRoots").toStringList(),
            suggestedRoots = obj.optJSONArray("suggestedRoots").toStringList(),
            dbsheetInstalled = cli?.optBoolean("installed", false) ?: false,
            dbsheetAuthenticated = cli?.optBoolean("authenticated", false) ?: false,
            kdocsEnabled = kd?.optBoolean("enabled", false) ?: false,
            kdocsFileId = kd.optStr("fileId"),
            kdocsUrl = kd.optStr("url"),
            haEnabled = ha?.optBoolean("enabled", false) ?: false,
            haMode = ha.optStr("mode", "none"),
        )
    }

    fun isOverdue(task: RelayTask, today: String): Boolean =
        task.bucket != "✅ 已完成" && task.dueDate.isNotEmpty() && today.isNotEmpty() && task.dueDate <= today

    /** Build a crisp one-tap Resume Capsule prompt ready to drop straight into the chat Composer. */
    fun buildResumePrompt(task: RelayTask, serverMarkdown: String? = null): String {
        val md = serverMarkdown?.trim().orEmpty()
        if (md.isNotEmpty()) {
            return "请根据以下 DSH-Relay 续接胶囊先读取锚点文件了解上下文，然后直接帮我继续推进：\n\n$md"
        }
        return buildString {
            appendLine("请帮我续做这个跨会话任务，先阅读锚点文件再继续推进：")
            appendLine("- 任务：[${task.id}] ${task.title}（${task.project} | ${task.bucket}）")
            if (task.nextAction.isNotBlank()) appendLine("- 下一步最小动作：${task.nextAction}")
            if (task.anchorPath.isNotBlank()) appendLine("- 续接锚点：${task.anchorPath}")
        }.trim()
    }

    /** Match a task to the best workspace on the currently connected host via anchorPath prefix or project name. */
    fun matchWorkspace(task: RelayTask, workspaces: List<Workspace>): Workspace? {
        if (workspaces.isEmpty()) return null
        val normAnchor = task.anchorPath.replace('\\', '/').lowercase()
        if (normAnchor.isNotBlank()) {
            workspaces
                .sortedByDescending { it.path.length }
                .firstOrNull { ws ->
                    val normWs = ws.path.replace('\\', '/').trimEnd('/').lowercase()
                    normWs.isNotBlank() && normAnchor.startsWith(normWs)
                }
                ?.let { return it }
        }
        val projLower = task.project.lowercase()
        if (projLower.isNotBlank()) {
            workspaces.firstOrNull { ws ->
                val t = ws.title.lowercase()
                val leaf = ws.path.replace('\\', '/').trimEnd('/').substringAfterLast('/').lowercase()
                projLower.contains(t) || t.contains(projLower) || (leaf.isNotBlank() && (projLower.contains(leaf) || leaf.contains(projLower)))
            }?.let { return it }
        }
        return null
    }
}
