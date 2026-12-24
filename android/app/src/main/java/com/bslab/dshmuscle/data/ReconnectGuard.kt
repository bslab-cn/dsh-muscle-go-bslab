package com.bslab.dshmuscle.data

/**
 * Guards auto-reconnect against tight disconnect storms (for example, when a
 * deterministic post-connect failure immediately tears down the tunnel after
 * `repo.connect()` succeeds).
 *
 * Normal transient network drops (after being stably online for at least
 * [stableOnlineMs]) keep the fast 800ms reconnect cadence. Consecutive rapid
 * disconnects escalate backoff and pause auto-reconnect after
 * [maxRapidDisconnects] cycles so the UI remains responsive and the user can
 * inspect the reason or switch sessions.
 */
class ReconnectGuard(
    private val stableOnlineMs: Long = DEFAULT_STABLE_ONLINE_MS,
    private val maxRapidDisconnects: Int = DEFAULT_MAX_RAPID_DISCONNECTS,
) {
    private var lastOnlineAtMs: Long = 0L
    private var rapidStreak: Int = 0

    val currentRapidStreak: Int
        get() = rapidStreak

    fun onOnline(nowMs: Long) {
        lastOnlineAtMs = nowMs
    }

    fun reset() {
        lastOnlineAtMs = 0L
        rapidStreak = 0
    }

    /**
     * Evaluates a disconnect event and returns either the reconnect backoff
     * schedule to try or `Pause` when consecutive rapid disconnects exceeded
     * [maxRapidDisconnects].
     */
    fun onDisconnected(nowMs: Long, immediate: Boolean): ReconnectPlan {
        if (immediate) {
            rapidStreak = 0
            return ReconnectPlan.Retry(IMMEDIATE_DELAYS)
        }
        val livedMs = if (lastOnlineAtMs > 0L && nowMs >= lastOnlineAtMs) {
            nowMs - lastOnlineAtMs
        } else {
            Long.MAX_VALUE
        }
        if (livedMs < stableOnlineMs) {
            rapidStreak += 1
        } else {
            rapidStreak = 0
        }
        lastOnlineAtMs = 0L
        if (rapidStreak >= maxRapidDisconnects) {
            return ReconnectPlan.Pause(rapidStreak)
        }
        val startIndex = rapidStreak.coerceIn(0, NORMAL_DELAYS.lastIndex)
        return ReconnectPlan.Retry(NORMAL_DELAYS.drop(startIndex))
    }

    companion object {
        const val DEFAULT_STABLE_ONLINE_MS = 8_000L
        const val DEFAULT_MAX_RAPID_DISCONNECTS = 5
        val IMMEDIATE_DELAYS = listOf(150L, 1_500L, 3_000L, 6_000L, 12_000L, 25_000L)
        val NORMAL_DELAYS = listOf(800L, 2_000L, 5_000L, 10_000L, 20_000L, 30_000L)
    }
}

sealed interface ReconnectPlan {
    data class Retry(val delaysMs: List<Long>) : ReconnectPlan
    data class Pause(val rapidStreak: Int) : ReconnectPlan
}
