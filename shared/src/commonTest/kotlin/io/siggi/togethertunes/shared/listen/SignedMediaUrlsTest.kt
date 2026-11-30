package io.siggi.togethertunes.shared.listen

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.MediaUrls
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.sync.ChosenSource
import io.siggi.togethertunes.shared.sync.chooseSource
import io.siggi.togethertunes.shared.time.VirtualClock
import io.siggi.togethertunes.shared.time.VirtualClockDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [SignedMediaUrls] on a virtual clock with a scripted server: fetched once per item version and cached,
 * prefixed with the base URL, refreshed before they expire (the old URLs until the new ones arrive),
 * a `403` fetches once more and then counts as refused, `409 item_not_ready` makes the item
 * unplayable, network errors are retried; and `ApiClient.mediaUrls`' request.
 */
class SignedMediaUrlsTest {
    private class Fetcher(private val clock: VirtualClock, private val wallOffset: Double) : MediaUrlsFetcher {
        val calls = mutableListOf<Pair<String, Int>>()
        var latencyMs = 50.0

        /** The version the server has (the URLs name it). */
        var version = 3

        /** Thrown instead of answering (null: answer). */
        var failWith: ApiException? = null

        /** Shortens the expiry the server answers with (its clock or its own limit). */
        var expiresInMs: Double? = null

        override suspend fun fetch(itemId: String, ttlSeconds: Int): MediaUrls {
            calls += itemId to ttlSeconds
            val n = calls.size
            suspendCancellableCoroutine { c ->
                val t = clock.schedule(latencyMs) { c.resume(Unit) }
                c.invokeOnCancellation { t.cancel() }
            }
            failWith?.let { throw it }
            val base = "/media/$itemId/v/$version"
            return MediaUrls(
                expiresAt = (wallOffset + clock.now + (expiresInMs ?: (ttlSeconds * 1000.0))).toLong(),
                mediaVersion = version,
                files = mapOf(
                    "audio.m4a" to "$base/audio.m4a?sig=SIG$n",
                    "mezz.mp4" to "$base/mezz.mp4?sig=SIG$n",
                    "audio-only.m4a" to "$base/audio-only.m4a?sig=SIG$n",
                    "original" to "$base/original?sig=SIG$n",
                    "cover.jpg" to "$base/cover.jpg?sig=SIG$n",
                ),
            )
        }
    }

    private class Env(ttlSeconds: Int = MEDIA_URLS_DEFAULT_TTL_SECONDS, wallSkewMs: Double = 0.0) {
        val clock = VirtualClock(0.0)
        val wallOffset = 1_800_000_000_000.0
        val fetcher = Fetcher(clock, wallOffset)
        var changes = 0
        var rejected = 0
        val urls = SignedMediaUrls(
            baseUrl = "$BASE/",
            fetcher = fetcher,
            scope = CoroutineScope(SupervisorJob() + VirtualClockDispatcher(clock)),
            now = { clock.now },
            // The device's wall clock, perhaps wrong by [wallSkewMs].
            wallClock = { wallOffset + clock.now + wallSkewMs },
            ttlSeconds = ttlSeconds,
            onRejected = { rejected++ },
        ).also { it.onChange = { changes++ } }

        fun media(item: RoomItem, audioOnly: Boolean = false): MediaSource.Url? =
            urls.media(item, chooseSource(item, { true }, avoidOriginal = false, audioOnly = audioOnly)!!) as MediaSource.Url?

        fun run(ms: Double) = clock.advanceBy(ms)
    }

    private fun video(id: String = "i1", version: Int = 3) = RoomItem(
        id = id, kind = "video", status = "ready", durationMs = 180_000, title = id,
        audioUrl = "/media/$id/v/$version/audio.m4a", videoUrl = "/media/$id/v/$version/mezz.mp4",
        coverUrl = "/media/$id/v/$version/cover.jpg",
    )

    private fun audio(id: String = "a1", version: Int = 3, original: Boolean = false) = RoomItem(
        id = id, kind = "audio", status = "ready", durationMs = 180_000, title = id,
        audioUrl = "/media/$id/v/$version/audio.m4a", originalUrl = if (original) "/media/$id/v/$version/original" else null,
    )

