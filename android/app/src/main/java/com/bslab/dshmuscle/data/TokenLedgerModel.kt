package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToLong

data class TokenLedgerResponse(
    val ok: Boolean,
    val installed: Boolean,
    val error: String? = null,
    val summary: TokenLedgerSummary? = null,
)

/** One platform or family inside a day, month or comparison window. Only the fields the plugin sends in its slim form. */
data class TokenSlice(
    val totalTokens: Long = 0L,
    val netTokens: Long = 0L,
    val archiveTotal: Long = 0L,
) {
    val verifiedTokens: Long get() = (totalTokens - archiveTotal).coerceAtLeast(0L)
}

data class TokenStats(
    val totalTokens: Long = 0L,
    val netTokens: Long = 0L,
    val uncachedInput: Long = 0L,
    val cacheRead: Long = 0L,
    val cacheWrite: Long = 0L,
    val output: Long = 0L,
    val reasoning: Long = 0L,
    val calls: Long = 0L,
    val archiveTotal: Long = 0L,
    val archiveCalls: Long = 0L,
    val apiUsd: Double = 0.0,
    val apiArchiveUsd: Double = 0.0,
    /** Estimate for the part that has a breakdown. Falls back to apiUsd - apiArchiveUsd for plugins before 0.3.0. */
    val apiBreakdownUsd: Double = 0.0,
    val cacheSavedUsd: Double = 0.0,
    val cacheHitRate: Double = 0.0,
    val unpricedTokens: Long = 0L,
) {
    val verifiedTokens: Long get() = (totalTokens - archiveTotal).coerceAtLeast(0L)
}

data class TokenMonthInfo(
    val month: String,
    val isCurrent: Boolean,
    val daysInMonth: Int,
    val daysElapsed: Int,
)

data class TokenTodayCompare(
    val sameHourTotalPct: Double? = null,
    val sameHourNetPct: Double? = null,
    /** False for plugins that only know the full-day figure; that one is never passed off as same-hour. */
    val hasSameHour: Boolean = false,
    val fullDayTotalPct: Double? = null,
    val fullDayNetPct: Double? = null,
)

data class TokenLedgerTotals(
    val today: TokenStats = TokenStats(),
    val yesterday: TokenStats = TokenStats(),
    val all: TokenStats = TokenStats(),
    val selected: TokenStats = TokenStats(),
    val todayCompare: TokenTodayCompare = TokenTodayCompare(),
    val selectedMonthInfo: TokenMonthInfo? = null,
    val spanDays: Int = 0,
    val firstDate: String? = null,
)

data class TokenPeak(val date: String, val totalTokens: Long)

/** A bar of the chart: one day, or one month in the all-time view. */
data class TokenTrendEntry(
    val key: String,
    val totalTokens: Long,
    val netTokens: Long,
    val archiveTotal: Long,
    val byPlatform: Map<String, TokenSlice>,
    val byFamily: Map<String, TokenSlice>,
    val verifiedPeak: TokenPeak? = null,
    val apiUsd: Double = 0.0,
    val apiArchiveUsd: Double = 0.0,
    val unpricedTokens: Long = 0L,
)

data class TokenModelRow(
    val key: String,
    val platform: String,
    val family: String,
    val displayName: String,
    val calls: Long,
    val totalTokens: Long,
    val netTokens: Long,
    val archiveTotal: Long,
    val apiBreakdownUsd: Double,
    val unpricedTokens: Long,
    val apiUsd: Double = 0.0,
) {
    val verifiedTokens: Long get() = (totalTokens - archiveTotal).coerceAtLeast(0L)
}

data class TokenHourlyBucket(val hour: Int, val totalTokens: Long)

data class TokenHeatmapSummary(
    val longestStreak: Int = 0,
    val currentStreak: Int = 0,
    val activeDays: Int = 0,
    val verifiedPeak: TokenPeak? = null,
    /** Old plugins only: a peak day that provably holds no archive. */
    val legacyPeak: TokenPeak? = null,
)

