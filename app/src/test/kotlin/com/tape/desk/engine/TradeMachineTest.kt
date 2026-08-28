package com.tape.desk.engine

import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TradeMachineTest {
    private val eps = 1e-9
    private val d = Fixtures.DAY
    private val orbOnly = DeskConfig(enabledSetups = setOf(SetupKind.ORB))

    private fun signals(tl: Timeline, type: SignalType) = tl.signals.filter { it.type == type }

    @Test
    fun openingRangeIsKnownAtTheThirdBarClose() {
        val f = Fixtures.frame(Fixtures.orbOpening(), orbOnly)
        assertEquals(2, f.orLastIndex)
        assertEquals(10.25, f.orHigh!!, eps)
        assertEquals(10.00, f.orLow!!, eps)
        assertTrue(f.orComplete(2))
        val partial = Fixtures.frame(Fixtures.orbOpening().take(2), orbOnly)
        assertEquals(-1, partial.orLastIndex)
        assertNull(partial.orHigh)
        assertEquals(1.0, f.gapPct!! + 1.0, 1e-6) // open 10.00 vs prev close 10.00 → 0%
        assertEquals(1.5, f.relVolume(2)!!, 1e-6)
    }

    @Test
    fun orbArmsAtRangeCloseWithMeasuredLevels() {
        val f = Fixtures.frame(Fixtures.orbOpening(), orbOnly)
        val tl = TradeMachine(orbOnly).run(f)
        val armed = signals(tl, SignalType.ARMED)
        assertEquals(1, armed.size)
        assertEquals(Fixtures.ts(d, 15), armed[0].ts)
        val plan = tl.armed.single()
        assertEquals(SetupKind.ORB, plan.kind)
        assertEquals(10.26, plan.trigger, eps)
        assertEquals(10.00, plan.stop, eps)
        assertEquals(10.78, plan.target, eps)   // 10.26 + 2 × 0.26
        assertEquals(2.0, plan.rewardRisk, 1e-9)
        assertTrue(plan.reason.contains("Range 10.00–10.25"))
        assertTrue(tl.statuses[SetupKind.ORB] is SetupStatus.Armed)
    }

    @Test
    fun orbTriggersThenHitsTarget() {
        val bars = Fixtures.orbOpening() + listOf(
            Fixtures.bar(d, 15, 10.20, 10.30, 10.15, 10.28),
            Fixtures.bar(d, 20, 10.28, 10.80, 10.25, 10.75)
        )
        val tl = TradeMachine(orbOnly).run(Fixtures.frame(bars, orbOnly))
        val entry = signals(tl, SignalType.ENTRY).single()
        assertEquals(10.26, entry.price, eps)
        assertEquals(Fixtures.ts(d, 15), entry.ts)
        val exit = signals(tl, SignalType.EXIT).single()
        assertEquals(ExitReason.TARGET, exit.exitReason)
        assertEquals(10.78, exit.price, eps)
        val t = tl.trades.single()
        assertEquals(2.0, t.r!!, 1e-9)
        assertEquals(384, t.shares)          // $100 risk ÷ $0.26
        assertEquals(2.0 * 0.26 * 384, t.pnl!!, 1e-6)
        assertEquals(1, tl.entriesTaken)
        assertNull(tl.open)
    }

    @Test
    fun stopHitCostsOneR() {
        val bars = Fixtures.orbOpening() + listOf(
            Fixtures.bar(d, 15, 10.20, 10.30, 10.15, 10.28),
            Fixtures.bar(d, 20, 10.27, 10.30, 9.95, 10.00)
        )
        val tl = TradeMachine(orbOnly).run(Fixtures.frame(bars, orbOnly))
        val exit = signals(tl, SignalType.EXIT).single()
        assertEquals(ExitReason.STOP, exit.exitReason)
        assertEquals(10.00, exit.price, eps)
        assertEquals(-1.0, tl.trades.single().r!!, 1e-9)
        assertEquals(-1.0, tl.realizedR, 1e-9)
    }

    @Test
    fun entryBarThatAlsoTouchesTheStopIsTakenAsStopped() {
        val bars = Fixtures.orbOpening() + listOf(
            Fixtures.bar(d, 15, 10.20, 10.30, 9.98, 10.05)
        )
        val tl = TradeMachine(orbOnly).run(Fixtures.frame(bars, orbOnly))
        assertEquals(1, signals(tl, SignalType.ENTRY).size)
        assertEquals(ExitReason.STOP, signals(tl, SignalType.EXIT).single().exitReason)
    }

    @Test
    fun gapPastTheTriggerIsMissedNotChased() {
        val bars = Fixtures.orbOpening() + listOf(
            Fixtures.bar(d, 15, 10.40, 10.50, 10.35, 10.45)
        )
        val tl = TradeMachine(orbOnly).run(Fixtures.frame(bars, orbOnly))
        assertEquals(1, signals(tl, SignalType.MISSED).size)
        assertTrue(signals(tl, SignalType.ENTRY).isEmpty())
        assertTrue(tl.statuses[SetupKind.ORB] is SetupStatus.Done)
    }

    @Test
    fun openAboveTriggerWithinToleranceFillsAtTheOpen() {
        val bars = Fixtures.orbOpening() + listOf(
            Fixtures.bar(d, 15, 10.28, 10.35, 10.20, 10.30)
        )
        val tl = TradeMachine(orbOnly).run(Fixtures.frame(bars, orbOnly))
        assertEquals(10.28, signals(tl, SignalType.ENTRY).single().price, eps)
    }

    @Test
    fun breakevenLocksInAfterOneR() {
        val bars = Fixtures.orbOpening() + listOf(
            Fixtures.bar(d, 15, 10.20, 10.30, 10.15, 10.28),
            Fixtures.bar(d, 20, 10.28, 10.60, 10.26, 10.55),   // +1.1R at the close
            Fixtures.bar(d, 25, 10.50, 10.52, 10.20, 10.30)    // falls back through the raised stop
        )
        val tl = TradeMachine(orbOnly).run(Fixtures.frame(bars, orbOnly))
        val moved = signals(tl, SignalType.STOP_MOVED)
        assertTrue(moved.isNotEmpty())
        assertTrue(moved.first().price >= 10.26)
        val exit = signals(tl, SignalType.EXIT).single()
        assertTrue(exit.exitReason == ExitReason.BREAKEVEN || exit.exitReason == ExitReason.TRAIL)
        assertTrue(tl.trades.single().r!! >= 0.0)
    }

    @Test
    fun vwapLossClosesTheTrade() {
        val bars = Fixtures.orbOpening() + listOf(
            Fixtures.bar(d, 15, 10.20, 10.30, 10.15, 10.28),
            Fixtures.bar(d, 20, 10.28, 10.30, 10.05, 10.06)    // closes under VWAP, above the stop
        )
        val f = Fixtures.frame(bars, orbOnly)
        assertTrue(bars[4].close < f.vwap[4])
        assertTrue(bars[4].low > 10.00)
        val tl = TradeMachine(orbOnly).run(f)
        assertEquals(ExitReason.VWAP_LOSS, signals(tl, SignalType.EXIT).single().exitReason)
        val noVwapExit = orbOnly.copy(exitOnVwapLoss = false)
        val tl2 = TradeMachine(noVwapExit).run(Fixtures.frame(bars, noVwapExit))
        assertNotNull(tl2.open)
    }

    @Test
    fun timeExitFlattensBeforeTheClose() {
        val drift = (15 until 390 step 5).mapIndexed { k, m ->
            val c = 10.28 + 0.002 * k
            Fixtures.bar(d, m, c - 0.01, c + 0.02, c - 0.02, c)
        }
        val bars = Fixtures.orbOpening() + drift
        val tl = TradeMachine(orbOnly).run(Fixtures.frame(bars, orbOnly))
        val exit = signals(tl, SignalType.EXIT).single()
        assertEquals(ExitReason.TIME, exit.exitReason)
        assertEquals(Fixtures.ts(d, 380), exit.ts) // the 15:50 bar (minute 380) ends at 15:55
        assertNull(tl.open)
    }

    @Test
    fun formingBarFillsButDoesNotArmOrTrail() {
        val f = Fixtures.frame(Fixtures.orbOpening(), orbOnly)
        val forming = Fixtures.bar(d, 15, 10.20, 10.27, 10.18, 10.26)
        val tl = TradeMachine(orbOnly).run(f, forming)
        val entry = signals(tl, SignalType.ENTRY).single()
        assertEquals(10.26, entry.price, eps)
        assertNotNull(tl.open)
        assertTrue(signals(tl, SignalType.STOP_MOVED).isEmpty())
        // Forming bar that only wicks toward the trigger: nothing fires.
        val idle = TradeMachine(orbOnly).run(f, Fixtures.bar(d, 15, 10.20, 10.25, 10.18, 10.22))
        assertTrue(signals(idle, SignalType.ENTRY).isEmpty())
        assertEquals(1, idle.armed.size)
    }

    @Test
    fun maxEntriesClosesTheDesk() {
        val one = orbOnly.copy(maxTradesPerDay = 1)
        val bars = Fixtures.orbOpening() + listOf(
            Fixtures.bar(d, 15, 10.20, 10.30, 10.15, 10.28),
            Fixtures.bar(d, 20, 10.27, 10.30, 9.95, 10.00),
            Fixtures.bar(d, 25, 10.00, 10.10, 9.98, 10.08)
        )
        val tl = TradeMachine(one).run(Fixtures.frame(bars, one))
        assertEquals(1, tl.entriesTaken)
        val st = tl.statuses[SetupKind.ORB]
        assertTrue(st is SetupStatus.Done && st.text.contains("1 of 1"))
        assertTrue(tl.armed.isEmpty())
    }

    @Test
    fun noEntriesAfterCutoff() {
        val late = orbOnly.copy(noEntriesAfter = LocalTime.of(9, 40))
        val tl = TradeMachine(late).run(Fixtures.frame(Fixtures.orbOpening(), late))
        assertTrue(tl.armed.isEmpty())
        assertTrue(tl.statuses[SetupKind.ORB] is SetupStatus.Done)
    }

    @Test
    fun wideRangeIsBlockedNotArmed() {
        val wide = listOf(
            Fixtures.bar(d, 0, 10.00, 10.20, 9.80, 10.10),
            Fixtures.bar(d, 5, 10.10, 10.25, 9.85, 10.20),
            Fixtures.bar(d, 10, 10.20, 10.22, 10.10, 10.18)
        )
        val tl = TradeMachine(orbOnly).run(Fixtures.frame(wide, orbOnly))
        val st = tl.statuses[SetupKind.ORB]
        assertTrue(st is SetupStatus.Blocked && st.text.contains("wider"))
        assertTrue(tl.armed.isEmpty())
    }

    @Test
    fun lowVolumeIsBlocked() {
        val quiet = Fixtures.orbOpening().map { it.copy(volume = 5_000L) } // RVOL 0.5
        val tl = TradeMachine(orbOnly).run(Fixtures.frame(quiet, orbOnly))
        val st = tl.statuses[SetupKind.ORB]
        assertTrue(st is SetupStatus.Blocked && st.text.contains("RVOL"))
    }

    @Test
    fun vwapReclaimArmsAndExpiresWithoutFollowThrough() {
        val cfg = DeskConfig(enabledSetups = setOf(SetupKind.VWAP_RECLAIM))
        val bars = listOf(
            Fixtures.bar(d, 0, 10.00, 10.10, 9.90, 9.95, 10_000),
            Fixtures.bar(d, 5, 9.95, 9.97, 9.85, 9.88, 10_000),
            Fixtures.bar(d, 10, 9.88, 9.92, 9.80, 9.85, 10_000),
            Fixtures.bar(d, 15, 9.85, 9.98, 9.84, 9.96, 15_000),  // reclaim bar
            Fixtures.bar(d, 20, 9.96, 9.97, 9.90, 9.92, 8_000),
            Fixtures.bar(d, 25, 9.92, 9.96, 9.88, 9.90, 8_000),
            Fixtures.bar(d, 30, 9.90, 9.95, 9.86, 9.91, 8_000)
        )
        val f = Fixtures.frame(bars, cfg)
        val tl = TradeMachine(cfg).run(f)
        val armed = signals(tl, SignalType.ARMED).single()
        assertEquals(SetupKind.VWAP_RECLAIM, armed.kind)
        assertEquals(9.99, armed.price, eps)
        assertTrue(signals(tl, SignalType.ENTRY).isEmpty())
        assertEquals(1, signals(tl, SignalType.EXPIRED).size)
        assertTrue(tl.armed.isEmpty())
    }

    @Test
    fun partialTakesHalfAtOneRAndBlendsR() {
        val cfg = orbOnly.copy(partialAtR = 1.0)
        val bars = Fixtures.orbOpening() + listOf(
            Fixtures.bar(d, 15, 10.20, 10.30, 10.15, 10.28),
            Fixtures.bar(d, 20, 10.28, 10.55, 10.26, 10.50),   // +1R level 10.52 hit
            Fixtures.bar(d, 25, 10.50, 10.52, 9.90, 9.95)      // remaining half stops out at the raised stop
        )
        val tl = TradeMachine(cfg).run(Fixtures.frame(bars, cfg))
        assertEquals(1, signals(tl, SignalType.PARTIAL).size)
        val t = tl.trades.single()
        assertEquals(10.52, t.partialPrice!!, eps)
        assertNotNull(t.exit)
        // Half at +1R, half at the stop (breakeven or better) → blended R ≥ 0.5.
        assertTrue(t.r!! >= 0.5 - 1e-9)
    }

    @Test
    fun riskSizingAndRails() {
        val cfg = DeskConfig(accountSize = 10_000.0, riskPerTradePct = 1.0)
        val s = Risk.size(cfg, 10.26, 10.00)
        assertEquals(384, s.shares)
        assertEquals(384 * 10.26, s.cost, 1e-9)
        assertNull(s.note)
        val capped = Risk.size(cfg.copy(maxPositionPct = 25.0), 10.26, 10.00)
        assertEquals(243, capped.shares)
        assertNotNull(capped.note)
        assertEquals(0, Risk.size(DeskConfig(accountSize = 1_000.0), 100.0, 80.0).shares)
        val rails = Risk.Rails(tradesToday = 1, realizedR = -2.0, maxTrades = 2, lossLimitR = 2.0)
        assertTrue(rails.standAside)
        assertTrue(rails.reason!!.contains("loss limit"))
        assertTrue(!Risk.Rails(0, 0.0, 2, 2.0).standAside)
    }

    @Test
    fun backtesterReplaysEverySessionAfterWarmup() {
        val days = ArrayList<Bar>()
        var date = d.minusDays(14)
        var built = 0
        while (built < 9) {
            if (!Sessions.isWeekend(date)) {
                val session = Fixtures.orbOpening(date) + listOf(
                    Fixtures.bar(date, 15, 10.20, 10.30, 10.15, 10.28),
                    Fixtures.bar(date, 20, 10.28, 10.80, 10.25, 10.75)
                ) + (25 until 390 step 5).map { m -> Fixtures.bar(date, m, 10.75, 10.80, 10.70, 10.75, 10_000) }
                days.addAll(session)
                built++
            }
            date = date.plusDays(1)
        }
        val res = Backtester.run("TEST", days, emptyList(), orbOnly, nowTs = 0L)
        assertEquals(5, res.warmupSkipped)
        assertEquals(4, res.sessionsTested)
        val orb = res.perSetup.getValue(SetupKind.ORB)
        assertEquals(4, orb.entries)
        assertEquals(100.0, orb.hitRatePct!!, 1e-9)
        assertEquals(2.0, orb.avgR!!, 1e-9)
        assertEquals(8.0, res.overall.totalR, 1e-9)
        assertEquals(0.0, orb.maxDrawdownR, 1e-9)
    }

    @Test
    fun signalKeyIgnoresRevisedPrices() {
        val a = Signal(SignalType.ENTRY, SetupKind.RED_TO_GREEN, Fixtures.ts(d, 10), 228.08, "first read")
        val b = a.copy(price = 227.99, text = "settled read")
        assertEquals(a.key, b.key)
        assertTrue(a.key != a.copy(type = SignalType.MISSED).key)
        assertTrue(a.key != a.copy(ts = Fixtures.ts(d, 15)).key)
    }

    @Test
    fun marketContextVotes() {
        val on = MarketContextEngine.read(
            IndexRead("SPY", 101.0, 100.0, 100.5, 0), IndexRead("QQQ", 101.0, 100.0, 100.5, 0), IndexRead("^VIX", 14.0, 15.0, null, 0)
        )
        assertEquals(Regime.RISK_ON, on.regime)
        val off = MarketContextEngine.read(
            IndexRead("SPY", 99.0, 100.0, 100.5, 0), IndexRead("QQQ", 99.0, 100.0, 100.5, 0), IndexRead("^VIX", 16.0, 15.0, null, 0)
        )
        assertEquals(Regime.RISK_OFF, off.regime)
        assertEquals(Regime.UNKNOWN, MarketContextEngine.read(null, null, null).regime)
        assertEquals(Regime.MIXED, MarketContextEngine.read(IndexRead("SPY", 101.0, 100.0, 100.5, 0), null, null).regime)
    }
}
