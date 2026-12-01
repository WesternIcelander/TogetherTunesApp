package io.siggi.togethertunes.shared

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import platform.Foundation.NSProcessInfo

private class ApplePlatform : Platform {
    override val name: String = NSProcessInfo.processInfo.operatingSystemVersionString
    override val canShare: Boolean = true
}

actual fun getPlatform(): Platform = ApplePlatform()

internal actual fun createHttpClient(): HttpClient = HttpClient(Darwin)
