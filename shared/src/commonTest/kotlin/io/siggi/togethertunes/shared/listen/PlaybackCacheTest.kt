package io.siggi.togethertunes.shared.listen

import io.siggi.togethertunes.shared.alone.AloneFixture
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.frame.AloneFrameRoom
import io.siggi.togethertunes.shared.frame.AloneMedia
import io.siggi.togethertunes.shared.offline.CacheSettings
import io.siggi.togethertunes.shared.offline.DownloadPriority
import io.siggi.togethertunes.shared.offline.FakeMediaFileSystem
import io.siggi.togethertunes.shared.offline.FakeMediaServer
import io.siggi.togethertunes.shared.offline.FixedNetworkMonitor
import io.siggi.togethertunes.shared.offline.MediaDownloads
import io.siggi.togethertunes.shared.offline.MediaReader
import io.siggi.togethertunes.shared.offline.MediaRef
import io.siggi.togethertunes.shared.offline.MediaStore
import io.siggi.togethertunes.shared.offline.NetworkState
import io.siggi.togethertunes.shared.offline.OfflineStore
import io.siggi.togethertunes.shared.offline.testDatabasePath
import io.siggi.togethertunes.shared.offline.testDriverFactory
import io.siggi.togethertunes.shared.player.FakeMediaLibrary
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.sync.ChosenSourceResolver
import io.siggi.togethertunes.shared.sync.ClockEstimate
import io.siggi.togethertunes.shared.sync.SourceChoice
import io.siggi.togethertunes.shared.time.VirtualClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Cache and pre-cache during playback (PLAN.md A10): [PlaybackCache] over a real download manager on a fake server
 * ([FakeMediaServer], counting the bytes served) and the fake file system. The next queue entries are pre-cached
 * from their start as the settings say per network, a pre-cached entry that becomes the playing one continues
 * without fetching a byte twice, complete local copies (of any version) play from the device, an offline playlist's
 * download goes back to its priority, held files aren't evicted, and the debug overlay's labels; plus the
 * [ListenController] on the fake player.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackCacheTest {
    private val opened = ArrayList<OfflineStore>()
    private val scopes = ArrayList<CoroutineScope>()

    @AfterTest
    fun closeAll() {
        scopes.forEach { it.cancel() }
        opened.forEach { it.close() }
    }

    private inner class Env(test: TestScope, pieceBytes: Int = BLOCK, pieceDelayMs: Long = 10) {
        val files = FakeMediaFileSystem()
        val index = OfflineStore(testDriverFactory().open(testDatabasePath())).also { opened += it }
        val store = MediaStore(files, "/data/media/a", "/cache/media/a", index)
        val server = FakeMediaServer(pieceBytes, pieceDelayMs)
        val net = FixedNetworkMonitor()
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(test.testScheduler)
        val downloads = MediaDownloads(
            store = store,
            index = index,
            source = server,
            network = net,
            parentScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it },
            playingRequestBytes = 4L * BLOCK,
            blockSize = BLOCK,
            control = dispatcher,
            io = dispatcher,
            nowMs = { test.testScheduler.currentTime },
        ).also { it.start() }
        val players = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }

        /** Ends with the test (the alone playback's ticks never keep it from ending, also when it fails). */
        fun background(test: TestScope): CoroutineScope {
            val bg = test.backgroundScope.coroutineContext
            return CoroutineScope(bg + SupervisorJob(bg[Job]) + dispatcher).also { scopes += it }
        }
        var available: MediaDownloads? = downloads
        val cache = PlaybackCache(BASE, { available }, players)
        val resolver = ChosenSourceResolver(media = cache.media { _, chosen -> MediaSource.Url(BASE + chosen.url) })
        var audioOnly = false

        fun update(state: RoomState?) = cache.update(state) { e, item -> resolver.sourceFor(e, item, SourceChoice(audioOnly = audioOnly)) }

        fun song(id: String, blocks: Int = 8, version: Int = 1, video: Boolean = false): RoomItem {
            val audio = MediaRef(id, version, "audio.m4a")
            if (audio !in server.files) server.put(audio, bytes(blocks * BLOCK, id.hashCode()))
            if (video) {
                val mezz = MediaRef(id, version, "mezz.mp4")
                if (mezz !in server.files) server.put(mezz, bytes(blocks * 2 * BLOCK, id.hashCode() + 1))
            }
            return RoomItem(
                id = id, kind = if (video) "video" else "audio", status = "ready", title = id, durationMs = 120_000,
                audioUrl = "/media/$id/v/$version/audio.m4a",
                videoUrl = if (video) "/media/$id/v/$version/mezz.mp4" else null,
            )
        }

        fun ref(id: String, version: Int = 1, file: String = "audio.m4a") = MediaRef(id, version, file)

        fun close() {
            cache.close()
            downloads.close()
        }
    }

    private fun bytes(n: Int, seed: Int) = ByteArray(n) { ((it * 31 + seed) and 0xff).toByte() }

    private fun state(current: RoomItem?, vararg queue: RoomItem, version: Long = 1) = RoomState(
        version = version,
        room = RoomInfo(id = "room-1", name = "Room", controlMode = "open"),
        timeline = Timeline(if (current == null) TimelineState.IDLE else TimelineState.PLAYING, current?.let { "e-${it.id}" }, 0, 0),
        current = current?.let { CurrentEntry(entryId = "e-${it.id}", item = it) },
        queue = queue.map { WaitingEntry(entryId = "e-${it.id}", item = it) },
    )

    private suspend fun MediaReader.readAll(): ByteArray {
        val n = length().toInt()
        val out = ByteArray(n)
        var done = 0
        while (done < n) {
            val k = read(done.toLong(), out, done, n - done)
            if (k < 0) break
            done += k
        }
        return out
    }

    @Test
    fun theNextEntriesArePreCachedFromTheirStartAsManyAsTheSettingsSay() = runTest {
        val e = Env(this)
        val songs = (1..5).map { e.song("s$it") }
        e.update(state(songs[0], songs[1], songs[2], songs[3], songs[4]))
        advanceUntilIdle()

        // Unmetered: the next 3 (the default), each from its start and complete; not the 4th, and not the playing one
        // (its player reads it).
        for (i in 2..4) {
            val ref = e.ref("s$i")
            assertNotNull(e.store.local(ref), "s$i pre-cached")
            assertEquals(0L, e.server.requests.first { it.ref == ref }.from, "s$i from its start")
            assertEquals(e.server.files.getValue(ref).bytes.size.toLong(), e.server.servedBytes(ref), "s$i fetched once")
        }
        assertEquals(0L, e.server.servedBytes(e.ref("s5")))
        assertEquals(0L, e.server.servedBytes(e.ref("s1")))
        assertEquals(
            listOf("Cache now: stream (audio.m4a)", "Cache +1: local (audio.m4a)", "Cache +2: local (audio.m4a)", "Cache +3: local (audio.m4a)"),
            e.cache.status.value.map { it.line },
        )

        // The queue moves on: the next one in the window is pre-cached, the played ones aren't fetched again.
        e.update(state(songs[1], songs[2], songs[3], songs[4], version = 2))
        advanceUntilIdle()
        assertNotNull(e.store.local(e.ref("s5")))
        assertEquals("Cache now: local (audio.m4a)", e.cache.status.value[0].line)
        for (i in 2..4) assertEquals(e.server.files.getValue(e.ref("s$i")).bytes.size.toLong(), e.server.servedBytes(e.ref("s$i")))
        e.close()
    }

    @Test
    fun aMeteredNetworkPreCachesItsOwnCountAndZeroTurnsItOff() = runTest {
        val e = Env(this, pieceBytes = 1024, pieceDelayMs = 50)
        e.index.cacheSettings = CacheSettings(precacheUnmetered = 0, precacheMetered = 1)
        e.downloads.settingsChanged()
        runCurrent()
        e.net.set(NetworkState(online = true, metered = true))
        val songs = (1..4).map { e.song("s$it") }
        e.update(state(songs[0], songs[1], songs[2], songs[3]))
        advanceTimeBy(2_000) // a few blocks complete (16 pieces of 1 KiB each)
        runCurrent()
        assertEquals(setOf(e.ref("s2")), e.cache.precaching)
        assertEquals(DownloadPriority.PRECACHE, e.downloads.state.value[e.ref("s2")]?.priority)
        assertNull(e.downloads.state.value[e.ref("s3")])
        val status = e.cache.status.value
        assertEquals(2, status.size)
        assertEquals(CacheKind.PARTIAL, status[1].kind, "+1 is downloading: ${status[1].line}")

        // Unmetered with 0: pre-caching is off; the running download stops, its blocks stay.
        e.net.set(NetworkState(online = true, metered = false))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(emptySet(), e.cache.precaching)
        advanceTimeBy(500)
        runCurrent()
        assertNull(e.downloads.state.value[e.ref("s2")], "cancelled")
        val served = e.server.servedBytes(e.ref("s2"))
        assertTrue(served > 0)
        advanceUntilIdle()
        assertEquals(served, e.server.servedBytes(e.ref("s2")), "nothing more fetched")
        assertEquals(listOf("now", "+1"), e.cache.status.value.map { if (it.position == 0) "now" else "+${it.position}" }, "the next one is still shown")
        assertEquals(CacheKind.PARTIAL, e.cache.status.value[1].kind, "its blocks are still here: ${e.cache.status.value[1].line}")
        e.close()
    }

    @Test
    fun aPreCachedEntryThatBecomesThePlayingOneSimplyContinues() = runTest {
        val e = Env(this, pieceBytes = 1024, pieceDelayMs = 50)
        val songs = (1..2).map { e.song("s$it", blocks = 16) }
        val ref = e.ref("s2")
        val total = e.server.files.getValue(ref).bytes
        e.update(state(songs[0], songs[1]))
        advanceTimeBy(3_000)
        runCurrent()
        val before = e.server.servedBytes(ref)
        assertTrue(before > 0 && before < total.size, "partly pre-cached: $before")
        val label = e.cache.status.value[1]
        assertEquals(CacheKind.PARTIAL, label.kind)
        assertTrue(label.percent in 1..99, label.line)
        assertTrue(label.line.startsWith("Cache +1: partial ") && label.line.endsWith(" % (audio.m4a)"), label.line)

        // s2 plays now: the same file, read through the reader; the download isn't stopped or started over.
        e.update(state(songs[1], version = 2))
        runCurrent()
        assertEquals(emptySet(), e.cache.precaching)
        assertNotNull(e.downloads.state.value[ref], "still downloading")
        val source = assertIs<MediaSource.Cached>(e.resolver.sourceFor("e-s2", songs[1], SourceChoice())?.media)
        assertEquals(ref, source.ref)
        assertEquals(CacheKind.PARTIAL, e.cache.status.value[0].kind)
        val reader = source.open()
        assertContentEquals(total, reader.readAll())
        reader.close()
        advanceUntilIdle()
        assertEquals(total.size.toLong(), e.server.servedBytes(ref), "no byte fetched twice")
        assertEquals(1, e.server.requests.count { it.ref == ref && it.from == 0L }, "started once, from the start")
        assertNotNull(e.store.local(ref))
        assertEquals("Cache now: local (audio.m4a)", e.cache.status.value[0].line)
        e.close()
    }

    @Test
    fun aCompleteLocalCopyOfAnyVersionPlaysFromTheDevice() = runTest {
        val e = Env(this)
        val old = e.song("s1", version = 1)
        val new = e.song("s1", version = 2)
        e.downloads.enqueue(e.ref("s1", 1), DownloadPriority.OFFLINE)
        advanceUntilIdle()
        val local = assertNotNull(e.store.local(e.ref("s1", 1)))
        val requests = e.server.requests.size

        // The room plays version 2; version 1's complete copy plays (one timeline for every version).
        e.update(state(new))
        assertNull(e.resolver.sourceFor("e-s1", new, SourceChoice()), "looked up first")
        assertTrue(e.cache.waiting("s1"))
        advanceUntilIdle()
        assertFalse(e.cache.waiting("s1"))
        val file = assertIs<MediaSource.File>(e.resolver.sourceFor("e-s1", new, SourceChoice())?.media)
        assertEquals(local.path, file.path)
        assertEquals("Cache now: local (audio.m4a)", e.cache.status.value.single().line)
        // Its own version too.
        e.resolver.sourceFor("e-s1", old, SourceChoice())
        advanceUntilIdle()
        assertEquals(local.path, assertIs<MediaSource.File>(e.resolver.sourceFor("e-s1", old, SourceChoice())?.media).path)
        assertEquals(requests, e.server.requests.size, "nothing fetched")

        // Another file of the item (the video) has no copy: read through the cache. A file elsewhere streams.
        val video = e.song("v1", video = true)
        e.update(state(video))
        advanceUntilIdle()
        assertIs<MediaSource.Cached>(e.resolver.sourceFor("e-v1", video, SourceChoice())?.media)
        e.audioOnly = true
        e.update(state(video))
        advanceUntilIdle()
        assertEquals(e.ref("v1"), assertIs<MediaSource.Cached>(e.resolver.sourceFor("e-v1", video, SourceChoice(audioOnly = true))?.media).ref)
        val elsewhere = video.copy(id = "x", audioUrl = "https://cdn.example/x.m4a", videoUrl = null, kind = "audio")
        assertIs<MediaSource.Url>(e.resolver.sourceFor("e-x", elsewhere, SourceChoice())?.media)
        e.update(state(elsewhere))
        assertEquals("Cache now: stream (x.m4a)", e.cache.status.value.single().line)

        // No download manager (yet): streamed, nothing shown.
        e.available = null
        e.update(state(new))
        assertIs<MediaSource.Url>(e.resolver.sourceFor("e-s1", new, SourceChoice())?.media)
        assertEquals(emptyList(), e.cache.status.value)
        e.close()
    }

    @Test
    fun anOfflinePlaylistsDownloadGoesBackToItsPriorityAndNothingPlaysInRequestsOnlyMode() = runTest {
        val e = Env(this, pieceBytes = 1024, pieceDelayMs = 50)
        val songs = (1..3).map { e.song("s$it", blocks = 16) }
        e.downloads.enqueue(e.ref("s3"), DownloadPriority.OFFLINE)
        runCurrent()
        e.update(state(songs[0], songs[1], songs[2]))
        advanceTimeBy(200)
        runCurrent()
        assertEquals(setOf(e.ref("s2"), e.ref("s3")), e.cache.precaching)
        assertEquals(DownloadPriority.PRECACHE, e.downloads.state.value[e.ref("s3")]?.priority)

        // s3 leaves the queue: back to the offline playlist's download; s2 (only pre-cached) stops.
        e.update(state(songs[0], songs[1], version = 2))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(DownloadPriority.OFFLINE, e.downloads.state.value[e.ref("s3")]?.priority)
        assertEquals(setOf(e.ref("s2")), e.cache.precaching)

        // Nothing plays here (requests-only, the sound elsewhere): nothing is pre-cached, nothing shown.
        e.update(null)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(emptySet(), e.cache.precaching)
        assertNull(e.downloads.state.value[e.ref("s2")])
        assertEquals(DownloadPriority.OFFLINE, e.downloads.state.value[e.ref("s3")]?.priority)
        assertEquals(emptyList(), e.cache.status.value)
        e.close()
    }

    @Test
    fun theHeldFilesAreNeverEvicted() = runTest {
        val e = Env(this)
        val songs = (1..3).map { e.song("s$it") }
        // Another file in the cache, played long ago.
        e.downloads.enqueue(e.ref("old"), DownloadPriority.PRECACHE)
        e.server.put(e.ref("old"), bytes(8 * BLOCK, 3))
        advanceUntilIdle()
        e.store.played(e.ref("old"), 1)
        e.update(state(songs[0], songs[1], songs[2]))
        advanceUntilIdle()
        assertNotNull(e.store.local(e.ref("s2")))
        // A cache limit of one byte: everything not held goes.
        e.index.cacheSettings = CacheSettings(maxBytes = 1)
        e.downloads.evict()
        advanceUntilIdle()
        assertNull(e.store.local(e.ref("old")), "evicted")
        assertNotNull(e.store.local(e.ref("s2")), "pre-cached, held")
        assertNotNull(e.store.local(e.ref("s3")), "pre-cached, held")
        // Once they leave the window, they may go.
        e.update(null)
        advanceUntilIdle()
        e.downloads.evict()
        advanceUntilIdle()
        assertNull(e.store.local(e.ref("s2")))
        e.close()
    }

    @Test
    fun aLocalCopyEvictedWhilePlaybackHereWasOffIsNeverHandedOut() = runTest {
        // Siggi's iPad, 2026-12-07: playback here off for 17 s, then every stored file failed to open (its path led
        // nowhere: the copies had been evicted meanwhile, the looked-up paths kept).
        val e = Env(this)
        val songs = (1..3).map { e.song("s$it") }
        for (s in songs) e.downloads.enqueue(e.ref(s.id), DownloadPriority.PRECACHE)
        advanceUntilIdle()
        e.update(state(songs[0], songs[1], songs[2]))
        advanceUntilIdle()
        for (s in songs) assertIs<MediaSource.File>(e.resolver.sourceFor("e-${s.id}", s, SourceChoice())?.media, s.id)

        // Off: nothing holds them, and an eviction takes them all.
        e.update(null)
        advanceUntilIdle()
        e.index.cacheSettings = CacheSettings(maxBytes = 1)
        e.downloads.evict()
        advanceUntilIdle()
        for (s in songs) assertNull(e.store.local(e.ref(s.id)), "${s.id} evicted")

        // On again: no path to a deleted file; looked up again, they are read through the cache (fetched anew).
        e.index.cacheSettings = CacheSettings()
        e.update(state(songs[0], songs[1], songs[2]))
        for (s in songs) assertNull(e.resolver.sourceFor("e-${s.id}", s, SourceChoice()), "${s.id} looked up again")
        advanceUntilIdle()
        for (s in songs) assertIs<MediaSource.Cached>(e.resolver.sourceFor("e-${s.id}", s, SourceChoice())?.media, s.id)
        e.close()
    }

    @Test
    fun aLocalCopyEvictedWhileItIsLookedUpIsForgottenAtOnce() = runTest {
        // Not only while off: a copy deleted by the cache (an eviction, Clear cache) while this cache knew its path.
        val e = Env(this)
        val song = e.song("s1")
        val other = e.song("s2")
        e.downloads.enqueue(e.ref("s2"), DownloadPriority.PRECACHE)
        advanceUntilIdle()
        e.update(state(song, other))
        e.resolver.sourceFor("e-s2", other, SourceChoice())
        advanceUntilIdle()
        assertIs<MediaSource.File>(e.resolver.sourceFor("e-s2", other, SourceChoice())?.media)
        var changes = 0
        e.cache.onChange = { changes++ }
        // Cleared while the room moved on (s2 isn't held any more).
        e.update(state(song, version = 2))
        advanceUntilIdle()
        val cleared = e.downloads.clearCache()
        advanceUntilIdle()
        assertTrue(e.ref("s2") in cleared, "$cleared")
        assertTrue(changes > 0, "told: the sources may have changed")
        e.update(state(song, other, version = 3))
        assertNull(e.resolver.sourceFor("e-s2", other, SourceChoice()), "looked up again")
        advanceUntilIdle()
        assertIs<MediaSource.Cached>(e.resolver.sourceFor("e-s2", other, SourceChoice())?.media)
        e.close()
    }

    // ---- The listen controller on the fake player ----

    private class FakeRoom(private val clock: VirtualClock) : ListenRoom {
        override val state = MutableStateFlow<RoomState?>(null)
        override val connected = MutableStateFlow(true)
        override val soundHolder = MutableStateFlow(SoundHolder.HERE)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val clockEstimate = MutableStateFlow<ClockEstimate?>(ClockEstimate(0.0, 20.0))

        override fun serverNow(): Double = clock.now

        override suspend fun setMode(mode: RoomMode) {
            this.mode.value = mode
        }

        override fun moveSoundHere() {
            soundHolder.value = SoundHolder.HERE
        }

        override fun checkConnection() {}
    }

    @Test
    fun theListenControllerPlaysLocalCopiesPreCachesTheQueueAndShowsItOnTheOverlay() = runTest {
        val e = Env(this)
        val clock = VirtualClock(0.0)
        val factory = FakePlayerFactory(clock, library = FakeMediaLibrary(defaultDurationMs = 120_000.0))
        val room = FakeRoom(clock)
        val a1 = e.song("a1")
        val a2 = e.song("a2")
        val v3 = e.song("v3", video = true)
        // a1 has a complete copy already.
        e.downloads.enqueue(e.ref("a1"), DownloadPriority.OFFLINE)
        advanceUntilIdle()
        val local = assertNotNull(e.store.local(e.ref("a1")))

        val controller = ListenController(
            room = room,
            players = factory,
            media = { _, chosen -> MediaSource.Url(BASE + chosen.url) },
            scope = e.players,
            scheduler = clock,
            now = { clock.now },
            cache = PlaybackCache(BASE, { e.downloads }, e.players),
        )
        fun run(ms: Int) {
            repeat(ms / 50) {
                clock.advanceBy(50.0)
                testScheduler.advanceTimeBy(50)
                testScheduler.runCurrent()
            }
        }
        controller.start()
        room.state.value = RoomState(
            version = 1,
            room = RoomInfo(id = "room-1", name = "Room", controlMode = "open"),
            timeline = Timeline(TimelineState.PLAYING, "e-a1", 0, 0),
            current = CurrentEntry(entryId = "e-a1", item = a1),
            queue = listOf(WaitingEntry(entryId = "e-a2", item = a2), WaitingEntry(entryId = "e-v3", item = v3)),
        )
        run(3_000)

        val p = factory.players[0]
        val playing = assertIs<MediaSource.File>(p.source, "the local copy plays")
        assertEquals(local.path, playing.path)
        assertNotNull(e.store.local(e.ref("a2")), "a2 pre-cached")
        assertNotNull(e.store.local(e.ref("v3", file = "mezz.mp4")), "v3's video pre-cached (video mode)")
        assertEquals(0L, e.server.servedBytes(e.ref("v3")), "not its audio")
        val lines = controller.debugNow().lines()
        assertTrue("Source audio.m4a (local)" in lines, lines.joinToString("\n"))
        assertTrue("Cache now: local (audio.m4a)" in lines, lines.joinToString("\n"))
        assertTrue("Cache +1: local (audio.m4a)" in lines, lines.joinToString("\n"))
        assertTrue("Cache +2: local (mezz.mp4)" in lines, lines.joinToString("\n"))

        // Requests-only mode: nothing loads here, nothing is pre-cached or shown.
        controller.switchMode(RoomMode.REMOTE)
        run(500)
        assertFalse(controller.debugNow().lines().any { it.startsWith("Cache ") })
        controller.close()
        e.close()
    }

    @Test
    fun theControllerSaysWhichEntriesHaveACompleteLocalCopyForTheRoomFork() = runTest {
        val e = Env(this)
        val clock = VirtualClock(0.0)
        val a1 = e.song("a1")
        val a2 = e.song("a2")
        val v3 = e.song("v3", video = true)
        e.downloads.enqueue(e.ref("a1"), DownloadPriority.OFFLINE)
        e.downloads.enqueue(e.ref("v3"), DownloadPriority.OFFLINE)
        advanceUntilIdle()
        val controller = ListenController(
            room = FakeRoom(clock),
            players = FakePlayerFactory(clock),
            media = { _, chosen -> MediaSource.Url(BASE + chosen.url) },
            scope = e.players,
            scheduler = clock,
            now = { clock.now },
            cache = PlaybackCache(BASE, { e.downloads }, e.players),
        )
        var changes = 0
        controller.onLocalChanged = { changes++ }
        // Not looked at yet: unknown, then the lookups answer.
        assertNull(controller.isLocal("e-a1", a1))
        assertNull(controller.isLocal("e-a2", a2))
        advanceUntilIdle()
        assertTrue(changes > 0, "told when the lookups answered")
        assertEquals(true, controller.isLocal("e-a1", a1))
        assertEquals(false, controller.isLocal("e-a2", a2), "no copy")
        // v3 has only its audio here: in video mode it isn't local, in Audio Only it is.
        assertNull(controller.isLocal("e-v3", v3))
        advanceUntilIdle()
        assertEquals(false, controller.isLocal("e-v3", v3))
        controller.setAudioOnly(true)
        controller.isLocal("e-v3", v3)
        advanceUntilIdle()
        assertEquals(true, controller.isLocal("e-v3", v3))
        // Without a cache nothing is local.
        val plain = ListenController(
            room = FakeRoom(clock),
            players = FakePlayerFactory(clock),
            media = { _, chosen -> MediaSource.Url(BASE + chosen.url) },
            scope = e.players,
            scheduler = clock,
            now = { clock.now },
        )
        assertEquals(false, plain.isLocal("e-a1", a1))
        controller.close()
        plain.close()
        e.close()
    }

    @Test
    fun aloneModePreCachesItsOwnQueueAndShowsItInTheDiagnostics() = runTest {
        val e = Env(this)
        val f = AloneFixture()
        val songs = (1..5).map { e.song("s$it") }
        var cache: PlaybackCache? = null
        val alone = AloneFrameRoom(
            session = f.session,
            players = FakePlayerFactory(f.clock),
            media = { scope ->
                val c = PlaybackCache(BASE, { e.downloads }, scope).also { cache = it }
                val resolver = ChosenSourceResolver(media = c.media { _, chosen -> MediaSource.Url(BASE + chosen.url) })
                AloneMedia(resolver, waitForSource = { _, item -> c.waiting(item.id) }, clear = {}, cache = c)
            },
            scope = e.background(this),
            now = { f.clock.now },
        )
        fun run(ms: Int) {
            repeat(ms / 50) {
                f.clock.advanceBy(50.0)
                testScheduler.advanceTimeBy(50)
                testScheduler.runCurrent()
            }
        }
        alone.start()
        f.session.add(songs)
        f.session.play()
        run(3_000)

        assertEquals("s1", f.session.currentEntry?.item?.id)
        for (i in 2..4) assertNotNull(e.store.local(e.ref("s$i")), "s$i pre-cached")
        assertEquals(0L, e.server.servedBytes(e.ref("s5")))
        assertEquals(
            listOf("Cache now: stream (audio.m4a)", "Cache +1: local (audio.m4a)", "Cache +2: local (audio.m4a)", "Cache +3: local (audio.m4a)"),
            alone.diagnostics(),
        )
        assertEquals(setOf(e.ref("s2"), e.ref("s3"), e.ref("s4")), cache!!.precaching)

        // Next: s2 plays from the cache (its pre-cached copy), s5 comes into the window.
        f.session.next()
        run(2_000)
        assertEquals("s2", f.session.currentEntry?.item?.id)
        assertNotNull(e.store.local(e.ref("s5")), "s5 pre-cached")
        assertEquals("Cache now: local (audio.m4a)", alone.diagnostics().first())
        assertEquals(e.server.files.getValue(e.ref("s2")).bytes.size.toLong(), e.server.servedBytes(e.ref("s2")), "fetched once")

        alone.close()
        run(100)
        assertEquals(emptyList(), cache!!.status.value)
        e.close()
    }

    companion object {
        const val BASE = "https://tt.example"
        const val BLOCK = 16 * 1024
    }
}
