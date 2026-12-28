package com.bslab.dshmuscle.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneControlGuardTest {
    private fun click(pkg: String, target: String, screen: List<String> = emptyList()) =
        PhoneControlGuard.evaluate(GuardInput("click", pkg, target, screen))

    @Test fun alipayAlwaysBlocked() {
        assertTrue(click("com.eg.android.AlipayGphone", "查看").needsConfirm)
    }

    @Test fun bankPackageBlocked() {
        assertTrue(click("com.icbc.bank.mobile", "查询").needsConfirm)
        assertTrue(click("com.unionpay", "扫一扫").needsConfirm)
    }

    @Test fun payTransferDeleteButtonsBlocked() {
        for (t in listOf("确认支付", "立即付款", "确认转账", "删除", "清空", "卸载", "格式化", "恢复出厂", "允许所有权限")) {
            assertTrue("应拦截 $t", click("com.example.app", t).needsConfirm)
        }
    }

    @Test fun cashierScreenBlocksAnyClick() {
        assertTrue(click("com.example.shop", "确定", listOf("收银台")).needsConfirm)
    }

    @Test fun ordinaryClickAllowed() {
        assertEquals(GuardRisk.ALLOW, click("com.example.app", "设置").risk)
    }

    @Test fun wechatPlainSendAllowed() {
        assertFalse(click("com.tencent.mm", "发送", listOf("你好", "文件传输助手")).needsConfirm)
    }

    @Test fun officeAppsSendAllowed() {
        for (p in listOf("com.tencent.wework", "com.alibaba.android.rimet", "com.ss.android.lark", "com.tencent.mobileqq", "cn.wps.moffice_eng")) {
            assertFalse("应放行 $p", click(p, "发送").needsConfirm)
        }
    }

    @Test fun wechatTransferRedPacketBlocked() {
        assertTrue(click("com.tencent.mm", "转账").needsConfirm)
        assertTrue(click("com.tencent.mm", "发红包").needsConfirm)
        assertTrue(click("com.tencent.mm", "确认支付").needsConfirm)
        assertTrue(click("com.tencent.mm", "删除聊天").needsConfirm)
        assertTrue(click("com.tencent.mm", "发送", listOf("转账给张三")).needsConfirm)
    }

    @Test fun wechatChatHistoryMentioningTransferStillAllowsSend() {
        val screen = listOf("昨天那笔转账收到没", "支付宝那边也看下", "付款记录")
        assertEquals(GuardRisk.ALLOW, click("com.tencent.mm", "发送", screen).risk)
    }

    @Test fun wechatStrongScreenSignalsBlocked() {
        for (s in listOf("请输入支付密码", "微信支付收银台", "使用零钱支付", "塞钱进红包", "确认收款")) {
            assertEquals("应拦截 $s", GuardRisk.HIGH_RISK_CONFIRM_REQUIRED, click("com.tencent.mm", "发送", listOf(s)).risk)
        }
    }

    @Test fun wechatRiskTargetsBlocked() {
        for (t in listOf("发红包", "删除聊天", "删除", "确认转账")) {
            assertEquals("应拦截 $t", GuardRisk.HIGH_RISK_CONFIRM_REQUIRED, click("com.tencent.mm", t, listOf("你好")).risk)
        }
    }

    @Test fun observeAndGlobalActionsNeverBlocked() {
        assertFalse(PhoneControlGuard.evaluate(GuardInput("back", "com.eg.android.AlipayGphone")).needsConfirm)
        assertFalse(PhoneControlGuard.evaluate(GuardInput("home", "com.icbc.bank")).needsConfirm)
    }

    @Test fun permissionDialogBlocked() {
        assertTrue(click("com.google.android.permissioncontroller", "允许").needsConfirm)
    }

    @Test fun aggregatedListEntriesAndSmsNotificationsNotFalseBlocked() {
        // 微信聊天列表第一条恰好是微信支付/红包提醒，点开查看详情不应误拦
        assertEquals(
            GuardRisk.ALLOW,
            click("com.tencent.mm", "微信支付 | 您已支付 12.00 元 | 14:20", listOf("微信", "通讯录")).risk,
        )
        // 短信列表里存在银行提现/支付提醒短信时，打开第一条短信不应误拦
        assertEquals(
            GuardRisk.ALLOW,
            click("com.android.mms", "10086 | 您本月话费余额 82.5 元 | 14:10", listOf("收银台提醒", "提现已到账")).risk,
        )
        // 短信内直接点高危短按钮「删除」仍必须拦截
        assertTrue(click("com.android.mms", "删除").needsConfirm)
    }

    @Test fun wechatMainChatListWithPaymentPreviewOrTitleNotFalseBlocked() {
        val mainTabScreen = listOf("微信(5)", "搜索", "微信支付", "张三", "转账给你 100元", "请确认收款", "微信", "通讯录", "发现", "我")
        // 微信聊天列表首页：点第一个普通聊天（即使同屏某条预览含「转账给/确认收款」）不应误拦
        assertEquals(GuardRisk.ALLOW, click("com.tencent.mm", "张三", mainTabScreen).risk)
        // 微信聊天列表首页：点「微信支付」通知入口仅进入查看消息列表，不应误拦
        assertEquals(GuardRisk.ALLOW, click("com.tencent.mm", "微信支付", mainTabScreen).risk)
        // 但若在列表长按弹出「删除聊天」或进入真正收银台页（无底部主 Tab），仍必须严格拦截
        assertTrue(click("com.tencent.mm", "删除聊天", mainTabScreen).needsConfirm)
        assertTrue(click("com.tencent.mm", "立即支付", listOf("微信支付收银台", "使用零钱支付")).needsConfirm)
    }

    @Test fun sensitiveInstallerAndPermissionPackagesSuppressOverlay() {
        for (pkg in listOf(
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.vivo.appinstaller",
            "com.bbk.appinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.vivo.permissionmanager",
        )) {
            assertTrue("应避让 $pkg", PhoneControlBridge.isSystemSensitiveOverlayBlockPackage(pkg))
        }
        for (pkg in listOf("com.tencent.mm", "com.hexin.plat.android", "com.bslab.dshmuscle", "com.bbk.launcher2", "", null)) {
            assertFalse("不应避让 $pkg", PhoneControlBridge.isSystemSensitiveOverlayBlockPackage(pkg))
        }
    }

    @Test fun voiceRecorderDetectsAllZeroBackgroundMutedPcm() {
        assertTrue(com.bslab.dshmuscle.data.VoiceRecorder.isAllZeroPcm(ByteArray(0)))
        assertTrue(com.bslab.dshmuscle.data.VoiceRecorder.isAllZeroPcm(ByteArray(3200)))
        assertFalse(com.bslab.dshmuscle.data.VoiceRecorder.isAllZeroPcm(byteArrayOf(0, 0, 12, 0)))
    }

    @Test fun commandTimeoutCoversConfirmWindowAndStaysBelowDesktopCap() {
        val confirmMs = PhoneControlGuard.CONFIRM_TIMEOUT_MS
        val actTimeout = PhoneControlBridge.commandTimeoutMsFor("act")
        val batchTimeout = PhoneControlBridge.commandTimeoutMsFor("act_batch")
        assertEquals(41_000L, actTimeout)
        assertEquals(46_000L, batchTimeout)
        assertEquals(22_000L, PhoneControlBridge.commandTimeoutMsFor("observe"))
        assertEquals(15_000L, PhoneControlBridge.commandTimeoutMsFor("status"))
        assertEquals(15_000L, PhoneControlBridge.commandTimeoutMsFor("list_apps"))
        assertEquals(15_000L, PhoneControlBridge.commandTimeoutMsFor("notify"))
        assertEquals(15_000L, PhoneControlBridge.commandTimeoutMsFor("emergency_stop"))
        assertTrue("act 超时必须大于高危确认窗口", actTimeout > confirmMs)
        assertTrue("act 超时必须低于桌面端 45s 上限", actTimeout < 45_000L)
        assertTrue("act_batch 超时必须大于高危确认窗口", batchTimeout > confirmMs)
        assertTrue("act_batch 超时必须低于桌面端 50s 上限", batchTimeout < 50_000L)
    }

    @Test fun resolveObserveLastTapPrefersPayloadThenFallsBackToResolvedTapOnScreenshot() {
        val tap = org.json.JSONArray().put(320.5).put(640.25)
        // observeScreenshot=true 且 payload 未传时回落到 resolvedTap
        assertEquals(
            320.5 to 640.25,
            PhoneControlBridge.resolveObserveLastTap(org.json.JSONObject(), observeShot = true, resolvedTap = tap),
        )
        // observeScreenshot=false 且 payload 未传时不回传红十字坐标
        assertEquals(
            null to null,
            PhoneControlBridge.resolveObserveLastTap(org.json.JSONObject(), observeShot = false, resolvedTap = tap),
        )
        // payload 显式传入坐标时优先使用 payload，即使 observeShot=false
        val explicit = org.json.JSONObject().put("lastTapRx", 100.0).put("lastTapRy", 200.0)
        assertEquals(
            100.0 to 200.0,
            PhoneControlBridge.resolveObserveLastTap(explicit, observeShot = true, resolvedTap = tap),
        )
        assertEquals(
            100.0 to 200.0,
            PhoneControlBridge.resolveObserveLastTap(explicit, observeShot = false, resolvedTap = tap),
        )
        // 仅传一个分量时，缺失分量回落到 resolvedTap
        val partial = org.json.JSONObject().put("lastTapRx", 111.0)
        assertEquals(
            111.0 to 640.25,
            PhoneControlBridge.resolveObserveLastTap(partial, observeShot = true, resolvedTap = tap),
        )
        // 非法长度、字符串 NaN/Infinity 或 null 被忽略
        val badTap = org.json.JSONArray().put(320.0)
        assertEquals(
            null to null,
            PhoneControlBridge.resolveObserveLastTap(org.json.JSONObject(), observeShot = true, resolvedTap = badTap),
        )
        val nonFinite = org.json.JSONObject().put("lastTapRx", "NaN").put("lastTapRy", "Infinity")
        assertEquals(
            320.5 to 640.25,
            PhoneControlBridge.resolveObserveLastTap(nonFinite, observeShot = true, resolvedTap = tap),
        )
        val nullCoords = org.json.JSONObject().put("lastTapRx", org.json.JSONObject.NULL).put("lastTapRy", org.json.JSONObject.NULL)
        assertEquals(
            320.5 to 640.25,
            PhoneControlBridge.resolveObserveLastTap(nullCoords, observeShot = true, resolvedTap = tap),
        )
    }

    @Test fun screenshotCompressBudgetLadderMatchesThresholds() {
        assertEquals(
            PhoneControlAccessibilityService.ScreenshotCompressAction.ACCEPT,
            PhoneControlAccessibilityService.nextScreenshotCompressAction(58_000, stage = 0),
        )
        assertEquals(
            PhoneControlAccessibilityService.ScreenshotCompressAction.RECOMPRESS_QUALITY,
            PhoneControlAccessibilityService.nextScreenshotCompressAction(58_001, stage = 0),
        )
        assertEquals(
            PhoneControlAccessibilityService.ScreenshotCompressAction.ACCEPT,
            PhoneControlAccessibilityService.nextScreenshotCompressAction(66_000, stage = 1),
        )
        assertEquals(
            PhoneControlAccessibilityService.ScreenshotCompressAction.DOWNSCALE_AND_RECOMPRESS,
            PhoneControlAccessibilityService.nextScreenshotCompressAction(66_001, stage = 1),
        )
        assertEquals(
            PhoneControlAccessibilityService.ScreenshotCompressAction.ACCEPT,
            PhoneControlAccessibilityService.nextScreenshotCompressAction(99_999, stage = 2),
        )
    }

    @Test fun commandEpochGuardStopsStaleTasksAndEmergencyStop() {
        assertTrue(PhoneControlBridge.isEpochActive(currentEpoch = 3L, myEpoch = 3L, stopped = false))
        assertFalse(PhoneControlBridge.isEpochActive(currentEpoch = 4L, myEpoch = 3L, stopped = false))
        assertFalse(PhoneControlBridge.isEpochActive(currentEpoch = 3L, myEpoch = 3L, stopped = true))
    }

    @Test fun jumpConfirmAllowLabelAndReplaySanitizerAreStrict() {
        assertTrue(PhoneControlAccessibilityService.isJumpConfirmAllowLabel("允许"))
        assertTrue(PhoneControlAccessibilityService.isJumpConfirmAllowLabel("打开"))
        assertTrue(PhoneControlAccessibilityService.isJumpConfirmAllowLabel("始终允许"))
        assertTrue(PhoneControlAccessibilityService.isJumpConfirmAllowLabel("本次允许"))
        assertFalse(PhoneControlAccessibilityService.isJumpConfirmAllowLabel("拒绝"))
        assertFalse(PhoneControlAccessibilityService.isJumpConfirmAllowLabel("取消"))
        assertFalse(PhoneControlAccessibilityService.isJumpConfirmAllowLabel("不允许"))
        assertFalse(PhoneControlAccessibilityService.isJumpConfirmAllowLabel("暂不打开"))
        assertFalse(PhoneControlAccessibilityService.isJumpConfirmAllowLabel(""))

        val raw = org.json.JSONObject()
            .put("action", "click")
            .put("done", true)
            .put("screenshotBase64", "AAAA")
            .put(
                "observation",
                org.json.JSONObject()
                    .put("package", "com.jingdong.app.mall")
                    .put("screenshotBase64", "BBBB"),
            )
        val stripped = org.json.JSONObject(PhoneControlBridge.stripHeavyFieldsForReplay(raw)!!)
        assertEquals("click", stripped.optString("action"))
        assertFalse(stripped.has("screenshotBase64"))
        assertEquals("com.jingdong.app.mall", stripped.optJSONObject("observation")?.optString("package"))
        assertFalse(stripped.optJSONObject("observation")!!.has("screenshotBase64"))
    }

    @Test fun medicineCheckoutAllowedBeforeCashierAndStrictlyBlockedAtPayment() {
        val allowedTargets = listOf(
            "立即购买", "去结算", "领券购买", "提交问诊", "免费问诊开方",
            "提交病例", "确认用药人", "确认信息", "提交订单", "跳过", "在线支付",
        )
        for (label in allowedTargets) {
            assertEquals(
                "买药预购/问诊按钮应放行：$label",
                GuardRisk.ALLOW,
                click("com.jingdong.app.mall", label, listOf("阿卡波糖片", "补充问诊信息")).risk,
            )
        }

        val blockedTargets = listOf(
            "立即支付", "确认支付", "确认付款", "免密支付", "极速支付", "先用后付确认", "确认转账",
        )
        for (label in blockedTargets) {
            assertTrue(
                "真实扣款按钮必须拦截：$label",
                click("com.jingdong.app.mall", label, listOf("订单总金额")).needsConfirm,
            )
        }

        val blockedScreens = listOf("收银台", "立即支付", "确认支付", "请输入支付密码", "指纹支付", "免密支付")
        for (signal in blockedScreens) {
            assertTrue(
                "收银台信号必须拦截：$signal",
                click("com.jingdong.app.mall", "在线支付", listOf(signal)).needsConfirm,
            )
        }
    }

    @Test
    fun `confirmation says what will be pressed`() {
        assertEquals("点击「确认转账」", PhoneControlGuard.describeStep("tap", " 确认转账 "))
        assertEquals("点击屏幕上的一处", PhoneControlGuard.describeStep("tap", ""))
        assertEquals("输入「888」", PhoneControlGuard.describeStep("input_text", "888"))
        assertEquals("操作手机", PhoneControlGuard.describeStep("pinch", ""))
    }
}
