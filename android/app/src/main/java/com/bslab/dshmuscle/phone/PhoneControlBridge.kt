package com.bslab.dshmuscle.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import androidx.core.app.NotificationCompat
import com.bslab.dshmuscle.R
import com.bslab.dshmuscle.data.ApprovalCopy
import com.bslab.dshmuscle.data.TextLocalization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

enum class PhoneControlStatus { OFF, STANDBY, RUNNING, STOPPED }

data class PhoneControlUi(
    val enabled: Boolean = false,
    val serviceConnected: Boolean = false,
    val status: PhoneControlStatus = PhoneControlStatus.OFF,
    val overlayEnabled: Boolean = false,
    val overlaySuppressed: Boolean = false,
    val currentAction: String = "",
    val voiceOrbPhase: VoiceOrbPhase = VoiceOrbPhase.IDLE,
    val voiceStatusHint: String = "",
)

/** AI 控机桥接轮询控制器：仅在总开关开启、无障碍已连接、未急停时轮询 /phone-bridge。 */
object PhoneControlBridge {
    private const val PREFS = "phone_control"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
    private const val CH_ID = "phone_control"
    private const val NOTIF_ID = 7_410
    private const val CONFIRM_NOTIF_ID = 7_411
    private const val VOICE_RESET_MS = 2_200L
    const val ACTION_EMERGENCY_STOP = "com.bslab.dshmuscle.phone.EMERGENCY_STOP"
    const val ACTION_CONFIRM_ALLOW = "com.bslab.dshmuscle.phone.CONFIRM_ALLOW"
    const val ACTION_CONFIRM_DENY = "com.bslab.dshmuscle.phone.CONFIRM_DENY"
    const val ACTION_TOGGLE_OVERLAY = "com.bslab.dshmuscle.phone.TOGGLE_OVERLAY"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var appContext: Context? = null
    private var sessionProvider: () -> String? = { null }
    private var executor: suspend (String, String) -> String? = { _, _ -> null }
    private var execWithAttachments: (suspend (String, String, List<String>) -> String?)? = null
    private var bulkUploader: (suspend (String, String, String, Long) -> String?)? = null
    private var transcribeAudio: suspend (ByteArray) -> String = { "" }
    private var dispatchVoicePrompt: suspend (String) -> Result<Unit> =
        { Result.failure(IllegalStateException("未连接到电脑端会话")) }
    private var onResultSummarySpoken: ((String) -> Unit)? = null
    private var onPollStalled: (() -> Unit)? = null
    private var voiceJob: Job? = null
    @Volatile private var hostSupportsAttachmentResult = true

    private var loopJob: Job? = null
    @Volatile private var activeIdlePollJob: Job? = null
    @Volatile private var turboUntilRealtimeMs: Long = 0L
    private val wakeLockGuard = Any()
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var wifiPerfLock: WifiManager.WifiLock? = null
    private var lockReleaseJob: Job? = null
    private val commandEpoch = AtomicLong(0L)
    @Volatile private var activeCommandJob: Job? = null
    @Volatile private var emergencyStopped = false
    @Volatile private var pushModeEnabled = false
    @Volatile private var busy = false
    @Volatile private var suppressedForInstaller = false
    @Volatile private var suppressedBySystemPkg = false
    @Volatile private var pendingConfirm: CompletableDeferred<Boolean>? = null
    /** What the AI is about to do, in plain words, and when the request is refused by itself (elapsed clock). */
    @Volatile var pendingConfirmStep: String = ""
        private set
    @Volatile var pendingConfirmDeadline: Long = 0L
        private set
    @Volatile var pendingConfirmReason: String = ""
        private set
    internal data class CachedCommandOutcome(val ok: Boolean, val compactDataJson: String?, val error: String?)

    private val inFlightCmdIds = HashSet<String>()
    private val recentOutcomes = LinkedHashMap<String, CachedCommandOutcome>()

    private val auditLog = PhoneControlAuditLog()
    val auditEntries: StateFlow<List<PhoneControlAuditEntry>> = auditLog.entries

    fun clearAuditLog() = auditLog.clear()

    private val _ui = MutableStateFlow(PhoneControlUi())
    val ui: StateFlow<PhoneControlUi> = _ui.asStateFlow()

    fun attach(
        context: Context,
        session: () -> String?,
        exec: suspend (String, String) -> String?,
        transcribeAudio: suspend (ByteArray) -> String = { "" },
        dispatchVoicePrompt: suspend (String) -> Result<Unit> = { Result.failure(IllegalStateException("未连接到电脑端会话")) },
        bulkUpload: (suspend (String, String, String, Long) -> String?)? = null,
        execAttachments: (suspend (String, String, List<String>) -> String?)? = null,
        onResultSummary: ((String) -> Unit)? = null,
        onPollStalled: (() -> Unit)? = null,
    ) {
        appContext = context.applicationContext
        sessionProvider = session
        executor = exec
        this.bulkUploader = bulkUpload
        this.execWithAttachments = execAttachments
        this.transcribeAudio = transcribeAudio
        this.dispatchVoicePrompt = dispatchVoicePrompt
        this.onResultSummarySpoken = onResultSummary
        this.onPollStalled = onPollStalled
        hostSupportsAttachmentResult = true
        val enabled = prefs()?.getBoolean(KEY_ENABLED, false) == true
        val overlay = prefs()?.getBoolean(KEY_OVERLAY_ENABLED, false) == true
        _ui.update {
            it.copy(
                enabled = enabled,
                overlayEnabled = overlay,
                serviceConnected = PhoneControlAccessibilityService.instance != null,
            )
        }
        refreshStatus()
        if (enabled) ensureLoop()
    }

