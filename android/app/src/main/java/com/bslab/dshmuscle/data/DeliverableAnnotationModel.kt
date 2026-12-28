package com.bslab.dshmuscle.data

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** All deliverable preview formats supported by the unified red-pen numbered annotation layer. */
enum class DeliverableKind(val label: String, val headerTag: String) {
    Word("Word", "文档笔批回源"),
    Excel("Excel", "文档笔批回源"),
    PowerPoint("PPT", "文档笔批回源"),
    Pdf("PDF", "PDF笔批回源"),
    Image("图片", "图片笔批回源"),
    VideoFrame("视频定格", "视频定格审片回源"),
    WebPage("网页", "网页/代码笔批回源"),
    TextCode("代码/文本", "网页/代码笔批回源"),

    /** A frozen picture of the computer's screen; there is no file behind it. */
    Screen("电脑画面", "电脑画面圈批");

    val hasPageNumber: Boolean
        get() = this == Word || this == Excel || this == PowerPoint || this == Pdf

    companion object {
        fun fromPath(path: String): DeliverableKind {
            val lower = path.substringBefore('#').substringBefore('?').lowercase()
            return when {
                lower.endsWith(".docx") || lower.endsWith(".doc") -> Word
                lower.endsWith(".xlsx") || lower.endsWith(".xls") || lower.endsWith(".xlsm") -> Excel
                lower.endsWith(".pptx") || lower.endsWith(".ppt") -> PowerPoint
                lower.endsWith(".pdf") -> Pdf
                isImagePath(lower) || isSvgPath(lower) -> Image
                isVideoPath(lower) -> VideoFrame
                lower.endsWith(".html") || lower.endsWith(".htm") -> WebPage
                else -> TextCode
            }
        }
    }
}

enum class DeliverableAnnotTool(val label: String, val isNumbered: Boolean) {
    NumberedCircle("编号圈", true),
    NumberedArrow("箭头", true),
    FreehandPen("画笔", false),
    Eraser("橡皮擦", false),
}

/** Normalized [0f..1f] coordinate inside the fitted image frame with optional stylus pressure. */
data class NormPoint(
    val x: Float,
    val y: Float,
    val pressure: Float = 0.5f,
)

data class DeliverableStroke(
    val id: Long,
    val tool: DeliverableAnnotTool,
    val colorArgb: Int,
    val points: List<NormPoint>,
    val badgeNumber: Int? = null,
)

data class DeliverableAnnotTarget(
    val kind: DeliverableKind,
    val displayName: String,
    val remotePath: String? = null,
    val pageNumber: Int? = null,
    val pageCount: Int? = null,
    val videoPositionMs: Long? = null,
)

/**
 * Pure Kotlin stroke manager, hit-tester, sequential renumberer, and structured source-header
 * builder shared across Word/Excel/PPT/PDF/Image/Video/HTML/Text annotation overlays.
 */
object DeliverableAnnotationModel {
    const val DEFAULT_SCREEN_INSTRUCTION = "请看我在电脑画面上圈出的位置，并帮我处理。"
    const val DEFAULT_EMPTY_INSTRUCTION = "请按我在图中标注的红圈序号位置，直接回源修改对应的原始文件。"
    const val DEFAULT_ERASER_TOLERANCE = 0.045f

    private val CIRCLED_NUMS = arrayOf(
        "①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨", "⑩",
        "⑪", "⑫", "⑬", "⑭", "⑮", "⑯", "⑰", "⑱", "⑲", "⑳",
    )

    fun circledNumber(n: Int): String =
        if (n in 1..CIRCLED_NUMS.size) CIRCLED_NUMS[n - 1] else n.toString()

    fun addStroke(
        strokes: List<DeliverableStroke>,
        tool: DeliverableAnnotTool,
        colorArgb: Int,
        points: List<NormPoint>,
        nextId: Long? = null,
    ): List<DeliverableStroke> {
        if (tool == DeliverableAnnotTool.Eraser || points.size < 2) return strokes
        val id = nextId ?: ((strokes.maxOfOrNull { it.id } ?: 0L) + 1L)
        val raw = DeliverableStroke(id = id, tool = tool, colorArgb = colorArgb, points = points)
        return renumberStrokes(strokes + raw)
    }

