package com.bslab.dshmuscle.data

import kotlin.math.floor
import kotlin.math.sqrt

/** Size and label rules shared by the on-demand PDF / Office page viewer. Pure Kotlin so it is unit-testable. */
object PdfPageSizing {
    /** Longest edge of one rendered page bitmap. */
    const val MAX_PAGE_EDGE_PX = 4096

    /** Total pixel budget of one rendered page bitmap (about 16 MB as ARGB_8888). */
    const val MAX_PAGE_PIXELS = 4_000_000L

    /** Rendering width is the on-screen width times 3/2 (room for zoom) but never wider than this. */
    const val MAX_RENDER_WIDTH_PX = 2048

    /** Page ratio (width / height) used for a placeholder until the real page size is known. */
    const val DEFAULT_PAGE_RATIO = 0.7071f

    /** Pages kept as bitmaps on each side of the visible range. */
    const val KEEP_PAGES_AROUND_VISIBLE = 3

    fun renderWidth(containerPx: Int): Int =
        ((containerPx.toLong() * 3L) / 2L).coerceIn(1L, MAX_RENDER_WIDTH_PX.toLong()).toInt()

    /**
     * Bitmap size for a page of [pageWidth] x [pageHeight] points rendered at about [widthPx] pixels wide,
     * shrunk (keeping the aspect ratio) until both the edge and total pixel limits hold. Always at least 1x1.
     */
    fun targetSize(pageWidth: Int, pageHeight: Int, widthPx: Int): Pair<Int, Int> {
        val pw = pageWidth.coerceAtLeast(1).toDouble()
        val ph = pageHeight.coerceAtLeast(1).toDouble()
        var w = widthPx.coerceIn(1, MAX_PAGE_EDGE_PX).toDouble()
        var h = w * ph / pw
        if (h > MAX_PAGE_EDGE_PX) {
            val s = MAX_PAGE_EDGE_PX / h
            w *= s
            h *= s
        }
        val pixels = w * h
        if (pixels > MAX_PAGE_PIXELS) {
            val s = sqrt(MAX_PAGE_PIXELS / pixels)
            w *= s
            h *= s
        }
        return floor(w).toInt().coerceAtLeast(1) to floor(h).toInt().coerceAtLeast(1)
    }

    /** Pages that should keep a bitmap while [firstVisible]..[lastVisible] are on screen. */
    fun keepRange(firstVisible: Int, lastVisible: Int, total: Int): IntRange {
        if (total <= 0) return IntRange.EMPTY
        val lo = (firstVisible - KEEP_PAGES_AROUND_VISIBLE).coerceAtLeast(0)
        val hi = (lastVisible + KEEP_PAGES_AROUND_VISIBLE).coerceAtMost(total - 1)
        return lo..hi
    }

    fun pageLabel(index: Int, total: Int): String = "第 ${index + 1} / $total 页"

    fun totalLabel(total: Int): String = "$total 页"
}