data class TokenRoiPlatform(
    val subscriptionUsd: Double = 0.0,
    val totalSubscriptionUsd: Double = 0.0,
    val monthApiBreakdownUsd: Double = 0.0,
    val monthApiArchiveUsd: Double = 0.0,
    val totalApiBreakdownUsd: Double = 0.0,
    val totalApiArchiveUsd: Double = 0.0,
)

data class TokenRoi(
    val monthApiUsd: Double = 0.0,
    val monthApiBreakdownUsd: Double = 0.0,
    val monthApiArchiveUsd: Double = 0.0,
    val totalApiUsd: Double = 0.0,
    val totalApiBreakdownUsd: Double = 0.0,
    val totalApiArchiveUsd: Double = 0.0,
    val monthMultiple: Double = 0.0,
    val totalMultiple: Double = 0.0,
    val hasBreakdown: Boolean = false,
    val perPlatform: Map<String, TokenRoiPlatform> = emptyMap(),
)

data class TokenPhysicalScope(
    val sanTiSets: Double = 0.0,
    val a4Pages: Double = 0.0,
    val a4HeightM: Double = 0.0,
)

data class TokenDimRow(
    val id: String,
    val label: String,
    val totalTokens: Long,
    val netTokens: Long,
    val archiveTotal: Long,
    val platforms: Map<String, TokenSlice>,
)

data class CompareSide(
    val totalTokens: Long = 0L,
    val netTokens: Long = 0L,
    val verifiedTokens: Long = 0L,
    val archiveTotal: Long = 0L,
    val byPlatform: Map<String, TokenSlice> = emptyMap(),
    val byFamily: Map<String, TokenSlice> = emptyMap(),
)

data class CompareMover(
    val key: String,
    val platform: String,
    val displayName: String,
    val delta: Long,
    val verifiedDelta: Long,
)

data class TokenCompare(
    val previousMonth: String,
    val daysPrevious: Int,
    val hours: Int?,
    val current: CompareSide,
    val previous: CompareSide,
    val archiveAffected: Boolean,
    val topModels: List<CompareMover>,
    val topModelsVerified: List<CompareMover>,
)

data class TokenLedgerSummary(
    val generatedAt: String?,
    val today: String?,
    val view: String,
    val availableMonths: List<String>,
    val selectedMonth: String?,
    val totals: TokenLedgerTotals,
    val daily: List<TokenTrendEntry>,
    val recent30: List<TokenTrendEntry>,
    val monthly: List<TokenTrendEntry>,
    val heatmap: TokenHeatmapSummary,
    val hourly: List<TokenHourlyBucket>,
    val byPlatform: Map<String, TokenStats>,
    val byFamily: Map<String, TokenStats>,
    val byModel: List<TokenModelRow>,
    val composition: Map<String, TokenStats>,
    val byEffort: Map<String, List<TokenDimRow>>,
    val byOrigin: Map<String, List<TokenDimRow>>,
    val compare: TokenCompare?,
    val roi: TokenRoi?,
    val physicalScopes: Map<String, TokenPhysicalScope>,
    val archiveNote: String? = null,
)

object TokenLedgerModel {
    val PLATFORM_ORDER: List<String> = listOf("codex", "antigravity", "claude", "dsh")
    val FAMILY_ORDER: List<String> = listOf("openai", "gemini", "claude", "deepseek", "other")

    fun parse(raw: Any?): TokenLedgerResponse {
        val root = raw as? JSONObject
            ?: return TokenLedgerResponse(ok = false, installed = true, error = "未收到账本数据")

        val looksLikeRawSummary = !root.has("ok") && !root.has("installed") &&
            (root.has("totals") || root.has("daily") || root.has("monthly") || root.has("generatedAt"))
        if (looksLikeRawSummary) {
            return TokenLedgerResponse(ok = true, installed = true, summary = parseSummary(root))
        }

        val ok = root.optBoolean("ok", false)
        val installed = if (root.has("installed") && !root.isNull("installed")) root.optBoolean("installed", true) else true
        val summaryObj = root.optJSONObject("summary")
        val summary = if (ok && summaryObj != null) parseSummary(summaryObj) else null
        return TokenLedgerResponse(ok = ok && installed, installed = installed, error = root.str("error"), summary = summary)
    }

