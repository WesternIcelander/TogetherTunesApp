package io.siggi.togethertunes.ui.settings

import androidx.compose.runtime.Composable
import io.siggi.togethertunes.shared.viewmodel.AboutRules

/** A resource in the app's jar (desktopApp's generateThirdPartyNotices). */
internal actual fun platformNoticesLoader(context: Any?): suspend () -> String? = {
    val loader = Thread.currentThread().contextClassLoader ?: AboutRules::class.java.classLoader
    loader.getResourceAsStream(AboutRules.NOTICES_FILE)?.use { it.readBytes().decodeToString() }
}

@Composable
internal actual fun noticesContext(): Any? = null
