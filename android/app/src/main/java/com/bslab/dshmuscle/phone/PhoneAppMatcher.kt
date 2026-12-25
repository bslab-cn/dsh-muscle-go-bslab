package com.bslab.dshmuscle.phone

/** 手机桌面已安装应用条目（纯数据，便于单测）。 */
data class InstalledApp(val label: String, val packageName: String)

/**
 * 智能应用名称匹配器：
 * 1. 精确匹配应用名或包名；
 * 2. 口语简称/系统别名映射（如 短信→信息、B站→哔哩哔哩、建行→中国建设银行）；
 * 3. 唯一子串包含匹配（如 网易云→网易云音乐、美团外卖→美团）；
 * 4. 语音识别单字错别字容错（编辑距离 <= 1 且长度 >= 2，如 通花顺→同花顺、小宏书→小红书）。
 * 若仍无法唯一确定（例如「炒股软件」「看视频的」这类泛称），返回 null，交由 AI 根据真实已装应用列表语义选择。
 */
object PhoneAppMatcher {
    private val ALIASES: Map<String, List<String>> = mapOf(
        "微信" to listOf("com.tencent.mm", "微信"),
        "企业微信" to listOf("com.tencent.wework", "企业微信"),
        "企微" to listOf("com.tencent.wework", "企业微信"),
        "钉钉" to listOf("com.alibaba.android.rimet", "钉钉"),
        "飞书" to listOf("com.ss.android.lark", "飞书"),
        "qq" to listOf("com.tencent.mobileqq", "QQ"),
        "支付宝" to listOf("com.eg.android.AlipayGphone", "支付宝"),
        "同花顺" to listOf("com.hexin.plat.android", "同花顺"),
        "东方财富" to listOf("com.eastmoney.android.berlin", "东方财富"),
        "雪球" to listOf("com.xueqiu.android", "雪球"),
        "短信" to listOf("com.android.mms", "com.vivo.message", "com.google.android.apps.messaging", "信息", "短信", "消息"),
        "信息" to listOf("com.android.mms", "com.vivo.message", "com.google.android.apps.messaging", "信息", "短信"),
        "电话" to listOf("电话", "拨号"),
        "拨号" to listOf("电话", "拨号"),
        "通讯录" to listOf("联系人", "通讯录"),
        "联系人" to listOf("联系人", "通讯录"),
        "相册" to listOf("相册", "图库"),
        "图库" to listOf("相册", "图库"),
        "浏览器" to listOf("com.vivo.browser", "com.android.browser", "浏览器", "Chrome"),
        "设置" to listOf("com.android.settings", "设置"),
        "相机" to listOf("com.android.camera", "相机"),
        "淘宝" to listOf("com.taobao.taobao", "淘宝"),
        "tb" to listOf("com.taobao.taobao", "淘宝"),
        "京东" to listOf("com.jingdong.app.mall", "京东"),
        "jd" to listOf("com.jingdong.app.mall", "京东"),
        "拼多多" to listOf("com.xunmeng.pinduoduo", "拼多多"),
        "pdd" to listOf("com.xunmeng.pinduoduo", "拼多多"),
        "美团" to listOf("com.sankuai.meituan", "美团"),
        "美团外卖" to listOf("com.sankuai.meituan.takeoutnew", "美团外卖", "com.sankuai.meituan", "美团"),
        "饿了么" to listOf("me.ele", "饿了么"),
        "抖音" to listOf("com.ss.android.ugc.aweme", "抖音"),
        "小红书" to listOf("com.xingin.xhs", "小红书"),
        "xhs" to listOf("com.xingin.xhs", "小红书"),
        "微博" to listOf("com.sina.weibo", "微博"),
        "b站" to listOf("tv.danmaku.bili", "哔哩哔哩"),
        "哔哩哔哩" to listOf("tv.danmaku.bili", "哔哩哔哩"),
        "高德" to listOf("com.autonavi.minimap", "高德地图"),
        "高德地图" to listOf("com.autonavi.minimap", "高德地图"),
        "百度地图" to listOf("com.baidu.BaiduMap", "百度地图"),
        "网易云" to listOf("com.netease.cloudmusic", "网易云音乐"),
        "网易云音乐" to listOf("com.netease.cloudmusic", "网易云音乐"),
        "wps" to listOf("cn.wps.moffice_eng", "WPS Office", "WPS"),
        "建行" to listOf("中国建设银行", "建设银行"),
        "工行" to listOf("中国工商银行", "工商银行"),
        "农行" to listOf("中国农业银行", "农业银行"),
        "招行" to listOf("招商银行"),
        "中行" to listOf("中国银行"),
    )

