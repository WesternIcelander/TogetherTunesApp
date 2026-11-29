package io.siggi.togethertunes.shared

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp

private class DesktopPlatform : Platform {
    override val name: String = System.getProperty("os.name") ?: "Desktop"
}

actual fun getPlatform(): Platform = DesktopPlatform()

internal actual fun createHttpClient(): HttpClient = HttpClient(OkHttp)
