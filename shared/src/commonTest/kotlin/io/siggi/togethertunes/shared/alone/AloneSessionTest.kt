package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.PlaySource
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.AutoplaySettings
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.room.RoomStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [AloneSession]: the queue and playback by the server's alone-room rules, local autoplay, the plays it
 * finishes, saving and restoring, and the room state it shows.
 */
class AloneSessionTest {
    @Test
    fun addingStartsAnIdlePlayerAndQueuesInOrder() {
        val f = AloneFixture()
        val s = f.session
        assertEquals(TimelineState.IDLE, s.currentTimeline.state)
        val r = s.add(listOf(song("a"), song("b"), song("x", status = "failed"), song("c")))
        assertEquals(3, r.entryIds.size)
        assertEquals(1, r.skipped, "a failed item can't be queued")
        assertEquals("a", s.currentId)
        assertEquals(TimelineState.PLAYING, s.currentTimeline.state)
        assertEquals(listOf("b", "c"), s.waitingIds)
        f.advance(10_000.0)
        assertEquals(10_000.0, s.positionMs())
    }

    @Test
    fun notReadyEntriesWaitAndArePassedOver() {
        val f = AloneFixture()
        val s = f.session
        s.add(listOf(song("p", status = "processing")))
        assertNull(s.currentId, "nothing ready: still idle")
        assertEquals(listOf("p"), s.waitingIds)
        s.add(listOf(song("a")))
        assertEquals("a", s.currentId)
        s.next()
        assertNull(s.currentId, "only the pending one is left")
        assertEquals(listOf("p"), s.waitingIds)
    }

    @Test
    fun playNowGoesBeforeTheManualEntriesAndSkips() {
        val f = AloneFixture()
        val s = f.session
        s.add(listOf(song("a"), song("b")))
        f.advance(5_000.0)
        assertTrue(s.playNow(song("n")))
        assertEquals("n", s.currentId)
        assertEquals(0.0, s.positionMs())
        assertEquals(listOf("b"), s.waitingIds)
        val h = s.state.value.history.first()
        assertEquals("a", h.item.id)
        assertEquals(AloneEnded.SKIPPED, h.state)
        assertFalse(s.playNow(song("f", status = "purged")))
        // idle: it just starts
        val g = AloneFixture()
        g.session.playNow(song("z"))
        assertEquals("z", g.session.currentId)
        assertEquals(TimelineState.PLAYING, g.session.currentTimeline.state)
    }

    @Test
    fun theEndPlaysTheNextAndThenGoesIdle() {
        val f = AloneFixture()
        val s = f.session
        s.add(listOf(song("a"), song("b")))
        val a = s.currentEntry!!.entryId
        s.ended("wrong-entry")
        assertEquals("a", s.currentId, "an old entry's end changes nothing")
        s.ended(a)
        assertEquals("b", s.currentId)
        assertEquals(AloneEnded.PLAYED, s.state.value.history.first().state)
        s.ended(s.currentEntry!!.entryId)
        assertNull(s.currentId)
        assertEquals(TimelineState.IDLE, s.currentTimeline.state)
        assertEquals(listOf("b", "a"), s.state.value.history.map { it.item.id })
        // play on an idle player with nothing waiting does nothing; adding starts it again
        s.play()
        assertNull(s.currentId)
    }

    @Test
    fun pausePlayAndSeek() {
        val f = AloneFixture()
        val s = f.session
        s.add(listOf(song("a", durationMs = 30_000)))
        f.advance(4_000.0)
        s.pause()
        f.advance(10_000.0)
        assertEquals(4_000.0, s.positionMs(), "paused stands still")
        s.seek(20_000.0)
        assertEquals(TimelineState.PAUSED, s.currentTimeline.state)
        assertEquals(20_000.0, s.positionMs())
        s.play()
        f.advance(1_000.0)
        assertEquals(21_000.0, s.positionMs())
        s.seek(99_000.0)
        assertEquals(30_000.0, s.positionMs(), "clamped to the item")
        s.seek(-5.0)
        assertEquals(0.0, s.positionMs())
    }

