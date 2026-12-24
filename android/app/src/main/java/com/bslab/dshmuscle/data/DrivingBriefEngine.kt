package com.bslab.dshmuscle.data

import org.json.JSONObject

/** 开车语音模式下的口语意图分类（纯 Kotlin，可完整单测）。 */
sealed interface DrivingVoiceIntent {
    data object ReplayBrief : DrivingVoiceIntent
    data object ReadFullText : DrivingVoiceIntent
    data object StopSpeaking : DrivingVoiceIntent
    data object ExitDrivingMode : DrivingVoiceIntent
    data object ApprovePending : DrivingVoiceIntent
    data object DenyPending : DrivingVoiceIntent
    data class RejectAndModify(val instruction: String) : DrivingVoiceIntent
    data class PickChoice(val payloadText: String, val spokenFeedback: String) : DrivingVoiceIntent
    data class SendFollowUp(val text: String) : DrivingVoiceIntent
}

/**
 * 开车 / 简略模式语音简报引擎：
 * 1. 构造与解析电脑端 `/phone-bridge brief_summarize` 极速口语总结请求（零新增外部 API）；
 * 2. 提供离线结构化摘要兜底（绝非傻切前几句，而是抽取「核心结论 + 异常/风险 + 末尾编号选项」）；
 * 3. 解析车内口语回复，直接映射到审批放行/拒绝改方案、编号选卡或直接续聊发送。
 */
object DrivingBriefEngine {
    const val COMMAND_PREFIX = "/phone-bridge "
    const val MAX_INLINE_BRIEF_TEXT_CHARS = 1_300
    const val VOICE_BRIEF_OPEN_TAG = "<!--VOICE_BRIEF-->"
    const val VOICE_BRIEF_CLOSE_TAG = "<!--/VOICE_BRIEF-->"
    private const val DRIVING_PROMPT_MARKER = "\n\n<!--DSH_VOICE_BRIEF_REQ-->"

    private val EMBEDDED_BRIEF_RE = Regex("""<!--\s*VOICE_BRIEF\s*-->([\s\S]*?)<!--\s*/VOICE_BRIEF\s*-->""")
    private val UNCLOSED_BRIEF_TAIL_RE = Regex("""<!--\s*VOICE_BRIEF\s*-->[\s\S]*$""")
    private val DRIVING_PROMPT_TAIL_RE = Regex("""\s*<!--DSH_VOICE_BRIEF_REQ-->[\s\S]*$""")
    private val CODE_BLOCK_RE = Regex("```[\\s\\S]*?```")
    private val INLINE_CODE_RE = Regex("`([^`]{1,40})`")
    private val LINK_RE = Regex("""!?\[([^\]]+)]\([^)]+\)""")
    private val URL_RE = Regex("""https?://\S+""")
    private val FILE_PATH_RE = Regex("""(?:/[\w.\-\u4e00-\u9fa5]+){2,}(?::\d+(?:-\d+)?)?""")
    private val SHA_RE = Regex("""\b[0-9a-fA-F]{16,64}\b""")
    private val TABLE_ROW_RE = Regex("""^\s*\|.*\|\s*$""")
    private val TABLE_SEP_RE = Regex("""^\s*\|?[\s:\-]+\|[\s:\-|]*$""")
    private val HEADING_PREFIX_RE = Regex("""^\s*#{1,6}\s+""")
    private val BULLET_PREFIX_RE = Regex("""^\s*(?:[-*+•]|\d+[.、\)）])\s+""")
    private val MD_NOISE_RE = Regex("[#*`>_~\\[\\]|]+")
    private val MULTI_SPACE_RE = Regex("\\s+")
    private val ALERT_KEYWORDS_RE = Regex("""(?:失败|报错|错误|异常|警告|风险|注意|阻塞|超时|未通过|无法|需要先|重启|需要确认)""")

    private const val TRAILING_PUNCT = "。！？，,.!?；; \t\n\r"

    private val REPLAY_PHRASES = setOf(
        "重播", "再念一遍", "再说一遍", "再读一遍", "没听清", "重复一遍", "重新播报",
    )
    private val READ_FULL_PHRASES = setOf(
        "听全文", "念全文", "读全文", "读原文", "念原文", "详细念", "详细说说原文",
    )
    private val STOP_SPEAK_PHRASES = setOf(
        "闭嘴", "别念了", "停止播报", "停止朗读", "静音", "安静", "先别念",
    )
    private val EXIT_DRIVING_PHRASES = setOf(
        "退出开车模式", "关闭开车模式", "退出驾驶模式", "回到聊天", "退出语音模式",
    )

