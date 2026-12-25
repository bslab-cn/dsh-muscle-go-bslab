package com.bslab.dshmuscle.data

import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class TurnTelemetry(
    val turn: Int? = null,
    val uncachedInputTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val cacheWriteTokens: Long = 0,
    val outputTokens: Long = 0,
    val reasoningTokens: Long = 0,
    val steps: Int = 0,
    val toolCalls: Int = 0,
    val genDurationMs: Long = 0,
    val totalDurationMs: Long = 0,
    val ttftMs: Long? = null,
    val model: String? = null,
) {
    val totalInputTokens: Long get() = uncachedInputTokens + cacheReadTokens + cacheWriteTokens
    val totalTokens: Long get() = totalInputTokens + outputTokens

    val cacheHitPercent: Int?
        get() = if (totalInputTokens > 0 && (cacheReadTokens > 0 || cacheWriteTokens > 0)) {
            ((cacheReadTokens * 100.0) / totalInputTokens).roundToInt().coerceIn(0, 100)
        } else {
            null
        }

    val tokensPerSec: Double?
        get() = if (outputTokens > 0 && genDurationMs >= 200L) {
            (outputTokens * 1000.0 / genDurationMs).coerceAtMost(9999.0)
        } else {
            null
        }

    val displayDurationMs: Long get() = if (totalDurationMs > 0L) totalDurationMs else genDurationMs

    val hasMetrics: Boolean get() = totalTokens > 0 || genDurationMs > 0 || totalDurationMs > 0
}

fun estimateTokenUnits(text: CharSequence): Double {
    if (text.isEmpty()) return 0.0
    var sum = 0.0
    for (i in 0 until text.length) {
        sum += if (isCjkOrFullwidth(text[i])) 0.7 else 0.28
    }
    return sum
}

fun roundEstimatedTokens(units: Double): Int =
    if (units <= 0.0) 0 else units.roundToInt().coerceAtLeast(1)

fun estimateTokens(text: String): Int =
    if (text.isEmpty()) 0 else roundEstimatedTokens(estimateTokenUnits(text))

private fun isCjkOrFullwidth(c: Char): Boolean =
    c in '\u4E00'..'\u9FFF' || // CJK Unified Ideographs
        c in '\u3400'..'\u4DBF' || // CJK Extension A
        c in '\u3000'..'\u303F' || // CJK Symbols and Punctuation
        c in '\u3040'..'\u30FF' || // Hiragana & Katakana
        c in '\uAC00'..'\uD7AF' || // Hangul Syllables
        c in '\uFF00'..'\uFFEF' // Halfwidth and Fullwidth Forms

fun formatCompactTokens(n: Long): String = when {
    n < 0L -> "0"
    n < 1_000L -> n.toString()
    n < 1_000_000L -> {
        val s = String.format(Locale.US, "%.1f", n / 1000.0)
        when {
            s == "1000.0" -> "1M"
            s.endsWith(".0") -> "${s.dropLast(2)}K"
            else -> "${s}K"
        }
    }
    else -> {
        val s = String.format(Locale.US, "%.1f", n / 1_000_000.0)
        if (s.endsWith(".0")) "${s.dropLast(2)}M" else "${s}M"
    }
}

fun formatSpeed(tps: Double): String = if (tps >= 10.0) {
    "${tps.roundToInt()} tok/s"
} else {
    String.format(Locale.US, "%.1f tok/s", tps)
}

fun formatDurationMs(ms: Long): String = when {
    ms < 0L -> "0ms"
    ms < 1_000L -> "${ms}ms"
    ms < 59_950L -> String.format(Locale.US, "%.1fs", ms / 1000.0)
    else -> {
        val totalSec = (ms / 1000.0).roundToLong()
        "${totalSec / 60L}m${totalSec % 60L}s"
    }
}

fun formatTelemetrySummary(t: TurnTelemetry): String {
    val parts = mutableListOf<String>()
    t.tokensPerSec?.let { parts += "⚡ ${formatSpeed(it)}" }
    t.cacheHitPercent?.let { parts += "🎯 缓存 $it%" }
    if (t.totalTokens > 0L) parts += "${formatCompactTokens(t.totalTokens)} tok"
    if (t.displayDurationMs > 0L) parts += formatDurationMs(t.displayDurationMs)
    return parts.joinToString(" · ")
}
