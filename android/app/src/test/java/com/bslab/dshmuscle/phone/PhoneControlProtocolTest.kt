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

    @Test fun inferSemanticRoleDetectsPseudoSearchBarAndTopLeftBack() {
        // 混淆资源 ID (:id/a9f) + 主流电商顶部横条 -> 识别为「搜索框」
        assertEquals(
            "搜索框",
            PhoneControlProtocol.inferSemanticRole(
                packageName = "com.jingdong.app.mall",
                className = "android.widget.LinearLayout",
                text = "",
                contentDescription = "",
                viewId = "com.jingdong.app.mall:id/a9f",
                clickable = true,
                editable = false,
                checkable = false,
                left = 48,
                top = 120,
                right = 1120,
                bottom = 240,
                screenW = 1260,
                screenH = 2800,
                subtreeHint = "阿卡波糖",
            ),
        )
        // 非主流包名但含搜索关键词/viewId 也可识别
        assertEquals(
            "搜索框",
            PhoneControlProtocol.inferSemanticRole(
                packageName = "com.custom.shop",
                className = "android.view.ViewGroup",
                text = "",
                contentDescription = "",
                viewId = "com.custom.shop:id/et_input_box",
                clickable = true,
                editable = false,
                checkable = false,
                left = 60,
                top = 110,
                right = 1000,
                bottom = 220,
                screenW = 1260,
                screenH = 2800,
                subtreeHint = "扫一扫",
            ),
        )
        // 无文字左上角返回图标
        assertEquals(
            "左上角返回",
            PhoneControlProtocol.inferSemanticRole(
                packageName = "com.jingdong.app.mall",
                className = "android.widget.ImageView",
                text = "",
                contentDescription = "",
                viewId = "com.jingdong.app.mall:id/x1",
                clickable = true,
                editable = false,
                checkable = false,
                left = 12,
                top = 110,
                right = 132,
                bottom = 230,
                screenW = 1260,
                screenH = 2800,
            ),
        )
        // 有文字按钮不应被误判为「左上角返回」
        assertNull(
            PhoneControlProtocol.inferSemanticRole(
                packageName = "com.jingdong.app.mall",
                className = "android.widget.TextView",
                text = "首页",
                contentDescription = "",
                viewId = "com.jingdong.app.mall:id/x2",
                clickable = true,
                editable = false,
                checkable = false,
                left = 12,
                top = 110,
                right = 132,
                bottom = 230,
                screenW = 1260,
                screenH = 2800,
            ),
        )
    }

    @Test fun formOptionDetectionAndNodeSerializationPreserveRoleCheckedAndCheckableFlag() {
        assertTrue(PhoneControlProtocol.looksLikeFormOptionOrControl("android.widget.CheckBox", "", "", false))
        assertTrue(PhoneControlProtocol.looksLikeFormOptionOrControl("android.view.View", "", "", true))
        assertTrue(PhoneControlProtocol.looksLikeFormOptionOrControl("android.widget.TextView", "是", "", false))
        assertTrue(PhoneControlProtocol.looksLikeFormOptionOrControl("android.widget.TextView", "2型糖尿病", "", false))
        assertTrue(PhoneControlProtocol.looksLikeFormOptionOrControl("android.widget.TextView", "无过敏史", "", false))
        assertTrue(PhoneControlProtocol.looksLikeFormOptionOrControl("android.widget.TextView", "提交问诊", "", false))
        assertTrue(PhoneControlProtocol.looksLikeFormOptionOrControl("android.widget.TextView", "已阅读并同意互联网医院协议", "", false))
        assertFalse(PhoneControlProtocol.looksLikeFormOptionOrControl("android.widget.TextView", "拜唐苹 50mg*30片", "", false))
        assertTrue(PhoneControlProtocol.shouldKeepNode(null, null, false, false, false, false, checkable = true))

        val node = PhoneControlProtocol.buildNode(
            7, "android.widget.CheckBox", "2型糖尿病", "", "com.demo:id/disease_cb",
            clickable = true, editable = false, scrollable = false, enabled = true,
            isPassword = false, left = 20, top = 400, right = 300, bottom = 480,
            checkable = true, checked = true, role = "表单选项",
        )
        assertTrue(node.getBoolean("checkable"))
        assertTrue(node.getBoolean("checked"))
        assertEquals("表单选项", node.getString("role"))

        // 触发压缩后仍保留 f 含 k、checked:true、role
        val bigNodes = org.json.JSONArray().put(node)
        for (i in 8..100) {
            bigNodes.put(
                PhoneControlProtocol.buildNode(
                    i, "android.widget.TextView", "填充文案".repeat(12), "", "com.demo:id/t_$i",
                    clickable = true, editable = false, scrollable = false, enabled = true,
                    isPassword = false, left = 0, top = i * 10, right = 100, bottom = i * 10 + 10,
                ),
            )
        }
        val payload = JSONObject().put("observation", JSONObject().put("package", "com.jingdong.app.mall").put("nodes", bigNodes))
        val safe = PhoneControlProtocol.buildSafeResult("cmd_form", true, payload, maxBytes = 3_000)
        val firstCompact = JSONObject(safe.removePrefix("/phone-bridge "))
            .getJSONObject("data").getJSONObject("observation").getJSONArray("nodes").getJSONObject(0)
        assertTrue(firstCompact.getString("f").contains('k'))
        assertTrue(firstCompact.getBoolean("checked"))
        assertEquals("表单选项", firstCompact.getString("role"))
    }
}
