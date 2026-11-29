package io.siggi.togethertunes.shared.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MediaSourceTest {
    @Test
    fun redactsSigAndTokenValues() {
        assertEquals(
            "https://tt.example/media/i/v/audio.m4a?exp=1800000000&sig=…",
            redactMediaUrl("https://tt.example/media/i/v/audio.m4a?exp=1800000000&sig=AbC-123_xyz"),
        )
        assertEquals(
            "https://tt.example/s?Token=…&x=1#frag",
            redactMediaUrl("https://tt.example/s?Token=secret&x=1#frag"),
        )
        assertEquals("https://tt.example/a?sig", redactMediaUrl("https://tt.example/a?sig"))
        assertEquals("https://tt.example/a?signal=1", redactMediaUrl("https://tt.example/a?signal=1"))
        assertEquals("https://tt.example/a.m4a", redactMediaUrl("https://tt.example/a.m4a"))
        assertEquals("https://tt.example/a#sig=x", redactMediaUrl("https://tt.example/a#sig=x"))
    }

    @Test
    fun toStringShowsNoSecrets() {
        val src = MediaSource.Url(
            "https://tt.example/media/x/audio.m4a?sig=topsecret",
            headers = mapOf("Authorization" to "Bearer tt_abcdef", "X-Other" to "v"),
            hasVideo = true,
        )
        val text = src.toString()
        assertFalse("topsecret" in text, text)
        assertFalse("tt_abcdef" in text, text)
        assertTrue("Authorization" in text, text)
        assertEquals("File(/a/b.m4a, hasVideo=false)", MediaSource.File("/a/b.m4a").toString())
    }

    @Test
    fun equality() {
        assertEquals(MediaSource.Url("u", mapOf("a" to "b")), MediaSource.Url("u", mapOf("a" to "b")))
        assertNotEquals<MediaSource>(MediaSource.Url("u"), MediaSource.Url("u", hasVideo = true))
        assertNotEquals<MediaSource>(MediaSource.Url("p"), MediaSource.File("p"))
        assertEquals(MediaSource.File("p").hashCode(), MediaSource.File("p").hashCode())
    }

    @Test
    fun isBufferedNeedsHalfASecondAhead() {
        val ranges = listOf(TimeRange(0.0, 10_000.0))
        assertTrue(isBuffered(ranges, 0.0))
        assertTrue(isBuffered(ranges, 9_500.0))
        assertFalse(isBuffered(ranges, 9_501.0))
        assertFalse(isBuffered(ranges, -1.0))
        assertFalse(isBuffered(emptyList(), 0.0))
        assertTrue(isBuffered(ranges, 9_900.0, aheadMs = 100.0))
    }
}
