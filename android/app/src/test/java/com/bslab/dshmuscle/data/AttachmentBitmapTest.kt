package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class AttachmentBitmapTest {

    @Test
    fun targetSizePreservesSmallImagesAndBoundsLargeOnes() {
        assertEquals(800 to 600, AttachmentBitmap.targetSize(800, 600, 1600))
        assertEquals(1600 to 1200, AttachmentBitmap.targetSize(3200, 2400, 1600))
        assertEquals(800 to 1600, AttachmentBitmap.targetSize(2000, 4000, 1600))
        assertEquals(1 to 1600, AttachmentBitmap.targetSize(1, 5000, 1600))
    }

    @Test
    fun calculateInSampleSizeUsesPowerOfTwoBounding() {
        assertEquals(1, AttachmentBitmap.calculateInSampleSize(1200, 900, 1600))
        assertEquals(1, AttachmentBitmap.calculateInSampleSize(3200, 2400, 1600))
        assertEquals(2, AttachmentBitmap.calculateInSampleSize(4000, 3000, 1600))
        assertEquals(4, AttachmentBitmap.calculateInSampleSize(8000, 6000, 1600))
    }

    @Test
    fun invalidDimensionsAndMaxEdgeThrow() {
        val cases = listOf(
            Triple(0, 100, 1600),
            Triple(100, -1, 1600),
            Triple(100, 100, 0),
            Triple(100, 100, -10),
        )
        for ((w, h, edge) in cases) {
            try {
                AttachmentBitmap.targetSize(w, h, edge)
                fail("expected IllegalArgumentException for targetSize($w, $h, $edge)")
            } catch (_: IllegalArgumentException) {
                // ok
            }
            try {
                AttachmentBitmap.calculateInSampleSize(w, h, edge)
                fail("expected IllegalArgumentException for calculateInSampleSize($w, $h, $edge)")
            } catch (_: IllegalArgumentException) {
                // ok
            }
        }
    }
}
