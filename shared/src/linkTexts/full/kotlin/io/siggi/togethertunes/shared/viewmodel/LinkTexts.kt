package io.siggi.togethertunes.shared.viewmodel

// The texts of the features that make the server fetch media from another service (Add from link, Request Link,
// Search online, Find a music video, an item's source), for every build but the store builds (PLAN.md A12, "Store
// builds without fetching from links"). The store builds of the Apple apps compile src/linkTexts/store/ instead (the
// same names, every text empty), so these strings aren't in their binary; Android's store build loses them to R8
// (StoreBuild). Both files must declare the same names (StoreBuildTest checks it).

/** True in the store builds' copy of this file. */
internal const val LINK_TEXTS_STORE_BUILD: Boolean = false

/** The link features' texts (empty in a store build of the Apple apps). */
object LinkTexts {
    const val ADD_FROM_LINK = "Add from link"
    const val ADD_FROM_LINK_BUTTON = "+ Add from link"
    const val ENTER_LINK = "Enter a link:"
    /** "Enter a link to add to Movies:" is this, the list's name and ":". */
    const val ENTER_LINK_TO = "Enter a link to add to "
    /** The hint under the field: never names a service (CLAUDE.md; the web's names them). */
    const val LINK_HINT = "A link to a song or video."
    const val LOOKING_UP = "Looking up the link…"
    const val ADDED_FETCHING = "Added; it is being fetched and will be ready shortly."

    const val SEARCH_ONLINE = "Search online"
    const val ONLINE_RESULTS = "Online results"
    const val SEARCHING_ONLINE = "Searching online…"
    const val NO_ONLINE_RESULTS = "Nothing found online."
    const val DOWNLOAD_NOTE = "New videos play once they have been downloaded."
    const val LINKS_OFF = "Adding videos from links is turned off on this server."

    const val REQUEST_LINK = "Request Link"
    const val LINK_TO_REQUEST = "Link to request"

    const val OPEN_IN_BROWSER = "Open in browser"
    const val FROM_A_LINK = "From a link"
    const val EXPIRED_FETCHED = "Media expired. Adding it to your library fetches it again."
    const val FETCH_AND_ADD = "Fetch again and add to my library"

    const val FIND_A_MUSIC_VIDEO_TITLE = "Find a music video"
    const val FIND_A_MUSIC_VIDEO = "Find a music video…"
    const val USE_THIS_VIDEO = "Use this video"
    const val NO_VIDEO_FOUND = "No music video found."

    const val GUESTS_CAN_ADD_LINKS = "Guests can add links"
    const val EMPTY_SONGS =
        "No songs or music videos in your library yet. Add songs from a link, or drop audio and video files here."
    const val EMPTY_OWN_PLAYLIST = "This playlist is empty. Add songs from a link."

    const val SERVICE_TITLE = "Online video service"
    const val SERVICE_INTRO = "Links, searches and downloads from online video sites go through the online video service, a " +
        "separate service that runs the downloader and keeps it, its token provider and media tools up to date. Set its URL in " +
        "the Library settings below, and its token unless this server's address is on the service's allow list. Cookies for the " +
        "sites go into the service, not here."
}
