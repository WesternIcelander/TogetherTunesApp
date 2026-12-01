package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/** An entry of a library (`GET /api/library`, `/api/users/{id}/library`): `{item, addedAt, via}`. */
@Serializable
data class LibraryEntry(
    val item: ItemSummary,
    val addedAt: Long,
    /** How it got there: `manual`, `upload`, `youtube`, … */
    val via: String = "",
)

/**
 * A page of the library's offline sync (`GET /api/library/changes?since=&cursor=&limit=`, `apps.md#offline-sync`):
 * the entries added or changed after `since` ([upserted], oldest change first) and, on the first page only, the items
 * that left the library ([removed]). Every page carries the [libraryVersion] the first page was computed at; store it
 * only after the last page (no [nextCursor]). [full]: the server can't answer from `since`; refetch `GET /api/library`
 * and then store this answer's [libraryVersion]. Versions and cursors are opaque.
 */
@Serializable
data class LibraryChanges(
    val libraryVersion: Long = 0,
    val full: Boolean = false,
    val upserted: List<LibraryEntry> = emptyList(),
    val removed: List<String> = emptyList(),
    val nextCursor: String? = null,
)

/** A search hit (`GET /api/search`, `/api/items/search`): `{item, inYourLibrary}`. */
@Serializable
data class SearchResult(
    val item: ItemSummary,
    val inYourLibrary: Boolean = false,
)

/** A playlist (`GET /api/playlists`): `{id, name, description?, entryCount, createdAt, updatedAt, builtin?, version}`. */
@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val description: String? = null,
    val entryCount: Int = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    /** `likes` for Liked Songs. */
    val builtin: String? = null,
    /** Grows whenever anything `GET /api/playlists/{id}` shows changes. */
    val version: Long = 0,
)

/** `GET /api/playlists/{id}` and `GET /api/me/likes`: the playlist with all its entries, in order. */
@Serializable
data class PlaylistWithEntries(
    val id: String,
    val name: String,
    val description: String? = null,
    val entryCount: Int = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val builtin: String? = null,
    val version: Long = 0,
    val entries: List<PlaylistEntry> = emptyList(),
    /** The order hash over the entries' item ids (`library/PlaylistEdits.kt` `orderHash`); null from older servers. */
    val hash: String? = null,
) {
    /** The playlist without its entries. */
    val playlist: Playlist
        get() = Playlist(id, name, description, entryCount, createdAt, updatedAt, builtin, version)
}

/** An entry of a playlist: `{id, item, addedAt}`. The same item may be in a playlist more than once. */
@Serializable
data class PlaylistEntry(
    val id: String,
    val item: ItemSummary,
    val addedAt: Long = 0,
)

object PlaylistBuiltin {
    const val LIKES = "likes"
}

/** `GET /api/library/shows[?name=]`: the caller's `show` items grouped by show and season. */
@Serializable
data class ShowsResponse(val shows: List<ShowGroup> = emptyList())

/** One show: its seasons, those without a season number first, then 0, 1, … */
@Serializable
data class ShowGroup(val name: String, val seasons: List<ShowSeason> = emptyList())

/** One season of a show ([season] null: episodes without a season number), its episodes by number. */
@Serializable
data class ShowSeason(val season: Int? = null, val episodes: List<LibraryEntry> = emptyList())

/** `GET /api/rooms/{id}/autoplay/playlists/{playlistId}`: another person's playlist selected for autoplay there. */
@Serializable
data class AutoplayPlaylist(val owner: Actor, val playlist: PlaylistWithEntries)

/**
 * `GET /api/rooms/{id}/autoplay` (and every change's answer): the room's autoplay selections, the caller's first,
 * then people in the order they first selected; [canSelect]: the caller may select here now.
 */
@Serializable
data class AutoplaySelections(
    val roomId: String = "",
    val canSelect: Boolean = false,
    val selections: List<AutoplaySelection> = emptyList(),
)

/** One person's autoplay playlists in a room, in their own playlist order. */
@Serializable
data class AutoplaySelection(val user: Actor, val playlists: List<SelectedPlaylist> = emptyList())

/** A playlist selected for autoplay: `{id, name, entryCount, builtin?, selectedAt}`. */
@Serializable
data class SelectedPlaylist(
    val id: String,
    val name: String,
    val entryCount: Int = 0,
    val builtin: String? = null,
    val selectedAt: Long = 0,
)