    private fun parseSummary(o: JSONObject): TokenLedgerSummary {
        val totals = parseTotals(o.optJSONObject("totals"))
        val funObj = o.optJSONObject("fun")
        val scopes = linkedMapOf<String, TokenPhysicalScope>()
        funObj?.optJSONObject("scopes")?.let { s ->
            for (k in s.keys()) s.optJSONObject(k)?.let { scopes[k] = parsePhysical(it) }
        }
        val composition = linkedMapOf<String, TokenStats>()
        o.optJSONObject("composition")?.let { c ->
            for (k in c.keys()) c.optJSONObject(k)?.let { composition[k] = parseStats(it) }
        }
        val hourlyRaw = o.optJSONArray("selectedHourly") ?: o.optJSONArray("hourly")
        return TokenLedgerSummary(
            generatedAt = o.str("generatedAt"),
            today = o.str("today"),
            view = if (o.str("view") == "all") "all" else "month",
            availableMonths = o.optJSONArray("availableMonths").strings(),
            selectedMonth = o.str("selectedMonth"),
            totals = totals,
            daily = o.optJSONArray("daily").objects().map { parseTrend(it, monthly = false) },
            recent30 = o.optJSONArray("recent30").objects().map { parseTrend(it, monthly = false) },
            monthly = o.optJSONArray("monthly").objects().map { parseTrend(it, monthly = true) },
            heatmap = parseHeatmap(o.optJSONObject("heatmap")),
            hourly = hourlyRaw.objects().map { TokenHourlyBucket(it.optInt("hour", 0).coerceIn(0, 23), it.safeLong("totalTokens")) }.sortedBy { it.hour },
            byPlatform = parseStatsMap(o.optJSONObject("byPlatform")),
            byFamily = parseStatsMap(o.optJSONObject("byFamily")),
            byModel = o.optJSONArray("byModel").objects().mapNotNull { parseModel(it) },
            composition = composition,
            byEffort = parseDims(o.optJSONObject("byEffort")),
            byOrigin = parseDims(o.optJSONObject("byOrigin")),
            compare = parseCompare(o.optJSONObject("compare")),
            roi = parseRoi(funObj?.optJSONObject("roi")),
            physicalScopes = scopes,
            archiveNote = o.optJSONObject("sources").str("archiveNote"),
        )
    }

    private fun parseStats(o: JSONObject?): TokenStats {
        if (o == null) return TokenStats()
        val uncached = o.safeLong("uncachedInput")
        val read = o.safeLong("cacheRead")
        val write = o.safeLong("cacheWrite")
        val base = uncached + read + write
        val apiUsd = o.safeDouble("apiUsd")
        val archUsd = o.safeDouble("apiArchiveUsd")
        return TokenStats(
            totalTokens = o.safeLong("totalTokens"),
            netTokens = o.safeLong("netTokens"),
            uncachedInput = uncached,
            cacheRead = read,
            cacheWrite = write,
            output = o.safeLong("output"),
            reasoning = o.safeLong("reasoning"),
            calls = o.safeLong("calls"),
            archiveTotal = o.safeLong("archiveTotal"),
            archiveCalls = o.safeLong("archiveCalls"),
            apiUsd = apiUsd,
            apiArchiveUsd = archUsd,
            apiBreakdownUsd = if (o.has("apiBreakdownUsd")) o.safeDouble("apiBreakdownUsd") else (apiUsd - archUsd).coerceAtLeast(0.0),
            cacheSavedUsd = o.safeDouble("cacheSavedUsd"),
            cacheHitRate = if (o.has("cacheHitRate") && !o.isNull("cacheHitRate")) o.safeDouble("cacheHitRate").coerceIn(0.0, 1.0)
            else if (base > 0L) read.toDouble() / base else 0.0,
            unpricedTokens = o.safeLong("unpricedTokens"),
        )
    }

