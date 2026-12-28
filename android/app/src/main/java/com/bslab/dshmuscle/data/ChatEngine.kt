package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.data.Json.num
import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

sealed interface ChatItem {
    val key: String

    data class User(
        override val key: String,
        val text: String,
        val images: Int = 0,
        val files: List<String> = emptyList(),
        val pending: Boolean = false,
        val queued: Boolean = false,
    ) : ChatItem

    data class Assistant(
        override val key: String,
        val text: String,
        val reasoning: String,
        val interrupted: Boolean,
        val telemetry: TurnTelemetry? = null,
    ) : ChatItem

    data class Tool(
        override val key: String,
        val name: String,
        val arguments: String,
        val result: String? = null,
        val failed: Boolean = false,
    ) : ChatItem {
        val done get() = result != null || failed
    }

    /** The model reply streaming right now; replaced by the durable message. */
    data class Draft(
        override val key: String,
        val text: String,
        val reasoning: String,
        val tool: String?,
        val startedAtMs: Long = 0L,
        val firstTokenAtMs: Long? = null,
        val estimatedOutputTokens: Int = 0,
    ) : ChatItem

    data class Outcome(override val key: String, val text: String, val error: Boolean) : ChatItem

    data class Command(
        override val key: String,
        val commandLine: String,
        val output: String? = null,
        val running: Boolean = false,
        val failed: Boolean = false,
    ) : ChatItem

    data class Deliverable(override val key: String, val title: String, val path: String) : ChatItem
}

internal const val TOOL_RESULT_TRUNCATION_SUFFIX = "\n…（输出较长，手机端已截断显示）"

internal fun capToolResultText(raw: String, maxChars: Int = 8_000): String {
    if (raw.length <= maxChars) return raw
    var cut = maxChars.coerceAtLeast(0)
    if (cut > 0 && Character.isHighSurrogate(raw[cut - 1])) {
        cut -= 1
    }
    return raw.substring(0, cut) + TOOL_RESULT_TRUNCATION_SUFFIX
}

/**
 * Folds `session/follow` frames (snapshot, durable events, assistant-stream
 * frames) into chat rows. Confined to the main thread by its owner.
 */
class ChatEngine {
    private val items = mutableListOf<ChatItem>()
    private val toolIndexByKey = HashMap<String, Int>()
    private var settledItemsSnapshot: List<ChatItem>? = null
    private val draftTextBuf = StringBuilder()
    private val draftReasoningBuf = StringBuilder()
    private var draftTextUnits = 0.0
    private var draftReasoningUnits = 0.0
    private var draftKey: String? = null
    private var draftTool: String? = null
    private var draftStartedAtMs = 0L
    private var draftFirstTokenAtMs: Long? = null
    private var draftDirty = false
    private var cachedDraft: ChatItem.Draft? = null
    var lastSeq = -1L
        private set
    var oldestSeq = Long.MAX_VALUE
        private set
    var running = false
        private set
    var projections = Projections()
        private set
    var hasMore = false
        private set
    private val pending = mutableMapOf<String, String>()
    private val seenRpcIds = LinkedHashSet<String>()
    private val liveTurn = TurnAccumulator()

    private fun rebuildToolIndex() {
        toolIndexByKey.clear()
        for (i in items.indices) {
            val row = items[i]
            if (row is ChatItem.Tool) toolIndexByKey[row.key] = i
        }
    }

    fun reset() {
        items.clear()
        toolIndexByKey.clear()
        settledItemsSnapshot = null
        clearDraft()
        lastSeq = -1L
        oldestSeq = Long.MAX_VALUE
        running = false
        projections = Projections()
        hasMore = false
        pending.clear()
        seenRpcIds.clear()
        liveTurn.reset()
    }

    fun rows(): List<ChatItem> {
        val settled = settledItemsSnapshot ?: items.toList().also { settledItemsSnapshot = it }
        val d = currentDraft() ?: return settled
        return ArrayList<ChatItem>(settled.size + 1).apply {
            addAll(settled)
            add(d)
        }
    }

