package io.siggi.togethertunes.shared

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import platform.Foundation.NSProcessInfo

private class ApplePlatform : Platform {
    override val name: String = NSProcessInfo.processInfo.operatingSystemVersionString
    override val canShare: Boolean = true

    @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
    override val deviceKind: String =
        if (kotlin.native.Platform.osFamily == kotlin.native.OsFamily.MACOSX) "desktop" else "ios"
}

actual fun getPlatform(): Platform = ApplePlatform()

internal actual fun createHttpClient(): HttpClient = HttpClient(Darwin)