    private fun normalize(s: String): String =
        s.trim().lowercase().replace(Regex("[\\s·\\-_]+"), "")

    fun match(query: String, installed: List<InstalledApp>): InstalledApp? {
        val raw = query.trim()
        if (raw.isEmpty() || installed.isEmpty()) return null
        val norm = normalize(raw)

        // 1. 精确匹配包名或应用名
        installed.firstOrNull { it.packageName.equals(raw, ignoreCase = true) }?.let { return it }
        installed.firstOrNull { normalize(it.label) == norm }?.let { return it }

        // 2. 口语/简称别名映射
        val aliasHits = ALIASES[norm].orEmpty()
        for (cand in aliasHits) {
            if (cand.contains('.')) {
                installed.firstOrNull { it.packageName.equals(cand, ignoreCase = true) }?.let { return it }
            } else {
                val cn = normalize(cand)
                installed.firstOrNull { normalize(it.label) == cn }?.let { return it }
                installed.firstOrNull { normalize(it.label).contains(cn) }?.let { return it }
            }
        }

        // 3. 唯一子串包含（如「高德」匹配「高德地图」、「东方财富」匹配「东方财富网」）
        if (norm.length >= 2) {
            val labelContainsQuery = installed.filter { normalize(it.label).contains(norm) }
            if (labelContainsQuery.size == 1) return labelContainsQuery.first()
            if (labelContainsQuery.size > 1) {
                labelContainsQuery.minByOrNull { it.label.length }?.takeIf {
                    // 若存在明显前缀主应用（如「美团」vs「美团骑手」），但尽量保守，仅当最短就是完全前缀且短很多时选取
                    normalize(it.label).startsWith(norm) && it.label.length <= raw.length + 2
                }?.let { return it }
            }
            val queryContainsLabel = installed.filter {
                val nl = normalize(it.label)
                nl.length >= 2 && norm.contains(nl)
            }
            if (queryContainsLabel.size == 1) return queryContainsLabel.first()
        }

        // 4. 语音识别单字错别字容错（编辑距离 <= 1，如 通花顺→同花顺、小宏书→小红书、支付包→支付宝）
        if (norm.length >= 2) {
            val maxDist = if (norm.length >= 5) 2 else 1
            val scored = installed.mapNotNull { app ->
                val nl = normalize(app.label)
                if (nl.length < 2) return@mapNotNull null
                val d = levenshtein(norm, nl)
                if (d in 1..maxDist && d * 2 < maxOf(norm.length, nl.length)) app to d else null
            }
            if (scored.isNotEmpty()) {
                val minD = scored.minOf { it.second }
                val best = scored.filter { it.second == minD }
                if (best.size == 1) return best.first().first
            }
        }

        return null
    }

    /** 将已装应用整理为给 AI 参考的紧凑清单，方便 AI 在模糊描述/泛称时直接选定 packageName。 */
    fun formatInstalledSummary(installed: List<InstalledApp>, limit: Int = 60): String =
        installed.asSequence()
            .distinctBy { it.packageName }
            .take(limit)
            .joinToString("，") { "${it.label}(${it.packageName})" }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }
}
