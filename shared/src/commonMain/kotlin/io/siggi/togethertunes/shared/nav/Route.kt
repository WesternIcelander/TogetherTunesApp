package io.siggi.togethertunes.shared.nav

// The app's screens as the web router's paths (`../web/src/router.ts`, `routeOf`), so a link copied from
// the web (`https://server/rooms/lounge`, `/playlists/{id}`, `/search?q=…`) opens the matching screen, and
// every screen has the path the web would show for it. Pure logic, no UI.

/**
 * A screen of the app, named by the web's path for it ([path]). The library lists, search, rooms, the
 * room's Now Playing View and Manage Room, items and the account pages; [NotFound] for an app path that
 * names nothing (the web's Not found view).
 */
sealed class Route {
    /** The web's own spelling of the path (with the query, and `#invites` for the Invites tab). */
    abstract val path: String

    /** The room a room route is about (slug or id, decoded), else null. */
    open val roomRef: String? get() = null

    data object Songs : Route() {
        override val path = "/songs"
    }

    data object Movies : Route() {
        override val path = "/movies"
    }

    data object Shows : Route() {
        override val path = "/shows"
    }

    /** One show's seasons and episodes (`/shows?show=<name>`); [name] as the link spells it, not blank. */
    data class Show(val name: String) : Route() {
        override val path: String get() = "/shows?show=" + encodeUriComponent(name)
    }

    data object Videos : Route() {
        override val path = "/videos"
    }

    data object Uncategorized : Route() {
        override val path = "/uncategorized"
    }

    data object Liked : Route() {
        override val path = "/liked"
    }

    /** A playlist; [room] is set for another person's autoplay playlist in that room (`?room=`). */
    data class Playlist(val id: String, val room: String? = null) : Route() {
        override val path: String
            get() = "/playlists/" + encodeUriComponent(id) + (room?.let { "?room=" + encodeUriComponent(it) } ?: "")
    }

    /** The search results for [query] (trimmed; empty: the search screen without a query). */
    data class Search(val query: String = "") : Route() {
        override val path: String
            get() = if (query.isEmpty()) "/search" else "/search?q=" + encodeUriComponent(query)
    }

    /** The room list (`/rooms/`). */
    data object Rooms : Route() {
        override val path = "/rooms/"
    }

    /** A room's view; [ref] is its slug or id. */
    data class Room(val ref: String) : Route() {
        override val path: String get() = roomPath(ref)
        override val roomRef: String get() = ref
    }

    /** A room's Now Playing View (`/rooms/{ref}/now-playing`). */
    data class NowPlaying(val ref: String) : Route() {
        override val path: String get() = roomPath(ref) + "/now-playing"
        override val roomRef: String get() = ref
    }

    /** Manage Room (`/rooms/{ref}/manage`). */
    data class RoomManage(val ref: String) : Route() {
        override val path: String get() = roomPath(ref) + "/manage"
        override val roomRef: String get() = ref
    }

    /** An item's page. */
    data class Item(val id: String) : Route() {
        override val path: String get() = "/items/" + encodeUriComponent(id)
    }

    /** The user's settings; [section] is a tab the web names in the fragment (`invites`). */
    data class Account(val section: String? = null) : Route() {
        override val path: String get() = "/account/" + (section?.let { "#$it" } ?: "")
    }

    data object Encodes : Route() {
        override val path = "/encodes/"
    }

    data object Admin : Route() {
        override val path = "/admin/"
    }

    /** An app path that names no screen (the web's Not found view); [rawPath] as given. */
    data class NotFound(val rawPath: String) : Route() {
        override val path: String get() = rawPath
    }

