package com.bslab.dshmuscle

import android.content.Context
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.bslab.dshmuscle.data.AppUpdater
import com.bslab.dshmuscle.data.IncomingEventRouter
import com.bslab.dshmuscle.data.LanDirectClient
import com.bslab.dshmuscle.data.LanRpcOutcome
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.dsh_ffi.FfiHostEvent
import uniffi.dsh_ffi.FfiHostSummary
import uniffi.dsh_ffi.HostEventListener
import uniffi.dsh_ffi.PocketBridge
import uniffi.dsh_ffi.PocketException
import uniffi.dsh_ffi.RelayPreset
import uniffi.dsh_ffi.defaultRelayPresets

sealed interface Incoming {
    data class Frame(val streamId: String, val value: JSONObject) : Incoming
    data class StreamClosed(val streamId: String, val reason: String) : Incoming
    data class Lagged(val skipped: Long) : Incoming
    data class StreamLagged(val streamId: String) : Incoming
    data class Disconnected(val reason: String) : Incoming
}

class PocketFailure(val code: String, message: String) : Exception(message)

/**
 * Determines whether an exported credential snapshot should overwrite the
 * persisted copy. Prevents out-of-order concurrent calls from rolling back a
 * rotated refresh token and skips redundant AES-GCM writes when unchanged.
 */
internal fun shouldPersistCredentials(incomingJson: String?, currentJson: String?): Boolean {
    if (incomingJson.isNullOrBlank()) return false
    if (currentJson.isNullOrBlank()) return true
    if (incomingJson == currentJson) return false

    val incoming = runCatching { JSONObject(incomingJson) }.getOrNull() ?: return false
    val current = runCatching { JSONObject(currentJson) }.getOrNull() ?: return true

    fun JSONObject.optCleanString(key: String): String =
        if (isNull(key)) "" else optString(key, "")

    val incomingOrigin = incoming.optCleanString("serverOrigin")
    val currentOrigin = current.optCleanString("serverOrigin")
    val incomingDeviceId = incoming.optCleanString("deviceId")
    val currentDeviceId = current.optCleanString("deviceId")
    if (incomingOrigin != currentOrigin || incomingDeviceId != currentDeviceId) return true

    val incomingTokens = incoming.optJSONObject("tokens")
    val currentTokens = current.optJSONObject("tokens")
    val incomingExpiresAt = incomingTokens?.optLong("accessTokenExpiresAt", 0L) ?: 0L
    val currentExpiresAt = currentTokens?.optLong("accessTokenExpiresAt", 0L) ?: 0L
    val incomingRefresh = incomingTokens?.optCleanString("refreshToken").orEmpty()
    val currentRefresh = currentTokens?.optCleanString("refreshToken").orEmpty()
    @Suppress("UNUSED_VARIABLE")
    val incomingAccess = incomingTokens?.optCleanString("accessToken").orEmpty()
    @Suppress("UNUSED_VARIABLE")
    val currentAccess = currentTokens?.optCleanString("accessToken").orEmpty()

    return when {
        incomingExpiresAt > currentExpiresAt -> true
        incomingExpiresAt < currentExpiresAt -> false
        else -> currentExpiresAt <= 0L && incomingRefresh != currentRefresh
    }
}

/**
 * Owns the Rust bridge. Every bridge call blocks, so all of them run on IO.
 * The device refresh token rotates on use and replaying an old one revokes the
 * device, so credentials are written back monotonically and synchronously after
 * every call that may refresh.
 */
class PocketRepository(context: Context) {
    private val appContext = context.applicationContext
    private val secure = openSecurePrefs(appContext)
    private val plain = appContext.getSharedPreferences("pocket", Context.MODE_PRIVATE)
    private val seenPrefs = appContext.getSharedPreferences("pocket_seen", Context.MODE_PRIVATE)
    private val draftCache = ConcurrentHashMap<String, String>()
    private val credsPersistLock = Any()
    private var lastPersistedCredsJson: String? = null
    private lateinit var bridge: PocketBridge

    /** LAN-first direct channel; any failure falls back to the encrypted cloud relay. */
    val lanDirect = LanDirectClient()

    private val eventRouter = IncomingEventRouter(streamingBufferCapacity = 1024)
    val controlIncoming: Flow<Incoming> = eventRouter.controlIncoming
    val incoming: Flow<Incoming> = eventRouter.streamingIncoming

    /** Public builds ship with zero hardcoded personal servers; users configure their own relay. */
    val presets: List<RelayPreset> = emptyList()

