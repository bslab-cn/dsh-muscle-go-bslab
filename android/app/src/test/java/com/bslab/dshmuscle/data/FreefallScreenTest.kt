package com.bslab.dshmuscle.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreefallScreenTest {

    // Helper implementing the exact forward transform of Compose graphicsLayer (center pivot)
    private fun forwardTransform(
        x0: Float,
        y0: Float,
        boxW: Float,
        boxH: Float,
        zoomScale: Float,
        offsetX: Float,
        offsetY: Float,
    ): Pair<Float, Float> {
        val cx = boxW / 2f
        val cy = boxH / 2f
        return (cx + (x0 - cx) * zoomScale + offsetX) to (cy + (y0 - cy) * zoomScale + offsetY)
    }

    @Test
    fun unzoomedCenterAndFourCornersAndOutOfBoundsEdges() {
        val boxW = 1000f
        val boxH = 2000f
        val screenW = 1920
        val screenH = 1080
        // Fit: renderW=1000, renderH=562.5, padX=0, padY=718.75
        val bounds = computeFittedBounds(boxW, boxH, screenW, screenH)!!
        assertEquals(0f, bounds.padX, 0.01f)
        assertEquals(718.75f, bounds.padY, 0.01f)
        assertEquals(1000f, bounds.renderW, 0.01f)
        assertEquals(562.5f, bounds.renderH, 0.01f)

        // Center
        assertEquals(960 to 540, mapTapToRemotePoint(500f, 1000f, boxW, boxH, screenW, screenH, 0, 0))
        // Top-left corner
        assertEquals(0 to 0, mapTapToRemotePoint(0f, bounds.padY, boxW, boxH, screenW, screenH, 0, 0))
        // Top-right corner: must clamp to screenW - 1 (no off-by-one overflow into adjacent display)
        assertEquals(1919 to 0, mapTapToRemotePoint(boxW, bounds.padY, boxW, boxH, screenW, screenH, 0, 0))
        // Bottom-left corner
        assertEquals(0 to 1079, mapTapToRemotePoint(0f, bounds.padY + bounds.renderH, boxW, boxH, screenW, screenH, 0, 0))
        // Bottom-right corner: must clamp to (screenW - 1, screenH - 1)
        assertEquals(1919 to 1079, mapTapToRemotePoint(boxW, bounds.padY + bounds.renderH, boxW, boxH, screenW, screenH, 0, 0))

        // Letterbox (top & bottom black bars) -> null
        assertNull(mapTapToRemotePoint(500f, bounds.padY - 1f, boxW, boxH, screenW, screenH, 0, 0))
        assertNull(mapTapToRemotePoint(500f, bounds.padY + bounds.renderH + 1f, boxW, boxH, screenW, screenH, 0, 0))

        // Pillarbox (left & right black bars) on a wide viewport -> null
        val wideW = 2400f
        val wideH = 900f
        val wideBounds = computeFittedBounds(wideW, wideH, screenW, screenH)!!
        assertTrue(wideBounds.padX > 0f)
        assertNull(mapTapToRemotePoint(wideBounds.padX - 1f, 450f, wideW, wideH, screenW, screenH, 0, 0))
        assertNull(mapTapToRemotePoint(wideBounds.padX + wideBounds.renderW + 1f, 450f, wideW, wideH, screenW, screenH, 0, 0))
        assertEquals(0 to 0, mapTapToRemotePoint(wideBounds.padX, 0f, wideW, wideH, screenW, screenH, 0, 0))
        assertEquals(1919 to 1079, mapTapToRemotePoint(wideBounds.padX + wideBounds.renderW, wideH, wideW, wideH, screenW, screenH, 0, 0))
    }

    @Test
    fun zoom2xAnd4xWithPositiveAndNegativeOffsetsMapAccurately() {
        val boxW = 1000f
        val boxH = 2000f
        val screenW = 1920
        val screenH = 1080
        val bounds = computeFittedBounds(boxW, boxH, screenW, screenH)!!

        val targets = listOf(
            0f to 0f,           // top-left corner
            1f to 0f,           // top-right corner
            0f to 1f,           // bottom-left corner
            1f to 1f,           // bottom-right corner
            0.5f to 0.015f,     // menu bar center
            0.25f to 0.75f,
        )

        val transforms = listOf(
            Triple(2f, 500f, 0f),      // 2x panned all the way left-edge visible
            Triple(2f, -500f, 0f),     // 2x panned all the way right-edge visible
            Triple(4f, 1500f, 125f),   // 4x panned to top-left
            Triple(4f, -1500f, -125f), // 4x panned to bottom-right
            Triple(4f, -320f, 80f),    // 4x arbitrary interior pan
        )

        for ((scale, ox, oy) in transforms) {
            for ((rx, ry) in targets) {
                val x0 = bounds.padX + rx * bounds.renderW
                val y0 = bounds.padY + ry * bounds.renderH
                val (tapX, tapY) = forwardTransform(x0, y0, boxW, boxH, scale, ox, oy)
                val mapped = mapTapToRemotePoint(
                    tapX = tapX,
                    tapY = tapY,
                    boxW = boxW,
                    boxH = boxH,
                    screenW = screenW,
                    screenH = screenH,
                    originX = 0,
                    originY = 0,
                    zoomScale = scale,
                    offsetX = ox,
                    offsetY = oy,
                )
                val expectedX = (rx * screenW).toInt().coerceIn(0, screenW - 1)
                val expectedY = (ry * screenH).toInt().coerceIn(0, screenH - 1)
                assertNotNull("scale=$scale ox=$ox oy=$oy rx=$rx ry=$ry", mapped)
                assertTrue(
                    "X mismatch scale=$scale ox=$ox oy=$oy rx=$rx expected=$expectedX actual=${mapped!!.first}",
                    kotlin.math.abs(mapped.first - expectedX) <= 1,
                )
                assertTrue(
                    "Y mismatch scale=$scale ox=$ox oy=$oy ry=$ry expected=$expectedY actual=${mapped.second}",
                    kotlin.math.abs(mapped.second - expectedY) <= 1,
                )
            }
        }
    }

    @Test
    fun negativeOriginSecondaryDisplayMapsAccuratelyWhenZoomedAndPanned() {
        val boxW = 1080f
        val boxH = 2200f
        val screenW = 1920
        val screenH = 1080
        val originX = -1920
        val originY = -240
        val scale = 2.5f
        val ox = 600f
        val oy = -100f

        val bounds = computeFittedBounds(boxW, boxH, screenW, screenH)!!
        // Tap exact right-bottom corner of negative-origin display
        val (brX, brY) = forwardTransform(
            bounds.padX + bounds.renderW,
            bounds.padY + bounds.renderH,
            boxW,
            boxH,
            scale,
            ox,
            oy,
        )
        assertEquals(
            (originX + screenW - 1) to (originY + screenH - 1),
            mapTapToRemotePoint(brX, brY, boxW, boxH, screenW, screenH, originX, originY, scale, ox, oy),
        )

        // Tap exact top-left corner of negative-origin display
        val (tlX, tlY) = forwardTransform(bounds.padX, bounds.padY, boxW, boxH, scale, ox, oy)
        assertEquals(
            originX to originY,
            mapTapToRemotePoint(tlX, tlY, boxW, boxH, screenW, screenH, originX, originY, scale, ox, oy),
        )

        // Tap above top edge inside zoomed viewport -> null (letterbox)
        val (outX, outY) = forwardTransform(bounds.padX + bounds.renderW / 2f, bounds.padY - 5f, boxW, boxH, scale, ox, oy)
        assertNull(mapTapToRemotePoint(outX, outY, boxW, boxH, screenW, screenH, originX, originY, scale, ox, oy))
    }

    @Test
    fun invertZoomedViewportPointRejectsInvalidInputs() {
        assertNull(invertZoomedViewportPoint(100f, 100f, 0f, 1000f, 2f, 0f, 0f))
        assertNull(invertZoomedViewportPoint(100f, 100f, 1000f, 1000f, 0f, 0f, 0f))
        assertNull(invertZoomedViewportPoint(100f, 100f, 1000f, 1000f, Float.NaN, 0f, 0f))
        assertNull(invertZoomedViewportPoint(100f, 100f, 1000f, 1000f, 2f, Float.POSITIVE_INFINITY, 0f))
    }

    @Test
    fun clampZoomOffsetEnforcesBoundsAcrossScales() {
        val boxW = 1000f
        val boxH = 2000f
        val screenW = 1920
        val screenH = 1080
        // renderW = 1000, renderH = 562.5

        // <= 1.01f resets to (0, 0)
        assertEquals(0f to 0f, clampZoomOffset(250f, -180f, boxW, boxH, 1.0f, screenW, screenH))
        assertEquals(0f to 0f, clampZoomOffset(250f, -180f, boxW, boxH, 1.01f, screenW, screenH))

        // Invalid dimensions / non-finite values reset to (0, 0)
        assertEquals(0f to 0f, clampZoomOffset(Float.NaN, 10f, boxW, boxH, 2f, screenW, screenH))
        assertEquals(0f to 0f, clampZoomOffset(10f, 10f, 0f, boxH, 2f, screenW, screenH))

        // 2x on portrait box: horizontal max = (2000 - 1000) / 2 = 500, vertical = 0 (since 1125 < 2000)
        val (x2Pos, y2Pos) = clampZoomOffset(9999f, 9999f, boxW, boxH, 2f, screenW, screenH)
        assertEquals(500f, x2Pos, 0.01f)
        assertEquals(0f, y2Pos, 0.01f)
        val (x2Neg, y2Neg) = clampZoomOffset(-9999f, -9999f, boxW, boxH, 2f, screenW, screenH)
        assertEquals(-500f, x2Neg, 0.01f)
        assertEquals(0f, y2Neg, 0.01f)

        // 4x on portrait box: horizontal max = (4000 - 1000) / 2 = 1500, vertical max = (2250 - 2000) / 2 = 125
        val (x4Pos, y4Pos) = clampZoomOffset(5000f, 5000f, boxW, boxH, 4f, screenW, screenH)
        assertEquals(1500f, x4Pos, 0.01f)
        assertEquals(125f, y4Pos, 0.01f)
        val (x4Neg, y4Neg) = clampZoomOffset(-5000f, -5000f, boxW, boxH, 4f, screenW, screenH)
        assertEquals(-1500f, x4Neg, 0.01f)
        assertEquals(-125f, y4Neg, 0.01f)
    }

    @Test
    fun serializerFlushesMoveBeforeClickAndPreservesFractionalRemainder() = runBlocking {
        val events = mutableListOf<String>()
        val clickDone = CompletableDeferred<Unit>()
        val secondMoveDone = CompletableDeferred<Unit>()
        var moveCount = 0

        val serializer = RemoteActionSerializer(
            scope = this,
            moveFlushIntervalMs = 40L,
            onMoveFlush = { dx, dy ->
                events += "move($dx,$dy)"
                moveCount++
                if (moveCount == 2) secondMoveDone.complete(Unit)
            },
        )

        serializer.addMoveDelta(12.6f, -7.4f)
        serializer.enqueue(onSuccess = { clickDone.complete(Unit) }) {
            events += "click"
        }

        clickDone.await()
        assertEquals(listOf("move(12,-7)", "click"), events)

        // Residual (0.6, -0.4) + (0.5, -0.7) = (1.1, -1.1) -> flushes (1, -1)
        serializer.addMoveDelta(0.5f, -0.7f)
        secondMoveDone.await()
        assertEquals(listOf("move(12,-7)", "click", "move(1,-1)"), events)
    }

    @Test
    fun serializerExecutesActionsStrictlyInFifoOrder() = runBlocking {
        val events = mutableListOf<String>()
        val allDone = CompletableDeferred<Unit>()

        val serializer = RemoteActionSerializer(
            scope = this,
            moveFlushIntervalMs = 40L,
            onMoveFlush = { dx, dy -> events += "move($dx,$dy)" },
        )

        serializer.enqueue {
            events += "start-1"
            delay(30)
            events += "end-1"
        }
        serializer.enqueue {
            events += "start-2"
            events += "end-2"
        }
        serializer.enqueue(onSuccess = { allDone.complete(Unit) }) {
            events += "start-3"
            events += "end-3"
        }

        allDone.await()
        assertEquals(
            listOf("start-1", "end-1", "start-2", "end-2", "start-3", "end-3"),
            events,
        )
    }

    @Test
    fun serializerClearPendingDropsQueuedActionsAndResidualMove() = runBlocking {
        val events = mutableListOf<String>()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val firstDone = CompletableDeferred<Unit>()
        val finalDone = CompletableDeferred<Unit>()

        val serializer = RemoteActionSerializer(
            scope = this,
            moveFlushIntervalMs = 40L,
            onMoveFlush = { dx, dy -> events += "move($dx,$dy)" },
        )

        serializer.enqueue(onSuccess = { firstDone.complete(Unit) }) {
            events += "action-1"
            firstStarted.complete(Unit)
            releaseFirst.await()
        }

        firstStarted.await()
        // Queue a pending move and action while action-1 is suspended in flight
        serializer.addMoveDelta(15.4f, -9.2f)
        serializer.enqueue { events += "dropped-action" }

        serializer.clearPending()
        releaseFirst.complete(Unit)
        firstDone.await()

        // Enqueue a fresh stop command; neither pending move nor dropped-action should run
        serializer.enqueue(onSuccess = { finalDone.complete(Unit) }) {
            events += "stop"
        }
        finalDone.await()

        assertEquals(listOf("action-1", "stop"), events)
    }
}
