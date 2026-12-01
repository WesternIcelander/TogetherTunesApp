package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.alone.KeyValuePlayQueueStorage
import io.siggi.togethertunes.shared.alone.PlayQueueStorage
import io.siggi.togethertunes.shared.api.model.ReportedPlay
import io.siggi.togethertunes.shared.prefs.KeyValueStore

/**
 * A [io.siggi.togethertunes.shared.alone.PlayReporter]'s queue in the offline database (PLAN.md A10). [legacy]: the
 * account's prefs, where the queue was kept before; its plays are moved into the database on [load] (once).
 */
class OfflinePlayQueueStorage(
    private val store: OfflineStore,
    private val legacy: KeyValueStore? = null,
) : PlayQueueStorage {
    override fun load(): List<ReportedPlay> {
        legacy?.let { prefs ->
            val old = KeyValuePlayQueueStorage(prefs)
            val plays = old.load()
            if (plays.isNotEmpty()) {
                store.transaction { plays.forEach { store.queuePlay(it) } }
                old.removed(plays.map { it.id }.toSet(), emptyList())
            }
        }
        return store.queuedPlays()
    }

    override fun added(play: ReportedPlay, queue: List<ReportedPlay>) = store.queuePlay(play)

    override fun removed(ids: Set<String>, queue: List<ReportedPlay>) = store.removeQueuedPlays(ids)
}
