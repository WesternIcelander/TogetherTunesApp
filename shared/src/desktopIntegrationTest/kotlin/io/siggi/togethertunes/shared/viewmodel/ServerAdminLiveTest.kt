package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.admin.SessionServerAdminApi
import io.siggi.togethertunes.shared.admin.SessionServiceAdminApi
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.jobs.JobListState
import io.siggi.togethertunes.shared.jobs.SessionJobsApi
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Administration's server half against the live test server: every answer parses, a setting round-trips, the form's body is accepted; bob is refused. */
class ServerAdminLiveTest {
    @Test
    fun theAnswersParseAndASettingRoundTrips() = runBlocking {
        val token = TestServer.token("A")
        ApiClient(TestServer.baseUrl, { token }, OkHttp.create()).use { client ->
            val api = SessionServerAdminApi(client)
            val r = api.settings()
            assertTrue(r.items.any { it.key == "ingest.workers" && it.type == "integer" })
            assertTrue(r.items.any { it.type == "secret" && it.value == null })
            val settings = ServerAdminRules.withoutFonts(r.items)
            // The untouched form changes nothing.
            assertEquals(SettingsChanges(), ServerAdminRules.changes(settings, settings.associate { it.key to ServerAdminRules.draftOf(it) }))
            ServerAdminRules.storageLine(api.storage())
            val enc = api.encoding("1080p30", null)
            assertTrue(enc.current.isNotEmpty() && enc.encoding.startsWith("1080p30"))
            ServiceBoxRules.serviceStatusText(SessionServiceAdminApi(client).serviceStatus())
            val fonts = api.fonts()
            assertTrue(fonts.fonts.isNotEmpty())
            ServerAdminRules.cardFontChoices(fonts)
            val cards = api.cards()
            assertEquals(listOf("paused", "idle", "loading", "gap"), cards.screens.map { it.screen })

            // A setting changed through the form's body and reset.
            val drafts = settings.associate { it.key to ServerAdminRules.draftOf(it) }.toMutableMap()
            drafts["ingest.workers"] = SettingDraft(text = "3")
            val c = ServerAdminRules.changes(settings, drafts)
            assertEquals(JsonObject(mapOf("ingest.workers" to JsonPrimitive(3))), c.changes)
            val after = api.patchSettings(c.changes)
            assertEquals(JsonPrimitive(3), after.items.first { it.key == "ingest.workers" }.value)
            val reset = api.patchSettings(JsonObject(mapOf("ingest.workers" to JsonNull)))
            val w = reset.items.first { it.key == "ingest.workers" }
            assertEquals(w.default, w.value)

            // Jobs: the admin list parses.
            val jobs = SessionJobsApi(client, SessionJobsApi.ADMIN_JOBS)
            jobs.jobs(JobListState.DONE, null, 5).items.firstOrNull()?.let { assertEquals(it.id, jobs.job(it.id).id) }
        }
        val bobToken = TestServer.token("B")
        ApiClient(TestServer.baseUrl, { bobToken }, OkHttp.create()).use { client ->
            assertEquals(403, assertFailsWith<ApiException> { SessionServerAdminApi(client).settings() }.status)
            assertEquals(403, assertFailsWith<ApiException> { SessionJobsApi(client, SessionJobsApi.ADMIN_JOBS).jobs(JobListState.ACTIVE, null, 5) }.status)
        }
    }
}
