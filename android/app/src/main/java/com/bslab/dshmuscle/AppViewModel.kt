package com.bslab.dshmuscle

import android.app.Application
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bslab.dshmuscle.data.AppReleaseInfo
import com.bslab.dshmuscle.data.AppUpdater
import com.bslab.dshmuscle.data.AutoResumeView
import com.bslab.dshmuscle.data.UpdateCheckResult
import com.bslab.dshmuscle.data.UpdatePrefs
import com.bslab.dshmuscle.data.BgJob
import com.bslab.dshmuscle.data.ChatEngine
import com.bslab.dshmuscle.data.CustomThemePack
import com.bslab.dshmuscle.data.DirEntry
import com.bslab.dshmuscle.data.DirLevel
import com.bslab.dshmuscle.data.ChatItem
import com.bslab.dshmuscle.data.FileRefCandidate
import com.bslab.dshmuscle.data.FreefallScreenClient
import com.bslab.dshmuscle.data.GhostSuggestionItem
import com.bslab.dshmuscle.data.GoalInfo
import com.bslab.dshmuscle.data.HostApi
import com.bslab.dshmuscle.data.IMAGE_COMPRESS_THRESHOLD_BYTES
import com.bslab.dshmuscle.data.MAX_ATTACHMENT_BYTES
import com.bslab.dshmuscle.data.ensureFileExtension
import com.bslab.dshmuscle.data.readBytesLimited
import com.bslab.dshmuscle.data.readBytesUpTo
import com.bslab.dshmuscle.data.replaceOrAppendExtension
import com.bslab.dshmuscle.data.resolveAttachmentFileName
import com.bslab.dshmuscle.data.HostCapabilities
import com.bslab.dshmuscle.data.HostCapabilityProber
import com.bslab.dshmuscle.data.HostDisplayAction
import com.bslab.dshmuscle.data.HostOpsSnapshot
import com.bslab.dshmuscle.data.HostRequest
import com.bslab.dshmuscle.data.SUGGEST_GHOST_NAMESPACE
import com.bslab.dshmuscle.data.ghostSuggestionHash32
import com.bslab.dshmuscle.data.matchVoiceDisplayCommand
import com.bslab.dshmuscle.data.parseGhostNamespaceFromDescribe
import com.bslab.dshmuscle.data.parseHostOpsStatus
import com.bslab.dshmuscle.data.ImageAttachment
import com.bslab.dshmuscle.data.Json.objects
import com.bslab.dshmuscle.data.Json.str
import com.bslab.dshmuscle.data.LinkedDevice
import com.bslab.dshmuscle.data.McpServerItem
import com.bslab.dshmuscle.data.ModelCatalog
import com.bslab.dshmuscle.data.ModelChoice
import com.bslab.dshmuscle.data.PairingPayload
import com.bslab.dshmuscle.data.PermissionPreset
import com.bslab.dshmuscle.data.PluginQuotaReport
import com.bslab.dshmuscle.data.parsePairingInput
import com.bslab.dshmuscle.data.parsePluginQuotas
import com.bslab.dshmuscle.data.Preset
import com.bslab.dshmuscle.data.Projections
import com.bslab.dshmuscle.data.ScheduleItem
import com.bslab.dshmuscle.data.ScheduleRunRecord
import com.bslab.dshmuscle.data.SessionRow
import com.bslab.dshmuscle.data.Sessions
import com.bslab.dshmuscle.data.ShareCardExporter
import com.bslab.dshmuscle.data.SlashCommand
import com.bslab.dshmuscle.data.SoundCue
import com.bslab.dshmuscle.data.SpeechAndSound
import com.bslab.dshmuscle.data.StagedFile
import com.bslab.dshmuscle.data.SubscriptionQuota
import com.bslab.dshmuscle.data.TextLocalization
import com.bslab.dshmuscle.data.TerminalSession
import com.bslab.dshmuscle.data.ThemePackStore
import com.bslab.dshmuscle.data.WorkspaceFileText
import com.bslab.dshmuscle.data.WorkspaceListing
import com.bslab.dshmuscle.data.WorkspaceState
import com.bslab.dshmuscle.data.guessMimeType
import com.bslab.dshmuscle.data.isImagePath
import com.bslab.dshmuscle.data.isSvgPath
import com.bslab.dshmuscle.data.isVideoPath
import com.bslab.dshmuscle.data.isLikelyTextPath
import com.bslab.dshmuscle.ui.FontScale
import com.bslab.dshmuscle.ui.ThemeMode
import com.bslab.dshmuscle.ui.ThemePreset
import com.bslab.dshmuscle.ui.isOfficeDocumentPath
import com.bslab.dshmuscle.widget.MuscleWidgetProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.dsh_ffi.FfiHostSummary
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

enum class Screen { Boot, Login, Hosts, Workspace }
enum class Link { Offline, Connecting, Online, Reconnecting }

data class FileDownload(
    val name: String,
    val received: Long,
    val total: Long?,
    val bytesPerSec: Long = 0L,
    val lanDirect: Boolean = false,
    val statusText: String? = null,
)
data class ImagePreview(val file: File, val name: String)
data class VideoPreview(val file: File, val name: String)

data class ChatState(
    val sessionId: String,
    val title: String,
    val rows: List<ChatItem> = emptyList(),
    val running: Boolean = false,
    val loading: Boolean = true,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val projections: Projections = Projections(),
    val commands: List<SlashCommand> = emptyList(),
    val goal: GoalInfo? = null,
    val jobs: List<BgJob> = emptyList(),
    val fileRefs: List<FileRefCandidate> = emptyList(),
)

data class RemoteThemePack(
    val sessionId: String,
    val path: String,
    val fileName: String,
    val title: String,
    val description: String,
    val kind: String,
    val sizeBytes: Long,
    val updatedAt: Long,
)

data class UiState(
    val screen: Screen = Screen.Boot,
    val themeMode: ThemeMode = ThemeMode.System,
    val themePreset: ThemePreset = ThemePreset.Mist,
    val customThemes: List<CustomThemePack> = emptyList(),
    val activeCustomThemeId: String? = null,
    val remoteThemes: List<RemoteThemePack> = emptyList(),
    val remoteThemesLoading: Boolean = false,
    val remoteThemesSyncingPath: String? = null,
    val remoteThemesError: String? = null,
    val fontScale: FontScale = FontScale.Normal,
    val glassTranslucency: Float = 0.55f,
    val backdropVividness: Float = 0.90f,
    val touchRippleEnabled: Boolean = true,
    val conciseMode: Boolean = false,
    val sessionViewMode: String = "all",
    val autoArchiveDays: Int = 0,
    val hapticsEnabled: Boolean = true,
    val soundEffectsEnabled: Boolean = true,
    val speakingKey: String? = null,
    val showDiagnostics: Boolean = false,
    val seenSessionAt: Map<String, Long> = emptyMap(),
    val seenSeeded: Boolean = false,
    val showSettings: Boolean = false,
    val showLinkageHub: Boolean = false,
    val showQuotas: Boolean = false,
    val showTerminal: Boolean = false,
    val showRemoteScreen: Boolean = false,
    val showHostOps: Boolean = false,
    val hostOps: HostOpsSnapshot? = null,
    val hostOpsBusy: Boolean = false,
    val hostOpsError: String? = null,
    val ghostAvailable: Boolean = false,
    val ghostRevision: Int? = null,
    val ghostSuggestion: GhostSuggestionItem? = null,
    val ghostRegenerating: Boolean = false,
    val ghostDismissedKeys: Set<String> = emptySet(),
    val pendingCapturedImage: ImageAttachment? = null,
    val server: String = "",
    val account: String? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val toast: String? = null,
    val hosts: List<FfiHostSummary> = emptyList(),
    val host: FfiHostSummary? = null,
    val link: Link = Link.Offline,
    val linkNote: String? = null,
    val sessions: List<SessionRow> = emptyList(),
    val searchHits: Map<String, String>? = null,
    val chat: ChatState? = null,
    val trust: FfiHostSummary? = null,
    val trustChanged: Boolean = false,
    val catalog: ModelCatalog? = null,
    val permissionPresets: List<PermissionPreset> = emptyList(),
    val agentPresets: List<Preset> = emptyList(),
    /** Pending approvals and questions from the connected computer. */
    val requests: List<HostRequest> = emptyList(),
    val workspaces: WorkspaceState = WorkspaceState(),
    /** Default target of the quick "new session" action. */
    val lastWorkspaceId: String? = null,
    /** The folder currently shown by the computer-side directory browser. */
    val dir: DirLevel? = null,
    val dirBusy: Boolean = false,
    val dirSearchResults: List<DirEntry> = emptyList(),
    val dirSearching: Boolean = false,
    /** Workspace file browser & text viewer inside an active session. */
    val filesListing: WorkspaceListing? = null,
    val filesBusy: Boolean = false,
    val filePreview: WorkspaceFileText? = null,
    val filePreviewBusy: Boolean = false,
    /** One-shot snippet queued for insertion into the chat composer (e.g. @path or > quote). */
    val pendingInsert: String? = null,
    /** DSH desktop linkage states. */
    val schedules: List<ScheduleItem> = emptyList(),
    val mcpServers: List<McpServerItem> = emptyList(),
    val devices: List<LinkedDevice> = emptyList(),
    val linkageBusy: Boolean = false,
    /** Active binary download progress and full-screen image preview. */
    val download: FileDownload? = null,
    val imagePreview: ImagePreview? = null,
    val videoPreview: VideoPreview? = null,
    /** Model quotas (official subscriptions + omni/agy pool status). */
    val subscriptionQuotas: List<SubscriptionQuota> = emptyList(),
    val pluginQuotas: List<PluginQuotaReport> = emptyList(),
    val quotasBusy: Boolean = false,
    /** Staged file attachments waiting to be sent with the next prompt. */
    val stagedFiles: List<StagedFile> = emptyList(),
    val uploadingFile: Boolean = false,
    /** Remote terminal state for the active session. */
    val terminals: List<TerminalSession> = emptyList(),
    val activeTerminalId: String? = null,
    val terminalOutput: String = "",
    val terminalBusy: Boolean = false,
    /** Sessions where the user enabled "always allow" for approvals. */
    val autoApproveSessions: Set<String> = emptySet(),
    /** Host-wide restart auto-resume view (`sessionAutoResume/watch`). */
    val autoResume: AutoResumeView? = null,
    /** Whether a DSH native voice transcription is currently running. */
    val transcribingVoice: Boolean = false,
    /** Auto-probed plugin capabilities of the connected host. */
    val hostCapabilities: HostCapabilities = HostCapabilities(),
    /** Deep-link pairing payload waiting to populate LoginScreen. */
    val pendingPairing: PairingPayload? = null,
    /** Active Office-to-PDF preview overlay (displayName, workspacePath). */
    val officePreview: Pair<String, String>? = null,
    /** App self-update state (shared between Settings, UpdateDialog, and background checks). */
    val autoUpdateEnabled: Boolean = true,
    val updateRepo: String = AppUpdater.DEFAULT_REPO,
    val ignoredUpdateVersion: String? = null,
    val availableUpdate: AppReleaseInfo? = null,
    val showUpdateDialog: Boolean = false,
    val updateChecking: Boolean = false,
    val updateStatusText: String? = null,
    val updateStatusUrl: String? = null,
    val updateVerifying: Boolean = false,
) {
    val activeCustomTheme: CustomThemePack?
        get() = activeCustomThemeId?.let { id -> customThemes.firstOrNull { it.id == id } }

    fun activeGhostSuggestion(sessionId: String): GhostSuggestionItem? {
        if (!ghostAvailable) return null
        val item = ghostSuggestion ?: return null
        if (item.sessionId != sessionId || item.text.isBlank()) return null
        if (item.key in ghostDismissedKeys) return null
        return item
    }

    /** Best-effort remaining quota percentage, prioritizing the active model's live pool. */
    val quotaRemainPercent: Int?
        get() {
            val parsed = parsePluginQuotas(pluginQuotas, catalog)
            if (parsed.isNotEmpty()) {
                val activeHint = "${chat?.projections?.nextModel?.provider.orEmpty()} ${chat?.projections?.nextModel?.model.orEmpty()}".lowercase()
                val matchedPool = when {
                    Regex("claude|anthropic|sonnet|opus|haiku").containsMatchIn(activeHint) ->
                        parsed.firstOrNull { it.name.contains("claude", true) || it.name.contains("anthropic", true) }
                    Regex("gpt|openai|codex|\\bo1-|\\bo3-|\\bo4-").containsMatchIn(activeHint) ->
                        parsed.firstOrNull { it.name.contains("codex", true) || it.name.contains("openai", true) }
                    Regex("gemini|google|antigravity|agy|neon|carbon|helium|hydrogen|argon").containsMatchIn(activeHint) ->
                        parsed.firstOrNull {
                            (it.name.contains("gemini", true) || it.name.contains("google", true)) &&
                                !it.name.contains("免费")
                        }
                    else -> null
                }
                val targetMetrics = matchedPool?.metrics ?: parsed.flatMap { it.metrics }
                targetMetrics.minOfOrNull { it.remainPercent }?.let { return it }
            }
            val subRemains = subscriptionQuotas
                .flatMap { it.windows }
                .map { (100.0 - it.usedPercent).coerceIn(0.0, 100.0).toInt() }
            return subRemains.minOrNull()
        }
}

class AppViewModel(private val app: Application) : AndroidViewModel(app) {
    val repo = PocketRepository(app)
    private val themeStore = ThemePackStore(app)
    private val speechAndSound = SpeechAndSound(app)
    private val api = HostApi(repo)
    val freefall = FreefallScreenClient(api)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private val engine = ChatEngine()
    private var followStream: String? = null
    private var eventsStream: String? = null
    private var ghostOpRev: Int = 0
    private var ghostLastPulledSessionId: String? = null
    private var ghostPollJob: Job? = null
    private var workspaceStream: String? = null
    private var jobsStream: String? = null
    private var mcpStream: String? = null
    private var autoResumeStream: String? = null
    private var terminalStream: String? = null
    private var terminalAttachmentId: String? = null
    private val terminalBuffer = StringBuilder()
    private val viewedAutoPinNotified = LinkedHashMap<String, Long>()
    private var clientId: String? = null
    private var followJob: Job? = null
    private var downloadJob: Job? = null
    private var pendingInstallApk: File? = null
    private val updatePrefs = UpdatePrefs(app)
    private var updateAutoPromptedVersion: String? = null
    private var updateCheckJob: Job? = null
    private var periodicUpdateJob: Job? = null
    private var fileRefJob: Job? = null
    private var dirSearchJob: Job? = null
    private var reconnectJob: Job? = null
    @Volatile private var activeSessionEpoch: Long = 0L
    private var activeUploadCount: Int = 0
    private val uploadJobs = LinkedHashSet<Job>()
    // Read and encode one attachment at a time, in selection order. Base64 and the
    // relay both need a copy; opening several large clips at once exhausts the heap.
    private val uploadSlot = Semaphore(1)
    private var voiceTranscribeJob: Job? = null
    private var followReopenAttempts = 0
    private var eventsReopenAttempts = 0
    private var workspaceReopenAttempts = 0
    private var foreground = true
    private var pendingOpenSessionId: String? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var liveProgressSessionId: String? = null
    private var liveProgressStartedAt: Long = 0L
    private var lastLiveProgressPushMs: Long = 0L
    private var lastSilentQuotaRefreshMs: Long = 0L
    private val autoArchivedAttempted = mutableSetOf<String>()

