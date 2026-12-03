package io.siggi.togethertunes.desktop.player

import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.PlayerEvent
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A player whose mpv didn't start reports a player error on every load, later on its thread. */
class FailedPlatformPlayerTest {
    private val queue = ArrayDeque<() -> Unit>()
    private fun drain() { while (queue.isNotEmpty()) queue.removeFirst()() }

    @Test
    fun loadFailsWithTheError() {
        val failure = PlayerError(PlayerError.Kind.OTHER, message = "mpv: mpv_create failed")
        val p = FailedPlatformPlayer(failure) { queue.addLast { it.run() } }
        val events = mutableListOf<PlayerEvent>()
        p.listener = io.siggi.togethertunes.shared.player.PlayerListener { _, e -> events += e }
        p.load(MediaSource.File("/nonexistent.m4a", hasVideo = false))
        assertNull(p.error, "not from inside the call")
        assertTrue(events.isEmpty())
        drain()
        assertEquals(failure, p.error)
        assertEquals(listOf<PlayerEvent>(PlayerEvent.Error(failure)), events)
        assertTrue(p.paused)

        // An unload before the event comes cancels it.
        events.clear()
        p.load(MediaSource.File("/nonexistent.m4a", hasVideo = false))
        p.unload()
        drain()
        assertTrue(events.isEmpty())
        assertNull(p.error)
    }
}
