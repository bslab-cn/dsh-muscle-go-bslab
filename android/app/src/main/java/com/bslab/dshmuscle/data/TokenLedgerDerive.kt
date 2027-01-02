package com.bslab.dshmuscle.data

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/** Formatting for the ledger page only. The rest of the app keeps its own formatters. */
object LedgerFormat {
    const val THIN = "\u2009"

    data class Amount(val number: String, val unit: String)

    /** 1 亿 and up: 1.23 亿; 1 万 up to 1 亿: whole 万 with thousands separators; below: whole number with separators. */
    fun split(n: Long): Amount {
        val a = abs(n.toDouble())
        val sign = if (n < 0) "-" else ""
        return when {
            a >= 1e8 -> Amount(sign + String.format(Locale.US, "%,.2f", a / 1e8), "亿")
            a >= 1e4 -> Amount(sign + String.format(Locale.US, "%,d", (a / 1e4).roundToLong()), "万")
            else -> Amount(sign + String.format(Locale.US, "%,d", a.roundToLong()), "")
        }
    }

    fun tokens(n: Long): String = split(n).let { if (it.unit.isEmpty()) it.number else it.number + THIN + it.unit }

    fun signedTokens(n: Long): String = (if (n > 0) "+" else if (n < 0) "−" else "") + tokens(abs(n))

    /** [pct] is already in percent, the way the plugin sends it. */
    fun signedPct(pct: Double): String =
        (if (pct > 0) "+" else if (pct < 0) "−" else "") + String.format(Locale.US, "%.1f%%", abs(pct))

    fun pct(fraction: Double, digits: Int = 0): String = String.format(Locale.US, "%.${digits}f%%", fraction * 100.0)

    fun usd(v: Double): String {
        if (!v.isFinite()) return "$0"
        val a = abs(v)
        val sign = if (v < 0) "-" else ""
        return if (a >= 100.0) sign + "$" + String.format(Locale.US, "%,d", a.roundToLong()) else sign + "$" + String.format(Locale.US, "%.2f", a)
    }

    fun multiple(v: Double): String = String.format(Locale.US, if (v < 10) "%.2f 倍" else if (v < 1000) "%.1f 倍" else "%,.0f 倍", v)

    fun monthShort(month: String): String = (month.substring(5).toIntOrNull() ?: 0).toString() + " 月"
    fun monthCompact(month: String): String = month.take(4) + "." + (month.substring(5).toIntOrNull() ?: 0)
    fun monthFull(month: String): String = month.take(4) + " 年 " + monthShort(month)
    fun dayText(date: String): String = "${date.substring(5, 7).toInt()} 月 ${date.substring(8, 10).toInt()} 日"

    fun adaptive(v: Double): String = when {
        !v.isFinite() -> "0"
        v >= 100 -> String.format(Locale.US, "%,d", v.roundToLong())
        v >= 10 -> String.format(Locale.US, "%.1f", v)
        else -> String.format(Locale.US, "%.2f", v)
    }

    fun length(meters: Double): String = when {
        meters >= 1000 -> String.format(Locale.US, "%.2f km", meters / 1000)
        meters >= 1 -> String.format(Locale.US, "%.1f m", meters)
        else -> String.format(Locale.US, "%.1f cm", meters * 100)
    }

    /** Axis label for a round step: always whole numbers. */
    fun axis(v: Long): String = when {
        v >= 100_000_000L && v % 100_000_000L == 0L -> "${v / 100_000_000L}亿"
        v >= 10_000L && v % 10_000L == 0L -> String.format(Locale.US, "%,d万", v / 10_000L)
        else -> String.format(Locale.US, "%,d", v)
    }
}

enum class LedgerMetric { Total, Net }

enum class AmountKind { Known, LowerBound, Unknown }

data class LedgerAmount(val value: Long, val kind: AmountKind)

/** Net use leaves out the archive. With some archive the figure is a floor; with only archive it is unknown. */
fun ledgerAmount(total: Long, net: Long, archive: Long, metric: LedgerMetric): LedgerAmount = when {
    metric == LedgerMetric.Total -> LedgerAmount(total, AmountKind.Known)
    archive > 0 && archive >= total -> LedgerAmount(0, AmountKind.Unknown)
    archive > 0 -> LedgerAmount(net, AmountKind.LowerBound)
    else -> LedgerAmount(net, AmountKind.Known)
}