    /** Re-numbers all numbered circles and arrows strictly sequentially starting from 1. */
    fun renumberStrokes(strokes: List<DeliverableStroke>): List<DeliverableStroke> {
        var nextBadge = 1
        return strokes.map { s ->
            if (s.tool.isNumbered) {
                s.copy(badgeNumber = nextBadge++)
            } else {
                s.copy(badgeNumber = null)
            }
        }
    }

    fun undoLast(strokes: List<DeliverableStroke>): List<DeliverableStroke> =
        if (strokes.isEmpty()) strokes else renumberStrokes(strokes.dropLast(1))

    /** Removes any stroke intersecting [hitPoint] and renumbers remaining numbered badges continuously. */
    fun eraseAt(
        strokes: List<DeliverableStroke>,
        hitPoint: NormPoint,
        tolerance: Float = DEFAULT_ERASER_TOLERANCE,
    ): List<DeliverableStroke> {
        val remaining = strokes.filterNot { hitTestsStroke(it, hitPoint, tolerance) }
        return if (remaining.size == strokes.size) strokes else renumberStrokes(remaining)
    }

    fun hitTestsStroke(
        stroke: DeliverableStroke,
        point: NormPoint,
        tolerance: Float = DEFAULT_ERASER_TOLERANCE,
    ): Boolean {
        val pts = stroke.points
        if (pts.size < 2) return false
        return when (stroke.tool) {
            DeliverableAnnotTool.NumberedCircle -> {
                val a = pts.first()
                val b = pts.last()
                val left = min(a.x, b.x)
                val right = max(a.x, b.x)
                val top = min(a.y, b.y)
                val bottom = max(a.y, b.y)
                // Hit badge area at top-left or anywhere near/inside the oval bounding box.
                val inBadge = hypot(point.x - left, point.y - top) <= max(tolerance * 1.4f, 0.055f)
                val cx = (left + right) / 2f
                val cy = (top + bottom) / 2f
                val rx = max((right - left) / 2f, 0.015f)
                val ry = max((bottom - top) / 2f, 0.015f)
                val dx = (point.x - cx) / (rx + tolerance)
                val dy = (point.y - cy) / (ry + tolerance)
                inBadge || (dx * dx + dy * dy <= 1.0f)
            }
            DeliverableAnnotTool.NumberedArrow -> {
                val a = pts.first()
                val b = pts.last()
                val nearBadge = hypot(point.x - a.x, point.y - a.y) <= max(tolerance * 1.3f, 0.05f)
                nearBadge || distanceToSegment(point.x, point.y, a.x, a.y, b.x, b.y) <= tolerance
            }
            DeliverableAnnotTool.FreehandPen -> {
                for (i in 0 until pts.lastIndex) {
                    val p0 = pts[i]
                    val p1 = pts[i + 1]
                    if (distanceToSegment(point.x, point.y, p0.x, p0.y, p1.x, p1.y) <= tolerance) {
                        return true
                    }
                }
                false
            }
            DeliverableAnnotTool.Eraser -> false
        }
    }

    /** Double-tap toggles between the last drawing tool (default numbered circle) and eraser. */
    fun togglePenAndEraser(
        current: DeliverableAnnotTool,
        lastDrawingTool: DeliverableAnnotTool,
    ): Pair<DeliverableAnnotTool, DeliverableAnnotTool> {
        val safeDrawing = if (lastDrawingTool == DeliverableAnnotTool.Eraser) {
            DeliverableAnnotTool.NumberedCircle
        } else {
            lastDrawingTool
        }
        return if (current == DeliverableAnnotTool.Eraser) {
            safeDrawing to safeDrawing
        } else {
            DeliverableAnnotTool.Eraser to current
        }
    }

    fun badgeCount(strokes: List<DeliverableStroke>): Int =
        strokes.count { it.tool.isNumbered }

    fun formatBadgeRange(strokes: List<DeliverableStroke>): String? {
        val count = badgeCount(strokes)
        return when {
            count <= 0 -> null
            count == 1 -> circledNumber(1)
            else -> "${circledNumber(1)}~${circledNumber(count)}"
        }
    }

