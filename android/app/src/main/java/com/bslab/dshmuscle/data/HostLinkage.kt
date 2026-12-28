package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.abs
import kotlin.math.roundToInt

data class FileRefCandidate(
    val path: String,
    val isDir: Boolean,
) {
    val mention: String
        get() {
            val raw = if (isDir) "$path/" else path
            return if (raw.contains(' ')) "@\"$raw\"" else "@$raw"
        }

    companion object {
        fun parseList(raw: Any?): List<FileRefCandidate> = (raw as? JSONArray).objects().mapNotNull { o ->
            val path = o.str("path") ?: return@mapNotNull null
            FileRefCandidate(path = path, isDir = o.optString("kind") == "directory")
        }
    }
}

data class GoalInfo(
    val id: String,
    val revision: Int,
    val objective: String,
    val phase: String,
    val roundsStarted: Int,
    val maxRounds: Int,
    val activation: String?,
    val blockedMessage: String?,
) {
    val phaseLabel: String
        get() = when (phase) {
            "active" -> if (activation == "armed") "进行中" else "已就绪"
            "paused" -> "已暂停"
            "blocked" -> "已阻塞"
            "complete" -> "已完成"
            else -> phase
        }

    companion object {
        fun parse(raw: Any?): GoalInfo? {
            val o = raw as? JSONObject ?: return null
            val g = o.optJSONObject("goal") ?: o
            val id = g.str("id") ?: return null
            val rev = g.optInt("revision", -1)
            if (rev < 0) return null
            return GoalInfo(
                id = id,
                revision = rev,
                objective = g.str("objective").orEmpty(),
                phase = g.str("phase") ?: "active",
                roundsStarted = o.optInt("roundsStarted", 0),
                maxRounds = g.optInt("maxGoalRounds", 0),
                activation = o.str("activation"),
                blockedMessage = g.optJSONObject("blockedReason").str("message"),
            )
        }
    }
}

data class ScheduleItem(
    val id: String,
    val title: String,
    val prompt: String,
    val status: String,
    val kind: String,
    val nextRunAt: String?,
    val sessionId: String?,
) {
    val active: Boolean get() = status == "active" || status == "scheduled" || status == "running"

    companion object {
        fun parseList(raw: Any?): List<ScheduleItem> = (raw as? JSONArray).objects().mapNotNull { o ->
            val id = o.str("id") ?: return@mapNotNull null
            val prompt = o.str("prompt").orEmpty()
            val title = o.str("title") ?: prompt.lineSequence().firstOrNull()?.take(36) ?: id
            ScheduleItem(
                id = id,
                title = title,
                prompt = prompt,
                status = o.str("status") ?: "active",
                kind = o.str("kind") ?: "",
                nextRunAt = o.str("nextRunAt") ?: o.str("nextTriggerAt"),
                sessionId = o.str("sessionId"),
            )
        }
    }
}

data class BgJob(
    val jobId: String,
    val command: String,
    val status: String,
    val exitCode: Int?,
) {
    val running: Boolean get() = status == "running" || status == "starting"

    companion object {
        fun parseList(o: JSONObject?): List<BgJob> = o?.optJSONArray("jobs").objects().mapNotNull { j ->
            val id = j.str("jobId") ?: j.str("id") ?: return@mapNotNull null
            BgJob(
                jobId = id,
                command = j.str("command") ?: j.str("label") ?: id,
                status = j.str("status") ?: "running",
                exitCode = if (j.has("exitCode") && !j.isNull("exitCode")) j.optInt("exitCode") else null,
            )
        }
    }
}

data class McpServerItem(
    val name: String,
    val state: String,
    val toolCount: Int?,
    val lastError: String?,
) {
    val connected: Boolean get() = state == "connected" || state == "ready"
    val stateLabel: String
        get() = when (state) {
            "connected", "ready" -> "在线"
            "connecting", "starting", "restarting" -> "连接中"
            "disabled", "stopped" -> "已停用"
            "failed", "error", "backoff" -> "异常"
            else -> state
        }

    companion object {
        fun parseList(raw: Any?): List<McpServerItem> {
            val arr = when (raw) {
                is JSONArray -> raw
                is JSONObject -> raw.optJSONArray("servers") ?: raw.optJSONArray("items")
                else -> null
            }
            return arr.objects().mapNotNull { o ->
                val name = o.str("name") ?: return@mapNotNull null
                val st = o.optJSONObject("status")
                McpServerItem(
                    name = name,
                    state = st.str("state") ?: "unknown",
                    toolCount = if (st != null && st.has("toolCount") && !st.isNull("toolCount")) st.optInt("toolCount") else null,
                    lastError = st.str("lastError") ?: st.str("reason"),
                )
            }
        }
    }
}

