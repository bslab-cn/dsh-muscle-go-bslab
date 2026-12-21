package com.bslab.dshmuscle.ui

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Crisp four-tier linear motor haptic engine.
 * Uses direct Vibrator/VibrationEffect short high-definition pulses so tactile feedback
 * feels crisp and unmistakable across all Android OEM linear motors (never weak or mushy).
 */
class Haptics(private val view: View, private val enabled: Boolean) {
    private val flags = HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
    private val vibrator: Vibrator? by lazy {
        val ctx = view.context
        if (Build.VERSION.SDK_INT >= 31) {
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    /** Crisp detent for tabs, switches, chips, and fold/expand toggles. */
    fun tick() = vibrate(
        durationMs = 12L,
        amplitude = 140,
        predefined = if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_CLICK else -1,
        fallbackConst = HapticFeedbackConstants.CONTEXT_CLICK,
    )

    /** Solid tactile click for primary actions like send, sync, and start session. */
    fun click() = vibrate(
        durationMs = 20L,
        amplitude = 215,
        predefined = if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_HEAVY_CLICK else -1,
        fallbackConst = HapticFeedbackConstants.CONTEXT_CLICK,
    )

    /** Satisfying double-tap pulse for approvals, theme sync, and toggle confirmation. */
    fun confirm(force: Boolean = false) = vibrateWave(
        timings = longArrayOf(0L, 15L, 38L, 22L),
        amplitudes = intArrayOf(0, 175, 0, 240),
        predefined = if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_DOUBLE_CLICK else -1,
        fallbackConst = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK,
        force = force,
    )

    /** Distinct warning thump for stops, rejections, and destructive confirms. */
    fun reject() = vibrateWave(
        timings = longArrayOf(0L, 26L, 36L, 32L),
        amplitudes = intArrayOf(0, 225, 0, 255),
        predefined = if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_HEAVY_CLICK else -1,
        fallbackConst = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS,
    )

    private fun vibrate(
        durationMs: Long,
        amplitude: Int,
        predefined: Int,
        fallbackConst: Int,
        force: Boolean = false,
    ) {
        if (!enabled && !force) return
        val v = vibrator
        if (v != null && v.hasVibrator()) {
            val done = runCatching {
                val effect = if (Build.VERSION.SDK_INT >= 26 && v.hasAmplitudeControl()) {
                    VibrationEffect.createOneShot(durationMs, amplitude.coerceIn(1, 255))
                } else if (Build.VERSION.SDK_INT >= 29 && predefined >= 0) {
                    VibrationEffect.createPredefined(predefined)
                } else if (Build.VERSION.SDK_INT >= 26) {
                    VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
                } else null
                if (effect != null) {
                    v.vibrate(effect)
                    true
                } else false
            }.getOrDefault(false)
            if (done) return
        }
        runCatching { view.performHapticFeedback(fallbackConst, flags) }
    }

    private fun vibrateWave(
        timings: LongArray,
        amplitudes: IntArray,
        predefined: Int,
        fallbackConst: Int,
        force: Boolean = false,
    ) {
        if (!enabled && !force) return
        val v = vibrator
        if (v != null && v.hasVibrator()) {
            val done = runCatching {
                val effect = if (Build.VERSION.SDK_INT >= 26 && v.hasAmplitudeControl()) {
                    VibrationEffect.createWaveform(timings, amplitudes, -1)
                } else if (Build.VERSION.SDK_INT >= 29 && predefined >= 0) {
                    VibrationEffect.createPredefined(predefined)
                } else if (Build.VERSION.SDK_INT >= 26) {
                    VibrationEffect.createWaveform(timings, -1)
                } else null
                if (effect != null) {
                    v.vibrate(effect)
                    true
                } else false
            }.getOrDefault(false)
            if (done) return
        }
        runCatching { view.performHapticFeedback(fallbackConst, flags) }
    }
}

val LocalHaptics = staticCompositionLocalOf<Haptics?> { null }
