package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.api.model.PlaySource
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.api.model.TimelineState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Local alone mode while the server can't be reached (PLAN.md A10 "Alone mode offline"): only songs with a local copy
 * are added, played or picked by autoplay; waiting ones without a copy are passed over and play again once back
 * online; the plays are queued as `offline`.
 */
class AloneOfflineTest {
    private fun offline(local: Set<String>): AloneFixture = AloneFixture().also {
        it.online = false
        it.local = local
    }

    @Test
    fun songsWithoutALocalCopyCantBeAddedOrPlayedNow() {
        val f = offline(setOf("a", "c"))
        val s = f.session
        val r = s.add(listOf(song("a"), song("b"), song("c"), song("p", status = "processing")))
        assertEquals(2, r.entryIds.size)
        assertEquals(2, r.skipped, "not on the device (and not ready) is left out")
        assertEquals("a", s.currentId)
        assertEquals(listOf("c"), s.waitingIds)
        assertFalse(s.playNow(song("b")))
        assertEquals("a", s.currentId)
        assertTrue(s.playNow(song("c")))
        assertEquals("c", s.currentId)
    }

    @Test
    fun waitingSongsWithoutACopyArePassedOverAndPlayOnceBackOnline() {
        val f = AloneFixture()
        val s = f.session
        s.add(listOf(song("a"), song("b"), song("c"), song("d")))
        assertEquals("a", s.currentId)
        // the connection goes: only c is on the device
        f.online = false
        f.local = setOf("c")
        s.availabilityChanged()
        s.ended(s.currentEntry!!.entryId)
        assertEquals("c", s.currentId, "b isn't on the device: passed over")
        assertEquals(listOf("b", "d"), s.waitingIds, "it stays in the queue")
        s.ended(s.currentEntry!!.entryId)
        assertNull(s.currentId, "nothing left that can play here")
        assertEquals(TimelineState.IDLE, s.currentTimeline.state)
        // play on an idle player finds nothing either
        s.play()
        assertNull(s.currentId)
        // back online: the waiting songs play again
        f.online = true
        s.availabilityChanged()
        s.play()
        assertEquals("b", s.currentId)
        assertEquals(listOf("d"), s.waitingIds)
        // the plays: a was started online, c offline
        assertEquals(listOf("a" to PlaySource.APP, "c" to PlaySource.OFFLINE), f.finished.map { it.itemId to it.source })
    }

    @Test
    fun previousOfflineSkipsBackOnlyToALocalSong() {
        val f = AloneFixture()
        val s = f.session
        s.add(listOf(song("a"), song("b")))
        s.next()
        assertEquals("b", s.currentId)
        f.online = false
        f.local = setOf("b")
        s.previous()
        assertEquals("b", s.currentId, "a isn't on the device: b restarts instead")
        assertEquals(0.0, s.positionMs())
        f.local = setOf("a", "b")
        s.previous()
        assertEquals("a", s.currentId)
    }

    @Test
    fun autoplayPicksOnlyLocalSongsAndReplacesItsPicksThatCantPlay() {
        val f = AloneFixture()
        val s = f.session
        val pool = (1..12).map { song("p$it") }
        s.setAutoplayPlaylists(setOf("pl"))
        s.setAutoplaySongs("pl", pool)
        assertEquals(5, s.waiting.size)
        // a song the user queued (not on the device) stays; autoplay's picks follow what's local
        s.add(listOf(song("m")))
        s.next()
        val manual = song("q")
        s.add(listOf(manual))
        val local = setOf("p1", "p2", "p3")
        f.online = false
        f.local = local
        s.availabilityChanged()
        val auto = s.waiting.filter { it.section == QueueSection.AUTOPLAY }.map { it.item.id }
        assertTrue(auto.all { it in local }, "autoplay picks only local songs: $auto")
        assertEquals(local, auto.toSet(), "every local song once, as many as there are")
        assertEquals(3, auto.size)
        assertTrue("q" in s.waitingIds, "the user's own entry stays")
        // the playing song (whatever it is) ends: the next is a local one, q is passed over
        s.ended(s.currentEntry!!.entryId)
        assertTrue(s.currentId in local)
        assertTrue("q" in s.waitingIds)
        // nothing on the device: the picks go, nothing is picked
        f.local = emptySet()
        s.availabilityChanged()
        assertEquals(listOf("q"), s.waitingIds)
        // back online: autoplay fills up from the whole playlist again
        f.online = true
        s.availabilityChanged()
        assertEquals(6, s.waiting.size)
    }
}
