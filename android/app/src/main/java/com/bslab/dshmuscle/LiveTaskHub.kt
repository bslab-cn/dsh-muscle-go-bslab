package com.bslab.dshmuscle

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.bslab.dshmuscle.data.ANDROID_16_SDK_INT
import com.bslab.dshmuscle.data.EXTRA_REQUEST_PROMOTED_ONGOING_KEY
import com.bslab.dshmuscle.data.LiveTaskPolicy
import com.bslab.dshmuscle.data.LiveTaskStateTracker
import com.bslab.dshmuscle.data.LiveTaskUpdateOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class IslandProgress(
    val hostId: String,
    val connectionGen: Long,
    val sessionId: String,
    val done: Int,
    val total: Int,
    val selected: Boolean,
)

/**
 * In-memory live task state shared between [Notifier] and local island UI, plus an honest
 * single-line status summary derived strictly from this app's own live progress notification.
 */
internal object LiveTaskHub {
    private val tracker = LiveTaskStateTracker()
    private val _progress = MutableStateFlow<IslandProgress?>(null)
    val progress: StateFlow<IslandProgress?> = _progress.asStateFlow()

    internal fun update(
        hostId: String,
        connectionGen: Long,
        sessionId: String,
        done: Int,
        total: Int,
        selected: Boolean,
    ): LiveTaskUpdateOutcome {
        val outcome = tracker.update(
            hostId = hostId,
            connectionGen = connectionGen,
            sessionId = sessionId,
            done = done,
            total = total,
            selected = selected,
        )
        when (outcome) {
            LiveTaskUpdateOutcome.IgnoredStale -> Unit
            is LiveTaskUpdateOutcome.ClearedInvalid -> _progress.value = null
            is LiveTaskUpdateOutcome.Accepted -> {
                val s = outcome.snapshot
                _progress.value = IslandProgress(
                    hostId = s.hostId,
                    connectionGen = s.connectionGen,
                    sessionId = s.sessionId,
                    done = s.done,
                    total = s.total,
                    selected = s.selected,
                )
            }
        }
        return outcome
    }

    internal fun clear(expectedGen: Long? = null): Boolean {
        val cleared = tracker.clear(expectedGen)
        if (cleared) {
            _progress.value = null
        }
        return cleared
    }

    internal fun resetForNewOwner() {
        tracker.resetForNewOwner()
        _progress.value = null
    }

    fun systemSummary(context: Context): String {
        val nm = context.getSystemService(NotificationManager::class.java)
            ?: return LiveTaskPolicy.formatSystemSummary(
                LiveTaskPolicy.classifySystemSummary(
                    notificationsAllowed = false,
                    progressChannelEnabled = false,
                    sdkInt = Build.VERSION.SDK_INT,
                    canPostPromoted = false,
                    hasActiveProgressNotification = false,
                    hasPromotableCharacteristics = false,
                    isPromotedOngoing = false,
                ),
            )
        val notificationsAllowed = Notifier.canPost(context) &&
            runCatching { nm.areNotificationsEnabled() }.getOrDefault(false)
        val channelEnabled = runCatching {
            nm.getNotificationChannel(Notifier.CH_PROGRESS)?.importance?.let {
                it != NotificationManager.IMPORTANCE_NONE
            } == true
        }.getOrDefault(false)
        val canPostPromoted = if (Build.VERSION.SDK_INT >= ANDROID_16_SDK_INT) {
            runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)
        } else {
            false
        }
        val activeNotification = if (notificationsAllowed && channelEnabled && Build.VERSION.SDK_INT >= ANDROID_16_SDK_INT) {
            runCatching {
                nm.activeNotifications
                    ?.firstOrNull { it.id == Notifier.ID_LIVE_PROGRESS && it.tag == null }
                    ?.notification
            }.getOrNull()
        } else {
            null
        }
        val hasPromotable = if (activeNotification != null && Build.VERSION.SDK_INT >= ANDROID_16_SDK_INT) {
            runCatching {
                activeNotification.extras.getBoolean(EXTRA_REQUEST_PROMOTED_ONGOING_KEY) &&
                    activeNotification.hasPromotableCharacteristics()
            }.getOrDefault(false)
        } else {
            false
        }
        val isPromotedOngoing = if (activeNotification != null && Build.VERSION.SDK_INT >= ANDROID_16_SDK_INT) {
            runCatching { (activeNotification.flags and Notification.FLAG_PROMOTED_ONGOING) != 0 }.getOrDefault(false)
        } else {
            false
        }
        val status = LiveTaskPolicy.classifySystemSummary(
            notificationsAllowed = notificationsAllowed,
            progressChannelEnabled = channelEnabled,
            sdkInt = Build.VERSION.SDK_INT,
            canPostPromoted = canPostPromoted,
            hasActiveProgressNotification = activeNotification != null,
            hasPromotableCharacteristics = hasPromotable,
            isPromotedOngoing = isPromotedOngoing,
        )
        return LiveTaskPolicy.formatSystemSummary(status)
    }
}
