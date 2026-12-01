package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.OutputSettings
import io.siggi.togethertunes.shared.api.model.OutputStopped
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.PushStatus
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
        assertEquals(listOf("Share stream link", null, "Share HLS link", null), owner.map { it.shareLabel })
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

    // ---- Manage Room's Outputs tab (the rest of outputs.test.mjs) ----

    private fun row(
        kind: String = "rtmp",
        enabled: Boolean = true,
        serverEnabled: Boolean = true,
        active: Boolean = true,
        status: PushStatus? = null,
        stopped: OutputStopped? = null,
        rtmpAvailable: Boolean? = true,
        urlKind: String? = null,
        tokenCleartextAt: Long? = null,
    ) = OutputRow(
        "o1", kind, enabled = enabled, serverEnabled = serverEnabled, active = active, createdAt = 1, rtmpUrl = "rtmp://ingest.example/live",
        hasRtmpKey = true, rtmpKey = "live_123456789_abcdWXYZ", rtmpAvailable = rtmpAvailable, status = status, stopped = stopped,
        urlKind = urlKind, tokenCleartextAt = tokenCleartextAt,
    )

    @Test
    fun theMp3OutputHasAGenericLabelAndDescriptionAndNoAllowlistNote() {
        assertEquals(listOf("rtmp", "ts", "hls", "mp3"), OUTPUT_KINDS)
        assertEquals("MP3 audio", OUTPUT_LABELS["mp3"])
        assertTrue(OUTPUT_DESCRIPTIONS.getValue("mp3").contains("internet-radio players"))
        val mp3 = row(kind = "mp3")
        assertEquals(emptyList(), outputNotes(listOf(mp3)))
        assertTrue(!canCreateOutput("mp3", listOf(mp3), true))
        assertTrue(canCreateOutput("mp3", emptyList(), true))
        assertTrue(!canCreateOutput("mp3", emptyList(), false))
    }

    @Test
    fun pushLineLiveStatusFirstFailuresAndNextTryOffAndNoFfmpeg() {
        assertEquals("Connecting…", pushLine(null, row(), 0))
        assertEquals("Connected", pushLine(OutputView("rtmp", "connected"), row(), 0))
        val failing = row(status = PushStatus("retrying", "Connection refused", failures = 2, since = 1, retryAt = 10_000))
        assertEquals("Retrying (2 failures in a row), next try in 5 s", pushLine(OutputView("rtmp", "retrying"), failing, 5_000))
        assertEquals("Retrying (2 failures in a row)", pushLine(OutputView("rtmp", "retrying"), failing, 20_000))
        // The live state moved on: the API's counts are stale.
        assertEquals("Connected", pushLine(OutputView("rtmp", "connected"), failing, 5_000))
        assertEquals("Error (1 failure in a row)", pushLine(null, row(status = PushStatus("error", failures = 1, since = 1)), 0))
        assertEquals("Off", pushLine(null, row(enabled = false, active = false), 0))
        assertEquals("Off (disabled by the server admin)", pushLine(null, row(serverEnabled = false, active = false), 0))
        assertTrue(pushLine(null, row(rtmpAvailable = false), 0).let { it.startsWith("Error: ") && it.contains("ffmpeg") })
        // Turned off by the server's auto turn-off: the owner is told why and what to do.
        val idle = row(enabled = false, active = false, stopped = OutputStopped("idle", 1, 10))
        assertEquals("Off: queue empty for 10 minutes. Turn on to start again.", pushLine(null, idle, 0))
        assertEquals("Off: queue empty for 1 minute. Turn on to start again.", autoOffLine(row(enabled = false, active = false, stopped = OutputStopped("idle", 1, 1))))
        assertEquals("Off: no listeners for 10 minutes. Turn on to start again.",
            autoOffLine(row(kind = "ts", enabled = false, active = false, stopped = OutputStopped("no_listeners", 1, 10))))
        assertEquals("Off: not playing for 10 minutes. Turn on to start again.",
            pushLine(null, row(enabled = false, active = false, stopped = OutputStopped("not_playing", 1, 10)), 0))
        assertEquals("Off: not playing for 1 minute. Turn on to start again.",
            autoOffLine(row(kind = "mp3", enabled = false, active = false, stopped = OutputStopped("not_playing", 1, 1))))
        assertNull(autoOffLine(row(stopped = OutputStopped("not_playing", 1, 10)))) // on again
        assertNull(autoOffLine(row(enabled = false, active = false, stopped = OutputStopped("later", 1, 10))))
        assertNull(autoOffLine(row(stopped = OutputStopped("idle", 1, 10)))) // on again
        assertEquals("Off (disabled by the server admin)",
            pushLine(null, row(enabled = false, active = false, serverEnabled = false, stopped = OutputStopped("idle", 1, 10)), 0))
        assertEquals("live", pushDetail(OutputView("rtmp", "retrying", detail = "live"), failing))
        assertEquals("Connection refused", pushDetail(null, failing))
        assertNull(pushDetail(null, row(active = false, status = failing.status)))
    }

    @Test
    fun notesPlayerAllowlistWithAnySelfHostedUrlHlsDesyncWhileHlsIsOn() {
        assertEquals(emptyList(), outputNotes(emptyList()))
        assertEquals(emptyList(), outputNotes(listOf(row())))
        assertEquals(listOf(ALLOWLIST_NOTE), outputNotes(listOf(row(kind = "ts"))))
        assertEquals(listOf(ALLOWLIST_NOTE, HLS_DESYNC_NOTE), outputNotes(listOf(row(kind = "hls"))))
        assertEquals(listOf(ALLOWLIST_NOTE), outputNotes(listOf(row(kind = "hls", active = false))))
        assertTrue(ALLOWLIST_NOTE.contains("allow untrusted URLs"))
        assertTrue(HLS_DESYNC_NOTE.contains("a few seconds apart"))
    }

    @Test
    fun createOnlyAKindTheRoomDoesntHaveRtmpUrlsAndStatusLabels() {
        assertTrue(canCreateOutput("ts", emptyList(), true))
        assertTrue(!canCreateOutput("ts", emptyList(), false))
        assertTrue(!canCreateOutput("ts", listOf(row(kind = "ts")), true))
        assertTrue(canCreateOutput("hls", listOf(row(kind = "ts")), true))
        assertTrue(validRtmpUrl("rtmp://ingest.example.live/live"))
        assertTrue(validRtmpUrl(" rtmps://a.example "))
        assertTrue(!validRtmpUrl("https://a.example/live"))
        assertTrue(!validRtmpUrl("rtmp://"))
        assertEquals("Ready", outputStatusLabel("ready"))
        assertEquals("Off", outputStatusLabel(null))
        assertEquals("weird", outputStatusLabel("weird"))
    }

    @Test
    fun onlyTokenUrlsRotate() {
        assertTrue(canRotate(row(kind = "ts", urlKind = "token")))
        assertTrue(!canRotate(row(kind = "ts", urlKind = "slug")))
        assertTrue(!canRotate(row(kind = "ts")))
    }

    @Test
    fun cleartextWarningOnlyForATokenUrlUsedOverPlainHttp() {
        val date = { ms: Long -> "D$ms" }
        assertEquals(
            "This URL has been used over unencrypted HTTP (since D1800000000000), so others on the network could have seen it. Rotate it if that matters.",
            cleartextWarning(row(kind = "mp3", urlKind = "token", tokenCleartextAt = 1800000000000), date),
        )
        assertNull(cleartextWarning(row(kind = "mp3", urlKind = "token"), date), "never used over HTTP")
        assertNull(cleartextWarning(row(kind = "mp3", urlKind = "slug", tokenCleartextAt = 5), date), "slug URLs have no token")
        assertTrue(Regex("^This URL has been used over unencrypted HTTP \\(since .+\\), so").containsMatchIn(
            cleartextWarning(row(kind = "mp3", urlKind = "token", tokenCleartextAt = 1800000000000))!!))
    }
}
