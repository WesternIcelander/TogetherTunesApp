package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ItemTrim
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A port of the web's `trim.test.mjs` (`trim.ts`). */
class TrimRulesTest {
    private fun view(
        videoStartMs: Long = 0,
        videoEndMs: Long? = null,
        originalMs: Long = 13000,
        audioStartMs: Long? = null,
        audioEndMs: Long? = null,
        audioOnlyMs: Long? = null,
        firstGopFrames: Int? = null,
    ) = ItemTrim(videoStartMs, videoEndMs, originalMs, audioStartMs, audioEndMs, audioOnlyMs, firstGopFrames)

    private fun r(a: Long, b: Long) = TrimRange(a, b)

    private fun obj(vararg pairs: Pair<String, Long?>) = JsonObject(pairs.associate { (k, v) -> k to (v?.let { JsonPrimitive(it) } ?: JsonNull) })

    @Test
    fun timesFormatAsMssMmmAndParseBack() {
        assertEquals("0:00.000", formatTrimTime(0))
        assertEquals("1:05.250", formatTrimTime(65250))
        assertEquals("61:01.001", formatTrimTime(3661001))
        assertEquals(65250, parseTrimTime("1:05.250"))
        assertEquals(65250, parseTrimTime(" 1:05.25 "))
        assertEquals(65000, parseTrimTime("1:05"))
        assertEquals(5500, parseTrimTime("5.5"))
        assertEquals(75000, parseTrimTime("75"))
        assertEquals(3661001, parseTrimTime("1:01:01.001"))
        for (bad in listOf("", "abc", "1:60", "1:60:00", "1:05.1234", "-1", "1:", ":05")) assertNull(parseTrimTime(bad), bad)
        for (ms in listOf(0L, 1, 999, 59999, 60000, 754321)) assertEquals(ms, parseTrimTime(formatTrimTime(ms)))
    }

    @Test
    fun handlesClampAndMoveFreely() {
        val v = view(videoStartMs = 1500, videoEndMs = 9000)
        val range = currentRange(v)
        assertEquals(r(1500, 9000), range)
        assertEquals(r(4600, 9000), moveStart(range, 4600.0))
        assertEquals(r(4600, 9000), moveStart(range, 4600.4))
        assertEquals(r(8000, 9000), moveStart(range, 8800.0), "1 s stays")
        assertEquals(r(0, 9000), moveStart(range, -50.0))
        assertEquals(r(1500, 13000), moveEnd(range, 20000.0, v))
        assertEquals(r(1500, 2500), moveEnd(range, 1000.0, v))
    }

    @Test
    fun whichKindOfReEncodeAChoiceNeeds() {
        val v = view()
        assertEquals(TrimEstimate(TrimKind.NONE, 0.0), trimEstimate(v, r(0, 13000)))
        assertEquals(TrimKind.CUT, trimEstimate(v, r(0, 11500)).kind, "end earlier")
        assertEquals(TrimKind.CUT, trimEstimate(v, r(4000, 13000)).kind, "start later on the grid")
        assertEquals(TrimEstimate(TrimKind.SMART, 2.5), trimEstimate(view(videoEndMs = 11500), r(0, 12500)), "end later: from the last GOP")
        val started = view(videoStartMs = 4000)
        assertEquals(TrimEstimate(TrimKind.SMART, 2.0), trimEstimate(started, r(2000, 13000)))
        assertEquals(TrimEstimate(TrimKind.SMART, 1.5), trimEstimate(v, r(2500, 9000)), "off the grid: only up to the next keyframe")
        assertEquals(TrimEstimate(TrimKind.SMART, 0.5), trimEstimate(started, r(3500, 13000)))
        // a current encode with a short first GOP (45 frames: keyframes at 2.5 s, 4 s, 6 s, ...)
        val short = view(videoStartMs = 2500, videoEndMs = 9000, firstGopFrames = 45)
        assertEquals(TrimEstimate(TrimKind.CUT, 0.0), trimEstimate(short, r(4000, 9000)), "onto a later keyframe")
        assertEquals(TrimEstimate(TrimKind.SMART, 1.0), trimEstimate(short, r(3000, 9000)), "later, off the grid: up to 4 s")
        assertEquals(TrimEstimate(TrimKind.SMART, 2.0), trimEstimate(short, r(2000, 9000)), "earlier: the short first GOP is encoded again")
        assertEquals(TrimEstimate(TrimKind.CUT, 0.0), trimEstimate(short, r(2500, 8000)), "same start: the short first GOP stays")
        assertEquals(TrimKind.FULL, trimEstimate(view(videoStartMs = 10000), r(2000, 6000)).kind, "nothing of the current encode is left")
        assertEquals(TrimKind.FULL, trimEstimate(view(videoEndMs = 11500), r(11000, 13000)).kind, "past the current encode's last keyframe")
        assertEquals(4.0, trimEstimate(view(videoStartMs = 10000), r(2000, 6000)).encodeSeconds)
        assertTrue(trimEstimateText(TrimEstimate(TrimKind.FULL, 6.5)).startsWith("Full re-encode: about 7 s"))
        assertTrue(trimEstimateText(TrimEstimate(TrimKind.SMART, 2.0)).startsWith("Smart re-encode: about 2 s"))
        assertTrue(trimEstimateText(TrimEstimate(TrimKind.CUT, 0.0)).startsWith("No video re-encode"))
    }

