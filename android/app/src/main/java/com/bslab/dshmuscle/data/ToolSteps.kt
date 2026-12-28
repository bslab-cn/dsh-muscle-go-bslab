package com.bslab.dshmuscle.data

import org.json.JSONObject

/** What a tool call did, in the terms a person would use. */
enum class StepKind {
    Read, Edit, Write, Delete, Command, Search, Browse, Web, Page, Image, Agent, Plan, Other,
}

data class ToolStep(
    val displayName: String,
    val rawTool: String,
    /** Target file, command description or query; blank when there is nothing worth showing. */
    val summary: String,
    val innerArgs: String,
    val kind: StepKind,
    val failed: Boolean = false,
    val done: Boolean = true,
)

object ToolSteps {
    private fun String.toolKey() = substringAfterLast("__").substringAfterLast('/').trim().lowercase()

    fun preparingLabel(name: String): String = when (name.toolKey()) {
        "omni_tool" -> "正在同步操作记录"
        "agy_tool", "" -> "准备下一步…"
        else -> "准备${label(name)}…"
    }

    /** Unwraps recorded steps from bridges (`agy_tool`, `omni_tool`, MCP) down to the tool that really ran. */
    fun resolve(step: ChatItem.Tool): ToolStep {
        val name = step.name
        val root = runCatching { JSONObject(step.arguments) }.getOrNull()
        var realTool = name
        var input: JSONObject? = root
        val isAgy = name.equals("agy_tool", ignoreCase = true)
        val isOmni = name.toolKey() == "omni_tool"

        if ((isOmni || isAgy) && root != null) {
            val innerTool = (root.opt("tool") as? String).orEmpty().trim()
            if (innerTool.isNotEmpty()) realTool = innerTool
            input = when (val rawInput = root.opt("input")) {
                is JSONObject -> rawInput
                is String -> runCatching { JSONObject(rawInput) }.getOrNull()
                else -> null
            } ?: root
            // A recorded step can itself be a call through an MCP bridge.
            if (realTool.toolKey() in MCP_BRIDGES) {
                val mcpTool = input.optString("ToolName").ifBlank { input.optString("tool_name") }
                    .ifBlank { input.optString("toolName") }.ifBlank { input.optString("tool") }
                if (mcpTool.isNotBlank()) realTool = mcpTool
                val inner = input.opt("Arguments") ?: input.opt("arguments") ?: input.opt("args")
                if (inner is JSONObject) input = inner
                else if (inner is String) runCatching { JSONObject(inner) }.getOrNull()?.let { input = it }
            }
        } else if (name.equals("run_code", ignoreCase = true) && root != null) {
            val code = root.optString("code")
            if (code.contains("tools['agy_tool']")) {
                REPLAYED_TOOL.find(code)?.let { realTool = it.groupValues[1].trim() }
            }
        }

        val key = realTool.toolKey()
        val argsText = input?.toString() ?: step.arguments
        val browser = realTool.contains("browseros", ignoreCase = true)
        if (isOmni) {
            val obj = input ?: JSONObject()
            val command = key in COMMAND_TOOLS
            return ToolStep(
                displayName = when {
                    browser -> pageAction(key, obj.optString("kind"))
                    command -> commandAction(obj.optString("command").ifBlank { obj.optString("cmd") })
                    else -> label(realTool)
                },
                rawTool = realTool,
                summary = recordedTarget(obj),
                innerArgs = argsText,
                kind = if (browser) StepKind.Page else kindOf(key),
                // Omni may return a successful replay containing an error from the original tool.
                failed = step.failed || step.result?.startsWith("[工具返回异常 · ") == true ||
                    (key == "commandexecution" && obj.optInt("exitCode", 0) != 0),
                done = step.done,
            )
        }
        return ToolStep(
            displayName = if (browser) pageAction(key, input?.optString("kind").orEmpty()) else label(realTool),
            rawTool = realTool,
            summary = summaryOf(input, root, step.arguments),
            innerArgs = argsText,
            kind = if (browser) StepKind.Page else kindOf(key),
            failed = step.failed,
            done = step.done,
        )
    }

    private val MCP_BRIDGES = setOf("call_mcp_tool", "callmcptool", "mcptoolcall", "dynamictoolcall")
    private val REPLAYED_TOOL = Regex("""replay recorded agy tool step \d+ \(([^)]+)\)""")
    private val COMMAND_TOOLS =
        setOf("commandexecution", "exec_command", "run_command", "execute_command", "bash", "shell", "sh", "pwsh")

