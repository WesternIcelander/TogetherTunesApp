package io.siggi.togethertunes.shared.listen

import io.siggi.togethertunes.shared.alone.AloneCopy
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.player.FakeMediaLibrary
import io.siggi.togethertunes.shared.player.FakePlayer
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.FakePlayerOp
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.room.ForkPlay
import io.siggi.togethertunes.shared.room.RoomLink
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.sync.ClockEstimate
import io.siggi.togethertunes.shared.time.VirtualClock
import io.siggi.togethertunes.shared.time.VirtualClockDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The room fork while the connection is lost (PLAN.md A10), end to end on the fake player: a fake room socket, a
 * virtual clock, [ForkingRoom] in front of a [ListenController]. The connection drops and comes back mid-song, between
 * songs (during the gap) and after the fork has run out; local copies play, the rest is skipped, a file that fails is
 * skipped, the fork's songs are offline plays, and the fork's copy is what "Switch to alone mode" takes.
 */
class ForkingRoomTest {
    private class FakeSocket(private val clock: VirtualClock, val offsetMs: Double) : ListenRoom {
        override val state = MutableStateFlow<RoomState?>(null)
        override val connected = MutableStateFlow(true)
        override val soundHolder = MutableStateFlow(SoundHolder.HERE)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val clockEstimate = MutableStateFlow<ClockEstimate?>(ClockEstimate(offsetMs, 20.0))

        override fun serverNow(): Double = offsetMs + clock.now

        override suspend fun setMode(mode: RoomMode) {
            this.mode.value = mode
        }

        override fun moveSoundHere() {}

        override fun checkConnection() {}
    }

    private class Env(local: Set<String>, connected: Boolean = true) {
        val clock = VirtualClock(0.0)
        val socket = FakeSocket(clock, 1_800_000_000_000.0).also { it.connected.value = connected }
        val library = FakeMediaLibrary()
        val factory = FakePlayerFactory(clock, library = library)
        val scope = CoroutineScope(SupervisorJob() + VirtualClockDispatcher(clock))
        val forking = ForkingRoom(socket, scope, clock)
        val local = local.toMutableSet()
        val pending = mutableSetOf<String>()
        val plays = mutableListOf<ForkPlay>()
        val controller = ListenController(
            room = forking,
            players = factory,
            media = { item, chosen ->
                bearerMedia(BASE) { null }(item, chosen)?.also { m ->
                    item.durationMs?.let { library.durations[(m as MediaSource.Url).url] = it.toDouble() }
                }
            },
            scope = scope,
            scheduler = clock,
            now = { clock.now },
        )

        init {
            forking.local = { _, item -> if (item.id in pending) null else item.id in this.local }
            controller.onMediaFailed = forking::failed
            forking.onPlayed = { plays += it }
            forking.start()
            controller.start()
        }

        /** Now on the server clock, plus [ms]. */
        fun s(ms: Double = 0.0): Long = (socket.serverNow() + ms).toLong()

        fun run(ms: Double) {
            val end = clock.now + ms
            while (clock.now + 50 <= end) clock.advanceBy(50.0)
            clock.advanceTo(end)
        }

        private fun audible(p: FakePlayer) = !p.released && p.source != null && !p.paused && !p.ended && p.error == null && p.gain > 0.0

        fun player(): FakePlayer = factory.players.first { audible(it) }

        /** What is heard now (the playing player's file and position), or null when nothing plays. */
        fun heard(): Pair<String, Double>? {
            val p = factory.players.firstOrNull { audible(it) } ?: return null
            val url = (p.source as MediaSource.Url).url
            return url.substringAfter("/media/").substringBefore('/') to p.heardPositionMs
        }

        /** The heard position's distance from the shown (forked or live) timeline. */
        fun drift(): Double = player().heardPositionMs - positionAt(forking.state.value!!.timeline, socket.serverNow())

        fun loads(): List<String> = factory.players.flatMap { p -> p.ops.filterIsInstance<FakePlayerOp.Load>().map { it.source } }
            .map { it.substringAfter("/media/").substringBefore('/') }
    }

    private fun song(id: String, durationMs: Long = 20_000) =
        RoomItem(id = id, kind = "audio", status = "ready", durationMs = durationMs, title = id, audioUrl = "/media/$id/v/1/audio.m4a")