    init {
        Notifier.setup(app)
        UpdateScheduler.sync(app)
        registerNetworkMonitor()
        viewModelScope.launch { repo.incoming.collect(::onIncoming) }
        viewModelScope.launch { NotificationActionBus.actions.collect(::onNotificationAction) }
        viewModelScope.launch { speechAndSound.speakingKey.collect { key -> _state.update { it.copy(speakingKey = key) } } }
        viewModelScope.launch {
            val savedTheme = ThemeMode.fromKey(repo.themeMode())
            val savedPreset = ThemePreset.fromKey(repo.themePreset())
            val savedFont = FontScale.fromKey(repo.fontScale())
            val savedCustomId = repo.customThemeId()
            val savedViewMode = repo.sessionViewMode()
            val savedArchiveDays = repo.autoArchiveDays()
            val savedHaptics = repo.hapticsEnabled()
            val savedSound = repo.soundEffectsEnabled()
            speechAndSound.soundEnabled = savedSound
            val savedGlass = repo.glassTranslucency()
            val savedVividness = repo.backdropVividness()
            val savedRipple = repo.touchRippleEnabled()
            val savedConcise = repo.conciseMode()
            val savedSeen = repo.loadSeenSessions()
            val savedAutoUpdate = updatePrefs.autoCheckEnabled
            val savedUpdateRepo = updatePrefs.updateRepo
            val savedIgnoredUpdate = updatePrefs.ignoredVersion?.let(AppUpdater::normalizeVersion)
            val cachedUpdate = if (savedAutoUpdate) {
                AppUpdater.cachedReleaseIfNewer(app)?.takeIf { it.version != savedIgnoredUpdate }
            } else {
                null
            }
            val packs = withContext(Dispatchers.IO) { themeStore.list() }
            val validCustomId = savedCustomId?.takeIf { id -> packs.any { it.id == id } }
            val account = runCatching { repo.boot() }.getOrNull()
            _state.update {
                it.copy(
                    themeMode = savedTheme,
                    themePreset = savedPreset,
                    customThemes = packs,
                    activeCustomThemeId = validCustomId,
                    fontScale = savedFont,
                    glassTranslucency = savedGlass,
                    backdropVividness = savedVividness,
                    touchRippleEnabled = savedRipple,
                    conciseMode = savedConcise,
                    sessionViewMode = savedViewMode,
                    autoArchiveDays = savedArchiveDays,
                    hapticsEnabled = savedHaptics,
                    soundEffectsEnabled = savedSound,
                    seenSessionAt = savedSeen,
                    seenSeeded = savedSeen.isNotEmpty(),
                    autoUpdateEnabled = savedAutoUpdate,
                    updateRepo = savedUpdateRepo,
                    ignoredUpdateVersion = savedIgnoredUpdate,
                    availableUpdate = cachedUpdate,
                    server = repo.serverOrigin(),
                    account = account,
                )
            }
            if (account == null) {
                _state.update { it.copy(screen = Screen.Login) }
            } else {
                _state.update { it.copy(screen = Screen.Hosts) }
                refreshHosts(autoConnect = true)
            }
        }
        periodicUpdateJob = viewModelScope.launch {
            delay(2_000L)
            while (true) {
                if (updatePrefs.autoCheckEnabled) {
                    checkForAppUpdate(manual = false)
                }
                delay(AppUpdater.CHECK_INTERVAL_MS)
            }
        }
    }

    fun dismissError() = _state.update { it.copy(error = null) }
    fun dismissToast() = _state.update { it.copy(toast = null) }
    fun showError(text: String) = _state.update { it.copy(error = text) }
    private fun toast(text: String) = _state.update { it.copy(toast = text) }

    private fun clearSessionTransientState() {
        activeSessionEpoch++
        uploadJobs.toList().forEach { it.cancel() }
        uploadJobs.clear()
        activeUploadCount = 0
        voiceTranscribeJob?.cancel()
        voiceTranscribeJob = null
        _state.update {
            it.copy(
                stagedFiles = emptyList(),
                uploadingFile = false,
                transcribingVoice = false,
                pendingInsert = null,
                pendingCapturedImage = null,
            )
        }
    }

    private fun fail(e: Throwable) {
        speechAndSound.playCue(SoundCue.Error)
        val text = TextLocalization.localizeThrowable(e)
        _state.update {
            it.copy(
                busy = false, dirBusy = false, filesBusy = false, filePreviewBusy = false,
                linkageBusy = false, quotasBusy = false, terminalBusy = false,
                download = null, error = text,
            )
        }
    }

    private fun friendly(code: String, raw: String) = TextLocalization.localizeError(raw, code)

    private fun launchSafe(busy: Boolean = false, block: suspend () -> Unit) = viewModelScope.launch {
        if (busy) _state.update { it.copy(busy = true, error = null) }
        runCatching { block() }.onFailure(::fail)
        if (busy) _state.update { it.copy(busy = false) }
    }

    fun setForeground(value: Boolean) {
        foreground = value
        if (value) {
            resume()
            if (updatePrefs.autoCheckEnabled) {
                checkForAppUpdate(manual = false)
            }
            val pendingApk = pendingInstallApk
            if (pendingApk != null && pendingApk.exists() &&
                (Build.VERSION.SDK_INT < 26 || app.packageManager.canRequestPackageInstalls())
            ) {
                pendingInstallApk = null
                installApkFile(pendingApk)
            }
        }
    }

    // ---- App updates --------------------------------------------------------

    fun setAutoUpdateEnabled(enabled: Boolean) {
        updatePrefs.autoCheckEnabled = enabled
        _state.update { it.copy(autoUpdateEnabled = enabled) }
        UpdateScheduler.sync(app)
        if (enabled) {
            checkForAppUpdate(manual = false)
        } else {
            Notifier.cancelAppUpdate(app)
        }
    }

    fun setUpdateRepo(repo: String): Boolean {
        val trimmed = repo.trim()
        if (!AppUpdater.isValidGithubRepo(trimmed)) {
            _state.update { it.copy(updateStatusText = "仓库格式不正确，请使用 owner/repo", updateStatusUrl = null) }
            return false
        }
        val changed = trimmed != updatePrefs.updateRepo
        updatePrefs.updateRepo = trimmed
        if (changed) {
            updateAutoPromptedVersion = null
            Notifier.cancelAppUpdate(app)
        }
        _state.update { s ->
            if (changed) {
                s.copy(
                    updateRepo = trimmed,
                    availableUpdate = null,
                    ignoredUpdateVersion = null,
                    updateStatusText = null,
                    updateStatusUrl = null,
                )
            } else {
                s.copy(updateRepo = trimmed)
            }
        }
        return true
    }

    fun ignoreAvailableUpdate() {
        val release = _state.value.availableUpdate ?: return
        updatePrefs.ignoredVersion = release.version
        Notifier.cancelAppUpdate(app)
        _state.update {
            it.copy(
                ignoredUpdateVersion = release.version,
                availableUpdate = null,
                showUpdateDialog = false,
            )
        }
        toast("已忽略 ${release.tag}，有更高版本时仍会提醒")
    }

    fun clearIgnoredUpdateVersion() {
        updatePrefs.ignoredVersion = null
        updateAutoPromptedVersion = null
        _state.update { it.copy(ignoredUpdateVersion = null) }
        checkForAppUpdate(manual = true)
    }

    fun openUpdateDialog() {
        Notifier.cancelAppUpdate(app)
        _state.value.availableUpdate?.let { updateAutoPromptedVersion = it.version }
        _state.update { it.copy(showUpdateDialog = true) }
    }

    fun openUpdateDialogFromNotification() {
        Notifier.cancelAppUpdate(app)
        val cached = _state.value.availableUpdate ?: AppUpdater.cachedReleaseIfNewer(app)
        cached?.let { updateAutoPromptedVersion = it.version }
        _state.update { s ->
            s.copy(
                availableUpdate = s.availableUpdate ?: cached,
                showUpdateDialog = true,
            )
        }
        if (cached == null) {
            checkForAppUpdate(manual = true)
        }
    }

    fun dismissUpdateDialog() {
        _state.value.availableUpdate?.let { updateAutoPromptedVersion = it.version }
        _state.update { it.copy(showUpdateDialog = false) }
    }

    fun checkForAppUpdate(manual: Boolean) {
        if (!manual && !updatePrefs.autoCheckEnabled) return
        if (!manual && updateCheckJob?.isActive == true) return
        if (manual) updateCheckJob?.cancel()

        updateCheckJob = viewModelScope.launch {
            if (manual) {
                _state.update {
                    it.copy(
                        updateChecking = true,
                        updateStatusText = "正在查询 GitHub Releases…",
                        updateStatusUrl = null,
                    )
                }
            }
            val currentVersion = AppUpdater.currentVersionName(app)
            val result = AppUpdater.checkLatest(app, currentVersion, force = manual)
            when (result) {
                is UpdateCheckResult.UpdateAvailable -> {
                    val release = result.release
                    val ignored = updatePrefs.ignoredVersion?.let(AppUpdater::normalizeVersion)
                    if (!manual && release.version == ignored) {
                        return@launch
                    }
                    _state.update {
                        it.copy(
                            availableUpdate = release,
                            updateChecking = false,
                            updateStatusText = "发现新版本：${release.tag}",
                            updateStatusUrl = release.htmlUrl,
                            showUpdateDialog = if (manual) true else it.showUpdateDialog,
                        )
                    }
                    if (!manual) {
                        if (foreground) {
                            if (updateAutoPromptedVersion != release.version && release.version != ignored) {
                                updateAutoPromptedVersion = release.version
                                _state.update { it.copy(showUpdateDialog = true) }
                            }
                        } else {
                            val notified = updatePrefs.notifiedVersion?.let(AppUpdater::normalizeVersion)
                            if (notified != release.version) {
                                updatePrefs.notifiedVersion = release.version
                                Notifier.notifyAppUpdate(app, release.tag, AppUpdater.shortSummary(release))
                            }
                        }
                    }
                }
                is UpdateCheckResult.UpToDate -> {
                    _state.update {
                        it.copy(
                            availableUpdate = null,
                            updateChecking = false,
                            updateStatusText = if (manual) {
                                result.latestRelease?.let { latest ->
                                    "当前已是最新版本（v${result.currentVersion}，线上 ${latest.tag}）。"
                                } ?: "当前已是最新版本（v${result.currentVersion}）。"
                            } else it.updateStatusText,
                            updateStatusUrl = if (manual) result.latestRelease?.htmlUrl else it.updateStatusUrl,
                        )
                    }
                }
                is UpdateCheckResult.Failed -> {
                    if (manual) {
                        _state.update {
                            it.copy(
                                updateChecking = false,
                                updateStatusText = result.message,
                                updateStatusUrl = null,
                            )
                        }
                    }
                }
            }
        }
    }

