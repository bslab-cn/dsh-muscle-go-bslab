package com.bslab.dshmuscle.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.Link
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.AppUpdater
import com.bslab.dshmuscle.data.CustomThemePack
import com.bslab.dshmuscle.data.HostOpsPluginAvailability
import com.bslab.dshmuscle.data.LinkedDevice
import com.bslab.dshmuscle.phone.PhoneControlAuditOutcome
import com.bslab.dshmuscle.phone.PhoneControlBridge
import com.bslab.dshmuscle.phone.PhoneControlStatus

private enum class SettingsPage(val title: String, val icon: ImageVector) {
    Root("设置", Icons.settings),
    Look("外观", Icons.palette),
    Text("文字与显示", Icons.text),
    Voice("朗读与声音", Icons.volumeUp),
    Alerts("通知与锁屏", Icons.bell),
    Sessions("会话与权限", Icons.archive),
    Network("连接与账号", Icons.link),
    Phone("AI 操作本机", Icons.phone),
    About("关于与更新", Icons.info),
}

private val RATES = listOf(1.0f to "慢", 1.15f to "适中", 1.3f to "快")

/** A short first page that shows what is set; the details live one tap deeper. */
@Composable
fun SettingsScreen(state: UiState, vm: AppViewModel) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.Root) }
    BackHandler(enabled = page != SettingsPage.Root) { page = SettingsPage.Root }
    val still = rememberReducedMotion()
    Backdrop {
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                if (still) {
                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                } else {
                    val dir = if (targetState == SettingsPage.Root) -1 else 1
                    (slideInHorizontally(tween(220)) { it / 10 * dir } + fadeIn(tween(180))) togetherWith fadeOut(tween(90))
                }
            },
            label = "settings",
        ) { shown ->
            PageFrame(shown.title, onBack = { if (shown == SettingsPage.Root) vm.closeSettings() else page = SettingsPage.Root }) {
                when (shown) {
                    SettingsPage.Root -> RootPage(state, vm) { page = it }
                    SettingsPage.Look -> LookPage(state, vm)
                    SettingsPage.Text -> TextPage(state, vm)
                    SettingsPage.Voice -> VoicePage(state, vm)
                    SettingsPage.Alerts -> AlertsPage(state, vm)
                    SettingsPage.Sessions -> SessionsPage(state, vm)
                    SettingsPage.Network -> NetworkPage(state, vm)
                    SettingsPage.Phone -> PhonePage()
                    SettingsPage.About -> AboutPage(state, vm)
                }
            }
        }
    }
}

@Composable
private fun PageFrame(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.back, "返回", onBack, size = 46.dp, iconSize = 23.dp)
            if (scroll.value > 60 || layout.isCompactHeight) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = p.text, modifier = Modifier.padding(start = 4.dp))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.constrainMaxWidth(layout.contentMaxWidthDp).fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 24.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (!layout.isCompactHeight) {
                    Text(title, style = MaterialTheme.typography.displaySmall, color = p.text, modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 4.dp))
                }
                content()
            }
        }
    }
}

