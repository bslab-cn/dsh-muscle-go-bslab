package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.Incoming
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

        val received = router.controlIncoming.take(3).toList()
        assertEquals(3, received.size)
        assertTrue(received[0] is Incoming.Frame)
        assertEquals("approval-1", (received[0] as Incoming.Frame).streamId)
        assertTrue(received[1] is Incoming.StreamClosed)
        assertTrue(received[2] is Incoming.Disconnected)
    }
}
