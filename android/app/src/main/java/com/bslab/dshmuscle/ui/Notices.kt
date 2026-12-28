package com.bslab.dshmuscle.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.CrossHostBannerState
import kotlinx.coroutines.delay

/** Messages that drop in from the top: another computer calling, an error, or a short confirmation. */
@Composable
fun TopNotices(
    banner: CrossHostBannerState?,
    error: String?,
    toast: String?,
    onOpenBanner: () -> Unit,
    onDismissBanner: () -> Unit,
    onDismissError: () -> Unit,
    onDismissToast: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val message = error ?: toast
    val isError = error != null
    // Longer texts stay longer; nobody reads three lines in two seconds.
    LaunchedEffect(message, isError) {
        val text = message ?: return@LaunchedEffect
        delay(if (isError) 6_000L + text.length * 40L else 1_800L + text.length * 70L)
        if (isError) onDismissError() else onDismissToast()
    }
    // Keep the last text while it fades out.
    var lastBanner by remember { mutableStateOf(banner) }
    if (banner != null) lastBanner = banner
    var last by remember { mutableStateOf(message.orEmpty() to isError) }
    if (message != null) last = message to isError

    Column(
        modifier.statusBarsPadding().padding(horizontal = 14.dp, vertical = 8.dp).widthIn(max = 560.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedVisibility(banner != null, enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut()) {
            lastBanner?.let { CrossHostNotice(it, onOpenBanner, onDismissBanner) }
        }
        AnimatedVisibility(
            message != null,
            // Below the title bar: back, stop and pause stay reachable while a message is up.
            modifier = Modifier.padding(top = if (banner == null) 48.dp else 0.dp),
            enter = slideInVertically { -it / 2 } + fadeIn(),
            exit = fadeOut(),
        ) {
            MessageNotice(last.first, last.second) { if (last.second) onDismissError() else onDismissToast() }
        }
    }
}

@Composable
private fun CrossHostNotice(banner: CrossHostBannerState, onOpen: () -> Unit, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val urgent = banner.urgency == "critical"
    Row(
        Modifier
            .fillMaxWidth()
            .floating(RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.computer, null, tint = if (urgent) p.danger else p.accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(banner.title, style = MaterialTheme.typography.titleSmall, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(banner.body, style = MaterialTheme.typography.bodySmall, color = p.text2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        TextAction("切过去", onOpen, color = if (urgent) p.danger else p.accent)
        IconBtn(Icons.close, "关闭提醒", onDismiss, tint = p.muted, size = 38.dp, iconSize = 16.dp)
    }
}

@Composable
private fun MessageNotice(text: String, isError: Boolean, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier
            .floating(RoundedCornerShape(18.dp))
            .clickable(onClick = onDismiss)
            .heightIn(min = 46.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp)
            .semantics { liveRegion = if (isError) LiveRegionMode.Assertive else LiveRegionMode.Polite },
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            if (isError) Icons.warning else Icons.info,
            null,
            tint = if (isError) p.danger else p.accent,
            modifier = Modifier.padding(top = 1.dp).size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.weight(1f, fill = false))
    }
}
