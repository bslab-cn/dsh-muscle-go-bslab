package com.bslab.dshmuscle.phone

enum class GuardRisk { ALLOW, HIGH_RISK_CONFIRM_REQUIRED }

data class GuardDecision(val risk: GuardRisk, val reason: String = "") {
    val needsConfirm: Boolean get() = risk == GuardRisk.HIGH_RISK_CONFIRM_REQUIRED
}

/** 一次动作执行前的上下文：当前前台包名、目标控件文字、当前屏幕可见文字。 */
data class GuardInput(
    val action: String,
    val packageName: String?,
    val targetText: String? = null,
    val screenTexts: List<String> = emptyList(),
    val inputText: String? = null,
)

/** 高危动作护栏（纯 Kotlin）。支付/转账/删除/卸载/系统权限强制确认，办公与微信普通「发送」放行。 */
object PhoneControlGuard {
    const val CONFIRM_TIMEOUT_MS = 30_000L
    const val DENY_ERROR = "需要手机端确认，用户未批准或已超时"

    private val interactiveActions = setOf("click", "long_click", "input_text")

    /** 放行「发送」的微信与办公应用。 */
    val officePackages: Set<String> = setOf(
        "com.tencent.mm",
        "com.tencent.wework",
        "com.alibaba.android.rimet",
        "com.ss.android.lark",
        "com.ss.android.lark.kami",
        "com.tencent.mobileqq",
        "cn.wps.moffice_eng",
        "cn.wps.moffice",
    )