    companion object {
        /** The settings' Invites tab ([Account.section]; the web's `/account/#invites`). */
        const val INVITES = "invites"

        /**
         * The route of a link: a path (`/rooms/lounge`, with query and fragment) or an absolute URL on
         * [baseUrl]'s origin (scheme, host and port, the host in any case). Null for what isn't an app
         * screen: another site, the server's own paths (`/api/…`, `/media/…`, …; [isAppPath]) and the web
         * pages the app has no screen for (login, register, password, setup, the consent and device code
         * pages: the app is always signed in, and signs in through the system browser).
         */
        fun parse(link: String, baseUrl: String? = null): Route? {
            val trimmed = link.trim()
            val rest = when {
                trimmed.startsWith("/") && !trimmed.startsWith("//") -> trimmed
                baseUrl != null -> pathOnOrigin(trimmed, baseUrl) ?: return null
                else -> return null
            }
            val hash = rest.indexOf('#')
            val beforeHash = if (hash >= 0) rest.substring(0, hash) else rest
            val fragment = if (hash >= 0) rest.substring(hash + 1) else ""
            val q = beforeHash.indexOf('?')
            val pathname = if (q >= 0) beforeHash.substring(0, q) else beforeHash
            val query = if (q >= 0) beforeHash.substring(q + 1) else ""
            return of(pathname, query, fragment)
        }

        /**
         * The route of [pathname] (still percent-encoded) with its [query] (without `?`) and [fragment]
         * (without `#`): the web's `routeOf`, with its aliases (no trailing slash, `/library/`, the old
         * `.html` names), `/` as All My Songs (where the web sends signed-in users), and null where
         * [parse] says so.
         */
        fun of(pathname: String, query: String = "", fragment: String = ""): Route? {
            if (!isAppPath(pathname)) return null
            if (pathname in WEB_ONLY) return null
            FIXED[pathname]?.let { fixed ->
                return when (fixed) {
                    is Search -> Search(queryParam(query, "q")?.trim().orEmpty())
                    is Shows -> queryParam(query, "show")?.takeIf { it.isNotBlank() }?.let { Show(it) } ?: Shows
                    is Account -> Account(fragment.takeIf { it.isNotEmpty() })
                    else -> fixed
                }
            }
            ROOM.matchEntire(pathname)?.let { m -> decodeSegment(m.groupValues[1])?.takeIf { it.isNotEmpty() }?.let { return Room(it) } }
            NOW_PLAYING.matchEntire(pathname)?.let { m ->
                decodeSegment(m.groupValues[1])?.takeIf { it.isNotEmpty() }?.let { return NowPlaying(it) }
            }
            MANAGE.matchEntire(pathname)?.let { m ->
                decodeSegment(m.groupValues[1])?.takeIf { it.isNotEmpty() }?.let { return RoomManage(it) }
            }
            ITEM.matchEntire(pathname)?.let { m -> decodeSegment(m.groupValues[1])?.takeIf { it.isNotEmpty() }?.let { return Item(it) } }
            PLAYLIST.matchEntire(pathname)?.let { m ->
                decodeSegment(m.groupValues[1])?.takeIf { it.isNotEmpty() }?.let { id ->
                    return Playlist(id, queryParam(query, "room")?.takeIf { it.isNotEmpty() })
                }
            }
            return NotFound(pathname)
        }

        /**
         * Whether the server sends the web app for this path (the web's `isAppPath`): not under one of
         * [SERVER_PREFIXES], no empty, dot or dot-file segments (but a trailing slash), no backslash or NUL,
         * and not file-like (a last segment with a dot, other than the old `.html` page names).
         */
        fun isAppPath(pathname: String): Boolean {
            if (!pathname.startsWith("/") || pathname.contains('\\') || pathname.contains('\u0000')) return false
            val segments = pathname.substring(1).split("/")
            if (segments[0] in SERVER_PREFIXES) return false
            for ((i, segment) in segments.withIndex()) {
                if (if (segment.isEmpty()) i < segments.size - 1 else segment.startsWith(".")) return false
            }
            val last = segments.last()
            return !last.contains('.') || last.endsWith(".html")
        }

        /** First path segments the server answers itself (the web's `SERVER_PREFIXES`). */
        val SERVER_PREFIXES: List<String> = listOf("api", "media", "live", "auth", "r", "ws", "test", "js", "css", "avatars")

        private val WEB_ONLY = setOf(
            "/login", "/login.html", "/register", "/register.html", "/password", "/password.html",
            "/setup", "/setup.html", "/authorize", "/link",
        )

        // Lazy: the screens are objects nested in this class, still being made while its companion is.
        private val FIXED: Map<String, Route> by lazy { fixedRoutes() }

        private fun fixedRoutes(): Map<String, Route> = buildMap {
            put("/", Songs)
            put("/index.html", Songs)
            for (p in listOf("/library", "/library/", "/playlists", "/playlists/", "/songs", "/songs/")) put(p, Songs)
            put("/movies", Movies)
            put("/movies/", Movies)
            put("/shows", Shows)
            put("/shows/", Shows)
            put("/videos", Videos)
            put("/videos/", Videos)
            put("/liked", Liked)
            put("/liked/", Liked)
            put("/uncategorized", Uncategorized)
            put("/uncategorized/", Uncategorized)
            put("/search", Search())
            put("/search/", Search())
            put("/rooms", Rooms)
            put("/rooms/", Rooms)
            put("/encodes", Encodes)
            put("/encodes/", Encodes)
            put("/account", Account())
            put("/account/", Account())
            put("/admin", Admin)
            put("/admin/", Admin)
        }

        private val ROOM = Regex("^/rooms/([^/]+)/?$")
        private val NOW_PLAYING = Regex("^/rooms/([^/]+)/now-playing/?$")
        private val MANAGE = Regex("^/rooms/([^/]+)/manage/?$")
        private val ITEM = Regex("^/items/([^/]+)/?$")
        private val PLAYLIST = Regex("^/playlists/([^/]+)/?$")

        private fun roomPath(ref: String) = "/rooms/" + encodeUriComponent(ref)

        /** The path, query and fragment of [url] when it is on [baseUrl]'s origin, else null. */
        private fun pathOnOrigin(url: String, baseUrl: String): String? {
            val (origin, rest) = splitOrigin(url) ?: return null
            val (base, _) = splitOrigin(baseUrl) ?: return null
            if (origin != base) return null
            return rest.ifEmpty { "/" }
        }

        /** `scheme://host[:port]` (lower case, default ports dropped) and the rest (path, query, fragment). */
        private fun splitOrigin(url: String): Pair<String, String>? {
            val sep = url.indexOf("://")
            if (sep <= 0) return null
            val scheme = url.substring(0, sep).lowercase()
            if (scheme != "http" && scheme != "https") return null
            val start = sep + 3
            val end = url.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) url.length else it }
            var authority = url.substring(start, end).lowercase()
            if (authority.isEmpty() || authority.contains('@')) return null
            if (scheme == "http") authority = authority.removeSuffix(":80")
            if (scheme == "https") authority = authority.removeSuffix(":443")
            var rest = url.substring(end)
            if (rest.startsWith("?") || rest.startsWith("#")) rest = "/$rest"
            return "$scheme://$authority" to rest
        }
    }
}

