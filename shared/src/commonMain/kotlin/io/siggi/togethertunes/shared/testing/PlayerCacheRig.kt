package io.siggi.togethertunes.shared.testing

import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.MediaResponse
import io.siggi.togethertunes.shared.api.model.ItemKind
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.listen.mediaUrls
import io.siggi.togethertunes.shared.offline.FixedNetworkMonitor
import io.siggi.togethertunes.shared.offline.ItemVersion
import io.siggi.togethertunes.shared.offline.MediaDownloadSource
import io.siggi.togethertunes.shared.offline.MediaDownloads
import io.siggi.togethertunes.shared.offline.MediaRef
import io.siggi.togethertunes.shared.offline.MediaStore
import io.siggi.togethertunes.shared.offline.OfflineDatabases
import io.siggi.togethertunes.shared.offline.OfflineDriverFactory
import io.siggi.togethertunes.shared.offline.ServerMediaDownloadSource
import io.siggi.togethertunes.shared.offline.platformMediaFileSystem
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.time.monotonicNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A range cache of its own over a server, for the players' "play while downloading" tests on every platform (PLAN.md
 * A10; Swift's XCTest, Android's instrumented tests and the desktop tests use the same one): its own offline database
 * and media store under [dir], the server's files with the bearer [token], and a count of the bytes the server
 * served per file, so a test can check that each byte was fetched once.
 *
 * Not used by the app itself.
 */
class PlayerCacheRig(
    private val dir: String,
    val baseUrl: String,
    token: String,
    drivers: OfflineDriverFactory,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val api = ApiClient(baseUrl, BearerTokenSource { token })
    private val databases = OfflineDatabases("$dir/db", drivers)
    private val index = databases.open("rig", "rig")
    private val store = MediaStore(platformMediaFileSystem(), "$dir/pinned", "$dir/cache", index)
    private val counting = CountingSource(ServerMediaDownloadSource(api, index))

    /** The rig's download manager, started. */
    val downloads: MediaDownloads = MediaDownloads(store, index, counting, FixedNetworkMonitor(), scope).also { it.start() }

    /** The ref of [fileName] of version [mediaVersion] of [itemId]. */
    fun ref(itemId: String, mediaVersion: Int, fileName: String): MediaRef = MediaRef(itemId, mediaVersion, fileName)

    /** [ref] read through [downloads]. */
    fun source(ref: MediaRef, hasVideo: Boolean = false): MediaSource.Cached = MediaSource.Cached(ref, downloads, hasVideo)

    /** The absolute URL of [ref] on the server (with the bearer header it streams; without, it's refused). */
    fun url(ref: MediaRef): String = api.absoluteUrl(ServerMediaDownloadSource.mediaPath(ref))

    /** A signed URL of [ref] (for players that can't send headers). */
    @Throws(Exception::class)
    suspend fun signedUrl(ref: MediaRef): String {
        val urls = api.mediaUrls(ref.itemId)
        val path = urls.files[ref.fileName] ?: throw IllegalStateException("no ${ref.fileName}") // not-ui
        return api.absoluteUrl(path)
    }

    /** The first ready item of the library of [kind] (`audio` / `video`), as [fileName]'s ref. */
    @Throws(Exception::class)
    suspend fun firstReady(kind: String = ItemKind.AUDIO, fileName: String = "audio.m4a"): MediaRef {
        val item = api.items("/api/library", LibraryEntry.serializer(), 200).toList()
            .map { it.item }
            .first { it.status == ItemStatus.READY && it.kind == kind && it.mediaVersion > 0 }
        return MediaRef(item.id, item.mediaVersion, fileName)
    }

    /** Where [ref]'s complete copy is, null while it isn't complete. */
    @Throws(Exception::class)
    suspend fun completePath(ref: MediaRef): String? = withContext(downloads.storeDispatcher) { store.local(ref)?.path }

    /** Waits up to [timeoutMs] for [ref]'s copy to be complete; its path, or null. */
    @Throws(Exception::class)
    suspend fun awaitComplete(ref: MediaRef, timeoutMs: Long): String? {
        val end = monotonicNanos() / 1_000_000 + timeoutMs
        while (true) {
            completePath(ref)?.let { return it }
            if (monotonicNanos() / 1_000_000 >= end) return null
            delay(50)
        }
    }

    /** The bytes the server served for [ref] (in answers to the downloads' requests). */
    @Throws(Exception::class)
    suspend fun bytesServed(ref: MediaRef): Long = counting.served(ref).sumOf { it.second - it.first }

    /** The bytes of [ref] the server served more than once. */
    @Throws(Exception::class)
    suspend fun bytesServedTwice(ref: MediaRef): Long {
        val ranges = counting.served(ref).sortedBy { it.first }
        var twice = 0L
        var reach = 0L
        for ((from, to) in ranges) {
            if (from < reach) twice += minOf(to, reach) - from
            reach = maxOf(reach, to)
        }
        return twice
    }

    /** The requests the downloads made for [ref]. */
    @Throws(Exception::class)
    suspend fun requests(ref: MediaRef): Int = counting.requests(ref)

    /** The length of [ref]'s complete copy, or -1. */
    @Throws(Exception::class)
    suspend fun completeLength(ref: MediaRef): Long = withContext(downloads.storeDispatcher) { store.local(ref)?.size ?: -1 }

    override fun close() {
        downloads.close()
        scope.cancel()
        try {
            index.close()
        } catch (_: Exception) {
            // Already closed.
        }
        api.close()
    }

    /** Counts what the server sends for each file: the byte ranges of the answers' bodies as they are read. */
    private class CountingSource(private val inner: MediaDownloadSource) : MediaDownloadSource {
        private val lock = Mutex()
        private val ranges = HashMap<MediaRef, MutableList<Pair<Long, Long>>>()
        private val counts = HashMap<MediaRef, Int>()

        suspend fun served(ref: MediaRef): List<Pair<Long, Long>> = lock.withLock { ranges[ref]?.toList() ?: emptyList() }

        suspend fun requests(ref: MediaRef): Int = lock.withLock { counts[ref] ?: 0 }

        override fun requestLimit(background: Boolean): Long? = inner.requestLimit(background)

        override suspend fun currentVersion(itemId: String): ItemVersion? = inner.currentVersion(itemId)

        override suspend fun <R> fetch(ref: MediaRef, from: Long, to: Long?, background: Boolean, handle: suspend (MediaResponse) -> R): R {
            lock.withLock { counts[ref] = (counts[ref] ?: 0) + 1 }
            return inner.fetch(ref, from, to, background) { response ->
                // The body starts where Content-Range says (the server may answer from elsewhere).
                var pos = response.header("Content-Range")?.let { Regex("""bytes (\d+)-""").find(it)?.groupValues?.get(1)?.toLongOrNull() }
                    ?: if (response.status == 200) 0L else from
                handle(object : MediaResponse {
                    override val status: Int get() = response.status

                    override fun header(name: String): String? = response.header(name)

                    override suspend fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                        val n = response.read(buffer, offset, count)
                        if (n > 0 && response.status in 200..299) {
                            val start = pos
                            pos += n
                            lock.withLock { ranges.getOrPut(ref) { ArrayList() } += start to pos }
                        }
                        return n
                    }
                })
            }
        }
    }
}
