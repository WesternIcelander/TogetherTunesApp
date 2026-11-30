package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.frame.SessionRoomPanelApi
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The right panel's server calls against the live test server: the user's own play history (Recents alone), a
 * person's room role, naming and removing a moderator, and a timeout (lifted again at the end).
 */
class RoomPanelLiveTest {
    private val base = TestServer.baseUrl
    private val manifest = TestServer.manifest
    private val roomId = manifest.getValue("room").jsonObject.getValue("id").jsonPrimitive.content
    private fun userId(key: String) = manifest.getValue("users").jsonObject.getValue(key).jsonObject.getValue("id").jsonPrimitive.content

    @Serializable
    private data class Restriction(val person: Actor, val kind: String, val until: Long? = null)

    @Test
    fun historyRolesAndATimeout() = runBlocking {
        val tokenA = TestServer.token("A")
        ApiClient(base, { tokenA }, OkHttp.create()).use { client ->
            val api = SessionRoomPanelApi(client)
            // the play history parses (whatever the fixture played)
            api.playHistory()
            val bob = userId("B")
            assertEquals("owner", api.memberRole(roomId, userId("A")), "alice owns the fixture room")
            val before = api.memberRole(roomId, bob)
            try {
                api.setMemberRole(roomId, bob, "moderator")
                assertEquals("moderator", api.memberRole(roomId, bob))
                api.setMemberRole(roomId, bob, "member")
                assertEquals("member", api.memberRole(roomId, bob))

                api.restrict(roomId, Actor("user", bob, "Bob"), 60_000)
                val bans = client.page("/api/rooms/$roomId/bans", Restriction.serializer()).items
                val r = bans.single { it.person.id == bob }
                assertEquals("timeout", r.kind)
                assertTrue((r.until ?: 0) > 0)
            } finally {
                runCatching { client.delete("/api/rooms/$roomId/bans/users/$bob") }
                if (before != "member") runCatching { api.setMemberRole(roomId, bob, before) }
            }
            assertTrue(client.page("/api/rooms/$roomId/bans", Restriction.serializer()).items.none { it.person.id == bob })
        }
    }
}