/** The value of [name] in a query string (`a=1&q=x+y`), decoded as a form does (`+` is a space); null when absent or broken. */
internal fun queryParam(query: String, name: String): String? {
    for (part in query.split('&')) {
        if (part.isEmpty()) continue
        val eq = part.indexOf('=')
        val key = decodeComponent(if (eq >= 0) part.substring(0, eq) else part, plusIsSpace = true) ?: continue
        if (key != name) continue
        return decodeComponent(if (eq >= 0) part.substring(eq + 1) else "", plusIsSpace = true)
    }
    return null
}

/** A path segment, percent-decoded as UTF-8 (the web's `decodeURIComponent`); null when it is broken. */
internal fun decodeSegment(s: String): String? = decodeComponent(s, plusIsSpace = false)

private fun decodeComponent(s: String, plusIsSpace: Boolean): String? {
    if (!s.contains('%') && !(plusIsSpace && s.contains('+'))) return s
    val bytes = ArrayList<Byte>(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        when {
            c == '%' -> {
                if (i + 2 >= s.length) return null
                val hi = s[i + 1].digitToIntOrNull(16) ?: return null
                val lo = s[i + 2].digitToIntOrNull(16) ?: return null
                bytes += (hi * 16 + lo).toByte()
                i += 3
            }
            c == '+' && plusIsSpace -> {
                bytes += ' '.code.toByte()
                i++
            }
            else -> {
                for (b in c.toString().encodeToByteArray()) bytes += b
                i++
            }
        }
    }
    val array = bytes.toByteArray()
    return try {
        array.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        null
    }
}

/** The web's `encodeURIComponent`: everything but `A–Z a–z 0–9 - _ . ! ~ * ' ( )` percent-encoded as UTF-8. */
fun encodeUriComponent(s: String): String {
    val out = StringBuilder(s.length)
    for (b in s.encodeToByteArray()) {
        val c = (b.toInt() and 0xff)
        val ch = c.toChar()
        if (c < 0x80 && (ch.isLetterOrDigit() || ch in "-_.!~*'()")) {
            out.append(ch)
        } else {
            out.append('%').append(HEX[c shr 4]).append(HEX[c and 0xf])
        }
    }
    return out.toString()
}

private const val HEX = "0123456789ABCDEF"
