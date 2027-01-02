package com.bslab.dshmuscle.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** All data below is made up. */
class TokenLedgerModelTest {

    private fun slim(total: Long, net: Long, arch: Long = 0L) = """{"totalTokens":$total,"netTokens":$net,"archiveTotal":$arch}"""

    private fun stats(total: Long, net: Long, arch: Long = 0L, extra: String = "") =
        """{"totalTokens":$total,"netTokens":$net,"archiveTotal":$arch,"uncachedInput":${total / 10},"cacheRead":${total / 2},"cacheWrite":${total / 20},"output":${total / 5},"reasoning":${total / 50},"calls":100,"archiveCalls":${if (arch > 0) 10 else 0}$extra}"""

    private fun summaryJson(
        view: String = "month",
        archive: Long = 40_000_000L,
        withNew: Boolean = true,
        unknownPlatform: Boolean = true,
    ): String {
        val extraPlat = if (unknownPlatform) ""","zeta":${stats(30_000_000, 6_000_000)}""" else ""
        val extraSlim = if (unknownPlatform) ""","zeta":${slim(3_000_000, 600_000)}""" else ""
        val total = 400_000_000L + 30_000_000L * (if (unknownPlatform) 1 else 0)
        val newStats = if (withNew) ""","apiArchiveUsd":12.5,"apiBreakdownUsd":100.0,"unpricedTokens":5000""" else ""","apiUsd":112.5"""
        val compare = if (withNew) """
          "compare": {"month":"2026-12","previousMonth":"2026-11","isPartial":true,"days":{"current":10,"previous":10},"hours":7,
            "current": {"totalTokens":300000000,"netTokens":90000000,"verifiedTokens":260000000,"archiveTotal":40000000,
               "byPlatform":{"codex":${slim(100_000_000, 30_000_000)},"dsh":${slim(50_000_000, 10_000_000)}},
               "byFamily":{"deepseek":${slim(50_000_000, 10_000_000)}}},
            "previous": {"totalTokens":200000000,"netTokens":60000000,"verifiedTokens":200000000,"archiveTotal":0,
               "byPlatform":{"codex":${slim(80_000_000, 20_000_000)}},"byFamily":{}},
            "archiveAffected": true,
            "topModels":[{"key":"codex|m1","platform":"codex","displayName":"模型甲","delta":100000000}],
            "topModelsVerified":[{"key":"codex|m1","platform":"codex","displayName":"模型甲","delta":100000000,"verifiedDelta":60000000}]
          },""" else ""
        val roi = if (withNew) """
          "fun": {"roi": {"monthApiUsd":112.5,"monthApiBreakdownUsd":100,"monthApiArchiveUsd":12.5,"totalApiUsd":1125,"totalApiBreakdownUsd":1000,"totalApiArchiveUsd":125,
            "monthMultiple":9.9,"totalMultiple":9.9,
            "perPlatform":{
              "codex":{"subscriptionUsd":20,"totalSubscriptionUsd":60,"monthApiBreakdownUsd":40,"monthApiArchiveUsd":12.5,"totalApiBreakdownUsd":400,"totalApiArchiveUsd":125},
              "antigravity":{"subscriptionUsd":250,"totalSubscriptionUsd":750,"monthApiBreakdownUsd":50,"monthApiArchiveUsd":0,"totalApiBreakdownUsd":500,"totalApiArchiveUsd":0},
              "claude":{"subscriptionUsd":0,"totalSubscriptionUsd":0,"monthApiBreakdownUsd":10,"monthApiArchiveUsd":0,"totalApiBreakdownUsd":100,"totalApiArchiveUsd":0},
              "dsh":{"subscriptionUsd":0,"totalSubscriptionUsd":0,"monthApiBreakdownUsd":0,"monthApiArchiveUsd":0,"totalApiBreakdownUsd":0,"totalApiArchiveUsd":0}}},
            "scopes":{"month":{"sanTiSets":3.5,"a4Pages":1000,"a4HeightM":0.1},"all":{"sanTiSets":30,"a4Pages":10000,"a4HeightM":1.0}}},""" else
            """"fun": {"roi": {"monthApiUsd":112.5,"totalApiUsd":1125,"monthMultiple":0.4,"totalMultiple":0.5}},"""
        return """
        {
          "generatedAt":"2027-01-01T06:00:00.000Z","today":"2026-12-10","view":"$view","availableMonths":["2026-11","2026-12"],"selectedMonth":"2026-12",
          "totals":{
            "today":${stats(5_000_000, 1_000_000)},"yesterday":${stats(4_000_000, 900_000)},
            "all":${stats(total * 3, total)},
            "selected":${stats(total, 90_000_000L, archive, newStats)},
            "todayCompare":{"sameHourTotalPct":12.5,"sameHourNetPct":-3.0,"fullDayTotalPct":-80,"fullDayNetPct":-70},
            "selectedMonthInfo":{"month":"2026-12","isCurrent":true,"daysInMonth":31,"daysElapsed":10}
          },
          "daily":[{"date":"2026-12-01",${slim(10, 5).drop(1).dropLast(1)},"byPlatform":{"codex":${slim(10, 5)}}}],
          "monthly":[{"month":"2026-12","totalTokens":$total,"netTokens":1,"archiveTotal":$archive,"verifiedPeakDay":{"date":"2026-12-03","totalTokens":50000000},
             "byPlatform":{"codex":${stats(100, 1)}}}],
          "heatmap":{"streak":{"longest":20,"current":3,"activeDays":40},"peakDay":{"date":"2026-11-30","totalTokens":900000000,"archiveTotal":400000000},
             "verifiedPeakDay":{"date":"2026-12-03","totalTokens":50000000}},
          "byPlatform":{"codex":${stats(100_000_000, 30_000_000, archive)},"antigravity":${stats(120_000_000, 20_000_000)},"claude":${stats(60_000_000, 10_000_000)},"dsh":${stats(90_000_000, 24_000_000)}$extraPlat},
          "byFamily":{"openai":${stats(100_000_000, 30_000_000)},"gemini":${stats(120_000_000, 20_000_000)},"claude":${stats(60_000_000, 10_000_000)},"deepseek":${stats(90_000_000, 24_000_000)},"other":${stats(0, 0)},"aurora":${stats(30_000_000, 6_000_000)}},
          "byModel":[
            {"key":"codex|m1","platform":"codex","family":"openai","displayName":"模型甲","totalTokens":100000000,"netTokens":30000000,"archiveTotal":$archive,"apiUsd":52.5,"apiBreakdownUsd":40,"unpricedTokens":0,"calls":5},
            {"key":"dsh|m2","platform":"dsh","family":"deepseek","displayName":"模型乙","totalTokens":90000000,"netTokens":24000000,"archiveTotal":0,"apiBreakdownUsd":0,"unpricedTokens":90000000,"calls":5}
          ],
          $compare
          $roi
          "sources":{"archiveNote":"备注"}
        }"""
    }

