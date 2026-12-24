package com.bslab.dshmuscle.data

/**
 * Formats notification titles and message previews so Android heads-up banners
 * stay concise, clean, and free of raw Markdown syntax.
 */
object NotificationFormatter {
    private val linkRegex = Regex("\\[([^\\]]+)]\\([^)]+\\)")
    private val headingRegex = Regex("(?m)^\\s{0,3}#{1,6}\\s+")
    private val emphasisRegex = Regex("(\\*\\*|__|~~|`)")
    private val bulletRegex = Regex("(?m)^\\s*[-*•]\\s+")
    private val multiSpaceRegex = Regex("\\s+")

    fun cleanMarkdown(raw: String, maxChars: Int = 140): String {
        if (raw.isBlank()) return ""
        var text = raw
            .replace(linkRegex, "$1")
            .replace(headingRegex, "")
            .replace(emphasisRegex, "")
            .replace(bulletRegex, "")
            .replace(multiSpaceRegex, " ")
            .trim()
        if (text.length > maxChars) {
            text = text.take((maxChars - 1).coerceAtLeast(1)).trimEnd() + "…"
        }
        return text
    }

    /**
     * Splits `"回复完成 · 核对版本差异"` into `title = "核对版本差异"` and `subText = "回复完成"`
     * so the status sits quietly in Android's small subText header instead of crowding the bold title.
     */
    fun splitTitleAndTag(rawTitle: String, fallbackTitle: String, defaultTag: String): Pair<String, String> {
        val cleaned = rawTitle.trim().replace(multiSpaceRegex, " ")
        if (cleaned.isBlank()) return fallbackTitle to defaultTag
        val sep = cleaned.indexOf(" · ")
        if (sep in 1..12) {
            val tag = cleaned.substring(0, sep).trim()
            val title = cleaned.substring(sep + 3).trim()
            if (title.isNotEmpty()) {
                return title.take(36) to tag
            }
        }
        return cleaned.take(36) to defaultTag
    }
}
