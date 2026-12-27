@file:OptIn(ExperimentalLayoutApi::class)

package com.bslab.dshmuscle.ui

import android.net.Uri
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.collectAsState
import com.bslab.dshmuscle.phone.PhoneControlBridge
import com.bslab.dshmuscle.phone.PhoneControlStatus
import com.bslab.dshmuscle.phone.PhoneControlAuditOutcome
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.Link
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.AppUpdater
import com.bslab.dshmuscle.data.CustomThemePack
import com.bslab.dshmuscle.data.HostOpsPluginAvailability
import com.bslab.dshmuscle.data.LinkedDevice

@Composable
fun SettingsScreen(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val appVersion = remember(context) { AppUpdater.currentVersionName(context) }
    val previewDark = when (state.themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
    }
    var pendingServer by remember { mutableStateOf<String?>(null) }
    var showCustom by remember { mutableStateOf(false) }
    var customServer by remember { mutableStateOf("") }
    var confirmingLogout by remember { mutableStateOf(false) }
    var showLicenseDialog by remember { mutableStateOf(false) }
    var deletingTheme by remember { mutableStateOf<CustomThemePack?>(null) }
    var showRemoteThemes by remember { mutableStateOf(false) }

    val themePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) vm.importThemePack(uri)
    }

    Backdrop {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            TopBar(title = "设置", onBack = { vm.closeSettings() })

            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    Modifier
                        .constrainMaxWidth(layout.contentMaxWidthDp)
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                // Standalone top entry for desktop host update & restart
                val connectedHost = state.host
                val hostConnected = connectedHost != null && state.link == Link.Online
                val hostSubtitle = when {
                    connectedHost == null -> "未连接电脑 · 点击查看连接与维护引导"
                    state.link == Link.Online -> {
                        val ver = state.hostOps?.currentVersion?.let { " · v$it" }.orEmpty()
                        val updateTag = if (state.hostOps?.hasUpdate == true || state.hostOps?.pendingReadyToInstall == true) " · 有新版本" else ""
                        val pluginTag = if (state.hostOpsPluginStatus == HostOpsPluginAvailability.Missing) " · 未装插件" else ""
                        "当前连接：${connectedHost.name}$ver$updateTag$pluginTag"
                    }
                    state.link == Link.Reconnecting || state.link == Link.Connecting ->
                        "${connectedHost.name} · 正在连接/重连中"
                    else -> "${connectedHost.name} · 当前离线，点击查看引导"
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.card.copy(alpha = 0.94f))
                        .border(1.dp, if (hostConnected) p.accent.copy(alpha = 0.4f) else p.stroke, RoundedCornerShape(16.dp))
                        .clickable {
                            haptics?.click()
                            vm.openHostOps()
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background((if (hostConnected) p.accent else p.muted).copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.computer,
                            null,
                            tint = if (hostConnected) p.accent else p.muted,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("电脑端更新与重启", style = MaterialTheme.typography.titleSmall, color = p.text)
                            Dot(
                                when {
                                    hostConnected -> p.mint
                                    connectedHost != null -> p.amber
                                    else -> p.muted
                                },
                                size = 7,
                            )
                        }
                        Text(
                            hostSubtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        if (hostConnected) "进入" else "引导",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (hostConnected) p.accent else p.muted,
                    )
                    Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.size(18.dp))
                }

                // Appearance & Themes
                SectionHeader("外观与主题")
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.card.copy(alpha = 0.9f))
                        .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Light / Dark / Auto segmented control
                    SegmentedBar(
                        items = ThemeMode.entries,
                        selected = state.themeMode,
                        label = { it.label },
                        onSelect = vm::setThemeMode,
                    )

                    // Visual color theme cards (4 per row)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        maxItemsInEachRow = 4,
                    ) {
                        ThemePreset.entries.forEach { preset ->
                            ThemeSwatchCard(
                                label = preset.label,
                                pal = if (previewDark) preset.dark else preset.light,
                                selected = state.activeCustomThemeId == null && state.themePreset == preset,
                                onClick = { vm.setThemePreset(preset) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        // Fill last row slot for crisp 4-column alignment
                        val rem = (4 - ThemePreset.entries.size % 4) % 4
                        repeat(rem) { Spacer(Modifier.weight(1f)) }
                    }

                    // Imported DSH Go ThemePacks (.zip) + Import button
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "自定义主题包" + if (state.customThemes.isNotEmpty()) " (${state.customThemes.size})" else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Row(
                                Modifier
                                    .liquidPress()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(p.accent)
                                    .clickable {
                                        haptics?.click()
                                        showRemoteThemes = true
                                        vm.loadRemoteThemes()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.computer, null, tint = p.ink, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("从电脑同步", style = MaterialTheme.typography.labelMedium, color = p.ink)
                            }
                            Row(
                                Modifier
                                    .liquidPress()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(p.accent.copy(alpha = 0.14f))
                                    .clickable {
                                        haptics?.tick()
                                        themePicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.upload, null, tint = p.accent, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("本地导入", style = MaterialTheme.typography.labelMedium, color = p.accent)
                            }
                        }
                    }

                    if (state.customThemes.isNotEmpty()) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            maxItemsInEachRow = 3,
                        ) {
                            state.customThemes.forEach { pack ->
                                CustomThemeCard(
                                    pack = pack,
                                    dark = previewDark,
                                    selected = state.activeCustomThemeId == pack.id,
                                    onClick = { vm.selectCustomTheme(pack.id) },
                                    onDelete = { deletingTheme = pack },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            val cRem = (3 - state.customThemes.size % 3) % 3
                            repeat(cRem) { Spacer(Modifier.weight(1f)) }
                        }
                    }

                    HorizontalDivider(color = p.stroke)

                    // Font size segmented control
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("字号", style = MaterialTheme.typography.bodyMedium, color = p.text)
                        SegmentedBar(
                            items = FontScale.entries,
                            selected = state.fontScale,
                            label = { it.label },
                            onSelect = vm::setFontScale,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    HorizontalDivider(color = p.stroke)

                    // Chat display mode: Concise vs Detailed (ideal for mobile reading on the go)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("对话显示模式", style = MaterialTheme.typography.bodyMedium, color = p.text)
                        Text(
                            "简洁版只看输入、最终结果与交付文件，隐藏思考与工具调用；详细版展示完整过程",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                        )
                        SegmentedBar(
                            items = listOf(true to "简洁版", false to "详细版"),
                            selected = if (state.conciseMode) true to "简洁版" else false to "详细版",
                            label = { it.second },
                            onSelect = { (concise, _) -> vm.setConciseMode(concise) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    HorizontalDivider(color = p.stroke)

                    // Concise & Phone-Control Auto Voice Brief (TTS)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("简洁版与控机自动语音简报", style = MaterialTheme.typography.bodyMedium, color = p.text)
                                Text(
                                    "开启后由当前会话主模型同轮顺带生成口语简报（历史消息本地秒抽），走系统原生 TTS 压音播报，零额外 API 扣费",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = p.muted,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Switch(
                                checked = state.autoVoiceBriefEnabled,
                                onCheckedChange = { enabled ->
                                    vm.setAutoVoiceBriefEnabled(enabled)
                                    haptics?.tick()
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = p.ink,
                                    checkedTrackColor = p.accent,
                                    uncheckedThumbColor = p.muted,
                                    uncheckedTrackColor = p.cardHigh,
                                    uncheckedBorderColor = p.stroke,
                                ),
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text("播报语速", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            val rateItems = listOf(1.0f to "1.0x 舒缓", 1.15f to "1.15x 适中", 1.3f to "1.3x 干脆")
                            val selectedRate = rateItems.minByOrNull { kotlin.math.abs(it.first - state.ttsSpeechRate) } ?: rateItems[1]
                            SegmentedBar(
                                items = rateItems,
                                selected = selectedRate,
                                label = { it.second },
                                onSelect = { (rate, _) -> vm.setTtsSpeechRate(rate) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    HorizontalDivider(color = p.stroke)

                    // Lock-screen direct wake (Bluetooth remote / tablet desk stand mode)
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("锁屏免解锁直达（遥控器唤醒 / 支架模式）", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            Text(
                                "开启后平板息屏上锁仍可用蓝牙遥控器点亮直达当前对话并口播，切出其他软件仍受系统锁屏密码保护（外出携带建议关闭）",
                                style = MaterialTheme.typography.labelMedium,
                                color = p.muted,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = state.lockScreenDirectWakeEnabled,
                            onCheckedChange = { enabled ->
                                vm.setLockScreenDirectWakeEnabled(enabled)
                                haptics?.tick()
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = p.ink,
                                checkedTrackColor = p.accent,
                                uncheckedThumbColor = p.muted,
                                uncheckedTrackColor = p.cardHigh,
                                uncheckedBorderColor = p.stroke,
                            ),
                        )
                    }

                    HorizontalDivider(color = p.stroke)

                    // Default sidebar grouping preference
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("侧栏默认排布", style = MaterialTheme.typography.bodyMedium, color = p.text)
                        Text(
                            "设定左侧会话栏的默认视图，出门切换工作区更顺手",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                        )
                        SegmentedBar(
                            items = listOf("workspace" to "按工作区", "all" to "全部会话"),
                            selected = if (state.sessionViewMode == "workspace") "workspace" to "按工作区" else "all" to "全部会话",
                            label = { it.second },
                            onSelect = { (mode, _) -> vm.setSessionViewMode(mode) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    HorizontalDivider(color = p.stroke)

                    // Default permission for newly created sessions
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("新建会话默认完全访问", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            Text(
                                "开启后新建会话自动不限于当前工作区，可跨文件夹检索与操作",
                                style = MaterialTheme.typography.labelMedium,
                                color = p.muted,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = state.defaultFullAccess,
                            onCheckedChange = { enabled ->
                                vm.setDefaultFullAccess(enabled)
                                haptics?.tick()
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = p.ink,
                                checkedTrackColor = p.accent,
                                uncheckedThumbColor = p.muted,
                                uncheckedTrackColor = p.cardHigh,
                                uncheckedBorderColor = p.stroke,
                            ),
                        )
                    }

                    HorizontalDivider(color = p.stroke)

                    // Glass translucency slider
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("卡片通透度", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            Text(
                                "${(state.glassTranslucency * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = p.muted,
                            )
                        }
                        Slider(
                            value = state.glassTranslucency,
                            onValueChange = vm::setGlassTranslucency,
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = p.accent,
                                activeTrackColor = p.accent,
                                inactiveTrackColor = p.cardHigh,
                            ),
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("实感", style = MaterialTheme.typography.labelMedium, color = p.muted)
                            Text("通透", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        }
                    }

                    // Backdrop vividness slider
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("壁纸清晰度", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            Text(
                                "${(state.backdropVividness * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = p.muted,
                            )
                        }
                        Slider(
                            value = state.backdropVividness,
                            onValueChange = vm::setBackdropVividness,
                            valueRange = 0.2f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = p.accent,
                                activeTrackColor = p.accent,
                                inactiveTrackColor = p.cardHigh,
                            ),
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("柔和", style = MaterialTheme.typography.labelMedium, color = p.muted)
                            Text("清晰", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        }
                    }

                    HorizontalDivider(color = p.stroke)

                    // Touch ripple toggle
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("指尖光晕涟漪", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            Text("点击屏幕时跟随主题色绽开轻柔光学涟漪", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = state.touchRippleEnabled,
                            onCheckedChange = { enabled ->
                                vm.setTouchRippleEnabled(enabled)
                                haptics?.tick()
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = p.ink,
                                checkedTrackColor = p.accent,
                            ),
                        )
                    }
                }

                // Interaction & session cleanup
                SectionHeader("交互与会话清理")
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.card.copy(alpha = 0.9f))
                        .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("触感震动反馈", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            Text("操作按钮、切换标签、审批与发送时提供 4 档线性马达震感", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = state.hapticsEnabled,
                            onCheckedChange = { enabled ->
                                vm.setHapticsEnabled(enabled)
                                if (enabled) haptics?.confirm(force = true)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = p.ink,
                                checkedTrackColor = p.accent,
                            ),
                        )
                    }

                    HorizontalDivider(color = p.stroke)

                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("轻提示音效", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            Text("回复完成、审批到来与异常时播放清脆短音（零体积原生引擎）", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = state.soundEffectsEnabled,
                            onCheckedChange = vm::setSoundEffectsEnabled,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = p.ink,
                                checkedTrackColor = p.accent,
                            ),
                        )
                    }

                    HorizontalDivider(color = p.stroke)

                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { haptics?.tick(); vm.openDiagnostics() }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("连接与保活一键诊断", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            Text("实测中继延迟、检查电池白名单、通知、装包与麦克风权限", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        }
                        Text("检测", style = MaterialTheme.typography.labelMedium, color = p.accent)
                    }

                    HorizontalDivider(color = p.stroke)

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("超期自动归档", style = MaterialTheme.typography.bodyMedium, color = p.text)
                        Text("自动归档长时间无动态且未置顶、非运行中、无待审批的旧会话", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        val archiveOptions = listOf(0 to "关闭", 3 to "3天", 5 to "5天", 7 to "7天")
                        SegmentedBar(
                            items = archiveOptions,
                            selected = archiveOptions.firstOrNull { it.first == state.autoArchiveDays } ?: archiveOptions.last(),
                            label = { it.second },
                            onSelect = { (days, _) -> vm.setAutoArchiveDays(days) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    OutlinedButton(
                        onClick = { haptics?.click(); vm.archiveStaleSessions(manual = true) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, p.stroke),
                    ) {
                        Icon(Icons.archive, null, tint = p.accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("立即清理超期会话", color = p.accent, style = MaterialTheme.typography.bodyMedium)
                    }
                }

                // System notifications & lockscreen quick actions
                NotificationSettings(
                    crossHostAlertsEnabled = state.crossHostAlertsEnabled,
                    onCrossHostAlertsChange = vm::setCrossHostAlertsEnabled,
                )

                // Relay server
                SectionHeader("中转服务器")
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.card.copy(alpha = 0.9f))
                        .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            state.server.removePrefix("https://").removePrefix("http://").ifBlank { "未配置" },
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono),
                            color = p.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            if (state.busy) "检测中…" else "测速",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(p.accent.copy(alpha = 0.14f))
                                .clickable(enabled = !state.busy && state.server.isNotBlank()) { vm.checkServerHealth() }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (showCustom) "收起" else "更换",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(p.cardHigh)
                                .clickable { showCustom = !showCustom }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }

                    if (showCustom) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field(
                                value = customServer,
                                onChange = { customServer = it },
                                label = "https://你的中转服务器",
                                modifier = Modifier.weight(1f),
                                type = KeyboardType.Uri,
                            )
                            Button(
                                onClick = {
                                    val target = customServer.trim()
                                    if (target.startsWith("http://") || target.startsWith("https://")) {
                                        pendingServer = target
                                    } else {
                                        vm.showError("地址需以 https:// 或 http:// 开头")
                                    }
                                },
                                enabled = customServer.isNotBlank() && !state.busy,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.ink),
                            ) { Text("切换") }
                        }
                    }
                }

                // Current host & account
                SectionHeader("设备与账号")
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.card.copy(alpha = 0.9f))
                        .border(1.dp, p.stroke, RoundedCornerShape(16.dp)),
                ) {
                    state.host?.let { host ->
                        SettingActionRow("当前电脑", host.name, actionLabel = "切换") { vm.leaveHost() }
                        HorizontalDivider(color = p.stroke, modifier = Modifier.padding(horizontal = 12.dp))
                        host.fingerprint?.takeIf { it.isNotBlank() }?.let { fp ->
                            SettingActionRow("设备指纹", fp.take(16) + "…", actionLabel = "重置", actionColor = p.amber) { vm.forgetCurrentHostPin() }
                            HorizontalDivider(color = p.stroke, modifier = Modifier.padding(horizontal = 12.dp))
                        }
                    }
                    SettingActionRow("账号", state.account ?: "未登录")
                }

                // Online devices (DeviceHub linkage)
                if (state.devices.isNotEmpty()) {
                    SectionHeader("在线设备 (${state.devices.size})")
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(p.card.copy(alpha = 0.9f))
                            .border(1.dp, p.stroke, RoundedCornerShape(16.dp)),
                    ) {
                        state.devices.forEachIndexed { idx, dev ->
                            if (idx > 0) HorizontalDivider(color = p.stroke, modifier = Modifier.padding(horizontal = 12.dp))
                            DeviceRow(dev) { vm.logoutDevice(dev.id) }
                        }
                    }
                }

                if (state.account != null) {
                    OutlinedButton(
                        onClick = { confirmingLogout = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, p.danger.copy(alpha = 0.45f)),
                    ) {
                        Icon(Icons.logout, null, tint = p.danger, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("退出登录", color = p.danger, style = MaterialTheme.typography.bodyMedium)
                    }
                }

                // AI remote phone control (experimental)
                PhoneControlSection(p)

                // About & open-source compliance
                SectionHeader("关于")
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.card.copy(alpha = 0.9f))
                        .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("DSH Muscle Go · BSLab v$appVersion", style = MaterialTheme.typography.titleMedium, color = p.text)
                    Text(
                        "独立从零开发的原生第三方开源客户端（AGPL-3.0），兼容 MIT 开源协议的 ds-harness-remote 远程协议。非 DeepSeek 官方产品，亦非 DSH Go 衍生版。",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                    )
                    HorizontalDivider(color = p.stroke)
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("自动检查更新", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            Text("每 6 小时匿名只读查询 GitHub Releases，含 ETag 缓存，零追踪", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = state.autoUpdateEnabled,
                            onCheckedChange = { enabled ->
                                vm.setAutoUpdateEnabled(enabled)
                                haptics?.tick()
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = p.ink,
                                checkedTrackColor = p.accent,
                            ),
                        )
                    }
                    state.ignoredUpdateVersion?.let { ignored ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("已忽略新版本 v$ignored", style = MaterialTheme.typography.labelMedium, color = p.muted)
                            Text(
                                "恢复提醒",
                                style = MaterialTheme.typography.labelMedium,
                                color = p.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(p.accent.copy(alpha = 0.14f))
                                    .clickable { vm.clearIgnoredUpdateVersion() }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val hasUpdate = state.availableUpdate != null
                        OutlinedButton(
                            onClick = {
                                if (hasUpdate) {
                                    vm.openUpdateDialog()
                                } else {
                                    vm.openUpdateDialog()
                                    vm.checkForAppUpdate(manual = true)
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, if (hasUpdate) p.accent else p.stroke),
                        ) {
                            Text(
                                state.availableUpdate?.let { "发现 ${it.tag}" } ?: "检查更新",
                                style = MaterialTheme.typography.labelMedium,
                                color = p.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = { showLicenseDialog = true },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, p.stroke),
                        ) {
                            Text("开源协议", style = MaterialTheme.typography.labelMedium, color = p.text)
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                }
            }
        }
    }

    if (showRemoteThemes) {
        Sheet(onDismiss = { showRemoteThemes = false }) {
            SheetTitle("从电脑同步主题", "按最新制作时间排序，点一下直接套用")
            if (state.remoteThemesLoading) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("正在读取电脑上的主题列表…", style = MaterialTheme.typography.bodyMedium, color = p.muted)
                }
            } else if (state.remoteThemes.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.remoteThemesError ?: "暂未找到可同步的主题包", style = MaterialTheme.typography.bodyMedium, color = p.muted)
                    Text("可将主题包 .zip 放在电脑工作区的 themes/ 或 plugins/dsh-live-theme/dist/ 目录下，再点重新扫描", style = MaterialTheme.typography.labelMedium, color = p.muted)
                    OutlinedButton(
                        onClick = { haptics?.tick(); vm.loadRemoteThemes() },
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("重新扫描", color = p.accent) }
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.remoteThemes.forEach { pack ->
                        val syncing = state.remoteThemesSyncingPath == pack.path
                        val sizeMb = if (pack.sizeBytes > 0L) String.format("%.1f MB", pack.sizeBytes / (1024.0 * 1024.0)) else ""
                        val meta = listOfNotNull(pack.kind.takeIf { it.isNotBlank() }, sizeMb.takeIf { it.isNotBlank() }).joinToString(" · ")
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .liquidPress()
                                .clip(RoundedCornerShape(14.dp))
                                .background(p.cardHigh.copy(alpha = 0.65f))
                                .border(1.dp, if (syncing) p.accent else p.stroke, RoundedCornerShape(14.dp))
                                .clickable(enabled = state.remoteThemesSyncingPath == null) {
                                    haptics?.click()
                                    vm.syncRemoteTheme(pack) {
                                        haptics?.confirm()
                                        showRemoteThemes = false
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(pack.title, style = MaterialTheme.typography.titleSmall, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (meta.isNotEmpty()) {
                                    Text(meta, style = MaterialTheme.typography.labelSmall, color = p.accent)
                                }
                                if (pack.description.isNotBlank()) {
                                    Text(pack.description, style = MaterialTheme.typography.labelSmall, color = p.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(
                                if (syncing) "同步中…" else "套用",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (syncing) p.muted else p.accent,
                            )
                        }
                    }
                    state.remoteThemesError?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = p.danger, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }

    if (showLicenseDialog) {
        val licenseText = remember {
            runCatching {
                val notice = context.assets.open("NOTICE.txt").bufferedReader().use { it.readText() }
                val agpl = context.assets.open("LICENSE.txt").bufferedReader().use { it.readText() }
                "$notice\n\n==============================\n\n$agpl"
            }.getOrDefault("GNU AGPL-3.0 & MIT (ds-harness-remote)")
        }
        AlertDialog(
            onDismissRequest = { showLicenseDialog = false },
            containerColor = p.card,
            title = { Text("开源协议与第三方声明", color = p.text) },
            text = {
                Column(Modifier.height(360.dp).verticalScroll(rememberScrollState())) {
                    Text(licenseText, style = MaterialTheme.typography.labelSmall, color = p.muted)
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicenseDialog = false }) {
                    Text("关闭", color = p.accent)
                }
            },
        )
    }

    pendingServer?.let { url ->
        ConfirmDialog(
            title = "切换节点",
            body = "切到 $url 后需重新登录。",
            action = "切换",
            danger = false,
            onConfirm = {
                vm.closeSettings()
                vm.switchServerAndRelogin(url)
            },
            onDismiss = { pendingServer = null },
        )
    }
    if (confirmingLogout) {
        ConfirmDialog(
            title = "退出登录",
            body = "将断开当前连接并清除本地凭证。",
            action = "退出",
            danger = true,
            onConfirm = { vm.logout() },
            onDismiss = { confirmingLogout = false },
        )
    }
    deletingTheme?.let { pack ->
        ConfirmDialog(
            title = "删除主题包",
            body = "删除「${pack.name}」？",
            action = "删除",
            danger = true,
            onConfirm = { vm.deleteCustomTheme(pack.id) },
            onDismiss = { deletingTheme = null },
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = LocalPalette.current.muted,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
    )
}

@Composable
fun <T> SegmentedBar(
    items: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(p.cardHigh)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        items.forEach { item ->
            val active = item == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (active) p.card else androidx.compose.ui.graphics.Color.Transparent)
                    .border(
                        width = if (active) 1.dp else 0.dp,
                        color = if (active) p.accent.copy(alpha = 0.5f) else androidx.compose.ui.graphics.Color.Transparent,
                        shape = RoundedCornerShape(9.dp),
                    )
                    .clickable { haptics?.tick(); onSelect(item) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(item),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (active) p.accent else p.muted,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ThemeSwatchCard(
    label: String,
    pal: Palette,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cur = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .clip(shape)
            .background(pal.ink)
            .border(if (selected) 2.dp else 1.dp, if (selected) pal.accent else cur.stroke, shape)
            .clickable(onClick = onClick)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(Modifier.size(16.dp).clip(CircleShape).background(pal.accent))
            if (selected) {
                Icon(Icons.check, null, tint = pal.accent, modifier = Modifier.size(14.dp))
            }
        }
        // Mini chat bubble preview bars
        Box(Modifier.fillMaxWidth(0.72f).height(5.dp).clip(CircleShape).background(pal.cardHigh))
        Box(
            Modifier.fillMaxWidth(),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(Modifier.fillMaxWidth(0.58f).height(5.dp).clip(CircleShape).background(pal.userBubble))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = pal.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CustomThemeCard(
    pack: CustomThemePack,
    dark: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pal = if (dark) pack.dark else pack.light
    val cur = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .clip(shape)
            .background(pal.ink)
            .border(if (selected) 2.dp else 1.dp, if (selected) pal.accent else cur.stroke, shape)
            .clickable(onClick = onClick)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(pal.accent))
            Icon(
                Icons.delete,
                "删除",
                tint = pal.muted,
                modifier = Modifier.size(15.dp).clickable(onClick = onDelete),
            )
        }
        Text(
            pack.name,
            style = MaterialTheme.typography.labelMedium,
            color = pal.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val activeBackdrop = if (dark) pack.backdropDark else pack.backdropLight
        Text(
            when {
                activeBackdrop?.extension?.lowercase() == "mp4" -> "动态视频"
                activeBackdrop != null -> "动态/壁纸"
                else -> "配色包"
            },
            style = MaterialTheme.typography.labelMedium,
            color = pal.accent,
            maxLines = 1,
        )
    }
}

@Composable
private fun DeviceRow(dev: LinkedDevice, onLogout: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(if (dev.live) p.mint else p.muted, size = 7)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(dev.label, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (dev.isCurrent) Text("本机", style = MaterialTheme.typography.labelMedium, color = p.accent)
            }
            val meta = listOfNotNull(dev.platform.ifEmpty { null }, relativeTime(dev.lastLoginAt).ifEmpty { null }).joinToString(" · ")
            if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1)
        }
        if (!dev.isCurrent) {
            Text(
                "下线",
                style = MaterialTheme.typography.labelMedium,
                color = p.danger,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.danger.copy(alpha = 0.14f))
                    .clickable(onClick = onLogout)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun SettingActionRow(
    label: String,
    value: String,
    actionLabel: String? = null,
    actionColor: androidx.compose.ui.graphics.Color = LocalPalette.current.accent,
    onAction: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.width(72.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (actionLabel != null && onAction != null) {
            Text(
                actionLabel,
                style = MaterialTheme.typography.labelMedium,
                color = actionColor,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(actionColor.copy(alpha = 0.14f))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun PhoneControlSection(p: Palette) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var resumeTick by remember { mutableStateOf(0) }
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, ev ->
            if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                resumeTick++
                PhoneControlBridge.syncOverlayService()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    val ui by PhoneControlBridge.ui.collectAsState()
    val a11yOn = remember(resumeTick, ui.serviceConnected) {
        ui.serviceConnected || PhoneControlBridge.isAccessibilityEnabledInSettings(context)
    }
    SectionHeader("AI 远程操作手机（实验）")
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(p.card.copy(alpha = 0.9f))
            .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("允许电脑端 AI 控制本机", style = MaterialTheme.typography.bodyMedium, color = p.text)
                Text(
                    when (ui.status) {
                        PhoneControlStatus.OFF -> "状态：未开启"
                        PhoneControlStatus.STANDBY -> "状态：待命"
                        PhoneControlStatus.RUNNING -> "状态：正在执行"
                        PhoneControlStatus.STOPPED -> "状态：已急停（重新打开开关可恢复）"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = p.muted,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = ui.enabled,
                onCheckedChange = { PhoneControlBridge.setEnabled(it) },
                colors = SwitchDefaults.colors(checkedThumbColor = p.ink, checkedTrackColor = p.accent),
            )
        }
        HorizontalDivider(color = p.stroke)
        PhoneOverlayToggleRow(p, ui.overlayEnabled)
        HorizontalDivider(color = p.stroke)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (a11yOn) "无障碍服务：已连接" else "无障碍服务：未开启",
                style = MaterialTheme.typography.bodyMedium,
                color = if (a11yOn) p.text else p.muted,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("前往开启无障碍") }
        }
        OutlinedButton(
            onClick = { PhoneControlBridge.emergencyStop("user") },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("急停") }
        HorizontalDivider(color = p.stroke)
        PhoneControlSelfCheck(p, a11yOn, ui.status, resumeTick)
        HorizontalDivider(color = p.stroke)
        PhoneControlAuditList(p)
        Text(
            "支付、转账、删除、卸载与系统权限操作需要你在手机上手动确认（30 秒未确认自动拒绝）；微信与企微、钉钉、飞书、QQ、WPS 里的普通「发送」已放行，但微信转账、红包、支付仍会拦截。密码输入框内容不会上传。",
            style = MaterialTheme.typography.labelMedium,
            color = p.muted,
        )
        if (LocalWindowLayout.current.isTablet) {
            Text(
                "平板端建议保持关闭，以免与已开启 AI 控机的手机互相抢占控机通道。",
                style = MaterialTheme.typography.labelSmall,
                color = p.amber,
            )
        }
    }
}

private fun openOverlayPermissionSettings(context: android.content.Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

@Composable
private fun PhoneOverlayToggleRow(p: Palette, enabled: Boolean) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("全局悬浮语音球（按住说话松手直发）", style = MaterialTheme.typography.bodyMedium, color = p.text)
            Text("不用时可在通知栏或系统下拉快捷磁贴「AI 语音球」一键隐藏/呼出（隐藏后后台控机仍在线）", style = MaterialTheme.typography.labelMedium, color = p.muted)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = enabled,
            onCheckedChange = {
                PhoneControlBridge.setOverlayEnabled(it)
                if (it && !Settings.canDrawOverlays(context)) openOverlayPermissionSettings(context)
            },
            colors = SwitchDefaults.colors(checkedThumbColor = p.ink, checkedTrackColor = p.accent),
        )
    }
}

@Composable
private fun SelfCheckLamp(p: Palette, ok: Boolean, label: String, state: String, onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (ok) p.mint else p.amber))
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f))
        Text(state, style = MaterialTheme.typography.labelMedium, color = if (ok) p.muted else p.amber)
    }
}

