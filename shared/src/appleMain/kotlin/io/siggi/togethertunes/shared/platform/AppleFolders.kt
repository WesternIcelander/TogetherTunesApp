package io.siggi.togethertunes.shared.platform

import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

/**
 * The Apple app's folders, the one place that names them (PLAN.md "App data folders"): data in
 * `Application Support/io.siggi.togethertunes` (servers, prefs, offline databases, pinned media), cache in
 * `Caches/io.siggi.togethertunes`. On macOS these are `~/Library/…` (the app isn't sandboxed), never the 2016
 * TogetherTunes's `~/Library/Application Support/TogetherTunes`; iOS and iPadOS use the same names inside the
 * app's container. Nothing here makes a folder.
 */
object AppleFolders {
    /** The folder name in Application Support and in Caches (the bundle id). */
    const val NAME = "io.siggi.togethertunes"

    /** `<Application Support>/io.siggi.togethertunes`. */
    val supportDir: String get() = "${systemDir(NSApplicationSupportDirectory)}/$NAME"

    /** `<Caches>/io.siggi.togethertunes`. */
    val cachesDir: String get() = "${systemDir(NSCachesDirectory)}/$NAME"

    private fun systemDir(which: ULong): String =
        NSSearchPathForDirectoriesInDomains(which, NSUserDomainMask, true).firstOrNull() as String
}
