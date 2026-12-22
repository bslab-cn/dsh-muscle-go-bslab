package com.bslab.dshmuscle.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bslab.dshmuscle.LiveTaskHub
import com.bslab.dshmuscle.LocalIslandHost
import com.bslab.dshmuscle.WhaleCapsuleView
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private const val DEFAULT_CAPSULE_OFFSET_DP = 4

private data class CapsulePreviewStep(
    val done: Int,
    val total: Int,
    val pending: Int,
    val label: String,
    val bindToken: Int = 0,
)

@Composable
internal fun IslandSettings() {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var expanded by rememberSaveable { mutableStateOf(false) }
    var allowed by remember(context) { mutableStateOf(LocalIslandHost.isAllowed(context)) }
    var enabled by remember(context) { mutableStateOf(LocalIslandHost.isEnabled(context)) }
    var systemSummary by remember(context) { mutableStateOf(LiveTaskHub.systemSummary(context)) }
    var savedOffsetDp by remember(context) {
        mutableIntStateOf(LocalIslandHost.offsetDp(context).coerceIn(0, 72))
    }
    var offsetDraft by remember(context) { mutableIntStateOf(savedOffsetDp) }
    var isDraggingOffset by remember { mutableStateOf(false) }
    var inlineHint by remember { mutableStateOf<String?>(null) }

    var previewRunId by remember { mutableIntStateOf(0) }
    var isPreviewPlaying by remember { mutableStateOf(false) }
    var previewStep by remember {
        mutableStateOf(CapsulePreviewStep(done = 1, total = 3, pending = 0, label = "1/3"))
    }
    var previewHint by remember { mutableStateOf<String?>(null) }

    fun refreshStatus(fromUser: Boolean = false) {
        val currentAllowed = LocalIslandHost.isAllowed(context)
        val currentEnabled = LocalIslandHost.isEnabled(context)
        allowed = currentAllowed
        enabled = currentEnabled
        if (currentAllowed) inlineHint = null
        systemSummary = LiveTaskHub.systemSummary(context)
        if (!isDraggingOffset) {
            val currentOffset = LocalIslandHost.offsetDp(context).coerceIn(0, 72)
            savedOffsetDp = currentOffset
            offsetDraft = currentOffset
        }
        if (fromUser && currentAllowed && currentEnabled) {
            LocalIslandHost.refresh()
        }
    }

    val currentRefreshOnResume by rememberUpdatedState<() -> Unit> { refreshStatus(fromUser = false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                currentRefreshOnResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val (statusBadgeText, statusBadgeColor) = when {
        enabled && allowed -> "已开启" to p.mint
        enabled && !allowed -> "权限已撤销" to p.amber
        else -> "未开启" to p.muted
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(p.card.copy(alpha = 0.9f))
            .border(1.dp, p.stroke, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    haptics?.tick()
                    val nextExpanded = !expanded
                    if (!nextExpanded) {
                        previewRunId = 0
                        isPreviewPlaying = false
                        previewHint = null
                        previewStep = CapsulePreviewStep(done = 1, total = 3, pending = 0, label = "1/3")
                    }
                    expanded = nextExpanded
                }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("鲸尾胶囊", style = MaterialTheme.typography.titleMedium, color = p.text)
                Text(
                    "在桌面查看进度和待办",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.muted,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                statusBadgeText,
                style = MaterialTheme.typography.labelMedium,
                color = statusBadgeColor,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(statusBadgeColor.copy(alpha = 0.14f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                if (expanded) Icons.collapse else Icons.expand,
                contentDescription = if (expanded) "收起鲸尾胶囊设置" else "展开鲸尾胶囊设置",
                tint = p.muted,
                modifier = Modifier.size(20.dp),
            )
        }

        AnimatedVisibility(visible = expanded) {
            val triggerPreview by rememberUpdatedState<() -> Unit> {
                haptics?.tick()
                previewRunId += 1
            }
            val onPreviewDismiss by rememberUpdatedState<() -> Unit> {
                haptics?.tick()
                previewHint = "长按可隐藏当前任务的胶囊"
            }

            LaunchedEffect(previewRunId) {
                if (previewRunId <= 0) return@LaunchedEffect
                isPreviewPlaying = true
                previewHint = null
                try {
                    previewStep = CapsulePreviewStep(1, 3, 0, "1/3", bindToken = previewRunId * 10 + 1)
                    delay(700L)
                    previewStep = CapsulePreviewStep(2, 3, 0, "2/3", bindToken = previewRunId * 10 + 2)
                    delay(1100L)
                    previewStep = CapsulePreviewStep(2, 3, 1, "1项待确认", bindToken = previewRunId * 10 + 3)
                    delay(1400L)
                    previewStep = CapsulePreviewStep(1, 3, 0, "1/3", bindToken = previewRunId * 10 + 4)
                    previewHint = "试播结束，可再次轻点胶囊"
                } finally {
                    isPreviewPlaying = false
                }
            }

            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HorizontalDivider(color = p.stroke)

                // Local motion preview (no real notification or window)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("鲸尾动效", style = MaterialTheme.typography.bodyMedium, color = p.text)
                        Text(
                            "本地预览",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.amber,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(p.amber.copy(alpha = 0.14f))
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }

                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.ink)
                            .border(1.dp, p.stroke, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AndroidView(
                            modifier = Modifier
                                .width(212.dp)
                                .height(44.dp),
                            factory = { ctx ->
                                WhaleCapsuleView(ctx).apply {
                                    onOpen = { triggerPreview() }
                                    onDismiss = { onPreviewDismiss() }
                                    bind(previewStep.done, previewStep.total, previewStep.pending)
                                    tag = previewStep
                                }
                            },
                            update = { view ->
                                view.onOpen = { triggerPreview() }
                                view.onDismiss = { onPreviewDismiss() }
                                if (view.tag != previewStep) {
                                    view.tag = previewStep
                                    view.bind(previewStep.done, previewStep.total, previewStep.pending)
                                }
                            },
                            onRelease = { view ->
                                view.onOpen = null
                                view.onDismiss = null
                                view.tag = null
                            },
                        )

                        Text(
                            previewHint ?: if (previewStep.pending > 0) "琥珀色表示有操作待确认" else "任务进度  ${previewStep.label}",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "试播不会发送请求，也不需要授权。",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.muted,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { triggerPreview() },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, p.stroke),
                        ) {
                            Icon(Icons.play, null, tint = p.accent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (isPreviewPlaying) "重新试播" else "试播",
                                style = MaterialTheme.typography.labelMedium,
                                color = p.accent,
                            )
                        }
                    }
                }

                HorizontalDivider(color = p.stroke)

                // System live notification status (distinct from optional floating capsule)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("系统实时通知", style = MaterialTheme.typography.bodyMedium, color = p.text)
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(p.accent.copy(alpha = 0.14f))
                                .clickable {
                                    haptics?.tick()
                                    refreshStatus(fromUser = true)
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.refresh, null, tint = p.accent, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("刷新状态", style = MaterialTheme.typography.labelMedium, color = p.accent)
                        }
                    }

                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(p.cardHigh.copy(alpha = 0.65f))
                            .border(1.dp, p.stroke, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            systemSummary.ifBlank { "暂未获取到系统实时通知状态" },
                            style = MaterialTheme.typography.labelMedium,
                            color = p.text,
                        )
                    }

                    Text(
                        "Android 16 及以上可显示当前会话的任务进度。顶部样式由手机系统决定。",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                    )

                    SystemCountdown()
                }

                HorizontalDivider(color = p.stroke)

                // Optional floating capsule (default off, manual authorization only)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("悬浮胶囊（可选）", style = MaterialTheme.typography.bodyMedium, color = p.text)
                            val subtitle = when {
                                enabled && allowed -> "已开启 · 悬浮窗权限已授予"
                                enabled && !allowed -> "权限已撤销，当前不会显示悬浮胶囊"
                                allowed -> "已授权，打开右侧开关即可使用"
                                else -> "请先允许显示在其他应用上层"
                            }
                            val subtitleColor = when {
                                enabled && allowed -> p.mint
                                enabled && !allowed -> p.amber
                                else -> p.muted
                            }
                            Text(subtitle, style = MaterialTheme.typography.labelMedium, color = subtitleColor)
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = allowed && enabled,
                            onCheckedChange = { target ->
                                haptics?.tick()
                                if (target) {
                                    val nowAllowed = LocalIslandHost.isAllowed(context)
                                    allowed = nowAllowed
                                    if (nowAllowed) {
                                        LocalIslandHost.setEnabled(context, true)
                                        enabled = LocalIslandHost.isEnabled(context)
                                        inlineHint = null
                                    } else {
                                        inlineHint = "点下方按钮，选择 DSH Muscle Go 并授权，再回来开启。"
                                    }
                                } else {
                                    LocalIslandHost.setEnabled(context, false)
                                    enabled = LocalIslandHost.isEnabled(context)
                                    inlineHint = null
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = p.ink,
                                checkedTrackColor = p.accent,
                            ),
                        )
                    }

                    if (enabled && !allowed) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(p.amber.copy(alpha = 0.12f))
                                .border(1.dp, p.amber.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "悬浮窗权限未授予或已撤销，胶囊已暂停显示。可重新授权，或直接关闭。",
                                style = MaterialTheme.typography.labelMedium,
                                color = p.amber,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    haptics?.tick()
                                    LocalIslandHost.setEnabled(context, false)
                                    enabled = LocalIslandHost.isEnabled(context)
                                    inlineHint = null
                                },
                            ) {
                                Text("关闭", style = MaterialTheme.typography.labelMedium, color = p.amber)
                            }
                        }
                    }

                    inlineHint?.let { hint ->
                        Text(hint, style = MaterialTheme.typography.labelMedium, color = p.amber)
                    }

                    OutlinedButton(
                        onClick = {
                            haptics?.tick()
                            inlineHint = openOverlayPermissionSettings(context)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, p.stroke),
                    ) {
                        Text(
                            if (allowed) "管理悬浮窗权限" else "前往授权悬浮窗",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.accent,
                        )
                    }
                }

                HorizontalDivider(color = p.stroke)

                // Top offset height adjustment (saved only when drag finishes)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("距状态栏下沿", style = MaterialTheme.typography.bodyMedium, color = p.text)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (offsetDraft != DEFAULT_CAPSULE_OFFSET_DP) {
                                Text(
                                    "恢复默认",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = p.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            haptics?.tick()
                                            offsetDraft = DEFAULT_CAPSULE_OFFSET_DP
                                            savedOffsetDp = DEFAULT_CAPSULE_OFFSET_DP
                                            LocalIslandHost.setOffsetDp(context, DEFAULT_CAPSULE_OFFSET_DP)
                                        }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                "${offsetDraft} dp",
                                style = MaterialTheme.typography.labelMedium,
                                color = p.muted,
                            )
                        }
                    }

                    Slider(
                        value = offsetDraft.toFloat(),
                        onValueChange = { raw ->
                            isDraggingOffset = true
                            offsetDraft = raw.roundToInt().coerceIn(0, 72)
                        },
                        onValueChangeFinished = {
                            isDraggingOffset = false
                            val next = offsetDraft.coerceIn(0, 72)
                            if (next != savedOffsetDp) {
                                LocalIslandHost.setOffsetDp(context, next)
                                savedOffsetDp = next
                            }
                        },
                        valueRange = 0f..72f,
                        colors = SliderDefaults.colors(
                            thumbColor = p.accent,
                            activeTrackColor = p.accent,
                            inactiveTrackColor = p.cardHigh,
                        ),
                    )

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("0 dp", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        Text("默认 4 dp", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        Text("72 dp", style = MaterialTheme.typography.labelMedium, color = p.muted)
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                    "手机解锁并连接电脑后，离开应用即可查看任务或待办。轻点打开，长按隐藏本次。",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                    )
                    Text(
                    "悬浮胶囊由 DSH 显示。开启后，系统仍会保留普通通知。",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                    )
                }
            }
        }
    }
}

private fun openOverlayPermissionSettings(context: Context): String? {
    val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    ).apply {
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    return try {
        context.startActivity(intent)
        null
    } catch (_: ActivityNotFoundException) {
        "当前系统不支持直接打开悬浮窗授权页，请在系统设置中手动管理。"
    } catch (_: SecurityException) {
        "系统限制了跳转授权页，请在系统设置 → 应用管理中手动开启悬浮窗权限。"
    } catch (_: Exception) {
        "打开悬浮窗权限设置失败，请稍后重试或前往系统设置手动管理。"
    }
}
