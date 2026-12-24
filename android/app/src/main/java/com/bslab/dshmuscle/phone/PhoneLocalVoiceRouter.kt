package com.bslab.dshmuscle.phone

/** 本地高频语音指令动作（端侧零大模型直达）。 */
sealed interface LocalVoiceAction {
    data class LaunchApp(val appName: String, val packageName: String?) : LocalVoiceAction
    data object Back : LocalVoiceAction
    data object Home : LocalVoiceAction
    data object Recents : LocalVoiceAction
    data object CloseApp : LocalVoiceAction
    data object EmergencyStop : LocalVoiceAction
    data class DualInstancePick(val side: String) : LocalVoiceAction
}

/** 高频口述指令本地快速路由：单意图秒执行，复合指令一律放行给电脑端 AI。 */
object PhoneLocalVoiceRouter {
    const val DUAL_INSTANCE_PACKAGE = "com.vivo.doubleinstance"

    private const val TRAILING_PUNCTUATION = "。！？.,!? \t\n\r"

    private val EMERGENCY_STOP_PHRASES = setOf(
        "急停",
        "停下",
        "别动",
        "停止操作",
        "停止控机",
    )

    private val BACK_PHRASES = setOf(
        "返回",
        "返回上一页",
        "上一页",
    )

    private val HOME_PHRASES = setOf(
        "回桌面",
        "回到桌面",
        "回到主屏幕",
        "主屏幕",
    )

    private val RECENTS_PHRASES = setOf(
        "最近任务",
        "多任务",
    )

    private val CLOSE_APP_PHRASES = setOf(
        "关闭当前应用",
        "关掉当前应用",
        "关闭这个应用",
        "关掉这个应用",
        "关闭应用",
        "关掉应用",
        "退出当前应用",
        "划掉",
        "划掉当前应用",
        "关上",
        "关掉它",
        "关闭它",
    )

    private val DUAL_LEFT_PHRASES = setOf(
        "左边",
        "打开左边",
        "打开左边那个",
        "点左边",
        "左边那个",
        "第一个",
    )

    private val DUAL_RIGHT_PHRASES = setOf(
        "右边",
        "打开右边",
        "打开右边那个",
        "点右边",
        "右边那个",
        "第二个",
        "分身",
    )

    private val LAUNCH_REGEX = Regex("^(?:帮我|请|给我)?(?:打开|启动)(?:我的|一下)?(.+)$")

    private val CLAUSE_MARKERS = listOf(
        "给", "帮", "查", "发", "搜", "点", "买", "看", "问", "说", "找",
        "把", "并", "后", "进", "选", "关", "退", "停", "等", "读", "播", "滑", "翻",
        "，", ",", "然后", "再",
    )

    private val APP_PACKAGE_MAP: Map<String, String?> = mapOf(
        "微信" to "com.tencent.mm",
        "支付宝" to "com.eg.android.AlipayGphone",
        "同花顺" to "com.hexin.plat.android",
        "短信" to null,
        "信息" to null,
        "淘宝" to "com.taobao.taobao",
        "抖音" to "com.ss.android.ugc.aweme",
        "美团" to "com.sankuai.meituan",
        "高德地图" to "com.autonavi.minimap",
        "高德" to "com.autonavi.minimap",
        "百度地图" to "com.baidu.BaiduMap",
        "设置" to "com.android.settings",
        "相机" to "com.android.camera",
        "小红书" to "com.xingin.xhs",
        "哔哩哔哩" to "tv.danmaku.bili",
        "b站" to "tv.danmaku.bili",
        "qq" to "com.tencent.mobileqq",
        "钉钉" to "com.alibaba.android.rimet",
        "飞书" to "com.ss.android.lark",
        "企业微信" to "com.tencent.wework",
        "企微" to "com.tencent.wework",
        "京东" to "com.jingdong.app.mall",
        "拼多多" to "com.xunmeng.pinduoduo",
        "网易云音乐" to "com.netease.cloudmusic",
        "酷狗" to "com.kugou.android",
        "浏览器" to null,
    )

    fun match(spokenText: String, foregroundPackage: String? = null): LocalVoiceAction? {
        val text = spokenText.trim().trimEnd { it in TRAILING_PUNCTUATION }.trim()
        if (text.isEmpty()) return null

        if (text in EMERGENCY_STOP_PHRASES) return LocalVoiceAction.EmergencyStop
        if (text in BACK_PHRASES) return LocalVoiceAction.Back
        if (text in HOME_PHRASES) return LocalVoiceAction.Home
        if (text in RECENTS_PHRASES) return LocalVoiceAction.Recents
        if (text in CLOSE_APP_PHRASES) return LocalVoiceAction.CloseApp

        if (foregroundPackage == DUAL_INSTANCE_PACKAGE) {
            if (text in DUAL_LEFT_PHRASES) return LocalVoiceAction.DualInstancePick("left")
            if (text in DUAL_RIGHT_PHRASES) return LocalVoiceAction.DualInstancePick("right")
        }

        val launchMatch = LAUNCH_REGEX.matchEntire(text) ?: return null
        val appName = launchMatch.groupValues[1].trim()
        if (appName.isEmpty() || appName.length > 8) return null
        if (CLAUSE_MARKERS.any { appName.contains(it) }) return null

        val lowerName = appName.lowercase()
        if (APP_PACKAGE_MAP.containsKey(lowerName)) {
            return LocalVoiceAction.LaunchApp(appName, APP_PACKAGE_MAP[lowerName])
        }
        return if (appName.length <= 6) {
            LocalVoiceAction.LaunchApp(appName, null)
        } else {
            null
        }
    }
}
