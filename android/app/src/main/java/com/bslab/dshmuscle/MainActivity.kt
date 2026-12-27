package com.bslab.dshmuscle

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.bslab.dshmuscle.data.RemoteControlEngine
import com.bslab.dshmuscle.ui.RemoteControlHud
import com.bslab.dshmuscle.ui.AppUpdateDialog
import com.bslab.dshmuscle.data.isMarkdownPath
import com.bslab.dshmuscle.ui.AudioPreviewOverlay
import com.bslab.dshmuscle.ui.Backdrop
import com.bslab.dshmuscle.ui.DiagnosticsSheet
import com.bslab.dshmuscle.ui.DownloadProgressBanner
import com.bslab.dshmuscle.ui.FileActionOverlay
import com.bslab.dshmuscle.ui.Haptics
import com.bslab.dshmuscle.ui.HostOpsSheet
import com.bslab.dshmuscle.ui.HostsScreen
import com.bslab.dshmuscle.ui.ImagePreviewOverlay
import com.bslab.dshmuscle.ui.LinkageHubSheet
import com.bslab.dshmuscle.ui.LocalHaptics
import com.bslab.dshmuscle.ui.LocalPalette
import com.bslab.dshmuscle.ui.LocalPdfPreviewOverlay
import com.bslab.dshmuscle.ui.LoginScreen
import com.bslab.dshmuscle.ui.OfficePdfPreviewOverlay
import com.bslab.dshmuscle.ui.PocketTheme
import com.bslab.dshmuscle.ui.ProvideWindowLayout
import com.bslab.dshmuscle.ui.QuotaUsageSheet
import com.bslab.dshmuscle.ui.RemoteScreenOverlay
import com.bslab.dshmuscle.ui.SettingsScreen
import com.bslab.dshmuscle.ui.TerminalSheet
import com.bslab.dshmuscle.ui.TextPreviewOverlay
import com.bslab.dshmuscle.ui.TrustDialog
import com.bslab.dshmuscle.ui.VideoPreviewOverlay
import com.bslab.dshmuscle.ui.WorkspaceShell
import com.bslab.dshmuscle.data.SharedIntentToken
import com.bslab.dshmuscle.data.StylusEventHelper
import com.bslab.dshmuscle.ui.DeliverableAnnotHostBridge
import com.bslab.dshmuscle.ui.LocalDeliverableAnnotHost
import com.bslab.dshmuscle.ui.LocalStylusQuoteSink
import com.bslab.dshmuscle.ui.StylusQuoteSink
import com.bslab.dshmuscle.widget.MuscleWidgetProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val notifyPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val remoteMicPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.onRemoteMicPermissionResult(granted)
    }

    /** Identifies the last share handed to the view model, so a re-created activity does not deliver it again. */
    private var handledShareToken: String? = null

    private var lastWakeFromOffUptimeMs: Long = Long.MIN_VALUE
    private var screenWasOff: Boolean = false
    private var screenStateReceiverRegistered: Boolean = false

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenWasOff = true
                    lastWakeFromOffUptimeMs = Long.MIN_VALUE
                    applyKeepScreenOn(false)
                    vm.onScreenOff()
                }
                Intent.ACTION_SCREEN_ON -> {
                    lastWakeFromOffUptimeMs = SystemClock.uptimeMillis()
                    screenWasOff = false
                    vm.onScreenOn(lastWakeFromOffUptimeMs)
                    applyKeepScreenOn(vm.keepScreenOn.value)
                }
            }
        }
    }

    private fun applyKeepScreenOn(keepOn: Boolean) {
        if (keepOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyLockScreenWakePolicy(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(enabled)
            setTurnScreenOn(enabled)
        } else {
            val flags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            if (enabled) {
                window.addFlags(flags)
            } else {
                window.clearFlags(flags)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handledShareToken = savedInstanceState?.getString(KEY_SHARE_TOKEN)
        enableEdgeToEdge()
        applyLockScreenWakePolicy(vm.isLockScreenDirectWakeEnabledSync())
        val powerManager = getSystemService(PowerManager::class.java)
        screenWasOff = powerManager?.isInteractive == false
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenStateReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenStateReceiver, screenFilter)
        }
        screenStateReceiverRegistered = true
        if (Build.VERSION.SDK_INT >= 33) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        lifecycleScope.launch {
            vm.remoteMicPermissionRequests.collect {
                remoteMicPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        handleIncomingIntent(intent, recreated = savedInstanceState != null)
        setContent {
            val s by vm.state.collectAsStateWithLifecycle()
            val keepScreenOn by vm.keepScreenOn.collectAsStateWithLifecycle()
            val remoteHudMain by vm.remoteHud.collectAsStateWithLifecycle()
            LaunchedEffect(s.lockScreenDirectWakeEnabled) {
                applyLockScreenWakePolicy(s.lockScreenDirectWakeEnabled)
            }
            LaunchedEffect(keepScreenOn) {
                applyKeepScreenOn(keepScreenOn)
            }
            LaunchedEffect(s.chat?.running, s.transcribingVoice, remoteHudMain.recording, remoteHudMain.transcribing) {
                vm.syncKeepAwake()
            }
            val view = LocalView.current
            val haptics = remember(view, s.hapticsEnabled) { Haptics(view, s.hapticsEnabled) }
            val annotHostBridge = remember(vm) {
                DeliverableAnnotHostBridge(
                    remoteHud = vm.remoteHud,
                    stylusDoubleTapEvents = vm.stylusDoubleTapEvents,
                    onRegisterHandler = vm::registerDeliverableAnnotHandler,
                    onSendAnnotatedDirect = vm::sendDeliverableAnnotatedDirect,
                    onStageAnnotated = vm::stageDeliverableAnnotated,
                    onStopRemoteRecording = { vm.stopRemoteRecordingAndSend() },
                    onCancelRemoteRecording = { vm.cancelRemoteRecording() },
                    onToast = { vm.notifyCopied(it) },
                )
            }
            val stylusQuoteSink = remember(vm) {
                StylusQuoteSink(
                    onAddQuote = vm::addStylusQuote,
                    onUndoQuote = vm::undoStylusQuote,
                )
            }
            CompositionLocalProvider(
                LocalHaptics provides haptics,
                LocalDeliverableAnnotHost provides annotHostBridge,
                LocalStylusQuoteSink provides stylusQuoteSink,
            ) {
            PocketTheme(
                mode = s.themeMode,
                preset = s.themePreset,
                customPack = s.activeCustomTheme,
                fontScale = s.fontScale,
                glassTranslucency = s.glassTranslucency,
                backdropVividness = s.backdropVividness,
                touchRippleEnabled = s.touchRippleEnabled,
            ) {
                val p = LocalPalette.current
                Backdrop {
                    ProvideWindowLayout {
                    if (s.showSettings) {
                        BackHandler { vm.closeSettings() }
                        SettingsScreen(s, vm)
                    } else {
                        AnimatedContent(s.screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { screen ->
                            when (screen) {
                                Screen.Boot -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(28.dp), color = p.accent, strokeWidth = 2.dp)
                                }
                                Screen.Login -> LoginScreen(
                                    state = s,
                                    onLogin = vm::login,
                                    initialPairing = s.pendingPairing,
                                    onImportPairing = vm::importPairingFromUi,
                                    onPairingConsumed = vm::consumePendingPairing,
                                )
                                Screen.Hosts -> HostsScreen(
                                    s,
                                    { vm.refreshHosts() },
                                    { vm.chooseHost(it) },
                                    { vm.openSettings() },
                                    onCancelPairingPin = vm::clearPairingExpectation,
                                )
                                Screen.Workspace -> WorkspaceShell(s, vm)
                            }
                        }
                    }
                    if (s.showLinkageHub) {
                        LinkageHubSheet(
                            state = s,
                            vm = vm,
                            onCreateGoal = vm::createGoal,
                            onEditGoal = vm::editGoal,
                            onEditSchedule = vm::editSchedule,
                            onDeleteSchedule = vm::deleteSchedule,
                            onLoadScheduleHistory = vm::scheduleHistory,
                        )
                    }
                    if (s.showQuotas) {
                        QuotaUsageSheet(s, vm)
                    }
                    if (s.showTerminal) {
                        TerminalSheet(s, vm)
                    }
                    if (s.showHostOps) {
                        HostOpsSheet(s, vm)
                    }
                    if (s.showDiagnostics) {
                        DiagnosticsSheet(s, vm, onDismiss = vm::closeDiagnostics)
                    }
                    if (s.drivingMode) {
                        val chat = s.chat
                        val pendingApp = vm.currentDrivingPendingApproval()
                        val pendingQ = if (pendingApp == null) vm.currentDrivingPendingQuestion() else null
                        val latestRow = chat?.rows?.lastOrNull {
                            it is com.bslab.dshmuscle.data.ChatItem.Assistant && it.text.isNotBlank()
                        } as? com.bslab.dshmuscle.data.ChatItem.Assistant
                        val choiceDoc = remember(latestRow?.key, latestRow?.text, chat?.running, pendingApp?.eventId, pendingQ?.eventId) {
                            if (pendingApp == null && pendingQ == null && chat != null && !chat.running && latestRow != null) {
                                val cleanText = com.bslab.dshmuscle.data.DrivingBriefEngine.stripVoiceBriefMarkup(latestRow.text)
                                com.bslab.dshmuscle.data.NumberedChoicesParser.parse(cleanText).takeIf { it.hasChoices }
                            } else {
                                null
                            }
                        }
                        val remoteHud by vm.remoteHud.collectAsStateWithLifecycle()
                        Box(Modifier.fillMaxSize()) {
                        com.bslab.dshmuscle.ui.DrivingModeOverlay(
                            sessionTitle = chat?.title.orEmpty(),
                            running = chat?.running == true,
                            speaking = s.speakingKey != null,
                            briefLoading = s.drivingBriefLoading,
                            transcribing = s.transcribingVoice,
                            briefText = s.drivingBriefText,
                            lastHeard = s.drivingLastHeard,
                            speechRate = s.ttsSpeechRate,
                            pendingApproval = pendingApp,
                            pendingQuestion = pendingQ,
                            choiceDoc = choiceDoc,
                            approveCountdownSec = s.drivingApproveCountdownSec,
                            onExit = vm::exitDrivingMode,
                            onCycleRate = vm::cycleTtsSpeechRate,
                            onReplay = vm::replayDrivingBrief,
                            onReadFull = vm::readDrivingFullReply,
                            onStopSpeak = vm::stopSpeaking,
                            onCancelApproveCountdown = vm::cancelDrivingApproveCountdown,
                            onApproveNow = vm::approveDrivingApprovalNow,
                            onDenyNow = vm::denyDrivingApprovalNow,
                            onAnswerQuestion = vm::answerDrivingQuestionNow,
                            onDeclineQuestion = vm::declineDrivingQuestionNow,
                            onPickChoice = vm::submitDrivingChoice,
                            onVoiceRecorded = vm::submitDrivingVoice,
                            onError = { vm.showError(it) },
                        )
                        if (remoteHud.recording || remoteHud.transcribing || !remoteHud.hint.isNullOrBlank()) {
                            RemoteControlHud(
                                hud = remoteHud,
                                onStopAndSend = { vm.stopRemoteRecordingAndSend() },
                                onCancelRecording = { vm.cancelRemoteRecording() },
                                onSendStagedDraft = { vm.requestSendStagedDraft() },
                                onClearStagedDraft = { vm.requestClearStagedDraft() },
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .statusBarsPadding()
                                    .padding(top = 56.dp),
                            )
                        }
                        }
                    }
                    if (s.showRemoteScreen) {
                        val sid = vm.remoteScreenSessionId()
                        if (sid != null) {
                            BackHandler { vm.closeRemoteScreen() }
                            RemoteScreenOverlay(
                                sessionId = sid,
                                client = vm.freefall,
                                showDisplayControls = s.hostCapabilities.hasHostOps,
                                onHostDisplayAction = vm::triggerHostDisplay,
                                onAskAiWithScreen = vm::attachCapturedScreen,
                                onSendAnnotatedScreen = vm::sendAnnotatedScreen,
                                onTranscribeVoice = vm::transcribeAudioBytes,
                                stylusDoubleTapEvents = vm.stylusDoubleTapEvents,
                                onToast = { vm.notifyCopied(it) },
                                onClose = vm::closeRemoteScreen,
                            )
                        }
                    }
                    s.imagePreview?.let { img ->
                        BackHandler { vm.closeImagePreview() }
                        ImagePreviewOverlay(
                            preview = img,
                            onSaveGallery = { vm.saveImageToGallery(img.file) },
                            onOpenExternal = { vm.openLocalFile(img.file) },
                            onShareWeChat = { vm.shareLocalFileToWeChat(img.file) },
                            onShareQQ = { vm.shareLocalFileToQQ(img.file) },
                            onShare = { vm.shareLocalFile(img.file) },
                            onClose = vm::closeImagePreview,
                        )
                    }
                    s.videoPreview?.let { vid ->
                        BackHandler { vm.closeVideoPreview() }
                        VideoPreviewOverlay(
                            preview = vid,
                            onSaveGallery = { vm.saveVideoToGallery(vid.file) },
                            onOpenExternal = { vm.openLocalFile(vid.file) },
                            onShareWeChat = { vm.shareLocalFileToWeChat(vid.file) },
                            onShareQQ = { vm.shareLocalFileToQQ(vid.file) },
                            onShare = { vm.shareLocalFile(vid.file) },
                            onClose = vm::closeVideoPreview,
                        )
                    }
                    s.audioPreview?.let { aud ->
                        BackHandler { vm.closeAudioPreview() }
                        AudioPreviewOverlay(
                            preview = aud,
                            onOpenExternal = { vm.openLocalFile(aud.file) },
                            onShareWeChat = { vm.shareLocalFileToWeChat(aud.file) },
                            onShareQQ = { vm.shareLocalFileToQQ(aud.file) },
                            onShare = { vm.shareLocalFile(aud.file) },
                            onClose = vm::closeAudioPreview,
                        )
                    }
                    s.pdfPreview?.let { pdf ->
                        BackHandler { vm.closePdfPreview() }
                        LocalPdfPreviewOverlay(
                            preview = pdf,
                            onShareWeChat = { vm.shareLocalFileToWeChat(pdf.file) },
                            onShareQQ = { vm.shareLocalFileToQQ(pdf.file) },
                            onShare = { vm.shareLocalFile(pdf.file) },
                            onOpenExternal = { vm.openLocalFile(pdf.file) },
                            onClose = vm::closePdfPreview,
                        )
                    }
                    s.fileActionPreview?.let { item ->
                        BackHandler { vm.closeFileActionPreview() }
                        FileActionOverlay(
                            preview = item,
                            onShareWeChat = { vm.shareLocalFileToWeChat(item.file) },
                            onShareQQ = { vm.shareLocalFileToQQ(item.file) },
                            onShare = { vm.shareLocalFile(item.file) },
                            onOpenExternal = { vm.openLocalFile(item.file) },
                            onOpenReader = if (isMarkdownPath(item.name)) ({ vm.openMarkdownReader(item) }) else null,
                            onClose = vm::closeFileActionPreview,
                        )
                    }
                    s.officePreview?.let { (name, path) ->
                        BackHandler { vm.closeOfficePreview() }
                        OfficePdfPreviewOverlay(
                            name = name,
                            path = path,
                            onRenderOfficePdf = vm::renderOfficePdf,
                            onShareWeChat = { vm.downloadAndOpen(path, postAction = DownloadPostAction.WeChat) },
                            onShareQQ = { vm.downloadAndOpen(path, postAction = DownloadPostAction.QQ) },
                            onShare = { vm.downloadAndOpen(path, postAction = DownloadPostAction.Share) },
                            onOpenExternal = { vm.downloadAndOpen(path, external = true) },
                            onClose = vm::closeOfficePreview,
                        )
                    }
                    s.textPreview?.let { preview ->
                        BackHandler { vm.closeTextPreview() }
                        TextPreviewOverlay(
                            file = preview.page,
                            onLoadMore = vm::loadMoreTextPreview,
                            onShareWeChat = { vm.shareLocalFileToWeChat(preview.file) },
                            onShareQQ = { vm.shareLocalFileToQQ(preview.file) },
                            onShare = { vm.shareLocalFile(preview.file) },
                            onOpenExternal = { vm.openLocalFile(preview.file) },
                            onCite = { snippet ->
                                vm.insertIntoComposer(snippet)
                                vm.closeWorkspaceFiles()
                            },
                            onCopied = { vm.notifyCopied("已复制文件内容") },
                            onDismiss = vm::closeTextPreview,
                        )
                    }
                    s.download?.let { dl ->
                        DownloadProgressBanner(
                            download = dl,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .imePadding()
                                .padding(bottom = 86.dp),
                            onCancel = vm::cancelDownload,
                        )
                    }
                    s.trust?.let { TrustDialog(it, s.trustChanged, vm::confirmTrust, vm::rejectTrust) }
                    if (s.showUpdateDialog) {
                        AppUpdateDialog(
                            state = s,
                            onCheck = { vm.checkForAppUpdate(manual = true) },
                            onUpdate = vm::downloadAndInstallAppUpdate,
                            onIgnore = vm::ignoreAvailableUpdate,
                            onSaveRepo = vm::setUpdateRepo,
                            onClearIgnored = vm::clearIgnoredUpdateVersion,
                            onDismiss = vm::dismissUpdateDialog,
                        )
                    }
                    s.crossHostBanner?.let { banner ->
                        val isCritical = banner.urgency == "critical"
                        val accent = if (isCritical) p.danger else p.accent
                        Surface(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .statusBarsPadding()
                                .padding(top = 12.dp, start = 16.dp, end = 16.dp)
                                .fillMaxWidth()
                                .clickable { vm.openCrossHostBanner() },
                            shape = RoundedCornerShape(16.dp),
                            color = p.cardHigh,
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                            shadowElevation = 6.dp,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(accent.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        com.bslab.dshmuscle.ui.Icons.computer,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = banner.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = p.text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = banner.body,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = p.muted,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                TextButton(
                                    onClick = { vm.openCrossHostBanner() },
                                    colors = ButtonDefaults.textButtonColors(contentColor = accent),
                                ) {
                                    Text("切换查看", fontWeight = FontWeight.SemiBold)
                                }
                                IconButton(
                                    onClick = { vm.dismissCrossHostBanner() },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        com.bslab.dshmuscle.ui.Icons.close,
                                        contentDescription = "关闭提醒",
                                        tint = p.muted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                    val message = s.error ?: s.toast
                    if (message != null) {
                        val isError = s.error != null
                        LaunchedEffect(message, isError) {
                            delay(if (isError) 6000 else 2500)
                            if (isError) vm.dismissError() else vm.dismissToast()
                        }
                        Snackbar(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .statusBarsPadding()
                                .padding(
                                    top = if (s.crossHostBanner != null) 88.dp else 12.dp,
                                    start = 16.dp,
                                    end = 16.dp,
                                ),
                            containerColor = if (isError) p.cardHigh else p.card,
                            contentColor = if (isError) p.danger else p.text,
                            action = {
                                TextButton(onClick = { if (isError) vm.dismissError() else vm.dismissToast() }) { Text("好", color = p.accent) }
                            },
                        ) { Text(message) }
                    }
                    }
                }
            }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent, recreated = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SHARE_TOKEN, handledShareToken)
    }

    /** Marks a share as taken so rotation or another configuration change cannot insert it twice. */
    private fun consumeShareExtras(intent: Intent) {
        intent.action = Intent.ACTION_MAIN
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.removeExtra(Intent.EXTRA_STREAM)
    }

    private fun deliverShare(intent: Intent, text: String?, uris: List<Uri>, recreated: Boolean) {
        val token = SharedIntentToken.of(intent.action, text, uris.map { it.toString() })
        val duplicate = recreated && token == handledShareToken
        handledShareToken = token
        consumeShareExtras(intent)
        if (duplicate) return
        vm.handleSharedContent(text, uris)
    }

    private fun consumeNotificationExtras(intent: Intent) {
        intent.action = Intent.ACTION_MAIN
        intent.data = null
        intent.removeExtra(Notifier.EXTRA_HOST_ID)
        intent.removeExtra(Notifier.EXTRA_OPEN_HOST_ONLY)
        intent.removeExtra(Notifier.EXTRA_ATTENTION_TOKEN)
        intent.removeExtra(Notifier.EXTRA_CONNECTION_GEN)
        intent.removeExtra(Notifier.EXTRA_SESSION_ID)
        intent.removeExtra(Notifier.EXTRA_EVENT_ID)
    }

    @Suppress("DEPRECATION")
    private fun handleIncomingIntent(intent: Intent?, recreated: Boolean) {
        if (intent == null) return
        // MainActivity is exported; never execute approve/deny/always/interrupt actions from it.
        // Action execution is restricted to non-exported NotificationActionReceiver (API 31+)
        // and non-exported NotificationConfirmActivity (API 26-30).
        when (intent.action) {
            Notifier.ACTION_APPROVE_ALWAYS,
            Notifier.ACTION_APPROVE_ALLOW,
            Notifier.ACTION_APPROVE_DENY,
            Notifier.ACTION_INTERRUPT -> {
                consumeNotificationExtras(intent)
                return
            }
        }
        if (intent.getBooleanExtra(MuscleWidgetProvider.EXTRA_OPEN_REMOTE_SCREEN, false)) {
            vm.openRemoteScreen()
            intent.removeExtra(MuscleWidgetProvider.EXTRA_OPEN_REMOTE_SCREEN)
        }
        if (intent.getBooleanExtra(Notifier.EXTRA_OPEN_UPDATE, false)) {
            vm.openUpdateDialogFromNotification()
            intent.removeExtra(Notifier.EXTRA_OPEN_UPDATE)
        }
        intent.data?.takeIf { it.scheme.equals("dshmuscle", ignoreCase = true) && it.host.equals("pair", ignoreCase = true) }?.let { uri ->
            vm.handlePairingUri(uri.toString())
            // Taken once: a re-created activity must not import the same link again.
            intent.data = null
        }
        val notifSessionId = intent.getStringExtra(Notifier.EXTRA_SESSION_ID)?.takeIf { it.isNotBlank() }
        val notifHostId = intent.getStringExtra(Notifier.EXTRA_HOST_ID)?.takeIf { it.isNotBlank() }
        val notifAttentionToken = intent.getStringExtra(Notifier.EXTRA_ATTENTION_TOKEN)?.takeIf { it.isNotBlank() }
        val openHostOnly = intent.getBooleanExtra(Notifier.EXTRA_OPEN_HOST_ONLY, false)
        if (notifSessionId != null || openHostOnly || (notifHostId != null && notifAttentionToken != null)) {
            if (notifHostId != null) {
                vm.openHostFromNotification(
                    hostId = notifHostId,
                    sessionId = notifSessionId,
                    attentionToken = notifAttentionToken,
                )
            } else if (notifSessionId != null) {
                vm.openSessionById(notifSessionId, null)
            }
            intent.removeExtra(Notifier.EXTRA_SESSION_ID)
            intent.removeExtra(Notifier.EXTRA_HOST_ID)
            intent.removeExtra(Notifier.EXTRA_OPEN_HOST_ONLY)
            intent.removeExtra(Notifier.EXTRA_ATTENTION_TOKEN)
            intent.removeExtra(Notifier.EXTRA_CONNECTION_GEN)
            intent.removeExtra(Notifier.EXTRA_EVENT_ID)
        }
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                val uri = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                deliverShare(intent, text, listOfNotNull(uri), recreated)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                val uris = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                } else {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                }
                deliverShare(intent, text, uris, recreated)
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (StylusEventHelper.isStylusDoubleTapKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (vm.onStylusDoubleTap()) return true
            } else if (event.action == KeyEvent.ACTION_UP) {
                return true
            }
        }
        val dev = event.device
        val isRemote = RemoteControlEngine.isRemoteDevice(
            keyboardType = dev?.keyboardType ?: -1,
            deviceName = dev?.name,
        )
        val nowUptimeMs = SystemClock.uptimeMillis()
        val interactive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        val justWokeFromSleep = if (!interactive) {
            screenWasOff = true
            true
        } else if (screenWasOff) {
            screenWasOff = false
            lastWakeFromOffUptimeMs = nowUptimeMs
            true
        } else {
            lastWakeFromOffUptimeMs > 0L &&
                nowUptimeMs - lastWakeFromOffUptimeMs in 0L until RemoteControlEngine.WAKE_GUARD_MS
        }
        val eventTime = if (event.eventTime > 0L) event.eventTime else nowUptimeMs
        if (vm.onRemoteKeyEvent(event.keyCode, event.action, event.repeatCount, eventTime, isRemote, justWokeFromSleep)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        if (screenStateReceiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            screenStateReceiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        vm.setForeground(true)
    }

    override fun onPause() {
        super.onPause()
        vm.setForeground(false)
    }

    private companion object {
        const val KEY_SHARE_TOKEN = "dsh.handled.share.token"
    }
}

