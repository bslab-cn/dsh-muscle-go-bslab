package com.bslab.dshmuscle.data

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/** 检测指定字节区间是否为纯数字静音。 */
internal fun isAllZeroPcmRange(buf: ByteArray, offset: Int = 0, length: Int = buf.size - offset): Boolean {
    if (length <= 0) return true
    val start = offset.coerceAtLeast(0)
    val end = (offset + length).coerceAtMost(buf.size)
    if (start >= end) return true
    for (i in start until end) {
        if (buf[i].toInt() != 0) return false
    }
    return true
}

/** 写入 44 字节小端 RIFF/WAVE 头（16-bit 单声道 PCM）。 */
internal fun writeWavHeader(dest: ByteArray, dataSize: Int, sampleRate: Int = 16_000) {
    val channels = 1
    val bitsPerSample = 16
    val byteRate = sampleRate * channels * bitsPerSample / 8
    val blockAlign = channels * bitsPerSample / 8
    val chunkSize = 36 + dataSize
    ByteBuffer.wrap(dest, 0, 44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put('R'.code.toByte())
        put('I'.code.toByte())
        put('F'.code.toByte())
        put('F'.code.toByte())
        putInt(chunkSize)
        put('W'.code.toByte())
        put('A'.code.toByte())
        put('V'.code.toByte())
        put('E'.code.toByte())
        put('f'.code.toByte())
        put('m'.code.toByte())
        put('t'.code.toByte())
        put(' '.code.toByte())
        putInt(16) // PCM fmt chunk size
        putShort(1) // PCM format
        putShort(channels.toShort())
        putInt(sampleRate)
        putInt(byteRate)
        putShort(blockAlign.toShort())
        putShort(bitsPerSample.toShort())
        put('d'.code.toByte())
        put('a'.code.toByte())
        put('t'.code.toByte())
        put('a'.code.toByte())
        putInt(dataSize)
    }
}

/** 单次分配目标 WAV 数组并直接拷贝 PCM 区间，避免双倍大数组峰值。 */
internal fun buildWavFromPcm(
    pcm: ByteArray,
    pcmLength: Int = pcm.size,
    sampleRate: Int = 16_000,
): ByteArray {
    val safeLen = pcmLength.coerceIn(0, pcm.size)
    val wav = ByteArray(44 + safeLen)
    writeWavHeader(wav, safeLen, sampleRate)
    if (safeLen > 0) {
        System.arraycopy(pcm, 0, wav, 44, safeLen)
    }
    return wav
}

/**
 * Records canonical 16 kHz mono 16-bit PCM WAV audio in memory for DSH's
 * `speech/transcribe` endpoint (capped at 120 seconds / ~3.84 MB).
 */
class VoiceRecorder {
    private class PcmBuffer(initialCapacity: Int) : ByteArrayOutputStream(initialCapacity) {
        fun pcmSize(): Int = count

        fun isAllZero(): Boolean = isAllZeroPcmRange(buf, 0, count)

        fun toWavByteArray(sampleRate: Int): ByteArray = buildWavFromPcm(buf, count, sampleRate)
    }

    private val recording = AtomicBoolean(false)
    private val delivered = AtomicBoolean(false)
    @Volatile private var cancelled = false
    @Volatile private var autoStopDelivered = false
    @Volatile var lastRecordingWasAllZeroSilence: Boolean = false
        private set
    private var worker: Thread? = null
    private var pcmOut: PcmBuffer? = null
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

            val out = PcmBuffer(64 * 1024)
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
                                if (out.pcmSize() >= maxPcmBytes) {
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
                        val wav = synchronized(out) {
                            if (out.pcmSize() >= 3200) {
                                lastRecordingWasAllZeroSilence = out.isAllZero()
                                out.toWavByteArray(sampleRate)
                            } else {
                                null
                            }
                        }
                        if (wav != null) {
                            autoStopDelivered = true
                            onAutoStop(wav)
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
        return synchronized(out) {
            if (out.pcmSize() < 3200) {
                null // < 0.1s
            } else {
                lastRecordingWasAllZeroSilence = out.isAllZero()
                out.toWavByteArray(16_000)
            }
        }
    }

    companion object {
        /** 检测是否为纯数字静音（Android 后台麦克风权限受限或被硬件静音时 AudioRecord 会持续输出全 0）。 */
        fun isAllZeroPcm(pcm: ByteArray): Boolean = isAllZeroPcmRange(pcm)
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
}
