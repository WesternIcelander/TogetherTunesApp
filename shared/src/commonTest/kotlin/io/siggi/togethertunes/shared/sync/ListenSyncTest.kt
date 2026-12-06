package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The web's `listensync.test.mjs` (server repo, src/test/resources/web-tests/), ported: the drift
 * controller in both modes, seek landings and the seek lead, the simulations, the end guard, dB gains
 * and the preload choice. (`syncModeFor`, `chooseSource`, SeekGuard and SwitchGate: see ListenSync.kt.)
 */
class ListenSyncTest {
    private fun rate(r: Double) = SyncAction.Rate(r)

    @Test
    fun rateModeHardSeekAbove750FixedNudgeAbove40SteadyBelow() {
        fun c() = DriftController(SyncMode.RATE)
        assertEquals(SyncAction.Seek, c().decide(0.0, 751.0))
        assertEquals(SyncAction.Seek, c().decide(0.0, -751.0))
        assertEquals(rate(1 - RATE_STEP_FAST), c().decide(0.0, 750.0))
        assertEquals(rate(1 + RATE_STEP_FAST), c().decide(0.0, -750.0))
        assertEquals(rate(1 - RATE_STEP), c().decide(0.0, 300.0))
        assertEquals(rate(0.97), c().decide(0.0, 41.0))
        assertEquals(rate(1.03), c().decide(0.0, -60.0))
        assertEquals(rate(1.0), c().decide(0.0, 40.0))
        assertEquals(rate(1.0), c().decide(0.0, -40.0))
        assertEquals(rate(1.0), c().decide(0.0, 0.0))
        assertEquals(rate(1.0), c().decide(0.0, Double.NaN)) // never a NaN rate or a seek to NaN
    }

    private fun DriftController.rateAt(now: Double, drift: Double): Double = (decide(now, drift) as SyncAction.Rate).rate

    @Test
    fun rateModeANudgeHoldsUntilWithin10MsOrPastZero() {
        val c = DriftController(SyncMode.RATE)
        assertEquals(0.97, c.rateAt(0.0, 120.0)) // ahead: slower
        assertEquals(0.97, c.rateAt(250.0, 90.0))
        assertEquals(0.97, c.rateAt(500.0, 35.0)) // inside the 40 ms band but not yet within 10: keep going
        assertEquals(0.97, c.rateAt(750.0, 11.0))
        assertEquals(1.0, c.rateAt(1000.0, 10.0))
        assertEquals(1.0, c.rateAt(1250.0, 39.0)) // back at 1 until the drift leaves the 40 ms band again
        assertEquals(1.03, c.rateAt(1500.0, -45.0)) // behind: faster
        assertEquals(1.03, c.rateAt(1750.0, -400.0)) // no change of step mid-nudge
        assertEquals(1.0, c.rateAt(2000.0, 5.0)) // overshot past zero: stop
        val f = DriftController(SyncMode.RATE)
        assertEquals(1.05, f.rateAt(0.0, -500.0))
        assertEquals(1.05, f.rateAt(250.0, -100.0))
        assertEquals(1.0, f.rateAt(500.0, -9.0))
    }

    @Test
    fun rateModeASeekAndResetEndANudge() {
        val c = DriftController(SyncMode.RATE)
        c.decide(0.0, 100.0)
        assertEquals(0.97, c.rate)
        assertEquals(SyncAction.Seek, c.decide(250.0, 800.0))
        assertEquals(1.0, c.rate)
        c.decide(500.0, 100.0)
        c.reset()
        assertEquals(1.0, c.rate)
    }

    @Test
    fun seekModeNeverARateChangeSeeksAbove60AtMostOncePerCooldownHardSeeksAtOnce() {
        val c = DriftController(SyncMode.SEEK)
        assertEquals(rate(1.0), c.decide(0.0, 59.0))
        assertEquals(rate(1.0), c.decide(0.0, -60.0))
        assertEquals(SyncAction.Seek, c.decide(0.0, 61.0))
        assertEquals(rate(1.0), c.decide(1000.0, 200.0)) // cooling down
        assertEquals(SyncAction.Seek, c.decide(SEEK_MODE_COOLDOWN_MS, 200.0))
        assertEquals(SyncAction.Seek, c.decide(SEEK_MODE_COOLDOWN_MS + 10, 751.0)) // hard: no cooldown
        for (d in listOf(45.0, -45.0, 300.0, -700.0)) {
            val a = DriftController(SyncMode.SEEK).decide(0.0, d)
            assertTrue(a == SyncAction.Seek || a == rate(1.0), "$d")
        }
    }