    /** Formats millisecond video timestamp precisely as `MM:SS.mmm` (or `HH:MM:SS.mmm` >= 1h). */
    fun formatVideoTimecode(positionMs: Long): String {
        val safeMs = positionMs.coerceAtLeast(0L)
        val hours = safeMs / 3_600_000L
        val minutes = (safeMs % 3_600_000L) / 60_000L
        val seconds = (safeMs % 60_000L) / 1_000L
        val millis = safeMs % 1_000L
        return if (hours > 0L) {
            "%02d:%02d:%02d.%03d".format(hours, minutes, seconds, millis)
        } else {
            "%02d:%02d.%03d".format(minutes, seconds, millis)
        }
    }

    fun buildSourceHeader(
        target: DeliverableAnnotTarget,
        strokes: List<DeliverableStroke>,
    ): String {
        val path = target.remotePath?.takeIf { it.isNotBlank() } ?: target.displayName
        val parts = mutableListOf<String>()
        if (target.kind == DeliverableKind.Screen) {
            parts += "屏幕: ${target.displayName}"
            formatBadgeRange(strokes)?.let { range -> parts += "标注序号: $range" }
            return "[${target.kind.headerTag}] ${parts.joinToString(" | ")}"
        }
        val isOffice = target.kind == DeliverableKind.Word ||
            target.kind == DeliverableKind.Excel ||
            target.kind == DeliverableKind.PowerPoint
        if (isOffice) {
            parts += "原始文件: $path (${target.kind.label})"
        } else {
            parts += "原始文件: $path"
        }
        if (target.kind.hasPageNumber && target.pageNumber != null && target.pageNumber > 0) {
            val total = target.pageCount?.takeIf { it > 0 }
            parts += if (total != null) {
                "批注页码: 第 ${target.pageNumber} / $total 页"
            } else {
                "批注页码: 第 ${target.pageNumber} 页"
            }
        }
        if (target.kind == DeliverableKind.VideoFrame && target.videoPositionMs != null) {
            parts += "精确时间码: ${formatVideoTimecode(target.videoPositionMs)}"
        }
        formatBadgeRange(strokes)?.let { range ->
            parts += "标注序号: $range"
        }
        return "[${target.kind.headerTag}] ${parts.joinToString(" | ")}"
    }

    fun buildPrompt(
        target: DeliverableAnnotTarget,
        strokes: List<DeliverableStroke>,
        userInstruction: String,
    ): String {
        val header = buildSourceHeader(target, strokes)
        val body = userInstruction.trim().ifEmpty {
            if (target.kind == DeliverableKind.Screen) DEFAULT_SCREEN_INSTRUCTION else DEFAULT_EMPTY_INSTRUCTION
        }
        return "$header\n$body"
    }

    /** Allows Xiaomi remote OK / MENU voice commands to penetrate preview overlays while annotating. */
    fun canRouteRemoteVoiceToAnnotation(annotationActive: Boolean): Boolean = annotationActive

    fun mapPressureToStrokeWidth(baseWidth: Float, pressure: Float): Float {
        val p = if (pressure.isFinite()) pressure.coerceIn(0.1f, 1.0f) else 0.5f
        return baseWidth * (0.45f + p * 1.15f)
    }

    fun shouldSyncStylusHover(
        lastX: Int?,
        lastY: Int?,
        nextX: Int,
        nextY: Int,
        lastSentAtMs: Long,
        nowMs: Long,
        minDeltaPx: Int = 3,
        minIntervalMs: Long = 45L,
    ): Boolean {
        if (lastX == null || lastY == null) return true
        val moved = abs(nextX - lastX) >= minDeltaPx || abs(nextY - lastY) >= minDeltaPx
        if (!moved) return false
        return lastSentAtMs <= 0L || (nowMs - lastSentAtMs) >= minIntervalMs
    }

    private fun distanceToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val vx = bx - ax
        val vy = by - ay
        val lenSq = vx * vx + vy * vy
        if (lenSq <= 1e-8f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * vx + (py - ay) * vy) / lenSq).coerceIn(0f, 1f)
        val projX = ax + t * vx
        val projY = ay + t * vy
        return hypot(px - projX, py - projY)
    }
}
