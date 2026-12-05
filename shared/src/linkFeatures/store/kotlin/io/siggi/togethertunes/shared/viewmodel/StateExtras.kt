package io.siggi.togethertunes.shared.viewmodel

// The store build's copies of the state parts that only src/linkFeatures/full/ fills (PLAN.md A12): empty, and all
// equal, so the states compare as before.

/** What only some builds' item tools show: nothing here. */
class ItemToolsExtras {
    override fun equals(other: Any?): Boolean = other is ItemToolsExtras
    override fun hashCode(): Int = 0
}

/** What only some builds' room views show: nothing here. */
class RoomViewExtras {
    override fun equals(other: Any?): Boolean = other is RoomViewExtras
    override fun hashCode(): Int = 0
}

/** The room view's parts only some builds have: none here. */
@Suppress("UNUSED_PARAMETER")
class RoomViewExtrasPart internal constructor(
    host: RoomViewHost,
    scope: kotlinx.coroutines.CoroutineScope,
    nowMs: () -> Double,
    tickMs: Long,
) {
    internal fun reset() = Unit

    @Suppress("UNUSED_PARAMETER")
    internal fun state(st: io.siggi.togethertunes.shared.api.model.RoomState, alone: Boolean): RoomViewExtras = RoomViewExtras()
}

/** What only some builds' search dropdowns show: nothing here. */
class SearchDropExtras {
    override fun equals(other: Any?): Boolean = other is SearchDropExtras
    override fun hashCode(): Int = 0
}

/** The search dropdown's other kind of results: none here. */
@Suppress("UNUSED_PARAMETER")
class SearchDropExtrasPart internal constructor(
    scope: kotlinx.coroutines.CoroutineScope,
    host: SongHost?,
    nowMs: () -> Double,
    apis: io.siggi.togethertunes.shared.ExtraApis,
) {
    internal fun state(): SearchDropExtras = SearchDropExtras()
    internal fun rowCount(): Int = 0
    internal fun openRow(index: Int): SongEffect? = null
    internal fun clear() = Unit
    internal fun hostChanged() = Unit
    internal fun close() = Unit
}

@Suppress("UNUSED_PARAMETER")
internal fun extraRowDoubleClickAdds(you: io.siggi.togethertunes.shared.api.model.RoomStateYou, alone: Boolean): Boolean = false

@Suppress("UNUSED_PARAMETER")
internal fun extraSongMenuEntries(host: SongHost?): List<SongMenuEntry> = emptyList()

@Suppress("UNUSED_PARAMETER")
internal fun SongInteractions.extraChoose(
    entry: SongMenuEntry,
    itemId: String,
    route: io.siggi.togethertunes.shared.nav.Route,
    open: (io.siggi.togethertunes.shared.nav.Route) -> Unit,
): SongEffect? = null

internal const val EMPTY_SONGS_TEXT = "No songs or music videos in your library yet. Drop audio and video files here."

internal const val EMPTY_OWN_PLAYLIST_TEXT = "This playlist is empty."

/** What only some builds' lists show: nothing here. */
class ListStateExtras {
    override fun equals(other: Any?): Boolean = other is ListStateExtras
    override fun hashCode(): Int = 0
}

/** A library list's parts only some builds have: none here. */
@Suppress("UNUSED_PARAMETER")
class LibraryListExtras internal constructor(
    vm: LibraryListViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    host: SongHost?,
    nowMs: () -> Double,
    apis: io.siggi.togethertunes.shared.ExtraApis,
) {
    internal fun start() = Unit
    internal fun hostChanged() = Unit
    internal fun close() = Unit
    internal fun state(): ListStateExtras = ListStateExtras()
}

/** Library views take no text here. */
internal const val TEXT_DROPS = false

/** Dropped text: nothing this build takes. */
@Suppress("UNUSED_PARAMETER")
fun textFromDrop(uriList: String, text: String): String? = null

@Suppress("UNUSED_PARAMETER")
internal fun extraQueueTextDrop(you: io.siggi.togethertunes.shared.api.model.RoomStateYou): Boolean = false

@Suppress("UNUSED_PARAMETER")
internal fun textDropAllowed(host: DragDropHost): Boolean = false

@Suppress("UNUSED_PARAMETER")
internal fun extraTextToLibrary(host: DragDropHost, t: LibraryTarget, value: String?) = Unit

@Suppress("UNUSED_PARAMETER")
internal fun extraTextToPlaylist(host: DragDropHost, id: String, before: String?, value: String?) = Unit

@Suppress("UNUSED_PARAMETER")
internal fun DragDrop.extraTextToQueue(value: String?) = Unit

/** The frame's parts only some builds have: none here. */
interface FrameExtras {
    /** The frame goes. */
    fun close() = Unit
}

@Suppress("UNUSED_PARAMETER")
internal fun frameExtras(
    frame: FrameViewModel,
    apis: io.siggi.togethertunes.shared.ExtraApis,
    scope: kotlinx.coroutines.CoroutineScope,
    nowMs: () -> Double,
): FrameExtras = object : FrameExtras {}

/** Administration → Settings' parts only some builds have: none here. */
@Suppress("UNUSED_PARAMETER")
class AdminSettingsExtras internal constructor(settings: AdminSettingsViewModel, apis: io.siggi.togethertunes.shared.ExtraApis) {
    internal suspend fun load() = Unit
    internal fun needsPoll(): Boolean = false
    internal suspend fun pollOnce() = Unit
}
