package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.EstimatedDelays
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** remote.test.mjs ported, plus the store's delayed view and the remembered mode and nudge. */
class RequestsOnlyTest {
    private fun out(kind: String, status: String? = null, delay: Long? = null) = OutputView(kind = kind, status = status, estimatedDelayMs = delay)

    private fun settings(rtmp: Long = 5000, ts: Long = 2000, hls: Long = 8000, mp3: Long = 3000, requestsOnly: Boolean = false) =
        RoomSettings(estimatedDelayMs = EstimatedDelays(rtmp, ts, hls, mp3), requestsOnly = requestsOnly)

    // --- remote.test.mjs ----------------------------------------------------------------------------

    @Test
    fun theLinkWinsThenTheRoomsRememberedModeThenListen() {
        assertEquals(RoomMode.REMOTE, chooseMode("remote", "listen"))
        assertEquals(RoomMode.LISTEN, chooseMode("listen", "remote"))
        assertEquals(RoomMode.REMOTE, chooseMode(null, "remote"))
        assertEquals(RoomMode.LISTEN, chooseMode(null, "listen"))
        assertEquals(RoomMode.LISTEN, chooseMode(null, null))
        assertEquals(RoomMode.LISTEN, chooseMode("bogus", "nonsense"))
        assertEquals(RoomMode.REMOTE, chooseMode("bogus", "remote"))
        assertNotEquals(modeKey("a"), modeKey("b"))
        assertNotEquals(nudgeKey("a"), modeKey("a"))
    }

    @Test
    fun delayDefaultsPerOutputKindRtmpWhenNoOutputIsListed() {
        assertEquals(OutputDelay("rtmp", 5000), outputDelay(null, null))
        assertEquals(OutputDelay("rtmp", 5000), outputDelay(emptyList(), RoomSettings()))
        assertEquals(OutputDelay("ts", 2000), outputDelay(listOf(out("ts", "running")), RoomSettings()))
        assertEquals(OutputDelay("hls", 8000), outputDelay(listOf(out("hls")), RoomSettings()))
        assertEquals(OutputDelay("mp3", 3000), outputDelay(listOf(out("mp3", "ready")), RoomSettings()))
        // MP3 is the last choice when the room has a video output too.
        assertEquals("hls", outputDelay(listOf(out("mp3", "ready"), out("hls", "ready")), RoomSettings()).kind)
        assertEquals(OutputDelay("mp3", 4500), outputDelay(listOf(out("mp3")), settings(mp3 = 4500)))
    }

    @Test
    fun roomSettingsOverrideDefaultsTheOutputsOwnValueOverridesSettings() {
        val s = settings(rtmp = 7000, ts = 2500, hls = 9000)
        assertEquals(OutputDelay("rtmp", 7000), outputDelay(emptyList(), s))
        assertEquals(OutputDelay("ts", 2500), outputDelay(listOf(out("ts")), s))
        assertEquals(OutputDelay("ts", 1500), outputDelay(listOf(out("ts", delay = 1500)), s))
        // Nonsense values fall through.
        assertEquals(OutputDelay("ts", 2000), outputDelay(listOf(out("ts", delay = -1)), settings(ts = 200_000)))
    }

    @Test
    fun theActiveOutputIsThePreferredOneThatIsntFailingOrOff() {
        val outs = listOf(out("hls", "running"), out("ts", "running"), out("rtmp", "error"))
        assertEquals("ts", outputDelay(outs, RoomSettings()).kind)
        assertEquals("rtmp", outputDelay(listOf(out("hls"), out("rtmp", "connected")), RoomSettings()).kind)
        // All failing: still the preferred one rather than nothing.
        assertEquals("ts", outputDelay(listOf(out("hls", "error"), out("ts", "disabled")), RoomSettings()).kind)
    }

