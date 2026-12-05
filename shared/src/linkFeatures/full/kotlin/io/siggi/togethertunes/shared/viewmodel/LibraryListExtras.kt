package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.ExtraApis
import io.siggi.togethertunes.shared.nav.Route
import kotlinx.coroutines.CoroutineScope

// A library list's link feature parts (PLAN.md A12, "Store builds with no trace of the link features"): "+ Add from
// link" and the search screen's Online results. Full builds only; the store build's copy (src/linkFeatures/store/)
// has the same [LibraryListExtras] without them.

/** All My Songs' empty text. */
internal const val EMPTY_SONGS_TEXT = LinkTexts.EMPTY_SONGS

/** An own playlist's empty text. */
internal const val EMPTY_OWN_PLAYLIST_TEXT = LinkTexts.EMPTY_OWN_PLAYLIST

/** What a list shows of the link features. */
data class ListStateExtras(
    /**
     * "+ Add from link" shows (All My Songs, an own playlist or Liked Songs, for people who may import links), and
     * where it adds; null: no button.
     */
    val addLink: AddLinkOptions? = null,
)

/** A library list's link feature parts. */
class LibraryListExtras internal constructor(
    private val vm: LibraryListViewModel,
    scope: CoroutineScope,
    private val host: SongHost?,
    nowMs: () -> Double,
    apis: ExtraApis,
) {
    /**
     * The search screen's **Online results** section (Route.Search with a query, for people who may search online):
     * searched once per screen, not again when the list is sorted or loads again; null on the other lists.
     */
    val online: OnlineResults? = (vm.route as? Route.Search)?.query?.takeIf { it.isNotEmpty() }?.let { _ ->
        apis.onlineSearch?.let { OnlineResults(it, scope, host, ONLINE_PAGE_LIMIT, nowMs) }
    }
    private var onlineStarted = false

    internal fun start() = startOnline()

    internal fun hostChanged() {
        online?.hostChanged()
        startOnline()
    }

    internal fun close() {
        online?.close()
    }

    /** Where "+ Add from link" adds on the loaded list, when the account may use it. */
    internal fun state(): ListStateExtras {
        val target = when {
            vm.uploadTarget == null -> null
            vm.route is Route.Songs -> AddLinkOptions()
            else -> (vm.uploadTarget as? UploadTarget.Playlist)?.let { AddLinkOptions(playlistId = it.id) }
        }
        return ListStateExtras(addLink = target?.takeIf { host?.frameExtras?.canAddFromLink == true })
    }

    /** The online section searches once, as soon as the person is known to be allowed to. */
    private fun startOnline() {
        val o = online ?: return
        if (onlineStarted || vm.closed || !vm.started || !o.allowed) return
        onlineStarted = true
        o.search((vm.route as Route.Search).query)
    }
}

/** "+ Add from link": opens the frame's Add from link dialog for this list. */
fun LibraryListViewModel.addFromLink() {
    val target = state.value.extras.addLink ?: return
    if (!closed) songs.host?.frameExtras?.addFromLink(target)
}
