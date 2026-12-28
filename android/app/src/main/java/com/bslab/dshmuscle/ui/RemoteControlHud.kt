package com.bslab.dshmuscle.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.ApprovalCopy
import com.bslab.dshmuscle.data.ApprovalFocusOption
import com.bslab.dshmuscle.data.RemoteFocusState
import com.bslab.dshmuscle.data.stripLeadingRecommendedTag

data class RemoteHudState(
    /** A Bluetooth remote is connected right now; without one no remote hints are drawn. */
    val connected: Boolean = false,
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
            (connected && focus.approvalFocusActive) ||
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
 * What the Bluetooth remote is doing right now and which keys matter: recording, transcription, a staged
 * draft, session switching, an approval or a choice card. Draws nothing when idle.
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
        val focus = hud.focus
        when {
            hud.recording -> HudBar(
                title = "正在听 ${formatElapsed(hud.recordSeconds)}",
                hint = "确定键发送，菜单键放进输入框，返回键取消",
                tone = Tone.Danger,
                leading = { Dot(p.danger, pulse = true, size = 10) },
            ) {
                TextAction("取消", onCancelRecording, color = p.text2)
                TextAction("发送", onStopAndSend)
            }

            hud.transcribing -> HudBar(
                title = if (hud.transcribingStage) "正在转成文字，稍后放进输入框" else "正在转成文字，稍后发送",
                leading = { WaterRipple(width = 28.dp) },
            )

            focus.sidebarFocusActive -> HudBar(
                title = hud.sidebarSessionTitle?.takeIf { it.isNotBlank() } ?: "选一个会话",
                hint = "上下键选，确定键进入，菜单键跳到等你处理的，返回键退出",
                icon = Icons.list,
            )

            hud.connected && focus.approvalFocusActive -> {
                val allow = focus.approvalOption == ApprovalFocusOption.ALLOW
                HudBar(
                    title = "遥控器选中：${if (allow) ApprovalCopy.ALLOW_ONCE else ApprovalCopy.DENY}",
                    hint = "左右键换，确定键提交，菜单键说话，返回键先不处理",
                    icon = Icons.shield,
                )
            }

            focus.choiceFocusActive -> {
                val label = focus.focusedOptionLabel?.let { stripLeadingRecommendedTag(it) }.orEmpty()
                val group = if (focus.totalGroups > 1) "第 ${focus.focusedGroupIndex + 1} / ${focus.totalGroups} 题  " else ""
                HudBar(
                    title = "$group${focus.focusedOptionMarker.orEmpty()}. $label",
                    hint = hud.hint?.takeIf { it.isNotBlank() }
                        ?: if (focus.totalGroups > 1) "左右键换选项，上下键换题，确定键提交，返回键退出" else "左右键换选项，确定键提交，返回键退出",
                    icon = Icons.list,
                )
            }

            focus.stagedDraftActive -> HudBar(
                title = "话已放进输入框",
                hint = "确定键发送，返回键清空，菜单键接着说",
                icon = Icons.edit,
            ) {
                TextAction("清空", onClearStagedDraft, color = p.text2)
                TextAction("发送", onSendStagedDraft)
            }

            !hud.hint.isNullOrBlank() -> HudBar(title = hud.hint, tone = if (hud.stopArmed) Tone.Wait else Tone.Soft)
        }
    }
}

@Composable
private fun HudBar(
    title: String,
    hint: String? = null,
    tone: Tone = Tone.Soft,
    icon: ImageVector? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val background = when (tone) {
        Tone.Danger -> p.dangerSoft
        Tone.Wait -> p.amberSoft
        else -> p.tint
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(Radius.medium)
            .background(background)
            .heightIn(min = 46.dp)
            .padding(start = 14.dp, end = if (actions != null) 4.dp else 14.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(11.dp))
        } else if (icon != null) {
            Icon(icon, null, tint = p.accent, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(11.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!hint.isNullOrBlank()) Text(hint, style = MaterialTheme.typography.labelMedium, color = p.text2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (actions != null) actions()
    }
}