    @Test
    fun fetchedOncePerItemVersionAndPrefixedWithTheBaseUrl() {
        val env = Env()
        val item = video()
        assertNull(env.media(item), "nothing until the URLs arrive")
        assertNull(env.media(item), "asked again while fetching: no second fetch")
        assertEquals(listOf("i1" to MEDIA_URLS_DEFAULT_TTL_SECONDS), env.fetcher.calls)
        assertEquals(SignedUrlsStatus.FETCHING, env.urls.status("i1", item.videoUrl!!))
        env.run(100.0)
        assertEquals(1, env.changes, "told once they arrived")
        assertEquals(SignedUrlsStatus.READY, env.urls.status("i1", item.videoUrl!!))
        val m = assertNotNull(env.media(item))
        assertEquals("$BASE/media/i1/v/3/mezz.mp4?sig=SIG1", m.url)
        assertEquals(emptyMap(), m.headers, "signed URLs need no header")
        assertTrue(m.hasVideo)
        val a = assertNotNull(env.media(item, audioOnly = true))
        assertEquals("$BASE/media/i1/v/3/audio.m4a?sig=SIG1", a.url)
        assertFalse(a.hasVideo)
        assertFalse("SIG1" in m.toString(), "sig is never shown: $m")

        // A later play of the same version an hour later: the cached URLs, no fetch.
        env.run(3_600_000.0)
        assertEquals(m, env.media(item))
        assertEquals(1, env.fetcher.calls.size)

        // A new version of the item (re-encoded): its own fetch.
        env.fetcher.version = 4
        assertNull(env.media(video(version = 4)))
        env.run(100.0)
        assertEquals("$BASE/media/i1/v/4/mezz.mp4?sig=SIG2", env.media(video(version = 4))?.url)
        assertEquals(2, env.fetcher.calls.size)
        // Each item has its own URLs.
        assertNull(env.media(audio("a2")))
        assertEquals(3, env.fetcher.calls.size)
    }

    @Test
    fun theFileIsPickedByTheRoomStatesFileName() {
        val env = Env()
        val orig = audio(original = true)
        assertNull(env.media(orig))
        env.run(100.0)
        assertEquals("$BASE/media/a1/v/3/original?sig=SIG1", env.media(orig)?.url)
        // An audio-only room's entry points at audio-only.m4a.
        val ao = RoomItem(id = "a1", kind = "video", status = "ready", audioUrl = "/media/a1/v/3/audio-only.m4a")
        assertEquals("$BASE/media/a1/v/3/audio-only.m4a?sig=SIG1", env.media(ao)?.url)
        // A file the server didn't sign (e.g. no original served): none.
        val chosen = ChosenSource("/media/a1/v/3/nothing.m4a", 0.0, video = false, original = false)
        assertNull(env.urls.media(orig, chosen))
        assertEquals(1, env.fetcher.calls.size)
    }

    @Test
    fun urlsElsewhereArePassedOnAsTheyAre() {
        val env = Env()
        val item = audio()
        val other = env.urls.media(item, ChosenSource("https://cdn.example/x/audio.m4a", 0.0, false, false)) as MediaSource.Url
        assertEquals("https://cdn.example/x/audio.m4a", other.url)
        assertEquals(emptyMap(), other.headers, "never the token")
        val notMedia = env.urls.media(item, ChosenSource("/static/a.m4a", 0.0, false, false)) as MediaSource.Url
        assertEquals("$BASE/static/a.m4a", notMedia.url)
        assertTrue(env.fetcher.calls.isEmpty())
    }

    @Test
    fun refreshedBeforeTheyExpireWithTheOldOnesUntilTheNewArrive() {
        val env = Env(ttlSeconds = 3600)
        val item = audio()
        env.media(item)
        env.run(100.0)
        val first = assertNotNull(env.media(item))
        // 49 minutes on: more than 10 minutes left, still the same.
        env.run(49 * 60_000.0)
        assertEquals(first, env.media(item))
        assertEquals(1, env.fetcher.calls.size)
        // 51 minutes: less than 10 minutes left, a refresh starts, the old URL meanwhile.
        env.run(2 * 60_000.0)
        assertEquals(first, env.media(item))
        assertEquals(2, env.fetcher.calls.size)
        assertEquals(first, env.media(item), "no second refresh while one runs")
        env.run(100.0)
        val second = assertNotNull(env.media(item))
        assertEquals("$BASE/media/a1/v/3/audio.m4a?sig=SIG2", second.url)
        assertEquals(2, env.fetcher.calls.size)
    }

