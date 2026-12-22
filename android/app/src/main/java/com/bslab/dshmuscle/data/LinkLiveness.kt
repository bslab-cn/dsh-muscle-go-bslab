package com.bslab.dshmuscle.data

enum class NetworkTransportKind {
    Wifi,
    Cellular,
    Ethernet,
    Other,
    None,
}

data class LivenessTicket(
    val id: Long,
    val hostId: String,
    val linkEpoch: Long,
    val connectionGen: Long,
    val reason: String,
    val attempt: Int,
)

sealed interface LivenessTriggerDecision {
    data object Skip : LivenessTriggerDecision
    data class ProbeNow(val ticket: LivenessTicket) : LivenessTriggerDecision
}

enum class LivenessProbeOutcome {
    Alive,
    Failed,
    Cancelled,
}

sealed interface LivenessFinishResult {
    data object IgnoreStale : LivenessFinishResult
    data object Alive : LivenessFinishResult
    data class Retry(val ticket: LivenessTicket, val delayMs: Long) : LivenessFinishResult
    data class ConfirmDead(val reason: String) : LivenessFinishResult
}

/**
 * Pure-Kotlin coordinator protecting online links against foreground/network jitter:
 * - Single-flight: never runs overlapping liveness probes.
 * - Debounce: suppresses repeated triggers inside [debounceMs].
 * - Transient jitter guard: requires [failuresToDisconnect] consecutive failures before
 *   reusing the existing reconnect flow.
 * - Host + linkEpoch + connectionGen guard: discards stale probe completions immediately.
 */
class LinkLivenessCoordinator(
    private val debounceMs: Long = 2_500L,
    private val failuresToDisconnect: Int = 2,
    private val retryDelayMs: Long = 1_200L,
) {
    private val lock = Any()
    private var nextId: Long = 1L
    private var inFlight: LivenessTicket? = null
    private var lastTriggerMs: Long = -debounceMs - 1L
    private var consecutiveFailures: Int = 0
    private var trackedHostId: String? = null
    private var trackedLinkEpoch: Long = -1L
    private var trackedConnectionGen: Long = -1L
    private var lastNetworkKey: String? = null
    private var lastTransport: NetworkTransportKind = NetworkTransportKind.None

    /**
     * Returns true when a ConnectivityManager callback indicates a meaningful transport
     * or active network handle change (Wi-Fi <-> Cellular, new network), ignoring noisy
     * capability updates on the same transport.
     */
    fun recordNetworkAndShouldProbe(
        networkKey: String,
        transport: NetworkTransportKind,
        hasInternet: Boolean,
    ): Boolean = synchronized(lock) {
        if (!hasInternet || transport == NetworkTransportKind.None) return@synchronized false
        val prevKey = lastNetworkKey
        val prevTransport = lastTransport
        lastNetworkKey = networkKey
        lastTransport = transport
        if (prevKey == null) return@synchronized false
        prevKey != networkKey || prevTransport != transport
    }

    fun tryBegin(
        hostId: String?,
        linkEpoch: Long,
        connectionGen: Long,
        linkOnline: Boolean,
        reason: String,
        nowMs: Long,
        bypassDebounce: Boolean = false,
    ): LivenessTriggerDecision = synchronized(lock) {
        if (!linkOnline || hostId.isNullOrBlank()) {
            return@synchronized LivenessTriggerDecision.Skip
        }
        syncContextLocked(hostId, linkEpoch, connectionGen)
        if (inFlight != null) {
            return@synchronized LivenessTriggerDecision.Skip
        }
        if (!bypassDebounce && nowMs - lastTriggerMs < debounceMs) {
            return@synchronized LivenessTriggerDecision.Skip
        }
        lastTriggerMs = nowMs
        val ticket = LivenessTicket(
            id = nextId++,
            hostId = hostId,
            linkEpoch = linkEpoch,
            connectionGen = connectionGen,
            reason = reason,
            attempt = consecutiveFailures + 1,
        )
        inFlight = ticket
        LivenessTriggerDecision.ProbeNow(ticket)
    }

    fun finish(
        ticket: LivenessTicket,
        outcome: LivenessProbeOutcome,
        currentHostId: String?,
        currentLinkEpoch: Long,
        currentConnectionGen: Long,
        currentLinkOnline: Boolean,
    ): LivenessFinishResult = synchronized(lock) {
        val active = inFlight
        if (active == null || active.id != ticket.id) {
            return@synchronized LivenessFinishResult.IgnoreStale
        }
        if (!currentLinkOnline ||
            currentHostId != ticket.hostId ||
            currentLinkEpoch != ticket.linkEpoch ||
            currentConnectionGen != ticket.connectionGen
        ) {
            inFlight = null
            consecutiveFailures = 0
            return@synchronized LivenessFinishResult.IgnoreStale
        }

        return@synchronized when (outcome) {
            LivenessProbeOutcome.Alive -> {
                inFlight = null
                consecutiveFailures = 0
                LivenessFinishResult.Alive
            }
            LivenessProbeOutcome.Cancelled -> {
                inFlight = null
                LivenessFinishResult.IgnoreStale
            }
            LivenessProbeOutcome.Failed -> {
                consecutiveFailures += 1
                if (consecutiveFailures >= failuresToDisconnect) {
                    inFlight = null
                    consecutiveFailures = 0
                    LivenessFinishResult.ConfirmDead(ticket.reason)
                } else {
                    val retry = LivenessTicket(
                        id = nextId++,
                        hostId = ticket.hostId,
                        linkEpoch = ticket.linkEpoch,
                        connectionGen = ticket.connectionGen,
                        reason = ticket.reason,
                        attempt = consecutiveFailures + 1,
                    )
                    inFlight = retry
                    LivenessFinishResult.Retry(retry, retryDelayMs)
                }
            }
        }
    }

    fun reset() = synchronized(lock) {
        inFlight = null
        consecutiveFailures = 0
        trackedHostId = null
        trackedLinkEpoch = -1L
        trackedConnectionGen = -1L
    }

    private fun syncContextLocked(hostId: String, linkEpoch: Long, connectionGen: Long) {
        if (trackedHostId != hostId || trackedLinkEpoch != linkEpoch || trackedConnectionGen != connectionGen) {
            trackedHostId = hostId
            trackedLinkEpoch = linkEpoch
            trackedConnectionGen = connectionGen
            inFlight = null
            consecutiveFailures = 0
        }
    }
}
