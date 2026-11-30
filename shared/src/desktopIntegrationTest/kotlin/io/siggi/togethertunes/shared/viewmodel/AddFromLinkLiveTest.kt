package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.library.SessionLinkImportApi
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Add from link against the live test server (which has no video service set up, so nothing is imported): the
 * server's refusals reach the dialog as they come, the dialog stays open and Add can be pressed again.
 */
class AddFromLinkLiveTest {
    private val playlistId = TestServer.manifest.getValue("playlist").jsonObject.getValue("id").jsonPrimitive.content

    @Test
    fun theServersRefusalsShowInTheDialog() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val token = TestServer.token("A")
        ApiClient(TestServer.baseUrl, { token }, OkHttp.create()).use { client ->
            val added = mutableListOf<String>()
            val vm = AddFromLinkViewModel(SessionLinkImportApi(client), scope, onAdded = { _, text, _ -> added += text })
            try {
                suspend fun refusal(options: AddLinkOptions): String {
                    vm.open(options)
                    vm.submit()
                    val s = withTimeout(30_000) { vm.state.first { !it.busy && it.error != null } }
                    assertTrue(s.open)
                    assertNull(s.status)
                    assertNull(s.classify)
                    assertTrue(s.canSubmit, "Add can be pressed again")
                    return s.error!!
                }
                // not a link: the server's invalid_youtube_url message, into the fixture playlist at its start
                val notALink = refusal(AddLinkOptions(playlistId = playlistId, url = "not a link"))
                assertTrue(notALink.isNotBlank())
                // a playlist that isn't there is checked before anything is imported
                val missing = refusal(AddLinkOptions(playlistId = "0190a0a0-0000-7000-8000-000000000000", url = "https://www.youtube.com/watch?v=aaaaaaaaaaa"))
                assertTrue(missing.isNotBlank())
                assertFalse(missing == notALink, "a different refusal: $missing")
                assertEquals(emptyList(), added)
            } finally {
                vm.cancel()
                scope.cancel()
            }
        }
        Unit
    }
}
