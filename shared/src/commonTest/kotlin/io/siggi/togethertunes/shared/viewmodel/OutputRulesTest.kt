package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.OutputSettings
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.RtmpOutputSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The room view's output rules, ported from the web's `outputs.test.mjs` (the cases the room view uses). */
class OutputRulesTest {
    private fun settings(url: String) = RoomSettings(outputs = OutputSettings(rtmp = RtmpOutputSettings(url)))

    @Test
    fun activeKeyChangesOnlyWhenTheSetOfActiveOutputsDoes() {
        assertEquals("", activeKey(null))
        assertEquals("rtmp,ts", activeKey(listOf(OutputView("ts", "ready"), OutputView("rtmp", "connecting"))))
        assertEquals("rtmp,ts", activeKey(listOf(OutputView("rtmp", "connected"), OutputView("ts", "ready"))))
    }

    @Test
    fun rtmpPlaybackUrlIsTheRoomSettingOnlyWhileRtmpIsActive() {
        val s = settings(" rtsp://stream.example/live/abc ")
        assertEquals("rtsp://stream.example/live/abc", rtmpPlaybackUrl(listOf(OutputView("rtmp", "connected")), s))
        assertNull(rtmpPlaybackUrl(listOf(OutputView("ts", "ready")), s))
        assertNull(rtmpPlaybackUrl(emptyList(), s))
        assertNull(rtmpPlaybackUrl(listOf(OutputView("rtmp")), settings("")))
        assertNull(rtmpPlaybackUrl(listOf(OutputView("rtmp")), null))
    }

    @Test
    fun theUrlsFollowTheRoomsSlugAndVisibility() {
        assertEquals("public/club", urlKey("club", "public"))
        assertNotEquals(urlKey("club", "public"), urlKey("club", "private"))
        assertNotEquals(urlKey("club", "public"), urlKey("disco", "public"))
    }

    @Test
    fun quickOutputButtonsTurnOnForTheOwnerCopyLinkForTheOwnerAndModerators() {
        val on = { _: String -> true }
        val rows = listOf(
            OutputRow("r1", "rtmp", enabled = true, serverEnabled = true, active = true, createdAt = 1),
            OutputRow("t1", "ts", enabled = false, serverEnabled = true, active = false, createdAt = 1),
            OutputRow("h1", "hls", enabled = true, serverEnabled = true, active = true, createdAt = 1, url = "https://x/live/a/index.m3u8"),
        )
        val owner = quickOutputs(rows, on, true, "https://viewer.example/abc")
        assertEquals(
            listOf("rtmp" to QuickOutputAction.COPY, "ts" to QuickOutputAction.TURN_ON, "hls" to QuickOutputAction.COPY, "mp3" to QuickOutputAction.TURN_ON),
            owner.map { it.kind to it.action },
        )
        assertEquals("https://viewer.example/abc", owner[0].url)
        assertEquals("t1", owner[1].rowId)
        assertNull(owner[3].rowId, "no row yet: created")
        assertEquals("https://x/live/a/index.m3u8", owner[2].url)
        assertTrue(owner.all { it.label.isNotEmpty() })
        assertEquals(listOf("Copy stream link", "Turn on .ts", "Copy HLS link", "Turn on MP3"), owner.map { it.label })
        // Moderators can't switch outputs: only the links.
        assertEquals(listOf("rtmp", "hls"), quickOutputs(rows, on, false, "https://viewer.example/abc").map { it.kind })
        // RTMP on without a viewer URL: nothing to copy; RTMP missing: set up in Manage Room, no Turn on.
        assertEquals(listOf("ts", "hls", "mp3"), quickOutputs(rows, on, true, null).map { it.kind })
        assertEquals(listOf("ts", "hls", "mp3"), quickOutputs(emptyList(), on, true, null).map { it.kind })
        // The server's switch off: no Turn on, neither for a new output nor for an existing one.
        val off = { k: String -> k != "mp3" }
        val serverOff = listOf(OutputRow("m1", "mp3", enabled = false, serverEnabled = false, active = false, createdAt = 1))
        assertEquals(listOf("ts", "hls"), quickOutputs(serverOff, off, true, null).map { it.kind })
        assertEquals(listOf("ts", "hls"), quickOutputs(emptyList(), off, true, null).map { it.kind })
        // Enabled but not active (the server's switch off since): nothing.
        assertEquals(
            emptyList(),
            quickOutputs(listOf(OutputRow("m1", "mp3", enabled = true, serverEnabled = false, active = false, createdAt = 1, url = "u")), { false }, true, null),
        )
    }

    @Test
    fun columnsAndTheFixedVideoByTheWindow() {
        assertEquals(1, roomViewColumns(500f))
        assertEquals(1, roomViewColumns(719f))
        assertEquals(2, roomViewColumns(720f))
        assertEquals(2, roomViewColumns(1071f))
        assertEquals(3, roomViewColumns(1072f))
        assertTrue(roomViewVideoFixed(900f))
        assertTrue(!roomViewVideoFixed(768f))
        assertEquals(600f, roomViewVideoMaxHeight(1000f, 3))
        assertEquals(380f, roomViewVideoMaxHeight(1000f, 2))
    }
}
