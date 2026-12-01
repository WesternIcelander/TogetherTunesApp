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

    private fun input(s: RoomState?, heard: Boolean = true, muted: Boolean = false, serverNow: Double = 12_000.0, elsewhere: Boolean = false) =
        SessionInput(s, heard, muted, serverNow, { MediaSessionRules.absoluteUrl(it, origin) }, soundElsewhere = elsewhere)

    private fun plan(s: RoomState?, heard: Boolean = true, muted: Boolean = false, serverNow: Double = 12_000.0) =
        MediaSessionRules.sessionPlan(input(s, heard, muted, serverNow))

    /** The sound elsewhere: another window of the person holds it (this one isn't heard). */
    private fun elsewhere(s: RoomState?, muted: Boolean = false, serverNow: Double = 12_000.0, holderMuted: Boolean? = null) =
        MediaSessionRules.sessionPlan(input(s, heard = false, muted = muted, serverNow = serverNow, elsewhere = true).copy(holderMuted = holderMuted))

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

    // ---- The sound elsewhere (PLAN.md A9; deviates from mediasession.ts) ----

    @Test
    fun elsewhereTheRoomsEntryShowsAsTheHeardPlayerWould() {
        val p = elsewhere(state())
        assertEquals(plan(state()).metadata, p.metadata)
        assertEquals(SessionPosition(200_000.0, 7_000.0, 1.0), p.position)
        assertEquals(SessionPlaybackState.PLAYING, p.playbackState)
        assertEquals(true, p.soundElsewhere)
        assertEquals(false, plan(state()).soundElsewhere)
        assertNotEquals(plan(state()).positionKey, p.positionKey, "the position is sent again when the sound moves")
    }

    @Test
    fun elsewhereTheStateIsTheRoomsNotTheMute() {
        assertEquals(SessionPlaybackState.PLAYING, elsewhere(state(), muted = true).playbackState, "this window's mute plays no part")
        val paused = elsewhere(state(timeline = Timeline("paused", "e1", anchorPositionMs = 30_000)))
        assertEquals(SessionPlaybackState.PAUSED, paused.playbackState)
        assertEquals(30_000.0, paused.position?.positionMs)
        assertNotNull(paused.metadata)
        assertNotEquals(elsewhere(state()).positionKey, paused.positionKey)
    }

    @Test
    fun elsewherePlayPauseAndNextOnlyWithThePermission() {
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT), elsewhere(state()).actions)
        val voter = elsewhere(state(room = room(controlMode = "vote", you = you(false))))
        assertNotNull(voter.metadata, "the metadata still shows")
        assertEquals(emptyList(), voter.actions, "no Play / Pause while the holder's mute isn't known, no Next")
        assertEquals(SessionPlaybackState.PLAYING, voter.playbackState)
        assertEquals(emptyList(), elsewhere(state(room = room(you = you(true, RoomRestriction("ban"))))).actions, "restricted")
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT), elsewhere(state(room = room(controlMode = "vote", you = you(true)))).actions)
    }

    @Test
    fun elsewhereNothingPlaysAloneOrLeftIsEmpty() {
        val empty = SessionPlan.EMPTY
        assertEquals(empty, elsewhere(null), "the room was left")
        assertEquals(empty, elsewhere(state(item = null)))
        assertEquals(empty, elsewhere(state(timeline = Timeline("idle"))))
        assertEquals(empty, elsewhere(state(room = room(alone = true))), "alone mode has the sound here")
        assertEquals(empty, plan(state(), heard = false), "unknown: still empty")
    }

    @Test
    fun syncFollowsTheSoundMovingAwayAndBack() {
        val t = FakeTarget()
        val sync = MediaSessionSync(t)
        sync.apply(plan(state()))
        val n = t.log.size
        sync.apply(elsewhere(state()))
        assertEquals("Song", t.metadata?.title)
        assertEquals(listOf("position"), t.log.drop(n), "the same song, state and actions: only the position again")
        sync.apply(elsewhere(state(room = room(controlMode = "vote", you = you(false)))))
        assertEquals(emptyList(), t.actions)
        sync.apply(elsewhere(null))
        assertNull(t.metadata)
        assertEquals(SessionPlaybackState.NONE, t.state)
    }

    // ---- The remote mute (PLAN.md A9: `sound.mute` / `sound.muted`) ----

    private val voterState get() = state(room = room(controlMode = "vote", you = you(false)))

    @Test
    fun remoteMuteForPeopleWhoMayNotPauseOnceTheHoldersMuteIsKnown() {
        val unknown = elsewhere(voterState)
        assertEquals(emptyList(), unknown.actions)
        assertEquals(true, unknown.remoteMute)
        val unmuted = elsewhere(voterState, holderMuted = false)
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE), unmuted.actions, "Play / Pause, no Next")
        assertEquals(SessionPlaybackState.PLAYING, unmuted.playbackState)
        assertEquals(true, unmuted.remoteMute)
        assertEquals(true, unmuted.roomPlaying)
        val muted = elsewhere(voterState, holderMuted = true)
        assertEquals(SessionPlaybackState.PAUSED, muted.playbackState, "the holder's mute shows as paused")
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE), muted.actions)
        assertEquals(true, muted.roomPlaying, "the room still plays (iOS keeps its silence)")
        assertNotEquals(unmuted.positionKey, muted.positionKey)
        val pausedRoom = elsewhere(
            state(room = room(controlMode = "vote", you = you(false)), timeline = Timeline("paused", "e1", anchorPositionMs = 3_000)),
            holderMuted = false,
        )
        assertEquals(SessionPlaybackState.PAUSED, pausedRoom.playbackState, "a paused room shows paused")
        assertEquals(false, pausedRoom.roomPlaying)
        assertEquals(SessionPlaybackState.PLAYING, elsewhere(voterState, muted = true, holderMuted = false).playbackState, "this window's mute plays no part")
        val restricted = elsewhere(state(room = room(you = you(true, RoomRestriction("ban")))), holderMuted = false)
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE), restricted.actions, "restricted: the remote mute, no Next")
        assertEquals(true, restricted.remoteMute)
    }

    @Test
    fun peopleWhoMayPauseStillPauseTheRoom() {
        val p = elsewhere(state(), holderMuted = true)
        assertEquals(false, p.remoteMute)
        assertEquals(SessionPlaybackState.PLAYING, p.playbackState, "the room's state, not the holder's mute")
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT), p.actions)
        val heard = MediaSessionRules.sessionPlan(input(voterState).copy(holderMuted = true))
        assertEquals(false, heard.remoteMute, "the heard player: its own mute")
        assertEquals(SessionPlaybackState.PLAYING, heard.playbackState)
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE), heard.actions)
    }
}
