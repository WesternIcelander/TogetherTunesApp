package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.room.RoomView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The web's `listensync.test.mjs` cases for `chooseSource`, SeekGuard and SwitchGate, ported, plus the
 * app's [ChosenSourceResolver], [maxGainDbOf] and the audio-only toggle.
 */
class SourceChoiceTest {
    private val audioItem = RoomItem(
        id = "a", kind = "audio", presentAsAudio = true, audioUrl = "/media/a/audio.m4a",
        originalUrl = "/media/a/original", originalGainDb = -3.2, originalType = "audio/flac",
    )
    private val videoItem = RoomItem(id = "v", kind = "video", audioUrl = "/media/v/audio.m4a", videoUrl = "/media/v/mezz.mp4")
    private val yes = { _: String -> true }
    private val no = { _: String -> false }

    @Test
    fun anAudioItemWithAPlayableOriginalPlaysTheOriginalWithItsGain() {
        assertEquals(ChosenSource("/media/a/original", -3.2, video = false, original = true), chooseSource(audioItem, yes, false))
    }

    @Test
    fun aPlayerThatCantAmplifyPlaysAudioM4aForAnOriginalWithAPositiveGain() {
        val loud = audioItem.copy(originalGainDb = -3.2)
        val quiet = audioItem.copy(originalGainDb = 2.5)
        // Negative gain: the original, its gain applied by the player.
        assertEquals(ChosenSource("/media/a/original", -3.2, false, true), chooseSource(loud, yes, false, false, DIRECT_MAX_GAIN_DB))
        // Positive gain: the gain can't exceed 1, so the loudness-normalised audio.m4a, with the reason.
        assertEquals(
            ChosenSource("/media/a/audio.m4a", 0.0, false, false, originalSkippedGainDb = 2.5),
            chooseSource(quiet, yes, false, false, DIRECT_MAX_GAIN_DB),
        )
        // Exactly 0 dB or no gain: the original.
        assertTrue(chooseSource(audioItem.copy(originalGainDb = 0.0), yes, false, false, DIRECT_MAX_GAIN_DB)!!.original)
        assertTrue(chooseSource(audioItem.copy(originalGainDb = null), yes, false, false, DIRECT_MAX_GAIN_DB)!!.original)
        // No limit (the default): the original with its positive gain.
        assertEquals(ChosenSource("/media/a/original", 2.5, false, true), chooseSource(quiet, yes, false))
        // A player that amplifies up to 6 dB takes 2.5 dB.
        assertTrue(chooseSource(quiet, yes, false, false, maxGainDbOf(2.0))!!.original)
        // No audio.m4a to fall back to: the original anyway.
        assertEquals("/media/a/original", chooseSource(quiet.copy(audioUrl = null), yes, false, false, DIRECT_MAX_GAIN_DB)!!.url)
        assertEquals(0.0, DIRECT_MAX_GAIN_DB)
    }

    @Test
    fun aTypeThePlayerCantPlayOrAGivenUpOriginalFallsBackToAudioM4a() {
        val fallback = ChosenSource("/media/a/audio.m4a", 0.0, video = false, original = false)
        assertEquals(fallback, chooseSource(audioItem, no, false))
        assertEquals(fallback, chooseSource(audioItem, yes, true))
        var asked: String? = null
        chooseSource(audioItem, { asked = it; true }, false)
        assertEquals("audio/flac", asked)
    }

    @Test
    fun noOriginalOfferedPlaysAudioM4aAndNoTypeTrustsTheServer() {
        val plain = audioItem.copy(originalUrl = null, originalGainDb = null, originalType = null)
        assertEquals("/media/a/audio.m4a", chooseSource(plain, yes, false)!!.url)
        assertEquals("/media/a/original", chooseSource(audioItem.copy(originalType = null), no, false)!!.url)
        assertEquals(0.0, chooseSource(audioItem.copy(originalGainDb = null), yes, false)!!.gainDb)
    }