    private fun state(
        current: RoomItem?,
        queue: List<RoomItem>,
        anchorServerMs: Long,
        anchorPositionMs: Long = 0,
        gapMs: Long = 0,
        version: Long = 1,
        autoplay: List<RoomItem> = emptyList(),
    ) = RoomState(
        version = version,
        room = RoomInfo(
            id = "room-1", name = "Room", controlMode = "vote", settings = RoomSettings(gapMs = gapMs),
            you = RoomStateYou(identified = true, canVote = true, canRequest = true, canSkip = true),
        ),
        timeline = if (current == null) Timeline(TimelineState.IDLE) else Timeline(TimelineState.PLAYING, "e-${current.id}", anchorServerMs, anchorPositionMs),
        current = current?.let { CurrentEntry(entryId = "e-${it.id}", item = it) },
        queue = queue.map { WaitingEntry(entryId = "e-${it.id}", item = it) } +
            autoplay.map { WaitingEntry(entryId = "e-${it.id}", item = it, section = QueueSection.AUTOPLAY) },
    )

    @Test
    fun droppedMidSongTheForkPlaysTheLocalQueueAndRejoinsSilentlyOnTheServersTimeline() {
        val env = Env(local = setOf("a", "b", "c"))
        val a = song("a")
        env.socket.state.value = state(a, listOf(song("b", 10_000), song("x"), song("c")), env.s(-5_000.0), gapMs = 1_000)
        env.run(3_000.0)
        assertEquals("a", env.heard()?.first)
        assertEquals(RoomLink.LIVE, env.forking.link.value)

        // The connection drops 8 s into a: playback just continues, read-only.
        env.socket.connected.value = false
        env.run(100.0)
        assertEquals(RoomLink.RECONNECTING, env.forking.link.value)
        val shown = env.forking.state.value!!
        assertEquals("e-a", shown.current?.entryId)
        assertFalse(shown.room.you.canSkip || shown.room.you.canVote || shown.room.you.canRequest, "read-only")
        env.run(5_000.0)
        assertEquals("a", env.heard()?.first)
        assertTrue(abs(env.drift()) < 60.0, "a stays in sync on the last timeline: ${env.drift()}")

        // a ends (20 s), the gap, then b from the device; x has no copy and is skipped, c follows b.
        env.run(9_000.0) // 22.1 s into a's timeline: b started 1.1 s ago
        assertEquals("e-b", env.forking.state.value?.current?.entryId)
        assertEquals("b", env.heard()?.first)
        assertTrue(abs(env.drift()) < 60.0, "b in sync: ${env.drift()}")
        env.run(11_000.0) // b (10 s) ended, the gap, c started
        assertEquals("e-c", env.forking.state.value?.current?.entryId)
        assertEquals("c", env.heard()?.first)
        assertFalse("x" in env.loads(), "x never loaded")
        assertEquals(listOf("b"), env.plays.map { it.itemId }, "b was the fork's: an offline play (a was the room's)")
        assertEquals(10_000L, env.plays.single().playedMs)

        // The connection comes back mid-c; the rejoin's state says the room plays y now, 4 s in.
        env.socket.state.value = state(song("y"), emptyList(), env.s(-4_000.0), version = 9)
        env.socket.connected.value = true
        env.run(100.0)
        assertEquals(RoomLink.LIVE, env.forking.link.value)
        assertEquals(env.socket.state.value, env.forking.state.value, "the server's state again, with its rights")
        env.run(3_000.0)
        assertEquals("y", env.heard()?.first)
        assertTrue(abs(env.drift()) < 60.0, "synced to the server's timeline: ${env.drift()}")
    }

    @Test
    fun droppedDuringTheGapTheNextSongStillStartsAndARejoinWithoutANewStateFollowsTheOldOne() {
        val env = Env(local = setOf("a", "b"))
        // The room is in its gap: b shows as current with a start 2 s ahead.
        env.socket.state.value = state(song("b"), listOf(song("a")), env.s(2_000.0), gapMs = 2_000)
        env.run(500.0)
        env.socket.connected.value = false
        env.run(500.0)
        assertEquals(RoomLink.RECONNECTING, env.forking.link.value)
        assertNull(env.heard(), "silent during the gap")
        env.run(2_000.0)
        assertEquals("b", env.heard()?.first, "b starts at its anchor")

        // Back, but the rejoin's state is the same as before (nothing new arrives): followed after a moment.
        env.socket.connected.value = true
        env.run(100.0)
        assertEquals(RoomLink.RECONNECTING, env.forking.link.value, "waits for the server's state")
        env.run(ForkingRoom.FRESH_STATE_MS)
        assertEquals(RoomLink.LIVE, env.forking.link.value)
        assertEquals("e-b", env.forking.state.value?.current?.entryId)
        assertTrue(env.forking.state.value!!.room.you.canSkip, "the server's rights again")
    }

