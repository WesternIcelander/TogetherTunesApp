package io.siggi.togethertunes.desktop.media

import io.siggi.togethertunes.desktop.media.DesktopMediaControls.Companion.Platform
import io.siggi.togethertunes.shared.viewmodel.MediaSessionTarget
import io.siggi.togethertunes.shared.viewmodel.SessionAction
import io.siggi.togethertunes.shared.viewmodel.SessionMetadata
import io.siggi.togethertunes.shared.viewmodel.SessionPlan
import io.siggi.togethertunes.shared.viewmodel.SessionPlaybackState
import io.siggi.togethertunes.shared.viewmodel.SessionPosition
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopMediaControlsTest {
    private val song = SessionMetadata("Song", "Artist", "Room", null)
    private val playing = SessionPlan(
        metadata = song,
        playbackState = SessionPlaybackState.PLAYING,
        actions = listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT),
    )

    private class Recorder : MediaSessionTarget {
        val calls = mutableListOf<String>()

        override fun showMetadata(metadata: SessionMetadata?) {
            calls += "metadata ${metadata?.title}"
        }

        override fun showPlaybackState(state: SessionPlaybackState) {
            calls += "state $state"
        }

        override fun showActions(actions: List<SessionAction>) {
            calls += "actions $actions"
        }

        override fun showPosition(position: SessionPosition?) {
            calls += "position $position"
        }
    }

    @Test
    fun theControlsOfEachPlatform() {
        assertEquals(Platform.WINDOWS, DesktopMediaControls.platform("Windows 11"))
        assertEquals(Platform.LINUX, DesktopMediaControls.platform("Linux"))
        assertEquals(Platform.LINUX, DesktopMediaControls.platform("FreeBSD"))
        assertEquals(Platform.OTHER, DesktopMediaControls.platform("Mac OS X"))
        // Elsewhere nothing starts (the Mac app is the SwiftUI one).
        val none = DesktopMediaControls.start(Platform.OTHER)
        none.show(null, playing)
        none.close()
    }

    @Test
    fun everyTargetAndTheTrayGetThePlanAndNoFrameClearsThem() {
        val a = Recorder()
        val b = Recorder()
        val tray = mutableListOf<SessionPlan>()
        val c = DesktopMediaControls(listOf(a, b), { tray += it }, emptyList(), null)
        // Without a frame nothing shows, whatever the plan.
        c.show(null, playing)
        assertEquals(listOf("metadata null", "actions []", "state NONE", "position null"), a.calls)
        assertEquals(a.calls, b.calls)
        assertEquals(listOf(SessionPlan.EMPTY), tray)
    }

    @Test
    fun noFrameIsAnEmptyPlan() = runBlocking {
        assertEquals(listOf(null to SessionPlan.EMPTY), DesktopMediaControls.plans(flowOf(null, null)).toList())
        assertEquals(emptyList(), DesktopMediaControls.plans(emptyFlow()).toList())
    }

    @Test
    fun trayMenuFollowsThePlan() {
        val empty = TrayMenuState.of(SessionPlan.EMPTY)
        assertEquals(TrayMenuState("Play", null, false, "TogetherTunes"), empty)
        assertEquals(TrayMenuState("Pause", SessionAction.PAUSE, true, "Song – Artist"), TrayMenuState.of(playing))
        // Muted: shown as paused, Play unmutes.
        val muted = TrayMenuState.of(playing.copy(playbackState = SessionPlaybackState.PAUSED))
        assertEquals("Play", muted.playPauseLabel)
        assertEquals(SessionAction.PLAY, muted.playPauseAction)
        // Without canSkip there's no Next; without an artist the tooltip is the title.
        val noSkip = TrayMenuState.of(playing.copy(metadata = song.copy(artist = ""), actions = listOf(SessionAction.PLAY, SessionAction.PAUSE)))
        assertEquals(false, noSkip.nextEnabled)
        assertEquals("Song", noSkip.tooltip)
        assertNull(TrayMenuState.of(playing.copy(actions = emptyList())).playPauseAction)
    }

    /**
     * The sound elsewhere (PLAN.md A9): the room's song shows on MPRIS, the Windows controls and the tray without any
     * audio here; Play / Pause (pausing the room) with the permission, only the song without it.
     */
    @Test
    fun theSoundElsewhereShowsTheRoomWithoutAudio() {
        val elsewhere = playing.copy(soundElsewhere = true, position = SessionPosition(200_000.0, 7_000.0), positionKey = "e1|e")
        val mpris = MprisModel { 0L }
        val sync = io.siggi.togethertunes.shared.viewmodel.MediaSessionSync(object : MediaSessionTarget {
            override fun showMetadata(metadata: SessionMetadata?) { mpris.setMetadata(metadata) }
            override fun showPlaybackState(state: SessionPlaybackState) { mpris.setPlaybackState(state) }
            override fun showActions(actions: List<SessionAction>) { mpris.setActions(actions) }
            override fun showPosition(position: SessionPosition?) { mpris.setPosition(position) }
        })
        sync.apply(elsewhere)
        assertEquals("Playing", mpris.playbackStatus())
        assertEquals("Song", mpris.metadataMap()["xesam:title"]!!.value)
        assertEquals(true, mpris.playerProperty("CanPause")!!.value)
        assertEquals(true, mpris.playerProperty("CanGoNext")!!.value)
        assertEquals(TrayMenuState("Pause", SessionAction.PAUSE, true, "Song – Artist"), TrayMenuState.of(elsewhere))
        // The room paused there.
        sync.apply(elsewhere.copy(playbackState = SessionPlaybackState.PAUSED, positionKey = "e1|s|e"))
        assertEquals("Paused", mpris.playbackStatus())
        // Without the right to pause: the song shows, no buttons.
        val noRight = elsewhere.copy(actions = emptyList())
        sync.apply(noRight)
        assertEquals("Song", mpris.metadataMap()["xesam:title"]!!.value)
        assertEquals(false, mpris.playerProperty("CanPlay")!!.value)
        assertEquals(false, mpris.playerProperty("CanPause")!!.value)
        assertEquals(false, mpris.playerProperty("CanGoNext")!!.value)
        assertNull(TrayMenuState.of(noRight).playPauseAction)
        assertEquals(false, TrayMenuState.of(noRight).nextEnabled)
        // Left: cleared.
        sync.apply(SessionPlan.EMPTY)
        assertEquals("Stopped", mpris.playbackStatus())
    }
}
