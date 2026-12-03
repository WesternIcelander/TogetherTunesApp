package io.siggi.togethertunes.desktop.media

import io.siggi.togethertunes.shared.viewmodel.SessionAction
import io.siggi.togethertunes.shared.viewmodel.SessionMetadata
import io.siggi.togethertunes.shared.viewmodel.SessionPlaybackState
import io.siggi.togethertunes.shared.viewmodel.SessionPosition
import org.freedesktop.dbus.DBusPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MprisModelTest {
    private var now = 0L
    private val model = MprisModel { now }
    private val song = SessionMetadata("Song", "Artist", "Album", "https://tt.example/media/m1/v/2/cover.jpg")

    @Test
    fun nothingShowsWhenEmpty() {
        assertEquals("Stopped", model.playbackStatus())
        assertEquals(mapOf("mpris:trackid" to DBusPath(MprisModel.NO_TRACK)), model.metadataMap().mapValues { it.value.value })
        val p = model.playerProperties()
        assertEquals(MprisModel.PLAYER_PROPERTIES.toSet(), p.keys)
        assertEquals(false, p["CanPlay"]!!.value)
        assertEquals(false, p["CanPause"]!!.value)
        assertEquals(false, p["CanGoNext"]!!.value)
        assertEquals(false, p["CanGoPrevious"]!!.value)
        assertEquals(false, p["CanSeek"]!!.value)
        assertEquals(true, p["CanControl"]!!.value)
        assertEquals(0L, p["Position"]!!.value)
        assertFalse(model.offers(SessionAction.PLAY))
    }

    @Test
    fun theSongItsTypesAndItsActions() {
        assertEquals(setOf("Metadata"), model.setMetadata(song))
        assertEquals(setOf("CanPlay", "CanPause", "CanGoNext"), model.setActions(listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT)))
        assertEquals(setOf("PlaybackStatus"), model.setPlaybackState(SessionPlaybackState.PLAYING))
        val m = model.metadataMap()
        assertEquals("o", m["mpris:trackid"]!!.sig)
        assertTrue((m["mpris:trackid"]!!.value as DBusPath).path.startsWith(MprisModel.TRACK_PREFIX))
        assertEquals("Song", m["xesam:title"]!!.value)
        assertEquals("as", m["xesam:artist"]!!.sig)
        assertEquals(listOf("Artist"), m["xesam:artist"]!!.value)
        assertEquals("Album", m["xesam:album"]!!.value)
        assertEquals("https://tt.example/media/m1/v/2/cover.jpg", m["mpris:artUrl"]!!.value)
        assertFalse("mpris:length" in m)
        assertEquals("a{sv}", model.playerProperty("Metadata")!!.sig)
        assertEquals("Playing", model.playbackStatus())
        assertTrue(model.offers(SessionAction.NEXT))
        // Without canSkip the plan has no Next.
        assertEquals(setOf("CanGoNext"), model.setActions(listOf(SessionAction.PLAY, SessionAction.PAUSE)))
        assertFalse(model.offers(SessionAction.NEXT))
        assertEquals(emptySet(), model.setActions(listOf(SessionAction.PLAY, SessionAction.PAUSE)))
    }

    @Test
    fun emptyArtistAndAlbumAndNoArtworkAreLeftOut() {
        model.setMetadata(SessionMetadata("Song", "", "", null))
        assertEquals(setOf("mpris:trackid", "xesam:title"), model.metadataMap().keys)
    }

    @Test
    fun mutedIsPausedAndClearedIsStopped() {
        model.setMetadata(song)
        model.setPlaybackState(SessionPlaybackState.PAUSED)
        assertEquals("Paused", model.playbackStatus())
        assertEquals(setOf("Metadata"), model.setMetadata(null))
        assertEquals("Stopped", model.playbackStatus())
        assertEquals(DBusPath(MprisModel.NO_TRACK), model.trackId())
        assertFalse(model.offers(SessionAction.PLAY))
    }

    @Test
    fun aNewSongGetsANewTrackId() {
        model.setMetadata(song)
        val first = model.trackId()
        assertEquals(emptySet(), model.setMetadata(song))
        assertEquals(first, model.trackId())
        model.setMetadata(song.copy(title = "Other"))
        assertNotEquals(first, model.trackId())
    }

    @Test
    fun positionMovesOnWhilePlayingAndTheLengthIsInTheMetadata() {
        model.setMetadata(song)
        model.setPlaybackState(SessionPlaybackState.PLAYING)
        val c = model.setPosition(SessionPosition(durationMs = 200_000.0, positionMs = 10_000.0))
        assertEquals(setOf("Metadata"), c.changed)
        assertFalse(c.seeked, "a new song starts without Seeked")
        assertEquals(200_000_000L, model.metadataMap()["mpris:length"]!!.value)
        assertEquals("x", model.metadataMap()["mpris:length"]!!.sig)
        assertEquals(10_000_000L, model.positionUs())
        now += 1_500_000_000L
        assertEquals(11_500_000L, model.positionUs())
        now += 1_000_000_000_000L
        assertEquals(200_000_000L, model.positionUs(), "clamped to the length")
        // Paused (muted): stands still; a new position of the same song is a Seeked.
        model.setPlaybackState(SessionPlaybackState.PAUSED)
        val again = model.setPosition(SessionPosition(durationMs = 200_000.0, positionMs = 30_000.0))
        assertEquals(emptySet(), again.changed)
        assertTrue(again.seeked)
        now += 5_000_000_000L
        assertEquals(30_000_000L, model.positionUs())
    }

    @Test
    fun positionIsNeverInPropertiesChanged() {
        model.setMetadata(song)
        assertEquals(setOf("Metadata", "PlaybackStatus"), model.changedProperties(setOf("Metadata", "Position", "PlaybackStatus")).keys)
    }

    @Test
    fun rootProperties() {
        val r = MprisModel.rootProperties()
        assertEquals("TogetherTunes", r["Identity"]!!.value)
        assertEquals("togethertunes-TogetherTunes", r["DesktopEntry"]!!.value)
        assertEquals(false, r["CanQuit"]!!.value)
        assertEquals(false, r["CanRaise"]!!.value)
        assertEquals(false, r["HasTrackList"]!!.value)
        assertEquals("as", r["SupportedUriSchemes"]!!.sig)
    }
}
