package com.bslab.dshmuscle.ui

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bslab.dshmuscle.IslandProgress
import com.bslab.dshmuscle.LiveTaskHub
import com.bslab.dshmuscle.MainActivity
import com.bslab.dshmuscle.NotificationActionBus
import com.bslab.dshmuscle.Notifier
import com.bslab.dshmuscle.R
import com.bslab.dshmuscle.data.ANDROID_16_SDK_INT
import com.bslab.dshmuscle.data.EXTRA_REQUEST_PROMOTED_ONGOING_KEY
import com.bslab.dshmuscle.data.IslandVisibilityPolicy
import com.bslab.dshmuscle.data.QuickApprovalFeedState
import com.bslab.dshmuscle.data.QuickApprovalPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

private const val COUNTDOWN_TAG = "dsh.countdown.local"
private const val COUNTDOWN_ID = 61
private const val COUNTDOWN_SECONDS = 30
private const val UPDATE_INTERVAL_MS = 2_000L
private const val INITIAL_READBACK_DELAY_MS = 500L
private const val REAL_TASK_ABORT_TEXT = "检测到真实任务，已撤下自测（不影响真实通知）"

private val nextRunId = AtomicLong(0L)
private val activeRunId = AtomicLong(0L)

private enum class CountdownObservation {
    PROMOTED,
    PLAIN,
    PLAIN_UNSUPPORTED,
    PLAIN_DISALLOWED,
    NOT_OBSERVED,
}