fun LedgerAmount.text(): String = when (kind) {
    AmountKind.Unknown -> "未知"
    AmountKind.LowerBound -> "≥ " + LedgerFormat.tokens(value)
    AmountKind.Known -> LedgerFormat.tokens(value)
}

data class CompareLine(
    val noBasis: Boolean,
    val verified: Boolean,
    val pct: Double,
    val delta: Long,
    val previousMonth: String,
    val note: String?,
)

data class TodayLine(val amount: LedgerAmount, val pct: Double?, val hasComparison: Boolean)

data class ShareRow(val id: String, val current: LedgerAmount, val previous: LedgerAmount?, val share: Double, val archiveTotal: Long)

data class ValuationRow(val id: String, val detailUsd: Double, val archiveUsd: Double, val feeUsd: Double, val multiple: Double?, val used: Boolean = true) {
    val totalUsd: Double get() = detailUsd + archiveUsd
}

/** One month of the valuation list. */
data class ValuationMonth(val month: String, val totalUsd: Double, val archiveUsd: Double, val unpricedTokens: Long) {
    val detailUsd: Double get() = (totalUsd - archiveUsd).coerceAtLeast(0.0)
}

data class Valuation(
    val detailUsd: Double,
    val archiveUsd: Double,
    val multiple: Double?,
    val feeUsd: Double,
    val unpricedTokens: Long,
    val rows: List<ValuationRow>,
    /** The same multiple for the part with a breakdown only; null when there is no archive in it. */
    val detailMultiple: Double? = null,
    val allTimeUsd: Double = 0.0,
    val months: List<ValuationMonth> = emptyList(),
) {
    val totalUsd: Double get() = detailUsd + archiveUsd
}

data class ChartBar(val entry: TokenTrendEntry, val label: String, val monthStart: Boolean, val value: Long, val isPeak: Boolean)

enum class ChartMode { Daily, Recent30, Monthly }

data class ChartModel(val mode: ChartMode, val bars: List<ChartBar>, val max: Long, val ticks: List<Long>)

data class FactItem(val label: String, val text: String)

data class CompositionSegment(val id: String, val label: String, val value: Long)

data class PeriodRow(val label: String, val tokens: Long, val share: Double)

data class DimLine(val label: String, val amount: LedgerAmount, val share: Double)

object LedgerDerive {
    fun isAll(s: TokenLedgerSummary) = s.view == "all"

    fun isCurrentMonth(s: TokenLedgerSummary): Boolean {
        if (isAll(s)) return false
        s.totals.selectedMonthInfo?.let { return it.isCurrent }
        return s.today != null && s.selectedMonth != null && s.today.take(7) == s.selectedMonth
    }

    fun windowNote(c: TokenCompare): String {
        val prev = LedgerFormat.monthShort(c.previousMonth)
        val d = c.daysPrevious
        val h = c.hours ?: return prev + "全月"
        return when {
            h == 0 -> if (d > 1) "$prev 1–${d - 1} 日全天" else prev + "，本月刚过零点，暂无可比的完整小时"
            d == 1 -> "$prev 1 日 0–$h 点"
            else -> "$prev 1–${d - 1} 日全天，加 $d 日 0–$h 点"
        }
    }

    fun heroCompare(s: TokenLedgerSummary, metric: LedgerMetric): CompareLine? {
        val c = s.compare ?: return null
        if (isAll(s)) return null
        val verified = metric == LedgerMetric.Total && c.archiveAffected
        val cur = when { metric == LedgerMetric.Net -> c.current.netTokens; verified -> c.current.verifiedTokens; else -> c.current.totalTokens }
        val prev = when { metric == LedgerMetric.Net -> c.previous.netTokens; verified -> c.previous.verifiedTokens; else -> c.previous.totalTokens }
        val notes = buildList {
            if (c.hours != null) add("按 " + windowNote(c) + "计")
            if (verified) add("归档，日期为暂记，不参与比较")
        }
        if (prev <= 0L) return CompareLine(true, verified, 0.0, 0, c.previousMonth, notes.joinToString("；").ifEmpty { null })
        return CompareLine(false, verified, (cur - prev).toDouble() / prev * 100.0, cur - prev, c.previousMonth, notes.joinToString("；").ifEmpty { null })
    }