    private fun parseStatsMap(o: JSONObject?): Map<String, TokenStats> {
        val out = linkedMapOf<String, TokenStats>()
        o ?: return out
        for (k in o.keys()) o.optJSONObject(k)?.let { out[k] = parseStats(it) }
        return out
    }

    private fun parseSlice(o: JSONObject?) = TokenSlice(o.safeLong("totalTokens"), o.safeLong("netTokens"), o.safeLong("archiveTotal"))

    private fun parseSliceMap(o: JSONObject?): Map<String, TokenSlice> {
        val out = linkedMapOf<String, TokenSlice>()
        o ?: return out
        for (k in o.keys()) o.optJSONObject(k)?.let { out[k] = parseSlice(it) }
        return out
    }

    private fun parsePeak(o: JSONObject?): TokenPeak? {
        o ?: return null
        val date = o.str("date") ?: return null
        val t = o.safeLong("totalTokens")
        return if (t > 0) TokenPeak(date, t) else null
    }

    private fun parseTotals(o: JSONObject?): TokenLedgerTotals {
        if (o == null) return TokenLedgerTotals()
        val month = parseStats(o.optJSONObject("month"))
        val selected = if (o.has("selected") && !o.isNull("selected")) parseStats(o.optJSONObject("selected")) else month
        val tc = o.optJSONObject("todayCompare")
        val info = o.optJSONObject("selectedMonthInfo")
        return TokenLedgerTotals(
            today = parseStats(o.optJSONObject("today")),
            yesterday = parseStats(o.optJSONObject("yesterday")),
            all = parseStats(o.optJSONObject("all")),
            selected = selected,
            todayCompare = TokenTodayCompare(
                sameHourTotalPct = tc.optDoubleNullable("sameHourTotalPct"),
                sameHourNetPct = tc.optDoubleNullable("sameHourNetPct"),
                hasSameHour = tc != null,
                fullDayTotalPct = tc.optDoubleNullable("fullDayTotalPct") ?: o.optDoubleNullable("todayVsYesterdayPct"),
                fullDayNetPct = tc.optDoubleNullable("fullDayNetPct") ?: o.optDoubleNullable("todayVsYesterdayNetPct"),
            ),
            selectedMonthInfo = info?.str("month")?.let {
                TokenMonthInfo(it, info.optBoolean("isCurrent", false), info.optInt("daysInMonth", 0), info.optInt("daysElapsed", 0))
            },
            spanDays = o.optInt("spanDays", 0),
            firstDate = o.str("firstDate"),
        )
    }

    private fun parseTrend(o: JSONObject, monthly: Boolean): TokenTrendEntry {
        val key = if (monthly) o.str("month") ?: o.str("date").orEmpty() else o.str("date") ?: o.str("month").orEmpty()
        return TokenTrendEntry(
            key = key,
            totalTokens = o.safeLong("totalTokens"),
            netTokens = o.safeLong("netTokens"),
            archiveTotal = o.safeLong("archiveTotal"),
            byPlatform = parseSliceMap(o.optJSONObject("byPlatform")),
            byFamily = parseSliceMap(o.optJSONObject("byFamily")),
            verifiedPeak = parsePeak(o.optJSONObject("verifiedPeakDay")),
            apiUsd = o.safeDouble("apiUsd"),
            apiArchiveUsd = o.safeDouble("apiArchiveUsd"),
            unpricedTokens = o.safeLong("unpricedTokens"),
        )
    }