@Composable
internal fun SystemCountdown() {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext ?: context }
    val scope = rememberCoroutineScope()

    val progress by LiveTaskHub.progress.collectAsStateWithLifecycle()
    val approvalFeed by NotificationActionBus.quickApprovalState.collectAsStateWithLifecycle()
    val realTaskActive = hasActiveRealTask(progress, approvalFeed)

    var running by remember { mutableStateOf(false) }
    var remainingSec by remember { mutableIntStateOf(COUNTDOWN_SECONDS) }
    var resultText by remember { mutableStateOf<String?>(null) }
    var lastObservation by remember { mutableStateOf<CountdownObservation?>(null) }
    var ownRunId by remember { mutableLongStateOf(0L) }
    var testJob by remember { mutableStateOf<Job?>(null) }

    fun finishRun(runId: Long, message: String) {
        if (runId <= 0L || ownRunId != runId) return
        resultText = message
        running = false
        ownRunId = 0L
        val job = testJob
        testJob = null
        cancelOwnIfActive(appContext, runId)
        job?.cancel()
    }

    fun startTest() {
        if (running) return
        val nm = appContext.getSystemService(NotificationManager::class.java)
        if (hasActiveRealTask()) {
            resultText = "当前有进行中的任务或待办，暂不可启动自测"
            return
        }
        checkEnvironment(appContext, nm)?.let { error ->
            resultText = "$error（未检测）"
            return
        }
        val manager = nm ?: return
        val myRunId = nextRunId.incrementAndGet()
        activeRunId.set(myRunId)
        ownRunId = myRunId
        running = true
        remainingSec = COUNTDOWN_SECONDS
        lastObservation = null
        resultText = "正在检查通知是否送达"

        testJob = scope.launch {
            val startElapsed = SystemClock.elapsedRealtime()
            val deadlineElapsed = startElapsed + COUNTDOWN_SECONDS * 1_000L
            val watcher = launch {
                combine(LiveTaskHub.progress, NotificationActionBus.quickApprovalState) { prog, feed ->
                    hasActiveRealTask(prog, feed)
                }.first { it }
                if (activeRunId.get() == myRunId) {
                    finishRun(myRunId, REAL_TASK_ABORT_TEXT)
                }
            }
            try {
                val canPromote = canPostPromoted(manager)
                if (!postCountdown(appContext, manager, myRunId, 0, COUNTDOWN_SECONDS, COUNTDOWN_SECONDS * 1_000L, canPromote)) {
                    resultText = "发送测试通知失败，已停止（未检测）"
                    return@launch
                }

                // Wait briefly for NotificationManagerService IPC without ever re-posting if absent.
                var obs = CountdownObservation.NOT_OBSERVED
                for (attempt in 0..1) {
                    delay(INITIAL_READBACK_DELAY_MS)
                    if (activeRunId.get() != myRunId) return@launch
                    if (hasActiveRealTask()) {
                        finishRun(myRunId, REAL_TASK_ABORT_TEXT)
                        return@launch
                    }
                    obs = observeOwnNotification(manager, canPromote)
                    if (obs != CountdownObservation.NOT_OBSERVED) break
                }
                if (obs == CountdownObservation.NOT_OBSERVED) {
                    resultText = "未检测到活动通知，已停止（未重发）"
                    return@launch
                }
                lastObservation = obs
                resultText = formatObservation(obs)

                val firstDelay = (UPDATE_INTERVAL_MS - (SystemClock.elapsedRealtime() - startElapsed)).coerceAtLeast(100L)
                delay(firstDelay)

                while (activeRunId.get() == myRunId) {
                    if (hasActiveRealTask()) {
                        finishRun(myRunId, REAL_TASK_ABORT_TEXT)
                        return@launch
                    }
                    checkEnvironment(appContext, manager)?.let { error ->
                        resultText = "$error（未检测）"
                        return@launch
                    }
                    val remainingMs = deadlineElapsed - SystemClock.elapsedRealtime()
                    if (remainingMs <= 0L) break

                    val currentCanPromote = canPostPromoted(manager)
                    val currentObs = observeOwnNotification(manager, currentCanPromote)
                    if (currentObs == CountdownObservation.NOT_OBSERVED) {
                        resultText = "测试通知已移除，已停止（不再重发）"
                        return@launch
                    }
                    lastObservation = currentObs
                    val nextRemainingSec = ((remainingMs + 999L) / 1_000L).toInt().coerceIn(1, COUNTDOWN_SECONDS)
                    val elapsedSec = COUNTDOWN_SECONDS - nextRemainingSec
                    remainingSec = nextRemainingSec
                    resultText = formatObservation(currentObs)

                    if (!postCountdown(appContext, manager, myRunId, elapsedSec, nextRemainingSec, remainingMs, currentCanPromote)) {
                        resultText = "更新测试通知失败，已停止"
                        return@launch
                    }
                    delay(minOf(UPDATE_INTERVAL_MS, remainingMs))
                }
                if (activeRunId.get() == myRunId) {
                    resultText = formatObservation(lastObservation ?: CountdownObservation.NOT_OBSERVED, finished = true)
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                watcher.cancel()
                if (ownRunId == myRunId) {
                    running = false
                    ownRunId = 0L
                    testJob = null
                }
                cancelOwnIfActive(appContext, myRunId)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val id = ownRunId
            ownRunId = 0L
            running = false
            val job = testJob
            testJob = null
            if (id > 0L) cancelOwnIfActive(appContext, id)
            job?.cancel()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    haptics?.tick()
                    if (running) {
                        val suffix = lastObservation?.let { formatObservation(it) } ?: "未检测到活动通知"
                        finishRun(ownRunId, "已停止 · $suffix")
                    } else {
                        startTest()
                    }
                },
                enabled = running || !realTaskActive,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, if (running) p.amber.copy(alpha = 0.5f) else p.stroke),
            ) {
                val tint = when {
                    running -> p.amber
                    realTaskActive -> p.muted
                    else -> p.accent
                }
                Icon(if (running) Icons.stop else Icons.play, null, tint = tint, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    if (running) "停止" else "测试 30 秒通知",
                    style = MaterialTheme.typography.labelMedium,
                    color = tint,
                )
            }
            if (running) {
                Text(
                    "剩余 ${remainingSec} 秒 · 回桌面查看",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.muted,
                )
            } else if (realTaskActive) {
                Text(
                    "有真实任务或待办，暂不可自测",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.muted,
                )
            }
        }
        resultText?.let { text ->
            val color = when {
                text.contains("系统已识别为实时更新") -> p.mint
                text.contains("暂不可") || text.contains("未开启") || text.contains("解锁") || text.contains("失败") -> p.amber
                else -> p.muted
            }
            Text(text, style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}

private fun hasActiveRealTask(
    progress: IslandProgress? = LiveTaskHub.progress.value,
    feed: QuickApprovalFeedState = NotificationActionBus.quickApprovalState.value,
): Boolean {
    if (progress != null) return true
    if (IslandVisibilityPolicy.eligibleApprovals(feed).isNotEmpty()) return true
    val hostId = feed.hostId?.takeIf { it.isNotBlank() } ?: return false
    return feed.hasActiveConsumer && feed.linkOnline && feed.connectionGen > 0L &&
        feed.items.any { item ->
            item.token.isValid &&
                item.token.hostId == hostId &&
                item.token.connectionGen == feed.connectionGen &&
                item.phase != QuickApprovalPhase.CONFIRMED &&
                item.phase != QuickApprovalPhase.SUBMITTED_UNCONFIRMED &&
                item.phase != QuickApprovalPhase.MODIFY_PROMPT_SUBMITTED &&
                item.phase != QuickApprovalPhase.EXPIRED_OR_GONE
        }
}

private fun checkEnvironment(context: Context, nm: NotificationManager?): String? {
    if (nm == null) return "未检测到通知服务，无法发送测试通知"
    if (!Notifier.canPost(context) || !runCatching { nm.areNotificationsEnabled() }.getOrDefault(false)) {
        return "通知权限未开启，无法发送测试通知"
    }
    val channelEnabled = runCatching {
        nm.getNotificationChannel(Notifier.CH_PROGRESS)?.importance?.let {
            it != NotificationManager.IMPORTANCE_NONE
        } == true
    }.getOrDefault(false)
    if (!channelEnabled) return "任务实况进度通知渠道未开启，无法发送测试通知"
    val unlocked = runCatching {
        val km = context.getSystemService(KeyguardManager::class.java) ?: return@runCatching false
        !km.isKeyguardLocked && !km.isDeviceLocked
    }.getOrDefault(false)
    return if (unlocked) null else "请先解锁屏幕后再测试通知"
}

private fun canPostPromoted(nm: NotificationManager): Boolean =
    Build.VERSION.SDK_INT >= ANDROID_16_SDK_INT &&
        runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)

