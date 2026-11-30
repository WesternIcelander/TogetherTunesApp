package io.siggi.togethertunes.shared.nav

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The web router's paths (`router.test.mjs`), as the app's routes. */
class RouteTest {
    private val id = "0190abcd-ef01-7000-8000-000000000001"

    @Test
    fun fixedScreensWithAndWithoutTheTrailingSlashAndTheOldNames() {
        val cases = mapOf(
            "/" to Route.Songs, "/index.html" to Route.Songs,
            "/rooms" to Route.Rooms, "/rooms/" to Route.Rooms,
            "/library" to Route.Songs, "/library/" to Route.Songs, "/playlists" to Route.Songs, "/playlists/" to Route.Songs,
            "/encodes/" to Route.Encodes, "/encodes" to Route.Encodes, "/account" to Route.Account(), "/admin/" to Route.Admin,
            "/songs" to Route.Songs, "/songs/" to Route.Songs, "/movies" to Route.Movies, "/movies/" to Route.Movies,
            "/shows" to Route.Shows, "/shows/" to Route.Shows, "/videos" to Route.Videos, "/videos/" to Route.Videos,
            "/liked" to Route.Liked, "/uncategorized" to Route.Uncategorized,
            "/search" to Route.Search(), "/search/" to Route.Search(),
        )
        for ((path, route) in cases) assertEquals(route, Route.parse(path), path)
        // and each screen's own path is the web's spelling
        assertEquals(
            listOf("/songs", "/movies", "/shows", "/videos", "/uncategorized", "/liked", "/rooms/", "/encodes/", "/account/", "/admin/"),
            listOf(Route.Songs, Route.Movies, Route.Shows, Route.Videos, Route.Uncategorized, Route.Liked, Route.Rooms, Route.Encodes,
                Route.Account(), Route.Admin).map { it.path },
        )
    }

    @Test
    fun deepLinksRoomsManagementItemsAndPlaylists() {
        assertEquals(Route.Room("lounge"), Route.parse("/rooms/lounge"))
        assertEquals(Route.Room("lounge"), Route.parse("/rooms/lounge/"))
        assertEquals(Route.Room("café"), Route.parse("/rooms/caf%C3%A9"))
        assertEquals("/rooms/caf%C3%A9", Route.Room("café").path)
        assertEquals(Route.RoomManage("lounge"), Route.parse("/rooms/lounge/manage"))
        assertEquals(Route.RoomManage("lounge"), Route.parse("/rooms/lounge/manage/"))
        assertEquals("/rooms/lounge/manage", Route.RoomManage("lounge").path)
        assertEquals(Route.Item(id), Route.parse("/items/$id"))
        assertEquals("/items/$id", Route.Item(id).path)
        assertEquals(Route.Playlist(id), Route.parse("/playlists/$id"))
        assertEquals("/playlists/$id", Route.Playlist(id).path)
        assertEquals("/playlists/a%2Fb", Route.Playlist("a/b").path)
        assertEquals(Route.Playlist("a b"), Route.parse(Route.Playlist("a b").path))
        // another person's autoplay playlist in a room
        assertEquals(Route.Playlist(id, room = "r1"), Route.parse("/playlists/$id?room=r1"))
        assertEquals("/playlists/$id?room=r1", Route.Playlist(id, "r1").path)
        // one show's seasons and episodes (the web's /shows?show=<name>); a blank name is the overview
        assertEquals(Route.Show("The Show"), Route.parse("/shows?show=The+Show"))
        assertEquals(Route.Show("Café & Co"), Route.parse(Route.Show("Café & Co").path))
        assertEquals("/shows?show=The%20Show", Route.Show("The Show").path)
        assertEquals(Route.Shows, Route.parse("/shows?show=%20"))
        assertEquals(Route.Shows, Route.parse("/shows/?other=1"))
    }

    @Test
    fun theNowPlayingViewIsNeverARoomSlug() {
        assertEquals(Route.NowPlaying("lounge"), Route.parse("/rooms/lounge/now-playing"))
        assertEquals(Route.NowPlaying("lounge"), Route.parse("/rooms/lounge/now-playing/"))
        assertEquals(Route.NowPlaying(id), Route.parse("/rooms/$id/now-playing"))
        assertEquals(Route.NowPlaying("café"), Route.parse("/rooms/caf%C3%A9/now-playing"))
        assertEquals("/rooms/caf%C3%A9/now-playing", Route.NowPlaying("café").path)
        assertEquals(Route.Room("now-playing"), Route.parse("/rooms/now-playing"))
        assertEquals(Route.NotFound("/rooms/a/b/now-playing"), Route.parse("/rooms/a/b/now-playing"))
        assertNull(Route.parse("/rooms//now-playing"))
        assertEquals("lounge", Route.parse("/rooms/lounge/now-playing")?.roomRef)
        assertNull(Route.Songs.roomRef)
    }

