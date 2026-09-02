package com.tape.desk.engine

import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybookTest {
    private val eps = 1e-9
    private val d = Fixtures.DAY
    private val orbOnly = DeskConfig(enabledSetups = setOf(SetupKind.ORB))
    private val roomy = DailyContext(prevClose = 10.0, prevHigh = 10.3, prevLow = 9.7, avgDailyVolume = 780_000.0, dailyAtr = 2.0)
    private val openRails = Risk.Rails(0, 0.0, 2, 2.0)

    /** The opening-range fixture with its ORB plan armed at the third close: buy stop 10.26, stop 10.00, target 10.78. */
    private class Armed(val f: SessionFrame, val tl: Timeline, val now: Long)

    private fun armed(): Armed {
        val f = Fixtures.frame(Fixtures.orbOpening(), orbOnly, daily = roomy)
        val tl = TradeMachine(orbOnly).run(f)
        assertEquals(1, tl.armed.size)
        return Armed(f, tl, f.endTs(2))
    }

    /** The live read and the verdict at one print, from the same inputs the desk uses. */
    private fun verdict(
        f: SessionFrame, tl: Timeline, price: Double, now: Long,
        config: DeskConfig = orbOnly, rails: Risk.Rails? = openRails, history: HistoryRead? = null,
        market: MarketContext? = null, evidence: SetupStats? = null, date: LocalDate? = d
    ): Verdict? {
        val a = Analyst.read(f, tl, null, price, now, market, rails, now, history)
        val lv = if (f.n > 0) f.levelsAt(f.n - 1) else null
        return Playbook.read(a, history, tl, lv, config, rails, evidence, market, price, now, now, date)
    }

    @Test
    fun noPrintOrNoReadGivesNoVerdict() {
        val s = armed()
        val lv = s.f.levelsAt(2)
        assertNull(Playbook.read(null, null, s.tl, lv, orbOnly, openRails, null, null, 10.18, s.now, s.now, d))
        val a = Analyst.read(s.f, s.tl, null, 10.18, s.now, null, openRails, s.now)
        assertNull(Playbook.read(a, null, s.tl, lv, orbOnly, openRails, null, null, null, s.now, s.now, d))
        assertNull(Playbook.read(a, null, s.tl, lv, orbOnly, openRails, null, null, 10.18, null, s.now, d))
    }

    @Test
    fun armedPlanUnderTheTriggerIsABuyStopWithTheEngineSizing() {
        val s = armed()
        val v = verdict(s.f, s.tl, 10.18, s.now)!!
        assertEquals(Action.BUY_STOP, v.action)
        assertTrue(v.headline.startsWith("Rest a buy stop at 10.26"), v.headline)
        val buy = v.buy
        assertNotNull(buy)
        assertEquals(SetupKind.ORB, buy.kind)
        assertEquals(10.26, buy.entry, eps)
        assertEquals(10.00, buy.stop, eps)
        assertEquals(10.78, buy.target, eps)
        val sizing = Risk.size(orbOnly, 10.26, 10.00)
        assertEquals(384, sizing.shares)                 // $100 ÷ $0.26
        assertEquals(sizing.shares, buy.shares)
        assertEquals(sizing.cost, buy.cost, eps)
        assertEquals(sizing.riskDollars, buy.riskDollars, eps)
        assertEquals(2.0, buy.rewardRisk, eps)
        assertEquals(s.tl.armed.single().expiresTs, buy.expiresTs)
        assertTrue(buy.entryText.startsWith("Buy stop at 10.26"))
        val sell = v.sell
        assertNotNull(sell)
        assertEquals(10.00, sell.stop, eps)
        assertEquals(10.78, sell.target, eps)
        assertEquals(10.26 + 1.0 * 0.26, sell.breakevenAt!!, eps)   // entry + breakevenAtR × risk
        assertNull(sell.partialAt)                                   // no partial configured
        assertEquals(s.f.levelsAt(2).vwap, sell.vwapExit)            // exitOnVwapLoss is on
        assertEquals(LocalTime.of(15, 55), sell.flatBy)
        assertTrue(sell.trail.startsWith("Once +1.0R, trail 2.0× ATR"))
        // Constructive read alone scores 2: medium confidence.
        assertEquals(Confidence.MEDIUM, v.confidence)
        assertTrue(v.conditions.any { it.startsWith("Flat by 15:55") })
        assertTrue(v.conditions.any { it.contains("dies on a 5-minute close under 10.00") })
        assertTrue(v.why.first().startsWith("ORB armed 9:45:"), v.why.first())
        assertTrue(v.why.any { it.startsWith("Live read: Constructive") })
        assertTrue(v.why.any { it.startsWith("Replay not run yet") })
        assertTrue(v.basis.contains("ORB plan armed 9:45"), v.basis)
        assertEquals(10.18, v.price, eps)
        assertEquals(s.now, v.ts)
    }

    @Test
    fun printThroughTheTriggerIsABuyAndFarPastItIsAWait() {
        val s = armed()
        val atr = s.f.levelsAt(2).atr
        assertNotNull(atr)
        val through = verdict(s.f, s.tl, 10.27, s.now)!!
        assertEquals(Action.BUY, through.action)
        assertTrue(through.headline.startsWith("Buy at the market — 10.27 is through the 10.26 trigger"), through.headline)
        assertNotNull(through.buy)
        assertTrue(through.buy.entryText.startsWith("Buy at the market"))

        val far = 10.26 + 3.0 * atr + 1.0
        val extended = verdict(s.f, s.tl, far, s.now)!!
        assertEquals(Action.WAIT, extended.action)
        assertTrue(extended.headline.startsWith("Extended — print"), extended.headline)
        assertNotNull(extended.buy)                                  // the plan is still shown
        assertTrue(extended.conditions.first().contains("1.0 ATR of the trigger"))
    }

    @Test
    fun defensiveReadDowngradesAnArmedPlanToWaitButKeepsTheOrder() {
        val cfg = DeskConfig()
        val bars = (0 until 12).map { k ->
            val c = 10.0 - 0.05 * k
            Fixtures.bar(d, k * 5, c + 0.05, c + 0.07, c - 0.02, c)
        }
        val f = Fixtures.frame(bars, cfg, daily = roomy)
        val now = f.endTs(11)
        val a = Analyst.read(f, TradeMachine(cfg).run(f), null, 9.45, now, null, openRails, now)!!
        assertEquals(Bias.DEFENSIVE, a.bias)
        // A plan the machine would not arm here, handed in so the downgrade can be measured on its own.
        val plan = Plan(
            SetupKind.ORB, trigger = 9.60, stop = 9.40, target = 10.00, armedIndex = 11, armedTs = now,
            expiresTs = Sessions.at(d, LocalTime.of(11, 30)), maxBarsToTrigger = null, reason = "test plan", cautions = emptyList()
        )
        val tl = Timeline(armed = listOf(plan), trades = emptyList(), signals = emptyList(), statuses = emptyMap(), entriesTaken = 0)
        val v = Playbook.read(a, null, tl, f.levelsAt(11), cfg, openRails, null, null, 9.45, now, now, d)!!
        assertEquals(Action.WAIT, v.action)
        assertTrue(v.headline.contains("the read is defensive"), v.headline)
        assertNotNull(v.buy)
        assertEquals(9.60, v.buy.entry, eps)
        assertEquals(Confidence.LOW, v.confidence)
        assertTrue(v.conditions.any { it.startsWith("Needs a 5-minute close back over VWAP") })
    }

    @Test
    fun railsStandTheDeskAside() {
        val s = armed()
        val done = Risk.Rails(2, 0.0, 2, 2.0)
        val v = verdict(s.f, s.tl, 10.18, s.now, rails = done)!!
        assertEquals(Action.STAND_ASIDE, v.action)
        assertEquals(Confidence.HIGH, v.confidence)
        assertTrue(v.headline.contains("2 of 2 trades taken"), v.headline)
        assertNull(v.buy)
        assertTrue(v.why.first().startsWith("Desk: "))
    }

    @Test
    fun noEntriesAfterTheCutoffStandsAside() {
        val s = armed()
        val late = Sessions.at(d, LocalTime.of(15, 31))
        val v = verdict(s.f, s.tl, 10.18, late)!!
        assertEquals(Action.STAND_ASIDE, v.action)
        assertTrue(v.headline.startsWith("No new entries after 15:30"), v.headline)
        assertNull(v.buy)
    }

    @Test
    fun openTradeIsHeldSoldOrTakenAtTheEngineLevels() {
        val bars = Fixtures.orbOpening() + listOf(Fixtures.bar(d, 15, 10.20, 10.30, 10.15, 10.28))
        val f = Fixtures.frame(bars, orbOnly, daily = roomy)
        val tl = TradeMachine(orbOnly).run(f)
        val trade = tl.open
        assertNotNull(trade)
        assertEquals(10.26, trade.entry, eps)
        val now = f.endTs(3)

        val hold = verdict(f, tl, 10.28, now)!!
        assertEquals(Action.HOLD, hold.action)
        assertTrue(hold.headline.startsWith("Hold · +0.08R · stop 10.00 · target 10.78 · flat by 15:55"), hold.headline)
        assertNull(hold.buy)
        val sell = hold.sell
        assertNotNull(sell)
        assertEquals(10.00, sell.stop, eps)
        assertEquals(10.78, sell.target, eps)
        assertEquals(10.52, sell.breakevenAt!!, eps)
        assertTrue(hold.conditions.first().startsWith("Sell if the print touches the stop 10.00"))
        assertTrue(hold.why.first().startsWith("In the ORB trade since 9:45"))
        assertTrue(hold.basis.contains("ORB trade from 9:45"))

        val stopped = verdict(f, tl, 9.99, now)!!
        assertEquals(Action.SELL, stopped.action)
        assertEquals(Confidence.HIGH, stopped.confidence)
        assertTrue(stopped.headline.startsWith("Sell now — print 9.99 under the stop 10.00"), stopped.headline)
        assertTrue(stopped.headline.contains("−1.04R"))            // (9.99 − 10.26) / 0.26

        val paid = verdict(f, tl, 10.80, now)!!
        assertEquals(Action.TAKE_PROFIT, paid.action)
        assertEquals(Confidence.HIGH, paid.confidence)
        assertTrue(paid.headline.startsWith("Take profit — print 10.80 at the target 10.78"), paid.headline)

        val late = verdict(f, tl, 10.28, Sessions.at(d, LocalTime.of(15, 55)))!!
        assertEquals(Action.SELL, late.action)
        assertTrue(late.headline.startsWith("Sell now — flat by 15:55"), late.headline)
    }

    @Test
    fun sessionClosedStandsAside() {
        val s = armed()
        val v = verdict(s.f, s.tl, 10.18, Sessions.regularEnd(d) + 3600)!!
        assertEquals(Action.STAND_ASIDE, v.action)
        assertTrue(v.headline.startsWith("Session closed"), v.headline)
    }

    @Test
    fun preMarketWaitsForTheOpenAndNamesTheGapPlan() {
        val pre = listOf(
            Fixtures.bar(d, -90, 10.40, 10.55, 10.30, 10.45, 40_000),
            Fixtures.bar(d, -60, 10.45, 10.60, 10.40, 10.55, 60_000),
            Fixtures.bar(d, -30, 10.55, 10.58, 10.48, 10.50, 30_000)
        )
        val cfg = DeskConfig()
        val f = Fixtures.frame(emptyList(), cfg, pre = pre)
        val tl = TradeMachine(cfg).run(f)
        val now = Fixtures.ts(d, -20)
        val v = verdict(f, tl, 10.50, now, config = cfg)!!
        assertEquals(Action.WAIT, v.action)
        assertTrue(v.headline.startsWith("Wait for the open — Gap and go arms over 10.61"), v.headline)
        assertTrue(v.conditions.first().contains("opens 9:30"))
        assertTrue(v.conditions.any { it.startsWith("Gap and go: ") })
        assertNull(v.buy)
        assertTrue(v.basis.contains("no session bars yet"))
    }

    @Test
    fun waitingWithoutAPlanSaysWhatMustChange() {
        val f = Fixtures.frame(Fixtures.orbOpening().take(2), orbOnly, daily = roomy)
        val tl = TradeMachine(orbOnly).run(f)
        assertTrue(tl.armed.isEmpty())
        val now = f.endTs(1)
        val v = verdict(f, tl, 10.20, now)!!
        assertEquals(Action.WAIT, v.action)
        assertTrue(v.headline.startsWith("No plan armed — nearest is Opening range breakout"), v.headline)
        assertTrue(v.conditions.first().startsWith("ORB: Opening range forms until 9:45"), v.conditions.first())
        assertTrue(v.why.first().startsWith("Nearest setup Opening range breakout"))
        assertNull(v.buy)
    }

    @Test
    fun confidenceFollowsTheMeasuredScore() {
        val s = armed()
        val riskOn = MarketContextEngine.read(
            IndexRead("SPY", 101.0, 100.0, 100.5, s.now), IndexRead("QQQ", 101.0, 100.0, 100.5, s.now), IndexRead("^VIX", 15.0, 16.0, null, s.now)
        )
        assertEquals(Regime.RISK_ON, riskOn.regime)
        val tailwind = HistoryAnalyst.read(HistoryFrame(risingDaily()), null)!!
        assertEquals(Backdrop.TAILWIND, tailwind.backdrop)
        val trades = listOf(2.0, 2.0, 2.0, 2.0, -1.0, -1.0).mapIndexed { i, r ->
            BacktestTrade(d.minusDays(i.toLong() + 1), SetupKind.ORB, s.now, 10.26, 10.00, 10.78, s.now + 600, 10.26 + r * 0.26, if (r > 0) ExitReason.TARGET else ExitReason.STOP, r, maxOf(r, 0.0), minOf(r, 0.0))
        }
        val stats = SetupStats.of(SetupKind.ORB, 60, 8, trades)
        assertEquals(66.66666666666667, stats.hitRatePct!!, 1e-9)

        val plain = verdict(s.f, s.tl, 10.18, s.now)!!
        assertEquals(Confidence.MEDIUM, plain.confidence)                                  // constructive alone: 2

        val backed = verdict(s.f, s.tl, 10.18, s.now, history = tailwind, market = riskOn, evidence = stats)!!
        assertEquals(Confidence.HIGH, backed.confidence)                                   // 2 + 1 + 1 + 1
        val a = Analyst.read(s.f, s.tl, null, 10.18, s.now, riskOn, openRails, s.now, tailwind)!!
        assertEquals(5, Playbook.score(a, tailwind, riskOn, stats))
        assertTrue(backed.why.any { it.startsWith("Replay: 6 ORB trades · 67% hit") }, backed.why.joinToString(" / "))
        assertTrue(backed.why.any { it.startsWith("Backdrop: Tailwind") })
        assertTrue(backed.why.any { it.startsWith("Market: Risk on") })

        // A defensive read alone scores −2: low.
        val cfg = DeskConfig()
        val bars = (0 until 12).map { k -> val c = 10.0 - 0.05 * k; Fixtures.bar(d, k * 5, c + 0.05, c + 0.07, c - 0.02, c) }
        val f = Fixtures.frame(bars, cfg, daily = roomy)
        val tl = TradeMachine(cfg).run(f)
        val now = f.endTs(11)
        val v = verdict(f, tl, 9.45, now, config = cfg)!!
        assertEquals(Action.STAND_ASIDE, v.action)
        assertEquals(Confidence.LOW, v.confidence)
        assertTrue(v.headline.startsWith("Stand aside — Against: "), v.headline)
        assertTrue(v.conditions.isNotEmpty())
    }

    /** Forty weekdays rising 1% a day, ending the session before [Fixtures.DAY]. */
    private fun risingDaily(count: Int = 40): List<Bar> {
        val dates = ArrayList<LocalDate>()
        var day = d.minusDays(1)
        while (dates.size < count) {
            if (!Sessions.isWeekend(day)) dates.add(0, day)
            day = day.minusDays(1)
        }
        var open = 10.0
        return dates.map { date ->
            val close = open * 1.01
            val bar = Bar(Sessions.regularStart(date), open, close * 1.005, open * 0.995, close, 100_000L)
            open = close
            bar
        }
    }
}
