package io.siggi.togethertunes.shared.servers

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ServerAddressTest {
    private fun first(input: String) = ServerAddress.parse(input).allCandidates.first()

    @Test
    fun hostWithoutSchemeTriesHttpsThenHttp() {
        val a = ServerAddress.parse("tunes.example")
        assertEquals(listOf("https", "http"), a.schemes)
        assertEquals(listOf("https://tunes.example", "http://tunes.example"), a.allCandidates)
        assertNull(a.roomRef)
    }

    @Test
    fun typedSchemeIsTheOnlyOne() {
        assertEquals(listOf("http://192.168.1.5:8080"), ServerAddress.parse("http://192.168.1.5:8080").allCandidates)
        assertEquals(listOf("https://tunes.example"), ServerAddress.parse("HTTPS://Tunes.Example/").allCandidates)
    }

    @Test
    fun whitespaceAroundIsTrimmedAndCaseFolded() {
        assertEquals("https://tunes.example", first("  Tunes.EXAMPLE  "))
    }

    @Test
    fun portsStayUnlessTheSchemesDefault() {
        assertEquals(listOf("https://localhost:8080", "http://localhost:8080"), ServerAddress.parse("localhost:8080").allCandidates)
        assertEquals(listOf("https://tunes.example", "http://tunes.example:443"), ServerAddress.parse("tunes.example:443").allCandidates)
        assertEquals(listOf("https://tunes.example"), ServerAddress.parse("https://tunes.example:443").allCandidates)
        assertEquals(listOf("http://tunes.example"), ServerAddress.parse("http://tunes.example:80/").allCandidates)
    }

    @Test
    fun ipv6() {
        assertEquals(listOf("http://[::1]:8080"), ServerAddress.parse("http://[::1]:8080/").allCandidates)
        assertEquals("https://[fe80::1]", first("[fe80::1]"))
    }

    @Test
    fun roomLinksGiveTheRoomAndTheBase() {
        val a = ServerAddress.parse("https://tunes.example/rooms/party")
        assertEquals("party", a.roomRef)
        assertEquals(listOf("https://tunes.example"), a.allCandidates)
        assertEquals("party", ServerAddress.parse("tunes.example/rooms/party/now-playing?x=1#y").roomRef)
        assertEquals("Party Room", ServerAddress.parse("tunes.example/rooms/Party%20Room/manage").roomRef)
        val short = ServerAddress.parse("tunes.example/r/party")
        assertEquals("party", short.roomRef)
        assertEquals("https://tunes.example", short.allCandidates.first())
        assertNull(ServerAddress.parse("tunes.example/rooms/").roomRef)
    }

    @Test
    fun sitePagesAreCutOff() {
        assertEquals(listOf("https://tunes.example"), ServerAddress.parse("https://tunes.example/library/").allCandidates)
        assertEquals(listOf("https://tunes.example"), ServerAddress.parse("https://tunes.example/api/server-info").allCandidates)
        assertEquals(listOf("https://tunes.example"), ServerAddress.parse("https://tunes.example/link?code=BCDF-GHJK").allCandidates)
        assertEquals(listOf("https://tunes.example"), ServerAddress.parse("https://tunes.example/index.html").allCandidates)
        assertEquals(listOf("https://tunes.example"), ServerAddress.parse("https://tunes.example/?a=b#c").allCandidates)
    }

    @Test
    fun pathPrefixIsTriedFirstThenShorterOnes() {
        assertEquals(listOf("https://example.com/tunes", "https://example.com"), ServerAddress.parse("https://example.com/tunes/").allCandidates)
        val room = ServerAddress.parse("https://example.com/apps/tunes/rooms/party")
        assertEquals(listOf("https://example.com/apps/tunes", "https://example.com/apps", "https://example.com"), room.allCandidates)
        assertEquals("party", room.roomRef)
        // At most four per scheme, always ending at the root.
        assertEquals(
            listOf("https://h.example/a/b/c/d/e", "https://h.example/a/b/c/d", "https://h.example/a/b/c", "https://h.example"),
            ServerAddress.parse("https://h.example/a/b/c/d/e").allCandidates,
        )
    }

    @Test
    fun invalidInput() {
        for (input in listOf("", "   ", "tunes example", "ftp://tunes.example", "togethertunes://auth/callback",
            "https://", "https://user:pw@tunes.example", "user@tunes.example", "https://tunes.example/../x")) {
            assertFailsWith<InvalidServerAddressException>(input) { ServerAddress.parse(input) }
        }
    }

    @Test
    fun normalizeBaseUrl() {
        assertEquals("https://tunes.example", ServerAddress.normalizeBaseUrl("https://Tunes.Example/"))
        assertEquals("https://tunes.example", ServerAddress.normalizeBaseUrl("https://tunes.example:443"))
        assertEquals("http://tunes.example:8080/tt", ServerAddress.normalizeBaseUrl("HTTP://tunes.example:8080/tt/"))
        assertEquals("http://[::1]:8080", ServerAddress.normalizeBaseUrl("http://[::1]:8080"))
        assertNull(ServerAddress.normalizeBaseUrl("tunes.example"))
        assertNull(ServerAddress.normalizeBaseUrl("ftp://tunes.example"))
        assertNull(ServerAddress.normalizeBaseUrl(""))
    }

    @Test
    fun defaultName() {
        assertEquals("tunes.example", ServerList.defaultName("https://tunes.example"))
        assertEquals("example.com:8443/tunes", ServerList.defaultName("https://example.com:8443/tunes"))
    }
}
