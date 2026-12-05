package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.ConnectionTest
import io.siggi.togethertunes.shared.admin.ServiceStatus
import io.siggi.togethertunes.shared.admin.UpdateLog
import io.siggi.togethertunes.shared.admin.UpdateStarted

// The online video service box (Administration → Settings; `youtubeservice.ts` in generic words): its setting keys,
// texts and rules. Full builds only (PLAN.md A12).

/** The online video service box's rules and texts. */
object ServiceBoxRules {
    const val SERVICE_URL = "youtube.serviceUrl" // not-ui
    const val SERVICE_TOKEN = "youtube.serviceToken" // not-ui

    const val SERVICE_TITLE = LinkTexts.SERVICE_TITLE
    const val SERVICE_INTRO = LinkTexts.SERVICE_INTRO
    const val UPDATE_NOW = "Update now"
    const val SHOW_LOG = "Show update log"
    const val TEST_CONNECTION = "Test connection"
    const val TESTING = "Testing…"

    /** While an update runs (the box polls meanwhile and Update now is off). */
    fun updating(s: ServiceStatus): Boolean = s.updating == true

    /** The first line: set up or not, reachable or not. */
    fun serviceStatusText(s: ServiceStatus): String = ServiceBoxTexts.statusText(s, updating(s))

    /** One line per known version, with generic labels. */
    fun versionLines(s: ServiceStatus): List<String> = ServiceBoxTexts.versionLines(s)

    /** The token providers' health, or null if unknown. */
    fun providerText(s: ServiceStatus): String? = ServiceBoxTexts.providerText(s)

    /** The last update's line and whether it is a warning (even the newest tools fail), or null. */
    fun lastUpdateText(s: ServiceStatus): Pair<String, Boolean>? = ServiceBoxTexts.lastUpdateText(s)

    /** What Update now says. */
    fun startedText(u: UpdateStarted): String = ServiceBoxTexts.startedText(u)

    /** The update log's text. */
    fun logText(l: UpdateLog): String = ServiceBoxTexts.logText(l)

    /** Test connection's result and whether it is good (the service answers and accepts the token). */
    fun testText(t: ConnectionTest): Pair<String, Boolean> = ServiceBoxTexts.testText(t)
}

/** The online video service box's texts. */
object ServiceBoxTexts {
    private const val THE_SERVICE = "the online video service"

    /** The first line: set up or not, reachable or not. */
    fun statusText(s: ServiceStatus, updating: Boolean): String {
        if (!s.configured) return "No online video service is set (its URL in the Library settings), so links to online videos and searches don't work."
        if (!s.reachable) return "The online video service can't be reached" + (s.error?.let { ": $it" } ?: ".")
        val jobs = s.activeJobs?.let { " $it " + (if (it == 1) "download" else "downloads") + " running." }.orEmpty()
        return (if (updating) "The online video service is updating its tools…" else "The online video service is running.") + jobs
    }

    /** One line per known version, with generic labels. */
    fun versionLines(s: ServiceStatus): List<String> {
        val v = s.versions ?: return emptyList()
        return buildList {
            fun add(label: String, value: String?, extra: String? = null) {
                if (!value.isNullOrEmpty()) add("$label $value" + extra.orEmpty())
            }
            add("Downloader", v.ytdlp, v.channel?.let { " ($it)" })
            add("Downloader challenge solver", v.ytdlpEjs)
            add("Token provider plugin", v.tokenPlugin)
            add("Token provider", v.tokenProvider)
            add("JavaScript runtime", v.deno)
            add("Media tools", v.ffmpeg)
        }
    }

    /** The token providers' health, or null if unknown. */
    fun providerText(s: ServiceStatus): String? {
        val p = s.providers ?: return null
        if (p.total == 0) return "No token provider is running."
        return if (p.ready == p.total) "Token provider ready." else "Token providers ready: ${p.ready} of ${p.total}."
    }

    /** The last update's line and whether it is a warning (even the newest tools fail), or null. */
    fun lastUpdateText(s: ServiceStatus): Pair<String, Boolean>? {
        val u = s.lastUpdate ?: return null
        val result = u.result ?: return null
        val whenText = if (u.time == null) "Last update" else "Last update " + u.time
        return when (result) {
            "updated" -> "$whenText: updated to newer tools." to false
            "up_to_date" -> "$whenText: already up to date." to false
            "rejected" -> "$whenText: newer tools failed their self-test, so the current ones stay." to false
            "failing" -> "$whenText: even the newest tools fail their self-test; online video links probably don't work until a fix ships." to true
            else -> "$whenText: $result." to false
        }
    }

    /** What Update now says. */
    fun startedText(u: UpdateStarted): String =
        if (u.started) "Update started; the new tools are tested before they are used." else "No update started" + (u.reason?.let { ": $it." } ?: ".")

    /** The update log's text. */
    fun logText(l: UpdateLog): String {
        val log = l.log ?: return "The online video service hasn't updated its tools yet."
        return (if (l.truncated) "(only the end of the log)\n" else "") + log
    }

    /** Test connection's result and whether it is good (the service answers and accepts the token). */
    fun testText(t: ConnectionTest): Pair<String, Boolean> {
        val where = if (t.url == null) THE_SERVICE else "$THE_SERVICE at ${t.url}"
        if (!t.reachable) return "Can't reach $where: ${t.error ?: "no answer"}." to false
        return when (t.tokenAccepted) {
            true -> "OK: $where answers and accepts this server." to true
            false -> where.replaceFirstChar { it.uppercaseChar() } + " answers but refuses the token: set its token in the Library " +
                "settings to one of its tokens, or put this server's address on its allow list." to false
            null -> (t.error ?: "${where.replaceFirstChar { it.uppercaseChar() }} gave an unexpected answer.") to false
        }
    }
}
