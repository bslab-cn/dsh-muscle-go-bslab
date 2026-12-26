package com.bslab.dshmuscle.data

/**
 * Pure Kotlin state evaluator for dynamic lock-screen / remote interaction keep-awake policy.
 *
 * Keeps the screen awake only while actively recording/transcribing, while AI is generating,
 * or within a 45-second reading/thinking grace window after the last remote key press,
 * screen wake, or AI completion. Immediately drops keep-awake on [onScreenOff] so pressing
 * the power button always sleeps cleanly.
 */
data class KeepAwakeSnapshot(
    val keepScreenOn: Boolean,
    val remainingMs: Long,
)

class SmartKeepAwakePolicy(
    private val idleWindowMs: Long = KEEP_AWAKE_IDLE_WINDOW_MS,
) {
    private var lastActivityMs: Long = Long.MIN_VALUE
    private var lastChatRunning: Boolean = false
    private var screenOff: Boolean = false

    fun onScreenOff() {
        screenOff = true
        lastActivityMs = Long.MIN_VALUE
    }

    fun onScreenOn(nowMs: Long) {
        screenOff = false
        lastActivityMs = nowMs
    }

    fun onRemoteKey(nowMs: Long) {
        if (!screenOff) {
            lastActivityMs = nowMs
        }
    }

    fun onChatRunningChanged(running: Boolean, nowMs: Long) {
        if (lastChatRunning && !running && !screenOff) {
            lastActivityMs = nowMs
        }
        lastChatRunning = running
    }

    fun evaluate(
        nowMs: Long,
        isRecording: Boolean,
        isTranscribing: Boolean,
        isChatRunning: Boolean,
    ): KeepAwakeSnapshot {
        if (screenOff) {
            return KeepAwakeSnapshot(keepScreenOn = false, remainingMs = 0L)
        }
        if (isRecording || isTranscribing || isChatRunning) {
            return KeepAwakeSnapshot(keepScreenOn = true, remainingMs = idleWindowMs)
        }
        if (lastActivityMs == Long.MIN_VALUE) {
            return KeepAwakeSnapshot(keepScreenOn = false, remainingMs = 0L)
        }
        val elapsed = nowMs - lastActivityMs
        if (elapsed in 0L until idleWindowMs) {
            return KeepAwakeSnapshot(keepScreenOn = true, remainingMs = idleWindowMs - elapsed)
        }
        return KeepAwakeSnapshot(keepScreenOn = false, remainingMs = 0L)
    }

    companion object {
        const val KEEP_AWAKE_IDLE_WINDOW_MS = 45_000L
    }
}
