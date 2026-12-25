package com.bslab.dshmuscle.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRecorderTest {

    @Test
    fun buildWavFromPcmWritesCanonicalHeaderAndExactPayload() {
        val backing = ByteArray(256) { i -> ((i * 37) and 0xFF).toByte() }
        val pcmLen = 128
        val sampleRate = 16_000

        val wav = buildWavFromPcm(backing, pcmLength = pcmLen, sampleRate = sampleRate)
        assertEquals(44 + pcmLen, wav.size)

        val header = ByteBuffer.wrap(wav, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + pcmLen, header.getInt(4))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals(16, header.getInt(16))
        assertEquals(1.toShort(), header.getShort(20)) // PCM format
        assertEquals(1.toShort(), header.getShort(22)) // mono
        assertEquals(16_000, header.getInt(24))
        assertEquals(32_000, header.getInt(28)) // byteRate = 16000 * 1 * 16 / 8
        assertEquals(2.toShort(), header.getShort(32)) // blockAlign = 1 * 16 / 8
        assertEquals(16.toShort(), header.getShort(34)) // bitsPerSample
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(pcmLen, header.getInt(40))

        val expectedPayload = backing.copyOfRange(0, pcmLen)
        val actualPayload = wav.copyOfRange(44, wav.size)
        assertArrayEquals(expectedPayload, actualPayload)
    }

    @Test
    fun silenceDetectionRespectsRangesAndNonZeroSamples() {
        val zeros = ByteArray(64)
        assertTrue(isAllZeroPcmRange(zeros))
        assertTrue(isAllZeroPcmRange(zeros, 0, 0))
        assertTrue(VoiceRecorder.isAllZeroPcm(ByteArray(0)))
        assertTrue(VoiceRecorder.isAllZeroPcm(zeros))

        val mixed = ByteArray(64)
        mixed[40] = 5
        assertTrue(isAllZeroPcmRange(mixed, 0, 40))
        assertFalse(isAllZeroPcmRange(mixed, 0, 41))
        assertFalse(isAllZeroPcmRange(mixed, 40, 10))
        assertTrue(isAllZeroPcmRange(mixed, 41, 23))
        assertFalse(VoiceRecorder.isAllZeroPcm(mixed))
    }
}