data class LinkedDevice(
    val id: String,
    val kind: String,
    val label: String,
    val platform: String,
    val live: Boolean,
    val isCurrent: Boolean,
    val lastLoginAt: Long,
) {
    companion object {
        fun parseList(raw: Any?): List<LinkedDevice> {
            val o = raw as? JSONObject ?: return emptyList()
            val currentId = o.str("currentDeviceId")
            return o.optJSONArray("devices").objects().mapNotNull { d ->
                val id = d.str("id") ?: return@mapNotNull null
                val states = d.optJSONArray("states").objects()
                val live = states.any { it.optString("status") == "live" }
                val model = d.str("model")
                val browser = d.optJSONObject("browser").str("name")
                val platform = listOfNotNull(d.str("platform"), d.str("platformVersion")).joinToString(" ")
                val kind = d.str("kind") ?: "device"
                val label = model ?: browser ?: kind
                LinkedDevice(
                    id = id,
                    kind = kind,
                    label = label,
                    platform = platform,
                    live = live,
                    isCurrent = id == currentId,
                    lastLoginAt = d.optLong("lastLoginAt", 0L),
                )
            }.sortedWith(compareByDescending<LinkedDevice> { it.isCurrent }.thenByDescending { it.live }.thenByDescending { it.lastLoginAt })
        }
    }
}

data class QuotaWindow(
    val id: String,
    val usedPercent: Double,
    val resetAt: String?,
)

data class SubscriptionQuota(
    val provider: String,
    val label: String,
    val plan: String?,
    val windows: List<QuotaWindow>,
    val note: String?,
) {
    companion object {
        fun parse(provider: String, raw: Any?): SubscriptionQuota? {
            val o = raw as? JSONObject ?: return null
            val status = o.str("status") ?: return null
            if (status != "ok") return null
            val windows = o.optJSONArray("windows").objects().mapNotNull { w ->
                val id = w.str("id") ?: return@mapNotNull null
                val pct = w.optDouble("usedPercent", -1.0)
                if (pct < 0) return@mapNotNull null
                QuotaWindow(id = id, usedPercent = pct.coerceIn(0.0, 100.0), resetAt = w.str("resetAt"))
            }
            if (windows.isEmpty()) return null
            val label = when (provider.lowercase()) {
                "anthropic", "claude" -> "Claude"
                "openai", "codex", "chatgpt" -> "OpenAI / Codex"
                "google", "gemini" -> "Gemini"
                else -> provider
            }
            return SubscriptionQuota(
                provider = provider,
                label = label,
                plan = o.str("plan"),
                windows = windows,
                note = o.str("reason"),
            )
        }
    }
}

data class PluginQuotaReport(
    val source: String,
    val text: String,
)

enum class QuotaPaceStatus {
    SURPLUS,
    ON_TRACK,
    BURNING_FAST,
}

data class QuotaPacing(
    val status: QuotaPaceStatus,
    val remainPercent: Int,
    val timeRemainingFraction: Float,
    val markerFraction: Float,
    val surplusPct: Int,
    val showTimeMarker: Boolean,
    val etaHint: String? = null,
) {
    val raceLabel: String
        get() = when {
            remainPercent <= 5 -> "待重置"
            status == QuotaPaceStatus.SURPLUS -> "充裕 +$surplusPct%"
            status == QuotaPaceStatus.BURNING_FAST -> "偏快 -$surplusPct%"
            else -> "齐头并进"
        }

    val shortLabel: String
        get() = raceLabel
}

private fun formatCompactEtaMs(ms: Long): String {
    val totalMins = (ms / 60_000L).coerceAtLeast(1L)
    val days = totalMins / 1440L
    val hours = (totalMins % 1440L) / 60L
    val mins = totalMins % 60L
    return when {
        days > 0L && hours > 0L -> "${days}天${hours}时"
        days > 0L -> "${days}天"
        hours > 0L && mins > 0L -> "${hours}时${mins}分"
        hours > 0L -> "${hours}小时"
        else -> "${mins}分钟"
    }
}