    @Test
    fun videoItemsPlayMezzWithThePictureAndPresentAsAudioPlaysAudioM4a() {
        assertEquals(ChosenSource("/media/v/mezz.mp4", 0.0, video = true, original = false), chooseSource(videoItem, yes, false))
        assertEquals(
            ChosenSource("/media/v/audio.m4a", 0.0, video = false, original = false),
            chooseSource(videoItem.copy(presentAsAudio = true), yes, false),
        )
    }

    @Test
    fun anItemThatIsntReadyHasNoSource() {
        assertNull(chooseSource(RoomItem(id = "x", kind = "audio"), yes, false))
    }

    @Test
    fun audioOnlyModePlaysAudioM4aForVideosAndLeavesAudioItemsAlone() {
        assertEquals(ChosenSource("/media/v/audio.m4a", 0.0, false, false), chooseSource(videoItem, yes, false, audioOnly = true))
        assertEquals("/media/v/mezz.mp4", chooseSource(videoItem, yes, false, audioOnly = false)!!.url)
        assertEquals(ChosenSource("/media/a/original", -3.2, false, true), chooseSource(audioItem, yes, false, audioOnly = true))
    }

    @Test
    fun anAudioOnlyRoomsEntryPlaysItsAudioOnlyFileInEitherMode() {
        // The server sends an audio-only entry's item without videoUrl, its audioUrl the audio-only file.
        val entryItem = RoomItem(id = "v", kind = "video", audioUrl = "/media/v/v/3/audio-only.m4a", durationMs = 61_000)
        for (audioOnly in listOf(false, true)) {
            assertEquals(ChosenSource("/media/v/v/3/audio-only.m4a", 0.0, false, false), chooseSource(entryItem, yes, false, audioOnly))
        }
    }

    @Test
    fun anOriginalIsGivenUpAfterTwoHardSeeksWithin10sDidntHoldIt() {
        val g = SeekGuard()
        assertTrue(g.hardSeek(1000.0))
        assertTrue(g.hardSeek(5000.0))
        assertFalse(g.hardSeek(9000.0)) // a third within 10 s of the first two
        val h = SeekGuard()
        assertTrue(h.hardSeek(1000.0))
        assertTrue(h.hardSeek(5000.0))
        assertTrue(h.hardSeek(11_000.0)) // the first is older than 10 s
        assertFalse(h.hardSeek(14_000.0))
    }

    @Test
    fun reAnchoringResetsTheCount() {
        val g = SeekGuard()
        g.hardSeek(1000.0)
        g.hardSeek(2000.0)
        g.reset()
        assertTrue(g.hardSeek(3000.0))
    }

    @Test
    fun theSwitchGateCrossfadesAfter3SteadyTicksAtLeast200msApart() {
        val g = SwitchGate(0.0)
        assertFalse(g.sample(100.0, null)) // loading
        assertFalse(g.sample(250.0, 10.0))
        assertFalse(g.sample(300.0, 5.0)) // too soon after the last: not counted
        assertFalse(g.sample(500.0, -20.0))
        assertTrue(g.sample(750.0, 40.0))
    }

    @Test
    fun aDriftAbove40msOrNotPlayingRestartsTheCount() {
        val g = SwitchGate(0.0)
        g.sample(250.0, 10.0)
        g.sample(500.0, 10.0)
        assertFalse(g.sample(750.0, 41.0))
        assertFalse(g.sample(1000.0, 10.0))
        assertFalse(g.sample(1250.0, null))
        assertFalse(g.sample(1500.0, 10.0))
        assertFalse(g.sample(1750.0, 10.0))
        assertTrue(g.sample(2000.0, 10.0))
    }

    @Test
    fun seekModeCountsDriftWithinIts60msBandAsSteady() {
        val g = SwitchGate(0.0, SEEK_MODE_MS)
        assertFalse(g.sample(250.0, 55.0))
        assertFalse(g.sample(500.0, -60.0))
        assertTrue(g.sample(750.0, 50.0))
        val r = SwitchGate(0.0)
        assertFalse(r.sample(250.0, 55.0))
        assertFalse(r.sample(500.0, 55.0))
        assertFalse(r.sample(750.0, 55.0))
    }

