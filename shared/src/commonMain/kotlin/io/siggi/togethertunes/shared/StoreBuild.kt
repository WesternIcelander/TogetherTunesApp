package io.siggi.togethertunes.shared

import io.siggi.togethertunes.shared.viewmodel.LINK_TEXTS_STORE_BUILD

/**
 * The store build (PLAN.md A12, "Store builds without fetching from links"; App Store Review Guideline 5.2.3 and Google
 * Play's policy on downloading from video services): the App Store / TestFlight and Google Play builds leave out every
 * feature that makes the server fetch media from another service. That is Add from link (the dialog and every way to
 * it, links dropped on the library or the queue), Request Link, Search online with its Online results, Find a music
 * video, fetching an expired or failed linked item again (Retry, "Fetch again"), the rooms' "Guests can add links",
 * the admin's online video service box and its settings, and any sign of an item's source ("From a link", Open in
 * browser for its page). Items already on the server play, download and show like any other. The server enforces its
 * rules as before; this only removes the app's entry points.
 *
 * The flag is compiled in: the Apple apps' AppStore configuration builds `shared` with the Gradle property
 * `togethertunes.storeBuild=true` (src/linkTexts/store/, the texts empty, [enabled] true from the start) and the
 * Swift code with `APP_STORE`; Android's `store` build type sets [enabled] from `BuildConfig.STORE_BUILD` at start and
 * tells R8 that it is always true (androidApp/store-rules.pro), so the features' code and texts are removed. The
 * builds outside the stores (the sideload IPA, the GitHub APK, the desktop packages, the Mac DMG) keep everything.
 */
object StoreBuild {
    /** True in a store build. Set once at start (tests flip it); every check of a link feature reads it. */
    var enabled: Boolean = LINK_TEXTS_STORE_BUILD
}
