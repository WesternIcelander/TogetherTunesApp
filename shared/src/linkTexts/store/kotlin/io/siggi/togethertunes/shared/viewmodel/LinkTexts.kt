package io.siggi.togethertunes.shared.viewmodel

// The store builds' copy of src/linkTexts/full/ (PLAN.md A12, "Store builds without fetching from links"): the same
// names with every text empty, compiled into the Apple apps' store builds (the Gradle property
// togethertunes.storeBuild=true), so the link features' texts aren't in their binary. Nothing shows them: the features
// are left out (StoreBuild).

/** True in the store builds' copy of this file. */
internal const val LINK_TEXTS_STORE_BUILD: Boolean = true

/** The link features' texts: empty in a store build. */
object LinkTexts {
    const val ADD_FROM_LINK = ""
    const val ADD_FROM_LINK_BUTTON = ""
    const val ENTER_LINK = ""
    const val ENTER_LINK_TO = ""
    const val LINK_HINT = ""
    const val LOOKING_UP = ""
    const val ADDED_FETCHING = ""
    const val SEARCH_ONLINE = ""
    const val ONLINE_RESULTS = ""
    const val SEARCHING_ONLINE = ""
    const val NO_ONLINE_RESULTS = ""
    const val DOWNLOAD_NOTE = ""
    const val LINKS_OFF = ""
    const val REQUEST_LINK = ""
    const val LINK_TO_REQUEST = ""
    const val OPEN_IN_BROWSER = ""
    const val FROM_A_LINK = ""
    const val EXPIRED_FETCHED = ""
    const val FETCH_AND_ADD = ""
    const val FIND_A_MUSIC_VIDEO_TITLE = ""
    const val FIND_A_MUSIC_VIDEO = ""
    const val USE_THIS_VIDEO = ""
    const val NO_VIDEO_FOUND = ""
    const val GUESTS_CAN_ADD_LINKS = ""
    const val EMPTY_SONGS = ""
    const val EMPTY_OWN_PLAYLIST = ""
    const val SERVICE_TITLE = ""
    const val SERVICE_INTRO = ""
}
