package io.siggi.togethertunes.shared.nav

import kotlin.test.Test
import kotlin.test.assertEquals

/** Links into the app: `togethertunes://` links, the web URLs of the servers added here, and paths. */
class AppLinkTest {
    private val servers = listOf(
        LinkServer("s1", "https://tunes.example"),
        LinkServer("s2", "http://192.168.1.5:8080"),
        LinkServer("s3", "https://home.example/tt"),
        LinkServer("s4", "https://home.example"),
        LinkServer("s6", "https://[::1]:8443"),
    )

    private fun resolve(link: String, current: String? = "s1") = AppLinks.resolve(link, servers, current)

    @Test
    fun appLinksAreTheWebUrlWithTheAppsScheme() {
        assertEquals("togethertunes://tunes.example/rooms/lounge", AppLinks.appLink("https://tunes.example", Route.Room("lounge")))
        assertEquals("togethertunes://192.168.1.5:8080/items/i1", AppLinks.appLink("http://192.168.1.5:8080", Route.Item("i1")))
        assertEquals("togethertunes://home.example/tt/rooms/caf%C3%A9", AppLinks.appLink("https://home.example/tt/", Route.Room("café")))
        assertEquals("togethertunes://tunes.example/items/i1", AppLinks.appLink("https://tunes.example:443", Route.Item("i1")))
        assertEquals(null, AppLinks.appLink("ftp://tunes.example", Route.Item("i1")))
        // Each one leads back.
        for ((base, id) in servers.map { it.baseUrl to it.id }) {
            for (route in listOf(Route.Room("lounge"), Route.Item("i1"), Route.NowPlaying("x y"))) {
                assertEquals(LinkTarget.Screen(id, route), resolve(AppLinks.appLink(base, route)!!), "$base $route")
            }
        }
    }

    @Test
    fun appLinksFindTheirServerByHostPortAndPathPrefix() {
        assertEquals(LinkTarget.Screen("s1", Route.Room("lounge")), resolve("togethertunes://tunes.example/rooms/lounge"))
        assertEquals(LinkTarget.Screen("s1", Route.Room("lounge")), resolve("togethertunes://Tunes.Example/rooms/lounge/"))
        assertEquals(LinkTarget.Screen("s1", Route.Room("lounge")), resolve("togethertunes://tunes.example:443/rooms/lounge"))
        assertEquals(LinkTarget.Screen("s2", Route.Item("i1")), resolve("togethertunes://192.168.1.5:8080/items/i1"))
        assertEquals(LinkTarget.Screen("s6", Route.Item("i1")), resolve("togethertunes://[::1]:8443/items/i1"))
        // The longest prefix that fits; the root server for the rest.
        assertEquals(LinkTarget.Screen("s3", Route.Room("party")), resolve("togethertunes://home.example/tt/rooms/party"))
        assertEquals(LinkTarget.Screen("s4", Route.Room("party")), resolve("togethertunes://home.example/rooms/party"))
        // Rooms' other screens, items, playlists and the rest of the app's screens.
        assertEquals(LinkTarget.Screen("s1", Route.NowPlaying("lounge")), resolve("togethertunes://tunes.example/rooms/lounge/now-playing"))
        assertEquals(LinkTarget.Screen("s1", Route.Playlist("p1", "r1")), resolve("togethertunes://tunes.example/playlists/p1?room=r1"))
        assertEquals(LinkTarget.Screen("s1", Route.Search("a b")), resolve("togethertunes://tunes.example/search?q=a+b"))
        assertEquals(LinkTarget.Screen("s1", Route.Songs), resolve("togethertunes://tunes.example"))
        // No port: only a server on its scheme's own port.
        assertEquals(LinkTarget.UnknownServer("192.168.1.5"), resolve("togethertunes://192.168.1.5/items/i1"))
        assertEquals(LinkTarget.UnknownServer("tunes.example:8443"), resolve("togethertunes://tunes.example:8443/items/i1"))
    }

    @Test
    fun webUrlsOfServersAddedHere() {
        assertEquals(LinkTarget.Screen("s1", Route.Room("lounge")), resolve("https://tunes.example/rooms/lounge"))
        assertEquals(LinkTarget.Screen("s1", Route.Room("lounge")), resolve("  https://tunes.example:443/rooms/lounge  "))
        assertEquals(LinkTarget.Screen("s2", Route.Room("lounge")), resolve("http://192.168.1.5:8080/rooms/lounge"))
        assertEquals(LinkTarget.Screen("s3", Route.Item("i1")), resolve("https://home.example/tt/items/i1"))
        // Without a scheme, as typed.
        assertEquals(LinkTarget.Screen("s1", Route.Item("i1")), resolve("tunes.example/items/i1"))
        // Another port is another server.
        assertEquals(LinkTarget.UnknownServer("tunes.example:8443"), resolve("https://tunes.example:8443/rooms/lounge"))
        assertEquals(LinkTarget.UnknownServer("192.168.1.5"), resolve("http://192.168.1.5/rooms/lounge"))
        // An unknown server names its address, with the prefix before the site's own route.
        assertEquals(LinkTarget.UnknownServer("music.example/tt"), resolve("https://music.example/tt/rooms/lounge"))
        assertEquals(LinkTarget.UnknownServer("music.example"), resolve("togethertunes://music.example/items/i1"))
    }

    @Test
    fun pathsAreOnTheServerInUse() {
        assertEquals(LinkTarget.Screen("s1", Route.Room("lounge")), resolve("/rooms/lounge"))
        assertEquals(LinkTarget.Screen("s2", Route.Item("i1")), resolve("/items/i1", current = "s2"))
        assertEquals(LinkTarget.NotAScreen, resolve("/rooms/lounge", current = null))
    }

    @Test
    fun whatIsntAScreen() {
        for (link in listOf(
            "", "   ", "lounge", "rooms lounge", "ftp://tunes.example/rooms/x", "mailto:a@b.c",
            "https://tunes.example/api/me", "https://tunes.example/r/lounge", "https://tunes.example/media/x.mp4",
            "https://tunes.example/login", "https://tunes.example/rooms/lounge/nope", "https://user@tunes.example/rooms/x",
            "togethertunes://tunes.example:99999/rooms/x", "togethertunes:///rooms/x",
        )) {
            assertEquals(LinkTarget.NotAScreen, resolve(link), link)
        }
        // The sign-in's redirect isn't a link to open.
        assertEquals(LinkTarget.Ignored, resolve("togethertunes://auth/callback?code=x&state=y"))
        assertEquals(LinkTarget.Ignored, resolve("TOGETHERTUNES://Auth/callback"))
    }
}
