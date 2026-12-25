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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.R
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.PairingFingerprint
import com.bslab.dshmuscle.data.PairingImportResult
import com.bslab.dshmuscle.data.PairingPayload
import com.bslab.dshmuscle.data.PairingTrustPolicy
import com.bslab.dshmuscle.data.isLocalDirectUrl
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
        val parsed = parseScannedPairing(text)
        if (parsed != null) {
            applyPairing(parsed)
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

    Box(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .constrainMaxWidth(layout.contentMaxWidthDp)
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 20.dp),
        ) {
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(androidx.compose.ui.graphics.Color(0xFF0E2148))
                    .border(1.dp, p.stroke, RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_launcher_whale_fg),
                    contentDescription = "DSH Muscle Go · BSLab",
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Column {
                Text("DSH Muscle Go · BSLab", style = MaterialTheme.typography.headlineSmall, color = p.text, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(2.dp))
                Text(
                    "独立第三方开源客户端 · 端到端加密直连电脑",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.muted,
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        // First-time 3-step onboarding card
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(p.card)
                .border(1.dp, p.stroke, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { showGuide = !showGuide },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.bolt, null, tint = p.accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("首次连接 · 3 步上手", style = MaterialTheme.typography.titleMedium, color = p.text, modifier = Modifier.weight(1f))
                Icon(if (showGuide) Icons.collapse else Icons.expand, null, tint = p.muted, modifier = Modifier.size(18.dp))
            }
            AnimatedVisibility(showGuide) {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    GuideStep("1", "电脑端 DSH 安装开源插件 ds-harness-remote（MIT）并开启远程连接")
                    GuideStep("2", "填写你自建或指定的中转服务器地址（如 https://relay.your-domain.com）")
                    GuideStep("3", "使用在该中转注册的邮箱和密码登录，即可安全直连电脑")
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    when {
                        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) -> {
                            pairingError = "这台设备没有可用相机，请改用「相册识别」或粘贴配对链接。"
                        }
                        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                            PackageManager.PERMISSION_GRANTED -> launchScan()
                        else -> runCatching { cameraPermLauncher.launch(Manifest.permission.CAMERA) }.onFailure {
                            pairingError = "无法申请相机权限，请改用「相册识别」或粘贴配对链接。"
                        }
                    }
                },
                enabled = !decodingImage,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
                modifier = Modifier.weight(1f),
            ) {
                Text("扫码配对", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = {
                    runCatching { albumLauncher.launch("image/*") }.onFailure {
                        pairingError = "无法打开相册，请直接粘贴配对链接。"
                    }
                },
                enabled = !decodingImage,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(if (decodingImage) "识别中…" else "相册识别", style = MaterialTheme.typography.labelMedium)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    val clip = clipboardManager.getText()?.text?.trim().orEmpty()
                    val parsed = if (clip.isNotEmpty()) parsePairingInput(clip) else null
                    if (parsed != null) {
                        applyPairing(parsed)
                    } else {
                        pairingDraft = clip
                        pairingError = if (clip.isNotEmpty()) "剪贴板内容不是有效的配对链接、JSON 或服务器地址，请手动修改。" else null
                        showPairingDialog = true
                    }
                },
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("粘贴配对链接 / 二维码内容", style = MaterialTheme.typography.labelMedium)
            }
        }
        if (isDirectConnection) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF1B5E20).copy(alpha = 0.16f))
                    .border(1.dp, Color(0xFF2E7D32).copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    "局域网零中转直连",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF2E7D32),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        if (!pairingHint.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(pairingHint!!, style = MaterialTheme.typography.labelSmall, color = p.accent)
        }
        if (!pairingError.isNullOrBlank() && !showPairingDialog) {
            Spacer(Modifier.height(6.dp))
            Text(pairingError!!, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(10.dp))
        Field(
            value = serverUrl,
            onChange = { serverUrl = it },
            label = "中转服务器地址（https://...）",
            modifier = Modifier.fillMaxWidth(),
            type = KeyboardType.Uri,
        )
        Spacer(Modifier.height(12.dp))
        Field(email, { email = it }, "邮箱", Modifier.fillMaxWidth(), KeyboardType.Email)
        Spacer(Modifier.height(12.dp))
        Field(
            password, { password = it }, "密码", Modifier.fillMaxWidth(), KeyboardType.Password,
            secret = true, onDone = { if (canLogin) onLogin(serverUrl, email, password) },
        )
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = { onLogin(serverUrl, email, password) },
            enabled = canLogin,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            if (state.busy) CircularProgressIndicator(Modifier.size(20.dp), color = p.ink, strokeWidth = 2.dp)
            else Text("登录连接", fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "开源协议：AGPL-3.0 · 兼容 ds-harness-remote (MIT) 协议，非官方产品。",
            style = MaterialTheme.typography.labelSmall,
            color = p.muted,
        )
        }
    }

    if (showPairingDialog) {
        val clipboard = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { showPairingDialog = false },
            title = { Text("导入配对内容") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "请粘贴 dshmuscle://pair?... 配对链接、JSON 文本或服务器地址（如 http://192.168.1.10:8080）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = p.muted,
                    )
                    Text(
                        "从剪贴板一键读取并识别",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(p.accent.copy(alpha = 0.14f))
                            .clickable {
                                val clip = clipboard.getText()?.text?.trim().orEmpty()
                                if (clip.isBlank()) {
                                    pairingError = "剪贴板为空，请先复制配对链接或服务器地址"
                                } else {
                                    pairingDraft = clip
                                    val parsed = parsePairingInput(clip)
                                    if (parsed != null) {
                                        applyPairing(parsed)
                                        showPairingDialog = false
                                    } else {
                                        pairingError = "已粘贴，但未识别到有效配对格式，请检查内容"
                                    }
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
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
                        val parsed = parsePairingInput(pairingDraft)
                        if (parsed != null) {
                            applyPairing(parsed)
                            showPairingDialog = false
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
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier
                .padding(top = 2.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(p.accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(num, style = MaterialTheme.typography.labelSmall, color = p.accent, fontWeight = FontWeight.Bold)
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.weight(1f))
    }
}

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
    type: KeyboardType,
    secret: Boolean = false,
    onDone: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = p.accent,
            unfocusedBorderColor = p.stroke,
            focusedContainerColor = p.card,
            unfocusedContainerColor = p.card,
            focusedTextColor = p.text,
            unfocusedTextColor = p.text,
            focusedLabelColor = p.accent,
            unfocusedLabelColor = p.muted,
        ),
        modifier = modifier,
    )
}
