package io.siggi.togethertunes.shared.api

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.YoutubeImportRequest
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** [ApiClient] against the live test server: token, paging, typed errors, the import's plain answer. */
class ApiClientLiveTest {
    private val itemIds = TestServer.manifest.getValue("items").jsonObject.values.map { it.jsonObject.getValue("id").jsonPrimitive.content }

    @Serializable
    data class PasswordLogin(val username: String, val password: String)

    @Serializable
    data class TokenAnswer(val token: String)

    private suspend fun token(): String {
        val (username, password) = TestServer.user("A")
        return ApiClient(TestServer.baseUrl + "/", engine = OkHttp.create()).use { api ->
            api.post<PasswordLogin, TokenAnswer>("/api/auth/token", PasswordLogin(username, password), authenticated = false).token
        }
    }

    @Test
    fun pagingAndErrors() = runBlocking {
        val token = token()
        ApiClient(TestServer.baseUrl, { token }, OkHttp.create()).use { api ->
            val pages = api.pages("/api/library", LibraryEntry.serializer(), limit = 2).toList()
            assertTrue(pages.size > 1, "the fixture library spans several pages of 2")
            assertTrue(pages.dropLast(1).all { it.items.size == 2 && it.nextCursor != null })
            val ids = pages.flatMap { p -> p.items.map { it.item.id } }
            assertEquals(ids.size, ids.toSet().size, "no item twice")
            assertTrue(ids.containsAll(itemIds), "every fixture item is in A's library")

            assertEquals(itemIds.first(), api.get<ItemDetails>("/api/items/${itemIds.first()}").id)
            val missing = assertFailsWith<NotFoundException> { api.get<ItemDetails>("/api/items/0190a0a0-0000-7000-8000-000000000000") }
            assertTrue(missing.message.isNotEmpty())

            // An error before any lookup comes back as plain JSON although the stream was asked for.
            val e = assertFailsWith<ApiException> { api.importYoutube(YoutubeImportRequest(url = "not a link")).toList() }
            assertEquals(400, e.status, e.code)
        }
        ApiClient(TestServer.baseUrl, { "not-a-token" }, OkHttp.create()).use { api ->
            assertFailsWith<NotAuthenticatedException> { api.page("/api/library", LibraryEntry.serializer()) }
        }
        Unit
    }
}
