package com.bslab.dshmuscle.ui

/** 纯逻辑部分（无 Compose 依赖），便于 JVM 单测。 */

/** 把所选片段整理成「每行 > 前缀 + 空行」的引用文本；选区为空白时返回空串。 */
internal fun formatSelectionQuote(selected: String): String {
    val lines = selected.replace("\r\n", "\n").replace('\r', '\n').lines()
        .dropWhile { it.isBlank() }
        .dropLastWhile { it.isBlank() }
    if (lines.isEmpty()) return ""
    return lines.joinToString("\n") { if (it.isBlank()) ">" else "> ${it.trimEnd()}" } + "\n\n"
}

/** 将单个选项格式化为可直接插入输入框的引用文本。 */
internal fun formatChoiceItemQuote(groupTitle: String, marker: String, label: String): String {
    val cleanMarker = marker.trim()
    val cleanLabel = label.trim()
    val item = "[$cleanMarker] $cleanLabel".trim()
    val title = groupTitle.trim()
    val raw = if (title.isNotEmpty()) "$title：$item" else item
    return formatSelectionQuote(raw)
}

/** 将整道题（标题 + 说明行 + 选项列表）格式化为多行引用块。 */
internal fun formatQuestionGroupQuote(
    groupTitle: String,
    notes: List<String>,
    options: List<Pair<String, String>>,
): String {
    val lines = buildList {
        groupTitle.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        notes.forEach { note ->
            note.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        }
        options.forEach { (marker, label) ->
            add("- [${marker.trim()}] ${label.trim()}")
        }
    }
    return formatSelectionQuote(lines.joinToString("\n"))
}

/**
 * 选区菜单的纵向位置（窗口坐标，像素）。
 * 优先放在选区上方；放不下就放在选区下方并让开手柄；仍放不下（长文选区撑满屏幕）则钉在可见区域内，保证菜单始终可见。
 */
internal fun replyMenuTop(
    selTop: Float,
    selBottom: Float,
    menuHeight: Float,
    gap: Float,
    handleAllowance: Float,
    safeTop: Float,
    safeBottom: Float,
): Float {
    val above = selTop - menuHeight - gap
    if (above >= safeTop) return above
    val below = selBottom + handleAllowance
    if (below + menuHeight <= safeBottom) return below
    val maxTop = (safeBottom - menuHeight).coerceAtLeast(safeTop)
    return maxOf(safeTop, selTop + handleAllowance).coerceIn(safeTop, maxTop)
}

/**
 * 选字期间被持有的流式行在结束后会被另一个 key 的正式消息替换，导致选区消失。
 * 这里把持有的行继续放在原位：优先顶替紧随 [prevKey] 之后的替换行，否则插在该位置。
 * [rows] 里仍含 [heldKey]（还在流式）时原样返回。
 */
internal fun <T> pinHeldRow(
    rows: List<T>,
    held: T,
    heldKey: String,
    prevKey: String?,
    keyOf: (T) -> String,
    isReplacement: (T) -> Boolean,
): List<T> {
    if (rows.any { keyOf(it) == heldKey }) return rows
    val prevIdx = if (prevKey == null) -1 else rows.indexOfFirst { keyOf(it) == prevKey }
    val idx = if (prevKey != null && prevIdx < 0) rows.size else prevIdx + 1
    val out = rows.toMutableList()
    if (idx < out.size && isReplacement(out[idx])) out[idx] = held else out.add(idx, held)
    return out
}

/** 记录最近一次手势：长按或选区存在时抑制链接单击，避免长按选字时误开文件/网页。 */
internal class ReplyLinkGuard {
    @Volatile var longPressed: Boolean = false
    @Volatile var selectionAtDown: Boolean = false

    fun onDown(selectionActive: Boolean) {
        longPressed = false
        selectionAtDown = selectionActive
    }

    fun onLongPress() {
        longPressed = true
    }

    fun blocked(): Boolean = longPressed || selectionAtDown
}
