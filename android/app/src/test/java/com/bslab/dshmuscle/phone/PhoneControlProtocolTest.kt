package com.bslab.dshmuscle.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneControlProtocolTest {
    @Test fun passwordNodeIsRedacted() {
        assertEquals("[PASSWORD]", PhoneControlProtocol.safeText(true, "hunter2"))
        val node = PhoneControlProtocol.buildNode(
            1, "android.widget.EditText", "hunter2", "密码框", "id/pwd",
            clickable = true, editable = true, scrollable = false, enabled = true,
            isPassword = true, left = 0, top = 0, right = 10, bottom = 10,
        )
        assertFalse(node.toString().contains("hunter2"))
        assertEquals("[PASSWORD]", node.getString("text"))
        assertEquals("n1", node.getString("id"))
        assertEquals("EditText", node.getString("className"))
        assertEquals(4, node.getJSONArray("bounds").length())
    }

    @Test fun emptyContainersDropped() {
        assertFalse(PhoneControlProtocol.shouldKeepNode(null, "", false, false, false, false))
        assertTrue(PhoneControlProtocol.shouldKeepNode("确定", null, false, false, false, false))
        assertTrue(PhoneControlProtocol.shouldKeepNode(null, null, true, false, false, false))
        assertTrue(PhoneControlProtocol.shouldKeepNode(null, null, false, false, false, true))
    }

    @Test fun maxNodesClamped() {
        assertEquals(180, PhoneControlProtocol.clampMaxNodes(null))
        assertEquals(1, PhoneControlProtocol.clampMaxNodes(-5))
        assertEquals(400, PhoneControlProtocol.clampMaxNodes(99999))
    }

    @Test fun parseIdleAndCommand() {
        assertTrue(PhoneControlProtocol.parsePollResponse("""{"ok":true,"command":null}""") is PollResponse.Idle)
        val r = PhoneControlProtocol.parsePollResponse(
            """前缀 {"ok":true,"command":{"id":"cmd_1","type":"act","payload":{"action":"click","x":1,"y":2}}}""",
        )
        val cmd = (r as PollResponse.Command).command
        assertEquals("cmd_1", cmd.id)
        assertEquals("act", cmd.type)
        assertEquals("click", cmd.payload.getString("action"))
    }

    @Test fun parseFailures() {
        assertTrue(PhoneControlProtocol.parsePollResponse("not json") is PollResponse.Failure)
        assertTrue(PhoneControlProtocol.parsePollResponse("""{"ok":false,"error":"x"}""") is PollResponse.Failure)
        assertTrue(PhoneControlProtocol.parsePollResponse("""{"ok":true,"command":{"type":"act"}}""") is PollResponse.Failure)
        assertTrue(PhoneControlProtocol.parsePollResponse(null) is PollResponse.Idle)
    }

    @Test fun buildPollAndResult() {
        val poll = PhoneControlProtocol.buildPoll(PhoneDeviceInfo("Pixel", 35, true, true, false, "com.a"))
        assertTrue(poll.startsWith("/phone-bridge "))
        val o = JSONObject(poll.removePrefix("/phone-bridge "))
        assertEquals("poll", o.getString("action"))
        assertEquals(8000, o.getInt("timeoutMs"))
        assertEquals(35, o.getJSONObject("device").getInt("sdk"))

        val ok = JSONObject(PhoneControlProtocol.buildResult("cmd_1", true, JSONObject().put("a", 1)).removePrefix("/phone-bridge "))
        assertEquals("result", ok.getString("action"))
        assertTrue(ok.getBoolean("ok"))
        assertTrue(ok.isNull("error"))

        val bad = JSONObject(PhoneControlProtocol.buildResult("cmd_2", false, null, PhoneControlGuard.DENY_ERROR).removePrefix("/phone-bridge "))
        assertFalse(bad.getBoolean("ok"))
        assertTrue(bad.isNull("data"))
        assertEquals("需要手机端确认，用户未批准或已超时", bad.getString("error"))
    }

    @Test fun emergencyStopPayload() {
        val o = JSONObject(PhoneControlProtocol.buildEmergencyStop().removePrefix("/phone-bridge "))
        assertEquals("emergency_stop", o.getString("action"))
        assertEquals("user", o.getString("reason"))
        assertNull(o.optJSONObject("data"))
    }

    @Test fun voiceTaskPayloadAndResponse() {
        val line = PhoneControlProtocol.buildVoiceTask("打开支付宝再关上", "com.bbk.launcher2")
        assertTrue(line.startsWith("/phone-bridge "))
        val o = JSONObject(line.removePrefix("/phone-bridge "))
        assertEquals("voice_task", o.getString("action"))
        assertEquals("打开支付宝再关上", o.getString("text"))
        assertEquals("com.bbk.launcher2", o.getString("currentPackage"))

        val ok = PhoneControlProtocol.parseVoiceTaskResponse(
            """{"ok":true,"taskId":"t1","status":"started","route":{"provider":"deepseek","model":"deepseek-flash"}}""",
        )
        assertTrue(ok.isSuccess)
        assertEquals("deepseek-flash", ok.getOrNull())

        val oldPlugin = PhoneControlProtocol.parseVoiceTaskResponse("""{"ok":false,"error":"unknown action: voice_task"}""")
        assertTrue(oldPlugin.isFailure)
        assertTrue(oldPlugin.exceptionOrNull()?.message.orEmpty().contains("重启电脑端 DSH"))
    }

    @Test fun safeResultStripsLoneSurrogatesAndCapsSize() {
        assertEquals("hello world", PhoneControlProtocol.sanitizeUtf16("hello\uD83D\nworld"))
        val bigNodes = org.json.JSONArray()
        for (i in 1..120) {
            bigNodes.put(
                PhoneControlProtocol.buildNode(
                    i, "android.widget.TextView", "长文案\uD83D".repeat(15), "desc", "com.demo:id/item_$i",
                    clickable = true, editable = false, scrollable = false, enabled = true,
                    isPassword = false, left = 0, top = i * 10, right = 100, bottom = i * 10 + 10,
                ),
            )
        }
        val payload = JSONObject()
            .put("action", "launch_app")
            .put("package", "com.muse.app")
            .put("done", true)
            .put("observation", JSONObject().put("package", "com.muse.app").put("nodes", bigNodes))
        val safe = PhoneControlProtocol.buildSafeResult("cmd_big", true, payload, maxBytes = 4_000)
        assertTrue(safe.toByteArray(Charsets.UTF_8).size <= 4_000)
        val parsed = JSONObject(safe.removePrefix("/phone-bridge "))
        assertTrue(parsed.getBoolean("ok"))
        assertEquals("com.muse.app", parsed.getJSONObject("data").getString("package"))
    }

    @Test fun aggregateCardLabelsMergesDeduplicatesAndRespectsMaxLen() {
        val sms = PhoneControlProtocol.aggregateCardLabels(
            listOf("10086", "  10086 ", "您本月话费余额82.5元", "14:20"),
        )
        assertEquals("10086 | 您本月话费余额82.5元 | 14:20", sms)

        val stock = PhoneControlProtocol.aggregateCardLabels(
            listOf("贵州茅台", "600519", "1520.00", "+1.25%"),
            maxLen = 20,
        )
        assertTrue(stock.length <= 20)
        assertTrue(stock.startsWith("贵州茅台 | 600519"))

        assertTrue(PhoneControlProtocol.isMeaningfulViewId("com.demo:id/btn_skip"))
        assertFalse(PhoneControlProtocol.isMeaningfulViewId("com.demo:id/container_root"))
    }

    @Test fun cancelTaskAndFriendlyErrorParsingAvoidRawJson() {
        val cancelCmd = PhoneControlProtocol.buildCancelTask("overlay_stop")
        val cancelJson = JSONObject(cancelCmd.removePrefix("/phone-bridge "))
        assertEquals("cancel_task", cancelJson.getString("action"))

        val voiceCmd = PhoneControlProtocol.buildVoiceTask("打开短信", "tv.danmaku.bili")
        val voiceJson = JSONObject(voiceCmd.removePrefix("/phone-bridge "))
        assertTrue(voiceJson.getBoolean("autoResume"))

        val rawErr = RuntimeException("""RPC 调用失败: {"ok":false,"error":"emergency stop is active","code":"emergency_stopped"}""")
        val friendly = PhoneControlProtocol.friendlyErrorFromThrowable(rawErr)
        assertFalse(friendly.contains("\"ok\""))
        assertTrue(friendly.contains("急停"))
    }

    @Test fun safeResultPreservesScreenshotUpToScreenshotCap() {
        val fakeB64 = "A".repeat(45_000)
        val payload = JSONObject()
            .put("package", "tv.danmaku.bili")
            .put("nodes", org.json.JSONArray())
            .put("screenshotBase64", fakeB64)
            .put("screenshotMime", "image/jpeg")
        val safe = PhoneControlProtocol.buildSafeResult("cmd_shot", true, payload)
        val parsed = JSONObject(safe.removePrefix("/phone-bridge "))
        assertTrue(parsed.getBoolean("ok"))
        assertEquals(fakeB64, parsed.getJSONObject("data").getString("screenshotBase64"))

        // 分片后每一条命令行严格 <= 1850（远低于 ds-harness-remote 的 2048 字符硬上限），且重组后逐字节一致
        val chunks = PhoneControlProtocol.buildChunkedSafeResults("cmd_shot", true, payload)
        assertTrue(chunks.size > 10)
        val joined = StringBuilder()
        chunks.forEachIndexed { idx, line ->
            assertTrue("chunk $idx length=${line.length} must be <= 1850", line.length <= PhoneControlProtocol.MAX_SINGLE_COMMAND_CHARS)
            val obj = JSONObject(line.removePrefix("/phone-bridge "))
            assertEquals("result_chunk", obj.getString("action"))
            assertEquals(idx, obj.getInt("seq"))
            assertEquals(chunks.size, obj.getInt("total"))
            joined.append(obj.getString("part"))
        }
        val reassembled = JSONObject(joined.toString())
        assertEquals(fakeB64, reassembled.getJSONObject("data").getString("screenshotBase64"))

        val attCmd = PhoneControlProtocol.buildResultAttachment("cmd_shot")
        assertTrue(attCmd.length < 120)
        val attObj = JSONObject(attCmd.removePrefix("/phone-bridge "))
        assertEquals("result_attachment", attObj.getString("action"))
        assertEquals("cmd_shot", attObj.getString("id"))

        val rawPayload = PhoneControlProtocol.buildRawResultPayload("cmd_shot", true, payload)
        assertFalse(rawPayload.startsWith("/phone-bridge"))
        val rawObj = JSONObject(rawPayload)
        assertEquals(fakeB64, rawObj.getJSONObject("data").getString("screenshotBase64"))
    }
}
