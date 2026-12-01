package io.siggi.togethertunes.shared.nav

// Links into the app (PLAN.md A9): `togethertunes://` links, the web URLs of a server added here and paths of the
// server in use, read into the server they are on and the screen they name. Every server has its own domain, so
// the app can't claim the servers' https links (no universal / App Links); a `togethertunes://` link is the web
// URL with `togethertunes` as its scheme (`togethertunes://tunes.example/rooms/lounge`, with the port and the
// server's path prefix as the web URL has them), and the system hands it to the app. Pure logic, no UI.

/** The app's own URL scheme (also `server-info`'s `appLogin.scheme`). */
const val APP_LINK_SCHEME = "togethertunes"

/** A server a link can lead to: the app's id for it and its `publicBaseUrl` (normalised). */
data class LinkServer(val id: String, val baseUrl: String)

/** Where a link leads ([AppLinks.resolve]). */
sealed class LinkTarget {
    /** [route] on the server [serverId]. */
    data class Screen(val serverId: String, val route: Route) : LinkTarget()

    /** A link to a server that isn't added here; [address] is its host (and port and path prefix). */
    data class UnknownServer(val address: String) : LinkTarget()

    /** On a server added here, or not a link at all, but no screen of the app (an API path, a stream URL, a typo). */
    data object NotAScreen : LinkTarget()

    /** The sign-in's redirect (`togethertunes://auth/callback`): the login launcher has it, nothing to open. */
    data object Ignored : LinkTarget()
}

/** Reads and makes links into the app. */
object AppLinks {
    /** The host of the sign-in's redirect (`togethertunes://auth/callback`), never a server's. */
    const val AUTH_HOST = "auth"

    /**
     * The `togethertunes://` link of [route] on the server at [baseUrl] (`https://tunes.example:8443/tt` + `/rooms/x`
     * → `togethertunes://tunes.example:8443/tt/rooms/x`); null when [baseUrl] isn't an http(s) URL.
     */
    fun appLink(baseUrl: String, route: Route): String? {
        val base = Base.of(baseUrl) ?: return null
        return "$APP_LINK_SCHEME://" + base.authority + base.prefix.joinToString("") { "/$it" } + route.path
    }