    private fun clearDraft() {
        draftKey = null
        draftTextBuf.setLength(0)
        draftReasoningBuf.setLength(0)
        draftTextUnits = 0.0
        draftReasoningUnits = 0.0
        draftTool = null
        draftStartedAtMs = 0L
        draftFirstTokenAtMs = null
        draftDirty = false
        cachedDraft = null
    }

    private fun startDraft(key: String, startedAtMs: Long, firstTokenAtMs: Long? = null) {
        draftKey = key
        draftTextBuf.setLength(0)
        draftReasoningBuf.setLength(0)
        draftTextUnits = 0.0
        draftReasoningUnits = 0.0
        draftTool = null
        draftStartedAtMs = startedAtMs
        draftFirstTokenAtMs = firstTokenAtMs
        draftDirty = true
        cachedDraft = null
    }

    private fun currentDraft(): ChatItem.Draft? {
        val key = draftKey ?: return null
        val cached = cachedDraft
        if (!draftDirty && cached != null) return cached
        val built = ChatItem.Draft(
            key = key,
            text = draftTextBuf.toString(),
            reasoning = draftReasoningBuf.toString(),
            tool = draftTool,
            startedAtMs = draftStartedAtMs,
            firstTokenAtMs = draftFirstTokenAtMs,
            estimatedOutputTokens = roundEstimatedTokens(draftTextUnits) + roundEstimatedTokens(draftReasoningUnits),
        )
        cachedDraft = built
        draftDirty = false
        return built
    }

    fun addPending(localKey: String, text: String, images: Int, files: List<String> = emptyList()) {
        items += ChatItem.User(localKey, text, images, files = files, pending = true)
        settledItemsSnapshot = null
    }

    fun bindPending(rpcId: String, localKey: String) {
        if (rpcId in seenRpcIds) {
            if (items.removeAll { it.key == localKey }) {
                rebuildToolIndex()
                settledItemsSnapshot = null
            }
        } else {
            pending[rpcId] = localKey
        }
    }

    fun confirmSent(rpcId: String, localKey: String, queued: Boolean) {
        if (rpcId in seenRpcIds) {
            pending.remove(rpcId)
            if (items.removeAll { it.key == localKey }) {
                rebuildToolIndex()
                settledItemsSnapshot = null
            }
            return
        }
        val idx = items.indexOfFirst { it.key == localKey }
        if (idx < 0) return
        val local = items[idx] as? ChatItem.User ?: return
        // A live echo (including one without rpcId) already removed its own
        // optimistic row. A matching older row can be a deliberate re-send.
        items[idx] = local.copy(pending = false, queued = queued)
        settledItemsSnapshot = null
    }

    fun dropPending(localKey: String) {
        pending.entries.removeAll { it.value == localKey }
        if (items.removeAll { it.key == localKey }) {
            rebuildToolIndex()
            settledItemsSnapshot = null
        }
    }

    fun addLocalCommand(localKey: String, line: String) {
        items += ChatItem.Command(key = localKey, commandLine = line.trim(), running = true)
        settledItemsSnapshot = null
    }

    fun finishLocalCommand(localKey: String, line: String, output: String?, failed: Boolean) {
        val cleanOutput = output?.trim()?.takeIf { it.isNotEmpty() }
        val idx = items.indexOfFirst { it.key == localKey }
        if (idx >= 0) {
            val cur = items[idx] as? ChatItem.Command ?: return
            items[idx] = cur.copy(
                output = cleanOutput ?: cur.output,
                running = false,
                failed = failed,
            )
            settledItemsSnapshot = null
            return
        }
        // If command/run already replaced the optimistic row with a durable `cmd:...` key, update it if still running or missing output.
        val normalized = line.trim()
        val remoteIdx = items.indexOfLast { it is ChatItem.Command && it.key.startsWith("cmd:") && it.commandLine == normalized }
        if (remoteIdx >= 0) {
            val cur = items[remoteIdx] as ChatItem.Command
            if (cur.running || (cur.output.isNullOrBlank() && cleanOutput != null)) {
                items[remoteIdx] = cur.copy(
                    output = cur.output ?: cleanOutput,
                    running = false,
                    failed = cur.failed || failed,
                )
                settledItemsSnapshot = null
            }
        }
    }

