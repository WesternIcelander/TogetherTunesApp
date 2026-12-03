package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.ConnectionTest
import io.siggi.togethertunes.shared.admin.ServiceStatus
import io.siggi.togethertunes.shared.admin.UpdateLog
import io.siggi.togethertunes.shared.admin.UpdateStarted

// The store builds' copy of src/linkTexts/full/'s ServiceBoxTexts (PLAN.md A12): a store build has no online video
// service box, so its texts are empty.

/** The online video service box's texts: empty in a store build. */
@Suppress("UNUSED_PARAMETER")
object ServiceBoxTexts {
    fun statusText(s: ServiceStatus, updating: Boolean): String = ""

    fun versionLines(s: ServiceStatus): List<String> = emptyList()

    fun providerText(s: ServiceStatus): String? = null

    fun lastUpdateText(s: ServiceStatus): Pair<String, Boolean>? = null

    fun startedText(u: UpdateStarted): String = ""

    fun logText(l: UpdateLog): String = ""

    fun testText(t: ConnectionTest): Pair<String, Boolean> = "" to false
}
