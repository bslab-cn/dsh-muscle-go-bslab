package com.bslab.dshmuscle.data

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

enum class SoundCue {
    Done,
    Approval,
    Error,
}

/**
 * 零外部依赖的原生语音朗读器（Android TextToSpeech）与轻提示音效（ToneGenerator）。
 * 不增加任何模型或音频资源体积，保持应用 6 MB 级轻量化。
 */
class SpeechAndSound(context: Context) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeak: Pair<String, String>? = null
    private val _speakingKey = MutableStateFlow<String?>(null)
    val speakingKey: StateFlow<String?> = _speakingKey

    @Volatile
    var soundEnabled: Boolean = true

    fun toggleSpeak(key: String, rawMarkdown: String, onError: (String) -> Unit = {}) {
        if (_speakingKey.value == key) {
            stopSpeaking()
            return
        }
        val clean = sanitizeForSpeech(rawMarkdown)
        if (clean.isBlank()) {
            onError("这条回复没有可朗读的文字内容")
            return
        }
        _speakingKey.value = key
        if (tts == null) {
            pendingSpeak = key to clean
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts ?: return@TextToSpeech
                    val zh = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
                    if (zh == TextToSpeech.LANG_MISSING_DATA || zh == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.setLanguage(Locale.getDefault())
                    }
                    engine.setSpeechRate(1.06f)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit
                        override fun onDone(utteranceId: String?) {
                            if (_speakingKey.value == utteranceId) _speakingKey.value = null
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            if (_speakingKey.value == utteranceId) _speakingKey.value = null
                        }
                    })
                    ttsReady = true
                    pendingSpeak?.let { (k, text) ->
                        pendingSpeak = null
                        speakNow(k, text)
                    }
                } else {
                    ttsReady = false
                    pendingSpeak = null
                    _speakingKey.value = null
                    onError("当前设备未启用系统语音朗读引擎")
                }
            }
        } else if (ttsReady) {
            speakNow(key, clean)
        } else {
            pendingSpeak = key to clean
        }
    }

    private fun speakNow(key: String, text: String) {
        val engine = tts ?: return
        engine.stop()
        // Android TTS 单次限长 4000 字，按段切分排队朗读
        val chunks = text.chunked(1800)
        chunks.forEachIndexed { idx, part ->
            val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val uid = if (idx == chunks.lastIndex) key else "${key}_$idx"
            engine.speak(part, mode, null, uid)
        }
    }

    fun stopSpeaking() {
        pendingSpeak = null
        _speakingKey.value = null
        runCatching { tts?.stop() }
    }

    fun playCue(cue: SoundCue) {
        if (!soundEnabled) return
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 55)
            val (tone, ms) = when (cue) {
                SoundCue.Done -> ToneGenerator.TONE_PROP_ACK to 110
                SoundCue.Approval -> ToneGenerator.TONE_PROP_BEEP2 to 180
                SoundCue.Error -> ToneGenerator.TONE_PROP_NACK to 160
            }
            tg.startTone(tone, ms)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                runCatching { tg.release() }
            }, (ms + 120).toLong())
        }
    }

    fun release() {
        stopSpeaking()
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
    }

    private fun sanitizeForSpeech(raw: String): String =
        raw.replace(CODE_BLOCK_REGEX, "（此处为代码片段）")
            .replace(LINK_REGEX, "$1")
            .replace(URL_REGEX, "")
            .replace(MD_SYMBOL_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

    private companion object {
        val CODE_BLOCK_REGEX = Regex("```[\\s\\S]*?```")
        val LINK_REGEX = Regex("""!?\[([^\]]+)]\([^)]+\)""")
        val URL_REGEX = Regex("""https?://\S+""")
        val MD_SYMBOL_REGEX = Regex("[#*`>|_~\\[\\]]+")
        val MULTI_SPACE_REGEX = Regex("\\s{2,}")
    }
}
