package io.siggi.togethertunes.shared.room

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [RoomClient] against the live test server: authenticate with a bearer token, join the fixture room,
 * see its state, add an entry and see it arrive, clock sync; and a token the server refuses ends the session.
 */
class RoomClientLiveTest {
    private val base = TestServer.baseUrl
    private val manifest = TestServer.manifest
    private val roomSlug = manifest.getValue("room").jsonObject.getValue("slug").jsonPrimitive.content
    private val roomId = manifest.getValue("room").jsonObject.getValue("id").jsonPrimitive.content
    private val items = manifest.getValue("items").jsonObject

    /**
     * A fixture item the room hasn't played lately: other live tests (ApiModelsLiveTest) play fixture items
     * in the same room, and the room refuses B's request for one played in its last entries (`recently_played`).
     */
    private fun unplayedItem(state: io.siggi.togethertunes.shared.api.model.RoomState): String {
        val recent = (state.history.map { it.item.id } + listOfNotNull(state.current?.item?.id) + state.queue.map { it.item.id }).toSet()
        val keys = listOf("audioNoCover") + items.keys.filter { it != "audioNoCover" }
        return keys.map { items.getValue(it).jsonObject.getValue("id").jsonPrimitive.content }.first { it !in recent }
    }

    private suspend fun token(user: String): String = TestServer.token(user)

    @Test
    fun joinSeeTheStateAndAddAnEntry() = runBlocking {
        val token = token("B")
        val client = RoomClient(base, roomSlug, "listen", "roomClientLive1", BearerTokenSource { token })
        try {
            client.connect()
            withTimeout(15_000) { client.connected.first { it } }
            val state = withTimeout(15_000) { client.state.filterNotNull().first() }
            assertEquals(roomId, state.room.id)
            assertEquals(roomSlug, state.room.slug)
            val bobId = manifest.getValue("users").jsonObject.getValue("B").jsonObject.getValue("id").jsonPrimitive.content
            assertEquals(bobId, client.actor.value?.id)
            assertTrue(state.room.you.identified)
            // The first window of the person takes the sound.
            assertEquals(true, withTimeout(15_000) { client.sound.filterNotNull().first() })

            // Add an entry: the ack names it, and the state shows it (playing, or queued).
            val itemId = unplayedItem(state)
            val ack = client.request(buildJsonObject { put("type", "queue.add"); put("itemId", itemId) })
            val entryId = assertNotNull(ack["entryId"]?.jsonPrimitive?.content)
            assertEquals(itemId, ack["itemId"]?.jsonPrimitive?.content)
            val withEntry = withTimeout(15_000) {
                client.state.filterNotNull().first { s ->
                    s.current?.entryId == entryId || s.queue.any { it.entryId == entryId } || s.suggestions.any { it.entryId == entryId }
                }
            }
            assertTrue(withEntry.version > state.version)

            // The store follows the same state: its view, the queue's sections and a position on the synced clock.
            val view = withTimeout(15_000) { client.store.view.filterNotNull().first { it.version >= withEntry.version } }
            assertEquals(roomId, client.store.room.value?.id)
            assertTrue(client.store.you.value?.identified == true)
            assertEquals(view.queue.all.size, view.queue.requests.size + view.queue.fromPlaylist.size)
            assertTrue(view.current?.entryId == entryId || view.queue.all.any { it.entryId == entryId } || view.suggestions.any { it.entryId == entryId })
            val position = assertNotNull(client.store.position())
            assertEquals(view.timeline.state, position.state)
            assertTrue(position.shownMs >= 0.0)

            // The server's errors come back as ApiExceptions.
            val e = assertFailsWith<ApiException> {
                client.request(buildJsonObject { put("type", "queue.remove"); put("entryId", "nope") })
            }
            assertTrue(e.status in 400..499, "${e.status} ${e.code}")

            // Clock sync ran over the socket on joining.
            val estimate = withTimeout(30_000) { client.clock.estimate.filterNotNull().first() }
            assertTrue(estimate.rttMs >= 0 && estimate.rttMs < 5_000, "rtt ${estimate.rttMs}")
            assertTrue(kotlin.math.abs(estimate.offsetMs) < 60_000, "offset ${estimate.offsetMs}")

            // reconnect(): a new socket joins again (like the web, without reporting the gap).
            client.reconnect()
            withTimeout(15_000) {
                while (true) {
                    try {
                        client.request(buildJsonObject { put("type", "sync") })
                        break
                    } catch (_: ApiException) {
                        delay(100)
                    }
                }
            }
            assertTrue(client.connected.value)
            assertNull(client.kicked.value)
        } finally {
            client.close()
        }
    }

