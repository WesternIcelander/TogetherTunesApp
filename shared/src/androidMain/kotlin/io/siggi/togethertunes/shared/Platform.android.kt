package io.siggi.togethertunes.shared

import android.os.Build
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.POOL_IDLE_SECONDS
import okhttp3.ConnectionPool
import java.util.concurrent.TimeUnit

private class AndroidPlatform : Platform {
    override val name: String = "Android ${Build.VERSION.SDK_INT}"
    override val canShare: Boolean = true
    override val deviceKind: String = "android"
}

actual fun getPlatform(): Platform = AndroidPlatform()

/** OkHttp with idle connections dropped before the server times them out ([POOL_IDLE_SECONDS]). */
internal actual fun createHttpClient(): HttpClient = HttpClient(OkHttp) {
    engine {
        config { connectionPool(ConnectionPool(5, POOL_IDLE_SECONDS, TimeUnit.SECONDS)) }
    }
}
