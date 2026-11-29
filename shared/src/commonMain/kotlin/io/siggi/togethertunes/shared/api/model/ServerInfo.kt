package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/**
 * `GET /api/server-info` (anyone, no auth; `../plan/docs/apps.md#logging-in`): what an app checks
 * before signing in. [name] is always `"TogetherTunes"` (it identifies the software, not the site).
 */
@Serializable
data class ServerInfo(
    val name: String = "",
    val version: String = "",
    /** Raised by the server when the API changes in a way older apps can't follow. */
    val apiVersion: Int = 0,
    /** The server's own address (origin plus an optional path prefix, no trailing `/`). Use it from here on. */
    val publicBaseUrl: String = "",
    /** The site logo (`{publicBaseUrl}/img/logo128.png`). */
    val iconUrl: String? = null,
    val appLogin: AppLoginInfo = AppLoginInfo(),
) {
    companion object {
        /** [name] of every TogetherTunes server. */
        const val SERVER_NAME = "TogetherTunes"
    }
}

/** `server-info`'s `appLogin`: the app login endpoints and the bearer token lifetime. */
@Serializable
data class AppLoginInfo(
    /** The `/authorize` page (opened in the system browser). */
    val authorize: String = "",
    /** `POST /api/oauth/token`. */
    val token: String = "",
    /** `POST /api/oauth/device` (device code login). */
    val deviceAuthorization: String = "",
    /** The custom URL scheme of the mobile redirect (`togethertunes`). */
    val scheme: String = "",
    /** How long a bearer token lasts without use (sliding), in seconds. */
    val tokenIdleSeconds: Long = 0,
)
