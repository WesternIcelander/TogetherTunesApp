package io.siggi.togethertunes.shared.listen

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.MediaUrls
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.player.FakeMediaLibrary
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.FakePlayerModel
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.sync.ClockEstimate
import io.siggi.togethertunes.shared.time.VirtualClock
import io.siggi.togethertunes.shared.time.VirtualClockDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A [ListenController] playing a room through [SignedMediaUrls] on fake AVPlayer-like players (scheduled
 * starts, no headers): it waits for the URLs, then starts in sync; a `403` from the player fetches new
 * URLs and plays on; a second `403` signs out.
 */
class SignedListenTest {
    private class Room(private val clock: VirtualClock, val offsetMs: Double) : ListenRoom {
        override val state = MutableStateFlow<RoomState?>(null)
        override val connected = MutableStateFlow(true)
        override val soundHolder = MutableStateFlow(SoundHolder.HERE)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val clockEstimate = MutableStateFlow<ClockEstimate?>(ClockEstimate(offsetMs, 20.0))
        override fun serverNow(): Double = offsetMs + clock.now
        override suspend fun setMode(mode: RoomMode) {
            this.mode.value = mode
        }
        override fun moveSoundHere() = Unit
        override fun checkConnection() = Unit
    }

    private class Env {
        val clock = VirtualClock(0.0)
        val room = Room(clock, 1_800_000_000_000.0)
        val library = FakeMediaLibrary(defaultDurationMs = 120_000.0)
        val factory = FakePlayerFactory(clock, FakePlayerModel(loadMs = 300.0, seekMs = 120.0, scheduledStart = true), library)
        val scope = CoroutineScope(SupervisorJob() + VirtualClockDispatcher(clock))
        var fetches = 0
        var rejected = 0
        val signed = SignedMediaUrls(
            baseUrl = BASE,
            fetcher = { itemId, ttl ->
                val n = ++fetches
                suspendCancellableCoroutine { c -> clock.schedule(200.0) { c.resume(Unit) } }
                MediaUrls(
                    expiresAt = (room.offsetMs + clock.now + ttl * 1000.0).toLong(),
                    mediaVersion = 1,
                    files = mapOf("audio.m4a" to "/media/$itemId/v/1/audio.m4a?sig=S$n"),
                )
            },
            scope = scope,
            now = { clock.now },
            wallClock = { room.offsetMs + clock.now },
            onRejected = { rejected++ },
        )
        val controller = ListenController(
            room = room,
            players = factory,
            media = signed::media,
            scope = scope,
            scheduler = clock,
            now = { clock.now },
            mediaFailed = signed::failed,
        ).also { c -> signed.onChange = c::refreshSources }

        fun run(ms: Double) {
            val end = clock.now + ms
            while (clock.now + 50 <= end) clock.advanceBy(50.0)
            clock.advanceTo(end)
        }

        fun playing() = factory.players.filter { it.source != null && !it.paused }

        fun drift(): Double {
            val p = playing().single()
            return p.heardPositionMs - positionAt(room.state.value!!.timeline, room.serverNow())
        }
    }

    private fun state(env: Env) = RoomState(
        version = 1,
        room = RoomInfo(id = "r1", name = "Room", controlMode = "open"),
        timeline = Timeline(TimelineState.PLAYING, "e1", (env.room.offsetMs - 20_000).toLong(), 0),
        current = CurrentEntry(
            entryId = "e1",
            item = RoomItem(id = "a1", kind = "audio", status = "ready", durationMs = 120_000, audioUrl = "/media/a1/v/1/audio.m4a"),
        ),
    )

    @Test
    fun waitsForTheUrlsThenPlaysInSyncAndRecoversFromA403() {
        val env = Env()
        env.controller.start()
        env.room.state.value = state(env)
        env.run(100.0)
        assertEquals(1, env.fetches)
        assertTrue(env.factory.players.none { it.source != null }, "nothing to load yet")
        env.run(2000.0)
        val p = env.playing().single()
        val src = p.source as MediaSource.Url
        assertEquals("$BASE/media/a1/v/1/audio.m4a?sig=S1", src.url)
        assertEquals(emptyMap(), src.headers)
        assertTrue(abs(env.drift()) < 1.0, "in sync: ${env.drift()}")
        assertFalse("S1" in env.controller.debugNow().lines().joinToString("\n"), "no sig on the debug screen")

        // The server refuses the URL (revoked or expired): new ones, and it plays on in sync.
        p.fail(PlayerError(PlayerError.Kind.HTTP, 403))
        env.run(2000.0)
        assertEquals(2, env.fetches)
        val again = env.playing().single()
        assertEquals("$BASE/media/a1/v/1/audio.m4a?sig=S2", (again.source as MediaSource.Url).url)
        assertTrue(abs(env.drift()) < 1.0, "in sync again: ${env.drift()}")
        assertEquals(0, env.rejected)

        // Refused again: the session is refused (signed out), nothing plays.
        again.fail(PlayerError(PlayerError.Kind.HTTP, 403))
        env.run(1000.0)
        assertEquals(1, env.rejected)
        assertTrue(env.playing().isEmpty())
        env.controller.close()
    }

    private companion object {
        const val BASE = "https://tunes.example"
    }
}
