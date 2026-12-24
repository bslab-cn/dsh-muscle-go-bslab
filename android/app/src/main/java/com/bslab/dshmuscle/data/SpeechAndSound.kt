package com.bslab.dshmuscle.data

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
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
 * 支持车机/蓝牙音频焦点瞬时压音（AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK）与可调语速，
 * 不增加任何模型或音频资源体积，保持应用 6 MB 级轻量化。
 */
class SpeechAndSound(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeak: PendingUtterance? = null
    private var activeOnDone: (() -> Unit)? = null
    private val _speakingKey = MutableStateFlow<String?>(null)
    val speakingKey: StateFlow<String?> = _speakingKey

    @Volatile
    var soundEnabled: Boolean = true

    @Volatile
    var speechRate: Float = DEFAULT_SPEECH_RATE
        set(value) {
            val clamped = value.coerceIn(0.8f, 1.6f)
            field = clamped
            runCatching { tts?.setSpeechRate(clamped) }
        }

    private data class PendingUtterance(
        val key: String,
        val text: String,
        val onDone: (() -> Unit)?,
        val onError: (String) -> Unit,
    )

    fun toggleSpeak(key: String, rawMarkdown: String, onError: (String) -> Unit = {}) {
        if (_speakingKey.value == key) {
            stopSpeaking()
            return
        }
        speakDirect(key, rawMarkdown, sanitize = true, onDone = null, onError = onError)
    }

    /** 直接播报文本（若正在播报其他内容会自动打断切换，适合开车语音简报与审批播报）。 */
    fun speakDirect(
        key: String,
        text: String,
        sanitize: Boolean = true,
        onDone: (() -> Unit)? = null,
        onError: (String) -> Unit = {},
    ) {
        val clean = if (sanitize) sanitizeForSpeech(text) else text.replace(MULTI_SPACE_REGEX, " ").trim()
        if (clean.isBlank()) {
            onError("这条回复没有可朗读的文字内容")
            return
        }
        _speakingKey.value = key
        activeOnDone = onDone
        if (tts == null) {
            pendingSpeak = PendingUtterance(key, clean, onDone, onError)
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts ?: return@TextToSpeech
                    val zh = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
                    if (zh == TextToSpeech.LANG_MISSING_DATA || zh == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.setLanguage(Locale.getDefault())
                    }
                    runCatching {
                        engine.setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        )
                    }
                    engine.setSpeechRate(speechRate)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit
                        override fun onDone(utteranceId: String?) {
                            if (_speakingKey.value == utteranceId) {
                                _speakingKey.value = null
                                abandonDuckFocus()
                                val cb = activeOnDone
                                activeOnDone = null
                                cb?.invoke()
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            if (_speakingKey.value == utteranceId) {
                                _speakingKey.value = null
                                abandonDuckFocus()
                                activeOnDone = null
                            }
                        }
                    })
                    ttsReady = true
                    pendingSpeak?.let { pending ->
                        pendingSpeak = null
                        activeOnDone = pending.onDone
                        speakNow(pending.key, pending.text)
                    }
                } else {
                    ttsReady = false
                    val errCb = pendingSpeak?.onError ?: onError
                    pendingSpeak = null
                    activeOnDone = null
                    _speakingKey.value = null
                    abandonDuckFocus()
                    errCb("当前设备未启用系统语音朗读引擎")
                }
            }
        } else if (ttsReady) {
            speakNow(key, clean)
        } else {
            pendingSpeak = PendingUtterance(key, clean, onDone, onError)
        }
    }

    private fun requestDuckFocus() {
        val am = audioManager ?: return
        if (hasAudioFocus) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setWillPauseWhenDucked(false)
                .build()
                .also { focusRequest = it }
            val granted = runCatching { am.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            hasAudioFocus = granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            val granted = runCatching {
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            hasAudioFocus = granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    private fun abandonDuckFocus() {
        val am = audioManager ?: return
        if (!hasAudioFocus) return
        hasAudioFocus = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
        } else {
            @Suppress("DEPRECATION")
            runCatching { am.abandonAudioFocus(null) }
        }
    }

    private fun speakNow(key: String, text: String) {
        val engine = tts ?: return
        engine.stop()
        engine.setSpeechRate(speechRate)
        requestDuckFocus()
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
        activeOnDone = null
        _speakingKey.value = null
        runCatching { tts?.stop() }
        abandonDuckFocus()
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
            .replace(SHA_REGEX, "")
            .replace(MD_SYMBOL_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

    companion object {
        const val DEFAULT_SPEECH_RATE = 1.12f
        val SPEECH_RATE_OPTIONS = listOf(1.0f, 1.15f, 1.3f)

        private val CODE_BLOCK_REGEX = Regex("```[\\s\\S]*?```")
        private val LINK_REGEX = Regex("""!?\[([^\]]+)]\([^)]+\)""")
        private val URL_REGEX = Regex("""https?://\S+""")
        private val SHA_REGEX = Regex("""\b[0-9a-fA-F]{24,64}\b""")
        private val MD_SYMBOL_REGEX = Regex("[#*`>|_~\\[\\]]+")
        private val MULTI_SPACE_REGEX = Regex("\\s{2,}")
    }
}
