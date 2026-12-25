package com.bslab.dshmuscle.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneAppMatcherTest {
    private val apps = listOf(
        InstalledApp("信息", "com.android.mms"),
        InstalledApp("微信", "com.tencent.mm"),
        InstalledApp("同花顺", "com.hexin.plat.android"),
        InstalledApp("东方财富", "com.eastmoney.android.berlin"),
        InstalledApp("中国建设银行", "com.chinamworld.main"),
        InstalledApp("小红书", "com.xingin.xhs"),
        InstalledApp("网易云音乐", "com.netease.cloudmusic"),
        InstalledApp("支付宝", "com.eg.android.AlipayGphone"),
        InstalledApp("美团", "com.sankuai.meituan"),
        InstalledApp("美团外卖", "com.sankuai.meituan.takeoutnew"),
        InstalledApp("京东", "com.jingdong.app.mall"),
        InstalledApp("拼多多", "com.xunmeng.pinduoduo"),
    )

    @Test fun exactAndAliasMatch() {
        assertEquals("com.android.mms", PhoneAppMatcher.match("短信", apps)?.packageName)
        assertEquals("com.chinamworld.main", PhoneAppMatcher.match("建行", apps)?.packageName)
        assertEquals("com.netease.cloudmusic", PhoneAppMatcher.match("网易云", apps)?.packageName)
        assertEquals("com.hexin.plat.android", PhoneAppMatcher.match("com.hexin.plat.android", apps)?.packageName)
        assertEquals("com.jingdong.app.mall", PhoneAppMatcher.match("jd", apps)?.packageName)
        assertEquals("com.jingdong.app.mall", PhoneAppMatcher.match("JD", apps)?.packageName)
        assertEquals("com.xunmeng.pinduoduo", PhoneAppMatcher.match("pdd", apps)?.packageName)
    }

    @Test fun voiceAsrTypoToleranceMatchesUniquely() {
        assertEquals("com.hexin.plat.android", PhoneAppMatcher.match("通花顺", apps)?.packageName)
        assertEquals("com.xingin.xhs", PhoneAppMatcher.match("小宏书", apps)?.packageName)
        assertEquals("com.eg.android.AlipayGphone", PhoneAppMatcher.match("支付包", apps)?.packageName)
    }

    @Test fun genericDescriptionReturnsNullForAiSelection() {
        assertNull(PhoneAppMatcher.match("炒股软件", apps))
        assertNull(PhoneAppMatcher.match("银行软件", apps))
        assertNull(PhoneAppMatcher.match("看视频的", apps))
    }
}
