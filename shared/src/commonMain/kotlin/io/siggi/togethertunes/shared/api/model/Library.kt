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