    private val APPROVE_EXACT = setOf(
        "同意", "允许", "可以", "放行", "批准", "通过", "准了", "好", "好的", "行",
        "同意执行", "允许执行", "允许本次", "同意本次", "可以执行", "确认允许", "没问题", "同意吧", "可以吧",
    )
    private val DENY_EXACT = setOf(
        "拒绝", "不同意", "不允许", "不行", "不可以", "取消", "别执行", "不要执行",
        "不许", "不让", "停下", "停止", "别动", "算了", "拒绝执行", "取消操作",
    )

    private val RECOMMEND_CHOICE_RE = Regex("""^(?:选|就选|按|就按|用)?(?:推荐|推荐项|推荐的|推荐方案|默认推荐)(?:的|的做|的来|吧|就行|即可)?$""")
    private val SINGLE_CHOICE_RE = Regex("""^(?:帮我|我|就|请)?(?:选|选择|点|要|按|用|走)?(?:第)?([1-9一二三四五六七八九])(?:号|项|个|方案)?(?:吧|就行|即可|好了)?$""")

    /**
     * 在开车模式或简洁版自动语音简报开启时，为发往当前会话主模型的消息追加极短隐藏指令：
     * 让主模型在同一轮回复末尾附带一段 50–120 字纯口语中文车内简报（复用已有包月主模型，0 次额外 API 调用、0 分钱额外扣费）。
     */
    fun decoratePromptForDrivingMode(userText: String): String {
        val clean = userText.trim()
        if (clean.isEmpty() || clean.startsWith("/") || clean.contains("<!--DSH_VOICE_BRIEF_REQ-->")) return userText
        return clean + DRIVING_PROMPT_MARKER +
            "\n（附：我正处于语音简报模式，请你正常完整回复，并在正文最末尾额外附一段 " +
            "$VOICE_BRIEF_OPEN_TAG" +
            "50到120字纯口语中文播报稿：第一句说核心结论，有异常或风险口语点明，若有编号选项简要说明区别并点出推荐项；禁出现文件路径、代码、哈希或Markdown符号" +
            "$VOICE_BRIEF_CLOSE_TAG）"
    }

    /** 清理用户气泡中隐藏的车载简报附加尾注，保持聊天记录清爽。 */
    fun stripDrivingPromptHint(raw: String): String =
        raw.replace(DRIVING_PROMPT_TAIL_RE, "").trimEnd()

    /** 提取主模型同轮回复中附带的隐藏口语简报；不存在或为空时返回 null。 */
    fun extractEmbeddedVoiceBrief(rawMarkdown: String): String? {
        val m = EMBEDDED_BRIEF_RE.find(rawMarkdown) ?: return null
        val inner = sanitizeSpokenLine(m.groupValues[1].replace("\n", " "))
        return inner.takeIf { it.length >= 4 }?.take(220)
    }

    /** 从助手展示正文与流式草稿中剔除隐藏语音简报标记（含流式输出中未闭合的尾巴），绝不污染屏幕显示。 */
    fun stripVoiceBriefMarkup(rawMarkdown: String): String {
        if (!rawMarkdown.contains("VOICE_BRIEF")) return rawMarkdown
        return rawMarkdown
            .replace(EMBEDDED_BRIEF_RE, "")
            .replace(UNCLOSED_BRIEF_TAIL_RE, "")
            .trimEnd()
    }

    /** 构造短文本直传或附件引用的 brief_summarize 指令。 */
    fun buildBriefSummarizeCommand(inlineText: String?, kind: String = "reply"): String {
        val obj = JSONObject()
            .put("action", "brief_summarize")
            .put("kind", kind)
        if (!inlineText.isNullOrBlank()) {
            obj.put("text", inlineText)
        }
        return COMMAND_PREFIX + obj.toString()
    }

    fun parseBriefSummarizeResponse(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { JSONObject(raw.substring(start, end + 1)) }.getOrNull() ?: return null
        if (!obj.optBoolean("ok", false)) return null
        return obj.optString("brief").trim().takeIf { it.isNotEmpty() }
    }

