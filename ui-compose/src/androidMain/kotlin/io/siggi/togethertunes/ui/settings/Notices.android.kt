package io.siggi.togethertunes.ui.settings

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import io.siggi.togethertunes.shared.viewmodel.AboutRules
import java.io.FileNotFoundException

/** The app's asset (androidApp's generateThirdPartyNotices). */
internal actual fun platformNoticesLoader(context: Any?): suspend () -> String? = {
    val assets = (context as Context).assets
    try {
        assets.open(AboutRules.NOTICES_FILE).use { it.readBytes().decodeToString() }
    } catch (_: FileNotFoundException) {
        null
    }
}

@Composable
internal actual fun noticesContext(): Any? = LocalContext.current.applicationContext
