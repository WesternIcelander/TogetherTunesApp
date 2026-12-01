package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.PlaySource
import io.siggi.togethertunes.shared.api.model.PlaysReport
import io.siggi.togethertunes.shared.api.model.PlaysResult
import io.siggi.togethertunes.shared.api.model.ReportedPlay
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.prefs.setQuietly
import io.siggi.togethertunes.shared.time.wallClockMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer

/** Sends a batch of plays (`POST /api/me/plays`); throws the server's error as an [ApiException]. */
fun interface PlaysSender {
    @Throws(ApiException::class, CancellationException::class)
    suspend fun send(report: PlaysReport): PlaysResult
}

/** The [PlaysSender] over an account's [ApiClient]. */
class ApiPlaysSender(private val api: ApiClient) : PlaysSender {
    override suspend fun send(report: PlaysReport): PlaysResult = api.post<PlaysReport, PlaysResult>(PATH, report)

    companion object {
        const val PATH = "/api/me/plays"
    }
}

/** What a [PlayReporter.flush] did. */
data class FlushResult(
    /** Plays the server took (accepted or ignored as resent, unknown or out of range): no longer queued. */
    val sent: Int,
    /** Plays dropped without sending, or with a batch the server refused as malformed (`400 invalid_plays`). */
    val dropped: Int,
    /** Still queued (the server couldn't be reached or failed). */
    val left: Int,
    /** Why it stopped early, or null when the queue is empty. */
    val error: ApiException? = null,
)

/**
 * Reports the plays the app made itself (`POST /api/me/plays`, `apps.md#offline-plays`): local alone
 * plays (`source: "app"`) and plays made offline (`"offline"`). **Never room plays**: the server records
 * those for everyone present, so only [AloneSession] feeds it.
 *
 * Plays wait in a queue saved in [storage] (the offline database, or the account's prefs) until a `200` came back for their batch; each has its own
 * UUIDv7, so a batch whose answer got lost is simply sent again (the server ignores what it has). Batches
 * hold at most [MAX_BATCH] plays (the server's limit). Before sending, plays the server would refuse as
 * malformed (an id that isn't a UUIDv7, a negative time, another source) and plays older than the
 * server keeps ([MAX_AGE_MS]) are dropped; a batch refused anyway with `400 invalid_plays` is dropped
 * too, since it would never be accepted. Any other failure keeps the queue for the next [flush].
 *
 * Thread-safe: [enqueue] and [flush] may be called from any thread.
 */
class PlayReporter(
    private val storage: PlayQueueStorage,
    private val sender: PlaysSender,
    private val wallNow: () -> Long = { wallClockMs().toLong() },
) {
    /** The queue saved as JSON in [store] (the account's part of the prefs). */
    constructor(store: KeyValueStore, sender: PlaysSender, wallNow: () -> Long = { wallClockMs().toLong() }) :
        this(KeyValuePlayQueueStorage(store), sender, wallNow)

    private val mutex = Mutex()
    private val lock = SpinLock()
    private var queue: MutableList<ReportedPlay> = storage.load().toMutableList()

    /** The plays waiting to be sent, oldest first. */
    val pending: List<ReportedPlay> get() = lock.locked { queue.toList() }

    /** Queues a finished play (saved at once). */
    fun enqueue(play: ReportedPlay) {
        lock.locked {
            if (queue.none { it.id == play.id }) {
                queue.add(play)
                storage.added(play, queue)
                val dropped = HashSet<String>()
                while (queue.size > MAX_QUEUE) dropped.add(queue.removeAt(0).id)
                if (dropped.isNotEmpty()) storage.removed(dropped, queue)
            }
        }
    }

    /**
     * Sends every queued play, in batches of at most [MAX_BATCH], oldest first; stops at the first batch
     * that fails for another reason than being malformed.
     */
    @Throws(CancellationException::class)
    suspend fun flush(): FlushResult = mutex.withLock {
        var sent = 0
        var dropped = 0
        val cutoff = wallNow() - MAX_AGE_MS
        lock.locked {
            val gone = queue.filter { !valid(it) || it.playedAt < cutoff }.map { it.id }.toSet()
            queue.removeAll { it.id in gone }
            dropped += gone.size
            if (gone.isNotEmpty()) storage.removed(gone, queue)
        }
        while (true) {
            val batch = lock.locked { queue.take(MAX_BATCH) }
            if (batch.isEmpty()) return@withLock FlushResult(sent, dropped, 0)
            try {
                sender.send(PlaysReport(batch))
                sent += batch.size
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e is NetworkException || e.status != 400 || e.code != INVALID_PLAYS) {
                    return@withLock FlushResult(sent, dropped, lock.locked { queue.size }, e)
                }
                dropped += batch.size
            }
            val ids = batch.map { it.id }.toSet()
            lock.locked {
                queue.removeAll { it.id in ids }
                storage.removed(ids, queue)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    companion object {
        /** The server's limit per request (`413 too_many_plays` above). */
        const val MAX_BATCH = 500

        /** The server ignores plays older than this (90 days). */
        const val MAX_AGE_MS = 90L * 24 * 60 * 60 * 1000

        /** At most this many plays wait (the oldest go first): about a year of heavy offline listening. */
        const val MAX_QUEUE = 20_000

        const val KEY = "plays.queue"
        const val INVALID_PLAYS = "invalid_plays"

        /** Whether the server would take [play] (`400 invalid_plays` otherwise). */
        fun valid(play: ReportedPlay): Boolean =
            UuidV7Generator.isValid(play.id) && play.itemId.isNotEmpty() && play.playedAt >= 0 && play.playedMs >= 0 &&
                (play.source == PlaySource.APP || play.source == PlaySource.OFFLINE)
    }
}

/**
 * Where a [PlayReporter] keeps its queue. [load] once at the start; then each change is told with the change and the
 * queue after it, so a store can write just the change ([added], [removed]) or the whole queue.
 */
interface PlayQueueStorage {
    fun load(): List<ReportedPlay>

    fun added(play: ReportedPlay, queue: List<ReportedPlay>)

    fun removed(ids: Set<String>, queue: List<ReportedPlay>)
}

/** The queue as one JSON value under [PlayReporter.KEY] in [store] (before the offline database; tests). */
class KeyValuePlayQueueStorage(private val store: KeyValueStore) : PlayQueueStorage {
    override fun load(): List<ReportedPlay> {
        val text = store.getOrNull(PlayReporter.KEY) ?: return emptyList()
        return try {
            ApiJson.decodeFromString(ListSerializer(ReportedPlay.serializer()), text)
        } catch (e: Exception) {
            emptyList()
        }
    }

    override fun added(play: ReportedPlay, queue: List<ReportedPlay>) = save(queue)

    override fun removed(ids: Set<String>, queue: List<ReportedPlay>) = save(queue)

    private fun save(queue: List<ReportedPlay>) {
        store.setQuietly(PlayReporter.KEY, if (queue.isEmpty()) null else ApiJson.encodeToString(ListSerializer(ReportedPlay.serializer()), queue))
    }
}

/** A tiny lock for short, non-suspending critical sections (the queue's list), on an atomic flag. */
@OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
internal class SpinLock {
    private val held = kotlin.concurrent.atomics.AtomicBoolean(false)

    fun <T> locked(block: () -> T): T {
        while (!held.compareAndSet(false, true)) {
            // spin: the sections are a few list operations
        }
        try {
            return block()
        } finally {
            held.store(false)
        }
    }
}
