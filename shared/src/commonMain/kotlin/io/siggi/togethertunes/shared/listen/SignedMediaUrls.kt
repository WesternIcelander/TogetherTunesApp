package io.siggi.togethertunes.shared.listen

import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.MediaUrls
import io.siggi.togethertunes.shared.api.model.MediaUrlsRequest
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.sync.ChosenSource
import io.siggi.togethertunes.shared.time.MonotonicClock
import io.siggi.togethertunes.shared.time.wallClockMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Signed media URLs (apps.md#signed-media-urls, api.md `POST /api/items/{id}/media-urls`) for players
// that can't send an `Authorization` header (AVPlayer). The shared part: fetching, the cache per item
// version, when to refresh, and what a refusal means. Downloads for offline use keep the bearer header
// on the plain /media/ URLs ([bearerMedia]); signed URLs are for streaming playback only.

/** The server's default lifetime of signed media URLs, 6 h (it accepts 60 to 86400 s). */
const val MEDIA_URLS_DEFAULT_TTL_SECONDS = 21_600

/** The shortest and longest lifetime the server accepts (`400 invalid_ttl` otherwise). */
const val MEDIA_URLS_MIN_TTL_SECONDS = 60
const val MEDIA_URLS_MAX_TTL_SECONDS = 86_400

/** URLs with less than this left (ms) are fetched again (the old ones are used until the new ones arrive). */
const val MEDIA_URLS_REFRESH_BEFORE_MS = 10 * 60_000.0

/** After a failed fetch (network, server error) the next try waits this long (ms). */
const val MEDIA_URLS_RETRY_MS = 5_000.0

/** An item the server called unplayable (`409 item_not_ready`, `404`, refused) is asked about again after this long (ms). */
const val MEDIA_URLS_UNPLAYABLE_RETRY_MS = 60_000.0

/** Asks the server for an item's signed media URLs (`POST /api/items/{id}/media-urls`). */
fun interface MediaUrlsFetcher {
    @Throws(ApiException::class, CancellationException::class)
    suspend fun fetch(itemId: String, ttlSeconds: Int): MediaUrls
}

/**
 * `POST /api/items/{id}/media-urls` with `{ttlSeconds}`: the item's signed media URLs (relative to the
 * server). `409 item_not_ready`: not ready or purged; `404 item_not_found`: unknown or not allowed.
 */
@Throws(ApiException::class, CancellationException::class)
suspend fun ApiClient.mediaUrls(itemId: String, ttlSeconds: Int = MEDIA_URLS_DEFAULT_TTL_SECONDS): MediaUrls =
    post<MediaUrlsRequest, MediaUrls>(mediaUrlsPath(itemId), MediaUrlsRequest(ttlSeconds))

/** The path of an item's signed media URLs endpoint. */
fun mediaUrlsPath(itemId: String): String = "/api/items/${itemId.encodeURLPathPart()}/media-urls"

/** What [SignedMediaUrls] knows about an item version, for the debug screen and tests. */
enum class SignedUrlsStatus {
    /** Never asked for. */
    NONE,

    /** Being fetched, nothing usable yet. */
    FETCHING,

    /** Usable URLs (perhaps being refreshed). */
    READY,

    /** The last fetch failed (network or server error); tried again after [MEDIA_URLS_RETRY_MS]. */
    RETRYING,

    /** The server says the item can't be played (not ready, not found, refused); asked again after [MEDIA_URLS_UNPLAYABLE_RETRY_MS]. */
    UNPLAYABLE,
}

/**
 * Turns the room state's media URLs into signed ones for a player that can't send headers: the
 * `media` of a [ListenController] (or of alone playback) on AVPlayer.
 *
 * - **Fetched once per item version** ([media] for an item without URLs starts the fetch and returns
 *   null until they arrive; then [onChange] is called so the engine asks again) and cached for every
 *   later play of that version while they are valid (at most [maxItems] versions, the least recently used
 *   dropped first).
 * - The relative `files` URLs are prefixed with [baseUrl]; the file is picked by the name the room
 *   state's URL ends with (`audio.m4a`, `mezz.mp4`, `audio-only.m4a`, `original`). The sources have no
 *   headers.
 * - **Refreshed before they expire:** with less than [refreshBeforeMs] left (at most half the lifetime)
 *   they are fetched again; the
 *   old URLs are given out until the new ones arrive, then the new ones, which the sync engine swaps in at
 *   the same position (another player takes over without a gap). Expired URLs are never given out. How
 *   long they are valid is measured on the monotonic clock from when the fetch was sent, the shorter of
 *   the asked-for lifetime and `expiresAt` against this device's wall clock, so a wrong device clock can
 *   only make it refresh early.
 * - **A `403` from the player** ([failed]): the URLs are dropped and fetched again once. If those are
 *   refused too (a `403` from the player again, or `401`/`403` from the fetch), the session counts as
 *   refused, like a `401` on the API ([onRejected]: the account is signed out).
 * - **`409 item_not_ready`** (and `404`): the item isn't playable; [media] gives null and the server is
 *   asked again after [unplayableRetryMs]. Network and server errors are retried after [retryMs].
 * - URLs on another origin, and ones that aren't `/media/` URLs, are passed on as they are (absolute, no
 *   headers).
 *
 * Nothing here logs; `sig` never leaves the [MediaSource]s ([MediaSource.toString] redacts it).
 *
 * **Threading:** like the [ListenController], everything runs on [scope]'s dispatcher (the players'
 * thread): call [media] and [failed] from it; fetches run in [scope] and [onChange] is called there.
 */
class SignedMediaUrls(
    baseUrl: String,
    private val fetcher: MediaUrlsFetcher,
    private val scope: CoroutineScope,
    private val now: () -> Double = MonotonicClock::nowMs,
    private val wallClock: () -> Double = ::wallClockMs,
    ttlSeconds: Int = MEDIA_URLS_DEFAULT_TTL_SECONDS,
    private val refreshBeforeMs: Double = MEDIA_URLS_REFRESH_BEFORE_MS,
    private val retryMs: Double = MEDIA_URLS_RETRY_MS,
    private val unplayableRetryMs: Double = MEDIA_URLS_UNPLAYABLE_RETRY_MS,
    private val maxItems: Int = 64,
    /** The signed URLs were refused twice in a row: sign the account out like after a `401`. */
    private val onRejected: () -> Unit = {},
) {
    private val baseUrl = baseUrl.trimEnd('/')
    private val ttlSeconds = ttlSeconds.coerceIn(MEDIA_URLS_MIN_TTL_SECONDS, MEDIA_URLS_MAX_TTL_SECONDS)

    /** At most half the lifetime, so short-lived URLs aren't refreshed all the time. */
    private val refreshMarginMs = minOf(refreshBeforeMs, this.ttlSeconds * 500.0)

    /** Called (on [scope]) whenever what [media] gives may have changed: URLs arrived, were refreshed or dropped. */
    var onChange: (() -> Unit)? = null

    private class Entry(val itemId: String) {
        var urls: MediaUrls? = null

        /** Until when (monotonic ms) [urls] may be given out. */
        var validUntil = 0.0

        /** [urls] were fetched because the previous ones got a `403`: another `403` means refused. */
        var after403 = false
        var job: Job? = null

        /** No new fetch before this (monotonic ms) after a failure. */
        var retryAt = Double.NEGATIVE_INFINITY
        var unplayable = false
        var lastUsed = 0.0
    }

    private val entries = LinkedHashMap<String, Entry>()

    /** How many fetches were sent (for tests and the debug screen). */
    var fetches: Int = 0
        private set

    /**
     * The source for [chosen] (a file of [item], as the room state names it), or null while its URLs are
     * being fetched, or when the item isn't playable. See the class comment.
     */
    fun media(item: RoomItem, chosen: ChosenSource): MediaSource? {
        val absolute = absoluteMediaUrl(baseUrl, chosen.url)
        val ref = mediaRef(absolute) ?: return MediaSource.Url(absolute, hasVideo = chosen.video)
        val t = now()
        val entry = entries.getOrPut(key(item.id, ref.version)) { Entry(item.id) }
        entry.lastUsed = t
        val urls = entry.urls?.takeIf { t < entry.validUntil }
        if (urls == null || entry.validUntil - t < refreshMarginMs) {
            if (entry.job == null && t >= entry.retryAt) fetch(entry, after403 = false)
        }
        prune()
        val file = urls?.files?.get(ref.file) ?: return null
        return MediaSource.Url(absoluteMediaUrl(baseUrl, file), hasVideo = chosen.video)
    }

    /**
     * A player couldn't play [media] of [itemId] (the sync engine's [io.siggi.togethertunes.shared.sync.SourceResolver.failed]).
     * A `403` on one of the signed URLs drops them and fetches new ones once; a `403` on URLs fetched that
     * way calls [onRejected]. Anything else is the file's or the network's problem and is left to the engine.
     */
    fun failed(itemId: String, media: MediaSource, error: PlayerError) {
        if (error.httpStatus != 403 || media !is MediaSource.Url) return
        val entry = entries.values.firstOrNull { e ->
            e.itemId == itemId && e.urls?.files?.values?.any { absoluteMediaUrl(baseUrl, it) == media.url } == true
        } ?: return
        entry.urls = null
        entry.job?.cancel()
        entry.job = null
        if (entry.after403) {
            entry.after403 = false
            markUnplayable(entry)
            onRejected()
            onChange?.invoke()
            return
        }
        fetch(entry, after403 = true)
        onChange?.invoke()
    }

    /** What is known about [itemId]'s URLs for the version [mediaUrl] names (a room state URL of the item). */
    fun status(itemId: String, mediaUrl: String): SignedUrlsStatus {
        val ref = mediaRef(absoluteMediaUrl(baseUrl, mediaUrl))
        val e = entries[key(itemId, ref?.version)] ?: return SignedUrlsStatus.NONE
        return when {
            e.urls != null && now() < e.validUntil -> SignedUrlsStatus.READY
            e.job != null -> SignedUrlsStatus.FETCHING
            e.unplayable -> SignedUrlsStatus.UNPLAYABLE
            e.retryAt > Double.NEGATIVE_INFINITY -> SignedUrlsStatus.RETRYING
            else -> SignedUrlsStatus.NONE
        }
    }

    /** Forgets every URL and stops the fetches (signing out, another account). */
    fun clear() {
        for (e in entries.values) e.job?.cancel()
        entries.clear()
    }

    private fun fetch(entry: Entry, after403: Boolean) {
        val sentAt = now()
        val wallAt = wallClock()
        fetches++
        // Undispatched: the request goes out now (this is already the scope's thread).
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var changed = true
            try {
                val urls = fetcher.fetch(entry.itemId, ttlSeconds)
                val serverLeft = urls.expiresAt - wallAt
                entry.urls = urls
                entry.validUntil = sentAt + minOf(ttlSeconds * 1000.0, serverLeft)
                entry.after403 = after403
                entry.unplayable = false
                entry.retryAt = Double.NEGATIVE_INFINITY
            } catch (e: CancellationException) {
                changed = false
                throw e
            } catch (e: NetworkException) {
                entry.retryAt = now() + retryMs
            } catch (e: ApiException) {
                when {
                    after403 && (e.status == 401 || e.status == 403) -> {
                        // The new URLs were refused too: like a 401 on the API.
                        markUnplayable(entry)
                        onRejected()
                    }
                    // Not ready or purged, unknown or not allowed (a 401 already signed the session out).
                    e.status == 409 || e.status == 404 || e.status == 403 || e.status == 401 -> markUnplayable(entry)
                    else -> entry.retryAt = now() + retryMs
                }
                if (entry.urls != null && now() >= entry.validUntil) entry.urls = null
            } finally {
                if (entry.job === coroutineContext[Job]) entry.job = null
                if (changed) onChange?.invoke()
            }
        }
        if (job.isActive) entry.job = job
    }

    private fun markUnplayable(entry: Entry) {
        entry.urls = null
        entry.unplayable = true
        entry.retryAt = now() + unplayableRetryMs
    }

    private fun prune() {
        if (entries.size <= maxItems) return
        val t = now()
        entries.entries.removeAll { (_, e) -> e.job == null && (e.urls == null || t >= e.validUntil) && entries.size > maxItems }
        while (entries.size > maxItems) {
            val oldest = entries.entries.filter { it.value.job == null }.minByOrNull { it.value.lastUsed } ?: break
            entries.remove(oldest.key)
        }
    }

    private fun key(itemId: String, version: String?) = "$itemId@${version ?: ""}"

    /** A server media URL's version and file name. */
    private class MediaRef(val version: String?, val file: String)

    /** [url] split up if it is a `/media/{id}/…` URL on [baseUrl]'s origin, else null. */
    private fun mediaRef(url: String): MediaRef? {
        if (originOf(url) == null || originOf(url) != originOf(baseUrl)) return null
        val path = pathOf(url)
        val basePath = pathOf(baseUrl).trimEnd('/')
        if (!path.startsWith("$basePath/media/")) return null
        val parts = path.substring(basePath.length + "/media/".length).split('/')
        val file = parts.lastOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        val v = parts.indexOf("v")
        val version = if (v >= 0 && v + 1 < parts.size - 1) parts[v + 1] else null
        return MediaRef(version, file)
    }
}

/** The path of an absolute URL (no query or fragment); "" when it has none. */
private fun pathOf(url: String): String {
    val scheme = url.indexOf("://")
    if (scheme < 0) return url.substringBefore('#').substringBefore('?')
    val start = url.indexOfAny(charArrayOf('/', '?', '#'), scheme + 3)
    if (start < 0 || url[start] != '/') return ""
    return url.substring(start).substringBefore('#').substringBefore('?')
}
