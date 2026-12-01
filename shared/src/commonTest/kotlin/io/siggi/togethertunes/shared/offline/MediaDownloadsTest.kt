package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.ApiError
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shared download manager (PLAN.md A10 "Shared download manager") against a fake server ([FakeMediaServer]: Range
 * answers in timed pieces, counting the bytes served) with the media store on the fake file system and a real
 * offline database: merged range requests, the order and reprioritising, resuming after a restart without fetching a
 * byte twice, `ETag` changes, gone versions, retries, `401`, and metered networks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaDownloadsTest {
    private val opened = ArrayList<OfflineStore>()

    @AfterTest
    fun closeAll() = opened.forEach { it.close() }

    private class Env(
        val files: FakeMediaFileSystem,
        val index: OfflineStore,
        val store: MediaStore,
        val server: FakeMediaServer,
        val net: FixedNetworkMonitor,
    )

    private fun env(): Env {
        val files = FakeMediaFileSystem()
        val index = OfflineStore(testDriverFactory().open(testDatabasePath())).also { opened += it }
        val store = MediaStore(files, "/data/media/a", "/cache/media/a", index)
        return Env(files, index, store, FakeMediaServer(pieceBytes = BLOCK), FixedNetworkMonitor())
    }

    private fun TestScope.manager(e: Env, maxParallel: Int = 3, events: MutableList<DownloadEvent>? = null, playing: Long = PLAYING): MediaDownloads {
        val d: CoroutineDispatcher = StandardTestDispatcher(testScheduler)
        val m = MediaDownloads(
            store = e.store,
            index = e.index,
            source = e.server,
            network = e.net,
            // Not the test's backgroundScope: advanceUntilIdle doesn't run background work.
            parentScope = CoroutineScope(SupervisorJob() + d),
            maxParallel = maxParallel,
            playingRequestBytes = playing,
            blockSize = BLOCK,
            control = d,
            io = d,
            nowMs = { testScheduler.currentTime },
        )
        if (events != null) backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { m.events.collect { events += it } }
        return m
    }

    private fun bytes(n: Int, seed: Int = 7) = ByteArray(n) { ((it * 31 + seed) and 0xff).toByte() }

    private fun Env.complete(ref: MediaRef): ByteArray? = store.local(ref)?.let { files.bytes(it.path) }

    @Test
    fun aFileIsFetchedWholeInOneRequestInTheBackgroundAndInPiecesWhilePlaying() = runTest {
        val e = env()
        val song = MediaRef("song", 1, "audio.m4a")
        val video = MediaRef("video", 2, "mezz.mp4")
        e.server.put(song, bytes(300_000))
        e.server.put(video, bytes(200_000, 3))
        val events = ArrayList<DownloadEvent>()
        val m = manager(e, events = events)
        m.start()
        m.enqueue(song, DownloadPriority.OFFLINE)
        m.enqueue(video, DownloadPriority.PLAYING)
        advanceUntilIdle()
        assertContentEquals(bytes(300_000), e.complete(song))
        assertContentEquals(bytes(200_000, 3), e.complete(video))
        // The offline download: one request for the whole file (the length unknown: open-ended).
        assertEquals(listOf(FakeMediaServer.Request(song, 0, null, true)), e.server.requests.filter { it.ref == song })
        // Playing: requests of at most 64 KiB each, one after the other.
        val playing = e.server.requests.filter { it.ref == video }
        assertEquals(listOf(0L, 65536L, 131072L, 196608L), playing.map { it.from })
        assertTrue(playing.all { it.to != null && it.to!! - it.from + 1 <= PLAYING && !it.background })
        assertEquals(300_000, e.server.servedBytes(song))
        assertEquals(200_000, e.server.servedBytes(video))
        assertEquals(setOf(song, video), events.filterIsInstance<DownloadEvent.Completed>().map { it.ref }.toSet())
        assertTrue(m.state.value.isEmpty())
        assertTrue(e.index.downloadJobs().isEmpty(), "done downloads leave the kept queue")
        assertTrue(e.index.mediaFile("song", 1, "audio.m4a")!!.complete)
        m.close()
    }

    @Test
    fun aCappedRequestEndsAtABlocksEndSoEveryBlockCompletes() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        val all = bytes(40_000)
        e.server.put(ref, all)
        val m = manager(e, playing = 10_240)
        m.start()
        m.enqueue(ref, DownloadPriority.PLAYING)
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        // The first answer (length unknown) ends mid-block; the next asks only for that block's missing bytes and
        // ends at a block's end.
        assertEquals(
            listOf(0L to 10_239L, 10_240L to 2L * BLOCK - 1, 2L * BLOCK to 39_999L),
            e.server.requests.map { it.from to minOf(it.to!!, 39_999L) },
        )
        assertEquals(40_000, e.server.servedBytes(ref), "no byte fetched twice")
        m.close()
    }

    @Test
    fun onlyTheMissingBlocksAreAskedForWithContiguousOnesMerged() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        val all = bytes(10 * BLOCK)
        e.server.put(ref, all)
        // Blocks 0, 3, 4 and 9 are there already (an earlier download).
        val partial = e.store.openPartial(ref, all.size.toLong(), "\"e1\"", BLOCK)
        for (b in listOf(0, 3, 4, 9)) partial.write(b.toLong() * BLOCK, all, b * BLOCK, BLOCK)
        partial.close()
        val m = manager(e)
        m.start()
        m.enqueue(ref, DownloadPriority.PRECACHE)
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        assertEquals(
            listOf(1L * BLOCK to 3L * BLOCK - 1, 5L * BLOCK to 9L * BLOCK - 1),
            e.server.requests.map { it.from to it.to },
        )
        assertEquals(6L * BLOCK, e.server.servedBytes(ref), "no byte fetched twice")
        m.close()
    }

    @Test
    fun aDownloadStartsAtItsPositionThenTakesTheRestAndTheStart() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        val all = bytes(8 * BLOCK)
        e.server.put(ref, all)
        val m = manager(e)
        m.start()
        m.enqueue(ref, DownloadPriority.PRECACHE, from = 5L * BLOCK)
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        assertEquals(listOf(5L * BLOCK to null, 0L to 5L * BLOCK - 1), e.server.requests.map { it.from to it.to })
        assertEquals(all.size.toLong(), e.server.servedBytes(ref))
        m.close()
    }

    @Test
    fun aStartPastTheEndStartsFromTheBeginning() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        e.server.put(ref, bytes(3 * BLOCK))
        val m = manager(e)
        m.start()
        m.enqueue(ref, DownloadPriority.PRECACHE, from = 100L * BLOCK)
        advanceUntilIdle()
        assertContentEquals(bytes(3 * BLOCK), e.complete(ref))
        assertEquals(listOf(100L * BLOCK, 0L), e.server.requests.map { it.from })
        m.close()
    }

    @Test
    fun aDownloadResumesAfterARestartFromItsMapWithoutFetchingAByteTwice() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        val all = bytes(40 * BLOCK)
        e.server.put(ref, all)
        val first = manager(e)
        first.start()
        first.enqueue(ref, DownloadPriority.OFFLINE, from = 0)
        advanceTimeBy(200)
        runCurrent()
        val before = e.server.servedBytes(ref)
        assertTrue(before in 1 until all.size, "partway: $before")
        assertEquals(DownloadPhase.RUNNING, first.state.value[ref]?.phase)
        first.close() // the app ends: the map is saved, the queue kept
        advanceUntilIdle()
        assertEquals(listOf(StoredDownload("song", 1, "audio.m4a", "offline", 0)), e.index.downloadJobs())
        assertNull(e.complete(ref))

        val second = manager(e)
        second.start()
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        assertEquals(all.size.toLong(), e.server.servedBytes(ref), "each byte served once over both runs")
        val resumed = e.server.requests[1]
        assertEquals(before, resumed.from, "the second run asks for the missing blocks only")
        assertTrue(e.index.downloadJobs().isEmpty())
        second.close()
    }

    @Test
    fun aPlayingDownloadKeptOverARestartComesBackAsAPreCache() = runTest {
        val e = env()
        e.index.putDownloadJob(StoredDownload("song", 1, "audio.m4a", "playing", 0))
        e.index.putDownloadJob(StoredDownload("bad/id", 1, "audio.m4a", "offline", 0))
        e.net.set(NetworkState(online = false))
        val m = manager(e)
        m.start()
        advanceUntilIdle()
        val st = m.state.value.values.single()
        assertEquals(MediaRef("song", 1, "audio.m4a"), st.ref)
        assertEquals(DownloadPriority.PRECACHE, st.priority)
        assertEquals(DownloadPhase.WAITING_FOR_NETWORK, st.phase)
        assertEquals(1, e.index.downloadJobs().size, "a row that isn't a file is dropped")
        m.close()
    }

    @Test
    fun anotherEtagStartsTheFileOver() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        val old = bytes(6 * BLOCK, 1)
        val partial = e.store.openPartial(ref, old.size.toLong(), "\"old\"", BLOCK)
        partial.write(0, old, 0, 2 * BLOCK)
        partial.close()
        val now = bytes(6 * BLOCK, 2)
        e.server.put(ref, now, "\"new\"")
        val m = manager(e)
        m.start()
        m.enqueue(ref, DownloadPriority.PRECACHE)
        advanceUntilIdle()
        assertContentEquals(now, e.complete(ref), "no block of the old file is mixed in")
        assertEquals(listOf(2L * BLOCK, 0L), e.server.requests.map { it.from })
        m.close()
    }

    @Test
    fun aGoneVersionMovesToTheCurrentOneOrStopsWhenPurged() = runTest {
        val e = env()
        val events = ArrayList<DownloadEvent>()
        val old = MediaRef("song", 1, "audio.m4a")
        val current = MediaRef("song", 3, "audio.m4a")
        val purged = MediaRef("gone", 2, "audio.m4a")
        // A partial file of the old version is there (an earlier run).
        val p = e.store.openPartial(old, 4L * BLOCK, "\"e1\"", BLOCK)
        p.write(0, bytes(4 * BLOCK), 0, BLOCK)
        p.close()
        e.server.put(current, bytes(4 * BLOCK, 9))
        e.server.versions["song"] = FakeMediaServer.ready(3)
        e.server.versions["gone"] = FakeMediaServer.purged(2)
        val m = manager(e, events = events)
        m.start()
        m.enqueue(old, DownloadPriority.OFFLINE)
        m.enqueue(purged, DownloadPriority.OFFLINE)
        advanceUntilIdle()
        assertContentEquals(bytes(4 * BLOCK, 9), e.complete(current))
        assertNull(e.store.savedPartial(old), "the old version's partial file and map are dropped")
        assertTrue(e.files.under("/cache/media/a/song/1").none { it.endsWith(".part") || it.endsWith(".map") })
        assertTrue(DownloadEvent.Moved(old, current) in events)
        assertEquals(DownloadPhase.GONE, m.state.value[purged]?.phase)
        assertTrue(events.any { it is DownloadEvent.Failed && it.ref == purged && it.phase == DownloadPhase.GONE })
        assertEquals(1, e.server.requests.count { it.ref == old }, "a gone version is never retried")
        assertEquals(1, e.server.requests.count { it.ref == purged })
        assertTrue(e.index.downloadJobs().isEmpty())
        // Asked for again: it starts over.
        e.server.put(purged, bytes(BLOCK))
        m.enqueue(purged, DownloadPriority.OFFLINE)
        advanceUntilIdle()
        assertNotNull(e.complete(purged))
        m.close()
    }

    @Test
    fun aCompleteOldVersionIsNeverTouched() = runTest {
        val e = env()
        val old = MediaRef("song", 1, "audio.m4a")
        val p = e.store.openPartial(old, BLOCK.toLong(), null, BLOCK)
        p.write(0, bytes(BLOCK))
        e.store.completePartial(old, p)
        val m = manager(e)
        m.start()
        val events = ArrayList<DownloadEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { m.events.collect { events += it } }
        m.enqueue(old, DownloadPriority.OFFLINE)
        advanceUntilIdle()
        assertTrue(e.server.requests.isEmpty(), "a complete copy needs no request")
        assertEquals(old, (events.single() as DownloadEvent.Completed).ref)
        assertNotNull(e.complete(old))
        m.close()
    }

    @Test
    fun failuresAreRetriedWithAGrowingPauseAndAtOnceWhenTheNetworkChanges() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        e.server.put(ref, bytes(4 * BLOCK))
        e.server.failures += NetworkException()
        e.server.failures += ApiException.of(503, null, null, "Service Unavailable")
        e.server.failures += ApiException.of(500, null, null, "Internal Server Error")
        val m = manager(e)
        m.start()
        m.enqueue(ref, DownloadPriority.PRECACHE)
        runCurrent()
        advanceTimeBy(15)
        runCurrent()
        assertEquals(DownloadPhase.RETRYING, m.state.value[ref]?.phase)
        val t0 = testScheduler.currentTime
        advanceTimeBy(1000)
        runCurrent()
        advanceTimeBy(15)
        runCurrent()
        assertEquals(2, e.server.requests.size, "the second try after 1 s")
        // The next pause is 2 s, but a network change retries at once.
        m.networkChanged()
        runCurrent()
        advanceTimeBy(15)
        runCurrent()
        assertEquals(3, e.server.requests.size)
        assertTrue(testScheduler.currentTime - t0 < 2000)
        advanceUntilIdle()
        assertNotNull(e.complete(ref))
        assertEquals(1000, MediaDownloads.backoffMs(1))
        assertEquals(2000, MediaDownloads.backoffMs(2))
        assertEquals(MediaDownloads.MAX_BACKOFF_MS, MediaDownloads.backoffMs(30))
        m.close()
    }

    @Test
    fun aCutOffAnswerKeepsItsBlocksAndTheRestIsFetchedAfter() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        val all = bytes(10 * BLOCK)
        e.server.put(ref, all)
        e.server.cutAfter = 3L * BLOCK
        val m = manager(e)
        m.start()
        m.enqueue(ref, DownloadPriority.PRECACHE)
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        assertEquals(listOf(0L, 3L * BLOCK), e.server.requests.map { it.from })
        assertEquals(all.size.toLong(), e.server.servedBytes(ref))
        m.close()
    }

    @Test
    fun refusalsFailForGoodAndA401WaitsForSigningIn() = runTest {
        val e = env()
        val events = ArrayList<DownloadEvent>()
        val forbidden = MediaRef("f", 1, "audio.m4a")
        val auth = MediaRef("a", 1, "audio.m4a")
        e.server.put(forbidden, bytes(BLOCK))
        e.server.put(auth, bytes(BLOCK))
        val m = manager(e, maxParallel = 1, events = events)
        m.start()
        e.server.failures += ApiException.of(403, ApiError("forbidden", "You don't have access to this item."), null)
        m.enqueue(forbidden, DownloadPriority.PRECACHE)
        advanceUntilIdle()
        assertEquals(DownloadPhase.FAILED, m.state.value[forbidden]?.phase)
        assertEquals("You don't have access to this item.", m.state.value[forbidden]?.error)
        assertEquals(1, e.server.requests.size)
        e.server.failures += ApiException.of(401, ApiError("not_authenticated", "Sign in again."), null)
        m.enqueue(auth, DownloadPriority.PRECACHE)
        advanceUntilIdle()
        assertEquals(DownloadPhase.SIGNED_OUT, m.state.value[auth]?.phase)
        advanceTimeBy(600_000)
        assertEquals(2, e.server.requests.size, "nothing is retried while signed out")
        m.signedIn()
        advanceUntilIdle()
        assertNotNull(e.complete(auth))
        assertTrue(events.any { it is DownloadEvent.Failed && it.ref == forbidden })
        m.close()
    }

    @Test
    fun aHigherPriorityTakesTheSlotAndTheStoppedDownloadGoesOnFromItsBlocks() = runTest {
        val e = env()
        val offline = MediaRef("off", 1, "audio.m4a")
        val playing = MediaRef("play", 1, "audio.m4a")
        val big = bytes(30 * BLOCK)
        e.server.put(offline, big)
        e.server.put(playing, bytes(3 * BLOCK, 5))
        val m = manager(e, maxParallel = 1)
        m.start()
        m.enqueue(offline, DownloadPriority.OFFLINE)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(DownloadPhase.RUNNING, m.state.value[offline]?.phase)
        m.enqueue(playing, DownloadPriority.PLAYING)
        runCurrent()
        assertEquals(DownloadPhase.QUEUED, m.state.value[offline]?.phase, "stopped for the playing file")
        advanceUntilIdle()
        assertContentEquals(bytes(3 * BLOCK, 5), e.complete(playing))
        assertContentEquals(big, e.complete(offline))
        val order = e.server.requests.map { it.ref }
        assertEquals(listOf(offline, playing, offline), order)
        assertEquals(big.size.toLong(), e.server.servedBytes(offline), "the stopped download's blocks were kept")
        m.close()
    }

    @Test
    fun aRunningDownloadIsReprioritisedAtTheNextPiece() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        val all = bytes(20 * BLOCK)
        e.server.put(ref, all)
        val m = manager(e)
        m.start()
        m.enqueue(ref, DownloadPriority.OFFLINE)
        advanceTimeBy(45)
        runCurrent()
        // It starts playing: the whole-file request stops, and the rest comes in playing-sized requests.
        m.setPriority(ref, DownloadPriority.PLAYING)
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        val r = e.server.requests
        assertEquals(null, r[0].to)
        assertTrue(r.drop(1).all { it.to != null && it.to!! - it.from + 1 <= PLAYING && !it.background }, "$r")
        assertEquals(all.size.toLong(), e.server.servedBytes(ref))
        m.close()
    }

    @Test
    fun aBackgroundSessionsLimitSplitsTheRequests() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        e.server.put(ref, bytes(10 * BLOCK))
        e.server.backgroundLimit = 4L * BLOCK
        val m = manager(e)
        m.start()
        m.enqueue(ref, DownloadPriority.OFFLINE)
        advanceUntilIdle()
        assertNotNull(e.complete(ref))
        assertEquals(listOf(0L, 4L * BLOCK, 8L * BLOCK), e.server.requests.map { it.from })
        assertTrue(e.server.requests.all { it.background })
        m.close()
    }

    @Test
    fun offlineDownloadsWaitForAnUnmeteredNetworkUnlessMobileDataIsAllowed() = runTest {
        val e = env()
        val offline = MediaRef("off", 1, "audio.m4a")
        val precache = MediaRef("pre", 1, "audio.m4a")
        e.server.put(offline, bytes(2 * BLOCK))
        e.server.put(precache, bytes(2 * BLOCK))
        e.net.set(NetworkState(online = true, metered = true))
        val m = manager(e)
        m.start()
        m.enqueue(offline, DownloadPriority.OFFLINE)
        m.enqueue(precache, DownloadPriority.PRECACHE)
        advanceUntilIdle()
        assertNotNull(e.complete(precache), "a pre-cache runs on mobile data")
        assertEquals(DownloadPhase.WAITING_FOR_UNMETERED, m.state.value[offline]?.phase)
        assertEquals(0, m.backgroundCount.value)
        assertTrue(e.server.requests.none { it.ref == offline })
        // "Download on mobile data" on.
        e.index.cacheSettings = e.index.cacheSettings.copy(downloadOnMobileData = true)
        m.settingsChanged()
        advanceUntilIdle()
        assertNotNull(e.complete(offline))
        // Off again, and a download that runs on Wi-Fi stops when the network turns metered.
        e.index.cacheSettings = e.index.cacheSettings.copy(downloadOnMobileData = false)
        m.settingsChanged()
        val big = MediaRef("big", 1, "audio.m4a")
        e.server.put(big, bytes(30 * BLOCK))
        e.net.set(NetworkState(online = true, metered = false))
        m.enqueue(big, DownloadPriority.OFFLINE)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, m.backgroundCount.value)
        assertEquals(DownloadPhase.RUNNING, m.state.value[big]?.phase)
        e.net.set(NetworkState(online = true, metered = true))
        runCurrent()
        assertEquals(DownloadPhase.WAITING_FOR_UNMETERED, m.state.value[big]?.phase)
        val served = e.server.servedBytes(big)
        advanceTimeBy(10_000)
        assertEquals(served, e.server.servedBytes(big))
        e.net.set(NetworkState(online = false))
        runCurrent()
        assertEquals(DownloadPhase.WAITING_FOR_NETWORK, m.state.value[big]?.phase)
        e.net.set(NetworkState())
        advanceUntilIdle()
        assertNotNull(e.complete(big))
        assertEquals(30L * BLOCK, e.server.servedBytes(big))
        m.close()
    }

    @Test
    fun aFewRunAtATimeInTheOrderAskedFor() = runTest {
        val e = env()
        val refs = (1..5).map { MediaRef("i$it", 1, "audio.m4a") }
        for (r in refs) e.server.put(r, bytes(4 * BLOCK))
        val m = manager(e, maxParallel = 2)
        m.start()
        for (r in refs) m.enqueue(r, DownloadPriority.PRECACHE)
        runCurrent()
        assertEquals(2, m.state.value.values.count { it.phase == DownloadPhase.RUNNING })
        assertEquals(setOf(refs[0], refs[1]), m.state.value.values.filter { it.phase == DownloadPhase.RUNNING }.map { it.ref }.toSet())
        assertEquals(refs.map { "pre${it.itemId}" }.size, e.index.downloadJobs().size)
        m.cancel(refs[4])
        advanceUntilIdle()
        for (r in refs.take(4)) assertNotNull(e.complete(r))
        assertNull(e.complete(refs[4]), "cancelled")
        assertTrue(e.server.requests.none { it.ref == refs[4] })
        m.close()
    }

    private companion object {
        const val BLOCK = 16 * 1024
        const val PLAYING = 64L * 1024
    }
}
