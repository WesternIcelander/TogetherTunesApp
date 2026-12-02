package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.alone.PlayReporter
import io.siggi.togethertunes.shared.alone.PlaysSender
import io.siggi.togethertunes.shared.alone.UuidV7Generator
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.PlaySource
import io.siggi.togethertunes.shared.api.model.PlaysReport
import io.siggi.togethertunes.shared.api.model.PlaysResult
import io.siggi.togethertunes.shared.api.model.ReportedPlay
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [BackOnline] (PLAN.md A10 "Back online"): the queued offline plays are reported in pages of 500 and the offline
 * database resynced once the server can be reached again, a lost answer resends the same ids, and the server is tried
 * now and then while offline with a network (never without one).
 */
class BackOnlineTest {
    private val now = 1_795_300_000_000L
    private val ids = UuidV7Generator({ now })

    private fun play(i: Int) = ReportedPlay(ids.next(), "item$i", now - 1_000_000 + i, 1_000L, PlaySource.OFFLINE)

    /** A server that can be down; each batch it took, and ids it already has are ignored (the server's rule). */
    private class Server(val reachability: ServerReachability) : PlaysSender {
        var down = true
        var loseAnswerOfBatch = -1
        val batches = mutableListOf<List<ReportedPlay>>()
        val recorded = LinkedHashSet<String>()
        var probes = 0
        var syncs = 0

        fun answer(): Boolean {
            if (down) reachability.failed() else reachability.reached()
            return !down
        }

        override suspend fun send(report: PlaysReport): PlaysResult {
            if (!answer()) throw NetworkException()
            batches += report.plays
            val accepted = report.plays.count { recorded.add(it.id) }
            if (batches.size - 1 == loseAnswerOfBatch) {
                // Recorded, but the answer never arrives (the connection drops).
                down = true
                reachability.failed()
                throw NetworkException()
            }
            return PlaysResult(accepted = accepted, ignored = report.plays.size - accepted)
        }

        suspend fun probe() {
            probes++
            if (!answer()) throw NetworkException()
        }

        suspend fun sync() {
            if (!answer()) throw NetworkException()
            syncs++
        }
    }

    private fun TestScope.setUp(): Triple<ServerReachability, Server, PlayReporter> {
        val reachability = ServerReachability()
        val server = Server(reachability)
        val reporter = PlayReporter(MemoryKeyValueStore(), server, { now })
        BackOnline(
            reachability,
            backgroundScope,
            probe = { server.probe() },
            cameBack = {
                server.sync()
                reporter.flush()
            },
        ).start()
        runCurrent()
        return Triple(reachability, server, reporter)
    }

    @Test
    fun backOnlineReportsTheQueuedPlaysInPagesOf500AndResyncs() = runTest {
        val (reachability, server, reporter) = setUp()
        reachability.failed()
        runCurrent()
        val plays = (0 until 1_203).map { play(it) }
        plays.forEach(reporter::enqueue)
        // Offline: a flush keeps everything.
        assertEquals(1_203, reporter.flush().left)
        assertEquals(0, server.syncs)

        server.down = false
        reachability.reached() // e.g. the room socket joined again
        runCurrent()
        assertEquals(listOf(500, 500, 203), server.batches.map { it.size })
        assertEquals(plays.map { it.id }, server.recorded.toList())
        assertTrue(server.batches.flatten().all { it.source == PlaySource.OFFLINE })
        assertTrue(reporter.pending.isEmpty())
        assertEquals(1, server.syncs)

        // Online stays online: nothing more runs.
        reachability.reached()
        advanceTimeBy(600_000)
        assertEquals(1, server.syncs)
        assertEquals(0, server.probes)
    }

    @Test
    fun aLostAnswerResendsTheSameIdsAndTheServerIgnoresThem() = runTest {
        val (reachability, server, reporter) = setUp()
        reachability.failed()
        runCurrent()
        val plays = (0 until 700).map { play(it) }
        plays.forEach(reporter::enqueue)
        server.loseAnswerOfBatch = 0
        server.down = false
        reachability.reached()
        runCurrent()
        // The first page reached the server, its answer didn't: everything is still queued.
        assertEquals(1, server.batches.size)
        assertEquals(700, reporter.pending.size)
        assertEquals(500, server.recorded.size)

        // The next time: the same ids again, the server ignores the 500 it has and takes the rest.
        server.down = false
        server.loseAnswerOfBatch = -1
        reachability.reached()
        runCurrent()
        assertEquals(listOf(500, 500, 200), server.batches.map { it.size })
        assertEquals(server.batches[0].map { it.id }, server.batches[1].map { it.id })
        assertEquals(plays.map { it.id }, server.recorded.toList())
        assertTrue(reporter.pending.isEmpty())
    }

    @Test
    fun whileOfflineWithANetworkTheServerIsTriedAgainAndItsAnswerBringsThePlaysHome() = runTest {
        val (reachability, server, reporter) = setUp()
        reachability.failed()
        runCurrent()
        reporter.enqueue(play(1))
        advanceTimeBy(5_001)
        assertEquals(1, server.probes)
        advanceTimeBy(10_000)
        assertEquals(2, server.probes)
        advanceTimeBy(20_000 + 30_000 + 60_000)
        assertEquals(5, server.probes)
        advanceTimeBy(60_000)
        assertEquals(6, server.probes) // every minute from now on

        // No network on the device: nothing is tried.
        reachability.deviceNetwork(false)
        advanceTimeBy(600_000)
        assertEquals(6, server.probes)
        reachability.deviceNetwork(true)

        // The server is back: the next try reaches it, and the play is reported without anything asked.
        server.down = false
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(7, server.probes)
        assertEquals(1, server.recorded.size)
        assertEquals(1, server.syncs)
        assertTrue(reporter.pending.isEmpty())
        advanceTimeBy(600_000)
        assertEquals(7, server.probes)
    }

    @Test
    fun aShortBlipStillFlushesAndAStartWhileOnlineRunsNothing() = runTest {
        val (reachability, server, reporter) = setUp()
        runCurrent()
        assertEquals(0, server.syncs)
        reachability.failed()
        runCurrent()
        reporter.enqueue(play(1))
        server.down = false
        reachability.reached()
        runCurrent()
        assertEquals(1, server.syncs)
        assertEquals(1, server.recorded.size)
        assertEquals(0, server.probes)
    }

    @Test
    fun theConnectionGoingAgainDoesNotCancelAFlushUnderWay() = runTest {
        val reachability = ServerReachability()
        val gate = CompletableDeferred<Unit>()
        var done = false
        BackOnline(reachability, backgroundScope, probe = {}, cameBack = { gate.await(); done = true }).start()
        runCurrent()
        reachability.failed()
        runCurrent()
        reachability.reached()
        runCurrent()
        reachability.failed()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertTrue(done)
    }
}
