package com.bslab.dshmuscle.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun pendingQuestionVoiceIntentsAnswerSkipAndCustomizeProperly() {
        val singleAsk = HostRequest.Ask(
            eventId = "evt-1",
            sessionId = "s1",
            questions = listOf(
                Question(
                    id = "q1",
                    question = "什么时候发布？",
                    header = "发布时间",
                    detail = null,
                    options = listOf(
                        QuestionOption("立即发布", null),
                        QuestionOption("(推荐) 今晚八点发布", null),
                        QuestionOption("明天上午发布", null),
                    ),
                    multi = false,
                ),
            ),
        )

        // 报号选答案
        val pick1 = DrivingBriefEngine.parseDrivingVoiceIntent("选 1", false, null, singleAsk)
        assertTrue(pick1 is DrivingVoiceIntent.AnswerPendingQuestion)
        assertEquals(
            listOf(Triple("q1", listOf("立即发布"), null)),
            (pick1 as DrivingVoiceIntent.AnswerPendingQuestion).answers,
        )

        val pick2 = DrivingBriefEngine.parseDrivingVoiceIntent("第二个", false, null, singleAsk)
        assertTrue(pick2 is DrivingVoiceIntent.AnswerPendingQuestion)
        assertEquals(
            listOf(Triple("q1", listOf("(推荐) 今晚八点发布"), null)),
            (pick2 as DrivingVoiceIntent.AnswerPendingQuestion).answers,
        )

        // 直接说选项文字
        val byLabel = DrivingBriefEngine.parseDrivingVoiceIntent("明天上午发布", false, null, singleAsk)
        assertTrue(byLabel is DrivingVoiceIntent.AnswerPendingQuestion)
        assertEquals(
            listOf(Triple("q1", listOf("明天上午发布"), null)),
            (byLabel as DrivingVoiceIntent.AnswerPendingQuestion).answers,
        )

        // 按推荐回答（优先推荐标记，无标记兜底首项）
        val byRec = DrivingBriefEngine.parseDrivingVoiceIntent("按推荐的", false, null, singleAsk)
        assertTrue(byRec is DrivingVoiceIntent.AnswerPendingQuestion)
        assertEquals(
            listOf(Triple("q1", listOf("(推荐) 今晚八点发布"), null)),
            (byRec as DrivingVoiceIntent.AnswerPendingQuestion).answers,
        )

        val noRecAsk = singleAsk.copy(
            questions = listOf(
                singleAsk.questions[0].copy(
                    options = listOf(QuestionOption("选项A", null), QuestionOption("选项B", null)),
                ),
            ),
        )
        val noRecPick = DrivingBriefEngine.parseDrivingVoiceIntent("默认推荐", false, null, noRecAsk)
        assertTrue(noRecPick is DrivingVoiceIntent.AnswerPendingQuestion)
        assertEquals(
            listOf(Triple("q1", listOf("选项A"), null)),
            (noRecPick as DrivingVoiceIntent.AnswerPendingQuestion).answers,
        )

        // 自由口述自定义回答
        val custom = DrivingBriefEngine.parseDrivingVoiceIntent("等明天下午两点开完会再发", false, null, singleAsk)
        assertTrue(custom is DrivingVoiceIntent.AnswerPendingQuestion)
        assertEquals(
            listOf(Triple("q1", emptyList<String>(), "等明天下午两点开完会再发")),
            (custom as DrivingVoiceIntent.AnswerPendingQuestion).answers,
        )

        // 明确越界编号不误答
        val oob = DrivingBriefEngine.parseDrivingVoiceIntent("选 9", false, null, singleAsk)
        assertTrue(oob is DrivingVoiceIntent.SendFollowUp)

        // 口头跳过 / 拒绝回答
        assertEquals(DrivingVoiceIntent.DeclinePendingQuestion, DrivingBriefEngine.parseDrivingVoiceIntent("跳过", false, null, singleAsk))
        assertEquals(DrivingVoiceIntent.DeclinePendingQuestion, DrivingBriefEngine.parseDrivingVoiceIntent("不回答", false, null, singleAsk))
        assertEquals(DrivingVoiceIntent.DeclinePendingQuestion, DrivingBriefEngine.parseDrivingVoiceIntent("拒绝回答", false, null, singleAsk))
        assertEquals(DrivingVoiceIntent.DeclinePendingQuestion, DrivingBriefEngine.parseDrivingVoiceIntent("取消", false, null, singleAsk))

        // 多题问答
        val multiAsk = HostRequest.Ask(
            eventId = "evt-2",
            sessionId = "s1",
            questions = listOf(
                Question(
                    id = "plan",
                    question = "选哪个业务方案？",
                    header = "业务方案",
                    detail = null,
                    options = listOf(
                        QuestionOption("(推荐) 方案A", null),
                        QuestionOption("方案B", null),
                    ),
                    multi = false,
                ),
                Question(
                    id = "model",
                    question = "用哪个模型？",
                    header = "施工模型",
                    detail = null,
                    options = listOf(
                        QuestionOption("轻量模型", null),
                        QuestionOption("(推荐) 中档主力", null),
                        QuestionOption("高阶模型", null),
                    ),
                    multi = false,
                ),
            ),
        )
        val m1 = DrivingBriefEngine.parseDrivingVoiceIntent("1 和 2", false, null, multiAsk)
        assertTrue(m1 is DrivingVoiceIntent.AnswerPendingQuestion)
        assertEquals(
            listOf(
                Triple("plan", listOf("(推荐) 方案A"), null),
                Triple("model", listOf("(推荐) 中档主力"), null),
            ),
            (m1 as DrivingVoiceIntent.AnswerPendingQuestion).answers,
        )

        val m2 = DrivingBriefEngine.parseDrivingVoiceIntent("第一题选 2 第二题选 1", false, null, multiAsk)
        assertTrue(m2 is DrivingVoiceIntent.AnswerPendingQuestion)
        assertEquals(
            listOf(
                Triple("plan", listOf("方案B"), null),
                Triple("model", listOf("轻量模型"), null),
            ),
            (m2 as DrivingVoiceIntent.AnswerPendingQuestion).answers,
        )

        val m3 = DrivingBriefEngine.parseDrivingVoiceIntent("第一题选 2，其余按推荐", false, null, multiAsk)
        assertTrue(m3 is DrivingVoiceIntent.AnswerPendingQuestion)
        assertEquals(
            listOf(
                Triple("plan", listOf("方案B"), null),
                Triple("model", listOf("(推荐) 中档主力"), null),
            ),
            (m3 as DrivingVoiceIntent.AnswerPendingQuestion).answers,
        )

        // 多题仅给一题且未说其余按推荐，不得半残提交
        val partial = DrivingBriefEngine.parseDrivingVoiceIntent("选 2", false, null, multiAsk)
        assertTrue(partial is DrivingVoiceIntent.SendFollowUp)

        // 单题多选
        val multiSelectAsk = HostRequest.Ask(
            eventId = "evt-3",
            sessionId = "s1",
            questions = listOf(
                Question(
                    id = "targets",
                    question = "发布到哪些端？",
                    header = "发布端",
                    detail = null,
                    options = listOf(
                        QuestionOption("Android", null),
                        QuestionOption("Desktop", null),
                        QuestionOption("Web", null),
                    ),
                    multi = true,
                ),
            ),
        )
        val ms = DrivingBriefEngine.parseDrivingVoiceIntent("选 1 和 2", false, null, multiSelectAsk)
        assertTrue(ms is DrivingVoiceIntent.AnswerPendingQuestion)
        assertEquals(
            listOf(Triple("targets", listOf("Android", "Desktop"), null)),
            (ms as DrivingVoiceIntent.AnswerPendingQuestion).answers,
        )
    }

    @Test
    fun multiGroupNumberedChoiceCardsSupportNaturalSpokenSubmissionAndRejectInvalid() {
        val twoGroupDoc = NumberedChoicesParser.parse(
            """
            请同时确认以下两项：

            ### 一、业务方案
            - [1] (推荐) 保持现有架构小改
            - [2] 拆分成独立模块

            ### 二、施工模型
            - [1] 轻量快模型
            - [2] (推荐) 跨池中档主力
            - [3] 当前主脑直接做
            """.trimIndent(),
        )
        assertEquals(2, twoGroupDoc.groups.size)

        // 按组序连报
        listOf("选1和2", "1和2", "1、2", "1 2", "一和二", "第一个1第二个2", "问题1选1问题2选2", "方案选1模型选2").forEach { phrase ->
            val intent = DrivingBriefEngine.parseDrivingVoiceIntent(phrase, false, twoGroupDoc)
            assertTrue("expected PickChoice for '$phrase', got $intent", intent is DrivingVoiceIntent.PickChoice)
            val payload = (intent as DrivingVoiceIntent.PickChoice).payloadText
            assertTrue("group 0 must pick [1] for '$phrase': $payload", payload.contains("业务方案：[1]"))
            assertTrue("group 1 must pick [2] for '$phrase': $payload", payload.contains("施工模型：[2]"))
        }

        // 中文数字与指定顺序
        val picked13 = DrivingBriefEngine.parseDrivingVoiceIntent("选一和三", false, twoGroupDoc)
        assertTrue(picked13 is DrivingVoiceIntent.PickChoice)
        assertTrue((picked13 as DrivingVoiceIntent.PickChoice).payloadText.contains("业务方案：[1]"))
        assertTrue(picked13.payloadText.contains("施工模型：[3]"))

        val swapped = DrivingBriefEngine.parseDrivingVoiceIntent("第一组选2第二组选1", false, twoGroupDoc)
        assertTrue(swapped is DrivingVoiceIntent.PickChoice)
        assertTrue((swapped as DrivingVoiceIntent.PickChoice).payloadText.contains("业务方案：[2]"))
        assertTrue(swapped.payloadText.contains("施工模型：[1]"))

        // 部分指定 + 推荐兜底
        val kwRec = DrivingBriefEngine.parseDrivingVoiceIntent("方案选1模型按推荐", false, twoGroupDoc)
        assertTrue(kwRec is DrivingVoiceIntent.PickChoice)
        assertTrue((kwRec as DrivingVoiceIntent.PickChoice).payloadText.contains("业务方案：[1]"))
        assertTrue(kwRec.payloadText.contains("施工模型：[2]"))

        val restRec = DrivingBriefEngine.parseDrivingVoiceIntent("选2其余按推荐", false, twoGroupDoc)
        assertTrue(restRec is DrivingVoiceIntent.PickChoice)
        assertTrue((restRec as DrivingVoiceIntent.PickChoice).payloadText.contains("业务方案：[2]"))
        assertTrue(restRec.payloadText.contains("施工模型：[2]"))

        val secondRest = DrivingBriefEngine.parseDrivingVoiceIntent("第二个选3其他按推荐", false, twoGroupDoc)
        assertTrue(secondRest is DrivingVoiceIntent.PickChoice)
        assertTrue((secondRest as DrivingVoiceIntent.PickChoice).payloadText.contains("业务方案：[1]"))
        assertTrue(secondRest.payloadText.contains("施工模型：[3]"))

        // 三组选卡
        val threeGroupDoc = NumberedChoicesParser.parse(
            """
            ### 一、业务方案
            - [1] (推荐) 方案A
            - [2] 方案B

            ### 二、施工模型
            - [1] 模型A
            - [2] (推荐) 模型B

            ### 三、发布渠道
            - [1] 仅本地
            - [2] 测试包
            - [3] (推荐) 正式包
            """.trimIndent(),
        )
        assertEquals(3, threeGroupDoc.groups.size)
        val threePick = DrivingBriefEngine.parseDrivingVoiceIntent("选2和1和3", false, threeGroupDoc)
        assertTrue(threePick is DrivingVoiceIntent.PickChoice)
        val threePayload = (threePick as DrivingVoiceIntent.PickChoice).payloadText
        assertTrue(threePayload.contains("业务方案：[2]"))
        assertTrue(threePayload.contains("施工模型：[1]"))
        assertTrue(threePayload.contains("发布渠道：[3]"))

        val threeRest = DrivingBriefEngine.parseDrivingVoiceIntent("选2，其余按推荐", false, threeGroupDoc)
        assertTrue(threeRest is DrivingVoiceIntent.PickChoice)
        val threeRestPayload = (threeRest as DrivingVoiceIntent.PickChoice).payloadText
        assertTrue(threeRestPayload.contains("业务方案：[2]"))
        assertTrue(threeRestPayload.contains("施工模型：[2]"))
        assertTrue(threeRestPayload.contains("发布渠道：[3]"))

        // 非法越界 / 数量不匹配 / 自由语句均不得误触发 PickChoice
        listOf(
            "选1和9",
            "选9和2",
            "第一组选2第二组选9",
            "方案选9模型选1",
            "选1",
            "选1和2和3",
            "帮我改一下方案二再对比模型",
            "第二组选1",
        ).forEach { bad ->
            val intent = DrivingBriefEngine.parseDrivingVoiceIntent(bad, false, twoGroupDoc)
            assertTrue("expected SendFollowUp for '$bad', got $intent", intent is DrivingVoiceIntent.SendFollowUp)
        }
    }

    @Test
    fun recommendationIsNeverInventedWhenAGroupMarksNone() {
        val partly = NumberedChoicesParser.parse(
            """
            请定两件事。

            **报价方式**
            - [1] (推荐) 按到岸价
            - [2] 按离岸价

            **清理方式**
            - [1] 全部删除旧文件再重建
            - [2] 只补缺的部分
            """.trimIndent(),
        )
        assertEquals(2, partly.groups.size)
        assertNull(DrivingBriefEngine.recommendedSelections(partly))
        assertEquals(
            DrivingVoiceIntent.NoRecommendation,
            DrivingBriefEngine.parseDrivingVoiceIntent("按推荐的做", false, partly),
        )
        assertTrue(
            "the rest cannot be filled in without a recommendation",
            DrivingBriefEngine.parseDrivingVoiceIntent("第一个选1，其余按推荐", false, partly) !is DrivingVoiceIntent.PickChoice,
        )
        // Naming every group explicitly still works.
        val explicit = DrivingBriefEngine.parseDrivingVoiceIntent("第一个选1，第二个选2", false, partly)
        assertTrue(explicit is DrivingVoiceIntent.PickChoice)
    }
}
