package com.bslab.dshmuscle.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuotaAndRateLimitTest {

    private val fullQuotaMarkdown = """
        ## 在线 AI 全池实时额度

        | 模型池 | 周剩余 | 5 小时剩余 | 备注 |
        | --- | --- | --- | --- |
        | Google (Gemini) | 93% | 95% | 反重力主池 |
        | 反重力 · Claude | 96% | 100% | 反重力 Claude 池 |
        | Claude (独立 pro) | 72% | 0% | Anthropic 直连独立 Pro |
        | OpenAI (Codex) | 99% | — | Codex 独立池 |
        | 免费双子星 | 100% | — | 免费网页池 |
    """.trimIndent()

    @Test
    fun `resolveActiveQuotaRemainPercent separates antigravity claude from direct claude pro`() {
        val report = PluginQuotaReport(source = "/quota", text = fullQuotaMarkdown)
        val pools = parsePluginQuotas(listOf(report))

        assertEquals(0, resolveActiveQuotaRemainPercent(pools, "anthropic", "claude-opus-5-6"))
        assertEquals(0, resolveActiveQuotaRemainPercent(pools, "claude-code", "claude-sonnet-5-6"))
        assertEquals(96, resolveActiveQuotaRemainPercent(pools, "antigravity", "claude-opus-5-5"))
        assertEquals(93, resolveActiveQuotaRemainPercent(pools, "antigravity", "gemini-4-neon"))
        assertEquals(99, resolveActiveQuotaRemainPercent(pools, "codex", "gpt-6.3-astra"))
        assertEquals(100, resolveActiveQuotaRemainPercent(pools, "gemini-free", "gemini-2.5-flash"))
    }

    @Test
    fun `localizeError formats rate limit cooldowns clearly`() {
        assertEquals(
            "当前模型窗口配额已达上限，约 3 小时 52 分 后恢复，可先切换其他模型",
            TextLocalization.localizeError("rate limit exceeded", "RATE_LIMIT", retryAfterMs = 13_945_000L),
        )
        assertEquals(
            "当前模型窗口配额已达上限，约 2 小时 后恢复，可先切换其他模型",
            TextLocalization.localizeError("rate limit exceeded", "RATE_LIMITED", retryAfterMs = 7_200_000L),
        )
        assertEquals(
            "请求频率触发限流，请约 45 秒 后再试",
            TextLocalization.localizeError("too many requests", "TOO_MANY_REQUESTS", retryAfterMs = 45_000L),
        )
        assertEquals(
            "请求频率触发限流，请稍后再试",
            TextLocalization.localizeError("rate limit exceeded", "RATE_LIMIT", retryAfterMs = null),
        )
        assertEquals(
            "当前模型窗口配额已达上限，约 10 分钟 后恢复，可先切换其他模型",
            TextLocalization.localizeError("429 Too Many Requests", null, retryAfterMs = 600_000L),
        )
    }

    @Test
    fun `ChatEngine propagates providerRetryAfterMs into turn end error outcome`() {
        val engine = ChatEngine()
        val event = JSONObject()
            .put("seq", 10L)
            .put("type", "turn/end")
            .put(
                "data",
                JSONObject().put(
                    "reason",
                    JSONObject()
                        .put("kind", "error")
                        .put(
                            "error",
                            JSONObject()
                                .put("code", "RATE_LIMIT")
                                .put("message", "Rate limit exceeded")
                                .put("providerRetryAfterMs", 13_945_000L),
                        ),
                ),
            )

        engine.event(event)
        val outcome = engine.rows().filterIsInstance<ChatItem.Outcome>().single()
        assertTrue(outcome.error)
        assertTrue("Expected quota exhaustion hint, got: ${outcome.text}", outcome.text.contains("窗口配额已达上限"))
        assertTrue("Expected cooldown duration, got: ${outcome.text}", outcome.text.contains("3 小时 52 分"))
    }
}
