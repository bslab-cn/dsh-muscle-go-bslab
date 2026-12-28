package com.bslab.dshmuscle.data

/** One wording for the same decisions, shared by every screen and the notification shade. */
object ApprovalCopy {
    const val DENY = "拒绝"
    const val ALLOW_ONCE = "允许一次"
    const val ALLOW_ONCE_RISKY = "仍然允许一次"
    const val ALLOW_SESSION = "本会话以后都允许"

    fun allowLabel(risky: Boolean): String = if (risky) ALLOW_ONCE_RISKY else ALLOW_ONCE

    /** Plain-language headline for a pending request, e.g. "要运行一条命令，等你批准". */
    fun headline(tool: String): String = "${actionPhrase(tool)}，等你批准"

    private fun actionPhrase(tool: String): String {
        val raw = tool.trim()
        val key = raw.substringAfterLast("__").substringAfterLast('/').lowercase()
        return when {
            key in COMMAND_TOOLS -> "要运行一条命令"
            key in DELETE_TOOLS -> "要删除文件"
            key in WRITE_TOOLS -> "要写入文件"
            key in EDIT_TOOLS -> "要修改文件"
            key in READ_TOOLS -> "要读取文件"
            key in WEB_TOOLS -> "要访问网络"
            raw.contains("browser", ignoreCase = true) -> "要操作网页"
            key.isBlank() || key == "tool" -> "有一项操作"
            else -> "要使用「${key.replace('_', ' ').take(24)}」"
        }
    }

    private val COMMAND_TOOLS = setOf(
        "bash", "sh", "zsh", "shell", "pwsh", "powershell", "cmd", "terminal",
        "exec_command", "run_command", "execute_command", "commandexecution",
    )
    internal val DELETE_TOOLS = setOf("delete_file", "remove_file", "delete", "unlink")
    private val WRITE_TOOLS = setOf("write", "write_file", "write_to_file", "create_file")
    private val EDIT_TOOLS = setOf(
        "edit", "edit_file", "replace_file_content", "multi_replace_file_content", "apply_patch", "filechange",
    )
    private val READ_TOOLS = setOf("read", "read_file", "view_file", "open_file")
    private val WEB_TOOLS = setOf("web_fetch", "webfetch", "web_search", "websearch", "search_web")
}

/** What makes a command worth a second look, ordered from most to least serious. */
enum class RiskKind(val notice: String) {
    DISK("会直接改写磁盘，执行后无法恢复"),
    DELETE("含删除命令，请先看清路径"),
    OVERWRITE("会强制覆盖或丢弃已有改动"),
    REMOTE_SCRIPT("会从网上下载脚本并直接运行"),
    NETWORK("会改动这台电脑的网络设置"),
    STOP("会结束程序或重启电脑"),
    PRIVILEGE("会用管理员权限执行"),
}

data class RiskSpan(val start: Int, val end: Int, val kind: RiskKind)

data class RiskReport(val spans: List<RiskSpan>, val kinds: Set<RiskKind>) {
    val risky: Boolean get() = kinds.isNotEmpty()
    val top: RiskKind? get() = kinds.minByOrNull { it.ordinal }

    companion object {
        val NONE = RiskReport(emptyList(), emptySet())
    }
}

/**
 * Marks the destructive parts of an approval text so they can be highlighted before the person
 * decides. It only informs: it never approves, blocks or rewrites anything.
 */
object ApprovalRisk {
    /** One shell argument; stops at separators and at Chinese prose that follows a command. */
    private const val ARG = """(?:"[^"\n]*"|'[^'\n]*'|(?![\u4e00-\u9fff])[^\s;&|，。；]+)"""
    private const val ARGS = """(?:[ \t]+$ARG)"""
    private const val START = """(?<![\w.\-])(?:/[\w./-]*/)?"""

