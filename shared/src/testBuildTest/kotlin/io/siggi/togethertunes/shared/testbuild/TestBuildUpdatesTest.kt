package io.siggi.togethertunes.shared.testbuild

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

// The test build's update check (PLAN.md A12, "Test builds tell when a newer test build is uploaded"). These tests run
// in every build of the tests (shared/build.gradle.kts compiles src/testBuild/ into the tests when it isn't in main).
class TestBuildUpdatesTest {
    private val sample = """{"ios": {"build": 812, "commit": "abc1234", "uploadedAtMs": 1765100000000},
        "android": {"build": 809, "commit": "def5678", "uploadedAtMs": 1765000000000}}"""

    @Test
    fun parsesEachPlatformsBuild() {
        assertEquals(812, TestBuildUpdates.uploadedBuild(sample, "ios"))
        assertEquals(809, TestBuildUpdates.uploadedBuild(sample, "android"))
    }

    @Test
    fun newerOnlyWhenTheUploadedBuildIsGreater() {
        assertEquals(812, TestBuildUpdates.newerBuild(sample, "ios", 811))
        assertNull(TestBuildUpdates.newerBuild(sample, "ios", 812))
        assertNull(TestBuildUpdates.newerBuild(sample, "ios", 900))
    }

    @Test
    fun aMissingPlatformBadJsonOrAMissingNumberIsNothing() {
        assertNull(TestBuildUpdates.uploadedBuild("""{"ios": {"build": 3}}""", "android"))
        assertNull(TestBuildUpdates.uploadedBuild("""{}""", "ios"))
        assertNull(TestBuildUpdates.uploadedBuild("""not json""", "ios"))
        assertNull(TestBuildUpdates.uploadedBuild("""[1, 2]""", "ios"))
        assertNull(TestBuildUpdates.uploadedBuild("""{"ios": 5}""", "ios"))
        assertNull(TestBuildUpdates.uploadedBuild("""{"ios": {"commit": "abc"}}""", "ios"))
        assertNull(TestBuildUpdates.uploadedBuild("""{"ios": {"build": "812"}}""", "ios"))
        assertNull(TestBuildUpdates.uploadedBuild("""{"ios": {"build": 8.5}}""", "ios"))
    }

    private class Server(var body: String = "", var status: HttpStatusCode = HttpStatusCode.OK, var fail: Boolean = false) {
        var requests = 0
        val authHeaders = mutableListOf<String?>()

        /** On the test's scheduler, so advanceUntilIdle() waits for the request. */
        fun engine(scope: TestScope) = MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(scope.testScheduler)
            addHandler { request ->
                requests++
                authHeaders += request.headers[HttpHeaders.Authorization]
                if (fail) throw RuntimeException("offline")
                if (status.value !in 200..299) respondError(status)
                else respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        })
    }

    private fun TestScope.updates(
        server: Server,
        appBuild: Int = 800,
        prefs: MemoryKeyValueStore = MemoryKeyValueStore(),
        clock: DoubleArray = doubleArrayOf(0.0),
    ) = TestBuildUpdates("ios", appBuild, prefs, "https://example.test/version.json", server.engine(this),
        StandardTestDispatcher(testScheduler), { clock[0] })

    @Test
    fun aNewerBuildIsShownAndAnOlderOrEqualOneIsNot() = runTest {
        val server = Server(sample)
        val newer = updates(server, appBuild = 800)
        newer.check()
        advanceUntilIdle()
        assertEquals(812, newer.available.value)
        assertEquals(listOf<String?>(null), server.authHeaders, "a plain GET, no token")

        val same = updates(server, appBuild = 812)
        same.check()
        advanceUntilIdle()
        assertNull(same.available.value)
    }

    @Test
    fun checksAtMostOncePerHour() = runTest {
        val server = Server(sample)
        val clock = doubleArrayOf(0.0)
        val u = updates(server, appBuild = 900, clock = clock)
        u.check()
        advanceUntilIdle()
        clock[0] = 59.0 * 60 * 1000
        u.check()
        advanceUntilIdle()
        assertEquals(1, server.requests)
        clock[0] = 60.0 * 60 * 1000
        server.body = """{"ios": {"build": 901}}"""
        u.check()
        advanceUntilIdle()
        assertEquals(2, server.requests)
        assertEquals(901, u.available.value)
    }

    @Test
    fun networkErrorsAndBadAnswersAreSilent() = runTest {
        val server = Server(fail = true)
        val clock = doubleArrayOf(0.0)
        val u = updates(server, clock = clock)
        u.check()
        advanceUntilIdle()
        assertNull(u.available.value)

        server.fail = false
        server.status = HttpStatusCode.NotFound
        clock[0] += TestBuildUpdates.CHECK_INTERVAL_MS
        u.check()
        advanceUntilIdle()
        assertNull(u.available.value)

        server.status = HttpStatusCode.OK
        server.body = "<html>not json</html>"
        clock[0] += TestBuildUpdates.CHECK_INTERVAL_MS
        u.check()
        advanceUntilIdle()
        assertNull(u.available.value)
        assertEquals(3, server.requests)
    }

    @Test
    fun aKnownNewerBuildStaysWhenALaterCheckFails() = runTest {
        val server = Server(sample)
        val clock = doubleArrayOf(0.0)
        val u = updates(server, clock = clock)
        u.check()
        advanceUntilIdle()
        server.fail = true
        clock[0] += TestBuildUpdates.CHECK_INTERVAL_MS
        u.check()
        advanceUntilIdle()
        assertEquals(812, u.available.value)
    }

    @Test
    fun dismissingHidesItUntilAStillNewerBuildAppears() = runTest {
        val server = Server(sample)
        val prefs = MemoryKeyValueStore()
        val clock = doubleArrayOf(0.0)
        val u = updates(server, prefs = prefs, clock = clock)
        u.check()
        advanceUntilIdle()
        u.dismiss()
        assertNull(u.available.value)

        // The same build again (also after a restart: remembered in the prefs).
        val restarted = updates(server, prefs = prefs, clock = clock)
        restarted.check()
        advanceUntilIdle()
        assertNull(restarted.available.value)

        server.body = """{"ios": {"build": 813}}"""
        clock[0] += TestBuildUpdates.CHECK_INTERVAL_MS
        restarted.check()
        advanceUntilIdle()
        assertEquals(813, restarted.available.value)
    }

    @Test
    fun theOtherPlatformsBuildIsIgnored() = runTest {
        val server = Server("""{"android": {"build": 999}}""")
        val u = updates(server)
        u.check()
        advanceUntilIdle()
        assertNull(u.available.value)
    }

    @Test
    fun theLinksPointAtTheDownloadFolder() {
        assertEquals("https://siggi.io/togethertunes/version.json", TestBuildUpdates.VERSION_URL)
        assertEquals("https://siggi.io/togethertunes/TogetherTunes.apk", TestBuildUpdates.ANDROID_APK_URL)
        assertEquals(
            "itms-services://?action=download-manifest&url=https://siggi.io/togethertunes/TogetherTunes.plist",
            TestBuildUpdates.IOS_INSTALL_URL,
        )
        assertEquals("https://siggi.io/togethertunes", TestBuildUpdates.PAGE_URL)
    }
}
