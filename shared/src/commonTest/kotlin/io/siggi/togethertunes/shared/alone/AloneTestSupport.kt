package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.ReportedPlay
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.time.VirtualClock
import kotlin.random.Random

/** Wall clock = the virtual clock plus this (an epoch time in late 2026). */
internal const val WALL_OFFSET = 1_795_000_000_000L

internal val ALICE = Actor("user", "0193a000-0000-7000-8000-00000000a11c", "Alice")

/** A ready audio item with its media URLs, as [roomItemOf] makes them. */
internal fun song(id: String, durationMs: Long = 60_000, status: String = "ready"): RoomItem = RoomItem(
    id = id,
    kind = "audio",
    mediaType = "audio",
    title = "Song $id",
    durationMs = durationMs,
    status = status,
    source = "upload",
    audioUrl = if (status == "ready") "/media/$id/v/1/audio.m4a" else null,
)

/** A session on a virtual clock, with the plays it finishes collected. */
internal class AloneFixture(
    val clock: VirtualClock = VirtualClock(1_000.0),
    val store: KeyValueStore = MemoryKeyValueStore(),
    seed: Int = 1,
    var online: Boolean = true,
) {
    /** The songs on the device while offline (null: everything can play, as online). */
    var local: Set<String>? = null

    val finished = mutableListOf<ReportedPlay>()
    val session: AloneSession = newSession(seed)

    fun newSession(seed: Int = 1): AloneSession = AloneSession(
        store = store,
        user = ALICE,
        now = { clock.now },
        wallNow = { WALL_OFFSET + clock.now.toLong() },
        random = Random(seed),
        ids = UuidV7Generator({ WALL_OFFSET + clock.now.toLong() }, { Random(seed).nextBytes(it) }),
        online = { online },
        onPlayFinished = { finished += it },
        playableHere = { item -> online || local?.contains(item.id) ?: true },
    )

    fun advance(ms: Double) = clock.advanceBy(ms)
}

/** The item ids of the waiting entries in play order. */
internal val AloneSession.waitingIds: List<String> get() = waiting.map { it.item.id }

/** The current item's id. */
internal val AloneSession.currentId: String? get() = currentEntry?.item?.id