    @Test
    fun previousRestartsOrGoesBack() {
        val f = AloneFixture()
        val s = f.session
        s.add(listOf(song("a"), song("b"), song("c")))
        s.next()
        assertEquals("b", s.currentId)
        f.advance(5_000.0)
        s.previous()
        assertEquals("b", s.currentId, "more than 3 s in: restart")
        assertEquals(0.0, s.positionMs())
        f.advance(1_000.0)
        s.previous()
        assertEquals("a", s.currentId, "the last one plays again")
        assertEquals(0.0, s.positionMs())
        assertEquals(listOf("b", "c"), s.waitingIds, "the current one goes back to the front")
        assertTrue(s.state.value.history.isEmpty())
        // paused stays paused
        s.next()
        s.pause()
        s.previous()
        assertEquals("a", s.currentId)
        assertEquals(TimelineState.PAUSED, s.currentTimeline.state)
        // nothing to go back to: the current one restarts
        val g = AloneFixture()
        g.session.add(listOf(song("x")))
        g.advance(1_000.0)
        g.session.previous()
        assertEquals("x", g.session.currentId)
        assertEquals(0.0, g.session.positionMs())
        // idle: the last one plays again
        g.session.next()
        assertNull(g.session.currentId)
        g.session.previous()
        assertEquals("x", g.session.currentId)
        assertEquals(TimelineState.PLAYING, g.session.currentTimeline.state)
    }

    @Test
    fun addAllInOrderOrShuffled() {
        val items = (1..20).map { song("s$it") }
        val f = AloneFixture()
        f.session.addAll(items, shuffle = false)
        assertEquals(items.map { it.id }, listOfNotNull(f.session.currentId) + f.session.waitingIds)
        val g = AloneFixture(seed = 7)
        g.session.addAll(items, shuffle = true)
        val order = listOfNotNull(g.session.currentId) + g.session.waitingIds
        assertEquals(items.map { it.id }.toSet(), order.toSet())
        assertNotEquals(items.map { it.id }, order, "shuffled")
        assertEquals(AloneVia.PLAYLIST, g.session.waiting.first().via)
    }

    @Test
    fun removeMoveAndRequest() {
        val f = AloneFixture()
        val s = f.session
        s.add(listOf(song("a"), song("b"), song("c"), song("d")))
        val (b, c, d) = s.waiting.map { it.entryId }
        assertTrue(s.move(listOf(d), b))
        assertEquals(listOf("d", "b", "c"), s.waitingIds)
        assertTrue(s.move(listOf(b, d), beforeEntryId = null))
        assertEquals(listOf("c", "b", "d"), s.waitingIds, "to the end, in the given order")
        assertTrue(s.move(listOf(c), beforeEntryId = c), "before itself: before the next one that stays")
        assertEquals(listOf("c", "b", "d"), s.waitingIds)
        assertFalse(s.move(listOf("nope"), null))
        assertTrue(s.remove(c))
        assertFalse(s.remove(c))
        assertEquals(listOf("b", "d"), s.waitingIds)
        // into the autoplay section and back
        assertTrue(s.move(listOf(b), null, QueueSection.AUTOPLAY))
        assertEquals(QueueSection.AUTOPLAY, s.waiting.last().section)
        assertEquals(listOf("d", "b"), s.waitingIds)
        assertTrue(s.request(b))
        assertEquals(QueueSection.MANUAL, s.waiting.last().section)
        assertFalse(s.request(d), "not an autoplay entry")
    }