    private fun sameUserMessage(local: ChatItem.User, remote: ChatItem.User): Boolean {
        val lt = local.text.trim()
        val rt = remote.text.trim()
        return lt == rt && local.images == remote.images && fileAttachmentsMatch(local.files, remote.files)
    }

    fun setProjections(p: Projections) {
        projections = p
    }

    fun snapshot(frame: JSONObject) {
        // Keep only genuinely unconfirmed local prompts across a resync.
        val local = items.filter { it is ChatItem.User && (it.pending || it.queued) }
        items.clear()
        toolIndexByKey.clear()
        settledItemsSnapshot = null
        lastSeq = -1
        oldestSeq = Long.MAX_VALUE
        clearDraft()
        running = false
        liveTurn.reset()
        frame.optJSONObject("projections")?.let { projections = Projections.parse(it) }
        hasMore = frame.optBoolean("hasMore")
        frame.optJSONArray("records").objects().forEach { r -> r.optJSONObject("event")?.let(::event) }
        val activeAttempt = frame.optJSONObject("assistantStream")?.optJSONObject("activeAttempt")
        if (activeAttempt != null) {
            val now = System.currentTimeMillis()
            val (earliestTime0, _) = scanStreamTimes(activeAttempt.optJSONArray("stream"))
            val validTime0 = earliestTime0 > 0L && abs(now - earliestTime0) <= 60 * 60 * 1000L
            startDraft(
                key = "draft:" + activeAttempt.optString("attemptId"),
                startedAtMs = if (validTime0) earliestTime0 else now,
                firstTokenAtMs = if (validTime0) earliestTime0 else null,
            )
            running = true
            expand(activeAttempt.optJSONArray("stream")).forEach(::chunk)
        } else if (!running && liveTurn.hasPending()) {
            liveTurn.flushInto(items)
            settledItemsSnapshot = null
        }
        val recentRemote = items.takeLast(12).filterIsInstance<ChatItem.User>()
        val keptLocal = local.filter { l ->
            val u = l as ChatItem.User
            items.none { it.key == u.key } && recentRemote.none { r -> sameUserMessage(u, r) }
        }
        if (keptLocal.isNotEmpty()) {
            items += keptLocal
            settledItemsSnapshot = null
        }
    }

    /** Prepends an older page returned by `session/page` before existing rows. */
    fun prependPage(events: List<JSONObject>, more: Boolean) {
        hasMore = more
        if (events.isEmpty()) return
        val older = mutableListOf<ChatItem>()
        val pageTurn = TurnAccumulator()
        var minSeq = oldestSeq
        for (ev in events) {
            val seq = ev.optLong("seq", -1)
            if (seq >= 0 && seq < minSeq) minSeq = seq
            foldEventInto(ev, older, trackLive = false, acc = pageTurn)
        }
        if (pageTurn.hasPending()) {
            pageTurn.flushInto(older)
        }
        oldestSeq = minSeq
        val existingKeys = items.mapTo(HashSet()) { it.key }
        val uniqueOlder = older.filterNot { it.key in existingKeys }
        if (uniqueOlder.isNotEmpty()) {
            items.addAll(0, uniqueOlder)
            rebuildToolIndex()
            settledItemsSnapshot = null
        }
    }

    fun event(ev: JSONObject) {
        val seq = ev.optLong("seq", -1)
        if (seq in 0..lastSeq) return
        if (seq >= 0) {
            lastSeq = seq
            if (seq < oldestSeq) oldestSeq = seq
        }
        if (foldEventInto(ev, items, trackLive = true, acc = liveTurn)) {
            settledItemsSnapshot = null
        }
    }

