package io.siggi.togethertunes.shared

import io.ktor.client.HttpClient

/** What the shared code needs to know about the platform it runs on. */
interface Platform {
    val name: String

    /** The system has a share sheet (Android, Apple): Share shows beside Copy link. Desktop has none. */
    val canShare: Boolean get() = false

    /** The `deviceKind` the room socket's join sends (play on several devices): `ios`, `android` or `desktop` (macOS too). */
    val deviceKind: String get() = "desktop" // not-ui
}

expect fun getPlatform(): Platform

/** An [HttpClient] with the platform's engine (OkHttp on Android and desktop, Darwin on Apple); used through `api.appHttpClient`. */
internal expect fun createHttpClient(): HttpClient