    @Test
    fun autoplayFillsTheSectionFromTheSelectedPlaylists() {
        val f = AloneFixture()
        val s = f.session
        val pool = (1..12).map { song("p$it") } + song("pending", status = "pending")
        s.setAutoplaySongs("pl1", pool)
        assertTrue(s.waiting.isEmpty(), "songs of a playlist that isn't selected are ignored")
        s.setAutoplayPlaylists(setOf("pl1"))
        s.setAutoplaySongs("pl1", pool)
        assertEquals(setOf("pl1"), s.autoplayPlaylists.value)
        assertEquals(5, s.waiting.size, "autoplay.upcoming")
        assertTrue(s.waiting.all { it.section == QueueSection.AUTOPLAY && it.via == AloneVia.AUTOPLAY })
        assertEquals(5, s.waitingIds.toSet().size, "never a song twice")
        assertTrue("pending" !in s.waitingIds, "ready songs only")
        assertNull(s.currentId, "adding never starts an idle player")
        // a manual entry plays first; autoplay refills after each start
        s.add(listOf(song("m")))
        assertEquals("m", s.currentId)
        s.next()
        val first = s.currentId!!
        assertTrue(first.startsWith("p"))
        assertEquals(5, s.waiting.size)
        assertTrue(first !in s.waitingIds)
        // a manual entry moved into the section counts but is never removed; deselecting removes the rest
        s.add(listOf(song("q")))
        val q = s.waiting.first { it.item.id == "q" }.entryId
        s.move(listOf(q), null, QueueSection.AUTOPLAY)
        assertEquals(5, s.waiting.count { it.section == QueueSection.AUTOPLAY }, "an autoplay one made room for it")
        s.setAutoplayPlaylists(emptySet())
        assertEquals(listOf("q"), s.waitingIds)
        s.toggleAutoplayPlaylist("pl1")
        assertEquals(setOf("pl1"), s.autoplayPlaylists.value)
        assertEquals(listOf("q"), s.waitingIds, "the songs are loaded again by the caller")
        s.setAutoplaySongs("pl1", pool)
        assertEquals(5, s.waiting.size)
        s.onlyAutoplayPlaylist("pl2")
        assertEquals(setOf("pl2"), s.autoplayPlaylists.value)
    }

    @Test
    fun aSmallerUpcomingCountAndASongRemovedFromThePlaylist() {
        val f = AloneFixture()
        val s = AloneSession(f.store, ALICE, RoomSettings(autoplay = AutoplaySettings(upcoming = 2)), now = { f.clock.now })
        s.setAutoplayPlaylists(setOf("pl"))
        s.setAutoplaySongs("pl", listOf(song("a"), song("b"), song("c")))
        assertEquals(2, s.waiting.size)
        val kept = s.waitingIds.first()
        s.setAutoplaySongs("pl", listOf(song(kept)))
        assertEquals(listOf(kept), s.waitingIds, "the removed songs go, nothing else is left to add")
    }

    @Test
    fun aJustPlayedSongWaitsWhileOthersAreThere() {
        // a pool of 2 at 50 %: X = 1, so the song that just started has weight 0
        repeat(30) { seed ->
            val f = AloneFixture(seed = seed)
            val s = AloneSession(f.store, ALICE, RoomSettings(autoplay = AutoplaySettings(upcoming = 1)),
                now = { f.clock.now }, random = kotlin.random.Random(seed))
            s.setAutoplayPlaylists(setOf("pl"))
            s.setAutoplaySongs("pl", listOf(song("a"), song("b")))
            s.play()
            val playing = s.currentId!!
            assertEquals(listOf(if (playing == "a") "b" else "a"), s.waitingIds)
            s.next()
            assertNotEquals(playing, s.currentId)
            assertEquals(listOf(playing), s.waitingIds, "the only other song, even if it played before")
        }
        // a one-song pool repeats
        val g = AloneFixture()
        g.session.setAutoplayPlaylists(setOf("pl"))
        g.session.setAutoplaySongs("pl", listOf(song("solo")))
        g.session.play()
        assertEquals("solo", g.session.currentId)
        assertEquals(listOf("solo"), g.session.waitingIds)
    }

