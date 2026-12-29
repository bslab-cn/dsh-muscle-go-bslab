package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.Incoming
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Splits host events into two lanes:
 * 1. Lossless [controlIncoming] (`Channel.UNLIMITED`) for lifecycle events (`Disconnected`,
 *    `StreamClosed`, `Lagged`, `StreamLagged`) and control/priority streams (approvals,
 *    workspaces, jobs, mcp, auto-resume). These are never dropped even if a token stream bursts.
 * 2. Bounded [streamingIncoming] (`Channel`, `SUSPEND` with non-blocking `trySend` at dispatch)
 *    for high-frequency token/terminal streams (`session/follow`, `terminal/...`). When the
 *    buffer fills, the affected stream ID is flagged once in `laggedStreams` and a single
 *    [Incoming.StreamLagged] signal is routed to [controlIncoming] so the caller can resync
 *    with a fresh snapshot.
 */
class IncomingEventRouter(streamingBufferCapacity: Int = 1024) {
    private val priorityStreams: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val laggedStreams: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    private val _controlIncoming = Channel<Incoming>(capacity = Channel.UNLIMITED)
    val controlIncoming: Flow<Incoming> = _controlIncoming.receiveAsFlow()

    private val _streamingChannel = Channel<Incoming>(
        capacity = streamingBufferCapacity,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    val streamingIncoming: Flow<Incoming> = _streamingChannel.receiveAsFlow()

    fun registerStream(endpoint: String, streamId: String) {
        if (streamId.isBlank()) return
        laggedStreams.remove(streamId)
        if (isPriorityEndpoint(endpoint)) priorityStreams.add(streamId)
    }

    fun unregisterStream(streamId: String) {
        if (streamId.isNotBlank()) {
            priorityStreams.remove(streamId)
            laggedStreams.remove(streamId)
        }
    }

    fun ackStreamResync(streamId: String) {
        if (streamId.isNotBlank()) {
            laggedStreams.remove(streamId)
        }
    }

    fun clearStreams() {
        priorityStreams.clear()
        laggedStreams.clear()
    }

    fun dispatch(event: Incoming) {
        when (event) {
            is Incoming.Disconnected -> {
                priorityStreams.clear()
                laggedStreams.clear()
                _controlIncoming.trySend(event)
            }
            is Incoming.StreamClosed -> {
                priorityStreams.remove(event.streamId)
                laggedStreams.remove(event.streamId)
                _controlIncoming.trySend(event)
            }
            is Incoming.Lagged, is Incoming.StreamLagged -> {
                _controlIncoming.trySend(event)
            }
            is Incoming.Frame -> {
                if (event.streamId in priorityStreams) {
                    _controlIncoming.trySend(event)
                } else {
                    val sent = _streamingChannel.trySend(event)
                    if (!sent.isSuccess && event.streamId.isNotBlank() && laggedStreams.add(event.streamId)) {
                        _controlIncoming.trySend(Incoming.StreamLagged(event.streamId))
                    }
                }
            }
        }
    }

    companion object {
        fun isPriorityEndpoint(endpoint: String): Boolean {
            val e = endpoint.trim().lowercase()
            return e != "session/follow" && !e.startsWith("terminal/") && e != "rescue.terminal"
        }
    }
}