    fun todayLine(s: TokenLedgerSummary, metric: LedgerMetric): TodayLine? {
        if (!isCurrentMonth(s)) return null
        val t = s.totals.today
        val tc = s.totals.todayCompare
        val pct = if (metric == LedgerMetric.Net) tc.sameHourNetPct else tc.sameHourTotalPct
        return TodayLine(ledgerAmount(t.totalTokens, t.netTokens, t.archiveTotal, metric), pct, tc.hasSameHour)
    }

    fun heroAmount(s: TokenLedgerSummary, metric: LedgerMetric): LedgerAmount {
        val t = s.totals.selected
        return ledgerAmount(t.totalTokens, t.netTokens, t.archiveTotal, metric)
    }

    fun platformIds(s: TokenLedgerSummary): List<String> {
        val present = LinkedHashSet<String>()
        present += s.byPlatform.keys
        s.compare?.let { present += it.current.byPlatform.keys; present += it.previous.byPlatform.keys }
        s.daily.forEach { present += it.byPlatform.keys }
        s.monthly.forEach { present += it.byPlatform.keys }
        s.recent30.forEach { present += it.byPlatform.keys }
        return TokenLedgerModel.orderedIds(TokenLedgerModel.PLATFORM_ORDER, present)
    }

    fun familyIds(s: TokenLedgerSummary): List<String> {
        val present = LinkedHashSet<String>()
        present += s.byFamily.keys
        s.compare?.let { present += it.current.byFamily.keys; present += it.previous.byFamily.keys }
        s.byModel.forEach { present += it.family }
        return TokenLedgerModel.orderedIds(TokenLedgerModel.FAMILY_ORDER, present)
    }

    /** The denominator is the sum of every entry, including ones this app has never heard of. */
    fun shareRows(s: TokenLedgerSummary, family: Boolean, metric: LedgerMetric): List<ShareRow> {
        val cur = if (family) s.byFamily else s.byPlatform
        val prevMap = if (isAll(s)) null else s.compare?.previous?.let { if (family) it.byFamily else it.byPlatform }
        val ids = if (family) familyIds(s) else platformIds(s)
        fun value(total: Long, net: Long) = if (metric == LedgerMetric.Net) net else total
        val denom = ids.sumOf { id -> cur[id]?.let { value(it.totalTokens, it.netTokens) } ?: 0L }
        return ids.mapNotNull { id ->
            val c = cur[id]
            val p = prevMap?.get(id)
            val cv = c?.let { value(it.totalTokens, it.netTokens) } ?: 0L
            val pv = p?.let { value(it.totalTokens, it.netTokens) } ?: 0L
            if (cv <= 0L && pv <= 0L && (c?.archiveTotal ?: 0L) <= 0L) return@mapNotNull null
            ShareRow(
                id = id,
                current = ledgerAmount(c?.totalTokens ?: 0L, c?.netTokens ?: 0L, c?.archiveTotal ?: 0L, metric),
                previous = p?.let { ledgerAmount(it.totalTokens, it.netTokens, it.archiveTotal, metric) },
                share = if (denom > 0) cv.toDouble() / denom else 0.0,
                archiveTotal = c?.archiveTotal ?: 0L,
            )
        }
    }

    fun movers(s: TokenLedgerSummary): List<Pair<String, Long>> {
        val c = s.compare ?: return emptyList()
        if (isAll(s)) return emptyList()
        return if (c.archiveAffected) c.topModelsVerified.map { it.displayName to it.verifiedDelta } else c.topModels.map { it.displayName to it.delta }
    }

