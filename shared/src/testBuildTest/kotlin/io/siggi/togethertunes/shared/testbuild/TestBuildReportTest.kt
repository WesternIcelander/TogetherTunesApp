package io.siggi.togethertunes.shared.testbuild

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.servers.SavedAccount
import io.siggi.togethertunes.shared.servers.SavedServer
import io.siggi.togethertunes.shared.servers.ServerListState
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// What a test build reports with its version check (PLAN.md A12, "Test builds report who still uses them"). Runs in
// every build of the tests, like TestBuildUpdatesTest.
class TestBuildReportTest {
    @Test
    fun onlySubdomainsOfSiggiIoCount() {
        assertEquals("tt.siggi.io", TestBuildReport.siggiHost("https://tt.siggi.io"))
        assertEquals("a.b.siggi.io", TestBuildReport.siggiHost("https://a.b.siggi.io/"))
        assertNull(TestBuildReport.siggiHost("https://siggi.io"))
        assertNull(TestBuildReport.siggiHost("https://notsiggi.io"))
        assertNull(TestBuildReport.siggiHost("https://siggi.io.example.com"))
        assertNull(TestBuildReport.siggiHost("https://tt.siggi.io.example.com"))
        assertNull(TestBuildReport.siggiHost("https://xsiggi.io"))
        assertNull(TestBuildReport.siggiHost("https://example.com/tt.siggi.io"))
        assertNull(TestBuildReport.siggiHost("https://example.com"))
    }

    @Test
    fun theHostIsLowercasedAndHasNoPort() {
        assertEquals("tt.siggi.io", TestBuildReport.siggiHost("https://TT.Siggi.IO"))
        assertEquals("tt.siggi.io", TestBuildReport.siggiHost("https://tt.siggi.io:8443"))
        assertEquals("tt.siggi.io", TestBuildReport.siggiHost("http://tt.siggi.io:8080/sub/path"))
        assertNull(TestBuildReport.siggiHost("https://siggi.io:8443"))
    }

    private fun server(baseUrl: String, vararg usernames: String) = SavedServer(
        id = baseUrl, name = baseUrl, baseUrl = baseUrl,
        accounts = usernames.mapIndexed { n, u -> SavedAccount(userId = "$baseUrl#$n", username = u) },
    )

    @Test
    fun accountsOnSiggiServersOnlyInOrder() {
        val state = ServerListState(servers = listOf(
            server("https://tt.siggi.io", "alice", "bob"),
            server("https://music.example.com", "carol"),
            server("https://siggi.io", "dave"),
            server("https://Other.Siggi.io:8443", "erin"),
        ))
        assertEquals(listOf("alice@tt.siggi.io", "bob@tt.siggi.io", "erin@other.siggi.io"), TestBuildReport.accounts(state))
    }

    @Test
    fun noAccountsWhenNoneOrOnlyOtherServers() {
        assertEquals(emptyList(), TestBuildReport.accounts(ServerListState()))
        assertEquals(emptyList(), TestBuildReport.accounts(ServerListState(servers = listOf(server("https://tt.siggi.io")))))
        assertEquals(emptyList(), TestBuildReport.accounts(ServerListState(servers = listOf(server("https://example.com", "alice")))))
    }

    private val report = TestBuildReport(
        platform = "ios", build = 152, installId = "0f8e2b4c-1a2b-4c3d-8e9f-0123456789ab",
        model = "iPad13,8", osVersion = "26.1",
    )

    @Test
    fun theQueryNamesEachPartAndLeavesOutNoAccounts() {
        assertEquals("i=0f8e2b4c-1a2b-4c3d-8e9f-0123456789ab&m=iPad13%2C8&os=26.1&b=152&p=ios", report.query())
    }

    @Test
    fun everythingIsUrlEncoded() {
        val r = report.copy(
            platform = "android", model = "Google Pixel 7 Pro", osVersion = "16",
            accounts = listOf("alice@tt.siggi.io", "b&b=x@tt.siggi.io", "c,d@other.siggi.io"),
        )
        assertEquals(
            "i=0f8e2b4c-1a2b-4c3d-8e9f-0123456789ab&m=Google%20Pixel%207%20Pro&os=16&b=152&p=android" +
                "&u=alice%40tt.siggi.io,b%26b%3Dx%40tt.siggi.io,c%2Cd%40other.siggi.io",
            r.query(),
        )
    }

    @Test
    fun theQueryGoesAfterTheUrlsOwn() {
        assertTrue(report.appendTo("https://siggi.io/togethertunes/version.json").startsWith("https://siggi.io/togethertunes/version.json?i="))
        assertTrue(report.appendTo("http://127.0.0.1:9/v.json?x=1").startsWith("http://127.0.0.1:9/v.json?x=1&i="))
    }

    @Test
    fun theInstallIdIsMadeOnceAndKept() {
        val prefs = MemoryKeyValueStore()
        val first = TestBuildReport.installId(prefs)
        assertTrue(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$").matches(first), first)
        assertEquals(first, TestBuildReport.installId(prefs))
        assertEquals(first, prefs.get(TestBuildReport.INSTALL_ID_KEY))
        // Another install has its own.
        assertNotEquals(first, TestBuildReport.installId(MemoryKeyValueStore()))
        // Something else under the key is replaced.
        val broken = MemoryKeyValueStore(mapOf(TestBuildReport.INSTALL_ID_KEY to "nonsense"))
        assertNotEquals("nonsense", TestBuildReport.installId(broken))
    }

    @Test
    fun aFailingStoreStillGivesAnId() {
        val failing = object : KeyValueStore {
            override fun get(key: String): String? = throw RuntimeException("blocked")
            override fun set(key: String, value: String?) = throw RuntimeException("blocked")
        }
        assertEquals(36, TestBuildReport.installId(failing).length)
        assertEquals(36, TestBuildReport.installId(null).length)
    }

    @Test
    fun anUnreadableServerListGivesNoAccounts() = runTest {
        assertEquals(emptyList(), TestBuildReport.storedAccounts(null))
        assertEquals(emptyList(), TestBuildReport.storedAccounts("/nonexistent/dir/servers.json"))
    }

    private fun updatesFor(
        scope: kotlinx.coroutines.test.TestScope,
        urls: MutableList<String>,
        report: (suspend () -> TestBuildReport?)?,
    ) = TestBuildUpdates(
        "ios", 800, "https://example.test/version.json",
        MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(scope.testScheduler)
            addHandler { request ->
                urls += request.url.toString()
                respond("""{"ios": {"build": 812}}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }),
        StandardTestDispatcher(scope.testScheduler),
        report,
    )

    @Test
    fun theCheckCarriesTheReport() = runTest {
        val urls = mutableListOf<String>()
        val u = updatesFor(this, urls) { report.copy(accounts = listOf("alice@tt.siggi.io")) }
        u.check()
        advanceUntilIdle()
        assertEquals(
            listOf("https://example.test/version.json?i=0f8e2b4c-1a2b-4c3d-8e9f-0123456789ab&m=iPad13%2C8&os=26.1&b=152&p=ios&u=alice%40tt.siggi.io"),
            urls,
        )
        assertEquals(812, u.available.value)
    }

    @Test
    fun aReportThatFailsLeavesTheQueryOutAndTheNoticeWorks() = runTest {
        val urls = mutableListOf<String>()
        val u = updatesFor(this, urls) { throw IllegalStateException("no model") }
        u.check()
        advanceUntilIdle()
        assertEquals(listOf("https://example.test/version.json"), urls)
        assertEquals(812, u.available.value)
    }
}