    private fun parseModel(o: JSONObject): TokenModelRow? {
        val name = o.str("displayName") ?: o.str("model") ?: return null
        val platform = o.str("platform") ?: "codex"
        val apiUsd = o.safeDouble("apiUsd")
        return TokenModelRow(
            key = o.str("key") ?: "$platform|$name",
            platform = platform,
            family = o.str("family") ?: "other",
            displayName = name,
            calls = o.safeLong("calls"),
            totalTokens = o.safeLong("totalTokens"),
            netTokens = o.safeLong("netTokens"),
            archiveTotal = o.safeLong("archiveTotal"),
            apiBreakdownUsd = if (o.has("apiBreakdownUsd")) o.safeDouble("apiBreakdownUsd") else (apiUsd - o.safeDouble("apiArchiveUsd")).coerceAtLeast(0.0),
            apiUsd = apiUsd,
            unpricedTokens = o.safeLong("unpricedTokens"),
        )
    }

    private fun parseHeatmap(o: JSONObject?): TokenHeatmapSummary {
        if (o == null) return TokenHeatmapSummary()
        val streak = o.optJSONObject("streak")
        val legacy = o.optJSONObject("peakDay")
        return TokenHeatmapSummary(
            longestStreak = streak?.optInt("longest", 0) ?: 0,
            currentStreak = streak?.optInt("current", 0) ?: 0,
            activeDays = streak?.optInt("activeDays", 0) ?: 0,
            verifiedPeak = parsePeak(o.optJSONObject("verifiedPeakDay")),
            legacyPeak = if (legacy != null && legacy.safeLong("archiveTotal") <= 0L) parsePeak(legacy) else null,
        )
    }

    private fun parseDims(o: JSONObject?): Map<String, List<TokenDimRow>> {
        val out = linkedMapOf<String, List<TokenDimRow>>()
        o ?: return out
        for (scope in o.keys()) {
            out[scope] = o.optJSONArray(scope).objects().mapNotNull { r ->
                val id = r.str("id") ?: return@mapNotNull null
                TokenDimRow(id, r.str("label") ?: id, r.safeLong("totalTokens"), r.safeLong("netTokens"), r.safeLong("archiveTotal"), parseSliceMap(r.optJSONObject("platforms")))
            }
        }
        return out
    }

    private fun parseSide(o: JSONObject?): CompareSide {
        if (o == null) return CompareSide()
        val total = o.safeLong("totalTokens")
        val arch = o.safeLong("archiveTotal")
        return CompareSide(
            totalTokens = total,
            netTokens = o.safeLong("netTokens"),
            verifiedTokens = if (o.has("verifiedTokens")) o.safeLong("verifiedTokens") else (total - arch).coerceAtLeast(0L),
            archiveTotal = arch,
            byPlatform = parseSliceMap(o.optJSONObject("byPlatform")),
            byFamily = parseSliceMap(o.optJSONObject("byFamily")),
        )
    }

    private fun parseMovers(a: JSONArray?): List<CompareMover> = a.objects().mapNotNull { m ->
        val name = m.str("displayName") ?: return@mapNotNull null
        val delta = m.safeLong("delta")
        CompareMover(
            key = m.str("key") ?: name,
            platform = m.str("platform").orEmpty(),
            displayName = name,
            delta = delta,
            verifiedDelta = if (m.has("verifiedDelta")) m.safeLong("verifiedDelta") else delta,
        )
    }

    private fun parseCompare(o: JSONObject?): TokenCompare? {
        if (o == null) return null
        val prevMonth = o.str("previousMonth") ?: return null
        val hoursRaw = if (o.has("hours") && !o.isNull("hours")) o.optInt("hours", 0) else null
        return TokenCompare(
            previousMonth = prevMonth,
            daysPrevious = o.optJSONObject("days")?.optInt("previous", 0) ?: 0,
            hours = hoursRaw,
            current = parseSide(o.optJSONObject("current")),
            previous = parseSide(o.optJSONObject("previous")),
            archiveAffected = o.optBoolean("archiveAffected", false),
            topModels = parseMovers(o.optJSONArray("topModels")),
            topModelsVerified = if (o.has("topModelsVerified")) parseMovers(o.optJSONArray("topModelsVerified")) else parseMovers(o.optJSONArray("topModels")),
        )
    }

