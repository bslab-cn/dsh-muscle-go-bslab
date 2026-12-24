package com.bslab.dshmuscle.data

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Records canonical 16 kHz mono 16-bit PCM WAV audio in memory for DSH's
 * `speech/transcribe` endpoint (capped at 120 seconds / ~3.84 MB).
 */
class VoiceRecorder {
    private val recording = AtomicBoolean(false)
    private val delivered = AtomicBoolean(false)
    @Volatile private var cancelled = false
    @Volatile private var autoStopDelivered = false
    @Volatile var lastRecordingWasAllZeroSilence: Boolean = false
        private set
    private var worker: Thread? = null
    private var pcmOut: ByteArrayOutputStream? = null
    private var recordStartMs: Long = 0L

    val isRecording: Boolean get() = recording.get()

    fun didAutoStopDeliver(): Boolean = !cancelled && autoStopDelivered

    @SuppressLint("MissingPermission")
    fun start(onAutoStop: ((ByteArray) -> Unit)? = null) {
        if (!recording.compareAndSet(false, true)) return
        cancelled = false
        autoStopDelivered = false
        lastRecordingWasAllZeroSilence = false
        delivered.set(false)
        val sampleRate = 16_000
        var audioRecord: AudioRecord? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(4096)

            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2,
            )
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("无法初始化麦克风录音")
            }

            val out = ByteArrayOutputStream(64 * 1024)
            pcmOut = out
            recordStartMs = System.currentTimeMillis()
            audioRecord.startRecording()

            val activeRecord = audioRecord
            val maxPcmBytes = sampleRate * 2 * 115 // 115s safety margin under 4 MB WAV cap
            worker = Thread({
                val buf = ByteArray(minBuf)
                var hitCap = false
                try {
                    while (recording.get()) {
                        val n = activeRecord.read(buf, 0, buf.size)
                        if (n > 0) {
                            synchronized(out) {
                                out.write(buf, 0, n)
                                if (out.size() >= maxPcmBytes) {
                                    hitCap = true
                                    recording.set(false)
                                }
                            }
                        } else if (n < 0) {
                            break
                        }
                    }
                } finally {
                    runCatching { activeRecord.stop() }
                    runCatching { activeRecord.release() }
                    if (!cancelled && hitCap && onAutoStop != null && delivered.compareAndSet(false, true)) {
                        recordStartMs = 0L
                        val pcm = synchronized(out) { out.toByteArray() }
                        if (pcm.size >= 3200) {
                            autoStopDelivered = true
                            onAutoStop(wrapWav(pcm, sampleRate))
                        }
                    }
                }
            }, "dsh-voice-recorder").apply { start() }
        } catch (e: Throwable) {
            recording.set(false)
            cancelled = true
            delivered.set(true)
            recordStartMs = 0L
            pcmOut = null
            runCatching { audioRecord?.release() }
            throw e
        }
    }

    fun elapsedSeconds(): Int {
        if (!recording.get() || recordStartMs <= 0L) return 0
        return ((System.currentTimeMillis() - recordStartMs) / 1000L).toInt().coerceAtLeast(0)
    }

    fun stopAndBuildWav(): ByteArray? {
        recording.set(false)
        runCatching { worker?.join(1500) }
        worker = null
        val out = pcmOut
        pcmOut = null
        recordStartMs = 0L
        if (cancelled || out == null || !delivered.compareAndSet(false, true)) return null
        val pcm = synchronized(out) { out.toByteArray() }
        if (pcm.size < 3200) return null // < 0.1s
        lastRecordingWasAllZeroSilence = isAllZeroPcm(pcm)
        return wrapWav(pcm, 16_000)
    }

    companion object {
        /** 检测是否为纯数字静音（Android 后台麦克风权限受限或被硬件静音时 AudioRecord 会持续输出全 0）。 */
        fun isAllZeroPcm(pcm: ByteArray): Boolean {
            if (pcm.isEmpty()) return true
            for (b in pcm) {
                if (b.toInt() != 0) return false
            }
            return true
        }
    }

    fun cancel() {
        cancelled = true
        autoStopDelivered = false
        delivered.set(true)
        recording.set(false)
        recordStartMs = 0L
        runCatching { worker?.join(800) }
        worker = null
        pcmOut = null
    }

    private fun wrapWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val dataSize = pcm.size
        val chunkSize = 36 + dataSize
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM fmt chunk size
            putShort(1) // PCM format
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        return header + pcm
    }
}
