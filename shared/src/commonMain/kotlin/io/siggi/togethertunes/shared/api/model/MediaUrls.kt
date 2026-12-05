package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/**
 * The body of `POST /api/items/{id}/media-urls` (signed media URLs, `apps.md#signed-media-urls`):
 * how long the URLs should work, 60 to 86400 s (null: the server's default, 6 h).
 */
@Serializable
data class MediaUrlsRequest(val ttlSeconds: Int? = null)

/**
 * Signed media URLs for one item version, for players that can't send an `Authorization` header
 * (AVPlayer). [files] maps a file name (`audio.m4a`, `audio-only.m4a`, `mezz.mp4`, `cover.jpg`,
 * `cover-thumb.jpg` whenever there is a cover, `original` when it is served) to its URL relative to the server, `/media/{id}/v/{N}/<file>?sig=…`.
 * The URLs need no other credential and stop working at [expiresAt] (epoch ms on the server's clock,
 * exclusive) or when the session that asked for them ends. `sig` is a credential: `toString()` shows
 * only the file names.
 */
@Serializable
data class MediaUrls(
    val expiresAt: Long,
    /** The item's media version the URLs name (the one current when they were issued). */
    val mediaVersion: Int = 0,
    val files: Map<String, String> = emptyMap(),
) {
    override fun toString(): String = "MediaUrls(expiresAt=$expiresAt, mediaVersion=$mediaVersion, files=${files.keys.sorted()})"
}