    private fun parse(json: String): TokenLedgerSummary =
        TokenLedgerModel.parse(JSONObject("""{"ok":true,"installed":true,"summary":$json}""")).summary!!

    // ---- units ----

    @Test
    fun unitsFollowTheDesktopRules() {
        assertEquals("205.92" to "亿", LedgerFormat.split(20_592_448_823L).let { it.number to it.unit })
        assertEquals("1.00" to "亿", LedgerFormat.split(100_000_000L).let { it.number to it.unit })
        assertEquals("7,947" to "万", LedgerFormat.split(79_470_000L).let { it.number to it.unit })
        assertEquals("1" to "万", LedgerFormat.split(10_000L).let { it.number to it.unit })
        assertEquals("9,999", LedgerFormat.split(9_999L).number)
        assertEquals("", LedgerFormat.split(9_999L).unit)
        assertEquals("0", LedgerFormat.tokens(0))
        assertEquals("+7,947\u2009万", LedgerFormat.signedTokens(79_470_000L))
        assertEquals("−1.50\u2009亿", LedgerFormat.signedTokens(-150_000_000L))
        assertEquals("−3.0%", LedgerFormat.signedPct(-3.0))
        assertEquals("$7,041", LedgerFormat.usd(7041.4))
        assertEquals("$12.50", LedgerFormat.usd(12.5))
    }

    @Test
    fun niceTicksAreWholeNumbers() {
        val ticks = LedgerDerive.niceTicks(2_170_000_000L)
        assertEquals(0L, ticks.first())
        assertTrue(ticks.last() >= 2_170_000_000L)
        assertTrue(ticks.all { LedgerFormat.axis(it).none { c -> c == '.' } })
        assertEquals("5,000万", LedgerFormat.axis(50_000_000L))
        assertEquals("2亿", LedgerFormat.axis(200_000_000L))
    }

    // ---- platforms and families ----

