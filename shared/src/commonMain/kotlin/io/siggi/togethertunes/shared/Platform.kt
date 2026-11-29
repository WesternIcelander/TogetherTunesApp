package io.siggi.togethertunes.shared

import io.ktor.client.HttpClient

/** What the shared code needs to know about the platform it runs on. */
interface Platform {
    val name: String
}

expect fun getPlatform(): Platform

/** An [HttpClient] with the platform's engine (OkHttp on Android and desktop, Darwin on Apple). */
internal expect fun createHttpClient(): HttpClient
