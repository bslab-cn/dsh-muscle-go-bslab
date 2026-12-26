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
    private val COMPOUND_PRELAUNCH_REGEX = Regex("^(?:帮我|请|给我)?(?:打开|启动|去|上|进|进入|用|在)(?:我的|一下)?(.+)$")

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
        "tb" to "com.taobao.taobao",
        "抖音" to "com.ss.android.ugc.aweme",
        "美团" to "com.sankuai.meituan",
        "美团外卖" to "com.sankuai.meituan.takeoutnew",
        "饿了么" to "me.ele",
        "高德地图" to "com.autonavi.minimap",
        "高德" to "com.autonavi.minimap",
        "百度地图" to "com.baidu.BaiduMap",
        "设置" to "com.android.settings",
        "相机" to "com.android.camera",
        "小红书" to "com.xingin.xhs",
        "xhs" to "com.xingin.xhs",
        "微博" to "com.sina.weibo",
        "哔哩哔哩" to "tv.danmaku.bili",
        "b站" to "tv.danmaku.bili",
        "qq" to "com.tencent.mobileqq",
        "钉钉" to "com.alibaba.android.rimet",
        "飞书" to "com.ss.android.lark",
        "企业微信" to "com.tencent.wework",
        "企微" to "com.tencent.wework",
        "京东" to "com.jingdong.app.mall",
        "jd" to "com.jingdong.app.mall",
        "拼多多" to "com.xunmeng.pinduoduo",
        "pdd" to "com.xunmeng.pinduoduo",
        "东方财富" to "com.eastmoney.android.berlin",
        "雪球" to "com.xueqiu.android",
        "wps" to "cn.wps.moffice_eng",
        "网易云音乐" to "com.netease.cloudmusic",
        "网易云" to "com.netease.cloudmusic",
        "酷狗" to "com.kugou.android",
        "浏览器" to null,
    )

    private val SORTED_KNOWN_APP_ENTRIES = APP_PACKAGE_MAP.entries.sortedByDescending { it.key.length }

    private val CLOSE_OR_NEGATIVE_TAIL_REGEX = Regex("^(?:并|然后|再)?(?:关掉|关闭|退出|划掉|卸载|删除)")
    private val EXPLICIT_COMPOUND_SPLIT_REGEX = Regex("^([^，,、；;\\s]{2,8})[，,、；;\\s]+(.+)$")
    private val SYSTEM_TOGGLE_NOUNS = setOf(
        "蓝牙", "wifi", "wlan", "无线网", "热点", "个人热点", "飞行模式",
        "静音", "勿扰", "勿扰模式", "定位", "gps", "手电筒", "闪光灯",
        "夜间模式", "深色模式", "自动旋转", "录屏", "权限", "通知", "开关",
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

    /**
     * 复合口述指令的端侧预拉起提取（如「打开京东，搜索阿卡波糖」「打开JD搜阿卡波糖」「打开微信给张三发消息」）：
     * - 仅当 match() 返回 null（即含后续复合动作）时生效；
     * - 松开悬浮球瞬间先在手机本地趁手势窗口秒拉起目标应用，既消除国产 ROM 后台切应用拦截，又省掉电脑端第 1 轮 LLM 往返；
     * - 完整复合指令与切换后的前台包名仍照常派发给电脑端 AI 接续执行搜索/点按。
     */
    fun extractCompoundPreLaunch(spokenText: String, foregroundPackage: String? = null): LocalVoiceAction.LaunchApp? {
        val text = spokenText.trim().trimEnd { it in TRAILING_PUNCTUATION }.trim()
        if (text.isEmpty() || match(text, foregroundPackage) != null) return null
        val compoundMatch = COMPOUND_PRELAUNCH_REGEX.matchEntire(text) ?: return null
        val compoundRest = compoundMatch.groupValues[1].trim()
        if (compoundRest.length >= 3) {
            for ((key, pkg) in SORTED_KNOWN_APP_ENTRIES) {
                if (!compoundRest.startsWith(key, ignoreCase = true) || compoundRest.length <= key.length) continue
                val lastKeyChar = key.last()
                val nextChar = compoundRest[key.length]
                if (lastKeyChar.code < 128 && lastKeyChar.isLetterOrDigit() && nextChar.code < 128 && nextChar.isLetterOrDigit()) {
                    continue
                }
                val tail = compoundRest.substring(key.length).trimStart { it in "，,、；; \t" }
                if (tail.isEmpty() || CLOSE_OR_NEGATIVE_TAIL_REGEX.containsMatchIn(tail)) return null
                if (!pkg.isNullOrBlank() && pkg == foregroundPackage) return null
                val displayApp = compoundRest.substring(0, key.length)
                return LocalVoiceAction.LaunchApp(displayApp, pkg)
            }
        }

        val launchMatch = LAUNCH_REGEX.matchEntire(text) ?: return null
        val rest = launchMatch.groupValues[1].trim()
        if (rest.length < 3) return null

        val split = EXPLICIT_COMPOUND_SPLIT_REGEX.matchEntire(rest) ?: return null
        val candidate = split.groupValues[1].trim()
        val tail = split.groupValues[2].trim()
        if (candidate.isEmpty() || tail.isEmpty()) return null
        if (candidate.lowercase() in SYSTEM_TOGGLE_NOUNS) return null
        if (CLAUSE_MARKERS.any { candidate.contains(it) }) return null
        if (CLOSE_OR_NEGATIVE_TAIL_REGEX.containsMatchIn(tail)) return null
        return LocalVoiceAction.LaunchApp(candidate, null)
    }
}