    @Test
    fun finishedPlaysAreReportedWithTheirPlayingTime() {
        val f = AloneFixture()
        val s = f.session
        s.add(listOf(song("a"), song("b"), song("c")))
        f.advance(10_000.0)
        s.pause()
        f.advance(60_000.0)
        s.play()
        f.advance(5_000.0)
        s.next()
        val a = f.finished.single()
        assertEquals("a", a.itemId)
        assertEquals(15_000, a.playedMs, "paused time doesn't count")
        assertEquals(WALL_OFFSET + 1_000, a.playedAt)
        assertEquals(PlaySource.APP, a.source)
        assertTrue(UuidV7Generator.isValid(a.id))
        f.online = false
        s.next()
        assertEquals("c", s.currentId)
        f.advance(1_000.0)
        s.ended(s.currentEntry!!.entryId)
        assertEquals(listOf(PlaySource.APP, PlaySource.APP, PlaySource.OFFLINE), f.finished.map { it.source },
            "the source is decided when the play starts")
        assertEquals(3, f.finished.map { it.id }.toSet().size)
        assertEquals(listOf("c", "b", "a"), s.localPlays.value.map { it.item.id })
        assertEquals("Song a", s.localPlays.value.last().item.title)
    }

    @Test
    fun theStateSurvivesARestartPausedWhereItWasSaved() {
        val store = MemoryKeyValueStore()
        val f = AloneFixture(store = store)
        val s = f.session
        s.setAutoplayPlaylists(setOf("pl"))
        s.add(listOf(song("a"), song("b"), song("c")))
        s.next()
        f.advance(7_000.0)
        s.checkpoint()
        f.advance(3_000.0) // not saved
        val g = AloneFixture(clock = f.clock, store = store)
        val r = g.session
        assertEquals("b", r.currentId)
        assertEquals(TimelineState.PAUSED, r.currentTimeline.state)
        assertEquals(7_000.0, r.positionMs())
        assertEquals(listOf("c"), r.waitingIds)
        assertEquals(listOf("a"), r.state.value.history.map { it.item.id })
        assertEquals(setOf("pl"), r.autoplayPlaylists.value)
        assertEquals(listOf("a"), r.localPlays.value.map { it.item.id })
        // the open play goes on after the restart
        r.play()
        f.advance(2_000.0)
        r.next()
        assertEquals(9_000, g.finished.single().playedMs)
    }

    @Test
    fun aBrokenSaveReadsAsEmpty() {
        val store = MemoryKeyValueStore(mapOf(AloneSession.KEY_STATE to "{nope", AloneSession.KEY_AUTOPLAY to "[1"))
        val s = AloneFixture(store = store).session
        assertNull(s.currentId)
        assertTrue(s.waiting.isEmpty())
        assertTrue(s.autoplayPlaylists.value.isEmpty())
        // and a store that fails works in memory
        val failing = object : KeyValueStore {
            override fun get(key: String): String? = throw IllegalStateException("blocked")
            override fun set(key: String, value: String?) = throw IllegalStateException("blocked")
        }
        val t = AloneFixture(store = failing).session
        t.add(listOf(song("a")))
        assertEquals("a", t.currentId)
    }

    @Test
    fun theStateIsAnAloneRoomTheStoreCanShow() {
        val f = AloneFixture()
        val s = f.session
        s.setAutoplayPlaylists(setOf("pl"))
        s.setAutoplaySongs("pl", listOf(song("p1"), song("p2")))
        s.add(listOf(song("a"), song("b")))
        val st = s.state.value
        assertTrue(st.room.alone)
        assertEquals(LOCAL_ALONE_ROOM_ID, st.room.id)
        assertEquals("owner", st.room.controlMode)
        assertTrue(st.room.you.canRequest && st.room.you.canSkip)
        assertEquals("a", st.current?.item?.id)
        assertEquals(ALICE, st.current?.addedBy)
        val store = RoomStore(serverNow = { f.clock.now })
        store.update(st)
        val view = assertNotNull(store.view.value)
        assertEquals(listOf("b"), view.queue.requests.map { it.item.id })
        assertEquals(setOf("p1", "p2"), view.queue.fromPlaylist.map { it.item.id }.toSet())
        f.advance(2_500.0)
        assertEquals(2_500.0, store.position()?.positionMs)
        val before = st.version
        s.pause()
        assertTrue(s.state.value.version > before)
    }