    @Test
    fun expiredUrlsAreNeverGivenOut() {
        // A play that resumes much later: the old URLs are gone, the new ones are fetched.
        val env = Env(ttlSeconds = 600)
        val item = audio()
        env.media(item)
        env.run(100.0)
        assertNotNull(env.media(item))
        env.run(600_000.0)
        assertNull(env.media(item))
        assertEquals(2, env.fetcher.calls.size)
        env.run(100.0)
        assertEquals("$BASE/media/a1/v/3/audio.m4a?sig=SIG2", env.media(item)?.url)
    }

    @Test
    fun theValidityIsMeasuredFromTheFetchAndNeverLongerThanTheServerSays() {
        // The device's clock is an hour behind: expiresAt looks 7 h away, but the URLs live 6 h at most.
        val behind = Env(wallSkewMs = -3_600_000.0)
        behind.media(audio())
        behind.run(100.0)
        behind.run(6 * 3_600_000.0 - 10 * 60_000.0 - 1000.0)
        assertNotNull(behind.media(audio()))
        assertEquals(1, behind.fetcher.calls.size)
        behind.run(2000.0)
        assertNotNull(behind.media(audio()), "refreshing, the old ones meanwhile")
        assertEquals(2, behind.fetcher.calls.size)

        // The server answers with a shorter expiry than asked for: that one counts.
        val short = Env()
        short.fetcher.expiresInMs = 15 * 60_000.0
        short.media(audio())
        short.run(100.0)
        short.run(4 * 60_000.0)
        assertNotNull(short.media(audio()))
        assertEquals(1, short.fetcher.calls.size)
        short.run(2 * 60_000.0)
        short.media(audio())
        assertEquals(2, short.fetcher.calls.size, "less than 10 minutes left")
    }

    @Test
    fun aRefusedUrlIsFetchedOnceMoreThenTheSessionCountsAsRefused() {
        val env = Env()
        val item = audio()
        env.media(item)
        env.run(100.0)
        val first = assertNotNull(env.media(item))
        val forbidden = PlayerError(PlayerError.Kind.HTTP, 403)
        // Other errors are the engine's business.
        env.urls.failed("a1", first, PlayerError(PlayerError.Kind.NETWORK))
        env.urls.failed("a1", first, PlayerError(PlayerError.Kind.HTTP, 404))
        assertEquals(first, env.media(item))
        assertEquals(1, env.fetcher.calls.size)

        env.urls.failed("a1", first, forbidden)
        assertNull(env.media(item), "the refused URLs are dropped")
        assertEquals(2, env.fetcher.calls.size)
        env.run(100.0)
        val second = assertNotNull(env.media(item))
        assertEquals("$BASE/media/a1/v/3/audio.m4a?sig=SIG2", second.url)
        assertEquals(0, env.rejected)
        // A late 403 for the old URL (another player) changes nothing.
        env.urls.failed("a1", first, forbidden)
        assertEquals(second, env.media(item))

        // The new ones are refused too: like a 401.
        env.urls.failed("a1", second, forbidden)
        assertEquals(1, env.rejected)
        assertNull(env.media(item))
        assertEquals(SignedUrlsStatus.UNPLAYABLE, env.urls.status("a1", item.audioUrl!!))
        assertEquals(2, env.fetcher.calls.size)
    }

    @Test
    fun aRefusedFetchAfterA403CountsAsRefused() {
        val env = Env()
        val item = audio()
        env.media(item)
        env.run(100.0)
        val first = assertNotNull(env.media(item))
        env.fetcher.failWith = ApiException.of(403, null, null)
        env.urls.failed("a1", first, PlayerError(PlayerError.Kind.HTTP, 403))
        env.run(100.0)
        assertEquals(1, env.rejected)
        assertNull(env.media(item))
    }