    private fun kindOf(key: String): StepKind = when (key) {
        "read_file", "read", "view_file", "open_file" -> StepKind.Read
        "edit_file", "edit", "replace_file_content", "multi_replace_file_content", "apply_patch", "filechange" -> StepKind.Edit
        "write_file", "write", "write_to_file", "create_file" -> StepKind.Write
        "delete_file", "remove_file" -> StepKind.Delete
        in COMMAND_TOOLS -> StepKind.Command
        "grep_search", "grep", "search_file_content", "ops_grep", "find_by_name", "glob", "search_files" -> StepKind.Search
        "list_dir", "ls", "list_directory" -> StepKind.Browse
        "search_web", "web_search", "websearch", "web_fetch", "webfetch" -> StepKind.Web
        "view_image", "viewimage", "read_image", "imagegeneration", "image_gen", "agy_image", "generate_image" -> StepKind.Image
        "invoke_subagent", "subagent", "subagent_fork", "task", "agent" -> StepKind.Agent
        "update_steps", "todo_write", "todowrite", "update_plan" -> StepKind.Plan
        else -> StepKind.Other
    }

    fun label(tool: String): String = when (val clean = tool.toolKey()) {
        "omni_tool", "", "tool" -> "其他操作"
        "mcptoolcall", "dynamictoolcall", "call_mcp_tool" -> "调用外部工具"
        "filechange" -> "修改文件"
        "view_image", "viewimage", "read_image" -> "查看图片"
        "imagegeneration", "image_gen", "agy_image", "generate_image" -> "生成图片"
        "read_file", "read", "view_file", "open_file" -> "读文件"
        "edit_file", "edit", "replace_file_content", "multi_replace_file_content", "apply_patch" -> "改文件"
        "write_file", "write", "write_to_file", "create_file" -> "写文件"
        "delete_file", "remove_file" -> "删文件"
        in COMMAND_TOOLS -> "执行命令"
        "grep_search", "grep", "search_file_content", "ops_grep" -> "搜索内容"
        "find_by_name", "glob", "search_files" -> "查找文件"
        "list_dir", "ls", "list_directory" -> "列目录"
        "search_web", "web_search", "websearch" -> "联网搜索"
        "web_fetch", "webfetch" -> "读取网页"
        "update_steps", "todo_write", "todowrite", "update_plan" -> "更新进度"
        "invoke_subagent", "subagent", "subagent_fork" -> "子代理"
        "agy_tool" -> "AGY 工具"
        else -> clean.replace('_', ' ').take(22)
    }

    private fun pageAction(tool: String, kind: String) = when (if (tool == "act") kind.lowercase() else tool) {
        "snapshot", "read", "grep" -> "读取网页"
        "screenshot" -> "网页截图"
        "run" -> "运行网页脚本"
        "navigate", "open", "new_page" -> "打开网页"
        "click", "dblclick" -> "点击网页"
        "hover" -> "悬停查看"
        "type", "fill" -> "填写网页"
        "scroll" -> "滚动网页"
        "upload" -> "上传文件"
        "download" -> "下载文件"
        "tabs", "list_pages" -> "查看标签页"
        else -> "操作网页"
    }

    // Describe the program without putting shell arguments, prompts or URLs on the card.
    private val shellPrefix = Regex("""^(?:\S*/)?(?:bash|zsh|sh)\s+-[a-z]*c\s+['"]?""")
    private val mediaProgram = Regex("""(?:^|[;\n]|&&|\|\|)\s*['"]?(?:[^\s;&|]*/)?(ffmpeg|ffprobe)['"]?(?=\s|$)""")

    private fun commandAction(raw: String): String {
        val command = raw.take(2048).trimStart().replaceFirst(shellPrefix, "")
        return when (mediaProgram.find(command)?.groupValues?.get(1)) {
            "ffprobe" -> "查看媒体信息"
            "ffmpeg" -> if ("-frames:v " in command) "提取视频帧" else "处理音视频"
            else -> when (command.substringBefore(' ').substringAfterLast('/').trim('\'', '"')) {
                "ls", "tree" -> "查看目录"
                "cat", "head", "tail" -> "读取文件"
                "find", "fd" -> "查找文件"
                "grep", "rg" -> "搜索内容"
                "shasum", "sha256sum", "md5", "cmp" -> "校验文件"
                "python", "python3", "node" -> "运行脚本"
                "git" -> "版本管理"
                else -> "执行命令"
            }
        }
    }

    private fun recordedTarget(input: JSONObject): String {
        val paths = input.optJSONArray("paths")
        val changes = input.optJSONArray("changes")
        val first = paths?.optString(0)?.takeIf { it.isNotBlank() }
            ?: changes?.optJSONObject(0)?.optString("path")?.takeIf { it.isNotBlank() }
            ?: listOf("file_path", "path", "file", "TargetFile", "AbsolutePath")
                .firstNotNullOfOrNull { (input.opt(it) as? String)?.takeIf(String::isNotBlank) }
            ?: return ""
        val count = paths?.length() ?: changes?.length() ?: 1
        if ("://" in first || '\n' in first) return ""
        val file = first.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').take(60)
        return if (count > 1) "$file 等 $count 个文件" else file
    }