@Composable
private fun ColumnScope.RootPage(state: UiState, vm: AppViewModel, open: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    val version = remember(context) { AppUpdater.currentVersionName(context) }
    val phone by PhoneControlBridge.ui.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    OnResume { tick++ }
    val notifications = remember(tick) { NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val p = LocalPalette.current

    HostCard(state, onOpen = vm::openHostOps)

    @Composable
    fun entry(page: SettingsPage, value: String, tone: androidx.compose.ui.graphics.Color = p.muted) =
        ListRow(page.title, icon = page.icon, value = value, valueColor = tone, chevron = true, onClick = { open(page) })

    RowGroup(inset = 52.dp) {
        row { entry(SettingsPage.Look, state.activeCustomTheme?.name ?: state.themePreset.label) }
        row { entry(SettingsPage.Text, state.fontScale.label) }
        row { entry(SettingsPage.Voice, if (state.autoVoiceBriefEnabled) "自动朗读" else "关闭") }
        row { entry(SettingsPage.Alerts, if (notifications) "已开启" else "未开启", if (notifications) p.muted else p.amber) }
    }
    RowGroup(inset = 52.dp) {
        row {
            entry(
                SettingsPage.Sessions,
                if (state.defaultFullAccess) "默认完全访问" else if (state.autoArchiveDays > 0) "${state.autoArchiveDays} 天后归档" else "不自动归档",
                if (state.defaultFullAccess) p.amber else p.muted,
            )
        }
        row {
            val (label, tone) = when {
                state.host == null -> "未连接" to p.muted
                state.link == Link.Online -> "正常" to p.muted
                state.link == Link.Offline -> "已断开" to p.danger
                else -> "重连中" to p.amber
            }
            entry(SettingsPage.Network, label, tone)
        }
        row {
            entry(
                SettingsPage.Phone,
                when (phone.status) {
                    PhoneControlStatus.OFF -> "未开启"
                    PhoneControlStatus.STANDBY -> "待命"
                    PhoneControlStatus.RUNNING -> "正在操作"
                    PhoneControlStatus.STOPPED -> "已急停"
                },
                if (phone.status == PhoneControlStatus.STOPPED) p.danger else p.muted,
            )
        }
    }
    RowGroup(inset = 52.dp) {
        row {
            val update = state.availableUpdate
            entry(SettingsPage.About, if (update != null) "可更新到 ${update.tag}" else version, if (update != null) p.accent else p.muted)
        }
    }
}

@Composable
private fun HostCard(state: UiState, onOpen: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val host = state.host
    val online = host != null && state.link == Link.Online
    val status = when {
        host == null -> "还没有连接电脑"
        online -> buildList {
            add("已连接")
            (state.hostOps?.currentVersion ?: host.harnessVersion)?.let { add("DSH $it") }
            if (state.hostOps?.hasUpdate == true || state.hostOps?.pendingReadyToInstall == true) add("有新版本")
            if (state.hostOpsPluginStatus == HostOpsPluginAvailability.Missing) add("缺维护插件")
        }.joinToString(" · ")
        state.link == Link.Offline -> "已断开"
        else -> "正在重连"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .panel(RoundedCornerShape(20.dp))
            .clickable { haptics?.tick(); onOpen() }
            .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(p.tint), contentAlignment = Alignment.Center) {
            Icon(Icons.computer, null, tint = p.accent, modifier = Modifier.size(23.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(host?.name ?: "电脑", style = MaterialTheme.typography.titleMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(if (online) p.mint else if (host == null) p.muted else p.amber, size = 7)
                Spacer(Modifier.width(6.dp))
                Text(status, style = MaterialTheme.typography.bodySmall, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(8.dp))
        Text("更新与重启", style = MaterialTheme.typography.bodyMedium, color = p.text2, maxLines = 1)
        Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.padding(start = 2.dp).size(18.dp))
    }
}

@Composable
private fun OnResume(block: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, ev -> if (ev == Lifecycle.Event.ON_RESUME) block() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
}

/** A labelled control that needs the full width: segmented choice or slider. */
@Composable
private fun ControlRow(title: String, subtitle: String? = null, value: String? = null, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Normal, fontSize = 16.fsp, color = p.text, modifier = Modifier.weight(1f))
            if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = p.muted)
        }
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = p.muted, modifier = Modifier.padding(top = 2.dp))
        Spacer(Modifier.height(10.dp))
        content()
    }
}

// ---- Look ------------------------------------------------------------------------------------

