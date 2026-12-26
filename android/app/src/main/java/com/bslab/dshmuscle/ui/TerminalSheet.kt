@file:OptIn(ExperimentalMaterial3Api::class)

package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.UiState

@Composable
fun TerminalSheet(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    var cmd by remember { mutableStateOf("") }
    val scroll = rememberScrollState()

    LaunchedEffect(state.terminalOutput.length) {
        scroll.scrollTo(scroll.maxValue)
    }

    ModalBottomSheet(
        onDismissRequest = vm::closeTerminalSheet,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = LocalWindowLayout.current.sheetMaxWidthDp?.dp ?: BottomSheetDefaults.SheetMaxWidth,
        containerColor = p.card,
        contentColor = p.text,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .imePadding()
                .navigationBarsPadding(),
        ) {
            // Header
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.terminal, null, tint = p.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("远程终端", style = MaterialTheme.typography.titleMedium, color = p.text, modifier = Modifier.weight(1f))
                IconButton(onClick = { vm.createTerminal() }) {
                    Icon(Icons.add, "新建终端", tint = p.accent, modifier = Modifier.size(18.dp))
                }
                if (state.activeTerminalId != null) {
                    IconButton(onClick = { vm.killActiveTerminal() }) {
                        Icon(Icons.delete, "关闭终端", tint = p.danger, modifier = Modifier.size(18.dp))
                    }
                }
            }

            // Terminal tabs
            if (state.terminals.size > 1) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    state.terminals.forEach { t ->
                        val active = t.id == state.activeTerminalId
                        Text(
                            t.title.ifBlank { t.shell },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) p.accent else p.muted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) p.accent.copy(alpha = 0.16f) else p.cardHigh)
                                .border(1.dp, if (active) p.accent else p.stroke, RoundedCornerShape(8.dp))
                                .clickable { vm.attachTerminal(t.id) }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }

            if (state.terminalBusy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = p.card)
            else HorizontalDivider(color = p.stroke)

            // Terminal output viewport
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(p.code)
                    .padding(10.dp)
                    .verticalScroll(scroll),
            ) {
                Text(
                    state.terminalOutput.ifEmpty { if (state.terminalBusy) "连接终端中…" else "终端已就绪" },
                    fontFamily = Mono,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = p.text,
                )
            }

            // Quick shortcut keys
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                QuickKey("Ctrl+C") { vm.sendTerminalInput("\u0003") }
                QuickKey("Tab") { vm.sendTerminalInput("\t") }
                QuickKey("↑") { vm.sendTerminalInput("\u001B[A") }
                QuickKey("ls") { vm.sendTerminalInput("ls -la\n") }
                QuickKey("git status") { vm.sendTerminalInput("git status -sb\n") }
                QuickKey("clear") { vm.sendTerminalInput("clear\n") }
            }

            // Command input bar
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(p.cardHigh)
                    .border(1.dp, p.stroke, RoundedCornerShape(14.dp))
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    if (cmd.isEmpty()) Text("输入命令…", style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono), color = p.muted)
                    BasicTextField(
                        value = cmd,
                        onValueChange = { cmd = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono, color = p.text),
                        cursorBrush = SolidColor(p.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = {
                            vm.sendTerminalInput(cmd + "\n")
                            cmd = ""
                        }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                IconButton(onClick = {
                    vm.sendTerminalInput(cmd + "\n")
                    cmd = ""
                }) {
                    Icon(Icons.send, "执行", tint = p.accent, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun QuickKey(label: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    Text(
        label,
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono),
        color = p.text,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(p.cardHigh)
            .border(1.dp, p.stroke, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}