    @Test
    fun seekModeOnlyScatteredSeeksBackOff() {
        val c = DriftController(SyncMode.SEEK)
        assertEquals(2500.0, c.cooldownMs)
        // The same delay every time (the lead is just wrong): no backoff, however often it misses.
        repeat(6) { c.landed(-104.0, LandingInfo(delayMs = 270.0)) }
        assertEquals(2500.0, c.cooldownMs)
        // Delays that scatter by more than 100 ms: doubling, capped at 8 s.
        c.landed(-200.0, LandingInfo(delayMs = 500.0))
        assertEquals(5000.0, c.cooldownMs)
        c.landed(150.0, LandingInfo(delayMs = 120.0))
        assertEquals(SEEK_MODE_MAX_COOLDOWN_MS, c.cooldownMs)
        assertEquals(8000.0, SEEK_MODE_MAX_COOLDOWN_MS)
        c.landed(-90.0, LandingInfo(delayMs = 450.0))
        assertEquals(8000.0, c.cooldownMs)
        // A landing in the band resets it, even with scattered history.
        c.landed(20.0, LandingInfo(delayMs = 300.0))
        assertEquals(2500.0, c.cooldownMs)
        // A drift that never came to rest counts as scatter.
        val u = DriftController(SyncMode.SEEK)
        u.landed(100.0, LandingInfo(stable = false))
        assertEquals(5000.0, u.cooldownMs)
        u.reset()
        assertEquals(2500.0, u.cooldownMs)
        // rate mode ignores landings
        val r = DriftController(SyncMode.RATE)
        r.landed(500.0, LandingInfo(stable = false))
        assertEquals(2500.0, r.cooldownMs)
    }

    @Test
    fun seekModeAfterALandingInTheBandTheThresholdWidensTo80() {
        val c = DriftController(SyncMode.SEEK)
        assertEquals(60.0, c.seekBandMs)
        c.landed(12.0, LandingInfo(delayMs = 320.0))
        assertTrue(c.converged)
        assertEquals(SEEK_MODE_CONVERGED_MS, c.seekBandMs)
        assertEquals(rate(1.0), c.decide(10_000.0, 79.0))
        assertEquals(rate(1.0), c.decide(10_000.0, -80.0))
        assertEquals(SyncAction.Seek, c.decide(10_000.0, 81.0))
        c.landed(-70.0, LandingInfo(delayMs = 390.0)) // missed the 60 ms band: back to 60
        assertEquals(60.0, c.seekBandMs)
        c.landed(5.0, LandingInfo(stable = false)) // not at rest: not converged
        assertFalse(c.converged)
        c.landed(5.0)
        c.reset()
        assertEquals(60.0, c.seekBandMs)
    }

    @Test
    fun seekLandingJudgedOnTheSettledDrift() {
        val l = SeekLanding(0.0, "correct", 40.0, true)
        assertNull(l.seekedAt)
        // landed after 90 ms "exactly"; then the clock stands still for 300 ms (iPad diagnostics).
        assertEquals(LandingResult.Settling, l.sample(90.0, 2.0))
        assertEquals(90.0, l.seekedAt)
        assertEquals(LandingResult.Settling, l.sample(250.0, -100.0))
        assertEquals(LandingResult.Settling, l.sample(500.0, -300.0))
        assertEquals(LandingResult.Settling, l.sample(750.0, -316.0))
        assertEquals(LandingResult.Settling, l.sample(900.0, -316.0)) // first settled sample
        assertEquals(LandingResult.Settling, l.sample(950.0, -500.0)) // too close to the last: not counted
        assertEquals(LandingResult.Settling, l.sample(1150.0, -317.0))
        assertEquals(LandingResult.Settled(-316.0, true, 2.0, 1310.0), l.sample(1400.0, -316.0))
        // Never at rest: the median of the last three after 3 s.
        val m = SeekLanding(0.0, "correct", 0.0, true)
        m.sample(100.0, 0.0)
        var r: LandingResult = LandingResult.Settling
        var t = 1000.0
        var d = -100.0
        while (t <= 3600) {
            r = m.sample(t, d)
            if (r != LandingResult.Settling) break
            t += 250
            d -= 40
        }
        assertTrue(r is LandingResult.Settled)
        assertFalse(r.stable)
        assertTrue(r.afterMs >= SETTLE_MAX_MS)
        // Far off: lost (dropped seek), reported at once; landed too late: expired.
        assertEquals(LandingResult.Lost(-20_000.0), SeekLanding(0.0, "x", 0.0, true).sample(100.0, -20_000.0))
        val late = SeekLanding(0.0, "x", 0.0, true)
        late.sample(100.0, 0.0)
        assertEquals(LandingResult.Lost(800.0), late.sample(600.0, 800.0))
        assertEquals(LandingResult.Expired, SeekLanding(0.0, "x", 0.0, true).sample(LANDING_MAX_AGE_MS + 1, 0.0))
    }

