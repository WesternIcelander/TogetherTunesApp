package io.siggi.togethertunes.shared.api.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CoversTest {
    private inline fun <reified T> decode(text: String): T = ApiJson.decodeFromString<T>(text)

    @Test
    fun roomItemsCarryTheThumbnail() {
        val item = decode<RoomItem>(
            """{"id":"i1","title":"Song","coverUrl":"/media/i1/v/2/cover.jpg","coverThumbUrl":"/media/i1/v/2/cover-thumb.jpg","audioUrl":"/media/i1/v/2/audio.m4a"}""",
        )
        assertEquals("/media/i1/v/2/cover.jpg", item.coverUrl)
        assertEquals("/media/i1/v/2/cover-thumb.jpg", item.coverThumbUrl)
        assertEquals("/media/i1/v/2/cover-thumb.jpg", item.smallCoverUrl)
    }

    @Test
    fun anOlderServerWithoutThumbnailsFallsBackToTheCover() {
        val item = decode<RoomItem>("""{"id":"i1","title":"Song","coverUrl":"/media/i1/v/2/cover.jpg"}""")
        assertNull(item.coverThumbUrl)
        assertEquals("/media/i1/v/2/cover.jpg", item.smallCoverUrl)
        assertEquals("/media/i1/v/2/cover.jpg", CoverFiles.small("", "/media/i1/v/2/cover.jpg"), "an empty thumbnail URL counts as none")
        assertNull(CoverFiles.small(null, null), "no cover: the placeholder")
        assertNull(decode<RoomItem>("""{"id":"i1","coverUrl":null,"coverThumbUrl":null}""").smallCoverUrl)
    }

    @Test
    fun linkedItemsCarryTheThumbnail() {
        val linked = decode<LinkedItem>(
            """{"id":"i2","title":"Song (Video)","coverUrl":"/media/i2/v/1/cover.jpg","coverThumbUrl":"/media/i2/v/1/cover-thumb.jpg","status":"ready","mediaType":"music_video"}""",
        )
        assertEquals("/media/i2/v/1/cover-thumb.jpg", linked.coverThumbUrl)
        assertNull(decode<LinkedItem>("""{"id":"i2","title":"T","status":"ready","mediaType":"song"}""").coverThumbUrl)
    }

    @Test
    fun theSignedMediaUrlsMayNameTheThumbnail() {
        val urls = decode<MediaUrls>(
            """{"expiresAt":1,"mediaVersion":2,"files":{"cover.jpg":"/media/i/v/2/cover.jpg?sig=A","cover-thumb.jpg":"/media/i/v/2/cover-thumb.jpg?sig=B"}}""",
        )
        assertEquals("/media/i/v/2/cover-thumb.jpg?sig=B", urls.files[CoverFiles.THUMB])
        assertEquals("/media/i/v/2/cover.jpg?sig=A", urls.files[CoverFiles.COVER])
    }
}
