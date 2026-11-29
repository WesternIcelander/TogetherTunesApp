package io.siggi.togethertunes.shared.servers

import io.ktor.http.URLProtocol
import io.ktor.http.decodeURLPart
import io.ktor.http.parseUrl

/**
 * What the user typed in "Add server", read as an address: `tunes.example`, `tunes.example:8443`,
 * `https://tunes.example/`, `http://192.168.1.5:8080`, a page of the site (`tunes.example/library/`)
 * or a room link (`https://tunes.example/rooms/party`, `tunes.example/r/party`).
 *
 * The server may live under a path prefix (`http.publicBaseUrl` allows one), so the path isn't simply
 * dropped: it is cut before the first segment that is one of the site's own routes (`rooms`, `api`,
 * `library`, …), and the shorter prefixes are tried after it ([candidates]). Query and fragment are
 * dropped. Without a scheme, `https` is tried first, then `http` ([schemes]).
 *
 * [parse] only reads the text; [ServerChecker] asks the candidates which one is a TogetherTunes server.
 */
class ServerAddress private constructor(
    /** The schemes to try, in order: the one typed, or `https` then `http`. */
    val schemes: List<String>,
    /** Lower-case host; an IPv6 address without brackets. */
    val host: String,
    /** The port typed, or `null` when none was. */
    val port: Int?,
    /** The likely path prefix's segments (still percent-encoded); empty for the root. */
    val pathSegments: List<String>,
    /** The room of a room link (`/rooms/{ref}…` or `/r/{slug}`), decoded; `null` otherwise. */
    val roomRef: String?,
) {
    /**
     * The base URLs to ask with [scheme], most likely first: the path prefix, then each shorter one
     * down to the root (at most [MAX_CANDIDATES]).
     */
    fun candidates(scheme: String): List<String> {
        val bases = ArrayList<String>()
        for (n in pathSegments.size downTo 0) {
            bases += baseUrl(scheme, host, port, pathSegments.subList(0, n))
            if (bases.size == MAX_CANDIDATES) {
                // Always try the root last, however deep the path.
                if (n > 0) bases[bases.size - 1] = baseUrl(scheme, host, port, emptyList())
                break
            }
        }
        return bases
    }

    /** Every base URL to try, in order: [candidates] of each of [schemes]. */
    val allCandidates: List<String> get() = schemes.flatMap { candidates(it) }

    override fun toString(): String = "ServerAddress(${allCandidates.firstOrNull()}, room=$roomRef)"

    companion object {
        /** The most base URLs tried per scheme. */
        const val MAX_CANDIDATES = 4

        /**
         * The first path segments of the site's own pages and endpoints (`web/src/router.ts`,
         * `StaticFiles.isAppPath` and the API in `../plan/docs/api.md`): the server's base path ends
         * before them.
         */
        private val SITE_ROUTES = setOf(
            "rooms", "r", "items", "playlists", "library", "encodes", "account", "admin", "login", "register",
            "password", "setup", "link", "authorize", "api", "media", "live", "auth", "ws", "test", "js", "css",
            "img", "avatars",
        )

        private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://")

        /**
         * Reads [input]; throws [InvalidServerAddressException] when it can't be an address (empty,
         * spaces inside, a scheme other than `http`/`https`, no host, a user name or password).
         */
        @Throws(InvalidServerAddressException::class)
        fun parse(input: String): ServerAddress {
            val text = input.trim()
            if (text.isEmpty() || text.any { it.isWhitespace() }) throw InvalidServerAddressException()
            val typedScheme = SCHEME.find(text)?.groupValues?.get(1)?.lowercase()
            val schemes = when (typedScheme) {
                null -> listOf(URLProtocol.HTTPS.name, URLProtocol.HTTP.name)
                URLProtocol.HTTPS.name, URLProtocol.HTTP.name -> listOf(typedScheme)
                else -> throw InvalidServerAddressException()
            }
            // A `//host` without a scheme would be read as a path; and `host:port` needs a scheme for
            // the parser to see the host.
            val url = parseUrl(if (typedScheme == null) "${schemes[0]}://${text.removePrefix("//")}" else text)
                ?: throw InvalidServerAddressException()
            if (url.user != null || url.password != null || hasUserInfo(text)) throw InvalidServerAddressException()
            val host = url.host.lowercase().removePrefix("[").removeSuffix("]")
            if (host.isEmpty() || !host.all { it.isLetterOrDigit() || it in "-._:%" }) throw InvalidServerAddressException()
            // As typed: `:443` stays for the `http` try ([baseUrl] drops a scheme's own default port).
            val port = url.specifiedPort.takeIf { it != 0 }

            val segments = url.encodedPath.split('/').filter { it.isNotEmpty() }
            val routeAt = segments.indexOfFirst { it.lowercase() in SITE_ROUTES }
            val roomRef = if (routeAt >= 0) roomRefAt(segments, routeAt) else null
            val base = when {
                routeAt >= 0 -> segments.subList(0, routeAt)
                // A file (`index.html`) isn't part of the base path.
                segments.isNotEmpty() && segments.last().contains('.') -> segments.dropLast(1)
                else -> segments
            }
            if (base.any { it == "." || it == ".." }) throw InvalidServerAddressException()
            return ServerAddress(schemes, host, port, base, roomRef)
        }

        /**
         * [url] (a `publicBaseUrl`, or a base URL from [candidates]) in the form the app stores and
         * compares: lower-case scheme and host, no default port, no trailing `/`, no query or
         * fragment. `null` when it isn't an `http`/`https` URL with a host.
         */
        fun normalizeBaseUrl(url: String): String? {
            val text = url.trim()
            val scheme = SCHEME.find(text)?.groupValues?.get(1)?.lowercase() ?: return null
            if (scheme != URLProtocol.HTTPS.name && scheme != URLProtocol.HTTP.name) return null
            if (hasUserInfo(text)) return null
            val parsed = parseUrl(text) ?: return null
            val host = parsed.host.lowercase().removePrefix("[").removeSuffix("]")
            if (host.isEmpty()) return null
            return baseUrl(scheme, host, parsed.specifiedPort.takeIf { it != 0 }, parsed.encodedPath.split('/').filter { it.isNotEmpty() })
        }

        /** Whether the authority of [text] (scheme optional) has a `user@` part. */
        private fun hasUserInfo(text: String): Boolean {
            val afterScheme = SCHEME.find(text)?.let { text.substring(it.range.last + 1) } ?: text.removePrefix("//")
            val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            return authority.contains('@')
        }

        private fun roomRefAt(segments: List<String>, at: Int): String? {
            val route = segments[at].lowercase()
            if (route != "rooms" && route != "r") return null
            val raw = segments.getOrNull(at + 1) ?: return null
            val ref = try { raw.decodeURLPart() } catch (_: Exception) { return null }
            return ref.takeIf { it.isNotBlank() }
        }

        private fun baseUrl(scheme: String, host: String, port: Int?, path: List<String>): String {
            val defaultPort = if (scheme == URLProtocol.HTTPS.name) URLProtocol.HTTPS.defaultPort else URLProtocol.HTTP.defaultPort
            return buildString {
                append(scheme).append("://")
                if (host.contains(':')) append('[').append(host).append(']') else append(host)
                if (port != null && port != defaultPort) append(':').append(port)
                for (segment in path) append('/').append(segment)
            }
        }
    }
}

/** The text typed in "Add server" can't be a server address. */
class InvalidServerAddressException : ServerCheckException(CODE, MESSAGE) {
    companion object {
        const val CODE = "invalid_address"
        const val MESSAGE = "Enter the server's address, e.g. tunes.example.com"
    }
}
