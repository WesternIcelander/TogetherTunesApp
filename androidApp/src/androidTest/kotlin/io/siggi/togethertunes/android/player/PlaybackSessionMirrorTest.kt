package io.siggi.togethertunes.android.player

import android.os.SystemClock
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The media session's player while the sound is elsewhere (PLAN.md A9): it mirrors the room from [NowPlaying] alone,
 * with no player here (ready, playing or paused as the room, the title, duration and a moving position), offers the
 * plan's buttons and hands them to the controls without touching the players.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackSessionMirrorTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private class Controls(override val canPlayPause: Boolean, override val canNext: Boolean) : PlaybackControls {
        val log = mutableListOf<String>()
        override fun play() { log += "play" }
        override fun pause() { log += "pause" }
        override fun next() { log += "next" }
    }

    private fun <T> main(block: () -> T): T {
        var r: Result<T>? = null
        instrumentation.runOnMainSync { r = runCatching(block) }
        return r!!.getOrThrow()
    }

    @Test
    fun theMirrorShowsTheRoomAndHandsItsButtonsOn() {
        val context = instrumentation.targetContext
        val player = main { PlaybackSessionPlayer(ExoPlatformPlayerFactory(context), "TogetherTunes") }
        val controls = Controls(canPlayPause = true, canNext = true)
        val now = SystemClock.elapsedRealtime()
        main {
            player.controls = controls
            player.nowPlaying = NowPlaying(
                title = "Song", artist = "Band", album = "Lounge", playing = true,
                remote = true, durationMs = 200_000, positionMs = 7_000, positionAtRealtimeMs = now,
            )
        }
        main {
            assertEquals(Player.STATE_READY, player.playbackState)
            assertTrue(player.playWhenReady)
            assertTrue(player.isPlaying)
            assertEquals("Song", player.mediaMetadata.title.toString())
            assertEquals("Band", player.mediaMetadata.artist.toString())
            assertEquals(200_000L, player.duration)
            val p = player.currentPosition
            assertTrue(p in 7_000L..12_000L, "position $p")
            assertTrue(player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
            assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
            assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
            assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
            // The session's buttons go to the room's controls.
            player.pause()
            player.seekToNext()
        }
        main { assertEquals(listOf("pause", "next"), controls.log) }

        // The room paused: shown as paused, the position stays.
        main {
            player.nowPlaying = player.nowPlaying.copy(playing = false, positionMs = 30_000, positionAtRealtimeMs = SystemClock.elapsedRealtime())
        }
        main {
            assertFalse(player.isPlaying)
            assertEquals(Player.STATE_READY, player.playbackState)
            assertEquals(30_000L, player.currentPosition)
            player.play()
        }
        main { assertEquals(listOf("pause", "next", "play"), controls.log) }

        // Without the right to pause: the song shows, no Play / Pause or Next.
        main { player.controls = Controls(canPlayPause = false, canNext = false) }
        main {
            assertEquals("Song", player.mediaMetadata.title.toString())
            assertFalse(player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
            assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        }

        // The room left (or the sound came here with nothing loaded yet): no mirror, idle.
        main {
            player.controls = null
            player.nowPlaying = NowPlaying()
        }
        main { assertEquals(Player.STATE_IDLE, player.playbackState) }
    }

    @Test
    fun theMirroredPositionMovesOnlyWhilePlayingAndStopsAtTheEnd() {
        val np = NowPlaying(playing = true, remote = true, durationMs = 10_000, positionMs = 4_000, positionAtRealtimeMs = 1_000)
        assertEquals(4_000L, np.positionAt(1_000))
        assertEquals(6_500L, np.positionAt(3_500))
        assertEquals(10_000L, np.positionAt(60_000))
        assertEquals(4_000L, np.copy(playing = false).positionAt(60_000))
        assertEquals(64_000L, np.copy(durationMs = null).positionAt(61_000))
    }
}
