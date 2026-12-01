package io.siggi.togethertunes.shared

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.POOL_IDLE_SECONDS
import okhttp3.ConnectionPool
import java.util.concurrent.TimeUnit

private class DesktopPlatform : Platform {
    override val name: String = System.getProperty("os.name") ?: "Desktop"
}

actual fun getPlatform(): Platform = DesktopPlatform()

/** OkHttp with idle connections dropped before the server times them out ([POOL_IDLE_SECONDS]). */
internal actual fun createHttpClient(): HttpClient = HttpClient(OkHttp) {
    engine {
        config { connectionPool(ConnectionPool(5, POOL_IDLE_SECONDS, TimeUnit.SECONDS)) }
    }
}