    @Test
    fun aSeekThatLandedMoreThan150OffIsFollowedByAnotherAtMostTwiceInARow() {
        for (mode in SyncMode.entries) {
            val c = DriftController(mode)
            assertEquals(SyncAction.Seek, c.decide(0.0, 2000.0))
            c.landed(-400.0)
            assertEquals(SyncAction.Seek, c.decide(250.0, -400.0), "$mode") // no nudge, no cooldown
            c.landed(-200.0)
            assertEquals(SyncAction.Seek, c.decide(500.0, -200.0), "$mode")
            c.landed(-200.0)
            assertNotEquals(SyncAction.Seek, c.decide(750.0, -200.0), "$mode") // a third in a row: no
            c.landed(-30.0) // a good landing resets the count
            assertTrue(c.decide(1000.0, -30.0) is SyncAction.Rate)
            c.landed(300.0)
            assertEquals(SyncAction.Seek, c.decide(SEEK_MODE_MAX_COOLDOWN_MS, 300.0), "$mode")
            // Only on the tick right after the landing, and not for a landing within 150 ms.
            val d = DriftController(mode)
            d.landed(-120.0)
            val a = d.decide(0.0, -120.0)
            if (mode == SyncMode.SEEK) assertEquals(SyncAction.Seek, a) else assertTrue(a is SyncAction.Rate)
        }
    }

    @Test
    fun aScheduledStartThatMissedIsNudgedNotStartedAgain() {
        // PLAN.md A12: a landing with reseek = false (a scheduled start) asks for no immediate seek.
        val c = DriftController(SyncMode.RATE)
        c.landed(-400.0, LandingInfo(stable = true, delayMs = null, reseek = false))
        assertEquals(SyncAction.Rate(1 + RATE_STEP_FAST), c.decide(0.0, -400.0))
        val d = DriftController(SyncMode.RATE)
        d.landed(200.0, LandingInfo(reseek = false))
        assertEquals(SyncAction.Rate(1 - RATE_STEP), d.decide(0.0, 200.0))
        // Still a hard seek beyond HARD_SEEK_MS.
        d.landed(900.0, LandingInfo(reseek = false))
        assertEquals(SyncAction.Seek, d.decide(250.0, 900.0))
    }

    @Test
    fun seekLeadLearntFromWhereSeeksLandedFirstAsIsThenHalfway() {
        val lead = SeekLead()
        assertEquals(0.0, lead.ms)
        assertTrue(lead.landed(-400.0)) // aimed at the target, landed 400 ms behind
        assertEquals(400.0, lead.ms)
        assertTrue(lead.landed(-100.0)) // aimed 400 ahead, still 100 behind
        assertEquals(450.0, lead.ms)
        assertTrue(lead.landed(60.0)) // now 60 ahead
        assertEquals(420.0, lead.ms)
        assertFalse(lead.landed(-30_000.0)) // the seek was dropped: not a latency
        assertFalse(lead.landed(Double.NaN))
        assertEquals(420.0, lead.ms)
        assertEquals(3, lead.samples)
        val big = SeekLead()
        big.landed(-1500.0)
        big.landed(-1500.0)
        assertEquals(MAX_LEAD_MS, big.ms)
        val neg = SeekLead()
        neg.landed(1000.0)
        assertEquals(MIN_LEAD_MS, neg.ms)
    }

    @Test
    fun seekLeadAnUnbufferedSeeksLandingIsAFirstGuessOnly() {
        val lead = SeekLead()
        assertTrue(lead.guess(-313.0)) // a slow seek to unbuffered data settled 313 ms behind
        assertEquals(313.0, lead.ms)
        assertEquals(0, lead.samples)
        assertTrue(lead.landed(-10.0)) // aimed 313 ahead, 10 behind: the whole estimate is replaced
        assertEquals(323.0, lead.ms)
        assertFalse(lead.guess(-900.0)) // once measured, guesses are ignored
        assertEquals(323.0, lead.ms)
        assertFalse(SeekLead().guess(-20_000.0)) // a lost seek isn't a guess
    }

