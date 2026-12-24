package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.Incoming
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Splits host events into two lanes:
 * 1. Lossless [controlIncoming] (`Channel.UNLIMITED`) for lifecycle events (`Disconnected`,
 *    `StreamClosed`) and control/priority streams (approvals, workspaces, jobs, mcp, auto-resume).
 *    These are never dropped even if a token stream bursts.
 * 2. Bounded [streamingIncoming] (`SharedFlow`, `DROP_OLDEST`) for high-frequency token/terminal
 *    streams (`session/follow`, `terminal/...`), protecting memory under slow UI consumers.
 */
class IncomingEventRouter(streamingBufferCapacity: Int = 1024) {
    private val priorityStreams: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    private val _controlIncoming = Channel<Incoming>(capacity = Channel.UNLIMITED)
    val controlIncoming: Flow<Incoming> = _controlIncoming.receiveAsFlow()

    private val _streamingIncoming = MutableSharedFlow<Incoming>(
        extraBufferCapacity = streamingBufferCapacity,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val streamingIncoming: SharedFlow<Incoming> = _streamingIncoming

    fun registerStream(endpoint: String, streamId: String) {
        if (streamId.isBlank()) return
        if (isPriorityEndpoint(endpoint)) priorityStreams.add(streamId)
    }

    fun unregisterStream(streamId: String) {
        if (streamId.isNotBlank()) priorityStreams.remove(streamId)
    }

    fun clearStreams() {
        priorityStreams.clear()
    }

    fun dispatch(event: Incoming) {
        when (event) {
            is Incoming.Disconnected -> {
                priorityStreams.clear()
                _controlIncoming.trySend(event)
            }
            is Incoming.StreamClosed -> {
                priorityStreams.remove(event.streamId)
                _controlIncoming.trySend(event)
            }
            is Incoming.Frame -> {
                if (event.streamId in priorityStreams) {
                    _controlIncoming.trySend(event)
                } else {
                    _streamingIncoming.tryEmit(event)
                }
            }
        }
    }

    companion object {
        fun isPriorityEndpoint(endpoint: String): Boolean {
            val e = endpoint.trim().lowercase()
            return e != "session/follow" && !e.startsWith("terminal/")
        }
    }
}
