package com.bslab.dshmuscle.data

/**
 * Pan offset after zooming around the fingers instead of the middle of the screen: whatever was under
 * [focusX]/[focusY] stays there. Offsets follow a centre-pivot transform (see [invertZoomedViewportPoint]);
 * the result still has to go through [clampZoomOffset] so the picture cannot be dragged off the screen.
 */
fun zoomAroundFocus(
    offsetX: Float,
    offsetY: Float,
    scale: Float,
    nextScale: Float,
    focusX: Float,
    focusY: Float,
    boxW: Float,
    boxH: Float,
    panX: Float = 0f,
    panY: Float = 0f,
): Pair<Float, Float> {
    if (!scale.isFinite() || scale <= 0f || !nextScale.isFinite() || nextScale <= 0f) return offsetX to offsetY
    val fx = focusX - boxW / 2f
    val fy = focusY - boxH / 2f
    val k = nextScale / scale
    val x = fx + panX - (fx - offsetX) * k
    val y = fy + panY - (fy - offsetY) * k
    return if (x.isFinite() && y.isFinite()) x to y else offsetX to offsetY
}