    // ---- Simulations ----------------------------------------------------------------------------

    private data class Drift(val now: Double, val drift: Double)

    private class SimResult(
        val rates: Set<Double>,
        val rateChanges: Int,
        val seekTimes: List<Double>,
        val drifts: List<Drift>,
        val lead: Double,
        val cooldowns: List<Double>,
        val landings: List<LandingResult.Settled>,
    ) {
        val seeks get() = seekTimes.size
        override fun toString() = "seeks $seekTimes, lead $lead, landings $landings"
    }

    /**
     * The web test's simulated element, driven like the player: a seek takes `seekMs` (ticks skip the
     * element), then lands at the asked position (a tick runs right then), then keeps its clock still for
     * `freezeMs` more (± `freezeJitterMs`, repeatable) before playing on at its rate. Ticks every 250 ms;
     * a landing teaches the lead when `buffered(now)` said the target was buffered. `pushes`: jumps.
     */
    private fun simulate(
        mode: SyncMode,
        startDriftMs: Double,
        seekMs: Double,
        seconds: Int,
        clockSkewPpm: Double = 0.0,
        freezeMs: Double = 0.0,
        freezeJitterMs: Double = 0.0,
        buffered: (Double) -> Boolean = { true },
        pushes: List<Pair<Double, Double>> = emptyList(),
        seekMsAt: (Double) -> Double = { seekMs },
    ): SimResult {
        val ctl = DriftController(mode)
        val lead = SeekLead()
        var seed = 12345.0
        fun rnd(): Double {
            seed = (seed * 1103515245.0 + 12345.0) % 2147483648.0 // the same doubles as the JavaScript
            return seed / 2147483648.0
        }
        var pos = startDriftMs
        var rate = 1.0
        var seekingUntil = -1.0
        var frozenUntil = -1.0
        var seekTo = 0.0
        var landing: SeekLanding? = null
        val rates = mutableSetOf(1.0)
        var rateChanges = 0
        val seekTimes = mutableListOf<Double>()
        val drifts = mutableListOf<Drift>()
        val cooldowns = mutableListOf<Double>()
        val landings = mutableListOf<LandingResult.Settled>()
        val step = 10
        val pending = ArrayDeque(pushes)
        var n = 0
        while (n <= seconds * 1000) {
            val now = n.toDouble()
            n += step
            var seekedNow = false
            if (seekingUntil >= 0) {
                if (now < seekingUntil) continue
                pos = seekTo
                seekingUntil = -1.0
                seekedNow = true
                frozenUntil = now + maxOf(0.0, freezeMs + if (freezeJitterMs != 0.0) (rnd() * 2 - 1) * freezeJitterMs else 0.0)
            } else if (now >= frozenUntil) {
                pos += step * rate * (1 + clockSkewPpm / 1e6)
            }
            while (pending.isNotEmpty() && pending.first().first <= now) pos += pending.removeFirst().second
            if (now % 250 != 0.0 && !seekedNow) continue
            val drift = pos - now
            drifts += Drift(now, drift)
            val l = landing
            if (l != null) {
                val r = l.sample(now, drift)
                if (r == LandingResult.Settling) continue
                if (r is LandingResult.Settled) {
                    val used = l.learn && lead.landed(r.driftMs)
                    if (!l.learn) lead.guess(r.driftMs)
                    ctl.landed(r.driftMs, LandingInfo(r.stable, if (used) l.leadMs - r.driftMs else null))
                    landings += r
                }
                landing = null
            }
            val a = ctl.decide(now, drift)
            cooldowns += ctl.cooldownMs
            if (a == SyncAction.Seek) {
                seekTimes += now
                rate = 1.0
                seekTo = now + lead.ms
                seekingUntil = now + seekMsAt(now)
                landing = SeekLanding(now, "sim", lead.ms, buffered(now))
            } else if (a is SyncAction.Rate && a.rate != rate) {
                rate = a.rate
                rates += rate
                rateChanges++
            }
        }
        return SimResult(rates, rateChanges, seekTimes, drifts, lead.ms, cooldowns, landings)
    }

