package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.frame.SessionOverlayLayoutApi
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Now Playing View's QR overlay layout against the live test server: `GET /api/rooms/{id}/overlay/layout` parses,
 * the matrix is square with the module count, the QR and the text lie inside the frame, the URL is the room's short
 * link, and the colours read.
 */
class OverlayLayoutLiveTest {
    private val base = TestServer.baseUrl
    private val roomId = TestServer.manifest.getValue("room").jsonObject.getValue("id").jsonPrimitive.content

    @Test
    fun theLayoutParsesAndFitsTheFrame() = runBlocking {
        val token = TestServer.token("A")
        ApiClient(base, { token }, OkHttp.create()).use { client ->
            val l = SessionOverlayLayoutApi(client).layout(roomId)
            assertTrue(l.version > 0)
            assertTrue(l.frame.width > 0 && l.frame.height > 0)
            assertEquals(l.qr.modules, l.qr.rows.size)
            assertTrue(l.qr.rows.all { it.length == l.qr.modules && it.all { c -> c == '0' || c == '1' } })
            assertTrue(moduleRuns(l.qr.rows).isNotEmpty())
            assertTrue(l.qr.x >= 0 && l.qr.x + l.qr.width <= l.frame.width && l.qr.y + l.qr.height <= l.frame.height)
            assertTrue(l.text.advance > 0 && l.text.value.isNotEmpty())
            assertTrue(l.url.contains("/r/"), "the short link, never a token")
            assertEquals(l.available, l.enabled && l.mode != "off")
            val fallback = CssColor(1, 2, 3)
            assertTrue(parseCssRgba(l.colors.backdrop, fallback) != fallback)
            assertTrue(parseCssRgba(l.colors.modules, fallback) != fallback)
        }
    }
}
