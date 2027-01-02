package com.bslab.dshmuscle

import android.Manifest
import android.app.Application
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.input.InputManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bslab.dshmuscle.data.AppReleaseInfo
import com.bslab.dshmuscle.data.AppUpdater
import com.bslab.dshmuscle.data.ApprovalCoordinator
import com.bslab.dshmuscle.data.ApprovalDecisionResult
import com.bslab.dshmuscle.data.ApprovalReceiptParser
import com.bslab.dshmuscle.data.ApprovalRpcOutcome
import com.bslab.dshmuscle.data.ApprovalSnapshot
import com.bslab.dshmuscle.data.ApprovalStreamRecovery
import com.bslab.dshmuscle.data.ApprovalCopy
import com.bslab.dshmuscle.data.ApprovalToken
import com.bslab.dshmuscle.data.AttachmentBitmap
import com.bslab.dshmuscle.data.AutoResumeView
import com.bslab.dshmuscle.data.DeliverableAnnotationModel
import com.bslab.dshmuscle.data.HostVideoCatalog
import com.bslab.dshmuscle.data.HostVideoItem
import com.bslab.dshmuscle.data.StylusEventHelper
import com.bslab.dshmuscle.data.StylusQuoteBasket
import com.bslab.dshmuscle.data.StylusQuoteItem
import com.bslab.dshmuscle.ui.DeliverableAnnotVoiceHandler
import com.bslab.dshmuscle.ui.TokenLedgerUiState
import com.bslab.dshmuscle.data.FinishApprovalResult
import com.bslab.dshmuscle.data.InFlightApproval
import com.bslab.dshmuscle.data.ModifyGuardResult
import com.bslab.dshmuscle.data.NotificationAction
import com.bslab.dshmuscle.data.NotificationAlertKind
import com.bslab.dshmuscle.data.QuickApprovalFeedState
import com.bslab.dshmuscle.data.QuickApprovalHandler
import com.bslab.dshmuscle.data.QuickApprovalItem
import com.bslab.dshmuscle.data.QuickApprovalPhase
import com.bslab.dshmuscle.data.QuickApprovalPolicy
import com.bslab.dshmuscle.data.RegisterRequestResult
import com.bslab.dshmuscle.data.StartApprovalResult
import com.bslab.dshmuscle.data.UpdateCheckResult
import com.bslab.dshmuscle.data.UpdatePrefs
import com.bslab.dshmuscle.data.BgJob
import com.bslab.dshmuscle.data.ChatEngine
import com.bslab.dshmuscle.data.CustomThemePack
import com.bslab.dshmuscle.data.DirEntry
import com.bslab.dshmuscle.data.DirLevel
import com.bslab.dshmuscle.data.WorkspacePathMatcher
import com.bslab.dshmuscle.data.WorkspacePinPlanner
import com.bslab.dshmuscle.data.strings
import com.bslab.dshmuscle.data.ChatItem
import com.bslab.dshmuscle.data.CrossHostAlertEvent
import com.bslab.dshmuscle.data.CrossHostAlertKind
import com.bslab.dshmuscle.data.FileRefCandidate
import com.bslab.dshmuscle.data.MultiHostAttentionMonitor
import com.bslab.dshmuscle.data.FreefallScreenClient
import com.bslab.dshmuscle.data.GhostSuggestionItem
import com.bslab.dshmuscle.data.GoalInfo
import com.bslab.dshmuscle.data.HostApi
import com.bslab.dshmuscle.data.HostOpsAutoResumeResult
import com.bslab.dshmuscle.data.HostOpsObservationGuard
import com.bslab.dshmuscle.data.HostOpsPluginAvailability
import com.bslab.dshmuscle.data.HostOpsPollConfig
import com.bslab.dshmuscle.data.HostOpsProbe
import com.bslab.dshmuscle.data.HostOpsProbeParseResult
import com.bslab.dshmuscle.data.HostOpsProtocol
import com.bslab.dshmuscle.data.HostOpsReloadResult
import com.bslab.dshmuscle.data.HostOpsReloadStatus
import com.bslab.dshmuscle.data.HostOpsRestartMode
import com.bslab.dshmuscle.data.HostOpsRestartPhase
import com.bslab.dshmuscle.data.HostOpsRestartState
import com.bslab.dshmuscle.data.LinkLivenessCoordinator
import com.bslab.dshmuscle.data.LivenessFinishResult
import com.bslab.dshmuscle.data.LivenessProbeOutcome
import com.bslab.dshmuscle.data.LivenessTicket
import com.bslab.dshmuscle.data.LivenessTriggerDecision
import com.bslab.dshmuscle.data.NetworkTransportKind
import com.bslab.dshmuscle.data.ReconnectGuard
import com.bslab.dshmuscle.data.ReconnectPlan
import com.bslab.dshmuscle.data.evaluateAutoResumeResult
import com.bslab.dshmuscle.data.evaluateReloadResult
import com.bslab.dshmuscle.data.evaluateRestartObservation
import com.bslab.dshmuscle.data.isCancelConfirmedByReply
import com.bslab.dshmuscle.data.isImmediateRestartReply
import com.bslab.dshmuscle.data.isMissingHostOpsPluginMessage
import com.bslab.dshmuscle.data.isRestartAlreadyPendingFromReply
import com.bslab.dshmuscle.data.parseHostOpsProbe
import com.bslab.dshmuscle.data.restartPreflightError
import com.bslab.dshmuscle.data.shouldPollHostOpsNow
import com.bslab.dshmuscle.data.HOST_OPS_UNVERIFIED_RECONNECT_LABEL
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
import com.bslab.dshmuscle.data.LanDirectCoordinator
import com.bslab.dshmuscle.data.LinkedDevice
import com.bslab.dshmuscle.data.SessionSettingsCoordinator
import com.bslab.dshmuscle.data.NativeBlobDownloadResult
import com.bslab.dshmuscle.data.WorkspaceDownloadCoordinator
import com.bslab.dshmuscle.data.LiveProgressRecord
import com.bslab.dshmuscle.data.LiveProgressSyncDecision
import com.bslab.dshmuscle.data.LiveTaskPolicy
import com.bslab.dshmuscle.data.LiveTaskRunKey
import com.bslab.dshmuscle.data.LiveTaskSnapshot
import com.bslab.dshmuscle.data.McpServerItem
import com.bslab.dshmuscle.data.ModelCatalog
import com.bslab.dshmuscle.data.ModelChoice
import com.bslab.dshmuscle.data.PairingPayload
import com.bslab.dshmuscle.data.FailedSendRecord
import com.bslab.dshmuscle.data.FailedSendRestore
import com.bslab.dshmuscle.data.FailedSendStore
import com.bslab.dshmuscle.data.GuardedLoad
import com.bslab.dshmuscle.data.HostTrustCheck
import com.bslab.dshmuscle.data.PairingExpectation
import com.bslab.dshmuscle.data.PairingImportResult
import com.bslab.dshmuscle.data.PairingTrustPolicy
import com.bslab.dshmuscle.data.PendingSharedText
import com.bslab.dshmuscle.data.RequestGate
import com.bslab.dshmuscle.data.SendFailureClassifier
import com.bslab.dshmuscle.data.OfflineOutboxFile
import com.bslab.dshmuscle.data.OfflineOutboxStore
import com.bslab.dshmuscle.data.OutboxEntry
import com.bslab.dshmuscle.data.OutboxReject
import com.bslab.dshmuscle.data.runGuarded
import com.bslab.dshmuscle.data.PermissionPreset
import com.bslab.dshmuscle.data.PluginQuotaReport
import com.bslab.dshmuscle.data.MISSING_RELAY_SERVER_MESSAGE
import com.bslab.dshmuscle.data.isMissingRelayServerPairing
import com.bslab.dshmuscle.data.parsePairingInput
import com.bslab.dshmuscle.data.parsePluginQuotas
import com.bslab.dshmuscle.data.resolveActiveQuotaRemainPercent
import com.bslab.dshmuscle.data.Preset
import com.bslab.dshmuscle.data.Projections
import com.bslab.dshmuscle.data.ScheduleItem
import com.bslab.dshmuscle.data.ScheduleRunRecord
import com.bslab.dshmuscle.data.SessionRow
import com.bslab.dshmuscle.data.Sessions
import com.bslab.dshmuscle.data.ShareCardExporter
import com.bslab.dshmuscle.data.SlashCommand
import com.bslab.dshmuscle.data.DrivingBriefEngine
import com.bslab.dshmuscle.data.DrivingVoiceIntent
import com.bslab.dshmuscle.data.ChoiceCardKey
import com.bslab.dshmuscle.data.NumberedChoiceDocument
import com.bslab.dshmuscle.data.NumberedChoicesParser
import com.bslab.dshmuscle.data.CommandCenterModel
import com.bslab.dshmuscle.data.RemoteAction
import com.bslab.dshmuscle.data.RemoteContext
import com.bslab.dshmuscle.data.RemoteControlEngine
import com.bslab.dshmuscle.data.SmartKeepAwakePolicy
import com.bslab.dshmuscle.data.SoundCue
import com.bslab.dshmuscle.data.SpeechAndSound
import com.bslab.dshmuscle.data.VoiceRecorder
import com.bslab.dshmuscle.ui.RemoteHudState
import com.bslab.dshmuscle.data.StagedFile
import com.bslab.dshmuscle.data.SubscriptionQuota
import com.bslab.dshmuscle.data.TextLocalization
import com.bslab.dshmuscle.data.TerminalSession
import com.bslab.dshmuscle.data.DownloadIntegrityException
import com.bslab.dshmuscle.data.DownloadRoute
import com.bslab.dshmuscle.data.DownloadRouteFormatter
import com.bslab.dshmuscle.data.LanDownloadValidator
import com.bslab.dshmuscle.data.LanTicket
import com.bslab.dshmuscle.data.LanTicketParseResult
import com.bslab.dshmuscle.data.ThemePackStore
import com.bslab.dshmuscle.data.WorkspaceDownloadEngine
import com.bslab.dshmuscle.data.WorkspaceDownloadPaths
import com.bslab.dshmuscle.data.WorkspaceBytesChunk
import com.bslab.dshmuscle.data.ChatImageErrorKind
import com.bslab.dshmuscle.data.ChatImageException
import com.bslab.dshmuscle.data.ChatImageFetcher
import com.bslab.dshmuscle.data.ChatImageKey
import com.bslab.dshmuscle.data.ChatImageRefs
import com.bslab.dshmuscle.data.NativeChatImageMeta
import com.bslab.dshmuscle.ui.ChatImageLoader
import com.bslab.dshmuscle.ui.ChatImageSource
import com.bslab.dshmuscle.data.WorkspaceFileText
import com.bslab.dshmuscle.data.WorkspaceListing
import com.bslab.dshmuscle.data.WorkspaceResumeKeyInput
import com.bslab.dshmuscle.data.WorkspaceResumeSession
import com.bslab.dshmuscle.data.WorkspaceResumeStore
import com.bslab.dshmuscle.data.WorkspaceState
import com.bslab.dshmuscle.data.guessMimeType
import com.bslab.dshmuscle.data.isImagePath
import com.bslab.dshmuscle.data.isSvgPath
import com.bslab.dshmuscle.data.isVideoPath
import com.bslab.dshmuscle.data.isAudioPath
import com.bslab.dshmuscle.data.isPdfPath
import com.bslab.dshmuscle.data.INLINE_TEXT_PAGE_LINES
import com.bslab.dshmuscle.data.localTextPage
import com.bslab.dshmuscle.data.opensInTextReader
import com.bslab.dshmuscle.ui.FontScale
import com.bslab.dshmuscle.ui.PickedImage
import com.bslab.dshmuscle.ui.ThemeMode
import com.bslab.dshmuscle.ui.ThemePreset
import com.bslab.dshmuscle.data.isOfficePath
import com.bslab.dshmuscle.data.isMarkdownPath
import com.bslab.dshmuscle.data.INLINE_TEXT_MAX_BYTES
import com.bslab.dshmuscle.data.FileKind
import com.bslab.dshmuscle.data.fileKindOf
import com.bslab.dshmuscle.widget.MuscleWidgetProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    val reusedBytes: Long = 0L,
    val route: DownloadRoute? = null,
    val fallbackReason: String? = null,
)
data class ImagePreview(val file: File, val name: String, val remotePath: String? = null)
data class VideoPreview(val file: File, val name: String, val remotePath: String? = null)
data class AudioPreview(val file: File, val name: String)
data class PdfPreview(val file: File, val name: String, val remotePath: String? = null)
data class FileActionPreview(val file: File, val name: String, val path: String)
data class TextPreview(val file: File, val fullText: String, val page: WorkspaceFileText)
enum class DownloadPostAction { Default, External, Share, WeChat, QQ }

data class ChatState(
    val sessionId: String,
    val title: String,
    val rows: List<ChatItem> = emptyList(),
    val running: Boolean = false,
    val loading: Boolean = true,
    val loadError: String? = null,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val projections: Projections = Projections(),
    val commands: List<SlashCommand> = emptyList(),
    val goal: GoalInfo? = null,
    val jobs: List<BgJob> = emptyList(),
    val fileRefs: List<FileRefCandidate> = emptyList(),
)

internal suspend fun clearAllPinnedSessions(
    initialPinned: List<String>,
    clearAutoPinHostState: suspend () -> Unit,
    unpinOne: suspend (String) -> List<String>,
): List<String> {
    clearAutoPinHostState()
    var latest = initialPinned.distinct()
    var syncedFromHost = false
    for (sid in initialPinned.distinct()) {
        if (syncedFromHost && sid !in latest) continue
        val next = runCatching { unpinOne(sid) }.getOrNull()
        if (next != null) {
            latest = next
            syncedFromHost = true
        }
    }
    return latest
}

internal object ChatLoadTimeoutPolicy {
    const val FOLLOW_SNAPSHOT_TIMEOUT_MS = 12_000L
    const val FOLLOW_LOAD_TIMEOUT_MESSAGE = "载入会话超时，电脑可能正忙或历史记录较大"

    fun onSnapshotTimeout(chat: ChatState): ChatState =
        if (chat.loading) {
            chat.copy(loading = false, loadError = FOLLOW_LOAD_TIMEOUT_MESSAGE)
        } else {
            chat
        }

    fun onRetry(chat: ChatState): ChatState =
        chat.copy(loading = true, loadError = null)
}

internal object ViewedPinPolicy {
    fun shouldAcknowledgeViewed(
        visible: Boolean,
        inWorkspace: Boolean,
        linkOnline: Boolean,
        chat: ChatState?,
        pinnedIds: Collection<String>,
        pendingRequestSessionIds: Set<String>,
        runningSessionIds: Set<String>,
    ): Boolean {
        if (!visible || !inWorkspace || !linkOnline) return false
        val c = chat ?: return false
        val sid = c.sessionId
        if (c.loading || c.running || !c.loadError.isNullOrBlank() || sid !in pinnedIds) return false
        if (sid in pendingRequestSessionIds || sid in runningSessionIds) return false
        return true
    }
}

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

sealed interface RemoteUiEvent {
    data class ScrollChat(val direction: Int) : RemoteUiEvent
    data class SelectChoiceOption(
        val cardKey: ChoiceCardKey,
        val groupId: String,
        val marker: String,
        val scrollToCard: Boolean,
    ) : RemoteUiEvent
    data class SubmitChoiceCard(
        val cardKey: ChoiceCardKey,
        val payloadText: String,
        val singleOptionSendText: String?,
    ) : RemoteUiEvent
    data class OpenSidebarDrawer(val sessionId: String?) : RemoteUiEvent
    data object CloseSidebarDrawer : RemoteUiEvent
    data class FocusSidebarRow(val sessionId: String) : RemoteUiEvent
    data object ExpandComposerForDraft : RemoteUiEvent
    data object SendStagedDraft : RemoteUiEvent
    data object ClearStagedDraft : RemoteUiEvent
    data class AppendAndSendDraft(val text: String) : RemoteUiEvent
}

data class CrossHostBannerState(
    val hostId: String,
    val hostName: String,
    val kind: CrossHostAlertKind,
    val title: String,
    val body: String,
    val attentionToken: String? = null,
    val revision: Long = 0L,
    val urgency: String = "normal",
)

data class UiState(
    val screen: Screen = Screen.Boot,
    val themeMode: ThemeMode = ThemeMode.System,
    val themePreset: ThemePreset = ThemePreset.Default,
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
    val drivingMode: Boolean = false,
    val autoVoiceBriefEnabled: Boolean = false,
    val lockScreenDirectWakeEnabled: Boolean = false,
    val crossHostAlertsEnabled: Boolean = true,
    val crossHostBanner: CrossHostBannerState? = null,
    val ttsSpeechRate: Float = SpeechAndSound.DEFAULT_SPEECH_RATE,
    val drivingBriefText: String = "",
    val drivingBriefLoading: Boolean = false,
    val drivingLastHeard: String = "",
    val drivingApproveCountdownSec: Int = 0,
    /** Driving mode stays silent until unmuted; replay and "read full text" still speak. */
    val drivingMuted: Boolean = false,
    val sessionViewMode: String = "workspace",
    val autoArchiveDays: Int = 0,
    val hapticsEnabled: Boolean = true,
    val defaultFullAccess: Boolean = false,
    val negotiatedTransport: String = "relay",
    val soundEffectsEnabled: Boolean = true,
    val speakingKey: String? = null,
    val showDiagnostics: Boolean = false,
    val seenSessionAt: Map<String, Long> = emptyMap(),
    val seenSeeded: Boolean = false,
    val showSettings: Boolean = false,
    val showLinkageHub: Boolean = false,
    val showQuotas: Boolean = false,
    val showRelay: Boolean = false,
    val relaySnapshot: com.bslab.dshmuscle.data.RelaySnapshot = com.bslab.dshmuscle.data.RelaySnapshot(),
    val relayBusy: Boolean = false,
    val relaySweep: com.bslab.dshmuscle.data.RelaySweepReport? = null,
    val relaySetup: com.bslab.dshmuscle.data.RelaySetupStatus? = null,
    val relayNotice: String? = null,
    val showTerminal: Boolean = false,
    val showRemoteScreen: Boolean = false,
    val showHostOps: Boolean = false,
    val hostOps: HostOpsSnapshot? = null,
    val hostOpsBusy: Boolean = false,
    val hostOpsError: String? = null,
    val hostOpsHostId: String? = null,
    val hostOpsPluginStatus: HostOpsPluginAvailability = HostOpsPluginAvailability.Unknown,
    val hostOpsStatusBusy: Boolean = false,
    val hostOpsActionBusy: Boolean = false,
    val hostOpsReloadResult: HostOpsReloadResult? = null,
    val hostOpsRestartState: HostOpsRestartState? = null,
    val hostOpsAutoResumeResult: HostOpsAutoResumeResult? = null,
    val hostOpsLastStatusAtMs: Long = 0L,
    val hostOpsLastProbeAtMs: Long = 0L,
    val hostOpsStatusLoaded: Boolean = false,
    val ghostAvailable: Boolean = false,
    val ghostRevision: Int? = null,
    val ghostSuggestion: GhostSuggestionItem? = null,
    val ghostRegenerating: Boolean = false,
    val ghostDismissedKeys: Set<String> = emptySet(),
    val pendingCapturedImage: ImageAttachment? = null,
    val pendingCapturedImages: List<ImageAttachment> = emptyList(),
    val server: String = "",
    val account: String? = null,
    val busy: Boolean = false,
    /** The home page is creating a conversation for the message that was just sent. */
    val startingConversation: Boolean = false,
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
    /** Workspace file browser & text viewer (active session or cross-workspace dashboard scope). */
    val filesScopeSessionId: String? = null,
    val filesWorkspaceTitle: String? = null,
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
    val reviewVideos: HostVideoCatalog = HostVideoCatalog(),
    val reviewVideosBusy: Boolean = false,
    val reviewVideosError: String? = null,
    /** Active binary download progress and full-screen image preview. */
    val download: FileDownload? = null,
    val imagePreview: ImagePreview? = null,
    val videoPreview: VideoPreview? = null,
    val audioPreview: AudioPreview? = null,
    val pdfPreview: PdfPreview? = null,
    val fileActionPreview: FileActionPreview? = null,
    val textPreview: TextPreview? = null,
    /** Model quotas (official subscriptions + omni/agy pool status) and Token Ledger. */
    val subscriptionQuotas: List<SubscriptionQuota> = emptyList(),
    val pluginQuotas: List<PluginQuotaReport> = emptyList(),
    val quotasBusy: Boolean = false,
    val tokenLedger: TokenLedgerUiState = TokenLedgerUiState(),
    /** Staged file attachments waiting to be sent with the next prompt. */
    val stagedFiles: List<StagedFile> = emptyList(),
    val uploadingFile: Boolean = false,
    /** Remote terminal state for the active session. */
    val terminals: List<TerminalSession> = emptyList(),
    val activeTerminalId: String? = null,
    val terminalOutput: String = "",
    val terminalBusy: Boolean = false,
    val isRescueTerminal: Boolean = false,
    val rescueTerminalSupported: Boolean = false,
    /** Sessions where the user enabled "always allow" for approvals. */
    val autoApproveSessions: Set<String> = emptySet(),
    /** Approval event IDs bound to their exact current token for UI click verification. */
    val approvalTokens: Map<String, ApprovalToken> = emptyMap(),
    /** Approval event IDs whose RPC response is currently in flight. */
    val inFlightApprovalIds: Set<String> = emptySet(),
    /** Host-wide restart auto-resume view (`sessionAutoResume/watch`). */
    val autoResume: AutoResumeView? = null,
    /** Whether a DSH native voice transcription is currently running. */
    val transcribingVoice: Boolean = false,
    /** Auto-probed plugin capabilities of the connected host. */
    val hostCapabilities: HostCapabilities = HostCapabilities(),
    /** Deep-link pairing payload waiting to populate LoginScreen. */
    val pendingPairing: PairingPayload? = null,
    /** Fingerprint from the person's explicit pairing import; gates the first trust of that server's computer. */
    val pairingExpectation: PairingExpectation? = null,
    /** Messages that failed to send, keyed per computer and session; the original text stays recoverable. */
    val failedSends: Map<String, FailedSendRecord> = emptyMap(),
    /** Messages held back while the link was down; sent in order once it is Online again. Never mixed with [failedSends]. */
    val outbox: List<OutboxEntry> = emptyList(),
    /** Latest finished assistant reply per session id, kept only while it is still the last word in that thread. */
    val latestReplies: Map<String, String> = emptyMap(),
    val showCommandCenter: Boolean = false,
    /** Active Office-to-PDF preview overlay (displayName, workspacePath). */
    val officePreview: Pair<String, String>? = null,
    /** Multi-segment snippets highlighted with stylus, auto-merged on next voice/text send. */
    val stylusQuotes: List<StylusQuoteItem> = emptyList(),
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
                val activeModel = chat?.projections?.nextModel
                resolveActiveQuotaRemainPercent(parsed, activeModel?.provider, activeModel?.model)?.let { return it }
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
    private val _state = MutableStateFlow(
        UiState(lockScreenDirectWakeEnabled = repo.lockScreenDirectWakeEnabled()),
    )
    val state: StateFlow<UiState> = _state

    private val engine = ChatEngine()
    private var followStream: String? = null
    private var ghostOpRev: Int = 0
    private var ghostLastPulledSessionId: String? = null
    private var ghostPollJob: Job? = null
    private var workspaceStream: String? = null
    private var wspinPluginSupported: Boolean? = null
    private var workspacePinsSyncedForLink: Boolean = false
    private var workspacePinsFullBaseline: Boolean = false
    private var workspacePinSyncInFlight: Boolean = false
    private var jobsStream: String? = null
    private var mcpStream: String? = null
    private var autoResumeStream: String? = null
    private var terminalStream: String? = null
    private var terminalAttachmentId: String? = null
    private var rescueTerminalId: String? = null
    private val terminalBuffer = StringBuilder()
    private val approvals = ApprovalCoordinator(initialGeneration = allocateInitialConnectionGen(app))
    private var approvalStreamSyncing: Boolean = false
    private val backgroundNotifiedApprovalKeys = LinkedHashSet<String>()
    private val approvalStreamRecovery = ApprovalStreamRecovery(
        scope = viewModelScope,
        isCurrent = ::isApprovalStreamCurrent,
        open = {
            val callerJob = currentCoroutineContext()[Job]
            val openEpoch = approvals.currentLinkEpoch()
            if (!isApprovalStreamCurrent(openEpoch) || callerJob?.isActive == false) {
                throw CancellationException("Stale \$events stream")
            }
            val pendingId = java.util.UUID.randomUUID().toString()
            withContext(NonCancellable) {
                val streamId = repo.openStream("\$events", JSONObject(), streamId = pendingId)
                if (streamId.isNotBlank() && (!isApprovalStreamCurrent(openEpoch) || callerJob?.isActive == false)) {
                    repo.closeStream(streamId)
                    throw CancellationException("Stale \$events stream")
                }
                streamId
            }
        },
        close = { streamId -> repo.closeStream(streamId) },
        deliver = { epoch, frame ->
            if (isApprovalStreamCurrent(epoch)) {
                onHostEvent(epoch, frame)
            }
        },
        invalidate = ::invalidateApprovalStream,
        onSyncing = ::onApprovalStreamSyncing,
    )
    private val quickApprovalRecords = LinkedHashMap<String, QuickApprovalItem>()
    private var quickRecordsGen: Long = 0L
    private var quickRecordsHostId: String? = null
    private var quickLastNotice: String? = null
    private var notificationConsumerId: Long = 0L
    private var followJob: Job? = null
    private var followTimeoutJob: Job? = null
    private var streamPublishJob: Job? = null
    private var lastStreamPublishAtMs: Long = 0L
    private data class ActiveWorkspaceDownloadKey(
        val path: String,
        val postAction: DownloadPostAction,
        val asTheme: Boolean,
        val external: Boolean,
    )
    private var downloadJob: Job? = null
    private val downloadEpochSeq = AtomicLong(0L)
    private val downloadCommitLock = Any()
    private val resumeStore by lazy { WorkspaceResumeStore(File(app.cacheDir, WorkspaceResumeStore.DIR_NAME)) }
    @Volatile private var activeDownloadIsWorkspace: Boolean = false
    private var activeWorkspaceDownloadKey: ActiveWorkspaceDownloadKey? = null
    private var pendingInstallApk: File? = null
    private val updatePrefs = UpdatePrefs(app)
    private var updateAutoPromptedVersion: String? = null
    private var updateCheckJob: Job? = null
    private var periodicUpdateJob: Job? = null
    private var fileRefJob: Job? = null
    private var dirSearchJob: Job? = null
    private var reconnectJob: Job? = null
    private val hostOpsGuard = HostOpsObservationGuard()
    private val hostOpsPollConfig = HostOpsPollConfig()
    private var hostOpsObserveJob: Job? = null
    private var hostOpsProbeJob: Job? = null
    private var hostOpsStatusJob: Job? = null
    private var hostOpsActionJob: Job? = null
    private val linkLiveness = LinkLivenessCoordinator()
    private val reconnectGuard = ReconnectGuard()
    private var livenessJob: Job? = null
    @Volatile private var activeSessionEpoch: Long = 0L
    private var activeUploadCount: Int = 0
    private val uploadJobs = LinkedHashSet<Job>()
    // Read and encode one attachment at a time, in selection order. Base64 and the
    // relay both need a copy; opening several large clips at once exhausts the heap.
    private val uploadSlot = Semaphore(1)
    private var voiceTranscribeJob: Job? = null
    private val remoteEngine = RemoteControlEngine()
    private val keepAwakePolicy = SmartKeepAwakePolicy()
    private var keepAwakeExpireJob: Job? = null
    private val _keepScreenOn = MutableStateFlow(false)
    val keepScreenOn: StateFlow<Boolean> = _keepScreenOn
    private val remoteRecorder = VoiceRecorder()
    private var remoteRecordTickJob: Job? = null
    private var remoteHintJob: Job? = null
    @Volatile private var composerInputFocused: Boolean = false
    @Volatile private var chatImeVisible: Boolean = false
    @Volatile private var chatOverlayOpen: Boolean = false
    @Volatile private var remoteChoiceCardKey: ChoiceCardKey? = null
    @Volatile private var remoteChoiceDoc: NumberedChoiceDocument? = null
    @Volatile private var remoteChoiceSelections: Map<String, List<String>> = emptyMap()
    @Volatile private var pendingRemoteRecordAfterPermission: Boolean = false
    @Volatile private var remoteStagedDraftPending: Boolean = false
    @Volatile private var remoteAppendToStagedDraft: Boolean = false
    @Volatile private var lastRemoteStageMs: Long = Long.MIN_VALUE
    @Volatile private var remoteStageModeActive: Boolean = false
    private val _remoteHud = MutableStateFlow(RemoteHudState())
    val remoteHud: StateFlow<RemoteHudState> = _remoteHud
    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshRemotePresence()
        override fun onInputDeviceRemoved(deviceId: Int) = refreshRemotePresence()
        override fun onInputDeviceChanged(deviceId: Int) = refreshRemotePresence()
    }
    private val _remoteUiEvents = MutableSharedFlow<RemoteUiEvent>(extraBufferCapacity = 32)
    val remoteUiEvents: SharedFlow<RemoteUiEvent> = _remoteUiEvents
    private val _remoteMicPermissionRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val remoteMicPermissionRequests: SharedFlow<Unit> = _remoteMicPermissionRequests
    private val _stylusDoubleTapEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val stylusDoubleTapEvents: SharedFlow<Unit> = _stylusDoubleTapEvents
    @Volatile private var activeDeliverableAnnotHandler: DeliverableAnnotVoiceHandler? = null
    private var stylusQuoteSeq: Long = 0L
    private var drivingBriefJob: Job? = null
    private var drivingApproveJob: Job? = null
    private var lastBriefedMessageKey: String? = null
    private var followReopenAttempts = 0
    private var workspaceReopenAttempts = 0
    private val foregroundState = MutableStateFlow(true)
    private val foreground get() = foregroundState.value
    private val lastReplyAlertBySession = mutableMapOf<String, Long>()
    private var pendingOpenSessionId: String? = null
    private var pendingOpenHostId: String? = null
    private var pendingAttentionToken: String? = null
    private var pendingAttentionFromCrossHost: Boolean = false
    private val multiHostMonitor = MultiHostAttentionMonitor()
    private var multiHostMonitorJob: Job? = null
    private var crossHostBannerDismissJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var liveProgressSessionId: String? = null
    private var liveProgressStartedAt: Long = 0L
    private var lastLiveProgressRecord: LiveProgressRecord? = null
    private var lastLiveProgressEndedStartedAt: Long = 0L
    private var liveProgressSyncJob: Job? = null
    private var lastSilentQuotaRefreshMs: Long = 0L
    private val autoArchivedAttempted = mutableSetOf<String>()
    private val loadEarlierGate = RequestGate()
    private var loadEarlierJob: Job? = null
    private val pendingShare = PendingSharedText()
    private var shareInFlight: String? = null
    private var failedSendSeq = 0L
    private val outboxFile by lazy { OfflineOutboxFile(File(app.filesDir, "offline_outbox.json")) }
    private val outboxPersistLock = Any()
    private var outboxFlushJob: Job? = null
    /** Bumped when the account is left, so a late send failure never lands in the next account's state. */
    private var accountEpoch = 0L
    private var bootPairing: PairingPayload? = null

    private val lanCoordinator = LanDirectCoordinator(
        scope = viewModelScope,
        lanDirect = repo.lanDirect,
        canUpgrade = {
            val s = _state.value
            s.link == Link.Online && s.host != null && !repo.supportsNativeBinaryTransfer()
        },
        resolveSessionId = { _state.value.chat?.sessionId ?: remoteScreenSessionId() },
        fetchTicketRaw = { sid -> api.execute(sid, "/lan-direct ticket") },
        onRouteChanged = { route ->
            _state.update { it.copy(negotiatedTransport = route) }
            if ((route == "lan" || route == "direct") && !workspacePinsFullBaseline) {
                syncWorkspacePinsFromHostIfPossible(forceUpgrade = true)
            }
        },
    )
    private val sessionSettings = SessionSettingsCoordinator(
        executeCommand = { sid, line -> api.execute(sid, line) },
        selectModelRpc = { sid, choice -> api.selectModel(sid, choice) },
        refreshProjections = { sid -> refreshProjections(sid) },
    )
    private val workspaceDownloader = WorkspaceDownloadCoordinator(
        resumeStore = resumeStore,
        transientErrorCodes = TRANSIENT_DOWNLOAD_ERROR_CODES,
        hasHostOps = { _state.value.hostCapabilities.hasHostOps },
        fetchCommands = { sid -> api.commands(sid) },
        onHostOpsDiscovered = { sid, refreshedCommands ->
            updateChat(sid) { it.copy(commands = refreshedCommands) }
            _state.update { s -> s.copy(hostCapabilities = s.hostCapabilities.copy(hasHostOps = true)) }
        },
        executeCommand = { sid, line -> api.execute(sid, line) },
        readWorkspaceBytes = { sid, path, offset, length ->
            api.readWorkspaceBytes(sid, path, offset, length, rootDir = workspaceRootForSession(sid))
        },
        findCoveringSession = ::findSessionCoveringPath,
        isLanRpcActive = { repo.lanDirect.isActive },
        commitAtomically = { tmpFile, destFile ->
            synchronized(downloadCommitLock) {
                if (!isDownloadCurrent(activeWorkspaceDownloadEpoch, activeWorkspaceDownloadHostId, activeWorkspaceDownloadLinkEpoch)) {
                    false
                } else {
                    WorkspaceDownloadEngine.commitTempFileAtomically(tmpFile, destFile)
                    true
                }
            }
        },
        isNativeDirectActive = {
            val route = repo.activeTransportRoute()
            route == "direct_lan" || route == "direct_ipv6" || route == "direct_quic_lan" || route == "direct_quic_ipv6"
        },
        nativeBinaryDownloader = { cleanPath, tmpFile, resumeOffset, onProgress ->
            if (!repo.supportsNativeBinaryTransfer()) {
                null
            } else {
                val summary = repo.downloadBlobToFile(cleanPath, tmpFile, resumeOffset, onProgress)
                NativeBlobDownloadResult(
                    totalBytes = summary.totalBytes.toLong(),
                    sha256 = summary.sha256,
                    route = summary.route,
                )
            }
        },
    )
    @Volatile private var activeWorkspaceDownloadEpoch: Long = 0L
    @Volatile private var activeWorkspaceDownloadHostId: String? = null
    @Volatile private var activeWorkspaceDownloadLinkEpoch: Long = 0L

    init {
        Notifier.setup(app)
        com.bslab.dshmuscle.phone.PhoneControlBridge.attach(
            app,
            session = { remoteScreenSessionId() },
            exec = { sid, line -> api.execute(sid, line) },
            transcribeAudio = { wav -> transcribeAudioBytes(wav) },
            bulkUpload = { sid, fileName, b64, bytes -> api.uploadPromptFile(sid, fileName, b64, bytes).receiptId },
            execAttachments = { sid, line, receipts -> api.execute(sid, line, receipts) },
            onResultSummary = { summary -> speakPhoneControlSummaryIfEnabled(summary) },
            onPollStalled = { repo.lanDirect.deactivate() },
        )
        UpdateScheduler.sync(app)
        runCatching {
            app.getSystemService(InputManager::class.java)
                .registerInputDeviceListener(inputDeviceListener, Handler(Looper.getMainLooper()))
        }
        refreshRemotePresence()
        registerNetworkMonitor()
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { outboxFile.load() }
            if (loaded.isNotEmpty()) _state.update { it.copy(outbox = loaded + it.outbox) }
            var wasOnline = false
            _state.collect { s ->
                val online = s.link == Link.Online && !s.host?.deviceId.isNullOrBlank()
                if (online && !wasOnline && s.outbox.isNotEmpty()) flushOutbox()
                wasOnline = online
                if (online) lanCoordinator.maybeUpgrade() else lanCoordinator.deactivate()
            }
        }
        // Pin, chat, session status and approval events arrive on independent streams.
        viewModelScope.launch {
            _state.combine(foregroundState, ::viewedPinTarget)
                .distinctUntilChanged()
                .collectLatest { target -> if (target != null) acknowledgeViewedPin(target) }
        }
        viewModelScope.launch { repo.controlIncoming.collect(::onIncoming) }
        viewModelScope.launch { repo.incoming.collect(::onIncoming) }
        viewModelScope.launch {
            repo.phonePushIncoming.collect { (pushId, cmd) ->
                viewModelScope.launch(Dispatchers.IO) {
                    val response = runCatching {
                        com.bslab.dshmuscle.phone.PhoneControlBridge.handlePushCommand(pushId, cmd)
                    }.getOrElse { err ->
                        JSONObject().put("ok", false).put("error", err.message ?: err.javaClass.simpleName)
                    }
                    runCatching { repo.replyPhonePush(pushId, response.toString()) }
                }
            }
        }
        notificationConsumerId = NotificationActionBus.register(::onNotificationAction, createQuickApprovalHandler())
        publishQuickApprovalState()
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
            val savedAutoVoiceBrief = repo.autoVoiceBriefEnabled()
            val savedLockScreenDirectWake = repo.lockScreenDirectWakeEnabled()
            val savedCrossHostAlerts = repo.crossHostAlertsEnabled()
            val savedTtsRate = repo.ttsSpeechRate()
            speechAndSound.speechRate = savedTtsRate
            val savedDefaultFullAccess = repo.defaultFullAccess()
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
                    autoVoiceBriefEnabled = savedAutoVoiceBrief,
                    lockScreenDirectWakeEnabled = savedLockScreenDirectWake,
                    crossHostAlertsEnabled = savedCrossHostAlerts,
                    ttsSpeechRate = savedTtsRate,
                    defaultFullAccess = savedDefaultFullAccess,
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
                bootPairing?.let { early ->
                    bootPairing = null
                    acceptDeepLinkPairing(early)
                }
            } else {
                if (bootPairing != null) {
                    bootPairing = null
                    toast("当前已登录，已忽略外部配对链接。如需导入，请先退出登录")
                }
                _state.update { it.copy(screen = Screen.Hosts) }
                val bootTargetHostId = pendingOpenHostId
                if (!bootTargetHostId.isNullOrBlank()) {
                    refreshHostsForPendingTarget(bootTargetHostId)
                } else {
                    refreshHosts(autoConnect = true)
                }
                ensureMultiHostMonitor()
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
        cancelPendingStreamingPublish()
        followTimeoutJob?.cancel()
        followTimeoutJob = null
        loadEarlierGate.invalidate()
        loadEarlierJob?.cancel()
        loadEarlierJob = null
        // Shared text that was handed to the composer but not yet inserted is not lost by a session switch.
        shareInFlight?.let { pendingShare.offer(it) }
        shareInFlight = null
        chatImageOpenJob?.cancel()
        chatImageOpenJob = null
        _state.update {
            it.copy(
                officePreview = null, imagePreview = null, videoPreview = null, audioPreview = null,
                pdfPreview = null, textPreview = null, fileActionPreview = null,
            )
        }
        uploadJobs.toList().forEach { it.cancel() }
        uploadJobs.clear()
        activeUploadCount = 0
        voiceTranscribeJob?.cancel()
        voiceTranscribeJob = null
        remoteStagedDraftPending = false
        remoteAppendToStagedDraft = false
        remoteStageModeActive = false
        activeDeliverableAnnotHandler = null
        remoteEngine.clearSidebarFocus()
        remoteEngine.clearStopArm()
        _remoteHud.update {
            it.copy(
                transcribing = false,
                transcribingStage = false,
                stopArmed = false,
                sidebarSessionId = null,
                sidebarSessionTitle = null,
                focus = it.focus.copy(
                    sidebarFocusActive = false,
                    stagedDraftActive = false,
                    stopArmActive = false,
                ),
            )
        }
        _state.update {
            it.copy(
                stagedFiles = emptyList(),
                uploadingFile = false,
                transcribingVoice = false,
                pendingInsert = null,
                pendingCapturedImage = null,
                pendingCapturedImages = emptyList(),
                stylusQuotes = emptyList(),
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
        val wasForeground = foreground
        foregroundState.value = value
        if (value) {
            resume()
            restartMultiHostMonitorLoop(immediate = true)
            if (updatePrefs.autoCheckEnabled) {
                checkForAppUpdate(manual = false)
            }
            val pendingApk = pendingInstallApk
            if (pendingApk != null && pendingApk.exists() &&
                (Build.VERSION.SDK_INT < 26 || app.packageManager.canRequestPackageInstalls())
            ) {
                pendingInstallApk = null
                installApkFile(pendingApk)
            } else {
                com.bslab.dshmuscle.phone.PhoneControlBridge.setOverlaySuppressedForInstaller(false)
            }
        } else if (wasForeground) {
            repostPendingApprovalNotificationsIfNeeded()
            syncLiveProgressNotification(force = true)
            restartMultiHostMonitorLoop(immediate = false)
        }
    }

    fun setCrossHostAlertsEnabled(enabled: Boolean) {
        repo.setCrossHostAlertsEnabled(enabled)
        _state.update {
            it.copy(
                crossHostAlertsEnabled = enabled,
                crossHostBanner = if (enabled) it.crossHostBanner else null,
            )
        }
        if (enabled) {
            ensureMultiHostMonitor()
        } else {
            stopMultiHostMonitor(resetBaseline = true)
        }
    }

    fun dismissCrossHostBanner() {
        crossHostBannerDismissJob?.cancel()
        crossHostBannerDismissJob = null
        _state.update { it.copy(crossHostBanner = null) }
    }

    fun openCrossHostBanner() {
        val banner = _state.value.crossHostBanner ?: return
        dismissCrossHostBanner()
        openHostFromNotification(
            hostId = banner.hostId,
            sessionId = null,
            attentionToken = banner.attentionToken,
        )
    }

    private fun stopMultiHostMonitor(resetBaseline: Boolean) {
        multiHostMonitorJob?.cancel()
        multiHostMonitorJob = null
        crossHostBannerDismissJob?.cancel()
        crossHostBannerDismissJob = null
        if (resetBaseline) {
            multiHostMonitor.reset()
        }
    }

    private fun restartMultiHostMonitorLoop(immediate: Boolean = true) {
        if (_state.value.account == null || !_state.value.crossHostAlertsEnabled) {
            multiHostMonitorJob?.cancel()
            multiHostMonitorJob = null
            return
        }
        multiHostMonitorJob?.cancel()
        multiHostMonitorJob = null
        ensureMultiHostMonitor(initialDelayMs = if (immediate) 0L else 5_000L)
    }

    private fun ensureMultiHostMonitor(initialDelayMs: Long = 0L) {
        if (multiHostMonitorJob?.isActive == true) return
        if (_state.value.account == null || !_state.value.crossHostAlertsEnabled) return
        val epoch = accountEpoch
        multiHostMonitorJob = viewModelScope.launch {
            if (initialDelayMs > 0L) delay(initialDelayMs)
            var errorBackoffMs = 15_000L
            while (epoch == accountEpoch && _state.value.account != null && _state.value.crossHostAlertsEnabled) {
                val hosts = runCatching { repo.listHosts() }.getOrNull()
                if (epoch != accountEpoch || _state.value.account == null || !_state.value.crossHostAlertsEnabled) {
                    break
                }
                if (hosts == null) {
                    delay(errorBackoffMs)
                    errorBackoffMs = (errorBackoffMs * 2).coerceAtMost(60_000L)
                    continue
                }
                errorBackoffMs = 15_000L
                val activeHostId = _state.value.host?.deviceId
                mergePolledHosts(hosts)
                val events = multiHostMonitor.onPollHosts(hosts, activeHostId = activeHostId)
                events.forEach(::dispatchCrossHostAlert)
                val nextDelay = MultiHostAttentionMonitor.recommendedPollIntervalMsForHosts(
                    hosts = hosts,
                    activeHostId = activeHostId,
                    foreground = foreground,
                )
                delay(nextDelay)
            }
        }
    }

    private fun mergePolledHosts(hosts: List<FfiHostSummary>) {
        _state.update { cur ->
            val updatedCurrentHost = cur.host?.let { active ->
                val matched = hosts.firstOrNull { it.deviceId == active.deviceId }
                if (matched != null) {
                    active.copy(
                        name = matched.name,
                        online = matched.online,
                        harnessVersion = matched.harnessVersion,
                        attentionDigest = matched.attentionDigest,
                    )
                } else {
                    active
                }
            }
            cur.copy(hosts = hosts, host = updatedCurrentHost)
        }
    }

    private fun dispatchCrossHostAlert(event: CrossHostAlertEvent) {
        if (!_state.value.crossHostAlertsEnabled) return
        if (!foreground) {
            Notifier.notifyCrossHostAlert(
                context = app,
                hostId = event.hostId,
                hostName = event.hostName,
                title = event.title,
                body = event.body,
                attentionToken = event.attentionToken,
                kind = event.kind,
                tagKey = event.tagKey,
            )
            return
        }
        val cue = when (event.kind) {
            CrossHostAlertKind.APPROVAL_NEEDED,
            CrossHostAlertKind.QUESTION_NEEDED,
            CrossHostAlertKind.TURN_FAILED,
            -> SoundCue.Approval
            CrossHostAlertKind.TURN_COMPLETED -> SoundCue.Done
        }
        speechAndSound.playCue(cue)
        crossHostBannerDismissJob?.cancel()
        _state.update {
            it.copy(
                crossHostBanner = CrossHostBannerState(
                    hostId = event.hostId,
                    hostName = event.hostName,
                    kind = event.kind,
                    title = event.title,
                    body = event.body,
                    attentionToken = event.attentionToken,
                    revision = event.revision,
                    urgency = event.urgency,
                ),
            )
        }
        crossHostBannerDismissJob = viewModelScope.launch {
            delay(10_000L)
            _state.update { cur ->
                val b = cur.crossHostBanner
                if (b != null &&
                    b.hostId == event.hostId &&
                    b.kind == event.kind &&
                    b.revision == event.revision &&
                    b.attentionToken == event.attentionToken
                ) {
                    cur.copy(crossHostBanner = null)
                } else {
                    cur
                }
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
        val myEpoch = synchronized(downloadCommitLock) {
            activeDownloadIsWorkspace = false
            activeWorkspaceDownloadKey = null
            downloadEpochSeq.incrementAndGet()
        }
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            _state.update { s ->
                if (downloadEpochSeq.get() == myEpoch) {
                    s.copy(
                        updateVerifying = false,
                        download = FileDownload(label, 0L, release.apkSizeBytes, 0L),
                    )
                } else {
                    s
                }
            }
            try {
                val apkFile = AppUpdater.downloadAndVerifyApk(
                    context = app,
                    release = release,
                    onProgress = { received, total, bps ->
                        _state.update { s ->
                            if (downloadEpochSeq.get() == myEpoch) {
                                s.copy(download = FileDownload(label, received, total, bps))
                            } else {
                                s
                            }
                        }
                    },
                    onVerifying = {
                        _state.update { s ->
                            if (downloadEpochSeq.get() == myEpoch) {
                                s.copy(
                                    updateVerifying = true,
                                    download = FileDownload(
                                        name = label,
                                        received = release.apkSizeBytes ?: 0L,
                                        total = release.apkSizeBytes,
                                        bytesPerSec = 0L,
                                        statusText = "正在校验 SHA-256 完整性…",
                                    ),
                                )
                            } else {
                                s
                            }
                        }
                    },
                )
                withContext(Dispatchers.IO) {
                    apkFile.parentFile?.let { dir -> WorkspaceDownloadCoordinator.pruneDownloadCache(dir, keep = apkFile) }
                }
                if (downloadEpochSeq.get() != myEpoch) return@launch
                _state.update { s ->
                    if (downloadEpochSeq.get() == myEpoch) {
                        s.copy(download = null, updateVerifying = false)
                    } else {
                        s
                    }
                }
                toast(if (release.sha256Url != null) "SHA-256 校验通过，正在启动安装器" else "下载完成，正在启动安装器")
                installApkFile(apkFile)
            } catch (_: CancellationException) {
                // User cancelled or superseded by another download.
            } catch (e: Throwable) {
                if (downloadEpochSeq.get() == myEpoch) {
                    _state.update { s ->
                        if (downloadEpochSeq.get() == myEpoch) s.copy(updateVerifying = false) else s
                    }
                    fail(e)
                }
            } finally {
                if (downloadEpochSeq.get() == myEpoch && downloadJob == coroutineContext[Job]) {
                    downloadJob = null
                    _state.update { s ->
                        if (downloadEpochSeq.get() == myEpoch) {
                            s.copy(download = null, updateVerifying = false)
                        } else {
                            s
                        }
                    }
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

    suspend fun probeTransportStats(): uniffi.dsh_ffi.TransportStats? = repo.probeTransportStats()

    /**
     * Lightweight read-only host RPC probe used by Diagnostics and liveness checks.
     * Prefers `commands/list` when a session id is available, otherwise `session/list`.
     */
    suspend fun probeHostRpcLatencyMs(timeoutMs: Long = 5_000L): Long {
        val s = _state.value
        if (s.host == null || s.link != Link.Online) {
            throw IllegalStateException("电脑端当前未在线")
        }
        val sid = remoteScreenSessionId()
        val t0 = System.currentTimeMillis()
        val res = withTimeoutOrNull(timeoutMs) {
            api.probeRelayLiveness(sid)
            true
        }
        if (res != true) {
            throw java.net.SocketTimeoutException("电脑端响应超时")
        }
        return (System.currentTimeMillis() - t0).coerceAtLeast(1L)
    }

    /**
     * Read-only check of `/dsh-host probe` availability for Diagnostics (Available / Missing / Unknown).
     * Never exposes tokens, credentials, or internal URLs.
     */
    suspend fun probeHostOpsPluginForDiagnostics(): Triple<HostOpsPluginAvailability, String, String?> {
        val s = _state.value
        if (s.host == null) {
            return Triple(HostOpsPluginAvailability.Unknown, "未选择电脑主机", null)
        }
        if (s.link != Link.Online) {
            return Triple(HostOpsPluginAvailability.Unknown, "电脑端未在线，暂无法检测插件", null)
        }
        val sid = remoteScreenSessionId()
            ?: return Triple(HostOpsPluginAvailability.Unknown, "缺少可用会话，打开任一会话后可检测", null)
        return try {
            val raw = executeHostOpsCommand(
                sid = sid,
                line = "/dsh-host probe --all-sessions",
                timeoutMs = hostOpsPollConfig.probeTimeoutMs,
                timeoutMessage = "维护插件响应超时",
            )
            when (val parsed = parseHostOpsProbe(raw)) {
                is HostOpsProbeParseResult.V1 -> {
                    val p = parsed.probe
                    val ver = p.currentVersion?.let { "v$it" } ?: "版本未知"
                    val win = p.connectedUiClients?.let { "在线窗口 $it 个" } ?: "窗口数未知"
                    Triple(HostOpsPluginAvailability.Available, "$ver · $win", "支持快速查询")
                }
                is HostOpsProbeParseResult.Legacy -> {
                    val snap = parsed.snapshot
                    val ver = snap.currentVersion?.let { "v$it" } ?: "版本未知"
                    Triple(HostOpsPluginAvailability.Available, "旧版 · $ver · 无法自动确认重启", "旧版兼容")
                }
                is HostOpsProbeParseResult.Invalid -> {
                    Triple(HostOpsPluginAvailability.Unknown, parsed.reason, null)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val code = (e as? PocketFailure)?.code
            if (isMissingHostOpsPluginMessage(code, e.message)) {
                Triple(HostOpsPluginAvailability.Missing, "未检测到 /dsh-host 维护插件", null)
            } else {
                Triple(
                    HostOpsPluginAvailability.Unknown,
                    TextLocalization.localizeThrowable(e, "检测失败"),
                    null,
                )
            }
        }
    }

    fun exportReplyCard(markdownBody: String, darkTheme: Boolean) = launchSafe {
        val title = _state.value.chat?.title ?: "DSH Muscle Go · BSLab"
        val file = withContext(Dispatchers.Default) {
            ShareCardExporter.renderReplyCardPng(app, title, markdownBody, darkTheme)
        }
        toast("已生成高清分享长图")
        shareLocalFile(file)
    }

    private val _conversationExportStatus = MutableStateFlow<String?>(null)
    val conversationExportStatus: StateFlow<String?> = _conversationExportStatus
    private var conversationExportJob: Job? = null

    fun prepareConversationMarkdownExport(): com.bslab.dshmuscle.data.ConversationExportSnapshot? {
        val s = _state.value
        val chat = s.chat ?: return null
        if (s.link != Link.Online) {
            showError("请先连接到电脑后再导出对话")
            return null
        }
        if (conversationExportJob?.isActive == true) {
            toast("正在导出对话，请稍候")
            return null
        }
        if (chat.loading) {
            toast("会话仍在加载中，请稍后再试")
            return null
        }
        val hostId = approvals.currentHostId()?.takeIf { it.isNotBlank() }
        if (hostId == null) {
            showError("当前未连接有效主机，无法导出对话")
            return null
        }
        val throughSeq = engine.lastSeq
        if (throughSeq < 0L) {
            showError("当前会话暂无已确认的对话内容可导出")
            return null
        }
        return com.bslab.dshmuscle.data.ConversationExportSnapshot(
            hostId = hostId,
            linkEpoch = approvals.currentLinkEpoch(),
            sessionEpoch = activeSessionEpoch,
            sessionId = chat.sessionId,
            sessionTitle = chat.title,
            throughSeq = throughSeq,
            suggestedFileName = com.bslab.dshmuscle.data.ConversationMarkdownExporter.sanitizeFileName(chat.title),
        )
    }

    fun onConversationExportCancelled() {
        toast("已取消导出")
    }

    fun cancelConversationExport() {
        val job = conversationExportJob ?: return
        conversationExportJob = null
        _conversationExportStatus.value = null
        job.cancel()
        toast("已取消导出")
    }

    private fun isConversationExportSnapshotCurrent(
        snapshot: com.bslab.dshmuscle.data.ConversationExportSnapshot,
    ): Boolean = _state.value.link == Link.Online &&
        approvals.currentHostId() == snapshot.hostId &&
        approvals.currentLinkEpoch() == snapshot.linkEpoch &&
        activeSessionEpoch == snapshot.sessionEpoch &&
        _state.value.chat?.sessionId == snapshot.sessionId

    fun exportConversationMarkdown(
        snapshot: com.bslab.dshmuscle.data.ConversationExportSnapshot,
        targetUri: Uri,
    ) {
        if (!isConversationExportSnapshotCurrent(snapshot)) {
            showError("主机或会话已切换，已取消导出，未写入数据")
            return
        }
        if (conversationExportJob?.isActive == true) {
            toast("正在导出对话，请稍候")
            return
        }
        _conversationExportStatus.value = "正在拉取完整对话历史…"
        val job = viewModelScope.launch {
            try {
                val exported = withContext(Dispatchers.IO) {
                    val result = com.bslab.dshmuscle.data.ConversationMarkdownExporter.export(
                        sessionId = snapshot.sessionId,
                        sessionTitle = snapshot.sessionTitle,
                        throughSeq = snapshot.throughSeq,
                        isStillValid = { isConversationExportSnapshotCurrent(snapshot) },
                        fetchPage = { throughSeq, beforeSeq, maxMessages ->
                            if (!isConversationExportSnapshotCurrent(snapshot)) {
                                throw CancellationException("主机或会话已切换，已取消导出")
                            }
                            try {
                                api.historyPage(
                                    sessionId = snapshot.sessionId,
                                    throughSeq = throughSeq,
                                    beforeSeq = beforeSeq,
                                    maxMessages = maxMessages,
                                )
                            } catch (pf: PocketFailure) {
                                throw com.bslab.dshmuscle.data.ConversationExportException(
                                    message = pf.message ?: pf.code,
                                    retryable = pf.code in TRANSIENT_DOWNLOAD_ERROR_CODES,
                                )
                            }
                        },
                        onProgress = { progress ->
                            if (isConversationExportSnapshotCurrent(snapshot)) {
                                _conversationExportStatus.value =
                                    "正在导出第 ${progress.pagesLoaded} 页（已拉取 ${progress.eventsLoaded} 条记录）…"
                            }
                        },
                    )
                    if (!isConversationExportSnapshotCurrent(snapshot)) {
                        throw CancellationException("主机或会话已切换，已取消导出")
                    }
                    _conversationExportStatus.value = "正在写入 Markdown 文件…"
                    val out = app.contentResolver.openOutputStream(targetUri, "wt")
                        ?: throw java.io.IOException("无法打开目标位置进行写入")
                    out.bufferedWriter(Charsets.UTF_8).use { writer ->
                        writer.write(result.markdown)
                        writer.flush()
                    }
                    result
                }
                toast("已导出 ${exported.messageCount} 条消息为 Markdown")
            } catch (_: CancellationException) {
                if (!isConversationExportSnapshotCurrent(snapshot)) {
                    showError("主机或会话已切换，已取消导出")
                }
            } catch (e: com.bslab.dshmuscle.data.ConversationExportException) {
                showError(e.message ?: "导出对话失败")
            } catch (e: Throwable) {
                showError(TextLocalization.localizeThrowable(e, "导出对话失败"))
            } finally {
                if (conversationExportJob === coroutineContext[Job]) {
                    conversationExportJob = null
                    _conversationExportStatus.value = null
                }
            }
        }
        conversationExportJob = job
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
            val rootDir = workspaceRootForSession(sid)
            for (dir in candidateDirs) {
                val listing = runCatching { api.listWorkspaceFiles(sid, dir, rootDir = rootDir) }.getOrNull() ?: continue
                val zips = listing.entries.filter { !it.isDir && it.name.lowercase().endsWith(".zip") }
                if (zips.isEmpty()) continue

                // Try optional themes-index.json for rich Chinese titles, kind, and updatedAt
                val indexMap = mutableMapOf<String, org.json.JSONObject>()
                if (listing.entries.any { !it.isDir && it.name == "themes-index.json" }) {
                    val idxText = runCatching {
                        api.readWorkspaceFile(sid, "$dir/themes-index.json", 1, 400, rootDir = rootDir).text
                    }.getOrNull()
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
                        val chunk = api.readWorkspaceBytes(
                            pack.sessionId,
                            pack.path,
                            offset,
                            chunkSize,
                            rootDir = workspaceRootForSession(pack.sessionId),
                        )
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

    fun setAutoVoiceBriefEnabled(enabled: Boolean) {
        repo.setAutoVoiceBriefEnabled(enabled)
        _state.update { it.copy(autoVoiceBriefEnabled = enabled) }
    }

    fun isLockScreenDirectWakeEnabledSync(): Boolean = repo.lockScreenDirectWakeEnabled()

    fun setLockScreenDirectWakeEnabled(enabled: Boolean) {
        repo.setLockScreenDirectWakeEnabled(enabled)
        _state.update { it.copy(lockScreenDirectWakeEnabled = enabled) }
    }

    fun setTtsSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(0.8f, 1.6f)
        repo.setTtsSpeechRate(clamped)
        speechAndSound.speechRate = clamped
        _state.update { it.copy(ttsSpeechRate = clamped) }
    }

    fun cycleTtsSpeechRate() {
        val rates = SpeechAndSound.SPEECH_RATE_OPTIONS
        val cur = _state.value.ttsSpeechRate
        val idx = rates.indexOfFirst { kotlin.math.abs(it - cur) < 0.08f }.let { if (it < 0) 0 else it }
        val next = rates[(idx + 1) % rates.size]
        setTtsSpeechRate(next)
        toast("播报语速已切至 ${next}x")
    }

    fun enterDrivingMode() {
        cancelDrivingApproveCountdown()
        _state.update { it.copy(drivingMode = true) }
        val s = _state.value
        val chat = s.chat ?: return
        val pendingApp = s.requests.firstOrNull { it is HostRequest.Approval && it.sessionId == chat.sessionId } as? HostRequest.Approval
            ?: s.requests.firstOrNull { it is HostRequest.Approval } as? HostRequest.Approval
        if (pendingApp != null) {
            val brief = DrivingBriefEngine.buildApprovalBrief(pendingApp.tool, pendingApp.reason)
            _state.update { it.copy(drivingBriefText = brief, drivingBriefLoading = false) }
            speakAuto("driving-approval-${pendingApp.eventId}", brief) { err -> toast(err) }
            return
        }
        val pendingQ = currentDrivingPendingQuestion()
        if (pendingQ != null) {
            val brief = DrivingBriefEngine.buildQuestionBrief(pendingQ)
            _state.update { it.copy(drivingBriefText = brief, drivingBriefLoading = false) }
            speakAuto("driving-question-${pendingQ.eventId}", brief) { err -> toast(err) }
            return
        }
        val latest = latestAssistantRow(chat)
        if (latest != null) {
            summarizeAndSpeakReply(chat.sessionId, latest.key, latest.text, forceSpeak = true)
        } else {
            val welcome = if (chat.running) "电脑正在处理中，完成后会自动把简报念给你听。" else "已进入开车模式，按住下半屏直接说话。"
            _state.update { it.copy(drivingBriefText = welcome, drivingBriefLoading = false) }
            speakAuto("driving-enter", welcome)
        }
    }

    fun exitDrivingMode() {
        cancelDrivingApproveCountdown()
        drivingBriefJob?.cancel()
        drivingBriefJob = null
        speechAndSound.stopSpeaking()
        _state.update { it.copy(drivingMode = false, drivingBriefLoading = false, drivingMuted = false) }
    }

    fun replayDrivingBrief() {
        val pendingApp = currentDrivingPendingApproval()
        if (pendingApp == null) {
            val pendingQ = currentDrivingPendingQuestion()
            if (pendingQ != null) {
                val brief = DrivingBriefEngine.buildQuestionBrief(pendingQ)
                _state.update { it.copy(drivingBriefText = brief, drivingBriefLoading = false) }
                speechAndSound.speakDirect("driving-replay-q-${System.currentTimeMillis()}", brief, sanitize = false) { err -> toast(err) }
                return
            }
        }
        val brief = _state.value.drivingBriefText.trim()
        if (brief.isNotBlank()) {
            speechAndSound.speakDirect("driving-replay-${System.currentTimeMillis()}", brief, sanitize = false) { err -> toast(err) }
            return
        }
        val chat = _state.value.chat ?: return
        val latest = latestAssistantRow(chat)
        if (latest != null) {
            summarizeAndSpeakReply(chat.sessionId, latest.key, latest.text, forceSpeak = true)
        } else {
            toast("当前还没有可播报的简报")
        }
    }

    fun readDrivingFullReply() {
        val chat = _state.value.chat ?: return
        val latest = latestAssistantRow(chat)
        if (latest == null) {
            toast("当前还没有可朗读的助手回复")
            return
        }
        val cleanFull = DrivingBriefEngine.stripVoiceBriefMarkup(latest.text)
        speechAndSound.speakDirect("driving-full-${latest.key}", cleanFull, sanitize = true) { err -> toast(err) }
    }

    fun cancelDrivingApproveCountdown() {
        drivingApproveJob?.cancel()
        drivingApproveJob = null
        if (_state.value.drivingApproveCountdownSec > 0) {
            _state.update { it.copy(drivingApproveCountdownSec = 0) }
        }
    }

    fun currentDrivingPendingApproval(): HostRequest.Approval? {
        val s = _state.value
        val sid = s.chat?.sessionId
        return s.requests.firstOrNull { it is HostRequest.Approval && it.sessionId == sid } as? HostRequest.Approval
            ?: s.requests.firstOrNull { it is HostRequest.Approval } as? HostRequest.Approval
    }

    fun currentDrivingPendingQuestion(): HostRequest.Ask? {
        val s = _state.value
        val sid = s.chat?.sessionId
        return s.requests.firstOrNull { it is HostRequest.Ask && it.sessionId == sid } as? HostRequest.Ask
            ?: s.requests.firstOrNull { it is HostRequest.Ask } as? HostRequest.Ask
    }

    fun approveDrivingApprovalNow() {
        cancelDrivingApproveCountdown()
        val req = currentDrivingPendingApproval() ?: return
        answerApproval(req, allow = true)
        speakAuto("driving-approved", "已批准执行")
    }

    fun denyDrivingApprovalNow() {
        cancelDrivingApproveCountdown()
        val req = currentDrivingPendingApproval() ?: return
        answerApproval(req, allow = false)
        speakAuto("driving-denied", "已拒绝本次操作")
    }

    fun answerDrivingQuestionNow(answers: List<Triple<String, List<String>, String?>>, echo: String) {
        cancelDrivingApproveCountdown()
        val req = currentDrivingPendingQuestion() ?: return
        answerQuestion(req, answers)
        _state.update { it.copy(drivingLastHeard = echo) }
        speakAuto("driving-q-answered-${System.currentTimeMillis()}", echo)
    }

    fun declineDrivingQuestionNow() {
        cancelDrivingApproveCountdown()
        val req = currentDrivingPendingQuestion() ?: return
        declineQuestion(req)
        _state.update { it.copy(drivingLastHeard = "已跳过提问") }
        speakAuto("driving-q-declined-${System.currentTimeMillis()}", "已跳过提问")
    }

    fun submitDrivingChoice(payloadText: String, echo: String) {
        cancelDrivingApproveCountdown()
        val sent = send(payloadText, emptyList())
        if (sent) {
            _state.update { it.copy(drivingLastHeard = echo) }
            speakAuto("driving-choice-${System.currentTimeMillis()}", echo)
        }
    }

    private fun startDrivingApproveCountdown(req: HostRequest.Approval) {
        cancelDrivingApproveCountdown()
        speechAndSound.playCue(SoundCue.Approval)
        speakAuto("driving-approve-cd", "收到同意，两秒后批准")
        drivingApproveJob = viewModelScope.launch {
            for (sec in 2 downTo 1) {
                _state.update { it.copy(drivingApproveCountdownSec = sec) }
                delay(1_000L)
            }
            _state.update { it.copy(drivingApproveCountdownSec = 0) }
            drivingApproveJob = null
            if (_state.value.requests.any { it.eventId == req.eventId }) {
                answerApproval(req, allow = true)
                speakAuto("driving-approved-auto", "已批准执行")
            }
        }
    }

    fun submitDrivingVoice(wavBytes: ByteArray) {
        val targetSid = _state.value.chat?.sessionId ?: return
        val targetEpoch = activeSessionEpoch
        cancelDrivingApproveCountdown()
        speechAndSound.stopSpeaking()
        voiceTranscribeJob?.cancel()
        val job = viewModelScope.launch {
            _state.update { it.copy(transcribingVoice = true) }
            try {
                val text = transcribeAudioBytes(wavBytes)
                if (!isActiveSession(targetEpoch, targetSid)) return@launch
                if (text.isBlank()) {
                    toast("未识别到清晰语音，请重试")
                    speakAuto("driving-empty", "没听清，请再说一遍")
                    return@launch
                }
                _state.update { it.copy(drivingLastHeard = text) }
                val pendingApp = currentDrivingPendingApproval()
                val pendingQ = if (pendingApp == null) currentDrivingPendingQuestion() else null
                val chat = _state.value.chat
                val latest = chat?.let(::latestAssistantRow)
                val choiceDoc = if (pendingApp == null && pendingQ == null && chat != null && !chat.running && latest != null) {
                    NumberedChoicesParser.parse(DrivingBriefEngine.stripVoiceBriefMarkup(latest.text)).takeIf { it.hasChoices }
                } else null

                when (val intent = DrivingBriefEngine.parseDrivingVoiceIntent(text, pendingApp != null, choiceDoc, pendingQ)) {
                    DrivingVoiceIntent.ReplayBrief -> replayDrivingBrief()
                    DrivingVoiceIntent.ReadFullText -> readDrivingFullReply()
                    DrivingVoiceIntent.StopSpeaking -> stopSpeaking()
                    DrivingVoiceIntent.ExitDrivingMode -> exitDrivingMode()
                    DrivingVoiceIntent.ApprovePending -> {
                        if (pendingApp != null) startDrivingApproveCountdown(pendingApp)
                    }
                    DrivingVoiceIntent.DenyPending -> {
                        if (pendingApp != null) {
                            answerApproval(pendingApp, allow = false)
                            speakAuto("driving-denied", "已拒绝本次操作")
                        }
                    }
                    is DrivingVoiceIntent.RejectAndModify -> {
                        if (pendingApp != null) {
                            answerApproval(pendingApp, allow = false)
                        }
                        val sent = send(intent.instruction, emptyList())
                        if (sent) {
                            speakAuto("driving-modify", "已拒绝原操作，按你的新要求继续处理")
                        }
                    }
                    is DrivingVoiceIntent.AnswerPendingQuestion -> {
                        if (pendingQ != null) {
                            answerDrivingQuestionNow(intent.answers, intent.spokenFeedback)
                        }
                    }
                    DrivingVoiceIntent.DeclinePendingQuestion -> {
                        if (pendingQ != null) {
                            declineDrivingQuestionNow()
                        }
                    }
                    is DrivingVoiceIntent.PickChoice -> {
                        submitDrivingChoice(intent.payloadText, intent.spokenFeedback)
                    }
                    DrivingVoiceIntent.NoRecommendation -> {
                        val hint = "有题目没有标推荐项，请直接说每题选第几项"
                        toast(hint)
                        speakAuto("driving-norec", hint)
                    }
                    is DrivingVoiceIntent.SendFollowUp -> {
                        val quickDisplay = if (_state.value.hostCapabilities.hasHostOps) matchVoiceDisplayCommand(intent.text) else null
                        if (quickDisplay != null) {
                            triggerHostDisplay(quickDisplay)
                            speakAuto("driving-host", "已执行${quickDisplay.label}")
                        } else {
                            val sent = send(intent.text, emptyList())
                            if (sent) {
                                speakAuto("driving-sent", "收到，正在处理")
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                return@launch
            } catch (e: Throwable) {
                if (isActiveSession(targetEpoch, targetSid)) fail(e)
            } finally {
                if (targetEpoch == activeSessionEpoch && voiceTranscribeJob == coroutineContext[Job]) {
                    voiceTranscribeJob = null
                    _state.update { it.copy(transcribingVoice = false) }
                }
            }
        }
        voiceTranscribeJob = job
    }

    // ---- Smart Keep-Awake Policy (45s grace window) ----

    fun onScreenOff() {
        keepAwakeExpireJob?.cancel()
        keepAwakeExpireJob = null
        keepAwakePolicy.onScreenOff()
        _keepScreenOn.value = false
    }

    fun onScreenOn(nowMs: Long = SystemClock.uptimeMillis()) {
        keepAwakePolicy.onScreenOn(nowMs)
        syncKeepAwake(nowMs)
    }

    fun syncKeepAwake(nowMs: Long = SystemClock.uptimeMillis()) {
        val isRecording = _remoteHud.value.recording
        val isTranscribing = _state.value.transcribingVoice || _remoteHud.value.transcribing
        val isChatRunning = _state.value.chat?.running == true
        keepAwakePolicy.onChatRunningChanged(isChatRunning, nowMs)
        val snap = keepAwakePolicy.evaluate(
            nowMs = nowMs,
            isRecording = isRecording,
            isTranscribing = isTranscribing,
            isChatRunning = isChatRunning,
        )
        _keepScreenOn.value = snap.keepScreenOn
        keepAwakeExpireJob?.cancel()
        keepAwakeExpireJob = null
        if (snap.keepScreenOn && !isRecording && !isTranscribing && !isChatRunning && snap.remainingMs > 0L) {
            keepAwakeExpireJob = viewModelScope.launch {
                delay(snap.remainingMs + 25L)
                syncKeepAwake()
            }
        }
    }

    // ---- Bluetooth HID Remote Control (Xiaomi rc003) ----

    fun setComposerInputFocused(focused: Boolean) {
        composerInputFocused = focused
    }

    fun clearRemoteStagedDraftPending() {
        remoteStagedDraftPending = false
        remoteAppendToStagedDraft = false
        refreshRemoteFocusState()
    }

    fun requestSendStagedDraft() {
        if (!remoteStagedDraftPending) return
        _remoteUiEvents.tryEmit(RemoteUiEvent.SendStagedDraft)
    }

    fun requestClearStagedDraft() {
        if (!remoteStagedDraftPending) return
        remoteStagedDraftPending = false
        remoteAppendToStagedDraft = false
        _remoteUiEvents.tryEmit(RemoteUiEvent.ClearStagedDraft)
        refreshRemoteFocusState(hintOverride = null)
        toast("已清空待发转写草稿")
        showRemoteHint("已清空待发转写草稿", 1_600L)
    }

    private fun orderedSidebarSessionsForRemote(): List<SessionRow> {
        val s = _state.value
        return CommandCenterModel.orderedSidebarSessions(
            sessions = s.sessions,
            workspaces = s.workspaces,
            sessionViewMode = s.sessionViewMode,
        )
    }

    fun jumpToNextActionableSession() {
        val s = _state.value
        val ordered = orderedSidebarSessionsForRemote()
        val currentSid = s.chat?.sessionId
        val target = CommandCenterModel.findNextActionableSession(
            sessions = ordered,
            archivedIds = s.workspaces.archived,
            requests = s.requests,
            latestReplies = s.latestReplies,
            currentSessionId = currentSid,
            seenSeeded = s.seenSeeded,
            seenSessionAt = s.seenSessionAt,
        )
        remoteEngine.clearSidebarFocus()
        _remoteUiEvents.tryEmit(RemoteUiEvent.CloseSidebarDrawer)
        if (target == null) {
            refreshRemoteFocusState(hintOverride = null)
            showRemoteHint("没有其他等你处理或有新回复的会话", 2_200L)
            return
        }
        val tag = when (target.reason) {
            CommandCenterModel.ActionableReason.PENDING_ACTION -> "等你处理"
            CommandCenterModel.ActionableReason.UNREAD_REPLY -> "新回复"
        }
        val msg = "已切到「${target.row.title}」（$tag）"
        openChat(target.row)
        speechAndSound.playCue(SoundCue.RemoteStop)
        toast(msg)
        showRemoteHint(msg, 2_400L)
    }

    fun updateRemoteChatContext(
        imeVisible: Boolean,
        overlayOpen: Boolean,
        choiceCardKey: ChoiceCardKey?,
        choiceDoc: NumberedChoiceDocument?,
        currentSelections: Map<String, List<String>>,
    ) {
        chatImeVisible = imeVisible
        chatOverlayOpen = overlayOpen
        remoteChoiceCardKey = choiceCardKey
        remoteChoiceDoc = choiceDoc
        remoteChoiceSelections = currentSelections
        refreshRemoteFocusState()
    }

    fun clearRemoteChatContext() {
        chatImeVisible = false
        chatOverlayOpen = false
        composerInputFocused = false
        remoteChoiceCardKey = null
        remoteChoiceDoc = null
        remoteChoiceSelections = emptyMap()
        remoteEngine.clearChoiceFocus()
        refreshRemoteFocusState()
    }

    fun clearRemoteChoiceFocus() {
        remoteEngine.clearChoiceFocus()
        refreshRemoteFocusState()
    }

    fun addStylusQuote(rawText: String, sourceLabel: String? = null) {
        val nextId = ++stylusQuoteSeq
        val current = _state.value.stylusQuotes
        val updated = StylusQuoteBasket.addQuote(current, rawText, sourceLabel, nextId = nextId)
        if (updated !== current) {
            _state.update { it.copy(stylusQuotes = updated) }
            toast("已划选重点（共 ${updated.size} 处）")
        }
    }

    fun undoStylusQuote(): Boolean {
        val current = _state.value.stylusQuotes
        if (current.isEmpty()) return false
        _state.update { it.copy(stylusQuotes = StylusQuoteBasket.undoLast(current)) }
        toast("已撤销上一处笔划引用")
        return true
    }

    fun removeStylusQuote(id: Long) {
        _state.update { it.copy(stylusQuotes = StylusQuoteBasket.removeById(it.stylusQuotes, id)) }
    }

    fun clearStylusQuotes() {
        if (_state.value.stylusQuotes.isNotEmpty()) {
            _state.update { it.copy(stylusQuotes = emptyList()) }
        }
    }

    fun stageStylusQuotesToComposer() {
        val quotes = _state.value.stylusQuotes
        if (quotes.isEmpty()) return
        val formatted = StylusQuoteBasket.formatWithInstruction(quotes, "")
        _state.update { it.copy(stylusQuotes = emptyList()) }
        insertIntoComposer("$formatted\n\n")
    }

    fun registerDeliverableAnnotHandler(handler: DeliverableAnnotVoiceHandler?) {
        activeDeliverableAnnotHandler = handler
        refreshRemoteFocusState()
    }

    fun onStylusDoubleTap(): Boolean {
        activeDeliverableAnnotHandler?.let { handler ->
            handler.onTogglePenEraser()
            return true
        }
        if (_state.value.showRemoteScreen) {
            _stylusDoubleTapEvents.tryEmit(Unit)
            return true
        }
        return undoStylusQuote()
    }

    fun sendDeliverableAnnotatedDirect(
        attachment: ImageAttachment,
        fullPrompt: String,
        closePreview: () -> Unit,
    ) {
        val sid = _state.value.chat?.sessionId ?: remoteScreenSessionId()
        if (sid == null) {
            _state.update { it.copy(pendingCapturedImage = attachment) }
            closePreview()
            toast("先打开一个会话，再发圈批的图")
            return
        }
        if (_state.value.chat?.sessionId == sid) {
            if (send(fullPrompt, listOf(attachment), steer = false, consumeStylusQuotes = false)) {
                closePreview()
                toast("圈批的图已发给 AI")
            } else {
                _state.update { it.copy(pendingCapturedImage = attachment) }
                insertIntoComposer(fullPrompt)
                closePreview()
            }
        } else {
            launchSafe {
                api.prompt(sid, fullPrompt, listOf(attachment), emptyList(), steer = false, requestId = java.util.UUID.randomUUID().toString())
                closePreview()
                toast("圈批的图已发给 AI")
            }
        }
    }

    fun stageDeliverableAnnotated(
        attachment: ImageAttachment,
        fullPrompt: String,
        closePreview: () -> Unit,
    ) {
        _state.update { it.copy(pendingCapturedImage = attachment) }
        insertIntoComposer(fullPrompt)
        closePreview()
        toast("圈批的图已放进输入框")
    }

    fun sendVideoReviewBatch(
        fullPrompt: String,
        frames: List<ImageAttachment>,
        onDone: () -> Unit,
    ) {
        val sid = _state.value.chat?.sessionId ?: remoteScreenSessionId()
        if (sid == null) {
            if (frames.isNotEmpty()) _state.update { it.copy(pendingCapturedImages = frames) }
            insertIntoComposer(fullPrompt)
            toast("先打开一个会话，再把审片意见发给 AI")
            return
        }
        if (_state.value.chat?.sessionId == sid) {
            if (send(fullPrompt, frames, steer = false, consumeStylusQuotes = false)) {
                onDone()
                toast(if (frames.isNotEmpty()) "审片意见与 ${frames.size} 张关键帧已发给 AI" else "审片意见已一口气发给 AI")
            } else {
                if (frames.isNotEmpty()) _state.update { it.copy(pendingCapturedImages = frames) }
                insertIntoComposer(fullPrompt)
                onDone()
            }
        } else {
            launchSafe {
                api.prompt(sid, fullPrompt, frames, emptyList(), steer = false, requestId = java.util.UUID.randomUUID().toString())
                onDone()
                toast(if (frames.isNotEmpty()) "审片意见与 ${frames.size} 张关键帧已发给 AI" else "审片意见已一口气发给 AI")
            }
        }
    }

    fun stageVideoReviewBatch(
        fullPrompt: String,
        frames: List<ImageAttachment>,
        onDone: () -> Unit,
    ) {
        if (frames.isNotEmpty()) {
            _state.update { it.copy(pendingCapturedImages = frames) }
        }
        insertIntoComposer(fullPrompt)
        onDone()
        toast(if (frames.isNotEmpty()) "审片意见与 ${frames.size} 张截图已放进输入框" else "审片意见已放进输入框")
    }

    /** Remote hints and focus rings are only shown while a Bluetooth remote is really connected. */
    private fun refreshRemotePresence() {
        val present = runCatching {
            val im = app.getSystemService(InputManager::class.java)
            im.inputDeviceIds.any { id ->
                val d = im.getInputDevice(id) ?: return@any false
                RemoteControlEngine.isConnectedRemote(
                    isVirtual = d.isVirtual,
                    isExternal = if (Build.VERSION.SDK_INT >= 29) d.isExternal else true,
                    keyboardType = d.keyboardType,
                    deviceName = d.name,
                    hasDpad = d.hasKeys(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN).all { it },
                )
            }
        }.getOrDefault(false)
        if (_remoteHud.value.connected != present) _remoteHud.update { it.copy(connected = present) }
    }

    private fun canRemoteControl(): Boolean {
        val s = _state.value
        if (s.drivingMode) return s.chat != null
        if (DeliverableAnnotationModel.canRouteRemoteVoiceToAnnotation(activeDeliverableAnnotHandler != null) && s.chat != null) {
            return true
        }
        if (s.screen != Screen.Workspace || s.chat == null) return false
        if (s.showSettings || s.showLinkageHub || s.showQuotas || s.showRelay || s.showTerminal ||
            s.showHostOps || s.showDiagnostics || s.showRemoteScreen ||
            s.showCommandCenter || s.showUpdateDialog || s.trust != null ||
            s.imagePreview != null || s.videoPreview != null || s.audioPreview != null ||
            s.pdfPreview != null || s.fileActionPreview != null || s.officePreview != null ||
            s.textPreview != null || s.filesListing != null || chatOverlayOpen
        ) return false
        return true
    }

    private fun currentRemotePendingApproval(): HostRequest.Approval? {
        val s = _state.value
        val sid = s.chat?.sessionId
        return if (s.drivingMode) {
            currentDrivingPendingApproval()
        } else {
            s.requests.firstOrNull { it is HostRequest.Approval && it.sessionId == sid } as? HostRequest.Approval
        }
    }

    private fun buildRemoteContext(): RemoteContext {
        val s = _state.value
        if (DeliverableAnnotationModel.canRouteRemoteVoiceToAnnotation(activeDeliverableAnnotHandler != null)) {
            return RemoteContext(
                canControl = s.chat != null,
                isTextInputEditing = false,
                hasPendingApproval = false,
                inDrivingMode = false,
                isChatRunning = s.chat?.running == true,
                hasStagedRemoteDraft = false,
                sidebarSessionCount = 0,
                sidebarCurrentSessionIndex = 0,
            )
        }
        val appReq = currentRemotePendingApproval()
        val ordered = orderedSidebarSessionsForRemote()
        val curSid = s.chat?.sessionId
        val curIdx = if (curSid != null) ordered.indexOfFirst { it.id == curSid }.coerceAtLeast(0) else 0
        return RemoteContext(
            canControl = canRemoteControl(),
            isTextInputEditing = composerInputFocused || chatImeVisible,
            hasPendingApproval = appReq != null,
            pendingApprovalId = appReq?.eventId,
            choiceCardKey = remoteChoiceCardKey,
            choiceDoc = remoteChoiceDoc,
            currentSelections = remoteChoiceSelections,
            inDrivingMode = s.drivingMode,
            isChatRunning = s.chat?.running == true,
            hasStagedRemoteDraft = remoteStagedDraftPending,
            sidebarSessionCount = ordered.size,
            sidebarCurrentSessionIndex = curIdx,
        )
    }

    private fun refreshRemoteFocusState(hintOverride: String? = _remoteHud.value.hint) {
        val ordered = orderedSidebarSessionsForRemote()
        val focus = remoteEngine.syncContext(buildRemoteContext())
        val sidebarRow = if (focus.sidebarFocusActive) ordered.getOrNull(focus.sidebarFocusIndex) else null
        _remoteHud.update {
            it.copy(
                focus = focus,
                sidebarSessionId = sidebarRow?.id,
                sidebarSessionTitle = sidebarRow?.title,
                hint = hintOverride,
            )
        }
    }

    private fun showRemoteHint(message: String, durationMs: Long = 2_600L, stopArmed: Boolean = false) {
        remoteHintJob?.cancel()
        _remoteHud.update { it.copy(hint = message, stopArmed = stopArmed) }
        remoteHintJob = viewModelScope.launch {
            delay(durationMs)
            _remoteHud.update { if (it.hint == message) it.copy(hint = null, stopArmed = false) else it }
        }
    }

    fun onRemoteKeyEvent(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        eventTimeMs: Long,
        isRemoteDevice: Boolean,
        justWokeFromSleep: Boolean = false,
    ): Boolean {
        val nowMs = if (eventTimeMs > 0L) eventTimeMs else SystemClock.uptimeMillis()
        val ctx = buildRemoteContext()
        val res = remoteEngine.handleKeyEvent(
            keyCode = keyCode,
            action = action,
            repeatCount = repeatCount,
            nowMs = nowMs,
            isRemoteDevice = isRemoteDevice,
            ctx = ctx,
            justWokeFromSleep = justWokeFromSleep,
        )
        if (!res.consumed) return false
        if (action == RemoteControlEngine.ACTION_DOWN) {
            keepAwakePolicy.onRemoteKey(nowMs)
            syncKeepAwake(nowMs)
        }
        val ordered = if (res.focusState.sidebarFocusActive) orderedSidebarSessionsForRemote() else emptyList()
        val sidebarRow = if (res.focusState.sidebarFocusActive) ordered.getOrNull(res.focusState.sidebarFocusIndex) else null
        _remoteHud.update {
            it.copy(
                focus = res.focusState,
                sidebarSessionId = sidebarRow?.id,
                sidebarSessionTitle = sidebarRow?.title,
            )
        }
        when (val a = res.action) {
            RemoteAction.None -> Unit
            RemoteAction.WakeOnlyHint -> showRemoteHint("已唤醒 DSH Go · 再按确定键开始口播", 2_000L)
            RemoteAction.StartRecording -> {
                remoteAppendToStagedDraft = ctx.hasStagedRemoteDraft
                startRemoteRecording(fromEngine = true)
            }
            RemoteAction.StopAndSendRecording -> stopRemoteRecordingAndSend(fromEngine = true)
            RemoteAction.StopAndStageRecording -> stopRemoteRecordingAndStage(fromEngine = true)
            RemoteAction.CancelRecording -> {
                remoteAppendToStagedDraft = false
                cancelRemoteRecording(fromEngine = true)
            }
            RemoteAction.SendStagedDraft -> {
                _remoteHud.update { it.copy(hint = null, stopArmed = false) }
                requestSendStagedDraft()
            }
            RemoteAction.ClearStagedDraft -> {
                _remoteHud.update { it.copy(hint = null, stopArmed = false) }
                requestClearStagedDraft()
            }
            RemoteAction.ArmStopRunning -> {
                showRemoteHint("再按一次返回键，停止这次回复", 2_000L, stopArmed = true)
            }
            RemoteAction.StopRunningTurn -> {
                remoteHintJob?.cancel()
                _remoteHud.update { it.copy(hint = null, stopArmed = false) }
                stop()
                if (_state.value.soundEffectsEnabled) {
                    speechAndSound.playCue(SoundCue.Error)
                }
                toast("已停止这次回复")
                showRemoteHint("已停止这次回复", 1_800L)
            }
            is RemoteAction.ScrollChat -> if (activeDeliverableAnnotHandler == null) {
                _remoteUiEvents.tryEmit(RemoteUiEvent.ScrollChat(a.direction))
            }
            is RemoteAction.UpdateApprovalFocus -> {
                val label = if (a.option == com.bslab.dshmuscle.data.ApprovalFocusOption.ALLOW) ApprovalCopy.ALLOW_ONCE else ApprovalCopy.DENY
                showRemoteHint("已切换：$label（按确定键提交）", 1_800L)
            }
            RemoteAction.DismissApprovalFocus -> showRemoteHint("已暂收审批聚焦，按确定键可口播", 2_000L)
            is RemoteAction.SubmitApproval -> {
                val req = currentRemotePendingApproval()
                if (req != null) {
                    val token = _state.value.approvalTokens[req.eventId]
                    answerApproval(req, allow = a.allow, alwaysForSession = false, expectedToken = token)
                    speechAndSound.playCue(if (a.allow) SoundCue.Done else SoundCue.Error)
                    toast(if (a.allow) "遥控审批：已允许一次" else "遥控审批：已拒绝")
                }
            }
            is RemoteAction.SelectChoiceOption -> {
                _remoteHud.update { it.copy(hint = null, stopArmed = false) }
                _remoteUiEvents.tryEmit(
                    RemoteUiEvent.SelectChoiceOption(
                        cardKey = a.cardKey,
                        groupId = a.groupId,
                        marker = a.marker,
                        scrollToCard = true,
                    ),
                )
            }
            is RemoteAction.JumpToUnselectedGroup -> {
                showRemoteHint(a.hint, 3_000L)
                _remoteUiEvents.tryEmit(
                    RemoteUiEvent.SelectChoiceOption(
                        cardKey = a.cardKey,
                        groupId = a.groupId,
                        marker = a.marker,
                        scrollToCard = true,
                    ),
                )
            }
            is RemoteAction.SubmitChoiceCard -> {
                _remoteHud.update { it.copy(hint = null, stopArmed = false) }
                speechAndSound.playCue(SoundCue.RemoteStop)
                _remoteUiEvents.tryEmit(
                    RemoteUiEvent.SubmitChoiceCard(
                        cardKey = a.cardKey,
                        payloadText = a.payloadText,
                        singleOptionSendText = a.singleOptionSendText,
                    ),
                )
            }
            RemoteAction.ExitChoiceFocus -> showRemoteHint("已退出遥控选卡", 1_600L)
            RemoteAction.EnterSidebarFocus -> if (activeDeliverableAnnotHandler == null) {
                _remoteHud.update { it.copy(hint = null, stopArmed = false) }
                _remoteUiEvents.tryEmit(RemoteUiEvent.OpenSidebarDrawer(sidebarRow?.id))
                sidebarRow?.let { _remoteUiEvents.tryEmit(RemoteUiEvent.FocusSidebarRow(it.id)) }
            }
            is RemoteAction.MoveSidebarCursor -> {
                sidebarRow?.let { _remoteUiEvents.tryEmit(RemoteUiEvent.FocusSidebarRow(it.id)) }
            }
            is RemoteAction.ConfirmSidebarSession -> {
                val targetList = orderedSidebarSessionsForRemote()
                val target = targetList.getOrNull(a.index)
                _remoteUiEvents.tryEmit(RemoteUiEvent.CloseSidebarDrawer)
                if (target != null) {
                    openChat(target)
                    showRemoteHint("已切换：${target.title}", 1_600L)
                }
            }
            RemoteAction.ExitSidebarFocus -> {
                _remoteUiEvents.tryEmit(RemoteUiEvent.CloseSidebarDrawer)
                showRemoteHint("已返回当前会话", 1_400L)
            }
            RemoteAction.JumpToNextActionableSession -> if (activeDeliverableAnnotHandler == null) {
                jumpToNextActionableSession()
            }
        }
        return true
    }

    fun onRemoteMicPermissionResult(granted: Boolean) {
        val shouldStart = pendingRemoteRecordAfterPermission
        pendingRemoteRecordAfterPermission = false
        if (granted && shouldStart) {
            startRemoteRecording(fromEngine = false)
        } else if (!granted) {
            remoteEngine.resetRecordingState()
            remoteAppendToStagedDraft = false
            showError("请授予麦克风权限才能使用遥控器口播")
        }
    }

    fun startRemoteRecording(fromEngine: Boolean = false) {
        if (remoteRecorder.isRecording) {
            if (!fromEngine) remoteEngine.markRecordingStarted(SystemClock.uptimeMillis())
            return
        }
        val hasMic = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            remoteEngine.resetRecordingState()
            pendingRemoteRecordAfterPermission = true
            _remoteMicPermissionRequests.tryEmit(Unit)
            return
        }
        if (_state.value.speakingKey != null) {
            speechAndSound.stopSpeaking()
        }
        cancelDrivingApproveCountdown()
        if (_state.value.soundEffectsEnabled) {
            speechAndSound.playCue(SoundCue.RemoteStart)
        }
        val started = runCatching {
            remoteRecorder.start { autoWav ->
                viewModelScope.launch {
                    remoteEngine.markRecordingStopped(SystemClock.uptimeMillis())
                    stopRemoteRecordTicker()
                    _remoteHud.update { it.copy(recording = false, recordSeconds = 0) }
                    syncKeepAwake()
                    if (remoteRecorder.lastRecordingWasAllZeroSilence) {
                        toast("未录到声音，请靠近点再试")
                        speechAndSound.playCue(SoundCue.Error)
                    } else {
                        submitRemoteVoice(autoWav)
                    }
                }
            }
        }
        if (started.isFailure) {
            remoteEngine.resetRecordingState()
            remoteAppendToStagedDraft = false
            stopRemoteRecordTicker()
            _remoteHud.update { it.copy(recording = false, recordSeconds = 0) }
            syncKeepAwake()
            showError(started.exceptionOrNull()?.message ?: "无法启动麦克风录音")
            return
        }
        if (!fromEngine) {
            remoteEngine.markRecordingStarted(SystemClock.uptimeMillis())
        }
        _remoteHud.update { it.copy(recording = true, recordSeconds = 0, hint = null, stopArmed = false) }
        syncKeepAwake()
        remoteRecordTickJob?.cancel()
        remoteRecordTickJob = viewModelScope.launch {
            while (remoteRecorder.isRecording) {
                delay(250L)
                _remoteHud.update { it.copy(recordSeconds = remoteRecorder.elapsedSeconds()) }
            }
        }
    }

    fun stopRemoteRecordingAndSend(fromEngine: Boolean = false) {
        if (!fromEngine) {
            remoteEngine.markRecordingStopped(SystemClock.uptimeMillis())
        }
        stopRemoteRecordTicker()
        _remoteHud.update { it.copy(recording = false, recordSeconds = 0) }
        syncKeepAwake()
        if (!remoteRecorder.isRecording) {
            refreshRemoteFocusState()
            return
        }
        if (_state.value.soundEffectsEnabled) {
            speechAndSound.playCue(SoundCue.RemoteStop)
        }
        viewModelScope.launch {
            val wav = withContext(Dispatchers.IO) { remoteRecorder.stopAndBuildWav() }
            if (remoteRecorder.didAutoStopDeliver()) return@launch
            if (wav == null) {
                remoteAppendToStagedDraft = false
                toast("说话时间太短，请再试一次")
                return@launch
            }
            if (remoteRecorder.lastRecordingWasAllZeroSilence) {
                remoteAppendToStagedDraft = false
                toast("未录到声音，请靠近点再试")
                speechAndSound.playCue(SoundCue.Error)
                return@launch
            }
            submitRemoteVoice(wav)
        }
    }

    fun stopRemoteRecordingAndStage(fromEngine: Boolean = false) {
        if (!fromEngine) {
            remoteEngine.markRecordingStopped(SystemClock.uptimeMillis())
        }
        stopRemoteRecordTicker()
        _remoteHud.update { it.copy(recording = false, recordSeconds = 0) }
        syncKeepAwake()
        if (!remoteRecorder.isRecording) {
            refreshRemoteFocusState()
            return
        }
        if (_state.value.soundEffectsEnabled) {
            speechAndSound.playCue(SoundCue.RemoteStop)
        }
        viewModelScope.launch {
            val wav = withContext(Dispatchers.IO) { remoteRecorder.stopAndBuildWav() }
            if (remoteRecorder.didAutoStopDeliver()) return@launch
            if (wav == null) {
                toast("说话时间太短，请再试一次")
                return@launch
            }
            if (remoteRecorder.lastRecordingWasAllZeroSilence) {
                toast("未录到声音，请靠近点再试")
                speechAndSound.playCue(SoundCue.Error)
                return@launch
            }
            stageRemoteVoiceToComposer(wav)
        }
    }

    fun cancelRemoteRecording(fromEngine: Boolean = false) {
        if (!fromEngine) {
            remoteEngine.markRecordingStopped(SystemClock.uptimeMillis())
        }
        remoteAppendToStagedDraft = false
        stopRemoteRecordTicker()
        _remoteHud.update { it.copy(recording = false, recordSeconds = 0) }
        syncKeepAwake()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { remoteRecorder.cancel() }
            toast("已取消遥控录音")
        }
    }

    private fun stopRemoteRecordTicker() {
        remoteRecordTickJob?.cancel()
        remoteRecordTickJob = null
    }

    fun stageRemoteVoiceToComposer(wavBytes: ByteArray) {
        val targetSid = _state.value.chat?.sessionId ?: return
        val targetEpoch = activeSessionEpoch
        cancelDrivingApproveCountdown()
        speechAndSound.stopSpeaking()
        voiceTranscribeJob?.cancel()
        remoteAppendToStagedDraft = false
        val job = viewModelScope.launch {
            remoteStageModeActive = true
            _state.update { it.copy(transcribingVoice = true) }
            _remoteHud.update { it.copy(transcribing = true, transcribingStage = true, hint = null, stopArmed = false) }
            syncKeepAwake()
            try {
                val text = transcribeAudioBytes(wavBytes)
                if (!isActiveSession(targetEpoch, targetSid)) return@launch
                if (text.isBlank()) {
                    toast("未识别到清晰语音，请重试")
                    return@launch
                }
                activeDeliverableAnnotHandler?.let { handler ->
                    handler.onVoiceStage(text)
                    return@launch
                }
                val quotes = _state.value.stylusQuotes
                val stagedText = if (quotes.isNotEmpty()) {
                    _state.update { it.copy(stylusQuotes = emptyList()) }
                    StylusQuoteBasket.formatWithInstruction(quotes, text)
                } else {
                    text
                }
                remoteStagedDraftPending = true
                lastRemoteStageMs = SystemClock.uptimeMillis()
                _remoteUiEvents.tryEmit(RemoteUiEvent.ExpandComposerForDraft)
                insertIntoComposer(stagedText)
                refreshRemoteFocusState(hintOverride = null)
            } catch (_: CancellationException) {
                return@launch
            } catch (e: Throwable) {
                if (isActiveSession(targetEpoch, targetSid)) fail(e)
            } finally {
                if (voiceTranscribeJob == null || voiceTranscribeJob == coroutineContext[Job]) {
                    voiceTranscribeJob = null
                    remoteStageModeActive = false
                    _state.update { it.copy(transcribingVoice = false) }
                    _remoteHud.update { it.copy(transcribing = false, transcribingStage = false) }
                    syncKeepAwake()
                }
            }
        }
        voiceTranscribeJob = job
    }

    fun submitRemoteVoice(wavBytes: ByteArray) {
        val targetSid = _state.value.chat?.sessionId ?: return
        val targetEpoch = activeSessionEpoch
        val appendToDraft = remoteAppendToStagedDraft && remoteStagedDraftPending
        remoteAppendToStagedDraft = false
        cancelDrivingApproveCountdown()
        speechAndSound.stopSpeaking()
        voiceTranscribeJob?.cancel()
        val job = viewModelScope.launch {
            remoteStageModeActive = false
            _state.update { it.copy(transcribingVoice = true) }
            _remoteHud.update { it.copy(transcribing = true, transcribingStage = false, hint = null, stopArmed = false) }
            syncKeepAwake()
            try {
                val text = transcribeAudioBytes(wavBytes)
                if (!isActiveSession(targetEpoch, targetSid)) return@launch
                if (text.isBlank()) {
                    toast("未识别到清晰语音，请重试")
                    if (shouldAutoVoiceBrief()) {
                        speechAndSound.speakDirect("remote-empty", "没听清，请再说一遍", sanitize = false) {}
                    }
                    return@launch
                }
                activeDeliverableAnnotHandler?.let { handler ->
                    handler.onVoiceDirectSend(text)
                    return@launch
                }
                if (appendToDraft) {
                    _remoteUiEvents.tryEmit(RemoteUiEvent.AppendAndSendDraft(text))
                    toast("已合并待发草稿并发送")
                    return@launch
                }
                if (_state.value.drivingMode) {
                    _state.update { it.copy(drivingLastHeard = text) }
                }
                val pendingApp = currentRemotePendingApproval()
                val pendingQ = if (pendingApp == null) currentDrivingPendingQuestion() else null
                val chat = _state.value.chat
                val latest = chat?.let(::latestAssistantRow)
                val choiceDoc = if (pendingApp == null && pendingQ == null && chat != null && !chat.running && latest != null) {
                    NumberedChoicesParser.parse(DrivingBriefEngine.stripVoiceBriefMarkup(latest.text)).takeIf { it.hasChoices }
                } else null

                val shouldSpeak = shouldAutoVoiceBrief()
                when (val intent = DrivingBriefEngine.parseDrivingVoiceIntent(text, pendingApp != null, choiceDoc, pendingQ)) {
                    DrivingVoiceIntent.ReplayBrief -> if (_state.value.drivingMode) {
                        replayDrivingBrief()
                    } else if (!send(text, emptyList())) {
                        insertIntoComposer(text)
                    }
                    DrivingVoiceIntent.ReadFullText -> if (_state.value.drivingMode) {
                        readDrivingFullReply()
                    } else if (!send(text, emptyList())) {
                        insertIntoComposer(text)
                    }
                    DrivingVoiceIntent.StopSpeaking -> stopSpeaking()
                    DrivingVoiceIntent.ExitDrivingMode -> if (_state.value.drivingMode) {
                        exitDrivingMode()
                    } else if (!send(text, emptyList())) {
                        insertIntoComposer(text)
                    }
                    DrivingVoiceIntent.ApprovePending -> {
                        if (pendingApp != null) {
                            if (_state.value.drivingMode) {
                                startDrivingApproveCountdown(pendingApp)
                            } else {
                                answerApproval(pendingApp, allow = true)
                                toast("遥控口播已批准执行")
                            }
                        }
                    }
                    DrivingVoiceIntent.DenyPending -> {
                        if (pendingApp != null) {
                            answerApproval(pendingApp, allow = false)
                            if (shouldSpeak) {
                                speechAndSound.speakDirect("remote-denied", "已拒绝本次操作", sanitize = false) {}
                            } else {
                                toast("遥控口播已拒绝本次操作")
                            }
                        }
                    }
                    is DrivingVoiceIntent.RejectAndModify -> {
                        if (pendingApp != null) {
                            answerApproval(pendingApp, allow = false)
                        }
                        val sent = send(intent.instruction, emptyList())
                        if (sent) {
                            if (shouldSpeak) {
                                speechAndSound.speakDirect("remote-modify", "已拒绝原操作，按你的新要求继续处理", sanitize = false) {}
                            } else {
                                toast("遥控口播已发送：${intent.instruction.take(24)}")
                            }
                        } else {
                            insertIntoComposer(intent.instruction)
                            toast("发送未完成，已填入输入框")
                        }
                    }
                    is DrivingVoiceIntent.AnswerPendingQuestion -> {
                        if (pendingQ != null) {
                            answerQuestion(pendingQ, intent.answers)
                            if (_state.value.drivingMode) {
                                _state.update { it.copy(drivingLastHeard = intent.spokenFeedback) }
                            }
                            if (shouldSpeak) {
                                speechAndSound.speakDirect("remote-q-${System.currentTimeMillis()}", intent.spokenFeedback, sanitize = false) {}
                            } else {
                                toast("遥控口播：${intent.spokenFeedback}")
                            }
                        }
                    }
                    DrivingVoiceIntent.DeclinePendingQuestion -> {
                        if (pendingQ != null) {
                            declineQuestion(pendingQ)
                            if (shouldSpeak) {
                                speechAndSound.speakDirect("remote-q-dec-${System.currentTimeMillis()}", "已跳过提问", sanitize = false) {}
                            } else {
                                toast("遥控口播已跳过提问")
                            }
                        }
                    }
                    is DrivingVoiceIntent.PickChoice -> {
                        val sent = send(intent.payloadText, emptyList())
                        if (sent) {
                            if (_state.value.drivingMode) {
                                _state.update { it.copy(drivingLastHeard = intent.spokenFeedback) }
                            }
                            if (shouldSpeak) {
                                speechAndSound.speakDirect("remote-choice-${System.currentTimeMillis()}", intent.spokenFeedback, sanitize = false) {}
                            } else {
                                toast("遥控口播：${intent.spokenFeedback}")
                            }
                        } else {
                            insertIntoComposer(intent.payloadText)
                            toast("发送未完成，已填入输入框")
                        }
                    }
                    DrivingVoiceIntent.NoRecommendation -> {
                        val hint = "有题目没有标推荐项，请直接说每题选第几项"
                        toast(hint)
                        if (shouldSpeak) speechAndSound.speakDirect("remote-norec", hint, sanitize = false) {}
                    }
                    is DrivingVoiceIntent.SendFollowUp -> {
                        val quickDisplay = if (_state.value.hostCapabilities.hasHostOps) matchVoiceDisplayCommand(intent.text) else null
                        if (quickDisplay != null) {
                            triggerHostDisplay(quickDisplay)
                            if (shouldSpeak) {
                                speechAndSound.speakDirect("remote-host", "已执行${quickDisplay.label}", sanitize = false) {}
                            } else {
                                toast("遥控口播已执行：${quickDisplay.label}")
                            }
                        } else {
                            val sent = send(intent.text, emptyList())
                            if (sent) {
                                if (shouldSpeak) {
                                    speechAndSound.speakDirect("remote-sent", "收到，正在处理", sanitize = false) {}
                                } else {
                                    toast("遥控口播已发送：${intent.text.take(24)}")
                                }
                            } else {
                                insertIntoComposer(intent.text)
                                toast("发送未完成，已填入输入框")
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                return@launch
            } catch (e: Throwable) {
                if (isActiveSession(targetEpoch, targetSid)) fail(e)
            } finally {
                if (voiceTranscribeJob == null || voiceTranscribeJob == coroutineContext[Job]) {
                    voiceTranscribeJob = null
                    _state.update { it.copy(transcribingVoice = false) }
                    _remoteHud.update { it.copy(transcribing = false, transcribingStage = false) }
                    syncKeepAwake()
                }
            }
        }
        voiceTranscribeJob = job
    }

    private fun latestAssistantRow(chat: ChatState): ChatItem.Assistant? =
        chat.rows.lastOrNull { it is ChatItem.Assistant && it.text.isNotBlank() } as? ChatItem.Assistant

    /** Speech the app starts on its own; stays quiet while driving mode is muted. */
    private fun speakAuto(key: String, text: String, onError: (String) -> Unit = {}) {
        val s = _state.value
        if (s.drivingMode && s.drivingMuted) return
        speechAndSound.speakDirect(key, text, sanitize = false, onError = onError)
    }

    fun toggleDrivingMute() {
        val muted = !_state.value.drivingMuted
        if (muted) speechAndSound.stopSpeaking()
        _state.update { it.copy(drivingMuted = muted) }
        toast(if (muted) "已静音，不再自动播报；仍可点「重播」听" else "已恢复自动播报")
    }

    private fun shouldAutoVoiceBrief(): Boolean {
        val s = _state.value
        return s.drivingMode || (s.conciseMode && s.autoVoiceBriefEnabled)
    }

    private fun speakPhoneControlSummaryIfEnabled(summary: String) {
        val s = _state.value
        if (!s.drivingMode && !s.autoVoiceBriefEnabled) return
        val clean = summary.trim()
        if (clean.isEmpty()) return
        speakAuto("phone-ctl-${System.currentTimeMillis()}", clean)
    }

    private fun maybeAutoSpeakLatestTurn(sessionId: String) {
        if (!shouldAutoVoiceBrief()) return
        val chat = _state.value.chat ?: return
        if (chat.sessionId != sessionId) return
        val latest = latestAssistantRow(chat) ?: return
        if (latest.key == lastBriefedMessageKey) return
        summarizeAndSpeakReply(sessionId, latest.key, latest.text, forceSpeak = false)
    }

    private fun maybeAutoSpeakIncomingRequest(req: HostRequest) {
        if (!shouldAutoVoiceBrief()) return
        val brief = when (req) {
            is HostRequest.Approval -> DrivingBriefEngine.buildApprovalBrief(req.tool, req.reason)
            is HostRequest.Ask -> DrivingBriefEngine.buildQuestionBrief(req)
        }
        _state.update { it.copy(drivingBriefText = brief, drivingBriefLoading = false) }
        speakAuto("driving-req-${req.eventId}", brief)
    }

    private fun summarizeAndSpeakReply(
        sessionId: String,
        messageKey: String,
        rawMarkdown: String,
        forceSpeak: Boolean,
    ) {
        if (!forceSpeak && messageKey == lastBriefedMessageKey) return
        lastBriefedMessageKey = messageKey
        drivingBriefJob?.cancel()
        // 优先取主模型同轮自带的隐藏口语简报（0 次额外 API 调用、0 分钱额外扣费），历史旧消息回退手机本地结构化提炼
        val finalBrief = DrivingBriefEngine.extractEmbeddedVoiceBrief(rawMarkdown)
            ?: DrivingBriefEngine.buildLocalBrief(rawMarkdown)
        if (finalBrief.isBlank()) return
        _state.update { it.copy(drivingBriefLoading = false, drivingBriefText = finalBrief) }
        if (shouldAutoVoiceBrief() || forceSpeak) {
            speakAuto("brief-$messageKey", finalBrief)
        }
    }

    fun setDefaultFullAccess(enabled: Boolean) {
        repo.setDefaultFullAccess(enabled)
        _state.update { it.copy(defaultFullAccess = enabled) }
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
    }

    private data class ViewedPin(val hostId: String, val linkEpoch: Long, val sessionId: String, val sessionEpoch: Long)

    private fun viewedPinTarget(s: UiState, visible: Boolean): ViewedPin? {
        val chat = s.chat ?: return null
        val sid = chat.sessionId
        val pendingIds = s.requests.mapTo(HashSet()) { it.sessionId }
        val runningIds = s.sessions.filter { it.running }.mapTo(HashSet()) { it.id }
        if (
            !ViewedPinPolicy.shouldAcknowledgeViewed(
                visible = visible,
                inWorkspace = s.screen == Screen.Workspace,
                linkOnline = s.link == Link.Online,
                chat = chat,
                pinnedIds = s.workspaces.pinned,
                pendingRequestSessionIds = pendingIds,
                runningSessionIds = runningIds,
            )
        ) {
            return null
        }
        return ViewedPin(s.host?.deviceId ?: return null, approvals.currentLinkEpoch(), sid, activeSessionEpoch)
    }

    private suspend fun acknowledgeViewedPin(target: ViewedPin) {
        val sid = target.sessionId
        // Allow a just-opened chat to settle and the host to finish recording the pin.
        for (waitMs in listOf(350L, 650L, 1_500L)) {
            delay(waitMs)
            if (viewedPinTarget(_state.value, foreground) != target) return
            val reply = try {
                api.execute(sid, "/autopin viewed $sid")?.let { JSONObject(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            currentCoroutineContext().ensureActive()
            if (reply == null) continue
            if (reply.optBoolean("ok")) {
                // Only the host knows whether this was a manual pin.
                if (reply.optBoolean("unpinned") && reply.optString("sessionId") == sid) {
                    _state.update { s ->
                        if (viewedPinTarget(s, foreground) != target) s
                        else s.copy(workspaces = s.workspaces.copy(pinned = s.workspaces.pinned - sid))
                    }
                }
                return
            }
            if (reply.optString("skipped") !in setOf("pending_calls", "not_tracked", "unpin_failed", "reason_mismatch")) return
        }
    }

    fun clearAutoPins() = launchSafe {
        val s = _state.value
        val pinnedBefore = s.workspaces.pinned.distinct()
        val targetId = s.chat?.sessionId ?: pinnedBefore.firstOrNull() ?: s.sessions.firstOrNull()?.id ?: return@launchSafe
        val remaining = clearAllPinnedSessions(
            initialPinned = pinnedBefore,
            clearAutoPinHostState = { runCatching { api.execute(targetId, "/autopin clear") } },
            unpinOne = { sid -> api.pinSession(sid, false) },
        )
        _state.update { it.copy(workspaces = it.workspaces.copy(pinned = remaining)) }
        toast(if (remaining.isEmpty()) "已清空全部置顶" else "已清空部分置顶，剩余 ${remaining.size} 条")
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

    // ---- Cross-Session Task Hub (dsh-relay) ---------------------------------

    private var lastSilentRelayRefreshMs: Long = 0L

    fun openRelay() {
        _state.update { it.copy(showRelay = true, relayNotice = null) }
        refreshRelay(silent = false)
    }

    fun closeRelay() = _state.update { it.copy(showRelay = false, relayNotice = null) }

    fun refreshRelay(silent: Boolean = false, includeDone: Boolean = false) = viewModelScope.launch {
        val now = System.currentTimeMillis()
        if (silent && now - lastSilentRelayRefreshMs < 60_000L && _state.value.relaySnapshot.installed) return@launch
        if (silent) lastSilentRelayRefreshMs = now
        if (!silent) _state.update { it.copy(relayBusy = true) }
        runCatching { api.relayTasks(includeDone = includeDone) }
            .onSuccess { snap ->
                _state.update { it.copy(relaySnapshot = snap, relayBusy = false) }
            }
            .onFailure {
                _state.update { it.copy(relayBusy = false) }
            }
    }

    fun addRelayTask(
        title: String,
        project: String = "其他项目",
        bucket: String = "⚡ 立刻可做",
        context: String = "💻 电脑前",
        dueDate: String = "",
        nextAction: String = "",
        anchorPath: String = "",
    ) = viewModelScope.launch {
        _state.update { it.copy(relayBusy = true, relayNotice = null) }
        runCatching { api.relayAddTask(title, project, bucket, context, dueDate, nextAction, anchorPath) }
            .onSuccess { res ->
                val ok = res?.optBoolean("ok", true) ?: false
                _state.update { it.copy(relayBusy = false, relayNotice = if (ok) "已记待办并自动同步" else (res?.optString("error") ?: "添加失败")) }
                refreshRelay(silent = false)
            }
            .onFailure { err ->
                _state.update { it.copy(relayBusy = false, relayNotice = "添加失败：${err.message}") }
            }
    }

    fun completeRelayTask(id: String) = viewModelScope.launch {
        _state.update { it.copy(relayBusy = true) }
        runCatching { api.relayDoneTask(id) }
            .onSuccess {
                _state.update { it.copy(relayBusy = false, relayNotice = "已销账完成") }
                refreshRelay(silent = false)
            }
            .onFailure { err ->
                _state.update { it.copy(relayBusy = false, relayNotice = "操作失败：${err.message}") }
            }
    }

    fun moveRelayTaskBucket(id: String, bucket: String) = viewModelScope.launch {
        _state.update { it.copy(relayBusy = true) }
        runCatching { api.relayUpdateTask(id, bucket) }
            .onSuccess {
                _state.update { it.copy(relayBusy = false, relayNotice = "已移至 $bucket") }
                refreshRelay(silent = false)
            }
            .onFailure { err ->
                _state.update { it.copy(relayBusy = false, relayNotice = "移动失败：${err.message}") }
            }
    }

    fun postponeRelayTask(id: String, days: Int = 2) = viewModelScope.launch {
        _state.update { it.copy(relayBusy = true) }
        runCatching { api.relayPostponeTask(id, days) }
            .onSuccess {
                _state.update { it.copy(relayBusy = false, relayNotice = "复查日已延后 $days 天") }
                refreshRelay(silent = false)
            }
            .onFailure { err ->
                _state.update { it.copy(relayBusy = false, relayNotice = "延后失败：${err.message}") }
            }
    }

    /** One-tap Resume-to-Chat: locates matching session/workspace and drops Resume Capsule straight into Composer! */
    fun resumeRelayTask(task: com.bslab.dshmuscle.data.RelayTask) = viewModelScope.launch {
        _state.update { it.copy(relayBusy = true) }
        val serverMd = runCatching { api.relayResume(task.id)?.optString("markdown", "") }.getOrNull()
        val prompt = com.bslab.dshmuscle.data.RelayModel.buildResumePrompt(task, serverMd)
        val s = _state.value
        _state.update { it.copy(showRelay = false, relayBusy = false, relayNotice = null) }

        val existingSession = task.sessionId.takeIf { it.isNotBlank() }?.let { sid ->
            s.sessions.firstOrNull { it.id == sid }
        }
        val matchedWs = com.bslab.dshmuscle.data.RelayModel.matchWorkspace(task, s.workspaces.items)

        when {
            existingSession != null -> {
                pendingShare.offer(prompt)
                openSessionById(existingSession.id, s.host?.deviceId)
                deliverPendingShare()
            }
            matchedWs != null -> {
                pendingShare.offer(prompt)
                newSession(matchedWs.id, null)
                toast("已在「${matchedWs.title}」新建会话并备好续接胶囊")
            }
            s.chat != null -> {
                insertIntoComposer(prompt)
                toast("已把续接胶囊放进当前对话框，确认后发送即可")
            }
            else -> {
                val fallbackWs = s.lastWorkspaceId?.let { id -> s.workspaces.items.firstOrNull { it.id == id } }
                    ?: s.workspaces.items.firstOrNull()
                if (fallbackWs != null) {
                    pendingShare.offer(prompt)
                    newSession(fallbackWs.id, null)
                    toast("已新建会话并备好续接胶囊")
                } else {
                    toast("请先选一个项目文件夹后再续做")
                }
            }
        }
    }

    fun runRelaySweep(days: Int = 10) = viewModelScope.launch {
        _state.update { it.copy(relayBusy = true) }
        runCatching { api.relaySweep(days) }
            .onSuccess { report -> _state.update { it.copy(relaySweep = report, relayBusy = false) } }
            .onFailure { err -> _state.update { it.copy(relayBusy = false, relayNotice = "防漏扫描失败：${err.message}") } }
    }

    fun refreshRelaySetup() = viewModelScope.launch {
        _state.update { it.copy(relayBusy = true) }
        runCatching { api.relaySetupStatus(probeCli = true) }
            .onSuccess { st -> _state.update { it.copy(relaySetup = st, relayBusy = false) } }
            .onFailure { err -> _state.update { it.copy(relayBusy = false, relayNotice = "读取配置失败：${err.message}") } }
    }

    fun saveRelaySetup(
        hostName: String? = null,
        workspaceRootsText: String? = null,
        kdocsFileId: String? = null,
        kdocsUrl: String? = null,
    ) = viewModelScope.launch {
        _state.update { it.copy(relayBusy = true) }
        runCatching { api.relaySaveConfig(hostName, workspaceRootsText, kdocsFileId, kdocsUrl) }
            .onSuccess {
                _state.update { it.copy(relayBusy = false, relayNotice = "配置已保存") }
                refreshRelaySetup()
                refreshRelay(silent = false)
            }
            .onFailure { err -> _state.update { it.copy(relayBusy = false, relayNotice = "保存失败：${err.message}") } }
    }

    fun syncRelayKdocs() = viewModelScope.launch {
        _state.update { it.copy(relayBusy = true, relayNotice = "正在与金山多维表格双向同步...") }
        runCatching { api.relaySyncKdocs("both") }
            .onSuccess { r ->
                val ok = r?.optBoolean("ok", false) == true
                val msg = if (ok) {
                    "多维表已同步：推新 +${r?.optInt("pushedCreated", 0) ?: 0} / 拉回 ${(r?.optInt("pulledNew", 0) ?: 0) + (r?.optInt("pulledUpdated", 0) ?: 0)}"
                } else {
                    r?.optString("reason").orEmpty().ifBlank { r?.optString("error") ?: "同步未完成" }
                }
                _state.update { it.copy(relayBusy = false, relayNotice = msg) }
                refreshRelay(silent = false)
            }
            .onFailure { err -> _state.update { it.copy(relayBusy = false, relayNotice = "同步失败：${err.message}") } }
    }

    fun initRelayKdocs() = viewModelScope.launch {
        _state.update { it.copy(relayBusy = true, relayNotice = "正在一键创建云端金山多维表...") }
        runCatching { api.relayInitKdocs() }
            .onSuccess { r ->
                val ok = r?.optBoolean("ok", false) == true
                _state.update { it.copy(relayBusy = false, relayNotice = if (ok) "云端三桶多维表已创建并绑定！" else (r?.optString("error") ?: "创建失败")) }
                refreshRelaySetup()
                refreshRelay(silent = false)
            }
            .onFailure { err -> _state.update { it.copy(relayBusy = false, relayNotice = "创建失败：${err.message}") } }
    }

    fun syncRelayHa() = viewModelScope.launch {
        _state.update { it.copy(relayBusy = true, relayNotice = "正在推送书房待办至 Home Assistant...") }
        runCatching { api.relaySyncHa() }
            .onSuccess { r ->
                val ok = r?.optBoolean("ok", false) == true
                val cnt = r?.optInt("synced", r.optInt("added", 0)) ?: 0
                _state.update { it.copy(relayBusy = false, relayNotice = if (ok) "已推送 $cnt 条书房待办至 Home Assistant" else (r?.optString("reason") ?: "推送失败")) }
            }
            .onFailure { err -> _state.update { it.copy(relayBusy = false, relayNotice = "HA 推送失败：${err.message}") } }
    }

    // ---- Remote Mac Screen (Freefall /freefall-screen) ----------------------

    fun remoteScreenSessionId(): String? =
        _state.value.chat?.sessionId ?: _state.value.sessions.firstOrNull { it.id !in _state.value.workspaces.archived }?.id

    fun hostOpsCallerBusy(sessionId: String?): Boolean {
        if (sessionId == null) return false
        val s = _state.value
        return s.chat?.let { it.sessionId == sessionId && it.running } == true ||
            s.sessions.any { it.id == sessionId && it.running } || s.requests.any { it.sessionId == sessionId }
    }

    fun openRemoteScreen() {
        if (remoteScreenSessionId() == null) {
            toast("请先打开或新建一个会话后再进入副屏")
            return
        }
        _state.update { it.copy(showRemoteScreen = true) }
    }

    fun closeRemoteScreen() = _state.update { it.copy(showRemoteScreen = false) }

    // ---- Host Display Control & Remote Maintenance (/dsh-host) -------------

    private fun resetHostOpsForHost(newHostId: String?) {
        hostOpsGuard.setHost(newHostId)
        hostOpsObserveJob?.cancel()
        hostOpsObserveJob = null
        hostOpsProbeJob?.cancel()
        hostOpsProbeJob = null
        hostOpsStatusJob?.cancel()
        hostOpsStatusJob = null
        hostOpsActionJob?.cancel()
        hostOpsActionJob = null
        _state.update {
            it.copy(
                hostOps = null,
                hostOpsBusy = false,
                hostOpsError = null,
                hostOpsHostId = newHostId,
                hostOpsPluginStatus = HostOpsPluginAvailability.Unknown,
                hostOpsStatusBusy = false,
                hostOpsActionBusy = false,
                hostOpsReloadResult = null,
                hostOpsRestartState = null,
                hostOpsAutoResumeResult = null,
                hostOpsLastStatusAtMs = 0L,
                hostOpsLastProbeAtMs = 0L,
                hostOpsStatusLoaded = false,
            )
        }
    }

    private fun syncHostOpsHostContext(): String? {
        val hostId = _state.value.host?.deviceId
        if (_state.value.hostOpsHostId != hostId) {
            resetHostOpsForHost(hostId)
        }
        return hostId
    }

    private fun hostOpsAnyBusy(
        statusBusy: Boolean = _state.value.hostOpsStatusBusy,
        actionBusy: Boolean = _state.value.hostOpsActionBusy,
    ): Boolean = statusBusy || actionBusy

    private fun isMissingPluginFailure(e: Throwable): Boolean {
        val code = (e as? PocketFailure)?.code
        return isMissingHostOpsPluginMessage(code, e.message)
    }

    private suspend fun executeHostOpsCommand(
        sid: String,
        line: String,
        timeoutMs: Long,
        timeoutMessage: String,
    ): String? {
        var completed = false
        var output: String? = null
        val finished = withTimeoutOrNull(timeoutMs) {
            output = api.execute(sid, line)
            completed = true
            true
        }
        if (finished != true || !completed) {
            throw java.net.SocketTimeoutException(timeoutMessage)
        }
        return output
    }

    private suspend fun executeHostOpsProbeRaw(
        sid: String,
        // Old plugins answer an unknown subcommand with a full status and an update check.
        timeoutMs: Long = if (_state.value.hostOps?.protocolMode == HostOpsProtocol.ProbeV1)
            hostOpsPollConfig.probeTimeoutMs else hostOpsPollConfig.statusTimeoutMs,
    ): Result<HostOpsProbeParseResult> {
        return try {
            val raw = executeHostOpsCommand(
                sid = sid,
                line = "/dsh-host probe --all-sessions",
                timeoutMs = timeoutMs,
                timeoutMessage = "电脑端维护状态查询超时",
            )
            Result.success(parseHostOpsProbe(raw))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    private fun applyHostOpsProbeResultToState(
        hostId: String,
        parsed: HostOpsProbeParseResult,
        nowMs: Long,
    ) {
        _state.update { cur ->
            if (cur.host?.deviceId != hostId) return@update cur
            when (parsed) {
                is HostOpsProbeParseResult.V1 -> {
                    val base = cur.hostOps ?: HostOpsSnapshot(hostName = cur.host.name)
                    cur.copy(
                        hostOps = base.mergeProbe(parsed.probe),
                        hostOpsHostId = hostId,
                        hostOpsPluginStatus = HostOpsPluginAvailability.Available,
                        hostOpsLastProbeAtMs = nowMs,
                    )
                }
                is HostOpsProbeParseResult.Legacy -> {
                    cur.copy(
                        hostOps = parsed.snapshot,
                        hostOpsHostId = hostId,
                        hostOpsPluginStatus = HostOpsPluginAvailability.Available,
                        hostOpsLastProbeAtMs = nowMs,
                        hostOpsLastStatusAtMs = nowMs,
                        hostOpsStatusLoaded = true,
                    )
                }
                is HostOpsProbeParseResult.Invalid -> {
                    cur.copy(
                        hostOpsHostId = hostId,
                        hostOpsLastProbeAtMs = nowMs,
                    )
                }
            }
        }
    }

    fun triggerHostDisplay(action: HostDisplayAction) {
        val s = _state.value
        if (s.host == null || s.link != Link.Online) {
            toast("请先连接电脑后再控制电脑屏幕")
            return
        }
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
        val hostId = syncHostOpsHostContext()
        _state.update { it.copy(showHostOps = true) }
        val s = _state.value
        if (hostId == null || s.link != Link.Online) return
        if (remoteScreenSessionId() == null) return
        // Preserve existing same-host results on reopen! Only run a lightweight probe
        // when we have no snapshot yet or previous probe is stale, never auto-spamming full status.
        val now = System.currentTimeMillis()
        val activeObserver = hostOpsObserveJob?.isActive == true
        if (!activeObserver && (s.hostOps == null || now - s.hostOpsLastProbeAtMs > 10_000L)) {
            if (s.hostOps?.protocolMode == HostOpsProtocol.LegacyMarkdown && s.hostOpsLastStatusAtMs > 0L && now - s.hostOpsLastStatusAtMs < hostOpsPollConfig.legacyIntervalMs) {
                return
            }
            refreshHostOpsProbe(silent = s.hostOps != null)
        }
    }

    fun closeHostOps() {
        // Closing the sheet MUST preserve same-host results and keep active observation running.
        _state.update { it.copy(showHostOps = false) }
    }

    fun refreshHostOps() = refreshHostOpsStatus()

    fun refreshHostOpsProbe(silent: Boolean = false) {
        val hostId = syncHostOpsHostContext() ?: run {
            if (!silent) _state.update { it.copy(hostOpsError = "尚未选择电脑主机，请先在主机列表中连接") }
            return
        }
        if (_state.value.link != Link.Online) {
            if (!silent) _state.update { it.copy(hostOpsError = "电脑端当前未在线，请先等待重连") }
            return
        }
        val sid = remoteScreenSessionId() ?: run {
            if (!silent) _state.update { it.copy(hostOpsError = "缺少可用会话，请先打开或新建一个会话") }
            return
        }
        if (hostOpsProbeJob?.isActive == true) return
        hostOpsProbeJob = viewModelScope.launch {
            if (!silent) {
                _state.update { it.copy(hostOpsStatusBusy = true, hostOpsBusy = true, hostOpsError = null) }
            }
            val result = executeHostOpsProbeRaw(sid)
            if (_state.value.host?.deviceId != hostId) return@launch
            val now = System.currentTimeMillis()
            result.onSuccess { parsed ->
                applyHostOpsProbeResultToState(hostId, parsed, now)
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    val err = if (parsed is HostOpsProbeParseResult.Invalid && !silent) parsed.reason else null
                    val nextStatusBusy = if (!silent) false else cur.hostOpsStatusBusy
                    cur.copy(
                        hostOpsStatusBusy = nextStatusBusy,
                        hostOpsBusy = hostOpsAnyBusy(statusBusy = nextStatusBusy, actionBusy = cur.hostOpsActionBusy),
                        hostOpsError = if (!silent) err else cur.hostOpsError,
                    )
                }
            }.onFailure { e ->
                val missing = isMissingPluginFailure(e)
                val msg = if (missing) "电脑端未安装或未启用 /dsh-host 维护插件" else TextLocalization.localizeThrowable(e, "读取电脑探针失败")
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    val nextStatusBusy = if (!silent) false else cur.hostOpsStatusBusy
                    cur.copy(
                        hostOpsPluginStatus = if (missing) HostOpsPluginAvailability.Missing else cur.hostOpsPluginStatus,
                        hostOpsStatusBusy = nextStatusBusy,
                        hostOpsBusy = hostOpsAnyBusy(statusBusy = nextStatusBusy, actionBusy = cur.hostOpsActionBusy),
                        hostOpsError = if (!silent) msg else cur.hostOpsError,
                    )
                }
            }
        }
    }

    fun refreshHostOpsStatus() {
        val hostId = syncHostOpsHostContext() ?: run {
            _state.update { it.copy(hostOpsStatusBusy = false, hostOpsBusy = it.hostOpsActionBusy, hostOpsError = "尚未选择电脑主机，请先在主机列表中连接") }
            return
        }
        if (_state.value.link != Link.Online) {
            _state.update { it.copy(hostOpsStatusBusy = false, hostOpsBusy = it.hostOpsActionBusy, hostOpsError = "电脑端当前未在线，请先重连后再检查更新与状态") }
            return
        }
        val sid = remoteScreenSessionId() ?: run {
            _state.update { it.copy(hostOpsStatusBusy = false, hostOpsBusy = it.hostOpsActionBusy, hostOpsError = "缺少可用会话，请先打开或新建一个会话") }
            return
        }
        if (hostOpsStatusJob?.isActive == true) return
        hostOpsStatusJob = viewModelScope.launch {
            _state.update { it.copy(hostOpsStatusBusy = true, hostOpsBusy = true, hostOpsError = null) }
            try {
                val raw = executeHostOpsCommand(
                    sid = sid,
                    line = "/dsh-host status --all-sessions",
                    timeoutMs = hostOpsPollConfig.statusTimeoutMs,
                    timeoutMessage = "检查更新与状态超时",
                )
                if (_state.value.host?.deviceId != hostId) return@launch
                val trimmed = raw?.trim().orEmpty()
                if (trimmed.isEmpty()) {
                    _state.update { cur ->
                        if (cur.host?.deviceId != hostId) return@update cur
                        cur.copy(
                            hostOpsStatusBusy = false,
                            hostOpsBusy = hostOpsAnyBusy(statusBusy = false, actionBusy = cur.hostOpsActionBusy),
                            hostOpsError = "电脑端返回了空状态，未能核实版本与更新",
                        )
                    }
                    return@launch
                }
                if (parseHostOpsProbe(trimmed) !is HostOpsProbeParseResult.Legacy) {
                    throw IllegalStateException("没有收到有效的电脑状态，请检查维护插件")
                }
                val snap = parseHostOpsStatus(trimmed)
                val now = System.currentTimeMillis()
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    val prev = cur.hostOps
                    val merged = if (prev != null && prev.protocolMode == HostOpsProtocol.ProbeV1) {
                        snap.copy(
                            processBootId = prev.processBootId,
                            reloadSeq = prev.reloadSeq,
                            restarting = prev.restarting,
                            pendingRestartWaitedSec = snap.pendingRestartWaitedSec ?: prev.pendingRestartWaitedSec,
                            pendingRestartRemainingCount = snap.pendingRestartRemainingCount ?: prev.pendingRestartRemainingCount,
                            autoResumeEnabled = snap.autoResumeEnabled ?: prev.autoResumeEnabled,
                            protocolMode = HostOpsProtocol.ProbeV1,
                        )
                    } else {
                        snap
                    }
                    cur.copy(
                        hostOps = merged,
                        hostOpsHostId = hostId,
                        hostOpsPluginStatus = HostOpsPluginAvailability.Available,
                        hostOpsStatusBusy = false,
                        hostOpsBusy = hostOpsAnyBusy(statusBusy = false, actionBusy = cur.hostOpsActionBusy),
                        hostOpsError = null,
                        hostOpsLastStatusAtMs = now,
                        hostOpsStatusLoaded = true,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (_state.value.host?.deviceId != hostId) return@launch
                val missing = isMissingPluginFailure(e)
                val msg = if (missing) "电脑端未安装或未启用 /dsh-host 维护插件" else TextLocalization.localizeThrowable(e, "获取电脑状态失败")
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    cur.copy(
                        hostOpsPluginStatus = if (missing) HostOpsPluginAvailability.Missing else cur.hostOpsPluginStatus,
                        hostOpsStatusBusy = false,
                        hostOpsBusy = hostOpsAnyBusy(statusBusy = false, actionBusy = cur.hostOpsActionBusy),
                        hostOpsError = msg,
                    )
                }
            }
        }
    }

    fun reloadHostDesktopUi() {
        val hostId = syncHostOpsHostContext() ?: run {
            _state.update { it.copy(hostOpsError = "尚未选择电脑主机，无法刷新桌面界面") }
            return
        }
        if (_state.value.link != Link.Online) {
            _state.update { it.copy(hostOpsError = "电脑端当前未在线，无法刷新桌面界面") }
            return
        }
        val sid = remoteScreenSessionId() ?: run {
            _state.update { it.copy(hostOpsError = "缺少可用会话，请先打开或新建一个会话") }
            return
        }
        if (_state.value.hostOpsActionBusy || hostOpsActionJob?.isActive == true || hostOpsObserveJob?.isActive == true) return
        val ticket = hostOpsGuard.start(hostId)
        hostOpsActionJob = viewModelScope.launch {
            _state.update { it.copy(hostOpsActionBusy = true, hostOpsBusy = true, hostOpsError = null) }
            try {
                // 1. Lightweight baseline probe before sending reload (never replayed).
                val beforeRes = executeHostOpsProbeRaw(sid)
                if (!hostOpsGuard.isCurrent(ticket)) return@launch
                var beforeProbe: HostOpsProbe? = null
                var isLegacy = _state.value.hostOps?.protocolMode == HostOpsProtocol.LegacyMarkdown
                beforeRes.onSuccess { parsed ->
                    applyHostOpsProbeResultToState(hostId, parsed, System.currentTimeMillis())
                    when (parsed) {
                        is HostOpsProbeParseResult.V1 -> {
                            beforeProbe = parsed.probe
                            isLegacy = false
                        }
                        is HostOpsProbeParseResult.Legacy -> isLegacy = true
                        is HostOpsProbeParseResult.Invalid -> Unit
                    }
                }.onFailure { e ->
                    if (isMissingPluginFailure(e)) {
                        val result = evaluateReloadResult(hostId, null, null, null, "电脑端未安装或未启用 /dsh-host 维护插件", System.currentTimeMillis())
                        _state.update { cur ->
                            if (cur.host?.deviceId != hostId) return@update cur
                            cur.copy(
                                hostOpsPluginStatus = HostOpsPluginAvailability.Missing,
                                hostOpsReloadResult = result,
                                hostOpsActionBusy = false,
                                hostOpsBusy = hostOpsAnyBusy(cur.hostOpsStatusBusy, false),
                                hostOpsError = result.detail,
                            )
                        }
                        return@launch
                    }
                }

                // 2. Execute `/dsh-host reload` once.
                var rawReply: String? = null
                var errorMessage: String? = null
                try {
                    rawReply = executeHostOpsCommand(
                        sid = sid,
                        line = "/dsh-host reload",
                        timeoutMs = hostOpsPollConfig.statusTimeoutMs,
                        timeoutMessage = "刷新桌面界面超时，结果未确认",
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    if (isMissingPluginFailure(e)) {
                        _state.update { cur ->
                            if (cur.host?.deviceId == hostId) cur.copy(hostOpsPluginStatus = HostOpsPluginAvailability.Missing) else cur
                        }
                    }
                    errorMessage = TextLocalization.localizeThrowable(e, "刷新桌面界面失败")
                }
                if (!hostOpsGuard.isCurrent(ticket)) return@launch

                // 3. Lightweight follow-up probe only on v1 hosts (avoid spamming legacy update checks).
                var afterProbe: HostOpsProbe? = null
                if (errorMessage == null && !isLegacy) {
                    delay(350L)
                    if (!hostOpsGuard.isCurrent(ticket)) return@launch
                    executeHostOpsProbeRaw(sid).onSuccess { parsed ->
                        applyHostOpsProbeResultToState(hostId, parsed, System.currentTimeMillis())
                        if (parsed is HostOpsProbeParseResult.V1) afterProbe = parsed.probe
                    }
                }
                if (!hostOpsGuard.isCurrent(ticket)) return@launch

                val evaluated = evaluateReloadResult(
                    hostId = hostId,
                    beforeProbe = beforeProbe,
                    afterProbe = afterProbe,
                    rawReply = rawReply,
                    errorMessage = errorMessage,
                    nowMs = System.currentTimeMillis(),
                )
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    cur.copy(
                        hostOpsReloadResult = evaluated,
                        hostOpsActionBusy = false,
                        hostOpsBusy = hostOpsAnyBusy(cur.hostOpsStatusBusy, false),
                        hostOpsError = if (evaluated.status == HostOpsReloadStatus.Failed) evaluated.detail else null,
                    )
                }
                toast(evaluated.summary)
            } finally {
                if (hostOpsGuard.isSameHost(ticket)) {
                    _state.update { cur ->
                        if (cur.host?.deviceId == hostId && cur.hostOpsActionBusy && hostOpsGuard.isCurrent(ticket)) {
                            cur.copy(hostOpsActionBusy = false, hostOpsBusy = hostOpsAnyBusy(cur.hostOpsStatusBusy, false))
                        } else {
                            cur
                        }
                    }
                }
            }
        }
    }

    fun requestHostRestart(mode: HostOpsRestartMode) {
        val host = _state.value.host ?: run {
            _state.update { it.copy(hostOpsError = "尚未选择电脑主机，无法发起重启") }
            return
        }
        val hostId = syncHostOpsHostContext() ?: return
        if (_state.value.link != Link.Online) {
            _state.update { it.copy(hostOpsError = "电脑端当前未在线，无法发起重启") }
            return
        }
        val sid = remoteScreenSessionId() ?: run {
            _state.update { it.copy(hostOpsError = "缺少可用会话，请先打开或新建一个会话") }
            return
        }
        if (_state.value.hostOpsActionBusy || hostOpsActionJob?.isActive == true || hostOpsObserveJob?.isActive == true) return
        val activeRestart = _state.value.hostOpsRestartState
        if (activeRestart != null && activeRestart.phase == HostOpsRestartPhase.Queued && mode == HostOpsRestartMode.Wait) {
            toast("当前已在排队等待重启")
            return
        }

        hostOpsObserveJob?.cancel()
        hostOpsObserveJob = null
        val ticket = hostOpsGuard.start(hostId)
        val startedAt = System.currentTimeMillis()
        hostOpsActionJob = viewModelScope.launch {
            _state.update { cur ->
                cur.copy(
                    hostOpsActionBusy = true,
                    hostOpsBusy = true,
                    hostOpsError = null,
                    hostOpsRestartState = HostOpsRestartState(
                        hostId = hostId,
                        hostName = host.name,
                        mode = mode,
                        phase = HostOpsRestartPhase.Preparing,
                        message = "正在确认电脑端的当前状态…",
                        startedAtMs = startedAt,
                        updatedAtMs = startedAt,
                    ),
                )
            }

            var baseline = executeHostOpsProbeRaw(sid)
            if (!hostOpsGuard.isCurrent(ticket)) return@launch
            val firstMissing = baseline.exceptionOrNull()?.let { isMissingPluginFailure(it) } == true
            val firstParsed = baseline.getOrNull()
            // If lightweight probe timed out or returned an unrecognized payload, fall back once to `/dsh-host status`.
            if (!firstMissing && _state.value.link == Link.Online &&
                (baseline.isFailure || firstParsed is HostOpsProbeParseResult.Invalid)
            ) {
                val fallbackRaw = runCatching {
                    executeHostOpsCommand(
                        sid = sid,
                        line = "/dsh-host status",
                        timeoutMs = hostOpsPollConfig.statusTimeoutMs,
                        timeoutMessage = "电脑端状态查询超时",
                    )
                }
                if (!hostOpsGuard.isCurrent(ticket)) return@launch
                fallbackRaw.onSuccess { raw ->
                    val fallbackParsed = parseHostOpsProbe(raw)
                    if (fallbackParsed !is HostOpsProbeParseResult.Invalid) {
                        baseline = Result.success(fallbackParsed)
                    }
                }
            }
            val parsed = baseline.getOrNull()
            if (parsed != null) applyHostOpsProbeResultToState(hostId, parsed, System.currentTimeMillis())
            val missing = baseline.exceptionOrNull()?.let { isMissingPluginFailure(it) } == true
            val error = when {
                missing -> "电脑端未安装或未启用 /dsh-host 维护插件"
                _state.value.link != Link.Online -> "电脑已离线，未发送重启指令"
                else -> {
                    val baseErr = restartPreflightError(parsed, mode, hostOpsCallerBusy(sid))
                    if (baseErr == null) {
                        null
                    } else {
                        val causeDetail = baseline.exceptionOrNull()?.let {
                            TextLocalization.localizeThrowable(it, "").takeIf { m -> m.isNotBlank() }
                        } ?: (parsed as? HostOpsProbeParseResult.Invalid)?.let { inv ->
                            val sample = inv.rawText.replace('\n', ' ').trim().take(60)
                            if (sample.isNotEmpty()) "${inv.reason}：$sample" else inv.reason
                        }
                        if (causeDetail != null && baseErr.startsWith("无法确认电脑端状态")) {
                            "无法确认电脑端状态（$causeDetail），未发送重启指令"
                        } else {
                            baseErr
                        }
                    }
                }
            }
            if (error != null) {
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    cur.copy(
                        hostOpsPluginStatus = if (missing) HostOpsPluginAvailability.Missing else cur.hostOpsPluginStatus,
                        hostOpsActionBusy = false,
                        hostOpsBusy = cur.hostOpsStatusBusy,
                        hostOpsError = error,
                        hostOpsRestartState = cur.hostOpsRestartState?.copy(
                            phase = HostOpsRestartPhase.Failed,
                            message = error,
                            updatedAtMs = System.currentTimeMillis(),
                        ),
                    )
                }
                return@launch
            }
            val baselineBootId = (parsed as? HostOpsProbeParseResult.V1)?.probe?.processBootId
            val legacyMode = parsed is HostOpsProbeParseResult.Legacy

            // 2. Send restart command ONCE (never replayed during observation).
            _state.update { cur ->
                if (cur.host?.deviceId != hostId) return@update cur
                cur.copy(
                    hostOpsRestartState = cur.hostOpsRestartState?.copy(
                        phase = HostOpsRestartPhase.Sending,
                        message = "正在下发${mode.label}指令…",
                        baselineBootId = baselineBootId,
                        legacyMode = legacyMode,
                        updatedAtMs = System.currentTimeMillis(),
                    ),
                )
            }

            var rawReply: String? = null
            var sendFailedExplicitly = false
            var sendErrorText: String? = null
            try {
                rawReply = executeHostOpsCommand(
                    sid = sid,
                    line = "/dsh-host ${mode.subcommand} --all-sessions",
                    timeoutMs = hostOpsPollConfig.statusTimeoutMs,
                    timeoutMessage = "下发重启指令超时",
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                val missing = isMissingPluginFailure(e)
                val isHardReject = missing || e is IllegalStateException || (e is PocketFailure && e.code in setOf("INVALID_MESSAGE", "PERMISSION_DENIED", "AUTH_INVALID"))
                if (isHardReject) {
                    sendFailedExplicitly = true
                    sendErrorText = if (missing) "电脑端未安装或未启用 /dsh-host 维护插件" else TextLocalization.localizeThrowable(e, "下发重启指令失败")
                    if (missing) {
                        _state.update { cur ->
                            if (cur.host?.deviceId == hostId) cur.copy(hostOpsPluginStatus = HostOpsPluginAvailability.Missing) else cur
                        }
                    }
                } else {
                    // Network drop / EOF / timeout right after sending restart: DO NOT replay! Observe read-only.
                    rawReply = null
                }
            }
            if (!hostOpsGuard.isCurrent(ticket)) return@launch

            if (sendFailedExplicitly) {
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    cur.copy(
                        hostOpsActionBusy = false,
                        hostOpsBusy = hostOpsAnyBusy(cur.hostOpsStatusBusy, false),
                        hostOpsError = sendErrorText,
                        hostOpsRestartState = HostOpsRestartState(
                            hostId = hostId,
                            hostName = host.name,
                            mode = mode,
                            phase = HostOpsRestartPhase.Failed,
                            message = "下发重启指令失败",
                            detail = sendErrorText,
                            baselineBootId = baselineBootId,
                            legacyMode = legacyMode,
                            startedAtMs = startedAt,
                            updatedAtMs = System.currentTimeMillis(),
                        ),
                    )
                }
                return@launch
            }

            val cleanReply = rawReply?.trim()?.takeIf { it.isNotEmpty() }
            val likelyQueued = mode == HostOpsRestartMode.Wait && isRestartAlreadyPendingFromReply(cleanReply)
            val likelyImmediate = mode == HostOpsRestartMode.Force || isImmediateRestartReply(cleanReply)
            val initialPhase = when {
                likelyQueued -> HostOpsRestartPhase.Queued
                else -> HostOpsRestartPhase.Verifying
            }
            val initialMsg = when {
                likelyQueued -> cleanReply ?: "已加入排队等待空闲重启队列"
                likelyImmediate -> cleanReply ?: "已下发重启指令，正在等待并核实新进程…"
                else -> cleanReply ?: "已发送重启请求，正在核实电脑端状态…"
            }
            val observeStartState = HostOpsRestartState(
                hostId = hostId,
                hostName = host.name,
                mode = mode,
                phase = initialPhase,
                message = initialMsg,
                detail = if (baselineBootId.isNullOrBlank()) {
                    "旧版插件只能确认电脑恢复连接，无法确认重启结果。"
                } else {
                    "正在等待电脑恢复响应，期间不会重复发送重启指令。"
                },
                baselineBootId = baselineBootId,
                sawQueue = likelyQueued,
                legacyMode = legacyMode,
                startedAtMs = System.currentTimeMillis(),
                updatedAtMs = System.currentTimeMillis(),
            )
            _state.update { cur ->
                if (cur.host?.deviceId != hostId) return@update cur
                cur.copy(
                    hostOpsActionBusy = false,
                    hostOpsBusy = hostOpsAnyBusy(cur.hostOpsStatusBusy, false),
                    hostOpsRestartState = observeStartState,
                )
            }
            startHostOpsRestartObservation(ticket, observeStartState)
        }
    }

    fun resumeHostOpsVerification() {
        val hostId = syncHostOpsHostContext() ?: return
        val existing = _state.value.hostOpsRestartState ?: return
        if (existing.hostId != hostId || existing.phase.isActive || _state.value.hostOpsActionBusy) return
        val ticket = hostOpsGuard.start(hostId)
        val restarted = existing.copy(
            phase = if (_state.value.link == Link.Online) HostOpsRestartPhase.Verifying else HostOpsRestartPhase.WaitingReconnect,
            message = if (_state.value.link == Link.Online) "正在核实电脑端状态…" else "等待重连后继续核实…",
            pollCount = 0,
            startedAtMs = System.currentTimeMillis(),
            updatedAtMs = System.currentTimeMillis(),
        )
        _state.update { cur ->
            if (cur.host?.deviceId != hostId) return@update cur
            cur.copy(hostOpsRestartState = restarted, hostOpsError = null)
        }
        startHostOpsRestartObservation(ticket, restarted)
    }

    private fun startHostOpsRestartObservation(
        ticket: HostOpsObservationGuard.Ticket,
        initial: HostOpsRestartState,
    ) {
        hostOpsObserveJob?.cancel()
        hostOpsObserveJob = viewModelScope.launch {
            var current = initial
            var lastPollAt = 0L
            while (hostOpsGuard.isCurrent(ticket)) {
                val now = System.currentTimeMillis()
                val elapsed = (now - current.startedAtMs).coerceAtLeast(0L)
                val s = _state.value
                if (s.host?.deviceId != ticket.hostId) return@launch
                val online = s.link == Link.Online

                if (!online) {
                    current = evaluateRestartObservation(
                        current = current,
                        probeResult = null,
                        linkOnline = false,
                        elapsedMs = elapsed,
                        nowMs = now,
                        config = hostOpsPollConfig,
                    )
                    _state.update { cur ->
                        if (cur.host?.deviceId == ticket.hostId && hostOpsGuard.isCurrent(ticket)) {
                            cur.copy(hostOpsRestartState = current)
                        } else {
                            cur
                        }
                    }
                    if (!current.phase.isActive) return@launch
                    delay(1_500L)
                    continue
                }

                val protocol = if (current.legacyMode) HostOpsProtocol.LegacyMarkdown else HostOpsProtocol.ProbeV1
                if (current.legacyMode && current.pollCount >= hostOpsPollConfig.legacyMaxPolls) {
                    current = current.copy(
                        phase = HostOpsRestartPhase.TimedOut,
                        message = "旧版插件自动观察已达到上限，请手动刷新核实",
                        detail = "为避免频繁触发更新检查，已停止自动轮询。",
                        updatedAtMs = now,
                    )
                    _state.update { cur ->
                        if (cur.host?.deviceId == ticket.hostId && hostOpsGuard.isCurrent(ticket)) {
                            cur.copy(hostOpsRestartState = current)
                        } else {
                            cur
                        }
                    }
                    return@launch
                }
                val activeTimeout = if (current.phase == HostOpsRestartPhase.Queued) {
                    hostOpsPollConfig.queueMaxTrackMs
                } else {
                    hostOpsPollConfig.reconnectTimeoutMs
                }
                if (elapsed >= activeTimeout) {
                    current = evaluateRestartObservation(
                        current = current,
                        probeResult = null,
                        linkOnline = true,
                        elapsedMs = elapsed,
                        nowMs = now,
                        config = hostOpsPollConfig,
                    )
                    _state.update { cur ->
                        if (cur.host?.deviceId == ticket.hostId && hostOpsGuard.isCurrent(ticket)) {
                            cur.copy(hostOpsRestartState = current)
                        } else {
                            cur
                        }
                    }
                    if (!current.phase.isActive) return@launch
                }
                if (lastPollAt > 0L && !shouldPollHostOpsNow(protocol, now - lastPollAt, current.pollCount, hostOpsPollConfig)) {
                    delay(1_000L)
                    continue
                }

                val sid = remoteScreenSessionId()
                if (sid == null) {
                    delay(1_500L)
                    continue
                }

                lastPollAt = now
                val probeCall = executeHostOpsProbeRaw(sid)
                if (!hostOpsGuard.isCurrent(ticket)) return@launch

                val parsedOrNull = probeCall.getOrNull()
                if (parsedOrNull != null) {
                    applyHostOpsProbeResultToState(ticket.hostId, parsedOrNull, System.currentTimeMillis())
                } else {
                    val err = probeCall.exceptionOrNull()
                    if (err != null && !isMissingPluginFailure(err) && _state.value.link == Link.Online) {
                        triggerLivenessProbe("重启核实探测")
                    }
                }

                val afterNow = System.currentTimeMillis()
                val afterElapsed = (afterNow - current.startedAtMs).coerceAtLeast(0L)
                current = evaluateRestartObservation(
                    current = current,
                    probeResult = parsedOrNull,
                    linkOnline = _state.value.link == Link.Online,
                    elapsedMs = afterElapsed,
                    nowMs = afterNow,
                    config = hostOpsPollConfig,
                )
                _state.update { cur ->
                    if (cur.host?.deviceId == ticket.hostId && hostOpsGuard.isCurrent(ticket)) {
                        cur.copy(hostOpsRestartState = current)
                    } else {
                        cur
                    }
                }
                if (!current.phase.isActive) {
                    return@launch
                }
                delay(if (current.legacyMode) 2_000L else 1_000L)
            }
        }
    }

    fun cancelHostQueuedRestart() {
        val hostId = syncHostOpsHostContext() ?: return
        if (_state.value.link != Link.Online) {
            _state.update { it.copy(hostOpsError = "电脑端当前未在线，无法取消排队重启") }
            return
        }
        val sid = remoteScreenSessionId() ?: run {
            _state.update { it.copy(hostOpsError = "缺少可用会话，无法取消排队重启") }
            return
        }
        if (_state.value.hostOpsActionBusy || hostOpsActionJob?.isActive == true) return
        val ticket = hostOpsGuard.start(hostId)
        hostOpsObserveJob?.cancel()
        hostOpsObserveJob = null
        hostOpsActionJob = viewModelScope.launch {
            _state.update { it.copy(hostOpsActionBusy = true, hostOpsBusy = true, hostOpsError = null) }
            try {
                val raw = executeHostOpsCommand(
                    sid = sid,
                    line = "/dsh-host cancel",
                    timeoutMs = hostOpsPollConfig.statusTimeoutMs,
                    timeoutMessage = "取消排队重启超时，结果待核实",
                )
                if (!hostOpsGuard.isCurrent(ticket)) return@launch
                val cleanReply = raw?.trim()?.takeIf { it.isNotEmpty() }
                val check = executeHostOpsProbeRaw(sid).getOrNull()
                if (!hostOpsGuard.isCurrent(ticket)) return@launch
                if (check != null) applyHostOpsProbeResultToState(hostId, check, System.currentTimeMillis())
                val stillQueued = when (check) {
                    is HostOpsProbeParseResult.V1 -> check.probe.pendingRestartActive
                    is HostOpsProbeParseResult.Legacy -> check.snapshot.pendingRestartActive
                    else -> null
                }
                // A queue can vanish because restart began. Only an explicit cancellation confirms it.
                val confirmed = stillQueued != true && isCancelConfirmedByReply(cleanReply)
                val now = System.currentTimeMillis()
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    val prev = cur.hostOpsRestartState
                    val nextRestart = HostOpsRestartState(
                        hostId = hostId,
                        hostName = cur.host.name,
                        mode = prev?.mode ?: HostOpsRestartMode.Wait,
                        phase = if (confirmed) HostOpsRestartPhase.Cancelled else HostOpsRestartPhase.QueueDisappearedUnverified,
                        message = if (confirmed) "电脑端将继续运行" else "已发送取消指令，排队状态待核实",
                        detail = cleanReply,
                        baselineBootId = prev?.baselineBootId,
                        latestBootId = cur.hostOps?.processBootId ?: prev?.latestBootId,
                        updatedAtMs = now,
                    )
                    cur.copy(
                        hostOpsActionBusy = false,
                        hostOpsBusy = hostOpsAnyBusy(cur.hostOpsStatusBusy, false),
                        hostOpsRestartState = nextRestart,
                        hostOps = if (confirmed) cur.hostOps?.copy(
                            pendingRestartActive = false, pendingRestartSummary = null,
                            pendingRestartWaitedSec = null, pendingRestartRemainingCount = null,
                        ) else cur.hostOps,
                    )
                }
                toast(if (confirmed) "已取消排队重启" else "已发送取消指令，请刷新核实")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (!hostOpsGuard.isCurrent(ticket)) return@launch
                val msg = TextLocalization.localizeThrowable(e, "取消排队重启失败")
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    cur.copy(
                        hostOpsActionBusy = false,
                        hostOpsBusy = hostOpsAnyBusy(cur.hostOpsStatusBusy, false),
                        hostOpsError = msg,
                    )
                }
                _state.value.hostOpsRestartState?.takeIf { it.phase.isActive }?.let {
                    startHostOpsRestartObservation(ticket, it)
                }
                toast(msg)
            }
        }
    }

    fun setHostAutoResume(enabled: Boolean) {
        val hostId = syncHostOpsHostContext() ?: run {
            _state.update { it.copy(hostOpsError = "尚未选择电脑主机") }
            return
        }
        if (_state.value.link != Link.Online) {
            _state.update { it.copy(hostOpsError = "电脑端当前未在线，无法修改自动续跑") }
            return
        }
        val sid = remoteScreenSessionId() ?: run {
            _state.update { it.copy(hostOpsError = "缺少可用会话，无法修改自动续跑") }
            return
        }
        if (_state.value.hostOpsActionBusy || hostOpsActionJob?.isActive == true || hostOpsObserveJob?.isActive == true) return
        val cmd = if (enabled) "/dsh-host auto-resume on" else "/dsh-host auto-resume off"
        val ticket = hostOpsGuard.start(hostId)
        hostOpsActionJob = viewModelScope.launch {
            _state.update { it.copy(hostOpsActionBusy = true, hostOpsBusy = true, hostOpsError = null) }
            try {
                var rawReply: String? = null
                var errorMsg: String? = null
                try {
                    rawReply = executeHostOpsCommand(
                        sid = sid,
                        line = cmd,
                        timeoutMs = hostOpsPollConfig.statusTimeoutMs,
                        timeoutMessage = "切换自动续跑超时",
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    errorMsg = TextLocalization.localizeThrowable(e, "切换自动续跑失败")
                }
                if (!hostOpsGuard.isCurrent(ticket)) return@launch

                val check = if (errorMsg == null) executeHostOpsProbeRaw(sid).getOrNull() else null
                if (!hostOpsGuard.isCurrent(ticket)) return@launch
                if (check != null) applyHostOpsProbeResultToState(hostId, check, System.currentTimeMillis())
                val evaluated = evaluateAutoResumeResult(
                    hostId = hostId,
                    requestedEnabled = enabled,
                    rawReply = rawReply,
                    afterProbe = (check as? HostOpsProbeParseResult.V1)?.probe,
                    legacyEnabled = (check as? HostOpsProbeParseResult.Legacy)?.snapshot?.autoResumeEnabled,
                    errorMessage = errorMsg,
                    nowMs = System.currentTimeMillis(),
                )
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    cur.copy(
                        hostOpsAutoResumeResult = evaluated,
                        hostOpsActionBusy = false,
                        hostOpsBusy = hostOpsAnyBusy(cur.hostOpsStatusBusy, false),
                        hostOpsError = if (errorMsg != null) errorMsg else null,
                    )
                }
                toast(evaluated.message)
            } finally {
                if (hostOpsGuard.isSameHost(ticket)) {
                    _state.update { cur ->
                        if (cur.host?.deviceId == hostId && cur.hostOpsActionBusy && hostOpsGuard.isCurrent(ticket)) {
                            cur.copy(hostOpsActionBusy = false, hostOpsBusy = hostOpsAnyBusy(cur.hostOpsStatusBusy, false))
                        } else {
                            cur
                        }
                    }
                }
            }
        }
    }

    fun runHostOpsAction(subcommand: String, fallbackMessage: String, refreshAfter: Boolean = true) {
        when (subcommand.trim().lowercase()) {
            "reload" -> { reloadHostDesktopUi(); return }
            "restart wait" -> { requestHostRestart(HostOpsRestartMode.Wait); return }
            "restart force" -> { requestHostRestart(HostOpsRestartMode.Force); return }
            "cancel" -> { cancelHostQueuedRestart(); return }
            "auto-resume on" -> { setHostAutoResume(true); return }
            "auto-resume off" -> { setHostAutoResume(false); return }
        }
        val hostId = syncHostOpsHostContext() ?: run {
            toast("请先连接电脑后再执行维护操作")
            return
        }
        if (_state.value.link != Link.Online) {
            toast("电脑端当前未在线，请先等待重连")
            return
        }
        val sid = remoteScreenSessionId() ?: run {
            toast("请先打开或新建一个会话后再执行维护操作")
            return
        }
        if (_state.value.hostOpsActionBusy || hostOpsActionJob?.isActive == true || hostOpsObserveJob?.isActive == true) return
        val ticket = hostOpsGuard.start(hostId)
        hostOpsActionJob = viewModelScope.launch {
            _state.update { it.copy(hostOpsActionBusy = true, hostOpsBusy = true, hostOpsError = null) }
            try {
                val raw = executeHostOpsCommand(
                    sid = sid,
                    line = "/dsh-host $subcommand",
                    timeoutMs = hostOpsPollConfig.statusTimeoutMs,
                    timeoutMessage = "${fallbackMessage}超时",
                )
                if (!hostOpsGuard.isCurrent(ticket)) return@launch
                toast(raw?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackMessage)
                if (refreshAfter) {
                    // Prefer lightweight probe instead of spamming full update checks.
                    executeHostOpsProbeRaw(sid).onSuccess { parsed ->
                        if (hostOpsGuard.isCurrent(ticket)) {
                            applyHostOpsProbeResultToState(hostId, parsed, System.currentTimeMillis())
                        }
                    }
                }
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    cur.copy(hostOpsActionBusy = false, hostOpsBusy = hostOpsAnyBusy(cur.hostOpsStatusBusy, false))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (!hostOpsGuard.isCurrent(ticket)) return@launch
                val missing = isMissingPluginFailure(e)
                val msg = if (missing) "电脑端未安装或未启用 /dsh-host 维护插件" else TextLocalization.localizeThrowable(e, "${fallbackMessage}失败")
                _state.update { cur ->
                    if (cur.host?.deviceId != hostId) return@update cur
                    cur.copy(
                        hostOpsPluginStatus = if (missing) HostOpsPluginAvailability.Missing else cur.hostOpsPluginStatus,
                        hostOpsActionBusy = false,
                        hostOpsBusy = hostOpsAnyBusy(cur.hostOpsStatusBusy, false),
                        hostOpsError = msg,
                    )
                }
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
        toast("这一屏已放进输入框，可以直接问")
    }

    fun consumeCapturedImage() = _state.update { it.copy(pendingCapturedImage = null) }

    fun consumeCapturedImages() = _state.update { it.copy(pendingCapturedImages = emptyList()) }

    private var tokenLedgerJob: Job? = null

    fun refreshTokenLedger(
        view: String = _state.value.tokenLedger.view,
        month: String? = _state.value.tokenLedger.selectedMonth,
        forceRefresh: Boolean = false,
    ) {
        tokenLedgerJob?.cancel()
        val hostAtStart = approvals.currentHostId()
        _state.update {
            it.copy(
                tokenLedger = it.tokenLedger.copy(
                    loading = true,
                    error = null,
                    view = view,
                    selectedMonth = month,
                ),
            )
        }
        tokenLedgerJob = viewModelScope.launch {
            val res = runCatching { api.tokenLedgerSummary(view = view, month = month, refresh = forceRefresh) }
            if (approvals.currentHostId() != hostAtStart) return@launch
            res.onSuccess { resp ->
                _state.update {
                    it.copy(
                        tokenLedger = it.tokenLedger.copy(
                            loading = false,
                            loaded = true,
                            installed = resp.installed,
                            error = if (resp.ok) null else resp.error,
                            view = resp.summary?.view ?: view,
                            selectedMonth = resp.summary?.selectedMonth ?: month,
                            summary = resp.summary ?: it.tokenLedger.summary,
                        ),
                    )
                }
            }.onFailure { err ->
                val notSupported = HostApi.isMethodNotFoundError(err)
                _state.update {
                    it.copy(
                        tokenLedger = it.tokenLedger.copy(
                            loading = false,
                            loaded = true,
                            installed = !notSupported,
                            error = if (notSupported) {
                                "电脑端桥接尚未更新或未重启 DSH，重启桌面端后即可查看 Token 账本"
                            } else {
                                TextLocalization.localizeThrowable(err)
                            },
                        ),
                    )
                }
            }
        }
    }

    fun selectTokenLedgerView(view: String) {
        val nextView = if (view == "all") "all" else "month"
        refreshTokenLedger(view = nextView, month = _state.value.tokenLedger.selectedMonth, forceRefresh = false)
    }

    fun selectTokenLedgerMonth(month: String) {
        refreshTokenLedger(view = "month", month = month, forceRefresh = false)
    }

    private var reviewVideosJob: Job? = null

    private fun activeWorkspacePathForVideos(): String? {
        val s = _state.value
        val activeSid = s.chat?.sessionId
        if (!activeSid.isNullOrBlank()) {
            s.workspaces.owner(activeSid)?.path?.takeIf { it.isNotBlank() }?.let { return it }
        }
        s.lastWorkspaceId?.let { wsId ->
            s.workspaces.items.firstOrNull { it.id == wsId }?.path?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return s.workspaces.orderedItems.firstOrNull { it.path.isNotBlank() }?.path
    }

    fun refreshReviewVideos() {
        reviewVideosJob?.cancel()
        val hostAtStart = approvals.currentHostId()
        _state.update { it.copy(reviewVideosBusy = true, reviewVideosError = null) }
        reviewVideosJob = viewModelScope.launch {
            val wsPath = activeWorkspacePathForVideos()
            val res = runCatching { api.listReviewVideos(workspacePath = wsPath, limit = 80) }
            if (approvals.currentHostId() != hostAtStart) return@launch
            res.onSuccess { catalog ->
                _state.update {
                    it.copy(
                        reviewVideos = catalog,
                        reviewVideosBusy = false,
                        reviewVideosError = null,
                    )
                }
            }.onFailure { err ->
                val msg = if (HostApi.isMethodNotFoundError(err)) {
                    "电脑端桥接尚未更新或未重启 DSH，重启桌面端后即可读取视频列表"
                } else {
                    TextLocalization.localizeThrowable(err)
                }
                _state.update { it.copy(reviewVideosBusy = false, reviewVideosError = msg) }
            }
        }
    }

    fun openReviewVideo(item: HostVideoItem) {
        val sid = activeFilesSessionId()
            ?: findSessionCoveringPath(item.path, "")
            ?: _state.value.sessions.firstOrNull()?.id
        downloadAndOpen(item.path, scopeSessionId = sid)
    }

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
                val quotaText = runCatching { api.execute(chat.sessionId, "/quota --silent") }.getOrNull()
                    ?.takeIf { it.isNotBlank() && it.contains("|") }
                    ?: runCatching { api.execute(chat.sessionId, "/quota") }.getOrNull()
                        ?.takeIf { it.isNotBlank() && it.contains("|") }
                quotaText?.let {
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
                    val bmp = AttachmentBitmap.decode(cr, uri, 1600)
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
        val sid = _state.value.chat?.sessionId
        if (sid == null) {
            if (_state.value.rescueTerminalSupported) {
                openRescueTerminal()
            }
            return
        }
        _state.update { it.copy(showTerminal = true, terminalBusy = true, isRescueTerminal = false) }
        viewModelScope.launch {
            try {
                val list = api.listTerminals(sid)
                _state.update { it.copy(terminals = list, terminalBusy = false) }
                val existing = list.firstOrNull { !it.exited } ?: list.firstOrNull()
                if (existing != null) {
                    attachTerminal(existing.id)
                } else {
                    createTerminal()
                }
            } catch (e: PocketFailure) {
                if (_state.value.rescueTerminalSupported && (e.code == "DSH_BRIDGE_OFFLINE" || e.code == "HOST_BRIDGE_OFFLINE")) {
                    toast("主服务暂不可用，已切换至应急终端")
                    openRescueTerminal()
                } else {
                    _state.update { it.copy(terminalBusy = false, error = TextLocalization.localizeThrowable(e, "打开终端失败")) }
                }
            } catch (e: Throwable) {
                _state.update { it.copy(terminalBusy = false, error = TextLocalization.localizeThrowable(e, "打开终端失败")) }
            }
        }
    }

    fun openRescueTerminal() {
        if (!_state.value.rescueTerminalSupported) {
            toast("当前主机未启用 Muscle Link 应急终端")
            return
        }
        _state.update {
            it.copy(
                showTerminal = true,
                terminalBusy = true,
                isRescueTerminal = true,
                activeTerminalId = "rescue",
                terminalOutput = "",
            )
        }
        launchSafe {
            detachTerminal()
            val pendingId = java.util.UUID.randomUUID().toString()
            terminalStream = pendingId
            rescueTerminalId = null
            terminalBuffer.setLength(0)
            _state.update {
                it.copy(
                    isRescueTerminal = true,
                    activeTerminalId = "rescue",
                    terminalOutput = "",
                    terminalBusy = true,
                )
            }
            try {
                val streamId = repo.openStream(
                    "rescue.terminal",
                    JSONObject().put("cols", 80).put("rows", 24),
                    streamId = pendingId,
                )
                if (terminalStream != pendingId) {
                    runCatching { repo.closeStream(streamId) }
                }
            } catch (e: Throwable) {
                if (terminalStream == pendingId) terminalStream = null
                _state.update { it.copy(isRescueTerminal = false, activeTerminalId = null) }
                throw e
            } finally {
                _state.update { it.copy(terminalBusy = false) }
            }
        }
    }

    fun closeTerminalSheet() {
        _state.update { it.copy(showTerminal = false, isRescueTerminal = false, activeTerminalId = null) }
        viewModelScope.launch { detachTerminal() }
    }

    fun createTerminal() {
        val sid = _state.value.chat?.sessionId ?: return
        val newId = "pocket-" + java.util.UUID.randomUUID().toString().take(8)
        launchSafe {
            _state.update { it.copy(terminalBusy = true, isRescueTerminal = false) }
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
            val pendingId = java.util.UUID.randomUUID().toString()
            terminalAttachmentId = attId
            terminalStream = pendingId
            terminalBuffer.setLength(0)
            _state.update { it.copy(activeTerminalId = terminalId, terminalOutput = "", terminalBusy = true, isRescueTerminal = false) }
            try {
                val streamId = repo.openStream(
                    "terminal/follow",
                    JSONObject().put("agentId", sid).put("id", terminalId).put("attachmentId", attId),
                    streamId = pendingId,
                )
                if (terminalStream != pendingId) {
                    runCatching { repo.closeStream(streamId) }
                }
            } catch (e: Throwable) {
                if (terminalStream == pendingId) terminalStream = null
                throw e
            } finally {
                _state.update { it.copy(terminalBusy = false) }
            }
        }
    }

    fun sendTerminalInput(data: String) {
        if (_state.value.isRescueTerminal) {
            val streamId = terminalStream ?: return
            val payload = JSONObject().put("type", "write").put("data", data)
            launchSafe { repo.writeStreamInput(streamId, payload.toString()) }
            return
        }
        val sid = _state.value.chat?.sessionId ?: return
        val tid = _state.value.activeTerminalId ?: return
        val attId = terminalAttachmentId ?: return
        launchSafe { api.writeTerminal(sid, tid, attId, data) }
    }

    fun killActiveTerminal() {
        if (_state.value.isRescueTerminal) {
            val rtid = rescueTerminalId
            launchSafe {
                detachTerminal()
                if (!rtid.isNullOrBlank()) {
                    runCatching { repo.callRpc("rescue.terminal.close", JSONObject().put("terminalId", rtid)) }
                }
                _state.update { it.copy(isRescueTerminal = false, activeTerminalId = null, terminalOutput = "") }
                toast("应急终端已关闭")
            }
            return
        }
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
        rescueTerminalId = null
    }

    private fun onTerminalFrame(frame: JSONObject) {
        val frameType = frame.optString("type")
        if (frameType == "ready") {
            frame.optString("terminalId").takeIf { it.isNotBlank() }?.let { tid ->
                rescueTerminalId = tid
            }
            return
        }
        val chunk = when (frameType) {
            "snapshot" -> frame.optString("snapshot").ifEmpty { frame.optString("data") }
            "output", "data", "pty" -> frame.optString("data").ifEmpty { frame.optString("chunk") }
            else -> frame.optString("data")
        }
        if (chunk.isNotEmpty()) {
            val clean = stripAnsi(chunk)
            if (frameType == "snapshot") terminalBuffer.setLength(0)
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
        val oldStream = mcpStream
        val pendingId = java.util.UUID.randomUUID().toString()
        mcpStream = pendingId
        if (oldStream != null && oldStream != pendingId) {
            runCatching { repo.closeStream(oldStream) }
        }
        runCatching { repo.openStream("mcpManager/watch", JSONObject(), streamId = pendingId) }
            .onSuccess { streamId ->
                if (mcpStream != pendingId) {
                    runCatching { repo.closeStream(streamId) }
                }
            }
            .onFailure {
                if (mcpStream == pendingId) mcpStream = null
                if (it is CancellationException) throw it
            }
    }

    private suspend fun openAutoResumeWatch() {
        val oldStream = autoResumeStream
        val pendingId = java.util.UUID.randomUUID().toString()
        autoResumeStream = pendingId
        if (oldStream != null && oldStream != pendingId) {
            runCatching { repo.closeStream(oldStream) }
        }
        runCatching { repo.openStream("sessionAutoResume/watch", JSONObject(), streamId = pendingId) }
            .onSuccess { streamId ->
                if (autoResumeStream != pendingId) {
                    runCatching { repo.closeStream(streamId) }
                }
            }
            .onFailure {
                if (autoResumeStream == pendingId) autoResumeStream = null
                if (it is CancellationException) throw it
            }
    }

    private suspend fun openJobsWatch(sessionId: String) {
        val oldStream = jobsStream
        val pendingId = java.util.UUID.randomUUID().toString()
        jobsStream = pendingId
        if (oldStream != null && oldStream != pendingId) {
            runCatching { repo.closeStream(oldStream) }
        }
        runCatching {
            repo.openStream(
                "job/list",
                JSONObject().put("request", JSONObject().put("sessionId", sessionId)),
                streamId = pendingId,
            )
        }.onSuccess { streamId ->
            if (jobsStream != pendingId) {
                runCatching { repo.closeStream(streamId) }
            }
        }.onFailure {
            if (jobsStream == pendingId) jobsStream = null
            if (it is CancellationException) throw it
        }
    }

    fun checkServerHealth() = launchSafe(busy = true) {
        repo.checkHealth()
        toast("中转服务器连接正常")
    }

    fun switchServerAndRelogin(url: String) = launchSafe(busy = true) {
        accountEpoch++
        stopMultiHostMonitor(resetBaseline = true)
        clearSessionTransientState()
        pendingShare.clear()
        tearDownLink(clearWidget = true)
        val origin = repo.switchServer(url)
        val cur = _state.value
        _state.value = UiState(
            screen = Screen.Login,
            themeMode = cur.themeMode,
            themePreset = cur.themePreset,
            customThemes = cur.customThemes,
            activeCustomThemeId = cur.activeCustomThemeId,
            fontScale = cur.fontScale,
            lockScreenDirectWakeEnabled = cur.lockScreenDirectWakeEnabled,
            crossHostAlertsEnabled = cur.crossHostAlertsEnabled,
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
        _state.update {
            val keep = it.pairingExpectation?.takeIf { e -> PairingTrustPolicy.sameServer(e.server, origin) }
            it.copy(server = origin, account = null, pairingExpectation = keep)
        }
    }

    fun login(serverUrl: String, email: String, password: String) = launchSafe(busy = true) {
        val target = serverUrl.trim()
        if (target.isBlank()) throw IllegalArgumentException("请先填写你的中转服务器地址")
        val normalized = if (target.startsWith("http://") || target.startsWith("https://")) target else "https://$target"
        val pairedFor = _state.value.pairingExpectation
        if (pairedFor != null && !PairingTrustPolicy.sameServer(pairedFor.server, normalized)) {
            // The address was changed after the import: that fingerprint no longer applies.
            _state.update { it.copy(pairingExpectation = null, trust = null, trustChanged = false) }
            toast("已更换服务器地址，配对指纹校验已取消，请手动核对电脑指纹")
        }
        if (normalized.trimEnd('/') != repo.serverOrigin().trimEnd('/')) {
            val origin = repo.switchServer(normalized)
            _state.update { it.copy(server = origin) }
        }
        val account = repo.login(email.trim(), password)
        _state.update { it.copy(account = account, screen = Screen.Hosts) }
        refreshHosts()
        ensureMultiHostMonitor()
    }

    fun logout() = viewModelScope.launch {
        accountEpoch++
        stopMultiHostMonitor(resetBaseline = true)
        clearSessionTransientState()
        tearDownLink(clearWidget = true)
        repo.logout()
        pickedImages.clear()
        pendingShare.clear()
        shareInFlight = null
        bootPairing = null
        chatImages.clearAll()
        val cur = _state.value
        _state.value = UiState(
            screen = Screen.Login,
            themeMode = cur.themeMode,
            themePreset = cur.themePreset,
            customThemes = cur.customThemes,
            activeCustomThemeId = cur.activeCustomThemeId,
            fontScale = cur.fontScale,
            lockScreenDirectWakeEnabled = cur.lockScreenDirectWakeEnabled,
            crossHostAlertsEnabled = cur.crossHostAlertsEnabled,
            server = repo.serverOrigin(),
        )
    }

    // ---- Hosts ----------------------------------------------------------------

    fun refreshHosts(autoConnect: Boolean = false) = launchSafe(busy = true) {
        val hosts = repo.listHosts()
        mergePolledHosts(hosts)
        multiHostMonitor.onPollHosts(hosts, activeHostId = _state.value.host?.deviceId)
            .forEach(::dispatchCrossHostAlert)
        if (autoConnect) {
            hosts.firstOrNull { it.deviceId == repo.lastHostId && it.online && repo.pinnedFingerprint(it.deviceId) != null }
                ?.let(::chooseHost)
        }
    }

    fun isHostPinned(hostId: String): Boolean = repo.pinnedFingerprint(hostId) != null

    fun chooseHost(host: FfiHostSummary) = launchSafe(busy = true) {
        val pinned = repo.pinnedFingerprint(host.deviceId)
        val detail = try {
            repo.inspectHost(host.deviceId)
        } catch (err: Exception) {
            // If cloud inspect failed (e.g. home Wi-Fi with internet/cloud down) but the host
            // is already pinned locally, fall through to LAN-first direct connect immediately.
            if (pinned != null) {
                connect(host.copy(fingerprint = pinned))
                return@launchSafe
            }
            throw err
        }
        val needsTrust = pinned == null || pinned != detail.fingerprint
        val check = PairingTrustPolicy.checkHost(
            expectation = _state.value.pairingExpectation,
            currentServer = _state.value.server,
            hostFingerprint = detail.fingerprint,
            needsTrust = needsTrust,
        )
        if (check is HostTrustCheck.Block) {
            _state.update { it.copy(trust = null, trustChanged = false, error = check.message) }
            return@launchSafe
        }
        val matched = check is HostTrustCheck.Proceed && check.matchedPairing
        when {
            pinned == null -> _state.update { it.copy(trust = detail, trustChanged = false) }
            pinned != detail.fingerprint -> _state.update { it.copy(trust = detail, trustChanged = true) }
            // An explicitly imported fingerprint that matches a known computer is shown for manual checking again.
            matched -> _state.update { it.copy(trust = detail, trustChanged = false) }
            else -> connect(detail)
        }
        if (matched) {
            toast("指纹与配对链接一致，仍需你核对并手动确认")
        }
    }

    fun confirmTrust() {
        val snapshot = _state.value
        val host = snapshot.trust ?: return
        // Re-check at the moment of confirmation: the import, server or computer may have changed meanwhile.
        val check = PairingTrustPolicy.checkHost(
            expectation = snapshot.pairingExpectation,
            currentServer = snapshot.server,
            hostFingerprint = host.fingerprint,
            needsTrust = true,
        )
        if (check is HostTrustCheck.Block) {
            _state.update { it.copy(trust = null, trustChanged = false, error = check.message) }
            return
        }
        val matched = check is HostTrustCheck.Proceed && check.matchedPairing
        repo.pin(host.deviceId, host.fingerprint.orEmpty())
        _state.update {
            it.copy(trust = null, pairingExpectation = if (matched) null else it.pairingExpectation)
        }
        launchSafe(busy = true) { connect(host) }
    }

    fun rejectTrust() = _state.update { it.copy(trust = null) }

    private fun createQuickApprovalHandler(): QuickApprovalHandler = object : QuickApprovalHandler {
        override fun approveOnce(token: ApprovalToken): ApprovalDecisionResult =
            submitQuickApprovalDecision(token, allow = true, isModifyReject = false, draft = null)

        override fun deny(token: ApprovalToken): ApprovalDecisionResult =
            submitQuickApprovalDecision(token, allow = false, isModifyReject = false, draft = null)

        override fun rejectForModify(token: ApprovalToken, draft: String): ApprovalDecisionResult {
            val trimmed = draft.trim()
            if (trimmed.isEmpty()) {
                return ApprovalDecisionResult.INVALID_TOKEN
            }
            val snap = approvals.snapshot()
            val item = ensureQuickItem(token, snap) ?: return ApprovalDecisionResult.NOT_PENDING
            val guard = QuickApprovalPolicy.canProceedModifyReject(
                item = item,
                isLocked = Notifier.isDeviceKeyguardLocked(app),
                linkOnline = snap.linkOnline,
                currentHostId = snap.hostId,
                currentGen = snap.connectionGen,
                currentPendingToken = snap.tokensByEventId[token.eventId],
            )
            if (guard != ModifyGuardResult.ALLOWED) {
                return when (guard) {
                    ModifyGuardResult.LOCKED_KEYGUARD -> ApprovalDecisionResult.LOCKED_KEYGUARD
                    ModifyGuardResult.OFFLINE -> ApprovalDecisionResult.NO_ACTIVE_CONNECTION
                    ModifyGuardResult.WRONG_HOST -> ApprovalDecisionResult.WRONG_HOST
                    ModifyGuardResult.STALE_CONNECTION -> ApprovalDecisionResult.STALE_CONNECTION
                    ModifyGuardResult.INVALID_PHASE -> ApprovalDecisionResult.ALREADY_IN_FLIGHT
                    else -> ApprovalDecisionResult.NOT_PENDING
                }
            }
            return submitQuickApprovalDecision(token, allow = false, isModifyReject = true, draft = draft)
        }

        override fun updateModifyDraft(token: ApprovalToken, draft: String) {
            val key = token.stableKey()
            val cur = quickApprovalRecords[key] ?: return
            if (cur.promptSent || cur.phase == QuickApprovalPhase.MODIFY_SENDING_PROMPT) return
            quickApprovalRecords[key] = cur.copy(draftInstruction = draft)
            publishQuickApprovalState()
        }

        override fun setModifyVerifiedNotExecuted(token: ApprovalToken, verified: Boolean) {
            val key = token.stableKey()
            val cur = quickApprovalRecords[key] ?: return
            if (cur.phase != QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED) return
            quickApprovalRecords[key] = cur.copy(userVerifiedNotExecuted = verified)
            publishQuickApprovalState()
        }

        override fun sendModifiedPrompt(token: ApprovalToken, draft: String): ModifyGuardResult {
            val snap = approvals.snapshot()
            val key = token.stableKey()
            val cur = quickApprovalRecords[key] ?: return ModifyGuardResult.STALE_CONNECTION
            val sessionExists = _state.value.sessions.any { it.id == token.sessionId } ||
                _state.value.chat?.sessionId == token.sessionId
            val guard = QuickApprovalPolicy.canSendModifyPrompt(
                item = cur,
                text = draft,
                isLocked = Notifier.isDeviceKeyguardLocked(app),
                linkOnline = snap.linkOnline,
                currentHostId = snap.hostId,
                currentGen = snap.connectionGen,
                sessionExists = sessionExists,
            )
            if (guard != ModifyGuardResult.ALLOWED) {
                return guard
            }
            val requestId = cur.modifyRequestId ?: java.util.UUID.randomUUID().toString()
            val cleanText = draft.trim()
            quickApprovalRecords[key] = cur.copy(
                draftInstruction = draft,
                modifyRequestId = requestId,
                phase = QuickApprovalPhase.MODIFY_SENDING_PROMPT,
                statusNote = "正在向原会话提交新要求…",
            )
            publishQuickApprovalState(snap)
            val expectedHost = token.hostId
            val expectedGen = token.connectionGen
            viewModelScope.launch {
                runCatching {
                    api.prompt(
                        id = token.sessionId,
                        text = cleanText,
                        images = emptyList(),
                        fileReceiptIds = emptyList(),
                        steer = false,
                        requestId = requestId,
                    )
                }.onSuccess {
                    if (approvals.currentHostId() != expectedHost || approvals.currentConnectionGen() != expectedGen) {
                        return@onSuccess
                    }
                    val latest = quickApprovalRecords[key] ?: return@onSuccess
                    if (latest.phase != QuickApprovalPhase.MODIFY_SENDING_PROMPT || latest.modifyRequestId != requestId) return@onSuccess
                    quickApprovalRecords[key] = latest.copy(
                        phase = QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED,
                        promptSent = true,
                        statusNote = "新要求已提交（已进入原会话队列，尚未确认执行）",
                    )
                    publishQuickApprovalState()
                }.onFailure {
                    if (approvals.currentHostId() != expectedHost || approvals.currentConnectionGen() != expectedGen) {
                        return@onFailure
                    }
                    val latest = quickApprovalRecords[key] ?: return@onFailure
                    if (latest.phase != QuickApprovalPhase.MODIFY_SENDING_PROMPT || latest.modifyRequestId != requestId) return@onFailure
                    quickApprovalRecords[key] = latest.copy(
                        phase = QuickApprovalPhase.MODIFY_PROMPT_FAILED,
                        promptSent = false,
                        statusNote = "发送新要求失败，原输入已保留，可检查连接后手动重试",
                    )
                    publishQuickApprovalState()
                }
            }
            return ModifyGuardResult.ALLOWED
        }

        override fun refresh() {
            publishQuickApprovalState()
        }
    }

    private fun submitQuickApprovalDecision(
        token: ApprovalToken,
        allow: Boolean,
        isModifyReject: Boolean,
        draft: String?,
    ): ApprovalDecisionResult {
        val snap = approvals.snapshot()
        ensureQuickItem(token, snap)
        val start = approvals.tryStartApproval(
            token = token,
            allow = allow,
            alwaysForSession = false,
            fromNotification = true,
            isKeyguardLocked = false,
            isModifyReject = isModifyReject,
        )
        return when (start) {
            is StartApprovalResult.Rejected -> start.reason
            is StartApprovalResult.Started -> {
                val key = token.stableKey()
                quickApprovalRecords[key]?.let { existing ->
                    quickApprovalRecords[key] = existing.copy(
                        draftInstruction = draft ?: existing.draftInstruction,
                        phase = QuickApprovalPhase.SUBMITTING,
                        userVerifiedNotExecuted = false,
                        statusNote = if (isModifyReject) "正在提交拒绝原操作…" else "正在提交审批…",
                    )
                }
                executeApproval(start.entry, fromNotification = true)
                ApprovalDecisionResult.ACCEPTED
            }
        }
    }

    private fun ensureQuickItem(token: ApprovalToken, snap: ApprovalSnapshot): QuickApprovalItem? {
        val key = token.stableKey()
        quickApprovalRecords[key]?.let { return it }
        val req = snap.requests.firstOrNull { it.eventId == token.eventId } as? HostRequest.Approval ?: return null
        if (snap.tokensByEventId[token.eventId] != token) return null
        val created = QuickApprovalItem(
            token = token,
            hostName = _state.value.host?.name ?: "已连接电脑",
            sessionTitle = sessionTitle(req.sessionId),
            tool = req.tool,
            reason = req.reason,
        )
        quickApprovalRecords[key] = created
        return created
    }

    private fun publishQuickApprovalState(snapshot: ApprovalSnapshot = approvals.snapshot()) {
        if (quickRecordsGen != snapshot.connectionGen || quickRecordsHostId != snapshot.hostId) {
            val hadRecords = quickApprovalRecords.isNotEmpty()
            quickApprovalRecords.clear()
            quickRecordsGen = snapshot.connectionGen
            quickRecordsHostId = snapshot.hostId
            if (hadRecords) {
                quickLastNotice = "连接已更新，旧待办状态已重置，请重新核对"
            }
        } else if (snapshot.requests.any { it is HostRequest.Approval }) {
            quickLastNotice = null
        }

        val hostName = _state.value.host?.name.orEmpty()
        val activeKeys = HashSet<String>()
        for (req in snapshot.requests) {
            if (req !is HostRequest.Approval) continue
            val token = snapshot.tokensByEventId[req.eventId] ?: continue
            val key = token.stableKey()
            activeKeys.add(key)
            val existing = quickApprovalRecords[key]
            if (existing == null) {
                quickApprovalRecords[key] = QuickApprovalItem(
                    token = token,
                    hostName = hostName,
                    sessionTitle = sessionTitle(req.sessionId),
                    tool = req.tool,
                    reason = req.reason,
                    phase = if (req.eventId in snapshot.inFlightApprovalIds) QuickApprovalPhase.SUBMITTING else QuickApprovalPhase.IDLE,
                )
            } else {
                quickApprovalRecords[key] = existing.copy(
                    hostName = hostName.ifBlank { existing.hostName },
                    sessionTitle = sessionTitle(req.sessionId),
                    tool = req.tool,
                    reason = req.reason,
                )
            }
        }

        // Keep active/in-flight/unfinished-modify items; redact drafts and cap finished receipt cards.
        val finishedPhases = setOf(
            QuickApprovalPhase.CONFIRMED,
            QuickApprovalPhase.SUBMITTED_UNCONFIRMED,
            QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED,
            QuickApprovalPhase.EXPIRED_OR_GONE,
        )
        val keepPhases = finishedPhases + setOf(
            QuickApprovalPhase.MODIFY_REJECT_CONFIRMED,
            QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED,
            QuickApprovalPhase.MODIFY_SENDING_PROMPT,
            QuickApprovalPhase.MODIFY_PROMPT_FAILED,
        )
        val iter = quickApprovalRecords.entries.iterator()
        while (iter.hasNext()) {
            val (k, item) = iter.next()
            if (item.phase in finishedPhases && item.draftInstruction.isNotEmpty()) {
                quickApprovalRecords[k] = item.copy(
                    draftInstruction = "",
                    userVerifiedNotExecuted = false,
                )
            }
            if (k !in activeKeys && item.phase !in keepPhases) {
                iter.remove()
            }
        }
        val finishedKeys = quickApprovalRecords.entries
            .filter { it.value.phase in finishedPhases }
            .map { it.key }
        val overflow = finishedKeys.size - MAX_FINISHED_QUICK_RECORDS
        if (overflow > 0) {
            finishedKeys.take(overflow).forEach { quickApprovalRecords.remove(it) }
        }

        val approvalChannelSyncing = snapshot.linkOnline && (approvalStreamSyncing || snapshot.clientId.isNullOrBlank())
        val effectiveNotice = when {
            approvalChannelSyncing && !quickLastNotice.isNullOrBlank() && quickLastNotice != APPROVAL_SYNCING_NOTICE ->
                "$APPROVAL_SYNCING_NOTICE（$quickLastNotice）"
            approvalChannelSyncing -> APPROVAL_SYNCING_NOTICE
            else -> quickLastNotice
        }

        NotificationActionBus.updateQuickApprovalState(
            ownerId = notificationConsumerId,
            state = QuickApprovalFeedState(
                hasActiveConsumer = true,
                linkOnline = snapshot.linkOnline && !approvalChannelSyncing,
                hostName = hostName,
                hostId = snapshot.hostId,
                connectionGen = snapshot.connectionGen,
                items = quickApprovalRecords.values.toList(),
                lastNotice = effectiveNotice,
            ),
        )
    }

    private fun syncApprovalState(snapshot: ApprovalSnapshot = approvals.snapshot()) {
        _state.update {
            it.copy(
                requests = snapshot.requests,
                approvalTokens = snapshot.tokensByEventId,
                autoApproveSessions = snapshot.autoApproveSessions,
                inFlightApprovalIds = snapshot.inFlightApprovalIds,
            )
        }
        publishQuickApprovalState(snapshot)
        syncWidget()
    }

    private suspend fun connect(host: FfiHostSummary) {
        reconnectJob?.cancel()
        reconnectJob = null
        if (_state.value.host?.deviceId != host.deviceId) {
            clearSessionTransientState()
            _state.update { it.copy(latestReplies = emptyMap()) }
            resetHostOpsForHost(host.deviceId)
        } else {
            hostOpsGuard.setHost(host.deviceId)
        }
        livenessJob?.cancel()
        livenessJob = null
        linkLiveness.reset()
        val reset = approvals.beginConnection(host.deviceId)
        val targetLinkEpoch = reset.linkEpoch
        approvalStreamRecovery.stop()
        approvalStreamSyncing = false
        backgroundNotifiedApprovalKeys.clear()
        quickApprovalRecords.clear()
        quickLastNotice = null
        Notifier.cancelApprovals(app, reset.tokensToCancel)
        Notifier.cancelAllApprovals(app)
        _state.update { it.copy(host = host, link = Link.Connecting, linkNote = null) }
        syncApprovalState()
        try {
            repo.connect(host.deviceId, host.fingerprint.orEmpty())
        } catch (e: Throwable) {
            val superseded = e.message?.contains("连接已被更新的请求取代") == true
            if (superseded || approvals.currentLinkEpoch() != targetLinkEpoch) {
                return
            }
            approvals.onDisconnectedOrCleared(host.deviceId)
            approvalStreamRecovery.stop()
            approvalStreamSyncing = false
            backgroundNotifiedApprovalKeys.clear()
            _state.update { it.copy(link = Link.Offline) }
            syncApprovalState()
            throw e
        }
        // Never call repo.disconnect() here: a newer connect() may already own the shared bridge.
        if (!approvals.markOnline(targetLinkEpoch, host.deviceId)) {
            return
        }
        reconnectGuard.onOnline(System.currentTimeMillis())
        approvalStreamSyncing = true
        wspinPluginSupported = null
        workspacePinsSyncedForLink = false
        workspacePinsFullBaseline = false
        workspacePinSyncInFlight = false
        val savedPinnedWs = repo.pinnedWorkspaces(host.deviceId)
        val savedBottomWs = repo.bottomWorkspaces(host.deviceId)
        val activeRoute = repo.activeTransportRoute()
        val isMlnk = repo.supportsNativeBinaryTransfer()
        com.bslab.dshmuscle.phone.PhoneControlBridge.setPushMode(isMlnk)
        if (isMlnk) {
            lanCoordinator.deactivate()
        }
        _state.update {
            it.copy(
                link = Link.Online,
                screen = Screen.Workspace,
                negotiatedTransport = activeRoute,
                rescueTerminalSupported = isMlnk,
                lastWorkspaceId = repo.lastWorkspace(host.deviceId),
                workspaces = it.workspaces.copy(
                    pinnedWorkspaces = savedPinnedWs,
                    bottomWorkspaces = savedBottomWs,
                ),
                hostCapabilities = HostCapabilities(),
            )
        }
        LinkService.start(app, host.name)
        syncApprovalState()
        approvalStreamRecovery.start(targetLinkEpoch)
        // Fire independent watches and catalogs concurrently so nothing blocks session/follow.
        viewModelScope.launch { if (approvals.currentLinkEpoch() == targetLinkEpoch) openWorkspaces() }
        viewModelScope.launch { if (approvals.currentLinkEpoch() == targetLinkEpoch) openMcpWatch() }
        viewModelScope.launch { if (approvals.currentLinkEpoch() == targetLinkEpoch) openAutoResumeWatch() }
        loadCatalogs()

        // Priority: explicit targeted session > attention token / attention.list > last active session on this computer.
        val targetedSession = pendingOpenSessionId
        val targetedHost = pendingOpenHostId
        val targetedToken = pendingAttentionToken
        val fromCrossHost = pendingAttentionFromCrossHost
        pendingOpenSessionId = null
        pendingOpenHostId = null
        pendingAttentionToken = null
        pendingAttentionFromCrossHost = false
        val matchesHost = targetedHost == null || targetedHost == host.deviceId
        var earlyOpenedSessionId: String? = null
        var earlyOpenedFromLast = false
        if (matchesHost && targetedSession != null) {
            earlyOpenedSessionId = targetedSession
            openChat(SessionRow(targetedSession, sessionTitle(targetedSession), System.currentTimeMillis(), false, null, null))
        } else if (matchesHost && targetedToken == null && !fromCrossHost) {
            val lastId = repo.lastSession(host.deviceId)
            if (!lastId.isNullOrBlank()) {
                earlyOpenedSessionId = lastId
                earlyOpenedFromLast = true
                openChat(SessionRow(lastId, sessionTitle(lastId), System.currentTimeMillis(), false, null, null))
            }
        }

        viewModelScope.launch {
            val sessions = runCatching { Sessions.parse(api.listSessions()) }.getOrDefault(emptyList())
            // Guard against disconnect or host switch while leaving event-stream ready resets intact.
            if (approvals.currentLinkEpoch() != targetLinkEpoch) return@launch
            Notifier.cancelCrossHostAlerts(app, host.deviceId)
            if (_state.value.crossHostBanner?.hostId == host.deviceId) {
                dismissCrossHostBanner()
            }
            _state.update { it.copy(sessions = sessions) }
            syncSeenWithSessions(sessions)
            if (_state.value.workspaces.loaded) {
                syncWorkspacePinsFromHostIfPossible()
            }
            if (earlyOpenedSessionId != null) {
                val matched = sessions.firstOrNull { it.id == earlyOpenedSessionId }
                if (matched != null) {
                    if (engine.projections.title == null && matched.title.isNotBlank()) {
                        updateChat(earlyOpenedSessionId) { it.copy(title = matched.title) }
                    }
                } else if (earlyOpenedFromLast && sessions.isNotEmpty()) {
                    val curChat = _state.value.chat
                    if (curChat?.sessionId == earlyOpenedSessionId && curChat.rows.isEmpty() && !engine.running) {
                        stopFollow()
                        engine.reset()
                        repo.rememberSession(host.deviceId, null)
                        _state.update { it.copy(chat = null) }
                    }
                }
            } else if (matchesHost && (targetedToken != null || fromCrossHost)) {
                resolveAndOpenAttentionTarget(
                    hostId = host.deviceId,
                    attentionToken = targetedToken,
                    sessions = sessions,
                    fallbackToList = fromCrossHost,
                    expectedLinkEpoch = targetLinkEpoch,
                )
            }
            refreshQuotas(silent = true)
            refreshRelay(silent = true)
            archiveStaleSessions(manual = false)
        }
    }

    private suspend fun tearDownLink(clearWidget: Boolean = false) {
        reconnectJob?.cancel()
        reconnectGuard.reset()
        livenessJob?.cancel()
        livenessJob = null
        linkLiveness.reset()
        resetHostOpsForHost(null)
        val workspaceJobToCancel = synchronized(downloadCommitLock) {
            if (activeDownloadIsWorkspace) {
                downloadEpochSeq.incrementAndGet()
                activeDownloadIsWorkspace = false
                activeWorkspaceDownloadKey = null
                downloadJob.also { downloadJob = null }
            } else {
                null
            }
        }
        if (workspaceJobToCancel != null) {
            workspaceJobToCancel.cancel()
            _state.update { it.copy(download = null) }
        }
        val reset = approvals.onDisconnectedOrCleared(null)
        approvalStreamRecovery.stop()
        approvalStreamSyncing = false
        backgroundNotifiedApprovalKeys.clear()
        resetLiveProgressState(clearNotification = true, expectedGen = reset.connectionGen)
        Notifier.cancelApprovals(app, reset.tokensToCancel)
        Notifier.cancelAllApprovals(app)
        stopFollow()
        detachTerminal()
        jobsStream?.let { repo.closeStream(it) }
        mcpStream?.let { repo.closeStream(it) }
        autoResumeStream?.let { repo.closeStream(it) }
        workspaceStream = null
        wspinPluginSupported = null
        workspacePinsSyncedForLink = false
        workspacePinsFullBaseline = false
        workspacePinSyncInFlight = false
        jobsStream = null
        mcpStream = null
        autoResumeStream = null
        LinkService.stop(app)
        com.bslab.dshmuscle.phone.PhoneControlBridge.setPushMode(false)
        repo.disconnect()
        quickApprovalRecords.clear()
        quickLastNotice = null
        _state.update {
            it.copy(
                link = Link.Offline,
                rescueTerminalSupported = false,
                isRescueTerminal = false,
                hostCapabilities = HostCapabilities(),
                workspaces = WorkspaceState(),
                requests = emptyList(),
                approvalTokens = emptyMap(),
                autoApproveSessions = emptySet(),
                inFlightApprovalIds = emptySet(),
            )
        }
        publishQuickApprovalState()
        syncWidget(clearSnapshot = clearWidget)
    }

    fun leaveHost() = viewModelScope.launch {
        pickedImages.clear()
        tokenLedgerJob?.cancel()
        tokenLedgerJob = null
        reviewVideosJob?.cancel()
        reviewVideosJob = null
        clearSessionTransientState()
        tearDownLink(clearWidget = true)
        _state.update {
            it.copy(
                screen = Screen.Hosts, showSettings = false, showLinkageHub = false, showQuotas = false, showRelay = false, showTerminal = false, showRemoteScreen = false,
                relaySnapshot = com.bslab.dshmuscle.data.RelaySnapshot(), relaySweep = null, relaySetup = null, relayNotice = null,
                host = null, link = Link.Offline, sessions = emptyList(), chat = null,
                requests = emptyList(), approvalTokens = emptyMap(), autoApproveSessions = emptySet(), inFlightApprovalIds = emptySet(),
                workspaces = WorkspaceState(), dir = null, filesScopeSessionId = null, filesWorkspaceTitle = null, filesListing = null, filePreview = null, textPreview = null,
                schedules = emptyList(), mcpServers = emptyList(), devices = emptyList(), stagedFiles = emptyList(),
                tokenLedger = TokenLedgerUiState(), reviewVideos = HostVideoCatalog(), reviewVideosBusy = false, reviewVideosError = null,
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

    private fun isApprovalStreamCurrent(epoch: Long): Boolean =
        _state.value.link == Link.Online && approvals.currentLinkEpoch() == epoch

    private fun invalidateApprovalStream(epoch: Long) {
        if (!isApprovalStreamCurrent(epoch)) return
        approvalStreamSyncing = true
        backgroundNotifiedApprovalKeys.clear()
        approvals.onEventStreamReady(null, epoch)?.let { reset ->
            Notifier.cancelApprovals(app, reset.tokensToCancel)
            Notifier.cancelAllApprovals(app)
            syncApprovalState()
        }
    }

    private fun onApprovalStreamSyncing(epoch: Long, syncing: Boolean) {
        if (!isApprovalStreamCurrent(epoch)) return
        approvalStreamSyncing = syncing
        if (!syncing && quickLastNotice == APPROVAL_SYNCING_NOTICE) {
            quickLastNotice = null
        }
        syncApprovalState()
    }

    private fun notifyApprovalIfNeeded(token: ApprovalToken, sessionTitle: String, reason: String) {
        if (!token.isValid) return
        if (token.hostId != approvals.currentHostId() || token.connectionGen != approvals.currentConnectionGen()) return
        val key = token.stableKey()
        if (key in backgroundNotifiedApprovalKeys) return
        if (!Notifier.notifyApproval(app, token, sessionTitle, reason)) return
        backgroundNotifiedApprovalKeys.add(key)
        if (backgroundNotifiedApprovalKeys.size > 128) {
            val iter = backgroundNotifiedApprovalKeys.iterator()
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }
    }

    private fun repostPendingApprovalNotificationsIfNeeded() {
        val snap = approvals.snapshot()
        val isReady = _state.value.link == Link.Online &&
            snap.linkOnline &&
            !snap.clientId.isNullOrBlank() &&
            !approvalStreamSyncing
        if (!isReady) return
        val currentHostId = snap.hostId ?: return
        val currentGen = snap.connectionGen
        for (req in snap.requests) {
            if (req !is HostRequest.Approval) continue
            if (req.eventId in snap.inFlightApprovalIds) continue
            val token = snap.tokensByEventId[req.eventId] ?: continue
            if (!token.isValid || token.hostId != currentHostId || token.connectionGen != currentGen) continue
            val quickPhase = quickApprovalRecords[token.stableKey()]?.phase
            if (quickPhase != null &&
                quickPhase != QuickApprovalPhase.IDLE &&
                quickPhase != QuickApprovalPhase.FAILED
            ) {
                continue
            }
            notifyApprovalIfNeeded(token, sessionTitle(req.sessionId), req.reason)
        }
    }

    private fun onHostEvent(expectedLinkEpoch: Long, frame: JSONObject) {
        if (!isApprovalStreamCurrent(expectedLinkEpoch)) return
        when (frame.optString("type")) {
            "ready" -> {
                // Pending requests are redelivered to every new generation; invalidate earlier tokens and auto-allow.
                val reset = approvals.onEventStreamReady(frame.str("clientId"), expectedLinkEpoch) ?: return
                backgroundNotifiedApprovalKeys.clear()
                Notifier.cancelApprovals(app, reset.tokensToCancel)
                Notifier.cancelAllApprovals(app)
                syncApprovalState()
                syncLiveProgressNotification(force = true)
                refreshGhostSuggestion(pullSessionId = _state.value.chat?.sessionId)
            }
            "settings/document-updated" -> {
                if (frame.str("namespace") == SUGGEST_GHOST_NAMESPACE) {
                    refreshGhostSuggestion(pullSessionId = null)
                }
            }
            "waterfall" -> {
                val eventGen = approvals.currentConnectionGen()
                val req = HostRequest.parse(frame)
                if (req == null) {
                    // Not ours to decide: let the next answerer handle it.
                    frame.str("eventId")?.let { sendWaterfallNext(it, eventGen) }
                    return
                }
                when (val reg = approvals.registerIncomingRequest(req, eventGen)) {
                    RegisterRequestResult.Ignored -> return
                    is RegisterRequestResult.AutoApprove -> {
                        syncApprovalState()
                        dispatchAutoApproval(reg.req, reg.token)
                    }
                    is RegisterRequestResult.Show -> {
                        syncApprovalState()
                        speechAndSound.playCue(SoundCue.Approval)
                        maybeAutoSpeakIncomingRequest(req)
                        if (!foreground) {
                            val title = sessionTitle(req.sessionId)
                            when (req) {
                                is HostRequest.Approval -> reg.token?.let { token ->
                                    notifyApprovalIfNeeded(token, title, req.reason)
                                }
                                is HostRequest.Ask -> Notifier.alert(
                                    context = app,
                                    title = "电脑在问你 · $title",
                                    text = req.questions.firstOrNull()?.question.orEmpty(),
                                    sessionId = req.sessionId,
                                    hostId = approvals.currentHostId(),
                                    kind = NotificationAlertKind.QUESTION,
                                )
                            }
                        }
                    }
                }
            }
            "cancel" -> frame.str("eventId")?.let { id ->
                val cancelled = approvals.cancelByEventId(id, approvals.currentConnectionGen())
                var quickMutated = false
                cancelled.tokenToCancel?.let { cancelledToken ->
                    backgroundNotifiedApprovalKeys.remove(cancelledToken.stableKey())
                    Notifier.cancelApproval(app, cancelledToken)
                }
                val keysToExpire = quickApprovalRecords.entries
                    .filter { (_, rec) -> rec.token.eventId == id && !rec.promptSent && rec.phase != QuickApprovalPhase.CONFIRMED }
                    .map { it.key }
                for (key in keysToExpire) {
                    val rec = quickApprovalRecords[key] ?: continue
                    quickApprovalRecords[key] = rec.copy(
                        phase = QuickApprovalPhase.EXPIRED_OR_GONE,
                        draftInstruction = "",
                        userVerifiedNotExecuted = false,
                        statusNote = "该请求已被电脑端撤回或过期，无法继续操作",
                    )
                    quickMutated = true
                }
                if (cancelled.matched || quickMutated) syncApprovalState(cancelled.snapshot)
            }
            "emit" -> {
                val args = frame.optJSONArray("args") ?: JSONArray()
                when (frame.optString("event")) {
                    "api-session/status" -> {
                        val id = args.optString(0)
                        val running = args.optBoolean(1)
                        val wasRunning = _state.value.sessions.firstOrNull { it.id == id }?.running == true
                        _state.update { s -> s.copy(sessions = s.sessions.map { if (it.id == id) it.copy(running = running) else it }) }
                        if (!running && !foreground && (wasRunning || _state.value.chat?.sessionId == id)) {
                            notifyTurnFinishedIfBackground(id)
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
                        if (id.isBlank()) return
                        val removedTokens = approvals.removeSession(id, approvals.currentConnectionGen())
                        removedTokens.forEach { backgroundNotifiedApprovalKeys.remove(it.stableKey()) }
                        Notifier.cancelApprovals(app, removedTokens)
                        _state.update { s -> s.copy(sessions = s.sessions.filterNot { it.id == id }) }
                        val expiredKeys = quickApprovalRecords.entries
                            .filter { (_, rec) -> rec.token.sessionId == id && !rec.promptSent }
                            .map { it.key }
                        if (expiredKeys.isNotEmpty()) {
                            for (key in expiredKeys) {
                                val rec = quickApprovalRecords[key] ?: continue
                                quickApprovalRecords[key] = rec.copy(
                                    phase = QuickApprovalPhase.EXPIRED_OR_GONE,
                                    draftInstruction = "",
                                    userVerifiedNotExecuted = false,
                                    statusNote = "原会话已移除，已禁止发送新要求",
                                )
                            }
                        }
                        syncApprovalState()
                    }
                    "api-session/error" -> if (args.optString(0) == _state.value.chat?.sessionId) {
                        toast(TextLocalization.localizeError(args.optString(1), null, "会话执行出错"))
                    }
                }
            }
        }
    }

    private fun sessionTitle(id: String) =
        _state.value.sessions.firstOrNull { it.id == id }?.title
            ?: _state.value.chat?.takeIf { it.sessionId == id }?.title
            ?: "会话"

    private fun sendWaterfallNext(eventId: String, expectedGen: Long) {
        val cid = approvals.nextClientForWaterfall(expectedGen) ?: return
        viewModelScope.launch {
            runCatching { api.respond(cid, eventId, JSONObject().put("kind", "next")) }
                .onFailure { e ->
                    if (approvals.currentConnectionGen() == expectedGen) {
                        fail(e)
                    }
                }
        }
    }

    private fun dispatchAutoApproval(req: HostRequest.Approval, token: ApprovalToken) {
        when (val start = approvals.tryStartAutoApproval(token)) {
            is StartApprovalResult.Started -> executeApproval(start.entry, fromNotification = false)
            is StartApprovalResult.Rejected -> {
                if (start.reason == ApprovalDecisionResult.NO_ACTIVE_CONNECTION) {
                    val snap = approvals.disableAutoApprove(req.sessionId)
                    syncApprovalState(snap)
                }
                if (!foreground) {
                    notifyApprovalIfNeeded(token, sessionTitle(req.sessionId), req.reason)
                }
            }
        }
    }

    private fun executeApproval(entry: InFlightApproval, fromNotification: Boolean) {
        val entryKey = entry.token.stableKey()
        quickApprovalRecords[entryKey]?.let { cur ->
            quickApprovalRecords[entryKey] = cur.copy(
                phase = QuickApprovalPhase.SUBMITTING,
                statusNote = if (entry.isModifyReject) "正在提交拒绝原操作…" else "正在提交审批…",
            )
        }
        syncApprovalState()
        viewModelScope.launch {
            try {
                val rawReceipt = api.respond(entry.clientId, entry.token.eventId, api.approve(entry.allow))
                val parsed = ApprovalReceiptParser.parse(rawReceipt)
                when (val done = approvals.finishApproval(entry, parsed.outcome)) {
                    is FinishApprovalResult.StaleIgnored -> {
                        // Never cancel notifications from a stale/late callback.
                        return@launch
                    }
                    is FinishApprovalResult.AlreadyCancelled -> {
                        if (done.cancelNotification) Notifier.cancelApproval(app, done.token)
                        if (entry.token.connectionGen == approvals.currentConnectionGen() &&
                            entry.token.hostId == approvals.currentHostId()
                        ) {
                            quickApprovalRecords[entryKey]?.let { cur ->
                                quickApprovalRecords[entryKey] = cur.copy(
                                    phase = QuickApprovalPhase.EXPIRED_OR_GONE,
                                    statusNote = "该审批已撤回或失效，未继续执行",
                                )
                            }
                        }
                        syncApprovalState(done.snapshot)
                    }
                    is FinishApprovalResult.Succeeded -> {
                        if (done.cancelNotification) Notifier.cancelApproval(app, done.token)
                        quickApprovalRecords[entryKey]?.let { cur ->
                            quickApprovalRecords[entryKey] = when {
                                entry.isModifyReject && done.confirmed -> cur.copy(
                                    phase = QuickApprovalPhase.MODIFY_REJECT_CONFIRMED,
                                    statusNote = "原操作已拒绝（电脑已确认），可手动点击发送新要求",
                                )
                                entry.isModifyReject && !done.confirmed -> cur.copy(
                                    phase = QuickApprovalPhase.MODIFY_REJECT_UNCONFIRMED,
                                    userVerifiedNotExecuted = false,
                                    statusNote = "已提交拒绝，电脑未确认，尚未发送新要求",
                                )
                                done.confirmed -> cur.copy(
                                    phase = QuickApprovalPhase.CONFIRMED,
                                    statusNote = "电脑已确认本次操作",
                                )
                                else -> cur.copy(
                                    phase = QuickApprovalPhase.SUBMITTED_UNCONFIRMED,
                                    statusNote = "已提交，电脑未返回明确确认，请核对实际状态",
                                )
                            }
                        }
                        syncApprovalState(done.snapshot)
                        if (!done.confirmed && fromNotification && !entry.isModifyReject) {
                            Notifier.notifyRecoverableReminder(
                                context = app,
                                sessionId = entry.token.sessionId,
                                hostId = entry.token.hostId,
                                kind = NotificationAlertKind.SUBMITTED_UNCONFIRMED,
                            )
                        }
                        when {
                            done.enabledAlwaysAllow -> toast("电脑已确认，本会话已开启自动允许")
                            done.alwaysAllowRejectedUnconfirmed ->
                                toast("已允许这一次；电脑没有明确确认，暂不开启「以后都允许」")
                            done.revertedAutoApprove ->
                                toast("电脑未返回明确确认，已恢复手动审批")
                            !done.confirmed && entry.isModifyReject ->
                                toast("已提交拒绝，电脑未确认，尚未发送新要求")
                            !done.confirmed -> toast("已提交审批请求，等待电脑端更新")
                        }
                    }
                    is FinishApprovalResult.Failed -> {
                        handleApprovalFailure(entry, done, parsed.detail, fromNotification, null)
                    }
                }
            } catch (e: Throwable) {
                when (val done = approvals.finishApproval(entry, ApprovalRpcOutcome.EXPLICIT_FAILED)) {
                    is FinishApprovalResult.StaleIgnored -> return@launch
                    is FinishApprovalResult.AlreadyCancelled -> {
                        if (done.cancelNotification) Notifier.cancelApproval(app, done.token)
                        syncApprovalState(done.snapshot)
                    }
                    is FinishApprovalResult.Failed -> {
                        handleApprovalFailure(entry, done, null, fromNotification, e)
                    }
                    is FinishApprovalResult.Succeeded -> Unit
                }
            }
        }
    }

    private fun handleApprovalFailure(
        entry: InFlightApproval,
        done: FinishApprovalResult.Failed,
        receiptDetail: String?,
        fromNotification: Boolean,
        error: Throwable?,
    ) {
        val failureNote = if (error != null) {
            TextLocalization.localizeThrowable(error, "处理失败，请重试")
        } else {
            receiptDetail?.takeIf { it.isNotBlank() }?.let {
                TextLocalization.localizeError(it, null, "电脑未能确认该审批，请重试")
            } ?: "电脑未能确认该审批，请重试"
        }
        val entryKey = entry.token.stableKey()
        quickApprovalRecords[entryKey]?.let { cur ->
            quickApprovalRecords[entryKey] = cur.copy(
                phase = QuickApprovalPhase.FAILED,
                statusNote = failureNote,
            )
        }
        syncApprovalState(done.snapshot)
        val pendingReq = done.snapshot.requests
            .firstOrNull { it.eventId == entry.token.eventId } as? HostRequest.Approval
        if (done.revertedAutoApprove) {
            toast("自动允许失败，已恢复手动审批")
            if (!foreground && pendingReq != null) {
                Notifier.notifyApproval(
                    context = app,
                    token = entry.token,
                    sessionTitle = sessionTitle(pendingReq.sessionId),
                    reason = pendingReq.reason,
                )
            }
        } else if (fromNotification && !foreground) {
            Notifier.notifyRecoverableReminder(
                context = app,
                sessionId = entry.token.sessionId,
                hostId = entry.token.hostId,
                kind = NotificationAlertKind.RECOVER,
            )
        }
        if (error != null) {
            if (error !is CancellationException) fail(error)
        } else {
            showError(failureNote)
        }
    }

    private fun respondNonApproval(eventId: String, outcome: JSONObject) {
        val start = approvals.tryStartNonApproval(eventId)
        when (start.result) {
            ApprovalDecisionResult.ACCEPTED -> Unit
            ApprovalDecisionResult.NO_ACTIVE_CONNECTION -> {
                toast("与电脑的事件通道尚未就绪，请稍后再试")
                return
            }
            ApprovalDecisionResult.ALREADY_IN_FLIGHT -> {
                toast("正在提交，请稍候")
                return
            }
            else -> {
                toast("该请求已失效或已处理")
                return
            }
        }
        val cid = start.clientId ?: return
        val expectedHost = start.hostId ?: return
        val expectedGen = start.connectionGen
        val attemptId = start.attemptId
        viewModelScope.launch {
            try {
                val rawReceipt = api.respond(cid, eventId, outcome)
                val parsed = ApprovalReceiptParser.parse(rawReceipt)
                val succeeded = parsed.outcome != ApprovalRpcOutcome.EXPLICIT_FAILED
                val snap = approvals.finishNonApproval(eventId, expectedGen, expectedHost, attemptId, succeeded = succeeded)
                if (snap != null) {
                    syncApprovalState(snap)
                    if (!succeeded) {
                        val localized = parsed.detail?.takeIf { it.isNotBlank() }?.let {
                            TextLocalization.localizeError(it, null, "电脑未能确认该答复，请重试")
                        } ?: "电脑未能确认该答复，请重试"
                        showError(localized)
                    }
                }
            } catch (e: Throwable) {
                val snap = approvals.finishNonApproval(eventId, expectedGen, expectedHost, attemptId, succeeded = false)
                if (snap != null) {
                    syncApprovalState(snap)
                    if (e !is CancellationException) fail(e)
                }
            }
        }
    }

    private fun onNotificationAction(action: NotificationAction): ApprovalDecisionResult = when (action) {
        is NotificationAction.Approve -> {
            if (action.alwaysForSession) {
                ApprovalDecisionResult.ALWAYS_ALLOW_DISALLOWED
            } else {
                when (
                    val start = approvals.tryStartApproval(
                        token = action.token,
                        allow = action.allow,
                        alwaysForSession = false,
                        fromNotification = true,
                        isKeyguardLocked = false,
                    )
                ) {
                    is StartApprovalResult.Rejected -> start.reason
                    is StartApprovalResult.Started -> {
                        executeApproval(start.entry, fromNotification = true)
                        ApprovalDecisionResult.ACCEPTED
                    }
                }
            }
        }
        is NotificationAction.Interrupt -> {
            val baseValid = approvals.validateInterrupt(
                token = action.token,
                isKeyguardLocked = false,
            )
            val capturedStartedAt = liveProgressStartedAt
            val valid = LiveTaskPolicy.validateScopedInterrupt(
                token = action.token,
                baseValidation = baseValid,
                activeSnapshot = currentLiveTaskSnapshot(),
                currentLiveSessionId = liveProgressSessionId,
                currentLiveStartedAtMs = capturedStartedAt,
            )
            if (valid != ApprovalDecisionResult.ACCEPTED) {
                valid
            } else {
                val expectedRun = LiveTaskRunKey(
                    hostId = action.token.hostId,
                    connectionGen = action.token.connectionGen,
                    sessionId = action.token.sessionId,
                    startedAtMs = capturedStartedAt,
                )
                launchSafe {
                    val stillValid = LiveTaskPolicy.validateScopedInterrupt(
                        token = action.token,
                        baseValidation = approvals.validateInterrupt(
                            token = action.token,
                            isKeyguardLocked = false,
                        ),
                        activeSnapshot = currentLiveTaskSnapshot(),
                        currentLiveSessionId = liveProgressSessionId,
                        currentLiveStartedAtMs = liveProgressStartedAt,
                        expectedStartedAtMs = expectedRun.startedAtMs,
                    )
                    if (stillValid != ApprovalDecisionResult.ACCEPTED) {
                        return@launchSafe
                    }
                    api.cancel(expectedRun.sessionId)
                    if (LiveTaskPolicy.shouldClearLiveProgressAfterInterrupt(
                            expected = expectedRun,
                            currentHostId = approvals.currentHostId(),
                            currentConnectionGen = approvals.currentConnectionGen(),
                            activeSnapshot = currentLiveTaskSnapshot(),
                            currentLiveSessionId = liveProgressSessionId,
                            currentLiveStartedAtMs = liveProgressStartedAt,
                        )
                    ) {
                        resetLiveProgressState(
                            clearNotification = true,
                            expectedGen = expectedRun.connectionGen,
                        )
                    }
                }
                ApprovalDecisionResult.ACCEPTED
            }
        }
        is NotificationAction.Reply -> {
            val sid = action.sessionId.trim()
            val body = action.text.trim()
            val currentHost = approvals.currentHostId()
            when {
                sid.isBlank() || body.isBlank() -> ApprovalDecisionResult.INVALID_TOKEN
                _state.value.link != Link.Online -> ApprovalDecisionResult.NO_ACTIVE_CONNECTION
                !action.hostId.isNullOrBlank() && currentHost != null && action.hostId != currentHost ->
                    ApprovalDecisionResult.WRONG_HOST
                else -> {
                    launchSafe {
                        runCatching {
                            api.prompt(
                                sid,
                                body,
                                emptyList(),
                                emptyList(),
                                steer = false,
                                requestId = java.util.UUID.randomUUID().toString(),
                            )
                        }
                    }
                    ApprovalDecisionResult.ACCEPTED
                }
            }
        }
    }

    private fun currentLiveTaskSnapshot(): LiveTaskSnapshot? =
        LiveTaskHub.progress.value?.let { p ->
            LiveTaskSnapshot(
                hostId = p.hostId,
                connectionGen = p.connectionGen,
                sessionId = p.sessionId,
                done = p.done,
                total = p.total,
                selected = p.selected,
            )
        }

    private fun resetLiveProgressState(clearNotification: Boolean, expectedGen: Long? = null) {
        liveProgressSyncJob?.cancel()
        liveProgressSyncJob = null
        val prevStarted = maxOf(liveProgressStartedAt, lastLiveProgressRecord?.startedAtMs ?: 0L)
        if (prevStarted > lastLiveProgressEndedStartedAt) {
            lastLiveProgressEndedStartedAt = prevStarted
        }
        val hadActive = liveProgressSessionId != null ||
            lastLiveProgressRecord != null ||
            liveProgressStartedAt > 0L
        liveProgressSessionId = null
        liveProgressStartedAt = 0L
        lastLiveProgressRecord = null
        if (clearNotification && hadActive) {
            Notifier.clearLiveProgress(app, expectedGen = expectedGen)
        }
    }

    private fun syncLiveProgressNotification(
        force: Boolean = false,
        flushPendingCount: Boolean = false,
    ) {
        val state = _state.value
        val activeChat = state.chat?.takeIf { it.running }
        val activeRow = if (activeChat == null) state.sessions.firstOrNull { it.running } else null
        val activeId = activeChat?.sessionId ?: activeRow?.id
        val currentHostId = approvals.currentHostId().orEmpty()
        val currentGen = approvals.currentConnectionGen()
        if (activeId == null ||
            state.link != Link.Online ||
            !LiveTaskPolicy.isValidTaskKey(currentHostId, currentGen, activeId)
        ) {
            val finishedSid = if (activeId == null && state.link == Link.Online) liveProgressSessionId else null
            resetLiveProgressState(clearNotification = true, expectedGen = currentGen)
            if (!finishedSid.isNullOrBlank() && !foreground) {
                notifyTurnFinishedIfBackground(finishedSid)
            }
            return
        }

        val todos = activeChat?.projections?.todos.orEmpty()
        val doneCount = todos.count { it.status == "completed" }
        val totalCount = todos.size
        val (safeDone, safeTotal) = LiveTaskPolicy.normalizeCounts(doneCount, totalCount)
        val isSelected = activeChat != null && activeId == activeChat.sessionId
        val now = System.currentTimeMillis()
        val decision = LiveTaskPolicy.evaluateProgressSync(
            previous = lastLiveProgressRecord,
            hostId = currentHostId,
            connectionGen = currentGen,
            sessionId = activeId,
            selected = isSelected,
            done = safeDone,
            total = safeTotal,
            nowMs = now,
            force = force,
            flushPendingCount = flushPendingCount,
            lastEndedStartedAtMs = lastLiveProgressEndedStartedAt,
        )

        val startedAtMs = when (decision) {
            LiveProgressSyncDecision.Skip -> return
            is LiveProgressSyncDecision.Defer -> {
                if (liveProgressSyncJob?.isActive != true) {
                    val expectedHost = currentHostId
                    val expectedGen = currentGen
                    val expectedSession = activeId
                    val expectedStartedAt = liveProgressStartedAt
                    liveProgressSyncJob = viewModelScope.launch {
                        delay(decision.delayMs)
                        if (liveProgressSyncJob === coroutineContext[Job]) {
                            liveProgressSyncJob = null
                        }
                        if (_state.value.link != Link.Online ||
                            approvals.currentHostId() != expectedHost ||
                            approvals.currentConnectionGen() != expectedGen ||
                            liveProgressSessionId != expectedSession ||
                            liveProgressStartedAt != expectedStartedAt
                        ) {
                            return@launch
                        }
                        syncLiveProgressNotification(flushPendingCount = true)
                    }
                }
                return
            }
            is LiveProgressSyncDecision.PushNow -> {
                liveProgressSyncJob?.cancel()
                liveProgressSyncJob = null
                if (decision.resetTimer) {
                    val prevStarted = maxOf(liveProgressStartedAt, lastLiveProgressRecord?.startedAtMs ?: 0L)
                    if (prevStarted > lastLiveProgressEndedStartedAt) {
                        lastLiveProgressEndedStartedAt = prevStarted
                    }
                }
                decision.startedAtMs
            }
        }

        liveProgressSessionId = activeId
        liveProgressStartedAt = startedAtMs
        lastLiveProgressRecord = LiveProgressRecord(
            hostId = currentHostId,
            connectionGen = currentGen,
            sessionId = activeId,
            selected = isSelected,
            done = safeDone,
            total = safeTotal,
            startedAtMs = startedAtMs,
            lastPushMs = now,
        )

        val title = activeChat?.title ?: activeRow?.title ?: sessionTitle(activeId)
        val currentTodo = todos.firstOrNull { it.status == "in_progress" }?.content
        val rows = activeChat?.rows.orEmpty()
        val activeTool = rows.lastOrNull { it is ChatItem.Tool && !it.done } as? ChatItem.Tool
        val draft = rows.lastOrNull { it is ChatItem.Draft } as? ChatItem.Draft
        val detail = when {
            todos.isNotEmpty() && !currentTodo.isNullOrBlank() -> "进度 $doneCount/${todos.size} · $currentTodo"
            todos.isNotEmpty() -> "已完成 $doneCount/${todos.size} 项任务，继续执行中…"
            activeTool != null -> "正在调用工具：${activeTool.name}"
            draft != null && !draft.tool.isNullOrBlank() -> "正在调用工具：${draft.tool}"
            draft != null && draft.reasoning.isNotBlank() && draft.text.isBlank() -> "正在深度思考与规划…"
            draft != null && draft.text.isNotBlank() -> "正在生成回复：${draft.text.trim().takeLast(36)}"
            else -> "电脑端 AI 正在后台执行中…"
        }
        Notifier.updateLiveProgress(
            context = app,
            hostId = currentHostId,
            connectionGen = currentGen,
            sessionId = activeId,
            title = title,
            detail = detail,
            startedAtMs = startedAtMs,
            progressDone = safeDone,
            progressTotal = safeTotal,
            isSelectedActiveTask = isSelected,
        )
        syncWidget()
    }

    fun answerApproval(
        req: HostRequest.Approval,
        allow: Boolean,
        alwaysForSession: Boolean = false,
        expectedToken: ApprovalToken? = null,
    ) {
        val token = approvals.tokenFor(req.eventId)
        if (token == null || (expectedToken != null && token != expectedToken)) {
            toast("该审批已更新或已失效，请重新确认")
            return
        }
        when (
            val start = approvals.tryStartApproval(
                token = token,
                allow = allow,
                alwaysForSession = alwaysForSession,
                fromNotification = false,
                isKeyguardLocked = false,
            )
        ) {
            is StartApprovalResult.Started -> executeApproval(start.entry, fromNotification = false)
            is StartApprovalResult.Rejected -> {
                val msg = when (start.reason) {
                    ApprovalDecisionResult.ALREADY_IN_FLIGHT -> "正在提交审批，请稍候"
                    ApprovalDecisionResult.NO_ACTIVE_CONNECTION -> "与电脑的事件通道尚未就绪，请稍后再试"
                    else -> "该审批已失效或已处理"
                }
                toast(msg)
            }
        }
    }

    fun disableAutoApprove(sessionId: String) {
        syncApprovalState(approvals.disableAutoApprove(sessionId))
        toast("已恢复手动审批")
    }

    private fun refreshHostsForPendingTarget(targetHostId: String) = launchSafe(busy = true) {
        val hosts = repo.listHosts()
        mergePolledHosts(hosts)
        multiHostMonitor.onPollHosts(hosts, activeHostId = _state.value.host?.deviceId)
        val target = hosts.firstOrNull { it.deviceId == targetHostId }
        when {
            target == null -> {
                pendingOpenHostId = null
                pendingOpenSessionId = null
                pendingAttentionToken = null
                pendingAttentionFromCrossHost = false
                toast("未找到目标电脑，请刷新多机总控")
            }
            !target.online && repo.pinnedFingerprint(target.deviceId) == null -> {
                pendingOpenHostId = null
                pendingOpenSessionId = null
                pendingAttentionToken = null
                pendingAttentionFromCrossHost = false
                toast("「${target.name}」当前不在线")
            }
            else -> chooseHost(target)
        }
    }

    fun openHostFromNotification(
        hostId: String?,
        sessionId: String? = null,
        attentionToken: String? = null,
    ) {
        val targetHostId = hostId?.takeIf { it.isNotBlank() }
        val targetSessionId = sessionId?.takeIf { it.isNotBlank() }
        val targetToken = attentionToken?.takeIf { it.isNotBlank() }

        if (targetHostId == null) {
            if (targetSessionId != null) openSessionById(targetSessionId, null)
            return
        }
        if (_state.value.crossHostBanner?.hostId == targetHostId) {
            dismissCrossHostBanner()
        }
        Notifier.cancelCrossHostAlerts(app, targetHostId)

        val s = _state.value
        if (s.screen == Screen.Boot || s.account == null) {
            pendingOpenHostId = targetHostId
            pendingOpenSessionId = targetSessionId
            pendingAttentionToken = targetToken
            pendingAttentionFromCrossHost = true
            return
        }
        if (s.link == Link.Online && approvals.currentHostId() == targetHostId) {
            if (targetSessionId != null) {
                val row = s.sessions.firstOrNull { it.id == targetSessionId }
                    ?: SessionRow(targetSessionId, sessionTitle(targetSessionId), System.currentTimeMillis(), false, null, null)
                openChat(row)
            } else {
                val linkEpoch = approvals.currentLinkEpoch()
                viewModelScope.launch {
                    resolveAndOpenAttentionTarget(
                        hostId = targetHostId,
                        attentionToken = targetToken,
                        sessions = _state.value.sessions,
                        fallbackToList = true,
                        expectedLinkEpoch = linkEpoch,
                    )
                }
            }
            return
        }

        pendingOpenHostId = targetHostId
        pendingOpenSessionId = targetSessionId
        pendingAttentionToken = targetToken
        pendingAttentionFromCrossHost = true

        launchSafe(busy = true) {
            var target = _state.value.hosts.firstOrNull { it.deviceId == targetHostId }
            if (target == null || !target.online) {
                val refreshed = runCatching { repo.listHosts() }.getOrNull()
                if (refreshed != null) {
                    mergePolledHosts(refreshed)
                    multiHostMonitor.onPollHosts(refreshed, activeHostId = _state.value.host?.deviceId)
                        .filter { it.hostId != targetHostId }
                        .forEach(::dispatchCrossHostAlert)
                    target = refreshed.firstOrNull { it.deviceId == targetHostId }
                }
            }
            if (target == null) {
                pendingOpenHostId = null
                pendingOpenSessionId = null
                pendingAttentionToken = null
                pendingAttentionFromCrossHost = false
                toast("未找到目标电脑，请刷新多机总控")
                return@launchSafe
            }
            if (!target.online && repo.pinnedFingerprint(target.deviceId) == null) {
                pendingOpenHostId = null
                pendingOpenSessionId = null
                pendingAttentionToken = null
                pendingAttentionFromCrossHost = false
                toast("「${target.name}」当前不在线")
                return@launchSafe
            }
            chooseHost(target)
        }
    }

    private suspend fun resolveAndOpenAttentionTarget(
        hostId: String,
        attentionToken: String?,
        sessions: List<SessionRow>,
        fallbackToList: Boolean,
        expectedLinkEpoch: Long,
    ) {
        var resolvedSessionId: String? = null
        var ackItemId: String? = null

        if (!attentionToken.isNullOrBlank()) {
            val resolved = runCatching {
                repo.callRpc("attention.resolveToken", JSONObject().put("token", attentionToken)) as? JSONObject
            }.getOrNull()
            if (resolved?.optString("kind") == "session") {
                resolvedSessionId = resolved.optString("sessionId").takeIf { it.isNotBlank() }
                ackItemId = resolved.optString("itemId").takeIf { it.isNotBlank() }
            }
        }

        if (resolvedSessionId == null && fallbackToList) {
            val listed = runCatching {
                repo.callRpc("attention.list", JSONObject()) as? JSONObject
            }.getOrNull()
            val items = listed?.optJSONArray("items")
            if (items != null) {
                var bestRank = Int.MAX_VALUE
                var bestUpdatedAt = Long.MIN_VALUE
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val sid = item.optString("sessionId").takeIf { it.isNotBlank() } ?: continue
                    val status = item.optString("status")
                    val rank = when (status) {
                        "waiting_approval" -> 0
                        "waiting_question" -> 1
                        "failed_unread" -> 2
                        "completed_unread" -> 3
                        else -> continue
                    }
                    val updatedAt = item.optLong("updatedAt", 0L)
                    if (rank < bestRank || (rank == bestRank && updatedAt > bestUpdatedAt)) {
                        bestRank = rank
                        bestUpdatedAt = updatedAt
                        resolvedSessionId = sid
                        ackItemId = if (status == "failed_unread" || status == "completed_unread") {
                            item.optString("id").takeIf { it.isNotBlank() }
                        } else {
                            null
                        }
                    }
                }
            }
        }

        if (approvals.currentLinkEpoch() != expectedLinkEpoch) return

        val finalId = resolvedSessionId ?: repo.lastSession(hostId)
        if (!finalId.isNullOrBlank()) {
            val row = sessions.firstOrNull { it.id == finalId }
                ?: if (resolvedSessionId != null) {
                    SessionRow(finalId, sessionTitle(finalId), System.currentTimeMillis(), false, null, null)
                } else {
                    null
                }
            row?.let { openChat(it) }
        }
        val itemToAck = ackItemId
        if (!itemToAck.isNullOrBlank()) {
            viewModelScope.launch {
                runCatching {
                    repo.callRpc(
                        "attention.ackUnread",
                        JSONObject().put("itemIds", JSONArray().put(itemToAck)),
                    )
                }
            }
        }
    }

    fun openSessionById(sessionId: String, hostId: String? = null) {
        if (sessionId.isBlank()) return
        val s = _state.value
        val targetHostId = hostId?.takeIf { it.isNotBlank() }
        if (targetHostId != null && (s.link != Link.Online || approvals.currentHostId() != targetHostId)) {
            openHostFromNotification(hostId = targetHostId, sessionId = sessionId, attentionToken = null)
            return
        }
        if (s.link != Link.Online) {
            pendingOpenSessionId = sessionId
            pendingOpenHostId = targetHostId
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
        if (pendingShare.offer(text)) {
            if (_state.value.chat != null) {
                deliverPendingShare()
            } else {
                toast("分享的文字已暂存，进入会话后会放进输入框，不会自动发送")
            }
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
        respondNonApproval(req.eventId, api.answers(answers))

    fun declineQuestion(req: HostRequest.Ask) = respondNonApproval(req.eventId, api.declineQuestion())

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
                    if (!workspacePinsSyncedForLink) syncWorkspacePinsFromHostIfPossible()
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
                if (!workspacePinsSyncedForLink) syncWorkspacePinsFromHostIfPossible()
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

    fun newSession(workspaceId: String, preset: String?, sandboxMode: String? = null) = launchSafe(busy = true) {
        val id = api.createSession(workspaceId, preset)
        _state.value.host?.let { repo.rememberWorkspace(it.deviceId, workspaceId) }
        _state.update { it.copy(lastWorkspaceId = workspaceId) }
        val cwd = _state.value.workspaces.items.firstOrNull { it.id == workspaceId }?.path
        if (id.isNotEmpty()) {
            val applied = sessionSettings.applyInitialPermission(
                sessionId = id,
                explicitMode = sandboxMode,
                defaultFullAccess = _state.value.defaultFullAccess,
            )
            openChat(SessionRow(id, "新会话", System.currentTimeMillis(), false, cwd, preset))
            if (applied) {
                refreshProjections(id)
            }
        }
    }

    // ---- Home page: hand out new work without choosing anything first ----------

    private val pickedImages = LinkedHashMap<String, SnapshotStateList<PickedImage>>()

    /** Pictures picked but not sent yet, kept per conversation so leaving the page never drops them. */
    fun composerImages(key: String): SnapshotStateList<PickedImage> = Snapshot.withoutReadObservation {
        pickedImages.entries.removeAll { it.key != key && it.value.isEmpty() }
        while (pickedImages.size > MAX_PICTURE_DRAFTS) pickedImages.remove(pickedImages.keys.first { it != key })
        pickedImages.getOrPut(key) { mutableStateListOf() }
    }

    fun homeDraftKey(): String = "home:" + _state.value.host?.deviceId.orEmpty()

    private var homeDraftSent = false

    fun homeDraft(key: String): String {
        homeDraftSent = false
        return repo.draft(key)
    }

    /** The composer saves once more while it leaves the screen; a message that went out must not come back. */
    fun saveHomeDraft(key: String, text: String) = repo.saveDraft(key, if (homeDraftSent) "" else text)

    /**
     * Creates a conversation in [workspaceId] and sends the first message there. Always returns
     * false: the text stays in the box until the conversation really exists, so nothing is lost
     * when the computer cannot be reached.
     */
    fun startConversation(workspaceId: String?, text: String, images: List<ImageAttachment>): Boolean {
        val s = _state.value
        if (s.startingConversation) return false
        if (s.link != Link.Online) {
            toast("电脑没连上，内容先留在这里")
            return false
        }
        if (workspaceId == null || s.workspaces.items.none { it.id == workspaceId }) {
            toast("先选一个项目")
            return false
        }
        if (text.isBlank() && images.isEmpty()) return false
        val hostId = s.host?.deviceId
        val key = homeDraftKey()
        val pictures = pickedImages[key]
        _state.update { it.copy(startingConversation = true) }
        viewModelScope.launch {
            try {
                val id = api.createSession(workspaceId, null)
                check(id.isNotEmpty()) { "电脑没有返回新会话" }
                if (hostId != null) repo.rememberWorkspace(hostId, workspaceId)
                _state.update { it.copy(lastWorkspaceId = workspaceId) }
                val applied = sessionSettings.applyInitialPermission(
                    sessionId = id,
                    explicitMode = null,
                    defaultFullAccess = _state.value.defaultFullAccess,
                )
                homeDraftSent = true
                repo.saveDraft(key, "")
                pictures?.clear()
                val now = _state.value
                if (now.chat == null && now.host?.deviceId == hostId) {
                    val cwd = now.workspaces.items.firstOrNull { it.id == workspaceId }?.path
                    val title = text.trim().lineSequence().firstOrNull().orEmpty().take(24).ifBlank { "新会话" }
                    openChat(SessionRow(id, title, System.currentTimeMillis(), false, cwd, null))
                    if (applied) refreshProjections(id)
                    send(text, images, consumeStylusQuotes = false)
                } else {
                    // The person moved on to another conversation meanwhile; deliver without pulling them back.
                    api.prompt(id, text.trim(), images, emptyList(), steer = false, requestId = java.util.UUID.randomUUID().toString())
                    toast("新会话已建好，消息已发出")
                    loadSessions(silent = true, force = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                fail(e)
            } finally {
                _state.update { it.copy(startingConversation = false) }
            }
        }
        return false
    }

    /** Speech recorded on the home page becomes text in its input box. */
    fun transcribeForHome(wavBytes: ByteArray) {
        voiceTranscribeJob?.cancel()
        val job = viewModelScope.launch {
            _state.update { it.copy(transcribingVoice = true) }
            try {
                val text = transcribeAudioBytes(wavBytes)
                if (_state.value.chat != null) return@launch
                if (text.isBlank()) toast("没听清，请再说一遍") else insertIntoComposer(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (_state.value.chat == null) fail(e)
            } finally {
                if (voiceTranscribeJob == coroutineContext[Job]) {
                    voiceTranscribeJob = null
                    _state.update { it.copy(transcribingVoice = false) }
                }
            }
        }
        voiceTranscribeJob = job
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
        val oldStream = workspaceStream
        val pendingId = java.util.UUID.randomUUID().toString()
        workspaceStream = pendingId
        if (oldStream != null && oldStream != pendingId) {
            runCatching { repo.closeStream(oldStream) }
        }
        runCatching { repo.openStream("workspace/follow", JSONObject(), streamId = pendingId) }
            .onSuccess { streamId ->
                if (workspaceStream != pendingId) {
                    runCatching { repo.closeStream(streamId) }
                }
            }
            .onFailure {
                if (workspaceStream == pendingId) workspaceStream = null
                if (it is CancellationException) throw it
            }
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
        var nextPinned = emptyList<String>()
        var nextBottom = emptyList<String>()
        var hostId: String? = null
        _state.update { s ->
            nextPinned = s.workspaces.pinnedWorkspaces.filterNot { it == id }
            nextBottom = s.workspaces.bottomWorkspaces.filterNot { it == id }
            hostId = s.host?.deviceId
            s.copy(
                workspaces = s.workspaces.copy(
                    items = s.workspaces.items.filterNot { it.id == id },
                    pinnedWorkspaces = nextPinned,
                    bottomWorkspaces = nextBottom,
                ),
            )
        }
        hostId?.let { repo.saveWorkspacePinState(it, nextPinned, nextBottom) }
        toast("已移除工作区，电脑上的文件夹和会话都还在")
    }

    private fun parseWspinResponse(raw: String?): JSONObject? {
        if (raw.isNullOrBlank()) return null
        return runCatching { JSONObject(raw) }.getOrNull()?.takeIf { it.optBoolean("ok") }
    }

    private fun syncWorkspacePinsFromHostIfPossible(forceUpgrade: Boolean = false) {
        val s = _state.value
        if (s.link != Link.Online || !s.workspaces.loaded || workspacePinSyncInFlight) return
        if (workspacePinsSyncedForLink && !(forceUpgrade && !workspacePinsFullBaseline)) return
        val hostId = s.host?.deviceId ?: return
        val linkEpoch = approvals.currentLinkEpoch()
        workspacePinSyncInFlight = true
        viewModelScope.launch {
            try {
                // Tier 1: Native Muscle Link RPC or LAN direct bypass (reads pinned-workspaces.json directly, no sessionId needed).
                if (repo.supportsNativeBinaryTransfer() || repo.lanDirect.isActive) {
                    val direct = runCatching { api.workspacePinsStateDirect() }.getOrNull()
                    if (direct != null) {
                        val cur = _state.value
                        if (cur.host?.deviceId != hostId || approvals.currentLinkEpoch() != linkEpoch) return@launch
                        val validIds = cur.workspaces.items.map { it.id }.toSet()
                        val pinned = direct.optJSONArray("pinnedIds").strings().distinct().filter { it in validIds }
                        val pinnedSet = pinned.toSet()
                        val bottom = direct.optJSONArray("archivedIds").strings().distinct().filter { it in validIds && it !in pinnedSet }
                        repo.saveWorkspacePinState(hostId, pinned, bottom)
                        _state.update { st ->
                            if (st.host?.deviceId != hostId) st
                            else st.copy(
                                workspaces = st.workspaces.copy(
                                    items = WorkspacePinPlanner.orderWorkspaces(st.workspaces.items, pinned, bottom),
                                    pinnedWorkspaces = pinned,
                                    bottomWorkspaces = bottom,
                                ),
                            )
                        }
                        workspacePinsSyncedForLink = true
                        workspacePinsFullBaseline = true
                        return@launch
                    }
                }

                // If called only to upgrade a prior legacy sync upon LAN activation, don't repeat slash commands.
                if (forceUpgrade && workspacePinsSyncedForLink) return@launch

                // Tier 2: `/wspin state` requires a sessionId. Wait for sessions if still loading.
                val sid = _state.value.chat?.sessionId ?: _state.value.sessions.firstOrNull()?.id ?: return@launch
                if (wspinPluginSupported != false) {
                    val raw = runCatching { api.execute(sid, "/wspin state") }.getOrNull()
                    val json = parseWspinResponse(raw)
                    if (json != null) {
                        val cur = _state.value
                        if (cur.host?.deviceId != hostId || approvals.currentLinkEpoch() != linkEpoch) return@launch
                        wspinPluginSupported = true
                        val validIds = cur.workspaces.items.map { it.id }.toSet()
                        val pinned = json.optJSONArray("pinnedIds").strings().distinct().filter { it in validIds }
                        val pinnedSet = pinned.toSet()
                        val bottom = json.optJSONArray("archivedIds").strings().distinct().filter { it in validIds && it !in pinnedSet }
                        repo.saveWorkspacePinState(hostId, pinned, bottom)
                        _state.update { st ->
                            if (st.host?.deviceId != hostId) st
                            else st.copy(
                                workspaces = st.workspaces.copy(
                                    items = WorkspacePinPlanner.orderWorkspaces(st.workspaces.items, pinned, bottom),
                                    pinnedWorkspaces = pinned,
                                    bottomWorkspaces = bottom,
                                ),
                            )
                        }
                        workspacePinsSyncedForLink = true
                        workspacePinsFullBaseline = true
                        return@launch
                    } else {
                        wspinPluginSupported = false
                    }
                }

                // Tier 3: Restart-free fallback to legacy `/pin list` (reads pinnedIds; keeps valid cached bottomWorkspaces).
                val pinListRaw = runCatching { api.execute(sid, "/pin list") }.getOrNull()
                val cur = _state.value
                if (cur.host?.deviceId != hostId || approvals.currentLinkEpoch() != linkEpoch) return@launch
                val validIds = cur.workspaces.items.map { it.id }.toSet()
                val legacyPinned = WorkspacePinPlanner.parseLegacyPinListOutput(pinListRaw, cur.workspaces.items)
                if (legacyPinned != null) {
                    val pinned = legacyPinned.distinct().filter { it in validIds }
                    val pinnedSet = pinned.toSet()
                    val keptBottom = cur.workspaces.bottomWorkspaces.distinct().filter { it in validIds && it !in pinnedSet }
                    repo.saveWorkspacePinState(hostId, pinned, keptBottom)
                    _state.update { st ->
                        if (st.host?.deviceId != hostId) st
                        else st.copy(
                            workspaces = st.workspaces.copy(
                                items = WorkspacePinPlanner.orderWorkspaces(st.workspaces.items, pinned, keptBottom),
                                pinnedWorkspaces = pinned,
                                bottomWorkspaces = keptBottom,
                            ),
                        )
                    }
                    workspacePinsSyncedForLink = true
                    workspacePinsFullBaseline = false
                } else {
                    val filteredPinned = cur.workspaces.pinnedWorkspaces.distinct().filter { it in validIds }
                    val pinnedSet = filteredPinned.toSet()
                    val filteredBottom = cur.workspaces.bottomWorkspaces.distinct().filter { it in validIds && it !in pinnedSet }
                    if (filteredPinned != cur.workspaces.pinnedWorkspaces || filteredBottom != cur.workspaces.bottomWorkspaces) {
                        repo.saveWorkspacePinState(hostId, filteredPinned, filteredBottom)
                        _state.update { st ->
                            st.copy(
                                workspaces = st.workspaces.copy(
                                    pinnedWorkspaces = filteredPinned,
                                    bottomWorkspaces = filteredBottom,
                                ),
                            )
                        }
                    }
                    workspacePinsSyncedForLink = true
                    workspacePinsFullBaseline = false
                }
            } finally {
                workspacePinSyncInFlight = false
            }
        }
    }

    private fun reconcileWorkspaceOrderInBackground() {
        val s = _state.value
        if (s.link != Link.Online || !workspacePinsFullBaseline || wspinPluginSupported == true) return
        val pinned = s.workspaces.pinnedWorkspaces
        val bottom = s.workspaces.bottomWorkspaces
        if (pinned.isEmpty() && bottom.isEmpty()) return
        val moves = WorkspacePinPlanner.computeReconcileMoves(s.workspaces.items.map { it.id }, pinned, bottom)
        if (moves.isEmpty()) return
        viewModelScope.launch {
            var lastOrder: List<String> = emptyList()
            for (move in moves) {
                val res = runCatching { api.insertWorkspaceBefore(move.id, move.beforeId) }.getOrNull() ?: return@launch
                if (res.isNotEmpty()) lastOrder = res
            }
            if (lastOrder.isNotEmpty()) {
                _state.update { cur ->
                    val sorted = cur.workspaces.items.sortedBy {
                        val idx = lastOrder.indexOf(it.id)
                        if (idx < 0) Int.MAX_VALUE else idx
                    }
                    cur.copy(workspaces = cur.workspaces.copy(items = sorted))
                }
            }
        }
    }

    fun togglePinWorkspace(workspaceId: String) = workspaceOrderAction(workspaceId, "toggle")

    fun workspaceOrderAction(workspaceId: String, action: String) {
        val s = _state.value
        if (s.link != Link.Online) {
            toast("与电脑的连接已断开，请重连后再试")
            return
        }
        val prevWorkspaces = s.workspaces
        val hadFullBaseline = workspacePinsFullBaseline
        val currentOrder = prevWorkspaces.items.map { it.id }
        val plan = WorkspacePinPlanner.computeOperation(
            currentOrder = currentOrder,
            pinnedIds = prevWorkspaces.pinnedWorkspaces,
            bottomIds = prevWorkspaces.bottomWorkspaces,
            targetId = workspaceId,
            action = action,
        )
        if (!plan.ok) return

        val title = prevWorkspaces.items.firstOrNull { it.id == workspaceId }?.title ?: "工作区"
        val hostId = s.host?.deviceId

        // Optimistic local UI update + persistence for instant tap feedback.
        _state.update { cur ->
            val ordered = WorkspacePinPlanner.orderWorkspaces(cur.workspaces.items, plan.pinnedIds, plan.bottomIds)
            cur.copy(
                workspaces = cur.workspaces.copy(
                    items = ordered,
                    pinnedWorkspaces = plan.pinnedIds,
                    bottomWorkspaces = plan.bottomIds,
                ),
            )
        }
        hostId?.let { repo.saveWorkspacePinState(it, plan.pinnedIds, plan.bottomIds) }

        launchSafe {
            try {
                var synced = false
                // Tier 1: LAN direct bypass (writes pinned-workspaces.json atomically without needing desktop restart).
                if (repo.lanDirect.isActive) {
                    val direct = runCatching { api.workspacePinsActDirect(action, workspaceId) }.getOrNull()
                    if (direct != null) {
                        synced = true
                        workspacePinsSyncedForLink = true
                        workspacePinsFullBaseline = true
                        val validIds = prevWorkspaces.items.map { it.id }.toSet()
                        val serverPinned = direct.optJSONArray("pinnedIds").strings().distinct().filter { it in validIds }
                        val pinnedSet = serverPinned.toSet()
                        val serverBottom = direct.optJSONArray("archivedIds").strings().distinct().filter { it in validIds && it !in pinnedSet }
                        hostId?.let { repo.saveWorkspacePinState(it, serverPinned, serverBottom) }
                        _state.update { cur ->
                            cur.copy(
                                workspaces = cur.workspaces.copy(
                                    items = WorkspacePinPlanner.orderWorkspaces(cur.workspaces.items, serverPinned, serverBottom),
                                    pinnedWorkspaces = serverPinned,
                                    bottomWorkspaces = serverBottom,
                                ),
                            )
                        }
                        if (!direct.optBoolean("appliedOnHost", false)) {
                            val moves = if (serverPinned == plan.pinnedIds && serverBottom == plan.bottomIds) {
                                plan.moves
                            } else {
                                WorkspacePinPlanner.computeReconcileMoves(currentOrder, serverPinned, serverBottom)
                            }
                            var lastOrder: List<String> = emptyList()
                            for (move in moves) {
                                val res = api.insertWorkspaceBefore(move.id, move.beforeId)
                                if (res.isNotEmpty()) lastOrder = res
                            }
                            if (lastOrder.isNotEmpty()) {
                                _state.update { cur ->
                                    val sorted = cur.workspaces.items.sortedBy {
                                        val idx = lastOrder.indexOf(it.id)
                                        if (idx < 0) Int.MAX_VALUE else idx
                                    }
                                    cur.copy(workspaces = cur.workspaces.copy(items = sorted))
                                }
                            }
                        }
                    }
                }

                // Tier 2: `/wspin act` slash command when available.
                val sid = _state.value.chat?.sessionId ?: _state.value.sessions.firstOrNull()?.id
                if (!synced && wspinPluginSupported != false && sid != null) {
                    val raw = runCatching { api.execute(sid, "/wspin act $action $workspaceId") }.getOrNull()
                    val json = parseWspinResponse(raw)
                    if (json != null) {
                        wspinPluginSupported = true
                        workspacePinsSyncedForLink = true
                        workspacePinsFullBaseline = true
                        synced = true
                        val serverPinned = json.optJSONArray("pinnedIds").strings()
                        val serverBottom = json.optJSONArray("archivedIds").strings()
                        hostId?.let { repo.saveWorkspacePinState(it, serverPinned, serverBottom) }
                        _state.update { cur ->
                            cur.copy(
                                workspaces = cur.workspaces.copy(
                                    items = WorkspacePinPlanner.orderWorkspaces(cur.workspaces.items, serverPinned, serverBottom),
                                    pinnedWorkspaces = serverPinned,
                                    bottomWorkspaces = serverBottom,
                                ),
                            )
                        }
                        if (!json.optBoolean("appliedOnHost", true)) {
                            var lastOrder: List<String> = emptyList()
                            for (move in plan.moves) {
                                val res = api.insertWorkspaceBefore(move.id, move.beforeId)
                                if (res.isNotEmpty()) lastOrder = res
                            }
                            if (lastOrder.isNotEmpty()) {
                                _state.update { cur ->
                                    val sorted = cur.workspaces.items.sortedBy {
                                        val idx = lastOrder.indexOf(it.id)
                                        if (idx < 0) Int.MAX_VALUE else idx
                                    }
                                    cur.copy(workspaces = cur.workspaces.copy(items = sorted))
                                }
                            }
                        }
                    } else {
                        wspinPluginSupported = false
                    }
                }

                // Tier 3: Remote relay without `/wspin` — keep legacy `/pin` synced when possible and emit minimal single-target move if baseline is partial.
                if (!synced) {
                    val effectiveAction = when (action) {
                        "toggle" -> if (workspaceId in prevWorkspaces.pinnedWorkspaces) "unpin" else "pin"
                        "toggle-archive" -> if (workspaceId in prevWorkspaces.bottomWorkspaces) "unarchive" else "archive"
                        else -> action
                    }
                    val wsSid = prevWorkspaces.items.firstOrNull { it.id == workspaceId }?.sessionIds?.firstOrNull()
                    if (wsSid != null && effectiveAction in setOf("pin", "move-top", "unpin")) {
                        val legacyCmd = when (effectiveAction) {
                            "move-top" -> "/pin top"
                            "unpin" -> "/pin unpin"
                            else -> "/pin on"
                        }
                        runCatching { api.execute(wsSid, legacyCmd) }
                    }
                    val movesToApply = if (hadFullBaseline) {
                        plan.moves
                    } else {
                        WorkspacePinPlanner.computeSingleTargetFallbackMoves(
                            currentOrder = currentOrder,
                            knownPinnedIds = prevWorkspaces.pinnedWorkspaces,
                            targetId = workspaceId,
                            action = effectiveAction,
                        )
                    }
                    var lastOrder: List<String> = emptyList()
                    for (move in movesToApply) {
                        val res = api.insertWorkspaceBefore(move.id, move.beforeId)
                        if (res.isNotEmpty()) lastOrder = res
                    }
                    if (lastOrder.isNotEmpty()) {
                        _state.update { cur ->
                            val sorted = cur.workspaces.items.sortedBy {
                                val idx = lastOrder.indexOf(it.id)
                                if (idx < 0) Int.MAX_VALUE else idx
                            }
                            cur.copy(workspaces = cur.workspaces.copy(items = sorted))
                        }
                    }
                }
            } catch (t: Throwable) {
                hostId?.let { repo.saveWorkspacePinState(it, prevWorkspaces.pinnedWorkspaces, prevWorkspaces.bottomWorkspaces) }
                _state.update { cur ->
                    cur.copy(
                        workspaces = cur.workspaces.copy(
                            items = prevWorkspaces.items,
                            pinnedWorkspaces = prevWorkspaces.pinnedWorkspaces,
                            bottomWorkspaces = prevWorkspaces.bottomWorkspaces,
                        ),
                    )
                }
                throw t
            }

            val message = when {
                action == "move-top" -> "已将「$title」移到最顶"
                action == "move-bottom" -> "已将「$title」移到最底"
                action == "archive" || (action == "toggle-archive" && plan.bottom) -> "已置底「$title」"
                action == "unarchive" || (action == "toggle-archive" && !plan.bottom) -> "已取消置底「$title」"
                plan.pinned -> "已置顶「$title」"
                else -> "已取消置顶「$title」"
            }
            toast(message)
        }
    }

    fun archiveAllWorkspaceSessions(workspaceId: String) = launchSafe {
        val ws = _state.value.workspaces.items.firstOrNull { it.id == workspaceId }
        val title = ws?.title ?: "工作区"
        val wsSessionIds = ws?.sessionIds?.toSet().orEmpty()
        val (newlyArchived, allArchived) = api.archiveAllWorkspaceSessions(workspaceId)
        _state.update { s ->
            s.copy(
                workspaces = s.workspaces.copy(
                    archived = if (allArchived.isNotEmpty()) allArchived.toSet() else s.workspaces.archived + newlyArchived,
                ),
            )
        }
        val activeSid = _state.value.chat?.sessionId
        if (activeSid != null && (activeSid in newlyArchived || activeSid in allArchived || activeSid in wsSessionIds)) {
            closeChat()
        }
        toast(
            if (newlyArchived.isEmpty()) "「$title」下暂无可归档的活跃会话"
            else "已归档「$title」下的 ${newlyArchived.size} 个会话",
        )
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
        var isNew = false
        var shouldReconcile = false
        _state.update { s ->
            isNew = s.workspaces.items.none { it.id == ws.id }
            val rawItems = if (!isNew) s.workspaces.items else listOf(ws) + s.workspaces.items
            shouldReconcile = isNew && workspacePinsFullBaseline && (s.workspaces.pinnedWorkspaces.isNotEmpty() || s.workspaces.bottomWorkspaces.isNotEmpty()) && wspinPluginSupported != true
            val ordered = WorkspacePinPlanner.orderWorkspaces(rawItems, s.workspaces.pinnedWorkspaces, s.workspaces.bottomWorkspaces)
            s.copy(workspaces = s.workspaces.copy(items = ordered), lastWorkspaceId = ws.id, dir = null, dirBusy = false, dirSearchResults = emptyList(), dirSearching = false)
        }
        _state.value.host?.let { repo.rememberWorkspace(it.deviceId, ws.id) }
        if (shouldReconcile) reconcileWorkspaceOrderInBackground()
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
        if (_state.value.chat?.sessionId == row.id) return
        clearSessionTransientState()
        reconnectGuard.reset()
        engine.reset()
        _state.value.host?.let { repo.rememberSession(it.deviceId, row.id) }
        _state.update {
            it.copy(
                screen = Screen.Workspace,
                chat = ChatState(row.id, row.title, running = row.running),
                filesScopeSessionId = null,
                filesWorkspaceTitle = null,
                filesListing = null,
                filePreview = null,
                textPreview = null,
            )
        }
        startFollow(row.id)
        deliverPendingShare()
        // Defer secondary metadata RPCs briefly so session/follow snapshot gets priority on mobile links.
        viewModelScope.launch {
            delay(450)
            if (_state.value.chat?.sessionId != row.id) return@launch
            runCatching { api.commands(row.id) }.onSuccess { c ->
                updateChat(row.id) { it.copy(commands = c) }
                probeHostCapabilities(row.id, c)
            }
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
        _state.update {
            it.copy(
                chat = null,
                filesScopeSessionId = null,
                filesWorkspaceTitle = null,
                filesListing = null,
                filePreview = null,
                textPreview = null,
            )
        }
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
        val targetHostId = approvals.currentHostId()
        val token = loadEarlierGate.begin()
        updateChat(targetSid) { it.copy(loadingMore = true) }
        loadEarlierJob = viewModelScope.launch {
            try {
                val outcome = loadEarlierGate.runGuarded(token) {
                    api.historyPage(targetSid, throughSeq = throughSeq, beforeSeq = beforeSeq, maxMessages = 20)
                }
                val sameScope = isActiveSession(targetEpoch, targetSid) && approvals.currentHostId() == targetHostId
                when (outcome) {
                    is GuardedLoad.Success -> {
                        if (!sameScope) return@launch
                        try {
                            engine.prependPage(outcome.value.events, outcome.value.hasMore)
                        } catch (e: Exception) {
                            _state.update { it.copy(error = TextLocalization.localizeThrowable(e, "加载更早消息失败")) }
                            return@launch
                        }
                        publish()
                    }
                    is GuardedLoad.Failed -> {
                        if (!sameScope) return@launch
                        // Keep the history already shown and allow an immediate retry.
                        _state.update { it.copy(error = TextLocalization.localizeThrowable(outcome.error, "加载更早消息失败")) }
                    }
                    GuardedLoad.Stale -> Unit
                }
            } finally {
                // Success, failure or cancellation all release the flag, unless a newer request owns it.
                if (loadEarlierGate.isCurrent(token)) {
                    updateChat(targetSid) { it.copy(loadingMore = false) }
                }
            }
        }
    }

    fun getDraft(sessionId: String): String = repo.draft(sessionId)

    fun saveDraft(sessionId: String, text: String) {
        repo.saveDraft(sessionId, text)
        if (sessionId == _state.value.chat?.sessionId &&
            text.isBlank() &&
            remoteStagedDraftPending &&
            _state.value.pendingInsert == null &&
            (SystemClock.uptimeMillis() - lastRemoteStageMs > 600L)
        ) {
            remoteStagedDraftPending = false
            remoteAppendToStagedDraft = false
            refreshRemoteFocusState()
        }
    }

    fun insertIntoComposer(snippet: String) {
        val inflight = shareInFlight
        if (inflight != null && _state.value.pendingInsert == inflight) {
            // Do not overwrite a shared text the composer has not inserted yet; it follows afterwards.
            pendingShare.offer(inflight)
            shareInFlight = null
        }
        _state.update { it.copy(pendingInsert = snippet) }
    }

    fun consumeInsert() {
        shareInFlight = null
        _state.update { it.copy(pendingInsert = null) }
        deliverPendingShare()
    }

    /** Hands waiting shared text to the composer of the chat that is open, once, as a draft only. */
    private fun deliverPendingShare() {
        val s = _state.value
        if (s.chat == null || s.pendingInsert != null || !pendingShare.hasPending()) return
        val shared = pendingShare.take() ?: return
        shareInFlight = shared
        _state.update { it.copy(pendingInsert = shared) }
        toast("已把分享的文字放进输入框，确认后请手动发送")
    }

    fun consumeFailedSend(record: FailedSendRecord) =
        _state.update { it.copy(failedSends = FailedSendStore.remove(it.failedSends, record)) }

    private fun recordFailedSend(record: FailedSendRecord) {
        _state.update { it.copy(failedSends = FailedSendStore.add(it.failedSends, record)) }
    }

    fun notifyCopied(label: String = "已复制到剪贴板") = toast(label)

    // ---- Workspace files (active session or cross-workspace dashboard scope) --

    private fun activeFilesSessionId(): String? =
        _state.value.filesScopeSessionId ?: _state.value.chat?.sessionId

    fun openFilesForWorkspace(workspaceId: String) {
        val s = _state.value
        val ws = s.workspaces.items.firstOrNull { it.id == workspaceId } ?: return
        val wsSessionSet = ws.sessionIds.toSet()
        val scopeSid = s.chat?.sessionId?.takeIf { it in wsSessionSet }
            ?: s.sessions.filter { it.id in wsSessionSet }.maxByOrNull { it.updatedAt }?.id
            ?: ws.sessionIds.firstOrNull()
        if (scopeSid.isNullOrBlank()) {
            toast("「${ws.title}」下暂无会话，先新建会话即可浏览项目文件")
            return
        }
        _state.update {
            it.copy(
                filesScopeSessionId = scopeSid,
                filesWorkspaceTitle = ws.title,
                filesBusy = true,
                filesListing = WorkspaceListing("", emptyList(), false),
                filePreview = null,
                filePreviewBusy = false,
            )
        }
        launchSafe {
            val listing = api.listWorkspaceFiles(scopeSid, "", rootDir = ws.path.ifBlank { workspaceRootForSession(scopeSid) })
            _state.update { cur ->
                if (cur.filesScopeSessionId != scopeSid) cur
                else cur.copy(filesListing = listing, filesBusy = false)
            }
        }
    }

    private fun workspaceRootForSession(sessionId: String): String? {
        val s = _state.value
        s.workspaces.items.firstOrNull { sessionId in it.sessionIds }?.path?.takeIf { it.isNotBlank() }?.let { return it }
        s.sessions.firstOrNull { it.id == sessionId }?.cwd?.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    fun openWorkspaceFiles(path: String = "") {
        val sid = activeFilesSessionId() ?: return
        _state.update {
            it.copy(
                filesBusy = true,
                filesListing = it.filesListing ?: WorkspaceListing(path, emptyList(), false),
            )
        }
        launchSafe {
            val listing = api.listWorkspaceFiles(sid, path, rootDir = workspaceRootForSession(sid))
            _state.update { it.copy(filesListing = listing, filesBusy = false) }
        }
    }

    fun closeWorkspaceFiles() = _state.update {
        it.copy(
            filesScopeSessionId = null,
            filesWorkspaceTitle = null,
            filesListing = null,
            filesBusy = false,
            filePreview = null,
            filePreviewBusy = false,
        )
    }

    fun openWorkspaceFile(path: String) {
        val sid = activeFilesSessionId() ?: return
        // Only plain text uses the paged listing reader. Markdown uses the same action card as chat.
        if (fileKindOf(path) != FileKind.Text) {
            closeWorkspaceFiles()
            downloadAndOpen(path, scopeSessionId = sid)
            return
        }
        _state.update { it.copy(filePreviewBusy = true, filePreview = WorkspaceFileText(path, "", 1, 0, true, null)) }
        launchSafe {
            val text = api.readWorkspaceFile(sid, path, offset = 1, limit = 400, rootDir = workspaceRootForSession(sid))
            _state.update { it.copy(filePreview = text, filePreviewBusy = false) }
        }
    }

    fun closeOfficePreview() = _state.update { it.copy(officePreview = null) }

    // ---- Deep-link pairing, P2 Goals/Schedules/CoT/Office & Widget sync -----

    /** External pairing links are only accepted on the login page; while booting they wait for it. */
    fun handlePairingUri(raw: String) {
        val fallback = _state.value.server.ifBlank { repo.savedServer }
        val parsed = parsePairingInput(raw, fallbackServer = fallback)
        if (parsed == null) {
            if (_state.value.screen == Screen.Login && isMissingRelayServerPairing(raw)) {
                _state.update { it.copy(error = MISSING_RELAY_SERVER_MESSAGE) }
            }
            return
        }
        when (_state.value.screen) {
            Screen.Boot -> bootPairing = parsed
            Screen.Login -> acceptDeepLinkPairing(parsed)
            else -> toast("当前已登录，已忽略外部配对链接。如需导入，请先退出登录")
        }
    }

    private fun acceptDeepLinkPairing(parsed: PairingPayload) {
        when (val result = PairingTrustPolicy.importPayload(parsed)) {
            is PairingImportResult.Rejected -> _state.update { it.copy(error = result.message) }
            is PairingImportResult.Accepted -> {
                repo.setPairingHint(parsed.hostId, parsed.token, parsed.directEndpoints)
                _state.update {
                    it.copy(
                        pendingPairing = parsed.copy(fingerprint = result.expectation?.fingerprint),
                        pairingExpectation = result.expectation,
                        server = parsed.server,
                        trust = null,
                        trustChanged = false,
                    )
                }
                toast("已解析配对链接：${parsed.hostName ?: parsed.server}")
            }
        }
    }

    /** Pasted pairing text from the login page. Re-importing replaces any earlier expectation. */
    fun importPairingFromUi(payload: PairingPayload): PairingImportResult {
        if (_state.value.screen != Screen.Login) {
            return PairingImportResult.Rejected("当前不在登录页，无法导入配对信息")
        }
        val result = PairingTrustPolicy.importPayload(payload)
        if (result is PairingImportResult.Accepted) {
            repo.setPairingHint(payload.hostId, payload.token, payload.directEndpoints)
            _state.update { it.copy(pairingExpectation = result.expectation, trust = null, trustChanged = false) }
        }
        return result
    }

    fun consumePendingPairing() = _state.update { it.copy(pendingPairing = null) }

    fun clearPairingExpectation() {
        if (_state.value.pairingExpectation == null) return
        _state.update { it.copy(pairingExpectation = null) }
        toast("已取消配对指纹校验，连接新电脑时请手动核对指纹")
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
        val sid = activeFilesSessionId() ?: findSessionCoveringPath(path, "") ?: remoteScreenSessionId() ?: return null
        val first = runCatching { api.renderOfficeToPdf(sid, path) }.getOrNull()
        if (first != null && first.isNotEmpty()) return first
        val altSid = findSessionCoveringPath(path, sid) ?: return null
        return runCatching { api.renderOfficeToPdf(altSid, path) }.getOrNull()
    }

    private fun probeHostCapabilities(
        sessionId: String,
        commands: List<SlashCommand>,
        force: Boolean = false,
    ) {
        val current = _state.value.hostCapabilities
        val incomingHasHostOps = commands.any {
            it.name.trim().removePrefix("/").lowercase() in setOf("dsh-host", "screen-off", "screen-on")
        }
        if (!force && current.probed && (current.hasHostOps || !incomingHasHostOps)) return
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

    private fun syncWidget(clearSnapshot: Boolean = false) {
        val s = _state.value
        val host = s.host
        if (clearSnapshot ||
            host == null ||
            s.screen == Screen.Login ||
            (s.screen == Screen.Hosts && s.link == Link.Offline)
        ) {
            MuscleWidgetProvider.updateState(
                context = app,
                hostName = "",
                online = false,
                statusText = "",
                runningCount = 0,
                pendingApprovals = 0,
                approvalSyncing = false,
                clearSnapshot = true,
            )
            return
        }
        val hostName = host.name
        val online = s.link == Link.Online
        val snap = approvals.snapshot()
        val approvalSyncing = online && (approvalStreamSyncing || !snap.linkOnline || snap.clientId.isNullOrBlank())
        val runningCount = if (online && !approvalSyncing) {
            s.sessions.count { it.running }.coerceAtLeast(if (s.chat?.running == true) 1 else 0)
        } else {
            0
        }
        val pendingApprovals = if (online && !approvalSyncing) {
            snap.requests.count { it is HostRequest.Approval }
        } else {
            0
        }
        val statusText = if (approvalSyncing) {
            "正在同步，请稍候"
        } else {
            QuickApprovalPolicy.buildWidgetStatusText(
                online = online,
                runningCount = runningCount,
                pendingApprovals = pendingApprovals,
            )
        }
        MuscleWidgetProvider.updateState(
            context = app,
            hostName = hostName,
            online = online,
            statusText = statusText,
            runningCount = runningCount,
            pendingApprovals = pendingApprovals,
            approvalSyncing = approvalSyncing,
            clearSnapshot = false,
        )
    }

    fun cancelDownload() {
        val job = synchronized(downloadCommitLock) {
            downloadEpochSeq.incrementAndGet()
            activeDownloadIsWorkspace = false
            activeWorkspaceDownloadKey = null
            downloadJob.also { downloadJob = null }
        }
        _state.update { it.copy(download = null, updateVerifying = false) }
        if (job != null) {
            job.cancel()
            toast("已取消下载")
        }
    }

    /** Finds a session whose workspace directory contains [targetPath] for cross-workspace file access. */
    private fun findSessionCoveringPath(targetPath: String, excludeSid: String): String? {
        return _state.value.sessions
            .filter { it.id != excludeSid && !it.cwd.isNullOrBlank() }
            .filter { row -> WorkspacePathMatcher.pathContains(row.cwd!!, targetPath) }
            .maxByOrNull { WorkspacePathMatcher.normalizedBaseLength(it.cwd!!) }
            ?.id
    }

    private fun isDownloadCurrent(epoch: Long, hostId: String?, linkEpoch: Long): Boolean =
        downloadEpochSeq.get() == epoch &&
            approvals.currentHostId() == hostId &&
            approvals.currentLinkEpoch() == linkEpoch

    /**
     * Pulls any file from the connected computer via [WorkspaceDownloadCoordinator]: prefers verified
     * same-WiFi LAN direct HTTP streaming when available, and falls back to bounded 4-way concurrent
     * chunks with strict completeness verification and same-directory atomic replacement.
     */
    fun downloadAndOpen(
        rawPath: String,
        asTheme: Boolean = false,
        external: Boolean = false,
        postAction: DownloadPostAction = DownloadPostAction.Default,
        scopeSessionId: String? = null,
    ) {
        val clean = WorkspacePathMatcher.normalizeDownloadPath(rawPath) { raw ->
            ChatImageRefs.percentDecode(raw) ?: runCatching { Uri.decode(raw) }.getOrDefault(raw)
        }
        if (clean.isBlank()) return
        val currentSid = scopeSessionId
            ?: activeFilesSessionId()
            ?: findSessionCoveringPath(clean, "")
            ?: if (isVideoPath(clean)) (_state.value.sessions.firstOrNull()?.id ?: "") else return
        val matchFilesScope = scopeSessionId != null || _state.value.chat == null
        val startSessionEpoch = activeSessionEpoch
        val startHostId = approvals.currentHostId()
        val startLinkEpoch = approvals.currentLinkEpoch()
        val fileName = clean.substringAfterLast('/').substringAfterLast('\\').ifBlank { "download.bin" }
        if (postAction == DownloadPostAction.Default && !asTheme && !external && isOfficePath(clean)) {
            _state.update { it.copy(officePreview = fileName to clean) }
            return
        }

        val requestKey = ActiveWorkspaceDownloadKey(
            path = clean,
            postAction = postAction,
            asTheme = asTheme,
            external = external,
        )
        // Ignore accidental double-tap on the exact same in-flight download; switch cleanly otherwise.
        val myEpoch = synchronized(downloadCommitLock) {
            if (downloadJob?.isActive == true && activeDownloadIsWorkspace && activeWorkspaceDownloadKey == requestKey) {
                return
            }
            activeDownloadIsWorkspace = true
            activeWorkspaceDownloadKey = requestKey
            val next = downloadEpochSeq.incrementAndGet()
            activeWorkspaceDownloadEpoch = next
            activeWorkspaceDownloadHostId = startHostId
            activeWorkspaceDownloadLinkEpoch = startLinkEpoch
            next
        }
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            val baseDir = File(app.cacheDir, "downloads").apply { mkdirs() }
            val safeName = WorkspaceDownloadPaths.sanitizeFileName(fileName)
            val isoKey = WorkspaceDownloadPaths.isolationKey(startHostId, currentSid, clean)
            val targetDir = File(baseDir, isoKey).apply { mkdirs() }
            val dest = File(targetDir, safeName)
            val tmp = File(targetDir, "$safeName.$myEpoch.${System.nanoTime()}.part")
            val startedAt = System.currentTimeMillis()
            val initialDirect = DownloadRouteFormatter.isDirectTransportRoute(repo.activeTransportRoute())
            val initialRoute = if (initialDirect) DownloadRoute.LanDirectOpening else DownloadRoute.Probing
            _state.update { s ->
                if (isDownloadCurrent(myEpoch, startHostId, startLinkEpoch)) {
                    s.copy(
                        download = FileDownload(fileName, 0L, null, 0L, lanDirect = initialDirect, route = initialRoute),
                        updateVerifying = false,
                    )
                } else {
                    s
                }
            }
            if (lanCoordinator.isWifi && !lanCoordinator.isActive) {
                lanCoordinator.maybeUpgrade()
            }
            try {
                withContext(Dispatchers.IO) {
                    workspaceDownloader.downloadToDestination(
                        hostId = startHostId,
                        sessionId = currentSid,
                        cleanPath = clean,
                        fileName = fileName,
                        tmpFile = tmp,
                        destFile = dest,
                        cacheBaseDir = baseDir,
                        startedAtMs = startedAt,
                        isCurrent = { isDownloadCurrent(myEpoch, startHostId, startLinkEpoch) },
                        onProgress = { dl ->
                            _state.update { s ->
                                if (isDownloadCurrent(myEpoch, startHostId, startLinkEpoch)) {
                                    s.copy(download = dl)
                                } else {
                                    s
                                }
                            }
                        },
                    )
                }

                coroutineContext.ensureActive()
                if (!isDownloadCurrent(myEpoch, startHostId, startLinkEpoch)) return@launch
                _state.update { s ->
                    if (isDownloadCurrent(myEpoch, startHostId, startLinkEpoch)) {
                        s.copy(download = null)
                    } else {
                        s
                    }
                }
                val targetStillActive = if (matchFilesScope) startSessionEpoch == activeSessionEpoch else isActiveSession(startSessionEpoch, currentSid)
                if (!targetStillActive) return@launch
                when {
                    postAction == DownloadPostAction.QQ -> shareLocalFileToQQ(dest)
                    postAction == DownloadPostAction.WeChat -> shareLocalFileToWeChat(dest)
                    postAction == DownloadPostAction.Share -> shareLocalFile(dest)
                    postAction == DownloadPostAction.External -> openLocalFile(dest)
                    asTheme -> importThemePack(Uri.fromFile(dest))
                    isImagePath(dest.name) || isSvgPath(dest.name) -> _state.update { it.copy(imagePreview = ImagePreview(dest, fileName, remotePath = clean)) }
                    isVideoPath(dest.name) -> _state.update { it.copy(videoPreview = VideoPreview(dest, fileName, remotePath = clean)) }
                    isAudioPath(dest.name) -> _state.update { it.copy(audioPreview = AudioPreview(dest, fileName)) }
                    isPdfPath(dest.name) -> _state.update { it.copy(pdfPreview = PdfPreview(dest, fileName, remotePath = clean)) }
                    dest.name.lowercase().endsWith(".apk") -> installApkFile(dest)
                    !external && opensInTextReader(dest.name, dest.length()) -> {
                        val full = withContext(Dispatchers.IO) { dest.readText(Charsets.UTF_8) }
                        val page = localTextPage(clean, full, dest.length(), INLINE_TEXT_PAGE_LINES)
                        _state.update { s ->
                            val stillActive = if (matchFilesScope) startSessionEpoch == activeSessionEpoch else isActiveSession(startSessionEpoch, currentSid)
                            if (isDownloadCurrent(myEpoch, startHostId, startLinkEpoch) && stillActive) {
                                s.copy(textPreview = TextPreview(dest, full, page))
                            } else {
                                s
                            }
                        }
                    }
                    external -> openLocalFile(dest)
                    else -> _state.update { it.copy(fileActionPreview = FileActionPreview(dest, fileName, clean)) }
                }
            } catch (_: CancellationException) {
                // User cancelled, host switched, or superseded by a newer download; keep old file intact.
            } catch (e: Throwable) {
                if (downloadEpochSeq.get() == myEpoch) {
                    fail(e)
                }
            } finally {
                if (tmp.exists()) runCatching { tmp.delete() }
                synchronized(downloadCommitLock) {
                    if (downloadEpochSeq.get() == myEpoch && downloadJob == coroutineContext[Job]) {
                        downloadJob = null
                        activeDownloadIsWorkspace = false
                        activeWorkspaceDownloadKey = null
                        _state.update { s ->
                            if (downloadEpochSeq.get() == myEpoch) s.copy(download = null) else s
                        }
                    }
                }
            }
        }
    }

    private fun installApkFile(file: File) {
        // Android 12+ / OriginOS 防劫持机制：悬浮语音球显示时会屏蔽系统安装器与「允许安装未知应用」开关点击，唤起前先瞬时撤下
        com.bslab.dshmuscle.phone.PhoneControlBridge.setOverlaySuppressedForInstaller(true)
        if (Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = file
            toast("请开启「允许安装未知应用」，返回后将自动安装")
            runCatching {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${app.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(permIntent)
            }.onFailure {
                com.bslab.dshmuscle.phone.PhoneControlBridge.setOverlaySuppressedForInstaller(false)
                fail(it)
            }
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(intent)
        }.onFailure {
            com.bslab.dshmuscle.phone.PhoneControlBridge.setOverlaySuppressedForInstaller(false)
            fail(it)
        }
    }

    /** Inline chat previews: decoded images cached per computer + session + path. */
    val chatImages = ChatImageLoader(File(app.cacheDir, "chat-images"))

    fun chatImageSource(hostId: String, sessionId: String): ChatImageSource =
        ChatImageSource(
            hostId = hostId,
            sessionId = sessionId,
            loader = chatImages,
            chunkSize = WorkspaceDownloadEngine.DEFAULT_CHUNK_SIZE,
            onOpen = { path -> openChatImage(hostId, sessionId, path) },
            downloadNative = { path, tempFile ->
                downloadChatImageNative(hostId, sessionId, path, tempFile)
            },
            readChunk = { path, offset, length ->
                readChatImageChunk(hostId, sessionId, path, offset, length)
            },
        )

    private suspend fun downloadChatImageNative(
        hostId: String,
        sessionId: String,
        path: String,
        tempFile: File,
    ): NativeChatImageMeta? {
        val s = _state.value
        if (s.link != Link.Online || approvals.currentHostId() != hostId) {
            throw ChatImageException(ChatImageErrorKind.Network, "电脑未连接")
        }
        if (s.chat?.sessionId != sessionId) {
            throw ChatImageException(ChatImageErrorKind.Network, "会话已切换")
        }
        if (!repo.supportsNativeBinaryTransfer()) return null
        val cleanPath = ChatImageFetcher.normalizeNativeAbsolutePath(path) ?: return null
        val summary = repo.downloadBlobToFile(cleanPath, tempFile, 0L) { _, _ -> }
        return NativeChatImageMeta(
            totalBytes = summary.totalBytes.toLong(),
            mtimeMs = summary.mtimeMs.toLong(),
        )
    }

    private fun isChatImageScope(hostId: String, sessionId: String, epoch: Long): Boolean {
        val s = _state.value
        return activeSessionEpoch == epoch && s.host?.deviceId == hostId && s.chat?.sessionId == sessionId
    }

    private var chatImageOpenJob: Job? = null

    /**
     * Tap on an inline preview: reuse the cached original bytes in the built-in viewer (works
     * offline); only on a cache miss fall back to the regular manual download. The copy lives in
     * its own downloads/chat-preview subtree (per session), never over a manual download.
     */
    private fun openChatImage(hostId: String, sessionId: String, path: String) {
        val epoch = activeSessionEpoch
        if (!isChatImageScope(hostId, sessionId, epoch)) return
        chatImageOpenJob?.cancel()
        chatImageOpenJob = viewModelScope.launch {
            val opened = withContext(Dispatchers.IO) {
                val name = path.substringAfterLast('/').substringAfterLast('\\').ifBlank { "image.png" }
                val baseDir = File(File(app.cacheDir, "downloads"), "chat-preview")
                val dir = File(baseDir, WorkspaceDownloadPaths.isolationKey(hostId, sessionId, "preview:" + path))
                val dest = File(dir, WorkspaceDownloadPaths.sanitizeFileName(name))
                val tmp = File(dir, "${dest.name}.${System.nanoTime()}.part")
                try {
                    dir.mkdirs()
                    if (!chatImages.copyCachedTo(ChatImageKey(hostId, sessionId, path), tmp)) return@withContext null
                    ensureActive()
                    if (!isChatImageScope(hostId, sessionId, epoch)) return@withContext null
                    WorkspaceDownloadEngine.commitTempFileAtomically(tmp, dest)
                    WorkspaceDownloadCoordinator.pruneDownloadCache(baseDir, keep = dest)
                    dest to name
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                } finally {
                    if (tmp.exists()) runCatching { tmp.delete() }
                }
            }
            if (!isChatImageScope(hostId, sessionId, epoch)) return@launch
            if (opened != null) {
                _state.update { it.copy(imagePreview = ImagePreview(opened.first, opened.second, remotePath = path)) }
            } else {
                downloadAndOpen(ChatImageRefs.openTarget(path))
            }
        }
    }

    /**
     * Bounded read of a workspace image for an inline preview. Only valid while the same computer
     * and session are active; it never touches download state or local files.
     */
    private suspend fun readChatImageChunk(
        hostId: String,
        sessionId: String,
        path: String,
        offset: Long,
        length: Int,
    ): WorkspaceBytesChunk {
        val s = _state.value
        if (s.link != Link.Online || approvals.currentHostId() != hostId) {
            throw ChatImageException(ChatImageErrorKind.Network, "电脑未连接")
        }
        if (s.chat?.sessionId != sessionId) {
            throw ChatImageException(ChatImageErrorKind.Network, "会话已切换")
        }
        fun failure(e: PocketFailure): ChatImageException = ChatImageException(
            ChatImageFetcher.classifyRpcFailure(e.code, e.message),
            e.message ?: e.code,
            e,
        )
        return try {
            api.readWorkspaceBytes(sessionId, path, offset, length, rootDir = workspaceRootForSession(sessionId))
        } catch (e: PocketFailure) {
            // Automatic previews never borrow another session's permissions.
            throw failure(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ChatImageException) {
            throw e
        } catch (e: Throwable) {
            throw ChatImageException(ChatImageErrorKind.Network, e.message ?: "读取失败", e)
        }
    }

    fun closeImagePreview() = _state.update { it.copy(imagePreview = null) }

    fun closeVideoPreview() = _state.update { it.copy(videoPreview = null) }

    fun closeAudioPreview() = _state.update { it.copy(audioPreview = null) }

    fun closePdfPreview() = _state.update { it.copy(pdfPreview = null) }

    fun openMarkdownReader(item: FileActionPreview) {
        if (!isMarkdownPath(item.name) || _state.value.fileActionPreview !== item) return
        val sid = _state.value.chat?.sessionId ?: return
        val epoch = activeSessionEpoch
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val length = item.file.length()
                    if (length > INLINE_TEXT_MAX_BYTES) return@withContext null
                    val full = item.file.readText(Charsets.UTF_8)
                    TextPreview(item.file, full, localTextPage(item.path, full, length, INLINE_TEXT_PAGE_LINES))
                }
            }
            if (!isActiveSession(epoch, sid) || _state.value.fileActionPreview !== item) return@launch
            val preview = result.getOrElse {
                if (it !is CancellationException) fail(it)
                return@launch
            }
            if (preview == null) {
                toast("超过 2 MB 的文档请用其他应用打开")
            } else {
                _state.update { it.copy(fileActionPreview = null, textPreview = preview) }
            }
        }
    }

    fun closeFileActionPreview() = _state.update { it.copy(fileActionPreview = null) }

    fun closeTextPreview() = _state.update { it.copy(textPreview = null) }

    fun loadMoreTextPreview() = _state.update { s ->
        val cur = s.textPreview ?: return@update s
        val next = localTextPage(cur.page.path, cur.fullText, cur.file.length(), cur.page.lines + INLINE_TEXT_PAGE_LINES)
        s.copy(textPreview = cur.copy(page = next))
    }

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
                clipData = ClipData.newRawUri(file.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(intent, "分享 ${file.name}").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(chooser)
        }.onFailure { fail(it) }
    }

    fun shareLocalFileToWeChat(file: File) {
        val uri = runCatching {
            FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
        }.onFailure { fail(it) }.getOrNull() ?: return
        val mime = guessMimeType(file.name)
        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val directWeChat = Intent(baseIntent).apply {
            setClassName("com.tencent.mm", "com.tencent.mm.ui.tools.ShareImgUI")
        }
        if (runCatching { app.startActivity(directWeChat) }.isSuccess) return
        val pkgWeChat = Intent(baseIntent).apply {
            setPackage("com.tencent.mm")
        }
        if (runCatching { app.startActivity(pkgWeChat) }.isSuccess) return
        toast("未检测到微信或无法直达，已打开系统分享")
        shareLocalFile(file)
    }

    fun shareLocalFileToQQ(file: File) {
        val uri = runCatching {
            FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
        }.onFailure { fail(it) }.getOrNull() ?: return
        val mime = guessMimeType(file.name)
        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val directQQ = Intent(baseIntent).apply {
            setClassName("com.tencent.mobileqq", "com.tencent.mobileqq.activity.JumpActivity")
        }
        if (runCatching { app.startActivity(directQQ) }.isSuccess) return
        val pkgQQ = Intent(baseIntent).apply {
            setPackage("com.tencent.mobileqq")
        }
        if (runCatching { app.startActivity(pkgQQ) }.isSuccess) return
        toast("未检测到 QQ 或无法直达，已打开系统分享")
        shareLocalFile(file)
    }

    fun loadMoreFileLines() {
        val sid = activeFilesSessionId() ?: return
        val cur = _state.value.filePreview ?: return
        if (cur.eof || _state.value.filePreviewBusy) return
        val nextOffset = cur.offset + cur.lines
        _state.update { it.copy(filePreviewBusy = true) }
        launchSafe {
            val next = api.readWorkspaceFile(
                sid,
                cur.path,
                offset = nextOffset,
                limit = 400,
                rootDir = workspaceRootForSession(sid),
            )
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
                loadError = null,
                hasMore = engine.hasMore,
                projections = engine.projections,
                title = engine.projections.title ?: it.title,
            )
        }
        updateLatestReply(id)
        syncKeepAwake()
        syncLiveProgressNotification(force = !engine.running)
    }

    private fun updateLatestReply(sessionId: String) {
        val chat = _state.value.chat?.takeIf { it.sessionId == sessionId } ?: return
        val current = _state.value.latestReplies
        if (chat.running) {
            if (sessionId in current) _state.update { it.copy(latestReplies = it.latestReplies - sessionId) }
            return
        }
        val last = chat.rows.lastOrNull { it is ChatItem.Assistant || it is ChatItem.User || it is ChatItem.Draft }
        val text = (last as? ChatItem.Assistant)?.takeIf { !chat.loading && !it.interrupted }?.text
        if (text.isNullOrBlank()) {
            if (sessionId in current) _state.update { it.copy(latestReplies = it.latestReplies - sessionId) }
        } else if (current[sessionId] != text) {
            _state.update { s ->
                val next = LinkedHashMap(s.latestReplies)
                next.remove(sessionId)
                next[sessionId] = text
                while (next.size > 30) next.remove(next.keys.first())
                s.copy(latestReplies = next)
            }
        }
    }

    // ---- Command center ("待我拍板") ---------------------------------------

    fun openCommandCenter() {
        _state.update { it.copy(showCommandCenter = true) }
        loadSessions(silent = true)
    }

    fun closeCommandCenter() = _state.update { it.copy(showCommandCenter = false) }

    fun jumpToThreadFromCommandCenter(sessionId: String) {
        closeCommandCenter()
        openSessionById(sessionId, _state.value.host?.deviceId)
    }

    // ---- Offline outbox (weak-network reservoir) ---------------------------

    private fun persistOutbox() {
        viewModelScope.launch(Dispatchers.IO) {
            synchronized(outboxPersistLock) { outboxFile.save(_state.value.outbox) }
        }
    }

    /** Withdraws one waiting message; it has not been sent, so nothing else is needed. */
    fun cancelOutboxEntry(id: String) {
        _state.update { it.copy(outbox = OfflineOutboxStore.remove(it.outbox, id)) }
        persistOutbox()
    }

    /**
     * Holds a message that was typed while the link is plainly down. Only called when nothing was
     * ever sent, so it can never duplicate a delivery.
     */
    private fun queueOffline(sessionId: String, text: String, images: List<ImageAttachment>, steer: Boolean): Boolean {
        val s = _state.value
        val hostId = s.host?.deviceId
        if (hostId.isNullOrBlank() || s.link == Link.Online) return false
        if (s.uploadingFile || activeUploadCount > 0 || s.stagedFiles.isNotEmpty()) {
            toast("附件需要在线上传，离线时不能暂存，请恢复连接后再发送")
            return false
        }
        val body = text.trim()
        if (body.startsWith("/") && images.isEmpty()) {
            toast("与电脑的连接已断开，命令需要在线执行，输入内容已保留")
            return false
        }
        val entry = OutboxEntry(
            id = java.util.UUID.randomUUID().toString(),
            hostId = hostId,
            sessionId = sessionId,
            text = body,
            images = images,
            steer = steer,
            createdAtMs = System.currentTimeMillis(),
        )
        val result = OfflineOutboxStore.enqueue(s.outbox, entry)
        result.rejected?.let { reason ->
            toast(
                when (reason) {
                    OutboxReject.FULL -> "弱网蓄水池已满（最多 ${OfflineOutboxStore.MAX_ENTRIES} 条），请恢复连接后再发送"
                    OutboxReject.TOO_MANY_IMAGES, OutboxReject.IMAGES_TOO_LARGE -> "图片太多或太大，离线时无法暂存，请恢复连接后再发送"
                    OutboxReject.EMPTY -> "没有可暂存的内容"
                },
            )
            return false
        }
        _state.update { it.copy(outbox = result.entries) }
        persistOutbox()
        toast("已暂存，恢复网络后自动发送")
        return true
    }

    /**
     * Sends waiting messages of the current computer one by one, oldest first. Each entry leaves the
     * persisted queue BEFORE its request goes out, so a crash or timeout can never send it twice.
     * The first failure stops the run and hands that message to [FailedSendStore].
     */
    private fun flushOutbox() {
        if (outboxFlushJob?.isActive == true) return
        outboxFlushJob = viewModelScope.launch {
            while (true) {
                val s = _state.value
                val hostId = s.host?.deviceId
                if (s.link != Link.Online || hostId.isNullOrBlank()) return@launch
                val entry = OfflineOutboxStore.next(s.outbox, hostId) ?: return@launch
                val epoch = accountEpoch
                _state.update { it.copy(outbox = OfflineOutboxStore.remove(it.outbox, entry.id)) }
                persistOutbox()
                val running = s.sessions.firstOrNull { it.id == entry.sessionId }?.running == true ||
                    (s.chat?.sessionId == entry.sessionId && s.chat.running)
                val result = runCatching {
                    api.prompt(
                        entry.sessionId,
                        entry.text,
                        entry.images,
                        emptyList(),
                        steer = entry.steer && running,
                        requestId = java.util.UUID.randomUUID().toString(),
                    )
                }
                val err = result.exceptionOrNull() ?: continue
                if (err !is CancellationException && epoch != accountEpoch) return@launch
                recordFailedSend(
                    FailedSendRecord(
                        hostId = entry.hostId,
                        sessionId = entry.sessionId,
                        text = entry.text,
                        cursor = entry.text.length,
                        images = entry.images,
                        steer = entry.steer,
                        outcomeUnknown = err is CancellationException ||
                            SendFailureClassifier.isOutcomeUnknown((err as? PocketFailure)?.code),
                        revision = ++failedSendSeq,
                    ),
                )
                if (err is CancellationException) throw err
                toast("暂存消息发送中断，已停止自动发送，请回到该会话核对原文")
                return@launch
            }
        }
    }

    /**
     * Returns true only when the message was accepted for delivery; the composer clears itself
     * only then. A failed delivery is kept as an editable [FailedSendRecord] and never resent.
     */
    fun send(
        text: String,
        images: List<ImageAttachment>,
        steer: Boolean = false,
        cursor: Int = -1,
        consumeStylusQuotes: Boolean = true,
    ): Boolean {
        val chat = _state.value.chat ?: return false
        if (_state.value.link != Link.Online) {
            if (queueOffline(chat.sessionId, text, images, steer)) return true
            if (_state.value.toast == null) toast("与电脑的连接已断开，请重连后再发送，输入内容已保留")
            return false
        }
        if (_state.value.uploadingFile || activeUploadCount > 0) {
            toast("附件仍在上传，请等待完成后再发送")
            return false
        }
        val rawBody = text.trim()
        val files = _state.value.stagedFiles
        val quotes = if (consumeStylusQuotes) _state.value.stylusQuotes else emptyList()
        if (rawBody.isEmpty() && images.isEmpty() && files.isEmpty() && quotes.isEmpty()) return false
        if (quotes.isEmpty() && rawBody.startsWith("/") && images.isEmpty() && files.isEmpty()) {
            remoteStagedDraftPending = false
            remoteAppendToStagedDraft = false
            refreshRemoteFocusState()
            runCommand(rawBody)
            return true
        }
        if (quotes.isEmpty() && images.isEmpty() && files.isEmpty() && _state.value.hostCapabilities.hasHostOps) {
            matchVoiceDisplayCommand(rawBody)?.let { action ->
                remoteStagedDraftPending = false
                remoteAppendToStagedDraft = false
                refreshRemoteFocusState()
                triggerHostDisplay(action)
                return true
            }
        }
        val body = if (quotes.isNotEmpty()) {
            StylusQuoteBasket.formatWithInstruction(quotes, rawBody)
        } else {
            rawBody
        }
        remoteStagedDraftPending = false
        remoteAppendToStagedDraft = false
        refreshRemoteFocusState()
        val targetEpoch = activeSessionEpoch
        val targetAccountEpoch = accountEpoch
        val targetSid = chat.sessionId
        val targetHostId = _state.value.host?.deviceId.orEmpty()
        val localKey = "p${System.nanoTime()}"
        val requestId = java.util.UUID.randomUUID().toString()
        val outboundBody = if (shouldAutoVoiceBrief() && body.isNotEmpty()) {
            DrivingBriefEngine.decoratePromptForDrivingMode(body)
        } else {
            body
        }
        val isQueued = chat.running && !steer
        engine.addPending(localKey, body, images.size, files = files.map { it.name })
        engine.bindPending(requestId, localKey)
        _state.update {
            it.copy(
                stagedFiles = emptyList(),
                stylusQuotes = if (quotes.isNotEmpty()) emptyList() else it.stylusQuotes,
            )
        }
        publish()
        viewModelScope.launch {
            runCatching { api.prompt(targetSid, outboundBody, images, files.map { it.receiptId }, steer = chat.running && steer, requestId = requestId) }
                .onSuccess {
                    if (!isActiveSession(targetEpoch, targetSid)) return@onSuccess
                    engine.confirmSent(requestId, localKey, queued = isQueued)
                    publish()
                }
                .onFailure { err ->
                    if (err is CancellationException) return@onFailure
                    // Logged out (or moved to another server) meanwhile: nothing may be written for the old account.
                    if (targetAccountEpoch != accountEpoch) return@onFailure
                    val sameScope = isActiveSession(targetEpoch, targetSid) &&
                        _state.value.host?.deviceId.orEmpty() == targetHostId
                    if (sameScope) {
                        engine.dropPending(localKey)
                        _state.update { s ->
                            s.copy(
                                stagedFiles = files + s.stagedFiles,
                                stylusQuotes = if (quotes.isNotEmpty() && s.stylusQuotes.isEmpty()) quotes else s.stylusQuotes,
                            )
                        }
                        publish()
                    }
                    val record = FailedSendRecord(
                        hostId = targetHostId,
                        sessionId = targetSid,
                        text = text,
                        cursor = if (cursor in 0..text.length) cursor else text.length,
                        images = images,
                        steer = steer,
                        outcomeUnknown = SendFailureClassifier.isOutcomeUnknown((err as? PocketFailure)?.code),
                        droppedFileNames = if (sameScope) emptyList() else files.map { it.name },
                        revision = ++failedSendSeq,
                    )
                    recordFailedSend(record)
                    when {
                        !sameScope -> toast("另一个会话的消息没有发出，回到该会话可找回原文")
                        record.outcomeUnknown -> {
                            speechAndSound.playCue(SoundCue.Error)
                            _state.update { it.copy(error = FailedSendRestore.notice(record)) }
                        }
                        else -> fail(err)
                    }
                }
        }
        return true
    }

    /**
     * Sends a choice card payload directly without consuming composer draft text or staged files,
     * and reports completion so the card clears selections only after confirmed submission.
     */
    fun sendChoiceText(
        expectedHostId: String?,
        expectedSessionId: String,
        text: String,
        onResult: (Boolean) -> Unit,
    ) {
        val body = text.trim()
        if (body.isEmpty()) {
            onResult(false)
            return
        }
        val chat = _state.value.chat
        val currentHostId = _state.value.host?.deviceId
        if (chat == null || chat.sessionId != expectedSessionId || currentHostId != expectedHostId) {
            onResult(false)
            return
        }
        if (_state.value.link != Link.Online) {
            toast("与电脑的连接已断开，请重连后重试")
            onResult(false)
            return
        }
        val targetEpoch = activeSessionEpoch
        val targetHostId = expectedHostId
        val targetGen = approvals.currentConnectionGen()
        val targetSid = chat.sessionId
        val localKey = "p${System.nanoTime()}"
        val requestId = java.util.UUID.randomUUID().toString()
        val isQueued = chat.running
        engine.addPending(localKey, body, 0, files = emptyList())
        engine.bindPending(requestId, localKey)
        publish()
        viewModelScope.launch {
            runCatching {
                api.prompt(
                    id = targetSid,
                    text = body,
                    images = emptyList(),
                    fileReceiptIds = emptyList(),
                    steer = false,
                    requestId = requestId,
                )
            }
                .onSuccess {
                    if (!isActiveSession(targetEpoch, targetSid) ||
                        approvals.currentHostId() != targetHostId ||
                        approvals.currentConnectionGen() != targetGen
                    ) {
                        onResult(false)
                        return@onSuccess
                    }
                    engine.confirmSent(requestId, localKey, queued = isQueued)
                    publish()
                    onResult(true)
                }
                .onFailure {
                    val stillSame = isActiveSession(targetEpoch, targetSid) &&
                        approvals.currentHostId() == targetHostId &&
                        approvals.currentConnectionGen() == targetGen
                    if (stillSame) {
                        engine.dropPending(localKey)
                        publish()
                        fail(it)
                    }
                    onResult(false)
                }
        }
    }

    private fun runCommand(line: String) {
        val id = _state.value.chat?.sessionId ?: return
        val targetEpoch = activeSessionEpoch
        val localKey = "lcmd:${System.nanoTime()}"
        engine.addLocalCommand(localKey, line)
        publish()
        viewModelScope.launch {
            runCatching { api.execute(id, line) }
                .onSuccess { out ->
                    val display = TextLocalization.localizeCommandOutput(out, line)
                    if (isActiveSession(targetEpoch, id)) {
                        engine.finishLocalCommand(localKey, line, display, failed = false)
                        publish()
                    }
                    toast(display?.lineSequence()?.firstOrNull()?.take(48) ?: "已执行 ${line.substringBefore(' ')}")
                    refreshProjections(id)
                }
                .onFailure { err ->
                    val msg = TextLocalization.localizeThrowable(err, "命令执行失败")
                    if (isActiveSession(targetEpoch, id)) {
                        engine.finishLocalCommand(localKey, line, msg, failed = true)
                        publish()
                    }
                    fail(err)
                }
        }
    }

    fun stop() {
        val id = _state.value.chat?.sessionId ?: return
        launchSafe { api.cancel(id) }
    }

    fun selectModel(choice: ModelChoice) {
        val id = _state.value.chat?.sessionId ?: return
        launchSafe {
            toast(sessionSettings.selectModel(id, choice, _state.value.catalog))
        }
    }

    fun setPermission(preset: PermissionPreset) {
        val id = _state.value.chat?.sessionId ?: return
        launchSafe {
            toast(sessionSettings.applyPermissionPreset(id, preset))
        }
    }

    fun togglePlanMode() {
        val chat = _state.value.chat ?: return
        launchSafe {
            toast(sessionSettings.togglePlanMode(chat.sessionId, chat.projections.planMode))
        }
    }

    fun setSandboxMode(mode: String) {
        val id = _state.value.chat?.sessionId ?: return
        launchSafe {
            toast(sessionSettings.applyPermissionMode(id, mode))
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

    fun retryCurrentChatFollow() {
        val sid = _state.value.chat?.sessionId ?: return
        updateChat(sid) { ChatLoadTimeoutPolicy.onRetry(it) }
        startFollow(sid)
    }

    private fun startFollow(sessionId: String) {
        val targetEpoch = activeSessionEpoch
        followJob?.cancel()
        followTimeoutJob?.cancel()
        val oldStream = followStream
        val pendingId = java.util.UUID.randomUUID().toString()
        followStream = pendingId
        followTimeoutJob = viewModelScope.launch {
            delay(ChatLoadTimeoutPolicy.FOLLOW_SNAPSHOT_TIMEOUT_MS)
            if (isActiveSession(targetEpoch, sessionId) && followStream == pendingId && _state.value.chat?.loading == true) {
                updateChat(sessionId) { ChatLoadTimeoutPolicy.onSnapshotTimeout(it) }
            }
        }
        followJob = viewModelScope.launch {
            if (oldStream != null) {
                runCatching { repo.closeStream(oldStream) }
            }
            if (!isActiveSession(targetEpoch, sessionId) || followStream != pendingId) {
                if (followStream == pendingId) followStream = null
                return@launch
            }
            val request = JSONObject()
                .put("address", JSONObject().put("kind", "session").put("sessionId", sessionId))
                .put("activate", true)
                .put("assistantStream", true)
                .put("maxMessages", 10)
            runCatching {
                repo.openStream("session/follow", JSONObject().put("request", request), streamId = pendingId)
            }
                .onSuccess { streamId ->
                    if (!isActiveSession(targetEpoch, sessionId) || followStream != pendingId) {
                        runCatching { repo.closeStream(streamId) }
                        if (followStream == pendingId) followStream = null
                    }
                }
                .onFailure {
                    if (followStream == pendingId) {
                        followStream = null
                        followTimeoutJob?.cancel()
                        followTimeoutJob = null
                    }
                    if (it is CancellationException) throw it
                    if (!isActiveSession(targetEpoch, sessionId)) return@onFailure
                    updateChat(sessionId) { c ->
                        c.copy(
                            loading = false,
                            loadError = if (c.rows.isEmpty()) TextLocalization.localizeThrowable(it, "载入会话失败") else c.loadError,
                        )
                    }
                    fail(it)
                }
        }
    }

    private suspend fun stopFollow() {
        cancelPendingStreamingPublish()
        followTimeoutJob?.cancel()
        followTimeoutJob = null
        followJob?.cancel()
        followStream?.let { repo.closeStream(it) }
        followStream = null
    }

    private fun onIncoming(event: Incoming) {
        when (event) {
            is Incoming.Frame -> {
                if (approvalStreamRecovery.onFrame(event.streamId, event.value)) return
                when (event.streamId) {
                    followStream -> {
                        followReopenAttempts = 0
                        onFollowFrame(event.value)
                    }
                    workspaceStream -> {
                        workspaceReopenAttempts = 0
                        val prevState = _state.value.workspaces
                        val wasLoaded = prevState.loaded
                        val prevIds = prevState.items.map { it.id }.toSet()
                        _state.update { it.copy(workspaces = it.workspaces.apply(event.value)) }
                        val nextState = _state.value.workspaces
                        if (!wasLoaded && nextState.loaded) {
                            archiveStaleSessions(manual = false)
                            syncWorkspacePinsFromHostIfPossible()
                        } else if (event.value.optString("type") == "upsert") {
                            val hasNew = nextState.items.any { it.id !in prevIds }
                            if (hasNew && workspacePinsFullBaseline && (nextState.pinnedWorkspaces.isNotEmpty() || nextState.bottomWorkspaces.isNotEmpty()) && wspinPluginSupported != true) {
                                reconcileWorkspaceOrderInBackground()
                            }
                        }
                    }
                    jobsStream -> _state.value.chat?.sessionId?.let { sid ->
                        updateChat(sid) { it.copy(jobs = BgJob.parseList(event.value)) }
                    }
                    mcpStream -> _state.update { it.copy(mcpServers = McpServerItem.parseList(event.value)) }
                    autoResumeStream -> _state.update { it.copy(autoResume = AutoResumeView.parse(event.value)) }
                    terminalStream -> onTerminalFrame(event.value)
                }
            }
            is Incoming.StreamClosed -> {
                if (approvalStreamRecovery.onClosed(event.streamId)) return
                when (event.streamId) {
                    followStream -> {
                        followStream = null
                        followTimeoutJob?.cancel()
                        followTimeoutJob = null
                        val chat = _state.value.chat ?: return
                        if (event.reason.contains("PAYLOAD_TOO_LARGE", ignoreCase = true)) {
                            updateChat(chat.sessionId) { c ->
                                c.copy(
                                    loading = false,
                                    loadError = if (c.rows.isEmpty()) "会话单帧数据过大超出传输上限，请重试或切换其他会话" else c.loadError,
                                )
                            }
                            return
                        }
                        val backoff = streamReopenBackoffMs(followReopenAttempts++)
                        viewModelScope.launch {
                            delay(backoff)
                            if (_state.value.chat?.sessionId == chat.sessionId && _state.value.link == Link.Online) startFollow(chat.sessionId)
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
                    terminalStream -> {
                        terminalStream = null
                        rescueTerminalId = null
                        if (_state.value.activeTerminalId != null || _state.value.isRescueTerminal) {
                            terminalBuffer.append("\n[终端已退出]\n")
                            _state.update {
                                it.copy(
                                    activeTerminalId = null,
                                    isRescueTerminal = false,
                                    terminalOutput = terminalBuffer.toString(),
                                )
                            }
                        }
                    }
                }
            }
            is Incoming.StreamLagged -> {
                if (_state.value.link == Link.Online && event.streamId == followStream) {
                    _state.value.chat?.sessionId?.let { startFollow(it) }
                }
            }
            is Incoming.Lagged -> {
                if (_state.value.link == Link.Online) {
                    _state.value.chat?.sessionId?.let { sid ->
                        if (followStream != null) startFollow(sid)
                    }
                    viewModelScope.launch { openWorkspaces() }
                    val epoch = approvals.currentLinkEpoch()
                    approvalStreamRecovery.stop()
                    approvalStreamRecovery.start(epoch)
                }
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

    private fun cancelPendingStreamingPublish() {
        streamPublishJob?.cancel()
        streamPublishJob = null
        lastStreamPublishAtMs = 0L
    }

    private fun scheduleStreamingPublish() {
        val now = System.currentTimeMillis()
        val elapsed = now - lastStreamPublishAtMs
        if (elapsed >= STREAM_PUBLISH_INTERVAL_MS && streamPublishJob?.isActive != true) {
            lastStreamPublishAtMs = now
            publish()
            return
        }
        if (streamPublishJob?.isActive == true) return
        val waitMs = (STREAM_PUBLISH_INTERVAL_MS - elapsed).coerceIn(8L, STREAM_PUBLISH_INTERVAL_MS)
        streamPublishJob = viewModelScope.launch {
            delay(waitMs)
            streamPublishJob = null
            lastStreamPublishAtMs = System.currentTimeMillis()
            publish()
        }
    }

    private fun onFollowFrame(value: JSONObject) {
        val type = value.optString("type")
        if (type == "assistant-stream") {
            val frame = value.optJSONObject("frame")
            if (frame?.optString("type") == "chunk") {
                engine.stream(frame)
                scheduleStreamingPublish()
                return
            }
        }
        cancelPendingStreamingPublish()
        val wasRunning = engine.running
        var inboxChanged = false
        var sawTurnEnd = false
        when (type) {
            "snapshot" -> {
                followTimeoutJob?.cancel()
                followTimeoutJob = null
                engine.snapshot(value)
            }
            "event" -> value.optJSONObject("event")?.let { ev ->
                val evType = ev.optString("type")
                if (evType == "agent/inbox/spliced") inboxChanged = true
                if (evType == "turn/end") sawTurnEnd = true
                engine.event(ev)
            }
            "assistant-stream" -> value.optJSONObject("frame")?.let(engine::stream)
        }
        publish()
        val turnEnded = sawTurnEnd || (wasRunning && !engine.running)
        // Model, usage, inbox and todos change per turn: refresh once it settles or when queue mutates.
        if (turnEnded || inboxChanged) {
            if (turnEnded) speechAndSound.playCue(SoundCue.Done)
            _state.value.chat?.let {
                viewModelScope.launch { refreshProjections(it.sessionId) }
                if (turnEnded) {
                    maybeAutoSpeakLatestTurn(it.sessionId)
                    scheduleGhostPostTurnRefresh(it.sessionId)
                    notifyTurnFinishedIfBackground(it.sessionId)
                }
            }
        }
    }

    private fun notifyTurnFinishedIfBackground(sessionId: String) {
        if (foreground || sessionId.isBlank()) return
        val now = System.currentTimeMillis()
        val prev = lastReplyAlertBySession[sessionId] ?: 0L
        if (now - prev < 4_000L) return
        lastReplyAlertBySession[sessionId] = now
        val replyPreview = if (_state.value.chat?.sessionId == sessionId) {
            _state.value.chat?.rows
                ?.lastOrNull { it is ChatItem.Assistant && it.text.isNotBlank() }
                ?.let { (it as ChatItem.Assistant).text }
                ?.replace(Regex("```[\\s\\S]*?```"), "[代码]")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.take(120)
        } else {
            null
        }
        Notifier.alert(
            context = app,
            title = "回复完成 · ${sessionTitle(sessionId)}",
            text = replyPreview?.ifBlank { null } ?: "电脑已处理完这一轮，点此查看回复",
            sessionId = sessionId,
            hostId = approvals.currentHostId(),
            kind = NotificationAlertKind.REPLY,
        )
    }

    // ---- Reconnect ------------------------------------------------------------

    private fun onDisconnected(reason: String, immediate: Boolean = false) {
        if (reason.contains("连接已被更新的请求取代")) return
        val host = _state.value.host ?: return
        if (!immediate && _state.value.link != Link.Online) return
        val localizedReason = TextLocalization.localizeDisconnectReason(reason)
        cancelPendingStreamingPublish()
        followTimeoutJob?.cancel()
        followTimeoutJob = null
        loadEarlierGate.invalidate()
        loadEarlierJob?.cancel()
        loadEarlierJob = null
        _state.value.chat?.sessionId?.let { sid -> updateChat(sid) { it.copy(loadingMore = false) } }
        followStream = null
        workspaceStream = null
        jobsStream = null
        mcpStream = null
        autoResumeStream = null
        terminalStream = null
        terminalAttachmentId = null
        rescueTerminalId = null
        val reset = approvals.onDisconnectedOrCleared(host.deviceId)
        val reconnectLinkEpoch = reset.linkEpoch
        approvalStreamRecovery.stop()
        approvalStreamSyncing = false
        backgroundNotifiedApprovalKeys.clear()
        quickApprovalRecords.clear()
        quickLastNotice = null
        Notifier.cancelApprovals(app, reset.tokensToCancel)
        Notifier.cancelAllApprovals(app)
        followReopenAttempts = 0
        workspaceReopenAttempts = 0
        val plan = reconnectGuard.onDisconnected(System.currentTimeMillis(), immediate)
        when (plan) {
            is ReconnectPlan.Pause -> {
                _state.update {
                    it.copy(
                        link = Link.Offline,
                        linkNote = "连接连续中断（$localizedReason），已暂停自动重连，可点重连或切换其他会话",
                        requests = emptyList(),
                        approvalTokens = emptyMap(),
                        autoApproveSessions = emptySet(),
                        inFlightApprovalIds = emptySet(),
                    )
                }
                publishQuickApprovalState()
                syncApprovalState()
                syncWidget()
                syncLiveProgressNotification(force = true)
                reconnectJob?.cancel()
                return
            }
            is ReconnectPlan.Retry -> {
                val retryNote = if (reconnectGuard.currentRapidStreak >= 2) {
                    "$localizedReason（已放缓重试，可切换会话）"
                } else {
                    localizedReason
                }
                _state.update {
                    it.copy(
                        link = Link.Reconnecting,
                        linkNote = retryNote,
                        requests = emptyList(),
                        approvalTokens = emptyMap(),
                        autoApproveSessions = emptySet(),
                        inFlightApprovalIds = emptySet(),
                    )
                }
                publishQuickApprovalState()
                syncWidget()
                syncLiveProgressNotification(force = true)
                reconnectJob?.cancel()
                reconnectJob = viewModelScope.launch {
                    for (wait in plan.delaysMs) {
                        delay(wait)
                        if (approvals.currentLinkEpoch() != reconnectLinkEpoch || approvals.currentHostId() != host.deviceId) {
                            return@launch
                        }
                        val ok = runCatching { repo.connect(host.deviceId, host.fingerprint.orEmpty()) }.isSuccess
                        if (ok) {
                            // Never call repo.disconnect() here: a newer connect() may already own the shared bridge.
                            if (!approvals.markOnline(reconnectLinkEpoch, host.deviceId)) {
                                return@launch
                            }
                            reconnectGuard.onOnline(System.currentTimeMillis())
                            approvalStreamSyncing = true
                            _state.update { it.copy(link = Link.Online, linkNote = null) }
                            syncApprovalState()
                            approvalStreamRecovery.start(reconnectLinkEpoch)
                            openWorkspaces()
                            openMcpWatch()
                            openAutoResumeWatch()
                            _state.value.chat?.let {
                                startFollow(it.sessionId)
                                openJobsWatch(it.sessionId)
                            }
                            loadSessions(silent = _state.value.chat != null, force = true)
                            refreshQuotas(silent = true)
                            refreshRelay(silent = true)
                            syncLiveProgressNotification(force = true)
                            return@launch
                        }
                    }
                    if (approvals.currentLinkEpoch() == reconnectLinkEpoch) {
                        approvalStreamRecovery.stop()
                        approvalStreamSyncing = false
                        backgroundNotifiedApprovalKeys.clear()
                        _state.update { it.copy(link = Link.Offline, linkNote = "多次重连失败：$localizedReason") }
                        syncApprovalState()
                    }
                }
            }
        }
    }

    private fun currentTransportKind(caps: NetworkCapabilities?): NetworkTransportKind {
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return NetworkTransportKind.None
        }
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransportKind.Wifi
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransportKind.Cellular
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransportKind.Ethernet
            else -> NetworkTransportKind.Other
        }
    }

    /**
     * Lightweight, side-effect-free liveness probe against the real desktop host
     * (`commands/list` when a session exists, else `session/list`). Protected by
     * single-flight, debounce, jitter retry, and host/linkEpoch/connectionGen guards.
     */
    private fun triggerLivenessProbe(reason: String, bypassDebounce: Boolean = false) {
        val s = _state.value
        if (s.screen == Screen.Hosts || s.link != Link.Online) return
        val hostId = s.host?.deviceId ?: return
        val snap = approvals.snapshot()
        val decision = linkLiveness.tryBegin(
            hostId = hostId,
            linkEpoch = snap.linkEpoch,
            connectionGen = snap.connectionGen,
            linkOnline = s.link == Link.Online,
            reason = reason,
            nowMs = System.currentTimeMillis(),
            bypassDebounce = bypassDebounce,
        )
        if (decision !is LivenessTriggerDecision.ProbeNow) return
        livenessJob?.cancel()
        livenessJob = viewModelScope.launch {
            runLivenessTicket(decision.ticket)
        }
    }

    private suspend fun runLivenessTicket(initialTicket: LivenessTicket) {
        var ticket = initialTicket
        while (true) {
            val sid = remoteScreenSessionId()
            val outcome = try {
                val ok = withTimeoutOrNull(4_500L) {
                    api.probeRelayLiveness(sid)
                    true
                }
                if (ok == true) LivenessProbeOutcome.Alive else LivenessProbeOutcome.Failed
            } catch (_: CancellationException) {
                LivenessProbeOutcome.Cancelled
            } catch (_: Throwable) {
                LivenessProbeOutcome.Failed
            }
            val cur = _state.value
            val snap = approvals.snapshot()
            when (
                val finished = linkLiveness.finish(
                    ticket = ticket,
                    outcome = outcome,
                    currentHostId = cur.host?.deviceId,
                    currentLinkEpoch = snap.linkEpoch,
                    currentConnectionGen = snap.connectionGen,
                    currentLinkOnline = cur.link == Link.Online,
                )
            ) {
                LivenessFinishResult.IgnoreStale -> return
                LivenessFinishResult.Alive -> {
                    approvalStreamRecovery.ensureRunning(snap.linkEpoch)
                    return
                }
                is LivenessFinishResult.Retry -> {
                    delay(finished.delayMs)
                    ticket = finished.ticket
                }
                is LivenessFinishResult.ConfirmDead -> {
                    onDisconnected("${finished.reason}，检测到电脑端无响应，正在重连", immediate = true)
                    return
                }
            }
        }
    }

    private fun resume() {
        val s = _state.value
        if (s.host != null && s.screen != Screen.Hosts) {
            if (s.link != Link.Online) {
                onDisconnected("回到前台，正在重连", immediate = true)
            } else {
                triggerLivenessProbe("回到前台")
                approvalStreamRecovery.ensureRunning(approvals.currentLinkEpoch())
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
        runCatching {
            val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
            lanCoordinator.seedNetworkKind(currentTransportKind(activeCaps))
        }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network) ?: return
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
                val transport = currentTransportKind(caps)
                lanCoordinator.onTransportKindChanged(transport)
                val changed = linkLiveness.recordNetworkAndShouldProbe(network.toString(), transport, true)
                viewModelScope.launch {
                    val s = _state.value
                    if (s.host != null && s.screen != Screen.Hosts) {
                        if (s.link != Link.Online) {
                            onDisconnected("网络已恢复，正在重连", immediate = true)
                        } else if (changed) {
                            triggerLivenessProbe("网络切换")
                        }
                    }
                }
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
                val transport = currentTransportKind(caps)
                lanCoordinator.onTransportKindChanged(transport)
                val changed = linkLiveness.recordNetworkAndShouldProbe(network.toString(), transport, true)
                if (!changed) return
                viewModelScope.launch {
                    val s = _state.value
                    if (s.host != null && s.screen != Screen.Hosts && s.link == Link.Online) {
                        triggerLivenessProbe("网络类型切换")
                    }
                }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onSuccess { networkCallback = cb }
    }

    override fun onCleared() {
        runCatching { app.getSystemService(InputManager::class.java).unregisterInputDeviceListener(inputDeviceListener) }
        downloadEpochSeq.incrementAndGet()
        NotificationActionBus.unregister(notificationConsumerId)
        val reset = approvals.onDisconnectedOrCleared(null)
        approvalStreamRecovery.stop()
        approvalStreamSyncing = false
        backgroundNotifiedApprovalKeys.clear()
        quickApprovalRecords.clear()
        quickLastNotice = null
        Notifier.cancelApprovals(app, reset.tokensToCancel)
        Notifier.cancelAllApprovals(app)
        resetLiveProgressState(clearNotification = false)
        Notifier.clearLiveProgress(app)
        _state.update {
            it.copy(
                link = Link.Offline,
                requests = emptyList(),
                approvalTokens = emptyMap(),
                autoApproveSessions = emptySet(),
                inFlightApprovalIds = emptySet(),
            )
        }
        syncWidget()
        if (reset.tokensToCancel.isNotEmpty()) {
            val first = reset.tokensToCancel.first()
            Notifier.notifyRecoverableReminder(
                context = app,
                sessionId = first.sessionId,
                hostId = first.hostId,
                kind = NotificationAlertKind.RECOVER,
            )
        }
        reconnectJob?.cancel()
        stopMultiHostMonitor(resetBaseline = false)
        hostOpsObserveJob?.cancel()
        hostOpsProbeJob?.cancel()
        hostOpsStatusJob?.cancel()
        hostOpsActionJob?.cancel()
        livenessJob?.cancel()
        linkLiveness.reset()
        hostOpsGuard.cancelActive()
        cancelPendingStreamingPublish()
        followTimeoutJob?.cancel()
        followTimeoutJob = null
        followJob?.cancel()
        ghostPollJob?.cancel()
        downloadJob?.cancel()
        fileRefJob?.cancel()
        dirSearchJob?.cancel()
        voiceTranscribeJob?.cancel()
        remoteRecordTickJob?.cancel()
        remoteHintJob?.cancel()
        runCatching { remoteRecorder.cancel() }
        uploadJobs.toList().forEach { it.cancel() }
        uploadJobs.clear()
        periodicUpdateJob?.cancel()
        updateCheckJob?.cancel()
        lanCoordinator.dispose()
        speechAndSound.release()
        networkCallback?.let { cb ->
            runCatching { app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        super.onCleared()
    }

    private companion object {
        const val APPROVAL_META_PREFS = "dsh_approval_meta"
        const val KEY_LAST_GEN_SEED = "last_gen_seed"
        const val MAX_FINISHED_QUICK_RECORDS = 8
        const val MAX_PICTURE_DRAFTS = 6
        const val STREAM_PUBLISH_INTERVAL_MS = 24L
        const val APPROVAL_SYNCING_NOTICE = "正在同步审批通道，暂不可操作，请稍候…"
        val TRANSIENT_DOWNLOAD_ERROR_CODES = setOf("NETWORK_ERROR", "TIMEOUT", "DEADLINE_EXCEEDED", "HOST_OFFLINE")
        val ANSI_CSI_REGEX = Regex("\u001B\\[[0-?]*[ -/]*[@-~]")
        val ANSI_OSC_REGEX = Regex("\u001B\\][^\u0007]*(\u0007|\u001B\\\\)")
        val SAFE_FILE_NAME_REGEX = Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fff]")

        fun allocateInitialConnectionGen(app: Application): Long = runCatching {
            val prefs = app.getSharedPreferences(APPROVAL_META_PREFS, Context.MODE_PRIVATE)
            val saved = prefs.getLong(KEY_LAST_GEN_SEED, 0L)
            val next = ApprovalCoordinator.uniqueSeed(persistedFloor = saved)
            prefs.edit().putLong(KEY_LAST_GEN_SEED, next).commit()
            next
        }.getOrElse { ApprovalCoordinator.uniqueSeed() }
    }
}