    fun monthFacts(s: TokenLedgerSummary): List<FactItem> {
        val t = s.totals.selected
        val out = mutableListOf<FactItem>()
        val net = ledgerAmount(t.totalTokens, t.netTokens, t.archiveTotal, LedgerMetric.Net)
        out += FactItem("净消耗", net.text())
        if (t.uncachedInput + t.cacheRead + t.cacheWrite > 0L) out += FactItem("缓存命中率", LedgerFormat.pct(t.cacheHitRate, 1))
        val calls = (t.calls - t.archiveCalls).coerceAtLeast(0L)
        if (calls > 0L) {
            out += FactItem("调用次数", String.format(Locale.US, "%,d", calls))
            out += FactItem("单次平均", LedgerFormat.tokens(t.verifiedTokens / calls))
        }
        return out
    }

    fun valuation(s: TokenLedgerSummary): Valuation? {
        val roi = s.roi ?: return null
        val all = isAll(s)
        val unpriced = s.totals.selected.unpricedTokens
        val months = s.monthly.filter { it.totalTokens > 0L }.map { ValuationMonth(it.key, it.apiUsd, it.apiArchiveUsd, it.unpricedTokens) }.sortedByDescending { it.month }
        if (!roi.hasBreakdown) {
            // Plugins before 0.3.0: one estimate and one multiple, nothing per platform.
            val usd = if (all) roi.totalApiUsd else roi.monthApiUsd
            val m = if (all) roi.totalMultiple else roi.monthMultiple
            if (usd <= 0.0) return null
            return Valuation(usd, 0.0, m.takeIf { it > 0.0 }, 0.0, unpriced, emptyList(), allTimeUsd = roi.totalApiUsd, months = months)
        }
        val ids = TokenLedgerModel.orderedIds(TokenLedgerModel.PLATFORM_ORDER, roi.perPlatform.keys)
        val rows = ids.map { id ->
            val p = roi.perPlatform.getValue(id)
            val detail = if (all) p.totalApiBreakdownUsd else p.monthApiBreakdownUsd
            val arch = if (all) p.totalApiArchiveUsd else p.monthApiArchiveUsd
            val used = (s.byPlatform[id]?.totalTokens ?: 0L) > 0L
            // Same rule as the all-time figure: a month counts the fee of platforms used in it, so months add up to the total.
            val fee = if (all) p.totalSubscriptionUsd else if (used) p.subscriptionUsd else 0.0
            ValuationRow(id, detail, arch, fee, if (fee > 0.0 && detail + arch > 0.0) (detail + arch) / fee else null, used)
        }
        val counted = ids.filter { roi.perPlatform.getValue(it).subscriptionUsd > 0.0 }
        val num = counted.sumOf { id -> rows.first { it.id == id }.totalUsd }
        val numDetail = counted.sumOf { id -> rows.first { it.id == id }.detailUsd }
        val den = counted.sumOf { id -> rows.first { it.id == id }.feeUsd }
        return Valuation(
            detailUsd = if (all) roi.totalApiBreakdownUsd else roi.monthApiBreakdownUsd,
            archiveUsd = if (all) roi.totalApiArchiveUsd else roi.monthApiArchiveUsd,
            multiple = if (den > 0.0 && num > 0.0) num / den else null,
            feeUsd = den,
            unpricedTokens = unpriced,
            rows = rows,
            detailMultiple = if (den > 0.0 && numDetail > 0.0 && numDetail < num) numDetail / den else null,
            allTimeUsd = roi.totalApiUsd,
            months = months,
        )
    }

    fun modelValueText(m: TokenModelRow): String? = when {
        m.unpricedTokens > 0L && m.unpricedTokens >= m.totalTokens - m.archiveTotal -> "未定价"
        m.apiUsd > 0.0 -> LedgerFormat.usd(m.apiUsd) + if (m.unpricedTokens > 0L) " 起" else ""
        else -> null
    }

    /** A month or platform with use but no price says so; it is never shown as $0. */
    fun valueText(usd: Double, unpricedTokens: Long): String = if (usd > 0.0) LedgerFormat.usd(usd) else if (unpricedTokens > 0L) "未定价" else "—"