const val FIVE_HOUR_WINDOW_MS = 5L * 3_600_000L
const val DAILY_WINDOW_MS = 24L * 3_600_000L
const val WEEKLY_WINDOW_MS = 7L * 24L * 3_600_000L

fun inferQuotaWindowMs(idOrLabel: String): Long? {
    val s = idOrLabel.lowercase()
    return when {
        s.contains("5h") || s.contains("five_hour") || s.contains("fivehour") || s.contains("5 小时") || s.contains("5小时") -> FIVE_HOUR_WINDOW_MS
        s.contains("7d") || s.contains("week") || s.contains("周") -> WEEKLY_WINDOW_MS
        s.contains("24h") || s.contains("daily") || s.contains("day") || s.contains("24 小时") || s.contains("24小时") || s.contains("日") -> DAILY_WINDOW_MS
        else -> null
    }
}

private val DURATION_DAYS_REGEX = Regex("""(\d+)\s*(?:天|days?|d(?![a-z]))""", RegexOption.IGNORE_CASE)
private val DURATION_HOURS_REGEX = Regex("""(\d+)\s*(?:小时|时|hours?|hrs?|h(?![a-z]))""", RegexOption.IGNORE_CASE)
private val DURATION_MINS_REGEX = Regex("""(\d+)\s*(?:分钟|分|minutes?|mins?|m(?![a-z]))""", RegexOption.IGNORE_CASE)

/**
 * Parses either an ISO-8601 reset timestamp or a relative countdown hint
 * (e.g. "2天3小时后重置", "6d 后重置", "12/27 09:00 (5d 14h)") into remaining milliseconds.
 */
fun parseResetRemainingMs(resetAtOrHint: String?, nowMs: Long = System.currentTimeMillis()): Long? {
    val raw = resetAtOrHint?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    // 1. Try ISO-8601 timestamp first (e.g. "2026-12-27T01:00:46Z" or with offset)
    val isoMs = runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrNull()
    if (isoMs != null) {
        val diff = isoMs - nowMs
        return if (diff > 0L) diff else null
    }
    // 2. Fallback: relative duration hint (prefer parenthesized countdown if present)
    val paren = Regex("""\(([^)]+)\)""").find(raw)?.groupValues?.getOrNull(1) ?: raw
    val days = DURATION_DAYS_REGEX.find(paren)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val hours = DURATION_HOURS_REGEX.find(paren)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val mins = DURATION_MINS_REGEX.find(paren)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val totalMs = days * 86_400_000L + hours * 3_600_000L + mins * 60_000L
    return if (totalMs > 0L) totalMs else null
}

/**
 * Compares remaining quota % against remaining reset window time %, matching dsh-agy-link's pacing baseline.
 */
fun computeQuotaPacing(
    remainPercent: Int,
    resetAtOrHint: String?,
    windowMs: Long?,
    nowMs: Long = System.currentTimeMillis(),
): QuotaPacing? {
    if (windowMs == null || windowMs <= 0L) return null
    val remainingMs = parseResetRemainingMs(resetAtOrHint, nowMs) ?: return null
    val remainingFraction = (remainPercent / 100.0).coerceIn(0.0, 1.0)
    val timeRemainingFraction = (remainingMs.toDouble() / windowMs.toDouble()).coerceIn(0.0, 1.0)
    val elapsedFraction = 1.0 - timeRemainingFraction
    val usedFraction = (1.0 - remainingFraction).coerceAtLeast(0.0)
    val surplus = remainingFraction - timeRemainingFraction

    val status = when {
        elapsedFraction >= 0.04 && surplus <= -0.05 -> QuotaPaceStatus.BURNING_FAST
        surplus >= 0.05 -> QuotaPaceStatus.SURPLUS
        else -> QuotaPaceStatus.ON_TRACK
    }
    val fullWindowStart = remainingFraction >= 0.999 && elapsedFraction < 0.04
    val showTimeMarker = !fullWindowStart
    val markerFraction = timeRemainingFraction.toFloat().coerceIn(0.02f, 0.98f)
    val surplusPct = (abs(surplus) * 100.0).roundToInt()

    val etaHint: String? = when {
        remainPercent <= 0 -> "已耗尽"
        elapsedFraction < 0.04 || usedFraction <= 0.005 -> null
        else -> {
            val elapsedMs = (windowMs - remainingMs).coerceAtLeast(60_000L).toDouble()
            val projectedRemainMs = (remainingFraction / usedFraction * elapsedMs).toLong()
            if (projectedRemainMs < (remainingMs * 0.98).toLong()) {
                "预计撑 ${formatCompactEtaMs(projectedRemainMs)}"
            } else {
                null
            }
        }
    }

    return QuotaPacing(
        status = status,
        remainPercent = remainPercent.coerceIn(0, 100),
        timeRemainingFraction = timeRemainingFraction.toFloat(),
        markerFraction = markerFraction,
        surplusPct = surplusPct,
        showTimeMarker = showTimeMarker,
        etaHint = etaHint,
    )
}

