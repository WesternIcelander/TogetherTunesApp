package io.siggi.togethertunes.android.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerChoiceTest {
    private fun p(loaded: Boolean = true, video: Boolean = false, playing: Boolean = true, gain: Double = 1.0) =
        PlayerCandidate(loaded, video, playing, gain)

    @Test
    fun nothingLoadedShowsNothing() {
        assertNull(pickVideo(emptyList()))
        assertNull(pickMain(emptyList()))
        assertNull(pickVideo(listOf(p(loaded = false, video = true))))
        assertNull(pickMain(listOf(p(loaded = false))))
    }

    @Test
    fun anAudioPlayerIsHeardButNotShown() {
        val players = listOf(p(video = false))
        assertNull(pickVideo(players))
        assertEquals(0, pickMain(players))
    }

    @Test
    fun duringACrossfadeTheLouderOneWins() {
        // Video → video (a refreshed URL): the outgoing one until the incoming one is louder.
        assertEquals(0, pickVideo(listOf(p(video = true, gain = 0.7), p(video = true, gain = 0.3))))
        assertEquals(1, pickVideo(listOf(p(video = true, gain = 0.3), p(video = true, gain = 0.7))))
        // Video → audio only: the picture stays on the video player until it's emptied; the audio is heard.
        val toAudio = listOf(p(video = true, gain = 0.2), p(video = false, gain = 0.8))
        assertEquals(0, pickVideo(toAudio))
        assertEquals(1, pickMain(toAudio))
    }

    @Test
    fun aPausedPlayerCountsBelowPlayingOnes() {
        // The preload (paused, full gain) doesn't take the picture from the playing one.
        assertEquals(1, pickVideo(listOf(p(video = true, playing = false, gain = 1.0), p(video = true, gain = 0.01))))
        // A paused room still shows its picture and is still the session's player.
        assertEquals(0, pickVideo(listOf(p(video = true, playing = false))))
        assertEquals(0, pickMain(listOf(p(playing = false))))
    }

    @Test
    fun tiesGoToTheOlderPlayer() {
        assertEquals(0, pickMain(listOf(p(gain = 0.5), p(gain = 0.5))))
        assertEquals(0, pickVideo(listOf(p(video = true, playing = false), p(video = true, playing = false))))
    }
}