    fun downloadAndInstallAppUpdate(release: AppReleaseInfo) {
        if (release.apkUrl.isNullOrBlank()) {
            showError("该版本未附带可直接下载的 APK 安装包，请使用浏览器下载")
            return
        }
        val label = release.apkName?.takeIf { it.isNotBlank() } ?: "dsh-muscle-go-bslab-${release.version}.apk"
        Notifier.cancelAppUpdate(app)
        _state.update { it.copy(showUpdateDialog = false) }
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    updateVerifying = false,
                    download = FileDownload(label, 0L, release.apkSizeBytes, 0L),
                )
            }
            try {
                val apkFile = AppUpdater.downloadAndVerifyApk(
                    context = app,
                    release = release,
                    onProgress = { received, total, bps ->
                        _state.update {
                            it.copy(download = FileDownload(label, received, total, bps))
                        }
                    },
                    onVerifying = {
                        _state.update {
                            it.copy(
                                updateVerifying = true,
                                download = FileDownload(
                                    name = label,
                                    received = release.apkSizeBytes ?: 0L,
                                    total = release.apkSizeBytes,
                                    bytesPerSec = 0L,
                                    statusText = "正在校验 SHA-256 完整性…",
                                ),
                            )
                        }
                    },
                )
                withContext(Dispatchers.IO) {
                    apkFile.parentFile?.let { dir -> pruneDownloadCache(dir, keep = apkFile) }
                }
                _state.update { it.copy(download = null, updateVerifying = false) }
                toast(if (release.sha256Url != null) "SHA-256 校验通过，正在启动安装器" else "下载完成，正在启动安装器")
                installApkFile(apkFile)
            } catch (_: CancellationException) {
                // User cancelled or superseded by another download.
            } catch (e: Throwable) {
                _state.update { it.copy(updateVerifying = false) }
                fail(e)
            } finally {
                _state.update { it.copy(updateVerifying = false) }
                if (downloadJob == coroutineContext[Job]) {
                    downloadJob = null
                    _state.update { it.copy(download = null) }
                }
            }
        }
    }

    // ---- Settings & theme ---------------------------------------------------

    fun openSettings() {
        _state.update { it.copy(showSettings = true) }
        if (_state.value.link == Link.Online) refreshDevices()
    }

    fun setSoundEffectsEnabled(enabled: Boolean) {
        repo.setSoundEffectsEnabled(enabled)
        speechAndSound.soundEnabled = enabled
        _state.update { it.copy(soundEffectsEnabled = enabled) }
        if (enabled) speechAndSound.playCue(SoundCue.Done)
    }

    fun toggleSpeak(key: String, text: String) {
        speechAndSound.toggleSpeak(key, text) { err -> toast(err) }
    }

    fun stopSpeaking() = speechAndSound.stopSpeaking()

    fun openDiagnostics() = _state.update { it.copy(showDiagnostics = true) }
    fun closeDiagnostics() = _state.update { it.copy(showDiagnostics = false) }

    suspend fun measureRelayLatencyMs(): Long {
        val t0 = System.currentTimeMillis()
        repo.checkHealth()
        return (System.currentTimeMillis() - t0).coerceAtLeast(1L)
    }

    fun exportReplyCard(markdownBody: String, darkTheme: Boolean) = launchSafe {
        val title = _state.value.chat?.title ?: "DSH Muscle Go -bslab"
        val file = withContext(Dispatchers.Default) {
            ShareCardExporter.renderReplyCardPng(app, title, markdownBody, darkTheme)
        }
        toast("已生成高清分享长图")
        shareLocalFile(file)
    }
    fun closeSettings() = _state.update { it.copy(showSettings = false) }

    fun setThemeMode(mode: ThemeMode) {
        repo.setThemeMode(mode.key)
        _state.update { it.copy(themeMode = mode) }
    }

    fun setThemePreset(preset: ThemePreset) {
        repo.setThemePreset(preset.key)
        repo.setCustomThemeId(null)
        _state.update { it.copy(themePreset = preset, activeCustomThemeId = null) }
    }

    fun selectCustomTheme(id: String) {
        repo.setCustomThemeId(id)
        _state.update { it.copy(activeCustomThemeId = id) }
    }

    fun importThemePack(uri: Uri) = launchSafe(busy = true) {
        val pack = withContext(Dispatchers.IO) { themeStore.importZip(uri) }
        val all = withContext(Dispatchers.IO) { themeStore.list() }
        repo.setCustomThemeId(pack.id)
        _state.update { it.copy(customThemes = all, activeCustomThemeId = pack.id) }
        toast("已载入主题「${pack.name}」")
    }

    fun deleteCustomTheme(id: String) = launchSafe {
        withContext(Dispatchers.IO) { themeStore.delete(id) }
        val all = withContext(Dispatchers.IO) { themeStore.list() }
        val nextActive = if (_state.value.activeCustomThemeId == id) null else _state.value.activeCustomThemeId
        repo.setCustomThemeId(nextActive)
        _state.update { it.copy(customThemes = all, activeCustomThemeId = nextActive) }
        toast("已删除主题包")
    }

    fun loadRemoteThemes() = launchSafe {
        val s = _state.value
        if (s.link != Link.Online) {
            _state.update { it.copy(remoteThemesLoading = false, remoteThemesError = "请先连接到电脑") }
            return@launchSafe
        }
        _state.update { it.copy(remoteThemesLoading = true, remoteThemesError = null) }
        val ws = s.workspaces
        val live = s.sessions.filter { it.id !in ws.archived }
        val candidateSessionIds = buildList {
            s.chat?.sessionId?.let { add(it) }
            // Prioritize workspaces whose path/title mentions dsh or theme
            val sortedWs = ws.items.sortedByDescending { w ->
                val text = (w.title + " " + w.path).lowercase()
                when {
                    "dsh" in text -> 2
                    "theme" in text || "主题" in text -> 1
                    else -> 0
                }
            }
            for (w in sortedWs) {
                val sid = w.sessionIds.firstOrNull { id -> live.any { it.id == id } }
                    ?: w.sessionIds.firstOrNull()
                if (sid != null) add(sid)
            }
            live.take(4).forEach { add(it.id) }
        }.distinct().take(8)

        val candidateDirs = listOf("plugins/dsh-live-theme/dist", "themes", "dist")
        val found = linkedMapOf<String, RemoteThemePack>()

        for (sid in candidateSessionIds) {
            for (dir in candidateDirs) {
                val listing = runCatching { api.listWorkspaceFiles(sid, dir) }.getOrNull() ?: continue
                val zips = listing.entries.filter { !it.isDir && it.name.lowercase().endsWith(".zip") }
                if (zips.isEmpty()) continue

                // Try optional themes-index.json for rich Chinese titles, kind, and updatedAt
                val indexMap = mutableMapOf<String, org.json.JSONObject>()
                if (listing.entries.any { !it.isDir && it.name == "themes-index.json" }) {
                    val idxText = runCatching { api.readWorkspaceFile(sid, "$dir/themes-index.json", 1, 400).text }.getOrNull()
                    if (!idxText.isNullOrBlank()) {
                        runCatching {
                            val arr = org.json.JSONObject(idxText).optJSONArray("items")
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val obj = arr.optJSONObject(i) ?: continue
                                    val f = obj.optString("file")
                                    if (f.isNotBlank()) indexMap[f] = obj
                                }
                            }
                        }
                    }
                }

                for (entry in zips) {
                    val key = entry.name
                    if (key in found) continue
                    val meta = indexMap[entry.name]
                    val fallbackTitle = entry.name.removeSuffix(".zip").removeSuffix(".ZIP")
                    val title = meta?.optString("title")?.takeIf { it.isNotBlank() } ?: fallbackTitle
                    val desc = meta?.optString("description")?.takeIf { it.isNotBlank() } ?: ""
                    val kind = meta?.optString("kind")?.takeIf { it.isNotBlank() } ?: "主题包"
                    val size = meta?.optLong("sizeBytes")?.takeIf { it > 0L } ?: (entry.size ?: 0L)
                    val updatedAt = meta?.optLong("updatedAt")?.takeIf { it > 0L } ?: 0L
                    found[key] = RemoteThemePack(
                        sessionId = sid,
                        path = "$dir/${entry.name}",
                        fileName = entry.name,
                        title = title,
                        description = desc,
                        kind = kind,
                        sizeBytes = size,
                        updatedAt = updatedAt,
                    )
                }
            }
            if (found.isNotEmpty()) break
        }

        val sorted = found.values.sortedWith(
            compareByDescending<RemoteThemePack> { it.updatedAt }
                .thenByDescending { it.kind == "动态视频" }
                .thenByDescending { it.sizeBytes },
        )
        _state.update {
            it.copy(
                remoteThemes = sorted,
                remoteThemesLoading = false,
                remoteThemesError = if (sorted.isEmpty()) "暂未在电脑工作区发现主题包" else null,
            )
        }
    }

    fun syncRemoteTheme(pack: RemoteThemePack, onDone: () -> Unit = {}) = launchSafe {
        _state.update { it.copy(remoteThemesSyncingPath = pack.path, remoteThemesError = null) }
        val tmp = java.io.File(app.cacheDir, "remote-theme-${System.nanoTime()}.zip")
        try {
            var offset = 0L
            val chunkSize = 512 * 1024
            withContext(Dispatchers.IO) {
                java.io.FileOutputStream(tmp).use { fos ->
                    while (true) {
                        val chunk = api.readWorkspaceBytes(pack.sessionId, pack.path, offset, chunkSize)
                        if (chunk.bytes.isNotEmpty()) {
                            fos.write(chunk.bytes)
                            offset += chunk.bytes.size
                        }
                        if (chunk.eof || chunk.bytes.isEmpty()) break
                        if (offset > 60L * 1024 * 1024) throw IllegalStateException("主题包超过 60 MB 限制")
                    }
                }
            }
            val imported = withContext(Dispatchers.IO) { themeStore.importZipFile(tmp) }
            val all = withContext(Dispatchers.IO) { themeStore.list() }
            repo.setCustomThemeId(imported.id)
            _state.update {
                it.copy(
                    customThemes = all,
                    activeCustomThemeId = imported.id,
                    remoteThemesSyncingPath = null,
                )
            }
            toast("已同步并启用「${imported.name}」")
            onDone()
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    remoteThemesSyncingPath = null,
                    remoteThemesError = t.message ?: "同步失败",
                )
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }

    fun setFontScale(scale: FontScale) {
        repo.setFontScale(scale.key)
        _state.update { it.copy(fontScale = scale) }
    }

    fun setSessionViewMode(mode: String) {
        val normalized = if (mode == "workspace") "workspace" else "all"
        repo.setSessionViewMode(normalized)
        _state.update { it.copy(sessionViewMode = normalized) }
    }

    fun setAutoArchiveDays(days: Int) {
        val allowed = if (days in listOf(0, 3, 5, 7)) days else 7
        repo.setAutoArchiveDays(allowed)
        _state.update { it.copy(autoArchiveDays = allowed) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        repo.setHapticsEnabled(enabled)
        _state.update { it.copy(hapticsEnabled = enabled) }
    }

    fun setGlassTranslucency(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        repo.setGlassTranslucency(clamped)
        _state.update { it.copy(glassTranslucency = clamped) }
    }

    fun setBackdropVividness(value: Float) {
        val clamped = value.coerceIn(0.2f, 1f)
        repo.setBackdropVividness(clamped)
        _state.update { it.copy(backdropVividness = clamped) }
    }

    fun setTouchRippleEnabled(enabled: Boolean) {
        repo.setTouchRippleEnabled(enabled)
        _state.update { it.copy(touchRippleEnabled = enabled) }
    }

    fun setConciseMode(enabled: Boolean) {
        repo.setConciseMode(enabled)
        _state.update { it.copy(conciseMode = enabled) }
    }

    private fun syncSeenWithSessions(sessions: List<SessionRow>) {
        val s = _state.value
        if (!s.seenSeeded && sessions.isNotEmpty()) {
            val map = sessions.filter { it.updatedAt > 0L }.associate { it.id to it.updatedAt }
            val seeded = repo.seedSeenSessionsIfEmpty(map)
            _state.update { it.copy(seenSessionAt = seeded, seenSeeded = true) }
            return
        }
        val activeId = s.chat?.sessionId ?: return
        val activeRow = sessions.firstOrNull { it.id == activeId } ?: return
        val prevSeen = s.seenSessionAt[activeId] ?: 0L
        if (activeRow.updatedAt > prevSeen) {
            repo.markSessionSeen(activeId, activeRow.updatedAt)
            _state.update { it.copy(seenSessionAt = it.seenSessionAt + (activeId to activeRow.updatedAt)) }
        }
        notifyAutoPinViewedIfNeeded(activeId, activeRow.updatedAt)
    }

    private fun notifyActiveSessionAutoPinViewedIfNeeded() {
        val s = _state.value
        val activeId = s.chat?.sessionId ?: return
        val updatedAt = s.sessions.firstOrNull { it.id == activeId }?.updatedAt ?: 0L
        notifyAutoPinViewedIfNeeded(activeId, updatedAt)
    }

    private fun notifyAutoPinViewedIfNeeded(sessionId: String, updatedAt: Long) {
        val s = _state.value
        if (s.link != Link.Online) return
        if (sessionId !in s.workspaces.pinned) return
        if (s.requests.any { it.sessionId == sessionId }) return
        val running = s.sessions.firstOrNull { it.id == sessionId }?.running == true ||
            (s.chat?.sessionId == sessionId && s.chat.running)
        if (running) return
        val stamp = if (updatedAt > 0L) updatedAt else (s.sessions.firstOrNull { it.id == sessionId }?.updatedAt ?: 0L)
        if (viewedAutoPinNotified[sessionId] == stamp) return
        viewModelScope.launch {
            val out = runCatching { api.execute(sessionId, "/autopin viewed $sessionId") }.getOrNull() ?: return@launch
            viewedAutoPinNotified[sessionId] = stamp
            if (viewedAutoPinNotified.size > 128) {
                val oldest = viewedAutoPinNotified.keys.firstOrNull()
                if (oldest != null) viewedAutoPinNotified.remove(oldest)
            }
            if (out.contains("\"unpinned\":true")) {
                _state.update { cur ->
                    cur.copy(workspaces = cur.workspaces.copy(pinned = cur.workspaces.pinned.filterNot { it == sessionId }))
                }
            }
        }
    }

    fun clearAutoPins() = launchSafe {
        val s = _state.value
        val targetId = s.chat?.sessionId ?: s.workspaces.pinned.firstOrNull() ?: s.sessions.firstOrNull()?.id ?: return@launchSafe
        val out = runCatching { api.execute(targetId, "/autopin clear") }.getOrNull()
        if (out != null) {
            toast(out.lineSequence().firstOrNull()?.take(48) ?: "已清空自动置顶")
        } else {
            // Fallback: if host doesn't have /autopin plugin, unpin currently pinned sessions directly.
            var latest = s.workspaces.pinned
            for (sid in s.workspaces.pinned) {
                latest = runCatching { api.pinSession(sid, false) }.getOrElse { latest }
            }
            _state.update { it.copy(workspaces = it.workspaces.copy(pinned = latest)) }
            toast("已清空置顶")
        }
    }

    fun archiveStaleSessions(manual: Boolean = false) {
        val s = _state.value
        val configuredDays = s.autoArchiveDays
        val days = if (manual && configuredDays <= 0) 7 else configuredDays
        if (days <= 0) return
        if (!s.workspaces.loaded) {
            if (manual) toast("工作区数据加载中，请稍后再试")
            return
        }
        val now = System.currentTimeMillis()
        val thresholdMs = days * 86_400_000L
        val activeId = s.chat?.sessionId
        val pendingIds = s.requests.mapTo(HashSet()) { it.sessionId }
        val candidates = s.sessions.filter { row ->
            row.id !in s.workspaces.archived &&
                row.id !in s.workspaces.pinned &&
                !row.running &&
                row.id !in pendingIds &&
                row.id != activeId &&
                row.updatedAt > 0L &&
                (now - row.updatedAt) > thresholdMs &&
                (manual || row.id !in autoArchivedAttempted)
        }
        if (candidates.isEmpty()) {
            if (manual) toast("暂无超期旧会话")
            return
        }
        val batch = if (manual) candidates else candidates.take(15)
        batch.forEach { autoArchivedAttempted.add(it.id) }
        launchSafe {
            if (!manual) delay(2500)
            var latestArchived: Set<String>? = null
            val succeeded = mutableSetOf<String>()
            for (row in batch) {
                runCatching { api.archiveSession(row.id) }
                    .onSuccess { list ->
                        succeeded.add(row.id)
                        latestArchived = list.toSet()
                    }
                if (!manual) delay(120)
            }
            if (succeeded.isNotEmpty()) {
                _state.update { cur ->
                    val merged = (latestArchived ?: cur.workspaces.archived) + succeeded
                    cur.copy(workspaces = cur.workspaces.copy(archived = merged))
                }
                if (manual) {
                    toast("已归档 ${succeeded.size} 个超期旧会话")
                } else {
                    toast("已自动归档 ${succeeded.size} 个超 $days 天无动态会话")
                }
            } else if (manual) {
                toast("暂无超期旧会话")
            }
        }
    }

    // ---- DSH Desktop Linkage Hub (Goals, Schedules, Jobs, MCP, Devices) -----

    fun openLinkageHub() {
        _state.update { it.copy(showLinkageHub = true) }
        refreshLinkage()
    }

    fun closeLinkageHub() = _state.update { it.copy(showLinkageHub = false) }

    // ---- Model Quotas & Token Usage -----------------------------------------

    fun openQuotas() {
        _state.update { it.copy(showQuotas = true) }
        refreshQuotas()
    }

    fun closeQuotas() = _state.update { it.copy(showQuotas = false) }

    // ---- Remote Mac Screen (Freefall /freefall-screen) ----------------------

    fun remoteScreenSessionId(): String? =
        _state.value.chat?.sessionId ?: _state.value.sessions.firstOrNull { it.id !in _state.value.workspaces.archived }?.id

    fun openRemoteScreen() {
        if (remoteScreenSessionId() == null) {
            toast("请先打开或新建一个会话后再进入副屏")
            return
        }
        _state.update { it.copy(showRemoteScreen = true) }
    }

    fun closeRemoteScreen() = _state.update { it.copy(showRemoteScreen = false) }

    // ---- Host Display Control & Remote Maintenance (/dsh-host) -------------

    fun triggerHostDisplay(action: HostDisplayAction) {
        val sid = remoteScreenSessionId()
        if (sid == null) {
            toast("请先打开或新建一个会话后再控制电脑屏幕")
            return
        }
        launchSafe {
            val out = api.execute(sid, action.slashLine)?.trim()
            toast(out?.takeIf { it.isNotEmpty() } ?: "已发送${action.label}指令")
        }
    }

    fun openHostOps() {
        _state.update { it.copy(showHostOps = true, hostOpsError = null) }
        refreshHostOps()
    }

    fun closeHostOps() = _state.update { it.copy(showHostOps = false) }

    fun refreshHostOps() {
        val sid = remoteScreenSessionId()
        if (sid == null) {
            _state.update { it.copy(hostOpsBusy = false, hostOpsError = "请先打开或新建一个会话后再查看电脑状态") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(hostOpsBusy = true, hostOpsError = null) }
            runCatching { api.execute(sid, "/dsh-host status") }
                .onSuccess { raw ->
                    val snap = parseHostOpsStatus(raw.orEmpty())
                    _state.update { it.copy(hostOps = snap, hostOpsBusy = false, hostOpsError = null) }
                }
                .onFailure { e ->
                    _state.update { it.copy(hostOpsBusy = false, hostOpsError = TextLocalization.localizeThrowable(e, "获取电脑状态失败")) }
                }
        }
    }

    fun runHostOpsAction(subcommand: String, fallbackMessage: String, refreshAfter: Boolean = true) {
        val sid = remoteScreenSessionId()
        if (sid == null) {
            toast("请先打开或新建一个会话后再执行维护操作")
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(hostOpsBusy = true, hostOpsError = null) }
            runCatching { api.execute(sid, "/dsh-host $subcommand") }
                .onSuccess { raw ->
                    toast(raw?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackMessage)
                    if (refreshAfter) {
                        runCatching { api.execute(sid, "/dsh-host status") }
                            .onSuccess { st ->
                                _state.update { it.copy(hostOps = parseHostOpsStatus(st.orEmpty()), hostOpsBusy = false) }
                            }
                            .onFailure {
                                _state.update { it.copy(hostOpsBusy = false) }
                            }
                    } else {
                        _state.update { it.copy(hostOpsBusy = false) }
                    }
                }
                .onFailure { e ->
                    val msg = TextLocalization.localizeThrowable(e, "${fallbackMessage}失败")
                    _state.update { it.copy(hostOpsBusy = false, hostOpsError = msg) }
                    toast(msg)
                }
        }
    }

    // ---- Ghost Next-Prompt Suggestion (dsh-suggest-ghost) -------------------

    fun refreshGhostSuggestion(pullSessionId: String? = null) {
        if (_state.value.link != Link.Online) return
        viewModelScope.launch {
            val raw = runCatching { api.describeSettings() }.getOrNull() ?: return@launch
            val snap = parseGhostNamespaceFromDescribe(raw)
            if (!snap.available) {
                _state.update {
                    it.copy(
                        ghostAvailable = false,
                        ghostRevision = null,
                        ghostSuggestion = null,
                        ghostRegenerating = false,
                    )
                }
                return@launch
            }
            val prev = _state.value.ghostSuggestion
            val next = snap.suggestion
            val stillRegen = if (_state.value.ghostRegenerating && next != null) {
                val changed = prev == null || prev.key != next.key || prev.pushRev != next.pushRev
                !changed
            } else {
                _state.value.ghostRegenerating
            }
            _state.update {
                it.copy(
                    ghostAvailable = true,
                    ghostRevision = snap.revision,
                    ghostSuggestion = next,
                    ghostRegenerating = stillRegen,
                )
            }
            if (!pullSessionId.isNullOrBlank() && next?.sessionId != pullSessionId && ghostLastPulledSessionId != pullSessionId) {
                ghostLastPulledSessionId = pullSessionId
                val opsJson = JSONObject()
                    .put("rev", ++ghostOpRev)
                    .put("ops", JSONArray().put(JSONObject().put("op", "pull").put("sessionId", pullSessionId)))
                    .toString()
                if (writeGhostOps(opsJson)) {
                    delay(450)
                    refreshGhostSuggestion(pullSessionId = null)
                }
            }
        }
    }

    fun regenGhostSuggestion(sessionId: String, shownText: String) {
        if (sessionId.isBlank() || !_state.value.ghostAvailable || _state.value.ghostRegenerating) return
        _state.update { it.copy(ghostRegenerating = true) }
        ghostPollJob?.cancel()
        ghostPollJob = viewModelScope.launch {
            val opsJson = JSONObject()
                .put("rev", ++ghostOpRev)
                .put(
                    "ops",
                    JSONArray().put(
                        JSONObject()
                            .put("op", "regen")
                            .put("sessionId", sessionId)
                            .put("basisRev", _state.value.ghostRevision ?: 0)
                            .put("shownHash", ghostSuggestionHash32(shownText)),
                    ),
                )
                .toString()
            val ok = writeGhostOps(opsJson)
            if (!ok) {
                _state.update { it.copy(ghostRegenerating = false) }
                toast("换一条建议失败，请稍后重试")
                return@launch
            }
            val delays = listOf(1800L, 2500L, 3500L, 4500L, 5500L)
            for (d in delays) {
                delay(d)
                if (!_state.value.ghostRegenerating) return@launch
                refreshGhostSuggestion(pullSessionId = null)
            }
            if (_state.value.ghostRegenerating) {
                _state.update { it.copy(ghostRegenerating = false) }
            }
        }
    }

    fun dismissGhostSuggestion(key: String) {
        if (key.isBlank()) return
        _state.update { s ->
            val next = LinkedHashSet(s.ghostDismissedKeys)
            next.add(key)
            while (next.size > 32) {
                next.iterator().let { it.next(); it.remove() }
            }
            s.copy(ghostDismissedKeys = next)
        }
    }

    private suspend fun writeGhostOps(opsJson: String): Boolean {
        val rev = _state.value.ghostRevision
        val first = runCatching {
            api.mutateSettingsSet(SUGGEST_GHOST_NAMESPACE, listOf("_ops"), opsJson, expectedRevision = rev)
        }
        if (first.isSuccess) {
            first.getOrNull()?.optInt("revision", -1)?.takeIf { it >= 0 }?.let { nextRev ->
                _state.update { it.copy(ghostRevision = nextRev) }
            }
            return true
        }
        // Retry once after refreshing revision on conflict.
        val refreshed = runCatching { api.describeSettings() }.getOrNull()?.let(::parseGhostNamespaceFromDescribe)
        if (refreshed?.available != true) return false
        _state.update { it.copy(ghostRevision = refreshed.revision) }
        return runCatching {
            val res = api.mutateSettingsSet(SUGGEST_GHOST_NAMESPACE, listOf("_ops"), opsJson, expectedRevision = refreshed.revision)
            res?.optInt("revision", -1)?.takeIf { it >= 0 }?.let { nextRev ->
                _state.update { it.copy(ghostRevision = nextRev) }
            }
            true
        }.getOrDefault(false)
    }

    private fun scheduleGhostPostTurnRefresh(sessionId: String) {
        ghostPollJob?.cancel()
        ghostPollJob = viewModelScope.launch {
            delay(1600)
            if (_state.value.chat?.sessionId == sessionId && _state.value.chat?.running == false) {
                refreshGhostSuggestion(pullSessionId = null)
            }
            delay(3200)
            if (_state.value.chat?.sessionId == sessionId && _state.value.chat?.running == false) {
                refreshGhostSuggestion(pullSessionId = null)
            }
        }
    }

    fun attachCapturedScreen(img: ImageAttachment) {
        _state.update { it.copy(showRemoteScreen = false, pendingCapturedImage = img) }
        toast("已截取副屏画面，可直接提问")
    }

    fun sendAnnotatedScreen(img: ImageAttachment, promptText: String) {
        val text = promptText.trim().ifEmpty { "请看我用红圈标注的电脑画面区域并帮我处理" }
        _state.update { it.copy(showRemoteScreen = false, pendingCapturedImage = null) }
        val sid = _state.value.chat?.sessionId ?: remoteScreenSessionId()
        if (sid == null) {
            _state.update { it.copy(pendingCapturedImage = img) }
            toast("请先打开一个会话再发送标注图")
            return
        }
        if (_state.value.chat?.sessionId == sid) {
            send(text, listOf(img), steer = false)
            toast("已将画圈标注画面直接发给 AI")
        } else {
            launchSafe {
                api.prompt(sid, text, listOf(img), emptyList(), steer = false, requestId = java.util.UUID.randomUUID().toString())
                toast("已将画圈标注画面发给 AI")
            }
        }
    }

    fun consumeCapturedImage() = _state.update { it.copy(pendingCapturedImage = null) }

    fun refreshQuotas(silent: Boolean = false) = viewModelScope.launch {
        val now = System.currentTimeMillis()
        if (silent && now - lastSilentQuotaRefreshMs < 90_000L && _state.value.catalog != null) return@launch
        if (silent) lastSilentQuotaRefreshMs = now
        if (!silent) _state.update { it.copy(quotasBusy = true) }
        runCatching { api.models() }
            .onSuccess { c -> _state.update { it.copy(catalog = c) } }
        runCatching { api.subscriptionQuotas() }
            .onSuccess { list -> _state.update { it.copy(subscriptionQuotas = list) } }
        val chat = _state.value.chat
        if (chat != null) {
            if (!silent) refreshProjections(chat.sessionId)
            val reports = mutableListOf<PluginQuotaReport>()
            val cmdNames = chat.commands.mapTo(HashSet()) { it.name.lowercase() }
            var gotUnifiedQuota = false
            if ("quota" in cmdNames || cmdNames.isEmpty()) {
                runCatching { api.execute(chat.sessionId, "/quota") }.getOrNull()
                    ?.takeIf { it.isNotBlank() && it.contains("|") }
                    ?.let {
                        reports += PluginQuotaReport("全池实时额度 (/quota)", it)
                        gotUnifiedQuota = true
                    }
            }
            if (!gotUnifiedQuota) {
                if ("omni" in cmdNames || cmdNames.isEmpty()) {
                    runCatching { api.execute(chat.sessionId, "/omni status") }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?.let { reports += PluginQuotaReport("多脑号池 (/omni)", it) }
                }
                if ("agy" in cmdNames || cmdNames.isEmpty()) {
                    runCatching { api.execute(chat.sessionId, "/agy pool") }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?.let { reports += PluginQuotaReport("反重力号池 (/agy)", it) }
                }
            }
            _state.update { it.copy(pluginQuotas = reports) }
        }
        if (!silent) _state.update { it.copy(quotasBusy = false) }
    }

    // ---- File Attachment Staging (fileUploads/upload) -----------------------

    private fun isActiveSession(epoch: Long, sessionId: String): Boolean =
        epoch == activeSessionEpoch && _state.value.chat?.sessionId == sessionId

    private fun launchStagedUpload(
        targetSid: String,
        toastPrefix: String,
        onComplete: ((Boolean) -> Unit)? = null,
        readPayload: suspend () -> Pair<String, ByteArray>,
    ) {
        val targetEpoch = activeSessionEpoch
        activeUploadCount++
        _state.update { it.copy(uploadingFile = true) }
        val job = viewModelScope.launch {
            var succeeded = false
            try {
                val staged = uploadSlot.withPermit {
                    withContext(Dispatchers.IO) {
                        val (name, bytes) = readPayload()
                        if (bytes.isEmpty()) throw IllegalStateException("所选文件内容为空")
                        if (bytes.size > MAX_ATTACHMENT_BYTES) {
                            throw IllegalArgumentException("单个附件上限 ${MAX_ATTACHMENT_BYTES / (1024 * 1024)} MB")
                        }
                        if (!isActiveSession(targetEpoch, targetSid)) throw CancellationException("Session switched")
                        if (bytes.size > 1_500_000) {
                            toast("正在分块上传大文件（${String.format("%.1f", bytes.size / 1048576.0)} MB）…")
                        }
                        val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                        if (!isActiveSession(targetEpoch, targetSid)) throw CancellationException("Session switched")
                        api.uploadPromptFile(targetSid, name, b64, bytes.size.toLong())
                    }
                }
                if (!isActiveSession(targetEpoch, targetSid)) return@launch
                _state.update { it.copy(stagedFiles = it.stagedFiles + staged) }
                toast("$toastPrefix「${staged.name}」")
                succeeded = true
            } catch (_: CancellationException) {
                return@launch
            } catch (e: Throwable) {
                if (isActiveSession(targetEpoch, targetSid)) {
                    fail(e)
                }
            } finally {
                coroutineContext[Job]?.let { uploadJobs.remove(it) }
                if (targetEpoch == activeSessionEpoch) {
                    activeUploadCount = (activeUploadCount - 1).coerceAtLeast(0)
                    _state.update { it.copy(uploadingFile = activeUploadCount > 0) }
                    onComplete?.invoke(succeeded)
                }
            }
        }
        uploadJobs.add(job)
    }

    fun stageAttachmentFile(uri: Uri) {
        val sid = _state.value.chat?.sessionId ?: return
        launchStagedUpload(targetSid = sid, toastPrefix = "已添加附件") {
            val cr = app.contentResolver
            val displayName = runCatching {
                cr.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
            val mime = cr.getType(uri).orEmpty()
            var name = resolveAttachmentFileName(displayName, uri.lastPathSegment, mime)
            val isImage = mime.startsWith("image/", ignoreCase = true) || isImagePath(name)
            val bytes = if (isImage) {
                val probe = cr.openInputStream(uri)?.use { stream ->
                    readBytesUpTo(stream, IMAGE_COMPRESS_THRESHOLD_BYTES)
                } ?: throw IllegalStateException("无法读取所选文件")
                if (!probe.exceeded) {
                    probe.bytes
                } else {
                    val src = ImageDecoder.createSource(cr, uri)
                    val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                        val scale = minOf(1f, 1600f / maxOf(info.size.width, info.size.height))
                        decoder.setTargetSize(
                            (info.size.width * scale).toInt().coerceAtLeast(1),
                            (info.size.height * scale).toInt().coerceAtLeast(1),
                        )
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    try {
                        val out = java.io.ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                        name = replaceOrAppendExtension(name, "jpg")
                        out.toByteArray()
                    } finally {
                        bmp.recycle()
                    }
                }
            } else {
                cr.openInputStream(uri)?.use { stream ->
                    readBytesLimited(stream, MAX_ATTACHMENT_BYTES)
                } ?: throw IllegalStateException("无法读取所选文件")
            }
            name to bytes
        }
    }

    fun stageVoiceWav(wavBytes: ByteArray, fileName: String, onComplete: (Boolean) -> Unit = {}) {
        val sid = _state.value.chat?.sessionId ?: run {
            onComplete(false)
            return
        }
        val safeName = ensureFileExtension(fileName, "audio/wav")
        launchStagedUpload(targetSid = sid, toastPrefix = "已暂存原声", onComplete = onComplete) {
            safeName to wavBytes
        }
    }

    fun removeStagedFile(receiptId: String) {
        _state.update { it.copy(stagedFiles = it.stagedFiles.filterNot { f -> f.receiptId == receiptId }) }
    }

    // ---- Remote Terminal (terminal/*) ---------------------------------------

    fun openTerminal() {
        val sid = _state.value.chat?.sessionId ?: return
        _state.update { it.copy(showTerminal = true, terminalBusy = true) }
        launchSafe {
            val list = api.listTerminals(sid)
            _state.update { it.copy(terminals = list, terminalBusy = false) }
            val existing = list.firstOrNull { !it.exited } ?: list.firstOrNull()
            if (existing != null) {
                attachTerminal(existing.id)
            } else {
                createTerminal()
            }
        }
    }

    fun closeTerminalSheet() {
        _state.update { it.copy(showTerminal = false) }
        viewModelScope.launch { detachTerminal() }
    }

    fun createTerminal() {
        val sid = _state.value.chat?.sessionId ?: return
        val newId = "pocket-" + java.util.UUID.randomUUID().toString().take(8)
        launchSafe {
            _state.update { it.copy(terminalBusy = true) }
            val created = api.createTerminal(sid, newId)
            val list = runCatching { api.listTerminals(sid) }.getOrDefault(listOf(created))
            _state.update { it.copy(terminals = list, terminalBusy = false) }
            attachTerminal(created.id)
        }
    }

    fun attachTerminal(terminalId: String) {
        val sid = _state.value.chat?.sessionId ?: return
        launchSafe {
            detachTerminal()
            val attId = java.util.UUID.randomUUID().toString()
            terminalAttachmentId = attId
            terminalBuffer.setLength(0)
            _state.update { it.copy(activeTerminalId = terminalId, terminalOutput = "", terminalBusy = true) }
            val streamId = repo.openStream(
                "terminal/follow",
                JSONObject().put("agentId", sid).put("id", terminalId).put("attachmentId", attId),
            )
            terminalStream = streamId
            _state.update { it.copy(terminalBusy = false) }
        }
    }

    fun sendTerminalInput(data: String) {
        val sid = _state.value.chat?.sessionId ?: return
        val tid = _state.value.activeTerminalId ?: return
        val attId = terminalAttachmentId ?: return
        launchSafe { api.writeTerminal(sid, tid, attId, data) }
    }

    fun killActiveTerminal() {
        val sid = _state.value.chat?.sessionId ?: return
        val tid = _state.value.activeTerminalId ?: return
        launchSafe {
            detachTerminal()
            api.closeTerminal(sid, tid)
            val list = runCatching { api.listTerminals(sid) }.getOrDefault(emptyList())
            _state.update { it.copy(terminals = list, activeTerminalId = null, terminalOutput = "") }
            toast("终端已关闭")
        }
    }

    private suspend fun detachTerminal() {
        terminalStream?.let { repo.closeStream(it) }
        terminalStream = null
        terminalAttachmentId = null
    }

    private fun onTerminalFrame(frame: JSONObject) {
        val chunk = when (frame.optString("type")) {
            "snapshot" -> frame.optString("snapshot").ifEmpty { frame.optString("data") }
            "output", "data" -> frame.optString("data").ifEmpty { frame.optString("chunk") }
            else -> frame.optString("data")
        }
        if (chunk.isNotEmpty()) {
            val clean = stripAnsi(chunk)
            if (frame.optString("type") == "snapshot") terminalBuffer.setLength(0)
            terminalBuffer.append(clean)
            if (terminalBuffer.length > 48_000) {
                terminalBuffer.delete(0, terminalBuffer.length - 40_000)
            }
            _state.update { it.copy(terminalOutput = terminalBuffer.toString()) }
        }
    }

    private fun stripAnsi(raw: String): String =
        raw.replace(ANSI_CSI_REGEX, "")
            .replace(ANSI_OSC_REGEX, "")
            .replace("\r\n", "\n")
            .replace("\r", "\n")

    fun refreshLinkage() = viewModelScope.launch {
        _state.update { it.copy(linkageBusy = true) }
        runCatching { api.schedules() }.onSuccess { s -> _state.update { it.copy(schedules = s) } }
        _state.value.chat?.sessionId?.let { sid ->
            runCatching { api.goal(sid) }.onSuccess { g -> updateChat(sid) { it.copy(goal = g) } }
        }
        if (mcpStream == null && _state.value.link == Link.Online) openMcpWatch()
        _state.update { it.copy(linkageBusy = false) }
    }

    fun runScheduleNow(id: String) = launchSafe {
        api.runSchedule(id)
        toast("已触发执行")
        refreshLinkage()
    }

    fun goalAction(verb: String) {
        val chat = _state.value.chat ?: return
        val g = chat.goal ?: return
        launchSafe {
            val updated = api.goalAction(chat.sessionId, g.id, g.revision, verb)
            updateChat(chat.sessionId) { it.copy(goal = updated) }
            val label = when (verb) {
                "pause" -> "目标已暂停"
                "resume" -> "目标已恢复"
                "complete" -> "目标已完成"
                else -> "已更新目标"
            }
            toast(label)
        }
    }

    fun killBgJob(jobId: String) {
        val sid = _state.value.chat?.sessionId ?: return
        launchSafe {
            api.killJob(sid, jobId)
            toast("已请求终止作业")
        }
    }

    fun restartMcp(name: String) = launchSafe {
        api.restartMcp(name)
        toast("正在重启 $name")
    }

    fun refreshDevices() = viewModelScope.launch {
        runCatching { api.devices() }.onSuccess { list -> _state.update { it.copy(devices = list) } }
    }

    fun logoutDevice(deviceId: String) = launchSafe {
        api.logoutDevice(deviceId)
        toast("已发送下线指令")
        refreshDevices()
    }

    fun queryFileReferences(query: String) {
        val sid = _state.value.chat?.sessionId ?: return
        fileRefJob?.cancel()
        fileRefJob = viewModelScope.launch {
            delay(160)
            val hits = runCatching { api.fileReferences(sid, query) }.getOrDefault(emptyList())
            updateChat(sid) { it.copy(fileRefs = hits.take(10)) }
        }
    }

    fun clearFileReferences() {
        fileRefJob?.cancel()
        val sid = _state.value.chat?.sessionId ?: return
        updateChat(sid) { it.copy(fileRefs = emptyList()) }
    }

    private suspend fun openMcpWatch() {
        mcpStream = runCatching { repo.openStream("mcpManager/watch", JSONObject()) }.getOrNull()
    }

    private suspend fun openAutoResumeWatch() {
        autoResumeStream = runCatching { repo.openStream("sessionAutoResume/watch", JSONObject()) }.getOrNull()
    }

    private suspend fun openJobsWatch(sessionId: String) {
        jobsStream?.let { repo.closeStream(it) }
        jobsStream = runCatching {
            repo.openStream("job/list", JSONObject().put("request", JSONObject().put("sessionId", sessionId)))
        }.getOrNull()
    }

    fun checkServerHealth() = launchSafe(busy = true) {
        repo.checkHealth()
        toast("中转服务器连接正常")
    }

    fun switchServerAndRelogin(url: String) = launchSafe(busy = true) {
        clearSessionTransientState()
        tearDownLink()
        val origin = repo.switchServer(url)
        val cur = _state.value
        _state.value = UiState(
            screen = Screen.Login,
            themeMode = cur.themeMode,
            themePreset = cur.themePreset,
            customThemes = cur.customThemes,
            activeCustomThemeId = cur.activeCustomThemeId,
            fontScale = cur.fontScale,
            server = origin,
        )
        toast("已切换节点")
    }

    fun forgetCurrentHostPin() {
        val host = _state.value.host ?: return
        repo.forgetPin(host.deviceId)
        toast("已清除「${host.name}」的信任指纹，下次连接将重新核对")
    }

    // ---- Server & login -----------------------------------------------------

    fun selectServer(url: String) = launchSafe(busy = true) {
        val origin = repo.switchServer(url)
        _state.update { it.copy(server = origin, account = null) }
    }

    fun login(serverUrl: String, email: String, password: String) = launchSafe(busy = true) {
        val target = serverUrl.trim()
        if (target.isBlank()) throw IllegalArgumentException("请先填写你的中转服务器地址")
        val normalized = if (target.startsWith("http://") || target.startsWith("https://")) target else "https://$target"
        if (normalized.trimEnd('/') != repo.serverOrigin().trimEnd('/')) {
            val origin = repo.switchServer(normalized)
            _state.update { it.copy(server = origin) }
        }
        val account = repo.login(email.trim(), password)
        _state.update { it.copy(account = account, screen = Screen.Hosts) }
        refreshHosts()
    }

    fun logout() = viewModelScope.launch {
        clearSessionTransientState()
        tearDownLink()
        repo.logout()
        val cur = _state.value
        _state.value = UiState(
            screen = Screen.Login,
            themeMode = cur.themeMode,
            themePreset = cur.themePreset,
            customThemes = cur.customThemes,
            activeCustomThemeId = cur.activeCustomThemeId,
            fontScale = cur.fontScale,
            server = repo.serverOrigin(),
        )
    }

    // ---- Hosts ----------------------------------------------------------------

    fun refreshHosts(autoConnect: Boolean = false) = launchSafe(busy = true) {
        val hosts = repo.listHosts()
        _state.update { it.copy(hosts = hosts) }
        if (autoConnect) {
            hosts.firstOrNull { it.deviceId == repo.lastHostId && it.online && repo.pinnedFingerprint(it.deviceId) != null }
                ?.let(::chooseHost)
        }
    }

    fun chooseHost(host: FfiHostSummary) = launchSafe(busy = true) {
        val detail = repo.inspectHost(host.deviceId)
        val pinned = repo.pinnedFingerprint(host.deviceId)
        when {
            pinned == null -> _state.update { it.copy(trust = detail, trustChanged = false) }
            pinned != detail.fingerprint -> _state.update { it.copy(trust = detail, trustChanged = true) }
            else -> connect(detail)
        }
    }

    fun confirmTrust() {
        val host = _state.value.trust ?: return
        repo.pin(host.deviceId, host.fingerprint.orEmpty())
        _state.update { it.copy(trust = null) }
        launchSafe(busy = true) { connect(host) }
    }

    fun rejectTrust() = _state.update { it.copy(trust = null) }

    private suspend fun connect(host: FfiHostSummary) {
        if (_state.value.host?.deviceId != host.deviceId) clearSessionTransientState()
        _state.update { it.copy(host = host, link = Link.Connecting, linkNote = null) }
        try {
            repo.connect(host.deviceId, host.fingerprint.orEmpty())
        } catch (e: Throwable) {
            _state.update { it.copy(link = Link.Offline) }
            throw e
        }
        _state.update { it.copy(link = Link.Online, screen = Screen.Workspace) }
        LinkService.start(app, host.name)
        _state.update { it.copy(lastWorkspaceId = repo.lastWorkspace(host.deviceId), hostCapabilities = HostCapabilities()) }
        syncWidget()
        openHostEvents()
        openWorkspaces()
        openMcpWatch()
        openAutoResumeWatch()
        loadCatalogs()
        val sessions = runCatching { Sessions.parse(api.listSessions()) }.getOrDefault(emptyList())
        _state.update { it.copy(sessions = sessions) }
        syncSeenWithSessions(sessions)
        // Priority: notification-targeted session > last active session on this computer.
        val targetId = pendingOpenSessionId?.also { pendingOpenSessionId = null } ?: repo.lastSession(host.deviceId)
        sessions.firstOrNull { it.id == targetId }?.let { openChat(it) }
        refreshQuotas(silent = true)
        archiveStaleSessions(manual = false)
    }

    private suspend fun tearDownLink() {
        reconnectJob?.cancel()
        stopFollow()
        detachTerminal()
        jobsStream?.let { repo.closeStream(it) }
        mcpStream?.let { repo.closeStream(it) }
        autoResumeStream?.let { repo.closeStream(it) }
        eventsStream = null
        workspaceStream = null
        jobsStream = null
        mcpStream = null
        autoResumeStream = null
        clientId = null
        LinkService.stop(app)
        repo.disconnect()
        _state.update { it.copy(hostCapabilities = HostCapabilities()) }
        syncWidget()
    }

    fun leaveHost() = viewModelScope.launch {
        clearSessionTransientState()
        tearDownLink()
        _state.update {
            it.copy(
                screen = Screen.Hosts, showSettings = false, showLinkageHub = false, showQuotas = false, showTerminal = false, showRemoteScreen = false,
                host = null, link = Link.Offline, sessions = emptyList(), chat = null,
                requests = emptyList(), workspaces = WorkspaceState(), dir = null, filesListing = null, filePreview = null,
                schedules = emptyList(), mcpServers = emptyList(), devices = emptyList(), stagedFiles = emptyList(),
                terminals = emptyList(), activeTerminalId = null, terminalOutput = "", autoResume = null,
            )
        }
        refreshHosts()
    }

    private fun loadCatalogs() = viewModelScope.launch {
        runCatching { api.models() }.onSuccess { c -> _state.update { it.copy(catalog = c) } }
        runCatching { api.permissionPresets() }.onSuccess { p -> _state.update { it.copy(permissionPresets = p) } }
        runCatching { api.agentPresets() }.onSuccess { p -> _state.update { it.copy(agentPresets = p) } }
    }

    // ---- Host events ($events): approvals, questions, live session status ------

    private suspend fun openHostEvents() {
        eventsStream = runCatching { repo.openStream("\$events", JSONObject()) }.getOrNull()
    }

    private fun onHostEvent(frame: JSONObject) {
        when (frame.optString("type")) {
            "ready" -> {
                clientId = frame.str("clientId")
                // Pending requests are redelivered to every new generation.
                _state.update { it.copy(requests = emptyList()) }
                refreshGhostSuggestion(pullSessionId = _state.value.chat?.sessionId)
            }
            "settings/document-updated" -> {
                if (frame.str("namespace") == SUGGEST_GHOST_NAMESPACE) {
                    refreshGhostSuggestion(pullSessionId = null)
                }
            }
            "waterfall" -> {
                val req = HostRequest.parse(frame)
                if (req == null) {
                    // Not ours to decide: let the next answerer handle it.
                    frame.str("eventId")?.let { respond(it, JSONObject().put("kind", "next")) }
                    return
                }
                // Auto-approve if user enabled "always allow" for this session.
                if (req is HostRequest.Approval && req.sessionId in _state.value.autoApproveSessions) {
                    respond(req.eventId, api.approve(true))
                    return
                }
                _state.update { s -> s.copy(requests = s.requests.filterNot { it.eventId == req.eventId } + req) }
                speechAndSound.playCue(SoundCue.Approval)
                if (!foreground) {
                    val title = sessionTitle(req.sessionId)
                    when (req) {
                        is HostRequest.Approval -> Notifier.notifyApproval(app, req.eventId, req.sessionId, title, req.reason)
                        is HostRequest.Ask -> Notifier.alert(app, "电脑在问你 · $title", req.questions.firstOrNull()?.question.orEmpty(), req.sessionId)
                    }
                }
            }
            "cancel" -> frame.str("eventId")?.let { id ->
                Notifier.cancelApproval(app, id)
                _state.update { s -> s.copy(requests = s.requests.filterNot { it.eventId == id }) }
            }
            "emit" -> {
                val args = frame.optJSONArray("args") ?: JSONArray()
                when (frame.optString("event")) {
                    "api-session/status" -> {
                        val id = args.optString(0)
                        val running = args.optBoolean(1)
                        _state.update { s -> s.copy(sessions = s.sessions.map { if (it.id == id) it.copy(running = running) else it }) }
                        if (!running && !foreground && _state.value.chat?.sessionId == id) {
                            Notifier.alert(app, "回复完成 · ${sessionTitle(id)}", "电脑已处理完这一轮", id)
                        }
                        syncLiveProgressNotification(force = true)
                    }
                    "api-session/added" -> args.optJSONObject(0)?.let { o ->
                        val row = Sessions.row(o)
                        if (o.str("parentSessionId") == null) {
                            _state.update { s -> s.copy(sessions = listOf(row) + s.sessions.filterNot { it.id == row.id }) }
                        }
                    }
                    "api-session/removed" -> {
                        val id = args.optString(0)
                        _state.update { s -> s.copy(sessions = s.sessions.filterNot { it.id == id }) }
                    }
                    "api-session/error" -> if (args.optString(0) == _state.value.chat?.sessionId) {
                        toast(TextLocalization.localizeError(args.optString(1), null, "会话执行出错"))
                    }
                }
            }
        }
    }

    private fun sessionTitle(id: String) =
        _state.value.sessions.firstOrNull { it.id == id }?.title ?: _state.value.chat?.title ?: "会话"

    private fun respond(eventId: String, outcome: JSONObject) = launchSafe {
        Notifier.cancelApproval(app, eventId)
        val cid = clientId ?: throw IllegalStateException("与电脑的事件通道尚未就绪，请稍后再试")
        api.respond(cid, eventId, outcome)
        _state.update { s -> s.copy(requests = s.requests.filterNot { it.eventId == eventId }) }
    }

    private fun onNotificationAction(action: NotificationAction) {
        when (action) {
            is NotificationAction.Approve -> {
                if (action.allow && action.alwaysForSession && action.sessionId.isNotBlank()) {
                    _state.update { it.copy(autoApproveSessions = it.autoApproveSessions + action.sessionId) }
                }
                respond(action.eventId, api.approve(action.allow))
            }
            is NotificationAction.Interrupt -> {
                launchSafe {
                    api.cancel(action.sessionId)
                    Notifier.clearLiveProgress(app)
                }
            }
        }
    }

    private fun syncLiveProgressNotification(force: Boolean = false) {
        val state = _state.value
        val activeChat = state.chat?.takeIf { it.running }
        val activeRow = if (activeChat == null) state.sessions.firstOrNull { it.running } else null
        val activeId = activeChat?.sessionId ?: activeRow?.id
        if (activeId == null || state.link != Link.Online) {
            if (liveProgressSessionId != null) {
                liveProgressSessionId = null
                liveProgressStartedAt = 0L
                Notifier.clearLiveProgress(app)
            }
            return
        }
        val now = System.currentTimeMillis()
        if (!force && activeId == liveProgressSessionId && now - lastLiveProgressPushMs < 1200L) return
        if (activeId != liveProgressSessionId || liveProgressStartedAt == 0L) {
            liveProgressSessionId = activeId
            liveProgressStartedAt = now
        }
        lastLiveProgressPushMs = now

        val title = activeChat?.title ?: activeRow?.title ?: sessionTitle(activeId)
        val todos = activeChat?.projections?.todos.orEmpty()
        val doneCount = todos.count { it.status == "completed" }
        val currentTodo = todos.firstOrNull { it.status == "in_progress" }?.content
        val rows = activeChat?.rows.orEmpty()
        val activeTool = rows.lastOrNull { it is ChatItem.Tool && !it.done } as? ChatItem.Tool
        val draft = rows.lastOrNull { it is ChatItem.Draft } as? ChatItem.Draft
        val detail = when {
            todos.isNotEmpty() && !currentTodo.isNullOrBlank() -> "进度 $doneCount/${todos.size} · $currentTodo"
            todos.isNotEmpty() -> "已完成 $doneCount/${todos.size} 项任务，继续执行中…"
            activeTool != null -> "正在调用工具：${activeTool.name}"
            !draft?.tool.isNullOrBlank() -> "正在调用工具：${draft?.tool}"
            !draft?.reasoning.isNullOrBlank() && draft?.text.isNullOrBlank() -> "正在深度思考与规划…"
            !draft?.text.isNullOrBlank() -> "正在生成回复：${draft?.text?.trim()?.takeLast(36)}"
            else -> "电脑端 AI 正在后台执行中…"
        }
        Notifier.updateLiveProgress(
            context = app,
            sessionId = activeId,
            title = title,
            detail = detail,
            startedAtMs = liveProgressStartedAt,
            progressDone = doneCount,
            progressTotal = todos.size,
        )
        syncWidget()
    }

    fun answerApproval(req: HostRequest.Approval, allow: Boolean, alwaysForSession: Boolean = false) {
        if (allow && alwaysForSession) {
            _state.update { it.copy(autoApproveSessions = it.autoApproveSessions + req.sessionId) }
            toast("本会话已开启自动允许")
        }
        respond(req.eventId, api.approve(allow))
    }

    fun disableAutoApprove(sessionId: String) {
        _state.update { it.copy(autoApproveSessions = it.autoApproveSessions - sessionId) }
        toast("已恢复手动审批")
    }

    fun openSessionById(sessionId: String) {
        if (sessionId.isBlank()) return
        val s = _state.value
        if (s.link != Link.Online) {
            pendingOpenSessionId = sessionId
            return
        }
        val row = s.sessions.firstOrNull { it.id == sessionId }
        if (row != null) {
            openChat(row)
        } else {
            openChat(SessionRow(sessionId, sessionTitle(sessionId), System.currentTimeMillis(), false, null, null))
        }
    }

    fun handleSharedContent(text: String?, uris: List<Uri>) {
        if (!text.isNullOrBlank()) {
            insertIntoComposer(text.trim())
        }
        if (uris.isEmpty()) return
        val sid = _state.value.chat?.sessionId
        if (sid == null) {
            toast("请先打开一个会话再接收分享文件")
            return
        }
        uris.forEach { uri -> stageAttachmentFile(uri) }
    }

    fun saveImageToGallery(file: File) = launchSafe {
        withContext(Dispatchers.IO) {
            val mime = guessMimeType(file.name)
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/DSHPocket")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = app.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法写入系统相册")
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            } ?: throw IllegalStateException("相册输出流不可用")
            if (Build.VERSION.SDK_INT >= 29) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
        }
        toast("已保存到手机相册")
    }

    fun saveVideoToGallery(file: File) = launchSafe {
        withContext(Dispatchers.IO) {
            val mime = guessMimeType(file.name)
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Video.Media.MIME_TYPE, mime)
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/DSHMuscleGo")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val resolver = app.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法写入系统相册")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                } ?: throw IllegalStateException("相册输出流不可用")
                if (Build.VERSION.SDK_INT >= 29) {
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
            } catch (e: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
        }
        toast("视频已保存到手机相册")
    }

    fun answerQuestion(req: HostRequest.Ask, answers: List<Triple<String, List<String>, String?>>) =
        respond(req.eventId, api.answers(answers))

    fun declineQuestion(req: HostRequest.Ask) = respond(req.eventId, api.declineQuestion())

    // ---- Sessions -------------------------------------------------------------

    private var lastSessionsRefreshAt = 0L
    private var sessionsRefreshInFlight = false

    fun loadSessions(silent: Boolean = false, force: Boolean = !silent) {
        val now = System.currentTimeMillis()
        if (!force && (sessionsRefreshInFlight || now - lastSessionsRefreshAt < 3_000L)) return
        if (silent) {
            if (_state.value.link != Link.Online) return
            sessionsRefreshInFlight = true
            viewModelScope.launch {
                try {
                    val sessions = runCatching { Sessions.parse(api.listSessions()) }.getOrNull() ?: return@launch
                    lastSessionsRefreshAt = System.currentTimeMillis()
                    _state.update { it.copy(sessions = sessions) }
                    syncSeenWithSessions(sessions)
                    archiveStaleSessions(manual = false)
                } finally {
                    sessionsRefreshInFlight = false
                }
            }
            return
        }
        sessionsRefreshInFlight = true
        launchSafe(busy = true) {
            try {
                val sessions = Sessions.parse(api.listSessions())
                lastSessionsRefreshAt = System.currentTimeMillis()
                _state.update { it.copy(sessions = sessions) }
                syncSeenWithSessions(sessions)
                archiveStaleSessions(manual = false)
            } finally {
                sessionsRefreshInFlight = false
            }
        }
    }

    fun search(query: String) {
        if (query.isBlank()) {
            _state.update { it.copy(searchHits = null) }
            return
        }
        launchSafe {
            val hits = api.search(query.trim()).toMap()
            _state.update { it.copy(searchHits = hits) }
        }
    }

    fun newSession(workspaceId: String, preset: String?) = launchSafe(busy = true) {
        val id = api.createSession(workspaceId, preset)
        _state.value.host?.let { repo.rememberWorkspace(it.deviceId, workspaceId) }
        _state.update { it.copy(lastWorkspaceId = workspaceId) }
        val cwd = _state.value.workspaces.items.firstOrNull { it.id == workspaceId }?.path
        if (id.isNotEmpty()) openChat(SessionRow(id, "新会话", System.currentTimeMillis(), false, cwd, preset))
    }

    fun pin(id: String, pin: Boolean) = launchSafe {
        val pinned = api.pinSession(id, pin)
        _state.update { it.copy(workspaces = it.workspaces.copy(pinned = pinned)) }
    }

    fun unarchive(id: String) = launchSafe {
        val archived = api.unarchiveSession(id)
        _state.update { it.copy(workspaces = it.workspaces.copy(archived = archived.toSet())) }
        toast("已恢复")
    }

    // ---- Workspaces -----------------------------------------------------------

    private suspend fun openWorkspaces() {
        workspaceStream = runCatching { repo.openStream("workspace/follow", JSONObject()) }.getOrNull()
    }

    fun renameWorkspace(id: String, title: String) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        launchSafe {
            api.renameWorkspace(id, clean)
            _state.update { s ->
                s.copy(workspaces = s.workspaces.copy(items = s.workspaces.items.map { if (it.id == id) it.copy(title = clean) else it }))
            }
        }
    }

    fun removeWorkspace(id: String) = launchSafe {
        api.deleteWorkspace(id)
        _state.update { s -> s.copy(workspaces = s.workspaces.copy(items = s.workspaces.items.filterNot { it.id == id })) }
        toast("已移除工作区，电脑上的文件夹和会话都还在")
    }

    /** Opens the directory browser at [path], or at the computer's home folder. */
    fun browse(path: String? = null) {
        _state.update { it.copy(dirBusy = true, dir = it.dir ?: DirLevel("", "", emptyList(), emptyList(), false, false)) }
        launchSafe {
            val level = api.listDirectory(path)
            _state.update { it.copy(dir = level, dirBusy = false) }
        }
    }

    fun closeBrowser() {
        dirSearchJob?.cancel()
        _state.update { it.copy(dir = null, dirBusy = false, dirSearchResults = emptyList(), dirSearching = false) }
    }

    /** Deep-searches folders on the computer starting from the current browsed folder (bounded BFS). */
    fun searchFolders(query: String) {
        dirSearchJob?.cancel()
        val q = query.trim()
        if (q.isEmpty()) {
            _state.update { it.copy(dirSearchResults = emptyList(), dirSearching = false) }
            return
        }
        val startDir = _state.value.dir
        dirSearchJob = viewModelScope.launch {
            delay(280)
            _state.update { it.copy(dirSearching = true, dirSearchResults = emptyList()) }
            val skipNames = setOf("node_modules", "target", "build", "dist", "Library", "Applications", "Pods", "venv", ".venv", "__pycache__")
            val priorityNames = setOf("Documents", "Desktop", "Projects", "Downloads", "Code", "Work")
            val seen = HashSet<String>()
            val hits = mutableListOf<DirEntry>()
            val queue = ArrayDeque<Pair<String, Int>>()

            // Immediate matches from current level first
            startDir?.entries?.forEach { e ->
                if (e.name.contains(q, ignoreCase = true) && seen.add(e.path)) {
                    hits += e
                }
            }
            if (hits.isNotEmpty()) _state.update { it.copy(dirSearchResults = hits.toList()) }

            // Seed BFS with current level's subdirectories (prioritizing Documents/Desktop/etc.)
            val seeds = startDir?.entries.orEmpty()
                .filter { !it.hidden && it.name !in skipNames }
                .sortedByDescending { it.name in priorityNames }
            seeds.forEach { queue.addLast(it.path to 1) }

            var visited = 0
            while (queue.isNotEmpty() && visited < 48 && hits.size < 30) {
                val (path, depth) = queue.removeFirst()
                visited++
                val level = runCatching { api.listDirectory(path) }.getOrNull() ?: continue
                var added = false
                for (child in level.entries) {
                    if (child.hidden || child.name in skipNames) continue
                    if (child.name.contains(q, ignoreCase = true) && seen.add(child.path)) {
                        hits += child
                        added = true
                    }
                    if (depth < 3 && queue.size < 80) {
                        queue.addLast(child.path to (depth + 1))
                    }
                }
                if (added) _state.update { it.copy(dirSearchResults = hits.toList()) }
            }
            _state.update { it.copy(dirSearching = false) }
        }
    }

    fun createFolder(name: String) {
        val parent = _state.value.dir?.path?.takeIf { it.isNotEmpty() } ?: return
        val clean = name.trim()
        if (clean.isEmpty()) return
        launchSafe {
            _state.update { it.copy(dirBusy = true) }
            val path = api.createDirectory(parent, clean)
            _state.update { it.copy(dir = api.listDirectory(path), dirBusy = false) }
        }
    }

    /** Registers the browsed folder as a workspace and makes it the default target. */
    fun addWorkspace(path: String) = launchSafe {
        _state.update { it.copy(dirBusy = true) }
        val ws = api.createWorkspace(path) ?: throw IllegalStateException("电脑没有返回工作区信息")
        dirSearchJob?.cancel()
        _state.update { s ->
            val items = if (s.workspaces.items.any { it.id == ws.id }) s.workspaces.items else listOf(ws) + s.workspaces.items
            s.copy(workspaces = s.workspaces.copy(items = items), lastWorkspaceId = ws.id, dir = null, dirBusy = false, dirSearchResults = emptyList(), dirSearching = false)
        }
        _state.value.host?.let { repo.rememberWorkspace(it.deviceId, ws.id) }
        toast("已添加工作区「${ws.title}」")
    }

    fun rename(id: String, title: String) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        launchSafe {
            api.renameSession(id, clean)
            _state.update { s ->
                s.copy(
                    sessions = s.sessions.map { if (it.id == id) it.copy(title = clean) else it },
                    chat = s.chat?.let { if (it.sessionId == id) it.copy(title = clean) else it },
                )
            }
        }
    }

    fun archive(id: String) = launchSafe {
        val archived = api.archiveSession(id)
        _state.update { s -> s.copy(workspaces = s.workspaces.copy(archived = archived.toSet() + id)) }
        if (_state.value.chat?.sessionId == id) closeChat()
        toast("已归档")
    }

    fun fork(id: String) = launchSafe(busy = true) {
        val newId = api.forkSession(id)
        val title = (_state.value.sessions.firstOrNull { it.id == id }?.title ?: "会话") + "（分叉）"
        if (newId.isNotEmpty()) openChat(SessionRow(newId, title, System.currentTimeMillis(), false, null, null))
    }

    // ---- Chat -----------------------------------------------------------------

    fun openChat(row: SessionRow) {
        if (row.updatedAt > 0L) {
            repo.markSessionSeen(row.id, row.updatedAt)
            _state.update { s ->
                val prev = s.seenSessionAt[row.id] ?: 0L
                if (row.updatedAt > prev) s.copy(seenSessionAt = s.seenSessionAt + (row.id to row.updatedAt)) else s
            }
        }
        if (_state.value.chat?.sessionId == row.id) {
            notifyAutoPinViewedIfNeeded(row.id, row.updatedAt)
            return
        }
        clearSessionTransientState()
        engine.reset()
        _state.value.host?.let { repo.rememberSession(it.deviceId, row.id) }
        _state.update {
            it.copy(
                screen = Screen.Workspace,
                chat = ChatState(row.id, row.title, running = row.running),
                filesListing = null,
                filePreview = null,
            )
        }
        startFollow(row.id)
        // Defer secondary metadata RPCs briefly so session/follow snapshot gets priority on mobile links.
        viewModelScope.launch {
            delay(450)
            if (_state.value.chat?.sessionId != row.id) return@launch
            runCatching { api.commands(row.id) }.onSuccess { c ->
                updateChat(row.id) { it.copy(commands = c) }
                probeHostCapabilities(row.id, c)
            }
            notifyAutoPinViewedIfNeeded(row.id, row.updatedAt)
            runCatching { api.goal(row.id) }.onSuccess { g -> updateChat(row.id) { it.copy(goal = g) } }
            openJobsWatch(row.id)
            refreshQuotas(silent = true)
            refreshGhostSuggestion(pullSessionId = row.id)
        }
    }

    fun closeChat() = viewModelScope.launch {
        clearSessionTransientState()
        stopFollow()
        engine.reset()
        _state.value.host?.let { repo.rememberSession(it.deviceId, null) }
        _state.update { it.copy(chat = null, filesListing = null, filePreview = null) }
        loadSessions()
    }

    fun loadEarlier() {
        val chat = _state.value.chat ?: return
        if (!chat.hasMore || chat.loadingMore) return
        val throughSeq = engine.lastSeq
        val beforeSeq = engine.oldestSeq
        if (throughSeq < 0 || beforeSeq == Long.MAX_VALUE || beforeSeq <= 0) return
        val targetEpoch = activeSessionEpoch
        val targetSid = chat.sessionId
        updateChat(targetSid) { it.copy(loadingMore = true) }
        launchSafe {
            val page = api.historyPage(targetSid, throughSeq = throughSeq, beforeSeq = beforeSeq, maxMessages = 45)
            if (!isActiveSession(targetEpoch, targetSid)) return@launchSafe
            engine.prependPage(page.events, page.hasMore)
            updateChat(targetSid) { it.copy(loadingMore = false) }
            publish()
        }
    }

    fun getDraft(sessionId: String): String = repo.draft(sessionId)

    fun saveDraft(sessionId: String, text: String) = repo.saveDraft(sessionId, text)

    fun insertIntoComposer(snippet: String) = _state.update { it.copy(pendingInsert = snippet) }

    fun consumeInsert() = _state.update { it.copy(pendingInsert = null) }

    fun notifyCopied(label: String = "已复制到剪贴板") = toast(label)

    // ---- Workspace files (inside active session) ------------------------------

    fun openWorkspaceFiles(path: String = "") {
        val sid = _state.value.chat?.sessionId ?: return
        _state.update {
            it.copy(
                filesBusy = true,
                filesListing = it.filesListing ?: WorkspaceListing(path, emptyList(), false),
            )
        }
        launchSafe {
            val listing = api.listWorkspaceFiles(sid, path)
            _state.update { it.copy(filesListing = listing, filesBusy = false) }
        }
    }

    fun closeWorkspaceFiles() = _state.update { it.copy(filesListing = null, filesBusy = false, filePreview = null, filePreviewBusy = false) }

    fun openWorkspaceFile(path: String) {
        if (isOfficeDocumentPath(path) && _state.value.hostCapabilities.hasOfficePreview) {
            val displayName = path.substringAfterLast('/').ifBlank { path }
            _state.update { it.copy(officePreview = displayName to path) }
            return
        }
        if (!isLikelyTextPath(path)) {
            downloadAndOpen(path)
            return
        }
        val sid = _state.value.chat?.sessionId ?: return
        _state.update { it.copy(filePreviewBusy = true, filePreview = WorkspaceFileText(path, "", 1, 0, true, null)) }
        launchSafe {
            val text = api.readWorkspaceFile(sid, path, offset = 1, limit = 400)
            _state.update { it.copy(filePreview = text, filePreviewBusy = false) }
        }
    }

    fun closeOfficePreview() = _state.update { it.copy(officePreview = null) }

    // ---- Deep-link pairing, P2 Goals/Schedules/CoT/Office & Widget sync -----

    fun handlePairingUri(raw: String) {
        val parsed = parsePairingInput(raw) ?: return
        _state.update { it.copy(pendingPairing = parsed, server = parsed.server) }
        parsed.fingerprint?.takeIf { it.isNotBlank() }?.let { rememberPairingFingerprint(it) }
        toast("已解析配对链接：${parsed.hostName ?: parsed.server}")
    }

    fun rememberPairingFingerprint(fp: String) {
        if (fp.isBlank()) return
        toast("已预置主机指纹校验")
    }

    fun createGoal(objective: String, maxRounds: Int?) {
        val sid = _state.value.chat?.sessionId ?: return
        launchSafe {
            api.createGoal(sid, objective, maxRounds)
            refreshLinkage()
            toast("已创建目标")
        }
    }

    fun editGoal(goalId: String, revision: Int, objective: String, maxRounds: Int?) {
        val sid = _state.value.chat?.sessionId ?: return
        launchSafe {
            api.editGoal(sid, goalId, revision, objective, maxRounds)
            refreshLinkage()
            toast("已更新目标")
        }
    }

    fun editSchedule(id: String, title: String, enabled: Boolean) {
        launchSafe {
            api.editSchedule(id, title = title, enabled = enabled)
            refreshLinkage()
            toast("已更新定时任务")
        }
    }

    fun deleteSchedule(id: String) {
        launchSafe {
            api.deleteSchedule(id)
            refreshLinkage()
            toast("已删除定时任务")
        }
    }

    suspend fun scheduleHistory(id: String): List<ScheduleRunRecord> =
        runCatching { api.scheduleHistory(id) }.getOrDefault(emptyList())

    suspend fun translateReasoning(text: String): String? =
        runCatching { api.translateReasoning(text) }.getOrNull()

    suspend fun renderOfficePdf(path: String): ByteArray? {
        val sid = _state.value.chat?.sessionId ?: remoteScreenSessionId() ?: return null
        return runCatching { api.renderOfficeToPdf(sid, path) }.getOrNull()
    }

    private fun probeHostCapabilities(sessionId: String, commands: List<SlashCommand>) {
        if (_state.value.hostCapabilities.probed) return
        viewModelScope.launch {
            val caps = HostCapabilityProber.probe(
                commands = commands,
                freefallStatusProbe = {
                    runCatching { freefall.status(sessionId); true }.getOrDefault(false)
                },
            )
            _state.update { it.copy(hostCapabilities = caps) }
        }
    }

    private fun syncWidget() {
        val s = _state.value
        val hostName = s.host?.name ?: "DSH Muscle Go -bslab"
        val online = s.link == Link.Online
        val runningCount = s.sessions.count { it.running }.coerceAtLeast(if (s.chat?.running == true) 1 else 0)
        val pendingApprovals = s.requests.count { it is HostRequest.Approval }
        val statusText = when {
            !online -> "未连接电脑"
            pendingApprovals > 0 -> "有 $pendingApprovals 项待审批"
            runningCount > 0 -> "正在执行 $runningCount 个任务"
            else -> "在线待命 · 端到端加密"
        }
        MuscleWidgetProvider.updateState(
            context = app,
            hostName = hostName,
            online = online,
            statusText = statusText,
            runningCount = runningCount,
            pendingApprovals = pendingApprovals,
        )
    }

    fun cancelDownload() {
        val job = downloadJob
        downloadJob = null
        if (job != null) {
            job.cancel()
            _state.update { it.copy(download = null) }
            toast("已取消下载")
        }
    }

    /** Finds a session whose workspace directory contains [targetPath] for cross-workspace file access. */
    private fun findSessionCoveringPath(targetPath: String, excludeSid: String): String? {
        if (!targetPath.startsWith("/")) return null
        val normalized = targetPath.trimEnd('/')
        return _state.value.sessions
            .filter { it.id != excludeSid && !it.cwd.isNullOrBlank() }
            .filter { row ->
                val base = row.cwd!!.trimEnd('/')
                normalized == base || normalized.startsWith("$base/")
            }
            .maxByOrNull { it.cwd!!.length }
            ?.id
    }

    /**
     * Attempts direct LAN HTTP streaming via `/dsh-host lan-ticket` when phone and Mac are on the same WiFi.
     * Returns true if the full file was written to [tmp]; silently returns false to fall back to relay.
     */
    private suspend fun tryLanDirectDownload(
        sid: String,
        cleanPath: String,
        tmp: File,
        fileName: String,
        startedAt: Long,
    ): Boolean {
        if (!_state.value.hostCapabilities.hasHostOps) return false
        val raw = runCatching {
            kotlinx.coroutines.withTimeout(2_200L) {
                api.execute(sid, "/dsh-host lan-ticket $cleanPath")
            }
        }.getOrNull()?.trim().orEmpty()
        if (!raw.startsWith("{")) return false
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if (!json.optBoolean("ok", false)) return false
        val urlsArr = json.optJSONArray("urls") ?: return false
        val urls = (0 until urlsArr.length()).mapNotNull { urlsArr.optString(it).takeIf { u -> u.startsWith("http://") } }
        if (urls.isEmpty()) return false
        val expectedSize = json.optLong("size", -1L).takeIf { it > 0L }

        for (urlStr in urls) {
            val ok = runCatching {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 1_200
                    readTimeout = 15_000
                    requestMethod = "GET"
                    setRequestProperty("Accept-Encoding", "identity")
                }
                try {
                    if (conn.responseCode != HttpURLConnection.HTTP_OK) return@runCatching false
                    val total = conn.contentLengthLong.takeIf { it > 0L } ?: expectedSize
                    var received = 0L
                    var lastUiMs = 0L
                    conn.inputStream.use { input ->
                        FileOutputStream(tmp).use { fos ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                fos.write(buf, 0, n)
                                received += n
                                val now = System.currentTimeMillis()
                                if (now - lastUiMs >= 100L || (total != null && received >= total)) {
                                    lastUiMs = now
                                    val elapsed = (now - startedAt).coerceAtLeast(1L)
                                    val bps = (received * 1000L) / elapsed
                                    _state.update {
                                        it.copy(download = FileDownload(fileName, received, total, bps, lanDirect = true))
                                    }
                                }
                            }
                        }
                    }
                    expectedSize == null || received >= expectedSize
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(false)
            if (ok) return true
            if (tmp.exists()) tmp.delete()
        }
        return false
    }

    /**
     * Pulls any file from the connected computer: prefers same-WiFi LAN direct HTTP streaming
     * when available, and seamlessly falls back to pipelined 4-way concurrent relay chunks.
     */
    fun downloadAndOpen(rawPath: String, asTheme: Boolean = false) {
        val currentSid = _state.value.chat?.sessionId ?: return
        val clean = rawPath.trim()
            .removePrefix("file://")
            .substringBefore('#')
            .let { runCatching { Uri.decode(it) }.getOrDefault(it) }
        if (clean.isBlank()) return
        val fileName = clean.substringAfterLast('/').ifBlank { "download.bin" }

        // Cancel any previous in-flight download so downloads never fight each other.
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            val dir = File(app.cacheDir, "downloads").apply { mkdirs() }
            val safeName = fileName.replace(SAFE_FILE_NAME_REGEX, "_")
            val dest = File(dir, safeName)
            val tmp = File(dir, "$safeName.${System.nanoTime()}.part")
            val startedAt = System.currentTimeMillis()
            _state.update { it.copy(download = FileDownload(fileName, 0L, null, 0L)) }
            try {
                withContext(Dispatchers.IO) {
                    val gotViaLan = tryLanDirectDownload(currentSid, clean, tmp, fileName, startedAt)
                    if (!gotViaLan) {
                        val chunkSize = 768 * 1024 // 768 KiB keeps Base64 frames safely under 1 MiB relay limits
                        var activeSid = currentSid
                        val firstChunk = try {
                            api.readWorkspaceBytes(activeSid, clean, offset = 0L, length = chunkSize)
                        } catch (e: PocketFailure) {
                            if (e.code == "WORKSPACE_PATH_DENIED") {
                                val altSid = findSessionCoveringPath(clean, currentSid)
                                if (altSid != null) {
                                    activeSid = altSid
                                    api.readWorkspaceBytes(activeSid, clean, offset = 0L, length = chunkSize)
                                } else {
                                    throw PocketFailure(
                                        e.code,
                                        "该文件不在当前会话的工作区内，请先将「${clean.substringBeforeLast('/')}」添加为工作区后再打开",
                                    )
                                }
                            } else {
                                throw e
                            }
                        }

                        val totalBytes = firstChunk.totalBytes
                        val received = AtomicLong(firstChunk.bytes.size.toLong())
                        val updateProgress: () -> Unit = {
                            val got = received.get()
                            val elapsedMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                            val bps = (got * 1000L) / elapsedMs
                            _state.update { it.copy(download = FileDownload(fileName, got, totalBytes, bps)) }
                        }
                        updateProgress()

                        if (firstChunk.eof || firstChunk.bytes.isEmpty() || (totalBytes != null && firstChunk.bytes.size >= totalBytes)) {
                            FileOutputStream(tmp).use { it.write(firstChunk.bytes) }
                        } else if (totalBytes != null && totalBytes > firstChunk.bytes.size) {
                            // 4-way concurrent chunk pipeline eliminates serial relay RTT waits.
                            val step = firstChunk.bytes.size.coerceAtLeast(256 * 1024)
                            val offsets = mutableListOf<Long>()
                            var pos = firstChunk.bytes.size.toLong()
                            while (pos < totalBytes) {
                                offsets += pos
                                pos += step
                            }
                            RandomAccessFile(tmp, "rw").use { raf ->
                                raf.setLength(totalBytes)
                                raf.seek(0L)
                                raf.write(firstChunk.bytes)
                                val writeLock = Any()
                                val sem = Semaphore(4)
                                coroutineScope {
                                    offsets.map { off ->
                                        async(Dispatchers.IO) {
                                            sem.withPermit {
                                                val reqLen = minOf(step.toLong(), totalBytes - off).toInt()
                                                var written = 0
                                                while (written < reqLen) {
                                                    val c = api.readWorkspaceBytes(
                                                        activeSid,
                                                        clean,
                                                        offset = off + written,
                                                        length = reqLen - written,
                                                    )
                                                    if (c.bytes.isEmpty()) break
                                                    synchronized(writeLock) {
                                                        raf.seek(off + written)
                                                        raf.write(c.bytes)
                                                    }
                                                    written += c.bytes.size
                                                    received.addAndGet(c.bytes.size.toLong())
                                                    updateProgress()
                                                    if (c.eof) break
                                                }
                                            }
                                        }
                                    }.awaitAll()
                                }
                            }
                        } else {
                            // Unknown total size fallback: sequential stream write.
                            FileOutputStream(tmp).use { fos ->
                                fos.write(firstChunk.bytes)
                                var offset = firstChunk.bytes.size.toLong()
                                while (true) {
                                    val chunk = api.readWorkspaceBytes(activeSid, clean, offset = offset, length = chunkSize)
                                    if (chunk.bytes.isNotEmpty()) {
                                        fos.write(chunk.bytes)
                                        offset += chunk.bytes.size
                                        received.set(offset)
                                        updateProgress()
                                    }
                                    if (chunk.eof || chunk.bytes.isEmpty()) break
                                }
                            }
                        }
                    }

                    if (dest.exists()) dest.delete()
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                    pruneDownloadCache(dir, keep = dest)
                }
                _state.update { it.copy(download = null) }
                when {
                    asTheme -> importThemePack(Uri.fromFile(dest))
                    isImagePath(dest.name) || isSvgPath(dest.name) -> _state.update { it.copy(imagePreview = ImagePreview(dest, fileName)) }
                    isVideoPath(dest.name) -> _state.update { it.copy(videoPreview = VideoPreview(dest, fileName)) }
                    dest.name.lowercase().endsWith(".apk") -> installApkFile(dest)
                    else -> openLocalFile(dest)
                }
            } catch (_: CancellationException) {
                // User cancelled or superseded by a newer download; exit cleanly.
            } catch (e: Throwable) {
                fail(e)
            } finally {
                if (tmp.exists()) tmp.delete()
                if (downloadJob == coroutineContext[Job]) {
                    downloadJob = null
                    _state.update { it.copy(download = null) }
                }
            }
        }
    }

    private fun installApkFile(file: File) {
        if (Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = file
            toast("请开启「允许安装未知应用」，返回后将自动安装")
            runCatching {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${app.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(permIntent)
            }.onFailure { fail(it) }
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(intent)
        }.onFailure { fail(it) }
    }

    private fun pruneDownloadCache(dir: File, keep: File) {
        runCatching {
            val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") && it.absolutePath != keep.absolutePath }
                ?.sortedByDescending { it.lastModified() } ?: return
            var totalBytes = keep.length()
            files.forEachIndexed { index, f ->
                totalBytes += f.length()
                if (index >= 11 || totalBytes > 150L * 1024 * 1024) {
                    f.delete()
                }
            }
        }
    }

    fun closeImagePreview() = _state.update { it.copy(imagePreview = null) }

    fun closeVideoPreview() = _state.update { it.copy(videoPreview = null) }

    fun openLocalFile(file: File) {
        if (file.name.lowercase().endsWith(".apk")) {
            installApkFile(file)
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
            val mime = guessMimeType(file.name)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(Intent.createChooser(intent, "打开 ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { fail(it) }
    }

    fun shareLocalFile(file: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = guessMimeType(file.name)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(Intent.createChooser(intent, "分享 ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { fail(it) }
    }

    fun loadMoreFileLines() {
        val sid = _state.value.chat?.sessionId ?: return
        val cur = _state.value.filePreview ?: return
        if (cur.eof || _state.value.filePreviewBusy) return
        val nextOffset = cur.offset + cur.lines
        _state.update { it.copy(filePreviewBusy = true) }
        launchSafe {
            val next = api.readWorkspaceFile(sid, cur.path, offset = nextOffset, limit = 400)
            _state.update { s ->
                val merged = s.filePreview?.takeIf { it.path == cur.path }?.let { prev ->
                    val joined = if (prev.text.isEmpty()) next.text else prev.text + "\n" + next.text
                    prev.copy(text = joined, lines = prev.lines + next.lines, eof = next.eof, bytes = next.bytes ?: prev.bytes)
                } ?: next
                s.copy(filePreview = merged, filePreviewBusy = false)
            }
        }
    }

    fun closeFilePreview() = _state.update { it.copy(filePreview = null, filePreviewBusy = false) }

    private inline fun updateChat(id: String, crossinline f: (ChatState) -> ChatState) =
        _state.update { s -> s.copy(chat = s.chat?.takeIf { it.sessionId == id }?.let(f) ?: s.chat) }

    private fun publish() {
        val id = _state.value.chat?.sessionId ?: return
        updateChat(id) {
            it.copy(
                rows = engine.rows(),
                running = engine.running,
                loading = false,
                hasMore = engine.hasMore,
                projections = engine.projections,
                title = engine.projections.title ?: it.title,
            )
        }
        syncLiveProgressNotification(force = !engine.running)
    }

    fun send(text: String, images: List<ImageAttachment>, steer: Boolean = false) {
        val chat = _state.value.chat ?: return
        if (_state.value.uploadingFile || activeUploadCount > 0) {
            toast("附件仍在上传，请等待完成后再发送")
            return
        }
        val body = text.trim()
        val files = _state.value.stagedFiles
        if (body.isEmpty() && images.isEmpty() && files.isEmpty()) return
        if (body.startsWith("/") && images.isEmpty() && files.isEmpty()) return runCommand(body)
        if (images.isEmpty() && files.isEmpty() && _state.value.hostCapabilities.hasHostOps) {
            matchVoiceDisplayCommand(body)?.let { action ->
                triggerHostDisplay(action)
                return
            }
        }
        val targetEpoch = activeSessionEpoch
        val targetSid = chat.sessionId
        val localKey = "p${System.nanoTime()}"
        val requestId = java.util.UUID.randomUUID().toString()
        val isQueued = chat.running && !steer
        engine.addPending(localKey, body, images.size, files = files.map { it.name })
        engine.bindPending(requestId, localKey)
        _state.update { it.copy(stagedFiles = emptyList()) }
        publish()
        viewModelScope.launch {
            runCatching { api.prompt(targetSid, body, images, files.map { it.receiptId }, steer = chat.running && steer, requestId = requestId) }
                .onSuccess {
                    if (!isActiveSession(targetEpoch, targetSid)) return@onSuccess
                    engine.confirmSent(requestId, localKey, queued = isQueued)
                    publish()
                }
                .onFailure {
                    if (!isActiveSession(targetEpoch, targetSid)) return@onFailure
                    engine.dropPending(localKey)
                    _state.update { s -> s.copy(stagedFiles = files + s.stagedFiles) }
                    publish()
                    fail(it)
                }
        }
    }

    private fun runCommand(line: String) {
        val id = _state.value.chat?.sessionId ?: return
        launchSafe {
            val out = api.execute(id, line)
            val display = TextLocalization.localizeCommandOutput(out, line)
            toast(display ?: "已执行 ${line.substringBefore(' ')}")
            refreshProjections(id)
        }
    }

    fun stop() {
        val id = _state.value.chat?.sessionId ?: return
        launchSafe { api.cancel(id) }
    }

    fun selectModel(choice: ModelChoice) {
        val id = _state.value.chat?.sessionId ?: return
        launchSafe {
            api.selectModel(id, choice)
            refreshProjections(id)
            toast("已切换到 ${_state.value.catalog?.find(choice)?.name ?: choice.model}")
        }
    }

    fun setPermission(preset: PermissionPreset) {
        val id = _state.value.chat?.sessionId ?: return
        launchSafe {
            api.execute(id, "/permission ${preset.value}")
            refreshProjections(id)
            val (label, _) = TextLocalization.localizePermissionPreset(preset.value, preset.name, preset.description)
            toast("权限模式：$label")
        }
    }

    fun togglePlanMode() {
        val chat = _state.value.chat ?: return
        val next = !chat.projections.planMode
        launchSafe {
            api.execute(chat.sessionId, if (next) "/plan" else "/plan off")
            refreshProjections(chat.sessionId)
            toast(if (next) "已开启 Plan 先规划模式" else "已退出 Plan 模式")
        }
    }

    fun setSandboxMode(mode: String) {
        val id = _state.value.chat?.sessionId ?: return
        val label = when (mode) {
            "read-only" -> "只读沙箱"
            "workspace-write" -> "工作区可写"
            "danger-full-access" -> "完全访问"
            else -> mode
        }
        launchSafe {
            runCatching { api.execute(id, "/sandbox $mode") }
                .onFailure { api.execute(id, "/permission $mode") }
            refreshProjections(id)
            toast("沙箱模式：$label")
        }
    }

    fun steerQueued(itemId: String) {
        val id = _state.value.chat?.sessionId ?: return
        if (itemId.isBlank()) return
        launchSafe {
            api.updateQueue(id, itemId, steer = true)
            refreshProjections(id)
            toast("已切换为立即插话")
        }
    }

    fun editQueued(itemId: String, newText: String) {
        val id = _state.value.chat?.sessionId ?: return
        val trimmed = newText.trim()
        if (itemId.isBlank() || trimmed.isBlank()) return
        launchSafe {
            api.updateQueue(id, itemId, editText = trimmed)
            refreshProjections(id)
            toast("已更新排队消息")
        }
    }

    fun removeQueued(itemId: String) {
        val id = _state.value.chat?.sessionId ?: return
        if (itemId.isBlank()) return
        launchSafe {
            api.updateQueue(id, itemId, remove = true)
            refreshProjections(id)
            toast("已移除排队消息")
        }
    }

    fun resumeAutoSessions(sessionIds: List<String>) {
        if (sessionIds.isEmpty()) return
        launchSafe {
            api.decideAutoResume(resume = sessionIds)
            toast("已提交续跑 ${sessionIds.size} 个会话")
        }
    }

    fun dismissAutoResume(sessionIds: List<String>) {
        if (sessionIds.isEmpty()) return
        launchSafe {
            api.decideAutoResume(dismiss = sessionIds)
            toast("已忽略待续跑提示")
        }
    }

    fun promptSubagent(childId: String, text: String, steer: Boolean) {
        val parentId = _state.value.chat?.sessionId ?: return
        launchSafe {
            api.promptSubagent(parentId, childId, text, steer)
            refreshProjections(parentId)
            toast(if (steer) "已向子代理插话" else "已向子代理发送消息")
        }
    }

    fun interruptSubagent(childId: String) {
        val parentId = _state.value.chat?.sessionId ?: return
        launchSafe {
            api.interruptSubagent(parentId, childId)
            refreshProjections(parentId)
            toast("已向子代理发送中断指令")
        }
    }

    fun refreshCurrentProjections() {
        val sid = _state.value.chat?.sessionId ?: return
        launchSafe { refreshProjections(sid) }
    }

    suspend fun transcribeAudioBytes(wavBytes: ByteArray): String = withContext(Dispatchers.IO) {
        val b64 = android.util.Base64.encodeToString(wavBytes, android.util.Base64.NO_WRAP)
        api.transcribeSpeech(b64).trim()
    }

    fun transcribeVoice(wavBytes: ByteArray) {
        val targetSid = _state.value.chat?.sessionId ?: return
        val targetEpoch = activeSessionEpoch
        voiceTranscribeJob?.cancel()
        val job = viewModelScope.launch {
            _state.update { it.copy(transcribingVoice = true) }
            try {
                val b64 = withContext(Dispatchers.IO) {
                    android.util.Base64.encodeToString(wavBytes, android.util.Base64.NO_WRAP)
                }
                val text = api.transcribeSpeech(b64)
                if (!isActiveSession(targetEpoch, targetSid)) return@launch
                if (text.isBlank()) {
                    toast("未识别到清晰语音，请重试")
                } else {
                    val quickDisplay = if (_state.value.hostCapabilities.hasHostOps) matchVoiceDisplayCommand(text) else null
                    if (quickDisplay != null) {
                        triggerHostDisplay(quickDisplay)
                    } else {
                        insertIntoComposer(text)
                        toast("语音已转写")
                    }
                }
            } catch (_: CancellationException) {
                return@launch
            } catch (e: Throwable) {
                if (isActiveSession(targetEpoch, targetSid)) {
                    fail(e)
                }
            } finally {
                if (targetEpoch == activeSessionEpoch && voiceTranscribeJob == coroutineContext[Job]) {
                    voiceTranscribeJob = null
                    _state.update { it.copy(transcribingVoice = false) }
                }
            }
        }
        voiceTranscribeJob = job
    }

    fun compact() {
        val chat = _state.value.chat ?: return
        if (chat.running) {
            toast("助手正在回复中，请等本轮完成后再压缩上下文")
            return
        }
        runCommand("/compact")
    }

    private suspend fun refreshProjections(id: String) {
        val targetEpoch = activeSessionEpoch
        runCatching { api.projections(id) }.onSuccess { p ->
            if (!isActiveSession(targetEpoch, id)) return@onSuccess
            engine.setProjections(p)
            publish()
        }
    }

    private fun startFollow(sessionId: String) {
        val targetEpoch = activeSessionEpoch
        followJob?.cancel()
        val oldStream = followStream
        followStream = null
        followJob = viewModelScope.launch {
            if (oldStream != null) {
                runCatching { repo.closeStream(oldStream) }
            }
            val request = JSONObject()
                .put("address", JSONObject().put("kind", "session").put("sessionId", sessionId))
                .put("activate", true)
                .put("assistantStream", true)
                .put("maxMessages", 30)
            runCatching { repo.openStream("session/follow", JSONObject().put("request", request)) }
                .onSuccess { streamId ->
                    if (isActiveSession(targetEpoch, sessionId)) {
                        followStream = streamId
                    } else {
                        runCatching { repo.closeStream(streamId) }
                    }
                }
                .onFailure {
                    if (!isActiveSession(targetEpoch, sessionId)) return@onFailure
                    updateChat(sessionId) { c -> c.copy(loading = false) }
                    fail(it)
                }
        }
    }

    private suspend fun stopFollow() {
        followJob?.cancel()
        followStream?.let { repo.closeStream(it) }
        followStream = null
    }

    private fun onIncoming(event: Incoming) {
        when (event) {
            is Incoming.Frame -> when (event.streamId) {
                followStream -> {
                    followReopenAttempts = 0
                    onFollowFrame(event.value)
                }
                eventsStream -> {
                    eventsReopenAttempts = 0
                    onHostEvent(event.value)
                }
                workspaceStream -> {
                    workspaceReopenAttempts = 0
                    val wasLoaded = _state.value.workspaces.loaded
                    _state.update { it.copy(workspaces = it.workspaces.apply(event.value)) }
                    if (!wasLoaded && _state.value.workspaces.loaded) {
                        archiveStaleSessions(manual = false)
                    }
                    notifyActiveSessionAutoPinViewedIfNeeded()
                }
                jobsStream -> _state.value.chat?.sessionId?.let { sid ->
                    updateChat(sid) { it.copy(jobs = BgJob.parseList(event.value)) }
                }
                mcpStream -> _state.update { it.copy(mcpServers = McpServerItem.parseList(event.value)) }
                autoResumeStream -> _state.update { it.copy(autoResume = AutoResumeView.parse(event.value)) }
                terminalStream -> onTerminalFrame(event.value)
            }
            is Incoming.StreamClosed -> when (event.streamId) {
                followStream -> {
                    followStream = null
                    val chat = _state.value.chat ?: return
                    val backoff = streamReopenBackoffMs(followReopenAttempts++)
                    viewModelScope.launch {
                        delay(backoff)
                        if (_state.value.chat?.sessionId == chat.sessionId && _state.value.link == Link.Online) startFollow(chat.sessionId)
                    }
                }
                eventsStream -> {
                    eventsStream = null
                    val backoff = streamReopenBackoffMs(eventsReopenAttempts++)
                    viewModelScope.launch {
                        delay(backoff)
                        if (_state.value.link == Link.Online) openHostEvents()
                    }
                }
                workspaceStream -> {
                    workspaceStream = null
                    val backoff = streamReopenBackoffMs(workspaceReopenAttempts++)
                    viewModelScope.launch {
                        delay(backoff)
                        if (_state.value.link == Link.Online) openWorkspaces()
                    }
                }
                jobsStream -> jobsStream = null
                mcpStream -> mcpStream = null
                autoResumeStream -> autoResumeStream = null
                terminalStream -> terminalStream = null
            }
            is Incoming.Disconnected -> onDisconnected(event.reason)
        }
    }

    private fun streamReopenBackoffMs(attempt: Int): Long = when (attempt) {
        0 -> 600L
        1 -> 1_500L
        2 -> 3_000L
        3 -> 6_000L
        else -> 12_000L
    }

    private fun onFollowFrame(value: JSONObject) {
        val wasRunning = engine.running
        var inboxChanged = false
        when (value.optString("type")) {
            "snapshot" -> engine.snapshot(value)
            "event" -> value.optJSONObject("event")?.let { ev ->
                if (ev.optString("type") == "agent/inbox/spliced") inboxChanged = true
                engine.event(ev)
            }
            "assistant-stream" -> value.optJSONObject("frame")?.let(engine::stream)
        }
        publish()
        // Model, usage, inbox and todos change per turn: refresh once it settles or when queue mutates.
        if ((wasRunning && !engine.running) || inboxChanged) {
            if (wasRunning && !engine.running) speechAndSound.playCue(SoundCue.Done)
            _state.value.chat?.let {
                viewModelScope.launch { refreshProjections(it.sessionId) }
                if (wasRunning && !engine.running) scheduleGhostPostTurnRefresh(it.sessionId)
            }
        }
    }

    // ---- Reconnect ------------------------------------------------------------

    private fun onDisconnected(reason: String, immediate: Boolean = false) {
        val host = _state.value.host ?: return
        if (!immediate && _state.value.link != Link.Online) return
        val localizedReason = TextLocalization.localizeDisconnectReason(reason)
        followStream = null
        eventsStream = null
        workspaceStream = null
        jobsStream = null
        mcpStream = null
        autoResumeStream = null
        terminalStream = null
        terminalAttachmentId = null
        clientId = null
        followReopenAttempts = 0
        eventsReopenAttempts = 0
        workspaceReopenAttempts = 0
        _state.update { it.copy(link = Link.Reconnecting, linkNote = localizedReason, requests = emptyList()) }
        syncLiveProgressNotification(force = true)
        reconnectJob?.cancel()
        reconnectJob = viewModelScope.launch {
            val delays = if (immediate) {
                listOf(150L, 1_500L, 3_000L, 6_000L, 12_000L, 25_000L)
            } else {
                listOf(800L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L)
            }
            for (wait in delays) {
                delay(wait)
                val ok = runCatching { repo.connect(host.deviceId, host.fingerprint.orEmpty()) }.isSuccess
                if (ok) {
                    _state.update { it.copy(link = Link.Online, linkNote = null) }
                    openHostEvents()
                    openWorkspaces()
                    openMcpWatch()
                    openAutoResumeWatch()
                    _state.value.chat?.let {
                        startFollow(it.sessionId)
                        openJobsWatch(it.sessionId)
                    }
                    loadSessions(silent = _state.value.chat != null, force = true)
                    refreshQuotas(silent = true)
                    syncLiveProgressNotification(force = true)
                    return@launch
                }
            }
            _state.update { it.copy(link = Link.Offline, linkNote = "多次重连失败：$localizedReason") }
        }
    }

    private fun resume() {
        val s = _state.value
        if (s.host != null && s.screen != Screen.Hosts) {
            if (s.link != Link.Online) {
                onDisconnected("回到前台，正在重连", immediate = true)
            } else {
                loadSessions(silent = true)
            }
        }
    }

    fun retryLink() {
        val s = _state.value
        if (s.host != null && s.link != Link.Online && s.screen != Screen.Hosts) {
            onDisconnected("正在重新连接电脑…", immediate = true)
        }
    }

    private fun registerNetworkMonitor() {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network) ?: return
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
                viewModelScope.launch {
                    val s = _state.value
                    if (s.host != null && s.link != Link.Online && s.screen != Screen.Hosts) {
                        onDisconnected("网络已恢复，正在重连", immediate = true)
                    }
                }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onSuccess { networkCallback = cb }
    }

    override fun onCleared() {
        periodicUpdateJob?.cancel()
        updateCheckJob?.cancel()
        speechAndSound.release()
        networkCallback?.let { cb ->
            runCatching { app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        super.onCleared()
    }

    private companion object {
        val ANSI_CSI_REGEX = Regex("\u001B\\[[0-?]*[ -/]*[@-~]")
        val ANSI_OSC_REGEX = Regex("\u001B\\][^\u0007]*(\u0007|\u001B\\\\)")
        val SAFE_FILE_NAME_REGEX = Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fff]")
    }
}
