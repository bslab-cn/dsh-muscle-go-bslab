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
}
