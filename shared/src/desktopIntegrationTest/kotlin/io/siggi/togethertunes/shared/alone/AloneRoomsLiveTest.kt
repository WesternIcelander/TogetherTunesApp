package io.siggi.togethertunes.shared.alone

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.PlayHistoryEntry
import io.siggi.togethertunes.shared.api.model.PlaySource
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.room.RoomClient
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Local alone mode against the live test server: alone plays reported with `POST /api/me/plays` show in
 * the history as `app`; joining a room over the socket only (the server's play session never moves),
 * leaving with fork and with restore, and New Room moving the local song and queue in.
 */
class AloneRoomsLiveTest {
    private val base = TestServer.baseUrl
    private val manifest = TestServer.manifest
    private fun itemId(key: String) = manifest.getValue("items").jsonObject.getValue(key).jsonObject.getValue("id").jsonPrimitive.content

    private suspend fun token(user: String): String = HttpClient(OkHttp).use { http ->
        val (username, password) = TestServer.user(user)
        val r = http.post("$base/api/auth/token") {
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("username", username); put("password", password) }.toString())
        }
        assertEquals(201, r.status.value, r.bodyAsText())
        Json.parseToJsonElement(r.bodyAsText()).jsonObject.getValue("token").jsonPrimitive.content
    }

    private suspend fun item(api: ApiClient, id: String): RoomItem {
        val d = api.get<ItemDetails>("/api/items/$id")
        return roomItemOf(ItemSummary(d.id, d.kind, d.title, d.artist, d.album, d.durationMs, d.source, d.youtubeId, d.status,
            d.presentAsAudio, d.mediaType, d.show, d.mediaVersion))
    }

    private suspend fun playSessionRoom(api: ApiClient): String? =
        api.get<JsonObject>("/api/me/play-session")["roomId"]?.jsonPrimitive?.content

    @Test
    fun alonePlaysAreReportedAndRoomsAreJoinedOverTheSocketOnly() = runBlocking {
        val token = token("A")
        val tokens = BearerTokenSource { token }
        ApiClient(base, tokens).use { api ->
            val me = api.get<JsonObject>("/api/me")
            val user = Actor("user", me.getValue("id").jsonPrimitive.content, "Alice")
            val store = MemoryKeyValueStore()
            val reporter = PlayReporter(MemoryKeyValueStore(), ApiPlaysSender(api))
            val session = AloneSession(store, user, onPlayFinished = reporter::enqueue)
            val a = item(api, itemId("audioNoCover"))
            val b = item(api, itemId("audioCover"))

            // Alone: two songs, one skipped after a moment; its play is reported and shows in the history.
            session.add(listOf(a, b))
            Thread.sleep(300)
            session.next()
            val play = reporter.pending.single()
            assertEquals(a.id, play.itemId)
            assertEquals(PlaySource.APP, play.source)
            assertTrue(play.playedMs in 200..10_000, "${play.playedMs}")
            assertEquals(FlushResult(1, 0, 0), reporter.flush())
            reporter.enqueue(play) // resent: ignored by the server, still cleared
            assertEquals(FlushResult(1, 0, 0), reporter.flush())
            val history = api.get<CursorPage<PlayHistoryEntry>>("/api/me/history?limit=50")
            val row = assertNotNull(history.items.firstOrNull { it.source == PlaySource.APP && it.playedAt == play.playedAt },
                "the reported play is in the history: ${history.items.map { it.source + "@" + it.playedAt }} vs ${play.playedAt}")
            assertEquals(PlaySource.APP, row.source)
            assertEquals(a.id, row.item.id)

            val sessionRoomBefore = playSessionRoom(api)
            val ids = io.siggi.togethertunes.shared.room.WindowIds(MemoryKeyValueStore())
            val switcher = RoomSwitcher(session, store, { room, mode, windowId ->
                RoomClient(base, room, mode.wire, windowId, tokens)
            }, ids.forWindow())

            // Join a room of our own (the fixture room's queue and sound belong to the other live tests), add a song there, leave with fork: the room's song and requests are local now.
            val own = api.post<JsonObject, Room>("/api/rooms", buildJsonObject {
                put("name", "Alone fork ${kotlin.random.Random.nextInt(1_000_000)}"); put("controlMode", "owner")
            })
            try {
            val joined = switcher.join(own.slug, own.name)
            assertEquals(TimelineState.PAUSED, session.currentTimeline.state, "set aside")
            assertEquals(b.id, session.currentEntry?.item?.id)
            withTimeout(15_000) { joined.state.filterNotNull().first() }
            joined.request(buildJsonObject { put("type", "queue.add"); put("itemId", a.id) })
            val roomState = withTimeout(15_000) {
                joined.state.filterNotNull().first { s -> s.current != null && (s.current?.item?.id == a.id || s.queue.any { it.item.id == a.id }) }
            }
            assertEquals(sessionRoomBefore, playSessionRoom(api), "the socket's join never moves the server's play session")
            switcher.leave(LeaveChoice.FORK)
            assertNull(switcher.away.value)
            assertEquals(roomState.current?.item?.id, session.currentEntry?.item?.id)
            assertEquals(roomState.queue.filter { it.section != QueueSection.AUTOPLAY }.map { it.item.id },
                session.waiting.filter { it.section == QueueSection.MANUAL }.map { it.item.id })
            assertEquals(listOf(b.id), reporter.pending.map { it.itemId }, "only the alone play set aside on joining; room plays are never reported")
            assertEquals(FlushResult(1, 0, 0), reporter.flush())

            // Join again and restore: the forked state comes back as it was saved.
            val forkedCurrent = session.currentEntry?.item?.id
            val forkedPlaying = session.currentTimeline.state == TimelineState.PLAYING
            val again = switcher.join(own.slug, own.name)
            withTimeout(15_000) { again.state.filterNotNull().first() }
            switcher.leave(LeaveChoice.RESTORE)
            assertEquals(forkedCurrent, session.currentEntry?.item?.id)
            assertEquals(forkedPlaying, session.currentTimeline.state == TimelineState.PLAYING)
            assertEquals(sessionRoomBefore, playSessionRoom(api))
            } finally {
                api.delete("/api/rooms/${own.id}")
            }

            // New Room: the local song and queue move in through queue.add / seek; the local state is empty then.
            session.load(AloneCopy(b, 1_500, playing = false, queue = listOf(a)))
            val room = api.post<JsonObject, Room>("/api/rooms", buildJsonObject {
                put("name", "Alone move ${kotlin.random.Random.nextInt(1_000_000)}"); put("controlMode", "owner")
            })
            try {
                val result = switcher.newRoom(room.id, room.name, RoomMode.LISTEN)
                assertEquals(2, result.entryIds.size, "refused: ${result.refused}")
                val moved = assertNotNull(switcher.room.value)
                val s = withTimeout(15_000) {
                    moved.state.filterNotNull().first { st ->
                        st.current?.item?.id == b.id && st.timeline.state == TimelineState.PAUSED && st.timeline.anchorPositionMs == 1_500L
                    }
                }
                assertEquals(listOf(a.id), s.queue.map { it.item.id })
                assertNull(session.currentEntry?.item?.id)
                assertTrue(session.waiting.isEmpty())
                switcher.leave(LeaveChoice.RESTORE)
                assertNull(session.currentEntry?.item?.id, "the moved state is the room's now")
            } finally {
                api.delete("/api/rooms/${room.id}")
            }
            // A closed window keeps user A's sound for the server's grace period (SoundHolders, 10 s); wait it
            // out so the other live tests' windows of user A get the sound (one window with sound per person).
            kotlinx.coroutines.delay(11_000)
            Unit
        }
    }
}
