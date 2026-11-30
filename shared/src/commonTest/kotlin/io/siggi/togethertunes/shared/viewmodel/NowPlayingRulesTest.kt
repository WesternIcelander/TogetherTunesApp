package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.OverlayFrame
import io.siggi.togethertunes.shared.api.model.OverlayLayout
import io.siggi.togethertunes.shared.api.model.OverlaySettings
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Ports of `overlayshow.test.mjs` (when the stream shows the QR overlay, the layout key, the output frame over the
 * video or card, the module runs), `panels.test.mjs`'s AutoHide and `mobile.test.mjs`'s nowPlayerSize cases.
 */
class NowPlayingRulesTest {
    private val json = """
        {"version":3,"mode":"always","enabled":true,"available":true,"frame":{"width":1280,"height":720},"corner":"br",
         "url":"https://t.example/r/x","bounds":{"x":718,"y":510,"width":540,"height":188},
         "qr":{"x":1110,"y":510,"width":12,"height":12,"radius":7,"modules":3,"modulePx":4,"quietZone":4,"rows":["101","011","000"]},
         "text":{"value":"Requests at t.example/r/x","font":"DejaVu Sans","bold":true,"size":23.68,"x":723.8,"baseline":688,
          "advance":527.5,"backdrop":{"x":718,"y":665,"width":540,"height":33,"radius":7.1}},
         "colors":{"backdrop":"rgba(0, 0, 0, 0.6902)","modules":"rgba(255, 255, 255, 1)","text":"rgba(255, 255, 255, 1)"},
         "somethingNew":1}
    """.trimIndent()

    private fun layout(mode: String, enabled: Boolean = true) =
        ApiJson.decodeFromString(OverlayLayout.serializer(), json).copy(mode = mode, enabled = enabled, available = enabled && mode != "off")

    private fun st(timeline: String, current: CurrentEntry? = null) = RoomState(
        version = 1,
        room = RoomInfo(id = "r1", name = "R", controlMode = "open"),
        timeline = Timeline(timeline),
        current = current,
    )

    private val idle = st("idle")
    private fun playing(item: RoomItem, status: String = "ready", overlay: String? = null, audioOnly: Boolean = false) =
        st("playing", CurrentEntry("e1", status = status, item = item, overlay = overlay, audioOnly = audioOnly))

    private val song = RoomItem("s", kind = "audio", title = "S")
    private val musicVideo = RoomItem("v", kind = "video", title = "V", mediaType = "music_video")
    private val movie = RoomItem("m", kind = "video", title = "M", mediaType = "movie")
    private val videoAsAudio = RoomItem("a", kind = "video", title = "A", presentAsAudio = true)

    @Test
    fun theLayoutParses() {
        val l = layout("always")
        assertEquals(1280.0, l.frame.width)
        assertEquals(listOf("101", "011", "000"), l.qr.rows)
        assertEquals(4.0, l.qr.modulePx)
        assertEquals(527.5, l.text.advance)
        assertEquals(7.1, l.text.backdrop.radius)
        assertEquals("rgba(0, 0, 0, 0.6902)", l.colors.backdrop)
    }

    @Test
    fun offTheServersSwitchOffOrNoLayoutNever() {
        assertFalse(overlayShown(idle, layout("off")))
        assertFalse(overlayShown(idle, layout("always", false)))
        assertFalse(overlayShown(idle, null))
        assertFalse(overlayShown(null, layout("always")))
    }

    @Test
    fun theQueueEmptyCardHasItInAlwaysAndIdleOnly() {
        assertTrue(overlayShown(idle, layout("always")))
        assertTrue(overlayShown(idle, layout("idleOnly")))
        assertTrue(overlayShown(st("playing"), layout("idleOnly")), "no current entry")
    }

    @Test
    fun idleOnlyNothingWhileSomethingPlaysIsPausedOrLoads() {
        val l = layout("idleOnly")
        assertFalse(overlayShown(playing(song, overlay = "off"), l))
        assertFalse(overlayShown(playing(musicVideo, overlay = "video"), l))
        assertFalse(overlayShown(st("paused", CurrentEntry("e1", item = song)), l))
        assertFalse(overlayShown(playing(song, status = "processing"), l))
    }

