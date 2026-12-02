package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.AppVersion
import io.siggi.togethertunes.shared.api.model.ServerInfo

// Settings → About (PLAN.md A11 "App identity"; the app's own tab, the web has none): the app's name and version
// (gradle.properties, through AppVersion) and the server's address and version (`GET /api/server-info`).

/** Settings → About. */
data class AboutPane(
    val appName: String = AppVersion.NAME,
    /** "1.0.0 (1)": the version and the build. */
    val appVersion: String = AboutRules.appVersion(AppVersion.VERSION, AppVersion.BUILD),
    /** The server's address (its `publicBaseUrl`). */
    val server: String = "",
    /** The server's version ("Loading…" until it answers; [AboutRules.UNKNOWN] when it can't be read). */
    val serverVersion: String = FrameViewModel.LOADING,
    /** Why the server's version couldn't be read (offline, an error). */
    val serverError: String? = null,
)

object AboutRules {
    const val TAB = "About"
    const val APP = "App"
    const val SERVER = "Server"
    const val VERSION = "Version"
    const val ADDRESS = "Address"
    const val UNKNOWN = "Unknown"

    /** The app's version with its build: "1.0.0 (1)". */
    fun appVersion(version: String, build: Int): String = "$version ($build)"

    /** The server's version as `server-info` gives it ([UNKNOWN] when it says none). */
    fun serverVersion(info: ServerInfo): String = info.version.trim().ifEmpty { UNKNOWN }
}
