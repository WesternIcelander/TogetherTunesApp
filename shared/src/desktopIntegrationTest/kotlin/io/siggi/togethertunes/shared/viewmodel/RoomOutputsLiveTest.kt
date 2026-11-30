package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.frame.SessionRoomOutputsApi
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The room view's output calls against the live test server: the outputs and server switches parse, and the quick
 * output buttons' Turn on (a new `.ts` output, or the existing one switched on) gives a Copy link with its URL. The
 * room's outputs are put back at the end.
 */
class RoomOutputsLiveTest {
    private val base = TestServer.baseUrl
    private val roomId = TestServer.manifest.getValue("room").jsonObject.getValue("id").jsonPrimitive.content

    @Test
    fun turnOnGivesACopyLink() = runBlocking {
        val token = TestServer.token("A")
        ApiClient(base, { token }, OkHttp.create()).use { client ->
            val api = SessionRoomOutputsApi(client)
            val before = api.outputs(roomId)
            val switches = api.serverSwitches(roomId)
            val ts = before.firstOrNull { it.kind == "ts" }
            if (!switches.outputs.ts.enabled || ts?.active == true) {
                // Nothing to turn on here; the calls parsed.
                return@runBlocking
            }
            val owner = quickOutputs(before, { switches.outputs.enabled(it) }, owner = true, rtmpPlayback = null)
            val turnOn = owner.first { it.kind == "ts" }
            assertEquals(QuickOutputAction.TURN_ON, turnOn.action)
            assertEquals(ts?.id, turnOn.rowId)
            try {
                if (turnOn.rowId == null) api.createOutput(roomId, "ts") else api.setOutputEnabled(roomId, turnOn.rowId!!, true)
                val after = api.outputs(roomId)
                val row = after.first { it.kind == "ts" }
                assertTrue(row.enabled)
                val copy = quickOutputs(after, { switches.outputs.enabled(it) }, owner = true, rtmpPlayback = null).firstOrNull { it.kind == "ts" }
                if (row.active) {
                    assertEquals(QuickOutputAction.COPY, copy?.action)
                    assertTrue(copy?.url?.startsWith("http") == true)
                    assertEquals("Copy .ts link", copy?.label)
                }
            } finally {
                val row = api.outputs(roomId).firstOrNull { it.kind == "ts" }
                if (row != null) {
                    if (ts == null) runCatching { client.delete("/api/rooms/$roomId/outputs/${row.id}") }
                    else runCatching { api.setOutputEnabled(roomId, row.id, ts.enabled) }
                }
            }
        }
    }
}