    @Test
    fun alwaysPausedAndLoadingCardsHaveItWhateverTheEntry() {
        val l = layout("always")
        assertTrue(overlayShown(st("paused", CurrentEntry("e1", item = movie, overlay = "off")), l))
        assertTrue(overlayShown(playing(movie, status = "processing", overlay = "off"), l))
    }

    @Test
    fun alwaysAPlayingEntryFollowsItsDecision() {
        val l = layout("always")
        assertTrue(overlayShown(playing(song, overlay = "cards"), l))
        assertTrue(overlayShown(playing(song, overlay = "video"), l))
        assertFalse(overlayShown(playing(song, overlay = "off"), l), "recorded off")
        assertTrue(overlayShown(playing(videoAsAudio, overlay = "cards"), l))
        assertTrue(overlayShown(playing(musicVideo, overlay = "cards", audioOnly = true), l), "audio-only entry")
        assertTrue(overlayShown(playing(musicVideo, overlay = "video"), l))
        assertFalse(overlayShown(playing(musicVideo, overlay = "cards"), l))
        assertFalse(overlayShown(playing(movie, overlay = "off"), l))
        assertFalse(overlayShown(playing(song), l), "unknown decision")
    }

    @Test
    fun theLayoutKeyChangesWithTheSlugAndTheOverlaySettingsOnly() {
        val a = overlayLayoutKey("r1", "chill", OverlaySettings(mode = "always", corner = "br"))
        assertEquals(a, overlayLayoutKey("r1", "chill", OverlaySettings(mode = "always", corner = "br")))
        assertTrue(a != overlayLayoutKey("r1", "chill2", OverlaySettings(mode = "always", corner = "br")))
        assertTrue(a != overlayLayoutKey("r1", "chill", OverlaySettings(mode = "always", corner = "tl")))
    }

    @Test
    fun frameRectTheCardFillsAFrameAspectRectangleInTheBox() {
        val frame = OverlayFrame(1280.0, 720.0)
        assertEquals(LayoutRect(0.0, 0.0, 1600.0, 900.0), frameRect(LayoutRect(0.0, 0.0, 1600.0, 900.0), frame))
        val tall = frameRect(LayoutRect(0.0, 0.0, 800.0, 900.0), frame)
        assertEquals(800.0, tall.width)
        assertEquals(450.0, tall.height)
        assertEquals(225.0, tall.y)
    }

    @Test
    fun frameRectA169VideoLetterboxedInATallBox() {
        val f = frameRect(LayoutRect(10.0, 20.0, 1000.0, 1000.0), OverlayFrame(1280.0, 720.0), 1920.0 to 1080.0)
        assertEquals(10.0, f.x)
        assertEquals(1000.0, f.width)
        assertEquals(562.5, f.height)
        assertEquals(20 + (1000 - 562.5) / 2, f.y)
    }

    @Test
    fun frameRectA43VideoGetsTheFrameAroundItAsTheStreamPillarboxesIt() {
        val frame = OverlayFrame(1280.0, 720.0)
        assertEquals(LayoutRect(0.0, 0.0, 1920.0, 1080.0), frameRect(LayoutRect(0.0, 0.0, 1920.0, 1080.0), frame, 640.0 to 480.0))
        val n = frameRect(LayoutRect(0.0, 0.0, 400.0, 800.0), frame, 640.0 to 480.0)
        assertEquals(400.0, n.width)
        assertEquals(225.0, n.height)
    }

    @Test
    fun moduleRunsDrawEachRunOf1sAsOneRectangle() {
        assertEquals(listOf(ModuleRun(0, 0, 1), ModuleRun(2, 0, 1), ModuleRun(1, 1, 2)), moduleRuns(listOf("101", "011", "000")))
        assertEquals(emptyList(), moduleRuns(listOf("000")))
    }