    private val rules: List<Pair<RiskKind, Regex>> = listOf(
        RiskKind.DISK to Regex("""${START}dd\b$ARGS*[ \t]+of=$ARG(?:$ARGS)*"""),
        RiskKind.DISK to Regex("""${START}(?:mkfs(?:\.\w+)?|fdisk|parted)\b$ARGS+"""),
        RiskKind.DISK to Regex("""${START}diskutil[ \t]+(?:erase\w*|partition\w*|zero\w*|secureErase)\b$ARGS*""", RegexOption.IGNORE_CASE),
        RiskKind.DELETE to Regex("""${START}(?:rm|rmdir|unlink|shred)\b$ARGS+"""),
        RiskKind.DELETE to Regex("""${START}find\b$ARGS*?[ \t]+-delete\b"""),
        RiskKind.DELETE to Regex("""${START}find\b$ARGS*?[ \t]+-exec[ \t]+rm\b$ARGS*"""),
        RiskKind.DELETE to Regex("""${START}rsync\b$ARGS*?[ \t]+--delete[\w-]*$ARGS*"""),
        RiskKind.DELETE to Regex("""\bgit[ \t]+clean\b$ARGS*"""),
        RiskKind.DELETE to Regex("""\b(?:shutil\.rmtree|os\.(?:remove|unlink|rmdir)|fs\.(?:rm|unlink|rmdir)(?:Sync)?)\([^)\n]*\)?"""),
        RiskKind.DELETE to Regex("""\bRemove-Item\b$ARGS*""", RegexOption.IGNORE_CASE),
        RiskKind.DELETE to Regex("""\b(?:DROP[ \t]+(?:TABLE|DATABASE|SCHEMA)|TRUNCATE[ \t]+TABLE|DELETE[ \t]+FROM)\b(?:[ \t]+[\w.`"]+)?""", RegexOption.IGNORE_CASE),
        RiskKind.OVERWRITE to Regex("""\bgit[ \t]+push\b$ARGS*?[ \t]+(?:--force[\w-]*|-f)\b$ARGS*"""),
        RiskKind.OVERWRITE to Regex("""\bgit[ \t]+reset\b$ARGS*?[ \t]+--hard\b$ARGS*"""),
        RiskKind.OVERWRITE to Regex("""\bgit[ \t]+branch\b$ARGS*?[ \t]+-D\b$ARGS*"""),
        RiskKind.REMOTE_SCRIPT to Regex("""\b(?:curl|wget)\b[^|\n]*\|[ \t]*(?:sudo[ \t]+)?(?:ba|z)?sh\b$ARGS*"""),
        RiskKind.NETWORK to Regex("""${START}(?:networksetup|pfctl|iptables|nft)\b$ARGS*"""),
        RiskKind.NETWORK to Regex("""${START}ifconfig\b$ARGS*?[ \t]+(?:down|up)\b"""),
        RiskKind.NETWORK to Regex("""${START}route[ \t]+(?:-n[ \t]+)?(?:add|delete|change|flush)\b$ARGS*"""),
        RiskKind.STOP to Regex("""${START}(?:shutdown|reboot|halt)\b$ARGS*"""),
        RiskKind.STOP to Regex("""${START}(?:killall|pkill)\b$ARGS+"""),
        RiskKind.STOP to Regex("""${START}kill[ \t]+-(?:9|KILL|SIGKILL)\b$ARGS*"""),
        RiskKind.STOP to Regex("""${START}launchctl[ \t]+(?:unload|bootout|disable|remove|kill)\b$ARGS*"""),
        RiskKind.PRIVILEGE to Regex("""${START}(?:sudo|doas)\b(?=[ \t])"""),
        RiskKind.PRIVILEGE to Regex("""${START}chmod\b$ARGS*?[ \t]+(?:-R[ \t]+)?[0-7]?777\b$ARGS*"""),
    )

    fun analyze(tool: String, reason: String): RiskReport {
        val kinds = linkedSetOf<RiskKind>()
        val key = tool.trim().substringAfterLast("__").substringAfterLast('/').lowercase()
        if (key in ApprovalCopy.DELETE_TOOLS) kinds += RiskKind.DELETE
        val found = ArrayList<RiskSpan>()
        if (reason.isNotEmpty()) {
            val text = if (reason.length > MAX_SCAN_CHARS) reason.substring(0, MAX_SCAN_CHARS) else reason
            for ((kind, rule) in rules) {
                for (m in rule.findAll(text)) {
                    kinds += kind
                    found += RiskSpan(m.range.first, m.range.last + 1, kind)
                }
            }
        }
        if (kinds.isEmpty()) return RiskReport.NONE
        return RiskReport(mergeSpans(found), kinds)
    }

    /** Overlapping matches collapse into one highlight that keeps the more serious kind. */
    private fun mergeSpans(raw: List<RiskSpan>): List<RiskSpan> {
        val out = ArrayList<RiskSpan>(raw.size)
        for (span in raw.sortedWith(compareBy<RiskSpan> { it.start }.thenByDescending { it.end })) {
            val last = out.lastOrNull()
            if (last != null && span.start < last.end) {
                val kind = if (span.kind.ordinal < last.kind.ordinal) span.kind else last.kind
                out[out.lastIndex] = RiskSpan(last.start, maxOf(last.end, span.end), kind)
            } else {
                out += span
            }
        }
        return out
    }

    private const val MAX_SCAN_CHARS = 20_000
}
