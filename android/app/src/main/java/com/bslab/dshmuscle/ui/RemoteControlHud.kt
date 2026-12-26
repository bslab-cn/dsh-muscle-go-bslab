package com.bslab.dshmuscle.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.ApprovalFocusOption
import com.bslab.dshmuscle.data.RemoteFocusState
import com.bslab.dshmuscle.data.stripLeadingRecommendedTag

data class RemoteHudState(
    val recording: Boolean = false,
    val recordSeconds: Int = 0,
    val transcribing: Boolean = false,
    val transcribingStage: Boolean = false,
    val stopArmed: Boolean = false,
    val sidebarSessionId: String? = null,
    val sidebarSessionTitle: String? = null,
    val focus: RemoteFocusState = RemoteFocusState(),
    val hint: String? = null,
) {
    val isVisible: Boolean
        get() = recording ||
            transcribing ||
            focus.sidebarFocusActive ||
            focus.choiceFocusActive ||
            focus.approvalFocusActive ||
            focus.stagedDraftActive ||
            !hint.isNullOrBlank()
}

private fun formatElapsed(seconds: Int): String {
    val s = seconds.coerceAtLeast(0)
    val m = s / 60
    val rem = s % 60
    return "%02d:%02d".format(m, rem)
}

/**
 * Lightweight floating status capsule for Bluetooth remote voice recording, transcription,
 * staged draft preview, sidebar session switching, approval standby, and `[1]/[2]` choice card
 * navigation. Renders zero pixels when idle.
 */
@Composable
fun RemoteControlHud(
    hud: RemoteHudState,
    onStopAndSend: () -> Unit,
    onCancelRecording: () -> Unit,
    onSendStagedDraft: () -> Unit = {},
    onClearStagedDraft: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = hud.isVisible,
        enter = fadeIn(tween(150)),
        exit = fadeOut(tween(150)),
        modifier = modifier,
    ) {
        val p = LocalPalette.current
        when {
            hud.recording -> {
                val pulse = rememberInfiniteTransition(label = "remote-rec-pulse")
                val dotAlpha by pulse.animateFloat(
                    initialValue = 1f,
                    targetValue = 0.3f,
                    animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
                    label = "remote-rec-dot",
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.danger.copy(alpha = 0.16f))
                        .border(1.5.dp, p.danger.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .alpha(dotAlpha)
                            .clip(CircleShape)
                            .background(p.danger),
                    )
                    Text(
                        formatElapsed(hud.recordSeconds),
                        style = MaterialTheme.typography.labelLarge.copy(fontFamily = Mono),
                        color = p.danger,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "遥控口播中 · 确定直发 · 菜单填框 · 返回取消",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "取消",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.cardHigh)
                            .clickable(onClick = onCancelRecording)
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                    Text(
                        "发送",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.ink,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.accent)
                            .clickable(onClick = onStopAndSend)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            hud.transcribing -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.accent.copy(alpha = 0.14f))
                        .border(1.dp, p.accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        color = p.accent,
                        strokeWidth = 2.dp,
                    )
                    Text(
                        if (hud.transcribingStage) "正在转写填入输入框…" else "正在转写并发送…",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            hud.focus.sidebarFocusActive -> {
                val title = hud.sidebarSessionTitle?.takeIf { it.isNotBlank() } ?: "会话列表"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.accent.copy(alpha = 0.16f))
                        .border(1.4.dp, p.accent.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "🗂️ 遥控切会话：[$title] · 上下挑会话 · 确定进入 · 菜单键跳[待拍板/新] · 右键/返回退出",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            hud.focus.approvalFocusActive -> {
                val selectedText = if (hud.focus.approvalOption == ApprovalFocusOption.ALLOW) "允许本次" else "拒绝"
                val accentColor = if (hud.focus.approvalOption == ApprovalFocusOption.ALLOW) p.mint else p.danger
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(accentColor.copy(alpha = 0.13f))
                        .border(1.dp, accentColor.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "遥控审批：[$selectedText] · 左右切换 · 确定提交 · 菜单口播 · 返回暂收",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            hud.focus.choiceFocusActive -> {
                val marker = hud.focus.focusedOptionMarker.orEmpty()
                val label = hud.focus.focusedOptionLabel?.let { stripLeadingRecommendedTag(it) }.orEmpty()
                val progress = if (hud.focus.totalGroups > 1) {
                    " (${hud.focus.focusedGroupIndex + 1}/${hud.focus.totalGroups})"
                } else {
                    ""
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.accent.copy(alpha = 0.14f))
                        .border(1.2.dp, p.accent.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        "遥控选卡$progress：[$marker] $label",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.text,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        hud.hint?.takeIf { it.isNotBlank() }
                            ?: if (hud.focus.totalGroups > 1) {
                                "左右切选项 · 上下切题组 · 确定提交 · 返回退出"
                            } else {
                                "左右切选项 · 确定键提交 · 返回退出"
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color = p.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            hud.focus.stagedDraftActive -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.accent.copy(alpha = 0.14f))
                        .border(1.2.dp, p.accent.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "✏️ 已转写填入输入框 · 按确定键发送 / 返回键清空 / 菜单键继续补录",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "清空",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.muted,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.cardHigh)
                            .clickable(onClick = onClearStagedDraft)
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                    Text(
                        "发送",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.ink,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.accent)
                            .clickable(onClick = onSendStagedDraft)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            !hud.hint.isNullOrBlank() -> {
                val bg = if (hud.stopArmed) p.amber.copy(alpha = 0.18f) else p.cardHigh
                val border = if (hud.stopArmed) p.amber.copy(alpha = 0.7f) else p.stroke
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(bg)
                        .border(if (hud.stopArmed) 1.4.dp else 1.dp, border, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        hud.hint,
                        style = MaterialTheme.typography.labelMedium,
                        color = p.text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
