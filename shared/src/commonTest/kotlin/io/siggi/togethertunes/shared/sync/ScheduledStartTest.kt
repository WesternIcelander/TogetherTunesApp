package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.player.FakeMediaLibrary
import io.siggi.togethertunes.shared.player.FakePlayer
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.FakePlayerModel
import io.siggi.togethertunes.shared.player.FakePlayerOp
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.player.PlayerListener
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.time.VirtualClock
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Apple player's additions to the [SyncEngine]: exact starts on players with
 * [io.siggi.togethertunes.shared.player.PlatformPlayer.scheduledStart] (`setRate(_:time:atHostTime:)`),
 * a new source for the playing entry (a refreshed signed URL) taking over without a gap, and player
 * errors reaching the [SourceResolver] (a refused URL is not an original's fault).
 */
class ScheduledStartTest {
    /**
     * A player bridged from another platform (like the Swift `AVPlatformPlayer` seen from Kotlin): it
     * works like [inner], but its events report another reference to the player than the one the engine
     * holds, so an engine can't find the deck by comparing players.
     */
    private class BridgedPlayer(private val inner: FakePlayer) : PlatformPlayer by inner {
        override var listener: PlayerListener? = null
            set(value) {
                field = value
                inner.listener = value?.let { l -> PlayerListener { _, event -> l.onEvent(BridgedPlayer(inner), event) } }
            }
    }

    private class Env(model: FakePlayerModel, bridged: Boolean = false) {
        val clock = VirtualClock(0.0)
        val library = FakeMediaLibrary()
        val factory = FakePlayerFactory(clock, model, library)
        val serverOffsetMs = 1_800_000_000_000.0

        /** Appended to every URL: a new value is a new (refreshed) URL for the same file. */
        var sig = "1"
        val failures = mutableListOf<Triple<String, String, PlayerError>>()
        val engine = SyncEngine(
            players = if (bridged) PlatformPlayerFactory { BridgedPlayer(factory.create()) } else factory,
            sources = object : SourceResolver {
                override fun sourceFor(entryId: String, item: RoomItem, choice: SourceChoice): PlaySource? {
                    val chosen = chooseSource(item, { true }, choice.avoidOriginal, choice.audioOnly) ?: return null
                    val url = "${chosen.url}?sig=$sig"
                    item.durationMs?.let { library.durations[url] = it.toDouble() }
                    return PlaySource(MediaSource.Url(url, hasVideo = chosen.video), chosen.gainDb, chosen.original)
                }

                override fun failed(entryId: String, itemId: String, source: PlaySource, error: PlayerError) {
                    failures += Triple(entryId, itemId, error)
                }
            },
            serverNow = { serverOffsetMs + clock.now },
            now = { clock.now },
            scheduler = clock,
        )
        var state: RoomState? = null

        fun s(ms: Double): Long = (serverOffsetMs + ms).toLong()

        fun update(st: RoomState) {
            state = st
            engine.update(st)
        }

        fun player(i: Int): FakePlayer = factory.players[i]

        fun heardDrift(i: Int = 0): Double = player(i).heardPositionMs - positionAt(state!!.timeline, serverOffsetMs + clock.now)

        fun runTo(t: Double, sample: (Double) -> Unit = {}) {
            while (clock.now + 10 <= t) {
                clock.advanceBy(10.0)
                sample(clock.now)
            }
            clock.advanceTo(t)
        }
    }

    private val scheduled = FakePlayerModel(
        loadMs = 300.0,
        seekMs = 120.0,
        scheduledStart = true,
        // What an un-prerolled AVPlayer start and a rate change cost; a scheduled start has neither.
        startLatencyMs = 300.0,
        rateChangeLossMs = 30.0,
    )

    private fun audio(id: String, original: Boolean = false) = RoomItem(
        id = id, kind = "audio", status = "ready", durationMs = 120_000, title = id,
        audioUrl = "/media/$id/v/1/audio.m4a", originalUrl = if (original) "/media/$id/v/1/original" else null,
    )

    private fun state(item: RoomItem, anchorServerMs: Long, anchorPositionMs: Long, timelineState: String = TimelineState.PLAYING) = RoomState(
        version = 1,
        room = RoomInfo(id = "r1", name = "Room", controlMode = "open"),
        timeline = Timeline(timelineState, "e1", anchorServerMs, anchorPositionMs),
        current = CurrentEntry(entryId = "e1", item = item),
    )

    private fun FakePlayer.startAts() = ops.filterIsInstance<FakePlayerOp.StartAt>()

    @Test
    fun aScheduledStartIsExactAtOnce() {
        val env = Env(scheduled)
        env.engine.start()
        env.update(state(audio("a1"), env.s(-30_000.0), 0))
        env.runTo(700.0)
        val p = env.player(0)
        assertEquals(1, p.startAts().size, "one scheduled start: ${p.ops}")
        assertTrue(p.ops.none { it is FakePlayerOp.Seek || it is FakePlayerOp.Play }, "no seek + play: ${p.ops}")
        // Started on the timeline: from the moment it runs, the drift is ~0 and stays there.
        var worst = 0.0
        env.runTo(10_000.0) { worst = maxOf(worst, abs(env.heardDrift())) }
        assertTrue(worst < 1.0, "worst drift $worst")
        val d = env.engine.debug()
        assertEquals(0, d.player!!.leadSamples, "a scheduled start teaches no lead")
        assertEquals(0.0, d.player.leadMs)
        assertEquals(1.0, p.rate)
        assertTrue(p.rates().isEmpty(), "never needed a nudge")
    }

    @Test
    fun aStartWhoseSeekTakesLongerStillLandsOnTheTimeline() {
        // The seek takes 600 ms, longer than the 250 ms the start is placed ahead: it starts as if it had.
        val env = Env(scheduled.copy(seekMs = 600.0))
        env.engine.start()
        env.update(state(audio("a1"), env.s(-30_000.0), 0))
        env.runTo(1500.0)
        assertTrue(abs(env.heardDrift()) < 1.0, "drift ${env.heardDrift()}")
    }

    @Test
    fun theOutputLatencyIsIncluded() {
        val env = Env(scheduled.copy(outputLatencyMs = 45.0))
        env.engine.start()
        env.update(state(audio("a1"), env.s(-5_000.0), 0))
        env.runTo(2000.0)
        assertTrue(abs(env.heardDrift()) < 1.0, "heard drift ${env.heardDrift()}")
        assertTrue(abs(env.player(0).truePositionMs - 45 - positionAt(env.state!!.timeline, env.serverOffsetMs + env.clock.now)) < 1.0)
    }

    @Test
    fun aResumeIsAScheduledStartToo() {
        val env = Env(scheduled)
        env.engine.start()
        env.update(state(audio("a1"), env.s(-10_000.0), 0))
        env.runTo(3000.0)
        // Paused at 13 s, resumed 5 s later from there.
        env.update(state(audio("a1"), env.s(3000.0), 13_000, TimelineState.PAUSED))
        env.runTo(8000.0)
        assertTrue(env.player(0).paused)
        env.update(state(audio("a1"), env.s(8000.0), 13_000))
        env.runTo(9000.0)
        assertEquals(2, env.player(0).startAts().size, env.player(0).ops.toString())
        var worst = 0.0
        env.runTo(15_000.0) { worst = maxOf(worst, abs(env.heardDrift())) }
        assertTrue(worst < 1.0, "worst drift after the resume $worst")
    }

    @Test
    fun aHardSeekWhilePlayingIsAScheduledStartAndLandsWithoutFurtherCorrections() {
        // PLAN.md A12: on the iPad a hard seek with the unlearnt lead (0) landed ~400 ms behind, then a
        // correction seek overshot and a rate nudge followed: three audible corrections. A player that can
        // start exactly moves by a scheduled start instead, which lands on the timeline at once.
        val env = Env(scheduled.copy(seekMs = 400.0))
        env.engine.start()
        env.update(state(audio("a1"), env.s(-10_000.0), 0))
        env.runTo(3000.0)
        val p = env.player(0)
        assertEquals(1, p.startAts().size)
        // Someone seeks the room 60 s ahead.
        env.update(state(audio("a1"), env.s(3000.0), 73_000))
        env.runTo(4000.0)
        assertEquals(2, p.startAts().size, p.ops.toString())
        assertTrue(p.ops.none { it is FakePlayerOp.Seek }, "no plain seek: ${p.ops}")
        var worst = 0.0
        env.runTo(15_000.0) { worst = maxOf(worst, abs(env.heardDrift())) }
        assertTrue(worst < 1.0, "worst drift after the hard seek $worst")
        assertEquals(2, p.startAts().size, "no correction after it: ${p.ops}")
        assertTrue(p.rates().isEmpty(), "no nudge: ${p.rates()}")
    }

    @Test
    fun aRefreshedUrlTakesOverWithoutAGap() {
        val env = Env(scheduled)
        env.engine.start()
        env.update(state(audio("a1"), env.s(-30_000.0), 0))
        env.runTo(5000.0)
        val first = env.player(0)
        assertEquals("/media/a1/v/1/audio.m4a?sig=1", first.source!!.key())
        // The signed URL is refreshed: the next ticks get the new one.
        env.sig = "2"
        var silent = 0
        var worst = 0.0
        env.runTo(12_000.0) { _ ->
            val audible = env.factory.players.filter { !it.paused && it.readyState == ReadyState.READY && it.gain > 0.01 }
            if (audible.isEmpty()) silent++
            for (p in audible) worst = maxOf(worst, abs(p.heardPositionMs - positionAt(env.state!!.timeline, env.serverOffsetMs + env.clock.now)))
        }
        assertEquals(0, silent, "always something audible")
        assertTrue(worst < 1.0, "every audible player on the timeline: $worst")
        val second = env.player(1)
        assertEquals("/media/a1/v/1/audio.m4a?sig=2", second.source!!.key())
        assertEquals(null, first.source, "the old player was emptied")
        assertEquals(1.0, second.gain)
        assertEquals("/media/a1/v/1/audio.m4a?sig=2", (env.engine.debug().source!!.media as MediaSource.Url).url)
    }

    @Test
    fun playerErrorsReachTheResolverAndARefusedOriginalIsNotGivenUp() {
        val env = Env(scheduled)
        env.engine.start()
        env.update(state(audio("a1", original = true), env.s(-30_000.0), 0))
        env.runTo(2000.0)
        env.player(0).fail(PlayerError(PlayerError.Kind.HTTP, 403))
        env.runTo(2100.0)
        assertEquals(listOf(Triple("e1", "a1", PlayerError(PlayerError.Kind.HTTP, 403))), env.failures)
        assertEquals(emptySet(), env.engine.debug().fallback, "a 403 says nothing about the file")
        // The resolver gives a new URL: the original plays again.
        env.sig = "2"
        env.runTo(4000.0)
        val src = env.engine.debug().source!!
        assertTrue(src.original)
        assertEquals("/media/a1/v/1/original?sig=2", (src.media as MediaSource.Url).url)
        assertTrue(abs(env.heardDrift(env.factory.players.indexOfFirst { it.source?.key() == "/media/a1/v/1/original?sig=2" })) < 1.0)

        // A file that can't be decoded: given up for audio.m4a as before.
        env.factory.players.first { it.source?.key() == "/media/a1/v/1/original?sig=2" }.fail(PlayerError(PlayerError.Kind.DECODE))
        env.runTo(4100.0)
        assertEquals(setOf("a1"), env.engine.debug().fallback)
        assertEquals(2, env.failures.size)
    }

    @Test
    fun aBridgedPlayersEventsReachItsDeck() {
        val lines = mutableListOf<String>()
        SyncLog.sink = { lines += it }
        try {
            val env = Env(scheduled, bridged = true)
            env.engine.start()
            env.update(state(audio("a1", original = true), env.s(-30_000.0), 0))
            env.runTo(2000.0)
            assertTrue(lines.any { it.startsWith("p0 ready=") }, "events are logged with their deck: $lines")
            assertTrue(lines.none { it.startsWith("? ") }, "no event without a deck")

            env.player(0).fail(PlayerError(PlayerError.Kind.HTTP, 403))
            env.runTo(2100.0)
            assertEquals(listOf(Triple("e1", "a1", PlayerError(PlayerError.Kind.HTTP, 403))), env.failures)
            assertTrue(lines.any { it == "p0 error HTTP 403" })

            // A file that can't be decoded: the original is given up.
            env.sig = "2"
            env.runTo(4000.0)
            env.factory.players.first { it.source?.key() == "/media/a1/v/1/original?sig=2" }.fail(PlayerError(PlayerError.Kind.DECODE))
            env.runTo(4100.0)
            assertEquals(setOf("a1"), env.engine.debug().fallback)
            assertEquals(2, env.failures.size)
        } finally {
            SyncLog.sink = null
        }
    }

    private fun MediaSource.key(): String = (this as MediaSource.Url).url

    private fun FakePlayer.rates() = ops.filterIsInstance<FakePlayerOp.Rate>()

    @Test
    fun aRateNudgeOnAPlayerThatJumpsBackOnEveryRateChangeConvergesWithoutToggling() {
        // Siggi's iPad, 2026-12-07: every rate change put AVPlayer's position ~43 ms back. A nudge that ended at
        // -10 ms landed at -53 and started again: 1.03 for 3 s, 1.0 for 250 ms, for as long as the song played.
        val env = Env(scheduled.copy(rateChangeLossMs = 43.0, skewPpm = -1500.0))
        env.engine.start()
        env.update(state(audio("a1"), env.s(-30_000.0), 0))
        var worst = 0.0
        env.runTo(85_000.0) { if (it >= 5_000) worst = maxOf(worst, abs(env.heardDrift())) }
        val p = env.player(0)
        // The skew (1.5 ms/s slow) needs a nudge every half minute or so; each is two changes, not one per 3 s.
        assertTrue(p.rates().size <= 10, "rate changes ${p.rates().map { it.rate }}")
        assertTrue(worst <= STEADY_MS + 50, "worst $worst")
        val d = env.engine.debug()
        assertTrue(d.player!!.seeks <= 2, "seeks ${d.player.seeks}")
        // Each nudge ends close to the timeline (the step counted in), not 43 ms off.
        assertTrue(abs(env.heardDrift()) <= STEADY_MS, "drift at the end ${env.heardDrift()}")
    }
}
