package com.bslab.dshmuscle.data

import com.bslab.dshmuscle.PocketFailure
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceFilesProtocolTest {

    @Test
    fun resolveWorkspaceLocationPathHandlesAbsoluteAndRelativePaths() {
        assertEquals(
            "/Users/demo/project/file.apk",
            HostApi.resolveWorkspaceLocationPath("/Users/demo/project/file.apk", "/Users/demo/other"),
        )
        assertEquals(
            "/Users/demo/project",
            HostApi.resolveWorkspaceLocationPath("", "/Users/demo/project"),
        )
        assertEquals(
            "/Users/demo/project",
            HostApi.resolveWorkspaceLocationPath(".", "/Users/demo/project/"),
        )
        assertEquals(
            "/Users/demo/project/docs/readme.md",
            HostApi.resolveWorkspaceLocationPath("./docs/readme.md", "/Users/demo/project"),
        )
        assertEquals(
            "C:\\work\\repo\\src\\a.kt",
            HostApi.resolveWorkspaceLocationPath("src/a.kt", "C:\\work\\repo\\"),
        )
        assertEquals(
            ".",
            HostApi.resolveWorkspaceLocationPath("", null),
        )
    }

    @Test
    fun modernLocationPayloadIsSentWithoutFlatPath() = runBlocking {
        val captured = mutableListOf<Pair<String, JSONObject>>()
        val result = HostApi.callWorkspaceFilesWithLocationFallback(
            call = { endpoint, payload ->
                captured += endpoint to payload
                JSONObject().put("eof", true)
            },
            endpoint = "workspaceFiles/readBytes",
            sessionId = "sess-1",
            path = "/Users/demo/v2.6.9.apk",
            rootDir = "/Users/demo/project",
            extra = mapOf("options" to JSONObject().put("range", JSONObject().put("offset", 0).put("length", 65536))),
        ) as JSONObject

        assertTrue(result.optBoolean("eof"))
        assertEquals(1, captured.size)
        val (ep, payload) = captured.single()
        assertEquals("workspaceFiles/readBytes", ep)
        assertEquals("sess-1", payload.getString("workspaceFileScopeId"))
        assertFalse(payload.has("path"))
        assertEquals("/Users/demo/v2.6.9.apk", payload.getJSONObject("location").getString("path"))
        assertEquals(65536, payload.getJSONObject("options").getJSONObject("range").getInt("length"))
    }

    @Test
    fun fallsBackToLegacyFlatPathWhenOlderHostRejectsLocation() = runBlocking {
        val captured = mutableListOf<JSONObject>()
        val result = HostApi.callWorkspaceFilesWithLocationFallback(
            call = { _, payload ->
                captured += payload
                if (payload.has("location")) {
                    throw PocketFailure(
                        "INVALID_ARGS",
                        """typert gateway: workspaceFiles/list: args fields do not match the descriptor: missing "path"; unexpected "location"""",
                    )
                }
                JSONObject().put("path", "").put("entries", org.json.JSONArray())
            },
            endpoint = "workspaceFiles/list",
            sessionId = "sess-old",
            path = "",
            rootDir = "/Users/demo/project",
        ) as JSONObject

        assertEquals(2, captured.size)
        assertEquals("/Users/demo/project", captured[0].getJSONObject("location").getString("path"))
        assertFalse(captured[1].has("location"))
        assertEquals(".", captured[1].getString("path"))
        assertEquals("", result.getString("path"))
    }
}
