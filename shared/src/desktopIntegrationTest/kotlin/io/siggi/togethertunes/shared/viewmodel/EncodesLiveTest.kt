package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.jobs.JobListState
import io.siggi.togethertunes.shared.jobs.SessionJobsApi
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The Encodes screen's server calls against the live test server: every list parses and pages, an unknown list is refused. */
class EncodesLiveTest {
    @Test
    fun theListsParse() = runBlocking {
        val token = TestServer.token("B")
        ApiClient(TestServer.baseUrl, { token }, OkHttp.create()).use { client ->
            val api = SessionJobsApi(client)
            for (state in listOf(JobListState.ACTIVE, JobListState.FAILED, JobListState.DONE)) {
                val page = api.jobs(state, null, 1)
                assertTrue(page.items.size <= 1, state)
                for (row in page.items) {
                    assertTrue(row.id.isNotEmpty() && row.item.id.isNotEmpty(), "$row")
                    assertTrue(JobRules.stateText(row).isNotEmpty())
                }
                page.nextCursor?.let { c -> api.jobs(state, c, 1) }
            }
            val e = assertFailsWith<ApiException> { api.jobs("nope", null, 10) }
            assertEquals("invalid_state", e.code)
        }
    }
}