    @Test
    fun nudgesAreWholeStepsParsedSafelyAndKeepTheTotalWithin0To120s() {
        assertEquals(0, parseNudge(null))
        assertEquals(0, parseNudge(""))
        assertEquals(0, parseNudge("abc"))
        assertEquals(1000, parseNudge("1000"))
        assertEquals(-1500, parseNudge("-1500"))
        assertEquals(500, parseNudge("740"))
        assertEquals(120_000, parseNudge("9999999"))
        assertEquals(500, stepNudge(0, 1, 5000))
        assertEquals(0, stepNudge(500, -1, 5000))
        assertEquals(-500, stepNudge(0, -1, 5000))
        // Can't go below a total of 0 …
        assertEquals(-2000, stepNudge(-2000, -1, 2000))
        assertEquals(-2000, stepNudge(-1500, -1, 2000))
        // … or above 120 s.
        assertEquals(0, stepNudge(0, 1, 120_000))
        assertEquals(5500, effectiveDelay(5000, 500))
        assertEquals(0, effectiveDelay(2000, -5000))
        assertEquals(120_000, effectiveDelay(119_000, 5000))
        assertEquals("5.0 s", formatSeconds(5000))
        assertEquals("+0.5 s", formatSeconds(500, true))
        assertEquals("−1.5 s", formatSeconds(-1500, true))
    }

    private fun tl(entryId: String?, state: String, anchorServerMs: Long, anchorPositionMs: Long = 0) =
        Timeline(state = state, entryId = entryId, anchorServerMs = anchorServerMs, anchorPositionMs = anchorPositionMs)

    @Test
    fun theStateOnJoiningCountsAsAlwaysInEffect() {
        val d = DelayedTimeline<String>()
        assertNull(d.atTime(0.0))
        d.push(tl("a", "playing", 100_000), "A", 160_000.0)
        assertEquals("A", d.atTime(0.0)!!.value)
        assertEquals("A", d.atTime(160_000.0)!!.value)
    }

    @Test
    fun aSkipShowsUpOnlyAfterTheDelayDatedAtItsAnchor() {
        val d = DelayedTimeline<String>()
        d.push(tl("a", "playing", 100_000), "A", 100_000.0)
        d.push(tl("b", "playing", 200_000), "B", 200_040.0) // arrived 40 ms after it happened
        val delay = 5000.0 // the view asks for atTime(serverNow − delay)
        assertEquals("A", d.atTime(200_040 - delay)!!.value) // just received: still hearing A
        assertEquals("A", d.atTime(204_999 - delay)!!.value)
        assertEquals("B", d.atTime(205_000 - delay)!!.value) // 5 s after the skip happened
        assertEquals("b", d.atTime(205_100 - delay)!!.timeline.entryId)
        assertEquals(200_000.0, d.nextChangeAfter(200_040 - delay))
        assertNull(d.nextChangeAfter(200_000.0))
    }

    @Test
    fun implausibleAnchorsAreDatedByArrivalNeverBeforeThePreviousChange() {
        val d = DelayedTimeline<String>()
        d.push(tl("a", "playing", 100_000), "A", 100_000.0)
        d.push(tl(null, "idle", 0), "idle", 150_000.0) // idle carries no useful anchor
        assertEquals("A", d.atTime(149_999.0)!!.value)
        assertEquals("idle", d.atTime(150_000.0)!!.value)
        d.push(tl("c", "playing", 999_999), "C", 160_000.0) // anchor in the future
        assertEquals("idle", d.atTime(159_999.0)!!.value)
        assertEquals("C", d.atTime(160_000.0)!!.value)
        d.push(tl("c", "paused", 100), "Cp", 170_000.0) // anchor long ago
        assertEquals("C", d.atTime(169_999.0)!!.value)
        assertEquals("Cp", d.atTime(170_000.0)!!.value)
    }

    @Test
    fun anUnchangedTimelineUpdatesTheValueWithoutANewChange() {
        val d = DelayedTimeline<String>()
        d.push(tl("a", "playing", 100_000), "A (processing)", 100_000.0)
        d.push(tl("a", "playing", 100_000), "A (ready)", 130_000.0)
        assertEquals(1, d.size)
        assertEquals("A (ready)", d.atTime(100_000.0)!!.value)
    }

    @Test
    fun oldChangesAreDroppedOnceNoDelayCanReachThem() {
        val d = DelayedTimeline<String>()
        for (i in 0 until 100) d.push(tl("e$i", "playing", i * 10_000L), "E$i", i * 10_000.0)
        // Delays reach back at most 120 s (+30 s kept): about 15 changes of 10 s each, plus one.
        assertTrue(d.size <= 17, "kept ${d.size}")
        assertEquals("E87", d.atTime(990_000.0 - 120_000)!!.value)
        d.clear()
        assertEquals(0, d.size)
    }