    @Test
    fun simulationSeekModeSafariLike400MsSeeks() {
        for (start in listOf(-5000.0, -900.0, 200.0, 1200.0)) {
            val r = simulate(SyncMode.SEEK, start, 400.0, 60, clockSkewPpm = 300.0)
            assertEquals(setOf(1.0), r.rates)
            val late = r.drifts.filter { it.now >= 15_000 }
            assertTrue(late.all { abs(it.drift) <= SEEK_MODE_CONVERGED_MS + 20 }, "${late.take(5)}")
            assertTrue(r.seeks <= 6, "seeks ${r.seeks}")
            assertTrue(abs(r.lead - 400) <= 20, "lead ${r.lead}")
        }
    }

    @Test
    fun simulationWebKitClockStillAfterSeekedConvergesInAtMostTwoSeeks() {
        for ((start, seekMs, freezeMs) in listOf(
            Triple(-319.0, 90.0, 310.0), Triple(-174.0, 75.0, 300.0), Triple(-104.0, 75.0, 280.0), Triple(210.0, 90.0, 330.0),
            Triple(-500.0, 100.0, 300.0), Triple(374.0, 75.0, 375.0), Triple(-434.0, 80.0, 370.0),
        )) {
            val r = simulate(SyncMode.SEEK, start, seekMs, 180, freezeMs = freezeMs, freezeJitterMs = 17.0)
            val tag = "start $start: $r"
            assertEquals(setOf(1.0), r.rates, tag)
            assertTrue(r.seeks <= 2, tag)
            assertTrue(r.drifts.filter { it.now >= 6000 }.all { abs(it.drift) <= SEEK_MODE_MS }, tag)
            assertTrue(abs(r.lead - (seekMs + freezeMs)) <= 40, tag)
            assertTrue(r.cooldowns.max() <= SEEK_MODE_MAX_COOLDOWN_MS, tag)
        }
    }

    @Test
    fun simulationWebKitASystematicMissIsFixedByTheLead() {
        val r = simulate(SyncMode.SEEK, -104.0, 75.0, 60, freezeMs = 300.0, pushes = listOf(20_000.0 to -250.0, 40_000.0 to 180.0))
        for (t in listOf(0.0, 20_000.0, 40_000.0)) {
            val later = r.drifts.filter { it.now >= t + 5000 && it.now < t + 20_000 }
            assertTrue(later.all { abs(it.drift) <= SEEK_MODE_MS }, "$r at $t")
        }
        assertTrue(r.seeks <= 5, "$r")
        assertTrue(r.cooldowns.all { it == SEEK_MODE_COOLDOWN_MS }, "$r")
    }

    @Test
    fun simulationWebKitAfterConvergingSeeksRarely() {
        val r = simulate(SyncMode.SEEK, -319.0, 90.0, 600, freezeMs = 310.0, freezeJitterMs = 17.0, clockSkewPpm = 50.0)
        assertTrue(r.seeks <= 2, "${r.seekTimes}")
        val s = simulate(SyncMode.SEEK, -319.0, 90.0, 600, freezeMs = 310.0, freezeJitterMs = 17.0, clockSkewPpm = 300.0)
        assertTrue(s.seeks <= 6, "${s.seekTimes}")
        val late = s.drifts.filter { d -> d.now >= 6000 && s.seekTimes.none { d.now >= it && d.now < it + 1000 } }
        assertEquals(emptyList(), late.filter { abs(it.drift) > SEEK_MODE_CONVERGED_MS + 5 }, "$s")
    }

    @Test
    fun simulationWebKitASlowSeekToUnbufferedDataDoesntSpoilTheLead() {
        val r = simulate(SyncMode.SEEK, -3000.0, 75.0, 60, freezeMs = 300.0,
            seekMsAt = { if (it == 0.0) 1375.0 else 75.0 }, buffered = { it != 0.0 })
        assertTrue(abs(r.lead - 375) <= 30, "$r")
        assertTrue(r.seeks <= 3, "$r")
        assertTrue(r.drifts.filter { it.now >= 10_000 }.all { abs(it.drift) <= SEEK_MODE_MS }, "$r")
    }

    @Test
    fun simulationWebKitAModeratelySlowFirstSeekGivesAFirstGuess() {
        val r = simulate(SyncMode.SEEK, -3000.0, 75.0, 60, freezeMs = 300.0,
            seekMsAt = { if (it == 0.0) 120.0 else 75.0 }, buffered = { it != 0.0 })
        assertTrue(r.seeks <= 2, "$r")
        assertTrue(abs(r.lead - 375) <= 30, "$r")
        assertTrue(r.drifts.filter { it.now >= 6000 }.all { abs(it.drift) <= SEEK_MODE_MS }, "$r")
    }