data class ParsedQuotaMetric(
    val label: String,
    val remainPercent: Int,
    val resetHint: String? = null,
    val windowMs: Long? = inferQuotaWindowMs(label),
)

data class ParsedQuotaPool(
    val name: String,
    val group: String,
    val metrics: List<ParsedQuotaMetric>,
    val resetHint: String? = null,
    val statusNote: String? = null,
)

private fun parseMarkdownQuotaTables(text: String, defaultGroup: String): List<ParsedQuotaPool> {
    val out = mutableListOf<ParsedQuotaPool>()
    val pctRegex = Regex("""(\d{1,3})\s*%""")
    val lines = text.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i].trim()
        if (line.startsWith("|") && line.endsWith("|") && i + 1 < lines.size) {
            val sep = lines[i + 1].trim()
            if (sep.startsWith("|") && sep.contains("---")) {
                val headers = line.trim('|').split('|').map { it.trim().replace("`", "") }
                val isQuotaTable = headers.any {
                    it.contains("剩余") || it.contains("额度") || it.contains("quota", ignoreCase = true) ||
                        it.contains("5 小时") || it.contains("5h", ignoreCase = true)
                }
                i += 2
                while (i < lines.size && lines[i].trim().startsWith("|")) {
                    val cells = lines[i].trim().trim('|').split('|').map { it.trim().replace("`", "").replace("**", "") }
                    if (isQuotaTable && cells.size >= 2) {
                        val name = cells[0]
                        val metrics = mutableListOf<ParsedQuotaMetric>()
                        var resetHint: String? = null
                        var statusNote: String? = null
                        for (c in 1 until cells.size) {
                            val h = headers.getOrNull(c).orEmpty()
                            val v = cells[c]
                            val pct = pctRegex.find(v)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
                            if (pct != null) {
                                val label = when {
                                    h.contains("5") -> "5 小时剩余"
                                    h.contains("周") || h.contains("7") || h.contains("week", ignoreCase = true) -> "周剩余"
                                    h.contains("日") || h.contains("24") -> "24 小时剩余"
                                    h.isNotBlank() -> h.replace("额度", "").trim()
                                    else -> "剩余"
                                }
                                metrics += ParsedQuotaMetric(label, pct)
                            } else if ((h.contains("重置") || h.contains("reset", ignoreCase = true)) && v.isNotBlank() && v != "—" && v != "-") {
                                val targetWindow = inferQuotaWindowMs(h)
                                val matchIdx = if (targetWindow != null) {
                                    metrics.indexOfLast { it.windowMs == targetWindow && it.resetHint == null }
                                } else {
                                    metrics.indexOfLast { it.resetHint == null }
                                }
                                if (matchIdx >= 0) {
                                    metrics[matchIdx] = metrics[matchIdx].copy(resetHint = v)
                                } else {
                                    resetHint = v
                                }
                            } else if ((h.contains("说明") || h.contains("备注") || h.contains("note", ignoreCase = true)) && v.isNotBlank() && v != "—" && v != "-") {
                                statusNote = v
                            }
                        }
                        if (name.isNotBlank() && metrics.isNotEmpty()) {
                            out += ParsedQuotaPool(
                                name = name,
                                group = statusNote ?: defaultGroup,
                                metrics = metrics,
                                resetHint = resetHint,
                                statusNote = statusNote,
                            )
                        }
                    }
                    i++
                }
                continue
            }
        }
        i++
    }
    return out
}

/**
 * Extracts structured quota pools from live `/quota` unified summary (authoritative when present),
 * or falls back to provider catalog labels + `/omni status` + `/agy pool`.
 */