    @Test
    fun theForkRunsOutWaitsForTheConnectionAndRejoins() {
        val env = Env(local = setOf("a"))
        env.socket.state.value = state(song("a", 10_000), listOf(song("x"), song("z")), env.s(-7_000.0))
        env.run(1_000.0)
        env.socket.connected.value = false
        env.run(1_000.0)
        assertEquals(RoomLink.RECONNECTING, env.forking.link.value)
        env.run(3_000.0) // a ended; x and z have no copies
        assertEquals(RoomLink.WAITING, env.forking.link.value)
        assertNull(env.forking.state.value?.current)
        assertNull(env.heard(), "playback stopped")
        assertEquals(emptyList(), env.plays)

        // Still waiting a minute later; then the connection comes back with the room's state.
        env.run(60_000.0)
        assertEquals(RoomLink.WAITING, env.forking.link.value)
        env.socket.state.value = state(song("z", 120_000), emptyList(), env.s(-30_000.0), version = 4)
        env.run(100.0)
        assertEquals(RoomLink.WAITING, env.forking.link.value, "a state before the join's answer waits for it")
        env.socket.connected.value = true
        env.run(100.0)
        assertEquals(RoomLink.LIVE, env.forking.link.value, "the state had come: live at once")
        env.run(3_000.0)
        assertEquals("z", env.heard()?.first, "plays (streamed) what the room plays now")
    }

    @Test
    fun aLookupStillRunningIsWaitedForAndAFileThatFailsIsSkipped() {
        val env = Env(local = setOf("a", "b", "c"))
        env.pending += "b"
        env.socket.state.value = state(song("a", 5_000), listOf(song("b"), song("c")), env.s(-1_000.0))
        env.run(500.0)
        env.socket.connected.value = false
        env.run(5_000.0) // a ended; b is still being looked up
        assertEquals("e-a", env.forking.state.value?.current?.entryId)
        env.pending.clear()
        env.forking.localChanged()
        env.run(1_000.0)
        assertEquals("b", env.heard()?.first)

        // b's file fails here: the next local entry plays at once.
        env.forking.failed("b")
        env.run(1_500.0)
        assertEquals("e-c", env.forking.state.value?.current?.entryId)
        assertEquals("c", env.heard()?.first)
        assertTrue(env.plays.isEmpty(), "b wasn't played to its end")
    }

    @Test
    fun aPlayerErrorWhileForkedMovesOn() {
        val env = Env(local = setOf("a", "b", "c"))
        env.library.failures["$BASE/media/b/v/1/audio.m4a"] = PlayerError(PlayerError.Kind.NETWORK, message = "offline")
        env.socket.state.value = state(song("a", 3_000), listOf(song("b"), song("c")), env.s(-1_000.0))
        env.run(500.0)
        env.socket.connected.value = false
        env.run(6_000.0)
        assertEquals("e-c", env.forking.state.value?.current?.entryId)
        assertEquals("c", env.heard()?.first)
    }

    @Test
    fun theForksCopyIsWhatAloneModeStartsWithAndAKickEndsTheFork() {
        val env = Env(local = setOf("a", "b", "p"))
        env.socket.state.value = state(song("a"), listOf(song("b")), env.s(-5_000.0), autoplay = listOf(song("p")))
        env.run(500.0)
        assertNull(env.forking.forkCopy(), "live: no fork")
        env.socket.connected.value = false
        env.run(2_000.0)
        val copy = env.forking.forkCopy()!!
        assertEquals(AloneCopy(song("a"), positionMs = copy.positionMs, playing = true, queue = listOf(song("b"), song("p"))), copy)
        assertTrue(abs(copy.positionMs - 7_500) < 100, "at the fork's position: ${copy.positionMs}")

        // Kicked meanwhile (a reconnect refused): nothing to fork any more.
        env.socket.state.value = null
        env.run(100.0)
        assertEquals(RoomLink.LIVE, env.forking.link.value)
        assertNull(env.forking.state.value)
        assertNull(env.forking.forkCopy())
    }

    @Test
    fun aConnectionThatNeverJoinedForksNothing() {
        // The first connect fails: there is no room state to fork, nothing plays, nothing is marked reconnecting.
        val env = Env(local = setOf("a"), connected = false)
        env.run(1_000.0)
        env.socket.connected.value = true
        env.run(100.0)
        env.socket.connected.value = false
        env.run(1_000.0)
        assertEquals(RoomLink.LIVE, env.forking.link.value)
        assertNull(env.forking.state.value)
        // Joined, then a state: the server's.
        env.socket.connected.value = true
        env.socket.state.value = state(song("a"), emptyList(), env.s())
        env.run(500.0)
        assertEquals(env.socket.state.value, env.forking.state.value)
        env.forking.close()
    }

    private companion object {
        const val BASE = "https://tt.example"
    }
}