    private fun foldEventInto(
        ev: JSONObject,
        target: MutableList<ChatItem>,
        trackLive: Boolean,
        acc: TurnAccumulator,
    ): Boolean {
        var mutated = false
        val seq = ev.optLong("seq", -1)
        val evTime = ev.optLong("time", 0L)
        val data = ev.optJSONObject("data") ?: JSONObject()
        val key = "e$seq"
        when (ev.optString("type")) {
            "turn/start" -> {
                if (acc.hasPending() && acc.flushInto(target)) mutated = true
                acc.active = true
                acc.turn = data.optInt("turn").takeIf { it > 0 }
                acc.turnStartTime = evTime
                if (trackLive) running = true
            }
            "step/start" -> {
                acc.stepStartTime = evTime
            }
            "turn/end" -> {
                if (trackLive) {
                    running = false
                    clearDraft()
                }
                if (acc.turnStartTime > 0L && evTime > acc.turnStartTime) {
                    acc.totalDurationMs = evTime - acc.turnStartTime
                }
                if (acc.flushInto(target)) mutated = true
                outcome(key, data.optJSONObject("reason"))?.let {
                    target += it
                    mutated = true
                }
            }
            "user/message" -> {
                val source = data.optJSONObject("source")
                if (source?.optString("kind") != "user") return false
                val content = data.optJSONArray("content")
                val text = Text.of(content)
                val images = content.objects().count { it.optString("type") == "image" }
                val files = extractFileAttachmentNames(content)
                if (text.isBlank() && images == 0 && files.isEmpty()) return false
                val incoming = ChatItem.User(key, text, images, files = files)
                if (trackLive) {
                    val rpc = source.str("rpcId") ?: source.str("requestId")
                    var matched = false
                    if (rpc != null) {
                        seenRpcIds += rpc
                        if (seenRpcIds.size > 256) {
                            val iter = seenRpcIds.iterator()
                            repeat(128) { if (iter.hasNext()) { iter.next(); iter.remove() } }
                        }
                        pending.remove(rpc)?.let { local ->
                            matched = target.removeAll { it.key == local }
                            if (matched && target === items) rebuildToolIndex()
                        }
                    }
                    if (!matched) {
                        val dupIdx = target.indexOfFirst { it is ChatItem.User && it.key.startsWith("p") && sameUserMessage(it, incoming) }
                        if (dupIdx >= 0) {
                            val removedKey = target.removeAt(dupIdx).key
                            if (target === items) rebuildToolIndex()
                            pending.entries.removeAll { it.value == removedKey }
                        }
                    }
                }
                target += incoming
                mutated = true
            }
            "assistant/message" -> {
                if (trackLive) clearDraft()
                data.optJSONObject("usage")?.let { usage ->
                    val uncached = usage.num("uncachedInputTokens")?.takeIf { it >= 0L }
                        ?: usage.num("inputTokens")?.takeIf { it >= 0L }
                        ?: 0L
                    val cacheRead = usage.num("cacheReadTokens")?.takeIf { it >= 0L }
                        ?: usage.num("cache_read_input_tokens")?.takeIf { it >= 0L }
                        ?: 0L
                    val cacheWrite = usage.num("cacheWriteTokens")?.takeIf { it >= 0L }
                        ?: usage.num("cache_creation_input_tokens")?.takeIf { it >= 0L }
                        ?: 0L
                    val output = usage.num("outputTokens")?.takeIf { it >= 0L } ?: 0L
                    val reasoningTok = usage.num("reasoningTokens")?.takeIf { it >= 0L } ?: 0L
                    acc.uncachedInputTokens += uncached
                    acc.cacheReadTokens += cacheRead
                    acc.cacheWriteTokens += cacheWrite
                    acc.outputTokens += output
                    acc.reasoningTokens += reasoningTok
                }
                val (firstChunkTime, lastChunkTime) = scanStreamTimes(data.optJSONArray("stream"))
                val stepStart = acc.stepStartTime
                val stepGenMs = when {
                    firstChunkTime > 0L -> {
                        val endTs = maxOf(lastChunkTime, evTime)
                        when {
                            endTs > firstChunkTime -> endTs - firstChunkTime
                            stepStart > 0L && evTime > stepStart -> evTime - stepStart
                            else -> 0L
                        }
                    }
                    stepStart > 0L && evTime > stepStart -> evTime - stepStart
                    else -> 0L
                }
                if (stepGenMs > 0L) acc.genDurationMs += stepGenMs
                if (acc.ttftMs == null && stepStart > 0L && firstChunkTime >= stepStart && (firstChunkTime - stepStart) <= 180_000L) {
                    acc.ttftMs = firstChunkTime - stepStart
                }
                acc.stepStartTime = 0L
                val msg = data.optJSONObject("message")
                msg?.optJSONObject("source")?.str("model")?.let { acc.model = it }
                acc.steps += 1

                val content = msg?.optJSONArray("content")
                val text = Text.of(content).trim()
                val reasoning = Text.of(content, "reasoning").trim()
                if (text.isNotEmpty() || reasoning.isNotEmpty()) {
                    target += ChatItem.Assistant(key, text, reasoning, data.optBoolean("interrupted"))
                    mutated = true
                    if (text.isNotEmpty()) acc.lastTextAssistantKey = key
                }
            }
            "assistant/attempt" -> if (trackLive) clearDraft()
            "tool/call" -> {
                acc.toolCalls += 1
                val tool = ChatItem.Tool(
                    "t" + (data.str("callId") ?: key),
                    data.optString("name"),
                    data.optString("arguments"),
                )
                target += tool
                mutated = true
                if (target === items) toolIndexByKey[tool.key] = target.lastIndex
            }
            "deliverables/presented" -> {
                val list = data.optJSONArray("files")
                    ?: data.optJSONArray("deliverables")
                    ?: data.optJSONArray("items")
                list.objects().forEachIndexed { idx, d ->
                    val path = d.str("path") ?: d.str("filePath") ?: return@forEachIndexed
                    val title = d.str("title")
                        ?: d.str("name")
                        ?: d.str("description")?.substringBefore('｜')?.trim()?.takeIf { it.isNotEmpty() }
                        ?: path.substringAfterLast('/')
                    target += ChatItem.Deliverable("${key}_d$idx", title, path)
                    mutated = true
                }
            }
            "permission/preset" -> if (trackLive) {
                val preset = data.str("preset") ?: data.str("value")
                if (!preset.isNullOrBlank()) projections = projections.copy(permission = preset)
            }
            "plan/mode" -> if (trackLive) {
                projections = projections.copy(planMode = data.optBoolean("active"))
            }
            "sandbox/mode" -> if (trackLive) {
                val mode = data.str("mode")
                if (!mode.isNullOrBlank()) projections = projections.copy(sandboxMode = mode)
            }
            "tool/result" -> {
                val msg = data.optJSONObject("message")
                val callId = msg.str("toolCallId") ?: return false
                val callKey = "t$callId"
                val i = if (target === items) {
                    val cached = toolIndexByKey[callKey]
                    if (cached != null && cached in target.indices && target[cached] is ChatItem.Tool && target[cached].key == callKey) {
                        cached
                    } else {
                        target.indexOfFirst { it.key == callKey }.also { found ->
                            if (found >= 0) toolIndexByKey[callKey] = found
                        }
                    }
                } else {
                    target.indexOfFirst { it.key == callKey }
                }
                if (i < 0) return false
                val err = data.optJSONObject("error")
                val rawText = Text.of(msg?.optJSONArray("content")).ifBlank { err.str("reason") ?: err.str("code") ?: "" }
                val text = capToolResultText(rawText)
                target[i] = (target[i] as ChatItem.Tool).copy(result = text, failed = err != null || msg?.optBoolean("isError") == true)
                mutated = true
            }
            "command/run" -> {
                if (!trackLive) return false
                val cmdId = data.str("commandId") ?: key
                val name = data.str("name")?.trim().orEmpty()
                if (name.isEmpty()) return false
                val args = data.str("args")?.trim()?.takeIf { it.isNotEmpty() }
                val prefix = if (name.startsWith("/")) name else "/$name"
                val line = if (args != null) "$prefix $args" else prefix
                val durableKey = "cmd:$cmdId"
                if (target.any { it.key == durableKey }) return false
                // Only adopt an explicit local slash command submitted by the user in this chat;
                // never inject background/automatic polling commands (e.g. /agy, /omni, /quota, /dsh-host) into chat.
                val localIdx = target.indexOfLast {
                    it is ChatItem.Command &&
                        it.key.startsWith("lcmd:") &&
                        (it.commandLine == line || it.commandLine.substringBefore(' ').equals(prefix, ignoreCase = true))
                }
                if (localIdx >= 0) {
                    val prev = target[localIdx] as ChatItem.Command
                    target[localIdx] = prev.copy(key = durableKey)
                    mutated = true
                }
            }
            "command/done" -> {
                val cmdId = data.str("commandId") ?: return false
                val durableKey = "cmd:$cmdId"
                val i = target.indexOfFirst { it.key == durableKey }
                if (i < 0) return false
                val cur = target[i] as? ChatItem.Command ?: return false
                val kind = data.str("kind")?.lowercase()
                val text = data.str("text")?.trim()?.takeIf { it.isNotEmpty() }
                val localized = TextLocalization.localizeCommandOutput(text, cur.commandLine)
                target[i] = cur.copy(
                    output = localized ?: cur.output,
                    running = false,
                    failed = kind == "error",
                )
                mutated = true
            }
        }
        return mutated
    }