fun parsePluginQuotas(reports: List<PluginQuotaReport>, catalog: ModelCatalog? = null): List<ParsedQuotaPool> {
    // 0. Authoritative unified `/quota` report (merges live AGY pool.json + omni-link + macOS tray)
    val unifiedReport = reports.firstOrNull {
        it.source.contains("/quota", ignoreCase = true) || it.text.contains("在线 AI 全池实时额度")
    }
    if (unifiedReport != null) {
        val unifiedPools = parseMarkdownQuotaTables(unifiedReport.text, "实时号池")
        if (unifiedPools.isNotEmpty()) return unifiedPools
    }

    val out = mutableListOf<ParsedQuotaPool>()
    val agyFiveRegex = Regex("""5h\s*(\d{1,3})\s*%(?:\s*\(([^)]+)\))?""", RegexOption.IGNORE_CASE)
    val agyWeekRegex = Regex("""(?:周|7d|week)\s*(\d{1,3})\s*%(?:\s*\(([^)]+)\))?""", RegexOption.IGNORE_CASE)

    // 1. Live Antigravity 5h + weekly quota from catalog provider name: "Antigravity (5h 97%(2h) · 周 95%(6d))"
    var hasCatalogAgyGemini = false
    catalog?.groups.orEmpty().forEach { g ->
        val fiveMatch = agyFiveRegex.find(g.name)
        val weekMatch = agyWeekRegex.find(g.name)
        if (fiveMatch != null || weekMatch != null) {
            val metrics = mutableListOf<ParsedQuotaMetric>()
            fiveMatch?.let { m ->
                m.groupValues[1].toIntOrNull()?.coerceIn(0, 100)?.let { pct ->
                    val reset = m.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }?.let { "${it} 后重置" }
                    metrics += ParsedQuotaMetric("5 小时剩余", pct, reset)
                }
            }
            weekMatch?.let { m ->
                m.groupValues[1].toIntOrNull()?.coerceIn(0, 100)?.let { pct ->
                    val reset = m.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }?.let { "${it} 后重置" }
                    metrics += ParsedQuotaMetric("周剩余", pct, reset)
                }
            }
            if (metrics.isNotEmpty()) {
                val isAgy = g.id.equals("agy", ignoreCase = true) || g.name.contains("Antigravity", ignoreCase = true)
                val title = if (isAgy) "反重力 · Gemini (Antigravity)" else g.name.substringBefore("(").trim()
                if (isAgy) hasCatalogAgyGemini = true
                out += ParsedQuotaPool(name = title, group = "反重力", metrics = metrics)
            }
        }
    }

    for (report in reports) {
        val lines = report.text.lines()
        val isOmni = report.source.contains("omni", ignoreCase = true)
        val isAgy = report.source.contains("agy", ignoreCase = true) || report.text.contains("Antigravity", ignoreCase = true)
        val groupLabel = if (isOmni) "多脑号池" else "反重力"

        // 2. Parse markdown tables that contain percentage columns (e.g., /omni status quota table)
        out += parseMarkdownQuotaTables(report.text, groupLabel)

        // 3. Parse `/agy pool` structured quota line: `- Quota: Gemini 97% | Claude 100% | GPT-OSS unknown | Argon 95%`
        if (isAgy) {
            val pairRegex = Regex("""(Gemini|Claude|Argon|GPT-OSS)\s+(\d{1,3})\s*%(\s*\(7d\))?""", RegexOption.IGNORE_CASE)
            for (raw in lines) {
                val clean = raw.trim().removePrefix("-").removePrefix("•").removePrefix("*").trim().replace("`", "").replace("**", "")
                if (!clean.startsWith("Quota:", ignoreCase = true)) continue
                val body = clean.substringAfter(":")
                for (segment in body.split('|')) {
                    val m = pairRegex.find(segment.trim()) ?: continue
                    val family = m.groupValues[1]
                    val pct = m.groupValues[2].toIntOrNull()?.coerceIn(0, 100) ?: continue
                    val isWeeklyOnly = m.groupValues[3].isNotBlank()
                    if (family.equals("Gemini", ignoreCase = true) && hasCatalogAgyGemini) continue
                    val title = when (family.lowercase()) {
                        "gemini" -> "反重力 · Gemini (Antigravity)"
                        "claude" -> "反重力 · Claude (Antigravity)"
                        "argon" -> "反重力 · Argon (Antigravity)"
                        "gpt-oss" -> "反重力 · GPT-OSS (Antigravity)"
                        else -> "反重力 · $family"
                    }
                    val metricLabel = if (isWeeklyOnly) "周剩余" else "5 小时剩余"
                    if (out.none { it.name == title }) {
                        out += ParsedQuotaPool(
                            name = title,
                            group = "反重力",
                            metrics = listOf(ParsedQuotaMetric(metricLabel, pct)),
                        )
                    }
                }
            }
        }
    }
    return out
}

