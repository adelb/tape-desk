package com.tape.desk.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnalystTest {
    private val d = Fixtures.DAY
    private val orbOnly = DeskConfig(enabledSetups = setOf(SetupKind.ORB))

    /** Yesterday's levels with a wide daily ATR, so the day's range never reads as spent. */
    private val roomy = DailyContext(prevClose = 10.0, prevHigh = 10.3, prevLow = 9.7, avgDailyVolume = 780_000.0, dailyAtr = 2.0)

    private fun finding(a: Analysis, lens: Lens): Finding = a.findings.single { it.lens == lens }

    @Test
    fun strongOpeningReadsConstructiveWithTheArmedPlanNearest() {
        val bars = Fixtures.orbOpening()
        val f = Fixtures.frame(bars, orbOnly, daily = roomy)
        val tl = TradeMachine(orbOnly).run(f)
        val now = f.endTs(2)
        val a = Analyst.read(f, tl, null, 10.18, now, null, Risk.Rails(0, 0.0, 2, 2.0), now)
        assertNotNull(a)
        assertEquals(Bias.CONSTRUCTIVE, a.bias)
        assertEquals(Tone.FOR, finding(a, Lens.LOCATION).tone)   // 10.18 over VWAP
        assertEquals(Tone.FOR, finding(a, Lens.TREND).tone)      // 9 EMA lifted over the 20 by three rising closes
        assertEquals(Tone.FOR, finding(a, Lens.DAY).tone)        // +1.8% vs 10.00
        assertEquals(Tone.FOR, finding(a, Lens.RANGE).tone)      // 72% of 10.00–10.25
        assertEquals(Tone.FOR, finding(a, Lens.VOLUME).tone)     // RVOL 1.5×
        assertEquals(Tone.NOTE, finding(a, Lens.MARKET).tone)    // no context given
        assertTrue(a.forVotes >= 5)
        assertTrue(a.score >= Analyst.BIAS_THRESHOLD)
        assertTrue(a.summary.startsWith("For: "))
        assertTrue(a.summary.contains("above VWAP"))

        val n = a.nearest
        assertNotNull(n)
        assertEquals(SetupKind.ORB, n.kind)
        assertTrue(n.status is SetupStatus.Armed)
        assertEquals(10.26, n.level!!, 1e-9)
        assertTrue(n.pct!! > 0.0)
        assertTrue(a.flipsOn!!.contains("ORB plan dies"))
        assertEquals(now, a.seriesTs)
        assertTrue(a.basis.startsWith("3 completed 5-minute bars to 9:45"))
        assertEquals(10.18, a.price, 1e-9)
    }

    @Test
    fun ladderIsOrderedOutwardFromThePrintAndMergesSharedLevels() {
        val f = Fixtures.frame(Fixtures.orbOpening(), orbOnly, daily = roomy)
        val tl = TradeMachine(orbOnly).run(f)
        val a = Analyst.read(f, tl, null, 10.18, f.endTs(2), null, null, f.endTs(2))!!
        assertTrue(a.above.isNotEmpty() && a.above.size <= Analyst.LADDER_DEPTH)
        assertTrue(a.below.isNotEmpty() && a.below.size <= Analyst.LADDER_DEPTH)
        assertTrue(a.above.all { it.price > 10.18 && it.pct > 0.0 })
        assertTrue(a.below.all { it.price <= 10.18 && it.pct <= 0.0 })
        assertEquals(a.above.map { it.price }, a.above.map { it.price }.sorted())
        assertEquals(a.below.map { it.price }, a.below.map { it.price }.sortedDescending())
        // The session high and the opening-range high are the same 10.25: one rung, both names.
        val rung = a.above.first { it.price == 10.25 }
        assertTrue(rung.name.contains("OR high") && rung.name.contains("HOD"), rung.name)
        // The armed plan's trigger sits on the ladder as well.
        assertTrue(a.above.any { it.name.contains("ORB trigger") })
    }

    @Test
    fun sellOffUnderVwapReadsDefensive() {
        val cfg = DeskConfig()
        val bars = (0 until 12).map { k ->
            val c = 10.0 - 0.05 * k
            Fixtures.bar(d, k * 5, c + 0.05, c + 0.07, c - 0.02, c)
        }
        val f = Fixtures.frame(bars, cfg, daily = roomy)
        val tl = TradeMachine(cfg).run(f)
        val now = f.endTs(11)
        val a = Analyst.read(f, tl, null, 9.45, now, null, null, now)!!
        assertEquals(Bias.DEFENSIVE, a.bias)
        assertEquals(Tone.AGAINST, finding(a, Lens.LOCATION).tone)
        assertEquals(Tone.AGAINST, finding(a, Lens.TREND).tone)
        assertEquals(Tone.AGAINST, finding(a, Lens.DAY).tone)
        assertEquals(Tone.AGAINST, finding(a, Lens.RANGE).tone)
        assertEquals(Tone.AGAINST, finding(a, Lens.MOMENTUM).tone)
        assertEquals(Tone.FOR, finding(a, Lens.VOLUME).tone)
        assertTrue(a.flipsOn!!.contains("back over VWAP"))
        assertTrue(a.summary.contains("Against: "))
        // Nothing armed: the nearest setup is whichever level is closest, measured from the print.
        val n = a.nearest
        assertNotNull(n)
        assertTrue(n.status !is SetupStatus.Armed)
    }

    @Test
    fun marketRegimeAndRailsVote() {
        val f = Fixtures.frame(Fixtures.orbOpening(), orbOnly, daily = roomy)
        val tl = TradeMachine(orbOnly).run(f)
        val now = f.endTs(2)
        val riskOff = MarketContextEngine.read(
            IndexRead("SPY", 99.0, 100.0, 100.5, now), IndexRead("QQQ", 99.0, 100.0, 100.5, now), IndexRead("^VIX", 16.0, 15.0, null, now)
        )
        val standAside = Risk.Rails(tradesToday = 1, realizedR = -2.0, maxTrades = 2, lossLimitR = 2.0)
        val a = Analyst.read(f, tl, null, 10.18, now, riskOff, standAside, now)!!
        assertEquals(Tone.AGAINST, finding(a, Lens.MARKET).tone)
        assertTrue(finding(a, Lens.MARKET).text.contains("SPY below VWAP"))
        val desk = finding(a, Lens.DESK)
        assertEquals(Tone.AGAINST, desk.tone)
        assertTrue(desk.text.contains("Stand aside"))
        // RSI overbought, market and desk against five for: a two-vote lead stays neutral.
        assertEquals(3, a.againstVotes)
        assertEquals(5, a.forVotes)
        assertEquals(Bias.NEUTRAL, a.bias)
    }

    @Test
    fun formingBarCountsTowardTheRangeAndTheHigh() {
        val f = Fixtures.frame(Fixtures.orbOpening(), orbOnly, daily = roomy)
        val tl = TradeMachine(orbOnly).run(f)
        val forming = Fixtures.bar(d, 15, 10.20, 10.40, 10.18, 10.38)
        val now = f.endTs(2) + 120
        val a = Analyst.read(f, tl, forming, 10.38, now, null, null, now)!!
        assertTrue(finding(a, Lens.RANGE).text.contains("10.00–10.40"))
        assertTrue(finding(a, Lens.MOMENTUM).text.contains("printing now"))
        assertTrue(a.basis.contains("forming bar from 9:45"))
        assertTrue(a.above.none { it.name == "HOD" && it.price < 10.40 })
    }

    @Test
    fun preMarketReadsFromThePrintsAloneAndPointsAtGapAndGo() {
        val pre = listOf(
            Fixtures.bar(d, -90, 10.40, 10.55, 10.30, 10.45, 40_000),
            Fixtures.bar(d, -60, 10.45, 10.60, 10.40, 10.55, 60_000),
            Fixtures.bar(d, -30, 10.55, 10.58, 10.48, 10.50, 30_000)
        )
        val f = Fixtures.frame(emptyList(), DeskConfig(), pre = pre)
        val now = Fixtures.ts(d, -20)
        val a = Analyst.read(f, TradeMachine(DeskConfig()).run(f), null, 10.50, now, null, null, now)!!
        assertNull(a.seriesTs)
        assertEquals(Tone.FOR, finding(a, Lens.DAY).tone)           // +5.0% indicated, over the 3% gap minimum
        assertTrue(finding(a, Lens.DAY).text.contains("+5.0%"))
        assertEquals(Tone.FOR, finding(a, Lens.LOCATION).tone)      // over yesterday's high 10.30
        assertEquals(Tone.NOTE, finding(a, Lens.RANGE).tone)        // 67% of 10.30–10.60
        assertEquals(Tone.NOTE, finding(a, Lens.VOLUME).tone)
        assertTrue(finding(a, Lens.VOLUME).text.contains("130K"))
        assertEquals(Bias.NEUTRAL, a.bias)
        assertEquals(2, a.forVotes)
        val n = a.nearest
        assertNotNull(n)
        assertEquals(SetupKind.GAP_GO, n.kind)
        assertEquals(10.61, n.level!!, 1e-9)
        assertTrue(a.basis.startsWith("3 pre-market prints 8:00–9:00"))
        assertTrue(a.above.first().name.startsWith("PM high"))
        // Yesterday's high and the pre-market low are both 10.30: one rung.
        val rung = a.below.first()
        assertEquals(10.30, rung.price, 1e-9)
        assertTrue(rung.name.contains("Y-high") && rung.name.contains("PM low"), rung.name)
    }

    @Test
    fun closedSessionIsReadAsFinished() {
        val f = Fixtures.frame(Fixtures.orbOpening(), orbOnly, daily = roomy)
        val tl = TradeMachine(orbOnly).run(f)
        val after = Sessions.regularEnd(d) + 3600
        val a = Analyst.read(f, tl, null, 10.18, f.endTs(2), null, null, after)!!
        assertEquals(Tone.NOTE, finding(a, Lens.CLOCK).tone)
        assertTrue(finding(a, Lens.CLOCK).text.contains("closed"))
        assertTrue(a.basis.endsWith("session closed"))
        assertTrue(finding(a, Lens.MOMENTUM).text.contains("set at 9:35"))
    }

    @Test
    fun nothingToReadGivesNoAnalysis() {
        val f = Fixtures.frame(Fixtures.orbOpening(), orbOnly, daily = roomy)
        assertNull(Analyst.read(null, null, null, 10.0, 0L, null, null, 0L))
        assertNull(Analyst.read(f, null, null, null, null, null, null, 0L))
        val empty = Fixtures.frame(emptyList(), orbOnly)
        assertNull(Analyst.read(empty, null, null, 10.0, 0L, null, null, 0L))
    }

    @Test
    fun openTradeShowsItsStopAsTheFlip() {
        val bars = Fixtures.orbOpening() + listOf(Fixtures.bar(d, 15, 10.20, 10.30, 10.15, 10.28))
        val f = Fixtures.frame(bars, orbOnly, daily = roomy)
        val tl = TradeMachine(orbOnly).run(f)
        assertNotNull(tl.open)
        val now = f.endTs(3)
        val a = Analyst.read(f, tl, null, 10.28, now, null, null, now)!!
        val desk = finding(a, Lens.DESK)
        assertEquals(Tone.NOTE, desk.tone)
        assertTrue(desk.text.startsWith("In the ORB trade since 9:45"))
        assertTrue(a.flipsOn!!.startsWith("Stop 10.00"))
        assertTrue(a.flipsOn!!.contains("close under VWAP"))
        assertTrue(a.above.any { it.name == "Target" && it.price == 10.78 })
    }

    @Test
    fun missingBackdropIsANoteAndNeverAVote() {
        val f = Fixtures.frame(Fixtures.orbOpening(), orbOnly, daily = roomy)
        val tl = TradeMachine(orbOnly).run(f)
        val now = f.endTs(2)
        val without = Analyst.read(f, tl, null, 10.18, now, null, null, now)!!
        val explicit = Analyst.read(f, tl, null, 10.18, now, null, null, now, null)!!
        val b = finding(without, Lens.BACKDROP)
        assertEquals(Tone.NOTE, b.tone)
        assertTrue(b.text.startsWith("No daily history yet"))
        assertEquals(without.forVotes, explicit.forVotes)
        assertEquals(without.againstVotes, explicit.againstVotes)
        assertEquals(without.bias, explicit.bias)
    }

    /** Forty weekdays rising 1% a day, ending the session before [Fixtures.DAY]. */
    private fun risingDaily(count: Int = 40): List<Bar> {
        val dates = ArrayList<java.time.LocalDate>()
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

    @Test
    fun dailyTailwindVotesForTheLong() {
        val history = HistoryFrame(risingDaily())
        val hr = HistoryAnalyst.read(history, null)
        assertNotNull(hr)
        assertEquals(Backdrop.TAILWIND, hr.backdrop)
        assertEquals(Tone.FOR, hr.findings.single { it.lens == HistoryLens.TREND }.tone)
        assertEquals(Tone.FOR, hr.findings.single { it.lens == HistoryLens.MOMENTUM }.tone)
        assertEquals(Tone.FOR, hr.findings.single { it.lens == HistoryLens.POSITION }.tone)
        assertEquals(Tone.FOR, hr.findings.single { it.lens == HistoryLens.STRUCTURE }.tone)
        assertEquals(Tone.NOTE, hr.findings.single { it.lens == HistoryLens.RELATIVE }.tone) // no benchmark given

        val f = Fixtures.frame(Fixtures.orbOpening(), orbOnly, daily = roomy)
        val tl = TradeMachine(orbOnly).run(f)
        val now = f.endTs(2)
        val a = Analyst.read(f, tl, null, 10.18, now, null, null, now, hr)!!
        val b = finding(a, Lens.BACKDROP)
        assertEquals(Tone.FOR, b.tone)
        assertTrue(b.text.startsWith("Tailwind over ${hr.sessions} sessions"))
        assertEquals("daily tailwind", b.short)
        assertTrue(a.summary.contains("daily tailwind"))
    }
}
