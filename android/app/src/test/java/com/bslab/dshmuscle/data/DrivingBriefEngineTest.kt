package com.bslab.dshmuscle.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingBriefEngineTest {
    @Test
    fun localBriefExtractsConclusionAlertAndChoicesWithoutCodeOrPaths() {
        val raw = """
            ### 一、构建与发布结论

            已完成 v1.4.0 极速视觉控机与开车语音模式整合，实测单测全部通过。

            ```kotlin
            val secret = "/Users/demo/project/AppViewModel.kt"
            ```

            - 修改文件：`/Users/demo/project/android/app/src/main/AppViewModel.kt`
            - SHA-256：`4bb6330cc95bd571300a8bace02baf5f28d64e343b51fc049f0e6f2377609b61`
            - 注意：升级后需要重启一次电脑端 DeepSeek Harness 才能生效。

            请拍板下一步：
            - [1] (推荐) 立即推送 GitHub 并发布正式包
            - [2] 先仅在本地验证不发布
        """.trimIndent()

        val brief = DrivingBriefEngine.buildLocalBrief(raw, maxChars = 180)
        assertTrue("should contain conclusion: $brief", brief.contains("极速视觉控机"))
        assertTrue("should contain alert: $brief", brief.contains("重启"))
        assertTrue("should contain choice summary: $brief", brief.contains("选1") && brief.contains("推荐"))
        assertFalse("must strip code block: $brief", brief.contains("val secret"))
        assertFalse("must strip sha256: $brief", brief.contains("4bb6330cc95b"))
        assertFalse("must strip file paths: $brief", brief.contains("/Users/demo"))
    }

    @Test
    fun voiceIntentHandlesApprovalChoicesAndControlPhrases() {
        assertEquals(DrivingVoiceIntent.ReplayBrief, DrivingBriefEngine.parseDrivingVoiceIntent("再念一遍。", false, null))
        assertEquals(DrivingVoiceIntent.ReadFullText, DrivingBriefEngine.parseDrivingVoiceIntent("听全文", false, null))
        assertEquals(DrivingVoiceIntent.StopSpeaking, DrivingBriefEngine.parseDrivingVoiceIntent("别念了", false, null))
        assertEquals(DrivingVoiceIntent.ExitDrivingMode, DrivingBriefEngine.parseDrivingVoiceIntent("退出开车模式", false, null))

        // 待审批状态
        assertEquals(DrivingVoiceIntent.ApprovePending, DrivingBriefEngine.parseDrivingVoiceIntent("同意。", true, null))
        assertEquals(DrivingVoiceIntent.DenyPending, DrivingBriefEngine.parseDrivingVoiceIntent("不同意", true, null))
        assertEquals(DrivingVoiceIntent.DenyPending, DrivingBriefEngine.parseDrivingVoiceIntent("拒绝！", true, null))
        val mod = DrivingBriefEngine.parseDrivingVoiceIntent("不要删旧备份，只更新配置文件", true, null)
        assertTrue(mod is DrivingVoiceIntent.RejectAndModify)
        assertEquals("不要删旧备份，只更新配置文件", (mod as DrivingVoiceIntent.RejectAndModify).instruction)

        // 编号点选状态
        val doc = NumberedChoicesParser.parse(
            """
            请选择推进方案：
            - [1] (推荐) 直接上线发布
            - [2] 再跑一轮压测
            """.trimIndent(),
        )
        assertTrue(doc.hasChoices)
        val recPick = DrivingBriefEngine.parseDrivingVoiceIntent("按推荐的做", false, doc)
        assertTrue(recPick is DrivingVoiceIntent.PickChoice)
        assertTrue((recPick as DrivingVoiceIntent.PickChoice).payloadText.contains("[1]"))

        val secondPick = DrivingBriefEngine.parseDrivingVoiceIntent("选二", false, doc)
        assertTrue(secondPick is DrivingVoiceIntent.PickChoice)
        assertTrue((secondPick as DrivingVoiceIntent.PickChoice).payloadText.contains("[2]"))

        // 常规对话续聊
        val follow = DrivingBriefEngine.parseDrivingVoiceIntent("继续，顺便把语速调快一点", false, null)
        assertTrue(follow is DrivingVoiceIntent.SendFollowUp)
        assertEquals("继续，顺便把语速调快一点", (follow as DrivingVoiceIntent.SendFollowUp).text)
    }

    @Test
    fun commandBuildAndResponseParsingWorkCleanly() {
        val cmd = DrivingBriefEngine.buildBriefSummarizeCommand("测试正文", "reply")
        assertTrue(cmd.startsWith("/phone-bridge "))
        val obj = JSONObject(cmd.removePrefix("/phone-bridge "))
        assertEquals("brief_summarize", obj.getString("action"))
        assertEquals("测试正文", obj.getString("text"))

        val attCmd = DrivingBriefEngine.buildBriefSummarizeCommand(null, "reply")
        val attObj = JSONObject(attCmd.removePrefix("/phone-bridge "))
        assertFalse(attObj.has("text"))

        assertEquals(
            "构建已通过，推荐选1发布。",
            DrivingBriefEngine.parseBriefSummarizeResponse("""{"ok":true,"brief":"构建已通过，推荐选1发布。","model":"deepseek-flash"}"""),
        )
        assertEquals(null, DrivingBriefEngine.parseBriefSummarizeResponse("""{"ok":false,"error":"timeout"}"""))
    }

    @Test
    fun embeddedVoiceBriefRoundtripAndPromptDecorationStayInvisibleInChat() {
        // 1. Decorate normal prompt, skip slash commands, and strip cleanly for user bubble
        val decorated = DrivingBriefEngine.decoratePromptForDrivingMode("帮我把第二点改一下")
        assertTrue(decorated.contains("<!--DSH_VOICE_BRIEF_REQ-->"))
        assertTrue(decorated.contains(DrivingBriefEngine.VOICE_BRIEF_OPEN_TAG))
        assertEquals("帮我把第二点改一下", DrivingBriefEngine.stripDrivingPromptHint(decorated))
        assertEquals("/compact", DrivingBriefEngine.decoratePromptForDrivingMode("/compact"))

        // 2. Extract embedded spoken brief and strip markup cleanly from assistant bubble
        val reply = """
            ### 改动完成

            已经把第二点改好了，测试全绿。

            - [1] (推荐) 立即发布
            - [2] 暂缓

            <!--VOICE_BRIEF-->
            第二点已经改完且测试全部通过。现在有两个选项，选一是立即发布推荐，选二是暂缓，直接说选几就行。
            <!--/VOICE_BRIEF-->
        """.trimIndent()
        val brief = DrivingBriefEngine.extractEmbeddedVoiceBrief(reply)
        assertTrue(brief != null && brief.contains("第二点已经改完") && brief.contains("立即发布"))
        val cleanDisplay = DrivingBriefEngine.stripVoiceBriefMarkup(reply)
        assertFalse(cleanDisplay.contains("VOICE_BRIEF"))
        assertTrue(NumberedChoicesParser.parse(cleanDisplay).hasChoices)

        // 3. Streaming partial unclosed tag must also stay hidden
        val streaming = "正文内容在这里。\n\n<!--VOICE_BRIEF-->正在生成口播稿还没闭合"
        assertEquals("正文内容在这里。", DrivingBriefEngine.stripVoiceBriefMarkup(streaming))
    }
}
