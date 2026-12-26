package com.bslab.dshmuscle.data

/**
 * Host display control actions executed through `/dsh-host` RPC so they work
 * identically across remote-relay (5G/P2P/LAN), SSH, and local links.
 */
enum class HostDisplayAction(
    val subcommand: String,
    val label: String,
    val shortLabel: String,
) {
    Sleep("sleep", "电脑息屏", "息屏"),
    Wake("wake", "电脑亮屏", "亮屏"),
    Lock("lock", "安全锁屏", "锁屏"),
    ;

    val slashLine: String get() = "/dsh-host $subcommand"
}

private val trimPunctuationRe = Regex(
    """^[\s,，.。!！?？;；:：、~～"'“”‘’()（）\[\]【】]+|[\s,，.。!！?？;；:：、~～"'“”‘’()（）\[\]【】]+$""",
)
private val whitespaceRe = Regex("""\s+""")

private val sleepPhrases = setOf(
    "息屏",
    "熄屏",
    "关屏",
    "黑屏",
    "电脑息屏",
    "电脑熄屏",
    "电脑关屏",
    "屏幕息屏",
    "帮我息屏",
    "帮我熄屏",
    "帮我关屏",
    "把电脑息屏",
    "把电脑熄屏",
    "把屏幕关了",
    "把屏幕息了",
    "关掉电脑屏幕",
    "关闭电脑屏幕",
    "关闭屏幕",
    "立刻息屏",
    "立即息屏",
    "马上息屏",
    "sleep screen",
    "screen off",
    "sleep display",
)

private val wakePhrases = setOf(
    "亮屏",
    "开屏",
    "唤醒屏幕",
    "唤醒电脑",
    "唤醒电脑屏幕",
    "电脑亮屏",
    "屏幕亮屏",
    "帮我亮屏",
    "帮我开屏",
    "把电脑亮屏",
    "把屏幕打开",
    "把屏幕点亮",
    "点亮屏幕",
    "打开电脑屏幕",
    "立刻亮屏",
    "立即亮屏",
    "马上亮屏",
    "wake screen",
    "screen on",
    "wake display",
)

private val lockPhrases = setOf(
    "锁屏",
    "电脑锁屏",
    "帮我锁屏",
    "把电脑锁屏",
    "安全锁屏",
    "立刻锁屏",
    "立即锁屏",
    "马上锁屏",
    "lock screen",
    "lock mac",
)

/**
 * Matches short, unambiguous voice/text commands for host display control.
 * Longer conversational sentences discussing screen sleep return `null`.
 */
fun matchVoiceDisplayCommand(rawText: String): HostDisplayAction? {
    val cleaned = rawText.trim().replace(trimPunctuationRe, "").lowercase()
    if (cleaned.isEmpty() || cleaned.length > 20) return null
    val compact = cleaned.replace(whitespaceRe, "")
    return when {
        cleaned in sleepPhrases || compact in sleepPhrases -> HostDisplayAction.Sleep
        cleaned in wakePhrases || compact in wakePhrases -> HostDisplayAction.Wake
        cleaned in lockPhrases || compact in lockPhrases -> HostDisplayAction.Lock
        else -> null
    }
}