    fun composition(s: TokenLedgerSummary): List<CompositionSegment> {
        val st = s.composition[if (isAll(s)) "all" else "month"] ?: s.totals.selected
        val list = listOf(
            CompositionSegment("uncached", "未缓存输入", st.uncachedInput),
            CompositionSegment("read", "缓存读取", st.cacheRead),
            CompositionSegment("write", "缓存写入", st.cacheWrite),
            CompositionSegment("output", "输出", st.output),
            CompositionSegment("archive", "归档，无明细", st.archiveTotal),
        )
        return if (list.sumOf { it.value } > 0L) list else emptyList()
    }

    fun reasoningTokens(s: TokenLedgerSummary): Long =
        (s.composition[if (isAll(s)) "all" else "month"] ?: s.totals.selected).reasoning

    fun periods(s: TokenLedgerSummary): List<PeriodRow> {
        val byHour = LongArray(24)
        s.hourly.forEach { byHour[it.hour] += it.totalTokens }
        val defs = listOf("凌晨 0–5 点" to 0..5, "上午 6–11 点" to 6..11, "下午 12–17 点" to 12..17, "晚间 18–23 点" to 18..23)
        val sums = defs.map { (_, r) -> r.sumOf { byHour[it] } }
        val total = sums.sum()
        if (total <= 0L) return emptyList()
        return defs.mapIndexed { i, d -> PeriodRow(d.first, sums[i], sums[i].toDouble() / total) }
    }

    fun peakDay(s: TokenLedgerSummary): TokenPeak? {
        val h = s.heatmap
        return h.verifiedPeak ?: h.legacyPeak
    }

    private fun splitOrigin(rows: List<TokenDimRow>): List<TokenDimRow> {
        val out = mutableListOf<TokenDimRow>()
        for (r in rows) {
            val agy = if (r.id == "unknown") r.platforms["antigravity"] else null
            if (agy != null && agy.totalTokens > 0L) {
                out += r.copy(id = "unknown-agy", label = "反重力未提供", totalTokens = agy.totalTokens, netTokens = agy.netTokens, archiveTotal = agy.archiveTotal)
                val rest = r.copy(totalTokens = r.totalTokens - agy.totalTokens, netTokens = r.netTokens - agy.netTokens, archiveTotal = r.archiveTotal - agy.archiveTotal)
                if (rest.totalTokens > 0L) out += rest
            } else out += r
        }
        return out.sortedByDescending { it.totalTokens }
    }

    fun dimLines(s: TokenLedgerSummary, origin: Boolean, metric: LedgerMetric): List<DimLine> {
        val scope = if (isAll(s)) "all" else "month"
        val raw = (if (origin) s.byOrigin else s.byEffort)[scope].orEmpty()
        val rows = (if (origin) splitOrigin(raw) else raw).filter { it.totalTokens > 0L }
        fun v(r: TokenDimRow) = if (metric == LedgerMetric.Net) r.netTokens else r.totalTokens
        val denom = rows.sumOf { v(it) }
        return rows.map { DimLine(it.label, ledgerAmount(it.totalTokens, it.netTokens, it.archiveTotal, metric), if (denom > 0) v(it).toDouble() / denom else 0.0) }
    }

    fun conversions(s: TokenLedgerSummary): List<FactItem> {
        val sc = s.physicalScopes[if (isAll(s)) "all" else "month"] ?: return emptyList()
        if (sc.a4Pages <= 0.0 && sc.sanTiSets <= 0.0) return emptyList()
        return listOf(
            FactItem("阅读《三体》三部曲", LedgerFormat.adaptive(sc.sanTiSets) + " 套"),
            FactItem("A4 纸摞起来", LedgerFormat.length(sc.a4HeightM) + "，约 " + LedgerFormat.adaptive(sc.a4Pages) + " 张"),
        )
    }

