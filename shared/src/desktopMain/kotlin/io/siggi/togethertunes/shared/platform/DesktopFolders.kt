package io.siggi.togethertunes.shared.platform

import java.io.File
import java.util.Locale

/**
 * The desktop app's folders, the one place that names them (PLAN.md "App data folders"). They never touch the 2016
 * TogetherTunes's folders (`~/Library/Application Support/TogetherTunes` on a Mac, `%APPDATA%\TogetherTunes` on
 * Windows, `~/.togethertunes` elsewhere):
 * - **macOS:** data in `~/Library/Application Support/io.siggi.togethertunes`, cache in
 *   `~/Library/Caches/io.siggi.togethertunes` (the same names the SwiftUI app uses).
 * - **Windows:** data in `%LOCALAPPDATA%\io.siggi\TogetherTunes`, cache in its `Cache` subfolder (Local, not Roaming,
 *   so pinned media aren't copied with roaming profiles).
 * - **Linux and others:** `$XDG_DATA_HOME/togethertunes` (`~/.local/share`), `$XDG_CACHE_HOME/togethertunes`
 *   (`~/.cache`).
 *
 * [osName], [home] and [env] are the system's by default; tests pass their own.
 */
class DesktopFolders(
    osName: String = System.getProperty("os.name").orEmpty(),
    private val home: String = System.getProperty("user.home").orEmpty(),
    private val env: (String) -> String? = System::getenv,
) {
    private val os = osName.lowercase(Locale.ROOT)
    private val mac = os.startsWith("mac") || os.startsWith("darwin")
    private val windows = os.startsWith("windows")

    /** The app's data folder: servers, prefs, offline databases, pinned media, the token fallback. */
    val dataDir: String
        get() = when {
            mac -> File(home, "Library/Application Support/$APPLE_NAME").path
            windows -> windowsBase().path
            else -> File(envDir("XDG_DATA_HOME") ?: "$home/.local/share", LINUX_NAME).path
        }

    /** The OS cache folder for the app (the media cache goes in its `media` subfolder). */
    val cacheDir: String
        get() = when {
            mac -> File(home, "Library/Caches/$APPLE_NAME").path
            windows -> File(windowsBase(), "Cache").path
            else -> File(envDir("XDG_CACHE_HOME") ?: "$home/.cache", LINUX_NAME).path
        }

    private fun windowsBase(): File =
        File(File(envDir("LOCALAPPDATA") ?: File(home, "AppData/Local").path, "io.siggi"), "TogetherTunes")

    private fun envDir(name: String): String? = env(name)?.takeIf { it.isNotEmpty() }

    companion object {
        /** The folder name on Apple systems (the bundle id), in Application Support and in Caches. */
        const val APPLE_NAME = "io.siggi.togethertunes"
        const val LINUX_NAME = "togethertunes"
    }
}