@Composable
private fun ColumnScope.LookPage(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val dark = when (state.themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
    }
    var deleting by remember { mutableStateOf<CustomThemePack?>(null) }
    var syncing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) vm.importThemePack(uri)
    }

    SegmentedBar(ThemeMode.entries, state.themeMode, { if (it == ThemeMode.System) "跟随系统" else it.label }, vm::setThemeMode, Modifier.fillMaxWidth())

    Column {
        SectionLabel("配色", Modifier.padding(start = 6.dp, bottom = 8.dp))
        Grid(ThemePreset.entries.toList(), columns = 4) { preset, m ->
            Swatch(
                name = preset.label,
                pal = if (dark) preset.dark else preset.light,
                selected = state.activeCustomThemeId == null && state.themePreset == preset,
                modifier = m,
            ) { haptics?.tick(); vm.setThemePreset(preset) }
        }
    }

    Column {
        SectionLabel("主题包", Modifier.padding(start = 6.dp, bottom = 8.dp))
        if (state.customThemes.isNotEmpty()) {
            Grid(state.customThemes, columns = 3) { pack, m ->
                PackSwatch(pack, dark, state.activeCustomThemeId == pack.id, { deleting = pack }, m) { haptics?.tick(); vm.selectCustomTheme(pack.id) }
            }
            Spacer(Modifier.height(10.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftButton("从电脑同步", { syncing = true; vm.loadRemoteThemes() }, Modifier.weight(1f), icon = Icons.computer, height = 46.dp)
            SoftButton("从手机导入", { picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }, Modifier.weight(1f), icon = Icons.upload, height = 46.dp)
        }
    }

    RowGroup {
        if (state.activeCustomTheme != null) {
            row {
                ControlRow("卡片通透度", value = "${(state.glassTranslucency * 100).toInt()}%") {
                    ThemedSlider(state.glassTranslucency, 0f..1f, vm::setGlassTranslucency)
                }
            }
            row {
                ControlRow("壁纸清晰度", value = "${(state.backdropVividness * 100).toInt()}%") {
                    ThemedSlider(state.backdropVividness, 0.2f..1f, vm::setBackdropVividness)
                }
            }
        }
        row { ToggleRow("触摸涟漪", state.touchRippleEnabled, vm::setTouchRippleEnabled, subtitle = "点屏幕时泛起一圈水波") }
    }

    if (syncing) RemoteThemesSheet(state, vm) { syncing = false }
    deleting?.let { pack ->
        ConfirmDialog("删除这个主题包？", "「${pack.name}」会从手机上删掉，电脑上的不受影响。", "删除", danger = true, onConfirm = { vm.deleteCustomTheme(pack.id) }) { deleting = null }
    }
}

@Composable
private fun ThemedSlider(value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    val p = LocalPalette.current
    Slider(
        value = value,
        onValueChange = onChange,
        valueRange = range,
        colors = SliderDefaults.colors(thumbColor = p.accent, activeTrackColor = p.accent, inactiveTrackColor = p.cardHigh),
    )
}

@Composable
private fun <T> Grid(items: List<T>, columns: Int, cell: @Composable (T, Modifier) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.chunked(columns).forEach { rowItems ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowItems.forEach { cell(it, Modifier.weight(1f)) }
                repeat(columns - rowItems.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** A tiny page in the colours it stands for. */
@Composable
private fun Swatch(name: String, pal: Palette, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(14.dp)
    Column(modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier
                .fillMaxWidth()
                .height(92.dp)
                .clip(shape)
                .background(pal.ink)
                .border(if (selected) 2.5.dp else 1.dp, if (selected) p.accent else p.stroke, shape),
        ) {
            Box(Modifier.fillMaxWidth().height(38.dp).drawBehind { drawHeroLight(pal.hero) })
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.align(Alignment.End).size(26.dp, 9.dp).clip(CircleShape).background(pal.userBubble))
                Box(Modifier.size(36.dp, 4.dp).clip(CircleShape).background(pal.muted.copy(alpha = 0.55f)))
                Box(Modifier.size(20.dp, 7.dp).clip(CircleShape).background(pal.accent))
            }
        }
        Text(
            name,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) p.accent else p.text2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    }
}

@Composable
private fun PackSwatch(pack: CustomThemePack, dark: Boolean, selected: Boolean, onDelete: () -> Unit, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    val backdrop = if (dark) pack.backdropDark else pack.backdropLight
    Box(modifier) {
        Column {
            Swatch(pack.name, if (dark) pack.dark else pack.light, selected, Modifier.fillMaxWidth(), onClick)
            Text(
                when {
                    backdrop?.extension?.lowercase() == "mp4" -> "动态壁纸"
                    backdrop != null -> "带壁纸"
                    else -> "配色"
                },
                style = MaterialTheme.typography.labelSmall,
                color = p.muted,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
        IconBtn(Icons.close, "删除主题包「${pack.name}」", onDelete, Modifier.align(Alignment.TopEnd), tint = androidx.compose.ui.graphics.Color.White, size = 36.dp, iconSize = 15.dp)
    }
}

@Composable
private fun RemoteThemesSheet(state: UiState, vm: AppViewModel, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Sheet(onDismiss, title = "电脑上的主题包", subtitle = "点一下就换上") {
        Column(Modifier.padding(horizontal = 8.dp)) {
            when {
                state.remoteThemesLoading -> Row(Modifier.padding(horizontal = 12.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(17.dp), color = p.accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("正在查找", style = MaterialTheme.typography.bodyMedium, color = p.text2)
                }
                state.remoteThemes.isEmpty() -> Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Text(state.remoteThemesError ?: "没有找到主题包", style = MaterialTheme.typography.bodyMedium, color = p.text)
                    Text(
                        "把主题包 .zip 放进电脑工作区的 themes 文件夹，再重新查找。",
                        style = MaterialTheme.typography.bodySmall,
                        color = p.muted,
                        modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                    )
                    SoftButton("重新查找", { vm.loadRemoteThemes() }, icon = Icons.refresh, height = 44.dp)
                }
                else -> {
                    state.remoteThemes.forEach { pack ->
                        val busy = state.remoteThemesSyncingPath == pack.path
                        val size = if (pack.sizeBytes > 0L) String.format(java.util.Locale.US, "%.1f MB", pack.sizeBytes / (1024.0 * 1024.0)) else null
                        PickRow(
                            pack.title,
                            listOfNotNull(if (busy) "正在同步" else null, pack.kind.takeIf { it.isNotBlank() }, size, pack.description.takeIf { it.isNotBlank() }).joinToString(" · "),
                            selected = busy,
                            enabled = state.remoteThemesSyncingPath == null || busy,
                        ) {
                            if (busy) return@PickRow
                            vm.syncRemoteTheme(pack) {
                                haptics?.confirm()
                                onDismiss()
                            }
                        }
                    }
                    state.remoteThemesError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = p.danger, modifier = Modifier.padding(12.dp)) }
                }
            }
        }
    }
}

// ---- Text ------------------------------------------------------------------------------------

@Composable
private fun ColumnScope.TextPage(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    RowGroup {
        row {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("已核对，单价和数量与明细一致。运费按到岸价计算，已包含保险。", style = MaterialTheme.typography.bodyLarge, color = p.text)
                Text("出口报价单核对 · 刚刚", style = MaterialTheme.typography.bodySmall, color = p.text2, modifier = Modifier.padding(top = 6.dp, bottom = 14.dp))
                SegmentedBar(FontScale.entries, state.fontScale, { it.label }, vm::setFontScale, Modifier.fillMaxWidth())
            }
        }
    }
    RowGroup(footer = "精简只显示你的问题、最终结果和文件；完整会带上思考和每一步操作。") {
        row {
            ControlRow("对话内容") {
                SegmentedBar(listOf(false, true), state.conciseMode, { if (it) "精简" else "完整" }, vm::setConciseMode, Modifier.fillMaxWidth())
            }
        }
        row {
            ControlRow("侧栏排列") {
                SegmentedBar(
                    listOf("workspace", "all"),
                    if (state.sessionViewMode == "workspace") "workspace" else "all",
                    { if (it == "workspace") "按项目" else "按时间" },
                    vm::setSessionViewMode,
                    Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

// ---- Voice -----------------------------------------------------------------------------------

@Composable
private fun ColumnScope.VoicePage(state: UiState, vm: AppViewModel) {
    val haptics = LocalHaptics.current
    RowGroup(footer = "自动朗读在「精简」显示下生效，用手机自带的语音，不额外花额度。开车模式不受这里影响。") {
        row { ToggleRow("回复完自动朗读要点", state.autoVoiceBriefEnabled, vm::setAutoVoiceBriefEnabled) }
        row {
            ControlRow("语速") {
                val selected = RATES.minBy { kotlin.math.abs(it.first - state.ttsSpeechRate) }
                SegmentedBar(RATES, selected, { it.second }, { vm.setTtsSpeechRate(it.first) }, Modifier.fillMaxWidth())
            }
        }
    }
    RowGroup {
        row { ToggleRow("提示音", state.soundEffectsEnabled, vm::setSoundEffectsEnabled, subtitle = "回复完成、有事等你批准、出错时") }
        row {
            ToggleRow("震动反馈", state.hapticsEnabled, { on ->
                vm.setHapticsEnabled(on)
                if (on) haptics?.confirm(force = true)
            }, subtitle = "点按钮、发送和批准时")
        }
    }
}

// ---- Alerts ----------------------------------------------------------------------------------

@Composable
private fun ColumnScope.AlertsPage(state: UiState, vm: AppViewModel) {
    var confirming by remember { mutableStateOf(false) }
    NotificationSettings(
        crossHostAlertsEnabled = state.crossHostAlertsEnabled,
        onCrossHostAlertsChange = vm::setCrossHostAlertsEnabled,
    )
    RowGroup(
        title = "锁屏",
        footer = "给放在桌上、用蓝牙遥控器操作的平板准备。打开后不用解锁就能看到对话和批准操作，随身携带的手机请保持关闭。",
    ) {
        row {
            ToggleRow("锁屏时直接显示对话", state.lockScreenDirectWakeEnabled, { on ->
                if (on) confirming = true else vm.setLockScreenDirectWakeEnabled(false)
            })
        }
    }
    if (confirming) {
        ConfirmDialog(
            "不用解锁也能看到对话？",
            "打开后，拿到这台设备的人不输密码就能看到聊天内容、会话列表，还能批准电脑上的操作。",
            "仍然打开",
            danger = true,
            onConfirm = { vm.setLockScreenDirectWakeEnabled(true) },
        ) { confirming = false }
    }
}

// ---- Sessions --------------------------------------------------------------------------------

@Composable
private fun ColumnScope.SessionsPage(state: UiState, vm: AppViewModel) {
    var confirmFull by remember { mutableStateOf(false) }
    var cleaning by remember { mutableStateOf(false) }
    val options = listOf(0, 3, 5, 7)
    RowGroup(title = "旧会话", footer = "只归档很久没动静的会话。置顶的、正在运行的、等你批准的都不会动，归档后随时能恢复。") {
        row {
            ControlRow("自动归档") {
                SegmentedBar(
                    options,
                    state.autoArchiveDays.takeIf { it in options } ?: 7,
                    { if (it == 0) "不归档" else "$it 天" },
                    vm::setAutoArchiveDays,
                    Modifier.fillMaxWidth(),
                )
            }
        }
        row { ListRow("现在清理一次", chevron = true, onClick = { cleaning = true }) }
    }
    RowGroup(title = "新会话的权限") {
        row {
            ToggleRow(
                "默认完全访问",
                state.defaultFullAccess,
                { on -> if (on) confirmFull = true else vm.setDefaultFullAccess(false) },
                subtitle = "关闭时，新会话只能改当前项目里的文件",
            )
        }
    }
    if (confirmFull) {
        ConfirmDialog(
            "新会话默认完全访问？",
            "之后新建的会话都能读写电脑上任何位置，不再限于当前项目。",
            "打开",
            danger = true,
            onConfirm = { vm.setDefaultFullAccess(true) },
        ) { confirmFull = false }
    }
    if (cleaning) {
        val days = state.autoArchiveDays.takeIf { it > 0 } ?: 7
        ConfirmDialog("归档旧会话？", "超过 $days 天没有动静的会话会收进「已归档」。", "归档", onConfirm = { vm.archiveStaleSessions(manual = true) }) { cleaning = false }
    }
}

// ---- Network ---------------------------------------------------------------------------------

@Composable
private fun ColumnScope.NetworkPage(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    var editing by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var pendingServer by remember { mutableStateOf<String?>(null) }
    var forgetting by remember { mutableStateOf(false) }
    var kicking by remember { mutableStateOf<LinkedDevice?>(null) }
    var leaving by remember { mutableStateOf(false) }

    state.host?.let { host ->
        RowGroup(title = "当前电脑") {
            row { ListRow(host.name, value = "切换", valueColor = p.accent, onClick = { vm.leaveHost() }) }
            host.fingerprint?.takeIf { it.isNotBlank() }?.let { fp ->
                row { ListRow("身份指纹", subtitle = fp, value = "重置", valueColor = p.accent, onClick = { forgetting = true }) }
            }
        }
    }
    RowGroup(title = "中转服务器") {
        row {
            ListRow(
                state.server.removePrefix("https://").removePrefix("http://").ifBlank { "未配置" },
                value = if (state.busy) "检测中" else "测一下",
                valueColor = p.accent,
                enabled = !state.busy && state.server.isNotBlank(),
                onClick = vm::checkServerHealth,
            )
        }
        if (editing) {
            row {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Field(address, { address = it }, "https:// 开头的地址", Modifier.weight(1f), KeyboardType.Uri)
                    Spacer(Modifier.width(8.dp))
                    SoftButton(
                        "更换",
                        {
                            val target = address.trim()
                            if (target.startsWith("http://") || target.startsWith("https://")) pendingServer = target
                            else vm.showError("地址要以 https:// 或 http:// 开头")
                        },
                        tone = Tone.Primary,
                        enabled = address.isNotBlank() && !state.busy,
                        height = 48.dp,
                    )
                }
            }
        } else {
            row { ListRow("更换服务器", chevron = true, onClick = { editing = true }) }
        }
        row { ListRow("连接诊断", subtitle = "测延迟，检查后台运行、通知和麦克风权限", chevron = true, onClick = vm::openDiagnostics) }
    }
    if (state.devices.isNotEmpty()) {
        RowGroup(title = "登录过的设备") {
            state.devices.forEach { dev ->
                row {
                    ListRow(
                        dev.label,
                        subtitle = listOfNotNull(
                            if (dev.isCurrent) "本机" else null,
                            if (dev.live) "在线" else null,
                            dev.platform.ifEmpty { null },
                            relativeTime(dev.lastLoginAt).ifEmpty { null },
                        ).joinToString(" · "),
                        value = if (dev.isCurrent) null else "下线",
                        valueColor = p.danger,
                        onClick = if (dev.isCurrent) null else ({ kicking = dev }),
                    )
                }
            }
        }
    }
    if (state.account != null) {
        RowGroup(title = "账号") {
            row { ListRow(state.account) }
            row { ListRow("退出登录", titleColor = p.danger, onClick = { leaving = true }) }
        }
    }

    pendingServer?.let { url ->
        ConfirmDialog("更换中转服务器？", "换到 $url 之后需要重新登录。", "更换", onConfirm = {
            vm.closeSettings()
            vm.switchServerAndRelogin(url)
        }) { pendingServer = null }
    }
    if (forgetting) {
        ConfirmDialog(
            "重置身份指纹？",
            "下次连接「${state.host?.name}」时要重新核对指纹。只有重装过电脑端才需要这样做。",
            "重置",
            danger = true,
            onConfirm = vm::forgetCurrentHostPin,
        ) { forgetting = false }
    }
    kicking?.let { dev ->
        ConfirmDialog("让「${dev.label}」下线？", "那台设备需要重新登录才能再用。", "下线", danger = true, onConfirm = { vm.logoutDevice(dev.id) }) { kicking = null }
    }
    if (leaving) {
        ConfirmDialog("退出登录？", "会断开电脑，并清除这台手机上的登录信息。", "退出", danger = true, onConfirm = { vm.logout() }) { leaving = false }
    }
}

// ---- AI on this phone ------------------------------------------------------------------------

private fun openOverlayPermissionSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

private fun openAccessibilitySettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun requestIgnoreBattery(context: Context) {
    val direct = runCatching {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.isSuccess
    if (!direct) runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
private fun ColumnScope.PhonePage() {
    val p = LocalPalette.current
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    OnResume {
        tick++
        PhoneControlBridge.syncOverlayService()
    }
    val ui by PhoneControlBridge.ui.collectAsState()
    val a11y = remember(tick, ui.serviceConnected) { ui.serviceConnected || PhoneControlBridge.isAccessibilityEnabledInSettings(context) }
    val battery = remember(tick) { context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true }
    val notif = remember(tick) { NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val overlay = remember(tick) { Settings.canDrawOverlays(context) }

    RowGroup(
        footer = if (LocalWindowLayout.current.isTablet) "平板建议保持关闭，免得和手机抢同一个控制通道。" else null,
    ) {
        row {
            ToggleRow(
                "让电脑上的 AI 操作这台手机",
                ui.enabled,
                { PhoneControlBridge.setEnabled(it) },
                subtitle = when (ui.status) {
                    PhoneControlStatus.OFF -> "未开启"
                    PhoneControlStatus.STANDBY -> "待命中"
                    PhoneControlStatus.RUNNING -> "正在操作"
                    PhoneControlStatus.STOPPED -> "已急停，重新打开开关即可恢复"
                },
            )
        }
        row {
            ToggleRow(
                "悬浮语音球",
                ui.overlayEnabled,
                {
                    PhoneControlBridge.setOverlayEnabled(it)
                    if (it && !Settings.canDrawOverlays(context)) openOverlayPermissionSettings(context)
                },
                subtitle = "按住说话，松手就发。也能从下拉快捷开关里收起",
            )
        }
    }
    if (ui.status == PhoneControlStatus.RUNNING || ui.status == PhoneControlStatus.STANDBY) {
        SoftButton("立即停止", { PhoneControlBridge.emergencyStop("user") }, Modifier.fillMaxWidth(), tone = Tone.Danger, icon = Icons.stop)
    }
    RowGroup(title = "需要的权限") {
        fun check(label: String, ok: Boolean, hint: String?, open: (() -> Unit)?) = row {
            ListRow(label, subtitle = hint, value = if (ok) "已开启" else "去开启", valueColor = if (ok) p.mint else p.amber, onClick = open)
        }
        check("无障碍服务", a11y, "看屏幕和点按靠它") { openAccessibilitySettings(context) }
        check("后台持续运行", battery, "不开的话切到后台会变慢或断开") { requestIgnoreBattery(context) }
        check("通知", notif, null) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
        check("悬浮窗", overlay, null) { openOverlayPermissionSettings(context) }
    }
    AuditGroup()
    Text(
        "付款、转账、删除、卸载和改系统权限，每次都要你在手机上点确认，30 秒没确认自动拒绝。微信转账和红包一律拦截；普通消息的「发送」不拦。密码框里的内容不会上传。",
        style = MaterialTheme.typography.bodySmall,
        color = p.muted,
        modifier = Modifier.padding(horizontal = 6.dp),
    )
}

@Composable
private fun AuditGroup() {
    val p = LocalPalette.current
    val entries by PhoneControlBridge.auditEntries.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    val fmt = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()) }
    RowGroup {
        row { ListRow("最近做过什么", value = if (entries.isEmpty()) "没有记录" else if (expanded) "收起" else "${entries.size} 条", enabled = entries.isNotEmpty(), onClick = { expanded = !expanded }) }
        if (expanded && entries.isNotEmpty()) {
            row {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    entries.forEach { e ->
                        val (label, color) = when (e.outcome) {
                            PhoneControlAuditOutcome.ALLOWED -> "放行" to p.mint
                            PhoneControlAuditOutcome.CONFIRMED -> "你已确认" to p.accent
                            PhoneControlAuditOutcome.DENIED -> "已拒绝" to p.danger
                            PhoneControlAuditOutcome.FAILED -> "失败" to p.amber
                        }
                        Row(verticalAlignment = Alignment.Top) {
                            Column(Modifier.weight(1f)) {
                                Text(e.action, style = MaterialTheme.typography.bodyMedium, color = p.text)
                                Text(
                                    listOf(fmt.format(java.util.Date(e.timestampMs)), e.packageName, e.targetSummary).filter { it.isNotBlank() }.joinToString(" · "),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = p.muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(label, style = MaterialTheme.typography.bodySmall, color = color)
                        }
                    }
                }
            }
            row { ListRow("清空记录", titleColor = p.danger, onClick = { PhoneControlBridge.clearAuditLog() }) }
        }
    }
}

// ---- About -----------------------------------------------------------------------------------

@Composable
private fun ColumnScope.AboutPage(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val version = remember(context) { AppUpdater.currentVersionName(context) }
    var license by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxWidth().height(168.dp).clip(RoundedCornerShape(20.dp)).drawBehind { drawHeroLight(p.hero) }) {
        WhaleTail(working = false, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 10.dp).size(166.dp, 160.dp))
        Column(Modifier.align(Alignment.BottomStart).padding(20.dp)) {
            Text("DSH Muscle Go", style = MaterialTheme.typography.titleLarge, color = androidx.compose.ui.graphics.Color(0xFFEAF4FA))
            Text("版本 $version", style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color(0xFFB9CFDD))
        }
    }
    RowGroup {
        row {
            val update = state.availableUpdate
            ListRow(
                if (update != null) "更新到 ${update.tag}" else "检查更新",
                titleColor = if (update != null) p.accent else p.text,
                chevron = true,
                onClick = {
                    vm.openUpdateDialog()
                    if (update == null) vm.checkForAppUpdate(manual = true)
                },
            )
        }
        row { ToggleRow("自动检查更新", state.autoUpdateEnabled, vm::setAutoUpdateEnabled, subtitle = "每 6 小时看一次有没有新版本，不收集任何信息") }
        state.ignoredUpdateVersion?.let { ignored ->
            row { ListRow("已忽略 $ignored", value = "恢复提醒", valueColor = p.accent, onClick = vm::clearIgnoredUpdateVersion) }
        }
    }
    RowGroup(footer = "独立开发的第三方开源客户端，不是 DeepSeek 官方产品，也不是 DSH Go 的改版。") {
        row { ListRow("开源协议与声明", value = "AGPL-3.0", chevron = true, onClick = { license = true }) }
    }

    if (license) {
        val text = remember {
            runCatching {
                val notice = context.assets.open("NOTICE.txt").bufferedReader().use { it.readText() }
                val agpl = context.assets.open("LICENSE.txt").bufferedReader().use { it.readText() }
                "$notice\n\n==============================\n\n$agpl"
            }.getOrDefault("GNU AGPL-3.0 & MIT (ds-harness-remote)")
        }
        AlertDialog(
            onDismissRequest = { license = false },
            containerColor = p.card,
            shape = Radius.large,
            title = { Text("开源协议与声明", style = MaterialTheme.typography.titleLarge, color = p.text) },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    Text(text, style = MaterialTheme.typography.bodySmall, color = p.text2)
                }
            },
            confirmButton = { TextButton(onClick = { license = false }) { Text("关闭", style = MaterialTheme.typography.labelLarge, color = p.accent) } },
        )
    }
}
