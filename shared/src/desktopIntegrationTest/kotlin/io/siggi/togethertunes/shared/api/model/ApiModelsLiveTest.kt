package io.siggi.togethertunes.shared.api.model

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The API models parse what the live test server sends: REST responses of user A and the room
 * socket's messages while A queues, plays, skips and pauses in the fixture room. (It changes the
 * room's queue and histories; the server is a throwaway copy per build.)
 */
class ApiModelsLiveTest {
    private val base = TestServer.baseUrl
    private val manifest = TestServer.manifest
    private val roomSlug = manifest.getValue("room").jsonObject.getValue("slug").jsonPrimitive.content
    private val itemIds = manifest.getValue("items").jsonObject.values.map { it.jsonObject.getValue("id").jsonPrimitive.content }
    private val playlistId = manifest.getValue("playlist").jsonObject.getValue("id").jsonPrimitive.content

    private suspend fun HttpClient.token(): String {
        val (username, password) = TestServer.user("A")
        val r = post("$base/api/auth/token") {
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("username", username); put("password", password) }.toString())
        }
        assertEquals(201, r.status.value, r.bodyAsText())
        return Json.parseToJsonElement(r.bodyAsText()).jsonObject.getValue("token").jsonPrimitive.content
    }

    private suspend inline fun <reified T> HttpClient.fetch(token: String, path: String, status: Int = 200): T {
        val r = get("$base$path") { header(HttpHeaders.Authorization, "Bearer $token") }
        val text = r.bodyAsText()
        assertEquals(status, r.status.value, "$path: $text")
        return ApiJson.decodeFromString<T>(text)
    }

    @Test
    fun restResponsesParse() = runBlocking {
        HttpClient(OkHttp).use { http ->
            val token = http.token()

            val library = http.fetch<CursorPage<LibraryEntry>>(token, "/api/library?limit=200")
            assertTrue(itemIds.all { id -> library.items.any { it.item.id == id } }, "every fixture item is in A's library")
            val search = http.fetch<CursorPage<SearchResult>>(token, "/api/search?q=test&limit=5")
            assertTrue(search.items.isNotEmpty())

            for (id in itemIds) {
                val item = http.fetch<ItemDetails>(token, "/api/items/$id")
                assertEquals(id, item.id)
                assertTrue(item.you.inLibrary)
            }

            val playlists = http.fetch<CursorPage<Playlist>>(token, "/api/playlists")
            assertTrue(playlists.items.any { it.id == playlistId })
            val playlist = http.fetch<PlaylistWithEntries>(token, "/api/playlists/$playlistId")
            assertEquals(playlist.entryCount, playlist.entries.size)
            val likes = http.fetch<PlaylistWithEntries>(token, "/api/me/likes")
            assertEquals(PlaylistBuiltin.LIKES, likes.builtin)

            val rooms = http.fetch<CursorPage<Room>>(token, "/api/rooms")
            assertTrue(rooms.items.any { it.slug == roomSlug && it.listeners != null })
            val room = http.fetch<Room>(token, "/api/rooms/$roomSlug")
            assertEquals(RoomRole.OWNER, room.you.role)

            http.fetch<RoomHistoryPage>(token, "/api/rooms/$roomSlug/history")
            http.fetch<CursorPage<PlayHistoryEntry>>(token, "/api/me/history")

            val notFound = http.fetch<ApiErrorBody>(token, "/api/items/01a2238a-0000-7000-8000-000000000000", status = 404)
            assertEquals("item_not_found", notFound.error.code)
            assertTrue(notFound.error.message.isNotEmpty())
            val anonymous = http.get("$base/api/library")
            assertEquals(401, anonymous.status.value)
            assertEquals("not_authenticated", ApiJson.decodeFromString<ApiErrorBody>(anonymous.bodyAsText()).error.code)

            val oauth = http.post("$base/api/oauth/token") {
                contentType(ContentType.Application.FormUrlEncoded)
                setBody("grant_type=authorization_code&client_id=togethertunes-app&code=x&redirect_uri=togethertunes://auth/callback&code_verifier=" + "a".repeat(43))
            }
            assertEquals(400, oauth.status.value)
            assertEquals(OAuthErrorCode.INVALID_GRANT, ApiJson.decodeFromString<OAuthError>(oauth.bodyAsText()).error)
        }
    }

    @Test
    fun roomSocketMessagesParse() = runBlocking {
        HttpClient(OkHttp) { install(WebSockets) }.use { http ->
            val token = http.token()
            val seen = mutableListOf<ServerMessage>()
            http.webSocket(base.replaceFirst("http", "ws") + "/ws") {
                suspend fun next(): ServerMessage {
                    val frame = withTimeout(10_000) { incoming.receive() }
                    val msg = ServerMessage.parse((frame as Frame.Text).readText())
                    if (msg is ServerMessage.Unknown) fail("unknown message: ${msg.raw}")
                    seen += msg
                    return msg
                }
                suspend fun awaitMessage(what: String, match: (ServerMessage) -> Boolean): ServerMessage {
                    while (true) {
                        val msg = next()
                        if (msg is ServerMessage.Error) fail("$what: $msg")
                        if (match(msg)) return msg
                    }
                }

                send("""{"type":"auth","token":"$token"}""")
                send("""{"type":"time","t0":12.5}""")
                send("""{"type":"join","room":"$roomSlug","mode":"listen","windowId":"liveModelTest1"}""")
                val time = awaitMessage("time") { it is ServerMessage.Time } as ServerMessage.Time
                assertEquals(12.5, time.t0)
                val joined = awaitMessage("join") { it is ServerMessage.State } as ServerMessage.State
                assertEquals(roomSlug, joined.state.room.slug)

                for ((i, id) in itemIds.take(3).withIndex()) {
                    send("""{"type":"queue.add","rid":${i + 1},"itemId":"$id"}""")
                    val ack = awaitMessage("queue.add") { it is ServerMessage.Ack && it.rid == "${i + 1}" } as ServerMessage.Ack
                    assertNotNull(ack.result["entryId"])
                }
                send("""{"type":"play","rid":10}""")
                awaitMessage("play") { it is ServerMessage.Ack && it.rid == "10" }
                // Adding to an idle room starts it, so the latest full state already has the first entry playing.
                val playing = seen.filterIsInstance<ServerMessage.State>().last().state
                val first = assertNotNull(playing.current).entryId
                assertEquals(TimelineState.PLAYING, playing.timeline.state)
                send("""{"type":"next","rid":11}""")
                val skipped = awaitMessage("next") {
                    it is ServerMessage.State && it.state.current?.entryId != first
                } as ServerMessage.State
                assertEquals(first, skipped.state.history.first().entryId)
                send("""{"type":"pause","rid":12}""")
                val paused = awaitMessage("pause") { it is ServerMessage.Timeline } as ServerMessage.Timeline
                assertEquals(TimelineState.PAUSED, paused.timeline.state)
                send("""{"type":"queue.remove","rid":13,"entryId":"nope"}""")
                val error = next()
                assertIs<ServerMessage.Error>(error)
                assertEquals("13", error.rid)
            }
            assertTrue(seen.any { it is ServerMessage.Identity })
            assertTrue(seen.any { it is ServerMessage.Sound })

            // The plays above are now in both histories.
            val roomHistory = http.fetch<RoomHistoryPage>(token, "/api/rooms/$roomSlug/history")
            assertTrue(roomHistory.items.isNotEmpty())
            val mine = http.fetch<CursorPage<PlayHistoryEntry>>(token, "/api/me/history")
            assertTrue(mine.items.any { it.source == PlaySource.ROOM && it.room?.name != null })
        }
    }
}
