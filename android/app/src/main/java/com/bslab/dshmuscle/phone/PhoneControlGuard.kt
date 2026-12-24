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

    /** 目标控件文字命中即拦截。 */
    private val targetRiskKeywords = listOf(
        "确认支付", "立即支付", "立即付款", "确认转账", "支付", "付款", "转账", "收银台",
        "红包", "提现", "删除", "清空", "卸载", "格式化", "恢复出厂", "允许所有权限",
    )

    /** 当前屏幕出现这些强信号时，任何点击都需要确认。 */
    private val screenRiskKeywords = listOf("收银台", "确认支付", "立即支付", "确认转账", "提现", "恢复出厂", "允许所有权限")

    /** 微信：目标按钮本身带资金/删除关键词即拦截。 */
    private val wechatTargetRiskKeywords = listOf(
        "确认转账", "确认支付", "立即支付", "立即付款", "确认收款", "转账", "支付", "付款", "发红包", "红包",
        "删除聊天", "删除", "收银台", "提现",
    )

    /** 微信：出现这些收银台/转账/红包专用界面强信号时，任何点击都拦截（聊天记录里的普通词不算）。 */
    private val wechatScreenStrongSignals = listOf(
        "使用零钱支付", "立即支付", "确认支付", "请输入支付密码", "塞钱进红包", "微信支付收银台",
        "转账给", "确认收款", "确认转账", "收银台",
    )

    private val sendLabels = setOf("发送", "send", "Send", "SEND")

    fun evaluate(input: GuardInput): GuardDecision {
        val action = input.action
        if (action !in interactiveActions) return allow()
        val pkg = input.packageName.orEmpty()
        val target = input.targetText.orEmpty().trim()

        if (isPaymentPackage(pkg)) return block("支付/银行类应用：$pkg")
        if (systemPermissionPackages.any { pkg.equals(it, ignoreCase = true) }) {
            return block("系统权限/安装界面")
        }

        if (pkg in officePackages) {
            if (pkg == "com.tencent.mm") {
                val targetHit = wechatTargetRiskKeywords.firstOrNull { target.contains(it) }
                if (targetHit != null) return block("微信资金/删除操作：$targetHit")
                val screenHit = wechatScreenStrongSignals.firstOrNull { k -> input.screenTexts.any { it.contains(k) } }
                if (screenHit != null) return block("微信收银台/转账/红包界面：$screenHit")
            }
            if (target in sendLabels) {
                // 非微信办公应用的普通发送：目标之外仍要避开资金/删除关键词
                if (pkg != "com.tencent.mm" && containsRisk(target)) return block("高危按钮：$target")
                return allow()
            }
        }

        val targetHit = targetRiskKeywords.firstOrNull { target.contains(it) }
        if (targetHit != null) return block("高危按钮：$targetHit")

        val screenHit = screenRiskKeywords.firstOrNull { k -> input.screenTexts.any { it.contains(k) } }
        if (screenHit != null) return block("当前界面涉及：$screenHit")

        return allow()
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
