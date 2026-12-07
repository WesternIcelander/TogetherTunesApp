package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Play while downloading (PLAN.md A10): the range reader ([MediaReader] from [MediaDownloads.openReader]) against a
 * fake server ([FakeMediaServer]: Range answers in timed pieces, counting the bytes served) with the media store on
 * the fake file system: what the player asks for first is fetched first (the moov, then the position), seeks,
 * two readers, a restart, bytes handed over as they arrive, cancellation, the timeout and the offline fail-fast, and
 * eviction around the file being read. In every case no byte is fetched twice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaReaderTest {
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

    private fun env(pieceBytes: Int = BLOCK, pieceDelayMs: Long = 10): Env {
        val files = FakeMediaFileSystem()
        val index = OfflineStore(testDriverFactory().open(testDatabasePath())).also { opened += it }
        val store = MediaStore(files, "/data/media/a", "/cache/media/a", index)
        return Env(files, index, store, FakeMediaServer(pieceBytes, pieceDelayMs), FixedNetworkMonitor())
    }

    private fun TestScope.manager(e: Env): MediaDownloads {
        val d: CoroutineDispatcher = StandardTestDispatcher(testScheduler)
        return MediaDownloads(
            store = e.store,
            index = e.index,
            source = e.server,
            network = e.net,
            parentScope = CoroutineScope(SupervisorJob() + d),
            playingRequestBytes = PLAYING,
            blockSize = BLOCK,
            control = d,
            io = d,
            nowMs = { testScheduler.currentTime },
            readAheadBytes = READ_AHEAD,
            readTimeoutMs = TIMEOUT,
        ).also { it.start() }
    }

    private fun bytes(n: Int, seed: Int = 7) = ByteArray(n) { ((it * 31 + seed) and 0xff).toByte() }

    private fun ByteArray.slice(from: Long, n: Int) = copyOfRange(from.toInt(), from.toInt() + n)

    /** Reads [n] bytes at [offset] as a player does: read after read until they are all there. */
    private suspend fun MediaReader.readFully(offset: Long, n: Int): ByteArray {
        val out = ByteArray(n)
        var done = 0
        while (done < n) {
            val k = read(offset + done, out, done, n - done)
            if (k < 0) break
            done += k
        }
        assertEquals(n, done, "read to the end")
        return out
    }

    private fun Env.complete(ref: MediaRef): ByteArray? = store.local(ref)?.let { files.bytes(it.path) }

    @Test
    fun aMidSongJoinFetchesTheMoovAndThenThePositionNotTheStartOfTheFile() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        val all = bytes(64 * BLOCK)
        e.server.put(ref, all)
        val m = manager(e)
        val r = m.openReader(ref)
        assertEquals("audio/mp4", r.contentType)
        // The moov at the front (`+faststart`), then the room's position in the mdat.
        assertContentEquals(all.slice(0, 2000), r.readFully(0, 2000))
        assertEquals(all.size.toLong(), r.length())
        val position = 40L * BLOCK + 100
        assertContentEquals(all.slice(position, 8000), r.readFully(position, 8000))
        assertEquals(listOf(0L, position), e.server.requests.take(2).map { it.from })
        assertTrue(e.server.requests.take(2).all { it.to != null && it.to!! - it.from < PLAYING + BLOCK }, "urgent requests are playing-sized (to a block's end)")
        assertTrue(e.server.servedBytes(ref) < 16L * BLOCK, "the start of the mdat wasn't fetched before the position")
        // Then the rest in the background: from the position to the end, then the start, until the file is complete.
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        val later = e.server.requests.drop(2).map { it.from }
        val wrap = later.indexOfFirst { it < position }
        assertTrue(wrap > 0 && later.take(wrap).all { it > position } && later.drop(wrap).all { it < position }, "position → end, then start: $later")
        assertEquals(all.size.toLong(), e.server.servedBytes(ref), "no byte fetched twice")
        r.close()
        m.close()
    }

    @Test
    fun aMoovAtTheEndIsFetchedFirstBecauseThePlayerAsksForItFirst() = runTest {
        val e = env()
        val ref = MediaRef("upload", 1, "original.mp4")
        val all = bytes(32 * BLOCK + 500)
        e.server.put(ref, all)
        val m = manager(e)
        val r = m.openReader(ref)
        val moov = all.size - 3000L
        assertContentEquals(all.slice(moov, 3000), r.readFully(moov, 3000))
        assertEquals(moov, e.server.requests.first().from)
        assertContentEquals(all.slice(0, 5000), r.readFully(0, 5000))
        assertEquals(0L, e.server.requests[1].from)
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        assertEquals(all.size.toLong(), e.server.servedBytes(ref), "no byte fetched twice")
        r.close()
        m.close()
    }

    @Test
    fun aRequestThatCompletesNoBlockIsNoFailure() = runTest {
        // A moov at the end that lies inside the last block: its request writes bytes but completes no block (the start
        // of that block isn't here yet). That isn't an answer "that brought nothing new": the next read goes on at
        // once instead of after a retry pause (seen with mpv as a 1 s stall on the first seek).
        val e = env()
        val ref = MediaRef("upload", 2, "original.m4a")
        val all = bytes(32 * BLOCK + 5000)
        e.server.put(ref, all)
        val m = manager(e)
        val r = m.openReader(ref)
        assertContentEquals(all.slice(0, 8192), r.readFully(0, 8192))
        val moov = all.size - 3000L
        assertContentEquals(all.slice(moov, 3000), r.readFully(moov, 3000))
        val t0 = testScheduler.currentTime
        assertContentEquals(all.slice(10L * BLOCK, 4000), r.readFully(10L * BLOCK, 4000))
        assertTrue(testScheduler.currentTime - t0 < 300, "waited ${testScheduler.currentTime - t0} ms")
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        assertEquals(all.size.toLong(), e.server.servedBytes(ref), "no byte fetched twice")
        r.close()
        m.close()
    }

    @Test
    fun seeksBackwardsAndForwardsMoveTheReadAheadAndKeepWhatWasFetched() = runTest {
        val e = env()
        val ref = MediaRef("video", 3, "mezz.mp4")
        val all = bytes(80 * BLOCK)
        e.server.put(ref, all)
        val m = manager(e)
        val r = m.openReader(ref)
        for (at in listOf(0L, 30L * BLOCK + 7, 10L * BLOCK, 60L * BLOCK - 5, 31L * BLOCK)) {
            assertContentEquals(all.slice(at, 10_000), r.readFully(at, 10_000), "at $at")
        }
        // A seek forward asked for its position at once (not after streaming the bytes before it).
        assertTrue(e.server.requests.any { it.from == 30L * BLOCK + 7 })
        assertTrue(e.server.requests.any { it.from == 60L * BLOCK - 5 })
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        assertEquals(all.size.toLong(), e.server.servedBytes(ref), "no byte fetched twice")
        // Read again after it's complete: from the local copy, nothing asked.
        val asked = e.server.requests.size
        assertContentEquals(all.slice(5L * BLOCK, 3000), r.readFully(5L * BLOCK, 3000))
        assertEquals(asked, e.server.requests.size)
        r.close()
        m.close()
    }

    @Test
    fun twoReadersOfOneFileShareItsDownload() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        val all = bytes(48 * BLOCK)
        e.server.put(ref, all)
        val m = manager(e)
        val a = m.openReader(ref)
        val b = m.openReader(ref)
        val first = async { a.readFully(0, 20_000) }
        val second = async { b.readFully(30L * BLOCK, 20_000) }
        assertContentEquals(all.slice(0, 20_000), first.await())
        assertContentEquals(all.slice(30L * BLOCK, 20_000), second.await())
        // The same bytes through the other reader: nothing new asked for.
        val served = e.server.servedBytes(ref)
        assertContentEquals(all.slice(30L * BLOCK, 20_000), a.readFully(30L * BLOCK, 20_000))
        assertContentEquals(all.slice(0, 20_000), b.readFully(0, 20_000))
        assertEquals(served, e.server.servedBytes(ref))
        a.close()
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        assertEquals(all.size.toLong(), e.server.servedBytes(ref), "no byte fetched twice")
        b.close()
        m.close()
    }

    @Test
    fun aRestartResumesFromTheMapWithoutFetchingAByteTwice() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        val all = bytes(40 * BLOCK)
        e.server.put(ref, all)
        val first = manager(e)
        val r = first.openReader(ref)
        assertContentEquals(all.slice(0, 8 * BLOCK), r.readFully(0, 8 * BLOCK))
        // The app stops mid-download.
        first.close()
        r.close()
        advanceUntilIdle()
        val before = e.server.servedBytes(ref)
        assertTrue(before >= 8L * BLOCK && before < all.size, "stopped part way: $before")
        assertNull(e.store.local(ref), "a partly cached file isn't local")
        e.server.requests.clear()
        val second = manager(e)
        val again = second.openReader(ref)
        // What's there is read without the server.
        assertContentEquals(all.slice(0, 8 * BLOCK), again.readFully(0, 8 * BLOCK))
        assertContentEquals(all, again.readFully(0, all.size))
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        assertTrue(e.server.requests.all { it.from >= 8L * BLOCK }, "only missing blocks asked: ${e.server.requests}")
        assertEquals(all.size.toLong(), e.server.servedBytes(ref), "no byte fetched twice")
        again.close()
        second.close()
    }

    @Test
    fun aReadWaitingOnASlowBlockGetsItsBytesAsTheyArrive() = runTest {
        // 1 KiB pieces, 100 ms apart: a 16 KiB block takes 1.7 s.
        val e = env(pieceBytes = 1024, pieceDelayMs = 100)
        val ref = MediaRef("song", 1, "audio.m4a")
        val all = bytes(8 * BLOCK)
        e.server.put(ref, all)
        val m = manager(e)
        val r = m.openReader(ref)
        val start = testScheduler.currentTime
        val buffer = ByteArray(4096)
        val n = r.read(0, buffer)
        val waited = testScheduler.currentTime - start
        assertTrue(n in 1..1024, "the first piece: $n")
        assertContentEquals(all.slice(0, n), buffer.copyOf(n))
        assertTrue(waited <= 300, "handed over as it arrived, not after the block: $waited ms")
        assertEquals(0L, m.state.value.getValue(ref).presentBytes, "block 0 isn't complete yet")
        // The next read goes on from there, also before the block is complete.
        val more = r.read(n.toLong(), buffer)
        assertTrue(more in 1..1024)
        assertContentEquals(all.slice(n.toLong(), more), buffer.copyOf(more))
        r.close()
        m.close()
    }

    @Test
    fun cancellingEndsTheWaitingReadsAndTheirUrgency() = runTest {
        val e = env(pieceBytes = 1024, pieceDelayMs = 100)
        val ref = MediaRef("video", 2, "mezz.mp4")
        val all = bytes(64 * BLOCK)
        e.server.put(ref, all)
        val m = manager(e)
        val r = m.openReader(ref)
        val waiting = async { runCatching { r.read(50L * BLOCK, ByteArray(1000)) } }
        advanceTimeBy(50)
        runCurrent()
        assertTrue(m.state.value.getValue(ref).urgent, "a waiting read is urgent")
        // A seek away (ExoPlayer's close(), mpv's cancel_fn, the resource loader's didCancel).
        r.cancel()
        advanceTimeBy(10)
        runCurrent()
        assertTrue(waiting.await().exceptionOrNull() is MediaReadCancelledException)
        assertEquals(false, m.state.value.getValue(ref).urgent, "back to background order")
        assertEquals(DownloadPriority.PRECACHE, m.state.value.getValue(ref).priority)
        // The reader still works after a cancel.
        assertContentEquals(all.slice(0, 500), r.readFully(0, 500))
        // A read whose coroutine is cancelled lets its urgency go too.
        r.close()
        advanceTimeBy(10)
        runCurrent()
        val other = m.openReader(ref)
        val job = async { other.read(40L * BLOCK, ByteArray(10)) }
        advanceTimeBy(50)
        runCurrent()
        assertTrue(m.state.value.getValue(ref).urgent)
        job.cancel()
        advanceTimeBy(10)
        runCurrent()
        // Its read-ahead from the read at 0 is long there; nothing waits.
        assertEquals(false, m.state.value.getValue(ref).urgent)
        // A closed reader's reads fail at once.
        other.close()
        advanceTimeBy(10)
        runCurrent()
        assertFailsWith<MediaReadCancelledException> { other.read(0, ByteArray(10)) }
        m.close()
    }

    @Test
    fun aWaitingReadFailsAfterTheTimeoutAndAtOnceWhenOfflineOrFailedForGood() = runTest {
        val e = env()
        val ref = MediaRef("song", 1, "audio.m4a")
        val all = bytes(8 * BLOCK)
        e.server.put(ref, all)
        val m = manager(e)
        val r = m.openReader(ref)
        // The server is busy: retried with a growing pause, but the read gives up after the timeout.
        repeat(20) { e.server.failures.addLast(ApiException.of(503, null, null, "busy")) }
        var start = testScheduler.currentTime
        val timedOut = assertFailsWith<MediaReadException> { r.read(0, ByteArray(10)) }
        assertEquals(MediaDownloads.TIMEOUT_MESSAGE, timedOut.message)
        assertEquals(TIMEOUT, testScheduler.currentTime - start)
        e.server.failures.clear()

        // Offline: at once.
        e.net.set(NetworkState(online = false))
        runCurrent()
        start = testScheduler.currentTime
        val offline = assertFailsWith<MediaReadException> { r.read(BLOCK.toLong(), ByteArray(10)) }
        assertEquals(MediaDownloads.OFFLINE_MESSAGE, offline.message)
        assertEquals(start, testScheduler.currentTime)

        // Going offline while a read waits ends it at once too.
        e.net.set(NetworkState())
        e.server.pieceDelayMs = 1000
        val waiting = async { runCatching { r.read(4L * BLOCK, ByteArray(10)) } }
        advanceTimeBy(100)
        runCurrent()
        start = testScheduler.currentTime
        e.net.set(NetworkState(online = false))
        runCurrent()
        assertEquals(MediaDownloads.OFFLINE_MESSAGE, waiting.await().exceptionOrNull()?.message)
        assertEquals(start, testScheduler.currentTime)
        r.close()
        m.close()

        // A download that fails for good (a refusal): the read fails as soon as it does.
        val e2 = env()
        e2.server.put(ref, all)
        e2.server.failures.addLast(ApiException.of(403, null, null, "Forbidden"))
        val m2 = manager(e2)
        val r2 = m2.openReader(ref)
        start = testScheduler.currentTime
        assertFailsWith<MediaReadException> { r2.read(0, ByteArray(10)) }
        assertTrue(testScheduler.currentTime - start < 100)
        // Opening it again (the player's retry) starts the download over.
        r2.close()
        val r3 = m2.openReader(ref)
        assertContentEquals(all.slice(0, 100), r3.readFully(0, 100))
        r3.close()
        m2.close()
    }

    @Test
    fun aWaitingReadRetriesAFailingServerWithinASecondNotAfterAGrowingPause() = runTest {
        // PLAN.md A12: a freshly started item whose requests failed sat out the backoff (1, 2, 4, … 60 s) while its
        // player waited, and only played after two minutes. While a reader waits, a retry comes at most 1 s later.
        val e = env()
        val ref = MediaRef("video", 4, "mezz.mp4")
        val all = bytes(16 * BLOCK)
        e.server.put(ref, all)
        repeat(4) { e.server.failures += ApiException.of(503, null, null, "Service Unavailable") }
        val m = manager(e)
        val r = m.openReader(ref)
        val t0 = testScheduler.currentTime
        assertContentEquals(all.slice(5L * BLOCK, 1000), r.readFully(5L * BLOCK, 1000))
        val took = testScheduler.currentTime - t0
        assertTrue(took < 4500, "the read took $took ms (four failures, at most 1 s apart)")
        assertEquals(5, e.server.requests.size)
        // Nobody waiting: the next failure's pause grows again as usual.
        r.close()
        advanceUntilIdle()
        assertContentEquals(all, e.complete(ref))
        m.close()
    }

    @Test
    fun theNewestWaitingReadIsFetchedFirst() = runTest {
        // A player that leaves a read waiting (AVPlayer's request to the end of the file) and asks for a seek's bytes:
        // the seek's bytes come first.
        val e = env(pieceDelayMs = 50)
        val ref = MediaRef("video", 5, "mezz.mp4")
        val all = bytes(64 * BLOCK)
        e.server.put(ref, all)
        val m = manager(e)
        val r = m.openReader(ref)
        assertContentEquals(all.slice(0, 1000), r.readFully(0, 1000))
        val old = async { r.readFully(20L * BLOCK, 1000) }
        runCurrent()
        val seek = async { r.readFully(50L * BLOCK, 1000) }
        assertContentEquals(all.slice(50L * BLOCK, 1000), seek.await())
        assertTrue(!old.isCompleted || e.server.requests.indexOfFirst { it.from == 50L * BLOCK } >= 0)
        assertContentEquals(all.slice(20L * BLOCK, 1000), old.await())
        val order = e.server.requests.map { it.from }
        assertTrue(order.indexOf(50L * BLOCK) in 0..2, "requests $order")
        r.close()
        m.close()
    }

    @Test
    fun aSeeksRequestLeadsWhileAnOlderRequestKeepsReadingFromTheStart() = runTest {
        // AVPlayer (Siggi's iPad, 2026-12-07): a request to the end of the file stays open and keeps reading (and
        // waiting) from the start while the seek's bytes are asked for in a new request, each with its own reader.
        // The seek waited until the download had filled the file up to it (5 s, a reload, starts re-aimed twice).
        val e = env(pieceBytes = 4096, pieceDelayMs = 20) // 200 KB/s: 3 MB take 16 s
        val ref = MediaRef("video", 3, "mezz.mp4")
        val all = bytes(256 * BLOCK)
        e.server.put(ref, all)
        val m = manager(e)
        val base = m.openReader(ref) // the loader's own (content information; holds the file)
        assertEquals(all.size.toLong(), base.length())
        val first = m.openReader(ref)
        var reached = 0L
        val sequential = launch {
            val buffer = ByteArray(64 * 1024)
            while (reached < all.size) {
                val n = first.read(reached, buffer)
                if (n < 0) break
                reached += n
            }
        }
        advanceTimeBy(500)
        runCurrent()
        val seek = m.openReader(ref)
        val at = 200L * BLOCK
        val start = testScheduler.currentTime
        assertContentEquals(all.slice(at, 64 * 1024), seek.readFully(at, 64 * 1024))
        val took = testScheduler.currentTime - start
        assertTrue(took < 1500, "the seek's bytes came first: $took ms")
        assertTrue(reached < at, "not after the start had been filled up to it ($reached)")
        // Its read-ahead follows it while it is the newest request.
        assertTrue(e.server.requests.any { it.from in at until at + 8 * BLOCK }, "${e.server.requests.map { it.from }}")
        seek.close()
        sequential.cancel()
        first.close()
        base.close()
        m.close()
    }

    @Test
    fun aGoneVersionEndsItsReads() = runTest {
        val e = env()
        val old = MediaRef("song", 1, "audio.m4a")
        e.server.put(MediaRef("song", 2, "audio.m4a"), bytes(4 * BLOCK))
        e.server.versions["song"] = FakeMediaServer.ready(2)
        val m = manager(e)
        val r = m.openReader(old)
        val failed = assertFailsWith<MediaReadException> { r.read(0, ByteArray(10)) }
        assertTrue(failed !is MediaReadCancelledException)
        r.close()
        m.close()
    }

    @Test
    fun aPartlyCachedFileIsNotLocalAndAFileBeingReadIsNeverEvicted() = runTest {
        val e = env()
        val older = MediaRef("older", 1, "audio.m4a")
        val song = MediaRef("song", 1, "audio.m4a")
        e.server.put(older, bytes(4 * BLOCK, 1))
        val all = bytes(16 * BLOCK)
        e.server.put(song, all)
        val m = manager(e)
        m.enqueue(older, DownloadPriority.PRECACHE)
        advanceUntilIdle()
        assertNotNull(e.store.local(older))
        e.store.played(older, 1)
        // A cache limit far under what's here: whatever isn't in use goes.
        e.index.cacheSettings = e.index.cacheSettings.copy(maxBytes = 1)
        val r = m.openReader(song)
        assertContentEquals(all.slice(0, 1000), r.readFully(0, 1000))
        assertNull(e.store.local(song), "only complete files are local (available offline)")
        runCurrent()
        assertNull(e.store.local(older), "evicted")
        assertTrue(e.files.exists(e.store.partialPath(song)), "the partial file being read stays")
        advanceUntilIdle()
        // Complete, still read: kept after the eviction its completion runs.
        assertContentEquals(all, e.complete(song))
        assertContentEquals(all.slice(10L * BLOCK, 1000), r.readFully(10L * BLOCK, 1000))
        assertEquals(all.size.toLong(), e.server.servedBytes(song))
        r.close()
        m.close()
    }

    companion object {
        const val BLOCK = 16 * 1024
        const val PLAYING = 64L * 1024
        const val READ_AHEAD = 4L * BLOCK
        const val TIMEOUT = 5_000L
    }
}
