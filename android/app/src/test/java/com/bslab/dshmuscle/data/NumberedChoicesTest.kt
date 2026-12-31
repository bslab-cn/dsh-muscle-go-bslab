package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberedChoicesTest {

    @Test
    fun parsesAcceptanceSampleIntoTwoIndependentGroupsWithoutDuplicates() {
        val sample = """
            ### 二、施工方案

            - [1] (推荐) 九项一起做
            - [2] 七项

            ### 三、施工模型
            说明行

            - [3] (推荐) Helium 高
            - [4] Carbon
            - [5] Sonnet
        """.trimIndent()

        val doc = NumberedChoicesParser.parse(sample)
        assertTrue(doc.hasChoices)
        assertFalse(doc.isSingleQuickGroup)
        assertEquals(2, doc.groups.size)
        assertEquals("", doc.bodyMarkdown)

        val g0 = doc.groups[0]
        assertEquals("二、施工方案", g0.title)
        assertTrue(g0.notes.isEmpty())
        assertEquals(ChoiceSelectionMode.SINGLE, g0.selectionMode)
        assertEquals(listOf("1", "2"), g0.options.map { it.marker })
        assertTrue(g0.options[0].recommended)
        assertFalse(g0.options[1].recommended)
        assertEquals("九项一起做", stripLeadingRecommendedTag(g0.options[0].label))

        val g1 = doc.groups[1]
        assertEquals("三、施工模型", g1.title)
        assertEquals(listOf("说明行"), g1.notes)
        assertEquals(ChoiceSelectionMode.SINGLE, g1.selectionMode)
        assertEquals(listOf("3", "4", "5"), g1.options.map { it.marker })
        assertTrue(g1.options[0].recommended)
        assertFalse(g1.options[1].recommended)
        assertFalse(g1.options[2].recommended)
    }

    @Test
    fun parsesRestartedNumberingMultiDigitMoreThanSixItemsAndPreservesResetTimes() {
        val text = """
            先汇报一下进展，这段正文必须保留。

            ### 第一组：执行范围
            - [1] (推荐) 范围甲
            - [2] 范围乙
            - [3] 范围丙

            中间的普通说明也不能被吞掉。

            ### 第二组：运行池
            请结合额度与重置时间选择：
            - [1] Pool-A（周余量 82%，2026-12-25 04:00 重置）
            - [2] Pool-B（周余量 60%，周三 18:00 重置）
            - [10] Pool-C（周余量 35%，周五 00:00 重置）
            - [11] Pool-D（周余量 95%，下周一 09:00 重置）

            末尾提醒也要保留。
        """.trimIndent()

        val doc = NumberedChoicesParser.parse(text)
        assertEquals(2, doc.groups.size)
        assertEquals(7, doc.groups.sumOf { it.options.size })
        assertEquals(listOf("1", "2", "3"), doc.groups[0].options.map { it.marker })
        assertEquals(listOf("1", "2", "10", "11"), doc.groups[1].options.map { it.marker })
        assertTrue(doc.groups[1].options[2].label.contains("Pool-C（周余量 35%，周五 00:00 重置）"))
        assertTrue(doc.groups[1].options[0].label.contains("2026-12-25 04:00 重置"))

        assertTrue(doc.bodyMarkdown.contains("先汇报一下进展，这段正文必须保留。"))
        assertTrue(doc.bodyMarkdown.contains("中间的普通说明也不能被吞掉。"))
        assertTrue(doc.bodyMarkdown.contains("末尾提醒也要保留。"))
        assertFalse(doc.bodyMarkdown.contains("范围甲"))
        assertFalse(doc.bodyMarkdown.contains("Pool-C"))
    }

    @Test
    fun parsesBoldRecommendedLettersAndChineseBrackets() {
        val text = """
            ### 方案（请选择）
            - **[1] (推荐) 粗体整行**
            - **[2]** 粗体标号
            **[3] (推荐)** 带粗体推荐

            ### 风格
            - 【A】 (推荐) 简洁
            - 【B】 详尽
            - 【10】 扩展
        """.trimIndent()

        // First block is ASCII bracket numeric; second mixes alpha and numeric so splits cleanly.
        val doc = NumberedChoicesParser.parse(text)
        assertEquals(2, doc.groups.size)

        val g0 = doc.groups[0]
        assertEquals(listOf("1", "2", "3"), g0.options.map { it.marker })
        assertTrue(g0.options[0].recommended)
        assertEquals("(推荐) 粗体整行", g0.options[0].label)
        assertFalse(g0.options[1].recommended)
        assertEquals("粗体标号", g0.options[1].label)
        assertTrue(g0.options[2].recommended)
        assertEquals("(推荐) 带粗体推荐", g0.options[2].label)

        val g1 = doc.groups[1]
        assertEquals(listOf("A", "B"), g1.options.map { it.marker })
        assertTrue(g1.options[0].recommended)
        assertEquals("简洁", stripLeadingRecommendedTag(g1.options[0].label))
        assertEquals("详尽", g1.options[1].label)
    }

    @Test
    fun parsesChineseBracketMultiDigitAndPlainLetterChoices() {
        val cjk = """
            ### 题一
            - 【1】 第一项
            - 【10】 第十项

            ### 题二：请选择一个
            A. 选项甲
            B. 选项乙
            C. 选项丙
        """.trimIndent()

        val doc = NumberedChoicesParser.parse(cjk)
        assertEquals(2, doc.groups.size)
        assertEquals(listOf("1", "10"), doc.groups[0].options.map { it.marker })
        assertEquals(listOf("A", "B", "C"), doc.groups[1].options.map { it.marker })
        assertEquals("选项甲", doc.groups[1].options[0].label)
    }

    @Test
    fun keepsNormalListsCodeFencesLinksAndTaskListsVerbatim() {
        val text = """
            已完成事项：
            1. 整理目录
            2. 修复异常
            3. 补充说明

            注意事项：
            - 第一条
            - 第二条

            参考链接：
            - [1](https://example.com/a)
            - [2](https://example.com/b)
            [3]: https://example.com/c

            任务状态：
            - [x] 已完成一
            - [X] 已完成二

            ```markdown
            ### 假题目
            - [1] 代码围栏里不能解析
            - [2] 必须保持原文
            ```
        """.trimIndent()

        val doc = NumberedChoicesParser.parse(text)
        assertFalse(doc.hasChoices)
        assertTrue(doc.groups.isEmpty())
        assertEquals(text, doc.bodyMarkdown)
    }

    @Test
    fun supportsGenericHeadingWithoutBusinessKeywordsAndMultiSelectPerGroup() {
        val text = """
            ### 一、需要开启哪些模块（可多选）
            - [1] 缓存
            - [2] 日志
            - [3] 监控

            ### 二、部署节奏（仅单选，不可多选）
            - [1] (推荐) 立即上线
            - [2] 灰度发布
        """.trimIndent()

        val doc = NumberedChoicesParser.parse(text)
        assertEquals(2, doc.groups.size)
        assertFalse(doc.isSingleQuickGroup)
        assertEquals(ChoiceSelectionMode.MULTI, doc.groups[0].selectionMode)
        assertEquals(ChoiceSelectionMode.SINGLE, doc.groups[1].selectionMode)
    }

    @Test
    fun keepsSingleSingleSelectGroupAsQuickGroupAndMarksSingleMultiSelectAsCard() {
        val singleQuick = """
            ### 怎么推进？
            - [1] (推荐) 先改解析
            - [2] 全部一起改
        """.trimIndent()
        val quickDoc = NumberedChoicesParser.parse(singleQuick)
        assertTrue(quickDoc.isSingleQuickGroup)
        assertEquals(2, quickDoc.groups[0].options.size)
        assertTrue(quickDoc.bodyMarkdown.contains("怎么推进"))
        assertFalse(quickDoc.bodyMarkdown.contains("先改解析"))

        val singleMulti = """
            ### 勾选需要的检查项（可多选）
            - [1] 语法检查
            - [2] 单元测试
            - [3] 打包验证
        """.trimIndent()
        val multiDoc = NumberedChoicesParser.parse(singleMulti)
        assertFalse(multiDoc.isSingleQuickGroup)
        assertEquals(1, multiDoc.groups.size)
        assertEquals(ChoiceSelectionMode.MULTI, multiDoc.groups[0].selectionMode)
    }

    @Test
    fun stateTransitionsAreIndependentRecommendedIsNotSelectedAndPayloadFollowsOrder() {
        val sample = """
            ### 组甲
            - [1] (推荐) 方案一
            - [2] 方案二

            ### 组乙
            说明行

            - [3] (推荐) 选项三
            - [4] 选项四
            - [5] 选项五
        """.trimIndent()
        val doc = NumberedChoicesParser.parse(sample)
        val g0 = doc.groups[0]
        val g1 = doc.groups[1]

        // Recommended != selected.
        var state = NumberedChoiceState()
        assertTrue(state.selections.isEmpty())
        assertFalse(state.isReadyToSubmit(doc.groups))
        assertFalse(state.hasAnySelection(doc.groups))

        // User can pick the second group first; first group stays untouched and cannot submit yet.
        state = state.toggle(g1, "3")
        assertEquals(emptyList<String>(), state.selectedMarkers(g0.id))
        assertEquals(listOf("3"), state.selectedMarkers(g1.id))
        assertFalse(state.isReadyToSubmit(doc.groups))
        assertTrue(state.hasAnySelection(doc.groups))

        // Pick first group -> now ready.
        state = state.toggle(g0, "1")
        assertTrue(state.isReadyToSubmit(doc.groups))

        // Change second group 3 -> 4; first group stays 1.
        state = state.toggle(g1, "4")
        assertEquals(listOf("1"), state.selectedMarkers(g0.id))
        assertEquals(listOf("4"), state.selectedMarkers(g1.id))

        // Payload ordered by question order regardless of click order.
        val payload = formatChoicePayload(doc.groups, state.selections)
        assertEquals(
            "组甲：[1] (推荐) 方案一\n组乙：[4] 选项四",
            payload,
        )

        // Deselect first group -> no longer ready, second group untouched.
        state = state.toggle(g0, "1")
        assertEquals(emptyList<String>(), state.selectedMarkers(g0.id))
        assertEquals(listOf("4"), state.selectedMarkers(g1.id))
        assertFalse(state.isReadyToSubmit(doc.groups))
    }

    @Test
    fun multiSelectPayloadUsesOriginalOptionOrderAndRespectsRestartedMarkers() {
        val text = """
            ### 第一题（可多选）
            - [1] Alpha
            - [2] Beta
            - [3] Gamma

            ### 第二题
            - [1] One
            - [2] Two
        """.trimIndent()
        val doc = NumberedChoicesParser.parse(text)
        val g0 = doc.groups[0]
        val g1 = doc.groups[1]

        var state = NumberedChoiceState()
        state = state.toggle(g0, "3")
        state = state.toggle(g0, "1")
        state = state.toggle(g1, "2")
        assertTrue(state.isReadyToSubmit(doc.groups))
        assertEquals(
            "第一题（可多选）：[1] Alpha；[3] Gamma\n第二题：[2] Two",
            formatChoicePayload(doc.groups, state.selections),
        )

        // Toggle off "3" in multi-select keeps "1" and second group "2".
        state = state.toggle(g0, "3")
        assertEquals(listOf("1"), state.selectedMarkers(g0.id))
        assertEquals(listOf("2"), state.selectedMarkers(g1.id))
    }

    @Test
    fun storeIsolatesCardsByHostSessionMessagePreventsDoubleTapAndRetainsOnFailure() {
        val doc = NumberedChoicesParser.parse(
            """
            ### A
            - [1] A1
            - [2] A2

            ### B
            - [3] B1
            - [4] B2
            """.trimIndent(),
        )
        val store = ChoiceCardStore()
        val kHostASess1Msg1 = ChoiceCardKey("host-a", "sess-1", "msg-1", doc.groups.hashCode())
        val kHostBSess1Msg1 = ChoiceCardKey("host-b", "sess-1", "msg-1", doc.groups.hashCode())
        val kHostASess2Msg1 = ChoiceCardKey("host-a", "sess-2", "msg-1", doc.groups.hashCode())
        val kHostASess1Msg2 = ChoiceCardKey("host-a", "sess-1", "msg-2", doc.groups.hashCode())

        store.toggle(kHostASess1Msg1, doc.groups[0], "1")
        store.toggle(kHostASess1Msg1, doc.groups[1], "4")

        // No bleed across hosts, sessions, or messages.
        assertTrue(store.stateFor(kHostBSess1Msg1).selections.isEmpty())
        assertTrue(store.stateFor(kHostASess2Msg1).selections.isEmpty())
        assertTrue(store.stateFor(kHostASess1Msg2).selections.isEmpty())

        // Begin submit locks card; double-tap returns null; toggle while submitting is ignored.
        val attempt1 = store.beginSubmit(kHostASess1Msg1, doc.groups)
        assertNotNull(attempt1)
        assertNull(store.beginSubmit(kHostASess1Msg1, doc.groups))
        store.toggle(kHostASess1Msg1, doc.groups[0], "2")
        assertEquals(listOf("1"), store.stateFor(kHostASess1Msg1).selectedMarkers(doc.groups[0].id))

        // Failure retains all selections and unlocks retry.
        assertTrue(store.finishSubmit(kHostASess1Msg1, attempt1!!, success = false, errorMessage = "网络超时"))
        val afterFail = store.stateFor(kHostASess1Msg1)
        assertFalse(afterFail.submitting)
        assertFalse(afterFail.submitted)
        assertEquals("网络超时", afterFail.lastError)
        assertEquals(listOf("1"), afterFail.selectedMarkers(doc.groups[0].id))
        assertEquals(listOf("4"), afterFail.selectedMarkers(doc.groups[1].id))

        // Stale attempt callback cannot overwrite new state.
        val attempt2 = store.beginSubmit(kHostASess1Msg1, doc.groups)
        assertNotNull(attempt2)
        assertFalse(store.finishSubmit(kHostASess1Msg1, attempt1, success = true))
        assertTrue(store.stateFor(kHostASess1Msg1).submitting)

        // Confirmed success clears selections and marks submitted.
        assertTrue(store.finishSubmit(kHostASess1Msg1, attempt2!!, success = true))
        val afterOk = store.stateFor(kHostASess1Msg1)
        assertTrue(afterOk.submitted)
        assertFalse(afterOk.submitting)
        assertTrue(afterOk.selections.isEmpty())
        assertNull(store.beginSubmit(kHostASess1Msg1, doc.groups))
    }

    @Test
    fun noteBetweenHeadingAndOptionsWithBlankLineAttachesCleanly() {
        val text = """
            ### 第一题

            请根据优先级选择：

            - [1] 先修稳定性
            - [2] 先补功能

            ### 第二题
            - [1] 方案甲
            - [2] 方案乙
        """.trimIndent()
        val doc = NumberedChoicesParser.parse(text)
        assertEquals(2, doc.groups.size)
        assertEquals("第一题", doc.groups[0].title)
        assertEquals(listOf("请根据优先级选择："), doc.groups[0].notes)
        assertEquals("第二题", doc.groups[1].title)
        assertEquals("", doc.bodyMarkdown)
    }

    @Test
    fun recommendedNegationIsNotMarkedRecommended() {
        val text = """
            ### 选择方案
            - [1] (推荐) 稳妥方案
            - [2] 不推荐的高风险方案
        """.trimIndent()
        val doc = NumberedChoicesParser.parse(text)
        assertEquals(1, doc.groups.size)
        assertTrue(doc.groups[0].options[0].recommended)
        assertFalse(doc.groups[0].options[1].recommended)
        assertEquals("[1] (推荐) 稳妥方案", doc.groups[0].options[0].sendText)
        assertEquals("[2] 不推荐的高风险方案", doc.groups[0].options[1].sendText)
    }

    @Test
    fun classifiesOpenEndedNumberedQuestionsUnderNextStepAsOpenQuestionCard() {
        val text = """
            三、这套组合的最终形态已经齐活。

            ### 下一步你想怎么推进？

            1. 手头有没有现成的小音箱（USB / 3.5mm / 蓝牙），以及你打算先放主卧床头还是小玉米书桌？
            2. 树莓派 3B 现在装好系统了吗，能 SSH 连上不？
        """.trimIndent()

        val doc = NumberedChoicesParser.parse(text)
        assertFalse(doc.hasChoices)
        assertTrue(doc.hasOpenQuestions)
        assertTrue(doc.hasInteractiveGroups)
        assertFalse(doc.isSingleQuickGroup)
        assertEquals(1, doc.questionGroups.size)
        val qGroup = doc.questionGroups[0]
        assertEquals(ChoiceGroupKind.OPEN_QUESTION, qGroup.kind)
        assertEquals("下一步你想怎么推进？", qGroup.title)
        assertEquals(2, qGroup.options.size)
        assertTrue(doc.bodyMarkdown.contains("三、这套组合的最终形态已经齐活。"))
        assertFalse(doc.bodyMarkdown.contains("下一步你想怎么推进"))
        assertFalse(doc.bodyMarkdown.contains("手头有没有现成的小音箱"))

        assertEquals(
            "> 1. 手头有没有现成的小音箱（USB / 3.5mm / 蓝牙），以及你打算先放主卧床头还是小玉米书桌？\n1. ",
            formatOpenQuestionItemTemplate(qGroup.options[0]),
        )
        assertEquals(
            "> 1. 手头有没有现成的小音箱（USB / 3.5mm / 蓝牙），以及你打算先放主卧床头还是小玉米书桌？\n1. \n\n" +
                "> 2. 树莓派 3B 现在装好系统了吗，能 SSH 连上不？\n2. ",
            formatOpenQuestionGroupTemplate(qGroup),
        )
    }

    @Test
    fun classifiesInfoGatheringListAsOpenQuestionCard() {
        val text = """
            动手前先确认两个问题：
            1. 预算大概多少？
            2. 更看重便携还是续航？
        """.trimIndent()

        val doc = NumberedChoicesParser.parse(text)
        assertFalse(doc.hasChoices)
        assertTrue(doc.hasOpenQuestions)
        assertEquals(1, doc.questionGroups.size)
        assertEquals("动手前先确认两个问题", doc.questionGroups[0].title)
    }

    @Test
    fun doesNotMisclassifyProseExplanationMentioningChoiceWordsOrRhetoricalFaq() {
        val explanationAndRealChoices = """
            问题是由解析误判和单组点选交互过激两处叠加造成的：

            1. 把“编号追问”误判成了“单选按钮”。
            2. 单组卡片一点即发裸数字。

            等你定：这套编号交互按哪种方案改
            - [1] (推荐) 拦截问句误判并统一先选后发
            - [2] 增加问句清单点按作答
        """.trimIndent()

        val doc = NumberedChoicesParser.parse(explanationAndRealChoices)
        assertTrue(doc.hasChoices)
        assertFalse(doc.hasOpenQuestions)
        assertEquals(1, doc.groups.size)
        assertEquals("等你定：这套编号交互按哪种方案改", doc.groups[0].title)
        assertEquals(listOf("1", "2"), doc.groups[0].options.map { it.marker })
        assertTrue(doc.bodyMarkdown.contains("1. 把“编号追问”误判成了“单选按钮”。"))
        assertTrue(doc.bodyMarkdown.contains("2. 单组卡片一点即发裸数字。"))

        val recommendedReasonProse = """
            给出这个推荐方案主要有两点原因：
            1. 改动面小，风险可控
            2. 兼容性最好
        """.trimIndent()
        val proseDoc = NumberedChoicesParser.parse(recommendedReasonProse)
        assertFalse(proseDoc.hasInteractiveGroups)
        assertEquals(recommendedReasonProse, proseDoc.bodyMarkdown)

        val midArticleFaq = """
            常见问题：
            1. 为什么会超时？
            2. 怎么避免重连失败？

            下面我们逐一分析上面两个问题的底层机制。
            第一部分先看连接保活策略。
        """.trimIndent()
        val faqDoc = NumberedChoicesParser.parse(midArticleFaq)
        assertFalse(faqDoc.hasInteractiveGroups)
        assertEquals(midArticleFaq, faqDoc.bodyMarkdown)
    }

    @Test
    fun singleUntitledChoiceGroupPayloadOmitsRedundantQuestionPrefix() {
        val doc = NumberedChoicesParser.parse(
            """
            - [1] 先改解析
            - [2] 全部一起改
            """.trimIndent(),
        )
        assertTrue(doc.isSingleQuickGroup)
        val payload = formatChoicePayload(doc.groups, mapOf(doc.groups[0].id to listOf("1")))
        assertEquals("[1] 先改解析", payload)
    }
}