    @Test
    fun simulationWebKitWithScatteringSeeksBacksOffButNeverBeyond8s() {
        val r = simulate(SyncMode.SEEK, -300.0, 90.0, 120, freezeMs = 300.0, freezeJitterMs = 280.0)
        assertEquals(setOf(1.0), r.rates)
        assertTrue(r.cooldowns.max() <= SEEK_MODE_MAX_COOLDOWN_MS)
        for (i in 1 until r.seekTimes.size) {
            val a = r.seekTimes[i - 1]
            val b = r.seekTimes[i]
            assertTrue(b - a <= SEEK_MODE_MAX_COOLDOWN_MS + SETTLE_MAX_MS + 500 ||
                r.drifts.filter { it.now > a + 4000 && it.now < b }.all { abs(it.drift) <= SEEK_MODE_CONVERGED_MS }, "${r.seekTimes}")
        }
    }

    @Test
    fun simulationRateModeChromeLike20MsSeeksConvergesWithFewRateChanges() {
        for (start in listOf(-600.0, -100.0, 80.0, 300.0, 2000.0)) {
            val r = simulate(SyncMode.RATE, start, 20.0, 60, clockSkewPpm = -200.0)
            for (x in r.rates) assertTrue(x in listOf(1.0, 0.97, 1.03, 0.95, 1.05), "$x")
            assertTrue(r.drifts.filter { it.now >= 30_000 }.all { abs(it.drift) <= STEADY_MS + 5 }, "start $start")
            assertTrue(r.rateChanges <= 12, "rate changes ${r.rateChanges} from $start")
        }
    }

    @Test
    fun simulationRateModeWithSafariLikeSeeksTheLeadKeepsAHardSeekFromLandingLate() {
        val r = simulate(SyncMode.RATE, -3000.0, 500.0, 20)
        val after = r.drifts.filter { it.now >= 3000 }
        assertTrue(after.all { abs(it.drift) <= 60 }, "${after.take(4)}")
    }

    // ---- End guard, gains, preload --------------------------------------------------------------

    @Test
    fun endGuardNoSeekAimedIntoTheLastSecondUnknownEndNeverGuards() {
        assertEquals(1000.0, END_GUARD_MS)
        val end = 237_331.0
        assertFalse(inEndGuard(231_167.0, 0.0, end))
        assertFalse(inEndGuard(236_179.0, 0.0, end))
        assertTrue(inEndGuard(236_179.0, 370.0, end))
        assertFalse(inEndGuard(235_900.0, 300.0, end))
        assertTrue(inEndGuard(236_100.0, 300.0, end))
        assertTrue(inEndGuard(end - 1000, 0.0, end))
        assertFalse(inEndGuard(end - 1001, 0.0, end))
        assertTrue(inEndGuard(end + 500, 0.0, end))
        assertTrue(inEndGuard(end - 900, -200.0, end))
        assertFalse(inEndGuard(end - 1500, Double.NaN, end))
        for (unknown in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, 0.0)) {
            assertFalse(inEndGuard(10_000_000.0, 500.0, unknown), "$unknown")
        }
    }

    @Test
    fun dbToLinearGain() {
        assertEquals(1.0, dbToGain(0.0))
        assertEquals(1.0, dbToGain(null))
        assertEquals(1.0, dbToGain(Double.NaN))
        assertTrue(abs(dbToGain(-6.0206) - 0.5) < 1e-4)
        assertTrue(abs(dbToGain(20.0) - 10) < 1e-9)
    }

    @Test
    fun preloadTheFirstReadyQueueEntryAbout10sBeforeTheEnd() {
        fun e(id: String, status: String, itemStatus: String = status) =
            WaitingEntry(entryId = id, status = status, item = RoomItem(id = "i$id", status = itemStatus))
        val queue = listOf(e("p", "processing"), e("f", "failed"), e("n", "ready"), e("m", "ready"))
        assertEquals("n", nextToPreload(queue, "c")?.entryId)
        assertNull(nextToPreload(emptyList(), null))
        assertNull(nextToPreload(listOf(e("p", "processing")), null))
        assertNull(nextToPreload(listOf(e("r", "ready", "processing")), null))
        assertEquals("m", nextToPreload(listOf(e("n", "ready"), e("m", "ready")), "n")?.entryId) // the current one is skipped
        assertTrue(shouldPreload(10_000.0))
        assertTrue(shouldPreload(9_000.0))
        assertFalse(shouldPreload(10_001.0))
    }
}
