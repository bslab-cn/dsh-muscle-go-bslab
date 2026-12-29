package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.Incoming
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingEventRouterTest {
    @Test
    fun classifiesPriorityVsHighFrequencyStreamingEndpoints() {
        assertFalse(IncomingEventRouter.isPriorityEndpoint("session/follow"))
        assertFalse(IncomingEventRouter.isPriorityEndpoint("terminal/attach"))
        assertFalse(IncomingEventRouter.isPriorityEndpoint("rescue.terminal"))
        assertTrue(IncomingEventRouter.isPriorityEndpoint("\$events"))
        assertTrue(IncomingEventRouter.isPriorityEndpoint("workspace/watch"))
        assertTrue(IncomingEventRouter.isPriorityEndpoint("session/autoResume"))
    }

    @Test
    fun controlAndApprovalEventsAreNeverDroppedUnderStreamingFlood() = runBlocking {
        val router = IncomingEventRouter(streamingBufferCapacity = 8)
        router.registerStream("\$events", "approval-1")
        router.registerStream("session/follow", "follow-1")

        // Flood 2000 token deltas into bounded streaming lane without any collector attached.
        repeat(2000) { i ->
            router.dispatch(Incoming.Frame("follow-1", JSONObject().put("delta", i)))
        }

        // Emit critical control events interleaved with streaming flood.
        router.dispatch(Incoming.Frame("approval-1", JSONObject().put("req", "a1")))
        router.dispatch(Incoming.StreamClosed("follow-1", "eof"))
        router.dispatch(Incoming.Disconnected("net-reset"))

        val received = router.controlIncoming.take(4).toList()
        assertEquals(4, received.size)
        assertEquals(Incoming.StreamLagged("follow-1"), received[0])
        assertTrue(received[1] is Incoming.Frame)
        assertEquals("approval-1", (received[1] as Incoming.Frame).streamId)
        assertTrue(received[2] is Incoming.StreamClosed)
        assertTrue(received[3] is Incoming.Disconnected)
    }

    @Test
    fun streamLaggedDeduplicatesUntilResyncOrLifecycleReset() = runBlocking {
        val router = IncomingEventRouter(streamingBufferCapacity = 2)
        router.registerStream("session/follow", "follow-1")

        // Fill capacity (2) and overflow repeatedly.
        repeat(5) { i ->
            router.dispatch(Incoming.Frame("follow-1", JSONObject().put("i", i)))
        }
        // Only a single StreamLagged notification should be emitted for follow-1.
        assertEquals(Incoming.StreamLagged("follow-1"), router.controlIncoming.first())

        // After ackStreamResync, a subsequent overflow emits StreamLagged again.
        router.ackStreamResync("follow-1")
        router.dispatch(Incoming.Frame("follow-1", JSONObject().put("i", 99)))
        assertEquals(Incoming.StreamLagged("follow-1"), router.controlIncoming.first())

        // After registerStream, a subsequent overflow emits StreamLagged again.
        router.registerStream("session/follow", "follow-1")
        router.dispatch(Incoming.Frame("follow-1", JSONObject().put("i", 100)))
        assertEquals(Incoming.StreamLagged("follow-1"), router.controlIncoming.first())

        // After unregisterStream, a subsequent overflow emits StreamLagged again.
        router.unregisterStream("follow-1")
        router.dispatch(Incoming.Frame("follow-1", JSONObject().put("i", 101)))
        assertEquals(Incoming.StreamLagged("follow-1"), router.controlIncoming.first())

        // After clearStreams, a subsequent overflow emits StreamLagged again.
        router.clearStreams()
        router.dispatch(Incoming.Frame("follow-1", JSONObject().put("i", 102)))
        assertEquals(Incoming.StreamLagged("follow-1"), router.controlIncoming.first())

        // Verify sentinel sent afterwards arrives without extra StreamLagged ahead of it.
        router.dispatch(Incoming.Lagged(skipped = 42L))
        assertEquals(Incoming.Lagged(skipped = 42L), router.controlIncoming.first())
    }

    @Test
    fun preRegisteredStreamPreservesFirstSnapshotAndOrder() = runBlocking {
        val router = IncomingEventRouter(streamingBufferCapacity = 16)
        router.registerStream("session/follow", "follow-pre")
        router.registerStream("workspace/follow", "ws-pre")

        router.dispatch(Incoming.Frame("follow-pre", JSONObject().put("type", "snapshot").put("seq", 0)))
        router.dispatch(Incoming.Frame("follow-pre", JSONObject().put("type", "event").put("seq", 1)))
        router.dispatch(Incoming.Frame("ws-pre", JSONObject().put("type", "snapshot").put("seq", 10)))

        val streamFrames = router.streamingIncoming.take(2).toList()
        assertEquals(2, streamFrames.size)
        assertEquals("snapshot", (streamFrames[0] as Incoming.Frame).value.getString("type"))
        assertEquals(0, (streamFrames[0] as Incoming.Frame).value.getInt("seq"))
        assertEquals("event", (streamFrames[1] as Incoming.Frame).value.getString("type"))
        assertEquals(1, (streamFrames[1] as Incoming.Frame).value.getInt("seq"))

        val controlFrame = router.controlIncoming.first() as Incoming.Frame
        assertEquals("ws-pre", controlFrame.streamId)
        assertEquals("snapshot", controlFrame.value.getString("type"))
        assertEquals(10, controlFrame.value.getInt("seq"))
    }
}
