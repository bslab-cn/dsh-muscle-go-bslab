package com.bslab.dshmuscle.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnTelemetryTest {

    @Test
    fun multiStepTurnExcludesToolAndApprovalWaitFromTokensPerSec() {
        val engine = ChatEngine()
        val t0 = 1_700_000_000_000L

        val events = listOf(
            // Turn starts
            ev(1, "turn/start", t0, JSONObject().put("turn", 3)),
            // Step 1: 200ms TTFT, 800ms generation (stream time0 + dt), 200 output tokens
            ev(2, "step/start", t0 + 100L),
            assistantMsg(
                seq = 3,
                time = t0 + 1_100L,
                text = "",
                reasoning = "先调用工具查文件",
                usage = JSONObject()
                    .put("uncachedInputTokens", 2_000)
                    .put("cacheReadTokens", 8_000)
                    .put("outputTokens", 200)
                    .put("reasoningTokens", 150),
                stream = JSONArray().put(
                    JSONObject()
                        .put("time0", t0 + 300L)
                        .put("dt", JSONArray().put(200).put(300).put(300)),
                ),
                model = "claude-sonnet-4-5",
            ),
            // Tool call + 48s human approval pause + tool result
            ev(
                4,
                "tool/call",
                t0 + 1_150L,
                JSONObject().put("callId", "c1").put("name", "edit_file").put("arguments", "{}"),
            ),
            ev(
                5,
                "tool/result",
                t0 + 49_200L,
                JSONObject().put("message", JSONObject().put("toolCallId", "c1").put("content", JSONArray())),
            ),
            // Step 2: 250ms TTFT, 2000ms generation, 300 output tokens
            ev(6, "step/start", t0 + 49_300L),
            assistantMsg(
                seq = 7,
                time = t0 + 51_550L,
                text = "已完成修改。",
                reasoning = "",
                usage = JSONObject()
                    .put("uncachedInputTokens", 1_000)
                    .put("cacheReadTokens", 9_000)
                    .put("cacheWriteTokens", 500)
                    .put("outputTokens", 300),
                stream = JSONArray().put(
                    JSONObject()
                        .put("time0", t0 + 49_550L)
                        .put("dt", JSONArray().put(500).put(500).put(1_000)),
                ),
                model = "claude-sonnet-4-5",
            ),
            ev(8, "turn/end", t0 + 51_600L),
        )

        events.forEach(engine::event)
        val rows = engine.rows()
        val last = rows.last()
        assertTrue(last is ChatItem.Assistant)
        val assistant = last as ChatItem.Assistant
        val telemetry = assistant.telemetry
        assertNotNull(telemetry)
        telemetry!!

        assertEquals(3, telemetry.turn)
        assertEquals(3_000L, telemetry.uncachedInputTokens)
        assertEquals(17_000L, telemetry.cacheReadTokens)
        assertEquals(500L, telemetry.cacheWriteTokens)
        assertEquals(20_500L, telemetry.totalInputTokens)
        assertEquals(500L, telemetry.outputTokens)
        assertEquals(150L, telemetry.reasoningTokens)
        assertEquals(21_000L, telemetry.totalTokens)
        assertEquals(2, telemetry.steps)
        assertEquals(1, telemetry.toolCalls)
        assertEquals(200L, telemetry.ttftMs)
        // Gen duration = step1 (1100 - 300 = 800ms) + step2 (51550 - 49550 = 2000ms) = 2800ms
        assertEquals(2_800L, telemetry.genDurationMs)
        // Total duration includes the 48s approval wait
        assertEquals(51_600L, telemetry.totalDurationMs)
        // Speed uses genDurationMs only: 500 * 1000 / 2800 ≈ 178.57 tok/s
        assertEquals(500.0 * 1000.0 / 2_800.0, telemetry.tokensPerSec!!, 0.01)
        assertEquals(83, telemetry.cacheHitPercent)
        assertEquals("claude-sonnet-4-5", telemetry.model)

        // Reasoning-only step did not receive the turn telemetry
        val reasoningOnly = rows.filterIsInstance<ChatItem.Assistant>().first()
        assertNull(reasoningOnly.telemetry)

        val summary = formatTelemetrySummary(telemetry)
        assertEquals("⚡ 179 tok/s · 🎯 缓存 83% · 21K tok · 51.6s", summary)
    }

    @Test
    fun noCacheFieldsYieldsNullHitPercentAndOmitsCacheFromSummary() {
        val t = TurnTelemetry(
            uncachedInputTokens = 1_200,
            outputTokens = 300,
            genDurationMs = 3_000,
            totalDurationMs = 3_200,
        )
        assertNull(t.cacheHitPercent)
        val summary = formatTelemetrySummary(t)
        assertFalse(summary.contains("缓存"))
        assertEquals("⚡ 100 tok/s · 1.5K tok · 3.2s", summary)
    }

    @Test
    fun cacheWriteOnlyYieldsZeroHitPercent() {
        val t = TurnTelemetry(
            uncachedInputTokens = 500,
            cacheReadTokens = 0,
            cacheWriteTokens = 1_500,
            outputTokens = 100,
            genDurationMs = 2_000,
        )
        assertEquals(0, t.cacheHitPercent)
        assertTrue(formatTelemetrySummary(t).contains("🎯 缓存 0%"))
    }

    @Test
    fun projectionsParseReadsCacheFieldsAndFallbackInputTokens() {
        val withCache = JSONObject().put(
            "values",
            JSONObject().put(
                "tokenUsage",
                JSONObject()
                    .put("uncachedInputTokens", 2_000)
                    .put("cacheReadTokens", 7_500)
                    .put("cacheWriteTokens", 500)
                    .put("outputTokens", 450),
            ),
        )
        val p1 = Projections.parse(withCache)
        assertEquals(2_000L, p1.uncachedInputTokens)
        assertEquals(7_500L, p1.cacheReadTokens)
        assertEquals(500L, p1.cacheWriteTokens)
        assertEquals(10_000L, p1.inputTokens)
        assertEquals(450L, p1.outputTokens)
        assertEquals(75, p1.cacheHitPercent)

        val fallback = JSONObject().put(
            "values",
            JSONObject().put(
                "tokenUsage",
                JSONObject()
                    .put("inputTokens", 4_000)
                    .put("outputTokens", 200),
            ),
        )
        val p2 = Projections.parse(fallback)
        assertEquals(4_000L, p2.uncachedInputTokens)
        assertEquals(0L, p2.cacheReadTokens)
        assertEquals(0L, p2.cacheWriteTokens)
        assertEquals(4_000L, p2.inputTokens)
        assertNull(p2.cacheHitPercent)
    }

    @Test
    fun streamUpdatesDraftFirstTokenAtAndEstimatedOutputTokens() {
        val engine = ChatEngine()
        engine.stream(JSONObject().put("type", "start").put("attemptId", "a1"))
        val initial = engine.rows().single() as ChatItem.Draft
        assertTrue(initial.startedAtMs > 0L)
        assertNull(initial.firstTokenAtMs)
        assertEquals(0, initial.estimatedOutputTokens)

        // Empty delta should not trigger firstTokenAtMs
        engine.stream(
            JSONObject().put("type", "chunk").put("attemptId", "a1")
                .put("chunk", JSONObject().put("type", "text-delta").put("text", "")),
        )
        assertNull((engine.rows().single() as ChatItem.Draft).firstTokenAtMs)

        // Non-empty reasoning delta sets firstTokenAtMs and estimates tokens
        engine.stream(
            JSONObject().put("type", "chunk").put("attemptId", "a1")
                .put("chunk", JSONObject().put("type", "reasoning-delta").put("text", "正在分析需求")),
        )
        val afterReason = engine.rows().single() as ChatItem.Draft
        val firstTs = afterReason.firstTokenAtMs
        assertNotNull(firstTs)
        assertTrue(afterReason.estimatedOutputTokens >= 4)

        // Subsequent text delta keeps original firstTokenAtMs and grows estimate
        engine.stream(
            JSONObject().put("type", "chunk").put("attemptId", "a1")
                .put("chunk", JSONObject().put("type", "text-delta").put("text", "Hello world test output")),
        )
        val afterText = engine.rows().single() as ChatItem.Draft
        assertEquals(firstTs, afterText.firstTokenAtMs)
        assertTrue(afterText.estimatedOutputTokens > afterReason.estimatedOutputTokens)
    }

    @Test
    fun prependPageAttachesTelemetryWithoutLeakingIntoLiveTurn() {
        val engine = ChatEngine()
        val t0 = 1_700_000_010_000L

        // Current live turn already in progress
        engine.event(ev(10, "turn/start", t0 + 100_000L, JSONObject().put("turn", 5)))
        engine.event(ev(11, "step/start", t0 + 100_100L))

        // Historical page containing turn 1 without turn/end
        val older = listOf(
            ev(1, "turn/start", t0, JSONObject().put("turn", 1)),
            ev(2, "step/start", t0 + 100L),
            assistantMsg(
                seq = 3,
                time = t0 + 2_100L,
                text = "历史回复",
                reasoning = "",
                usage = JSONObject()
                    .put("uncachedInputTokens", 1_000)
                    .put("cache_read_input_tokens", 3_000)
                    .put("cache_creation_input_tokens", 0)
                    .put("outputTokens", 100),
                stream = JSONArray().put(
                    JSONObject().put("time0", t0 + 600L).put("dt", JSONArray().put(1_500)),
                ),
            ),
        )
        engine.prependPage(older, more = false)

        val hist = engine.rows().first() as ChatItem.Assistant
        assertEquals("历史回复", hist.text)
        assertNotNull(hist.telemetry)
        val histTelemetry = hist.telemetry!!
        assertEquals(1, histTelemetry.turn)
        assertEquals(75, histTelemetry.cacheHitPercent)
        assertEquals(1_500L, histTelemetry.genDurationMs)
        assertEquals(500L, histTelemetry.ttftMs)

        // Complete live turn and confirm it stays isolated from historical turn
        engine.event(
            assistantMsg(
                seq = 12,
                time = t0 + 101_100L,
                text = "当前回复",
                reasoning = "",
                usage = JSONObject().put("uncachedInputTokens", 500).put("outputTokens", 50),
                stream = JSONArray().put(
                    JSONObject().put("time0", t0 + 100_600L).put("dt", JSONArray().put(500)),
                ),
            ),
        )
        engine.event(ev(13, "turn/end", t0 + 101_200L))

        val live = engine.rows().last() as ChatItem.Assistant
        assertEquals("当前回复", live.text)
        val liveTelemetry = live.telemetry!!
        assertEquals(5, liveTelemetry.turn)
        assertEquals(500L, liveTelemetry.uncachedInputTokens)
        assertEquals(0L, liveTelemetry.cacheReadTokens)
        assertEquals(50L, liveTelemetry.outputTokens)
        assertEquals(500L, liveTelemetry.genDurationMs)
        assertNull(liveTelemetry.cacheHitPercent)
    }

    @Test
    fun formattingAndEstimateHelpersCoverBoundaries() {
        assertEquals(0, estimateTokens(""))
        assertEquals(1, estimateTokens("a"))
        assertEquals(1, estimateTokens("你"))
        // 10 CJK chars * 0.7 = 7
        assertEquals(7, estimateTokens("一二三四五六七八九十"))
        // 10 ASCII chars * 0.28 = 2.8 -> 3
        assertEquals(3, estimateTokens("abcdefghij"))

        assertEquals("0", formatCompactTokens(0))
        assertEquals("999", formatCompactTokens(999))
        assertEquals("1K", formatCompactTokens(1_000))
        assertEquals("12K", formatCompactTokens(12_000))
        assertEquals("18.4K", formatCompactTokens(18_400))
        assertEquals("1M", formatCompactTokens(999_999))
        assertEquals("1M", formatCompactTokens(1_000_000))
        assertEquals("1.2M", formatCompactTokens(1_200_000))

        assertEquals("6.4 tok/s", formatSpeed(6.42))
        assertEquals("10 tok/s", formatSpeed(10.0))
        assertEquals("82 tok/s", formatSpeed(82.4))

        assertEquals("0ms", formatDurationMs(-5))
        assertEquals("420ms", formatDurationMs(420))
        assertEquals("1.0s", formatDurationMs(1_000))
        assertEquals("12.4s", formatDurationMs(12_400))
        assertEquals("1m0s", formatDurationMs(59_960))
        assertEquals("1m12s", formatDurationMs(72_000))
    }

    @Test
    fun incrementalEstimateTokenUnitsMatchesFullEstimateTokens() {
        assertEquals(0.0, estimateTokenUnits(""), 0.0)
        assertEquals(0, roundEstimatedTokens(0.0))
        assertEquals(0, roundEstimatedTokens(-1.0))
        assertEquals(1, roundEstimatedTokens(0.28))

        val samples = listOf(
            "Hello, world!",
            "你好，世界！这是长文流式输出测试。",
            "Mixed 中英混排 code `val x = 1` + 12345。",
            "日本語のテストと한국어 테스트。",
        )
        for (sample in samples) {
            var acc = 0.0
            for (ch in sample) {
                acc += estimateTokenUnits(ch.toString())
            }
            assertEquals(estimateTokenUnits(sample), acc, 1e-9)
            assertEquals(estimateTokens(sample), roundEstimatedTokens(acc))
        }
    }

    @Test
    fun streamIncrementalBufferHandlesManyDeltasAndClearsOnTurnEnd() {
        val engine = ChatEngine()
        val t0 = 1_700_000_020_000L
        engine.event(ev(1, "turn/start", t0, JSONObject().put("turn", 2)))
        engine.stream(JSONObject().put("type", "start").put("attemptId", "big1"))

        val expectedReasoning = StringBuilder()
        val expectedText = StringBuilder()
        var capturedFirstTs: Long? = null

        for (i in 0 until 60) {
            val rDelta = "思考片段$i-"
            expectedReasoning.append(rDelta)
            engine.stream(
                JSONObject().put("type", "chunk").put("attemptId", "big1")
                    .put("chunk", JSONObject().put("type", "reasoning-delta").put("text", rDelta)),
            )
            if (i == 0) {
                val firstDraft = engine.rows().last() as ChatItem.Draft
                capturedFirstTs = firstDraft.firstTokenAtMs
                assertNotNull(capturedFirstTs)
            }
        }
        // Tool delta updates draft tool without clearing buffered text/reasoning.
        engine.stream(
            JSONObject().put("type", "chunk").put("attemptId", "big1")
                .put("chunk", JSONObject().put("type", "tool-call-delta").put("name", "read_file")),
        )
        for (i in 0 until 120) {
            val tDelta = if (i % 2 == 0) "正文段落$i；" else "chunk-$i "
            expectedText.append(tDelta)
            engine.stream(
                JSONObject().put("type", "chunk").put("attemptId", "big1")
                    .put("chunk", JSONObject().put("type", "text-delta").put("text", tDelta)),
            )
        }

        val draft = engine.rows().last() as ChatItem.Draft
        assertEquals(expectedReasoning.toString(), draft.reasoning)
        assertEquals(expectedText.toString(), draft.text)
        assertEquals("read_file", draft.tool)
        assertEquals(capturedFirstTs, draft.firstTokenAtMs)
        assertEquals(
            estimateTokens(expectedText.toString()) + estimateTokens(expectedReasoning.toString()),
            draft.estimatedOutputTokens,
        )

        // Calling rows() again without mutations returns the same cached Draft instance.
        val draftAgain = engine.rows().last() as ChatItem.Draft
        assertTrue(draft === draftAgain)

        // turn/end clears draft cleanly and leaves no stale draft row.
        engine.event(
            assistantMsg(
                seq = 2,
                time = t0 + 1_500L,
                text = expectedText.toString(),
                reasoning = expectedReasoning.toString(),
                usage = JSONObject().put("uncachedInputTokens", 200).put("outputTokens", 400),
            ),
        )
        engine.event(ev(3, "turn/end", t0 + 1_600L))
        assertFalse(engine.running)
        assertTrue(engine.rows().none { it is ChatItem.Draft })
        val settled = engine.rows().last() as ChatItem.Assistant
        assertEquals(expectedText.toString().trim(), settled.text)
        assertEquals(expectedReasoning.toString().trim(), settled.reasoning)

        // Settled rows snapshot is reused when nothing changes.
        val rows1 = engine.rows()
        val rows2 = engine.rows()
        assertTrue(rows1 === rows2)
    }

    private fun ev(seq: Long, type: String, time: Long, data: JSONObject = JSONObject()): JSONObject =
        JSONObject()
            .put("seq", seq)
            .put("type", type)
            .put("time", time)
            .put("data", data)

    private fun assistantMsg(
        seq: Long,
        time: Long,
        text: String,
        reasoning: String,
        usage: JSONObject? = null,
        stream: JSONArray? = null,
        model: String? = null,
    ): JSONObject {
        val content = JSONArray()
        if (reasoning.isNotEmpty()) content.put(JSONObject().put("type", "reasoning").put("text", reasoning))
        if (text.isNotEmpty()) content.put(JSONObject().put("type", "text").put("text", text))
        val msg = JSONObject().put("content", content)
        if (model != null) msg.put("source", JSONObject().put("model", model))
        val data = JSONObject().put("message", msg)
        if (usage != null) data.put("usage", usage)
        if (stream != null) data.put("stream", stream)
        return ev(seq, "assistant/message", time, data)
    }
}