    @Test
    fun fourPlatformsDeepseekAndUnknownAreAllKept() {
        val s = parse(summaryJson())
        val platforms = LedgerDerive.shareRows(s, family = false, metric = LedgerMetric.Total)
        assertEquals(listOf("codex", "antigravity", "claude", "dsh", "zeta"), platforms.map { it.id })
        // 100 + 120 + 60 + 90 + 30 million: the unknown one counts in the denominator.
        assertEquals(100.0 / 400.0, platforms.first { it.id == "codex" }.share, 1e-9)
        assertEquals(1.0, platforms.sumOf { it.share }, 1e-9)
        val families = LedgerDerive.shareRows(s, family = true, metric = LedgerMetric.Total)
        assertEquals(listOf("openai", "gemini", "claude", "deepseek", "aurora"), families.map { it.id })
        assertEquals("DSH 直连", TokenLedgerModel.platformLabel("dsh"))
        assertEquals("zeta", TokenLedgerModel.platformLabel("zeta"))
        assertEquals("DeepSeek", TokenLedgerModel.familyLabel("deepseek"))
    }

    @Test
    fun shareRowsCarryPreviousPeriod() {
        val s = parse(summaryJson())
        val codex = LedgerDerive.shareRows(s, false, LedgerMetric.Total).first { it.id == "codex" }
        assertEquals(80_000_000L, codex.previous!!.value)
        assertNull(LedgerDerive.shareRows(s, false, LedgerMetric.Total).first { it.id == "claude" }.previous)
    }

    // ---- archive ----

    @Test
    fun archiveAffectedCompareUsesVerifiedFigures() {
        val s = parse(summaryJson())
        val line = LedgerDerive.heroCompare(s, LedgerMetric.Total)!!
        assertTrue(line.verified)
        // 260 million against 200 million.
        assertEquals(30.0, line.pct, 1e-9)
        assertEquals(60_000_000L, line.delta)
        assertTrue(line.note!!.contains("归档，日期为暂记"))
        assertTrue(line.note!!.contains("按 11 月 1–9 日全天，加 10 日 0–7 点计"))
        assertEquals(listOf("模型甲" to 60_000_000L), LedgerDerive.movers(s))
    }

    @Test
    fun netCompareUsesNetFigures() {
        val s = parse(summaryJson())
        val line = LedgerDerive.heroCompare(s, LedgerMetric.Net)!!
        assertFalse(line.verified)
        assertEquals(50.0, line.pct, 1e-9)
    }

    @Test
    fun compareWithoutArchiveUsesPlainTotalsAndModels() {
        val raw = JSONObject(summaryJson())
        raw.getJSONObject("compare").put("archiveAffected", false)
        val s = parse(raw.toString())
        val line = LedgerDerive.heroCompare(s, LedgerMetric.Total)!!
        assertFalse(line.verified)
        assertEquals(50.0, line.pct, 1e-9)
        assertEquals(listOf("模型甲" to 100_000_000L), LedgerDerive.movers(s))
    }

    @Test
    fun peakOnlyUsesVerifiedDay() {
        val s = parse(summaryJson())
        assertEquals("2026-12-03", LedgerDerive.peakDay(s)!!.date)
        val raw = JSONObject(summaryJson())
        raw.getJSONObject("heatmap").remove("verifiedPeakDay")
        // The old peak holds archive, so it must not come back as a fallback.
        assertNull(LedgerDerive.peakDay(parse(raw.toString())))
    }

    @Test
    fun netWithArchiveIsFloorAndOnlyArchiveIsUnknown() {
        assertEquals("≥ 9,000\u2009万", ledgerAmount(400_000_000, 90_000_000, 40_000_000, LedgerMetric.Net).text())
        assertEquals("未知", ledgerAmount(40_000_000, 0, 40_000_000, LedgerMetric.Net).text())
        assertEquals("4,000\u2009万", ledgerAmount(40_000_000, 0, 40_000_000, LedgerMetric.Total).text())
        assertEquals("9,000\u2009万", ledgerAmount(100_000_000, 90_000_000, 0, LedgerMetric.Net).text())
    }

    @Test
    fun wholeArchiveMonthHasNoInventedFigures() {
        val raw = JSONObject(summaryJson(archive = 430_000_000L))
        val sel = raw.getJSONObject("totals").getJSONObject("selected")
        sel.put("totalTokens", 430_000_000L).put("archiveTotal", 430_000_000L).put("netTokens", 0).put("calls", 10).put("archiveCalls", 10)
        val s = parse(raw.toString())
        assertEquals(AmountKind.Unknown, LedgerDerive.heroAmount(s, LedgerMetric.Net).kind)
        assertEquals(0L, s.totals.selected.verifiedTokens)
        // No calls with a breakdown: no average is shown.
        assertTrue(LedgerDerive.monthFacts(s).none { it.label == "单次平均" })
    }

