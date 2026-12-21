package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.ExtraApis
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.library.SessionItemApi
import io.siggi.togethertunes.shared.library.SessionVideoSearchApi
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The item tools' server calls against the live test server, without changing the fixture's media: the signed URLs
 * the page's player plays, an external link added and removed again through Edit details, and the server's
 * refusals as they come (a trim under 1 s, nothing to undo, a picture that isn't an image, Find a music video
 * with no video service reachable, Delete record for someone who isn't an admin).
 */
class ItemToolsLiveTest {
    private fun itemId(role: String) =
        TestServer.manifest.getValue("items").jsonObject.getValue(role).jsonObject.getValue("id").jsonPrimitive.content

    private class Host : ItemHost {
        override val playlists: List<Playlist> = emptyList()
        override fun libraryChanged() = Unit
        override fun hasPermission(permission: String): Boolean = true
    }

    @Test
    fun theToolsCallsReachTheServer() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val alice = TestServer.token("A")
        val id = itemId("audioNoCover")
        ApiClient(TestServer.baseUrl, { alice }, OkHttp.create()).use { client ->
            val api = SessionItemApi(client)
            // the page's player plays signed URLs (no headers)
            val urls = api.mediaUrls(id)
            assertTrue(urls.files.getValue("audio.m4a").contains("sig="), urls.toString())

            val vm = ItemPageViewModel(id, api, scope, Host(), extraApis = ExtraApis(videoSearch = SessionVideoSearchApi(client)))
            try {
                vm.start()
                withTimeout(30_000) { vm.state.first { it.load == ItemLoad.READY } }
                val tools = vm.tools
                withTimeout(30_000) { tools.state.first { it.linkEditor != null } }
                assertNotNull(tools.state.value.artwork, "an editor of a ready item may replace the artwork")

                // an external link through Edit details, then removed again
                tools.setLinkType(LinkType.EXTERNAL)
                tools.setLinkUrl("https://shop.example/live-test")
                tools.setLinkLabel("Live test")
                tools.addExternalLink()
                vm.save()
                withTimeout(30_000) { tools.state.first { s -> s.links.any { it.text == "Live test" } } }
                val at = tools.state.value.linkEditor!!.links.indexOfFirst { it.text == "Live test" }
                tools.removeLinkAt(at)
                vm.save()
                withTimeout(30_000) { vm.state.first { it.notice == "Saved." && it.edit?.saving == false } }
                assertTrue(tools.state.value.links.none { it.text == "Live test" }, "removed again")

                // the server's refusals, as they come
                tools.replaceArtwork("not an image".encodeToByteArray(), "image/png")
                val artwork = withTimeout(30_000) { tools.state.first { it.artwork?.error != null } }
                assertTrue(artwork.artwork!!.error!!.isNotEmpty())
                tools.findVideo()
                val search = withTimeout(30_000) { tools.state.first { it.extras.videoSearch?.error != null } }
                // the fixture has no video service: the server's refusal, shown as it comes
                assertTrue(search.extras.videoSearch!!.error!!.isNotEmpty())
                assertTrue(search.extras.videoSearch!!.candidates.isEmpty())
                tools.closeVideoSearch()
            } finally {
                vm.close()
            }

            val short = assertFailsWith<ApiException> {
                api.trim(id, JsonObject(mapOf("audioStartMs" to JsonPrimitive(0), "audioEndMs" to JsonPrimitive(500))))
            }
            assertEquals("invalid_trim", short.code)
            val undo = assertFailsWith<ApiException> { api.undo(id) }
            assertEquals("nothing_to_undo", undo.code)
        }
        val bob = TestServer.token("B")
        ApiClient(TestServer.baseUrl, { bob }, OkHttp.create()).use { client ->
            val e = assertFailsWith<ApiException> { SessionItemApi(client).deleteRecord(id) }
            assertEquals(403, e.status)
        }
        scope.cancel()
    }
}
