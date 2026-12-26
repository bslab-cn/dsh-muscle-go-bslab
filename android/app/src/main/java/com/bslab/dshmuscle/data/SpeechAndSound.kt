package com.bslab.dshmuscle.data

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

enum class SoundCue {
    Done,
    Approval,
    Error,
    RemoteStart,
    RemoteStop,
}

/**
 * 纯 Kotlin 线程安全 TTS 会话状态机（零 Android 依赖）。
 * 每次播报分配单调递增序号与专属 utteranceId 前缀（`u_<seq>_`），
 * 防止同 key 快速重播时旧播报晚到回调误杀新播报，也保证多段播报任一分片
 * 报错或被系统打断时立即释放状态与音频焦点。
 */
internal class TtsUtteranceTracker {
    data class TtsSession(
        val seq: Long,
        val key: String,
        val prefix: String,
        val utteranceIds: List<String>,
        val finalUtteranceId: String,
    )

    data class CompletionAction(
        val seq: Long,
        val key: String,
        val releaseFocus: Boolean,
        val onDone: (() -> Unit)?,
    )

    data class TerminationAction(
        val seq: Long,
        val key: String,
        val releaseFocus: Boolean,
    )

    data class PendingRequest(
        val seq: Long,
        val key: String,
        val text: String,
        val onDone: (() -> Unit)?,
        val onError: (String) -> Unit,
    )

    private data class ActiveSession(
        val seq: Long,
        val key: String,
        val prefix: String,
        val finalUtteranceId: String,
        val onDone: (() -> Unit)?,
    )

    private val lock = Any()
    private var nextSeq: Long = 0L
    private var active: ActiveSession? = null
    private var pending: PendingRequest? = null

    fun startSession(key: String, chunkCount: Int, onDone: (() -> Unit)? = null): TtsSession {
        require(chunkCount > 0) { "chunkCount must be > 0" }
        synchronized(lock) {
            val seq = ++nextSeq
            val prefix = "u_${seq}_"
            val ids = List(chunkCount) { index -> "$prefix$index" }
            val finalId = ids.last()
            pending = null
            active = ActiveSession(
                seq = seq,
                key = key,
                prefix = prefix,
                finalUtteranceId = finalId,
                onDone = onDone,
            )
            return TtsSession(
                seq = seq,
                key = key,
                prefix = prefix,
                utteranceIds = ids,
                finalUtteranceId = finalId,
            )
        }
    }

    fun queuePending(
        key: String,
        text: String,
        onDone: (() -> Unit)? = null,
        onError: (String) -> Unit = {},
    ): PendingRequest {
        synchronized(lock) {
            val seq = ++nextSeq
            active = null
            val request = PendingRequest(
                seq = seq,
                key = key,
                text = text,
                onDone = onDone,
                onError = onError,
            )
            pending = request
            return request
        }
    }

    fun consumePending(): PendingRequest? = synchronized(lock) {
        val current = pending
        pending = null
        current
    }

    fun currentSeq(): Long = synchronized(lock) { nextSeq }

    fun isActiveSeq(seq: Long): Boolean = synchronized(lock) { active?.seq == seq }

    fun activeKey(): String? = synchronized(lock) { active?.key ?: pending?.key }

    fun onUtteranceDone(utteranceId: String?): CompletionAction? {
        if (utteranceId == null) return null
        synchronized(lock) {
            val current = active ?: return null
            if (utteranceId != current.finalUtteranceId) return null
            active = null
            return CompletionAction(
                seq = current.seq,
                key = current.key,
                releaseFocus = true,
                onDone = current.onDone,
            )
        }
    }

    fun onUtteranceTerminated(utteranceId: String?): TerminationAction? {
        if (utteranceId == null) return null
        synchronized(lock) {
            val current = active ?: return null
            if (!utteranceId.startsWith(current.prefix)) return null
            active = null
            return TerminationAction(
                seq = current.seq,
                key = current.key,
                releaseFocus = true,
            )
        }
    }

    fun stopCurrent(): Boolean = synchronized(lock) {
        val hadWork = active != null || pending != null
        active = null
        pending = null
        ++nextSeq
        hadWork
    }
}

private val TTS_SENTENCE_BREAKS = charArrayOf('。', '！', '？', '!', '?', '\n', '\r')
private val TTS_CLAUSE_BREAKS = charArrayOf('；', ';')
private val TTS_MINOR_BREAKS = charArrayOf('，', ',', '、', '：')
private val TTS_SPACE_BREAKS = charArrayOf(' ', '\t')