    /** Plain statements taken from the numbers themselves. Only the ones already true are listed. */
    fun records(s: TokenLedgerSummary): List<String> {
        val out = mutableListOf<String>()
        val total = s.totals.all.totalTokens
        val steps = listOf(100_000_000_000L to "1,000 亿", 10_000_000_000L to "100 亿", 1_000_000_000L to "10 亿")
        steps.firstOrNull { total >= it.first }?.let { out += "累计超过 ${it.second}" }
        val bestMonth = s.monthly.maxOfOrNull { it.totalTokens } ?: 0L
        listOf(10_000_000_000L to "100 亿", 1_000_000_000L to "10 亿").firstOrNull { bestMonth >= it.first }?.let { out += "单月超过 ${it.second}" }
        val longest = s.heatmap.longestStreak
        listOf(100, 30, 14).firstOrNull { longest >= it }?.let { out += "连续使用超过 $it 天" }
        if (s.totals.all.cacheHitRate >= 0.85) out += "缓存命中率超过 85%"
        val used = s.monthly.flatMap { m -> m.byPlatform.filter { it.value.totalTokens > 0L }.keys }.toSet().size
        if (used >= 2) out += "用过 $used 个平台"
        return out
    }

    // ---- chart -----------------------------------------------------------

    fun niceTicks(max: Long): List<Long> {
        if (max <= 0L) return listOf(0L)
        val rough = max / 3.0
        val exp = 10.0.pow(floor(log10(rough)))
        val f = rough / exp
        val step = (if (f <= 1) 1.0 else if (f <= 2) 2.0 else if (f <= 5) 5.0 else 10.0) * exp
        val stepL = step.roundToLong().coerceAtLeast(1L)
        val top = ((max + stepL - 1) / stepL) * stepL
        return (0..(top / stepL)).map { it * stepL }
    }

    fun chart(s: TokenLedgerSummary, metric: LedgerMetric): ChartModel {
        fun value(e: TokenTrendEntry) = if (metric == LedgerMetric.Net) e.netTokens else e.totalTokens
        val mode: ChartMode
        val entries: List<TokenTrendEntry>
        var peakKey: String? = null
        if (isAll(s)) {
            mode = ChartMode.Monthly
            entries = s.monthly.takeLast(24)
            peakDay(s)?.let { peakKey = it.date.take(7) }
        } else {
            val info = s.totals.selectedMonthInfo
            val elapsed = info?.daysElapsed ?: s.daily.size
            val shortMonth = isCurrentMonth(s) && elapsed < 7 && s.recent30.isNotEmpty()
            mode = if (shortMonth) ChartMode.Recent30 else ChartMode.Daily
            entries = when {
                shortMonth -> s.recent30
                isCurrentMonth(s) && elapsed in 1 until s.daily.size -> s.daily.take(elapsed)
                else -> s.daily
            }
            // The mark belongs to the days on screen: the 30-day view spans two months, so look at both.
            val shown = entries.mapTo(HashSet()) { it.key }
            val peaks = s.monthly.mapNotNull { it.verifiedPeak }.ifEmpty { listOfNotNull(s.heatmap.legacyPeak) }
            peakKey = peaks.filter { it.date in shown }.maxByOrNull { it.totalTokens }?.date
        }
        val bars = entries.mapIndexed { i, e ->
            val label = if (mode == ChartMode.Monthly) LedgerFormat.monthShort(e.key).replace(" ", "") else e.key.takeLast(2).trimStart('0').ifEmpty { "0" }
            val boundary = mode == ChartMode.Recent30 && i > 0 && e.key.take(7) != entries[i - 1].key.take(7)
            ChartBar(e, label, boundary, value(e), e.key == peakKey)
        }
        val max = bars.maxOfOrNull { it.value } ?: 0L
        return ChartModel(mode, bars, max, niceTicks(max))
    }

    /** Per-platform numbers of one bar, for the line under the chart. */
    fun barBreakdown(s: TokenLedgerSummary, e: TokenTrendEntry, metric: LedgerMetric): List<Triple<String, LedgerAmount, Long>> {
        val ids = TokenLedgerModel.orderedIds(TokenLedgerModel.PLATFORM_ORDER, e.byPlatform.keys.ifEmpty { platformIds(s).toSet() })
        return ids.mapNotNull { id ->
            val sl = e.byPlatform[id] ?: return@mapNotNull null
            if (sl.totalTokens <= 0L) return@mapNotNull null
            Triple(id, ledgerAmount(sl.totalTokens, sl.netTokens, sl.archiveTotal, metric), sl.archiveTotal)
        }
    }
}