    @Test
    fun after3sItCrossfadesIfThePlayerPlaysNeverWhileItDoesnt() {
        val g = SwitchGate(1000.0)
        assertFalse(g.sample(3999.0, 300.0))
        assertFalse(g.sample(4000.0, null))
        assertTrue(g.sample(4250.0, 300.0))
        assertEquals(150.0, CROSSFADE_MS)
    }

    @Test
    fun theResolverTurnsTheChoiceIntoAMediaSource() {
        val seen = mutableListOf<ChosenSource>()
        val r = ChosenSourceResolver(canPlay = { it == "audio/mpeg" }, maxGainDb = DIRECT_MAX_GAIN_DB) { item, chosen ->
            seen += chosen
            if (item.id == "gone") null else MediaSource.Url("https://tt.example" + chosen.url, mapOf("Authorization" to "Bearer t"), chosen.video)
        }
        val mp3 = audioItem.copy(originalType = "audio/mpeg")
        assertEquals(
            PlaySource(MediaSource.Url("https://tt.example/media/a/original", mapOf("Authorization" to "Bearer t")), -3.2, original = true),
            r.sourceFor("e1", mp3, SourceChoice()),
        )
        // FLAC isn't playable here; a given-up original; audio-only mode.
        assertEquals("https://tt.example/media/a/audio.m4a", (r.sourceFor("e1", audioItem, SourceChoice())!!.media as MediaSource.Url).url)
        assertFalse(r.sourceFor("e1", mp3, SourceChoice(avoidOriginal = true))!!.original)
        val v = r.sourceFor("e1", videoItem, SourceChoice(audioOnly = true))!!
        assertFalse(v.video)
        assertTrue(r.sourceFor("e1", videoItem, SourceChoice())!!.video)
        // The skipped gain travels along; no media for the choice → no source.
        assertEquals(2.5, r.sourceFor("e1", mp3.copy(originalGainDb = 2.5), SourceChoice())!!.originalSkippedGainDb)
        assertNull(r.sourceFor("e1", audioItem.copy(id = "gone"), SourceChoice()))
        assertNull(r.sourceFor("e1", RoomItem(id = "x", kind = "audio"), SourceChoice()))
    }

    @Test
    fun maxGainInDb() {
        assertEquals(0.0, maxGainDbOf(1.0))
        assertEquals(6.0206, maxGainDbOf(2.0), 1e-4)
        assertEquals(Double.POSITIVE_INFINITY, maxGainDbOf(Double.POSITIVE_INFINITY))
        assertEquals(DIRECT_MAX_GAIN_DB, maxGainDbOf(0.0))
    }

    @Test
    fun audioOnlyRoomsHideTheToggle() {
        fun view(audioOnlyRoom: Boolean) = RoomView.of(
            RoomState(
                version = 1,
                room = RoomInfo(id = "r1", name = "Room", controlMode = "open", settings = RoomSettings(audioOnly = audioOnlyRoom)),
                timeline = Timeline(TimelineState.IDLE, null, 0, 0),
            ),
        )
        assertEquals(AudioOnlyToggle(shown = true, enabled = true, checked = false), audioOnlyToggle(view(false), false, false))
        assertEquals(AudioOnlyToggle(shown = true, enabled = true, checked = true), audioOnlyToggle(view(false), true, false))
        assertFalse(audioOnlyToggle(view(true), false, false).shown)
        assertFalse(audioOnlyToggle(view(true), true, false).shown)
        // Requests-only mode: shown but disabled (nothing plays); no room: disabled.
        assertEquals(AudioOnlyToggle(shown = true, enabled = false, checked = false), audioOnlyToggle(view(false), false, true))
        assertFalse(audioOnlyToggle(null, false, false).enabled)
    }
}