private val CLAUDE_MODEL_REGEX = Regex("claude|sonnet|opus|haiku")
private val CODEX_MODEL_REGEX = Regex("gpt|codex|\\bo1-|\\bo3-|\\bo4-")
private val GEMINI_PROVIDER_REGEX = Regex("antigravity|agy|google|gemini")
private val GEMINI_MODEL_REGEX = Regex("gemini|neon|carbon|helium|hydrogen|argon")

private fun isAgyPool(pool: ParsedQuotaPool): Boolean =
    pool.name.contains("反重力") ||
        pool.name.contains("antigravity", ignoreCase = true) ||
        pool.name.contains("agy", ignoreCase = true)

private fun isClaudePool(pool: ParsedQuotaPool): Boolean =
    pool.name.contains("claude", ignoreCase = true) ||
        pool.name.contains("anthropic", ignoreCase = true)

private fun isFreeGeminiPool(pool: ParsedQuotaPool): Boolean =
    pool.name.contains("免费") ||
        pool.name.contains("free", ignoreCase = true)

private fun isGeminiPool(pool: ParsedQuotaPool): Boolean =
    pool.name.contains("gemini", ignoreCase = true) ||
        pool.name.contains("google", ignoreCase = true) ||
        pool.name.contains("双子星")

private fun isCodexPool(pool: ParsedQuotaPool): Boolean =
    pool.name.contains("codex", ignoreCase = true) ||
        pool.name.contains("openai", ignoreCase = true)

fun matchActiveQuotaPool(
    pools: List<ParsedQuotaPool>,
    provider: String?,
    model: String?,
): ParsedQuotaPool? {
    if (pools.isEmpty()) return null
    val p = provider.orEmpty().lowercase().trim()
    val m = model.orEmpty().lowercase().trim()
    return when {
        CLAUDE_MODEL_REGEX.containsMatchIn(m) || p.contains("anthropic") || p.contains("claude") -> {
            val isAgyProvider = p == "antigravity" || p == "agy" || p.contains("antigravity")
            if (isAgyProvider) {
                pools.firstOrNull { isClaudePool(it) && isAgyPool(it) }
                    ?: pools.firstOrNull { isClaudePool(it) }
            } else {
                pools.firstOrNull { isClaudePool(it) && !isAgyPool(it) }
                    ?: pools.firstOrNull { isClaudePool(it) }
            }
        }
        p.contains("codex") || p.contains("openai") || CODEX_MODEL_REGEX.containsMatchIn(m) ->
            pools.firstOrNull { isCodexPool(it) }
        p.contains("free") ->
            pools.firstOrNull { isGeminiPool(it) && isFreeGeminiPool(it) }
        GEMINI_PROVIDER_REGEX.containsMatchIn(p) || GEMINI_MODEL_REGEX.containsMatchIn(m) ->
            pools.firstOrNull { isGeminiPool(it) && !isFreeGeminiPool(it) }
        else -> null
    }
}

fun resolveActiveQuotaRemainPercent(
    pools: List<ParsedQuotaPool>,
    provider: String?,
    model: String?,
): Int? {
    if (pools.isEmpty()) return null
    val matchedPool = matchActiveQuotaPool(pools, provider, model)
    val targetMetrics = matchedPool?.metrics ?: pools.flatMap { it.metrics }
    return targetMetrics.minOfOrNull { it.remainPercent }
}

data class StagedFile(
    val receiptId: String,
    val name: String,
    val bytes: Long,
)

data class TerminalSession(
    val id: String,
    val title: String,
    val shell: String,
    val exited: Boolean,
) {
    companion object {
        fun parseList(raw: Any?): List<TerminalSession> = (raw as? JSONArray).objects().mapNotNull(::parse)

        fun parse(o: JSONObject?): TerminalSession? {
            val id = o.str("id") ?: return null
            val shell = o?.optJSONObject("shell").str("name") ?: o?.optJSONObject("shell").str("path") ?: "shell"
            val title = o.str("title") ?: shell
            return TerminalSession(
                id = id,
                title = title,
                shell = shell,
                exited = o?.optBoolean("exited") == true || o.str("status") == "exited",
            )
        }
    }
}
