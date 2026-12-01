package io.siggi.togethertunes.shared.library

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.ApiClient
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [SessionLibraryApi.playlistEdit] on the wire (api.md "Playlist order hash"): bodies, the query, and the answers. */
class PlaylistEditApiTest {
    private val hash = orderHash(listOf("i1"))
    private val sent = mutableListOf<String>()
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private val api = SessionLibraryApi(ApiClient("http://tt.example", { "tok" }, MockEngine { r ->
        val body = r.body.toByteArray().decodeToString()
        sent += r.method.value + " " + r.url.encodedPathAndQuery + (if (body.isEmpty()) "" else " $body")
        when {
            r.method == HttpMethod.Post && r.url.encodedPath.endsWith("/move") -> respond(
                """{"hash":"h","match":false,"playlist":{"id":"p 1","name":"Road trip","entries":[{"id":"e1","item":""" +
                    """{"id":"i1","kind":"audio","title":"One","source":"upload","status":"ready","mediaType":"audio"},"addedAt":1}],"hash":"h"}}""",
                HttpStatusCode.OK, json,
            )
            r.method == HttpMethod.Post -> respond("""{"hash":"$hash","match":true,"entryIds":["n1","n2"]}""", HttpStatusCode.Created, json)
            else -> respond("""{"hash":"$hash","match":true}""", HttpStatusCode.OK, json)
        }
    }))

    @Test
    fun editsSendTheirExpectedHashAndReadTheAnswer() = runTest {
        val op = EditOp.Remove<Unit>("k")
        val add = api.playlistEdit("p 1", false, EditRequest.Add(listOf("i1", "i2"), "e2", hash, op))
        assertEquals(listOf("n1", "n2"), add.entryIds)
        assertTrue(add.match)
        api.playlistEdit("p 1", false, EditRequest.Add(listOf("i1"), null, hash, op))
        val move = api.playlistEdit("p 1", false, EditRequest.Move(listOf("e1"), null, hash, op))
        assertEquals(false, move.match)
        assertEquals(listOf("e1"), move.playlist?.entries?.map { it.id })
        assertEquals("h", move.playlist?.hash)
        val remove = api.playlistEdit("p 1", false, EditRequest.Remove("e 1", "i1", hash, op))
        assertTrue(remove.match, "a DELETE with expectHash answers 200 with a body")
        assertNull(remove.playlist)
        api.playlistEdit("likes", true, EditRequest.Remove("l1", "i 1", hash, op))
        assertEquals(listOf(
            """POST /api/playlists/p%201/entries {"itemIds":["i1","i2"],"beforeEntryId":"e2","expectHash":"$hash"}""",
            """POST /api/playlists/p%201/entries {"itemIds":["i1"],"expectHash":"$hash"}""",
            """POST /api/playlists/p%201/entries/move {"entryIds":["e1"],"beforeEntryId":null,"expectHash":"$hash"}""",
            "DELETE /api/playlists/p%201/entries/e%201?expectHash=$hash",
            "DELETE /api/me/likes/i%201?expectHash=$hash",
        ), sent)
    }
}