    fun stream(frame: JSONObject) {
        val id = "draft:" + frame.optString("attemptId")
        when (frame.optString("type")) {
            "start" -> {
                running = true
                startDraft(id, startedAtMs = System.currentTimeMillis())
            }
            "chunk" -> if (draftKey == id) frame.optJSONObject("chunk")?.let(::chunk)
            "end" -> if (draftKey == id) clearDraft()
        }
    }

    private fun chunk(c: JSONObject) {
        if (draftKey == null) return
        when (c.optString("type")) {
            "text-delta" -> {
                val delta = c.optString("text")
                if (delta.isNotEmpty()) {
                    draftTextBuf.append(delta)
                    draftTextUnits += estimateTokenUnits(delta)
                    if (draftFirstTokenAtMs == null) draftFirstTokenAtMs = System.currentTimeMillis()
                    draftDirty = true
                }
            }
            "reasoning-delta" -> {
                val delta = c.optString("text")
                if (delta.isNotEmpty()) {
                    draftReasoningBuf.append(delta)
                    draftReasoningUnits += estimateTokenUnits(delta)
                    if (draftFirstTokenAtMs == null) draftFirstTokenAtMs = System.currentTimeMillis()
                    draftDirty = true
                }
            }
            "tool-call-delta" -> c.str("name")?.let { name ->
                if (draftTool != name) {
                    draftTool = name
                    draftDirty = true
                }
            }
        }
    }