    val savedServer: String get() = plain.getString(KEY_SERVER, null).orEmpty()
    val lastHostId: String? get() = plain.getString(KEY_LAST_HOST, null)

    /** Returns the signed-in account, or null when a login is needed. */
    suspend fun boot(): String? = io {
        val bootUrl = savedServer.ifBlank { PLACEHOLDER_SERVER }
        bridge = PocketBridge(bootUrl, Build.MODEL ?: "Android", AppUpdater.currentVersionName(appContext))
        if (savedServer.isBlank()) return@io null
        val creds = secure.getString(KEY_CREDS, null) ?: return@io null
        runCatching { bridge.restoreCredentialsJson(creds) }.getOrNull() ?: return@io null
        synchronized(credsPersistLock) {
            lastPersistedCredsJson = creds
        }
        JSONObject(creds).optString("account").ifEmpty { null }
    }

    suspend fun switchServer(url: String): String = io {
        val origin = bridge.switchServer(url)
        plain.edit().putString(KEY_SERVER, origin).remove(KEY_LAST_HOST).apply()
        synchronized(credsPersistLock) {
            lastPersistedCredsJson = null
            secure.edit().remove(KEY_CREDS).commit()
        }
        origin
    }

    fun serverOrigin(): String = savedServer.ifBlank {
        if (::bridge.isInitialized) bridge.serverOrigin().takeUnless { it == PLACEHOLDER_SERVER }.orEmpty() else ""
    }

    suspend fun checkHealth() = io { bridge.checkHealth() }

    suspend fun login(email: String, password: String): String = io {
        val json = bridge.loginWithPassword(email, password)
        synchronized(credsPersistLock) {
            if (secure.edit().putString(KEY_CREDS, json).commit()) {
                lastPersistedCredsJson = json
            } else {
                lastPersistedCredsJson = null
            }
        }
        JSONObject(json).optString("account")
    }

    suspend fun logout() = io {
        bridge.disconnect()
        synchronized(credsPersistLock) {
            lastPersistedCredsJson = null
            secure.edit().remove(KEY_CREDS).commit()
        }
        plain.edit().remove(KEY_LAST_HOST).apply()
    }

    suspend fun listHosts(): List<FfiHostSummary> = io { persisted { bridge.listHosts() } }

    suspend fun inspectHost(id: String): FfiHostSummary = io { persisted { bridge.inspectHost(id) } }

    fun pinnedFingerprint(hostId: String): String? = plain.getString("pin.$hostId", null)

    fun pin(hostId: String, fingerprint: String) {
        plain.edit().putString("pin.$hostId", fingerprint).apply()
    }

    fun lastWorkspace(hostId: String): String? = plain.getString("ws.$hostId", null)

    fun rememberWorkspace(hostId: String, workspaceId: String) {
        plain.edit().putString("ws.$hostId", workspaceId).apply()
    }

    fun pinnedWorkspaces(hostId: String): List<String> = readStringList("ws.pinned.$hostId")

    fun bottomWorkspaces(hostId: String): List<String> = readStringList("ws.bottom.$hostId")

    fun saveWorkspacePinState(hostId: String, pinnedIds: List<String>, bottomIds: List<String>) {
        val cleanPinned = pinnedIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val pinnedSet = cleanPinned.toSet()
        val cleanBottom = bottomIds.map { it.trim() }.filter { it.isNotEmpty() && it !in pinnedSet }.distinct()
        plain.edit()
            .putString("ws.pinned.$hostId", JSONArray(cleanPinned).toString())
            .putString("ws.bottom.$hostId", JSONArray(cleanBottom).toString())
            .apply()
    }

