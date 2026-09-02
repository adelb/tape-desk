package com.tape.desk.engine

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HistoryTest {
    private val eps = 1e-9
    private val day = Fixtures.DAY                     // Thu 27 Aug 2026
    private val nextDay: LocalDate = LocalDate.of(2026, 8, 28) // Fri

    // ---- fixtures ---------------------------------------------------------------

    /** The [n] weekdays ending on [end], oldest first. */
    private fun weekdays(end: LocalDate, n: Int): List<LocalDate> {
        val out = ArrayList<LocalDate>(n)
        var d = end
        while (out.size < n) {
            if (!Sessions.isWeekend(d)) out.add(0, d)
            d = d.minusDays(1)
        }
        return out
    }

    /**
     * One daily bar per step, ending on [end]: open = previous close, close = open·(1 + step),
     * high = max(open, close)·1.005, low = min(open, close)·0.995, ts = the session's 9:30.
     */
    private fun path(end: LocalDate, startPrice: Double, steps: List<Double>, volumeAt: (Int) -> Long = { 100_000L }): List<Bar> {
        val dates = weekdays(end, steps.size)
        val out = ArrayList<Bar>(steps.size)
        var open = startPrice
        for ((i, s) in steps.withIndex()) {
            val close = open * (1.0 + s)
            out.add(Bar(Sessions.regularStart(dates[i]), open, maxOf(open, close) * 1.005, minOf(open, close) * 0.995, close, volumeAt(i)))
            open = close
        }
        return out
    }

    private fun rising(n: Int, end: LocalDate = day, startPrice: Double = 10.0, stepPct: Double = 0.01, volumeAt: (Int) -> Long = { 100_000L }): List<Bar> =
        path(end, startPrice, List(n) { stepPct }, volumeAt)

    /**
     * Sessions that may gap: open = previous close·(1 + gap), close = open·(1 + day).
     * Highs and lows sit 0.5% outside the body.
     */
    private fun gapped(end: LocalDate, startPrice: Double, moves: List<Pair<Double, Double>>): List<Bar> {
        val dates = weekdays(end, moves.size)
        val out = ArrayList<Bar>(moves.size)
        var prevClose = startPrice
        for ((i, m) in moves.withIndex()) {
            val open = prevClose * (1.0 + m.first)
            val close = open * (1.0 + m.second)
            out.add(Bar(Sessions.regularStart(dates[i]), open, maxOf(open, close) * 1.005, minOf(open, close) * 0.995, close, 100_000L))
            prevClose = close
        }
        return out
    }

    private fun finding(r: HistoryRead, lens: HistoryLens): HistoryFinding = r.findings.single { it.lens == lens }

    // ---- rows -------------------------------------------------------------------

    @Test
    fun rowsAreSortedByDateWithInvalidBarsDroppedAndPrevCloseChained() {
        val bars = rising(5)
        val invalid = Bar(Sessions.regularStart(LocalDate.of(2026, 8, 3)), 0.0, 0.0, 0.0, 0.0, 0L) // open 0 → not valid
        val h = HistoryFrame(bars.reversed() + invalid)
        assertEquals(5, h.rows.size)
        for (i in 1 until h.rows.size) assertTrue(h.rows[i].date > h.rows[i - 1].date)
        assertNull(h.rows[0].prevClose)
        for (i in 1 until h.rows.size) assertEquals(h.rows[i - 1].close, h.rows[i].prevClose!!, eps)
        assertTrue(h.rows[0].changePct.isNaN())
        assertTrue(h.rows[0].gapPct.isNaN())
        assertTrue(h.rows[0].rangePct.isNaN())
        // Second row: close 10.201 vs prev close 10.10 → +1%; opened at the previous close → 0% gap.
        assertEquals(1.0, h.rows[1].changePct, eps)
        assertEquals(0.0, h.rows[1].gapPct, eps)
        // Range = close·1.005 − open·0.995 = open·(1.01·1.005 − 0.995) = 2.005% of the previous close.
        assertEquals(2.005, h.rows[1].rangePct, 1e-6)
    }

    @Test
    fun windowCoversTheLastThirtyRowsAndReturnIsMeasuredFromTheCloseBefore() {
        val bars = rising(40)
        val h = HistoryFrame(bars, window = 30)
        assertEquals(10, h.windowStart)
        assertEquals(30, h.sessions)
        assertEquals(h.rows[10].date, h.from)
        assertEquals(h.rows[39].date, h.to)
        assertEquals(Sessions.dateOf(bars[39].ts), h.to)
        // 1.01^30 − 1 = 34.78…% — close[39] against close[9], the session before the window.
        val expected = (bars[39].close / bars[9].close - 1.0) * 100.0
        assertEquals(expected, h.returnPct, eps)
        assertEquals((Math.pow(1.01, 30.0) - 1.0) * 100.0, h.returnPct, 1e-6)
    }

    @Test
    fun returnIsNaNWhenTheWindowStartsAtTheFirstRow() {
        val h = HistoryFrame(rising(20), window = 30)
        assertEquals(0, h.windowStart)
        assertEquals(20, h.sessions)
        assertTrue(h.returnPct.isNaN())
    }

    @Test
    fun highAndLowWithDatesAndDistances() {
        val bars = rising(40)
        val h = HistoryFrame(bars)
        // A rising series: the high is the last bar's high, the low the first window bar's low.
        assertEquals(bars[39].high, h.high, eps)
        assertEquals(Sessions.dateOf(bars[39].ts), h.highDate)
        assertEquals(bars[10].low, h.low, eps)
        assertEquals(Sessions.dateOf(bars[10].ts), h.lowDate)
        assertTrue(h.fromHighPct <= 0.0)
        assertTrue(h.fromLowPct >= 0.0)
        // close / (close·1.005) − 1 = −0.4975…%
        assertEquals((1.0 / 1.005 - 1.0) * 100.0, h.fromHighPct, eps)
        // close[39] / (open[10]·0.995) − 1, and open[10] = close[9]
        assertEquals((bars[39].close / (bars[9].close * 0.995) - 1.0) * 100.0, h.fromLowPct, eps)
    }

    @Test
    fun upDownAndStreakCountRowsInsideTheWindowButStreakRunsBackOverAllRows() {
        val all = HistoryFrame(rising(40))
        assertEquals(30, all.upDays)
        assertEquals(0, all.downDays)
        assertEquals(40, all.streak)                    // every row up, including the first (close over open)

        val mixed = HistoryFrame(path(day, 10.0, List(5) { 0.01 } + List(3) { -0.01 }))
        assertEquals(5, mixed.upDays)
        assertEquals(3, mixed.downDays)
        assertEquals(-3, mixed.streak)

        // Twelve down then twenty-eight up: the window (last 30) holds two down days and the whole up run.
        val turn = HistoryFrame(path(day, 10.0, List(12) { -0.01 } + List(28) { 0.01 }), window = 30)
        assertEquals(28, turn.upDays)
        assertEquals(2, turn.downDays)
        assertEquals(28, turn.streak)
    }

    @Test
    fun bestAndWorstDayPickTheExtremeChangesInTheWindow() {
        val h = HistoryFrame(path(day, 10.0, listOf(0.01, 0.02, -0.03, 0.005, 0.05, -0.01)))
        assertEquals(5.0, h.bestDay!!.changePct, 1e-9)
        assertEquals(h.rows[4].date, h.bestDay!!.date)
        assertEquals(-3.0, h.worstDay!!.changePct, 1e-9)
        assertEquals(h.rows[2].date, h.worstDay!!.date)
    }

    // ---- volume -------------------------------------------------------------------

    @Test
    fun averageVolumeBeforeNeedsFiveSessionsAndCoversTheTwentyBefore() {
        val bars = rising(30) { i -> 1_000L * (i + 1) }
        val h = HistoryFrame(bars)
        for (i in 0 until 5) assertTrue(h.avgVolumeBefore[i].isNaN(), "row $i")
        assertEquals(3_000.0, h.avgVolumeBefore[5], eps)          // (1+2+3+4+5)·1000 / 5
        assertEquals(6_000.0 / 3_000.0, h.volumeRatio[5], eps)
        assertEquals(15_500.0, h.avgVolumeBefore[25], eps)        // rows 5..24: (6+…+25)·1000 / 20 = 15.5k
        assertEquals(26_000.0 / 15_500.0, h.volumeRatio[25], eps)
        assertTrue(h.volumeRatio[0].isNaN())
    }

    @Test
    fun volumeBaselinesExcludeTheLiveRow() {
        val bars = rising(30) { i -> 1_000L * (i + 1) }
        val live = Bar(Sessions.regularStart(nextDay), 13.0, 13.2, 12.9, 13.1, 999_999L)
        val h = HistoryFrame(bars, live = live, liveDate = nextDay)
        assertTrue(h.hasLive)
        assertEquals(20_500.0, h.avgVolume20, eps)                // rows 10..29: (11+…+30)·1000 / 20
        assertEquals(28_000.0, h.avgVolume5, eps)                 // rows 25..29: (26+…+30)·1000 / 5
        assertEquals(28_000.0 / 20_500.0, h.volumeTrend, eps)
        assertEquals(999_999.0 / 20_500.0, h.liveVolumeRatio, eps)

        val noLive = HistoryFrame(bars)
        assertTrue(noLive.liveVolumeRatio.isNaN())
        assertEquals(20_500.0, noLive.avgVolume20, eps)
    }

    // ---- the live bar ----------------------------------------------------------------

    @Test
    fun liveBarReplacesTheDailyRowOfTheSameDate() {
        val bars = rising(10)
        val live = Bar(Sessions.regularStart(day), 11.0, 99.5, 10.9, 99.0, 5_000L)
        val h = HistoryFrame(bars, live = live, liveDate = day)
        assertEquals(10, h.rows.size)
        assertEquals(9, h.liveIndex)
        assertTrue(h.last!!.live)
        assertFalse(h.rows[8].live)
        assertEquals(99.0, h.last!!.close, eps)
        assertEquals(bars[8].close, h.last!!.prevClose!!, eps)
    }

    @Test
    fun liveBarIsAppendedWhenItIsNewerThanTheDailyFeed() {
        val bars = rising(10)
        val live = Bar(Sessions.regularStart(nextDay), 11.0, 11.5, 10.9, 11.2, 5_000L)
        val h = HistoryFrame(bars, live = live, liveDate = nextDay)
        assertEquals(11, h.rows.size)
        assertEquals(10, h.liveIndex)
        assertEquals(nextDay, h.last!!.date)
        assertTrue(h.last!!.live)
        assertEquals(bars[9].close, h.rows[10].prevClose!!, eps)
        assertEquals(11.2, h.last!!.close, eps)
    }

    @Test
    fun noLiveBarMeansNoLiveRow() {
        val h = HistoryFrame(rising(10))
        assertEquals(-1, h.liveIndex)
        assertFalse(h.hasLive)
        assertTrue(h.rows.none { it.live })
    }

    @Test
    fun liveBarIsBuiltFromTheSessionsPrintsAndHonoursTheLastPrice() {
        val bars = Fixtures.orbOpening()             // 10.00–10.25, closes 10.18, 3 × 15 000 shares
        assertNull(HistoryFrame.liveBar(day, emptyList()))

        val b = HistoryFrame.liveBar(day, bars)!!
        assertEquals(Sessions.regularStart(day), b.ts)
        assertEquals(10.00, b.open, eps)
        assertEquals(10.25, b.high, eps)
        assertEquals(10.00, b.low, eps)
        assertEquals(10.18, b.close, eps)
        assertEquals(45_000L, b.volume)

        val up = HistoryFrame.liveBar(day, bars, lastPrice = 10.40)!!
        assertEquals(10.40, up.close, eps)
        assertEquals(10.40, up.high, eps)              // the print stretched the high
        assertEquals(10.00, up.low, eps)

        val down = HistoryFrame.liveBar(day, bars, lastPrice = 9.90)!!
        assertEquals(9.90, down.close, eps)
        assertEquals(9.90, down.low, eps)              // and the low
        assertEquals(10.25, down.high, eps)

        val ignored = HistoryFrame.liveBar(day, bars, lastPrice = Double.NaN)!!
        assertEquals(10.18, ignored.close, eps)
    }

    @Test
    fun dailyBarsFromSessionsUseRegularPrintsOnly() {
        val pre = listOf(Bar(Fixtures.ts(day, -30), 40.0, 50.0, 40.0, 45.0, 1_000L)) // a wild pre-market print to ignore
        val today = Sessions.DayBars(day, pre, Fixtures.orbOpening(), emptyList())
        val empty = Sessions.DayBars(LocalDate.of(2026, 8, 26), pre, emptyList(), emptyList())
        val out = HistoryFrame.dailyFromSessions(listOf(empty, today))
        assertEquals(1, out.size)
        val b = out.single()
        assertEquals(Sessions.regularStart(day), b.ts)
        assertEquals(10.00, b.open, eps)
        assertEquals(10.25, b.high, eps)
        assertEquals(10.00, b.low, eps)
        assertEquals(10.18, b.close, eps)
        assertEquals(45_000L, b.volume)
    }

    // ---- structure, gaps, averages -----------------------------------------------------

    @Test
    fun structureComparesTheLastTenSessionsWithTheTenBefore() {
        assertEquals(Structure.HIGHER, HistoryFrame(rising(40)).structure)
        assertEquals(Structure.LOWER, HistoryFrame(rising(40, stepPct = -0.01)).structure)
        assertEquals(Structure.UNKNOWN, HistoryFrame(rising(19)).structure)
        assertEquals(Structure.MIXED, HistoryFrame(rising(40, stepPct = 0.0)).structure) // identical highs and lows
    }

    @Test
    fun gapUpsAtTheThresholdAndHowManyHeld() {
        val quiet = 0.0 to 0.005
        val moves = listOf(
            quiet, quiet,
            0.035 to 0.01,    // gap-up, held
            quiet,
            0.02 to 0.01,     // under the 3% threshold — not a gap-up
            0.05 to -0.01,    // gap-up, faded
            quiet, quiet,
            0.032 to 0.02,    // just over the threshold, held
            quiet,
            0.04 to 0.015,    // gap-up, held
            quiet
        )
        val h = HistoryFrame(gapped(day, 10.0, moves), gapThresholdPct = 3.0)
        assertEquals(4, h.gapUps.size)
        assertEquals(3, h.gapUpsHeld)
        assertEquals(75.0, h.gapFollowThroughPct, eps)
        assertEquals(listOf(2, 5, 8, 10), h.gapUps.map { g -> h.rows.indexOf(g) })

        assertTrue(HistoryFrame(rising(10)).gapFollowThroughPct.isNaN())
    }

    @Test
    fun movingAveragesAndAtrAreAlignedWithRows() {
        val bars = rising(40)
        val h = HistoryFrame(bars)
        assertEquals(40, h.sma20.size); assertEquals(40, h.sma10.size); assertEquals(40, h.atr14.size)
        assertTrue(h.sma20[18].isNaN()); assertFalse(h.sma20[19].isNaN())
        assertTrue(h.sma10[8].isNaN()); assertFalse(h.sma10[9].isNaN())
        assertTrue(h.atr14[12].isNaN()); assertFalse(h.atr14[13].isNaN())
        assertEquals(bars.takeLast(20).map { it.close }.average(), h.sma20Now, eps)
        assertEquals(bars.takeLast(10).map { it.close }.average(), h.sma10Now, eps)
        assertEquals((h.sma20[39] / h.sma20[29] - 1.0) * 100.0, h.sma20SlopePct, eps)
        assertTrue(h.sma20SlopePct > 0.0)
        assertEquals((bars[39].close / h.sma20Now - 1.0) * 100.0, h.closeVsSma20Pct, eps)
        assertEquals(h.atr14[39], h.dailyAtr, eps)
        assertEquals(h.dailyAtr / bars[39].close * 100.0, h.atrPct, eps)
    }

    // ---- the read ---------------------------------------------------------------------

    @Test
    fun readRefusesFewerThanFiveSessions() {
        assertNull(HistoryAnalyst.read(null))
        assertNull(HistoryAnalyst.read(HistoryFrame(rising(4))))
        assertNotNull(HistoryAnalyst.read(HistoryFrame(rising(5))))
    }

    @Test
    fun risingNameReadsAsTailwind() {
        val h = HistoryFrame(rising(40))
        val r = HistoryAnalyst.read(h)!!
        assertEquals(8, r.findings.size)
        assertEquals(HistoryLens.values().toSet(), r.findings.map { it.lens }.toSet())
        assertEquals(Tone.FOR, finding(r, HistoryLens.TREND).tone)        // over a rising 20-day
        assertEquals(Tone.FOR, finding(r, HistoryLens.MOMENTUM).tone)     // +34.8% ≥ 5%
        assertEquals(Tone.FOR, finding(r, HistoryLens.POSITION).tone)     // 0.5% under the window high
        assertEquals(Tone.FOR, finding(r, HistoryLens.STRUCTURE).tone)    // higher highs and lows
        assertEquals(Tone.NOTE, finding(r, HistoryLens.VOLATILITY).tone)  // average range 2.005% ≥ 1.5%
        assertEquals(Tone.NOTE, finding(r, HistoryLens.VOLUME).tone)      // flat volume → trend 1.0×
        assertEquals(Tone.NOTE, finding(r, HistoryLens.GAPS).tone)        // no gap-ups
        assertEquals(Tone.NOTE, finding(r, HistoryLens.RELATIVE).tone)    // no benchmark
        assertEquals(4, r.forVotes)
        assertEquals(0, r.againstVotes)
        assertEquals(Backdrop.TAILWIND, r.backdrop)
        assertTrue(r.summary.startsWith("For: "))
        assertTrue(r.summary.contains("over a rising 20-day"))
        assertEquals(30, r.sessions)
        assertEquals(h.returnPct, r.returnPct, eps)
        assertTrue(r.relativePct.isNaN())
        assertTrue(r.benchmarkReturnPct.isNaN())
        assertTrue(r.basis.startsWith("30 daily bars"))
        assertTrue(r.basis.contains("closed session"))
    }

    @Test
    fun relativeReadFollowsTheBenchmark() {
        val h = HistoryFrame(rising(40))
        val ret = h.returnPct
        val leading = HistoryAnalyst.read(h, benchmarkReturnPct = ret - 10.0)!!
        assertEquals(Tone.FOR, finding(leading, HistoryLens.RELATIVE).tone)
        assertEquals(10.0, leading.relativePct, eps)
        assertEquals(ret - 10.0, leading.benchmarkReturnPct, eps)
        assertEquals("SPY", leading.benchmarkName)
        assertTrue(finding(leading, HistoryLens.RELATIVE).text.contains("SPY"))

        val lagging = HistoryAnalyst.read(h, benchmarkReturnPct = ret + 10.0, benchmarkName = "QQQ")!!
        assertEquals(Tone.AGAINST, finding(lagging, HistoryLens.RELATIVE).tone)
        assertEquals(-10.0, lagging.relativePct, eps)
        assertEquals("QQQ", lagging.benchmarkName)

        val inLine = HistoryAnalyst.read(h, benchmarkReturnPct = ret + 1.0)!!
        assertEquals(Tone.NOTE, finding(inLine, HistoryLens.RELATIVE).tone)
    }

    @Test
    fun fallingNameReadsAsHeadwind() {
        val h = HistoryFrame(rising(40, stepPct = -0.01))
        val r = HistoryAnalyst.read(h)!!
        assertEquals(Tone.AGAINST, finding(r, HistoryLens.TREND).tone)     // under a falling 20-day
        assertEquals(Tone.AGAINST, finding(r, HistoryLens.MOMENTUM).tone)  // 0.99^30 − 1 = −26%
        assertEquals(Tone.AGAINST, finding(r, HistoryLens.POSITION).tone)  // 0.5% over the window low
        assertEquals(Tone.AGAINST, finding(r, HistoryLens.STRUCTURE).tone) // lower highs and lows
        assertEquals(Tone.NOTE, finding(r, HistoryLens.VOLATILITY).tone)   // range 1.995% ≥ 1.5%
        assertEquals(0, r.forVotes)
        assertEquals(4, r.againstVotes)
        assertEquals(Backdrop.HEADWIND, r.backdrop)
        assertTrue(r.summary.startsWith("Against: "))
    }

    @Test
    fun quietNameVotesAgainstOnVolatility() {
        // Flat closes with highs and lows 0.5% either side: range 1.0% of the previous close, under the 1.5% floor.
        val h = HistoryFrame(rising(40, stepPct = 0.0))
        val r = HistoryAnalyst.read(h)!!
        val v = finding(r, HistoryLens.VOLATILITY)
        assertEquals(Tone.AGAINST, v.tone)
        assertEquals("too quiet", v.short)
        assertEquals(1.0, h.avgRangePct, 1e-6)
    }

    @Test
    fun liveRowShowsInTheBasisAndVolumeText() {
        val bars = rising(30)
        val live = Bar(Sessions.regularStart(nextDay), 13.0, 13.2, 12.9, 13.1, 50_000L)
        val r = HistoryAnalyst.read(HistoryFrame(bars, live = live, liveDate = nextDay))!!
        assertTrue(r.basis.contains("live"))
        assertTrue(finding(r, HistoryLens.VOLUME).text.contains("today 50% of a normal day"))
        assertEquals(nextDay, r.to)
    }
}