    @Test
    fun cssColoursAreRead() {
        val black = CssColor(0, 0, 0)
        assertEquals(CssColor(0, 0, 0, 0.6902), parseCssRgba("rgba(0, 0, 0, 0.6902)", black))
        assertEquals(CssColor(255, 255, 255, 1.0), parseCssRgba("rgba(255, 255, 255, 1)", black))
        assertEquals(CssColor(1, 2, 3, 1.0), parseCssRgba("rgb(1,2,3)", black))
        assertEquals(black, parseCssRgba("red", black))
        assertEquals(0xB0000000L, parseCssRgba("rgba(0, 0, 0, 0.6902)", black).argb)
        assertEquals(0xFFFFFFFFL, CssColor(255, 255, 255).argb)
    }

    @Test
    fun autoHideShowsTheBarFor5sAfterActivityOrWhileHeld() {
        val a = AutoHide()
        assertEquals(5000L, a.delayMs)
        assertFalse(a.shown(1000), "no activity yet")
        a.activity(10000)
        assertTrue(a.shown(10000))
        assertTrue(a.shown(14999))
        assertFalse(a.shown(15000))
        assertEquals(1, a.remaining(14999))
        assertEquals(0, a.remaining(15000))
        assertTrue(a.shown(60000, hold = true))
        a.activity(60000)
        assertTrue(a.shown(64000))
        assertFalse(a.shown(65000))
        val b = AutoHide(100)
        b.activity(0)
        assertTrue(b.shown(99))
        assertFalse(b.shown(100))
    }

    @Test
    fun nowPlayerALandscapeVideoIsTheScreensWidth() {
        // the cases of mobile.test.mjs: 390 wide, 744 between the bars, 190 for the controls
        assertEquals(NowPlayerSize(554, 219, 0), nowPlayerSize(390.0, 744.0, 190.0, 24.0, true, 1280.0 to 720.0))
        assertEquals(NowPlayerSize(554, 219, 0), nowPlayerSize(390.0, 744.0, 190.0, 24.0, true, null), "16:9 until known")
        assertEquals(NowPlayerSize(554, 219, 0), nowPlayerSize(390.0, 744.0, 190.0, 24.0, true, 0.0 to 0.0))
    }

    @Test
    fun nowPlayerATallVideoFillsTheSpaceAboveTheControlsNoMore() {
        assertEquals(NowPlayerSize(554, 554, 0), nowPlayerSize(390.0, 744.0, 190.0, 24.0, true, 720.0 to 1280.0))
        assertEquals(NowPlayerSize(554, 390, 0), nowPlayerSize(390.0, 744.0, 190.0, 24.0, true, 500.0 to 500.0))
        assertEquals(NowPlayerSize(120, 120, 0), nowPlayerSize(780.0, 360.0 - 44 - 56, 140.0, 16.0, true, 1280.0 to 720.0))
        assertEquals(NowPlayerSize(120, 120, 0), nowPlayerSize(780.0, 360.0 - 44 - 56, 140.0, 16.0, true, 720.0 to 1280.0))
        assertEquals(NowPlayerSize(0, 0, 0), nowPlayerSize(390.0, 100.0, 190.0, 24.0, true))
    }

    @Test
    fun nowPlayerTheArtworkIsASquareWithMargins() {
        assertEquals(NowPlayerSize(554, 0, 342), nowPlayerSize(390.0, 744.0, 190.0, 24.0, false))
        assertEquals(NowPlayerSize(120, 0, 88), nowPlayerSize(780.0, 260.0, 140.0, 16.0, false))
        assertEquals(NowPlayerSize(410, 0, 362), nowPlayerSize(780.0, 600.0, 190.0, 24.0, false))
        assertEquals(NowPlayerSize(0, 0, 0), nowPlayerSize(390.0, 150.0, 190.0, 24.0, false))
        assertEquals(24.0, nowPlayerMargin(800.0))
        assertEquals(12.0, nowPlayerMargin(499.0))
    }
}
