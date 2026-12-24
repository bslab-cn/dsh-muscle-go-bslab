package com.bslab.dshmuscle.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Coordinates WiFi-only LAN direct upgrades, proactive pre-expiry ticket renewals,
 * and lifecycle cleanup on a single owner scope so ConnectivityManager callbacks
 * never race with UI/state triggers.
 */
class LanDirectCoordinator(
    private val scope: CoroutineScope,
    private val lanDirect: LanDirectClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val retryCooldownMs: Long = DEFAULT_RETRY_COOLDOWN_MS,
    private val canUpgrade: () -> Boolean,
    private val resolveSessionId: () -> String?,
    private val fetchTicketRaw: suspend (sessionId: String) -> String?,
    private val onRouteChanged: (String) -> Unit,
) {
    @Volatile
    var networkKind: NetworkTransportKind = NetworkTransportKind.None
        private set

    private var probeJob: Job? = null
    private var lastAttemptMs: Long = 0L

    val isWifi: Boolean
        get() = networkKind == NetworkTransportKind.Wifi

    val isActive: Boolean
        get() = lanDirect.isActive

    init {
        lanDirect.onRouteChanged = onRouteChanged
        lanDirect.onRenewalNeeded = { scope.launch { maybeRenew() } }
    }

    fun seedNetworkKind(kind: NetworkTransportKind) {
        networkKind = kind
    }

    fun onTransportKindChanged(kind: NetworkTransportKind) {
        scope.launch {
            val prev = networkKind
            networkKind = kind
            if (kind != NetworkTransportKind.Wifi) {
                probeJob?.cancel()
                probeJob = null
                lanDirect.deactivate()
            } else if (prev != NetworkTransportKind.Wifi) {
                maybeUpgrade(force = true)
            }
        }
    }

    fun maybeUpgrade(force: Boolean = false) {
        if (!canUpgrade() || lanDirect.isActive) return
        if (networkKind != NetworkTransportKind.Wifi) return
        if (probeJob?.isActive == true) return
        val now = clock()
        if (!force && now - lastAttemptMs < retryCooldownMs) return
        lastAttemptMs = now
        launchProbe()
    }

    fun maybeRenew() {
        if (!canUpgrade() || !lanDirect.isActive) return
        if (networkKind != NetworkTransportKind.Wifi) return
        if (!lanDirect.needsRenewal(clock())) return
        if (probeJob?.isActive == true) return
        launchProbe()
    }

    fun deactivate() {
        probeJob?.cancel()
        probeJob = null
        if (lanDirect.isActive) lanDirect.deactivate()
    }

    fun dispose() {
        probeJob?.cancel()
        probeJob = null
        lanDirect.onRouteChanged = {}
        lanDirect.onRenewalNeeded = {}
        lanDirect.deactivate()
    }

    private fun launchProbe() {
        probeJob = scope.launch(ioDispatcher) {
            runCatching {
                val sid = resolveSessionId() ?: return@runCatching
                val raw = fetchTicketRaw(sid)
                val ticket = lanDirect.parseTicket(raw) ?: return@runCatching
                if (canUpgrade() && networkKind == NetworkTransportKind.Wifi) {
                    lanDirect.probeAndActivate(ticket, clock())
                }
            }
        }
    }

    companion object {
        const val DEFAULT_RETRY_COOLDOWN_MS = 30_000L
    }
}
