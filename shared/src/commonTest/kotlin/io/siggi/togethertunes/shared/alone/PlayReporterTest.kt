package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.PlaySource
import io.siggi.togethertunes.shared.api.model.PlaysReport
import io.siggi.togethertunes.shared.api.model.PlaysResult
import io.siggi.togethertunes.shared.api.model.ReportedPlay
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [PlayReporter]: batches of at most 500, cleared by a `200`, kept on failures, saved across restarts. */
class PlayReporterTest {
    private val now = 1_795_300_000_000L
    private val ids = UuidV7Generator({ now })

    private fun play(i: Int, source: String = PlaySource.APP, playedAt: Long = now - 1_000_000 + i) =
        ReportedPlay(ids.next(), "item$i", playedAt, 1_000L * i, source)

    private class Sender : PlaysSender {
        val batches = mutableListOf<List<ReportedPlay>>()
        var fail: ApiException? = null
        var failAfter = Int.MAX_VALUE

        override suspend fun send(report: PlaysReport): PlaysResult {
            if (batches.size >= failAfter) fail?.let { throw it }
            batches += report.plays
            return PlaysResult(accepted = report.plays.size)
        }
    }

    @Test
    fun playsGoInBatchesOfAtMost500AndAreClearedByA200() = runTest {
        val store = MemoryKeyValueStore()
        val sender = Sender()
        val r = PlayReporter(store, sender, { now })
        val plays = (0 until 1_203).map { play(it) }
        plays.forEach(r::enqueue)
        r.enqueue(plays[0]) // the same play twice is queued once
        assertEquals(1_203, r.pending.size)
        val result = r.flush()
        assertEquals(FlushResult(sent = 1_203, dropped = 0, left = 0), result)
        assertEquals(listOf(500, 500, 203), sender.batches.map { it.size })
        assertEquals(plays, sender.batches.flatten(), "oldest first")
        assertTrue(r.pending.isEmpty())
        assertNull(store.get(PlayReporter.KEY))
        assertEquals(FlushResult(0, 0, 0), r.flush())
    }

    @Test
    fun aFailureKeepsWhatIsLeftForTheNextFlushAndARestart() = runTest {
        val store = MemoryKeyValueStore()
        val sender = Sender().apply { fail = NetworkException(); failAfter = 1 }
        val r = PlayReporter(store, sender, { now })
        (0 until 700).forEach { r.enqueue(play(it)) }
        val result = r.flush()
        assertEquals(500, result.sent)
        assertEquals(200, result.left)
        assertIs<NetworkException>(result.error)
        // a restart reads the queue back; resending is safe (each play has its id)
        val again = PlayReporter(store, Sender(), { now })
        assertEquals(200, again.pending.size)
        assertEquals(FlushResult(200, 0, 0), again.flush())
    }

    @Test
    fun malformedAndTooOldPlaysAreDropped() = runTest {
        val sender = Sender()
        val r = PlayReporter(MemoryKeyValueStore(), sender, { now })
        r.enqueue(play(1))
        r.enqueue(ReportedPlay("not-a-uuid", "x", now, 0, PlaySource.APP))
        r.enqueue(ReportedPlay(ids.next(), "x", now, -1, PlaySource.APP))
        r.enqueue(ReportedPlay(ids.next(), "x", now, 0, "room"))
        r.enqueue(play(2, playedAt = now - PlayReporter.MAX_AGE_MS - 1))
        r.enqueue(play(3, source = PlaySource.OFFLINE))
        val result = r.flush()
        assertEquals(FlushResult(sent = 2, dropped = 4, left = 0), result)
        assertEquals(listOf("item1", "item3"), sender.batches.single().map { it.itemId })
        // a batch the server still calls malformed would never go through: dropped
        val refusing = Sender().apply { fail = ApiException.of(400, ApiError("invalid_plays", "Bad"), null); failAfter = 0 }
        val q = PlayReporter(MemoryKeyValueStore(), refusing, { now })
        q.enqueue(play(4))
        assertEquals(FlushResult(sent = 0, dropped = 1, left = 0), q.flush())
        // another 4xx keeps the queue
        val other = Sender().apply { fail = ApiException.of(401, ApiError("not_authenticated", "Log in"), null); failAfter = 0 }
        val o = PlayReporter(MemoryKeyValueStore(), other, { now })
        o.enqueue(play(5))
        assertEquals(1, o.flush().left)
    }
}