    /**
     * Where [link] leads among [servers] (the servers added here):
     * - a `togethertunes://host[:port][/prefix]/…` link or an `http(s)://` URL (a scheme-less `host/rooms/…` is read
     *   as one too) on a server's host, port and path prefix (the longest prefix that fits; [current] first on a tie);
     * - a path (`/rooms/lounge`) on [current], the server in use;
     *
     * and its screen there ([Route.of]; a path naming nothing is [LinkTarget.NotAScreen]).
     */
    fun resolve(link: String, servers: List<LinkServer>, current: String? = null): LinkTarget {
        val text = link.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return LinkTarget.NotAScreen
        if (text.startsWith("/") && !text.startsWith("//")) {
            val server = current ?: return LinkTarget.NotAScreen
            return screen(server, text)
        }
        val scheme = SCHEME.find(text)?.groupValues?.get(1)?.lowercase()
        val afterScheme = when (scheme) {
            null -> text.removePrefix("//")
            APP_LINK_SCHEME, "http", "https" -> text.substring(scheme.length + 3)
            else -> return LinkTarget.NotAScreen
        }
        // Scheme-less text needs a path to be a link (`lounge` is a room's name, not a server).
        if (scheme == null && afterScheme.indexOf('/') < 0) return LinkTarget.NotAScreen
        val end = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) afterScheme.length else it }
        val authority = afterScheme.substring(0, end).lowercase()
        var rest = afterScheme.substring(end)
        if (authority.isEmpty() || authority.contains('@')) return LinkTarget.NotAScreen
        if (scheme == APP_LINK_SCHEME && authority == AUTH_HOST) return LinkTarget.Ignored
        val (host, port) = splitAuthority(authority) ?: return LinkTarget.NotAScreen
        if (host.isEmpty()) return LinkTarget.NotAScreen
        val linkPort = port ?: when (scheme) {
            "https" -> 443
            "http" -> 80
            else -> null // togethertunes:// and scheme-less: the server's own default port
        }
        if (rest.startsWith("?") || rest.startsWith("#")) rest = "/$rest"
        if (rest.isEmpty()) rest = "/"
        val path = rest.substringBefore('#').substringBefore('?')
        val segments = path.split('/').drop(1)

        var best: Pair<LinkServer, Base>? = null
        for (s in servers) {
            val base = Base.of(s.baseUrl) ?: continue
            if (base.host != host) continue
            if (linkPort != null && linkPort != base.port) continue
            if (linkPort == null && !base.defaultPort) continue
            if (segments.size < base.prefix.size || segments.subList(0, base.prefix.size) != base.prefix) continue
            val b = best
            if (b == null || base.prefix.size > b.second.prefix.size || (base.prefix.size == b.second.prefix.size && s.id == current)) {
                best = s to base
            }
        }
        val match = best ?: return LinkTarget.UnknownServer(authority + unknownPrefix(segments))
        val (server, base) = match
        var inner = rest
        for (segment in base.prefix) inner = inner.removePrefix("/$segment")
        if (inner.isEmpty() || inner.startsWith("?") || inner.startsWith("#")) inner = "/$inner"
        return screen(server.id, inner)
    }

    /** A guess at an unknown server's path prefix for its message: the segments before the site's first own route. */
    private fun unknownPrefix(segments: List<String>): String {
        val at = segments.indexOfFirst { it in ROUTES }
        val prefix = if (at < 0) emptyList() else segments.subList(0, at)
        return prefix.joinToString("") { "/$it" }
    }

    private fun screen(serverId: String, pathQueryFragment: String): LinkTarget {
        val hash = pathQueryFragment.indexOf('#')
        val beforeHash = if (hash >= 0) pathQueryFragment.substring(0, hash) else pathQueryFragment
        val fragment = if (hash >= 0) pathQueryFragment.substring(hash + 1) else ""
        val q = beforeHash.indexOf('?')
        val pathname = if (q >= 0) beforeHash.substring(0, q) else beforeHash
        val query = if (q >= 0) beforeHash.substring(q + 1) else ""
        val route = Route.of(pathname, query, fragment)
        if (route == null || route is Route.NotFound) return LinkTarget.NotAScreen
        return LinkTarget.Screen(serverId, route)
    }

    /** `host` and the port (null: none given) of a lower-case authority; IPv6 hosts keep their brackets. */
    private fun splitAuthority(authority: String): Pair<String, Int?>? {
        val hostEnd = if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close < 0) return null
            close + 1
        } else {
            authority.indexOf(':').let { if (it < 0) authority.length else it }
        }
        val host = authority.substring(0, hostEnd)
        val portText = authority.substring(hostEnd)
        if (portText.isEmpty()) return host to null
        if (!portText.startsWith(":")) return null
        val digits = portText.substring(1)
        if (digits.isEmpty()) return host to null
        val port = digits.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return host to port
    }

    /** A server's base URL taken apart: host (IPv6 in brackets), the port it is reached on, and its path prefix. */
    private class Base(val host: String, val port: Int, val defaultPort: Boolean, val prefix: List<String>) {
        val authority: String get() = if (defaultPort) host else "$host:$port"

        companion object {
            fun of(baseUrl: String): Base? {
                val scheme = SCHEME.find(baseUrl)?.groupValues?.get(1)?.lowercase() ?: return null
                val default = when (scheme) {
                    "https" -> 443
                    "http" -> 80
                    else -> return null
                }
                val after = baseUrl.substring(scheme.length + 3)
                val end = after.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) after.length else it }
                val (host, port) = splitAuthority(after.substring(0, end).lowercase()) ?: return null
                if (host.isEmpty()) return null
                val path = after.substring(end).substringBefore('?').substringBefore('#')
                val prefix = path.split('/').filter { it.isNotEmpty() }
                return Base(host, port ?: default, port == null || port == default, prefix)
            }
        }
    }

    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://")

    /** The first path segments of the site's own pages (for an unknown server's prefix). */
    private val ROUTES = setOf("rooms", "items", "playlists", "library", "songs", "movies", "shows", "videos", "liked", "search", "r")
}