    @Test
    fun theRequestBodyAndThePreview() {
        val v = view(videoStartMs = 2000, videoEndMs = 9000)
        assertEquals(obj("videoStartMs" to 4000, "videoEndMs" to null), trimBody(v, r(4000, 13000)))
        assertEquals(obj("videoStartMs" to 4000, "videoEndMs" to 8000), trimBody(v, moveStart(r(0, 8000), 4000.4)))
        assertEquals(PreviewSpan(2.0, 7.0), previewSpan(v, r(4000, 13000)))
        assertEquals(PreviewSpan(0.0, 1.0), previewSpan(v, r(0, 3000)))
        assertNull(previewSpan(v, r(9500, 12000)))
        assertEquals(3500.0, playheadMs(v, 1.5))
        assertEquals(6500, fractionToMs(0.5, v))
        assertEquals(0.5, msToFraction(6500.0, v))
        assertEquals(195, trimFrames(6500.0))
        assertEquals(196, trimFrames(6513.0))
    }

    @Test
    fun previewEndPlaysTheSelectionsLast8sFromTheCurrentVersion() {
        assertEquals(8000, PREVIEW_END_MS)
        val v = view(videoStartMs = 2000, videoEndMs = 60000, originalMs = 70000)
        assertEquals(PreviewSpan(30.0, 38.0), previewEndSpan(v, r(10000, 40000)))
        assertEquals(PreviewSpan(8.0, 13.0), previewEndSpan(v, r(10000, 15000)))
        assertEquals(previewSpan(v, r(10000, 15000)), previewEndSpan(v, r(10000, 15000)))
        assertEquals(PreviewSpan(0.0, 7.0), previewEndSpan(v, r(0, 9000)))
        assertEquals(PreviewSpan(54.0, 58.0), previewEndSpan(v, r(10000, 64000)))
        assertNull(previewEndSpan(v, r(10000, 70000)))
        assertNull(previewEndSpan(v, r(61000, 66000)))
        assertEquals(PreviewSpan(35.0, 38.0), previewEndSpan(v, r(10000, 40000), 3000))
        val pv = playerView(view(originalMs = 30000, audioStartMs = 5000, audioEndMs = 25000), false)
        assertEquals(PreviewSpan(12.0, 20.0), previewEndSpan(pv, r(5000, 25000)))
    }

    @Test
    fun theAudioTrim() {
        val a = view(originalMs = 10000)
        assertEquals(r(0, 10000), audioRange(a, false))
        assertEquals(ItemTrim(videoStartMs = 0, videoEndMs = null, originalMs = 10000), playerView(a, false))
        assertEquals(TrimKind.NONE, audioEstimate(a, false, r(0, 10000)).kind)
        val e = audioEstimate(a, false, r(2000, 7000))
        assertEquals(TrimEstimate(TrimKind.AUDIO, 5.0), e)
        assertTrue(trimEstimateText(e).contains("Audio re-encode: about 5 s"))
        assertEquals(obj("audioStartMs" to 2000, "audioEndMs" to null), audioTrimBody(a, r(2000, 10000)))
        assertEquals(obj("audioStartMs" to null), audioTrimBody(a, null))

        val t = view(originalMs = 10000, audioStartMs = 2000, audioEndMs = 7000)
        val pv = playerView(t, false)
        assertEquals(r(2000, 7000), audioRange(t, false))
        assertEquals(3000.0, playheadMs(pv, 1.0))
        assertEquals(PreviewSpan(0.0, 2.0), previewSpan(pv, r(1000, 4000)))

        val v = view(videoStartMs = 2000, videoEndMs = 9000, originalMs = 13000)
        assertEquals(r(2000, 9000), audioRange(v, true))
        assertEquals(v, playerView(v, true))
        assertEquals(TrimKind.AUDIO, audioEstimate(v, true, r(2000, 9000)).kind)
        val va = view(videoStartMs = 2000, videoEndMs = 9000, originalMs = 13000, audioStartMs = 0, audioOnlyMs = 13000)
        assertEquals(r(0, 13000), audioRange(va, true))
        assertEquals(TrimKind.NONE, audioEstimate(va, true, r(0, 13000)).kind)
        assertEquals(PreviewSpan(0.0, 3.0), previewSpan(va, r(0, 5000)))
    }

    @Test
    fun setStartAndSetEndTakeThePlayersPosition() {
        val v = view(videoStartMs = 2000, videoEndMs = 9000, originalMs = 13000)
        val range = currentRange(v)
        assertEquals(r(3500, 9000), startAtPlayhead(range, v, 1.5))
        assertEquals(r(2000, 7250), endAtPlayhead(range, v, 5.25, v))
        assertEquals(r(8000, 9000), startAtPlayhead(range, v, 6.9))
        assertEquals(r(5000, 6000), endAtPlayhead(r(5000, 9000), v, 0.5, v))
        assertEquals(r(2000, 13000), endAtPlayhead(range, v, 99.0, v))
        assertEquals(r(2000, 9000), startAtPlayhead(range, v, -1.0))
        val a = view(originalMs = 10000, audioStartMs = 2000, audioEndMs = 7000)
        val pv = playerView(a, false)
        val ar = audioRange(a, false)
        val timeline = a.copy(videoStartMs = 0)
        assertEquals(r(3000, 7000), startAtPlayhead(ar, pv, 1.0))
        assertEquals(r(2000, 6000), endAtPlayhead(ar, pv, 4.0, timeline))
        assertEquals(r(2000, 9000), startAtPlayhead(range, v, 0.0004))
        assertEquals(r(2002, 9000), startAtPlayhead(range, v, 0.0016))
    }
}