    @Test
    fun aRoomForcingRequestsOnlyWinsOverTheUsersChoiceWhichComesBackAfter() {
        assertTrue(forcedRequestsOnly(RoomSettings(requestsOnly = true)))
        assertFalse(forcedRequestsOnly(RoomSettings(requestsOnly = false)))
        assertFalse(forcedRequestsOnly(RoomSettings()))
        assertFalse(forcedRequestsOnly(null))
        assertEquals(RoomMode.REMOTE, effectiveMode(RoomMode.LISTEN, true))
        assertEquals(RoomMode.REMOTE, effectiveMode(RoomMode.REMOTE, true))
        assertEquals(RoomMode.LISTEN, effectiveMode(RoomMode.LISTEN, false))
        assertEquals(RoomMode.REMOTE, effectiveMode(RoomMode.REMOTE, false))
        // The wire name "remote" is never shown: users see "Requests-only mode".
        assertEquals("Requests-only mode", modeLabel(RoomMode.REMOTE))
        assertEquals("Listen mode", modeLabel(RoomMode.LISTEN))
    }

    // --- the app's own parts ------------------------------------------------------------------------

    @Test
    fun theDelayLinesButtonsFollowStepNudge() {
        val d = RequestsOnlyDelay.of(listOf(out("ts", "ready")), RoomSettings(), -2000)
        assertEquals(RequestsOnlyDelay("ts", 2000, 0, -2000), d)
        assertFalse(d.canNudgeEarlier)
        assertTrue(d.canNudgeLater)
        val top = RequestsOnlyDelay.of(emptyList(), settings(rtmp = 120_000), 0)
        assertTrue(top.canNudgeEarlier)
        assertFalse(top.canNudgeLater)
    }

    @Test
    fun theModeAndNudgeAreRememberedPerRoomAndAFailingStoreReadsAsEmpty() {
        val store = MemoryKeyValueStore()
        val prefs = RoomModePrefs(store)
        assertEquals(RoomMode.LISTEN, prefs.chosenMode("r1"))
        prefs.setChosenMode("r1", RoomMode.REMOTE)
        assertEquals(RoomMode.REMOTE, prefs.chosenMode("r1"))
        assertEquals(RoomMode.LISTEN, prefs.chosenMode("r1", fromLink = "listen"), "a link's mode wins")
        assertEquals(RoomMode.LISTEN, prefs.chosenMode("r2"))
        assertEquals("remote", store.get(modeKey("r1")))
        prefs.setNudge("r1", -1500)
        assertEquals(-1500, prefs.nudge("r1"))
        assertEquals(0, prefs.nudge("r2"))
        prefs.setNudge("r1", 0)
        assertNull(store.get(nudgeKey("r1")), "a nudge of 0 is removed")

        val broken = RoomModePrefs(object : KeyValueStore {
            override fun get(key: String): String? = throw IllegalStateException("blocked")
            override fun set(key: String, value: String?) = throw IllegalStateException("blocked")
        })
        assertEquals(RoomMode.LISTEN, broken.chosenMode("r1"))
        broken.setChosenMode("r1", RoomMode.REMOTE)
        broken.setNudge("r1", 500)
        assertEquals(0, broken.nudge("r1"))
    }

    @Test
    fun jsNumberParsingMatchesTheWebsNumber() {
        assertEquals(1000.0, jsNumberOf(" 1000 "))
        assertEquals(16.0, jsNumberOf("0x10"))
        assertEquals(1000.0, jsNumberOf("1e3"))
        assertEquals(0.0, jsNumberOf("  "))
        assertEquals(Double.POSITIVE_INFINITY, jsNumberOf("Infinity"))
        assertTrue(jsNumberOf("-0x10").isNaN())
        assertTrue(jsNumberOf("1d").isNaN(), "Kotlin's own parser would take this")
        assertTrue(jsNumberOf("NaN").isNaN())
        assertEquals(1.0, jsRound(0.5))
        assertEquals(0.0, jsRound(-0.5))
        assertEquals(-1.0, jsRound(-0.51))
    }

    // --- the store's delayed view ---------------------------------------------------------------------