    private fun readStringList(key: String): List<String> {
        val raw = plain.getString(key, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out.toList()
    }

    fun lastSession(hostId: String): String? = plain.getString("sess.$hostId", null)

    fun rememberSession(hostId: String, sessionId: String?) {
        plain.edit().apply {
            if (sessionId == null) remove("sess.$hostId") else putString("sess.$hostId", sessionId)
        }.apply()
    }

    fun draft(sessionId: String): String =
        draftCache.getOrPut(sessionId) { plain.getString("draft.$sessionId", "").orEmpty() }

    fun saveDraft(sessionId: String, text: String) {
        val normalized = if (text.isBlank()) "" else text
        val prev = draftCache.put(sessionId, normalized)
        if (prev == normalized) return
        plain.edit().apply {
            if (normalized.isEmpty()) remove("draft.$sessionId") else putString("draft.$sessionId", normalized)
        }.apply()
    }

    fun themeMode(): String = plain.getString(KEY_THEME, "system") ?: "system"

    fun setThemeMode(mode: String) {
        plain.edit().putString(KEY_THEME, mode).apply()
    }

    /**
     * The default look moved from "mist" to "sea". Phones still on the old default follow once;
     * every other choice, and picking "mist" again later, is left alone.
     */
    fun themePreset(): String {
        val stored = plain.getString(KEY_THEME_PRESET, null)
        if (!plain.getBoolean(KEY_SEA_DEFAULT_APPLIED, false)) {
            plain.edit().putBoolean(KEY_SEA_DEFAULT_APPLIED, true)
                .apply { if (stored == "mist") remove(KEY_THEME_PRESET) }
                .apply()
            return if (stored == null || stored == "mist") "sea" else stored
        }
        return stored ?: "sea"
    }

    fun setThemePreset(preset: String) {
        plain.edit().putString(KEY_THEME_PRESET, preset).apply()
    }

    fun fontScale(): String = plain.getString(KEY_FONT_SCALE, "normal") ?: "normal"

    fun setFontScale(scale: String) {
        plain.edit().putString(KEY_FONT_SCALE, scale).apply()
    }

    fun customThemeId(): String? = plain.getString(KEY_CUSTOM_THEME, null)

    fun setCustomThemeId(id: String?) {
        plain.edit().apply {
            if (id == null) remove(KEY_CUSTOM_THEME) else putString(KEY_CUSTOM_THEME, id)
        }.apply()
    }

    fun sessionViewMode(): String {
        if (!plain.getBoolean(KEY_SESSION_VIEW_MODE_V2, false)) {
            plain.edit()
                .putBoolean(KEY_SESSION_VIEW_MODE_V2, true)
                .putString(KEY_SESSION_VIEW_MODE, "workspace")
                .apply()
            return "workspace"
        }
        return plain.getString(KEY_SESSION_VIEW_MODE, "workspace") ?: "workspace"
    }

    fun setSessionViewMode(mode: String) {
        plain.edit()
            .putBoolean(KEY_SESSION_VIEW_MODE_V2, true)
            .putString(KEY_SESSION_VIEW_MODE, if (mode == "workspace") "workspace" else "all")
            .apply()
    }

    fun autoArchiveDays(): Int = plain.getInt(KEY_AUTO_ARCHIVE_DAYS, 0)

    fun setAutoArchiveDays(days: Int) {
        plain.edit().putInt(KEY_AUTO_ARCHIVE_DAYS, days).apply()
    }

    fun hapticsEnabled(): Boolean = plain.getBoolean(KEY_HAPTICS_ENABLED, true)

    fun setHapticsEnabled(enabled: Boolean) {
        plain.edit().putBoolean(KEY_HAPTICS_ENABLED, enabled).apply()
    }

    fun soundEffectsEnabled(): Boolean = plain.getBoolean(KEY_SOUND_EFFECTS_ENABLED, true)

    fun setSoundEffectsEnabled(enabled: Boolean) {
        plain.edit().putBoolean(KEY_SOUND_EFFECTS_ENABLED, enabled).apply()
    }

    fun defaultFullAccess(): Boolean = plain.getBoolean(KEY_DEFAULT_FULL_ACCESS, false)

    fun setDefaultFullAccess(enabled: Boolean) {
        plain.edit().putBoolean(KEY_DEFAULT_FULL_ACCESS, enabled).apply()
    }

    fun glassTranslucency(): Float = plain.getFloat(KEY_GLASS_TRANSLUCENCY, 0.55f).coerceIn(0f, 1f)

    fun setGlassTranslucency(value: Float) {
        plain.edit().putFloat(KEY_GLASS_TRANSLUCENCY, value.coerceIn(0f, 1f)).apply()
    }

    fun backdropVividness(): Float = plain.getFloat(KEY_BACKDROP_VIVIDNESS, 0.90f).coerceIn(0.2f, 1f)

    fun setBackdropVividness(value: Float) {
        plain.edit().putFloat(KEY_BACKDROP_VIVIDNESS, value.coerceIn(0.2f, 1f)).apply()
    }

    fun touchRippleEnabled(): Boolean = plain.getBoolean(KEY_TOUCH_RIPPLE_ENABLED, true)

    fun setTouchRippleEnabled(enabled: Boolean) {
        plain.edit().putBoolean(KEY_TOUCH_RIPPLE_ENABLED, enabled).apply()
    }

    fun conciseMode(): Boolean = plain.getBoolean(KEY_CONCISE_MODE, false)

    fun setConciseMode(enabled: Boolean) {
        plain.edit().putBoolean(KEY_CONCISE_MODE, enabled).apply()
    }

    fun autoVoiceBriefEnabled(): Boolean = plain.getBoolean(KEY_AUTO_VOICE_BRIEF, false)

    fun setAutoVoiceBriefEnabled(enabled: Boolean) {
        plain.edit().putBoolean(KEY_AUTO_VOICE_BRIEF, enabled).apply()
    }

    /** Off unless switched on by hand: it shows chats above the lock screen without the PIN. */
    fun lockScreenDirectWakeEnabled(): Boolean = plain.getBoolean(KEY_LOCK_SCREEN_DIRECT_WAKE, false)

    fun setLockScreenDirectWakeEnabled(enabled: Boolean) {
        plain.edit().putBoolean(KEY_LOCK_SCREEN_DIRECT_WAKE, enabled).apply()
    }

    fun crossHostAlertsEnabled(): Boolean = plain.getBoolean(KEY_CROSS_HOST_ALERTS, true)

    fun setCrossHostAlertsEnabled(enabled: Boolean) {
        plain.edit().putBoolean(KEY_CROSS_HOST_ALERTS, enabled).apply()
    }

    fun ttsSpeechRate(): Float = plain.getFloat(KEY_TTS_SPEECH_RATE, com.bslab.dshmuscle.data.SpeechAndSound.DEFAULT_SPEECH_RATE).coerceIn(0.8f, 1.6f)

    fun setTtsSpeechRate(rate: Float) {
        plain.edit().putFloat(KEY_TTS_SPEECH_RATE, rate.coerceIn(0.8f, 1.6f)).apply()
    }

    fun loadSeenSessions(): Map<String, Long> =
        seenPrefs.all.mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap()

    fun markSessionSeen(sessionId: String, updatedAt: Long) {
        if (sessionId.isBlank() || updatedAt <= 0L) return
        val existing = seenPrefs.getLong(sessionId, 0L)
        if (updatedAt > existing) {
            seenPrefs.edit().putLong(sessionId, updatedAt).apply()
        }
    }

    fun seedSeenSessionsIfEmpty(sessions: Map<String, Long>): Map<String, Long> {
        val current = loadSeenSessions()
        if (current.isNotEmpty() || sessions.isEmpty()) return current
        seenPrefs.edit().apply {
            sessions.forEach { (id, ts) ->
                if (id.isNotBlank() && ts > 0L) putLong(id, ts)
            }
        }.apply()
        return sessions.filter { it.key.isNotBlank() && it.value > 0L }
    }

    fun forgetPin(hostId: String) {
        plain.edit().remove("pin.$hostId").apply()
    }

    suspend fun connect(hostId: String, fingerprint: String): List<String> = io {
        val caps = persisted { bridge.connectHost(hostId, fingerprint, listener) }
        plain.edit().putString(KEY_LAST_HOST, hostId).apply()
        caps
    }

    suspend fun disconnect() = io {
        lanDirect.deactivate()
        eventRouter.clearStreams()
        bridge.disconnect()
    }

    suspend fun call(endpoint: String, args: JSONObject, allowLanDirect: Boolean = true): Any? = io {
        val argsJson = args.toString()
        var raw: String? = null
        if (allowLanDirect && lanDirect.isActive) {
            when (val out = lanDirect.tryCallRpc(endpoint, argsJson)) {
                is LanRpcOutcome.Success -> raw = out.valueJson
                is LanRpcOutcome.BusinessError -> throw PocketFailure(out.code, out.message)
                LanRpcOutcome.Fallback -> Unit
            }
        }
        val json = raw ?: bridge.callEndpointJson(endpoint, argsJson)
        org.json.JSONTokener(json).nextValue().takeUnless { it == JSONObject.NULL }
    }

    suspend fun callRpc(method: String, params: JSONObject = JSONObject()): Any? = io {
        val json = bridge.callRpcJson(method, params.toString())
        org.json.JSONTokener(json).nextValue().takeUnless { it == JSONObject.NULL }
    }

    suspend fun openStream(
        endpoint: String,
        args: JSONObject,
        streamId: String = java.util.UUID.randomUUID().toString(),
    ): String = io {
        eventRouter.registerStream(endpoint, streamId)
        try {
            bridge.openStreamWithIdJson(streamId, endpoint, args.toString())
        } catch (e: Throwable) {
            eventRouter.unregisterStream(streamId)
            throw e
        }
    }

    fun ackStreamResync(streamId: String) {
        eventRouter.ackStreamResync(streamId)
    }

    suspend fun closeStream(streamId: String) = io {
        eventRouter.unregisterStream(streamId)
        runCatching { bridge.closeStream(streamId) }
    }

    suspend fun prompt(sessionId: String, text: String): String = io { bridge.prompt(sessionId, text) }

    suspend fun cancel(sessionId: String) = io { bridge.cancelTurn(sessionId) }

    private fun <T> persisted(block: () -> T): T {
        try {
            return block()
        } finally {
            synchronized(credsPersistLock) {
                val exported = bridge.exportCredentialsJson()
                val current = lastPersistedCredsJson ?: secure.getString(KEY_CREDS, null)
                if (shouldPersistCredentials(exported, current)) {
                    if (secure.edit().putString(KEY_CREDS, exported).commit()) {
                        lastPersistedCredsJson = exported
                    }
                } else if (exported != null && exported == current) {
                    lastPersistedCredsJson = current
                }
            }
        }
    }

    // Runs on a Rust runtime worker: only hand data over, never call back into the bridge.
    private val listener = object : HostEventListener {
        override fun onEvent(event: FfiHostEvent) {
            val data = runCatching { JSONObject(event.dataJson) }.getOrNull() ?: return
            val streamId = data.optString("streamId")
            when (event.event) {
                "harness.remote.frame" -> if (data.optBoolean("hasValue")) {
                    val v = data.opt("value")
                    val obj = if (v is JSONObject) {
                        v
                    } else if (v is org.json.JSONArray) {
                        JSONObject().put("items", v)
                    } else {
                        null
                    }
                    obj?.let { eventRouter.dispatch(Incoming.Frame(streamId, it)) }
                }
                "harness.remote.stream.closed" ->
                    eventRouter.dispatch(Incoming.StreamClosed(streamId, data.optString("reason")))
                "pocket.lagged" ->
                    eventRouter.dispatch(Incoming.Lagged(data.optLong("skipped", 1L)))
            }
        }

        override fun onDisconnected(reason: String) {
            eventRouter.dispatch(Incoming.Disconnected(reason))
        }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: PocketException.Failure) {
            throw PocketFailure(e.code, e.detail)
        }
    }

