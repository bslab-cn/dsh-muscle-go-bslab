package com.bslab.dshmuscle

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bslab.dshmuscle.ui.AppUpdateDialog
import com.bslab.dshmuscle.ui.Backdrop
import com.bslab.dshmuscle.ui.DiagnosticsSheet
import com.bslab.dshmuscle.ui.DownloadProgressBanner
import com.bslab.dshmuscle.ui.Haptics
import com.bslab.dshmuscle.ui.HostOpsSheet
import com.bslab.dshmuscle.ui.HostsScreen
import com.bslab.dshmuscle.ui.ImagePreviewOverlay
import com.bslab.dshmuscle.ui.LinkageHubSheet
import com.bslab.dshmuscle.ui.LocalHaptics
import com.bslab.dshmuscle.ui.LocalPalette
import com.bslab.dshmuscle.ui.LoginScreen
import com.bslab.dshmuscle.ui.OfficePdfPreviewOverlay
import com.bslab.dshmuscle.ui.PocketTheme
import com.bslab.dshmuscle.ui.QuotaUsageSheet
import com.bslab.dshmuscle.ui.RemoteScreenOverlay
import com.bslab.dshmuscle.ui.SettingsScreen
import com.bslab.dshmuscle.ui.TerminalSheet
import com.bslab.dshmuscle.ui.TrustDialog
import com.bslab.dshmuscle.ui.VideoPreviewOverlay
import com.bslab.dshmuscle.ui.WorkspaceShell
import com.bslab.dshmuscle.widget.MuscleWidgetProvider
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val notifyPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        handleIncomingIntent(intent)
        setContent {
            val s by vm.state.collectAsStateWithLifecycle()
            val view = LocalView.current
            val haptics = remember(view, s.hapticsEnabled) { Haptics(view, s.hapticsEnabled) }
            CompositionLocalProvider(LocalHaptics provides haptics) {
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
                                    onPinFingerprint = vm::rememberPairingFingerprint,
                                )
                                Screen.Hosts -> HostsScreen(s, { vm.refreshHosts() }, { vm.chooseHost(it) }, { vm.openSettings() })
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
                            onShare = { vm.shareLocalFile(vid.file) },
                            onClose = vm::closeVideoPreview,
                        )
                    }
                    s.officePreview?.let { (name, path) ->
                        BackHandler { vm.closeOfficePreview() }
                        OfficePdfPreviewOverlay(
                            name = name,
                            path = path,
                            onRenderOfficePdf = vm::renderOfficePdf,
                            onClose = vm::closeOfficePreview,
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
                                .padding(top = 12.dp, start = 16.dp, end = 16.dp),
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun consumeNotificationExtras(intent: Intent) {
        intent.action = Intent.ACTION_MAIN
        intent.data = null
        intent.removeExtra(Notifier.EXTRA_HOST_ID)
        intent.removeExtra(Notifier.EXTRA_CONNECTION_GEN)
        intent.removeExtra(Notifier.EXTRA_SESSION_ID)
        intent.removeExtra(Notifier.EXTRA_EVENT_ID)
    }

    @Suppress("DEPRECATION")
    private fun handleIncomingIntent(intent: Intent?) {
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
        }
        intent.getStringExtra(Notifier.EXTRA_SESSION_ID)?.takeIf { it.isNotBlank() }?.let { sid ->
            val hostId = intent.getStringExtra(Notifier.EXTRA_HOST_ID)
            vm.openSessionById(sid, hostId)
            intent.removeExtra(Notifier.EXTRA_SESSION_ID)
            intent.removeExtra(Notifier.EXTRA_HOST_ID)
            intent.removeExtra(Notifier.EXTRA_CONNECTION_GEN)
            intent.removeExtra(Notifier.EXTRA_EVENT_ID)
        }
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val uri = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                vm.handleSharedContent(text, listOfNotNull(uri))
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val uris = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                } else {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                }
                vm.handleSharedContent(text, uris)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.setForeground(true)
    }

    override fun onPause() {
        super.onPause()
        vm.setForeground(false)
    }
}