    /**
     * 离线结构化车内简报提炼（电脑端大模型不可用或超时时的兜底）：
     * 抽取「核心结论 + 关键风险/提醒 + 末尾编号选项」，而非机械截断前 100 字。
     */
    fun buildLocalBrief(rawMarkdown: String, maxChars: Int = 150): String {
        val trimmed = stripVoiceBriefMarkup(rawMarkdown).trim()
        if (trimmed.isEmpty()) return ""
        val choiceDoc = NumberedChoicesParser.parse(trimmed)
        val bodySource = if (choiceDoc.hasChoices) choiceDoc.bodyMarkdown else trimmed

        val cleanedLines = bodySource
            .replace(CODE_BLOCK_RE, " ")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !TABLE_SEP_RE.matches(it) && !TABLE_ROW_RE.matches(it) && it != "---" && it != "***" }
            .map { line ->
                val isHeading = HEADING_PREFIX_RE.containsMatchIn(line)
                val clean = sanitizeSpokenLine(line)
                isHeading to clean
            }
            .filter { (_, text) -> text.length >= 2 }
            .toList()

        // 1. 优先拿第一条非纯标题的实质结论句
        val lead = cleanedLines.firstOrNull { (isHeading, text) -> !isHeading && text.length >= 6 }?.second
            ?: cleanedLines.firstOrNull()?.second
            ?: ""

        // 2. 再扫一条告警 / 关键提醒（不与首句重复）
        val alert = cleanedLines
            .asSequence()
            .filter { (isHeading, text) -> !isHeading && text != lead && ALERT_KEYWORDS_RE.containsMatchIn(text) }
            .map { it.second }
            .firstOrNull()

        // 3. 如有结尾操作提示/下一句要点（当无选项且首句很短时补充）
        val secondPoint = if (!choiceDoc.hasChoices && lead.length < 48 && alert == null) {
            cleanedLines.firstOrNull { (isHeading, text) -> !isHeading && text != lead && text.length >= 8 }?.second
        } else {
            null
        }

        // 4. 如有编号选项组，提炼成口语播报
        val choiceSummary = if (choiceDoc.hasChoices) formatChoicesForSpeech(choiceDoc) else ""

        val parts = ArrayList<String>(4)
        if (lead.isNotBlank()) parts.add(lead.take(68).trimEnd('，', '、', ',', '：', ':'))
        if (!alert.isNullOrBlank()) parts.add("注意：" + alert.take(44).trimEnd('，', '、', ','))
        if (!secondPoint.isNullOrBlank()) parts.add(secondPoint.take(44).trimEnd('，', '、', ','))
        if (choiceSummary.isNotBlank()) parts.add(choiceSummary)

