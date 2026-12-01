package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.api.model.Timeline
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Ports of `mediasession.test.mjs` (the server's web tests), on the shared rules. */
class MediaSessionRulesTest {
    private val origin = "https://tt.example"

    private fun you(canSkip: Boolean, restriction: RoomRestriction? = null) = RoomStateYou(canSkip = canSkip, restriction = restriction)

    private fun room(alone: Boolean = false, controlMode: String = "owner", you: RoomStateYou = you(true)) =
        RoomInfo(id = "r1", name = "Lounge", controlMode = controlMode, alone = alone, you = you)

    private fun item(
        id: String = "i1", title: String = "Song", artist: String? = "Band", album: String? = null,
        durationMs: Long? = 200_000, coverUrl: String? = "/media/i1/v/2/cover.jpg", show: ShowInfo? = null,
    ) = RoomItem(id = id, title = title, artist = artist, album = album, durationMs = durationMs, coverUrl = coverUrl, show = show)

    private val playing = Timeline("playing", "e1", anchorServerMs = 10_000, anchorPositionMs = 5_000)

    private fun state(room: RoomInfo = room(), timeline: Timeline = playing, item: RoomItem? = item()) = RoomState(
        version = 1,
        room = room,
        timeline = timeline,
        current = item?.let { CurrentEntry("e1", item = it) },
    )

    private fun input(s: RoomState?, heard: Boolean = true, muted: Boolean = false, serverNow: Double = 12_000.0) =
        SessionInput(s, heard, muted, serverNow) { MediaSessionRules.absoluteUrl(it, origin) }

    private fun plan(s: RoomState?, heard: Boolean = true, muted: Boolean = false, serverNow: Double = 12_000.0) =
        MediaSessionRules.sessionPlan(input(s, heard, muted, serverNow))

    @Test
    fun aPlayingSong() {
        val p = plan(state())
        assertEquals(SessionMetadata("Song", "Band", "Lounge", "https://tt.example/media/i1/v/2/cover.jpg"), p.metadata)
        assertEquals(SessionPlaybackState.PLAYING, p.playbackState)
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT), p.actions)
        assertEquals(SessionPosition(200_000.0, 7_000.0, 1.0), p.position)
    }

    @Test
    fun theItemsAlbumWinsTheAloneRoomHasNoneNoCoverNoArtwork() {
        assertEquals("Record", plan(state(item = item(album = "Record"))).metadata?.album)
        assertEquals("", plan(state(room = room(alone = true))).metadata?.album)
        assertEquals("Record", plan(state(room = room(alone = true), item = item(album = "Record"))).metadata?.album)
        assertNull(plan(state(item = item(coverUrl = null))).metadata?.artworkUrl)
    }

    @Test
    fun anEpisodeWithoutAnArtistShowsTheShowsName() {
        val p = plan(state(item = item(artist = null, show = ShowInfo("The Show", episode = 2))))
        assertEquals("The Show", p.metadata?.artist)
    }

    @Test
    fun absoluteUrls() {
        assertEquals("http://h:8080/a.jpg", MediaSessionRules.absoluteUrl("/a.jpg", "http://h:8080"))
        assertEquals("http://h/a.jpg", MediaSessionRules.absoluteUrl("a.jpg", "http://h/"))
        assertEquals("https://x/a.jpg", MediaSessionRules.absoluteUrl("https://x/a.jpg", "http://h"))
        assertEquals("https://x/a.jpg", MediaSessionRules.absoluteUrl("//x/a.jpg", "https://h"))
    }

    @Test
    fun nothingPlaysOrNotHeardIsEmpty() {
        val empty = SessionPlan.EMPTY
        assertEquals(empty, plan(null))
        assertEquals(empty, plan(state(item = null)))
        assertEquals(empty, plan(state(timeline = Timeline("idle"))))
        assertEquals(empty, plan(state(timeline = Timeline("playing", "other"))), "the timeline is on another entry (loading)")
        assertEquals(empty, plan(state(), heard = false), "another device has the sound")
    }

    @Test
    fun theListenersMuteIsPausedAPausedRoomToo() {
        val muted = plan(state(), muted = true)
        assertEquals(SessionPlaybackState.PAUSED, muted.playbackState)
        assertNotNull(muted.metadata, "still the player with the sound")
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT), muted.actions)
        val paused = plan(state(timeline = Timeline("paused", "e1", anchorPositionMs = 30_000)))
        assertEquals(SessionPlaybackState.PAUSED, paused.playbackState)
        assertEquals(30_000.0, paused.position?.positionMs)
    }

    @Test
    fun nextOnlyForPeopleWhoMaySkip() {
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE), plan(state(room = room(controlMode = "vote", you = you(false)))).actions)
        assertEquals(
            listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT),
            plan(state(room = room(controlMode = "vote", you = you(true)))).actions,
        )
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE), plan(state(room = room(you = you(true, RoomRestriction("ban"))))).actions)
    }

    @Test
    fun positionClampedUnknownAndItsKey() {
        assertEquals(200_000.0, plan(state(), serverNow = 10_000_000.0).position?.positionMs)
        val unknown = plan(state(item = item(durationMs = null)))
        assertNull(unknown.position)
        assertEquals("", unknown.positionKey)
        val a = plan(state()).positionKey
        assertEquals(a, plan(state(), serverNow = 50_000.0).positionKey, "not every tick")
        assertEquals(plan(state()).withoutPosition(), plan(state(), serverNow = 50_000.0).withoutPosition())
        assertNotEquals(a, plan(state(), muted = true).positionKey)
        assertNotEquals(a, plan(state(timeline = Timeline("playing", "e1", anchorServerMs = 11_000, anchorPositionMs = 90_000))).positionKey)
    }

    /** A target recording what was done to it. */
    private class FakeTarget : MediaSessionTarget {
        val log = mutableListOf<String>()
        var metadata: SessionMetadata? = null
        var state = SessionPlaybackState.NONE
        var actions = emptyList<SessionAction>()

        override fun showMetadata(metadata: SessionMetadata?) {
            log += "metadata"
            this.metadata = metadata
        }
        override fun showPlaybackState(state: SessionPlaybackState) {
            log += "playbackState"
            this.state = state
        }
        override fun showActions(actions: List<SessionAction>) {
            log += "actions"
            this.actions = actions
        }
        override fun showPosition(position: SessionPosition?) {
            log += "position"
        }
    }

    @Test
    fun syncAppliesAPlanAndTouchesNothingWhenItDidntChange() {
        val t = FakeTarget()
        val sync = MediaSessionSync(t)
        sync.apply(plan(state()))
        assertEquals("Song", t.metadata?.title)
        assertEquals(SessionPlaybackState.PLAYING, t.state)
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT), t.actions)
        assertEquals(listOf("metadata", "actions", "playbackState", "position"), t.log)
        val n = t.log.size
        sync.apply(plan(state(), serverNow = 30_000.0))
        assertEquals(n, t.log.size, "same plan apart from the clock: nothing touched")
        sync.apply(plan(state(), muted = true))
        assertEquals(listOf("playbackState", "position"), t.log.drop(n), "muted: paused and the position again; the metadata stays")
        sync.apply(plan(state(room = room(controlMode = "vote", you = you(false)))))
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE), t.actions, "a voter: Next goes away")
        sync.apply(plan(state(item = item(id = "i2", title = "Other"))))
        assertEquals("Other", t.metadata?.title)
        sync.apply(plan(state(), heard = false))
        assertNull(t.metadata)
        assertEquals(SessionPlaybackState.NONE, t.state)
        assertEquals(emptyList(), t.actions)
    }

    @Test
    fun theFirstPlanOfAPlayerWithoutTheSoundClearsEverything() {
        val t = FakeTarget()
        MediaSessionSync(t).apply(plan(state(), heard = false))
        assertNull(t.metadata)
        assertEquals(SessionPlaybackState.NONE, t.state)
        assertEquals(emptyList(), t.actions)
        assertEquals(listOf("metadata", "actions", "playbackState", "position"), t.log)
    }
}