    private val paymentPackages = setOf("com.eg.android.AlipayGphone")
    private val paymentPackageKeywords = listOf("bank", "unionpay", "alipay")
    private val systemPermissionPackages = listOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
    )

    /** 真实扣款/收银台强触发词：无论位于何处，命中即强制人工确认。 */
    private val explicitPayActionKeywords = listOf(
        "确认支付", "立即支付", "立即付款", "确认付款", "免密支付", "极速支付", "先用后付确认", "确认转账",
    )

    /** 结算/下单页上仅用于选择支付方式而非直接扣款的标签，收银台外放行。 */
    private val safePaymentOptionLabels = setOf(
        "在线支付", "货到付款", "先用后付", "支付方式",
    )

    /** 目标操作按钮命中即拦截（短控件名）。 */
    private val targetRiskKeywords = listOf(
        "确认支付", "立即支付", "立即付款", "确认付款", "免密支付", "极速支付", "先用后付确认", "确认转账",
        "支付", "付款", "转账", "收银台",
        "红包", "提现", "删除", "清空", "卸载", "格式化", "恢复出厂", "允许所有权限",
    )

    /** 聚合列表条目（如短信/微信聊天/行情行）点开仅查看详情，只拦截明确强执行动词，避免误杀「微信支付通知」「提现提醒」等。 */
    private val strongTargetRiskKeywords = listOf(
        "确认支付", "立即支付", "立即付款", "确认付款", "免密支付", "极速支付", "先用后付确认",
        "确认转账", "确认收款", "确认下单", "市价委托",
        "删除聊天", "确认删除", "卸载", "格式化", "恢复出厂", "允许所有权限",
    )

    /** 当前屏幕出现这些强收银台/破坏性信号时，任何点击都需要确认（不包含短信/账单里常见的泛词「提现」）。 */
    private val screenRiskKeywords = listOf(
        "收银台", "确认支付", "立即支付", "确认转账", "请输入支付密码", "指纹支付", "免密支付", "恢复出厂", "允许所有权限",
    )

    /** 微信：目标按钮本身带资金/删除关键词即拦截。 */
    private val wechatTargetRiskKeywords = listOf(
        "确认转账", "确认支付", "立即支付", "立即付款", "确认付款", "免密支付", "极速支付", "先用后付确认",
        "确认收款", "转账", "支付", "付款", "发红包", "红包",
        "删除聊天", "删除", "收银台", "提现",
    )

    /** 微信：出现这些收银台/转账/红包专用界面强信号时，任何点击都拦截（聊天记录里的普通词不算）。 */
    private val wechatScreenStrongSignals = listOf(
        "使用零钱支付", "立即支付", "确认支付", "请输入支付密码", "指纹支付", "免密支付",
        "塞钱进红包", "微信支付收银台", "转账给", "确认收款", "确认转账", "收银台",
    )

    private val sendLabels = setOf("发送", "send", "Send", "SEND")

    private fun isSmsPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower.contains(".mms") || lower.contains("messaging") || lower.contains(".sms") || lower == "com.vivo.message"
    }

    private fun isAggregatedListEntry(target: String): Boolean =
        target.contains(" | ") || target.length > 14

    private fun isWechatMainTabsScreen(screenTexts: List<String>): Boolean {
        var tabHits = 0
        var hasContacts = false
        var hasDiscover = false
        var hasMe = false
        for (t in screenTexts) {
            val s = t.trim()
            if (!hasContacts && s == "通讯录") { hasContacts = true; tabHits++ }
            else if (!hasDiscover && s == "发现") { hasDiscover = true; tabHits++ }
            else if (!hasMe && s == "我") { hasMe = true; tabHits++ }
            if (tabHits >= 2) return true
        }
        return false
    }

    fun evaluate(input: GuardInput): GuardDecision {
        val action = input.action
        if (action !in interactiveActions) return allow()
        val pkg = input.packageName.orEmpty()
        val target = input.targetText.orEmpty().trim()
        val listEntry = isAggregatedListEntry(target)

        if (isPaymentPackage(pkg)) return block("支付/银行类应用：$pkg")
        if (systemPermissionPackages.any { pkg.equals(it, ignoreCase = true) }) {
            return block("系统权限/安装界面")
        }

        if (pkg in officePackages) {
            if (pkg == "com.tencent.mm") {
                val onMainTabs = isWechatMainTabsScreen(input.screenTexts)
                val keywords = if (listEntry || onMainTabs) strongTargetRiskKeywords else wechatTargetRiskKeywords
                val targetHit = keywords.firstOrNull { target.contains(it) }
                if (targetHit != null) return block("微信资金/删除操作：$targetHit")
                if (!onMainTabs) {
                    val screenHit = wechatScreenStrongSignals.firstOrNull { k -> input.screenTexts.any { it.contains(k) } }
                    if (screenHit != null) return block("微信收银台/转账/红包界面：$screenHit")
                }
            }
            if (target in sendLabels) {
                // 非微信办公应用的普通发送：目标之外仍要避开资金/删除关键词
                if (pkg != "com.tencent.mm" && containsRisk(target)) return block("高危按钮：$target")
                return allow()
            }
        }

        val explicitHit = explicitPayActionKeywords.firstOrNull { target.contains(it) }
        if (explicitHit != null) return block("高危按钮：$explicitHit")

        val isSafePayOptionRow = target in safePaymentOptionLabels
        val keywords = if (listEntry || (pkg == "com.tencent.mm" && isWechatMainTabsScreen(input.screenTexts))) {
            strongTargetRiskKeywords
        } else {
            targetRiskKeywords
        }
        if (!isSafePayOptionRow) {
            val targetHit = keywords.firstOrNull { target.contains(it) }
            if (targetHit != null) return block("高危按钮：$targetHit")
        }

        if (!isSmsPackage(pkg) && !(pkg == "com.tencent.mm" && isWechatMainTabsScreen(input.screenTexts))) {
            val screenHit = screenRiskKeywords.firstOrNull { k -> input.screenTexts.any { it.contains(k) } }
            if (screenHit != null) return block("当前界面涉及：$screenHit")
        }

        return allow()
    }

    /** The step in the words of the person who has to allow it. */
    fun describeStep(action: String, target: String): String {
        val on = target.trim().takeIf { it.isNotEmpty() }?.let { "「$it」" }
        return when (action) {
            "tap", "click", "double_tap" -> "点击" + (on ?: "屏幕上的一处")
            "long_press", "long_click" -> "长按" + (on ?: "屏幕上的一处")
            "input", "type", "set_text", "input_text" -> if (on != null) "输入$on" else "输入文字"
            "swipe", "scroll", "drag" -> "滑动屏幕"
            "open_app", "launch", "launch_app" -> "打开应用" + on.orEmpty()
            "close_app" -> "关闭应用" + on.orEmpty()
            "back", "home", "recents", "navigate_home" -> "离开当前界面"
            else -> if (on != null) "操作$on" else "操作手机"
        }
    }

    fun isPaymentPackage(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        if (pkg in paymentPackages) return true
        val lower = pkg.lowercase()
        return paymentPackageKeywords.any { lower.contains(it) }
    }

    private fun containsRisk(text: String) = targetRiskKeywords.any { text.contains(it) }
    private fun allow() = GuardDecision(GuardRisk.ALLOW)
    private fun block(reason: String) = GuardDecision(GuardRisk.HIGH_RISK_CONFIRM_REQUIRED, reason)
}