@Composable
private fun PhoneControlSelfCheck(p: Palette, a11yOn: Boolean, status: PhoneControlStatus, resumeTick: Int) {
    val context = LocalContext.current
    val pm = context.getSystemService(android.os.PowerManager::class.java)
    val batteryOk = remember(resumeTick) { pm?.isIgnoringBatteryOptimizations(context.packageName) == true }
    val notifOk = remember(resumeTick) { androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val overlayOk = remember(resumeTick) { Settings.canDrawOverlays(context) }
    val switchOk = status == PhoneControlStatus.STANDBY || status == PhoneControlStatus.RUNNING
    Column(Modifier.fillMaxWidth()) {
        Text("五灯自检", style = MaterialTheme.typography.labelMedium, color = p.muted)
        SelfCheckLamp(p, a11yOn, "无障碍服务", if (a11yOn) "已开启" else "未开启") {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        SelfCheckLamp(p, batteryOk, "电池保活（防切后台卡慢）", if (batteryOk) "已允许后台无限制" else "必开：点击一键允许后台运行") {
            val directOk = runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.isSuccess
            if (!directOk) {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
        SelfCheckLamp(p, notifOk, "通知权限", if (notifOk) "已开启" else "未开启")
        SelfCheckLamp(p, overlayOk, "悬浮窗权限", if (overlayOk) "已开启" else "未开启（点击设置）") {
            openOverlayPermissionSettings(context)
        }
        SelfCheckLamp(
            p, switchOk, "控机开关",
            when (status) {
                PhoneControlStatus.STANDBY -> "待命"
                PhoneControlStatus.RUNNING -> "运行中"
                PhoneControlStatus.STOPPED -> "已急停"
                PhoneControlStatus.OFF -> "未开启"
            },
        )
    }
}

@Composable
private fun PhoneControlAuditList(p: Palette) {
    val entries by PhoneControlBridge.auditEntries.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    val fmt = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
            Text(
                "最近操作记录（最多 20 条）${if (entries.isEmpty()) "" else " · ${entries.size}"}",
                style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f),
            )
            Text(if (expanded) "收起" else "展开", style = MaterialTheme.typography.labelMedium, color = p.muted)
        }
        if (expanded) {
            if (entries.isEmpty()) {
                Text("暂无控机记录", style = MaterialTheme.typography.labelMedium, color = p.muted)
            } else {
                entries.forEach { e ->
                    val (label, color) = when (e.outcome) {
                        PhoneControlAuditOutcome.ALLOWED -> "放行" to p.mint
                        PhoneControlAuditOutcome.CONFIRMED -> "已确认" to p.accent
                        PhoneControlAuditOutcome.DENIED -> "已拒绝" to p.danger
                        PhoneControlAuditOutcome.FAILED -> "失败" to p.amber
                    }
                    val target = listOf(e.packageName, e.targetSummary).filter { it.isNotBlank() }.joinToString(" · ")
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(fmt.format(java.util.Date(e.timestampMs)), style = MaterialTheme.typography.labelMedium, color = p.muted)
                        Spacer(Modifier.width(6.dp))
                        Text(e.action, style = MaterialTheme.typography.labelMedium, color = p.text)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            target, style = MaterialTheme.typography.labelMedium, color = p.muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                        Text(label, style = MaterialTheme.typography.labelMedium, color = color)
                    }
                }
            }
            if (entries.isNotEmpty()) {
                TextButton(onClick = { PhoneControlBridge.clearAuditLog() }) { Text("清空记录") }
            }
        }
    }
}