    private fun prefs() = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isAccessibilityEnabledInSettings(context: Context): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return enabled.contains(context.packageName + "/" + PhoneControlAccessibilityService::class.java.name) ||
            enabled.contains(context.packageName + "/." + "phone.PhoneControlAccessibilityService")
    }

    fun isOverlayPermissionGranted(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun isOverlayVisibleSetting(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_OVERLAY_ENABLED, false)

    fun setOverlayEnabled(enabled: Boolean) {
        prefs()?.edit()?.putBoolean(KEY_OVERLAY_ENABLED, enabled)?.apply()
        _ui.update { it.copy(overlayEnabled = enabled) }
        syncOverlayService()
        appContext?.let { PhoneVoiceOverlayTileService.requestRefresh(it) }
    }

    /**
     * 系统安装器/权限弹窗防 Tapjacking 避让：
     * Android 12+ / OriginOS 在任意 TYPE_APPLICATION_OVERLAY 显示时会静默屏蔽安装/授权按钮点击。
     * 唤起安装器或进入系统安装/权限界面时自动临时移除悬浮球视图（不关闭后台保活），离开后自动恢复。
     */
    fun setOverlaySuppressedForInstaller(suppressed: Boolean) {
        suppressedForInstaller = suppressed
        val next = suppressedForInstaller || suppressedBySystemPkg
        if (next) PhoneVoiceOverlayService.removeOrbImmediately()
        _ui.update { if (it.overlaySuppressed == next) it else it.copy(overlaySuppressed = next) }
    }

    fun onForegroundPackageChanged(pkg: String?) {
        val sensitive = isSystemSensitiveOverlayBlockPackage(pkg)
        if (sensitive == suppressedBySystemPkg) return
        suppressedBySystemPkg = sensitive
        val next = suppressedForInstaller || suppressedBySystemPkg
        if (next) PhoneVoiceOverlayService.removeOrbImmediately()
        _ui.update { if (it.overlaySuppressed == next) it else it.copy(overlaySuppressed = next) }
    }

    fun isSystemSensitiveOverlayBlockPackage(pkg: String?): Boolean {
        val p = pkg?.trim()?.lowercase().orEmpty()
        if (p.isEmpty()) return false
        return p in SENSITIVE_OVERLAY_BLOCK_PACKAGES ||
            p.contains("packageinstaller") ||
            p.contains("appinstaller") ||
            p.contains("permissioncontroller") ||
            p.contains("permissionmanager")
    }

    private val SENSITIVE_OVERLAY_BLOCK_PACKAGES = setOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.vivo.appinstaller",
        "com.bbk.appinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.vivo.permissionmanager",
        "com.lbe.security.miui",
        "com.oplus.appdetail",
    )

    /** 通知栏按钮或系统下拉快捷磁贴一键显示/隐藏悬浮球；隐藏悬浮球不会停掉后台控机保活。 */
    fun toggleOverlayFromSystem(context: Context) {
        val app = context.applicationContext
        if (appContext == null) appContext = app
        val next = !isOverlayVisibleSetting(app)
        if (next && !Settings.canDrawOverlays(app)) {
            runCatching {
                app.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${app.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_OVERLAY_ENABLED, next).apply()
        _ui.update { it.copy(overlayEnabled = next) }
        syncOverlayService()
        PhoneVoiceOverlayTileService.requestRefresh(app)
    }

    /** 控机待命（后台保活）或悬浮球开启且已授权时，保证前台服务在跑；否则停掉。 */
    fun syncOverlayService() {
        val ctx = appContext ?: return
        val s = _ui.value
        val keepAlive = s.enabled && s.serviceConnected && !emergencyStopped
        val orb = s.overlayEnabled && Settings.canDrawOverlays(ctx)
        val intent = Intent(ctx, PhoneVoiceOverlayService::class.java)
        if (keepAlive || orb) {
            runCatching { ctx.startForegroundService(intent) }
        } else {
            runCatching { ctx.stopService(intent) }
        }
    }

    fun setEnabled(enabled: Boolean) {
        prefs()?.edit()?.putBoolean(KEY_ENABLED, enabled)?.apply()
        if (enabled) emergencyStopped = false
        _ui.update { it.copy(enabled = enabled) }
        refreshStatus()
        if (enabled) {
            ensureLoop()
        } else {
            stopLoop()
            val sid = sessionProvider()
            if (sid != null) {
                scope.launch { runCatching { executor(sid, PhoneControlProtocol.buildCancelTask("control_disabled")) } }
            }
        }
    }

    fun onServiceConnectionChanged(connected: Boolean) {
        _ui.update { it.copy(serviceConnected = connected) }
        refreshStatus()
        if (connected && _ui.value.enabled) ensureLoop()
    }

    private fun refreshStatus() {
        _ui.update {
            val st = when {
                emergencyStopped -> PhoneControlStatus.STOPPED
                !it.enabled -> PhoneControlStatus.OFF
                busy -> PhoneControlStatus.RUNNING
                else -> PhoneControlStatus.STANDBY
            }
            it.copy(status = st)
        }
        syncOverlayService()
        val s = _ui.value
        if (s.enabled && s.serviceConnected && !emergencyStopped) {
            showNotification(if (busy) "AI 控机执行中" else "AI 控机运行中")
        } else {
            appContext?.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
        }
    }

    private fun shouldPoll(): Boolean {
        val s = _ui.value
        return s.enabled && s.serviceConnected && !emergencyStopped && PhoneControlAccessibilityService.instance != null
    }

    private fun ensureLoop() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch { pollLoop() }
    }

    internal fun isEpochActive(currentEpoch: Long, myEpoch: Long, stopped: Boolean): Boolean =
        !stopped && currentEpoch == myEpoch

    private fun cancelActiveCommand() {
        commandEpoch.incrementAndGet()
        activeCommandJob?.cancel()
        activeCommandJob = null
    }

    private const val TURBO_WINDOW_MS = 95_000L
    private const val TURBO_POLL_TIMEOUT_MS = 1_200
    private const val TURBO_CLIENT_WAIT_CAP_MS = 3_800L
    private const val IDLE_CLIENT_WAIT_CAP_MS = 15_500L

    /**
     * 激活控机极速防冻结窗口（默认 95 秒，任务完成/停止立即释放）：
     * - 持有短时 PARTIAL_WAKE_LOCK 与低延迟 WifiLock，防止切到京东等前台重应用后被国产系统后台冻结 CPU 与网络；
     * - 轮询自动从 8 秒长挂起切为 1.2 秒高频短轮询，并打断旧的慢速空闲轮询立即重发新连接。
     */
    @Suppress("DEPRECATION")
    private fun activateTurboWindow(durationMs: Long = TURBO_WINDOW_MS, wakeIdlePoll: Boolean = false) {
        val safeMs = durationMs.coerceIn(5_000L, 180_000L)
        turboUntilRealtimeMs = maxOf(turboUntilRealtimeMs, SystemClock.elapsedRealtime() + safeMs)
        val ctx = appContext
        if (ctx != null) {
            synchronized(wakeLockGuard) {
                runCatching {
                    val pm = ctx.getSystemService(PowerManager::class.java)
                    if (pm != null) {
                        val wl = cpuWakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dshmuscle:phone-control-turbo").apply {
                            setReferenceCounted(false)
                            cpuWakeLock = this
                        }
                        wl.acquire(safeMs)
                    }
                    val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
                    if (wm != null) {
                        val mode = if (Build.VERSION.SDK_INT >= 29) {
                            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        } else {
                            WifiManager.WIFI_MODE_FULL_HIGH_PERF
                        }
                        val wfl = wifiPerfLock ?: wm.createWifiLock(mode, "dshmuscle:phone-control-wifi").apply {
                            setReferenceCounted(false)
                            wifiPerfLock = this
                        }
                        if (!wfl.isHeld) wfl.acquire()
                    }
                }
            }
            lockReleaseJob?.cancel()
            lockReleaseJob = scope.launch {
                delay(safeMs + 500L)
                if (SystemClock.elapsedRealtime() >= turboUntilRealtimeMs && !busy) {
                    releaseTurboLocks()
                }
            }
        }
        if (wakeIdlePoll && activeCommandJob == null) {
            activeIdlePollJob?.cancel()
        }
    }

    private fun releaseTurboLocks() {
        turboUntilRealtimeMs = 0L
        lockReleaseJob?.cancel()
        lockReleaseJob = null
        synchronized(wakeLockGuard) {
            runCatching { if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release() }
            runCatching { if (wifiPerfLock?.isHeld == true) wifiPerfLock?.release() }
        }
    }

    private fun stopLoop() {
        cancelActiveCommand()
        activeIdlePollJob?.cancel()
        activeIdlePollJob = null
        releaseTurboLocks()
        loopJob?.cancel()
        loopJob = null
        busy = false
        pendingConfirm?.complete(false)
        refreshStatus()
    }

    fun setPushMode(enabled: Boolean) {
        pushModeEnabled = enabled
        if (enabled) {
            activeIdlePollJob?.cancel()
            activeIdlePollJob = null
        }
    }

    /**
     * Executes an incoming zero-polling Muscle Link `PhonePush` command through the exact
     * same accessibility, confirmation, and audit guardrails as the legacy HTTP poll loop.
     */
    suspend fun handlePushCommand(pushId: String, rawCommand: JSONObject): JSONObject {
        val cmdType = rawCommand.optString("type").ifBlank { rawCommand.optString("action") }.trim()
        if (cmdType.isBlank()) {
            return JSONObject().put("ok", false).put("code", "bad_request").put("error", "缺少指令类型")
        }
        val payload = rawCommand.optJSONObject("payload") ?: rawCommand
        // Emergency stop must ALWAYS latch even when accessibility service is disconnected or control is off.
        if (cmdType == "emergency_stop") {
            val reason = payload.optString("reason").ifBlank { "remote" }
            emergencyStop(reason, notifyHost = false)
            auditLog.record("emergency_stop", "", "", PhoneControlAuditOutcome.ALLOWED, reason)
            return JSONObject().put("ok", true).put("data", JSONObject().put("stopped", true))
        }
        val svc = PhoneControlAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("code", "accessibility_offline").put("error", "无障碍服务未连接")
        if (!_ui.value.enabled || emergencyStopped) {
            return JSONObject().put("ok", false).put("code", "control_disabled").put("error", "AI 控机未开启或已急停")
        }
        val cmdId = rawCommand.optString("id").ifBlank { pushId }
        val cmd = PhoneCommand(id = cmdId, type = cmdType, payload = payload)

        activateTurboWindow()
        val myEpoch = commandEpoch.get()
        val cached = synchronized(recentOutcomes) { recentOutcomes[cmd.id] }
        if (cached != null) {
            val replayData = cached.compactDataJson?.let { runCatching { JSONObject(it) }.getOrNull() }
            return if (cached.ok) {
                JSONObject().put("ok", true).put("data", replayData ?: JSONObject.NULL)
            } else {
                JSONObject().put("ok", false).put("error", cached.error ?: "phone command failed")
            }
        }
        val acquired = synchronized(inFlightCmdIds) { inFlightCmdIds.add(cmd.id) }
        if (!acquired) {
            return JSONObject().put("ok", false).put("code", "duplicate_in_flight").put("error", "指令正在执行中")
        }
        busy = true
        _ui.update { it.copy(currentAction = actionLabel(cmd)) }
        refreshStatus()
        var ok = false
        var data: JSONObject? = null
        var error: String? = null
        var cancelledErr: CancellationException? = null
        try {
            coroutineScope {
                val job = launch {
                    try {
                        data = withTimeoutOrNull(commandTimeoutMsFor(cmd.type)) { handle(svc, cmd, myEpoch) }
                            ?: throw IllegalStateException("手机执行 ${cmd.type} 超时")
                        ok = true
                    } catch (e: CancellationException) {
                        cancelledErr = e
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: e.javaClass.simpleName
                    }
                }
                activeCommandJob = job
                try {
                    job.join()
                } finally {
                    if (activeCommandJob === job) activeCommandJob = null
                }
            }
            cancelledErr?.let { throw it }
            if (!isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) {
                return JSONObject().put("ok", false).put("code", "emergency_stopped").put("error", "指令已被急停中止")
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            synchronized(inFlightCmdIds) { inFlightCmdIds.remove(cmd.id) }
            if (commandEpoch.get() == myEpoch) {
                busy = false
                _ui.update { it.copy(currentAction = "") }
            }
            refreshStatus()
            if (cmd.type == "notify") {
                releaseTurboLocks()
            }
        }
        if (isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) {
            recordCommandOutcome(cmd.id, ok, data, error)
        }
        return if (ok) {
            JSONObject().put("ok", true).put("data", data ?: JSONObject.NULL)
        } else {
            JSONObject().put("ok", false).put("error", error ?: "phone command failed")
        }
    }

    private suspend fun pollLoop() {
        while (scope.isActive && _ui.value.enabled && !emergencyStopped) {
            if (pushModeEnabled) {
                delay(1500)
                continue
            }
            val sid = sessionProvider()
            val svc = PhoneControlAccessibilityService.instance
            if (sid == null || svc == null || !shouldPoll()) {
                delay(1500)
                continue
            }
            val inTurbo = SystemClock.elapsedRealtime() < turboUntilRealtimeMs
            val serverPollMs = if (inTurbo) TURBO_POLL_TIMEOUT_MS else PhoneControlProtocol.DEFAULT_POLL_TIMEOUT_MS
            val clientWaitCapMs = if (inTurbo) TURBO_CLIENT_WAIT_CAP_MS else IDLE_CLIENT_WAIT_CAP_MS
            val line = PhoneControlProtocol.buildPoll(deviceInfo(svc), timeoutMs = serverPollMs)
            // 使用独立 IO async 任务包裹底层可能阻塞的 JNI/Socket 调用：
            // 一旦切后台导致单条连接假死超过 clientWaitCapMs，主轮询协程立即脱身重发新轮询，绝不被阻塞 40–60 秒！
            val pollDeferred = scope.async(Dispatchers.IO) { executor(sid, line) }
            activeIdlePollJob = pollDeferred
            var timedOutOrWoken = false
            val raw = try {
                withTimeoutOrNull(clientWaitCapMs) { pollDeferred.await() }.also {
                    if (it == null) timedOutOrWoken = true
                }
            } catch (e: CancellationException) {
                if (!scope.isActive || !_ui.value.enabled || emergencyStopped) {
                    pollDeferred.cancel()
                    throw e
                }
                // 被 activateTurboWindow 主动唤醒以立即切换为 1.2s 极速轮询
                timedOutOrWoken = true
                null
            } catch (e: Exception) {
                delay(if (inTurbo) 450 else 2500)
                continue
            } finally {
                if (activeIdlePollJob === pollDeferred) activeIdlePollJob = null
                if (timedOutOrWoken) pollDeferred.cancel()
            }
            if (raw == null) {
                if (timedOutOrWoken && !pollDeferred.isCompleted) {
                    runCatching { onPollStalled?.invoke() }
                }
                delay(if (inTurbo) 80 else 400)
                continue
            }
            when (val r = PhoneControlProtocol.parsePollResponse(raw)) {
                is PollResponse.Idle -> delay(if (SystemClock.elapsedRealtime() < turboUntilRealtimeMs) 80 else 400)
                is PollResponse.Failure -> delay(if (SystemClock.elapsedRealtime() < turboUntilRealtimeMs) 500 else 2500)
                is PollResponse.Command -> {
                    activateTurboWindow()
                    val myEpoch = commandEpoch.get()
                    val job = scope.launch { runCommand(sid, svc, r.command, myEpoch) }
                    activeCommandJob = job
                    job.join()
                    if (activeCommandJob === job) activeCommandJob = null
                    if (r.command.type == "notify" || r.command.type == "emergency_stop") {
                        releaseTurboLocks()
                    }
                }
            }
        }
    }

    private fun deviceInfo(svc: PhoneControlAccessibilityService) = PhoneDeviceInfo(
        model = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        sdk = Build.VERSION.SDK_INT,
        accessibilityEnabled = true,
        controlEnabled = _ui.value.enabled,
        emergencyStopped = emergencyStopped,
        currentPackage = svc.currentPackage(),
    )

    internal fun stripHeavyFieldsForReplay(data: JSONObject?): String? {
        if (data == null) return null
        val copy = JSONObject(data.toString())
        copy.remove("screenshotBase64")
        copy.optJSONObject("observation")?.remove("screenshotBase64")
        return copy.toString()
    }

    private fun recordCommandOutcome(id: String, ok: Boolean, data: JSONObject?, error: String?) {
        val outcome = CachedCommandOutcome(ok, stripHeavyFieldsForReplay(data), error)
        synchronized(recentOutcomes) {
            recentOutcomes.remove(id)
            recentOutcomes[id] = outcome
            while (recentOutcomes.size > 32) {
                val oldestKey = recentOutcomes.keys.iterator().next()
                recentOutcomes.remove(oldestKey)
            }
        }
    }

    private suspend fun runCommand(
        sid: String,
        svc: PhoneControlAccessibilityService,
        cmd: PhoneCommand,
        myEpoch: Long,
    ) {
        if (!isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) return
        val cached = synchronized(recentOutcomes) { recentOutcomes[cmd.id] }
        if (cached != null) {
            val replayData = cached.compactDataJson?.let { runCatching { JSONObject(it) }.getOrNull() }
            runCatching { sendResultSmart(sid, cmd.id, cached.ok, replayData, cached.error, myEpoch) }
            return
        }
        val acquired = synchronized(inFlightCmdIds) { inFlightCmdIds.add(cmd.id) }
        if (!acquired) return
        busy = true
        _ui.update { it.copy(currentAction = actionLabel(cmd)) }
        refreshStatus()
        var ok = false
        var data: JSONObject? = null
        var error: String? = null
        try {
            data = withTimeoutOrNull(commandTimeoutMsFor(cmd.type)) { handle(svc, cmd, myEpoch) }
                ?: throw IllegalStateException("手机执行 ${cmd.type} 超时")
            ok = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            synchronized(inFlightCmdIds) { inFlightCmdIds.remove(cmd.id) }
            if (commandEpoch.get() == myEpoch) {
                busy = false
                _ui.update { it.copy(currentAction = "") }
            }
        }
        if (!isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) return
        recordCommandOutcome(cmd.id, ok, data, error)
        refreshStatus()
        try {
            sendResultSmart(sid, cmd.id, ok, data, error, myEpoch)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (!isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) return
            // 仅在极端网络异常或旧版电脑插件不认识 result_chunk 时降级发极简回执，避免电脑端干等超时
            val minimal = if (ok && data != null) {
                JSONObject().apply {
                    for (k in listOf("action", "done", "package", "closedPackage", "skipped", "stopped")) {
                        if (data.has(k)) put(k, data.opt(k))
                    }
                }
            } else null
            runCatching {
                if (isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) {
                    executor(sid, PhoneControlProtocol.buildSafeResult(cmd.id, ok, minimal, error, maxBytes = 1_600))
                }
            }
        }
    }

    /**
     * 智能高速回传结果：
     * - 短回执（<= 1850 字符）单条命令直发；
     * - 大回执（如截屏或超大控件树）优先通过 DSH 原生 fileUploads/upload 单次整包上传 + result_attachment 引用
     *   （在阿里云公网中转与局域网直连上彻底告别 30–50 片分片往返！）；
     * - 若旧版电脑端尚未支持附件回执或上传异常，自动无感降级到 8 路并发分片发送。
     */
    private suspend fun sendResultSmart(
        sid: String,
        cmdId: String,
        ok: Boolean,
        data: JSONObject?,
        error: String?,
        myEpoch: Long,
    ) {
        if (!isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) return
        val fullCmd = PhoneControlProtocol.buildSafeResult(cmdId, ok, data, error)
        if (fullCmd.length <= PhoneControlProtocol.MAX_SINGLE_COMMAND_CHARS) {
            if (isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) executor(sid, fullCmd)
            return
        }
        val uploader = bulkUploader
        val execAtt = execWithAttachments
        if (hostSupportsAttachmentResult && uploader != null && execAtt != null && isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) {
            val rawJson = fullCmd.removePrefix(PhoneControlProtocol.COMMAND_PREFIX)
            val bytes = rawJson.toByteArray(Charsets.UTF_8)
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val uploaded = runCatching {
                val receiptId = uploader(sid, "pb-result-$cmdId.json", b64, bytes.size.toLong())
                if (!isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) return
                if (receiptId.isNullOrBlank()) error("empty receiptId")
                val resp = execAtt(sid, PhoneControlProtocol.buildResultAttachment(cmdId), listOf(receiptId))
                if (resp != null && (resp.contains("does not accept attachments", ignoreCase = true) || resp.contains("unknown action", ignoreCase = true))) {
                    hostSupportsAttachmentResult = false
                    error("host does not support result_attachment")
                }
                true
            }
            if (uploaded.isSuccess) return
            if (!isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) return
            val errMsg = uploaded.exceptionOrNull()?.message.orEmpty()
            if (errMsg.contains("does not accept attachments", ignoreCase = true) ||
                errMsg.contains("unknown action", ignoreCase = true) ||
                errMsg.contains("METHOD_NOT_ALLOWED", ignoreCase = true)
            ) {
                hostSupportsAttachmentResult = false
            }
        }
        if (!isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) return
        val lines = PhoneControlProtocol.buildChunkedSafeResults(cmdId, ok, data, error)
        sendResultChunks(sid, lines, myEpoch)
    }

    /**
     * 高速可靠发送分片回执：
     * - 1–2 片直接串行发送；
     * - 多片（如视觉截图 28–50 片）先发首片探活旧宿主，中间片按 8 路滑动窗口并发发送，末片收尾触发重组，
     *   在云中继上把截图上传耗时压到 ~0.4–0.6 秒。
     */
    private suspend fun sendResultChunks(sid: String, lines: List<String>, myEpoch: Long) {
        if (lines.isEmpty()) return
        if (lines.size <= 2) {
            for (line in lines) {
                if (!isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) return
                val resp = executor(sid, line)
                if (lines.size > 1 && resp != null && resp.contains("unknown action")) {
                    throw IllegalStateException("legacy host does not support result_chunk")
                }
            }
            return
        }
        if (!isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) return
        val firstResp = executor(sid, lines.first())
        if (firstResp != null && firstResp.contains("unknown action")) {
            throw IllegalStateException("legacy host does not support result_chunk")
        }
        val middle = lines.subList(1, lines.size - 1)
        val gate = Semaphore(8)
        coroutineScope {
            middle.map { chunk ->
                async {
                    gate.withPermit {
                        if (isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) executor(sid, chunk)
                    }
                }
            }.awaitAll()
        }
        if (isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) {
            executor(sid, lines.last())
        }
    }

    private fun actionLabel(cmd: PhoneCommand): String = when (cmd.type) {
        "observe", "status" -> "看屏中…"
        "act_batch" -> "连招执行中…"
        "act" -> when (cmd.payload.optString("action").ifBlank { cmd.payload.optString("type") }) {
            "tap", "click", "long_press", "long_click" -> "点击中…"
            "swipe", "scroll", "drag" -> "滑动中…"
            "input", "type", "set_text", "input_text" -> "输入文字…"
            "open_app", "launch", "launch_app" -> "打开应用中…"
            "open_search" -> "打开搜索…"
            "navigate_home" -> "返回首页…"
            "close_app" -> "关闭应用中…"
            "back", "home", "recents" -> "导航中…"
            else -> "操作中…"
        }
        else -> "处理中…"
    }

    // ---- 悬浮语音球 ----

    private fun setVoice(phase: VoiceOrbPhase, hint: String = "") {
        _ui.update { it.copy(voiceOrbPhase = phase, voiceStatusHint = hint) }
    }

    fun setRecordingPhase(cancelReady: Boolean) {
        setVoice(if (cancelReady) VoiceOrbPhase.CANCEL_READY else VoiceOrbPhase.RECORDING)
    }

    fun resetVoicePhase() = setVoice(VoiceOrbPhase.IDLE)

    fun showVoiceError(hint: String) {
        setVoice(VoiceOrbPhase.ERROR, hint)
        voiceJob?.cancel()
        voiceJob = scope.launch {
            delay(VOICE_RESET_MS)
            setVoice(VoiceOrbPhase.IDLE)
        }
    }

    fun showVoiceResult(summary: String, durationMs: Long = 6_500L, speak: Boolean = true) {
        val clean = PhoneControlProtocol.sanitizeUtf16(summary).trim().take(72)
        if (clean.isEmpty()) return
        setVoice(VoiceOrbPhase.RESULT, clean)
        if (speak) runCatching { onResultSummarySpoken?.invoke(clean) }
        voiceJob?.cancel()
        voiceJob = scope.launch {
            delay(durationMs.coerceIn(2_000L, 12_000L))
            setVoice(VoiceOrbPhase.IDLE)
        }
    }

    fun submitVoiceRecording(wavBytes: ByteArray) {
        // 趁悬浮球松手触摸活跃期立即开启防冻结锁与极速轮询窗口，防止切到第三方应用后被系统冻结后台网络
        activateTurboWindow(wakeIdlePoll = false)
        voiceJob?.cancel()
        voiceJob = scope.launch {
            setVoice(VoiceOrbPhase.TRANSCRIBING)
            val text = try {
                transcribeAudio(wavBytes).trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                releaseTurboLocks()
                setVoice(VoiceOrbPhase.ERROR, TextLocalization.localizeThrowable(e, "识别失败").take(30))
                delay(VOICE_RESET_MS)
                setVoice(VoiceOrbPhase.IDLE)
                return@launch
            }
            if (text.isBlank()) {
                releaseTurboLocks()
                setVoice(VoiceOrbPhase.ERROR, "未识别到清晰语音")
            } else {
                val svc = PhoneControlAccessibilityService.instance
                val localAction = PhoneLocalVoiceRouter.match(text, svc?.currentPackage())
                // 用户本人亲自按住悬浮球发出新的非急停指令时，自动解除之前的急停锁并恢复轮询，绝不把用户锁死
                if (localAction != LocalVoiceAction.EmergencyStop && (emergencyStopped || !_ui.value.enabled)) {
                    resumeAfterUserVoice()
                }
                if (localAction != null && svc != null) {
                    val handledLocally = handleLocalVoiceAction(svc, text, localAction)
                    if (handledLocally) {
                        releaseTurboLocks()
                        delay(VOICE_RESET_MS)
                        setVoice(VoiceOrbPhase.IDLE)
                        return@launch
                    }
                }
                val preLaunch = if (localAction == null && svc != null) {
                    PhoneLocalVoiceRouter.extractCompoundPreLaunch(text, svc.currentPackage())
                } else null
                var preLaunchedPkg: String? = null
                if (preLaunch != null && svc != null) {
                    val preStartMs = SystemClock.elapsedRealtime()
                    val preParams = JSONObject().apply {
                        if (!preLaunch.packageName.isNullOrBlank()) put("packageName", preLaunch.packageName)
                        put("appName", preLaunch.appName)
                    }
                    setVoice(VoiceOrbPhase.DISPATCHED, "正在打开：${preLaunch.appName}")
                    val launchRes = runCatching { svc.act("launch_app", preParams) }.getOrNull()
                    if (launchRes != null) {
                        preLaunchedPkg = launchRes.optString("package").takeIf { it.isNotBlank() } ?: preLaunch.packageName
                        svc.waitForUiSettle(preStartMs, minWaitMs = 240L, maxWaitMs = 750L, quietMs = 140L, noEventCapMs = 520L)
                    }
                }
                val sid = sessionProvider()
                val result = if (sid.isNullOrBlank()) {
                    releaseTurboLocks()
                    Result.failure(IllegalStateException("请先连接电脑端并保持在线"))
                } else {
                    cancelActiveCommand()
                    // 打断切后台前挂着的旧慢速轮询，立刻用新连接启动 1.2s 高频短轮询接单
                    activateTurboWindow(wakeIdlePoll = true)
                    try {
                        val livePkg = svc?.currentPackage()
                        val effectivePkg = if (livePkg.isNullOrBlank() || livePkg == "com.android.systemui" || livePkg == appContext?.packageName) {
                            preLaunchedPkg ?: livePkg
                        } else {
                            livePkg
                        }
                        val reqId = java.util.UUID.randomUUID().toString()
                        val raw = executor(
                            sid,
                            PhoneControlProtocol.buildVoiceTask(text, effectivePkg, autoResume = true, requestId = reqId),
                        )
                        PhoneControlProtocol.parseVoiceTaskResponse(raw).map { Unit }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        releaseTurboLocks()
                        val friendly = PhoneControlProtocol.friendlyErrorFromThrowable(e, "派发失败")
                        Result.failure(IllegalStateException(friendly, e))
                    }
                }
                result.fold(
                    onSuccess = { setVoice(VoiceOrbPhase.DISPATCHED, "极速执行：${text.take(12)}") },
                    onFailure = { setVoice(VoiceOrbPhase.ERROR, TextLocalization.localizeThrowable(it, "派发失败").take(30)) },
                )
            }
            delay(VOICE_RESET_MS)
            setVoice(VoiceOrbPhase.IDLE)
        }
    }

    private suspend fun handleLocalVoiceAction(
        svc: PhoneControlAccessibilityService,
        spokenText: String,
        action: LocalVoiceAction,
    ): Boolean {
        when (action) {
            LocalVoiceAction.EmergencyStop -> {
                emergencyStop("voice")
                setVoice(VoiceOrbPhase.DISPATCHED, "已急停")
            }
            LocalVoiceAction.Back -> execLocalNav(svc, "back", spokenText)
            LocalVoiceAction.Home -> execLocalNav(svc, "home", spokenText)
            LocalVoiceAction.Recents -> execLocalNav(svc, "recents", spokenText)
            LocalVoiceAction.CloseApp -> execLocalNav(svc, "close_app", spokenText)
            is LocalVoiceAction.LaunchApp -> {
                val params = JSONObject().apply {
                    if (!action.packageName.isNullOrBlank()) put("packageName", action.packageName)
                    put("appName", action.appName)
                }
                val r = runCatching { svc.act("launch_app", params) }
                if (r.isSuccess) {
                    setVoice(VoiceOrbPhase.DISPATCHED, "已打开：${action.appName}")
                } else {
                    // 端侧找不到（可能是口语简称、泛称如「炒股软件」或语音错字）：自动升级交给电脑端 AI 对照已装应用清单挑选
                    return false
                }
            }
            is LocalVoiceAction.DualInstancePick -> {
                val targetKey = if (action.side == "left") ":id/main" else ":id/clone"
                val sideLabel = if (action.side == "left") "左边" else "右边"
                val result = runCatching {
                    val obs = svc.observe(false, 20)
                    val nodes = obs.optJSONArray("nodes")
                    var targetNodeId: String? = null
                    if (nodes != null) {
                        for (i in 0 until nodes.length()) {
                            val node = nodes.optJSONObject(i) ?: continue
                            if (node.optString("viewId").contains(targetKey)) {
                                targetNodeId = node.optString("id").takeIf { it.isNotBlank() }
                                break
                            }
                        }
                    }
                    val nodeId = targetNodeId ?: error("未找到${sideLabel}选项")
                    svc.act("click", JSONObject().put("nodeId", nodeId))
                }
                result.fold(
                    onSuccess = { setVoice(VoiceOrbPhase.DISPATCHED, "已打开$sideLabel") },
                    onFailure = { setVoice(VoiceOrbPhase.ERROR, TextLocalization.localizeThrowable(it, "操作失败").take(30)) },
                )
            }
        }
        return true
    }

    private suspend fun execLocalNav(svc: PhoneControlAccessibilityService, navAction: String, spokenText: String) {
        runCatching { svc.act(navAction, JSONObject()) }.fold(
            onSuccess = { setVoice(VoiceOrbPhase.DISPATCHED, "已执行：${spokenText.take(12)}") },
            onFailure = { setVoice(VoiceOrbPhase.ERROR, TextLocalization.localizeThrowable(it, "执行失败").take(30)) },
        )
    }

    internal fun commandTimeoutMsFor(cmdType: String): Long = when (cmdType) {
        "act_batch" -> 46_000L
        "act" -> 41_000L
        "observe" -> 22_000L
        else -> 15_000L
    }

    internal fun resolveObserveLastTap(
        payload: JSONObject,
        observeShot: Boolean,
        resolvedTap: JSONArray?,
    ): Pair<Double?, Double?> {
        val fallbackX = if (observeShot && resolvedTap != null && resolvedTap.length() == 2) {
            resolvedTap.optDouble(0, Double.NaN).takeIf { it.isFinite() }
        } else null
        val fallbackY = if (observeShot && resolvedTap != null && resolvedTap.length() == 2) {
            resolvedTap.optDouble(1, Double.NaN).takeIf { it.isFinite() }
        } else null
        val rx = optFiniteDouble(payload, "lastTapRx") ?: fallbackX
        val ry = optFiniteDouble(payload, "lastTapRy") ?: fallbackY
        return rx to ry
    }

    private fun optFiniteDouble(obj: JSONObject, key: String): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val v = obj.optDouble(key, Double.NaN)
        return if (v.isFinite()) v else null
    }

    private suspend fun handle(
        svc: PhoneControlAccessibilityService,
        cmd: PhoneCommand,
        myEpoch: Long,
    ): JSONObject = when (cmd.type) {
        "status" -> JSONObject().put("device", JSONObject().apply {
            val d = deviceInfo(svc)
            put("model", d.model).put("sdk", d.sdk).put("currentPackage", d.currentPackage ?: JSONObject.NULL)
        })
        "observe" -> svc.observe(
            includeScreenshot = cmd.payload.optBoolean("includeScreenshot", false),
            maxNodes = cmd.payload.optInt("maxNodes", PhoneControlProtocol.DEFAULT_MAX_NODES),
            lastTapRx = optFiniteDouble(cmd.payload, "lastTapRx"),
            lastTapRy = optFiniteDouble(cmd.payload, "lastTapRy"),
        )
        "list_apps" -> svc.listAppsJson(cmd.payload.optInt("limit", 100))
        "act_batch" -> handleActBatch(svc, cmd.payload, myEpoch)
        "act" -> {
            val action = cmd.payload.optString("action").ifBlank { cmd.payload.optString("type") }
            val params = cmd.payload.optJSONObject("params") ?: cmd.payload
            val input = svc.guardInput(action, params)
            val summary = input.targetText.orEmpty().ifBlank { input.inputText.orEmpty() }.take(40)
            var outcome = PhoneControlAuditOutcome.ALLOWED
            var detail = ""
            try {
                val decision = PhoneControlGuard.evaluate(input)
                if (decision.needsConfirm) {
                    detail = decision.reason
                    if (!requestConfirmation(action, summary, decision.reason)) {
                        outcome = PhoneControlAuditOutcome.DENIED
                        if (emergencyStopped) throw CancellationException("emergency stop")
                        throw IllegalStateException(PhoneControlGuard.DENY_ERROR)
                    }
                    outcome = PhoneControlAuditOutcome.CONFIRMED
                }
                val actionStartMs = SystemClock.elapsedRealtime()
                val actResult = svc.act(action, params)
                val postActMs = SystemClock.elapsedRealtime()
                val observeAfter = cmd.payload.optBoolean("observeAfter", false)
                if (observeAfter && isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) {
                    val settleUi = cmd.payload.optBoolean("settleUi", true)
                    if (settleUi) {
                        when {
                            action == "launch_app" -> svc.waitForUiSettle(actionStartMs, minWaitMs = 280L, maxWaitMs = 1_250L, quietMs = 160L, noEventCapMs = 950L)
                            action == "open_search" || (action == "input_text" && actResult.optBoolean("submitted", false)) ->
                                svc.waitForUiSettle(postActMs, minWaitMs = 380L, maxWaitMs = 1_350L, quietMs = 170L, noEventCapMs = 720L)
                            action == "navigate_home" -> svc.waitForUiSettle(postActMs, minWaitMs = 180L, maxWaitMs = 800L, quietMs = 130L, noEventCapMs = 450L)
                            action == "swipe" -> svc.waitForUiSettle(actionStartMs, minWaitMs = 120L, maxWaitMs = 500L, quietMs = 110L, noEventCapMs = 200L)
                            else -> svc.waitForUiSettle(actionStartMs, minWaitMs = 90L, maxWaitMs = 650L, quietMs = 110L, noEventCapMs = 220L)
                        }
                    } else {
                        val delayMs = cmd.payload.optInt("observeDelayMs", 220).coerceIn(0, 1500).toLong()
                        if (delayMs > 0) delay(delayMs)
                    }
                    val maxNodes = cmd.payload.optInt("maxNodes", 120).coerceIn(1, PhoneControlProtocol.HARD_MAX_NODES)
                    val observeShot = cmd.payload.optBoolean("observeScreenshot", false)
                    val (lastTapRx, lastTapRy) = resolveObserveLastTap(cmd.payload, observeShot, actResult.optJSONArray("resolvedTap"))
                    runCatching { svc.observe(observeShot, maxNodes, lastTapRx, lastTapRy) }.getOrNull()?.let { actResult.put("observation", it) }
                }
                actResult
            } catch (e: CancellationException) {
                if (outcome == PhoneControlAuditOutcome.ALLOWED) outcome = PhoneControlAuditOutcome.FAILED
                if (detail.isBlank()) detail = e.message.orEmpty()
                throw e
            } catch (e: Exception) {
                if (outcome != PhoneControlAuditOutcome.DENIED) outcome = PhoneControlAuditOutcome.FAILED
                detail = e.message ?: e.javaClass.simpleName
                throw e
            } finally {
                auditLog.record(action, input.packageName.orEmpty(), summary, outcome, detail)
            }
        }
        "notify" -> {
            val text = cmd.payload.optString("text").trim()
            val durationMs = cmd.payload.optLong("durationMs", 6_500L)
            if (text.isNotEmpty()) showVoiceResult(text, durationMs, speak = true)
            JSONObject().put("shown", text.isNotEmpty())
        }
        "emergency_stop" -> {
            val reason = cmd.payload.optString("reason").ifBlank { "remote" }
            emergencyStop(reason, notifyHost = false)
            auditLog.record("emergency_stop", "", "", PhoneControlAuditOutcome.ALLOWED, reason)
            JSONObject().put("stopped", true)
        }
        else -> throw IllegalArgumentException("不支持的指令类型：${cmd.type}")
    }

    /** 端侧确定性批量连招执行器：每步逐一过安全护栏，遇报错或意外切应用立刻熔断并返回最新屏幕。 */
    private suspend fun handleActBatch(
        svc: PhoneControlAccessibilityService,
        payload: JSONObject,
        myEpoch: Long,
    ): JSONObject {
        val steps = payload.optJSONArray("steps") ?: JSONArray()
        val total = minOf(steps.length(), 5)
        if (total <= 0) throw IllegalArgumentException("批量步骤不能为空")
        val stopOnPkgChange = payload.optBoolean("stopOnPkgChange", true)
        val initialPkg = svc.currentPackage()
        val stepResults = JSONArray()
        var completed = 0
        var stoppedReason: String? = null
        var lastResolvedTap: JSONArray? = null

        for (i in 0 until total) {
            if (!isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) {
                stoppedReason = if (emergencyStopped) "emergency_stop" else "cancelled"
                break
            }
            val step = steps.optJSONObject(i) ?: continue
            val action = step.optString("action").ifBlank { step.optString("type") }
            if (action.isBlank()) continue
            val input = svc.guardInput(action, step)
            val summary = input.targetText.orEmpty().ifBlank { input.inputText.orEmpty() }.take(40)
            var outcome = PhoneControlAuditOutcome.ALLOWED
            var detail = ""
            try {
                val decision = PhoneControlGuard.evaluate(input)
                if (decision.needsConfirm) {
                    detail = decision.reason
                    if (!requestConfirmation(action, summary, decision.reason)) {
                        outcome = PhoneControlAuditOutcome.DENIED
                        stoppedReason = "guard_denied:$action"
                        break
                    }
                    outcome = PhoneControlAuditOutcome.CONFIRMED
                }
                val t0 = SystemClock.elapsedRealtime()
                val res = svc.act(action, step)
                res.optJSONArray("resolvedTap")?.let { lastResolvedTap = it }
                stepResults.put(JSONObject().put("index", i).put("action", action).put("done", true))
                completed++
                val stepDelay = step.optInt("delayMs", -1)
                if (stepDelay > 0) {
                    delay(stepDelay.coerceAtMost(1_200).toLong())
                } else {
                    svc.waitForUiSettle(t0, minWaitMs = 80L, maxWaitMs = 420L, quietMs = 95L, noEventCapMs = 170L)
                }
                if (stopOnPkgChange && i < total - 1) {
                    val curPkg = svc.currentPackage()
                    if (!initialPkg.isNullOrBlank() && !curPkg.isNullOrBlank() && curPkg != initialPkg) {
                        stoppedReason = "package_changed:$curPkg"
                        break
                    }
                }
            } catch (e: CancellationException) {
                outcome = PhoneControlAuditOutcome.FAILED
                detail = e.message.orEmpty()
                throw e
            } catch (e: Exception) {
                outcome = PhoneControlAuditOutcome.FAILED
                detail = e.message ?: e.javaClass.simpleName
                stoppedReason = "step_${i}_failed:$detail"
                stepResults.put(JSONObject().put("index", i).put("action", action).put("done", false).put("error", detail))
                break
            } finally {
                auditLog.record("batch:$action", input.packageName.orEmpty(), summary, outcome, detail)
            }
        }

        val out = JSONObject()
            .put("action", "act_batch")
            .put("done", completed > 0)
            .put("completedSteps", completed)
            .put("totalSteps", total)
            .put("steps", stepResults)
        if (stoppedReason != null) out.put("stoppedEarlyReason", stoppedReason)
        if (lastResolvedTap != null) out.put("resolvedTap", lastResolvedTap)

        if (payload.optBoolean("observeAfter", true) && isEpochActive(commandEpoch.get(), myEpoch, emergencyStopped)) {
            val maxNodes = payload.optInt("maxNodes", 120).coerceIn(1, PhoneControlProtocol.HARD_MAX_NODES)
            val observeShot = payload.optBoolean("observeScreenshot", false)
            val (lastTapRx, lastTapRy) = resolveObserveLastTap(payload, observeShot, lastResolvedTap)
            runCatching { svc.observe(observeShot, maxNodes, lastTapRx, lastTapRy) }.getOrNull()?.let { out.put("observation", it) }
        }
        return out
    }

    // ---- 高危确认 ----

    private suspend fun requestConfirmation(action: String, target: String, reason: String): Boolean {
        val ctx = appContext ?: return false
        val deferred = CompletableDeferred<Boolean>()
        pendingConfirm = deferred
        val step = PhoneControlGuard.describeStep(action, target)
        pendingConfirmStep = step
        pendingConfirmReason = reason
        pendingConfirmDeadline = android.os.SystemClock.elapsedRealtime() + PhoneControlGuard.CONFIRM_TIMEOUT_MS
        try {
            postConfirmNotification(ctx, "$step\n$reason")
            runCatching {
                ctx.startActivity(
                    Intent(ctx, PhoneControlConfirmActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                )
            }
            return withTimeoutOrNull(PhoneControlGuard.CONFIRM_TIMEOUT_MS) { deferred.await() } ?: false
        } finally {
            if (pendingConfirm === deferred) pendingConfirm = null
            runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(CONFIRM_NOTIF_ID) }
            runCatching { ctx.sendBroadcast(Intent(ACTION_CONFIRM_DENY + ".close").setPackage(ctx.packageName)) }
        }
    }

    fun resolveConfirmation(allow: Boolean) {
        val d = pendingConfirm ?: return
        d.complete(allow)
        if (!allow) emergencyStop("user_denied")
    }

    fun hasPendingConfirmation(): Boolean = pendingConfirm?.isActive == true

    private fun postConfirmNotification(ctx: Context, text: String) {
        ensureChannel(ctx)
        val allow = broadcast(ctx, ACTION_CONFIRM_ALLOW, 2)
        val deny = broadcast(ctx, ACTION_CONFIRM_DENY, 3)
        val open = PendingIntent.getActivity(
            ctx, 4, Intent(ctx, PhoneControlConfirmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CH_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("AI 要在手机上做一步，等你批准")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setTimeoutAfter(PhoneControlGuard.CONFIRM_TIMEOUT_MS)
            .addAction(0, ApprovalCopy.ALLOW_ONCE, allow)
            .addAction(0, "拒绝并关闭", deny)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(CONFIRM_NOTIF_ID, n) }
    }

    /** 仅打断当前正在执行的任务，保持控机开启与后台轮询在线，随时可接下一句新指令。 */
    fun cancelCurrentTask(reason: String = "overlay_stop") {
        cancelActiveCommand()
        releaseTurboLocks()
        busy = false
        pendingConfirm?.complete(false)
        _ui.update { it.copy(currentAction = "") }
        refreshStatus()
        showVoiceResult("已停止当前任务", durationMs = 2_200L, speak = false)
        val sid = sessionProvider()
        if (sid != null) {
            scope.launch {
                runCatching { executor(sid, PhoneControlProtocol.buildCancelTask(reason)) }
            }
        }
    }

    /** 用户亲自发起新语音指令时，自动解除急停并重新激活轮询。 */
    private fun resumeAfterUserVoice() {
        emergencyStopped = false
        prefs()?.edit()?.putBoolean(KEY_ENABLED, true)?.apply()
        _ui.update { it.copy(enabled = true) }
        refreshStatus()
        ensureLoop()
    }

    // ---- 急停 ----

    fun emergencyStop(reason: String = "user", notifyHost: Boolean = true) {
        emergencyStopped = true
        cancelActiveCommand()
        releaseTurboLocks()
        busy = false
        prefs()?.edit()?.putBoolean(KEY_ENABLED, false)?.apply()
        _ui.update { it.copy(enabled = false) }
        loopJob?.cancel()
        loopJob = null
        pendingConfirm?.complete(false)
        refreshStatus()
        val sid = sessionProvider()
        if (notifyHost && sid != null) {
            scope.launch {
                runCatching { executor(sid, PhoneControlProtocol.buildEmergencyStop(reason)) }
            }
        }
    }

    // ---- 通知 ----

    fun postStatus(text: String) {
        if (_ui.value.enabled && !emergencyStopped) showNotification(text)
    }

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CH_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_ID, "AI 控机", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "AI 远程操作手机的运行状态、高危确认与紧急停止"
                    setSound(null, null)
                    enableVibration(false)
                },
            )
        }
    }

    private fun broadcast(ctx: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, code, Intent(action).setPackage(ctx.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun showNotification(text: String) {
        val ctx = appContext ?: return
        ensureChannel(ctx)
        val n = NotificationCompat.Builder(ctx, CH_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("AI 控机运行中")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(0, "紧急停止", broadcast(ctx, ACTION_EMERGENCY_STOP, 1))
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n) }
    }
}

/** 通知按钮：紧急停止 / 允许一次 / 拒绝并关闭。 */
class PhoneControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            PhoneControlBridge.ACTION_EMERGENCY_STOP -> PhoneControlBridge.emergencyStop("user")
            PhoneControlBridge.ACTION_CONFIRM_ALLOW -> PhoneControlBridge.resolveConfirmation(true)
            PhoneControlBridge.ACTION_CONFIRM_DENY -> PhoneControlBridge.resolveConfirmation(false)
            PhoneControlBridge.ACTION_TOGGLE_OVERLAY -> PhoneControlBridge.toggleOverlayFromSystem(context)
        }
    }
}
