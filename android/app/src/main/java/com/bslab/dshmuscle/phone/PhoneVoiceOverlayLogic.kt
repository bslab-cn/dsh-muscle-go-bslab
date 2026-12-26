package com.bslab.dshmuscle.phone

import kotlin.math.abs

/** 悬浮语音球当前阶段。 */
enum class VoiceOrbPhase { IDLE, RECORDING, CANCEL_READY, TRANSCRIBING, DISPATCHED, RESULT, ERROR }

/** 把口述内容整理成发给电脑端 AI 的明确指令。 */
object PhoneVoiceCommandFormatter {
    private const val OWN_PACKAGE = "com.bslab.dshmuscle"

    fun formatForAi(spokenText: String, foregroundPackage: String?): String {
        val trimmed = spokenText.trim()
        if (trimmed.isEmpty()) return ""
        val base = "[手机语音控机] 请用最简步骤直接通过 phone MCP（phone_act 默认已附带操作后界面树，无需额外 phone_observe）操作我的手机完成：$trimmed"
        val pkg = foregroundPackage?.trim().orEmpty()
        return if (pkg.isNotEmpty() && pkg != OWN_PACKAGE) "$base（当前前台应用：$pkg）" else base
    }
}

/** 触摸手势在松手 / 移动时的归类。 */
enum class OverlayGesture { TAP, DRAG, HOLD_RECORD, CANCEL }

/** 悬浮球展示形态：收起圆球 / 展开状态胶囊（可带急停按钮）。 */
data class OverlayPill(
    val expanded: Boolean,
    val text: String,
    val showEmergencyStop: Boolean,
)

object OverlayGestureState {
    const val HOLD_THRESHOLD_MS = 180L

    /** 手指是否已移出点按范围（超过 touchSlop）。 */
    fun movedBeyondSlop(dx: Float, dy: Float, touchSlopPx: Float): Boolean =
        abs(dx) > touchSlopPx || abs(dy) > touchSlopPx

    /** 录音期间上滑超过阈值即进入「松开取消」。deltaY 为 当前Y - 按下Y（上滑为负）。 */
    fun shouldCancelVoice(deltaY: Float, cancelThresholdPx: Float): Boolean = -deltaY > cancelThresholdPx

    /** 是否应由长按转入录音：按住时长够、尚未被拖动、且未已开始录音。 */
    fun shouldStartRecording(heldMs: Long, dragging: Boolean, alreadyRecording: Boolean): Boolean =
        !dragging && !alreadyRecording && heldMs >= HOLD_THRESHOLD_MS

    /** 松手时的最终手势判定。 */
    fun classifyRelease(
        recording: Boolean,
        deltaY: Float,
        cancelThresholdPx: Float,
        dragging: Boolean,
    ): OverlayGesture = when {
        recording -> if (shouldCancelVoice(deltaY, cancelThresholdPx)) OverlayGesture.CANCEL else OverlayGesture.HOLD_RECORD
        dragging -> OverlayGesture.DRAG
        else -> OverlayGesture.TAP
    }

    /** 松手后吸附到左/右边缘的 X 坐标（窗口左上角坐标）。 */
    fun snapEdgeX(centerX: Int, screenWidth: Int, viewWidth: Int, marginPx: Int): Int {
        val maxX = (screenWidth - viewWidth - marginPx).coerceAtLeast(marginPx)
        return if (centerX < screenWidth / 2) marginPx else maxX
    }

    /** 把 Y 限制在屏幕可见范围内。 */
    fun clampY(y: Int, screenHeight: Int, viewHeight: Int, marginPx: Int): Int {
        val maxY = (screenHeight - viewHeight - marginPx).coerceAtLeast(marginPx)
        return y.coerceIn(marginPx, maxY)
    }

    fun pillFor(status: PhoneControlStatus, phase: VoiceOrbPhase, currentAction: String, hint: String = ""): OverlayPill {
        val actionText = currentAction.trim()
        return when (phase) {
            VoiceOrbPhase.RECORDING -> OverlayPill(true, "松开发送 · 上滑取消", false)
            VoiceOrbPhase.CANCEL_READY -> OverlayPill(true, "松开取消", false)
            VoiceOrbPhase.TRANSCRIBING -> OverlayPill(true, "识别中…", false)
            VoiceOrbPhase.DISPATCHED -> OverlayPill(true, hint.ifBlank { "已派发" }, status == PhoneControlStatus.RUNNING)
            VoiceOrbPhase.RESULT -> OverlayPill(true, hint.ifBlank { "已完成" }, false)
            VoiceOrbPhase.ERROR -> OverlayPill(true, hint.ifBlank { "出错了" }, status == PhoneControlStatus.RUNNING)
            VoiceOrbPhase.IDLE ->
                if (status == PhoneControlStatus.RUNNING) {
                    OverlayPill(true, if (actionText.isEmpty()) "AI 控机 · 执行中…" else "AI 控机 · $actionText", true)
                } else {
                    OverlayPill(false, "", false)
                }
        }
    }
}
