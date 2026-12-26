package com.bslab.dshmuscle.ui

import com.bslab.dshmuscle.data.Preset

private data class PresetLabel(val title: String, val desc: String)

private val PRESET_LABELS = mapOf(
    "standard" to PresetLabel("标准全能", "默认推荐：读写文件、跑命令、查资料全都会"),
    "chat" to PresetLabel("纯聊天", "只问答讨论，不动文件也不跑命令"),
    "ptc" to PresetLabel("代码批处理", "适合批量查文件、写脚本一起跑，更省上下文"),
    "minimal" to PresetLabel("极简轻量", "只留最基础工具，响应更快、更省额度"),
    "codex" to PresetLabel("编程专精", "偏重改代码、打补丁与跑测试的工程师模式"),
)

private fun lookupPresetLabel(preset: Preset): PresetLabel? =
    PRESET_LABELS[preset.id.lowercase()] ?: PRESET_LABELS[preset.name.lowercase()]

fun presetDisplayName(preset: Preset): String =
    lookupPresetLabel(preset)?.title ?: preset.name.ifBlank { preset.id }

fun presetDisplayDesc(preset: Preset): String? =
    lookupPresetLabel(preset)?.desc ?: preset.description
