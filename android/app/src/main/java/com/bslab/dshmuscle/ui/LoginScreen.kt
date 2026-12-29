package com.bslab.dshmuscle.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.bslab.dshmuscle.PairingCaptureActivity
import com.bslab.dshmuscle.data.QrImageDecoder
import com.bslab.dshmuscle.data.QrImageResult
import com.bslab.dshmuscle.data.parseScannedPairing
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.MISSING_RELAY_SERVER_MESSAGE
import com.bslab.dshmuscle.data.PairingFingerprint
import com.bslab.dshmuscle.data.PairingImportResult
import com.bslab.dshmuscle.data.PairingPayload
import com.bslab.dshmuscle.data.PairingTrustPolicy
import com.bslab.dshmuscle.data.isLocalDirectUrl
import com.bslab.dshmuscle.data.isMissingRelayServerPairing
import com.bslab.dshmuscle.data.parsePairingInput

@Composable
fun LoginScreen(
    state: UiState,
    onLogin: (String, String, String) -> Unit,
    initialPairing: PairingPayload? = null,
    onImportPairing: ((PairingPayload) -> PairingImportResult)? = null,
    onPairingConsumed: () -> Unit = {},
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val clipboardManager = LocalClipboardManager.current
    var serverUrl by rememberSaveable(state.server) { mutableStateOf(state.server) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember(serverUrl) { mutableStateOf("") }
    var showGuide by rememberSaveable { mutableStateOf(state.server.isBlank()) }
    var pairingHint by remember { mutableStateOf<String?>(null) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var showPairingDialog by remember { mutableStateOf(false) }
    var pairingDraft by remember { mutableStateOf("") }
    val isDirectConnection = remember(serverUrl) { isLocalDirectUrl(serverUrl) }
    val canLogin = serverUrl.isNotBlank() && email.isNotBlank() && password.isNotEmpty() && !state.busy
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var decodingImage by remember { mutableStateOf(false) }

    fun applyPairing(payload: PairingPayload, alreadyImported: Boolean = false) {
        // The fingerprint is only a promise to check later; nothing is pinned or trusted here.
        val canonical: String?
        if (alreadyImported) {
            canonical = PairingFingerprint.normalize(payload.fingerprint)
        } else {
            val result = onImportPairing?.invoke(payload)
            if (result is PairingImportResult.Rejected) {
                pairingHint = null
                pairingError = result.message
                return
            }
            canonical = (result as? PairingImportResult.Accepted)?.expectation?.fingerprint
        }
        // A password typed for another server must never travel to the server of an imported link.
        if (!PairingTrustPolicy.sameServer(serverUrl, payload.server)) password = ""
        serverUrl = payload.server
        if (!payload.email.isNullOrBlank()) {
            email = payload.email
        }
        pairingError = null
        pairingHint = buildString {
            append("已导入配对配置")
            if (!payload.hostName.isNullOrBlank()) {
                append("：").append(payload.hostName)
            }
            if (canonical != null) {
                append("（指纹 ").append(canonical).append(" 待核对：连接电脑时必须一致，并需你手动确认）")
            } else {
                append("（链接未带指纹，连接电脑时请手动核对）")
            }
        }
    }

    // 扫码与相册识别共用：只解析并填入表单，不自动登录；失败提示不含二维码正文。
    fun handleScannedText(text: String?) {
        val parsed = parseScannedPairing(text, fallbackServer = serverUrl)
        if (parsed != null) {
            applyPairing(parsed)
        } else if (isMissingRelayServerPairing(text)) {
            pairingHint = null
            pairingError = MISSING_RELAY_SERVER_MESSAGE
        } else {
            pairingHint = null
            pairingError = "这不是有效的 DSH 配对二维码，请在电脑端重新生成，或改用粘贴配对链接。"
        }
    }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        if (result.originalIntent?.hasExtra("MISSING_CAMERA_PERMISSION") == true) {
            pairingError = "未授予相机权限，无法扫码。可改用「相册识别」或粘贴配对链接。"
        } else {
            val contents = result.contents
            if (contents != null) handleScannedText(contents)
        }
    }

    fun launchScan() {
        val options = ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("将电脑端的配对二维码放入框内")
            .setBeepEnabled(false)
            .setBarcodeImageEnabled(false)
            .setOrientationLocked(false)
            .setCaptureActivity(PairingCaptureActivity::class.java)
        runCatching { scanLauncher.launch(options) }.onFailure {
            pairingError = "无法打开扫码界面，请改用「相册识别」或粘贴配对链接。"
        }
    }

    val cameraPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            launchScan()
        } else {
            pairingError = "未授予相机权限，无法扫码。可改用「相册识别」或粘贴配对链接。"
        }
    }

    val albumLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            decodingImage = true
            pairingError = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { QrImageDecoder.decode(context.contentResolver, uri) }
                        .getOrDefault(QrImageResult.Unreadable)
                }
                decodingImage = false
                when (result) {
                    is QrImageResult.Found -> handleScannedText(result.text)
                    QrImageResult.NotFound -> {
                        pairingHint = null
                        pairingError = "没有在这张图片里找到二维码，请换一张更清晰的截图，或直接粘贴配对链接。"
                    }
                    QrImageResult.Unreadable -> {
                        pairingHint = null
                        pairingError = "无法读取这张图片，请换一张，或直接粘贴配对链接。"
                    }
                }
            }
        }
    }

    LaunchedEffect(initialPairing) {
        if (initialPairing != null) {
            applyPairing(initialPairing, alreadyImported = true)
            onPairingConsumed()
        }
    }

    LightStatusBarIcons(active = LocalBackdropMedia.current == null)
    val wallpaper = LocalBackdropMedia.current != null

    fun startScan() {
        when {
            !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) -> {
                pairingError = "这台设备没有可用相机，请改用「从相册识别」或粘贴配对链接。"
            }
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> launchScan()
            else -> runCatching { cameraPermLauncher.launch(Manifest.permission.CAMERA) }.onFailure {
                pairingError = "无法申请相机权限，请改用「从相册识别」或粘贴配对链接。"
            }
        }
    }

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(if (layout.isCompactHeight) 96.dp else 252.dp)
                .let { if (wallpaper) it else it.drawBehind { drawHeroLight(p.hero) } },
        ) {
            if (!layout.isCompactHeight) {
                WhaleTail(working = false, modifier = Modifier.align(Alignment.TopEnd).padding(top = 42.dp, end = 16.dp).size(204.dp, 197.dp))
            }
            CenteredMaxWidth(layout.contentMaxWidthDp, Modifier.align(Alignment.BottomCenter)) {
                Column(Modifier.padding(start = 22.dp, bottom = 46.dp)) {
                    val main = if (wallpaper) p.text else Color(0xFFEAF4FA)
                    Text("连接你的电脑", style = MaterialTheme.typography.headlineMedium, color = main)
                    Text("端到端加密，第三方开源客户端", style = MaterialTheme.typography.bodySmall, color = main.copy(alpha = 0.78f))
                }
            }
            if (!wallpaper) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(26.dp).background(p.ink, RoundedCornerShape(topStart = Radius.l, topEnd = Radius.l)))
            }
        }
        CenteredMaxWidth(layout.contentMaxWidthDp) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 20.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SoftButton("扫码连接", ::startScan, Modifier.fillMaxWidth(), tone = Tone.Primary, icon = Icons.camera, enabled = !decodingImage, height = 52.dp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SoftButton(
                        "从相册识别",
                        {
                            runCatching { albumLauncher.launch("image/*") }.onFailure { pairingError = "无法打开相册，请直接粘贴配对链接。" }
                        },
                        Modifier.weight(1f),
                        icon = Icons.image,
                        busy = decodingImage,
                        height = 46.dp,
                    )
                    SoftButton(
                        "粘贴链接",
                        {
                            val clip = clipboardManager.getText()?.text?.trim().orEmpty()
                            val parsed = if (clip.isNotEmpty()) parsePairingInput(clip, fallbackServer = serverUrl) else null
                            if (parsed != null) {
                                applyPairing(parsed)
                            } else {
                                pairingDraft = clip
                                pairingError = when {
                                    clip.isEmpty() -> null
                                    isMissingRelayServerPairing(clip) -> MISSING_RELAY_SERVER_MESSAGE
                                    else -> "剪贴板内容不是有效的配对链接、JSON 或服务器地址，请手动修改。"
                                }
                                showPairingDialog = true
                            }
                        },
                        Modifier.weight(1f),
                        icon = Icons.link,
                        height = 46.dp,
                    )
                }
                pairingHint?.takeIf { it.isNotBlank() }?.let { NoticeBar(it, tone = Tone.Soft, icon = Icons.check) }
                if (!showPairingDialog) pairingError?.takeIf { it.isNotBlank() }?.let { NoticeBar(it, tone = Tone.Danger, icon = Icons.warning) }

                SectionLabel("或者自己填", Modifier.padding(start = 6.dp, top = 8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(serverUrl, { serverUrl = it }, "中转服务器地址，https:// 开头", Modifier.fillMaxWidth(), KeyboardType.Uri)
                    if (isDirectConnection) Text("局域网直连，不经过中转服务器", style = MaterialTheme.typography.bodySmall, color = p.mint, modifier = Modifier.padding(start = 6.dp))
                    Field(email, { email = it }, "邮箱", Modifier.fillMaxWidth(), KeyboardType.Email)
                    Field(
                        password, { password = it }, "密码", Modifier.fillMaxWidth(), KeyboardType.Password,
                        secret = true, onDone = { if (canLogin) onLogin(serverUrl, email, password) },
                    )
                }
                SoftButton("登录", { onLogin(serverUrl, email, password) }, Modifier.fillMaxWidth(), tone = Tone.Primary, enabled = canLogin || state.busy, busy = state.busy, height = 52.dp)
                TextAction(if (showGuide) "收起步骤" else "第一次用？看三步怎么连", { showGuide = !showGuide }, color = p.text2)
                AnimatedVisibility(showGuide) {
                    RowGroup(inset = 52.dp) {
                        row { GuideStep("1", "在电脑的 DSH 里安装远程插件 ds-harness-remote，打开远程连接") }
                        row { GuideStep("2", "用电脑上显示的二维码扫码，或填写中转服务器地址") }
                        row { GuideStep("3", "用在这个服务器上注册的邮箱和密码登录") }
                    }
                }
            }
        }
    }

    if (showPairingDialog) {
        val clipboard = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { showPairingDialog = false },
            containerColor = p.card,
            shape = Radius.large,
            title = { Text("导入配对内容", style = MaterialTheme.typography.titleLarge, color = p.text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "请粘贴 dshmuscle://pair?... 配对链接、JSON 文本或服务器地址（如 http://192.168.1.10:8080）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = p.muted,
                    )
                    TextAction("读取剪贴板", {
                        val clip = clipboard.getText()?.text?.trim().orEmpty()
                        if (clip.isBlank()) {
                            pairingError = "剪贴板是空的，请先复制配对链接或服务器地址"
                        } else {
                            pairingDraft = clip
                            val parsed = parsePairingInput(clip, fallbackServer = serverUrl)
                            if (parsed != null) {
                                applyPairing(parsed)
                                showPairingDialog = false
                            } else if (isMissingRelayServerPairing(clip)) {
                                pairingError = MISSING_RELAY_SERVER_MESSAGE
                            } else {
                                pairingError = "已粘贴，但不像配对内容，请检查一下"
                            }
                        }
                    }, icon = Icons.copy)
                    OutlinedTextField(
                        value = pairingDraft,
                        onValueChange = {
                            pairingDraft = it
                            pairingError = null
                        },
                        placeholder = { Text("dshmuscle://pair?server=...") },
                        singleLine = false,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                        shape = Radius.small,
                    )
                    if (!pairingError.isNullOrBlank()) {
                        Text(
                            pairingError!!,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val parsed = parsePairingInput(pairingDraft, fallbackServer = serverUrl)
                        if (parsed != null) {
                            applyPairing(parsed)
                            showPairingDialog = false
                        } else if (isMissingRelayServerPairing(pairingDraft)) {
                            pairingError = MISSING_RELAY_SERVER_MESSAGE
                        } else {
                            pairingError = "无法识别该内容，请检查格式后重试。"
                        }
                    },
                ) {
                    Text("导入")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPairingDialog = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun GuideStep(num: String, text: String) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(num, style = MaterialTheme.typography.titleMedium, color = p.accent, modifier = Modifier.width(36.dp).padding(start = 6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f))
    }
}

/** Filled input without an outline until it has the focus. */
@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    type: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    onDone: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    var focused by remember { mutableStateOf(false) }
    val style = MaterialTheme.typography.bodyLarge.copy(color = p.text, lineHeight = 23.fsp)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(p.accent),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }, onNext = { defaultKeyboardAction(ImeAction.Next) }),
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(Radius.medium)
                    .background(p.cardHigh)
                    .border(1.5.dp, if (focused) p.accent else Color.Transparent, Radius.medium)
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) Text(label, style = style, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                inner()
            }
        },
    )
}
