package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.Link
import com.bslab.dshmuscle.UiState
import uniffi.dsh_ffi.FfiHostSummary

/** What one computer is up to, from the live link when connected, otherwise from its last report. */
private class HostActivity(state: UiState, host: FfiHostSummary) {
    val active = host.deviceId == state.host?.deviceId
    val connected = active && state.link == Link.Online
    private val d = host.attentionDigest
    val running = if (connected) state.sessions.count { it.running } else if (host.online) d?.runningSessions?.toInt() ?: 0 else 0
    val waiting = if (connected) state.requests.size else if (host.online) (d?.pendingApprovals?.toInt() ?: 0) + (d?.pendingQuestions?.toInt() ?: 0) else 0
    val finished = if (host.online) d?.completedUnread?.toInt() ?: 0 else 0
}

@Composable
fun HostsScreen(
    state: UiState,
    onRefresh: () -> Unit,
    onPick: (FfiHostSummary) -> Unit,
    onSettings: () -> Unit,
    onCancelPairingPin: () -> Unit = {},
    canTapOffline: (FfiHostSummary) -> Boolean = { false },
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    val rows = state.hosts.map { it to HostActivity(state, it) }.sortedWith(compareByDescending<Pair<FfiHostSummary, HostActivity>> { it.first.online }.thenByDescending { it.second.waiting })
    val waiting = rows.sumOf { it.second.waiting }
    val running = rows.sumOf { it.second.running }
    val online = state.hosts.count { it.online }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            IconBtn(Icons.refresh, "刷新", onRefresh, size = 46.dp, iconSize = 19.dp)
            Box {
                IconBtn(Icons.settings, "设置", onSettings, size = 46.dp, iconSize = 23.dp)
                if (state.availableUpdate != null) Box(Modifier.align(Alignment.TopEnd).padding(top = 9.dp, end = 9.dp)) { Dot(p.accent, size = 7) }
            }
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = Color.Transparent)
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.constrainMaxWidth(layout.contentMaxWidthDp).fillMaxWidth().navigationBarsPadding(),
            ) {
                item(key = "title") {
                    Column(Modifier.padding(start = 6.dp, bottom = 8.dp)) {
                        Text("我的电脑", style = MaterialTheme.typography.displaySmall, color = p.text)
                        if (state.hosts.isNotEmpty()) {
                            val summary = buildList {
                                add(if (online > 0) "$online 台在线" else "都不在线")
                                if (running > 0) add("正在处理 $running 件事")
                                if (waiting > 0) add("$waiting 项等你处理")
                            }.joinToString(" · ")
                            Text(summary, style = MaterialTheme.typography.bodyMedium, color = p.text2)
                        }
                    }
                }
                state.pairingExpectation?.let { pin ->
                    item(key = "pairing-pin") {
                        NoticeBar(
                            title = "正在核对配对指纹",
                            body = "第一次只信任指纹为 ${pin.fingerprint} 的电脑，对上后仍要你手动确认。",
                            tone = Tone.Soft,
                            icon = Icons.lock,
                        ) { TextAction("取消核对", onCancelPairingPin, color = p.text2) }
                    }
                }
                items(rows, key = { it.first.deviceId }) { (host, act) ->
                    HostCard(host, act, enabled = (host.online || canTapOffline(host)) && !state.busy) { onPick(host) }
                }
                if (state.hosts.isEmpty() && !state.busy) {
                    item(key = "empty") {
                        Column(Modifier.fillMaxWidth().panel(RoundedCornerShape(20.dp)).padding(20.dp)) {
                            Text("还没有电脑", style = MaterialTheme.typography.titleMedium, color = p.text)
                            Text(
                                "在电脑的 DSH 里装好远程插件，用同一个账号登录，然后点刷新。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = p.text2,
                                modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
                            )
                            SoftButton("刷新", onRefresh, tone = Tone.Primary, icon = Icons.refresh, height = 46.dp)
                        }
                    }
                }
                state.account?.let { account ->
                    item(key = "account") {
                        Text(
                            listOf(account, state.server.removePrefix("https://").removePrefix("http://")).filter { it.isNotBlank() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = p.muted,
                            modifier = Modifier.padding(start = 6.dp, top = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HostCard(host: FfiHostSummary, act: HostActivity, enabled: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (host.online) 1f else 0.62f)
            .panel(RoundedCornerShape(20.dp))
            .clickable(enabled = enabled) { haptics?.tick(); onClick() }
            .padding(start = 16.dp, end = 14.dp, top = 15.dp, bottom = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(if (host.online) p.tint else p.cardHigh),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.computer, null, tint = if (host.online) p.accent else p.muted, modifier = Modifier.size(23.dp)) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(host.name, style = MaterialTheme.typography.titleMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (act.running > 0) WaterRipple(width = 22.dp) else Dot(if (host.online) p.mint else p.muted, size = 7)
                Spacer(Modifier.width(7.dp))
                Text(
                    listOfNotNull(
                        if (!host.online) "不在线" else if (act.running > 0) "正在处理 ${act.running} 件事" else if (act.connected) "已连接" else "在线",
                        if (act.finished > 0) "${act.finished} 个新结果" else null,
                        platformName(host.platform).ifBlank { null },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = p.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        if (act.waiting > 0) Tag("${act.waiting} 项等你", Tone.Wait)
        if (host.online) Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.padding(start = 6.dp).size(18.dp))
    }
}

private fun platformName(raw: String) = when (raw.lowercase()) {
    "darwin", "macos", "mac" -> "macOS"
    "win32", "windows" -> "Windows"
    "linux" -> "Linux"
    else -> raw
}

/** First contact (or a changed key): the person compares the fingerprint with the computer. */
@Composable
fun TrustDialog(host: FfiHostSummary, changed: Boolean, onTrust: () -> Unit, onCancel: () -> Unit) {
    val p = LocalPalette.current
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = p.card,
        shape = Radius.large,
        icon = { Icon(if (changed) Icons.warning else Icons.lock, null, tint = if (changed) p.danger else p.accent) },
        title = { Text(if (changed) "电脑身份变了" else "确认这台电脑", style = MaterialTheme.typography.titleLarge, color = p.text) },
        text = {
            Column {
                Text(
                    if (changed) "「${host.name}」的身份密钥和上次不同。只有在你重装过电脑端远程插件时才继续，否则可能有人冒充。"
                    else "首次连接「${host.name}」。请核对下面的指纹与电脑端远程插件显示的一致。",
                    color = p.text2,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    host.fingerprint.orEmpty(),
                    fontFamily = Mono,
                    fontSize = 21.fsp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 2.sp,
                    color = if (changed) p.danger else p.text,
                    modifier = Modifier.fillMaxWidth().clip(Radius.small).background(p.cardHigh).padding(14.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onTrust) { Text(if (changed) "我确认已重装，信任" else "一致，信任并连接", color = if (changed) p.danger else p.accent) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消", color = p.muted) } },
    )
}