    @Test
    fun theSoundMovesBetweenTwoWindowsAndRequestsOnlyModeIsJoined() = runBlocking {
        // Two app windows of user A (each with its own window id), the second joined in requests-only mode.
        val token = token("A")
        val ids = WindowIds(MemoryKeyValueStore())
        val first = RoomClient(base, roomSlug, "listen", ids.forWindow(), BearerTokenSource { token })
        val second = RoomClient(base, roomSlug, RoomMode.REMOTE.wire, ids.forWindow("second"), BearerTokenSource { token })
        try {
            assertEquals(SoundHolder.UNKNOWN, first.soundHolder.value, "nothing is loaded until the socket says")
            first.connect()
            withTimeout(15_000) { first.connected.first { it } }
            // An earlier live test's alice window may still hold the sound (kept 10 s after it closes): take it then.
            if (withTimeout(15_000) { first.soundHolder.first { it != SoundHolder.UNKNOWN } } == SoundHolder.ELSEWHERE) first.moveSoundHere()
            assertEquals(SoundHolder.HERE, withTimeout(15_000) { first.soundHolder.first { it == SoundHolder.HERE } })
            second.connect()
            withTimeout(15_000) { second.connected.first { it } }
            assertEquals(RoomMode.REMOTE, second.mode.value)
            assertEquals(SoundHolder.ELSEWHERE, withTimeout(15_000) { second.soundHolder.first { it != SoundHolder.UNKNOWN } })
            assertTrue(!loadsMedia(second.mode.value, second.soundHolder.value))

            // "Move player here" in the second window: it plays at once, the first is released.
            second.setMode(RoomMode.LISTEN)
            assertEquals(RoomMode.LISTEN, second.mode.value)
            second.moveSoundHere()
            assertEquals(SoundHolder.HERE, withTimeout(15_000) { second.soundHolder.first { it == SoundHolder.HERE } })
            assertEquals(SoundHolder.ELSEWHERE, withTimeout(15_000) { first.soundHolder.first { it == SoundHolder.ELSEWHERE } })
            assertTrue(loadsMedia(second.mode.value, second.soundHolder.value))

            // After a reconnect the holder keeps the sound (the server remembers the window id).
            second.reconnect()
            withTimeout(15_000) {
                while (true) {
                    try {
                        second.request(buildJsonObject { put("type", "sync") })
                        break
                    } catch (_: ApiException) {
                        delay(100)
                    }
                }
            }
            delay(500)
            assertEquals(SoundHolder.HERE, second.soundHolder.value)
            assertEquals(SoundHolder.ELSEWHERE, first.soundHolder.value)

            // Requests-only mode: the view is the delayed timeline (the room's active output, else RTMP's 5 s).
            second.setMode(RoomMode.REMOTE)
            val now = assertNotNull(second.store.requestsOnly(0))
            assertTrue(now.delay.totalMs in 0..MAX_DELAY_MS)
            assertEquals(effectiveDelay(now.delay.outputMs, 0), now.delay.totalMs)
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun anotherWindowMutesTheWindowThatHasTheSound() = runBlocking {
        // Two app windows of user B: the holder reports its mute (`sound.muted`), the other sees it (`sound {muted}`)
        // and mutes it (`sound.mute`, the system media controls' remote mute, PLAN.md A9).
        val token = token("B")
        val ids = WindowIds(MemoryKeyValueStore())
        val holder = RoomClient(base, roomSlug, "listen", ids.forWindow(), BearerTokenSource { token })
        val other = RoomClient(base, roomSlug, RoomMode.REMOTE.wire, ids.forWindow("other"), BearerTokenSource { token })
        try {
            holder.connect()
            withTimeout(15_000) { holder.connected.first { it } }
            if (withTimeout(15_000) { holder.soundHolder.first { it != SoundHolder.UNKNOWN } } == SoundHolder.ELSEWHERE) holder.moveSoundHere()
            withTimeout(15_000) { holder.sound.first { it == true } }
            other.connect()
            withTimeout(15_000) { other.connected.first { it } }
            assertEquals(SoundHolder.ELSEWHERE, withTimeout(15_000) { other.soundHolder.first { it != SoundHolder.UNKNOWN } })
            // The holder reported at once (unmuted) when it got the sound.
            assertEquals(false, withTimeout(15_000) { other.holderMuted.filterNotNull().first() })
            assertNull(holder.holderMuted.value, "the holder itself: none")

            // The other window mutes the holder: the holder is told; once it applies and reports it, the other sees it.
            val told = CompletableDeferred<Boolean>()
            val watcher = launch(kotlinx.coroutines.Dispatchers.Default) { told.complete(holder.remoteMutes.first()) }
            delay(200)
            other.request(buildJsonObject { put("type", "sound.mute"); put("muted", true) })
            assertEquals(true, withTimeout(15_000) { told.await() })
            watcher.cancel()
            holder.reportMuted(true)
            assertEquals(true, withTimeout(15_000) { other.holderMuted.first { it == true } })
            holder.reportMuted(false)
            assertEquals(false, withTimeout(15_000) { other.holderMuted.first { it == false } })

            // The other window takes the sound: the old holder's mute is forgotten.
            other.setMode(RoomMode.LISTEN)
            other.moveSoundHere()
            withTimeout(15_000) { other.sound.first { it == true } }
            assertNull(other.holderMuted.value)
            assertEquals(false, withTimeout(15_000) { holder.holderMuted.filterNotNull().first() }, "the new holder reports its mute")
        } finally {
            holder.close()
            other.close()
        }
    }

    @Test
    fun aRefusedTokenEndsTheSession() = runBlocking {
        val ended = CompletableDeferred<String?>()
        val client = RoomClient(base, roomSlug, "listen", null, BearerTokenSource { "not-a-real-token" },
            onSessionEnded = { ended.complete(it) })
        try {
            client.connect()
            val kick = withTimeout(15_000) { client.kicked.filterNotNull().first() }
            assertEquals(RoomConnection.SESSION_ENDED, kick.reason)
            assertEquals("not-a-real-token", withTimeout(5_000) { ended.await() })
            assertEquals(false, client.connected.value)
        } finally {
            client.close()
        }
    }

    @Test
    fun anUnknownRoomIsFinal() = runBlocking {
        val token = token("A")
        val client = RoomClient(base, "no-such-room-here", "listen", null, BearerTokenSource { token })
        try {
            client.connect()
            val kick = withTimeout(15_000) { client.kicked.filterNotNull().first() }
            assertEquals("room_not_found", kick.reason)
        } finally {
            client.close()
        }
    }
}