    // ---- today ----

    @Test
    fun todayUsesSameHourFigure() {
        val s = parse(summaryJson())
        assertEquals(12.5, LedgerDerive.todayLine(s, LedgerMetric.Total)!!.pct!!, 1e-9)
        assertEquals(-3.0, LedgerDerive.todayLine(s, LedgerMetric.Net)!!.pct!!, 1e-9)
    }

    // ---- valuation ----

    @Test
    fun valuationAddsArchiveEstimateAndMultipleCountsPaidPlatformsOnly() {
        val s = parse(summaryJson())
        val v = LedgerDerive.valuation(s)!!
        assertEquals(100.0, v.detailUsd, 1e-9)
        assertEquals(12.5, v.archiveUsd, 1e-9)
        assertEquals(112.5, v.totalUsd, 1e-9)
        assertEquals(1125.0, v.allTimeUsd, 1e-9)
        // Codex 40 + 12.5 and antigravity 50 over fees 20 + 250; the unpaid platform is left out of both sides.
        assertEquals(102.5 / 270.0, v.multiple!!, 1e-9)
        assertEquals(90.0 / 270.0, v.detailMultiple!!, 1e-9)
        assertEquals(270.0, v.feeUsd, 1e-9)
        assertEquals(5000L, v.unpricedTokens)
        assertEquals(listOf("codex", "antigravity", "claude", "dsh"), v.rows.map { it.id })
        assertNull(v.rows.first { it.id == "claude" }.multiple)
    }

    @Test
    fun allTimeValuationUsesTotalSubscription() {
        val s = parse(summaryJson(view = "all"))
        val v = LedgerDerive.valuation(s)!!
        assertEquals(1000.0, v.detailUsd, 1e-9)
        assertEquals(1025.0 / 810.0, v.multiple!!, 1e-9)
    }

    @Test
    fun archiveOnlyMonthIsNotZeroAndUnusedPlatformsPayNothing() {
        val raw = JSONObject(summaryJson())
        val roi = raw.getJSONObject("fun").getJSONObject("roi")
        roi.put("monthApiBreakdownUsd", 0).put("monthApiArchiveUsd", 4811.5).put("monthApiUsd", 4811.5)
        val per = roi.getJSONObject("perPlatform")
        for (k in listOf("antigravity", "claude", "dsh")) {
            per.getJSONObject(k).put("monthApiBreakdownUsd", 0)
            raw.getJSONObject("byPlatform").remove(k)
        }
        per.getJSONObject("codex").put("monthApiBreakdownUsd", 0).put("monthApiArchiveUsd", 4811.5)
        raw.put("monthly", org.json.JSONArray("""[
          {"month":"2026-06","totalTokens":5,"apiUsd":0,"apiArchiveUsd":0,"unpricedTokens":5,"byPlatform":{}},
          {"month":"2026-09","totalTokens":9,"apiUsd":4811.5,"apiArchiveUsd":4811.5,"unpricedTokens":0,"byPlatform":{}}]"""))
        val v = LedgerDerive.valuation(parse(raw.toString()))!!
        assertEquals(4811.5, v.totalUsd, 1e-9)
        assertEquals(20.0, v.feeUsd, 1e-9)
        assertEquals(4811.5 / 20.0, v.multiple!!, 1e-9)
        assertNull(v.detailMultiple)
        assertEquals(listOf("2026-09", "2026-06"), v.months.map { it.month })
        assertEquals(listOf("$4,812", "未定价"), v.months.map { LedgerDerive.valueText(it.totalUsd, it.unpricedTokens) })
    }

    @Test
    fun unpricedModelIsNeverShownAsZero() {
        val s = parse(summaryJson())
        assertEquals("未定价", LedgerDerive.modelValueText(s.byModel[1]))
        assertEquals("$52.50", LedgerDerive.modelValueText(s.byModel[0]))
    }

    // ---- old plugin ----

