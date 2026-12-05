package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.nav.Route

// The song menu's Find a music video… (PLAN.md A12, "Store builds with no trace of the link features"): full builds
// only. The store build's copy (src/linkFeatures/store/) declares the same functions without it.

/** The permission to import links (`library.youtube`): Add from link, Search online, Find a music video…. */
const val IMPORT_LINKS_PERMISSION = "library.youtube" // not-ui

/** Find a music video… (no linked video yet). */
data object FindVideo : SongMenuEntry() {
    const val LABEL = LinkTexts.FIND_A_MUSIC_VIDEO
    override val label: String get() = LABEL
    override val withoutRoom: Boolean get() = true
}

/** The song menu's own entries of this build: Find a music video… for those who may import links. */
internal fun extraSongMenuEntries(host: SongHost?): List<SongMenuEntry> =
    if (host?.hasPermission(IMPORT_LINKS_PERMISSION) == true) listOf(FindVideo) else emptyList()

/** [entry] (one of [extraSongMenuEntries]) chosen on the row of [itemId]: the search runs on its item page. */
internal fun SongInteractions.extraChoose(entry: SongMenuEntry, itemId: String, route: Route, open: (Route) -> Unit): SongEffect? {
    if (entry != FindVideo) return null
    if (availability().offline) {
        showError(io.siggi.togethertunes.shared.frame.OFFLINE_ACTION)
        return null
    }
    host?.whenItemShown(itemId) { page -> page.whenLoaded { page.tools.findVideo() } }
    open(route)
    return null
}