    private fun parseRoi(o: JSONObject?): TokenRoi? {
        if (o == null) return null
        val per = linkedMapOf<String, TokenRoiPlatform>()
        o.optJSONObject("perPlatform")?.let { p ->
            for (k in p.keys()) p.optJSONObject(k)?.let {
                per[k] = TokenRoiPlatform(
                    subscriptionUsd = it.safeDouble("subscriptionUsd"),
                    totalSubscriptionUsd = it.safeDouble("totalSubscriptionUsd"),
                    monthApiBreakdownUsd = it.safeDouble("monthApiBreakdownUsd"),
                    monthApiArchiveUsd = it.safeDouble("monthApiArchiveUsd"),
                    totalApiBreakdownUsd = it.safeDouble("totalApiBreakdownUsd"),
                    totalApiArchiveUsd = it.safeDouble("totalApiArchiveUsd"),
                )
            }
        }
        return TokenRoi(
            monthApiUsd = o.safeDouble("monthApiUsd"),
            monthApiBreakdownUsd = if (o.has("monthApiBreakdownUsd")) o.safeDouble("monthApiBreakdownUsd") else o.safeDouble("monthApiUsd"),
            monthApiArchiveUsd = o.safeDouble("monthApiArchiveUsd"),
            totalApiUsd = o.safeDouble("totalApiUsd"),
            totalApiBreakdownUsd = if (o.has("totalApiBreakdownUsd")) o.safeDouble("totalApiBreakdownUsd") else o.safeDouble("totalApiUsd"),
            totalApiArchiveUsd = o.safeDouble("totalApiArchiveUsd"),
            monthMultiple = o.safeDouble("monthMultiple"),
            totalMultiple = o.safeDouble("totalMultiple"),
            hasBreakdown = o.has("monthApiBreakdownUsd") && per.isNotEmpty(),
            perPlatform = per,
        )
    }

    private fun parsePhysical(o: JSONObject) = TokenPhysicalScope(o.safeDouble("sanTiSets"), o.safeDouble("a4Pages"), o.safeDouble("a4HeightM"))

    fun platformLabel(id: String): String = when (id.lowercase()) {
        "codex" -> "Codex"
        "antigravity" -> "反重力"
        "claude" -> "独立 Claude"
        "dsh" -> "DSH 直连"
        else -> id
    }

    fun familyLabel(id: String): String = when (id.lowercase()) {
        "openai" -> "OpenAI"
        "gemini" -> "Gemini"
        "claude" -> "Claude"
        "deepseek" -> "DeepSeek"
        "other" -> "其他"
        else -> id
    }

    /** Known ids first in their fixed order, then anything new in the order it arrived. Nothing is dropped. */
    fun orderedIds(known: List<String>, present: Collection<String>): List<String> =
        known.filter { it in present } + present.filter { it !in known }.distinct()

    private fun JSONObject?.safeLong(key: String): Long {
        if (this == null || !has(key) || isNull(key)) return 0L
        val d = optDouble(key, Double.NaN)
        return if (d.isFinite()) d.roundToLong() else 0L
    }

    private fun JSONObject?.safeDouble(key: String): Double {
        if (this == null || !has(key) || isNull(key)) return 0.0
        val d = optDouble(key, Double.NaN)
        return if (d.isFinite()) d else 0.0
    }

    private fun JSONObject?.optDoubleNullable(key: String): Double? {
        if (this == null || !has(key) || isNull(key)) return null
        val d = optDouble(key, Double.NaN)
        return if (d.isFinite()) d else null
    }

    private fun JSONArray?.strings(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { i -> if (isNull(i)) null else optString(i).takeIf { it.isNotBlank() } }
    }
}
