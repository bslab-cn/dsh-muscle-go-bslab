package com.bslab.dshmuscle.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneLocalVoiceRouterTest {
    @Test fun emergencyStopPhrases() {
        assertEquals(LocalVoiceAction.EmergencyStop, PhoneLocalVoiceRouter.match("急停"))
        assertEquals(LocalVoiceAction.EmergencyStop, PhoneLocalVoiceRouter.match("停下。"))
        assertEquals(LocalVoiceAction.EmergencyStop, PhoneLocalVoiceRouter.match("别动！"))
        assertEquals(LocalVoiceAction.EmergencyStop, PhoneLocalVoiceRouter.match("停止操作,"))
        assertEquals(LocalVoiceAction.EmergencyStop, PhoneLocalVoiceRouter.match("停止控机"))
    }

    @Test fun navigationPhrases() {
        assertEquals(LocalVoiceAction.Back, PhoneLocalVoiceRouter.match("返回"))
        assertEquals(LocalVoiceAction.Back, PhoneLocalVoiceRouter.match("返回上一页。"))
        assertEquals(LocalVoiceAction.Back, PhoneLocalVoiceRouter.match("上一页"))
        assertEquals(LocalVoiceAction.Home, PhoneLocalVoiceRouter.match("回桌面"))
        assertEquals(LocalVoiceAction.Home, PhoneLocalVoiceRouter.match("回到桌面！"))
        assertEquals(LocalVoiceAction.Home, PhoneLocalVoiceRouter.match("回到主屏幕"))
        assertEquals(LocalVoiceAction.Home, PhoneLocalVoiceRouter.match("主屏幕"))
        assertEquals(LocalVoiceAction.Recents, PhoneLocalVoiceRouter.match("最近任务"))
        assertEquals(LocalVoiceAction.Recents, PhoneLocalVoiceRouter.match("多任务。"))
        assertEquals(LocalVoiceAction.CloseApp, PhoneLocalVoiceRouter.match("关闭当前应用"))
        assertEquals(LocalVoiceAction.CloseApp, PhoneLocalVoiceRouter.match("关掉这个应用。"))
        assertEquals(LocalVoiceAction.CloseApp, PhoneLocalVoiceRouter.match("关上！"))
        assertEquals(LocalVoiceAction.CloseApp, PhoneLocalVoiceRouter.match("划掉"))
    }

    @Test fun dualInstancePickOnlyInVivoDialog() {
        val pkg = "com.vivo.doubleinstance"
        assertEquals(LocalVoiceAction.DualInstancePick("left"), PhoneLocalVoiceRouter.match("左边", pkg))
        assertEquals(LocalVoiceAction.DualInstancePick("left"), PhoneLocalVoiceRouter.match("打开左边那个。", pkg))
        assertEquals(LocalVoiceAction.DualInstancePick("left"), PhoneLocalVoiceRouter.match("点左边", pkg))
        assertEquals(LocalVoiceAction.DualInstancePick("left"), PhoneLocalVoiceRouter.match("第一个", pkg))

        assertEquals(LocalVoiceAction.DualInstancePick("right"), PhoneLocalVoiceRouter.match("右边", pkg))
        assertEquals(LocalVoiceAction.DualInstancePick("right"), PhoneLocalVoiceRouter.match("打开右边那个", pkg))
        assertEquals(LocalVoiceAction.DualInstancePick("right"), PhoneLocalVoiceRouter.match("点右边", pkg))
        assertEquals(LocalVoiceAction.DualInstancePick("right"), PhoneLocalVoiceRouter.match("第二个", pkg))
        assertEquals(LocalVoiceAction.DualInstancePick("right"), PhoneLocalVoiceRouter.match("分身", pkg))

        assertNull(PhoneLocalVoiceRouter.match("左边", "com.tencent.mm"))
        assertNull(PhoneLocalVoiceRouter.match("分身", null))
    }

    @Test fun knownAppsLaunchWithPackage() {
        assertEquals(
            LocalVoiceAction.LaunchApp("微信", "com.tencent.mm"),
            PhoneLocalVoiceRouter.match("打开微信。"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("支付宝", "com.eg.android.AlipayGphone"),
            PhoneLocalVoiceRouter.match("帮我打开一下支付宝"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("B站", "tv.danmaku.bili"),
            PhoneLocalVoiceRouter.match("请启动我的B站！"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("QQ", "com.tencent.mobileqq"),
            PhoneLocalVoiceRouter.match("打开QQ"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("高德", "com.autonavi.minimap"),
            PhoneLocalVoiceRouter.match("给我打开高德"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("JD", "com.jingdong.app.mall"),
            PhoneLocalVoiceRouter.match("打开JD"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("pdd", "com.xunmeng.pinduoduo"),
            PhoneLocalVoiceRouter.match("打开pdd。"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("浏览器", null),
            PhoneLocalVoiceRouter.match("打开浏览器"),
        )
    }

    @Test fun unknownShortAppUsesNameLookup() {
        assertEquals(
            LocalVoiceAction.LaunchApp("日历", null),
            PhoneLocalVoiceRouter.match("打开日历"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("知乎", null),
            PhoneLocalVoiceRouter.match("启动知乎"),
        )
    }

    @Test fun compoundCommandsPassThroughToAi() {
        assertNull(PhoneLocalVoiceRouter.match("打开微信给张三发消息"))
        assertNull(PhoneLocalVoiceRouter.match("打开美团点外卖"))
        assertNull(PhoneLocalVoiceRouter.match("打开淘宝搜一下耳机"))
        assertNull(PhoneLocalVoiceRouter.match("打开支付宝然后看看余额"))
        assertNull(PhoneLocalVoiceRouter.match("打开一个超级长名字的应用程序"))
        assertNull(PhoneLocalVoiceRouter.match("打开小红书，看推荐"))
        assertNull(PhoneLocalVoiceRouter.match("打开短信进第一条"))
        assertNull(PhoneLocalVoiceRouter.match("打开同花顺把第一只打开"))
        assertNull(PhoneLocalVoiceRouter.match("打开微信并关掉"))
        assertNull(PhoneLocalVoiceRouter.match("   。！？  "))
    }

    @Test fun compoundPreLaunchExtractsLeadingAppSafely() {
        assertEquals(
            LocalVoiceAction.LaunchApp("京东", "com.jingdong.app.mall"),
            PhoneLocalVoiceRouter.extractCompoundPreLaunch("打开京东，搜索阿卡波糖。"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("jd", "com.jingdong.app.mall"),
            PhoneLocalVoiceRouter.extractCompoundPreLaunch("打开 jd 搜索阿卡波糖"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("JD", "com.jingdong.app.mall"),
            PhoneLocalVoiceRouter.extractCompoundPreLaunch("帮我打开JD搜阿卡波糖"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("微信", "com.tencent.mm"),
            PhoneLocalVoiceRouter.extractCompoundPreLaunch("打开微信给张三发消息"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("企业微信", "com.tencent.wework"),
            PhoneLocalVoiceRouter.extractCompoundPreLaunch("打开企业微信看打卡"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("知乎", null),
            PhoneLocalVoiceRouter.extractCompoundPreLaunch("打开知乎，搜索阿卡波糖"),
        )

        // Already in target foreground app -> skip redundant pre-launch
        assertNull(PhoneLocalVoiceRouter.extractCompoundPreLaunch("打开京东，搜索阿卡波糖", "com.jingdong.app.mall"))
        // Pure single launch is handled by match(), not extractCompoundPreLaunch
        assertNull(PhoneLocalVoiceRouter.extractCompoundPreLaunch("打开京东"))
        // Negative/close tail or system toggle or ASCII non-boundary -> null
        assertNull(PhoneLocalVoiceRouter.extractCompoundPreLaunch("打开微信并关掉"))
        assertNull(PhoneLocalVoiceRouter.extractCompoundPreLaunch("打开蓝牙，连接耳机"))
        assertNull(PhoneLocalVoiceRouter.extractCompoundPreLaunch("打开JDX搜东西"))

        // Extended colloquial prefixes for known apps
        assertEquals(
            LocalVoiceAction.LaunchApp("京东", "com.jingdong.app.mall"),
            PhoneLocalVoiceRouter.extractCompoundPreLaunch("去京东找 OPPO Mini Pad"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("淘宝", "com.taobao.taobao"),
            PhoneLocalVoiceRouter.extractCompoundPreLaunch("上淘宝搜耳机"),
        )
        assertEquals(
            LocalVoiceAction.LaunchApp("美团", "com.sankuai.meituan"),
            PhoneLocalVoiceRouter.extractCompoundPreLaunch("用美团点外卖"),
        )
        // Already in JD -> do not pre-launch redundantly
        assertNull(PhoneLocalVoiceRouter.extractCompoundPreLaunch("在京东再买一遍阿卡波糖", "com.jingdong.app.mall"))
        // Unknown phrase with non-open prefix must not trigger unknown pre-launch
        assertNull(PhoneLocalVoiceRouter.extractCompoundPreLaunch("在家里，喝杯水"))
        assertNull(PhoneLocalVoiceRouter.extractCompoundPreLaunch("去超市，买牛奶"))
    }
}