    internal companion object {
        const val KEY_CREDS = "credentials"
        const val KEY_SERVER = "server"
        const val PLACEHOLDER_SERVER = "https://relay.example.com"
        const val KEY_LAST_HOST = "last_host"
        const val KEY_THEME = "theme_mode"
        const val KEY_THEME_PRESET = "theme_preset"
        const val KEY_SEA_DEFAULT_APPLIED = "sea_default_applied"
        const val KEY_CUSTOM_THEME = "custom_theme_id"
        const val KEY_FONT_SCALE = "font_scale"
        const val KEY_SESSION_VIEW_MODE = "session_view_mode"
        const val KEY_SESSION_VIEW_MODE_V2 = "session_view_mode_v2_ws_default"
        const val KEY_AUTO_ARCHIVE_DAYS = "auto_archive_days"
        const val KEY_HAPTICS_ENABLED = "haptics_enabled"
        const val KEY_SOUND_EFFECTS_ENABLED = "sound_effects_enabled"
        const val KEY_GLASS_TRANSLUCENCY = "glass_translucency"
        const val KEY_BACKDROP_VIVIDNESS = "backdrop_vividness"
        const val KEY_TOUCH_RIPPLE_ENABLED = "touch_ripple_enabled"
        const val KEY_CONCISE_MODE = "concise_mode"
        const val KEY_AUTO_VOICE_BRIEF = "auto_voice_brief"
        const val KEY_LOCK_SCREEN_DIRECT_WAKE = "lock_screen_direct_wake"
        const val KEY_CROSS_HOST_ALERTS = "cross_host_alerts_enabled"
        const val KEY_TTS_SPEECH_RATE = "tts_speech_rate"
        const val KEY_DEFAULT_FULL_ACCESS = "default_full_access"

        fun openSecurePrefs(context: Context): android.content.SharedPreferences {
            fun create() = EncryptedSharedPreferences.create(
                context,
                "pocket_secure",
                MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
            return runCatching { create() }.getOrElse {
                runCatching { context.deleteSharedPreferences("pocket_secure") }
                runCatching { create() }.getOrElse {
                    context.getSharedPreferences("pocket_secure_fallback", Context.MODE_PRIVATE)
                }
            }
        }
    }
}