    private fun shortPath(raw: String): String {
        val cleaned = raw.trim().trimEnd('/')
        if (!cleaned.contains('/')) return cleaned
        val parts = cleaned.split('/').filter { it.isNotEmpty() }
        return if (parts.size <= 2) parts.joinToString("/") else parts.takeLast(2).joinToString("/")
    }

    private val TEXT_KEYS = listOf(
        "toolSummary", "toolAction", "Description", "description",
        "CommandLine", "command", "cmd",
        "Query", "query", "pattern", "Pattern",
        "url", "Url", "Instruction", "instruction", "prompt", "Prompt",
    )
    private val PATH_KEYS = listOf("Path", "TargetFile", "file_path", "path", "AbsolutePath", "DirectoryPath", "SearchPath")

    private fun summaryOf(input: JSONObject?, root: JSONObject?, fallbackRaw: String): String {
        val sources = listOfNotNull(input, root)
        for (src in sources) {
            for (k in TEXT_KEYS) {
                val v = src.optString(k).trim()
                if (v.isNotEmpty()) return v.lineSequence().first().take(72)
            }
        }
        for (src in sources) {
            for (k in PATH_KEYS) {
                val v = src.optString(k).trim()
                if (v.isNotEmpty()) return shortPath(v).take(72)
            }
        }
        if (root == null) return fallbackRaw.lineSequence().firstOrNull()?.take(60).orEmpty()
        return ""
    }

    // ---- One-line summaries --------------------------------------------------

    private val FILE_KINDS = setOf(StepKind.Read, StepKind.Edit, StepKind.Write, StepKind.Delete)

    /** "读取 2 个文件，运行 3 条命令" — what a finished stretch of work consisted of. */
    fun summarize(steps: List<ToolStep>, hasThoughts: Boolean): String {
        val counted = steps.groupBy { it.kind }
            .mapValues { (kind, list) ->
                if (kind in FILE_KINDS) {
                    // Reading one file in three slices is still one file.
                    list.filter { it.summary.isNotBlank() }.distinctBy { it.summary }.size + list.count { it.summary.isBlank() }
                } else {
                    list.size
                }
            }
        val visible = counted.filterKeys { it != StepKind.Plan }
        if (visible.isEmpty()) {
            return when {
                counted.isNotEmpty() -> "更新了进度"
                hasThoughts -> "思考过程"
                else -> "已完成"
            }
        }
        val ordered = visible.entries.sortedByDescending { it.value }
        val text = ordered.take(MAX_PHRASES).joinToString("，") { (kind, n) -> phrase(kind, n) }
        return if (ordered.size > MAX_PHRASES) "$text 等" else text
    }

    private fun phrase(kind: StepKind, n: Int): String = when (kind) {
        StepKind.Read -> "读取 $n 个文件"
        StepKind.Edit -> "修改 $n 个文件"
        StepKind.Write -> "写入 $n 个文件"
        StepKind.Delete -> "删除 $n 个文件"
        StepKind.Command -> "运行 $n 条命令"
        StepKind.Search -> "搜索 $n 次"
        StepKind.Browse -> "查看 $n 个目录"
        StepKind.Web -> "上网查 $n 次"
        StepKind.Page -> "操作网页 $n 次"
        StepKind.Image -> "处理 $n 张图片"
        StepKind.Agent -> "调用 $n 个子代理"
        StepKind.Plan -> "更新进度"
        StepKind.Other -> "其他操作 $n 次"
    }

    /** "正在读取 报价单.xlsx" — the step that is running right now. */
    fun runningLine(step: ToolStep): String {
        val target = step.summary.trim()
        fun withTarget(verb: String, bare: String) = if (target.isEmpty()) bare else "$verb $target"
        return when (step.kind) {
            StepKind.Read -> withTarget("正在读取", "正在读取文件")
            StepKind.Edit -> withTarget("正在修改", "正在修改文件")
            StepKind.Write -> withTarget("正在写入", "正在写入文件")
            StepKind.Delete -> withTarget("正在删除", "正在删除文件")
            StepKind.Command -> if (target.isEmpty()) "正在运行命令" else "正在运行：$target"
            StepKind.Search -> withTarget("正在搜索", "正在搜索")
            StepKind.Browse -> "正在查看目录"
            StepKind.Web -> "正在上网查资料"
            StepKind.Page -> "正在操作网页"
            StepKind.Image -> "正在处理图片"
            StepKind.Agent -> "正在等子代理完成"
            StepKind.Plan -> "正在更新进度"
            StepKind.Other -> "正在使用「${step.displayName}」"
        }
    }

    private const val MAX_PHRASES = 3
}
