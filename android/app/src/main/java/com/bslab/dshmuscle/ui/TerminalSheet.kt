package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.UiState

/** A shell on the computer. Output can be selected and copied, and scrolling back pauses following. */
@Composable
fun TerminalSheet(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val clipboard = LocalClipboardManager.current
    var cmd by remember { mutableStateOf("") }
    var closing by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    FollowTail(scroll)

    fun run() {
        vm.sendTerminalInput(cmd + "\n")
        cmd = ""
    }

    Sheet(
        onDismiss = vm::closeTerminalSheet,
        title = if (state.isRescueTerminal) "应急终端" else "终端",
        scroll = false,
        headerAction = {
            if (state.rescueTerminalSupported && !state.isRescueTerminal) {
                Text(
                    "应急终端",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.accent,
                    modifier = Modifier
                        .clip(Radius.small)
                        .background(p.cardHigh)
                        .clickable { vm.openRescueTerminal() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            IconBtn(
                Icons.copy,
                "复制全部输出",
                {
                    clipboard.setText(AnnotatedString(state.terminalOutput))
                    vm.notifyCopied("已复制终端输出")
                },
                tint = p.text2,
                enabled = state.terminalOutput.isNotBlank(),
                iconSize = 19.dp,
            )
            if (!state.isRescueTerminal) {
                IconBtn(Icons.add, "新开一个终端", { vm.createTerminal() }, tint = p.text2)
            }
            if (state.activeTerminalId != null) IconBtn(Icons.delete, "关闭这个终端", { closing = true }, tint = p.text2, iconSize = 19.dp)
        },
    ) {
        if (state.isRescueTerminal) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "应急终端 (dsh-hostd 守护直连)",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.accent,
                    modifier = Modifier
                        .clip(Radius.small)
                        .background(p.cardHigh)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        } else if (state.terminals.size > 1) {
            TextTabs(
                items = state.terminals.map { it.id to it.title.ifBlank { it.shell } },
                selected = state.activeTerminalId.orEmpty(),
                onSelect = vm::attachTerminal,
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            )
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (state.terminalBusy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = p.card)
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .clip(Radius.medium)
                .background(p.code)
                .verticalScroll(scroll),
        ) {
            SelectionContainer {
                Text(
                    state.terminalOutput.ifEmpty { if (state.terminalBusy) "正在连接…" else "可以输入命令了" },
                    fontFamily = Mono,
                    fontSize = 12.fsp,
                    lineHeight = 18.fsp,
                    color = if (state.terminalOutput.isEmpty()) p.muted else p.text,
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QuickKey("Ctrl+C") { vm.sendTerminalInput("\u0003") }
            QuickKey("Tab") { vm.sendTerminalInput("\t") }
            QuickKey("↑") { vm.sendTerminalInput("\u001B[A") }
            QuickKey("ls") { vm.sendTerminalInput("ls -la\n") }
            QuickKey("git status") { vm.sendTerminalInput("git status -sb\n") }
            QuickKey("clear") { vm.sendTerminalInput("clear\n") }
        }
        Row(
            Modifier.fillMaxWidth().imePadding().padding(horizontal = 12.dp, vertical = 6.dp).clip(Radius.medium).background(p.cardHigh).padding(start = 16.dp, end = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono, color = p.text)
            Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                if (cmd.isEmpty()) Text("输入命令", style = style, color = p.muted)
                BasicTextField(
                    value = cmd,
                    onValueChange = { cmd = it },
                    singleLine = true,
                    textStyle = style,
                    cursorBrush = SolidColor(p.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { run() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            IconBtn(Icons.enter, "执行", ::run, tint = p.onAccent, background = p.accent, size = 38.dp, iconSize = 18.dp)
        }
    }
    if (closing) {
        ConfirmDialog("关闭这个终端？", "里面还在运行的命令会被结束。", "关闭", danger = true, onConfirm = { vm.killActiveTerminal() }) { closing = false }
    }
}

@Composable
private fun QuickKey(label: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Text(
        label,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
        color = p.text,
        modifier = Modifier
            .clip(Radius.small)
            .background(p.cardHigh)
            .clickable { haptics?.tick(); onClick() }
            .padding(horizontal = 13.dp, vertical = 9.dp),
    )
}