    private fun item(id: String, durationMs: Long = 180_000) = RoomItem(id = id, title = "Song $id", durationMs = durationMs)

    private fun state(
        version: Long,
        timeline: Timeline,
        current: CurrentEntry?,
        outputs: List<OutputView> = listOf(out("ts", "ready")),
    ) = RoomState(
        version = version,
        room = RoomInfo(id = "r1", name = "Room", controlMode = "open"),
        timeline = timeline,
        current = current,
        outputs = outputs,
    )

    @Test
    fun theStoreShowsTheTimelineAsHeardThroughTheStream() {
        var now = 100_000.0
        val store = RoomStore { now }
        assertNull(store.requestsOnly(0))
        val a = CurrentEntry(entryId = "a", item = item("ia"))
        store.update(state(1, tl("a", "playing", 90_000), a))
        // ts: 2 s behind; the state on joining counts as always in effect.
        var r = store.requestsOnly(0)!!
        assertEquals(RequestsOnlyDelay("ts", 2000, 2000, 0), r.delay)
        assertEquals("a", r.current!!.entryId)
        assertEquals(8_000.0, r.position.positionMs)
        assertEquals(10_000.0, store.position()!!.positionMs, "the room itself is 2 s ahead")
        // A nudge of +1 s: 3 s behind.
        assertEquals(7_000.0, store.requestsOnly(1000)!!.position.positionMs)

        // A skip at 100 000 arrives at once: heard 2 s later.
        val b = CurrentEntry(entryId = "b", item = item("ib", durationMs = 60_000))
        store.update(state(2, tl("b", "playing", 100_000), b))
        assertEquals("a", store.requestsOnly(0)!!.current!!.entryId)
        assertEquals("b", store.current.value!!.entryId)
        now = 101_999.0
        assertEquals("a", store.requestsOnly(0)!!.current!!.entryId)
        now = 102_000.0
        r = store.requestsOnly(0)!!
        assertEquals("b", r.current!!.entryId)
        assertEquals(0.0, r.position.positionMs)
        assertEquals(60_000L, r.position.durationMs)

        // Gone idle: nothing is heard once the delay has passed.
        store.update(state(3, tl(null, "idle", 102_000), null))
        now = 104_000.0
        r = store.requestsOnly(0)!!
        assertNull(r.current)
        assertTrue(r.position.idle)

        // A kick forgets the history: the next join's state counts as always in effect.
        store.update(null)
        assertNull(store.requestsOnly(0))
        assertEquals(0, store.delayed.size)
        store.update(state(4, tl("a", "paused", 50_000, 30_000), a))
        assertEquals(30_000.0, store.requestsOnly(0)!!.position.positionMs)
    }

    @Test
    fun theDelayedPositionsTickWhilePlayingAndLandOnADelayedChange() = runTest {
        val store = RoomStore { testScheduler.currentTime.toDouble() }
        val a = CurrentEntry(entryId = "a", item = item("ia"))
        // Paused, then a resume at 1000 that is heard 2 s later.
        store.update(state(1, tl("a", "paused", 0, 5_000), a))
        val nudge = MutableStateFlow(0L)
        val seen = ArrayList<RequestsOnlyNow?>()
        val job = launch { store.requestsOnlyPositions(nudge, 250).toList(seen) }
        runCurrent()
        assertEquals(listOf(5_000.0), seen.map { it!!.position.positionMs })
        advanceTimeBy(1_000)
        store.update(state(2, tl("a", "playing", 1_000, 5_000), a))
        runCurrent()
        // Still paused as heard; the next value comes right when the resume is heard (at 3000).
        assertEquals(1, seen.size, "a repeat is left out")
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(5_000.0, seen.last()!!.position.positionMs)
        assertEquals("playing", seen.last()!!.position.state)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf(5_000.0, 5_000.0, 5_250.0, 5_500.0), seen.map { it!!.position.positionMs })
        // A nudge of −0.5 s: re-computed at once.
        nudge.value = -500
        runCurrent()
        assertEquals(6_000.0, seen.last()!!.position.positionMs)
        assertEquals(1_500L, seen.last()!!.delay.totalMs)
        store.update(null)
        runCurrent()
        assertNull(seen.last())
        job.cancel()
    }
}