/**
 * 将长文本按自然句标点智能切分为不超过 [maxChunkChars] 的片段。
 * 优先在句末/换行处断句，其次分号、逗号/冒号、空白；单段无标点超长时再硬切。
 * 严格保留原始字符，拼接后与原文完全一致，不丢字不劈词。
 */
internal fun splitTextForTts(text: String, maxChunkChars: Int = 1800): List<String> {
    require(maxChunkChars > 0) { "maxChunkChars must be > 0" }
    if (text.isBlank()) return emptyList()
    if (text.length <= maxChunkChars) return listOf(text)

    val result = mutableListOf<String>()
    val tiers = arrayOf(
        TTS_SENTENCE_BREAKS,
        TTS_CLAUSE_BREAKS,
        TTS_MINOR_BREAKS,
        TTS_SPACE_BREAKS,
    )
    val minPreferredSpan = (maxChunkChars / 4).coerceAtLeast(1)

    var start = 0
    while (start < text.length) {
        val remaining = text.length - start
        if (remaining <= maxChunkChars) {
            result += text.substring(start)
            break
        }
        val limit = start + maxChunkChars
        val preferredFrom = start + minPreferredSpan
        val cut = findBestBreak(text, start, preferredFrom, limit, tiers)
            ?: findBestBreak(text, start, start, limit, tiers)
            ?: limit
        result += text.substring(start, cut)
        start = cut
    }
    return result
}

private fun findBestBreak(
    text: String,
    chunkStart: Int,
    searchFrom: Int,
    limit: Int,
    tiers: Array<CharArray>,
): Int? {
    for (delimiters in tiers) {
        for (idx in limit - 1 downTo searchFrom) {
            val ch = text[idx]
            if (delimiters.contains(ch)) {
                var cut = idx + 1
                // 避免把 \r\n 拆成两片
                if (ch == '\r' && cut < limit && text[cut] == '\n') {
                    cut++
                }
                if (cut > chunkStart) {
                    return cut
                }
            }
        }
    }
    return null
}

/**
 * 零外部依赖的原生语音朗读器（Android TextToSpeech）与轻提示音效（ToneGenerator）。
 * 支持车机/蓝牙音频焦点瞬时压音（AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK）与可调语速，
 * 不增加任何模型或音频资源体积，保持应用 6 MB 级轻量化。
 */