    @Test
    fun searchKeepsTheQueryAndAccountItsTab() {
        assertEquals(Route.Search("a b"), Route.parse("/search?q=a+b"))
        assertEquals(Route.Search("a b"), Route.parse("/search?q=a%20b"))
        assertEquals(Route.Search("x"), Route.parse("/search/?foo=1&q=%20x%20"))
        assertEquals("/search?q=a%20b", Route.Search("a b").path)
        assertEquals("/search", Route.Search().path)
        assertEquals(Route.Account(Route.INVITES), Route.parse("/account/#invites"))
        assertEquals("/account/#invites", Route.Account(Route.INVITES).path)
        assertEquals(Route.Songs, Route.parse("/songs#top"))
    }

    @Test
    fun unknownAppPathsAreNotFoundAndTheServersOwnPathsAreNothing() {
        for (p in listOf("/items/", "/rooms/a/b/c", "/library/x/y", "/nope", "/rooms/%E0%A4%A", "/room.html", "/item.html")) {
            assertEquals(Route.NotFound(p), Route.parse(p), p)
            assertTrue(Route.isAppPath(p), p)
        }
        for (p in listOf("/api/rooms", "/api", "/media/x/audio.m4a", "/live/t/index.m3u8", "/auth/oidc/x/start", "/r/lounge", "/ws",
            "/test/ws-auto.html", "/test/", "/js/room.js", "/css/main.css", "/favicon.ico", "/rooms/x/cover.jpg", "//library",
            "/a//b", "/./x", "/../x", "/.hidden", "/a\\b", "relative")) {
            assertNull(Route.parse(p), p)
            assertFalse(Route.isAppPath(p), p)
        }
        assertEquals(listOf("api", "media", "live", "auth", "r", "ws", "test", "js", "css", "avatars"), Route.SERVER_PREFIXES)
    }

    @Test
    fun theWebPagesTheAppHasNoScreenFor() {
        for (p in listOf("/login", "/login.html", "/register", "/password", "/setup.html", "/authorize", "/link")) assertNull(Route.parse(p), p)
    }

    @Test
    fun linksCopiedFromTheWebOnThisServerOnly() {
        val base = "https://tunes.example"
        assertEquals(Route.Room("lounge"), Route.parse("https://tunes.example/rooms/lounge", base))
        assertEquals(Route.Room("lounge"), Route.parse("  HTTPS://Tunes.Example:443/rooms/lounge  ", base))
        assertEquals(Route.Search("x"), Route.parse("https://tunes.example/search?q=x", base))
        assertEquals(Route.Songs, Route.parse("https://tunes.example", base))
        assertEquals(Route.Songs, Route.parse("https://tunes.example?x=1", base))
        assertEquals(Route.Item(id), Route.parse("http://localhost:8080/items/$id", "http://localhost:8080/"))
        assertNull(Route.parse("https://other.example/rooms/lounge", base))
        assertNull(Route.parse("http://tunes.example/rooms/lounge", base), "another scheme is another origin")
        assertNull(Route.parse("https://tunes.example:8443/rooms/lounge", base))
        assertNull(Route.parse("https://user@tunes.example/rooms/lounge", base))
        assertNull(Route.parse("ftp://tunes.example/rooms/lounge", base))
        assertNull(Route.parse("https://tunes.example/rooms/lounge"), "no server to compare with")
        assertNull(Route.parse("https://tunes.example/api/rooms", base))
    }

    @Test
    fun encodeUriComponentLikeTheWeb() {
        assertEquals("a%20b%2Fc%3F%23%26", encodeUriComponent("a b/c?#&"))
        assertEquals("-_.!~*'()", encodeUriComponent("-_.!~*'()"))
        assertEquals("caf%C3%A9", encodeUriComponent("café"))
        assertEquals("%F0%9F%8E%B5", encodeUriComponent("🎵"))
    }
}
