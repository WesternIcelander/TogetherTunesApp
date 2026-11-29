package io.siggi.togethertunes.shared.player

/**
 * What a [PlatformPlayer] plays: a file on the server (or anywhere over HTTP) or a local copy.
 *
 * `toString()` never shows secrets: the URL's `sig` and `token` query values are replaced
 * ([redactMediaUrl]) and only the names of the headers are shown, so a source can be logged.
 */
sealed class MediaSource {
    /** Whether the file has a video track the player should show (false: audio only, or the video is ignored). */
    abstract val hasVideo: Boolean

    /**
     * A file over HTTP(S). [headers] are sent with every request the player makes for it (the bearer
     * header for the app's own media; empty for signed media URLs, which carry their own `sig`).
     */
    class Url(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        override val hasVideo: Boolean = false,
    ) : MediaSource() {
        override fun equals(other: Any?): Boolean =
            other is Url && url == other.url && headers == other.headers && hasVideo == other.hasVideo

        override fun hashCode(): Int = (url.hashCode() * 31 + headers.hashCode()) * 31 + hasVideo.hashCode()

        override fun toString(): String =
            "Url(${redactMediaUrl(url)}, headers=${headers.keys.sorted()}, hasVideo=$hasVideo)"
    }

    /** A local file (an offline or cached copy), by its absolute path. */
    class File(
        val path: String,
        override val hasVideo: Boolean = false,
    ) : MediaSource() {
        override fun equals(other: Any?): Boolean = other is File && path == other.path && hasVideo == other.hasVideo

        override fun hashCode(): Int = path.hashCode() * 31 + hasVideo.hashCode()

        override fun toString(): String = "File($path, hasVideo=$hasVideo)"
    }
}

/** The query parameters whose values are capabilities and never go into a log. */
private val SECRET_QUERY_KEYS = setOf("sig", "token")

/**
 * [url] with the values of its `sig` and `token` query parameters replaced by `…`, for logs and debug
 * screens (signed media URLs and stream URL tokens must never be logged).
 */
fun redactMediaUrl(url: String): String {
    val q = url.indexOf('?')
    if (q < 0) return url
    val hash = url.indexOf('#', q)
    val query = if (hash < 0) url.substring(q + 1) else url.substring(q + 1, hash)
    val rest = if (hash < 0) "" else url.substring(hash)
    val redacted = query.split('&').joinToString("&") { part ->
        val eq = part.indexOf('=')
        if (eq >= 0 && part.substring(0, eq).lowercase() in SECRET_QUERY_KEYS) part.substring(0, eq + 1) + "…" else part
    }
    return url.substring(0, q + 1) + redacted + rest
}
