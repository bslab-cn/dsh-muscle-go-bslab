package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomMathTest {
    private val w = 1000f
    private val h = 2000f

    /** Where the untransformed point [x0] ends up on screen. */
    private fun project(x0: Float, center: Float, scale: Float, offset: Float) = center + (x0 - center) * scale + offset

    @Test
    fun `point under the fingers stays under the fingers`() {
        val focusX = 720f
        val focusY = 300f
        val (ux, uy) = invertZoomedViewportPoint(focusX, focusY, w, h, 1.4f, 60f, -80f)!!
        val (ox, oy) = zoomAroundFocus(60f, -80f, 1.4f, 2.8f, focusX, focusY, w, h)
        assertEquals(focusX, project(ux, w / 2, 2.8f, ox), 0.05f)
        assertEquals(focusY, project(uy, h / 2, 2.8f, oy), 0.05f)
    }

    @Test
    fun `pan moves the picture by the same distance as the fingers`() {
        val (ox, oy) = zoomAroundFocus(10f, 20f, 2f, 2f, 400f, 900f, w, h, panX = 35f, panY = -12f)
        assertEquals(45f, ox, 0.01f)
        assertEquals(8f, oy, 0.01f)
    }

    @Test
    fun `zooming in the middle keeps the picture centred`() {
        val (ox, oy) = zoomAroundFocus(0f, 0f, 1f, 3f, w / 2, h / 2, w, h)
        assertEquals(0f, ox, 0.01f)
        assertEquals(0f, oy, 0.01f)
    }

    @Test
    fun `result cannot leave the screen once clamped`() {
        val (ox, oy) = zoomAroundFocus(0f, 0f, 1f, 2f, 0f, 0f, w, h, panX = 5_000f, panY = 5_000f)
        val (cx, cy) = clampZoomOffset(ox, oy, w, h, 2f, screenW = 1000, screenH = 1000)
        assertEquals(500f, cx, 0.01f)
        assertEquals(0f, cy, 0.01f)
    }

    @Test
    fun `broken input leaves the picture where it was`() {
        assertEquals(12f to 7f, zoomAroundFocus(12f, 7f, 0f, 2f, 1f, 1f, w, h))
        assertEquals(12f to 7f, zoomAroundFocus(12f, 7f, 1f, Float.NaN, 1f, 1f, w, h))
    }
}