class SpeechAndSound(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val stateLock = Any()
    private val focusLock = Any()
    private val tracker = TtsUtteranceTracker()

    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var focusBarrierSeq: Long = 0L

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsInitializing = false
    private var ttsEpoch: Long = 0L
    private var initCompletedStatus: Int? = null

    private val _speakingKey = MutableStateFlow<String?>(null)
    val speakingKey: StateFlow<String?> = _speakingKey

    @Volatile
    var soundEnabled: Boolean = true

    @Volatile
    var speechRate: Float = DEFAULT_SPEECH_RATE
        set(value) {
            val clamped = value.coerceIn(0.8f, 1.6f)
            field = clamped
            val engine = synchronized(stateLock) { if (ttsReady) tts else null }
            runCatching { engine?.setSpeechRate(clamped) }
        }

    private data class PendingLaunch(
        val engine: TextToSpeech,
        val session: TtsUtteranceTracker.TtsSession,
        val chunks: List<String>,
    )

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            val action = synchronized(stateLock) {
                tracker.onUtteranceDone(utteranceId)?.also {
                    _speakingKey.value = null
                }
            } ?: return
            if (action.releaseFocus) {
                abandonDuckFocus(expectedSeq = action.seq)
            }
            action.onDone?.let { cb ->
                postToMain(cb)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            handleUtteranceTerminated(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            handleUtteranceTerminated(utteranceId)
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            handleUtteranceTerminated(utteranceId)
        }
    }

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

        var launchNow: PendingLaunch? = null
        var needInit = false
        var initEpoch = 0L
        synchronized(stateLock) {
            val currentEngine = tts
            if (currentEngine != null && ttsReady) {
                val chunks = splitTextForTts(clean)
                if (chunks.isEmpty()) return
                val session = tracker.startSession(key, chunks.size, onDone)
                _speakingKey.value = key
                launchNow = PendingLaunch(currentEngine, session, chunks)
            } else {
                tracker.queuePending(key, clean, onDone, onError)
                _speakingKey.value = key
                if (currentEngine == null && !ttsInitializing) {
                    ttsInitializing = true
                    initCompletedStatus = null
                    initEpoch = ttsEpoch
                    needInit = true
                }
            }
        }

        launchNow?.let { launch ->
            speakWithSession(launch.engine, launch.session, launch.chunks)
            return
        }

        if (needInit) {
            var createdEngine: TextToSpeech? = null
            val listener = TextToSpeech.OnInitListener { status ->
                handleTtsInit(createdEngine, status, initEpoch)
            }
            val engine = runCatching { TextToSpeech(appContext, listener) }.getOrNull()
            createdEngine = engine
            if (engine == null) {
                handleTtsInit(null, TextToSpeech.ERROR, initEpoch)
                return
            }
            var releasedWhileCreating = false
            var delayedStatus: Int? = null
            synchronized(stateLock) {
                if (initEpoch != ttsEpoch) {
                    releasedWhileCreating = true
                } else {
                    tts = engine
                    delayedStatus = initCompletedStatus
                    initCompletedStatus = null
                }
            }
            if (releasedWhileCreating) {
                runCatching { engine.shutdown() }
                return
            }
            delayedStatus?.let { status ->
                handleTtsInit(engine, status, initEpoch)
            }
        }
    }

    private fun handleTtsInit(engine: TextToSpeech?, status: Int, epoch: Long) {
        if (engine == null && status == TextToSpeech.SUCCESS) {
            synchronized(stateLock) {
                if (epoch == ttsEpoch) {
                    initCompletedStatus = status
                }
            }
            return
        }

        if (status == TextToSpeech.SUCCESS && engine != null) {
            val staleBeforeConfigure = synchronized(stateLock) { epoch != ttsEpoch }
            if (staleBeforeConfigure) {
                return
            }
            configureEngine(engine)
            var pendingToSpeak: PendingLaunch? = null
            var staleAfterConfigure = false
            synchronized(stateLock) {
                if (epoch != ttsEpoch) {
                    staleAfterConfigure = true
                } else {
                    tts = engine
                    ttsReady = true
                    ttsInitializing = false
                    val pending = tracker.consumePending()
                    if (pending != null) {
                        val chunks = splitTextForTts(pending.text)
                        if (chunks.isNotEmpty()) {
                            val session = tracker.startSession(pending.key, chunks.size, pending.onDone)
                            _speakingKey.value = pending.key
                            pendingToSpeak = PendingLaunch(engine, session, chunks)
                        } else {
                            _speakingKey.value = null
                        }
                    }
                }
            }
            if (staleAfterConfigure) {
                runCatching { engine.shutdown() }
                return
            }
            pendingToSpeak?.let { launch ->
                speakWithSession(launch.engine, launch.session, launch.chunks)
            }
            return
        }

        var pendingToFail: TtsUtteranceTracker.PendingRequest? = null
        var barrierSeq: Long? = null
        synchronized(stateLock) {
            if (epoch != ttsEpoch) {
                return
            }
            ttsInitializing = false
            ttsReady = false
            tts = null
            initCompletedStatus = null
            pendingToFail = tracker.consumePending()
            if (pendingToFail != null) {
                _speakingKey.value = null
                barrierSeq = tracker.currentSeq()
            }
        }
        runCatching { engine?.shutdown() }
        barrierSeq?.let { seq ->
            abandonDuckFocus(expectedSeq = seq, barrierSeq = seq)
        }
        pendingToFail?.let { failed ->
            postToMain { failed.onError("当前设备未启用系统语音朗读引擎") }
        }
    }

    private fun configureEngine(engine: TextToSpeech) {
        runCatching {
            val zh = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
            if (zh == TextToSpeech.LANG_MISSING_DATA || zh == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.getDefault())
            }
        }
        runCatching {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
        }
        runCatching { engine.setSpeechRate(speechRate) }
        runCatching { engine.setOnUtteranceProgressListener(progressListener) }
    }

    private fun handleUtteranceTerminated(utteranceId: String?) {
        val action = synchronized(stateLock) {
            tracker.onUtteranceTerminated(utteranceId)?.also {
                _speakingKey.value = null
            }
        } ?: return
        if (action.releaseFocus) {
            abandonDuckFocus(expectedSeq = action.seq)
        }
    }

    private fun postToMain(block: () -> Unit) {
        mainHandler.post(block)
    }

    private fun requestDuckFocus(sessionSeq: Long) {
        val am = audioManager ?: return
        synchronized(focusLock) {
            if (sessionSeq < focusBarrierSeq) return
            focusBarrierSeq = sessionSeq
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
    }

    private fun abandonDuckFocus(expectedSeq: Long? = null, barrierSeq: Long? = null) {
        val am = audioManager ?: return
        synchronized(focusLock) {
            if (barrierSeq != null && barrierSeq > focusBarrierSeq) {
                focusBarrierSeq = barrierSeq
            }
            if (expectedSeq != null && expectedSeq < focusBarrierSeq) {
                return
            }
            if (!hasAudioFocus) return
            hasAudioFocus = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
            } else {
                @Suppress("DEPRECATION")
                runCatching { am.abandonAudioFocus(null) }
            }
        }
    }

    private fun speakWithSession(
        engine: TextToSpeech,
        session: TtsUtteranceTracker.TtsSession,
        chunks: List<String>,
    ) {
        // 先停止旧播报；旧播报稍后从 Binder 线程晚到的回调携带旧序号前缀，会被 tracker 忽略。
        runCatching { engine.stop() }
        runCatching { engine.setSpeechRate(speechRate) }
        if (!tracker.isActiveSeq(session.seq)) {
            return
        }
        requestDuckFocus(session.seq)
        if (!tracker.isActiveSeq(session.seq)) {
            abandonDuckFocus(expectedSeq = session.seq)
            return
        }
        // Android TTS 单次限长 4000 字，已按自然句切分为 <=1800 字分片排队朗读。
        chunks.forEachIndexed { idx, part ->
            if (!tracker.isActiveSeq(session.seq)) {
                return@forEachIndexed
            }
            val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val uid = session.utteranceIds[idx]
            val result = runCatching { engine.speak(part, mode, null, uid) }
                .getOrDefault(TextToSpeech.ERROR)
            if (result == TextToSpeech.ERROR) {
                handleUtteranceTerminated(uid)
                return
            }
        }
        if (!tracker.isActiveSeq(session.seq)) {
            abandonDuckFocus(expectedSeq = session.seq)
        }
    }

    fun stopSpeaking() {
        val engine: TextToSpeech?
        val barrierSeq: Long
        synchronized(stateLock) {
            tracker.stopCurrent()
            barrierSeq = tracker.currentSeq()
            _speakingKey.value = null
            engine = tts
        }
        if (tracker.currentSeq() == barrierSeq) {
            runCatching { engine?.stop() }
        }
        abandonDuckFocus(expectedSeq = barrierSeq, barrierSeq = barrierSeq)
    }

    fun playCue(cue: SoundCue) {
        if (!soundEnabled) return
        runCatching {
            val volume = when (cue) {
                SoundCue.RemoteStart -> 75
                SoundCue.RemoteStop -> 65
                else -> 55
            }
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, volume)
            val (tone, ms) = when (cue) {
                SoundCue.Done -> ToneGenerator.TONE_PROP_ACK to 110
                SoundCue.Approval -> ToneGenerator.TONE_PROP_BEEP2 to 180
                SoundCue.Error -> ToneGenerator.TONE_PROP_NACK to 160
                SoundCue.RemoteStart -> ToneGenerator.TONE_PROP_BEEP to 90
                SoundCue.RemoteStop -> ToneGenerator.TONE_PROP_ACK to 80
            }
            tg.startTone(tone, ms)
            mainHandler.postDelayed({
                runCatching { tg.release() }
            }, (ms + 120).toLong())
        }
    }

    fun release() {
        val engineToShutdown: TextToSpeech?
        val barrierSeq: Long
        synchronized(stateLock) {
            ttsEpoch++
            tracker.stopCurrent()
            barrierSeq = tracker.currentSeq()
            _speakingKey.value = null
            engineToShutdown = tts
            tts = null
            ttsReady = false
            ttsInitializing = false
            initCompletedStatus = null
        }
        runCatching { engineToShutdown?.stop() }
        runCatching { engineToShutdown?.shutdown() }
        abandonDuckFocus(expectedSeq = barrierSeq, barrierSeq = barrierSeq)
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