    private fun scanStreamTimes(stream: JSONArray?): Pair<Long, Long> {
        var first = 0L
        var last = 0L
        if (stream == null) return 0L to 0L
        for (i in 0 until stream.length()) {
            val item = stream.optJSONObject(i) ?: continue
            val time0 = item.optLong("time0", 0L)
            if (time0 <= 0L) continue
            if (first == 0L || time0 < first) first = time0
            var end = time0
            val dts = item.optJSONArray("dt")
            if (dts != null) {
                for (j in 0 until dts.length()) {
                    val dt = dts.optLong(j, 0L)
                    if (dt > 0L) end += dt
                }
            }
            if (end > last) last = end
        }
        return first to last
    }

    private class TurnAccumulator {
        var active = false
        var turn: Int? = null
        var turnStartTime = 0L
        var stepStartTime = 0L
        var uncachedInputTokens = 0L
        var cacheReadTokens = 0L
        var cacheWriteTokens = 0L
        var outputTokens = 0L
        var reasoningTokens = 0L
        var steps = 0
        var toolCalls = 0
        var genDurationMs = 0L
        var totalDurationMs = 0L
        var ttftMs: Long? = null
        var model: String? = null
        var lastTextAssistantKey: String? = null

        fun hasPending(): Boolean = active || steps > 0 || lastTextAssistantKey != null || toolCalls > 0