    @Test
    fun legacyStructureDoesNotCrashAndHidesWhatItCannotSupport() {
        val raw = JSONObject(summaryJson(withNew = false, unknownPlatform = false))
        raw.remove("compare")
        raw.getJSONObject("heatmap").remove("verifiedPeakDay").also { raw.getJSONObject("heatmap").put("peakDay", JSONObject("""{"date":"2026-12-05","totalTokens":7000}""")) }
        raw.getJSONObject("totals").remove("todayCompare")
        raw.getJSONObject("totals").put("todayVsYesterdayPct", 25.0)
        val s = parse(raw.toString())
        assertNull(s.compare)
        assertNull(LedgerDerive.heroCompare(s, LedgerMetric.Total))
        assertFalse(LedgerDerive.todayLine(s, LedgerMetric.Total)!!.hasComparison)
        assertEquals("2026-12-05", LedgerDerive.peakDay(s)!!.date)
        val v = LedgerDerive.valuation(s)!!
        assertTrue(v.rows.isEmpty())
        assertEquals(0.4, v.multiple!!, 1e-9)
        assertTrue(LedgerDerive.composition(s).isNotEmpty())
        assertEquals(listOf("codex", "antigravity", "claude", "dsh"), LedgerDerive.platformIds(s))
    }

    @Test
    fun emptyObjectParsesToEmptyButUsableSummary() {
        val s = parse("""{"generatedAt":"2027-01-01T00:00:00Z"}""")
        assertNull(LedgerDerive.valuation(s))
        assertTrue(LedgerDerive.chart(s, LedgerMetric.Total).bars.isEmpty())
        assertTrue(LedgerDerive.shareRows(s, false, LedgerMetric.Total).isEmpty())
        assertTrue(LedgerDerive.records(s).isEmpty())
    }

    // ---- chart ----

    @Test
    fun chartOfAShortCurrentMonthFallsBackToRecent30() {
        val raw = JSONObject(summaryJson())
        raw.getJSONObject("totals").getJSONObject("selectedMonthInfo").put("daysElapsed", 3)
        val recent = org.json.JSONArray()
        for (i in 0 until 30) {
            val d = if (i < 27) "2026-11-%02d".format(i + 4) else "2026-12-%02d".format(i - 26)
            recent.put(JSONObject("""{"date":"$d","totalTokens":${i + 1},"netTokens":1,"archiveTotal":0,"byPlatform":{}}"""))
        }
        raw.put("recent30", recent)
        val c = LedgerDerive.chart(parse(raw.toString()), LedgerMetric.Total)
        assertEquals(ChartMode.Recent30, c.mode)
        assertEquals(30, c.bars.size)
        assertEquals(listOf(27), c.bars.withIndex().filter { it.value.monthStart }.map { it.index })
        assertEquals("2026-12-03", c.bars.single { it.isPeak }.entry.key)
        // The 30-day view also covers the previous month, and its higher verified day wins.
        raw.getJSONArray("monthly").put(JSONObject("""{"month":"2026-11","totalTokens":90000000,"verifiedPeakDay":{"date":"2026-11-20","totalTokens":90000000}}"""))
        val both = LedgerDerive.chart(parse(raw.toString()), LedgerMetric.Total)
        assertEquals("2026-11-20", both.bars.single { it.isPeak }.entry.key)
    }

    @Test
    fun chartPeakFollowsVerifiedDayAndAllViewUsesMonths() {
        val s = parse(summaryJson(view = "all"))
        val c = LedgerDerive.chart(s, LedgerMetric.Total)
        assertEquals(ChartMode.Monthly, c.mode)
        assertTrue(c.bars.single().isPeak)
        val month = LedgerDerive.chart(parse(summaryJson()), LedgerMetric.Total)
        assertEquals(ChartMode.Daily, month.mode)
        assertTrue(month.bars.none { it.isPeak }) // the peak day is not inside the tiny fixture's single day
    }

    // ---- misc ----

    @Test
    fun recordsAndCompositionAreDerivedFromNumbers() {
        val s = parse(summaryJson())
        val records = LedgerDerive.records(s)
        assertTrue(records.contains("连续使用超过 14 天"))
        assertTrue(records.contains("单月超过 10 亿").not())
        val comp = LedgerDerive.composition(s)
        assertEquals(listOf("未缓存输入", "缓存读取", "缓存写入", "输出", "归档，无明细"), comp.map { it.label })
        assertNotNull(LedgerDerive.conversions(s).firstOrNull())
    }

    @Test
    fun envelopeStatesAreKept() {
        val missing = TokenLedgerModel.parse(JSONObject("""{"ok":false,"installed":false}"""))
        assertFalse(missing.installed)
        val failed = TokenLedgerModel.parse(JSONObject("""{"ok":false,"installed":true,"error":"读取失败"}"""))
        assertTrue(failed.installed)
        assertEquals("读取失败", failed.error)
        assertNull(failed.summary)
        assertFalse(TokenLedgerModel.parse(null).ok)
    }
}