    @Test
    fun anItemThatIsNotReadyIsNotPlayableForAWhile() {
        val env = Env()
        val item = audio()
        env.fetcher.failWith = ApiException.of(409, null, null)
        env.media(item)
        env.run(100.0)
        assertEquals(1, env.changes)
        assertNull(env.media(item))
        assertEquals(SignedUrlsStatus.UNPLAYABLE, env.urls.status("a1", item.audioUrl!!))
        env.run(MEDIA_URLS_UNPLAYABLE_RETRY_MS - 1000)
        assertNull(env.media(item))
        assertEquals(1, env.fetcher.calls.size, "not asked again yet")
        env.fetcher.failWith = null
        env.run(1000.0)
        assertNull(env.media(item))
        assertEquals(2, env.fetcher.calls.size)
        env.run(100.0)
        assertNotNull(env.media(item))
        assertEquals(0, env.rejected, "a first refusal or 409 isn't a refused session")
    }

    @Test
    fun networkErrorsAreRetriedSoonAndKeepTheOldUrls() {
        val env = Env(ttlSeconds = 3600)
        val item = audio()
        env.fetcher.failWith = NetworkException()
        env.media(item)
        env.run(100.0)
        assertNull(env.media(item))
        assertEquals(SignedUrlsStatus.RETRYING, env.urls.status("a1", item.audioUrl!!))
        env.run(MEDIA_URLS_RETRY_MS)
        env.fetcher.failWith = null
        env.media(item)
        assertEquals(2, env.fetcher.calls.size)
        env.run(100.0)
        val urls = assertNotNull(env.media(item))
        // A refresh that fails keeps the URLs that still work.
        env.fetcher.failWith = NetworkException()
        env.run(51 * 60_000.0)
        assertEquals(urls, env.media(item))
        env.run(100.0)
        assertEquals(urls, env.media(item))
        assertEquals(3, env.fetcher.calls.size, "retried after 5 s, not every tick")
        env.run(MEDIA_URLS_RETRY_MS)
        env.media(item)
        assertEquals(4, env.fetcher.calls.size)
    }

    @Test
    fun theLifetimeIsKeptInTheServersRangeAndClearForgetsEverything() {
        val env = Env(ttlSeconds = 5)
        env.media(audio())
        assertEquals(MEDIA_URLS_MIN_TTL_SECONDS, env.fetcher.calls.single().second)
        env.run(100.0)
        env.urls.clear()
        assertNull(env.media(audio()))
        assertEquals(2, env.fetcher.calls.size)
        assertEquals(MEDIA_URLS_MAX_TTL_SECONDS, Env(ttlSeconds = 999_999).also { it.media(audio()) }.fetcher.calls.single().second)
    }

    @Test
    fun theApiClientPostsTheLifetimeWithTheToken() = runTest {
        var seen: String? = null
        var auth: String? = null
        var method: HttpMethod? = null
        var path: String? = null
        val engine = MockEngine { request ->
            method = request.method
            path = request.url.encodedPath
            auth = request.headers[HttpHeaders.Authorization]
            seen = request.body.toByteArray().decodeToString()
            respond(
                """{"expiresAt":1795392000000,"mediaVersion":2,"files":{"audio.m4a":"/media/i%201/v/2/audio.m4a?sig=AQ"},"extra":1}""",
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val api = ApiClient(BASE, BearerTokenSource { "tok" }, engine)
        val r = api.mediaUrls("i 1", 7200)
        assertEquals(HttpMethod.Post, method)
        assertEquals("/api/items/i%201/media-urls", path)
        assertEquals("Bearer tok", auth)
        assertEquals("""{"ttlSeconds":7200}""", seen)
        assertEquals(MediaUrls(1795392000000, 2, mapOf("audio.m4a" to "/media/i%201/v/2/audio.m4a?sig=AQ")), r)
        assertFalse("AQ" in r.toString(), "no sig in toString: $r")
    }

    @Test
    fun theApiClientMapsNotReady() = runTest {
        val engine = MockEngine {
            respond(
                """{"error":{"code":"item_not_ready","message":"Not ready"}}""",
                HttpStatusCode.Conflict,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val e = kotlin.runCatching { ApiClient(BASE, engine = engine).mediaUrls("i1") }.exceptionOrNull() as ApiException
        assertEquals(409, e.status)
        assertEquals("item_not_ready", e.code)
    }

    private companion object {
        const val BASE = "https://tunes.example"
    }
}
