package io.siggi.togethertunes.shared.api.model

/**
 * An item's cover files (`../plan/docs/apps.md`, cover thumbnails): the full [COVER] and its small [THUMB] beside it in
 * the same media version (at most 200 px on its longest side; the server answers with the full cover when it couldn't
 * make one, so the URL always works).
 *
 * The thumbnail is for every cover drawn at about 200 px or smaller (list rows, grid tiles, queue and recents rows, the
 * mini player and the player bar); the full cover stays for the big ones (Now Playing, the item page, the room view)
 * and for the system media controls' artwork. The two have different URLs, so image caches keep them apart.
 */
object CoverFiles {
    const val COVER = "cover.jpg"
    const val THUMB = "cover-thumb.jpg"

    /**
     * The URL of a small cover: [thumbUrl] (the server's `coverThumbUrl`), or [coverUrl] when there is none (an older
     * server without thumbnails).
     */
    fun small(thumbUrl: String?, coverUrl: String?): String? = thumbUrl?.takeIf { it.isNotEmpty() } ?: coverUrl
}

/** The URL of [this] item's small cover ([CoverFiles.small]): its `coverThumbUrl`, else its `coverUrl`. */
val RoomItem.smallCoverUrl: String? get() = CoverFiles.small(coverThumbUrl, coverUrl)
