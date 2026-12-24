package com.bslab.dshmuscle.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SlashCommandFeedbackTest {
    @Test
    fun localSlashCommandShowsRunningThenResultAndDedupsWithRemoteEvent() {
        val engine = ChatEngine()
        engine.addLocalCommand("lcmd:1", "/quota")
        val initial = engine.rows().single() as ChatItem.Command
        assertEquals("/quota", initial.commandLine)
        assertTrue(initial.running)

        // Remote durable command/run adopts the optimistic local row instead of duplicating it.
        engine.event(
            JSONObject()
                .put("seq", 1)
                .put("type", "command/run")
                .put("data", JSONObject().put("commandId", "c1").put("name", "quota")),
        )
        assertEquals(1, engine.rows().size)
        assertEquals("cmd:c1", engine.rows().single().key)

        // Remote command/done fills the full result text.
        engine.event(
            JSONObject()
                .put("seq", 2)
                .put("type", "command/done")
                .put("data", JSONObject().put("commandId", "c1").put("kind", "success").put("text", "剩余额度 82%")),
        )
        val settled = engine.rows().single() as ChatItem.Command
        assertFalse(settled.running)
        assertFalse(settled.failed)
        assertEquals("剩余额度 82%", settled.output)

        // Late RPC callback does not duplicate or overwrite confirmed result.
        engine.finishLocalCommand("lcmd:1", "/quota", "剩余额度 82%", failed = false)
        assertEquals(1, engine.rows().size)
    }

    @Test
    fun unknownOrFailedLocalCommandStillShowsErrorFeedback() {
        val engine = ChatEngine()
        engine.addLocalCommand("lcmd:2", "/nope")
        engine.finishLocalCommand("lcmd:2", "/nope", "未知命令 /nope", failed = true)
        val row = engine.rows().single() as ChatItem.Command
        assertFalse(row.running)
        assertTrue(row.failed)
        assertEquals("未知命令 /nope", row.output)
    }

    @Test
    fun internalSilentBackgroundCommandsDoNotClutterChat() {
        val engine = ChatEngine()
        engine.event(
            JSONObject()
                .put("seq", 1)
                .put("type", "command/run")
                .put("data", JSONObject().put("commandId", "c-auto").put("name", "autopin").put("args", "viewed s1")),
        )
        engine.event(
            JSONObject()
                .put("seq", 2)
                .put("type", "command/run")
                .put("data", JSONObject().put("commandId", "c-ff").put("name", "freefall-screen").put("args", "{}")),
        )
        engine.event(
            JSONObject()
                .put("seq", 3)
                .put("type", "command/run")
                .put("data", JSONObject().put("commandId", "c-lan").put("name", "dsh-host").put("args", "lan-ticket /a.pdf")),
        )
        engine.event(
            JSONObject()
                .put("seq", 4)
                .put("type", "command/run")
                .put("data", JSONObject().put("commandId", "c-q").put("name", "quota").put("args", "--silent")),
        )
        engine.event(
            JSONObject()
                .put("seq", 5)
                .put("type", "command/run")
                .put("data", JSONObject().put("commandId", "c-omni").put("name", "omni").put("args", "status")),
        )
        engine.event(
            JSONObject()
                .put("seq", 6)
                .put("type", "command/run")
                .put("data", JSONObject().put("commandId", "c-agy").put("name", "agy").put("args", "pool")),
        )
        engine.event(
            JSONObject()
                .put("seq", 7)
                .put("type", "command/run")
                .put("data", JSONObject().put("commandId", "c-probe").put("name", "dsh-host").put("args", "probe --all-sessions")),
        )
        engine.event(
            JSONObject()
                .put("seq", 8)
                .put("type", "command/run")
                .put("data", JSONObject().put("commandId", "c-agy-bare").put("name", "agy")),
        )
        assertTrue(engine.rows().isEmpty())
    }
}