        val joined = parts.joinToString("。")
            .replace(Regex("。{2,}"), "。")
            .replace(Regex("([！？!?])。"), "$1")
            .trim()
        return if (joined.length <= maxChars) joined else joined.take(maxChars - 1).trimEnd('，', '、', ' ') + "。"
    }

    fun buildApprovalBrief(tool: String, reason: String): String {
        val cleanReason = sanitizeSpokenLine(reason).take(60)
        val cleanTool = tool.trim().take(24)
        val body = when {
            cleanReason.isNotBlank() -> "电脑请求审批：$cleanReason"
            cleanTool.isNotBlank() -> "电脑请求执行 $cleanTool 操作"
            else -> "电脑有一项操作需要你审批"
        }
        return "$body。你可以直接说同意、拒绝，或者说出怎么修改。"
    }

    fun buildQuestionBrief(req: HostRequest.Ask): String {
        val q = req.questions.firstOrNull() ?: return "电脑有一个问题需要你回答，请直接开口回复。"
        val qText = sanitizeSpokenLine(q.question).take(60)
        val opts = q.options.take(3).mapIndexed { idx, opt ->
            "选${idx + 1}是${sanitizeSpokenLine(opt.label).take(16)}"
        }.joinToString("，")
        return if (opts.isNotBlank()) {
            "电脑问你：$qText。$opts。直接说选几或回答就行。"
        } else {
            "电脑问你：$qText。直接开口回答就行。"
        }
    }

    /** 解析用户在开车模式下说的话，决定直接执行审批、选方案还是发送对话。 */
    fun parseDrivingVoiceIntent(
        spokenText: String,
        hasPendingApproval: Boolean,
        choiceDoc: NumberedChoiceDocument?,
    ): DrivingVoiceIntent {
        val raw = spokenText.trim()
        val norm = raw.trimEnd { it in TRAILING_PUNCT }.trim()
        if (norm.isEmpty()) return DrivingVoiceIntent.SendFollowUp(raw)

        // 1. 播控口令优先
        if (norm in REPLAY_PHRASES) return DrivingVoiceIntent.ReplayBrief
        if (norm in READ_FULL_PHRASES) return DrivingVoiceIntent.ReadFullText
        if (norm in STOP_SPEAK_PHRASES) return DrivingVoiceIntent.StopSpeaking
        if (norm in EXIT_DRIVING_PHRASES) return DrivingVoiceIntent.ExitDrivingMode

        // 2. 待审批场景：短语明确赞同/拒绝直接走审批，其余长指令走「拒绝并按新要求修改」
        if (hasPendingApproval) {
            if (norm in DENY_EXACT) return DrivingVoiceIntent.DenyPending
            if (norm in APPROVE_EXACT) return DrivingVoiceIntent.ApprovePending
            if (norm.startsWith("不同意") || norm.startsWith("拒绝") || norm.startsWith("不要")) {
                return if (norm.length <= 5) DrivingVoiceIntent.DenyPending else DrivingVoiceIntent.RejectAndModify(raw)
            }
            return DrivingVoiceIntent.RejectAndModify(raw)
        }

        // 3. 编号选项场景：支持「选 1」「按推荐的做」「第一个」等零触屏快速提交
        if (choiceDoc != null && choiceDoc.hasChoices) {
            if (RECOMMEND_CHOICE_RE.matches(norm)) {
                val selections = LinkedHashMap<String, List<String>>()
                for (g in choiceDoc.groups) {
                    val rec = g.options.firstOrNull { it.recommended } ?: g.options.firstOrNull() ?: continue
                    selections[g.id] = listOf(rec.marker)
                }
                if (selections.isNotEmpty()) {
                    val payload = formatChoicePayload(choiceDoc.groups, selections)
                    return DrivingVoiceIntent.PickChoice(payload, "已按推荐方案提交")
                }
            }
            if (choiceDoc.groups.size == 1) {
                val m = SINGLE_CHOICE_RE.matchEntire(norm)
                if (m != null) {
                    val digit = chineseDigitToArabic(m.groupValues[1])
                    val group = choiceDoc.groups[0]
                    val opt = group.options.firstOrNull { it.marker.equals(digit, ignoreCase = true) }
                        ?: digit.toIntOrNull()?.let { idx -> group.options.getOrNull(idx - 1) }
                    if (opt != null) {
                        val payload = formatChoicePayload(listOf(group), mapOf(group.id to listOf(opt.marker)))
                        return DrivingVoiceIntent.PickChoice(payload, "已选第${opt.marker}项")
                    }
                }
            }
        }

        // 4. 常规续聊（如「继续」「把第二点改成……」）：直接发给当前会话
        return DrivingVoiceIntent.SendFollowUp(raw)
    }

    private fun formatChoicesForSpeech(doc: NumberedChoiceDocument): String {
        val groups = doc.groups
        if (groups.isEmpty()) return ""
        return if (groups.size == 1) {
            val g = groups[0]
            val opts = g.options.take(3).joinToString("，") { opt ->
                val lbl = sanitizeSpokenLine(stripLeadingRecommendedTag(opt.label)).take(18)
                val rec = if (opt.recommended) "（推荐）" else ""
                "选${opt.marker}是$lbl$rec"
            }
            "需要你拍板：$opts，直接说选几或按推荐的做"
        } else {
            val parts = groups.take(2).mapIndexed { idx, g ->
                val title = sanitizeSpokenLine(g.title).take(12).ifBlank { "第${idx + 1}组" }
                val rec = g.options.firstOrNull { it.recommended }?.marker
                val recHint = if (rec != null) "推荐选$rec" else "共${g.options.size}项"
                "$title$recHint"
            }
            "有${groups.size}组选项待拍板：${parts.joinToString("；")}，可以直接说按推荐的做"
        }
    }

    private fun chineseDigitToArabic(token: String): String = when (token) {
        "一" -> "1"
        "二" -> "2"
        "三" -> "3"
        "四" -> "4"
        "五" -> "5"
        "六" -> "6"
        "七" -> "7"
        "八" -> "8"
        "九" -> "9"
        else -> token
    }

    internal fun sanitizeSpokenLine(line: String): String =
        line.replace(HEADING_PREFIX_RE, "")
            .replace(BULLET_PREFIX_RE, "")
            .replace(LINK_RE, "$1")
            .replace(URL_RE, "")
            .replace(FILE_PATH_RE, "")
            .replace(SHA_RE, "")
            .replace(INLINE_CODE_RE) { m ->
                val inner = m.groupValues[1]
                if (inner.contains('/') || inner.endsWith(".kt") || inner.endsWith(".mjs") || inner.endsWith(".js") || inner.endsWith(".apk")) ""
                else inner
            }
            .replace(MD_NOISE_RE, " ")
            .replace(MULTI_SPACE_RE, " ")
            .trim()
}