        fun build(): TurnTelemetry = TurnTelemetry(
            turn = turn,
            uncachedInputTokens = uncachedInputTokens,
            cacheReadTokens = cacheReadTokens,
            cacheWriteTokens = cacheWriteTokens,
            outputTokens = outputTokens,
            reasoningTokens = reasoningTokens,
            steps = steps,
            toolCalls = toolCalls,
            genDurationMs = genDurationMs,
            totalDurationMs = totalDurationMs,
            ttftMs = ttftMs,
            model = model,
        )

        fun flushInto(target: MutableList<ChatItem>): Boolean {
            var updated = false
            val telemetry = build()
            val assistantKey = lastTextAssistantKey
            if (assistantKey != null && telemetry.hasMetrics) {
                val idx = target.indexOfLast { it.key == assistantKey }
                if (idx >= 0) {
                    val a = target[idx] as? ChatItem.Assistant
                    if (a != null) {
                        target[idx] = a.copy(telemetry = telemetry)
                        updated = true
                    }
                }
            }
            reset()
            return updated
        }

        fun reset() {
            active = false
            turn = null
            turnStartTime = 0L
            stepStartTime = 0L
            uncachedInputTokens = 0L
            cacheReadTokens = 0L
            cacheWriteTokens = 0L
            outputTokens = 0L
            reasoningTokens = 0L
            steps = 0
            toolCalls = 0
            genDurationMs = 0L
            totalDurationMs = 0L
            ttftMs = null
            model = null
            lastTextAssistantKey = null
        }
    }

    /** Expands the compact `AssistantStreamRecord[]` of an active attempt. */
    private fun expand(records: JSONArray?): List<JSONObject> = records.objects().flatMap { r ->
        when (r.optString("type")) {
            "chunk" -> listOfNotNull(r.optJSONObject("chunk"))
            "text-chunks", "reasoning-chunks" -> {
                val type = if (r.optString("type") == "text-chunks") "text-delta" else "reasoning-delta"
                val texts = r.optJSONArray("texts") ?: JSONArray()
                (0 until texts.length()).map { JSONObject().put("type", type).put("text", texts.optString(it)) }
            }
            "tool-call-chunks" -> listOf(JSONObject().put("type", "tool-call-delta").put("name", r.optString("name")))
            else -> emptyList()
        }
    }

    private fun outcome(key: String, reason: JSONObject?): ChatItem.Outcome? {
        val error = reason?.optJSONObject("error")
        return when (reason?.optString("kind")) {
            "aborted" -> ChatItem.Outcome(key, "已中断", false)
            "error" -> {
                val retryAfterMs = error?.optLong("providerRetryAfterMs", 0L)?.takeIf { it > 0L }
                    ?: error?.optLong("retryAfterMs", 0L)?.takeIf { it > 0L }
                val msg = TextLocalization.localizeError(error.str("message"), error.str("code"), "模型请求失败", retryAfterMs)
                ChatItem.Outcome(key, "出错：$msg", true)
            }
            "max-tokens" -> ChatItem.Outcome(key, "回复达到长度上限", true)
            "blocked" -> {
                val msg = TextLocalization.localizeError(reason.str("message"), null, "策略阻止了本轮")
                ChatItem.Outcome(key, "被拦截：$msg", true)
            }
            "interrupted" -> ChatItem.Outcome(key, "电脑端异常退出，本轮已中止", true)
            else -> null
        }
    }
}