private fun findOwnNotification(nm: NotificationManager): Notification? = runCatching {
    nm.activeNotifications
        ?.firstOrNull { it.tag == COUNTDOWN_TAG && it.id == COUNTDOWN_ID }
        ?.notification
}.getOrNull()

private fun observeOwnNotification(nm: NotificationManager, canPromote: Boolean): CountdownObservation {
    val notification = findOwnNotification(nm) ?: return CountdownObservation.NOT_OBSERVED
    if (Build.VERSION.SDK_INT < ANDROID_16_SDK_INT) return CountdownObservation.PLAIN_UNSUPPORTED
    val promoted = runCatching { (notification.flags and Notification.FLAG_PROMOTED_ONGOING) != 0 }.getOrDefault(false)
    return when {
        promoted -> CountdownObservation.PROMOTED
        !canPromote -> CountdownObservation.PLAIN_DISALLOWED
        else -> CountdownObservation.PLAIN
    }
}

private fun formatObservation(obs: CountdownObservation, finished: Boolean = false): String {
    val prefix = if (finished) "测试结束 · " else ""
    return prefix + when (obs) {
        CountdownObservation.PROMOTED -> "系统已识别为实时更新"
        CountdownObservation.PLAIN -> "已收到普通进度通知"
        CountdownObservation.PLAIN_UNSUPPORTED -> "普通通知已送达，本机系统低于 Android 16"
        CountdownObservation.PLAIN_DISALLOWED -> "普通通知已送达，系统未开启实时更新"
        CountdownObservation.NOT_OBSERVED -> "未检测到活动通知"
    }
}

private fun postCountdown(
    context: Context,
    nm: NotificationManager,
    runId: Long,
    elapsedSec: Int,
    remainingSec: Int,
    remainingMs: Long,
    requestPromoted: Boolean,
): Boolean {
    if (activeRunId.get() != runId || hasActiveRealTask()) return false
    val openIntent = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    val contentPi = PendingIntent.getActivity(
        context,
        COUNTDOWN_ID,
        openIntent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    fun plainBuilder(): Notification.Builder = Notification.Builder(context, Notifier.CH_PROGRESS)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle("本机倒计时")
        .setContentText("还剩 ${remainingSec} 秒")
        .setContentIntent(contentPi)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setAutoCancel(false)
        .setShowWhen(true)
        .setWhen(System.currentTimeMillis())
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setCategory(Notification.CATEGORY_PROGRESS)
        .setProgress(COUNTDOWN_SECONDS, elapsedSec.coerceIn(0, COUNTDOWN_SECONDS), false)
        .setTimeoutAfter(remainingMs.coerceAtLeast(1L))

    val builder = plainBuilder()
    val usePromoted = if (requestPromoted && Build.VERSION.SDK_INT >= ANDROID_16_SDK_INT) {
        runCatching {
            builder.addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING_KEY, true) })
            builder.setShortCriticalText("${remainingSec}s")
            true
        }.getOrDefault(false)
    } else {
        false
    }
    val finalBuilder = if (requestPromoted && !usePromoted) plainBuilder() else builder
    return runCatching { nm.notify(COUNTDOWN_TAG, COUNTDOWN_ID, finalBuilder.build()) }.isSuccess
}

private fun cancelOwnIfActive(context: Context, runId: Long) {
    if (!activeRunId.compareAndSet(runId, 0L)) return
    runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(COUNTDOWN_TAG, COUNTDOWN_ID) }
}
