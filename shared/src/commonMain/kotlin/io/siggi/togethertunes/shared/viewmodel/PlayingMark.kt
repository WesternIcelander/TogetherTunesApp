package io.siggi.togethertunes.shared.viewmodel

// The playing song's title in the accent colour (port of ../web/src/playingmark.ts; ui.md "Accent colour"): every
// list that shows songs draws song titles in the text colour, and the title of the song playing for this user in the
// accent. In the queue (rows with a room entry) only the current entry's row is marked, not a later request of the
// same item; elsewhere (library lists, playlists, Recents, Earlier) every row of the playing item. The player bar's,
// Now Playing's and the room view's title line stay in the text colour.

/** What plays for this user: the current entry of the room open here (or of local alone mode). */
data class PlayingSong(val itemId: String, val entryId: String) {
    /**
     * Whether a list row's title is drawn in the accent: by [rowEntryId] in the queue (a row of a room entry), else by
     * [rowItemId].
     */
    fun marks(rowItemId: String, rowEntryId: String? = null): Boolean =
        if (rowEntryId != null) rowEntryId == entryId else rowItemId == itemId

    companion object {
        /** The playing song from the room's current entry; none when nothing plays or the room stopped playing here. */
        fun of(itemId: String?, entryId: String?, stopped: Boolean): PlayingSong? =
            if (itemId == null || entryId == null || stopped) null else PlayingSong(itemId, entryId)
    }
}

/** [PlayingSong.marks] where nothing may play. */
fun PlayingSong?.marks(rowItemId: String, rowEntryId: String? = null): Boolean = this?.marks(rowItemId, rowEntryId) == true
