package com.bslab.dshmuscle.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.data.ApprovalCopy
import kotlinx.coroutines.delay

/** One risky step of phone control: what, why it was stopped, and how long is left to answer. */
@Composable
fun PhoneConfirmPanel(step: String, reason: String, deadline: Long, onAnswer: (Boolean) -> Unit) {
    val p = LocalPalette.current
    val armed = rememberArmed(deadline)
    var left by remember(deadline) { mutableLongStateOf((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)) }
    LaunchedEffect(deadline) {
        while (left > 0L) {
            delay(250)
            left = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        }
    }
    LightStatusBarIcons(active = true)
    BackHandler {}
    Box(Modifier.fillMaxSize().background(scrimColor()).pointerInput(Unit) {}.statusBarsPadding(), contentAlignment = Alignment.BottomCenter) {
        DockPanel(Modifier.widthIn(max = 600.dp)) {
            Text("AI 要在这台手机上做一步", style = MaterialTheme.typography.titleLarge, color = p.text)
            Text("${(left + 999) / 1000} 秒内不处理，会自动拒绝", style = MaterialTheme.typography.bodySmall, color = p.text2)
            Spacer(Modifier.height(14.dp))
            Text(
                step,
                style = MaterialTheme.typography.bodyLarge,
                color = p.text,
                modifier = Modifier.fillMaxWidth().clip(Radius.medium).background(p.cardHigh).padding(horizontal = 16.dp, vertical = 14.dp),
            )
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.warning, null, tint = p.danger, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(9.dp))
                Text(reason, style = MaterialTheme.typography.bodyMedium, color = p.danger)
            }
            // Refusing by hand also switches phone control off (see PhoneControlBridge.resolveConfirmation).
            Text(
                "拒绝会同时关闭「AI 操作本机」，要再用可以到设置里打开。",
                style = MaterialTheme.typography.bodySmall,
                color = p.text2,
                modifier = Modifier.padding(top = 10.dp, bottom = 16.dp),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SoftButton("拒绝并关闭", { onAnswer(false) }, Modifier.weight(1f))
                SoftButton(ApprovalCopy.ALLOW_ONCE_RISKY, { if (armed) onAnswer(true) }, Modifier.weight(1f), tone = Tone.Danger)
            }
        }
    }
}