    @Test
    fun loadReplacesTheStateWithoutANewPlay() {
        val f = AloneFixture()
        val s = f.session
        s.add(listOf(song("old1"), song("old2")))
        f.advance(1_000.0)
        s.load(AloneCopy(song("r", durationMs = 50_000), 80_000, playing = true,
            queue = listOf(song("q1"), song("gone", status = "purged"), song("q2", status = "pending"))))
        assertEquals("old1", f.finished.single().itemId, "the old current play ends")
        assertEquals("r", s.currentId)
        assertEquals(50_000.0, s.positionMs(), "clamped to the item")
        assertEquals(TimelineState.PLAYING, s.currentTimeline.state)
        assertEquals(listOf("q1", "q2"), s.waitingIds)
        s.next()
        assertEquals(1, f.finished.size, "a copied current entry isn't a new play")
        assertEquals("q1", s.currentId)
        // a current item that isn't ready goes to the front of the queue; the next ready one starts
        s.load(AloneCopy(song("p", status = "processing"), 5_000, playing = true, queue = listOf(song("x"))))
        assertEquals("x", s.currentId)
        assertEquals(listOf("p"), s.waitingIds)
        assertEquals(0.0, s.positionMs())
        s.load(AloneCopy.EMPTY)
        assertNull(s.currentId)
        assertTrue(s.waiting.isEmpty())
    }

    @Test
    fun setAsideAndResume() {
        val f = AloneFixture()
        val s = f.session
        s.add(listOf(song("a")))
        f.advance(3_000.0)
        assertTrue(s.setAside())
        assertEquals(TimelineState.PAUSED, s.currentTimeline.state)
        assertEquals(3_000, f.finished.single().playedMs)
        f.advance(60_000.0)
        assertEquals(3_000.0, s.positionMs())
        s.resume(resumePlaying = true)
        assertEquals(TimelineState.PLAYING, s.currentTimeline.state)
        f.advance(1_000.0)
        assertEquals(4_000.0, s.positionMs())
        s.pause()
        assertFalse(s.setAside())
        s.resume(resumePlaying = false)
        assertEquals(TimelineState.PAUSED, s.currentTimeline.state)
        assertEquals(AloneCopy(song("a"), 4_000, false, emptyList()), s.copy())
    }

    @Test
    fun itemsFromListsGetTheirMediaUrls() {
        val video = ItemSummary("v1", "video", "Clip", status = "ready", mediaType = "music_video", mediaVersion = 3)
        val r = roomItemOf(video)
        assertEquals("/media/v1/v/3/mezz.mp4", r.videoUrl)
        assertEquals("/media/v1/v/3/audio.m4a", r.audioUrl)
        assertEquals("/media/v1/v/3/cover.jpg", r.coverUrl)
        assertEquals("/media/v1/v/3/cover-thumb.jpg", r.coverThumbUrl)
        assertTrue(playable(r))
        val pending = roomItemOf(video.copy(status = "pending"))
        assertNull(pending.audioUrl)
        assertFalse(playable(pending))
        assertTrue(queueable(pending))
        val audio = roomItemOf(ItemSummary("a1", "audio", "Song", status = "ready", mediaType = "audio", mediaVersion = 1))
        assertNull(audio.videoUrl)
        assertEquals(DoubleClickAction.REQUEST, doubleClickAction(alone = false, setting = "queue"))
        assertEquals(DoubleClickAction.PLAY_NOW, doubleClickAction(alone = true, setting = null))
        assertEquals(DoubleClickAction.PLAY_NOW, doubleClickAction(alone = true, setting = "weird"))
        assertEquals(DoubleClickAction.QUEUE, doubleClickAction(alone = true, setting = "queue"))
    }
}
